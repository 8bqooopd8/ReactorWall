package com.az3.reactorwall;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.Intent;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.service.wallpaper.WallpaperService;
import android.util.Log;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.widget.Toast;

import java.util.concurrent.locks.LockSupport;

/**
 * 动态壁纸本体：自建 EGL 线程往 SurfaceHolder 上画。
 * 帧率用 nanoTime 累积补偿（不再每帧硬 sleep），并开启 eglSwapInterval(1) 走垂直同步。
 */
public class ReactorWallpaperService extends WallpaperService {

    /**
     * 参数缓存：注册 SharedPreferences 监听，设置一变就重新打包 {@link Params}。
     * 这样 GL 线程每帧只是读一个 volatile 引用，不再每帧十几次 SharedPreferences 查询。
     */
    private volatile Params params;
    private android.content.SharedPreferences.OnSharedPreferenceChangeListener prefsListener;

    @Override
    public Engine onCreateEngine() {
        return new ReactorEngine();
    }

    /** 设置变化才重新打包参数，帧循环只读这个引用，避免每帧几十次 SharedPreferences 查询。 */
    Params params() {
        Params p = params;
        if (p == null) {
            p = Params.load(this);
            params = p;
        }
        return p;
    }

    /** 服务真正退出时注销监听，否则 listener 会一直抓着这个 Service 实例。 */
    @Override
    public void onDestroy() {
        unwatchPrefs();
        super.onDestroy();
    }

    private void watchPrefs() {
        if (prefsListener != null) {
            return;
        }
        prefsListener = new android.content.SharedPreferences.OnSharedPreferenceChangeListener() {
            @Override
            public void onSharedPreferenceChanged(android.content.SharedPreferences sp, String key) {
                params = Params.load(ReactorWallpaperService.this);
            }
        };
        Prefs.get(this).registerOnSharedPreferenceChangeListener(prefsListener);
    }

    private void unwatchPrefs() {
        if (prefsListener != null) {
            try {
                Prefs.get(this).unregisterOnSharedPreferenceChangeListener(prefsListener);
            } catch (Throwable ignored) {
            }
            prefsListener = null;
        }
    }

    private final class ReactorEngine extends Engine {

        private GlThread thread;
        private boolean visible = false;
        private boolean screenOff = false;   // 息屏/AOD：即使系统还报 visible 也不画
        private boolean demo = false;        // 系统壁纸选择器里的预览态

