package com.loop.core;

import java.io.*;
import java.nio.charset.Charset;
import java.util.*;

/**
 * Guarda proyectos en  <raíz>/<id>/project.txt + track_<n>.pcm.
 * Formato de texto simple (clave=valor), con escritura atómica para no corromper al cerrar la app.
 */
public final class ProjectStore {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private final File root;

    public ProjectStore(File root) {
        this.root = root;
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
    }

    public static final class Info {
        public String id;
        public String name;
        public int trackCount;
        public long modified;
    }

    public static final class Loaded {
        public String name;
        public int bpm, beatsPerBar, countIn, metroSound, latencyComp, sampleRate, pendingBars;
        public boolean metroOn, freeLen;
        public float masterVol = 1f, metroVol = 1f, monitorGain = 1f;
        public final List<TrackData> tracks = new ArrayList<>();
    }

    public static final class TrackData {
        public String name;
        public int bars;
        public float volume;
        public boolean muted;
        public short[] pcm;
    }

    public String create(String name) throws IOException {
        String id = "p" + System.currentTimeMillis();
        File dir = new File(root, id);
        if (!dir.mkdirs()) throw new IOException("No se pudo crear la carpeta del proyecto");
        EngineCore empty = new EngineCore(48000);
        save(id, name, empty);
        return id;
    }

    public List<Info> list() {
        List<Info> out = new ArrayList<>();
        File[] dirs = root.listFiles();
        if (dirs == null) return out;
        for (File d : dirs) {
            File pf = new File(d, "project.txt");
            if (!d.isDirectory() || !pf.exists()) continue;
            try {
                Map<String, String> kv = readKv(pf);
                Info i = new Info();
                i.id = d.getName();
                i.name = kv.containsKey("name") ? unesc(kv.get("name")) : d.getName();
                i.trackCount = parseInt(kv.get("trackCount"), 0);
                i.modified = pf.lastModified();
                out.add(i);
            } catch (IOException ignored) { }
        }
        Collections.sort(out, new Comparator<Info>() {
            @Override public int compare(Info a, Info b) { return Long.compare(b.modified, a.modified); }
        });
        return out;
    }

    public void save(String id, String name, EngineCore e) throws IOException {
        File dir = new File(root, id);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("No se pudo crear " + dir);
        List<Track> ts = e.getTracks();
        StringBuilder sb = new StringBuilder();
        sb.append("version=1\n");
        sb.append("name=").append(esc(name)).append('\n');
        sb.append("sampleRate=").append(e.sampleRate).append('\n');
        sb.append("bpm=").append(e.getBpm()).append('\n');
        sb.append("beatsPerBar=").append(e.getBeatsPerBar()).append('\n');
        sb.append("countIn=").append(e.getCountInBeats()).append('\n');
        sb.append("metroOn=").append(e.isMetronomeOn()).append('\n');
        sb.append("metroSound=").append(e.getMetronomeSound()).append('\n');
        sb.append("latencyComp=").append(e.getLatencyCompFrames()).append('\n');
        sb.append("pendingBars=").append(e.getPendingBars()).append('\n');
        sb.append("freeLen=").append(e.isFreeLength()).append('\n');
        sb.append("masterVol=").append(e.getMasterVolume()).append('\n');
        sb.append("metroVol=").append(e.getMetronomeVolume()).append('\n');
        sb.append("monitorGain=").append(e.getMonitorGain()).append('\n');
        sb.append("trackCount=").append(ts.size()).append('\n');
        Set<String> keep = new HashSet<>();
        int n = 0;
        for (Track t : ts) {
            String file = "track_" + t.id + ".pcm";
            keep.add(file);
            File pcm = new File(dir, file);
            if (!pcm.exists() || pcm.length() != (long) t.data.length * 2) PcmIO.write(pcm, t.data);
            sb.append("track.").append(n).append('=')
              .append(esc(t.name)).append('|').append(t.bars).append('|')
              .append(t.volume).append('|').append(t.muted).append('|').append(file).append('\n');
            n++;
        }
        writeAtomic(new File(dir, "project.txt"), sb.toString());
        File[] all = dir.listFiles();
        if (all != null) for (File f : all)
            if (f.getName().endsWith(".pcm") && !keep.contains(f.getName())) f.delete();
    }

