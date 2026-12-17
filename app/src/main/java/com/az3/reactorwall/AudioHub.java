package com.az3.reactorwall;

/**
 * 音频总线：采集线程只往这里写，渲染线程只从这里读。
 * 8 段电平做过平滑（上升快、回落慢），并做重音检测供冲击波使用。
 */
public final class AudioHub {

    public static final int BANDS = 8;

    private static final float[] bands = new float[BANDS];

    public static volatile float level = 0.0f;
    public static volatile float bass = 0.0f;
    public static volatile boolean active = false;
    public static volatile String status = "未连接";
    public static volatile long lastWrite = 0L;
    public static volatile int beatSeq = 0;

    // 跨线程读写的量必须是 volatile，否则 GL 线程可能一直读到旧值（表现为「静音了柱子还挂在高位」）
    private static volatile long lastBeatAt = 0L;
    private static volatile long lastPushAt = 0L;
    private static volatile long quietSince = 0L;
    private static volatile float prevBass = 0.0f;

    /** 音频源代次：换源时自增，旧线程的残写会被丢弃，避免两份源叠加把柱阵打爆。 */
    private static volatile int gen = 0;

    private AudioHub() {
    }

    public static void reset() {
        synchronized (bands) {
            for (int i = 0; i < BANDS; i++) {
                bands[i] = 0.0f;
            }
        }
        level = 0.0f;
        bass = 0.0f;
        beatSeq = 0;
    }

    /** 开启一个新的音频源代次，返回给该源；之后它的写入都带上这个号。 */
    public static int nextGen() {
        synchronized (bands) {
            gen++;
            return gen;
        }
    }

    /**
     * 采集线程每 16ms 调一次。
     * <ul>
     *   <li>上升：一阶低通 0.65，跟手；下降：按 dt 幂函数 x^dt，1 秒掉到 5%，像自然余音；</li>
     *   <li>之所以按时间不按帧数：采集线程被降频或卡顿时，柱子不会挂在半空；</li>
     *   <li>重音检测只看低频（bass 相对上次上涨 &gt; 0.09 且 &gt; 0.2，间隔 &gt; 220ms），驱动冲击波。</li>
     * </ul>
     */
    public static void push(float[] src, float lv) {
        push(src, lv, gen);
    }

    /** 带代次校验的写入：不是当前代次的源直接丢弃。 */
    public static void push(float[] src, float lv, int g) {
        if (g != gen) {
            return;
        }
        long now = System.currentTimeMillis();
        // 回落按真实时间算，不按帧数：采集线程被降频或卡一下也不会把柱子挂在半空
        float dt = lastPushAt == 0L ? 0.02f : Math.min(0.25f, (now - lastPushAt) / 1000.0f);
        lastPushAt = now;
        float fall = (float) Math.pow(0.05, dt / 1.00);   // 1.0s 掉到 5%，听感上像自然余音
        synchronized (bands) {
            for (int i = 0; i < BANDS; i++) {
                float v = Math.max(0.0f, Math.min(1.0f, src[i]));
                bands[i] = v > bands[i] ? bands[i] + (v - bands[i]) * 0.65f : bands[i] * fall;
            }
        }
        level = lv;
        bass = src[0] * 0.6f + src[1] * 0.4f;
        // 只标记，不硬清零：硬清零会让整盘在一帧内砸下来
        if (lv < 0.015f) {
            if (quietSince == 0L) {
                quietSince = now;
            }
        } else {
            quietSince = 0L;
        }
        lastWrite = now;
        if (bass - prevBass > 0.09f && bass > 0.2f && now - lastBeatAt > 220L) {
            lastBeatAt = now;
            beatSeq++;
        }
        prevBass = bass;
    }

    public static void setStatus(String s) {
        status = s;
    }

    /** 无分配版本：把当前 8 段拷进调用方给的数组。 */
    public static void snapshotInto(float[] dst) {
        synchronized (bands) {
            System.arraycopy(bands, 0, dst, 0, Math.min(BANDS, dst.length));
        }
    }

    /** 断流或长时间静音，渲染端应该回落到贴地状态。 */
    /** 连续 1.2 秒能量极低 → 渲染端回落到贴地呼吸态。 */
    public static boolean isQuiet() {
        return quietSince != 0L && System.currentTimeMillis() - quietSince > 1200L;
    }

    /** 800ms 没有新数据 → 认为断流（服务被杀、切通道中），渲染端进静音态。 */
    public static boolean isStale() {
        return lastWrite == 0L || System.currentTimeMillis() - lastWrite > 800L;
    }
}