        /** 息屏就硬停，亮屏再恢复；AOD 状态下 visible 可能一直是 true，靠这个兜底。 */
        private final BroadcastReceiver screenRx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, android.content.Intent i) {
                String a = i.getAction();
                screenOff = android.content.Intent.ACTION_SCREEN_OFF.equals(a);
                GlThread th = thread;
                if (th != null) {
                    th.setPaused(screenOff || !visible);
                }
            }
        };

        private int screenW = 1080, screenH = 1920;
        private SensorManager sensorMgr;
        private SensorEventListener shakeListener;

        // 长按切风格
        private long downAt = 0L;
        private float downX = 0f, downY = 0f;
        private boolean moved = false;

        // 长按蓄力 / 双击切风格：靠一个延时 Runnable 判定"按住够久"，抬手时结算
        private final Handler touch = new Handler(Looper.getMainLooper());
        private boolean charging = false;
        private long lastTapAt = 0L;
        private final String[] STYLE_NAMES = {"针状穹顶", "方块阶梯", "香槟金柱林", "古铜金穹顶"};
        private final Runnable armCharge = new Runnable() {
            @Override
            public void run() {
                GlThread t = thread;
                if (t == null || moved) return;
                charging = true;
                t.charge(1f);
            }
        };

        @Override
        public void onCreate(SurfaceHolder holder) {
            super.onCreate(holder);
            demo = isPreview();                     // 系统选择器里跑的就是预览态，没有音频
            setOffsetNotificationsEnabled(true);   // 打开桌面滑动回调，视差要用
            setTouchEventsEnabled(true);
            try {
                IntentFilter f = new IntentFilter();
                f.addAction(android.content.Intent.ACTION_SCREEN_OFF);
                f.addAction(android.content.Intent.ACTION_SCREEN_ON);
                if (Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(screenRx, f, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    registerReceiver(screenRx, f);
                }
            } catch (Throwable ignored) {
            }
            startShakeSensor();
            watchPrefs();
            params();
            startCaptureIfPrivileged();
        }

        /**
         * 壁纸一被系统拉起（开机、切回桌面、重启壁纸进程）就直接开采集：
         * 特权权限是装成系统应用时一次授予、永久有效的，所以这里不需要任何弹窗。
         * 只有「整机混音」通道会自动起，麦克风/录屏仍需用户手动点（那两个要现场授权）。
         */
        /**
         * 壁纸一被系统拉起（开机、切回桌面、壁纸进程重建）就尝试开采集，全自动的入口。
         *
         * <pre>
         *   src=3 本地音乐 → LocalEngine.start()，不需要任何权限，一定能起
         *   src=0 整机混音 → 有 CAPTURE_AUDIO_OUTPUT 才起（模块用户在开机时就能出声）
         *   src=1 麦克风   → 有 RECORD_AUDIO 就试；Android 12+ 可能被「后台启动前台服务」拦下，
         *                    拦了不静默失败，状态栏提示「点开一次 App 会自动开始」
         *   src=2 录屏     → 不自动，令牌必须用户现场点共享框
         * </pre>
         */
        private void startCaptureIfPrivileged() {
            try {
                int src = Prefs.src(ReactorWallpaperService.this);
                if (src == 3) {                 // 本地音乐：不需要任何授权，开机就能自己播来驱动壁纸
                    LocalEngine.start(ReactorWallpaperService.this);
                    return;
                } else if (src == 0) {          // 整机混音：要有特权权限
                    if (checkSelfPermission("android.permission.CAPTURE_AUDIO_OUTPUT") != 0) {
                        return;
                    }
                } else if (src == 1 && Build.VERSION.SDK_INT >= 29) {
                    // 麦克风：权限是一次授予永久有效，这里尝试直接起前台服务；
                    // Android 12+ 可能因为「后台启动前台服务」被拦，拦了就提示用户点一次
                    if (checkSelfPermission("android.permission.RECORD_AUDIO") != 0) {
                        return;
                    }
                    if (AudioHub.active) {
                        return;
                    }
                    Intent i = new Intent(ReactorWallpaperService.this, AudioCaptureService.class);
                    i.setAction(AudioCaptureService.ACTION_START);
                    try {
                        startForegroundService(i);
                    } catch (Throwable t) {
                        AudioHub.setStatus("麦克风待启动：点开一次 App 会自动开始");
                    }
                    return;
                } else {
                    return;                     // 录屏要现场授权，交给控制台
                }
                if (AudioHub.active) {
                    return;                     // 已经在采了，别重复起
                }
                Intent i = new Intent(ReactorWallpaperService.this, AudioCaptureService.class);
                i.setAction(AudioCaptureService.ACTION_START);
                startForegroundService(i);
            } catch (Throwable ignored) {
            }
        }

        /** 摇晃联动：加速度计突变就甩一下镜头，只在开关打开时挂传感器。 */
        private void startShakeSensor() {
            try {
                sensorMgr = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
                Sensor acc = sensorMgr == null ? null : sensorMgr.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                if (acc == null) {
                    return;
                }
                shakeListener = new SensorEventListener() {
                    private long lastHit = 0L;

                    @Override
                    public void onSensorChanged(SensorEvent e) {
                        if (!Prefs.funShake(ReactorWallpaperService.this)) {
                            return;
                        }
                        float x = e.values[0], y = e.values[1], z = e.values[2];
                        float g = (float) Math.sqrt(x * x + y * y + z * z) - SensorManager.GRAVITY_EARTH;
                        long now = System.currentTimeMillis();
                        if (Math.abs(g) > 1.8f && now - lastHit > 200L) {
                            lastHit = now;
                            ShakeBus.hits++;
                            ShakeBus.lastMs = now;
                            GlThread t = thread;
                            if (t != null) {
                                t.shake(e.values[0], -e.values[1]);   // 手机右 → 柱阵右滑，手机往上 → 往远滑
                            }
                        }
                    }

                    @Override
                    public void onAccuracyChanged(Sensor sensor, int accuracy) {
                    }
                };
                sensorMgr.registerListener(shakeListener, acc, SensorManager.SENSOR_DELAY_UI);
            } catch (Throwable ignored) {
            }
        }

        @Override
        public void onSurfaceCreated(SurfaceHolder holder) {
            super.onSurfaceCreated(holder);
            startThread(holder);
        }

        @Override
        public void onSurfaceDestroyed(SurfaceHolder holder) {
            stopThread();
            super.onSurfaceDestroyed(holder);
        }

        @Override
        public void onSurfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            super.onSurfaceChanged(holder, format, width, height);
            screenW = Math.max(1, width);
            screenH = Math.max(1, height);
        }

        @Override
        /**
         * 桌面可见才画；进 App、锁屏时暂停 GL 线程（parkNanos 等待），避免后台空转掉电。
         * 注意这里只暂停不销毁，回来时零重建成本。
         */
        public void onVisibilityChanged(boolean v) {
            visible = v;
            GlThread t = thread;
            if (t != null) {
                t.setPaused(!v || screenOff);
            }
        }

        @Override
        /** 桌面左右滑动的进度：转给渲染线程做镜头横移，近处动得多、远处动得少。 */
        public void onOffsetsChanged(float xOffset, float yOffset,
                                     float xOffsetStep, float yOffsetStep,
                                     int xPixelOffset, int yPixelOffset) {
            GlThread t = thread;
            if (t == null) {
                return;
            }
            // 关键：不少桌面（含单页桌面、部分 HyperOS 主题）根本不做滑动，会上报 xOffsetStep=0 且 xOffset=0。
            // 直接拿它算视差会得到一个恒定的 -0.5，镜头被永久推到一边——整个画面偏到右下角、还被裁掉。
            if (xOffsetStep <= 0.001f) {
                t.parallax(0f);
                return;
            }
            t.parallax(xOffset - 0.5f);
        }

        @Override
        /**
         * 两种手势：轻点 = 从落点起涟漪；长按 400ms 不动 = 在针状/方块之间切风格。
         * 移动超过 24px 视为拖动，不算点击（避免滑桌面误触）。
         */
        public void onTouchEvent(MotionEvent e) {
            GlThread t = thread;
            // 网格只接「点击涟漪」：蓄力爆裂、双击切风格、摇晃、安静收拢一律不响应
            if (Prefs.layout(ReactorWallpaperService.this) == 1) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getX();
                        downY = e.getY();
                        moved = false;
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.abs(e.getX() - downX) > 24f || Math.abs(e.getY() - downY) > 24f) {
                            moved = true;
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                        // 涟漪和"点一下弹刺"各开各的：只要有一个开着就接这次点击
                        if (!moved && t != null
                                && (Prefs.gridRipple(ReactorWallpaperService.this)
                                || Prefs.gridTapSpike(ReactorWallpaperService.this))) {
                            boolean ring = Prefs.gridRipple(ReactorWallpaperService.this);
                            t.ripple(e.getX() / Math.max(1f, screenW),
                                    e.getY() / Math.max(1f, screenH), ring);
                        }
                        break;
                    default:
                        break;
                }
                super.onTouchEvent(e);
                return;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downAt = System.currentTimeMillis();
                    downX = e.getX();
                    downY = e.getY();
                    moved = false;
                    charging = false;
                    touch.removeCallbacks(armCharge);
                    // 按住 320ms 还没抬、也没划走，就进入蓄力
                    touch.postDelayed(armCharge, 320L);
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(e.getX() - downX) > 24f || Math.abs(e.getY() - downY) > 24f) {
                        moved = true;
                        if (charging) {
                            charging = false;
                            if (t != null) t.charge(0f);   // 划走视为取消，不炸
                        }
                        touch.removeCallbacks(armCharge);
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    touch.removeCallbacks(armCharge);
                    if (charging) {
                        charging = false;
                        if (t != null) t.blast();          // 松手：向外炸一圈
                        lastTapAt = 0L;                    // 蓄力结束不算一次点击，别误触发双击
                    } else if (!moved) {
                        long now = System.currentTimeMillis();
                        if (now - lastTapAt < 300L) {       // 双击：四种风格挨个轮
                            if (Prefs.funDouble(ReactorWallpaperService.this)) {
                                int next = (Prefs.style(ReactorWallpaperService.this) + 1) % 4;
                                Prefs.setStyle(ReactorWallpaperService.this, next);
                                final String name = STYLE_NAMES[next];
                                touch.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        Toast.makeText(ReactorWallpaperService.this,
                                                "风格：" + name, Toast.LENGTH_SHORT).show();
                                    }
                                });
                            }
                            lastTapAt = 0L;
                        } else {
                            lastTapAt = now;
                            if (Prefs.funRipple(ReactorWallpaperService.this) && t != null) {
                                t.ripple(e.getX() / Math.max(1f, screenW),
                                        e.getY() / Math.max(1f, screenH), true);
                            }
                        }
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    touch.removeCallbacks(armCharge);
                    if (charging) {
                        charging = false;
                        if (t != null) t.charge(0f);
                    }
                    break;
                default:
                    break;
            }
            super.onTouchEvent(e);
        }

        @Override
        public void onDestroy() {
            if (sensorMgr != null && shakeListener != null) {
                try {
                    sensorMgr.unregisterListener(shakeListener);
                } catch (Throwable ignored) {
                }
            }
            try {
                unregisterReceiver(screenRx);
            } catch (Throwable ignored) {
            }
            stopThread();
            super.onDestroy();
        }

        private void startThread(SurfaceHolder holder) {
            stopThread();
            GlThread t = new GlThread(holder, ReactorWallpaperService.this);
            thread = t;
            t.setDemo(demo || isPreview());
            t.setPaused(!visible || screenOff);
            t.start();
        }

        private void stopThread() {
            GlThread t = thread;
            if (t != null) {
                t.quit();
                thread = null;
            }
        }
    }

    private static final class GlThread extends Thread {

        private final SurfaceHolder holder;
        private final ReactorWallpaperService service;

        private volatile boolean running = true;
        private volatile boolean paused = false;

        private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
        private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
        private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
        private EGLConfig eglConfig;

        private Scene scene;
        private volatile boolean demoRun;      // 预览态：喂合成波形
        private String lastBgUri = "\u0000";    // 首发必与任何真实 uri 不同，保证首帧会去加载一次
        private boolean bgLoading = false;
        private volatile float pendingParallax; // 桌面滑动进度，等 scene 建好再补上
        private long startNs;
        private int lastFps = -1;
        private long lastErrLog = 0L;
        private final float[] freeCam = new float[3];

        GlThread(SurfaceHolder holder, ReactorWallpaperService service) {
            this.holder = holder;
            this.service = service;
            setName("rw-gl");
            setPriority(Thread.NORM_PRIORITY + 1);
        }

        void ripple(float nx, float ny, boolean ring) {
            Scene s = scene;
            if (s != null) {
                s.ripple(nx, ny, 0, 0, ring);
            }
        }

        /** 桌面滑动：记下目标值，scene 没建好就先存着。 */
        void parallax(float p) {
            pendingParallax = p;
            Scene s = scene;
            if (s != null) s.setParallax(p);
        }

        void setDemo(boolean v) {
            demoRun = v;
            Scene s = scene;
            if (s != null) s.setDemo(v);
        }

        /** 按住 / 松手：只写目标值，真正的缓动在渲染线程里算，所以这里不会卡 UI。 */
        void charge(float v) {
            Scene s = scene;
            if (s != null) s.chargeTo(v);
        }

        void blast() {
            Scene s = scene;
            if (s != null) s.releaseBlast();
        }

        void shake(float ax, float az) {
            Scene s = scene;
            if (s != null) {
                s.shake(ax, az);
            }
        }

        void setPaused(boolean p) {
            paused = p;
        }

        void quit() {
            running = false;
            interrupt();
        }

        /**
         * GL 线程主循环。三件事按重要性排序：不掉帧、不空转、出错能查。
         *
         * <pre>
         *   暂停 → parkNanos 等待
         *   surface 无效（锁屏/切壁纸过渡） → 跳过绘制，别 makeCurrent/swap 刷错误
         *   读一次 Params → 按屏幕刷新率换 vsync 倍数（120Hz 屏 30fps = interval 4）
         *   draw → swapBuffers → 按 nanoTime 补齐到目标帧间隔（落后就重新对齐，不追帧）
         * </pre>
         * 绘制异常限频 5 秒记一条 Log，历史教训：静默 catch 会让 uStyle 精度这类问题变成「全黑无线索」。
         */
        /**
         * 解码自定义背景图并交给 Scene 上传。解码在独立线程，避免首帧卡住 GL 线程；
         * 只按屏幕量级缩到 2048 长边，既不糊也不至于吃几十 MB。
         */
        private void loadBackground(final String uri) {
            if (bgLoading) {
                return;
            }
            if (uri == null || uri.length() == 0) {
                scene.setBackgroundBitmap(null);
                return;
            }
            bgLoading = true;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    android.graphics.Bitmap bmp = null;
                    try {
                        android.content.ContentResolver cr = service.getContentResolver();
                        android.net.Uri u = android.net.Uri.parse(uri);
                        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                        o.inJustDecodeBounds = true;
                        java.io.InputStream in1 = cr.openInputStream(u);
                        android.graphics.BitmapFactory.decodeStream(in1, null, o);
                        in1.close();
                        int sample = 1;
                        int maxSide = Math.max(o.outWidth, o.outHeight);
                        while (maxSide / sample > 2048) {
                            sample *= 2;
                        }
                        android.graphics.BitmapFactory.Options o2 = new android.graphics.BitmapFactory.Options();
                        o2.inSampleSize = sample;
                        java.io.InputStream in2 = cr.openInputStream(u);
                        bmp = android.graphics.BitmapFactory.decodeStream(in2, null, o2);
                        in2.close();
                    } catch (Throwable ignored) {
                    }
                    if (scene != null) {
                        scene.setBackgroundBitmap(bmp);   // 失败时传 null，自动回落到内置深空底
                    }
                    bgLoading = false;
                }
            }, "rw-bg");
            t.setPriority(Thread.NORM_PRIORITY - 1);
            t.start();
        }

        @Override
        public void run() {
            try {
                if (!initEgl()) {
                    return;
                }
                scene = new Scene();
                scene.init(service);
                scene.setDemo(demoRun);
                scene.setParallax(pendingParallax);
                startNs = System.nanoTime();

                long next = System.nanoTime();
                final float hz = displayHz();
                while (running) {
                    if (paused) {
                        LockSupport.parkNanos(120_000_000L);
                        next = System.nanoTime();
                        continue;
                    }
                    Params pr = service.params();
                    // 调色与背景图属于"参数"而不是"几何"，每帧设一次（内部有变化判定，代价近乎零）
                    scene.setTint(pr.hue, pr.sat);
                    scene.setGradient(pr.gradOn, pr.gaH, pr.gaS, pr.gbH, pr.gbS);
                    scene.setLayout(pr.layout, pr.gridView);
                    scene.setGrid(pr.gCount, pr.gRows, pr.gSize, pr.gWidth, pr.gGap);
                    scene.setGridRing(pr.gRing);
                    scene.setGridDist(pr.gDist);
                    scene.setFill(pr.layout == 1 ? pr.gFill : pr.fill);
                    scene.setSpikeRate(pr.gSpikeRate);
                    scene.setSpikeNear(pr.gSpikeNear);
                    scene.setTapSpike(pr.gTapSpike);
                    scene.setTapSpike(pr.gTapSpike);
                    if (!pr.bgUri.equals(lastBgUri)) {
                        lastBgUri = pr.bgUri;
                        loadBackground(pr.bgUri);
                    }
                    int fps = pr.fps;
                    long frameNs = 1_000_000_000L / fps;
                    if (fps != lastFps) {
                        // 按屏幕刷新率算整倍数：60Hz 屏 30fps → interval 2；
                        // 120Hz 屏 30fps → interval 4（以前一律 1，省电档在 120Hz 上直接失效跑满帧）
                        lastFps = fps;
                        float ratio = hz / fps;
                        int interval = Math.abs(ratio - Math.round(ratio)) < 0.06f
                                ? Math.max(1, Math.round(ratio)) : 0;
                        EGL14.eglSwapInterval(eglDisplay, interval);
                    }

                    // surface 已经销毁（锁屏、切壁纸过渡）就别再 makeCurrent/swap，否则错误循环白烧电
                    if (!holder.getSurface().isValid()) {
                        LockSupport.parkNanos(60_000_000L);
                        next = System.nanoTime();
                        continue;
                    }

                    if (!eglMakeCurrent()) {
                        LockSupport.parkNanos(200_000_000L);
                        next = System.nanoTime();
                        continue;
                    }
                    int w = query(12375);   // EGL_WIDTH
                    int h = query(12374);   // EGL_HEIGHT
                    if (w > 0 && h > 0) {
                        try {
                            freeCam[0] = pr.camD;
                            freeCam[1] = pr.camTheta;
                            freeCam[2] = pr.camY;
                            scene.draw(w, h, (System.nanoTime() - startNs) / 1.0e9f,
                                    pr.sens, pr.ring, pr.count, pr.width, pr.tight,
                                    pr.style, pr.rise, pr.layout == 1 ? pr.gRingFull : pr.ringFull, pr.view,
                                    freeCam, pr.spin, pr.layout == 1 ? pr.gFun : pr.fun,
                                    pr.rings, pr.size);
                        } catch (RuntimeException e) {
                            // 别再静默吞：黑屏时至少要能在 logcat 里看到原因（限频 5 秒一条）
                            long now = System.currentTimeMillis();
                            if (now - lastErrLog > 5000L) {
                                lastErrLog = now;
                                Log.e("ReactorWall", "draw failed", e);
                            }
                        }
                        EGL14.eglSwapBuffers(eglDisplay, eglSurface);
                    }

                    next += frameNs;
                    long wait = next - System.nanoTime();
                    if (wait > 0) {
                        LockSupport.parkNanos(wait);
                    } else {
                        next = System.nanoTime();   // 落后就重新对齐，不追帧
                    }
                }
            } finally {
                releaseEgl();
            }
        }

        private boolean initEgl() {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                return false;
            }
            int[] ver = new int[2];
            if (!EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) {
                return false;
            }
            EGLConfig[] configs = new EGLConfig[1];
            int[] num = new int[1];
            int[] attrib = {
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_DEPTH_SIZE, 16,
                    EGL14.EGL_RENDERABLE_TYPE, 4,
                    EGL14.EGL_NONE
            };
            if (!EGL14.eglChooseConfig(eglDisplay, attrib, 0, configs, 0, 1, num, 0) || num[0] == 0) {
                return false;
            }
            eglConfig = configs[0];
            eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT,
                    new int[]{12440, 2, EGL14.EGL_NONE}, 0);
            if (eglContext == EGL14.EGL_NO_CONTEXT) {
                return false;
            }
            if (!createSurface()) {
                return false;
            }
            // 垂直同步：让 swap 自己限速
            EGL14.eglSwapInterval(eglDisplay, 1);
            return true;
        }

        private boolean createSurface() {
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, eglSurface);
                eglSurface = EGL14.EGL_NO_SURFACE;
            }
            try {
                eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig,
                        holder.getSurface(), new int[]{EGL14.EGL_NONE}, 0);
            } catch (Throwable t) {
                eglSurface = EGL14.EGL_NO_SURFACE;
            }
            if (eglSurface == EGL14.EGL_NO_SURFACE) {
                return false;
            }
            return eglMakeCurrent();
        }

        private boolean eglMakeCurrent() {
            if (eglDisplay == EGL14.EGL_NO_DISPLAY || eglContext == EGL14.EGL_NO_CONTEXT) {
                return false;
            }
            if (eglSurface == EGL14.EGL_NO_SURFACE && !createSurface()) {
                return false;
            }
            boolean ok = EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext);
            if (!ok) {
                eglSurface = EGL14.EGL_NO_SURFACE;
            }
            return ok;
        }

        /** 屏幕刷新率，用来把帧率档位换算成 vsync 的整倍数；读不到就当 60Hz。 */
        /** 屏幕刷新率（读不到按 60Hz）：只用于把 30/45/60 换算成 vsync 整倍数。 */
        private float displayHz() {
            try {
                android.view.WindowManager wm = (android.view.WindowManager)
                        service.getSystemService(android.content.Context.WINDOW_SERVICE);
                if (wm != null && wm.getDefaultDisplay() != null) {
                    float hz = wm.getDefaultDisplay().getRefreshRate();
                    if (hz > 20f && hz < 240f) {
                        return hz;
                    }
                }
            } catch (Throwable ignored) {
            }
            return 60f;
        }

        private int query(int what) {
            int[] out = new int[1];
            EGL14.eglQuerySurface(eglDisplay, eglSurface, what, out, 0);
            return out[0];
        }

        private void releaseEgl() {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurface);
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext);
                }
                EGL14.eglTerminate(eglDisplay);
            }
            eglSurface = EGL14.EGL_NO_SURFACE;
            eglContext = EGL14.EGL_NO_CONTEXT;
            eglDisplay = EGL14.EGL_NO_DISPLAY;
        }
    }
}