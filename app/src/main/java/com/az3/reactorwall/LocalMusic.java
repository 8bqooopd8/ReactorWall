package com.az3.reactorwall;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 本地音乐通道：把用户选的一批音频文件依次解码成 PCM，直接喂给频谱。
 * 不走 REMOTE_SUBMIX、不抢扬声器，所以「静音只让壁纸跳」和「同时外放」都能做到。
 * 支持多首：放完自动下一首，最后一首放完回到第一首，一直循环。
 */
final class LocalMusic {

    interface Sink {
        void onPcm(short[] chunk);

        void onStatus(String text);
    }

    private final Context ctx;
    private final List<Uri> list;
    private final boolean audible;
    private final Sink sink;

    private volatile boolean running = true;
    private volatile boolean paused = false;
    private volatile boolean skip = false;
    private volatile int index = 0;

    private Thread thread;
    private AudioTrack track;
    private int trackRate;
    private int trackChans;

    LocalMusic(Context c, List<Uri> list, boolean audible, Sink sink) {
        this.ctx = c;
        this.list = new ArrayList<Uri>(list);
        this.audible = audible;
        this.sink = sink;
    }

    int size() {
        return list.size();
    }

    int index() {
        return index;
    }

    void start() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                outer();
            }
        }, "rw-local");
        t.setPriority(Thread.MAX_PRIORITY - 2);
        thread = t;
        t.start();
    }

    void stop() {
        running = false;
        Thread t = thread;
        if (t != null) {
            try {
                t.interrupt();
            } catch (Throwable ignored) {
            }
        }
        releaseTrack();
    }

    void setPaused(boolean p) {
        paused = p;
        try {
            if (track != null) {
                if (p) {
                    track.pause();
                } else {
                    track.play();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 下一首：立即跳到下一首。 */
    void next() {
        if (list.isEmpty()) {
            return;
        }
        index = (index + 1) % list.size();
        skip = true;
    }

    void prev() {
        if (list.isEmpty()) {
            return;
        }
        index = (index - 1 + list.size()) % list.size();
        skip = true;
    }

    /**
     * 播放列表主循环：一首放完就 index+1（末首回到 0），
     * 若是用户点了上一首/下一首（skip 标记），index 已经挪好，这里只清标记。
     */
    private void outer() {
        if (list.isEmpty()) {
            sink.onStatus("本地音乐：播放列表是空的");
            return;
        }
        while (running) {
            Uri u = list.get(Math.abs(index) % list.size());
            playOne(u);
            if (!running) {
                break;
            }
            if (skip) {
                skip = false;                  // next()/prev() 已经把 index 挪好了
            } else {
                index = (index + 1) % list.size();   // 自然放完 → 下一首
            }
        }
    }

    /**
     * 解一首：MediaExtractor 拆轨 → MediaCodec 同步解码 → PCM16 每块交给 sink。
     * <ul>
     *   <li>外放时同一份 PCM 同时 write 到 AudioTrack，所以「静音驱动壁纸」和「边听边跳」只差一个开关；</li>
     *   <li>每首歌重新读采样率/声道，混 44.1k 与 48k 不会变调；</li>
     *   <li>EOS 到来时再补一帧 lastChunk，避免结尾能量突然掉到底。</li>
     * </ul>
     */
    private void playOne(Uri uri) {
        MediaExtractor ex = null;
        MediaCodec dec = null;
        try {
            ex = new MediaExtractor();
            ex.setDataSource(ctx, uri, null);

            int trackIdx = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    trackIdx = i;
                    fmt = f;
                    break;
                }
            }
            if (trackIdx < 0 || fmt == null) {
                sink.onStatus(where() + " 没有音频轨，跳过");
                return;
            }
            ex.selectTrack(trackIdx);

            String mime = fmt.getString(MediaFormat.KEY_MIME);
            dec = MediaCodec.createDecoderByType(mime);
            dec.configure(fmt, null, null, 0);
            dec.start();

            int rate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int chans = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            openTrackIfNeeded(rate, Math.max(1, chans));
            sink.onStatus(where() + (audible ? " · 同时外放" : " · 仅驱动壁纸（外放关）"));

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            short[] lastChunk = null;

            while (running && !skip) {
                if (paused) {
                    try {
                        Thread.sleep(60L);
                    } catch (InterruptedException ignored) {
                    }
                    continue;
                }

                if (!inputDone) {
                    int inIdx = dec.dequeueInputBuffer(10000L);
                    if (inIdx >= 0) {
                        ByteBuffer in = dec.getInputBuffer(inIdx);
                        int size = in == null ? -1 : ex.readSampleData(in, 0);
                        if (size < 0) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            dec.queueInputBuffer(inIdx, 0, size, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }

                int outIdx = dec.dequeueOutputBuffer(info, 10000L);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = dec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        int nr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        if (audible && nr != rate) {
                            rate = nr;
                            openTrackIfNeeded(rate, Math.max(1, chans));
                        }
                    }
                } else if (outIdx >= 0) {
                    ByteBuffer out = dec.getOutputBuffer(outIdx);
                    if (out != null && info.size > 0) {
                        out.position(info.offset);
                        out.limit(info.offset + info.size);
                        short[] pcm = toPcm16(out, info.size);
                        if (pcm.length > 0) {
                            lastChunk = pcm;
                            sink.onPcm(pcm);
                            if (audible && track != null) {
                                try {
                                    track.write(pcm, 0, pcm.length);
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }
                    dec.releaseOutputBuffer(outIdx, false);
                }

                if (inputDone && outIdx < 0) {
                    if (lastChunk != null) {
                        sink.onPcm(lastChunk);     // 收个尾
                    }
                    return;                        // 这首放完，外层换下一首
                }
            }
        } catch (Throwable t) {
            sink.onStatus(where() + " 解码失败：" + t.getClass().getSimpleName());
        } finally {
            try {
                if (dec != null) {
                    dec.stop();
                    dec.release();
                }
            } catch (Throwable ignored) {
            }
            try {
                if (ex != null) {
                    ex.release();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private String where() {
        return "第 " + (index + 1) + "/" + list.size() + " 首";
    }

    private void openTrackIfNeeded(int rate, int chans) {
        if (!audible) {
            return;
        }
        if (track != null && rate == trackRate && chans == trackChans) {
            try {
                track.play();
            } catch (Throwable ignored) {
            }
            return;
        }
        releaseTrack();
        try {
            int mask = chans >= 2 ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
            int min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT);
            AudioTrack t = new AudioTrack(
                    new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                    new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(mask)
                            .build(),
                    Math.max(min * 4, 65536),
                    AudioTrack.MODE_STREAM,
                    AudioManager.AUDIO_SESSION_ID_GENERATE);
            if (t.getState() == AudioTrack.STATE_INITIALIZED) {
                t.play();
                track = t;
                trackRate = rate;
                trackChans = chans;
            } else {
                t.release();
            }
        } catch (Throwable ignored) {
        }
    }

    private void releaseTrack() {
        try {
            if (track != null) {
                track.pause();
                track.flush();
                track.release();
            }
        } catch (Throwable ignored) {
        }
        track = null;
    }

    /** 解码输出统一转小端 16bit：MediaCodec 一般给 PCM16，个别编码器给 float，这里按字节宽度兜住。 */
    private static short[] toPcm16(ByteBuffer buf, int bytes) {
        buf.order(ByteOrder.LITTLE_ENDIAN);
        int n = bytes / 2;
        short[] out = new short[n];
        buf.asShortBuffer().get(out, 0, n);
        return out;
    }

    /** 简单队列：满就丢最旧的，绝不把解码线程堵死。 */
    static final class Queue implements Sink {
        final LinkedBlockingQueue<short[]> q = new LinkedBlockingQueue<short[]>();
        private static final int MAX = 24;
        private String status = "";

        @Override
        public void onPcm(short[] chunk) {
            while (q.size() >= MAX) {
                q.poll();
            }
            q.offer(chunk);
        }

        @Override
        public void onStatus(String text) {
            status = text;
            if (AudioHub.active) {
                AudioHub.setStatus(text);
            }
        }

        void clear() {
            q.clear();
        }
    }
}