package com.loop.core;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Núcleo del looper, Java puro (sin Android) para poder probarlo en una PC/servidor.
 *
 * El reloj es el contador de frames de audio ("pos"), no un temporizador de interfaz.
 * La capa de audio (Oboe o AudioTrack) llama a process() con un bloque de entrada y recibe
 * un bloque de salida; entrada y salida avanzan siempre juntas.
 *
 * Reglas del hilo de audio (process): no toma locks, no reserva memoria en el camino normal
 * y no espera nada. Todo cambio de estado desde la interfaz entra por una cola de comandos
 * que se ejecuta al principio de cada bloque. Las reservas grandes (buffers de grabación) se
 * hacen en el hilo de la interfaz antes de encolar el comando.
 */
public final class EngineCore {
    public static final int BPM_MIN = 30;
    public static final int BPM_MAX = 300;
    public static final int REC_NONE = 0, REC_ARMED = 1, REC_RECORDING = 2;
    public static final int CAL_IDLE = 0, CAL_RUNNING = 1, CAL_DONE = 2;
    public static final int CAL_NO_RESULT = -2, CAL_FAILED = -1;
    public static final int MAX_BLOCK = 4096;
    public static final int FREE_MAX_BARS = 32;
    public static final int FREE_MAX_SECONDS = 90;

    static final float CAL_FIRST = 0.5f, CAL_SPACING = 0.5f, CAL_TAIL = 0.4f;
    static final int CAL_CLICKS = 5;

    public final int sampleRate;
    private final Metronome metronome;
    private final ConcurrentLinkedQueue<Runnable> commands = new ConcurrentLinkedQueue<>();
    private final CopyOnWriteArrayList<Track> tracks = new CopyOnWriteArrayList<>();

    // ---- Configuración (la escribe la UI, la lee el hilo de audio) ----
    private volatile int bpm = 100;
    private volatile int beatsPerBar = 4;
    private volatile boolean metronomeOn = true;
    private volatile int metronomeSound = Metronome.SOUND_CLICK;
    private volatile float metronomeVolume = 1.0f;
    private volatile int countInBeats = 4;
    private volatile int latencyCompFrames = 0;
    private volatile int pendingBars = 4;
    private volatile boolean freeLength = false;
    private volatile float masterVolume = 1.0f;
    private volatile boolean monitorOn = false;
    private volatile float monitorGain = 1.0f;

    // ---- Estado (solo lo modifica el hilo de audio, salvo lo indicado) ----
    private volatile boolean playing = false;
    private volatile long pos = 0;
    private volatile int recState = REC_NONE;
    private short[] recBuf;
    private int recLen;          // largo final de la toma (0 mientras una toma libre sigue abierta)
    private int recBars;
    private boolean recFree;     // toma libre todavía abierta
    private boolean recFreeTake; // la toma nació libre: hay que recortarla en el hilo de la interfaz
    private long recStartPos;
    private volatile float inputPeak = 0f;
    private int nextTrackId = 1;
    private int trackCounter = 0;

    private volatile Track[] snap = new Track[0];
    private float[] g0 = new float[16], g1 = new float[16];
    private final float[] mix = new float[MAX_BLOCK];
    private final float[] scratchOut = new float[MAX_BLOCK];

    private volatile FreeTake pendingFree;

    // ---- Calibración ----
    private volatile int calState = CAL_IDLE;
    private short[] calBuf;
    private int calPos;
    private volatile int calResult = CAL_NO_RESULT;

