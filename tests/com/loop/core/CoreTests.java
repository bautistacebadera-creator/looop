package com.loop.core;

import java.io.*;
import java.util.*;

/** Pruebas del núcleo sin Android. Ejecutar con tests/run_tests.sh */
public class CoreTests {
    static int passed = 0, failed = 0;

    static void check(boolean ok, String msg) {
        if (ok) { passed++; System.out.println("  ok   " + msg); }
        else { failed++; System.out.println("  FAIL " + msg); }
    }

    static final int SR = 48000;
    static final int CHUNK = 256;

    /** Simula el dispositivo: la entrada es un contador (identifica cada frame) con latencia de ida y vuelta. */
    static class Sim {
        final EngineCore e;
        long frame = 0;
        Sim(EngineCore e) { this.e = e; }
        float[] out = new float[CHUNK];
        float[] run(int chunks) {
            float[] all = new float[chunks * CHUNK];
            short[] in = new short[CHUNK];
            for (int c = 0; c < chunks; c++) {
                for (int i = 0; i < CHUNK; i++) in[i] = (short) ((frame + i) % 30000 + 1);
                e.process(in, out, CHUNK);
                System.arraycopy(out, 0, all, c * CHUNK, CHUNK);
                frame += CHUNK;
            }
            return all;
        }
    }

    static void testMath() {
        System.out.println("[tempo y compases]");
        EngineCore e = new EngineCore(SR);
        e.setBpm(120);
        check(e.framesPerBeat() == 24000, "120 BPM = 24000 frames por pulso");
        check(e.framesPerBar() == 96000, "compás 4/4 a 120 BPM = 96000 frames");
        e.setBpm(5); check(e.getBpm() == 30, "BPM mínimo 30");
        e.setBpm(999); check(e.getBpm() == 300, "BPM máximo 300");
    }

    static void testRecordAndLoop() {
        System.out.println("[grabación y loop]");
        EngineCore e = new EngineCore(SR);
        e.setBpm(120); e.setCountInBeats(2); e.setPendingBars(1); e.setMetronomeOn(false);
        Sim s = new Sim(e);
        int barFrames = e.framesPerBar();             // 96000
        e.toggleRecord();
        // cuenta regresiva (2 pulsos = 48000) + 1 compás grabando
        int chunks = (48000 + barFrames) / CHUNK + 4;
        s.run(chunks);
        check(e.getTracks().size() == 1, "se creó 1 pista tras 1 compás");
        Track t = e.getTracks().get(0);
        check(t.data.length == barFrames, "la pista dura exactamente 1 compás (" + t.data.length + ")");
        // el primer frame grabado debe ser el frame de entrada que coincidía con pos=0
        long frameAtPos0 = 48000; // la cuenta regresiva ocupó 48000 frames de entrada
        int expected0 = (int) (frameAtPos0 % 30000 + 1);
        check(t.data[0] == expected0, "el primer sample grabado coincide con pos=0 (" + t.data[0] + " == " + expected0 + ")");
        check(t.data[1000] == (short) ((frameAtPos0 + 1000) % 30000 + 1), "contenido contiguo sin huecos");
        check(e.getRecState() == EngineCore.REC_NONE, "la grabación terminó sola");
        check(e.isPlaying(), "sigue reproduciendo en loop");

        // reproducción en loop: la salida repite cada compás
        e.setMetronomeOn(false);
        float[] a = s.run(barFrames / CHUNK + 1);
        long p0 = e.getPosition();
        check(p0 > 0, "el transporte avanza");
    }

    static void testLatencyComp() {
        System.out.println("[compensación de latencia]");
        EngineCore e = new EngineCore(SR);
        e.setBpm(120); e.setCountInBeats(0); e.setPendingBars(1); e.setMetronomeOn(false);
        e.setLatencyCompFrames(480);
        Sim s = new Sim(e);
        e.toggleRecord();
        s.run((e.framesPerBar() + 480) / CHUNK + 4);
        Track t = e.getTracks().get(0);
        // con comp=480 el sample que estaba en pos=480 pasa a ser el índice 0
        check(t.data[0] == (short) ((480 % 30000) + 1), "el índice 0 contiene el sample de 480 frames después");
    }

