package com.az3.reactorwall;

import java.lang.management.ManagementFactory;
import java.util.Random;

/**
 * Fft 的运行时证据：每帧分配量与长跑堆占用。
 *
 * <p>为什么需要它：`FftBench` 只测速度，删掉 `tmpRe/tmpIm` 的收益是"少产生垃圾"，
 * 这一点在 ns/帧上看不出来，必须直接量分配字节数和堆增长。
 *
 * <p>测量手段只有 JDK 自带的 {@code ThreadMXBean.getThreadAllocatedBytes}，
 * 精度到字节、不受 GC 时机影响，比截图看堆曲线更硬。
 * 本程序不依赖 Android，可在主机 JVM 跑；采样率按采集线程实测 16ms 一帧取 62.5 fps 折算。
 *
 * <p><b>本类只测每帧分配量，不测常驻内存。</b>
 * 常驻内存的变化（例如删除实例字段、加缓存）用本类测不出来——
 * 那类改动必须另行用 {@code dumpsys meminfo} 或堆快照前后对比，
 * 否则看到 "0 B/帧" 会误以为"没有内存收益"。
 *
 * <p>注意：这是 <b>Java 堆层</b>的证据，不能代替真机上 {@code dumpsys meminfo} 的整进程 RSS 观测。
 */
public final class FftSoak {

    private static final int FRAMES = 2000;      // 统计分配量的帧数
    private static final double FPS = 62.5;      // 采集线程 sleepQuiet(16ms)

    public static void main(String[] args) throws Exception {
        short[] pcm = new short[1024];
        Random rnd = new Random(2024L);
        for (int i = 0; i < pcm.length; i++) pcm[i] = (short) (rnd.nextGaussian() * 6000);
        float[] out = new float[8];

        com.sun.management.ThreadMXBean mx =
                (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!mx.isThreadAllocatedMemorySupported()) {
            System.out.println("本 JVM 不支持分配量统计，跳过");
            return;
        }
        long tid = Thread.currentThread().getId();

        FftRef ref = new FftRef();
        Fft now = new Fft();
        for (int i = 0; i < 500; i++) { ref.analyze(pcm, pcm.length, out); now.analyze(pcm, pcm.length, out); }

        long a0 = mx.getThreadAllocatedBytes(tid);
        for (int i = 0; i < FRAMES; i++) ref.analyze(pcm, pcm.length, out);
        long a1 = mx.getThreadAllocatedBytes(tid);
        for (int i = 0; i < FRAMES; i++) now.analyze(pcm, pcm.length, out);
        long a2 = mx.getThreadAllocatedBytes(tid);

        double refPer = (a1 - a0) / (double) FRAMES;
        double nowPer = (a2 - a1) / (double) FRAMES;
        System.out.printf("每帧分配: 优化前 %.0f B, 优化后 %.0f B, 每帧省 %.0f B%n", refPer, nowPer, refPer - nowPer);
        System.out.printf("折算每秒垃圾: 优化前 %.1f MB/s, 优化后 %.2f MB/s (%.0f fps)%n",
                refPer * FPS / 1048576.0, nowPer * FPS / 1048576.0, FPS);

        // 长跑：不做任何 GC 干预，看单位帧数内堆自然增长与 GC 次数
        com.sun.management.GarbageCollectorMXBean gc = null;
        for (java.lang.management.GarbageCollectorMXBean g : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (g instanceof com.sun.management.GarbageCollectorMXBean) { gc = (com.sun.management.GarbageCollectorMXBean) g; break; }
        }
        soak("优化前", ref, pcm, out, gc);
        soak("优化后", now, pcm, out, gc);
    }

    private static void soak(String tag, Object impl, short[] pcm, float[] out,
                             com.sun.management.GarbageCollectorMXBean gc) {
        Runtime rt = Runtime.getRuntime();
        System.gc();
        long heap0 = rt.totalMemory() - rt.freeMemory();
        long gc0 = gc == null ? -1 : gc.getCollectionCount();
        int frames = 200000;  // ≈ 53 分钟真实播放（62.5fps），覆盖一次屏保级长跑
        for (int i = 0; i < frames; i++) {
            if (impl instanceof FftRef) ((FftRef) impl).analyze(pcm, pcm.length, out);
            else ((Fft) impl).analyze(pcm, pcm.length, out);
        }
        long heap1 = rt.totalMemory() - rt.freeMemory();
        long gc1 = gc == null ? -1 : gc.getCollectionCount();
        System.out.printf("%s 长跑 %d 帧(≈%.0f 分钟): 堆 %.1f MB -> %.1f MB (%+.1f MB), GC 次数 +%d%n",
                tag, frames, frames / FPS / 60.0, heap0 / 1048576.0, heap1 / 1048576.0,
                (heap1 - heap0) / 1048576.0, gc0 < 0 ? -1 : gc1 - gc0);
    }
}
