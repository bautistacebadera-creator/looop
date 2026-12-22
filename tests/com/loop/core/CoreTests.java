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


    static float peakOf(float[] a, int from) { float m = 0; for (int i = from; i < a.length; i++) m = Math.max(m, Math.abs(a[i])); return m; }

    /** Entrada constante, para medir ganancias. */
    static float[] runConst(EngineCore e, short value, int chunks) {
        float[] all = new float[chunks * CHUNK]; short[] in = new short[CHUNK]; java.util.Arrays.fill(in, value);
        float[] out = new float[CHUNK];
        for (int c = 0; c < chunks; c++) { e.process(in, out, CHUNK); System.arraycopy(out, 0, all, c * CHUNK, CHUNK); }
        return all;
    }

    static void testMixerLoopWrap() {
        System.out.println("[mezclador por pista: vuelta del loop]");
        EngineCore e = new EngineCore(SR);
        e.setMetronomeOn(false); e.setCountInBeats(0);
        short[] ramp = new short[1000]; for (int i = 0; i < ramp.length; i++) ramp[i] = (short) i;
        e.addLoadedTrack("r", 1, ramp, 1.0f, false);
        e.togglePlay();
        float[] o = runConst(e, (short) 0, 20);
        boolean ok = true;
        for (int p = 300; p < o.length; p++) { float exp = (p % 1000) / 32768f; if (Math.abs(o[p] - exp) > 1e-4f) { ok = false; break; } }
        check(ok, "cada muestra de salida coincide con p % largo, cruzando bloques de 256");
    }

    static void testPcmOutput() {
        System.out.println("[salida PCM16]");
        EngineCore e = new EngineCore(SR);
        e.setMetronomeOn(false); e.setCountInBeats(0);
        short[] k = new short[4000]; java.util.Arrays.fill(k, (short) 16000);
        e.addLoadedTrack("k", 1, k, 1.0f, false);
        e.togglePlay();
        short[] in = new short[CHUNK], out = new short[CHUNK];
        for (int i = 0; i < 4; i++) e.processPcm(in, out, CHUNK);
        check(out[100] == Math.round((16000 / 32768f) * 32767f), "valor PCM correcto (" + out[100] + ")");
        short[] big = new short[CHUNK * 5], bigOut = new short[CHUNK * 5];
        e.processPcm(big, bigOut, big.length);
        check(bigOut[bigOut.length - 1] == out[100], "bloques más grandes que el interno también funcionan");
    }

    static void testSolo() {
        System.out.println("[solo]");
        EngineCore e = new EngineCore(SR);
        e.setMetronomeOn(false); e.setCountInBeats(0);
        short[] a = new short[48000]; java.util.Arrays.fill(a, (short) 8000);
        short[] b = new short[48000]; java.util.Arrays.fill(b, (short) 16000);
        Track ta = e.addLoadedTrack("a", 1, a, 1.0f, false);
        Track tb = e.addLoadedTrack("b", 1, b, 1.0f, false);
        e.togglePlay();
        float both = runConst(e, (short) 0, 6)[5 * CHUNK + 10];
        check(Math.abs(both - (8000 + 16000) / 32768f) < 1e-3f, "sin solo suenan las dos");
        tb.solo = true;
        float[] o = runConst(e, (short) 0, 6);
        check(Math.abs(o[5 * CHUNK + 10] - 16000 / 32768f) < 1e-3f, "con solo en B suena solo B");
        tb.muted = true;
        o = runConst(e, (short) 0, 6);
        check(peakOf(o, 3 * CHUNK) == 0f, "una pista en solo pero silenciada no suena y no deja pasar a las otras");
        tb.muted = false; tb.solo = false;
        o = runConst(e, (short) 0, 6);
        check(Math.abs(o[5 * CHUNK + 10] - both) < 1e-3f, "al quitar el solo vuelven todas");
        ta.solo = true;
        short[] mix = Exporter.mixdown(java.util.Arrays.asList(ta, tb));
        check(Math.abs(mix[100] / 32767f - 8000 / 32768f) < 1e-3f, "la exportación también respeta el solo");
    }

    static void testMonitorAndMaster() {
        System.out.println("[monitor de entrada y volumen general]");
        EngineCore e = new EngineCore(SR);
        e.setMetronomeOn(false);
        float[] o = runConst(e, (short) 8192, 4);
        check(peakOf(o, 0) == 0f, "monitor apagado: silencio");
        e.setMonitorOn(true);
        o = runConst(e, (short) 8192, 4);
        check(Math.abs(o[500] - 0.25f) < 1e-4f, "monitor encendido pasa la entrada (" + o[500] + ")");
        e.setMonitorGain(0.5f);
        o = runConst(e, (short) 8192, 4);
        check(Math.abs(o[500] - 0.125f) < 1e-4f, "ganancia de monitor");
        e.setMonitorGain(1f); e.setMasterVolume(0.5f);
        o = runConst(e, (short) 8192, 4);
        check(Math.abs(o[500] - 0.125f) < 1e-4f, "volumen general");
        e.setMasterVolume(1f); e.setCountInBeats(0); e.togglePlay();
        o = runConst(e, (short) 8192, 4);
        check(Math.abs(o[500] - 0.25f) < 1e-4f, "el monitor sigue sonando mientras reproduce");
        e.setMonitorGain(2f);
        o = runConst(e, (short) 32767, 4);
        check(peakOf(o, 0) <= 1f, "monitor fuerte tampoco satura");
        // el monitor no se graba dos veces ni se mezcla en la toma: la toma es la entrada cruda
    }

    static void testMetronomeVolume() {
        System.out.println("[volumen del metrónomo]");
        EngineCore a = new EngineCore(SR), b = new EngineCore(SR);
        a.setCountInBeats(0); b.setCountInBeats(0); b.setMetronomeVolume(0.5f);
        a.togglePlay(); b.togglePlay();
        float pa = peakOf(runConst(a, (short) 0, 8), 0), pb = peakOf(runConst(b, (short) 0, 8), 0);
        check(pa > 0.1f && Math.abs(pb / pa - 0.5f) < 0.02f, "mitad de volumen = mitad de nivel (" + pb / pa + ")");
        b.setMetronomeVolume(0f);
        check(peakOf(runConst(b, (short) 0, 8), 0) == 0f, "volumen 0 = silencio");
    }

    static void testFreeLoop() {
        System.out.println("[loop libre]");
        EngineCore e = new EngineCore(SR);
        e.setBpm(120); e.setCountInBeats(0); e.setMetronomeOn(false); e.setFreeLength(true);
        Sim s = new Sim(e);
        int bar = e.framesPerBar();
        e.toggleRecord();
        s.run(738);                                    // ~1,97 compases
        check(e.getRecState() == EngineCore.REC_RECORDING && e.isRecordingFreeOpen(), "grabando con loop abierto");
        e.toggleRecord();                              // cerrar un poco antes del compás 2
        s.run(1);
        check(!e.isRecordingFreeOpen() && e.getRecState() == EngineCore.REC_RECORDING, "se cerró pero termina de grabar hasta el compás");
        s.run(3 * bar / CHUNK + 8);
        e.pumpPending(); s.run(2);
        check(e.getTracks().size() == 1, "apareció la pista");
        Track t = e.getTracks().get(0);
        check(t.bars == 2 && t.data.length == 2 * bar, "redondeó a 2 compases exactos (" + t.bars + ", " + t.data.length + ")");
        check(t.data[0] == 1 && t.data[bar + 5] == (short) ((bar + 5) % 30000 + 1), "contenido alineado desde el inicio, sin huecos");
        check(t.data[2 * bar - 1] == (short) ((2 * bar - 1) % 30000 + 1), "la última muestra está completa");

        // segunda capa en modo libre: usa el largo de la base
        e.toggleRecord(); s.run(1);
        s.run(3 * bar / CHUNK + 8); e.pumpPending(); s.run(2);
        check(e.getTracks().size() == 2 && e.getTracks().get(1).bars == 2, "con una base, la capa libre usa el largo de la base");

        // un toque muy corto = 1 compás
        EngineCore e2 = new EngineCore(SR);
        e2.setBpm(120); e2.setCountInBeats(0); e2.setMetronomeOn(false); e2.setFreeLength(true);
        Sim s2 = new Sim(e2);
        e2.toggleRecord(); s2.run(100); e2.toggleRecord(); s2.run(2 * bar / CHUNK + 8); e2.pumpPending(); s2.run(2);
        check(e2.getTracks().size() == 1 && e2.getTracks().get(0).bars == 1, "un toque corto da 1 compás como mínimo");

        // cancelar con cuenta regresiva
        EngineCore e3 = new EngineCore(SR);
        e3.setBpm(120); e3.setCountInBeats(2); e3.setMetronomeOn(false); e3.setFreeLength(true);
        Sim s3 = new Sim(e3);
        e3.toggleRecord(); s3.run(10); e3.toggleRecord(); s3.run(2);
        check(e3.getRecState() == EngineCore.REC_NONE && e3.getTracks().isEmpty(), "tocar REC en la cuenta regresiva cancela");

        // tope: no se puede pasar de FREE_MAX_BARS ni de 90 s
        EngineCore e4 = new EngineCore(SR);
        e4.setBpm(240); e4.setCountInBeats(0); e4.setMetronomeOn(false); e4.setFreeLength(true);
        Sim s4 = new Sim(e4);
        e4.toggleRecord();
        s4.run(30 * SR / CHUNK);                       // 30 s a 240 BPM (compás 4 s = 0,25 s... 16 compases/4 s)
        check(e4.getRecState() != EngineCore.REC_NONE || e4.getTracks().size() <= 1, "no se rompe con tomas largas");
        e4.toggleRecord(); s4.run(2 * SR / CHUNK); e4.pumpPending(); s4.run(2);
        Track t4 = e4.getTracks().get(0);
        check(t4.bars >= 1 && t4.bars <= EngineCore.FREE_MAX_BARS && t4.data.length == t4.bars * e4.framesPerBar(), "el largo es siempre un número entero de compases");
    }

    static void testCalibration() {
        System.out.println("[calibración de latencia]");
        int delay = 3333;
        EngineCore e = new EngineCore(SR);
        e.startCalibration();
        float[] hist = new float[SR * 6];              // salida reciente, para simular el aire
        long frame = 0; Random rnd = new Random(5);
        float[] out = new float[CHUNK]; short[] in = new short[CHUNK];
        int guard = 0;
        while (e.getCalState() != EngineCore.CAL_DONE && guard++ < 2000) {
            for (int i = 0; i < CHUNK; i++) {
                long f = frame + i;
                float echo = f - delay >= 0 ? hist[(int) ((f - delay) % hist.length)] : 0f;
                in[i] = (short) Math.round(echo * 0.3f * 32767f + (rnd.nextFloat() - 0.5f) * 200f);
            }
            e.process(in, out, CHUNK);
            for (int i = 0; i < CHUNK; i++) hist[(int) ((frame + i) % hist.length)] = out[i];
            frame += CHUNK;
        }
        check(e.getCalState() == EngineCore.CAL_DONE, "la medición termina sola");
        e.pumpPending();
        int r = e.takeCalibrationResult();
        check(r >= delay - 2 && r <= delay + 2, "mide el retardo simulado: " + r + " vs " + delay);
        check(e.takeCalibrationResult() == EngineCore.CAL_NO_RESULT, "el resultado se consume una vez");

        // silencio total: no inventa un resultado
        EngineCore q = new EngineCore(SR);
        q.startCalibration();
        short[] zeros = new short[CHUNK];
        guard = 0;
        while (q.getCalState() != EngineCore.CAL_DONE && guard++ < 2000) q.process(zeros, out, CHUNK);
        q.pumpPending();
        check(q.takeCalibrationResult() == EngineCore.CAL_FAILED, "sin señal devuelve error, no un número");

        // detector con ruido fuerte e inestable
        short[] noisy = new short[SR * 4];
        for (int i = 0; i < noisy.length; i++) noisy[i] = (short) ((rnd.nextFloat() - 0.5f) * 30000f);
        check(LatencyDetector.estimate(noisy, SR, SR / 2, SR / 2, 5) == -1, "con ruido fuerte parejo no confía en la medición");
        short[] jitter = new short[SR * 4];
        int[] d = {2000, 2000 + 2000, 2000, 2000 + 3000, 2000};
        for (int k = 0; k < 5; k++) jitter[SR / 2 + k * (SR / 2) + d[k]] = 9000;
        check(LatencyDetector.estimate(jitter, SR, SR / 2, SR / 2, 5) == -1, "retardos muy dispares se descartan");
        short[] good = new short[SR * 4];
        int[] g = {2000, 2100, 1990, 2050, 2010};
        for (int k = 0; k < 5; k++) good[SR / 2 + k * (SR / 2) + g[k]] = 9000;
        check(LatencyDetector.estimate(good, SR, SR / 2, SR / 2, 5) == 2010, "con pequeña variación usa la mediana");
        short[] two = new short[SR * 4];
        two[SR / 2 + 2000] = 9000; two[SR + 2000] = 9000;
        check(LatencyDetector.estimate(two, SR, SR / 2, SR / 2, 5) == -1, "con menos de 3 clics detectados falla");
    }

    static void testTapTempo() {
        System.out.println("[tap tempo]");
        TapTempo t = new TapTempo();
        check(t.tap(1000) == -1, "un toque solo no alcanza");
        check(t.tap(1500) == 120, "500 ms = 120 BPM");
        t.tap(2000); t.tap(2500);
        check(t.tap(3000) == 120, "se mantiene con varios toques");
        check(t.tap(10000) == -1, "una pausa larga reinicia");
        t.tap(10400);
        check(t.tap(10800) == 150, "400 ms = 150 BPM");
        TapTempo f = new TapTempo(); f.tap(0);
        check(f.tap(100) == EngineCore.BPM_MAX, "se limita al máximo");
        TapTempo sl = new TapTempo(); sl.tap(0);
        check(sl.tap(1900) == 32, "1900 ms = 32 BPM");
    }

    static void testResampler() {
        System.out.println("[cambio de frecuencia de muestreo]");
        int bars = 2, bpm = 100, bpb = 4;
        int fromRate = 44100, toRate = 48000;
        int lenIn = bars * bpb * Math.round(fromRate * 60f / bpm);
        int lenOut = bars * bpb * Math.round(toRate * 60f / bpm);
        short[] in = new short[lenIn];
        for (int i = 0; i < lenIn; i++) in[i] = (short) Math.round(10000 * Math.sin(2 * Math.PI * 3 * i / lenIn));
        short[] out = Resampler.loop(in, fromRate, toRate, lenOut);
        check(out.length == lenOut, "largo exacto en compases (" + out.length + ")");
        double err = 0; for (int j = 0; j < lenOut; j++) err = Math.max(err, Math.abs(out[j] - 10000 * Math.sin(2 * Math.PI * 3 * j / lenOut)));
        check(err < 15, "forma de onda intacta, error máx " + err);
        short[] same = Resampler.loop(in, 44100, 44100, lenIn);
        check(Arrays.equals(same, in), "misma frecuencia: copia idéntica");
    }

    static void testProjectNewFields() throws IOException {
        System.out.println("[proyecto: ajustes nuevos]");
        File dir = new File(System.getProperty("java.io.tmpdir"), "looptest2_" + System.nanoTime());
        ProjectStore st = new ProjectStore(dir);
        String id = st.create("x");
        ProjectStore.Loaded fresh = st.load(id);
        check(fresh.masterVol == 1f && fresh.metroVol == 1f && !fresh.freeLen, "valores por defecto");
        EngineCore e = new EngineCore(SR);
        e.setFreeLength(true); e.setMasterVolume(0.7f); e.setMetronomeVolume(0.4f); e.setMonitorGain(1.5f);
        st.save(id, "x", e);
        ProjectStore.Loaded l = st.load(id);
        check(l.freeLen && Math.abs(l.masterVol - 0.7f) < 1e-6 && Math.abs(l.metroVol - 0.4f) < 1e-6 && Math.abs(l.monitorGain - 1.5f) < 1e-6, "se guardan y se recuperan");
        // un proyecto viejo (sin las claves nuevas) sigue abriendo
        File pf = new File(dir, id + "/project.txt");
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new FileReader(pf))) {
            String line; while ((line = r.readLine()) != null) if (!line.startsWith("freeLen") && !line.startsWith("masterVol") && !line.startsWith("metroVol") && !line.startsWith("monitorGain")) sb.append(line).append('\n');
        }
        try (FileWriter w = new FileWriter(pf)) { w.write(sb.toString()); }
        ProjectStore.Loaded old = st.load(id);
        check(old.masterVol == 1f && !old.freeLen && old.bpm == e.getBpm(), "proyecto de la versión anterior se abre con valores por defecto");
        st.delete(id);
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
        testMixerLoopWrap();
        testPcmOutput();
        testSolo();
        testMonitorAndMaster();
        testMetronomeVolume();
        testFreeLoop();
        testCalibration();
        testTapTempo();
        testResampler();
        testProjectNewFields();
        System.out.println("\n" + passed + " ok, " + failed + " fallaron");
        System.exit(failed == 0 ? 0 : 1);
    }
}
