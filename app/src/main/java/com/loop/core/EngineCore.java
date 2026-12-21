package com.loop.core;

import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Núcleo del looper, Java puro (sin Android) para poder probarlo en una PC/servidor.
 *
 * El reloj es el contador de frames de audio ("pos"), no un temporizador de interfaz.
 * La capa de audio de Android llama a process() con un bloque de entrada y recibe un
 * bloque de salida; entrada y salida avanzan siempre juntas, así que la grabación queda
 * alineada con lo que se estaba escuchando (salvo la latencia fija del hardware, que se
 * compensa con latencyCompFrames).
 *
 * Todo cambio de estado desde la interfaz entra por una cola de comandos que se
 * ejecuta dentro de process(), por lo que el hilo de audio nunca toma locks.
 */
public final class EngineCore {
    public static final int BPM_MIN = 30;
    public static final int BPM_MAX = 300;

    public final int sampleRate;
    private final Metronome metronome;
    private final ConcurrentLinkedQueue<Runnable> commands = new ConcurrentLinkedQueue<>();
    private final CopyOnWriteArrayList<Track> tracks = new CopyOnWriteArrayList<>();

    // ---- Configuración (la escribe la UI, la lee el hilo de audio) ----
    private volatile int bpm = 100;
    private volatile int beatsPerBar = 4;
    private volatile boolean metronomeOn = true;
    private volatile int metronomeSound = Metronome.SOUND_CLICK;
    private volatile int countInBeats = 4;
    private volatile int latencyCompFrames = 0;
    private volatile int pendingBars = 4;

    // ---- Estado (solo lo modifica el hilo de audio) ----
    private volatile boolean playing = false;
    private volatile long pos = 0;
    private volatile int recState = REC_NONE; // REC_*
    public static final int REC_NONE = 0, REC_ARMED = 1, REC_RECORDING = 2;
    private short[] recBuf;
    private int recLen;
    private int recBars;
    private long recStartPos;
    private volatile float inputPeak = 0f;
    private int nextTrackId = 1;
    private int trackCounter = 0;

    public EngineCore(int sampleRate) {
        this.sampleRate = sampleRate;
        this.metronome = new Metronome(sampleRate);
    }

    // =====================================================================
    //  API para la interfaz (cualquier hilo)
    // =====================================================================

    public List<Track> getTracks() { return tracks; }
    public boolean isPlaying() { return playing; }
    public long getPosition() { return pos; }
    public int getRecState() { return recState; }
    public int getBpm() { return bpm; }
    public int getBeatsPerBar() { return beatsPerBar; }
    public boolean isMetronomeOn() { return metronomeOn; }
    public int getMetronomeSound() { return metronomeSound; }
    public int getCountInBeats() { return countInBeats; }
    public int getLatencyCompFrames() { return latencyCompFrames; }
    public int getPendingBars() { return pendingBars; }
    /** Pico de entrada del último bloque (0..1), para el indicador de nivel. */
    public float getInputPeak() { return inputPeak; }

    public int framesPerBeat() { return Math.max(1, Math.round(sampleRate * 60f / bpm)); }
    public int framesPerBar() { return framesPerBeat() * beatsPerBar; }

    public boolean hasTracks() { return !tracks.isEmpty(); }

    /** El tempo y el compás solo se pueden cambiar sin pistas ni grabación en curso. */
    public boolean isTempoLocked() { return !tracks.isEmpty() || recState != REC_NONE; }

    public boolean setBpm(int v) {
        if (isTempoLocked()) return false;
        bpm = Math.max(BPM_MIN, Math.min(BPM_MAX, v));
        return true;
    }

    public boolean setBeatsPerBar(int v) {
        if (isTempoLocked()) return false;
        beatsPerBar = Math.max(1, Math.min(12, v));
        return true;
    }

    public void setMetronomeOn(boolean on) { metronomeOn = on; }
    public void setMetronomeSound(int s) { metronomeSound = Math.max(0, Math.min(2, s)); }
    public void setCountInBeats(int b) { countInBeats = Math.max(0, Math.min(16, b)); }
    public void setLatencyCompFrames(int f) { latencyCompFrames = Math.max(0, Math.min(sampleRate / 2, f)); }
    public void setPendingBars(int bars) { pendingBars = Math.max(1, Math.min(256, bars)); }

    /** Play/Stop. Stop vuelve al inicio y cancela una grabación en curso. */
    public void togglePlay() {
        commands.add(new Runnable() {
            @Override public void run() {
                if (playing) stopInternal(); else { pos = 0; playing = true; }
            }
        });
    }

    public void stop() {
        commands.add(new Runnable() { @Override public void run() { stopInternal(); } });
    }

