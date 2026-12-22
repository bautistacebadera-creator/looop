package com.loop.core;

import java.util.Arrays;

/** Detecta el retardo de ida y vuelta (salida -> aire -> micrófono) de una serie de clics. */
public final class LatencyDetector {
    private LatencyDetector() {}

    public static final double MAX_SPREAD_SECONDS = 0.012;

    /**
     * @param in        audio capturado
     * @param first     posición (frames) del primer clic emitido
     * @param spacing   separación entre clics (frames)
     * @param clicks    cantidad de clics
     * @return retardo en frames, o -1 si la medición no es confiable
     */
    public static int estimate(short[] in, int sampleRate, int first, int spacing, int clicks) {
        int nStart = sampleRate / 20;
        int nEnd = Math.max(nStart + 1, first - sampleRate / 20);
        int noisePeak = 0;
        for (int i = nStart; i < nEnd && i < in.length; i++) noisePeak = Math.max(noisePeak, Math.abs((int) in[i]));
        int thr = Math.max(noisePeak * 4, 600);

        int[] delays = new int[clicks];
        int found = 0;
        int window = (int) (0.30 * sampleRate);
        for (int k = 0; k < clicks; k++) {
            int c = first + k * spacing;
            int end = Math.min(in.length, c + Math.min(window, spacing - sampleRate / 20));
            for (int i = c; i < end; i++) {
                if (Math.abs((int) in[i]) > thr) { delays[found++] = i - c; break; }
            }
        }
        if (found < 3) return -1;
        int[] d = Arrays.copyOf(delays, found);
        Arrays.sort(d);
        if (d[found - 1] - d[0] > (int) (MAX_SPREAD_SECONDS * sampleRate)) return -1;
        return d[found / 2];
    }
}