    public Loaded load(String id) throws IOException {
        File dir = new File(root, id);
        Map<String, String> kv = readKv(new File(dir, "project.txt"));
        Loaded l = new Loaded();
        l.name = kv.containsKey("name") ? unesc(kv.get("name")) : id;
        l.sampleRate = parseInt(kv.get("sampleRate"), 48000);
        l.bpm = parseInt(kv.get("bpm"), 100);
        l.beatsPerBar = parseInt(kv.get("beatsPerBar"), 4);
        l.countIn = parseInt(kv.get("countIn"), 4);
        l.metroOn = !"false".equals(kv.get("metroOn"));
        l.metroSound = parseInt(kv.get("metroSound"), 0);
        l.latencyComp = parseInt(kv.get("latencyComp"), 0);
        l.pendingBars = parseInt(kv.get("pendingBars"), 4);
        l.freeLen = "true".equals(kv.get("freeLen"));
        l.masterVol = parseFloat(kv.get("masterVol"), 1f);
        l.metroVol = parseFloat(kv.get("metroVol"), 1f);
        l.monitorGain = parseFloat(kv.get("monitorGain"), 1f);
        int count = parseInt(kv.get("trackCount"), 0);
        for (int i = 0; i < count; i++) {
            String line = kv.get("track." + i);
            if (line == null) continue;
            String[] p = line.split("\\|", -1);
            if (p.length < 5) continue;
            TrackData td = new TrackData();
            td.name = unesc(p[0]);
            td.bars = parseInt(p[1], 1);
            td.volume = parseFloat(p[2], 0.8f);
            td.muted = "true".equals(p[3]);
            td.pcm = PcmIO.read(new File(dir, p[4]));
            l.tracks.add(td);
        }
        return l;
    }

    public void rename(String id, String newName) throws IOException {
        File pf = new File(root, id + "/project.txt");
        Map<String, String> kv = readKv(pf);
        kv.put("name", esc(newName));
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> en : kv.entrySet()) sb.append(en.getKey()).append('=').append(en.getValue()).append('\n');
        writeAtomic(pf, sb.toString());
    }

    public void delete(String id) {
        File dir = new File(root, id);
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) f.delete();
        dir.delete();
    }

    // ---- util ----
    private static String esc(String s) { return s.replace("\\", "\\\\").replace("|", "\\p").replace("\n", "\\n").replace("\r", ""); }
    private static String unesc(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char d = s.charAt(++i);
                sb.append(d == 'p' ? '|' : d == 'n' ? '\n' : d);
            } else sb.append(c);
        }
        return sb.toString();
    }
    private static int parseInt(String s, int def) { try { return s == null ? def : Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return def; } }
    private static float parseFloat(String s, float def) { try { return s == null ? def : Float.parseFloat(s.trim()); } catch (NumberFormatException e) { return def; } }

    private static Map<String, String> readKv(File f) throws IOException {
        Map<String, String> m = new LinkedHashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), UTF8))) {
            String line;
            while ((line = r.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq > 0) m.put(line.substring(0, eq), line.substring(eq + 1));
            }
        }
        return m;
    }

    private static void writeAtomic(File f, String text) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream os = new FileOutputStream(tmp)) { os.write(text.getBytes(UTF8)); os.getFD().sync(); }
        if (f.exists() && !f.delete()) throw new IOException("No se pudo reemplazar " + f);
        if (!tmp.renameTo(f)) throw new IOException("No se pudo renombrar " + tmp);
    }
}
