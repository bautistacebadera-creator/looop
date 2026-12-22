package com.loop.core;

/** Tap tempo: promedia los últimos intervalos entre toques. */
public final class TapTempo {
    private final long[] taps = new long[5];
    private int count = 0;

    /** @param nowMs reloj en milisegundos. @return BPM estimado, o -1 si todavía hay un solo toque. */
    public int tap(long nowMs) {
        if (count > 0 && nowMs - taps[count - 1] > 2000) count = 0; // pausa larga: empezar de nuevo
        if (count == taps.length) {
            System.arraycopy(taps, 1, taps, 0, taps.length - 1);
            count--;
        }
        taps[count++] = nowMs;
        if (count < 2) return -1;
        double avg = (taps[count - 1] - taps[0]) / (double) (count - 1);
        int bpm = (int) Math.round(60000.0 / avg);
        return Math.max(EngineCore.BPM_MIN, Math.min(EngineCore.BPM_MAX, bpm));
    }

    public void reset() { count = 0; }
}