    private static final class FreeTake {
        final short[] buf; final int len; final int bars;
        FreeTake(short[] buf, int len, int bars) { this.buf = buf; this.len = len; this.bars = bars; }
    }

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
    /** true mientras se graba una primera capa de duración libre y todavía no se cerró el loop. */
    public boolean isRecordingFreeOpen() { return recState == REC_RECORDING && recFree; }
    public int getBpm() { return bpm; }
    public int getBeatsPerBar() { return beatsPerBar; }
    public boolean isMetronomeOn() { return metronomeOn; }
    public int getMetronomeSound() { return metronomeSound; }
    public float getMetronomeVolume() { return metronomeVolume; }
    public int getCountInBeats() { return countInBeats; }
    public int getLatencyCompFrames() { return latencyCompFrames; }
    public int getPendingBars() { return pendingBars; }
    public boolean isFreeLength() { return freeLength; }
    public float getMasterVolume() { return masterVolume; }
    public boolean isMonitorOn() { return monitorOn; }
    public float getMonitorGain() { return monitorGain; }
    public float getInputPeak() { return inputPeak; }
    public int getCalState() { return calState; }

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
    public void setMetronomeVolume(float v) { metronomeVolume = Math.max(0f, Math.min(1.5f, v)); }
    public void setCountInBeats(int b) { countInBeats = Math.max(0, Math.min(16, b)); }
    public void setLatencyCompFrames(int f) { latencyCompFrames = Math.max(0, Math.min(sampleRate / 2, f)); }
    public void setPendingBars(int bars) { pendingBars = Math.max(1, Math.min(256, bars)); freeLength = false; }
    /** Duración libre: la primera capa dura hasta que se toca REC otra vez (se redondea al compás). */
    public void setFreeLength(boolean free) { freeLength = free; }
    public void setMasterVolume(float v) { masterVolume = Math.max(0f, Math.min(1.5f, v)); }
    public void setMonitorOn(boolean on) { monitorOn = on; }
    public void setMonitorGain(float g) { monitorGain = Math.max(0f, Math.min(2f, g)); }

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
     * REC. Sin grabación en curso: la arma (cuenta regresiva si el transporte está detenido; si
     * ya suena, empieza en el próximo punto donde coincide con el inicio de un loop de esa duración).
     * Con una toma libre abierta: cierra el loop en el compás más cercano.
     * Con cualquier otra toma armada o grabando: la cancela y descarta.
     */
    public void toggleRecord() {
        if (recState != REC_NONE) {
            commands.add(new Runnable() { @Override public void run() { recTap(); } });
            return;
        }
        final Track[] s = snap;
        final boolean useFree = freeLength && s.length == 0;
        final int bars = useFree ? 0 : (freeLength ? s[0].bars : pendingBars);
        final int fpbar = framesPerBar();
        final int cap = useFree
                ? (int) Math.min((long) FREE_MAX_BARS * fpbar, (long) FREE_MAX_SECONDS * sampleRate)
                : bars * fpbar;
        final short[] buf = new short[cap]; // la reserva se hace acá, no en el hilo de audio
        commands.add(new Runnable() {
            @Override public void run() {
                if (recState != REC_NONE) { recTap(); return; }
                recFree = useFree; recFreeTake = useFree;
                recBars = bars; recLen = useFree ? 0 : cap; recBuf = buf;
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
                if (!tracks.isEmpty()) { tracks.remove(tracks.size() - 1); rebuildSnap(); }
            }
        });
    }

    public void deleteTrack(final int id) {
        commands.add(new Runnable() {
            @Override public void run() {
                for (Track t : tracks) if (t.id == id) { tracks.remove(t); break; }
                rebuildSnap();
            }
        });
    }

    public void clearAll() {
        commands.add(new Runnable() {
            @Override public void run() { cancelRecInternal(); tracks.clear(); rebuildSnap(); stopInternal(); }
        });
    }

    /** Para restaurar proyectos: agrega una pista ya grabada. Usar con el motor detenido. */
    public Track addLoadedTrack(String name, int bars, short[] data, float volume, boolean muted) {
        Track t = new Track(nextTrackId++, name, bars, data);
        t.volume = volume;
        t.muted = muted;
        tracks.add(t);
        trackCounter = Math.max(trackCounter, tracks.size());
        rebuildSnap();
        return t;
    }

