package com.loop.app;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Process;

import com.loop.core.EngineCore;

/**
 * Hilo de audio en tiempo real. Entrada (AudioRecord) y salida (AudioTrack) se procesan
 * en el mismo hilo, bloque a bloque, y se las entrega a EngineCore.process().
 * AudioTrack usa PERFORMANCE_MODE_LOW_LATENCY (en Android 8.1+ usa AAudio por debajo).
 */
public final class AudioIO implements AudioBackend {
    private final EngineCore core;
    private volatile boolean running;
    private Thread thread;
    private volatile String lastError;
    private volatile int underruns;
    private AudioRecord rec;
    private AudioTrack track;
    private int chunk = 256;

    public AudioIO(EngineCore core) { this.core = core; }

    @Override public String getLastError() { return lastError; }
    public int getUnderruns() { return underruns; }
    public int getChunkFrames() { return chunk; }

    @Override public String start(Context ctx) {
        if (running) return null;
        lastError = null;
        final int sr = core.sampleRate;
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            String fpb = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER);
            try { chunk = Math.max(64, Math.min(1024, Integer.parseInt(fpb))); } catch (Exception ignored) { chunk = 256; }

            int minRec = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int recBytes = Math.max(minRec, chunk * 2 * 4);
            int source = MediaRecorder.AudioSource.MIC;
            if ("true".equals(am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)))
                source = MediaRecorder.AudioSource.UNPROCESSED; // sin AGC ni filtros: mejor para guitarra
            rec = new AudioRecord(source, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, recBytes);
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                rec.release(); rec = null;
                return "No se pudo abrir el micrófono. Revisá el permiso de micrófono.";
            }

            int minTrack = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int trackBytes = Math.max(minTrack, chunk * 2 * 2);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .setBufferSizeInBytes(trackBytes)
                    .build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                track.release(); track = null; rec.release(); rec = null;
                return "No se pudo abrir la salida de audio.";
            }
            // Buffer chico para baja latencia; se agranda solo si hay cortes (ver loop()).
            track.setBufferSizeInFrames(Math.min(track.getBufferCapacityInFrames(), chunk * 2));
        } catch (Exception e) {
            lastError = "Error de audio: " + e.getMessage();
            release();
            return lastError;
        }
        running = true;
        thread = new Thread(new Runnable() { @Override public void run() { loop(); } }, "loop-audio");
        thread.start();
        return null;
    }

    @Override public void stop() {
        running = false;
        if (thread != null) {
            try { thread.join(1500); } catch (InterruptedException ignored) { }
            thread = null;
        }
        release();
    }

    private void release() {
        try { if (rec != null) { rec.stop(); } } catch (Exception ignored) { }
        try { if (rec != null) rec.release(); } catch (Exception ignored) { }
        try { if (track != null) { track.stop(); } } catch (Exception ignored) { }
        try { if (track != null) track.release(); } catch (Exception ignored) { }
        rec = null; track = null;
    }

    private void loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        final int n = chunk;
        short[] in = new short[n];
        short[] pcm = new short[n];
        try {
            rec.startRecording();
            // Precarga de silencio para que arranque sin cortes
            short[] silence = new short[n];
            track.write(silence, 0, n);
            track.write(silence, 0, n);
            track.play();
            int lastUnder = 0;
            while (running) {
                int got = 0;
                while (got < n && running) {
                    int r = rec.read(in, got, n - got);
                    if (r < 0) { lastError = "Error leyendo el micrófono (" + r + ")"; running = false; break; }
                    got += r;
                }
                if (!running) break;
                core.processPcm(in, pcm, n);
                int w = 0;
                while (w < n) {
                    int r = track.write(pcm, w, n - w);
                    if (r < 0) { lastError = "Error escribiendo audio (" + r + ")"; running = false; break; }
                    w += r;
                }
                int u = track.getUnderrunCount();
                if (u > lastUnder) {
                    lastUnder = u; underruns = u;
                    int cur = track.getBufferSizeInFrames();
                    if (cur < track.getBufferCapacityInFrames())
                        track.setBufferSizeInFrames(Math.min(track.getBufferCapacityInFrames(), cur + n));
                }
            }
        } catch (Exception e) {
            lastError = "Error de audio: " + e.getMessage();
        }
    }

    @Override public String name() { return "Clásico"; }

    @Override public boolean needsRestart() { return false; }

    @Override public int estimateRoundTripFrames() {
        if (track == null) return 0;
        return track.getBufferSizeInFrames() + chunk * 3 + core.sampleRate / 50; // + ~20 ms de entrada y sistema
    }

    @Override public String describe() {
        return "Clásico (AudioTrack/AudioRecord)\nráfaga " + chunk + " · cortes " + underruns;
    }
}
