package com.loop.core;

/** Una capa del looper. Los datos son PCM 16 bit mono; su duración es exactamente bars*barFrames. */
public final class Track {
    public final int id;
    public volatile String name;
    public final int bars;
    public final short[] data;
    public volatile float volume = 0.8f; // 0..1.5
    public volatile boolean muted = false;
    public volatile boolean solo = false;
    /** Uso interno del mezclador (suavizado de ganancia). */
    float currentGain = -1f;

    public Track(int id, String name, int bars, short[] data) {
        this.id = id;
        this.name = name;
        this.bars = bars;
        this.data = data;
    }

    public int lengthFrames() {
        return data.length;
    }
}
