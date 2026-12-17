package com.az3.reactorwall;

import java.util.Random;

/**
 * Fft 的黄金对照测试：固定种子随机输入，与 {@link FftRef} 逐位比较。
 * 无第三方依赖，main() 直接跑；退出码非 0 表示行为已改变。
 *
 * <p><b>这只证明"行为不变"，不证明"行为正确"。</b>
 * 将来如果有意修改业务逻辑（AGC 参数、频段公式、门限），必须<b>先改 FftRef</b> 再改 Fft，
 * 否则本测试会把你锁死在旧行为上——那是测试在履行契约，不是测试有 bug。
 *
 * <p>失败时用 {@code System.exit(1)} 是为了让 shell 脚本直接取退出码；
 * 若将来接入 JUnit runner，改成 {@code throw new AssertionError(...)} 即可，别让 exit 杀掉测试进程。
 */
public final class FftGoldenTest {

    private static final int FRAMES = 400;
    private static final int MODES = 4;     // 0 默认 / 1 AGC / 2 麦克风低 / 3 麦克风高

    public static void main(String[] args) {
        int compared = 0;
        int bad = 0;
        for (int mode = 0; mode < MODES; mode++) {
            FftRef ref = new FftRef();
            Fft now = new Fft();
            switch (mode) {
                case 1: ref.setAgc(true); now.setAgc(true); break;
                case 2: ref.setMicLevel(0); now.setMicLevel(0); break;
                case 3: ref.setMicLevel(2); now.setMicLevel(2); break;
                default: break;
            }
            float[] a = new float[8];
            float[] b = new float[8];
            Random rnd = new Random(42L + mode);
            for (int f = 0; f < FRAMES; f++) {
                int len = 1 + rnd.nextInt(2048);
                short[] pcm = new short[len];
                int amp = (f % 7 == 0) ? 5 : 3000;      // 混入极静帧，覆盖门限分支
                for (int i = 0; i < len; i++) {
                    pcm[i] = (short) (rnd.nextGaussian() * amp);
                }
                ref.analyze(pcm, len, a);
                now.analyze(pcm, len, b);
                compared += 8;
                for (int i = 0; i < 8; i++) {
                    if (Float.floatToIntBits(a[i]) != Float.floatToIntBits(b[i])) {
                        if (bad < 5) {
                            System.out.println("mismatch mode=" + mode + " frame=" + f
                                    + " band=" + i + " ref=" + a[i] + " now=" + b[i]);
                        }
                        bad++;
                    }
                }
            }
        }

        // 边界：空输入 / len=0
        float[] a = new float[8];
        float[] b = new float[8];
        new FftRef().analyze(new short[0], 0, a);
        new Fft().analyze(new short[0], 0, b);
        compared += 8;
        for (int i = 0; i < 8; i++) {
            if (Float.floatToIntBits(a[i]) != Float.floatToIntBits(b[i])) bad++;
        }

        // 边界：setRange 的两个夹取端点 —— 1500 触发 Math.max(1, s)，16000 触发 Math.min(N/2, ...)
        for (double hi : new double[]{1500.0, 16000.0}) {
            FftRef ref = new FftRef();
            Fft now = new Fft();
            ref.setRange(hi);
            now.setRange(hi);
            Random rnd = new Random(7L + (long) hi);
            for (int f = 0; f < 50; f++) {
                short[] pcm = new short[1024];
                for (int i = 0; i < pcm.length; i++) {
                    pcm[i] = (short) (rnd.nextGaussian() * 6000);
                }
                ref.analyze(pcm, pcm.length, a);
                now.analyze(pcm, pcm.length, b);
                compared += 8;
                for (int i = 0; i < 8; i++) {
                    if (Float.floatToIntBits(a[i]) != Float.floatToIntBits(b[i])) bad++;
                }
            }
        }

        // 边界：len 超过 N（只取前 N 个，两者都必须不抛）
        short[] longPcm = new short[4096];
        for (int i = 0; i < longPcm.length; i++) longPcm[i] = (short) (Math.sin(i * 0.05) * 12000);
        new FftRef().analyze(longPcm, 4096, a);
        new Fft().analyze(longPcm, 4096, b);
        compared += 8;
        for (int i = 0; i < 8; i++) {
            if (Float.floatToIntBits(a[i]) != Float.floatToIntBits(b[i])) bad++;
        }

        System.out.println("compared=" + compared + " mismatches=" + bad);
        if (bad != 0) {
            System.exit(1);
        }
    }
}
