package com.az3.reactorwall;

import android.content.Context;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;

/**
 * 本地音乐的统一入口：壁纸服务、控制台都从这里起，保证全进程只有一份在播。
 * 之所以不走 Service：Android 12 起后台 startForegroundService 会被拦，
 * 而壁纸服务本来就在前台，直接在它里面解码最省事，开机也能自起。
 */
final class LocalEngine {

    private static LocalMusic music;
    private static final Object LOCK = new Object();

    private LocalEngine() {
    }

    static LocalMusic get() {
        return music;
    }

    /** 按当前设置启动；已经在播就直接返回。返回 false 表示没文件或起不来。 */
    /**
     * 起播（幂等）：已在播直接返回 true。
     * 起之前先给 AudioCaptureService 发 ACTION_STOP —— 单一音频源原则，
     * 否则「本地音乐 + 麦克风」两份 FFT 会同时写 AudioHub，频谱叠加直接打满。
     * 每份源都拿一个 {@link AudioHub#nextGen()}，换代后旧线程的写入会被丢弃。
     */
    static boolean start(Context c) {
        synchronized (LOCK) {
            if (music != null) {
                return true;
            }
            List<String> list = Prefs.localList(c);
            if (list.isEmpty()) {
                return false;
            }
            List<Uri> uris = new ArrayList<Uri>();
            for (String one : list) {
                uris.add(Uri.parse(one));
            }
            // 单一音频源：本地音乐起来之前，把采集 Service 停掉，免得两份 FFT 同时写 AudioHub
            try {
                android.content.Intent stop = new android.content.Intent(c, AudioCaptureService.class);
                stop.setAction(AudioCaptureService.ACTION_STOP);
                c.startService(stop);
            } catch (Throwable ignored) {
            }

            final int gen = AudioHub.nextGen();
            final Fft fft = new Fft();
            fft.setAgc(true);
            fft.setRange(14000.0);

            // 复用同一个输出数组：AudioHub.push 只读 src 的值，不持有引用
            final float[] bands = new float[8];
            LocalMusic m = new LocalMusic(c, uris, Prefs.echoLocal(c), new LocalMusic.Sink() {
                @Override
                public void onPcm(short[] chunk) {
                    fft.analyze(chunk, chunk.length, bands);
                    float sum = 0f;
                    for (int i = 0; i < 8; i++) {
                        sum += bands[i];
                    }
                    AudioHub.push(bands, Math.min(1f, sum / 8f), gen);
                }

                @Override
                public void onStatus(String text) {
                    AudioHub.setStatus(text);
                }
            });
            music = m;
            AudioHub.active = true;
            m.start();
            return true;
        }
    }

    static void stop() {
        synchronized (LOCK) {
            if (music != null) {
                try {
                    music.stop();
                } catch (Throwable ignored) {
                }
            }
            music = null;
            AudioHub.active = false;
            AudioHub.reset();
        }
    }

    static void next() {
        LocalMusic m = music;
        if (m != null) {
            m.next();
        }
    }

    static void prev() {
        LocalMusic m = music;
        if (m != null) {
            m.prev();
        }
    }
}