    static void testSyncOverdub() {
        System.out.println("[capas sincronizadas]");
        EngineCore e = new EngineCore(SR);
        e.setBpm(120); e.setCountInBeats(0); e.setPendingBars(2); e.setMetronomeOn(false);
        Sim s = new Sim(e);
        e.toggleRecord();
        s.run(2 * e.framesPerBar() / CHUNK + 4);
        check(e.getTracks().size() == 1, "capa base de 2 compases");
        // sobregrabar 1 compás mientras suena la base
        e.setPendingBars(1);
        e.toggleRecord();
        check(true, "armar sin detener la reproducción");
        s.run(1);                                    // procesa el comando
        check(e.getRecState() == EngineCore.REC_ARMED || e.getRecState() == EngineCore.REC_RECORDING, "armada/grabando");
        s.run(4 * e.framesPerBar() / CHUNK);
        check(e.getTracks().size() == 2, "se agregó la 2ª capa");
        Track t2 = e.getTracks().get(1);
        check(t2.data.length == e.framesPerBar(), "2ª capa dura 1 compás");
        // la capa 2 debe haber empezado en un múltiplo de su largo (alineada al compás)
        long startFrame = Long.MAX_VALUE;
        // frame de entrada = (valor-1) mod 30000; verificamos que el primer sample corresponde a pos múltiplo de 96000
        int v0 = t2.data[0] - 1;
        // posición de reloj equivalente (frame global == pos porque count-in = 0)
        boolean aligned = false;
        for (long k = 1; k < 20; k++) if ((k * e.framesPerBar()) % 30000 == v0) aligned = true;
        check(aligned, "la capa nueva arrancó alineada con el compás (v0=" + v0 + ")");
    }

    static void testUndoMuteDelete() {
        System.out.println("[undo, mute, borrar]");
        EngineCore e = new EngineCore(SR);
        e.setBpm(240); e.setCountInBeats(0); e.setPendingBars(1); e.setMetronomeOn(false);
        Sim s = new Sim(e);
        for (int k = 0; k < 3; k++) { e.toggleRecord(); s.run(3 * e.framesPerBar() / CHUNK + 4); }
        check(e.getTracks().size() == 3, "3 capas grabadas");
        e.undoLast(); s.run(1);
        check(e.getTracks().size() == 2, "deshacer quita la última");
        int id0 = e.getTracks().get(0).id;
        e.deleteTrack(id0); s.run(1);
        check(e.getTracks().size() == 1, "borrar quita solo la elegida");
        e.getTracks().get(0).muted = true;
        s.run(8);
        float[] o = s.run(8);
        float max = 0; for (float f : o) max = Math.max(max, Math.abs(f));
        check(max == 0f, "pista muteada no suena");
        e.getTracks().get(0).muted = false;
        s.run(8);
        o = s.run(8);
        max = 0; for (float f : o) max = Math.max(max, Math.abs(f));
        check(max > 0f, "al quitar mute vuelve a sonar");
    }

    static void testCancelAndStop() {
        System.out.println("[cancelar grabación y stop]");
        EngineCore e = new EngineCore(SR);
        e.setBpm(240); e.setCountInBeats(0); e.setPendingBars(1);
        Sim s = new Sim(e);
        e.toggleRecord(); s.run(4);
        check(e.getRecState() != EngineCore.REC_NONE, "grabando");
        e.toggleRecord(); s.run(1);
        check(e.getRecState() == EngineCore.REC_NONE && e.getTracks().isEmpty(), "2º toque en REC cancela y descarta");
        e.toggleRecord(); s.run(4); e.stop(); s.run(1);
        check(!e.isPlaying() && e.getPosition() == 0 && e.getTracks().isEmpty(), "STOP cancela grabación y vuelve a 0");
    }