    /**
     * REC: si hay una grabación armada o en curso, la cancela (se descarta).
     * Si no, la arma. Sin transporte andando se hace cuenta regresiva y arranca en 0;
     * con el transporte andando empieza en el próximo punto donde coincide con el
     * principio de un loop de esa duración, para que quede en sincronía.
     */
    public void toggleRecord() {
        commands.add(new Runnable() {
            @Override public void run() {
                if (recState != REC_NONE) { cancelRecInternal(); return; }
                recBars = pendingBars;
                recLen = recBars * framesPerBar();
                recBuf = new short[recLen];
                if (!playing) {
                    pos = -(long) countInBeats * framesPerBeat();
                    playing = true;
                }
                recState = REC_ARMED;
            }
        });
    }

    public void undoLast() {
        commands.add(new Runnable() {
            @Override public void run() {
                if (recState != REC_NONE) { cancelRecInternal(); return; }
                if (!tracks.isEmpty()) tracks.remove(tracks.size() - 1);
            }
        });
    }

    public void deleteTrack(final int id) {
        commands.add(new Runnable() {
            @Override public void run() {
                for (Track t : tracks) if (t.id == id) { tracks.remove(t); break; }
            }
        });
    }

    public void clearAll() {
        commands.add(new Runnable() {
            @Override public void run() { cancelRecInternal(); tracks.clear(); stopInternal(); }
        });
    }

    /** Para restaurar proyectos: agrega una pista ya grabada. Usar con el motor detenido. */
    public Track addLoadedTrack(String name, int bars, short[] data, float volume, boolean muted) {
        Track t = new Track(nextTrackId++, name, bars, data);
        t.volume = volume;
        t.muted = muted;
        tracks.add(t);
        trackCounter = Math.max(trackCounter, tracks.size());
        return t;
    }

    // =====================================================================
    //  Hilo de audio
    // =====================================================================

    private void stopInternal() {
        cancelRecInternal();
        playing = false;
        pos = 0;
    }

    private void cancelRecInternal() {
        recState = REC_NONE;
        recBuf = null;
    }

    /**
     * Procesa un bloque. in: n muestras PCM16 mono del micrófono. out: n muestras float
     * (la salida ya mezclada, limitada a [-1, 1]).
     */
    public void process(short[] in, float[] out, int n) {
        Runnable c;
        while ((c = commands.poll()) != null) c.run();

        float peak = 0f;
        for (int i = 0; i < n; i++) {
            float a = Math.abs(in[i]) / 32768f;
            if (a > peak) peak = a;
        }
        inputPeak = peak;

        if (!playing) {
            for (int i = 0; i < n; i++) out[i] = 0f;
            return;
        }

        final int fpb = framesPerBeat();
        final int bpb = beatsPerBar;
        final boolean metro = metronomeOn;
        final int sound = metronomeSound;
        final int comp = latencyCompFrames;

        // Ganancias objetivo por pista (rampa lineal dentro del bloque contra clics).
        final Track[] ts = tracks.toArray(new Track[0]);
        final float[] g0 = new float[ts.length];
        final float[] g1 = new float[ts.length];
        for (int k = 0; k < ts.length; k++) {
            Track t = ts[k];
            float target = t.muted ? 0f : t.volume;
            g1[k] = target;
            g0[k] = t.currentGain < 0f ? target : t.currentGain;
            t.currentGain = target;
        }

        long p = pos;
        for (int i = 0; i < n; i++, p++) {
            // Inicio de grabación armada
            if (recState == REC_ARMED && p >= 0 && recLen > 0 && p % recLen == 0) {
                recState = REC_RECORDING;
                recStartPos = p;
            }
            // Captura
            if (recState == REC_RECORDING) {
                long idx = p - recStartPos - comp;
                if (idx >= 0 && idx < recLen) recBuf[(int) idx] = in[i];
                if (p - recStartPos >= (long) recLen + comp) finishRecording();
            }

            float acc = 0f;
            if (p >= 0) {
                float frac = n > 1 ? (float) i / (n - 1) : 1f;
                for (int k = 0; k < ts.length; k++) {
                    Track t = ts[k];
                    float g = g0[k] + (g1[k] - g0[k]) * frac;
                    if (g == 0f) continue;
                    short[] d = t.data;
                    acc += (d[(int) (p % d.length)] / 32768f) * g;
                }
            }
            if (metro || p < 0) acc += metronome.sample(p, fpb, bpb, sound);

            out[i] = Mixer.softLimit(acc);
        }
        pos = p;
    }

    private void finishRecording() {
        trackCounter++;
        Track t = new Track(nextTrackId++, "PISTA " + trackCounter, recBars, recBuf);
        tracks.add(t);
        recBuf = null;
        recState = REC_NONE;
    }
}
