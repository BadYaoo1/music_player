package com.pclplayer;

/**
 * 混合基 FFT：长度是 2 的幂时走迭代基 2（原地、无分配）；
 * 否则按最小质因子做 Cooley-Tukey 分解（如 MDX-Net 的 n_fft=6144 = 3 × 2048）。
 * 正 / 逆变换共用，逆变换在最外层统一除以 n。
 */
public final class Fft {

    private Fft() {}

    public static boolean isPowerOfTwo(int n) {
        return n > 0 && (n & (n - 1)) == 0;
    }

    /** 支持的任意长度（质数长度退化为 O(n²)，正常不会用到） */
    public static boolean isSupported(int n) {
        return n >= 2;
    }

    /**
     * 原地变换。
     *
     * @param re      实部（长度 = n）
     * @param im      虚部（长度 = n）
     * @param inverse true = 逆变换（内部除以 n）
     */
    public static void transform(float[] re, float[] im, boolean inverse) {
        int n = re.length;
        if (im.length != n) throw new IllegalArgumentException("实部与虚部长度不一致");
        if (n <= 1) return;
        fftRec(re, im, n, inverse);
        if (inverse) {
            float inv = 1f / n;
            for (int i = 0; i < n; i++) {
                re[i] *= inv;
                im[i] *= inv;
            }
        }
    }

    /** 递归变换，内部不做归一化（由最外层统一处理） */
    private static void fftRec(float[] re, float[] im, int n, boolean inverse) {
        if (n <= 1) return;
        if (isPowerOfTwo(n)) {
            radix2(re, im, inverse);
            return;
        }
        int p = smallestFactor(n);
        if (p == n) {                 // 质数长度：直接 DFT
            naiveDft(re, im, n, inverse);
            return;
        }
        int m = n / p;
        float[][] yr = new float[p][m];
        float[][] yi = new float[p][m];
        for (int j = 0; j < p; j++) {
            for (int i = 0; i < m; i++) {
                yr[j][i] = re[i * p + j];
                yi[j][i] = im[i * p + j];
            }
            fftRec(yr[j], yi[j], m, inverse);
        }
        // 合并：X[q + s*m] = Σ_j Y_j[q] · W_n^{j(q+sm)}
        double sign = inverse ? 1.0 : -1.0;
        double twoPi = 2.0 * Math.PI;
        for (int q = 0; q < m; q++) {
            for (int s = 0; s < p; s++) {
                float sumRe = 0f, sumIm = 0f;
                for (int j = 0; j < p; j++) {
                    double ang = sign * twoPi * ((double) j * (q + (double) s * m) / n);
                    float c = (float) Math.cos(ang);
                    float sn = (float) Math.sin(ang);
                    float vr = yr[j][q];
                    float vi = yi[j][q];
                    sumRe += vr * c - vi * sn;
                    sumIm += vr * sn + vi * c;
                }
                re[q + s * m] = sumRe;
                im[q + s * m] = sumIm;
            }
        }
    }

    private static int smallestFactor(int n) {
        if ((n & 1) == 0) return 2;
        for (int f = 3; (long) f * f <= n; f += 2) {
            if (n % f == 0) return f;
        }
        return n;
    }

    /** 迭代基 2 FFT（原地，不做归一化） */
    private static void radix2(float[] re, float[] im, boolean inverse) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                float t = re[i];
                re[i] = re[j];
                re[j] = t;
                t = im[i];
                im[i] = im[j];
                im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = 2.0 * Math.PI / len * (inverse ? 1 : -1);
            float wRe = (float) Math.cos(ang);
            float wIm = (float) Math.sin(ang);
            int half = len >> 1;
            for (int i = 0; i < n; i += len) {
                float curRe = 1f, curIm = 0f;
                for (int j = 0; j < half; j++) {
                    int a = i + j;
                    int b = a + half;
                    float bRe = re[b] * curRe - im[b] * curIm;
                    float bIm = re[b] * curIm + im[b] * curRe;
                    re[b] = re[a] - bRe;
                    im[b] = im[a] - bIm;
                    re[a] += bRe;
                    im[a] += bIm;
                    float nRe = curRe * wRe - curIm * wIm;
                    curIm = curRe * wIm + curIm * wRe;
                    curRe = nRe;
                }
            }
        }
    }

    /** 朴素 DFT（质数长度兜底） */
    private static void naiveDft(float[] re, float[] im, int n, boolean inverse) {
        float[] outRe = new float[n];
        float[] outIm = new float[n];
        double sign = inverse ? 1.0 : -1.0;
        for (int k = 0; k < n; k++) {
            float sumRe = 0f, sumIm = 0f;
            for (int i = 0; i < n; i++) {
                double ang = sign * 2.0 * Math.PI * ((double) i * k / n);
                float c = (float) Math.cos(ang);
                float sn = (float) Math.sin(ang);
                sumRe += re[i] * c - im[i] * sn;
                sumIm += re[i] * sn + im[i] * c;
            }
            outRe[k] = sumRe;
            outIm[k] = sumIm;
        }
        System.arraycopy(outRe, 0, re, 0, n);
        System.arraycopy(outIm, 0, im, 0, n);
    }
}
