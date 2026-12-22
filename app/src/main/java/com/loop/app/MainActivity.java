package com.loop.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.loop.core.EngineCore;
import com.loop.core.Exporter;
import com.loop.core.Metronome;
import com.loop.core.ProjectStore;
import com.loop.core.Resampler;
import com.loop.core.TapTempo;
import com.loop.core.Track;
import com.loop.core.WavWriter;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    // ---- Paleta: monocromo + un acento ----
    static final int BG = 0xFF0E0E10, PANEL = 0xFF18181B, PANEL2 = 0xFF222226, LINE = 0xFF2E2E33;
    static final int TEXT = 0xFFE8E8EA, DIM = 0xFF8A8A92, ACCENT = 0xFFFF4B3E;
    static final int[] TRACK_COLORS = {0xFFE8E8EA, 0xFFB9B9C2, 0xFF9AA7B8, 0xFFB8A99A, 0xFF9AB8A9, 0xFFB89AA9};
    static final int REQ_MIC = 11, REQ_EXPORT = 22;
    static final int TAG_FREE = -2, TAG_CUSTOM = -1;

    private ProjectStore store;
    private EngineCore engine;
    private AudioBackend audio;
    private SharedPreferences prefs;
    private String currentId, currentName;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final TapTempo tapTempo = new TapTempo();
    private FrameLayout root;

    // Looper UI
    private TextView posText, bpmText, nameText, infoText;
    private Button recBtn, playBtn, metroBtn, monBtn;
    private LinearLayout trackList;
    private final List<Button> barChips = new ArrayList<>();
    private LevelBar levelBar;
    private final List<TrackRow> rows = new ArrayList<>();
    private int lastTrackSig = -1;
    private int lastSavedTrackCount = -1;
    private boolean looperVisible = false;
    private String pendingOpenId;
    private long blinkT = 0;
    private String shownError;
    private long lastRestartMs = 0;

    // Calibración
    private AlertDialog calDialog;
    private Runnable calPoll;

    // =====================================================================
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("loop", Context.MODE_PRIVATE);
        store = new ProjectStore(new java.io.File(getFilesDir(), "projects"));
        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        setContentView(root);
        Warmup.start();
        showHome();
    }

    @Override
    protected void onPause() {
        super.onPause();
        abortCalibration();
        if (looperVisible && engine != null) {
            engine.stop();
            saveNow();
            if (audio != null) audio.stop();
        }
        ui.removeCallbacks(ticker);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (looperVisible && engine != null) {
            startAudio();
            ui.removeCallbacks(ticker);
            ui.post(ticker);
        }
    }

    @Override
    public void onBackPressed() {
        if (looperVisible) closeProject(); else super.onBackPressed();
    }

    // =====================================================================
    //  Utilidades de UI
    // =====================================================================
    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    GradientDrawable rect(int color, int radiusDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) g.setStroke(dp(1), strokeColor);
        return g;
    }

    Button btn(String text, int fill, int textColor, int textSp) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(textColor);
        b.setTextSize(textSp);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(rect(fill, 14, fill == PANEL2 ? LINE : 0));
        b.setStateListAnimator(null);
        b.setMinHeight(0); b.setMinimumHeight(0); b.setMinWidth(0); b.setMinimumWidth(0);
        b.setPadding(dp(12), dp(10), dp(12), dp(10));
        return b;
    }

    TextView label(String t, int sp, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(t); v.setTextSize(sp); v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        return v;
    }

    LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    void promptText(String title, String initial, final TextCb cb) {
        final EditText et = new EditText(this);
        et.setText(initial); et.setSelectAllOnFocus(true);
        et.setSingleLine(true);
        new AlertDialog.Builder(this).setTitle(title).setView(wrap(et))
                .setPositiveButton("Aceptar", (d, w) -> { String s = et.getText().toString().trim(); if (!s.isEmpty()) cb.on(s); })
                .setNegativeButton("Cancelar", null).show();
    }

    void promptNumber(String title, int initial, final int min, final int max, final IntCb cb) {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(initial)); et.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this).setTitle(title + " (" + min + "–" + max + ")").setView(wrap(et))
                .setPositiveButton("Aceptar", (d, w) -> {
                    try { int v = Integer.parseInt(et.getText().toString().trim()); cb.on(Math.max(min, Math.min(max, v))); }
                    catch (NumberFormatException e) { toast("Número inválido"); }
                })
                .setNegativeButton("Cancelar", null).show();
    }

    View wrap(View v) {
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(20), dp(8), dp(20), 0);
        f.addView(v);
        return f;
    }

    interface TextCb { void on(String s); }
    interface IntCb { void on(int v); }

    int deviceRate() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            int r = Integer.parseInt(am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE));
            if (r >= 8000 && r <= 192000) return r;
        } catch (Exception ignored) { }
        return 48000;
    }

    // =====================================================================
    //  Pantalla de inicio: proyectos
    // =====================================================================
    void showHome() {
        looperVisible = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root.removeAllViews();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(36), dp(20), dp(20));
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));

        TextView title = label("LOOP", 34, TEXT, true);
        title.setLetterSpacing(0.3f);
        col.addView(title);
        col.addView(label("Pedal de loop multipista", 13, DIM, false));

        Button nuevo = btn("＋  NUEVO PROYECTO", ACCENT, Color.WHITE, 16);
        LinearLayout.LayoutParams nlp = lp(-1, dp(60), 0);
        nlp.topMargin = dp(24); nlp.bottomMargin = dp(16);
        col.addView(nuevo, nlp);
        nuevo.setOnClickListener(v -> promptText("Nombre del proyecto", "Proyecto " + (store.list().size() + 1), name -> {
            try {
                String id = store.create(name);
                openProject(id);
            } catch (Exception e) { toast("No se pudo crear: " + e.getMessage()); }
        }));

        col.addView(label("PROYECTOS", 12, DIM, true));
        ScrollView sv = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        col.addView(sv, lp(-1, 0, 1f));

        List<ProjectStore.Info> infos = store.list();
        if (infos.isEmpty()) {
            TextView t = label("Todavía no tenés proyectos.\nCreá uno y empezá a loopear.", 14, DIM, false);
            t.setPadding(0, dp(24), 0, 0);
            list.addView(t);
        }
        for (final ProjectStore.Info info : infos) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(rect(PANEL, 14, LINE));
            row.setPadding(dp(16), dp(14), dp(8), dp(14));
            LinearLayout.LayoutParams rlp = lp(-1, -2, 0);
            rlp.topMargin = dp(10);
            list.addView(row, rlp);

            LinearLayout txt = new LinearLayout(this);
            txt.setOrientation(LinearLayout.VERTICAL);
            txt.addView(label(info.name, 17, TEXT, true));
            txt.addView(label(info.trackCount + (info.trackCount == 1 ? " pista" : " pistas"), 12, DIM, false));
            row.addView(txt, lp(0, -2, 1f));
            txt.setOnClickListener(v -> openProject(info.id));

            Button more = btn("⋯", PANEL, TEXT, 20);
            more.setBackground(null);
            row.addView(more, lp(dp(52), dp(48), 0));
            more.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle(info.name)
                    .setItems(new String[]{"Abrir", "Cambiar nombre", "Eliminar"}, (d, which) -> {
                        if (which == 0) openProject(info.id);
                        else if (which == 1) promptText("Nuevo nombre", info.name, nn -> {
                            try { store.rename(info.id, nn); showHome(); } catch (Exception e) { toast("Error: " + e.getMessage()); }
                        });
                        else new AlertDialog.Builder(this).setTitle("¿Eliminar \"" + info.name + "\"?")
                                .setMessage("Se borran todas sus pistas. No se puede deshacer.")
                                .setPositiveButton("Eliminar", (d2, w2) -> { store.delete(info.id); showHome(); })
                                .setNegativeButton("Cancelar", null).show();
                    }).show());
        }
    }

    // =====================================================================
    //  Abrir / cerrar proyecto
    // =====================================================================
    void openProject(String id) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingOpenId = id;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        try {
            ProjectStore.Loaded l = store.load(id);
            final int rate = deviceRate();
            EngineCore e = new EngineCore(rate);
            e.setBpm(l.bpm); e.setBeatsPerBar(l.beatsPerBar);
            e.setCountInBeats(l.countIn); e.setMetronomeOn(l.metroOn);
            e.setMetronomeSound(l.metroSound); e.setLatencyCompFrames(l.latencyComp);
            e.setMasterVolume(l.masterVol); e.setMetronomeVolume(l.metroVol); e.setMonitorGain(l.monitorGain);
            e.setPendingBars(l.pendingBars); e.setFreeLength(l.freeLen);
            for (ProjectStore.TrackData t : l.tracks) {
                short[] pcm = t.pcm;
                if (l.sampleRate != rate) // el proyecto se grabó en otro equipo: se adapta al largo exacto en compases
                    pcm = Resampler.loop(pcm, l.sampleRate, rate, t.bars * e.framesPerBar());
                e.addLoadedTrack(t.name, t.bars, pcm, t.volume, t.muted);
            }
            engine = e; currentId = id; currentName = l.name;
        } catch (Exception ex) {
            toast("No se pudo abrir el proyecto: " + ex.getMessage());
            return;
        }
        showLooper();
        startAudio();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_MIC) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED && pendingOpenId != null) {
                String id = pendingOpenId; pendingOpenId = null; openProject(id);
            } else toast("LOOP necesita el micrófono para grabar.");
        }
    }

    /** Arranca Oboe; si no se puede (o el usuario lo pidió), usa el motor clásico. */
    void startAudio() {
        shownError = null;
        audio = null;
        boolean wantClassic = prefs.getInt("engine", 0) == 1;
        if (!wantClassic && NativeAudio.LOADED) {
            AudioBackend nb = new NativeAudio(engine);
            String err = nb.start(this);
            if (err == null) audio = nb;
            else toast("Oboe no arrancó (" + err + "). Uso el motor clásico.");
        }
        if (audio == null) {
            AudioBackend jb = new AudioIO(engine);
            String err = jb.start(this);
            if (err != null) {
                new AlertDialog.Builder(this).setTitle("Audio").setMessage(err).setPositiveButton("OK", null).show();
                return;
            }
            audio = jb;
        }
        applyLatency();
    }

    void restartAudio() {
        lastRestartMs = SystemClock.elapsedRealtime();
        if (audio != null) audio.stop();
        startAudio();
    }

    /** Compensación: la medida (si hay) o una estimación hasta que se mida. */
    void applyLatency() {
        if (audio == null || engine == null) return;
        int ms = prefs.getInt("cal_" + audio.name(), -1);
        int frames = ms >= 0 ? ms * engine.sampleRate / 1000 : audio.estimateRoundTripFrames();
        engine.setLatencyCompFrames(frames);
        refreshInfo();
    }

    void refreshInfo() {
        if (infoText == null || audio == null || engine == null) return;
        int ms = Math.round(engine.getLatencyCompFrames() * 1000f / engine.sampleRate);
        boolean measured = prefs.getInt("cal_" + audio.name(), -1) >= 0;
        infoText.setText(audio.name() + " · latencia " + ms + " ms" + (measured ? "" : " (estimada)"));
    }

    void saveNow() {
        if (engine == null || currentId == null) return;
        final EngineCore e = engine; final String id = currentId, name = currentName;
        lastSavedTrackCount = e.getTracks().size();
        io.execute(() -> { try { store.save(id, name, e); } catch (Exception ex) { /* se reintenta en el próximo guardado */ } });
    }

    void closeProject() {
        ui.removeCallbacks(ticker);
        abortCalibration();
        if (engine != null) engine.stop();
        saveNow();
        if (audio != null) audio.stop();
        audio = null;
        engine = null; currentId = null;
        looperVisible = false;
        // El ejecutor es de un solo hilo: este aviso corre recién cuando terminó el guardado.
        io.execute(() -> ui.post(this::showHome));
    }

    // =====================================================================
    //  Pantalla del looper
    // =====================================================================
    void showLooper() {
        looperVisible = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root.removeAllViews();
        rows.clear(); barChips.clear(); lastTrackSig = -1; lastSavedTrackCount = engine.getTracks().size();

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), dp(26), dp(14), dp(14));
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));

        // --- Barra superior ---
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        Button back = btn("‹", PANEL2, TEXT, 22);
        back.setOnClickListener(v -> closeProject());
        top.addView(back, lp(dp(48), dp(44), 0));
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        names.setPadding(dp(12), 0, dp(8), 0);
        nameText = label(currentName, 17, TEXT, true);
        nameText.setSingleLine(true);
        nameText.setOnClickListener(v -> promptText("Nombre del proyecto", currentName, nn -> {
            currentName = nn; nameText.setText(nn);
            try { store.rename(currentId, nn); } catch (Exception e) { toast("Error: " + e.getMessage()); }
            saveNow();
        }));
        names.addView(nameText);
        infoText = label("", 11, DIM, false);
        infoText.setSingleLine(true);
        names.addView(infoText);
        top.addView(names, lp(0, -2, 1f));
        Button exp = btn("EXPORTAR", PANEL2, TEXT, 13);
        exp.setOnClickListener(v -> startExport());
        top.addView(exp, lp(-2, dp(44), 0));
        col.addView(top, lp(-1, -2, 0));

        // --- Tempo / metrónomo / ajustes ---
        LinearLayout tempo = new LinearLayout(this);
        tempo.setGravity(Gravity.CENTER_VERTICAL);
        tempo.setBackground(rect(PANEL, 14, LINE));
        tempo.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams tlp = lp(-1, -2, 0); tlp.topMargin = dp(12);
        col.addView(tempo, tlp);

        Button bm = btn("−", PANEL2, TEXT, 18); tempo.addView(bm, lp(dp(40), dp(40), 0));
        LinearLayout bpmBox = new LinearLayout(this);
        bpmBox.setOrientation(LinearLayout.VERTICAL);
        bpmBox.setGravity(Gravity.CENTER_HORIZONTAL);
        bpmBox.addView(label("BPM", 9, DIM, true));
        bpmText = label("", 20, TEXT, true); bpmText.setGravity(Gravity.CENTER);
        bpmBox.addView(bpmText);
        tempo.addView(bpmBox, lp(dp(56), -2, 0));
        Button bp = btn("+", PANEL2, TEXT, 18); tempo.addView(bp, lp(dp(40), dp(40), 0));
        bm.setOnClickListener(v -> changeBpm(-1));
        bp.setOnClickListener(v -> changeBpm(+1));
        bpmText.setOnClickListener(v -> {
            if (engine.isTempoLocked()) { toast("Para cambiar el BPM borrá todas las pistas"); return; }
            promptNumber("BPM", engine.getBpm(), EngineCore.BPM_MIN, EngineCore.BPM_MAX, n -> { engine.setBpm(n); refreshTempo(); saveNow(); });
        });
        Button tap = btn("TAP", PANEL2, TEXT, 12);
        tap.setOnClickListener(v -> {
            int b = tapTempo.tap(SystemClock.elapsedRealtime());
            if (b < 0) return;
            if (engine.isTempoLocked()) { toast("Para cambiar el BPM borrá todas las pistas"); return; }
            engine.setBpm(b); refreshTempo(); saveNow();
        });
        LinearLayout.LayoutParams tapLp = lp(dp(50), dp(40), 0); tapLp.leftMargin = dp(8);
        tempo.addView(tap, tapLp);

        View fill = new View(this); tempo.addView(fill, lp(0, 1, 1f));
        metroBtn = btn("METRO", PANEL2, TEXT, 12);
        metroBtn.setOnClickListener(v -> { engine.setMetronomeOn(!engine.isMetronomeOn()); refreshMetro(); saveNow(); });
        tempo.addView(metroBtn, lp(-2, dp(40), 0));
        Button cfg = btn("⚙", PANEL2, TEXT, 18);
        cfg.setOnClickListener(v -> showSettings());
        LinearLayout.LayoutParams clp = lp(dp(44), dp(40), 0); clp.leftMargin = dp(6);
        tempo.addView(cfg, clp);

        // --- Duración en compases ---
        TextView cap = label("DURACIÓN DE CADA CAPA, EN COMPASES  ·  ∞ = LIBRE", 10, DIM, true);
        LinearLayout.LayoutParams caplp = lp(-1, -2, 0); caplp.topMargin = dp(10); caplp.leftMargin = dp(4);
        col.addView(cap, caplp);
        LinearLayout bars = new LinearLayout(this);
        bars.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blp = lp(-1, -2, 0); blp.topMargin = dp(4);
        col.addView(bars, blp);
        addChip(bars, "∞", TAG_FREE, 0);
        int[] opts = {1, 2, 4, 8, 16, 32};
        for (int o : opts) addChip(bars, String.valueOf(o), o, 4);
        addChip(bars, "✎", TAG_CUSTOM, 4);

        // --- Posición, monitor y nivel de entrada ---
        LinearLayout pos = new LinearLayout(this);
        pos.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams plp = lp(-1, -2, 0); plp.topMargin = dp(12);
        col.addView(pos, plp);
        posText = label("1 · 1", 30, TEXT, true);
        posText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pos.addView(posText, lp(0, -2, 1f));
        monBtn = btn("MONITOR", PANEL2, TEXT, 11);
        monBtn.setOnClickListener(v -> {
            boolean on = !engine.isMonitorOn();
            engine.setMonitorOn(on);
            if (on) toast("Monitor activo: usá auriculares para evitar acople");
            refreshMonitor();
        });
        LinearLayout.LayoutParams mlp = lp(-2, dp(34), 0); mlp.rightMargin = dp(8);
        pos.addView(monBtn, mlp);
        levelBar = new LevelBar(this);
        pos.addView(levelBar, lp(dp(70), dp(10), 0));

        // --- Lista de pistas ---
        ScrollView sv = new ScrollView(this);
        trackList = new LinearLayout(this);
        trackList.setOrientation(LinearLayout.VERTICAL);
        sv.addView(trackList);
        LinearLayout.LayoutParams slp = lp(-1, 0, 1f); slp.topMargin = dp(6);
        col.addView(sv, slp);

        // --- Controles grandes ---
        LinearLayout bottom = new LinearLayout(this);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams bl2 = lp(-1, dp(84), 0); bl2.topMargin = dp(10);
        col.addView(bottom, bl2);
        Button undo = btn("↶\nDESHACER", PANEL2, TEXT, 12);
        undo.setOnClickListener(v -> engine.undoLast());
        bottom.addView(undo, lp(0, -1, 1f));
        recBtn = btn("REC", ACCENT, Color.WHITE, 22);
        recBtn.setOnClickListener(v -> engine.toggleRecord());
        LinearLayout.LayoutParams rl = lp(0, -1, 1.6f); rl.leftMargin = dp(8); rl.rightMargin = dp(8);
        bottom.addView(recBtn, rl);
        playBtn = btn("▶\nPLAY", PANEL2, TEXT, 12);
        playBtn.setOnClickListener(v -> engine.togglePlay());
        bottom.addView(playBtn, lp(0, -1, 1f));

        refreshTempo(); refreshMetro(); refreshBars(); refreshMonitor(); refreshInfo();
        ui.removeCallbacks(ticker);
        ui.post(ticker);
    }

    void addChip(LinearLayout bars, String text, final int tag, int leftMarginDp) {
        Button c = btn(text, PANEL2, TEXT, 13);
        c.setPadding(0, dp(8), 0, dp(8));
        c.setTag(tag);
        c.setOnClickListener(v -> {
            if (tag == TAG_FREE) {
                engine.setFreeLength(true);
                toast("Libre: la 1ª capa dura hasta que toques REC de nuevo. Las siguientes usan su largo.");
            } else if (tag == TAG_CUSTOM) {
                promptNumber("Compases", engine.getPendingBars(), 1, 256, n -> { engine.setPendingBars(n); refreshBars(); saveNow(); });
                return;
            } else engine.setPendingBars(tag);
            refreshBars(); saveNow();
        });
        LinearLayout.LayoutParams cl = lp(0, dp(40), 1f); cl.leftMargin = dp(leftMarginDp);
        bars.addView(c, cl);
        barChips.add(c);
    }

    void changeBpm(int d) {
        if (engine.isTempoLocked()) { toast("Para cambiar el BPM borrá todas las pistas"); return; }
        engine.setBpm(engine.getBpm() + d); refreshTempo(); saveNow();
    }

    void refreshTempo() {
        bpmText.setText(String.valueOf(engine.getBpm()));
        bpmText.setAlpha(engine.isTempoLocked() ? 0.45f : 1f);
    }

    void refreshMetro() {
        boolean on = engine.isMetronomeOn();
        metroBtn.setText(on ? "METRO ●" : "METRO ○");
        metroBtn.setTextColor(on ? ACCENT : TEXT);
    }

    void refreshMonitor() {
        boolean on = engine.isMonitorOn();
        monBtn.setText(on ? "MONITOR ●" : "MONITOR ○");
        monBtn.setTextColor(on ? ACCENT : TEXT);
    }

    void refreshBars() {
        boolean free = engine.isFreeLength();
        int sel = engine.getPendingBars();
        boolean isPreset = false;
        Button custom = null;
        for (Button c : barChips) {
            int tag = (Integer) c.getTag();
            if (tag == TAG_CUSTOM) custom = c;
            boolean on = free ? tag == TAG_FREE : tag == sel;
            if (on && tag != TAG_FREE && tag != TAG_CUSTOM) isPreset = true;
            c.setBackground(rect(on ? TEXT : PANEL2, 14, on ? 0 : LINE));
            c.setTextColor(on ? BG : TEXT);
        }
        if (custom != null) {
            if (!free && !isPreset) {
                custom.setText(String.valueOf(sel));
                custom.setBackground(rect(TEXT, 14, 0)); custom.setTextColor(BG);
            } else custom.setText("✎");
        }
    }

    // =====================================================================
    //  Ajustes
    // =====================================================================
    TextView section(String t) {
        TextView v = label(t, 11, ACCENT, true);
        v.setPadding(0, dp(20), 0, dp(4));
        return v;
    }

    interface SliderCb { void on(int p); }

    /** Etiqueta + deslizador; cb recibe el progreso y devuelve el texto de la etiqueta por medio de fmt. */
    SeekBar slider(LinearLayout box, final TextView lab, final String prefix, final String suffix, int max, int progress, final SliderCb cb) {
        lab.setText(prefix + progress + suffix);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max); sb.setProgress(progress);
        sb.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override void changed(int p) { lab.setText(prefix + p + suffix); cb.on(p); }
        });
        box.addView(lab);
        box.addView(sb);
        return sb;
    }

    void showSettings() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(0), dp(20), dp(8));
        sv.addView(box);

        // ---- Metrónomo ----
        box.addView(section("METRÓNOMO"));
        Spinner sp = new Spinner(this);
        sp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, Metronome.SOUND_NAMES));
        sp.setSelection(engine.getMetronomeSound());
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { engine.setMetronomeSound(pos); }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        box.addView(sp);
        TextView mvl = label("", 13, TEXT, false); mvl.setPadding(0, dp(10), 0, 0);
        slider(box, mvl, "Volumen: ", "%", 150, Math.round(engine.getMetronomeVolume() * 100), p -> engine.setMetronomeVolume(p / 100f));
        TextView cil = label("", 13, TEXT, false); cil.setPadding(0, dp(10), 0, 0);
        slider(box, cil, "Cuenta regresiva: ", " tiempos", 8, engine.getCountInBeats(), p -> engine.setCountInBeats(p));

        LinearLayout bpbRow = new LinearLayout(this);
        bpbRow.setGravity(Gravity.CENTER_VERTICAL);
        bpbRow.setPadding(0, dp(10), 0, 0);
        bpbRow.addView(label("Tiempos por compás", 13, TEXT, false), lp(0, -2, 1f));
        final TextView bpbVal = label(String.valueOf(engine.getBeatsPerBar()), 18, TEXT, true);
        bpbVal.setGravity(Gravity.CENTER);
        Button bmn = btn("−", PANEL2, TEXT, 16), bpl = btn("+", PANEL2, TEXT, 16);
        bmn.setOnClickListener(v -> {
            if (engine.isTempoLocked()) { toast("Para cambiar el compás borrá todas las pistas"); return; }
            engine.setBeatsPerBar(engine.getBeatsPerBar() - 1); bpbVal.setText(String.valueOf(engine.getBeatsPerBar()));
        });
        bpl.setOnClickListener(v -> {
            if (engine.isTempoLocked()) { toast("Para cambiar el compás borrá todas las pistas"); return; }
            engine.setBeatsPerBar(engine.getBeatsPerBar() + 1); bpbVal.setText(String.valueOf(engine.getBeatsPerBar()));
        });
        bpbRow.addView(bmn, lp(dp(40), dp(38), 0));
        bpbRow.addView(bpbVal, lp(dp(40), -2, 0));
        bpbRow.addView(bpl, lp(dp(40), dp(38), 0));
        box.addView(bpbRow);

        // ---- Entrada ----
        box.addView(section("ENTRADA"));
        final Switch mon = new Switch(this);
        mon.setText("Escuchar mi instrumento (monitor)");
        mon.setTextColor(TEXT);
        mon.setChecked(engine.isMonitorOn());
        mon.setOnCheckedChangeListener((b, on) -> { engine.setMonitorOn(on); refreshMonitor(); });
        box.addView(mon);
        TextView mgl = label("", 13, TEXT, false); mgl.setPadding(0, dp(8), 0, 0);
        slider(box, mgl, "Nivel del monitor: ", "%", 200, Math.round(engine.getMonitorGain() * 100), p -> engine.setMonitorGain(p / 100f));
        TextView mh = label("Usá auriculares: con el parlante el micrófono se escucha a sí mismo y chifla.", 11, DIM, false);
        mh.setPadding(0, dp(4), 0, 0);
        box.addView(mh);

        // ---- Salida ----
        box.addView(section("SALIDA"));
        TextView ovl = label("", 13, TEXT, false);
        slider(box, ovl, "Volumen general: ", "%", 150, Math.round(engine.getMasterVolume() * 100), p -> engine.setMasterVolume(p / 100f));

        // ---- Latencia ----
        box.addView(section("LATENCIA"));
        final int rate = engine.sampleRate;
        TextView ll = label("", 13, TEXT, false);
        int curMs = Math.round(engine.getLatencyCompFrames() * 1000f / rate);
        slider(box, ll, "Compensación: ", " ms", 250, Math.min(250, curMs), p -> {
            engine.setLatencyCompFrames(p * rate / 1000);
            if (audio != null) prefs.edit().putInt("cal_" + audio.name(), p).apply();
            refreshInfo();
        });
        TextView lh = label("Corrige el retraso entre lo que tocás y lo que se graba. Solo afecta a las próximas grabaciones.", 11, DIM, false);
        lh.setPadding(0, dp(4), 0, dp(8));
        box.addView(lh);
        Button meas = btn("MEDIR AUTOMÁTICAMENTE", ACCENT, Color.WHITE, 13);
        meas.setOnClickListener(v -> startCalibrationFlow());
        box.addView(meas, lp(-1, dp(46), 0));
        final TextView desc = label(audio != null ? audio.describe() : "", 11, DIM, false);
        desc.setPadding(0, dp(8), 0, 0);
        box.addView(desc);

        // ---- Motor de audio ----
        box.addView(section("MOTOR DE AUDIO"));
        Spinner eng = new Spinner(this);
        eng.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Automático (Oboe, el más rápido)", "Compatibilidad (clásico)"}));
        final int curEngine = prefs.getInt("engine", 0);
        eng.setSelection(curEngine);
        eng.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            boolean first = true;
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (first) { first = false; return; }
                if (pos == prefs.getInt("engine", 0)) return;
                prefs.edit().putInt("engine", pos).apply();
                restartAudio();
                desc.setText(audio != null ? audio.describe() : "");
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        box.addView(eng);
        TextView eh = label("Si notás chasquidos o la app falla al grabar, probá el modo de compatibilidad.", 11, DIM, false);
        eh.setPadding(0, dp(4), 0, 0);
        box.addView(eh);

        new AlertDialog.Builder(this).setTitle("Ajustes").setView(sv)
                .setPositiveButton("Listo", (d, w) -> { refreshInfo(); saveNow(); }).show();
    }

    abstract static class SimpleSeek implements SeekBar.OnSeekBarChangeListener {
        abstract void changed(int p);
        @Override public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) changed(p); }
        @Override public void onStartTrackingTouch(SeekBar s) { }
        @Override public void onStopTrackingTouch(SeekBar s) { }
    }

    // =====================================================================
    //  Calibración automática de latencia
    // =====================================================================
    void startCalibrationFlow() {
        new AlertDialog.Builder(this).setTitle("Medir latencia")
                .setMessage("1. Sacá los auriculares: el sonido tiene que salir por el parlante del celular y volver al micrófono.\n"
                        + "2. Subí el volumen de medios a más de la mitad.\n"
                        + "3. Quedate en silencio. Vas a escuchar 5 clics.\n\n"
                        + "Con auriculares Bluetooth no sirve.")
                .setPositiveButton("Medir", (d, w) -> runCalibration())
                .setNegativeButton("Cancelar", null).show();
    }

    void runCalibration() {
        if (engine == null || audio == null) { toast("El audio no está activo"); return; }
        engine.stop();
        engine.startCalibration();
        calDialog = new AlertDialog.Builder(this).setTitle("Midiendo…")
                .setMessage("Escuchá los clics y no hagas ruido.")
                .setCancelable(false)
                .setNegativeButton("Cancelar", (d, w) -> abortCalibration()).show();
        calPoll = new Runnable() {
            @Override public void run() {
                if (engine == null || calDialog == null) return;
                int r = engine.takeCalibrationResult();
                if (r == EngineCore.CAL_NO_RESULT) { ui.postDelayed(this, 100); return; }
                calDialog.dismiss(); calDialog = null; calPoll = null;
                finishCalibration(r);
            }
        };
        ui.postDelayed(calPoll, 300);
    }

    void abortCalibration() {
        if (calPoll != null) ui.removeCallbacks(calPoll);
        calPoll = null;
        if (calDialog != null) { calDialog.dismiss(); calDialog = null; }
        if (engine != null && engine.getCalState() == EngineCore.CAL_RUNNING) engine.cancelCalibration();
    }

    void finishCalibration(int frames) {
        int ms = frames >= 0 ? Math.round(frames * 1000f / engine.sampleRate) : -1;
        if (ms < 5 || ms > 400) {
            new AlertDialog.Builder(this).setTitle("No se pudo medir")
                    .setMessage("No se escuchó bien el sonido de vuelta. Probá sin auriculares, con más volumen y en un lugar silencioso, o ajustá la compensación a mano.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        prefs.edit().putInt("cal_" + audio.name(), ms).apply();
        engine.setLatencyCompFrames(frames);
        refreshInfo();
        new AlertDialog.Builder(this).setTitle("Listo")
                .setMessage("Latencia medida: " + ms + " ms.\nSe aplica a las próximas grabaciones y queda guardada para el motor " + audio.name() + ".")
                .setPositiveButton("OK", null).show();
    }

    // =====================================================================
    //  Exportar WAV
    // =====================================================================
    void startExport() {
        boolean anySolo = false;
        for (Track t : engine.getTracks()) if (t.solo) anySolo = true;
        boolean any = false;
        for (Track t : engine.getTracks()) if (Exporter.audible(t, anySolo)) any = true;
        if (!any) { toast("No hay pistas audibles para exportar"); return; }
        String base = currentName.replaceAll("[^\\p{L}\\p{N} _-]", "").trim();
        if (base.isEmpty()) base = "LOOP";
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/wav");
        i.putExtra(Intent.EXTRA_TITLE, base + ".wav");
        startActivityForResult(i, REQ_EXPORT);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_EXPORT || res != RESULT_OK || data == null || data.getData() == null || engine == null) return;
        final Uri uri = data.getData();
        final List<Track> snapshot = new ArrayList<>(engine.getTracks());
        final int rate = engine.sampleRate;
        toast("Exportando…");
        io.execute(() -> {
            try {
                short[] mix = Exporter.mixdown(snapshot);
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    if (os == null) throw new java.io.IOException("No se pudo abrir el destino");
                    WavWriter.write(os, mix, rate);
                }
                ui.post(() -> toast("WAV exportado"));
            } catch (final Exception e) {
                ui.post(() -> toast("Error al exportar: " + e.getMessage()));
            }
        });
    }

    // =====================================================================
    //  Actualización periódica de la pantalla (solo dibuja; el audio no depende de esto)
    // =====================================================================
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!looperVisible || engine == null) return;
            update();
            ui.postDelayed(this, 40);
        }
    };

    void update() {
        engine.pumpPending();  // tareas que no pueden hacerse en el hilo de audio

        // Si se enchufaron o sacaron auriculares, el sistema corta el audio: se reabre solo.
        if (audio != null && audio.needsRestart() && SystemClock.elapsedRealtime() - lastRestartMs > 1500) restartAudio();

        long p = engine.getPosition();
        int fpb = engine.framesPerBeat(), bpb = engine.getBeatsPerBar();
        int rs = engine.getRecState();
        boolean playing = engine.isPlaying();

        if (engine.getCalState() != EngineCore.CAL_IDLE) {
            posText.setText("MIDIENDO");
        } else if (p < 0) {
            long left = (-p + fpb - 1) / fpb;
            posText.setText("CUENTA " + left);
        } else if (playing) {
            long beat = p / fpb;
            posText.setText((beat / bpb + 1) + " · " + (beat % bpb + 1));
        } else posText.setText("1 · 1");

        blinkT++;
        if (rs == EngineCore.REC_RECORDING) {
            boolean on = (blinkT / 8) % 2 == 0;
            recBtn.setText(engine.isRecordingFreeOpen() ? "■ CERRAR LOOP" : "● GRABANDO");
            recBtn.setBackground(rect(on ? ACCENT : 0xFF8F2A23, 14, 0));
        } else if (rs == EngineCore.REC_ARMED) {
            recBtn.setText(p < 0 ? "LISTO…" : "ESPERANDO…");
            recBtn.setBackground(rect(0xFFB8372D, 14, 0));
        } else {
            recBtn.setText("REC");
            recBtn.setBackground(rect(ACCENT, 14, 0));
        }
        playBtn.setText(playing ? "■\nSTOP" : "▶\nPLAY");
        levelBar.setLevel(engine.getInputPeak());

        // Reconstruir filas si cambió el conjunto de pistas
        List<Track> ts = engine.getTracks();
        int sig = ts.size();
        for (Track t : ts) sig = sig * 31 + t.id;
        if (sig != lastTrackSig) {
            lastTrackSig = sig;
            rebuildTracks(ts);
            refreshTempo();
            if (ts.size() != lastSavedTrackCount) saveNow();
        }
        for (TrackRow r : rows) {
            Track t = r.track;
            float frac = (p < 0 || !playing) ? 0f : (float) ((double) (p % t.lengthFrames()) / t.lengthFrames());
            r.bar.setFrac(frac, playing && p >= 0);
        }
        if (audio != null) {
            String err = audio.getLastError();
            if (err != null && !err.equals(shownError)) { shownError = err; toast(err); }
        }
    }

    void rebuildTracks(List<Track> ts) {
        trackList.removeAllViews();
        rows.clear();
        if (ts.isEmpty()) {
            TextView t = label("Sin pistas.\nTocá REC para grabar la base.", 14, DIM, false);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(40), 0, 0);
            trackList.addView(t, lp(-1, -2, 0));
            return;
        }
        int i = 0;
        for (Track t : ts) { addTrackRow(t, i++); }
    }

    void styleToggle(Button b, boolean on, int onFill) {
        b.setBackground(rect(on ? onFill : PANEL2, 14, on ? 0 : LINE));
        b.setTextColor(on ? (onFill == TEXT ? BG : Color.WHITE) : TEXT);
    }

    void addTrackRow(final Track t, int index) {
        final int color = TRACK_COLORS[index % TRACK_COLORS.length];
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackground(rect(PANEL, 14, LINE));
        LinearLayout.LayoutParams rlp = lp(-1, -2, 0); rlp.topMargin = dp(8);
        trackList.addView(row, rlp);

        View strip = new View(this);
        strip.setBackground(rect(color, 3, 0));
        LinearLayout.LayoutParams sl = lp(dp(5), -1, 0); sl.setMargins(dp(8), dp(10), 0, dp(10));
        row.addView(strip, sl);

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setPadding(dp(10), dp(8), dp(4), dp(6));
        row.addView(mid, lp(0, -2, 1f));

        final TextView nm = label(t.name + "  ·  " + t.bars + (t.bars == 1 ? " compás" : " compases"), 14, TEXT, true);
        nm.setSingleLine(true);
        nm.setOnClickListener(v -> promptText("Nombre de la pista", t.name, nn -> { t.name = nn; nm.setText(nn + "  ·  " + t.bars + (t.bars == 1 ? " compás" : " compases")); saveNow(); }));
        mid.addView(nm);

        PlayBar pb = new PlayBar(this, color);
        mid.addView(pb, lp(-1, dp(6), 0));
        ((LinearLayout.LayoutParams) pb.getLayoutParams()).topMargin = dp(6);

        SeekBar vol = new SeekBar(this);
        vol.setMax(150);
        vol.setProgress(Math.round(t.volume * 100));
        vol.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override void changed(int p) { t.volume = p / 100f; }
            @Override public void onStopTrackingTouch(SeekBar s) { saveNow(); }
        });
        mid.addView(vol, lp(-1, dp(34), 0));

        final Button mute = btn("M", PANEL2, TEXT, 15);
        styleToggle(mute, t.muted, ACCENT);
        mute.setOnClickListener(v -> { t.muted = !t.muted; styleToggle(mute, t.muted, ACCENT); saveNow(); });
        LinearLayout.LayoutParams ml = lp(dp(42), dp(46), 0); ml.gravity = Gravity.CENTER_VERTICAL; ml.rightMargin = dp(4);
        row.addView(mute, ml);

        final Button solo = btn("S", PANEL2, TEXT, 15);
        styleToggle(solo, t.solo, TEXT);
        solo.setOnClickListener(v -> { t.solo = !t.solo; styleToggle(solo, t.solo, TEXT); });
        LinearLayout.LayoutParams so = lp(dp(42), dp(46), 0); so.gravity = Gravity.CENTER_VERTICAL; so.rightMargin = dp(4);
        row.addView(solo, so);

        Button del = btn("✕", PANEL2, TEXT, 15);
        del.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("¿Eliminar " + t.name + "?")
                .setPositiveButton("Eliminar", (d, w) -> engine.deleteTrack(t.id))
                .setNegativeButton("Cancelar", null).show());
        LinearLayout.LayoutParams dl = lp(dp(42), dp(46), 0); dl.gravity = Gravity.CENTER_VERTICAL; dl.rightMargin = dp(8);
        row.addView(del, dl);

        rows.add(new TrackRow(t, pb));
    }

    static final class TrackRow {
        final Track track; final PlayBar bar;
        TrackRow(Track t, PlayBar b) { track = t; bar = b; }
    }

    /** Barra fina que muestra la posición de lectura dentro del loop de la pista. */
    static final class PlayBar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int color;
        private float frac; private boolean active;
        PlayBar(Activity a, int color) { super(a); this.color = color; }
        void setFrac(float f, boolean act) { if (f != frac || act != active) { frac = f; active = act; invalidate(); } }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            p.setColor(LINE); c.drawRoundRect(0, 0, w, h, h / 2, h / 2, p);
            if (active) { p.setColor(color); c.drawRoundRect(0, 0, Math.max(h, w * frac), h, h / 2, h / 2, p); }
        }
    }

    /** Indicador de nivel de entrada. */
    static final class LevelBar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float level, shown;
        LevelBar(Activity a) { super(a); }
        void setLevel(float l) {
            shown = Math.max(l, shown * 0.85f);
            if (Math.abs(shown - level) > 0.005f) { level = shown; invalidate(); }
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            p.setColor(LINE); c.drawRoundRect(0, 0, w, h, h / 2, h / 2, p);
            float f = (float) Math.min(1.0, Math.sqrt(level));
            p.setColor(level > 0.95f ? ACCENT : TEXT);
            c.drawRoundRect(0, 0, Math.max(h, w * f), h, h / 2, h / 2, p);
        }
    }
}
