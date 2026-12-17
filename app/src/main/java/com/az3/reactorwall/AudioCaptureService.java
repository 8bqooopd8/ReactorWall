package com.az3.reactorwall;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * 音频采集服务：三条通道 + 一条循环，把 PCM 变成 8 段能量写进 {@link AudioHub}。
 *
 * <pre>
 * 通道优先级（{@link #openChannel()}）：
 *   用户选了麦克风(src=1)   → MIC 44.1k 单声道，绝对分贝映射，不做 AGC
 *   有特权权限且 src≠2      → REMOTE_SUBMIX(8) 抓整机混音，永久免授权（需 priv-app + 白名单）
 *   其他                    → MediaProjection + AudioPlaybackCapture 抓可被录的 App
 * 本地音乐(src=3)不在这里跑：见 {@link LocalEngine}，进程内解码，避免后台启动前台服务被拦。
 * </pre>
 *
 * 线程模型：本类只有一条采集线程 {@code rw-audio}，读 PCM → FFT → AudioHub.push；
 * 回声外放另有一条 {@code rw-echo} 线程，靠 {@link #echoQueue} 解耦，
 * 队列满就丢最旧的，绝不把采集线程堵在 AudioTrack.write 上。
 *
 * 生命周期坑：
 * <ul>
 *   <li>前台服务类型必须按通道选，混着写 mediaProjection 会在 Android 14 上被拒；</li>
 *   <li>shutdown() 要先 join 采集线程再 release AudioRecord，否则可能报 -38；</li>
 *   <li>启动本服务前会先 LocalEngine.stop()，保证同一时刻只有一个音频源在写 AudioHub。</li>
 * </ul>
 */
public class AudioCaptureService extends Service {

    public static final String ACTION_START = "com.az3.reactorwall.START";
    public static final String ACTION_STOP = "com.az3.reactorwall.STOP";

    private static final String CH_ID = "rw_capture";
    /** 低调渠道：最低优先级 + 静音 + 不震动。系统对前台服务通知仍会强制显示，只能做到"尽量不打扰"。 */
    private static final String CH_ID_QUIET = "rw_capture_quiet";
    private static final int NOTI_ID = 41;

    /** 录屏授权结果，由 MainActivity 写入。 */
    public static Intent projectionData;
    public static int projectionResult = 0;

    private MediaProjection projection;
    private MediaProjection.Callback projectionCallback;
    private AudioRecord record;


    // 整机混音的「回声」：REMOTE_SUBMIX 会把声音从扬声器挪走，这里再写回扬声器
    private AudioTrack echo;
    private final java.util.ArrayDeque<short[]> echoQueue = new java.util.ArrayDeque<short[]>();
    private static final int ECHO_MAX_CHUNKS = 10;
    private volatile boolean running = false;
    private Thread worker;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    /**
     * 只有一个入口：ACTION_START 开采集，ACTION_STOP 关。
     * START_STICKY 是为了被系统杀掉后能自动重建；重建后 running=false，会重新 openChannel()。
     */
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            shutdown();
            stopSelf();
            return START_NOT_STICKY;
        }
        startForegroundSafe();
        LocalEngine.stop();               // 单一音频源：这份起来，进程内本地音乐必须让位
        if (!running) {
            running = true;
            openChannel();
        }
        return START_STICKY;
    }

    private boolean hasPrivilegedCapture() {
        return checkSelfPermission("android.permission.CAPTURE_AUDIO_OUTPUT") == 0;
    }

    /**
     * 按用户选择决定走哪条通道，失败会逐级降级：
     * 麦克风失败 → 特权混音 → 录屏授权。降级过程会写进 AudioHub.status，界面能看到停在哪一步。
     */
    private void openChannel() {
        int src = Prefs.src(this);
        if (src == 3) {                       // 本地音乐在进程内跑，不需要这个 Service
            LocalEngine.start(this);
            running = false;
            stopSelf();
            return;
        }
        if (src == 1) {                       // 用户指定麦克风
            if (startMic()) {
                return;
            }
            AudioHub.setStatus("麦克风用不了，改用录屏授权");
        }
        if (src != 2 && hasPrivilegedCapture()) {
            if (startRemoteSubmix()) {
                return;
            }
        }
        startProjection();
    }

    /** 麦克风通道：抓环境声/外放声，任何 App 的声音都能进来，不用 root 也不用录屏授权。 */
    private boolean startMic() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != 0) {
            AudioHub.setStatus("麦克风未授权：回 App 点「麦克风」授权");
            running = false;
            return false;
        }
        try {
            int minBuf = AudioRecord.getMinBufferSize(44100, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord r = new AudioRecord(android.media.MediaRecorder.AudioSource.MIC, 44100,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuf * 2, 32768));
            if (r.getState() != AudioRecord.STATE_INITIALIZED) {
                r.release();
                return false;
            }
            r.startRecording();
            this.record = r;
            AudioHub.setStatus("麦克风（环境声 / 外放）");
            startLoop(true);
            return true;
        } catch (Throwable t) {
            AudioHub.setStatus("麦克风失败：" + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 特权通道：source 8 = REMOTE_SUBMIX，直接读整台机器的混音。 */
    /**
     * 特权通道：AudioRecord(8) = REMOTE_SUBMIX，直接读整台机器的混音。
     * 需要 CAPTURE_AUDIO_OUTPUT（priv-app + 白名单才有），一次授予永久有效。
     * 副作用：激活期间系统把所有播放改路到虚拟声卡，扬声器静音——这是 AudioPolicy 机制，
     * 靠 startEcho() 把 PCM 再放回去只能救一半（我们自己的播放也被改路），所以界面上标注为实验项。
     */
    private boolean startRemoteSubmix() {
        try {
            int minBuf = AudioRecord.getMinBufferSize(44100, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord r = new AudioRecord(8, 44100, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuf * 2, 32768));
            if (r.getState() != AudioRecord.STATE_INITIALIZED) {
                r.release();
                AudioHub.setStatus("整机混音初始化失败，改用录屏授权");
                return false;
            }
            r.startRecording();
            this.record = r;
            boolean echoOn = startEcho();
            AudioHub.setStatus(echoOn ? "整机混音（REMOTE_SUBMIX）· 已同时外放"
                    : "整机混音（REMOTE_SUBMIX）· 外放关闭");
            startLoop();
            return true;
        } catch (Throwable t) {
            AudioHub.setStatus("整机混音不可用：" + t.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * 录屏通道：MediaProjection + AudioPlaybackCaptureConfiguration。
     * 它是「旁路监听」不是「改道」，所以声音照常外放，壁纸同时能拿到数据——想边听边跳就用这条。
     * 局限：令牌只在内存里，进程重建/重启即失效；被标记为不可录的 App 会被系统剔掉。
     */
    private void startProjection() {
        if (projectionData == null) {
            AudioHub.active = false;
            AudioHub.setStatus("未授权：请先在设置页点「授权内部音频」");
            running = false;
            return;
        }
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            MediaProjection mp = mpm.getMediaProjection(projectionResult, projectionData);
            if (mp == null) {
                AudioHub.setStatus("录屏授权已失效，请重新授权");
                running = false;
                return;
            }
            // Android 14 起必须先注册回调再使用投屏令牌，否则拿不到音频
            this.projectionCallback = new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    AudioHub.setStatus("录屏授权已结束");
                }
            };
            mp.registerCallback(projectionCallback, new Handler(Looper.getMainLooper()));
            this.projection = mp;

            AudioPlaybackCaptureConfiguration cfg = new AudioPlaybackCaptureConfiguration.Builder(mp)
                    .addMatchingUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(android.media.AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(android.media.AudioAttributes.USAGE_UNKNOWN)
                    .build();

            int minBuf = AudioRecord.getMinBufferSize(44100, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord r = new AudioRecord.Builder()
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(44100)
                            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                            .build())
                    .setBufferSizeInBytes(Math.max(minBuf * 2, 32768))
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build();
            r.startRecording();
            this.record = r;
            AudioHub.setStatus("内部音频（录屏授权）");
            startLoop();
        } catch (Throwable t) {
            AudioHub.setStatus("内录失败：" + t.getClass().getSimpleName() + "（该 App 可能禁止被录制）");
            running = false;
        }
    }

    /**
     * 采集主循环（16ms 一次，约 60Hz；FFT 本身只花 0.2ms，瓶颈在 read 的块大小）。
     * 灵敏度、抬升开关在这里每轮热读，改设置不用重启壁纸。
     */
    private void startLoop() { startLoop(false); }

    /** mic=true 时把采样整体抬 2.4 倍，并强制开自动增益，离手机远的音乐也能带动。 */
    private void startLoop(final boolean mic) {
        AudioHub.active = true;
        final int gen = AudioHub.nextGen();   // 本源的代次，旧源残写会被 AudioHub 丢弃
        AudioHub.lastWrite = System.currentTimeMillis();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                short[] buf = new short[2048];
                Fft fft = new Fft();
                boolean lift = Prefs.lift(AudioCaptureService.this);
                int micLvl = Prefs.micSens(AudioCaptureService.this);
                if (mic) {
                    fft.setMicLevel(micLvl);
                    fft.setRange(5200.0);
                } else {
                    fft.setAgc(lift);
                    fft.setRange(lift ? 5200.0 : 14000.0);
                }
                float[] bands = new float[8];
                while (running && record != null) {
                    int n;
                    try {
                        n = record.read(buf, 0, buf.length);
                    } catch (Throwable e) {
                        break;
                    }
                    if (n <= 0) {
                        sleepQuiet(12L);
                        continue;
                    }
                    boolean wantLift = Prefs.lift(AudioCaptureService.this);
                    if (mic) {                          // 灵敏度换档即时生效，不用重启
                        int lv = Prefs.micSens(AudioCaptureService.this);
                        if (lv != micLvl) {
                            micLvl = lv;
                            fft.setMicLevel(lv);
                        }
                    } else if (wantLift != lift) {       // 控制台开关改了，不用重启壁纸
                        lift = wantLift;
                        fft.setAgc(lift);
                        fft.setRange(lift ? 5200.0 : 14000.0);
                    }
                    if (echo != null && record != null) {
                        short[] chunk = new short[n];
                        System.arraycopy(buf, 0, chunk, 0, n);
                        pushEcho(chunk);
                    }
                    fft.analyze(buf, n, bands);
                    float sum = 0f;
                    for (int i = 0; i < 8; i++) {
                        sum += bands[i];
                    }
                    AudioHub.push(bands, Math.min(1f, sum / 8f), gen);
                    sleepQuiet(16L);
                }
            }
        }, "rw-audio");
        t.setPriority(Thread.MAX_PRIORITY - 2);
        this.worker = t;
        t.start();
    }

    /**
     * REMOTE_SUBMIX 抢走声音后，扬声器会静音。这里开一个 AudioTrack 把采集到的 PCM 再放出来，
     * 既保留柱阵跳动，又能正常外放（代价是约 100ms 延迟）。
     */
    private boolean startEcho() {
        if (!Prefs.echo(this)) {
            return false;
        }
        try {
            int min = AudioTrack.getMinBufferSize(44100, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            AudioTrack t = new AudioTrack(
                    new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                    new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(44100)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build(),
                    Math.max(min * 4, 65536),
                    AudioTrack.MODE_STREAM,
                    AudioManager.AUDIO_SESSION_ID_GENERATE);
            if (t.getState() != AudioTrack.STATE_INITIALIZED) {
                t.release();
                return false;
            }
            t.play();
            this.echo = t;

            Thread out = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (running && echo != null) {
                        short[] chunk = pollEcho();
                        if (chunk == null) {
                            sleepQuiet(6L);
                            continue;
                        }
                        try {
                            echo.write(chunk, 0, chunk.length);
                        } catch (Throwable e) {
                            break;
                        }
                    }
                }
            }, "rw-echo");
            out.setDaemon(true);
            out.start();
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private synchronized void pushEcho(short[] chunk) {
        if (echoQueue.size() >= ECHO_MAX_CHUNKS) {
            echoQueue.pollFirst();          // 跟不上就丢最旧的，宁可断一下也不堵采集
        }
        echoQueue.offerLast(chunk);
    }

    private synchronized short[] pollEcho() {
        return echoQueue.pollFirst();
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private void shutdown() {
        running = false;
        Thread w = worker;
        worker = null;
        if (w != null && w != Thread.currentThread()) {
            try {
                w.join(300L);            // 先等采集线程跳出 read()，再释放 AudioRecord，避免 -38
            } catch (InterruptedException ignored) {
            }
        }
        AudioHub.active = false;
        AudioHub.reset();
        try {
            if (record != null) {
                if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    record.stop();
                }
                record.release();
            }
        } catch (Throwable ignored) {
        }
        record = null;
        try {
            if (echo != null) {
                echo.stop();
                echo.release();
            }
        } catch (Throwable ignored) {
        }
        echo = null;
        echoQueue.clear();
        try {
            if (projection != null) {
                if (projectionCallback != null) {
                    projection.unregisterCallback(projectionCallback);
                }
                projection.stop();
            }
        } catch (Throwable ignored) {
        }
        projection = null;
        projectionCallback = null;
        AudioHub.setStatus("已停止");
    }

    private void startForegroundSafe() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            boolean hide = Prefs.hideNoti(this);

            NotificationChannel loud = new NotificationChannel(CH_ID, "音频采集", NotificationManager.IMPORTANCE_LOW);
            loud.setShowBadge(false);
            nm.createNotificationChannel(loud);

            NotificationChannel quiet = new NotificationChannel(CH_ID_QUIET, "音频采集（低调）",
                    NotificationManager.IMPORTANCE_MIN);
            quiet.setShowBadge(false);
            quiet.setSound(null, null);
            quiet.enableVibration(false);
            quiet.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
            nm.createNotificationChannel(quiet);

            PendingIntent pi = PendingIntent.getActivity(this, 0,
                    new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = new Notification.Builder(this, hide ? CH_ID_QUIET : CH_ID)
                    .setContentTitle(getString(R.string.app_name))
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentIntent(pi);
            if (hide) {
                // 标题留白、正文只写"运行中"：不出现"正在读取…"这种一眼吓人的描述
                b.setContentText("后台运行中")
                        .setOngoing(false)                 // 13+ 允许用户直接划掉（服务仍在，系统任务管理器可见）
                        .setShowWhen(false)
                        .setVibrate(null)
                        .setOnlyAlertOnce(true)
                        .setPriority(Notification.PRIORITY_MIN);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // 12+ 允许把前台服务通知延后最多 10 秒才出现，用来避开"打开 App 立刻弹一条"的观感
                    b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED);
                }
            } else {
                b.setContentText("正在读取手机内部声音").setOngoing(true);
            }
            Notification n = b.build();

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // 按通道选类型：混着写 mediaProjection 会在 Android 14 上被拒（没有活跃投屏令牌）
                int src = Prefs.src(this);
                if (!BuildFlags.ENABLE_SYSTEM_AUDIO) {
                    // 商店版清单里只声明了 microphone 一种类型：声明之外的类型
                    // startForeground 会直接抛 SecurityException，这里先夹到麦克风。
                    src = 1;
                }
                int[] cand = src == 1
                        ? new int[]{ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE}
                        : src == 2
                        ? new int[]{ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION}
                        : new int[]{ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE};
                for (int type : cand) {
                    try {
                        startForeground(NOTI_ID, n, type);
                        return;
                    } catch (Throwable ignored) {
                    }
                }
            }
            try {
                startForeground(NOTI_ID, n);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }
}