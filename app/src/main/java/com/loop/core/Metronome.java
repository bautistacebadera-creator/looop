package com.loop.core;

/** Metrónomo sin estado: el sonido es función de la posición en la línea de tiempo (en frames). */
public final class Metronome {
    public static final int SOUND_CLICK = 0;
    public static final int SOUND_WOOD = 1;
    public static final int SOUND_BEEP = 2;
    public static final String[] SOUND_NAMES = {"Click", "Madera", "Beep"};

    private final int sampleRate;

    public Metronome(int sampleRate) {
        this.sampleRate = sampleRate;
    }

    /** @param pos posición (puede ser negativa durante la cuenta regresiva) */
    public float sample(long pos, int framesPerBeat, int beatsPerBar, int sound) {
        long inBeat = Math.floorMod(pos, (long) framesPerBeat);
        int len = (int) (sampleRate * 0.040f); // 40 ms
        if (inBeat >= len) return 0f;
        long beatIndex = Math.floorDiv(pos, (long) framesPerBeat);
        boolean accent = Math.floorMod(beatIndex, (long) beatsPerBar) == 0;
        double t = inBeat / (double) sampleRate;
        float env = (float) Math.exp(-t * (sound == SOUND_BEEP ? 40.0 : 90.0));
        double f;
        switch (sound) {
            case SOUND_WOOD: f = accent ? 1100.0 : 800.0; break;
            case SOUND_BEEP: f = accent ? 1760.0 : 1320.0; break;
            default: f = accent ? 2000.0 : 1500.0; break;
        }
        double s = Math.sin(2 * Math.PI * f * t);
        if (sound == SOUND_WOOD) s = Math.signum(s) * Math.pow(Math.abs(s), 0.6); // más seco
        return (float) (s * env * (accent ? 0.45f : 0.30f));
    }
}