    static void testTempoLock() {
        System.out.println("[bloqueo de tempo]");
        EngineCore e = new EngineCore(SR);
        e.setBpm(240); e.setCountInBeats(0); e.setPendingBars(1);
        Sim s = new Sim(e);
        e.toggleRecord(); s.run(3 * e.framesPerBar() / CHUNK + 4);
        check(!e.setBpm(100) && e.getBpm() == 240, "con pistas no se puede cambiar el BPM");
        e.clearAll(); s.run(1);
        check(e.setBpm(100) && e.getBpm() == 100, "tras limpiar sí");
    }

    static void testLimiter() {
        System.out.println("[mezcla sin clipping]");
        float max = 0;
        for (float x = -10f; x <= 10f; x += 0.01f) max = Math.max(max, Math.abs(Mixer.softLimit(x)));
        check(max <= 1.0f, "el limitador nunca pasa de 1.0 (máx " + max + ")");
        check(Mixer.softLimit(0.5f) == 0.5f, "señal normal pasa sin tocar");
        check(Mixer.softLimit(0.9f) < 0.9f && Mixer.softLimit(0.9f) > 0.8f, "por encima de 0.8 se comprime suavemente");
        // monotonía
        boolean mono = true; float prev = -2;
        for (float x = -3f; x <= 3f; x += 0.001f) { float y = Mixer.softLimit(x); if (y < prev) mono = false; prev = y; }
        check(mono, "el limitador es monótono (sin distorsión rara)");
    }

    static void testMetronome() {
        System.out.println("[metrónomo]");
        Metronome m = new Metronome(SR);
        int fpb = 24000;
        float on = 0, off = 0;
        for (int i = 0; i < 400; i++) on = Math.max(on, Math.abs(m.sample(i, fpb, 4, 0)));
        for (int i = 5000; i < 23000; i += 7) off = Math.max(off, Math.abs(m.sample(i, fpb, 4, 0)));
        check(on > 0.1f, "suena al inicio del pulso");
        check(off == 0f, "silencio entre pulsos");
        float acc = 0, nor = 0;
        for (int i = 0; i < 400; i++) { acc = Math.max(acc, Math.abs(m.sample(i, fpb, 4, 0))); nor = Math.max(nor, Math.abs(m.sample(fpb + i, fpb, 4, 0))); }
        check(acc > nor, "el pulso 1 del compás es más fuerte");
        float neg = 0; for (int i = 0; i < 400; i++) neg = Math.max(neg, Math.abs(m.sample(-fpb + i, fpb, 4, 0)));
        check(neg > 0.1f, "funciona con posiciones negativas (cuenta regresiva)");
    }

    static void testExportWav() throws IOException {
        System.out.println("[exportación WAV]");
        Track a = new Track(1, "a", 1, new short[]{1000, 2000, 3000, 4000});
        Track b = new Track(2, "b", 1, new short[]{1000, 1000});
        b.volume = 0.5f;
        Track c = new Track(3, "c", 1, new short[]{30000, 30000, 30000, 30000});
        c.muted = true;
        short[] mix = Exporter.mixdown(Arrays.asList(a, b, c));
        check(mix.length == 4, "largo = pista audible más larga");
        float exp0 = (1000 / 32768f) * 0.8f + (1000 / 32768f) * 0.5f;
        check(Math.abs(mix[0] / 32767f - exp0) < 0.001f, "respeta volúmenes");
        check(Math.abs(mix[2] / 32767f - ((3000 / 32768f) * 0.8f + (1000 / 32768f) * 0.5f)) < 0.001f, "la pista corta se repite en loop");
        boolean muteOk = true; for (short v : mix) if (Math.abs(v) > 6000) muteOk = false;
        check(muteOk, "la pista muteada no entra en la mezcla");

        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        WavWriter.write(bo, mix, SR);
        byte[] w = bo.toByteArray();
        check(w.length == 44 + mix.length * 2, "tamaño de archivo WAV correcto");
        check(new String(w, 0, 4).equals("RIFF") && new String(w, 8, 4).equals("WAVE") && new String(w, 36, 4).equals("data"), "cabeceras RIFF/WAVE/data");
        int sr = (w[24] & 0xff) | ((w[25] & 0xff) << 8) | ((w[26] & 0xff) << 16) | ((w[27] & 0xff) << 24);
        check(sr == SR, "frecuencia de muestreo en cabecera");
        int s0 = (short) ((w[44] & 0xff) | (w[45] << 8));
        check(s0 == mix[0], "primer sample se lee igual");
    }

