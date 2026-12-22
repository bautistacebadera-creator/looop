package com.loop.app;

import com.loop.core.EngineCore;

/**
 * Hace correr el motor unos segundos con datos falsos apenas abre la app, para que el compilador
 * de Android (JIT) deje listo el código de audio antes de que se use de verdad. Sin esto, los
 * primeros bloques en vivo pueden salir lentos y producir cortes.
 */
final class Warmup {
    private Warmup() {}

    static void start() {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    EngineCore e = new EngineCore(48000);
                    e.setBpm(240); e.setCountInBeats(0); e.setPendingBars(1);
                    e.setMonitorOn(true); e.setMetronomeOn(true);
                    short[] k = new short[12000];
                    for (int i = 0; i < k.length; i++) k[i] = (short) (i * 3);
                    e.addLoadedTrack("w1", 1, k, 0.8f, false);
                    e.addLoadedTrack("w2", 1, k, 0.5f, false);
                    short[] in = new short[192], out = new short[192];
                    for (int i = 0; i < in.length; i++) in[i] = (short) (i * 50);
                    e.togglePlay();
                    e.toggleRecord();
                    long end = System.nanoTime() + 2_500_000_000L;
                    int n = 0;
                    while (System.nanoTime() < end) {
                        e.processPcm(in, out, in.length);
                        if (++n % 400 == 0) { e.pumpPending(); e.toggleRecord(); }
                        if (n % 50 == 0) Thread.yield();
                    }
                } catch (Throwable ignored) { /* es solo una optimización */ }
            }
        }, "loop-warmup");
        t.setPriority(Thread.MIN_PRIORITY);
        t.setDaemon(true);
        t.start();
    }
}
