package com.loop.app;

import android.content.Context;

import com.loop.core.EngineCore;

/**
 * Audio de baja latencia con Oboe (C++). El callback de audio vive en C++ y llama a onAudio()
 * en cada ráfaga; acá se pasa el bloque directo al motor (EngineCore.processPcm), sin crear objetos.
 */
public final class NativeAudio implements AudioBackend {
    static final boolean LOADED;
    static {
        boolean ok = false;
        try {
            System.loadLibrary("loopaudio");
            ok = true;
        } catch (Throwable t) {
            ok = false;
        }
        LOADED = ok;
    }

    // Mismo valor que kMaxChunk en loopaudio.cpp
    private static final int CHUNK_MAX = 1024;

    private final EngineCore core;
    private final short[] inArr = new short[CHUNK_MAX];
    private final short[] outArr = new short[CHUNK_MAX];
    private volatile String lastError;
    private boolean started;

    public NativeAudio(EngineCore core) { this.core = core; }

    private native String nStart(int sampleRate, boolean exclusive, short[] in, short[] out);
    private native void nStop();
    private native int[] nGetInfo();
    private native boolean nNeedsRestart();

    /** Lo llama el hilo de audio de C++. No reservar memoria ni bloquear acá. */
    public void onAudio(int n) {
        core.processPcm(inArr, outArr, n);
    }

    @Override public String start(Context ctx) {
        if (!LOADED) return "El motor Oboe no está disponible en este equipo.";
        lastError = null;
        String err = nStart(core.sampleRate, true, inArr, outArr);
        if (err != null) { lastError = err; return err; }
        started = true;
        return null;
    }

    @Override public void stop() {
        if (!LOADED || !started) return;
        started = false;
        nStop();
    }

    @Override public String getLastError() { return lastError; }
    @Override public String name() { return "Oboe"; }

    @Override public boolean needsRestart() { return LOADED && started && nNeedsRestart(); }

    @Override public int estimateRoundTripFrames() {
        if (!LOADED || !started) return 0;
        int[] v = nGetInfo();
        int rate = v[0] > 0 ? v[0] : core.sampleRate;
        int burst = v[1] > 0 ? v[1] : 192;
        int outFrames = v[6] > 0 ? (int) ((long) v[6] * rate / 1_000_000L) : (v[2] > 0 ? v[2] + burst : burst * 3);
        int inFrames = burst * 2 + (v[4] == 1 ? 0 : rate / 100);  // la entrada compartida suele sumar ~10 ms
        return outFrames + inFrames;
    }

    @Override public String describe() {
        if (!LOADED || !started) return "Oboe detenido";
        int[] v = nGetInfo();
        if (v[0] <= 0) return "Oboe";
        double burstMs = v[1] * 1000.0 / v[0];
        double bufMs = v[2] * 1000.0 / v[0];
        StringBuilder sb = new StringBuilder("Oboe · ");
        sb.append(v[5] == 1 ? "AAudio" : "OpenSL ES").append(" · ")
          .append(v[3] == 1 ? "salida exclusiva" : "salida compartida").append(" · ")
          .append(v[4] == 1 ? "entrada exclusiva" : "entrada compartida").append("\n")
          .append(v[0]).append(" Hz · ráfaga ").append(String.format(java.util.Locale.US, "%.1f", burstMs))
          .append(" ms · buffer ").append(String.format(java.util.Locale.US, "%.1f", bufMs)).append(" ms");
        if (v[7] >= 0) sb.append(" · cortes ").append(v[7]);
        return sb.toString();
    }
}
