package com.az3.reactorwall;

/**
 * 微基准：同一份输入比较 {@link FftRef} 与 {@link Fft} 的单帧耗时。
 * 只跑 main()，不参与打包；用来发现"小数组赚、大数组亏"这类优化反转。
 */
public final class FftBench {

    private static final int WARMUP = 3000;
    private static final int ROUNDS = 20000;
    private static final int CHUNKS = 10;      // 分块计时取最小值：均值会被偶发调度抖动带偏

    public static void main(String[] args) {
        short[] pcm = new short[Fft.N];
        float[] out = new float[8];
        for (int i = 0; i < pcm.length; i++) pcm[i] = (short) (Math.sin(i * 0.07) * 9000);

        FftRef ref = new FftRef();
        Fft now = new Fft();
        ref.setAgc(true);
        now.setAgc(true);

        for (int w = 0; w < WARMUP; w++) {
            ref.analyze(pcm, pcm.length, out);
            now.analyze(pcm, pcm.length, out);
        }
        double[] r = measure(ref, pcm, out);
        double[] n = measure(now, pcm, out);
        System.out.printf("ref min %.0f / mean %.0f ns/frame%n", r[0], r[1]);
        System.out.printf("now min %.0f / mean %.0f ns/frame%n", n[0], n[1]);
        System.out.printf("speedup(min) %.2fx, speedup(mean) %.2fx%n", r[0] / n[0], r[1] / n[1]);
    }

    /** 返回 {每帧最小值, 每帧均值}：分块计时，最小块最接近"无干扰"的真实成本。 */
    private static double[] measure(FftRef ref, short[] pcm, float[] out) {
        return measure0(ref, null, pcm, out);
    }

    private static double[] measure(Fft now, short[] pcm, float[] out) {
        return measure0(null, now, pcm, out);
    }

    private static double[] measure0(FftRef ref, Fft now, short[] pcm, float[] out) {
        int perChunk = ROUNDS / CHUNKS;
        long best = Long.MAX_VALUE;
        long total = 0L;
        for (int c = 0; c < CHUNKS; c++) {
            long t0 = System.nanoTime();
            for (int i = 0; i < perChunk; i++) {
                if (now != null) now.analyze(pcm, pcm.length, out);
                else ref.analyze(pcm, pcm.length, out);
            }
            long dt = System.nanoTime() - t0;
            if (dt < best) best = dt;
            total += dt;
        }
        return new double[]{best / (double) perChunk, total / (double) (perChunk * CHUNKS)};
    }
}
