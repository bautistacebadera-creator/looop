package com.loop.core;

/** Mezcla y limitador suave (evita clipping duro). */
public final class Mixer {
    private Mixer() {}

    private static final float KNEE = 0.8f;

    /** Pasa por sí mismo hasta 0.8 y comprime suavemente por encima; nunca supera 1.0. */
    public static float softLimit(float x) {
        float a = Math.abs(x);
        if (a <= KNEE) return x;
        float over = (a - KNEE) / (1f - KNEE);
        float y = KNEE + (1f - KNEE) * (float) Math.tanh(over);
        return x < 0 ? -y : y;
    }

    public static short toPcm16(float x) {
        float v = softLimit(x) * 32767f;
        if (v > 32767f) v = 32767f;
        if (v < -32768f) v = -32768f;
        return (short) Math.round(v);
    }
}
