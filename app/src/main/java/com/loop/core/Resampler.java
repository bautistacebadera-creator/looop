package com.loop.core;

/** Cambio de frecuencia de muestreo para loops (interpolación lineal circular: el loop no pierde continuidad). */
public final class Resampler {
    private Resampler() {}

    /**
     * @param exactLen largo exacto del resultado (bars * framesPerBar de la nueva frecuencia)
     */
    public static short[] loop(short[] in, int fromRate, int toRate, int exactLen) {
        short[] out = new short[exactLen];
        if (in.length == 0 || exactLen == 0) return out;
        if (fromRate == toRate && in.length == exactLen) { System.arraycopy(in, 0, out, 0, exactLen); return out; }
        // El loop completo (in.length) se estira para ocupar exactamente exactLen: así mantiene el largo musical.
        double ratio = (double) in.length / exactLen;
        for (int i = 0; i < exactLen; i++) {
            double src = i * ratio;
            int i0 = (int) src;
            double f = src - i0;
            int a = in[i0 % in.length];
            int b = in[(i0 + 1) % in.length];
            out[i] = (short) Math.round(a + (b - a) * f);
        }
        return out;
    }
}
