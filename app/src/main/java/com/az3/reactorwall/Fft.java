package com.az3.reactorwall;

/** 1024 点基二 FFT + Hann 窗，输出 8 段对数频段能量（0..1）。频段边界按 40Hz·(hi/40)^(i/8) 取。 */
final class Fft {

    static final int N = 1024;
    private static final float BIN_HZ = 44100.0f / N;   // 43.066 Hz
    private static final int BANDS = 8;

    private final float[] re = new float[N];
    private final float[] im = new float[N];
    private final float[] win = new float[N];
    private final int[] rev = new int[N];
    private final int[] bandStart = new int[BANDS];
    private final int[] bandEnd = new int[BANDS];
    private final float[] peakDb = new float[BANDS];
    private final boolean[] agcInit = new boolean[BANDS];

    private boolean agc = false;
    private float gateDb = -48f;
    private float agcFloorDb = -70f;
    private float agcRangeDb = 36f;
    private boolean micMode = false;
    private float micGate = -66f;
    private float micSpan = 30f;

    Fft() {
        for (int i = 0; i < N; i++) {
            win[i] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / (N - 1)));
        }
        // 位反转表：N 是 2 的幂，直接把每个下标的比特倒过来
        int bits = Integer.numberOfTrailingZeros(N);
        for (int i = 0; i < N; i++) {
            int r = 0;
            for (int b = 0; b < bits; b++) {
                if (((1 << b) & i) != 0) {
                    r |= 1 << ((bits - 1) - b);
                }
            }
            rev[i] = r;
        }
        setRange(14000.0);
    }

    /** 设置 8 段覆盖的上限频率（40Hz~hi），对数均分，并换算成 bin 边界，每段至少 1 个 bin。 */
    void setRange(double hi) {
        double clamped = Math.max(1500.0, Math.min(16000.0, hi));
        double spread = clamped / 40.0;
        for (int i = 0; i < BANDS; i++) {
            double lo = 40.0 * Math.pow(spread, i / 8.0);
            double hif = 40.0 * Math.pow(spread, (i + 1) / 8.0);
            int s = (int) Math.floor(lo / BIN_HZ);
            int e = (int) Math.ceil(hif / BIN_HZ);
            s = Math.max(1, s);
            e = Math.min(N / 2, Math.max(s + 1, e));
            bandStart[i] = s;
            bandEnd[i] = e;
        }
    }

    /** 分段自动增益开关：每段按自己的历史峰值归一。关掉时走绝对分贝映射。 */
    void setAgc(boolean on) {
        agc = on;
    }

    /**
     * 麦克风三档灵敏度：0 低（-55dB/24dB）、1 中（-66/30）、2 高（-78/34）。
     * 改的是「绝对分贝起点 + 动态范围」而不是乘系数——乘系数会把底噪一起放大。
     *
     * <p><b>副作用，调用顺序敏感</b>：本方法会把 agc 置为 false。
     * 「先 setAgc(true) 再 setMicLevel(x)」的最终状态是 AGC 关闭；
     * 需要 AGC 必须在 setMicLevel 之后调用 {@link #setAgc(boolean)}。</p>
     */
    void setMicLevel(int lvl) {
        micMode = true;
        agc = false;
        if (lvl <= 0) {
            micGate = -55f;
            micSpan = 24f;
        } else if (lvl >= 2) {
            micGate = -78f;
            micSpan = 34f;
        } else {
            micGate = -66f;
            micSpan = 30f;
        }
    }

    /**
     * 主入口：加窗 → 1024 点 FFT → 每段幅度均值 → dB → 归一化到 0..1。
     *
     * @param pcm 16bit 单声道样本，长度须 ≥ len。本方法<b>不做</b> pcm.length 兜底：
     *            len 大于 pcm.length 时与优化前一致地抛 ArrayIndexOutOfBoundsException
     * @param len 有效样本数，超过 N 时只取前 N 个
     * @param out 输出数组，长度必须 ≥ 8；本方法不校验、不扩容
     */
    void analyze(short[] pcm, int len, float[] out) {
        final int n = Math.min(len, N);

        // 去直流：整机混音/录屏常带固定偏置，不去掉会在 bin0/1 留一条永不衰减的能量
        float mean = 0.0f;
        for (int i = 0; i < n; i++) {
            mean += pcm[i];
        }
        if (n > 0) {
            mean /= n * 32768.0f;
        }

        // 加窗 + 位反转 + 清零虚部合成一趟：rev 是自逆置换，
        // 直接写 re[rev[i]] 与「先写 re[i] 再整体重排」等价，省掉两个临时数组和两次 arraycopy
        for (int i = 0; i < N; i++) {
            float v = i < n ? pcm[i] / 32768.0f - mean : 0.0f;
            int d = rev[i];
            re[d] = v * win[i];
            im[d] = 0.0f;
        }

        for (int size = 2; size <= N; size <<= 1) {
            final int half = size >> 1;
            double ang = -2.0 * Math.PI / size;
            float wc = (float) Math.cos(ang);
            float ws = (float) Math.sin(ang);
            for (int start = 0; start < N; start += size) {
                float cr = 1.0f, ci = 0.0f;
                for (int k = 0; k < half; k++) {
                    int a = start + k;
                    int b = a + half;
                    float tr = re[b] * cr - im[b] * ci;
                    float ti = re[b] * ci + im[b] * cr;
                    re[b] = re[a] - tr;
                    im[b] = im[a] - ti;
                    re[a] += tr;
                    im[a] += ti;
                    float ncr = cr * wc - ci * ws;
                    ci = ci * wc + cr * ws;
                    cr = ncr;
                }
            }
        }

        for (int i = 0; i < BANDS; i++) {
            final int s = bandStart[i];
            final int e = bandEnd[i];
            // setRange 已保证 e ≥ s+1，此处 max 不可达；保留是为了 setRange 将来放宽时不出现除零
            final int cnt = Math.max(1, e - s);
            double sum = 0.0;
            for (int k = s; k < e; k++) {
                sum += re[k] * re[k] + im[k] * im[k];
            }
            // 折回 0..1 量纲（除 N、乘 2 抵消 Hann 相干增益），否则分贝虚高约 48dB
            double rms = Math.sqrt(sum / cnt);
            double amp = rms * (2.0 / N);
            double db = 20.0 * Math.log10(amp + 1.0e-9);

            if (micMode) {
                double rel = (db - micGate) / micSpan;
                if (rel < 0.0) rel = 0.0;
                if (rel > 1.0) rel = 1.0;
                out[i] = (float) Math.pow(rel, 0.85);
                continue;
            }
            if (agc) {
                if (!agcInit[i]) {
                    peakDb[i] = (float) db - 18.0f;
                    agcInit[i] = true;
                }
                // 每次调用回落 0.05dB；采集线程约 16ms 一帧，实际约 3dB/秒（30fps 下才是 1.5dB/秒）
                peakDb[i] = (float) Math.max(db, peakDb[i] - 0.05);
                if (db < agcFloorDb) {
                    out[i] = 0.0f;
                    continue;
                }
                double rel = 1.0 + (db - peakDb[i]) / agcRangeDb;
                if (rel < 0.0) rel = 0.0;
                if (rel > 1.0) rel = 1.0;
                out[i] = (float) Math.pow(rel, 0.85);
                continue;
            }
            if (db < gateDb) {
                out[i] = 0.0f;
                continue;
            }
            double norm = (db + 55.0) / 55.0;
            if (norm < 0.0) norm = 0.0;
            if (norm > 1.0) norm = 1.0;
            out[i] = (float) Math.pow(norm, 1.35);
        }
    }
}