    /**
     * Tareas que no pueden hacerse en el hilo de audio: recortar una toma libre y analizar una
     * calibración. Llamar periódicamente desde el hilo de la interfaz (cada ~40 ms).
     */
    public void pumpPending() {
        final FreeTake t = pendingFree;
        if (t != null) {
            pendingFree = null;
            final short[] data = Arrays.copyOf(t.buf, t.len);
            final int bars = t.bars;
            commands.add(new Runnable() {
                @Override public void run() {
                    trackCounter++;
                    tracks.add(new Track(nextTrackId++, "PISTA " + trackCounter, bars, data));
                    rebuildSnap();
                }
            });
        }
        if (calState == CAL_DONE) {
            int d = LatencyDetector.estimate(calBuf, sampleRate,
                    Math.round(CAL_FIRST * sampleRate), Math.round(CAL_SPACING * sampleRate), CAL_CLICKS);
            calBuf = null;
            calResult = d < 0 ? CAL_FAILED : d;
            calState = CAL_IDLE;
        }
    }

    // ---- Calibración de latencia (parlante -> micrófono) ----

    public void startCalibration() {
        final int len = Math.round((CAL_FIRST + CAL_CLICKS * CAL_SPACING + CAL_TAIL) * sampleRate);
        final short[] buf = new short[len];
        calResult = CAL_NO_RESULT;
        commands.add(new Runnable() {
            @Override public void run() {
                stopInternal();
                calBuf = buf; calPos = 0; calState = CAL_RUNNING;
            }
        });
    }

    public void cancelCalibration() {
        commands.add(new Runnable() { @Override public void run() { calState = CAL_IDLE; calBuf = null; } });
    }

    /** Resultado de la última calibración: frames, CAL_FAILED o CAL_NO_RESULT (todavía no hay). Se consume. */
    public int takeCalibrationResult() {
        int r = calResult;
        if (r != CAL_NO_RESULT) calResult = CAL_NO_RESULT;
        return r;
    }

    // =====================================================================
    //  Hilo de audio
    // =====================================================================

    private void rebuildSnap() {
        snap = tracks.toArray(new Track[0]);
    }

    private void stopInternal() {
        cancelRecInternal();
        playing = false;
        pos = 0;
    }

    private void cancelRecInternal() {
        recState = REC_NONE;
        recBuf = null;
        recFree = false;
        recFreeTake = false;
    }

    private void recTap() {
        if (recState == REC_RECORDING && recFree) closeFreeAt(pos - recStartPos);
        else cancelRecInternal();
    }

    private void closeFreeAt(long elapsed) {
        int fpbar = framesPerBar();
        int maxBars = Math.max(1, recBuf.length / fpbar);
        int b = (int) Math.round((double) elapsed / fpbar);
        b = Math.max(1, Math.min(maxBars, b));
        recBars = b;
        recLen = b * fpbar;
        recFree = false;
    }

    /** Bloque de salida en float, ya limitado a [-1, 1]. */
    public void process(short[] in, float[] out, int n) {
        int done = 0;
        while (done < n) {
            int m = Math.min(MAX_BLOCK, n - done);
            processBlock(in, done, out, done, m);
            done += m;
        }
    }

    /** Bloque de salida en PCM 16 bit (lo que reciben Oboe y AudioTrack). */
    public void processPcm(short[] in, short[] out, int n) {
        int done = 0;
        while (done < n) {
            int m = Math.min(MAX_BLOCK, n - done);
            processBlock(in, done, scratchOut, 0, m);
            for (int i = 0; i < m; i++) {
                float v = scratchOut[i] * 32767f;
                out[done + i] = (short) (v > 32767f ? 32767 : (v < -32768f ? -32768 : Math.round(v)));
            }
            done += m;
        }
    }

