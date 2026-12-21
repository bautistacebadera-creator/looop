package com.loop.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.AdapterView;

import com.loop.core.EngineCore;
import com.loop.core.Exporter;
import com.loop.core.Metronome;
import com.loop.core.ProjectStore;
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
    static final int TEXT = 0xFFE8E8EA, DIM = 0xFF8A8A92, ACCENT = 0xFFFF4B3E, OKC = 0xFFE8E8EA;
    static final int[] TRACK_COLORS = {0xFFE8E8EA, 0xFFB9B9C2, 0xFF9AA7B8, 0xFFB8A99A, 0xFF9AB8A9, 0xFFB89AA9};
    static final int SAMPLE_RATE = 48000;
    static final int REQ_MIC = 11, REQ_EXPORT = 22;

    private ProjectStore store;
    private EngineCore engine;
    private AudioIO audio;
    private String currentId, currentName;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private FrameLayout root;

    // Looper UI
    private TextView posText, bpmText, bpbText, nameText, levelText;
    private Button recBtn, playBtn, metroBtn;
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

    // =====================================================================
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new ProjectStore(new java.io.File(getFilesDir(), "projects"));
        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        setContentView(root);
        showHome();
    }

    @Override
    protected void onPause() {
        super.onPause();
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
            EngineCore e = new EngineCore(SAMPLE_RATE);
            e.setBpm(l.bpm); e.setBeatsPerBar(l.beatsPerBar);
            e.setCountInBeats(l.countIn); e.setMetronomeOn(l.metroOn);
            e.setMetronomeSound(l.metroSound); e.setLatencyCompFrames(l.latencyComp);
            e.setPendingBars(l.pendingBars);
            for (ProjectStore.TrackData t : l.tracks) e.addLoadedTrack(t.name, t.bars, t.pcm, t.volume, t.muted);
            engine = e; currentId = id; currentName = l.name;
        } catch (Exception ex) {
            toast("No se pudo abrir el proyecto: " + ex.getMessage());
            return;
        }
        audio = new AudioIO(engine);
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

    void startAudio() {
        shownError = null;
        String err = audio.start(this);
        if (err != null) new AlertDialog.Builder(this).setTitle("Audio").setMessage(err).setPositiveButton("OK", null).show();
    }

    void saveNow() {
        if (engine == null || currentId == null) return;
        final EngineCore e = engine; final String id = currentId, name = currentName;
        lastSavedTrackCount = e.getTracks().size();
        io.execute(() -> { try { store.save(id, name, e); } catch (Exception ex) { /* se reintenta en el próximo guardado */ } });
    }

    void closeProject() {
        ui.removeCallbacks(ticker);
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
        nameText = label(currentName, 17, TEXT, true);
        nameText.setSingleLine(true);
        nameText.setPadding(dp(12), 0, dp(8), 0);
        nameText.setOnClickListener(v -> promptText("Nombre del proyecto", currentName, nn -> {
            currentName = nn; nameText.setText(nn);
            try { store.rename(currentId, nn); } catch (Exception e) { toast("Error: " + e.getMessage()); }
            saveNow();
        }));
        top.addView(nameText, lp(0, -2, 1f));
        Button exp = btn("EXPORTAR", PANEL2, TEXT, 13);
        exp.setOnClickListener(v -> startExport());
        top.addView(exp, lp(-2, dp(44), 0));
        col.addView(top, lp(-1, -2, 0));

        // --- Tempo / compás / metrónomo ---
        LinearLayout tempo = new LinearLayout(this);
        tempo.setGravity(Gravity.CENTER_VERTICAL);
        tempo.setBackground(rect(PANEL, 14, LINE));
        tempo.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams tlp = lp(-1, -2, 0); tlp.topMargin = dp(12);
        col.addView(tempo, tlp);

        tempo.addView(label("BPM", 11, DIM, true));
        Button bm = btn("−", PANEL2, TEXT, 18); tempo.addView(bm, lp(dp(42), dp(40), 0));
        bpmText = label("", 20, TEXT, true); bpmText.setGravity(Gravity.CENTER);
        tempo.addView(bpmText, lp(dp(58), -2, 0));
        Button bp = btn("+", PANEL2, TEXT, 18); tempo.addView(bp, lp(dp(42), dp(40), 0));
        bm.setOnClickListener(v -> changeBpm(-1));
        bp.setOnClickListener(v -> changeBpm(+1));
        bpmText.setOnClickListener(v -> {
            if (engine.isTempoLocked()) { toast("Para cambiar el BPM borrá todas las pistas"); return; }
            promptNumber("BPM", engine.getBpm(), EngineCore.BPM_MIN, EngineCore.BPM_MAX, n -> { engine.setBpm(n); refreshTempo(); saveNow(); });
        });

        View sp = new View(this); tempo.addView(sp, lp(dp(8), 1, 0));
        tempo.addView(label("TIEMPOS", 11, DIM, true));
        Button cm = btn("−", PANEL2, TEXT, 18); tempo.addView(cm, lp(dp(38), dp(40), 0));
        bpbText = label("", 18, TEXT, true); bpbText.setGravity(Gravity.CENTER);
        tempo.addView(bpbText, lp(dp(34), -2, 0));
        Button cp = btn("+", PANEL2, TEXT, 18); tempo.addView(cp, lp(dp(38), dp(40), 0));
        cm.setOnClickListener(v -> changeBpb(-1));
        cp.setOnClickListener(v -> changeBpb(+1));

        View fill = new View(this); tempo.addView(fill, lp(0, 1, 1f));
        metroBtn = btn("METRO", PANEL2, TEXT, 12);
        metroBtn.setOnClickListener(v -> { engine.setMetronomeOn(!engine.isMetronomeOn()); refreshMetro(); saveNow(); });
        tempo.addView(metroBtn, lp(-2, dp(40), 0));
        Button cfg = btn("⚙", PANEL2, TEXT, 18);
        cfg.setOnClickListener(v -> showSettings());
        LinearLayout.LayoutParams clp = lp(dp(44), dp(40), 0); clp.leftMargin = dp(6);
        tempo.addView(cfg, clp);

        // --- Duración en compases ---
        LinearLayout bars = new LinearLayout(this);
        bars.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blp = lp(-1, -2, 0); blp.topMargin = dp(10);
        col.addView(bars, blp);
        TextView bl = label("COMPASES", 11, DIM, true); bl.setPadding(dp(4), 0, dp(8), 0);
        bars.addView(bl);
        int[] opts = {1, 2, 4, 8, 16, 32};
        for (final int o : opts) {
            Button c = btn(String.valueOf(o), PANEL2, TEXT, 14);
            c.setTag(o);
            c.setOnClickListener(v -> { engine.setPendingBars(o); refreshBars(); saveNow(); });
            LinearLayout.LayoutParams cl = lp(0, dp(40), 1f); cl.leftMargin = dp(4);
            bars.addView(c, cl);
            barChips.add(c);
        }
        Button custom = btn("✎", PANEL2, TEXT, 14);
        custom.setTag(-1);
        custom.setOnClickListener(v -> promptNumber("Compases", engine.getPendingBars(), 1, 256, n -> { engine.setPendingBars(n); refreshBars(); saveNow(); }));
        LinearLayout.LayoutParams cul = lp(0, dp(40), 1f); cul.leftMargin = dp(4);
        bars.addView(custom, cul);
        barChips.add(custom);

        // --- Posición y nivel de entrada ---
        LinearLayout pos = new LinearLayout(this);
        pos.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams plp = lp(-1, -2, 0); plp.topMargin = dp(12);
        col.addView(pos, plp);
        posText = label("1 · 1", 30, TEXT, true);
        posText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pos.addView(posText, lp(0, -2, 1f));
        levelText = label("ENTRADA", 10, DIM, true);
        levelText.setPadding(0, 0, dp(8), 0);
        pos.addView(levelText);
        levelBar = new LevelBar(this);
        pos.addView(levelBar, lp(dp(110), dp(10), 0));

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
        undo.setOnClickListener(v -> { engine.undoLast(); });
        bottom.addView(undo, lp(0, -1, 1f));
        recBtn = btn("REC", ACCENT, Color.WHITE, 22);
        recBtn.setOnClickListener(v -> engine.toggleRecord());
        LinearLayout.LayoutParams rl = lp(0, -1, 1.6f); rl.leftMargin = dp(8); rl.rightMargin = dp(8);
        bottom.addView(recBtn, rl);
        playBtn = btn("▶\nPLAY", PANEL2, TEXT, 12);
        playBtn.setOnClickListener(v -> engine.togglePlay());
        bottom.addView(playBtn, lp(0, -1, 1f));

        refreshTempo(); refreshMetro(); refreshBars();
        ui.removeCallbacks(ticker);
        ui.post(ticker);
    }

    void changeBpm(int d) {
        if (engine.isTempoLocked()) { toast("Para cambiar el BPM borrá todas las pistas"); return; }
        engine.setBpm(engine.getBpm() + d); refreshTempo(); saveNow();
    }

    void changeBpb(int d) {
        if (engine.isTempoLocked()) { toast("Para cambiar el compás borrá todas las pistas"); return; }
        engine.setBeatsPerBar(engine.getBeatsPerBar() + d); refreshTempo(); saveNow();
    }

    void refreshTempo() {
        bpmText.setText(String.valueOf(engine.getBpm()));
        bpbText.setText(String.valueOf(engine.getBeatsPerBar()));
        float a = engine.isTempoLocked() ? 0.45f : 1f;
        bpmText.setAlpha(a); bpbText.setAlpha(a);
    }

    void refreshMetro() {
        boolean on = engine.isMetronomeOn();
        metroBtn.setText(on ? "METRO ●" : "METRO ○");
        metroBtn.setTextColor(on ? ACCENT : TEXT);
    }

    void refreshBars() {
        int sel = engine.getPendingBars();
        boolean isPreset = false;
        for (Button c : barChips) {
            int tag = (Integer) c.getTag();
            boolean on = tag == sel;
            if (on) isPreset = true;
            c.setBackground(rect(on ? TEXT : PANEL2, 14, on ? 0 : LINE));
            c.setTextColor(on ? BG : TEXT);
        }
        Button custom = barChips.get(barChips.size() - 1);
        if (!isPreset) {
            custom.setText(String.valueOf(sel));
            custom.setBackground(rect(TEXT, 14, 0)); custom.setTextColor(BG);
        } else custom.setText("✎");
    }

    // =====================================================================
    //  Ajustes: sonido del metrónomo, cuenta regresiva, latencia
    // =====================================================================
    void showSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));

        box.addView(label("Sonido del metrónomo", 13, DIM, true));
        Spinner sp = new Spinner(this);
        sp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, Metronome.SOUND_NAMES));
        sp.setSelection(engine.getMetronomeSound());
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { engine.setMetronomeSound(pos); }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        box.addView(sp);

        final TextView ci = label("", 13, TEXT, false);
        ci.setPadding(0, dp(16), 0, 0);
        box.addView(ci);
        SeekBar sb1 = new SeekBar(this); sb1.setMax(8); sb1.setProgress(engine.getCountInBeats());
        ci.setText("Cuenta regresiva: " + engine.getCountInBeats() + " tiempos");
        sb1.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override void changed(int p) { engine.setCountInBeats(p); ci.setText("Cuenta regresiva: " + p + " tiempos"); }
        });
        box.addView(sb1);

        final TextView lt = label("", 13, TEXT, false);
        lt.setPadding(0, dp(16), 0, 0);
        box.addView(lt);
        int curMs = Math.round(engine.getLatencyCompFrames() * 1000f / SAMPLE_RATE);
        lt.setText("Compensación de latencia: " + curMs + " ms");
        SeekBar sb2 = new SeekBar(this); sb2.setMax(250); sb2.setProgress(curMs);
        sb2.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override void changed(int p) { engine.setLatencyCompFrames(p * SAMPLE_RATE / 1000); lt.setText("Compensación de latencia: " + p + " ms"); }
        });
        box.addView(sb2);
        TextView hint = label("Si lo que grabás queda corrido respecto de lo que tocaste, subí este valor (empezá con 60–120 ms). Solo afecta a las próximas grabaciones.", 11, DIM, false);
        hint.setPadding(0, dp(6), 0, 0);
        box.addView(hint);

        new AlertDialog.Builder(this).setTitle("Ajustes").setView(box)
                .setPositiveButton("Listo", (d, w) -> saveNow()).show();
    }

    abstract static class SimpleSeek implements SeekBar.OnSeekBarChangeListener {
        abstract void changed(int p);
        @Override public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) changed(p); }
        @Override public void onStartTrackingTouch(SeekBar s) { }
        @Override public void onStopTrackingTouch(SeekBar s) { }
    }

    // =====================================================================
    //  Exportar WAV
    // =====================================================================
    void startExport() {
        boolean any = false;
        for (Track t : engine.getTracks()) if (!t.muted && t.volume > 0f) any = true;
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
        toast("Exportando…");
        io.execute(() -> {
            try {
                short[] mix = Exporter.mixdown(snapshot);
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    if (os == null) throw new java.io.IOException("No se pudo abrir el destino");
                    WavWriter.write(os, mix, SAMPLE_RATE);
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
        long p = engine.getPosition();
        int fpb = engine.framesPerBeat(), bpb = engine.getBeatsPerBar();
        int rs = engine.getRecState();
        boolean playing = engine.isPlaying();

        if (p < 0) {
            long left = (-p + fpb - 1) / fpb;
            posText.setText("CUENTA " + left);
        } else if (playing) {
            long beat = p / fpb;
            posText.setText((beat / bpb + 1) + " · " + (beat % bpb + 1));
        } else posText.setText("1 · 1");

        blinkT++;
        if (rs == EngineCore.REC_RECORDING) {
            recBtn.setText("● GRABANDO");
            boolean on = (blinkT / 8) % 2 == 0;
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
        if (audio != null && looperVisible) {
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

        final Button mute = btn("M", t.muted ? ACCENT : PANEL2, t.muted ? Color.WHITE : TEXT, 15);
        mute.setOnClickListener(v -> {
            t.muted = !t.muted;
            mute.setBackground(rect(t.muted ? ACCENT : PANEL2, 14, t.muted ? 0 : LINE));
            mute.setTextColor(t.muted ? Color.WHITE : TEXT);
            saveNow();
        });
        LinearLayout.LayoutParams ml = lp(dp(46), dp(46), 0); ml.gravity = Gravity.CENTER_VERTICAL; ml.rightMargin = dp(6);
        row.addView(mute, ml);

        Button del = btn("✕", PANEL2, TEXT, 15);
        del.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("¿Eliminar " + t.name + "?")
                .setPositiveButton("Eliminar", (d, w) -> engine.deleteTrack(t.id))
                .setNegativeButton("Cancelar", null).show());
        LinearLayout.LayoutParams dl = lp(dp(46), dp(46), 0); dl.gravity = Gravity.CENTER_VERTICAL; dl.rightMargin = dp(8);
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