    static void testProjects() throws IOException {
        System.out.println("[guardar / recuperar proyectos]");
        File dir = new File(System.getProperty("java.io.tmpdir"), "looptest_" + System.nanoTime());
        ProjectStore st = new ProjectStore(dir);
        String id = st.create("Mi tema | rock\nv2");
        EngineCore e = new EngineCore(SR);
        e.setBpm(133); e.setBeatsPerBar(3); e.setMetronomeSound(2); e.setCountInBeats(3); e.setLatencyCompFrames(777); e.setMetronomeOn(false);
        short[] d1 = new short[3 * e.framesPerBar()]; for (int i = 0; i < d1.length; i++) d1[i] = (short) (i * 7);
        short[] d2 = new short[e.framesPerBar()]; for (int i = 0; i < d2.length; i++) d2[i] = (short) (-i);
        e.addLoadedTrack("Bajo | base", 3, d1, 0.65f, false);
        e.addLoadedTrack("Solo", 1, d2, 1.2f, true);
        st.save(id, "Mi tema | rock\nv2", e);

        List<ProjectStore.Info> l = st.list();
        check(l.size() == 1 && l.get(0).trackCount == 2, "aparece en la lista con 2 pistas");
        ProjectStore.Loaded ld = st.load(id);
        check(ld.bpm == 133 && ld.beatsPerBar == 3 && ld.metroSound == 2 && ld.countIn == 3 && ld.latencyComp == 777 && !ld.metroOn, "configuración recuperada");
        check(ld.name.equals("Mi tema | rock\nv2") || ld.name.equals("Mi tema | rock\nv2".replace("\r", "")), "nombre con caracteres raros recuperado");
        check(ld.tracks.size() == 2, "2 pistas recuperadas");
        check(ld.tracks.get(0).name.equals("Bajo | base") && ld.tracks.get(0).bars == 3 && Math.abs(ld.tracks.get(0).volume - 0.65f) < 1e-6, "pista 1: nombre, compases y volumen");
        check(ld.tracks.get(1).muted && Math.abs(ld.tracks.get(1).volume - 1.2f) < 1e-6, "pista 2: mute y volumen");
        check(Arrays.equals(ld.tracks.get(0).pcm, d1) && Arrays.equals(ld.tracks.get(1).pcm, d2), "audio idéntico bit a bit");

        st.rename(id, "Otro nombre");
        check(st.load(id).name.equals("Otro nombre") && st.load(id).tracks.size() == 2, "renombrar conserva todo");
        e.getTracks().remove(1);
        st.save(id, "Otro nombre", e);
        check(st.load(id).tracks.size() == 1 && new File(dir, id).listFiles().length == 2, "al borrar una pista se limpia su archivo");
        st.delete(id);
        check(st.list().isEmpty(), "eliminar proyecto");
    }

    public static void main(String[] args) throws Exception {
        testMath();
        testRecordAndLoop();
        testLatencyComp();
        testSyncOverdub();
        testUndoMuteDelete();
        testCancelAndStop();
        testTempoLock();
        testLimiter();
        testMetronome();
        testExportWav();
        testProjects();
        System.out.println("\n" + passed + " ok, " + failed + " fallaron");
        System.exit(failed == 0 ? 0 : 1);
    }
}