    private void processBlock(short[] in, int inOff, float[] out, int outOff, int n) {
        Runnable c;
        while ((c = commands.poll()) != null) c.run();

        float peak = 0f;
        for (int i = 0; i < n; i++) {
            float a = Math.abs((int) in[inOff + i]) / 32768f;
            if (a > peak) peak = a;
        }
        inputPeak = peak;

        if (calState == CAL_RUNNING) { runCalibration(in, inOff, out, outOff, n); return; }

        final float master = masterVolume;
        final float monGain = monitorOn ? monitorGain : 0f;
        final float inScale = monGain * (1f / 32768f);

        if (!playing) {
            for (int i = 0; i < n; i++) out[outOff + i] = Mixer.softLimit(in[inOff + i] * inScale * master);
            return;
        }

        final int fpb = framesPerBeat();
        final int bpb = beatsPerBar;
        final boolean metro = metronomeOn;
        final int sound = metronomeSound;
        final float metroVol = metronomeVolume;
        final int comp = latencyCompFrames;
        final long p0 = pos;

        // ---- Pistas (por pista, no por muestra: más rápido y sin módulos de 64 bits por muestra) ----
        final Track[] ts = snap;
        if (g0.length < ts.length) { g0 = new float[ts.length]; g1 = new float[ts.length]; }
        boolean anySolo = false;
        for (Track t : ts) if (t.solo) { anySolo = true; break; }
        for (int i = 0; i < n; i++) mix[i] = 0f;
        final int startI = p0 < 0 ? (int) Math.min(n, -p0) : 0;
        for (int k = 0; k < ts.length; k++) {
            Track t = ts[k];
            boolean audible = !t.muted && (!anySolo || t.solo);
            float target = audible ? t.volume : 0f;
            float from = t.currentGain < 0f ? target : t.currentGain;
            t.currentGain = target;
            if (from == 0f && target == 0f) continue;
            short[] d = t.data;
            int len = d.length;
            int idx = (int) ((p0 + startI) % len);
            float step = (target - from) / n;
            float g = from + step * startI;
            for (int i = startI; i < n; i++) {
                mix[i] += d[idx] * g * (1f / 32768f);
                g += step;
                if (++idx == len) idx = 0;
            }
        }

        // ---- Grabación, metrónomo, monitor y salida ----
        long p = p0;
        for (int i = 0; i < n; i++, p++) {
            if (recState == REC_ARMED && p >= 0) {
                int quant = recFree ? framesPerBar() : recLen;
                if (quant > 0 && p % quant == 0) { recState = REC_RECORDING; recStartPos = p; }
            }
            if (recState == REC_RECORDING) {
                long rel = p - recStartPos;
                long idx = rel - comp;
                if (recFree && idx >= recBuf.length) closeFreeAt(idx);
                int lim = recFree ? recBuf.length : recLen;
                if (idx >= 0 && idx < lim) recBuf[(int) idx] = in[inOff + i];
                if (!recFree && rel >= (long) recLen + comp) finishRecording();
            }
            float acc = mix[i];
            if (metro || p < 0) acc += metronome.sample(p, fpb, bpb, sound) * metroVol;
            acc += in[inOff + i] * inScale;
            out[outOff + i] = Mixer.softLimit(acc * master);
        }
        pos = p;
    }

    private void finishRecording() {
        if (recFreeTake) {
            pendingFree = new FreeTake(recBuf, recLen, recBars);
        } else {
            trackCounter++;
            tracks.add(new Track(nextTrackId++, "PISTA " + trackCounter, recBars, recBuf));
            rebuildSnap();
        }
        recBuf = null;
        recFreeTake = false;
        recState = REC_NONE;
    }

    // ---- Calibración: emite clics y graba lo que vuelve por el micrófono ----
    private void runCalibration(short[] in, int inOff, float[] out, int outOff, int n) {
        final int first = Math.round(CAL_FIRST * sampleRate);
        final int spacing = Math.round(CAL_SPACING * sampleRate);
        final int clickLen = Math.round(0.012f * sampleRate);
        for (int i = 0; i < n; i++) {
            int idx = calPos;
            float o = 0f;
            if (idx < calBuf.length) {
                calBuf[idx] = in[inOff + i];
                int rel = idx - first;
                if (rel >= 0) {
                    int k = rel / spacing;
                    int off = rel % spacing;
                    if (k < CAL_CLICKS && off < clickLen) {
                        double t = off / (double) sampleRate;
                        o = (float) (0.9 * Math.sin(2 * Math.PI * 2000.0 * t) * Math.exp(-t * 250.0));
                    }
                }
            }
            out[outOff + i] = o;
            calPos++;
        }
        if (calPos >= calBuf.length) calState = CAL_DONE;
    }
}
