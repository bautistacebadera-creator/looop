package com.loop.core;

import java.util.List;

/** Mezcla offline de todas las pistas audibles, respetando volumen y mute. */
public final class Exporter {
    private Exporter() {}

    /** Devuelve la mezcla de una vuelta completa (la pista más larga); las más cortas se repiten. */
    public static short[] mixdown(List<Track> tracks) {
        int total = 0;
        for (Track t : tracks) if (!t.muted && t.volume > 0f) total = Math.max(total, t.lengthFrames());
        short[] out = new short[total];
        if (total == 0) return out;
        for (int i = 0; i < total; i++) {
            float acc = 0f;
            for (Track t : tracks) {
                if (t.muted || t.volume <= 0f) continue;
                acc += (t.data[i % t.data.length] / 32768f) * t.volume;
            }
            out[i] = Mixer.toPcm16(acc);
        }
        return out;
    }
}
