package com.az3.reactorwall;

/**
 * 优化前 Fft 的逐字副本，仅用于回归对比（golden reference），不参与 APK 打包。
 * 任何对 Fft 的改动都必须在这里的对照下逐位一致，否则说明行为变了。
 */

/**
 * 1024 点定点 FFT：Hann 窗 + 基二蝶形，输出 8 个对数频段能量（0..1）。
 * 频段边界按 40Hz * 350^(i/8) 取，覆盖约 40Hz ~ 14kHz。
 */
final class FftRef {

    static final int N = 1024;
    private static final float BIN_HZ = 44100.0f / N;   // 43.066 Hz

    private final float[] re = new float[N];
    private final float[] im = new float[N];
    private final float[] win = new float[N];
    private final int[] rev = new int[N];
    private final int[] bandStart = new int[8];
    private final int[] bandEnd = new int[8];
    private final float[] peakDb = new float[8];
    private final boolean[] agcInit = new boolean[8];
    private double hiHz = 14000.0;
    private boolean agc = false;
    private float gateDb = -48f;        // 低于这个分贝当没声
    private float agcFloorDb = -70f;    // AGC 模式下的绝对地板
    private float agcRangeDb = 36f;     // 比本段峰值低多少 dB 归零
    private boolean micMode = false;    // 麦克风通道：走绝对分贝映射，不走 AGC
    private float micGate = -66f;
    private float micSpan = 30f;
    private final float[] tmpRe = new float[N];
    private final float[] tmpIm = new float[N];

    FftRef() {
        for (int i = 0; i < N; i++) {
            win[i] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / (N - 1)));
        }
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

    /** 改 8 段覆盖的频宽：40Hz ~ hiHz，对数均分。 */
    /**
     * 设置 8 段覆盖的上限频率：40Hz ~ hiHz 之间对数均分（40·350^(i/8) 这套边界）。
     * 收窄到 5.2kHz 时低频格子更宽、鼓点更明显；全频 14kHz 时高频也有反应。
     * 边界用 floor/ceil 换成 FFT bin，并保证每段至少 1 个 bin。
     */
    void setRange(double hi) {
        hiHz = Math.max(1500.0, Math.min(16000.0, hi));
        double spread = hiHz / 40.0;
        for (int i = 0; i < 8; i++) {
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

    /** 分段自动增益：每段按自己的历史峰值归一，普通流行歌也能把外圈顶起来。 */
    void setAgc(boolean on) {
        agc = on;
    }

    /**
     * 麦克风灵敏度三档。麦克风不做 AGC（那玩意会把十米外的电视也拉满），
     * 改成分贝绝对值映射：低于 gate 就是 0，gate+span 到顶。
     * 实测手机麦克风：30cm 说话 ≈ -45dB，屋里底噪 ≈ -75dB，十米外电视 ≈ -70dB。
     */
    /**
     * 麦克风三档灵敏度：0 低（只认 1 米内）、1 中（默认）、2 高（十米外的电视也能带动）。
     * 改的是「绝对分贝起点 + 动态范围」，不是乘系数——乘系数会把噪声一起放大。
     */
    void setMicLevel(int lvl) {
        micMode = true;
        agc = false;
        if (lvl <= 0) {          // 低：只认近处说话/拍手
            micGate = -55f;
            micSpan = 24f;
        } else if (lvl >= 2) {   // 高：十米外的电视也收
            micGate = -78f;
            micSpan = 34f;
        } else {                 // 中
            micGate = -66f;
            micSpan = 30f;
        }
    }

    /**
     * 主入口：加 Hann 窗 → 1024 点基二 FFT → 每段取幅度均值 → 转 dB → 归一化到 0..1。
     *
     * <p>两种映射模式：</p>
     * <ul>
     *   <li>AGC（整机混音/本地音乐）：每段维护自己的峰值 peakDb，比峰值低 36dB 归零，
     *       所以安静的段落也能被拉起来；</li>
     *   <li>麦克风：走绝对分贝（默认 -66dB 起、30dB 跨度），三档分别 -55/24、-66/30、-78/34，
     *       故意不做 AGC，否则会把空调底噪一直放大。</li>
     * </ul>
     * 低于 gateDb（默认 -48）直接当静音，避免直流偏置让 bin0/bin1 永远有能量、柱子卡高位。
     */
    void analyze(short[] pcm, int len, float[] out) {
        int n = Math.min(len, N);
        // 先去直流：整机混音/录屏通路常带一个固定偏置，
        // 不去掉的话它会在 bin0/1 留下一条永不衰减的能量，柱子就永远落不回地面。
        float mean = 0.0f;
        for (int i = 0; i < n; i++) {
            mean += pcm[i];
        }
        if (n > 0) {
            mean /= n * 32768.0f;
        }
        for (int i = 0; i < N; i++) {
            float v = i < n ? pcm[i] / 32768.0f - mean : 0.0f;
            re[i] = v * win[i];
            im[i] = 0.0f;
        }
        for (int i = 0; i < N; i++) {
            tmpRe[i] = re[rev[i]];
            tmpIm[i] = im[rev[i]];
        }
        System.arraycopy(tmpRe, 0, re, 0, N);
        System.arraycopy(tmpIm, 0, im, 0, N);

        for (int size = 2; size <= N; size <<= 1) {
            int half = size >> 1;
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

        for (int i = 0; i < 8; i++) {
            double sum = 0.0;
            int cnt = 0;
            for (int k = bandStart[i]; k < bandEnd[i]; k++) {
                sum += re[k] * re[k] + im[k] * im[k];
                cnt++;
            }
            // 先把幅度折回 0..1 量纲（除以 N、乘 2 抵消 Hann 的相干增益），
            // 否则分贝值虚高约 48dB，连底噪都被算成 0.3，柱子抬起来就落不下去。
            double rms = Math.sqrt(sum / Math.max(1, cnt));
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
                // 每段按自己的历史峰值归一：普通音乐也能把最外圈顶起来
                if (!agcInit[i]) {
                    peakDb[i] = (float) db - 18.0f;
                    agcInit[i] = true;
                }
                peakDb[i] = (float) Math.max(db, peakDb[i] - 0.05);   // 峰值每秒回落约 1.5dB
                if (db < agcFloorDb) {
                    out[i] = 0.0f;
                    continue;
                }
                double rel = 1.0 + (db - peakDb[i]) / agcRangeDb;            // 比本段峰值低 36dB 就归零
                if (rel < 0.0) rel = 0.0;
                if (rel > 1.0) rel = 1.0;
                out[i] = (float) Math.pow(rel, 0.85);
                continue;
            }
            if (db < gateDb) {                                     // -48dB 以下当没声
                out[i] = 0.0f;
                continue;
            }
            double norm = (db + 55.0) / 55.0;                      // -55dB -> 0，0dBFS -> 1
            if (norm < 0.0) norm = 0.0;
            if (norm > 1.0) norm = 1.0;
            out[i] = (float) Math.pow(norm, 1.35);
        }
    }
}