package com.s3g.sift;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public final class SiftActivity extends Activity implements DisplayManager.DisplayListener {
    static final int BG = 0xff131614, TEXT = 0xffeaf0e5, MUTED = 0xffa4b1a5, ACCENT = 0xffd8f1a6,
                     MINT = 0xff8ee6ce;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService meterWorker = Executors.newSingleThreadExecutor();
    private static boolean recovered;
    private final Map<File, Integer> jobs = new HashMap<>();
    private final Handler ui = new Handler(Looper.getMainLooper());
    Typeface mono, medium;
    FieldView field;
    private Controls fallback, panel;
    private Presentation lower;
    private DisplayManager displays;
    private boolean visible, requestingRecord, closingMic;
    private File root, layerDir, exportFile;
    private SiftFolder shared;
    private UsbShare usbShare;
    WifiShare wifiShare;
    private boolean wifiStarting;
    private int wifiGeneration;
    private static final int WIFI = 4, ARRANGEMENT = 5;
    void exportArrangement() {
        projectExport(ARRANGEMENT);
    }
    private SiftFolder.Entry browserImport;
    private int afterFolder;
    private static final int GROUP = 1, FULL_BED = 2, SINGLE = 3;
    private static final int OPEN_WAV = 24;
    private Uri pendingImport;
    private int exportStart, exportEnd, fragment = -1, cursor;
    private List<Integer> matches;
    private int matchIndex;
    File take, working, clipboard;
    TakeEditor.History history;
    String revisionLabel = "";
    SiftPopup parameterDialog;
    int tailMs = 2000;
    File[] savedTakes = new File[0];
    Controls.Page page = Controls.Page.SELECT;
    boolean reviewing, sceneMode;
    int channels = 1, takeBits, captureRate = Wave.RATE;
    private int exportRate = Wave.RATE;
    boolean originalSpeed = true;
    int wavRate() {
        return originalSpeed ? captureRate : Wave.RATE;
    }
    void toggleWavRate() {
        originalSpeed = !originalSpeed;
        refresh();
    }

    boolean aboutOpen;
    boolean processJob, clipboardIR;
    private volatile boolean cancelProcess;
    Transforms.Effect effect = Transforms.Effect.RESYNTH;
    final int[] processValues = new int[Transforms.Effect.values().length];
    int takePage, reviewPage;
    private final EnumMap<Controls.Page, TaskGroup> consoleGroups = new EnumMap<>(Controls.Page.class);
    TaskGroup activeGroup() { return consoleGroups.get(page); }
    boolean separating() { return activeGroup() == TaskGroup.EVENTS; }
    void chooseGroup(TaskGroup group) {
        consoleGroups.put(group.page, group);
        navigate(group.page);
        refresh();
    }
    void showTaskMenu(Controls.Page destination) {
        ArrayList<TaskGroup> groups = new ArrayList<>();
        for (TaskGroup group : TaskGroup.values())
            if (group.page == destination) groups.add(group);
        if (groups.isEmpty()) return;
        String[] labels = new String[groups.size()];
        for (int i = 0; i < groups.size(); i++) labels[i] = groups.get(i).label;
        SiftPopup menu = new SiftPopup(this, destination.name(), "Choose a task");
        menu.choices(labels, -1, i -> chooseGroup(groups.get(i)));
        menu.cancelAction();
        showEditorDialog(menu);
    }
    int includedCount() {
        int count = 0;
        for (Occurrences.Item item : group) if (item.included) count++;
        return count;
    }
    EventBed eventBed;
    int ambienceSeconds = EventBed.DEFAULT_SECONDS, eventSensitivity = EventBed.DEFAULT_SENSITIVITY;
    private int exportFFT = Spectrum.N;
    List<Occurrences.Item> group = Collections.emptyList();
    String task = "";
    int fftSize() {
        return result != null ? result.fftSize : getPreferences(MODE_PRIVATE).getInt("fft", Spectrum.N);
    }
    File source() {
        return new File(working, "take.wav");
    }
    boolean ready() {
        return working != null && result != null && mic == null && !busy() && task.isEmpty();
    }

    int frames, start, end, selectedLayer;
    String status = "Built-in mic  ·  mono / 48 kHz";
    Analysis.Result result;
    enum Tool { TIME, BOX, LASSO, BRUSH, WAND, PARTIAL }
    Partials partials;
    boolean addPartials, harmonicFamily;
    int harmonicCents = 35;
    enum WorkPanel { NONE, LENS, PEEL, TONE, PASTE, EDGES, BRUSH }
    final Composition compose = new Composition(this);
    interface CompositionJob {
        void run() throws Exception;
    }
    void compositionJob(CompositionJob job) {
        worker.execute(() -> {
            try {
                job.run();
            } catch (Exception e) {
                taskError(e);
            }
        });
    }
    boolean compositionVisible() {
        return visible && !isFinishing() && !isDestroyed();
    }
    int timeline() {
        return compose.arranging() ? compose.length() : frames;
    }
    void playComposition(File audio, int first, int last, boolean repeat) {
        int at = cursor >= first && cursor < last ? cursor : first;
        player = new Audition(
            audio, at - first, last - first, null, fftSize(), monitorGain(), (which, error) -> ui.post(() -> {
                if (player != which)
                    return;
                player = null;
                cursor = first;
                if (error != null)
                    notice(error);
                refresh();
            }));
        player.repeatPreview = repeat;
        player.start();
        refresh();
    }
    void applyBrush() {
        if (!ready() || compose.brush == null || compose.brush.strokes.isEmpty())
            return;
        GainBrush b = compose.brush.snapshot();
        closeWorkPanel();
        edit(TakeEditor.Op.PAINT, null, null, b.from, b.to,
            (source, output) -> b.render(source, output, 0, b.total, GainBrush.Listen.EDITED));
    }
    TimeEdges edges;
    ClipboardPlacement placement;
    SpectralTone tone;
    SpectralTone.Control toneControl = SpectralTone.Control.EXPOSURE;
    WorkPanel workPanel = WorkPanel.NONE;
    boolean lensFromPeel;
    boolean peeling() { return workPanel == WorkPanel.PEEL || workPanel == WorkPanel.LENS && lensFromPeel; }
    StereoLens lens = StereoLens.OFF, exportLens = StereoLens.OFF;
    int matchDb = 0, remainderDb = -60;
    int bedDb = -12;
    TakeLibrary library;
    TakeBrowser browser;
    Tool tool = Tool.TIME;
    int selectionFFT;
    boolean detailSelection() {
        return selectionFFT != 0 && page == Controls.Page.SELECT && (tool == Tool.BRUSH || tool == Tool.WAND);
    }
    void selectGrid() {
        compose.choose("Selection grid",
            new String[] {"Take analysis grid", "Detail · 512", "Detail · 1024", "Detail · 2048",
                "Detail · 4096", "Detail · 8192"},
            i -> {
                selectionFFT = i == 0 ? 0 : 256 << i;
                getPreferences(MODE_PRIVATE).edit().putInt("selectionFFT", selectionFFT).apply();
                field.resolutionChanged();
                refresh();
            });
    }
    int brushRadius, floorDb, lowHz, highHz;
    int wandReach, wandSpread;
    boolean wandAuto;
    SpectrumViewRange.Overlap displayOverlap = SpectrumViewRange.Overlap.SEVEN_EIGHTHS;
    boolean brushGate, toolSettings;
    SpectralPaint.Blend brushBlend, wandBlend;
    SpectralPaint.Blend blend() {
        return tool == Tool.WAND ? wandBlend : brushBlend;
    }
    SpectralRegion selection;
    private SpectralRegion exportRegion;
    Wave.Levels levels;
    boolean autoListen, rawMic;
    Mic mic;
    private Audition player;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        for (Transforms.Effect e : Transforms.Effect.values())
            processValues[e.ordinal()] = e.initial;
        autoListen = getPreferences(MODE_PRIVATE).getBoolean("autoListen", true);
        selectionFFT = getPreferences(MODE_PRIVATE).getInt("selectionFFT", 0);
        rawMic = getPreferences(MODE_PRIVATE).getBoolean("rawMic", false);
        SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        displayOverlap =
            SpectrumViewRange.Overlap.valueOf(prefs.getString("displayOverlap", displayOverlap.name()));
        brushRadius = prefs.getInt("brushRadius", 16);
        wandReach = prefs.getInt("wandReach", 14);
        wandSpread = prefs.getInt("wandSpread", 12);
        wandAuto = prefs.getBoolean("wandAuto", true);
        floorDb = prefs.getInt("floorDb", -48);
        lowHz = prefs.getInt("lowHz", 0);
        highHz = prefs.getInt("highHz", Wave.RATE / 2);
        brushGate = prefs.getBoolean("brushGate", false);
        brushBlend = SpectralPaint.Blend.valueOf(prefs.getString("brushBlend", "ADD"));
        wandBlend = SpectralPaint.Blend.valueOf(prefs.getString("wandBlend", "NEW"));
        root = new File(getFilesDir(), "takes");
        root.mkdirs();
        library = new TakeLibrary(root, getSharedPreferences("take-library", MODE_PRIVATE));
        bedDb = Math.max(-24, Math.min(0, prefs.getInt("partialBedDb", -12)));
        String clip = getPreferences(MODE_PRIVATE).getString("clip", "");
        if (clip.matches("clip-(time|band)-[a-zA-Z0-9-]+\\.wav")) {
            File f = new File(getFilesDir(), clip);
            if (f.isFile())
                clipboard = f;
        }
        if (!recovered) {
            Takes.recover(root);
            recovered = true;
        }
        mono = Typeface.createFromAsset(getAssets(), "fonts/IBMPlexMono-Regular.ttf");
        medium = Typeface.createFromAsset(getAssets(), "fonts/IBMPlexMono-Medium.ttf");
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        immersive(getWindow());
        displays = getSystemService(DisplayManager.class);
        LinearLayout base = new LinearLayout(this);
        base.setOrientation(LinearLayout.HORIZONTAL);
        field = new FieldView(this, this);
        for (TaskGroup group : TaskGroup.values()) {
            if (!consoleGroups.containsKey(group.page)
                || (state != null && group.name().equals(state.getString("group." + group.page.name()))))
                consoleGroups.put(group.page, group);
        }
        fallback = new Controls(this, this);
        base.addView(field.screen(this), new LinearLayout.LayoutParams(0, -1, 1.35f));
        base.addView(fallback, new LinearLayout.LayoutParams(0, -1, 1f));
        setContentView(base);
        if (state != null && state.containsKey("exportFile")) {
            exportFile = new File(state.getString("exportFile"));
            exportRate = state.getInt("exportRate", Wave.RATE);
            exportFFT = state.getInt("exportFFT", Spectrum.N);
            exportLens = new StereoLens(StereoLens.Mode.valueOf(state.getString("exportLens", "LEVEL")),
                state.getInt("exportLensLow",0),state.getInt("exportLensHigh",100));
            exportStart = state.getInt("exportStart");
            exportEnd = state.getInt("exportEnd");
            if (state.getBoolean("exportHasMask")) {
                try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                         new FileInputStream(new File(getFilesDir(), "export-mask.bin"))))) {
                    exportRegion = SpectralRegion.read(in, Wave.MAX_SAMPLES);
                } catch (IOException ex) {
                    exportFile = null;
                    notice("Could not restore the export selection");
                }
            } else {
                int[] x = state.getIntArray("exportSamples");
                if (x != null)
                    exportRegion = new SpectralRegion(x, state.getFloatArray("exportBands"));
            }
        }
        savedTakes = library.active();
        if (savedTakes.length > 0) {
            File last = new File(root, prefs.getString("lastTake", ""));
            openTake(Arrays.asList(savedTakes).contains(last) ? last : savedTakes[0]);
        } else
            page = Controls.Page.TAKES;
        if (state != null && state.containsKey("consolePage"))
            page = Controls.Page.valueOf(state.getString("consolePage"));
        aboutOpen = page == Controls.Page.SETUP && state != null && state.getBoolean("aboutOpen");
        if (state != null && state.getString("importUri") != null)
            inspectImport(Uri.parse(state.getString("importUri")));
        else if (state == null)
            openIntent(getIntent());
        afterFolder = state == null ? 0 : state.getInt("afterFolder");
        String tree = prefs.getString("sharedTree", null);
        if (tree != null)
            connectFolder(Uri.parse(tree), false);
        refresh();
    }
    @Override
    protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putInt("afterFolder", afterFolder);
        b.putString("consolePage", page.name());
        for (TaskGroup group : consoleGroups.values()) b.putString("group." + group.page.name(), group.name());
        b.putBoolean("aboutOpen", aboutOpen);
        if (pendingImport != null)
            b.putString("importUri", pendingImport.toString());
        if (exportFile != null) {
            b.putString("exportFile", exportFile.getPath());
            b.putInt("exportRate", exportRate);
            b.putInt("exportFFT", exportFFT);
            b.putString("exportLens",exportLens.mode.name());
            b.putInt("exportLensLow",exportLens.low);
            b.putInt("exportLensHigh",exportLens.high);
            b.putInt("exportStart", exportStart);
            b.putInt("exportEnd", exportEnd);
            b.putBoolean("exportHasMask", exportRegion != null);
        }
    }
    static void immersive(Window w) {
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }
    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        displays.registerDisplayListener(this, ui);
        placePanel();
        tick.run();
    }
    @Override
    protected void onStop() {
        visible = false;
        stopWifiShare();
        if (parameterDialog != null)
            parameterDialog.cancel();
        if (browser != null)
            browser.dismiss();
        ui.removeCallbacks(tick);
        displays.unregisterDisplayListener(this);
        stopAudio();
        finishMic();
        closePanel();
        super.onStop();
    }
    @Override
    protected void onDestroy() {
        stopUsbShare();
        cancelProcess = true;
        field.close();
        meterWorker.shutdownNow();
        super.onDestroy();
    }
    @Override
    public void onDisplayAdded(int id) {
        placePanel();
    }
    @Override
    public void onDisplayChanged(int id) {
        placePanel();
    }
    @Override
    public void onDisplayRemoved(int id) {
        if (lower != null && lower.getDisplay().getDisplayId() == id)
            closePanel();
        placePanel();
    }
    private void closePanel() {
        Presentation old = lower;
        lower = null;
        panel = null;
        fallback.setVisibility(View.VISIBLE);
        if (old != null)
            old.dismiss();
    }
    private void placePanel() {
        if (!visible || lower != null)
            return;
        for (Display d : displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (!d.isValid() || d.getDisplayId() == Display.DEFAULT_DISPLAY)
                continue;
            Presentation p = new Presentation(this, d) {
                @Override
                protected void onCreate(Bundle b) {
                    super.onCreate(b);
                    immersive(getWindow());
                    setVolumeControlStream(AudioManager.STREAM_MUSIC);
                    panel = new Controls(getContext(), SiftActivity.this);
                    setContentView(panel);
                }
                @Override
                public boolean dispatchKeyEvent(KeyEvent e) {
                    return handle(e) || super.dispatchKeyEvent(e);
                }
            };
            lower = p;
            p.setOnDismissListener(dialog -> {
                if (lower == p) {
                    lower = null;
                    panel = null;
                    fallback.setVisibility(View.VISIBLE);
                }
            });
            try {
                p.show();
                if (browser != null || parameterDialog != null)
                    lockModalPanel(true);
                fallback.setVisibility(View.GONE);
                return;
            } catch (WindowManager.InvalidDisplayException ex) {
                closePanel();
            }
        }
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!visible)
                return;
            if (mic != null)
                field.level((float) Math.sqrt(mic.peak / 32768.0));
            if (mic != null || player != null)
                refresh();
            ui.postDelayed(this, 70);
        }
    };
    static String time(int samples) {
        int tenth = Math.max(0, samples) / (Wave.RATE / 10);
        return String.format(Locale.US, "%d:%02d.%d", tenth / 600, tenth / 10 % 60, tenth % 10);
    }
    void refresh() {
        if (field != null)
            field.invalidate();
        if (fallback != null && fallback.getVisibility() == View.VISIBLE)
            fallback.refresh();
        if (panel != null)
            panel.refresh();
    }
    void notice(String msg) {
        status = msg == null ? "Operation interrupted" : msg;
        if (visible)
            Toast.makeText(this, status, Toast.LENGTH_SHORT).show();
        refresh();
    }
    boolean busy() {
        return take != null && jobs.containsKey(take);
    }
    int progress() {
        return busy() ? jobs.get(take) : 0;
    }
    boolean playing() {
        return player != null;
    }
    int playFrame() {
        return player == null
            ? cursor
            : Math.min(timeline(), player.position + (compose.active() ? compose.offset : 0));
    }

    void arm() {
        if (mic == null)
            begin(false);
        else if (!mic.recording())
            finishMic();
    }
    void record() {
        if (closingMic)
            return;
        if (mic == null)
            begin(true);
        else if (mic.recording())
            finishMic();
        else {
            mic.record();
            refresh();
        }
    }
    private void begin(boolean immediately) {
        if (!visible || mic != null || !task.isEmpty())
            return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestingRecord = immediately;
            requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 11);
            return;
        }
        stopAudio();
        if (workPanel != WorkPanel.NONE) closeWorkPanel();
        mic = new Mic(this, Takes.next(root), immediately, rawMic, (saved, error) -> ui.post(() -> {
            mic = null;
            closingMic = false;
            if (saved != null)
                openTake(saved);
            else
                status = "Built-in mic  ·  ready";
            if (error != null)
                notice(error);
            refresh();
        }));
        mic.start();
        refresh();
    }
    private void finishMic() {
        if (mic != null && !closingMic) {
            closingMic = true;
            mic.finish();
            refresh();
        }
    }
    @Override
    public void onRequestPermissionsResult(int code, String[] names, int[] grants) {
        super.onRequestPermissionsResult(code, names, grants);
        if (code != 11)
            return;
        if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED)
            begin(requestingRecord);
        else
            notice("Microphone permission is required to record.");
    }

    boolean markOpen(int at) {
        if (mic == null)
            return false;
        synchronized (mic.marks) {
            return mic.marks[at] >= 0 && mic.marks[at + 1] < 0;
        }
    }
    void mark(int at, boolean down) {
        if (mic == null || !mic.recording())
            return;
        synchronized (mic.marks) {
            if (down) {
                mic.marks[at] = mic.frames;
                mic.marks[at + 1] = -1;
            } else if (mic.marks[at] >= 0 && mic.marks[at + 1] < 0) {
                int stop = mic.frames;
                if (stop <= mic.marks[at]) {
                    mic.marks[at] = -1;
                    mic.marks[at + 1] = -1;
                } else
                    mic.marks[at + 1] = stop;
            }
        }
        refresh();
    }
    void assign(int at) {
        if (mic != null || !task.isEmpty() || busy() || take == null || end <= start)
            return;
        stopAudio();
        int[] refs =
            result != null && result.requested != null ? result.requested.clone() : Takes.marks(working);
        SpectralRegion[] regions = result == null ? new SpectralRegion[2] : result.regions.clone();
        regions[at / 2] = selection;
        refs[at] = start;
        refs[at + 1] = end;
        Learned[] models = result == null ? new Learned[2] : result.models.clone();
        models[at / 2] = null;
        analyze(take, refs, regions, fftSize(), models, -1, null, false);
    }
    void learnExamples(int slot, boolean reviewed) {
        if (!ready())
            return;
        ArrayList<Occurrences.Item> examples = new ArrayList<>();
        if (reviewed) {
            for (Occurrences.Item h : group)
                if (h.included)
                    examples.add(h);
        } else if (end > start)
            examples.add(new Occurrences.Item(start, end, selection, true));
        if (examples.size() < (reviewed ? 2 : 1)) {
            notice(reviewed ? "Include at least two occurrences" : "Select a sound first");
            return;
        }
        stopAudio();
        int[] refs = result.requested == null ? Takes.marks(working) : result.requested.clone();
        SpectralRegion[] shapes = result.regions.clone();
        Occurrences.Item first = examples.get(0);
        refs[2 * slot] = first.start;
        refs[2 * slot + 1] = first.end;
        shapes[slot] = first.outline();
        reviewing = false;
        analyze(take, refs, shapes, fftSize(), result.models.clone(), slot, examples, reviewed);
    }
    void returnToParent() {
        if (reviewing) showReview(false);
        else if (toolSettings) configureTool(false);
        else if (aboutOpen) showAbout(false);
        else if (workPanel != WorkPanel.NONE) backWorkPanel();
        else if (separating()) chooseGroup(TaskGroup.REPEATS);
    }
    private boolean handle(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if ((k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_BUTTON_B)
            && (reviewing || toolSettings || aboutOpen || separating() || workPanel != WorkPanel.NONE)) {
            if (!down) returnToParent();
            return true;
        }
        if (k != KeyEvent.KEYCODE_BUTTON_START && k != KeyEvent.KEYCODE_BUTTON_L1
            && k != KeyEvent.KEYCODE_BUTTON_R1) {
            Controls controls = panel != null ? panel : fallback;
            return controls != null && controls.controller(e);
        }
        if (e.getRepeatCount() > 0)
            return true;
        if (k == KeyEvent.KEYCODE_BUTTON_START) {
            if (down)
                record();
            return true;
        }
        int at = k == KeyEvent.KEYCODE_BUTTON_L1 ? 0 : 2;
        if (mic != null)
            mark(at, down);
        else if (down)
            assign(at);
        return true;
    }
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        return handle(e) || super.dispatchKeyEvent(e);
    }

    void showEditorDialog(SiftPopup dialog) {
        showEditorDialog(dialog, null);
    }
    void showEditorDialog(SiftPopup dialog, Runnable onClose) {
        parameterDialog = dialog;
        lockModalPanel(true);
        dialog.setOnDismissListener(d -> {
            if (parameterDialog == dialog) {
                parameterDialog = null;
                if (onClose != null) onClose.run();
                lockModalPanel(false);
                refresh();
            }
        });
        dialog.show();
    }
    void bedParameter() {
        EditDialogs.number(this, "Background level (dB)", -24, 0, bedDb, value -> {
            bedDb = value;
            getPreferences(MODE_PRIVATE).edit().putInt("partialBedDb", bedDb).apply();
            refresh();
        });
    }
    boolean sharingWifi() { return wifiShare != null || wifiStarting; }
    void wifiTransfer() {
        if (wifiShare != null) { showWifiShare(); return; }
        if (wifiStarting || !visible) return;
        if (shared == null) {
            afterFolder = WIFI;
            chooseFolder();
            return;
        }
        SiftFolder folder = shared;
        int ticket = ++wifiGeneration;
        wifiStarting = true;
        refresh();
        worker.execute(() -> {
            try {
                WifiShare share = new WifiShare(getAssets()::open,WifiLibrary.address(this),WifiShare.PORT,
                    new WifiLibrary(folder));
                ui.post(() -> {
                    if (ticket != wifiGeneration || !visible || isDestroyed()) { share.close(); return; }
                    wifiStarting = false;
                    wifiShare = share;
                    refresh();
                    showWifiShare();
                });
            } catch (IOException | RuntimeException e) {
                ui.post(() -> {
                    if (ticket != wifiGeneration) return;
                    wifiStarting = false;
                    notice("Wi-Fi share · " + e.getMessage());
                });
            }
        });
    }
    private void showWifiShare() {
        SiftPopup popup = new SiftPopup(this,"Wi-Fi file sharing","Open this address in a browser on the same Wi-Fi.");
        LinearLayout form = popup.form();
        TextView url = SiftPopup.text(this,wifiShare.url(),21,TEXT);
        url.setTextIsSelectable(true);
        form.addView(url);
        form.addView(SiftPopup.text(this,"Pairing code    " + wifiShare.code,20,ACCENT));
        popup.action("Done",false,popup::dismiss);
        popup.action("Stop sharing",true,() -> { stopWifiShare(); popup.dismiss(); notice("Wi-Fi sharing stopped"); });
        showEditorDialog(popup);
    }
    private void stopWifiShare() {
        wifiGeneration++;
        wifiStarting = false;
        if (wifiShare != null) { wifiShare.close(); wifiShare = null; }
    }
    boolean sharingUsb() { return usbShare != null; }
    private void stopUsbShare() {
        if (usbShare != null) {
            usbShare.close();
            usbShare = null;
        }
    }
    void toggleUsbShare() {
        if (sharingUsb()) {
            stopUsbShare();
            notice("USB sharing stopped");
            return;
        }
        if (shared == null) {
            notice("Link Documents/s3g SIFT with Library folder first");
            chooseFolder();
            return;
        }
        try {
            usbShare = new UsbShare(shared);
            notice("USB share ready · run Mount SIFT on the Mac");
        } catch (IOException e) {
            notice("Cannot start USB sharing · " + e.getMessage());
        }
    }
    boolean folderLinked() { return shared != null; }
    void chooseFolder() {
        if (mic != null || closingMic || !task.isEmpty()) return;
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        pick.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, SiftFolder.initial());
        try { startActivityForResult(pick, SiftFolder.CHOOSE); }
        catch (ActivityNotFoundException ex) { notice("Android folder picker unavailable"); }
    }
    private void connectFolder(Uri tree, boolean linking) {
        if (linking) {
            task = "Gathering shared recordings…";
            refresh();
        }
        worker.execute(() -> {
            try {
                SiftFolder folder = new SiftFolder(this, tree);
                // Persist the grant and selection before migrating. A full disk or an
                // interrupted copy can be retried on the next launch or folder selection.
                getPreferences(MODE_PRIVATE).edit().putString("sharedTree", tree.toString()).apply();
                ui.post(() -> {
                    shared = folder;
                    if (browser != null) scanShared(browser);
                });
                folder.migrate(root);
                ui.post(() -> {
                    if (isDestroyed()) return;
                    shared = folder;
                    if (browser != null) scanShared(browser);
                    if (!linking) return;
                    task = "";
                    notice("Shared library ready · " + SiftFolder.PATH);
                    int next = afterFolder;
                    afterFolder = 0;
                    if (next == WIFI) wifiTransfer();
                    else if (next != 0) projectExport(next);
                });
            } catch (IOException | RuntimeException ex) {
                ui.post(() -> {
                    if (isDestroyed()) return;
                    if (linking) task = "";
                    afterFolder = 0;
                    notice("Library folder · " + ex.getMessage() + " · Setup → Library folder to retry");
                });
            }
        });
    }
    private void shareTake(File take) {
        SiftFolder folder = shared;
        if (folder == null) return;
        worker.execute(() -> {
            try { folder.shareTake(take); }
            catch (IOException | RuntimeException ex) {
                ui.post(() -> { if (!isDestroyed()) notice("Shared copy pending · " + ex.getMessage()); });
            }
        });
    }
    void scanShared(TakeBrowser target) {
        SiftFolder folder = shared;
        if (folder == null) return;
        worker.execute(() -> {
            try {
                List<SiftFolder.Entry> files = folder.wavs();
                ui.post(() -> { if (browser == target) target.sharedFiles(files); });
            } catch (IOException | RuntimeException ex) {
                ui.post(() -> { if (browser == target) target.scanFailed(ex.getMessage()); });
            }
        });
    }
    void openShared(SiftFolder.Entry wav) {
        browserImport = wav;
        inspectImport(wav.uri);
    }
    void browseTakes() {
        if (browser != null || mic != null || !task.isEmpty() || closingMic)
            return;
        stopAudio();
        browser = new TakeBrowser(this, library);
        browser.show();
        scanShared(browser);
        lockModalPanel(true);
    }
    private void lockModalPanel(boolean open) {
        if (lower == null)
            return;
        int flags =
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        if (open)
            lower.getWindow().addFlags(flags);
        else
            lower.getWindow().clearFlags(flags);
    }
    void browserClosed() {
        browser = null;
        lockModalPanel(false);
        savedTakes = library.active();
        refresh();
    }
    void navigate(Controls.Page next) {
        if (page == next && !reviewing && !toolSettings && !aboutOpen && workPanel == WorkPanel.NONE)
            return;
        if (compose.arranging() || next == Controls.Page.ARRANGE) {
            stopAudio();
            compose.invalidate();
        }
        closeWorkPanel();
        toolSettings = false;
        reviewing = false;
        aboutOpen = false;
        boolean oldGrid = detailSelection();
        page = next;
        if (oldGrid != detailSelection())
            field.resolutionChanged();
        if (next == Controls.Page.ARRANGE) {
            compose.loopFrom = start;
            compose.loopTo = end;
        }
        field.arrangeExtent();
        if (page == Controls.Page.TAKES) {
            savedTakes = library.active();
            takePage = Math.max(0, Arrays.asList(savedTakes).indexOf(take)) / Controls.TAKES_PER_PAGE;
        }
        refresh();
    }
    void showAbout(boolean open) {
        aboutOpen = open;
        refresh();
    }
    String versionLabel() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException ex) {
            return "";
        }
    }
    void showReview(boolean open) {
        if (open && group.isEmpty())
            return;
        reviewing = open;
        refresh();
    }
    boolean closingCapture() {
        return closingMic;
    }
    float meterPeak() {
        return mic != null ? mic.peak : player != null ? player.outputPeak : levels != null ? levels.peak : 0;
    }
    void configureTool(boolean open) {
        toolSettings = open;
        refresh();
    }
    void cycleBlend() {
        SpectralPaint.Blend[] modes = SpectralPaint.Blend.values();
        setBlend(modes[(blend().ordinal() + 1) % modes.length]);
    }
    void setBlend(SpectralPaint.Blend next) {
        if (tool == Tool.WAND)
            wandBlend = next;
        else
            brushBlend = next;
        getPreferences(MODE_PRIVATE)
            .edit()
            .putString(tool == Tool.WAND ? "wandBlend" : "brushBlend", next.name())
            .apply();
        refresh();
    }
    void toggleToolLevel() {
        if (tool == Tool.WAND) {
            wandAuto = !wandAuto;
            getPreferences(MODE_PRIVATE).edit().putBoolean("wandAuto", wandAuto).apply();
        } else {
            brushGate = !brushGate;
            getPreferences(MODE_PRIVATE).edit().putBoolean("brushGate", brushGate).apply();
        }
        refresh();
    }
    enum Param { RADIUS, REACH, SPREAD, FLOOR, LOW, HIGH }
    void parameter(Param param) {
        String title, key;
        int value, min, max;
        switch (param) {
            case REACH:
                title = "Wand tap reach (dp, 0 for exact tap)";
                key = "wandReach";
                value = wandReach;
                min = 0;
                max = 48;
                break;
            case SPREAD:
                title = "Wand spread below the seed (dB)";
                key = "wandSpread";
                value = wandSpread;
                min = 3;
                max = 36;
                break;
            case RADIUS:
                title = "Brush radius (dp)";
                key = "brushRadius";
                value = brushRadius;
                min = 2;
                max = 96;
                break;
            case FLOOR:
                title = "Amplitude threshold (dBFS)";
                key = "floorDb";
                value = floorDb;
                min = -90;
                max = 0;
                break;
            case LOW:
                title = "Minimum frequency (Hz)";
                key = "lowHz";
                value = lowHz;
                min = 0;
                max = highHz - 1;
                break;
            default:
                title = "Maximum frequency (Hz)";
                key = "highHz";
                value = highHz;
                min = lowHz + 1;
                max = Wave.RATE / 2;
        }
        EditDialogs.number(this, title, min, max, value, number -> {
            switch (param) {
                case REACH:
                    wandReach = number;
                    break;
                case SPREAD:
                    wandSpread = number;
                    break;
                case RADIUS:
                    brushRadius = number;
                    break;
                case FLOOR:
                    floorDb = number;
                    break;
                case LOW:
                    lowHz = number;
                    break;
                case HIGH:
                    highHz = number;
                    break;
            }
            getPreferences(MODE_PRIVATE).edit().putInt(key, number).apply();
            refresh();
        });
    }
    void openWorkPanel(WorkPanel next) {
        if (!ready() || (next == WorkPanel.LENS && channels != 2)
            || (next == WorkPanel.PEEL && (exactSearch == null || group.isEmpty()))) return;
        lensFromPeel = next == WorkPanel.LENS && workPanel == WorkPanel.PEEL;
        if (!lensFromPeel) stopAudio();
        selectedLayer = 0;
        reviewing = toolSettings = false;
        workPanel = next;
        if (next == WorkPanel.EDGES) {
            edges = new TimeEdges(frames, end > start ? start : 0, end > start ? end : frames);
            cursor = edges.from;
        }
        if (next == WorkPanel.TONE) {
            tone = new SpectralTone(end > start ? start : 0, end > start ? end : frames, frames, selection);
            toneControl = SpectralTone.Control.EXPOSURE;
            cursor = tone.from;
        }
        if (next == WorkPanel.PEEL) cursor = 0;
        refresh();
    }
    void backWorkPanel() {
        if (workPanel == WorkPanel.LENS && lensFromPeel) {
            workPanel = WorkPanel.PEEL;
            lensFromPeel = false;
            refresh();
        } else closeWorkPanel();
    }
    void closeWorkPanel() {
        if (compose.brush != null)
            compose.leave();
        if (peeling() || tone != null || edges != null) stopAudio();
        tone = null;
        placement = null;
        edges = null;
        lensFromPeel = false;
        workPanel = WorkPanel.NONE;
        refresh();
    }
    void changeLens(StereoLens.Mode mode, int low, int high) {
        if (!ready() || channels != 2) return;
        boolean changed = mode != lens.mode;
        lens = new StereoLens(mode,low,high);
        if (changed) field.resolutionChanged();
        if (player != null && player.mix == null && selectedLayer == 0 && end > start && mode != StereoLens.Mode.LEVEL) {
            stopAudio();
            audition();
        } else updateLiveMix(false);
        refresh();
    }
    void focusLens() {
        if (!ready() || end <= start || lens.mode == StereoLens.Mode.LEVEL || channels != 2) return;
        stopAudio();
        File version = working, wav = source();
        int first = start, last = end, size = fftSize();
        StereoLens range = lens;
        SpectralRegion shape = selection;
        task = "Selecting stereo cells…";
        refresh();
        worker.execute(() -> {
            try {
                SpectralRegion focused = range.focus(wav,size,first,last,shape);
                ui.post(() -> {
                    task = "";
                    if (!isDestroyed() && version.equals(working)) {
                        select(focused);
                        workPanel = WorkPanel.NONE;
                        notice("Stereo cells selected");
                    }
                    refresh();
                });
            } catch (Exception ex) { taskError(ex); }
        });
    }
    private static Peel selectedMix(int first, int last, SpectralRegion shape, StereoLens lens) {
        return new Peel(Collections.singletonList(new Occurrences.Item(first,last,shape,true)),lens,0,-60);
    }
    private void updateLiveMix(boolean regroup) {
        if (player == null || !(player.mix instanceof Peel.Live)) return;
        Peel.Live live = (Peel.Live) player.mix;
        if (peeling()) {
            live.mix = regroup ? new Peel(group,lens,matchDb,remainderDb)
                : new Peel(live.mix,lens,matchDb,remainderDb);
        } else {
            live.mix = new Peel(live.mix,lens,0,-60);
        }
    }
    void peelLevel(boolean matches, int db) {
        if (matches) matchDb = db;
        else remainderDb = db;
        updateLiveMix(false);
        refresh();
    }
    void applyPeel() {
        if (ready() && exactSearch != null)
            renderAudio(null,null,null,new Peel(group,lens,matchDb,remainderDb),null);
    }
    void toneValue(int value) {
        if (tone == null || !ready()) return;
        value = Math.max(-toneControl.limit, Math.min(toneControl.limit, value));
        if (value == tone.settings.get(toneControl)) return;
        tone.settings = tone.settings.with(toneControl, value);
        refresh();
    }
    void applyTone() {
        if (tone != null && ready() && !tone.settings.neutral && !tone.bypass) {
            SpectralTone render = tone.snapshot();
            closeWorkPanel();
            renderAudio(null, null, null, null, render);
        }
    }
    void familyTolerance() {
        EditDialogs.number(this,"Harmonic tolerance (cents)",5,150,harmonicCents,n -> {
            harmonicCents = n;
            if (harmonicFamily && trackedSelection()) expandFamily(partials);
            else refresh();
        });
    }
    void familyMode() {
        harmonicFamily = !harmonicFamily;
        if (harmonicFamily) {
            addPartials = false;
            if (trackedSelection()) { expandFamily(partials); return; }
        }
        refresh();
    }
    private void expandFamily(Partials seed) {
        stopAudio();
        File version = working, index = new File(layerDir, Occurrences.INDEX), wav = source();
        int cents = harmonicCents;
        task = "Finding harmonic family…";
        refresh();
        worker.execute(() -> {
            try {
                Occurrences.ensureIndex(wav,index,seed.size);
                Partials family = Partials.family(index,seed,cents);
                family.save(version);
                ui.post(() -> showPartials(version,family,0));
            } catch (Exception ex) { taskError(ex); }
        });
    }
    boolean trackedSelection() {
        return partials != null && partials.region != null && selection == partials.region;
    }
    void pickPartial(int sample, float band, float reach, SpectrumViewRange view) {
        if (!ready())
            return;
        File version = working, wav = source(), index = new File(layerDir, Occurrences.INDEX);
        int size = fftSize(), count = frames;
        boolean family = harmonicFamily;
        int cents = harmonicCents;
        Partials prior = !family && addPartials && trackedSelection() ? partials : null;
        stopAudio();
        task = "Tracing partial…";
        refresh();
        worker.execute(() -> {
            try {
                Occurrences.ensureIndex(wav, index, size);
                Partials base = Partials.pick(index, size, count, sample, band, reach, view, prior);
                Partials next = family ? Partials.family(index,base,cents) : base;
                next.save(version);
                ui.post(() -> showPartials(version, next, sample));
            } catch (Exception e) {
                taskError(e);
            }
        });
    }
    void recallPartials() {
        if (!ready())
            return;
        File version = working;
        int count = frames;
        stopAudio();
        task = "Reading partials…";
        refresh();
        worker.execute(() -> {
            try {
                Partials saved = Partials.load(version, count);
                ui.post(() -> showPartials(version, saved, 0));
            } catch (Exception e) {
                taskError(e);
            }
        });
    }
    private void showPartials(File version, Partials next, int sample) {
        task = "";
        if (isDestroyed() || !version.equals(working)) {
            refresh();
            return;
        }
        partials = next;
        if (next.region == null)
            select(sample, sample);
        else
            select(next.region);
        status = next.tracks.size() + " partials selected";
        refresh();
    }
    void partialCanvas(Partials.Mix mode) {
        if (ready() && trackedSelection())
            renderAudio(null, partials, mode);
    }
    void paintSelection(
        int[] times, float[] heights, int timeRadius, float bandRadius, SpectrumViewRange view) {
        if (!ready() || times.length == 0)
            return;
        boolean wand = tool == Tool.WAND, gate = brushGate, auto = wandAuto;
        int spread = wandSpread;
        File wav = source(), index = new File(layerDir, Occurrences.INDEX);
        boolean detailed = detailSelection();
        int size = detailed ? selectionFFT : fftSize(), samples = frames, lo = lowHz, hi = highHz,
            db = floorDb;
        SpectralRegion prior = selection;
        SpectralPaint.Blend mode = blend();
        task = wand ? "Selecting connected cells…" : "Painting selection…";
        refresh();
        worker.execute(() -> {
            try (Wave.Reader reader = detailed ? new Wave.Reader(wav) : null;
                 Spectrum.Pair pair = detailed ? new Spectrum.Pair(reader, new Spectrum(size)) : null) {
                if (!detailed)
                    Occurrences.ensureIndex(wav, index, size);
                SpectralPaint paint = detailed ? new SpectralPaint(pair, lo, hi, db)
                                               : new SpectralPaint(index, samples, size, lo, hi, db);
                SpectralPaint.WandSelection picked = wand
                    ? paint.wand(times[0], heights[0], view, timeRadius, bandRadius, auto, spread)
                    : null;
                BitSet stroke = picked != null
                    ? picked.cells
                    : paint.brush(times, heights, Math.max(timeRadius, paint.hop), bandRadius, gate);
                SpectralRegion region = paint.combine(stroke, prior, mode);
                ui.post(() -> {
                    task = "";
                    if (wav.equals(source())) {
                        if (region == null)
                            select(times[0], times[0]);
                        else
                            select(region);
                        status = region == null ? "Selection empty"
                                                : picked != null ? picked.readout() : "Brush selection ready";
                    }
                    refresh();
                });
            } catch (Exception ex) {
                taskError(ex);
            }
        });
    }
    void newCanvas() {
        if (!ready() || end <= start)
            return;
        renderAudio(null, null, null);
    }
    void process() {
        if (processJob) {
            cancelRender();
            return;
        }
        if (ready())
            EditDialogs.process(this);
    }
    void cancelRender() {
        cancelProcess = true;
        task = "Canceling render…";
        refresh();
    }
    void renderAudio(Transforms.Effect process, Partials tones, Partials.Mix mode) {
        renderAudio(process,tones,mode,null,null);
    }
    private void renderAudio(Transforms.Effect process, Partials tones, Partials.Mix mode, Peel peel, SpectralTone grading) {
        if (!ready())
            return;
        stopAudio();
        boolean transform = process != null;
        int value = transform ? processValues[process.ordinal()] : 0;
        String kind = transform ? process.label + " " : "";
        if (process == Transforms.Effect.TRANSPOSE)
            kind += Transforms.interval(value) + " ";
        final int backgroundDb = bedDb;
        if (tones != null)
            kind = mode.label + (mode == Partials.Mix.FOREGROUND ? " " + backgroundDb + " dB " : " ");
        final String label = grading != null ? "Spectral tone" : peel != null ? "Spectral peel" : kind.trim();
        boolean rendering = transform || tones != null || peel != null || grading != null;
        File parent = take, previous = working, dry = source(), wav = tones == null ? audioFile() : dry;
        File target = rendering ? parent : new File(root, Takes.next(root).getName() + " canvas");
        final int tail = process == Transforms.Effect.ACCUMULATE ? tailMs : 0, originalLength = frames;
        boolean overlay = process == Transforms.Effect.ACCUMULATE || process == Transforms.Effect.CONVOLVE;
        int[] refs = rendering && result.requested != null ? result.requested.clone() : Takes.AUTO.clone();
        SpectralRegion[] regions = rendering ? result.regions.clone() : new SpectralRegion[2];
        Learned[] models = rendering ? result.models.clone() : new Learned[2];
        int first = peel == null && end > start ? start : 0, last = peel == null && end > start ? end : frames, size = fftSize();
        SpectralRegion shape = selection;
        boolean directInput = transform && shape == null && first == 0 && last == frames;
        File impulse = process == Transforms.Effect.CONVOLVE && clipboardIR ? clipboard : null;
        if (process == Transforms.Effect.CONVOLVE && clipboardIR && impulse == null) {
            notice("Copy an impulse on Edit first");
            return;
        }
        cancelProcess = false;
        processJob = rendering;
        task = rendering ? label + " 0%" : "Extracting new canvas…";
        refresh();
        worker.execute(() -> {
            File stage =
                new File(rendering ? parent : root, (rendering ? "edit-" : ".canvas-") + UUID.randomUUID());
            try {
                int inputLength = last - first;
                int total = transform ? Transforms.length(process, inputLength,
                                impulse == null ? inputLength : Wave.samples(impulse), value, tail)
                                      : inputLength;
                int finalLength = rendering ? (overlay ? Math.max(originalLength, first + total)
                                                       : originalLength - inputLength + total)
                                            : total;
                if (finalLength > Wave.MAX_SAMPLES)
                    throw new IOException("Edited take exceeds 15 minutes");
                if (root.getUsableSpace()
                    < Math.max(Wave.channels(wav), impulse == null ? 1 : Wave.channels(impulse))
                            * (15L * finalLength + 3L * total
                                + (transform && !directInput ? 3L * inputLength : 0))
                        + 2 * 1024 * 1024)
                    throw new IOException("Insufficient space for this canvas and its layers");
                if (!stage.mkdir())
                    throw new IOException("Cannot create canvas");
                File audio = new File(stage, "take.wav");
                File wet = rendering ? new File(stage, "processed.wav") : audio;
                File input = directInput ? wav : transform ? new File(stage, "process-input.wav") : audio;
                int[] reported = {-1};
                Analysis.Progress progress = pct -> {
                    if (rendering && cancelProcess)
                        throw new InterruptedIOException("Render canceled");
                    if (rendering && pct != reported[0]) {
                        reported[0] = pct;
                        ui.post(() -> {
                            if (processJob && !cancelProcess) {
                                task = label + " " + pct + "%";
                                refresh();
                            }
                        });
                    }
                };
                if (grading != null) {
                    try (OutputStream out = new BufferedOutputStream(new FileOutputStream(wet))) {
                        Wave.exportMixed(dry, first, last, null, size, out, p -> progress.update(p * 65 / 100), grading);
                    }
                } else if (peel != null) {
                    try (OutputStream out = new BufferedOutputStream(new FileOutputStream(wet))) {
                        Wave.export(dry,0,originalLength,null,size,out,p -> progress.update(p * 65 / 100),peel);
                    }
                } else if (tones != null)
                    tones.render(wav, wet, mode, backgroundDb, p -> progress.update(p * 65 / 100));
                else if (!directInput)
                    try (OutputStream out = new BufferedOutputStream(new FileOutputStream(input))) {
                        Wave.export(wav, first, last, shape, size, out, p -> progress.update(p / 20));
                    }
                if (transform) {
                    Transforms.render(input, wet, impulse, process, value, size, tail,
                        p -> progress.update(5 + p * 55 / 100));
                }
                if (rendering) {
                    File subtract = transform && (!wav.equals(dry) || shape != null) ? input : null;
                    if (first == 0 && last == originalLength && subtract == null)
                        Takes.move(wet, audio);
                    else {
                        TakeEditor.apply(dry, subtract, wet, audio, first, last, overlay,
                            p -> progress.update(60 + p / 20));
                        java.nio.file.Files.delete(wet.toPath());
                    }
                    if (transform && !directInput)
                        java.nio.file.Files.delete(input.toPath());
                    int affectedEnd = overlay ? Math.min(originalLength, first + total) : last;
                    if (peel == null && grading == null)
                        TakeEditor.adjustMarks(refs, regions, first, affectedEnd, overlay ? 0 : total - inputLength);
                    Takes.saveMarks(stage, refs);
                }
                File layers = new File(stage, "layers-" + UUID.randomUUID());
                if (!layers.mkdir())
                    throw new IOException("Cannot create canvas analysis");
                Analysis.run(
                    audio, layers, refs, regions, size, models, p -> progress.update(65 + p * 34 / 100));
                Takes.publish(stage, layers);
                progress.update(100);
                if (rendering) {
                    TakeEditor.label(stage, label);
                    TakeEditor.commit(parent, stage, previous);
                } else {
                    WavImport.saveRate(stage, WavImport.loadRate(parent));
                    Takes.move(stage, target);
                }
                ui.post(() -> {
                    processJob = false;
                    task = "";
                    if (isDestroyed())
                        return;
                    toolSettings = false;
                    openTake(target);
                    page = Controls.Page.EDIT;
                    if (grading != null && grading.region != null) select(grading.region);
                    else if (rendering && (grading == null || first != 0 || last != originalLength))
                        select(first, first + total);
                    notice(rendering ? label + " applied · draft" : "Selection opened as a new canvas");
                });
            } catch (Exception ex) {
                TakeEditor.discard(stage);
                ui.post(() -> {
                    processJob = false;
                    task = "";
                    if (!isDestroyed())
                        notice(ex.getMessage());
                });
            }
        });
    }
    void openSavedTake(File dir) {
        if (mic != null || !task.isEmpty() || (dir.equals(take) && result != null))
            return;
        openTake(dir);
    }
    private void openTake(File dir) {
        shareTake(dir);
        stopAudio();
        compose.reset();
        compose.scene = null;
        compose.loopFrom = compose.loopTo = 0;
        partials = null;
        tone = null;
        placement = null;
        edges = null;
        workPanel = WorkPanel.NONE;
        lens = StereoLens.OFF;
        take = dir;
        getPreferences(MODE_PRIVATE).edit().putString("lastTake", dir.getName()).apply();
        savedTakes = library.active();
        takePage = Math.max(0, Arrays.asList(savedTakes).indexOf(dir)) / Controls.TAKES_PER_PAGE;
        history = TakeEditor.history(dir);
        final File version = history.current();
        revisionLabel = TakeEditor.label(dir, version);
        working = version;
        eventBed = null;

        reviewing = false;
        setGroup(Collections.emptyList());
        levels = null;
        selection = null;
        cursor = start = end = 0;
        selectedLayer = 0;
        fragment = -1;
        matches = null;
        layerDir = Takes.layers(version);
        result = null;
        frames = 0;
        channels = 1;
        takeBits = 0;
        captureRate = Wave.RATE;
        try (Wave.Reader reader = new Wave.Reader(new File(version, "take.wav"))) {
            frames = reader.count;
            channels = reader.channels;
            takeBits = reader.bits;
            captureRate = WavImport.loadRate(dir);
            eventBed = EventBed.load(version, frames, channels);
            ambienceSeconds = eventBed == null ? EventBed.DEFAULT_SECONDS : eventBed.seconds;
            eventSensitivity = eventBed == null ? EventBed.DEFAULT_SENSITIVITY : eventBed.sensitivity;
            if (layerDir != null && new File(layerDir, "index.bin").isFile())
                result = Analysis.Result.load(new File(layerDir, "index.bin"));
        } catch (IOException e) {
            notice(e.getMessage());
        }
        try {
            compose.load(version, frames);
        } catch (IOException e) {
            notice("Arrangement · " + e.getMessage());
        }
        field.showTake(timeline());
        status = (working.equals(take) ? "Original" : "Edited take") + " · 48 kHz "
            + (channels == 2 ? "linked stereo" : "mono");
        if (!meterWorker.isShutdown())
            meterWorker.execute(() -> {
                try {
                    Wave.Levels measured = Wave.levels(new File(version, "take.wav"));
                    ui.post(() -> {
                        if (!version.equals(working) || isDestroyed())
                            return;
                        levels = measured;
                        if (player != null)
                            player.gain = monitorGain();
                        refresh();
                    });
                } catch (IOException e) {
                    ui.post(() -> {
                        if (version.equals(working) && !isDestroyed())
                            notice("Could not measure source level");
                    });
                }
            });
        if (result == null && !busy())
            analyze(dir, Takes.marks(version), new SpectralRegion[2], fftSize());
        refresh();
    }
    private void analyze(File dir, int[] refs, SpectralRegion[] regions, int size) {
        analyze(dir, refs, regions, size, result == null ? new Learned[2] : result.models.clone(), -1, null,
            false);
    }
    private void analyze(File dir, int[] refs, SpectralRegion[] regions, int size, Learned[] models, int slot,
        List<Occurrences.Item> examples, boolean reviewed) {
        final File version = working;
        jobs.put(dir, 0);
        refresh();
        worker.execute(() -> {
            File output = new File(version, "layers-" + UUID.randomUUID());
            File previous = Takes.layers(version);
            try {
                File audio = new File(version, "take.wav");
                long required = 12L * Wave.samples(audio) * Wave.channels(audio) + 2L * 1024 * 1024;
                if (dir.getUsableSpace() < required)
                    throw new IOException("Insufficient space for three WAV layers");
                if (!output.mkdir())
                    throw new IOException("Cannot create analysis directory");
                int[] last = {-1};
                if (examples != null)
                    models[slot] = Learned.train(new File(version, "take.wav"), size, examples, reviewed);
                Analysis.Result completed = Analysis.run(
                    new File(version, "take.wav"), output, refs, regions, size, models, percent -> {
                        if (percent != last[0]) {
                            last[0] = percent;
                            ui.post(() -> {
                                jobs.put(dir, percent);
                                if (version.equals(working))
                                    refresh();
                            });
                        }
                    });
                Takes.publish(version, output);
                ui.post(() -> {
                    jobs.remove(dir);
                    if (version.equals(working)) {
                        layerDir = output;
                        boolean resized = result != null && result.fftSize != completed.fftSize;
                        result = completed;
                        if (resized) {
                            reviewing = false;
                            setGroup(Collections.emptyList());
                            field.resolutionChanged();
                        }
                        matches = null;
                        if (slot >= 0)
                            selectedLayer = slot + 1;
                        status = slot < 0 ? "Layers ready"
                                          : (slot == 0 ? "A" : "B")
                                + (reviewed ? " · learned from " + examples.size() + " occurrences"
                                            : " · learned changing sound");
                        refresh();
                    }
                });
                Takes.discardLayers(previous);
            } catch (Exception ex) {
                Takes.discardLayers(output);
                ui.post(() -> {
                    jobs.remove(dir);
                    if (version.equals(working))
                        notice("Original saved · analysis failed: " + ex.getMessage());
                });
            }
        });
    }
    void select(int from, int to) {
        reviewing = false;
        setGroup(Collections.emptyList());
        selection = null;
        start = from;
        end = to;
        cursor = from;
        fragment = -1;
        matches = null;
        refresh();
    }
    void select(SpectralRegion region) {
        reviewing = false;
        setGroup(Collections.emptyList());
        selection = region;
        selectedLayer = 0;
        start = cursor = region.start;
        end = region.end;
        matches = null;
        fragment = -1;
        refresh();
    }
    void chooseTool(Tool next) {
        if (next == tool)
            return;
        stopAudio();
        boolean oldGrid = detailSelection();
        tool = next;
        if (oldGrid != detailSelection())
            field.resolutionChanged();
        refresh();
    }
    void whole() {
        stopAudio();
        select(0, 0);
    }
    int[] boundaries() {
        return sceneMode ? result.scenes : result.cuts;
    }
    void toggleScenes() {
        if (!ready())
            return;
        sceneMode = !sceneMode;
        fragment = -1;
        matches = null;
        fragment(1);
        notice(sceneMode ? (boundaries().length - 1) + " scenes" : (boundaries().length - 1) + " fragments");
    }
    void fragment(int delta) {
        reviewing = false;
        setGroup(Collections.emptyList());
        if (result == null)
            return;
        stopAudio();
        selection = null;
        matches = null;
        int count = boundaries().length - 1;
        fragment = fragment < 0 ? (delta > 0 ? 0 : count - 1) : (fragment + delta + count) % count;
        start = boundaries()[fragment];
        end = boundaries()[fragment + 1];
        cursor = start;
        refresh();
    }
    void similar() {
        reviewing = false;
        setGroup(Collections.emptyList());
        if (!task.isEmpty() || result == null || selection != null)
            return;
        stopAudio();
        if (matches == null) {
            matches = result.similar(start, end, boundaries());
            matchIndex = 0;
        }
        if (matches.isEmpty()) {
            notice("Select a shorter example to find related fragments.");
            return;
        }
        fragment = matches.get(matchIndex);
        status = "Related fragment " + (matchIndex + 1) + " of " + matches.size();
        matchIndex = (matchIndex + 1) % matches.size();
        start = boundaries()[fragment];
        end = boundaries()[fragment + 1];
        cursor = start;
        audition();
    }
    Occurrences.Search exactSearch;
    int similarity = Occurrences.DEFAULT_SIMILARITY;
    void setGroup(List<Occurrences.Item> items) {
        if (peeling()) closeWorkPanel();
        if (group != items) reviewPage = 0;
        exactSearch = null;
        group = items;
    }
    void setSimilarity(int cutoff) {
        if (exactSearch == null) return;
        similarity = Math.max(Occurrences.MIN_SIMILARITY, Math.min(100, cutoff));
        group = exactSearch.at(similarity);
        updateLiveMix(true);
        reviewPage = 0;
        status = (group.size() - 1) + (group.size() == 2 ? " match" : " matches") + " · amber";
        refresh();
    }
    boolean eventGroup() {
        return eventBed != null && group == eventBed.items;
    }
    boolean eventSettingsReady() {
        return eventBed != null && eventBed.seconds == ambienceSeconds
            && eventBed.sensitivity == eventSensitivity && eventBed.size == fftSize();
    }
    void previewSeparation(int which) {
        if (!ready())
            return;
        if (end > start) {
            int at = playFrame();
            whole();
            cursor = at;
        }
        if (which == 0 || eventSettingsReady()) {
            if (which != 0)
                setGroup(eventBed.items);
            layer(which);
            transportPlay();
            return;
        }
        File version = working, index = new File(layerDir, Occurrences.INDEX);
        int size = fftSize(), seconds = ambienceSeconds, sensitivity = eventSensitivity;
        stopAudio();
        task = "Separating events 0%";
        refresh();
        worker.execute(() -> {
            try {
                int[] reported = {-1};
                EventBed rendered = EventBed.separate(version, index, size, seconds, sensitivity, pct -> {
                    if (isDestroyed())
                        throw new IOException("Separation interrupted");
                    if (pct != reported[0]) {
                        reported[0] = pct;
                        ui.post(() -> {
                            task = "Separating events " + pct + "%";
                            refresh();
                        });
                    }
                });
                ui.post(() -> {
                    task = "";
                    if (isDestroyed() || !version.equals(working))
                        return;
                    eventBed = rendered;
                    setGroup(rendered.items);
                    status = group.size() + " events · amber";
                    if (separating() && visible && !reviewing) {
                        layer(which);
                        transportPlay();
                    }
                    refresh();
                });
            } catch (Exception ex) {
                taskError(ex);
            }
        });
    }
    void reviewEvents() {
        if (!eventSettingsReady() || !ready())
            return;
        setGroup(eventBed.items);
        layer(EventBed.EVENTS);
        showReview(true);
    }
    File audioFile() {
        if (take == null)
            return null;
        if (selectedLayer >= EventBed.EVENTS)
            return eventBed.audio(selectedLayer);
        return selectedLayer == 0 ? source() : new File(layerDir, Analysis.FILES[selectedLayer]);
    }
    void layer(int which) {
        if (!task.isEmpty() || mic != null || take == null || (which != 0 && result == null))
            return;
        if (which >= EventBed.EVENTS && eventBed == null)
            return;
        boolean resume = playing();
        int at = playFrame();
        stopAudio();
        selectedLayer = which;
        cursor = at;
        if (resume)
            audition();
        refresh();
    }
    void stopAudio() {
        compose.cancelPlay();
        if (player != null) {
            cursor = playFrame();
            Audition old = player;
            player = null;
            old.halt();
        }
        refresh();
    }
    void transportPlay() {
        if (!playing() && mic == null && take != null && task.isEmpty())
            audition();
    }
    void transportStop() {
        stopAudio();
        cursor = edges != null ? edges.from : peeling() ? 0 : end > start ? start : 0;
        refresh();
    }
    void seekTransport(int position) {
        if (mic != null || take == null)
            return;
        int at = Math.max(0, Math.min(timeline(), position));
        if (compose.active()) {
            cursor = at;
            refresh();
            return;
        }
        if (edges != null) {
            cursor = Math.max(edges.from, Math.min(edges.to - 1, at));
            refresh();
            return;
        }
        if (tone != null) at = Math.max(tone.from, Math.min(tone.to - 1, at));
        if (!peeling() && end > start && (at < start || at >= end)) {
            selection = null;
            start = end = 0;
            fragment = -1;
            matches = null;
        }
        cursor = at;
        refresh();
    }
    double monitorGain() {
        return autoListen && levels != null ? levels.monitorGain : 1;
    }
    void toggleListen() {
        autoListen = !autoListen;
        getPreferences(MODE_PRIVATE).edit().putBoolean("autoListen", autoListen).apply();
        if (player != null)
            player.gain = monitorGain();
        refresh();
    }
    void toggleInput() {
        if (mic != null)
            return;
        rawMic = !rawMic;
        getPreferences(MODE_PRIVATE).edit().putBoolean("rawMic", rawMic).apply();
        refresh();
    }
    String levelReadout() {
        if (mic != null)
            return mic.ready ? mic.input + " · " + Wave.dbfs(mic.peak) + " dBFS" : mic.input;
        if (player != null)
            return (player.route.isEmpty() ? "Playback" : player.route) + "  ·  output peak "
                + Wave.dbfs(player.outputPeak) + " dBFS";
        if (levels == null)
            return take == null ? "48 kHz mono" : "Measuring source level…";
        if (levels.peak == 0)
            return "Source is digitally silent";
        return "Source peak " + Wave.dbfs(levels.peak) + "  ·  RMS " + Wave.dbfs(levels.rms) + " dBFS";
    }
    private void audition() {
        if (compose.active()) {
            compose.play();
            return;
        }
        if (take == null || mic != null)
            return;
        boolean peeling = peeling() && exactSearch != null;
        int first = !peeling && end > start ? start : 0, limit = !peeling && end > start ? end : frames;
        Peel mix = peeling ? new Peel(group,lens,matchDb,remainderDb)
            : lens.mode != StereoLens.Mode.LEVEL && selectedLayer == 0 && end > start
                ? selectedMix(start,end,selection,lens) : null;
        if (edges != null) { first = edges.from; limit = edges.to; mix = null; }
        if (cursor < first || cursor >= limit)
            cursor = first;
        SpectralStream.Source preview = tone != null ? tone : mix == null ? null : new Peel.Live(mix);
        player = new Audition(
            audioFile(), cursor, limit, edges == null ? selection : null, fftSize(), monitorGain(), preview, edges, (which, error) -> ui.post(() -> {
                if (player != which)
                    return;
                player = null;
                cursor = edges != null ? edges.from : peeling ? 0 : end > start ? start : 0;
                if (error != null)
                    notice(error);
                refresh();
            }));
        player.start();
        refresh();
    }

    void setDisplayOverlap(SpectrumViewRange.Overlap overlap) {
        if (overlap == displayOverlap)
            return;
        displayOverlap = overlap;
        getPreferences(MODE_PRIVATE).edit().putString("displayOverlap", overlap.name()).apply();
        field.resolutionChanged();
    }
    void setFft(int size) {
        if (!Spectrum.supported(size) || size == fftSize() || mic != null || !task.isEmpty()
            || (take != null && !ready()))
            return;
        getPreferences(MODE_PRIVATE).edit().putInt("fft", size).apply();
        if (take != null) {
            stopAudio();
            analyze(take, result.requested == null ? Takes.marks(working) : result.requested.clone(),
                result.regions.clone(), size);
        } else
            refresh();
    }

    void findAll() {
        findAll(false);
    }
    void findAll(boolean variations) {
        if (!ready() || end <= start)
            return;
        stopAudio();
        selectedLayer = 0;
        reviewing = false;
        setGroup(Collections.emptyList());
        File wav = source(), index = new File(layerDir, Occurrences.INDEX);
        int size = fftSize(), first = start, last = end, total = frames;
        SpectralRegion shape = selection;
        task = "Finding similar sounds…";
        refresh();
        worker.execute(() -> {
            try {
                Occurrences.ensureIndex(wav, index, size);
                Occurrences.Search scored = variations ? null : new Occurrences.Search(index, total, size, first, last, shape);
                List<Occurrences.Item> found = variations
                    ? Variations.find(index, total, size, first, last, shape)
                    : scored.at(similarity);
                ui.post(() -> {
                    task = "";
                    if (wav.equals(source()) && first == start && last == end && shape == selection) {
                        setGroup(found);
                        exactSearch = scored;
                        field.fullView();
                        status =
                            (found.size() - 1) + (found.size() == 2 ? " match" : " matches") + " · amber";
                    }
                    refresh();
                });
            } catch (Exception ex) {
                taskError(ex);
            }
        });
    }
    private void taskError(Exception ex) {
        ui.post(() -> {
            task = "";
            notice(ex.getMessage());
        });
    }
    boolean pickMatch(int sample, float band) {
        for (Occurrences.Item hit : group) {
            if (!hit.included || sample < hit.start || sample >= hit.end)
                continue;
            if (hit.region != null && !hit.outline().contains(sample, band))
                continue;
            stopAudio();
            start = cursor = hit.start;
            end = hit.end;
            selection = hit.outline();
            selectedLayer = eventGroup() ? EventBed.EVENTS : 0;
            fragment = -1;
            matches = null;
            status = eventGroup() ? "Event selected · Play to audition"
                                  : hit.seed ? "Example selected" : "Match selected · Play to audition";
            refresh();
            return true;
        }
        return false;
    }
    void exportGroup() {
        exportItems(false);
    }
    void exportItems(boolean fullBed) {
        projectExport(fullBed ? FULL_BED : GROUP);
    }
    void exportSingle() {
        projectExport(SINGLE);
    }
    private void projectExport(int kind) {
        boolean fullBed = kind == FULL_BED;
        if (mic != null || !task.isEmpty() || take == null || (kind == GROUP && group.isEmpty())
            || (fullBed && eventBed == null) || (kind != SINGLE && !ready()) || (busy() && selectedLayer != 0))
            return;
        if (shared == null) {
            afterFolder = kind;
            chooseFolder();
            return;
        }
        ArrayList<Occurrences.Item> included = new ArrayList<>();
        int which = fullBed ? EventBed.BED : kind == GROUP && eventGroup() ? EventBed.EVENTS : selectedLayer;
        File wav = which >= EventBed.EVENTS ? eventBed.audio(which) : audioFile();
        if (kind == ARRANGEMENT) {
            if (compose.scene == null || compose.scene.clips.isEmpty())
                return;
            included.add(new Occurrences.Item(0, compose.scene.frames(), null, false));
        } else if (fullBed)
            included.add(new Occurrences.Item(0, frames, null, false));
        else if (kind == SINGLE)
            included.add(new Occurrences.Item(end > start ? start : 0, end > start ? end : frames, selection, false));
        else
            for (Occurrences.Item h : group)
                if (h.included) included.add(h);
        if (included.isEmpty()) {
            notice("Check at least one item in Review");
            return;
        }
        SiftPopup dialog = new SiftPopup(this,
            "Export " + included.size() + (included.size() == 1 ? " WAV · " : " WAVs · ")
                + (kind == ARRANGEMENT ? "Arrangement" : Controls.LAYERS[which]),
            SiftFolder.PATH + "/Projects/Project/Prefix-001.wav");
        LinearLayout form = dialog.form();
        EditText project = nameField(
            form, "Project folder", getPreferences(MODE_PRIVATE).getString("project", "Field recordings"));
        EditText prefix = nameField(form, "Item group prefix",
            getPreferences(MODE_PRIVATE).getString(fullBed ? "bedPrefix" : "prefix", fullBed ? "Bed" : "Sound"));
        dialog.cancelAction();
        dialog.action("Export", true, () -> {
            String folder, base;
            try {
                folder = ProjectWavs.name(project.getText().toString());
            } catch (IOException ex) {
                project.setError(ex.getMessage());
                return;
            }
            try {
                base = ProjectWavs.name(prefix.getText().toString());
            } catch (IOException ex) {
                prefix.setError(ex.getMessage());
                return;
            }
            dialog.dismiss();
            saveGroup(wav, included, folder, base, fullBed, kind == ARRANGEMENT ? compose.scene.copy() : null,
                kind != ARRANGEMENT && which == 0 && (kind == GROUP || end > start) ? lens : StereoLens.OFF);
        });
        showEditorDialog(dialog);
    }
    private EditText nameField(LinearLayout form, String label, String value) {
        TextView title = SiftPopup.text(this, label, 13, MUTED);
        title.setPadding(0, SiftPopup.dp(this, 4), 0, SiftPopup.dp(this, 2));
        form.addView(title);
        EditText field = SiftPopup.input(this, label);
        field.setText(value);
        field.setSelectAllOnFocus(true);
        form.addView(field);
        return field;
    }
    private void saveGroup(File wav, List<Occurrences.Item> included, String folder, String prefix,
        boolean fullBed, Arrangement arrangement, StereoLens range) {
        if (mic != null || !task.isEmpty() || shared == null) return;
        SiftFolder destination = shared;
        int size = fftSize(), rate = wavRate();
        task = "Exporting " + included.size() + " WAVs…";
        refresh();
        worker.execute(() -> {
            File mix = null;
            try {
                if (arrangement != null) {
                    mix = File.createTempFile("arranged-", ".wav", getCacheDir());
                    arrangement.render(mix, 0, arrangement.frames(), false, size);
                }
                ProjectWavs.export(
                    destination, mix == null ? wav : mix, size, included, folder, prefix, range, rate);
                getPreferences(MODE_PRIVATE)
                    .edit()
                    .putString("project", folder)
                    .putString(fullBed ? "bedPrefix" : "prefix", prefix)
                    .apply();
                ui.post(() -> {
                    task = "";
                    notice("Saved " + included.size() + (included.size() == 1 ? " WAV in " : " WAVs in ")
                        + SiftFolder.PATH + "/Projects/" + folder);
                });
            } catch (Exception ex) {
                taskError(ex);
            } finally {
                if (mix != null)
                    mix.delete();
            }
        });
    }
    enum HistoryAction { UNDO, REDO, SAVE_KEEP, SAVE_CLEAN, ORIGINAL, SAVED }
    void historyAction(HistoryAction action) {
        if (!ready())
            return;
        File parent = take, current = working, saved = history.saved;
        stopAudio();
        task = "Updating edit history…";
        refresh();
        worker.execute(() -> {
            try {
                switch (action) {
                    case UNDO:
                        TakeEditor.step(parent, -1);
                        break;
                    case REDO:
                        TakeEditor.step(parent, 1);
                        break;
                    case SAVE_KEEP:
                    case SAVE_CLEAN:
                        TakeEditor.save(parent, action == HistoryAction.SAVE_KEEP);
                        break;
                    case ORIGINAL:
                    case SAVED:
                        TakeEditor.commit(parent, action == HistoryAction.ORIGINAL ? parent : saved, current);
                        break;
                }
                ui.post(() -> {
                    task = "";
                    if (isDestroyed())
                        return;
                    if (action == HistoryAction.SAVE_KEEP || action == HistoryAction.SAVE_CLEAN) {
                        history = TakeEditor.history(parent);
                        shareTake(parent);
                        notice("Work saved");
                    } else
                        openTake(parent);
                });
            } catch (Exception e) {
                taskError(e);
            }
        });
    }
    void edgeRange(int a, int b) {
        if (edges == null || !ready()) return;
        stopAudio();
        edges.range(a,b);
        cursor = edges.from;
        refresh();
    }
    void edgeParameter(boolean head) {
        TimeEdges e = edges;
        if (e == null) return;
        // Keep a sub-millisecond final endpoint reachable, including on very short takes.
        int perMs = Wave.RATE / 1000;
        int max = (e.total + perMs - 1) / perMs;
        EditDialogs.number(this, head ? "Start (ms)" : "End (ms)", 0, max,
            Math.round((head ? e.from : e.to) / (float)perMs), ms -> {
                if (edges != e) return;
                if (head) edgeRange(Math.min(e.to-1, ms*perMs), e.to);
                else edgeRange(e.from, Math.max(e.from+1, Math.min(e.total, ms*perMs)));
            });
    }
    void edgeFadeFrames(boolean head, int frames) {
        if (edges == null || !ready()) return;
        stopAudio();
        int n = Math.max(0, Math.min(edges.to-edges.from, frames));
        if (head) edges.fadeIn = n; else edges.fadeOut = n;
        cursor = edges.from;
        refresh();
    }
    void applyEdges() {
        if (edges == null || !ready() || !edges.changes()) return;
        TimeEdges edit = edges.snapshot();
        closeWorkPanel();
        edit(TakeEditor.Op.EDGES, null, edit);
    }
    void openPaste() {
        if (!ready() || clipboard == null || selectedLayer != 0) return;
        SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        try {
            int length = Wave.samples(clipboard);
            int origin = prefs.getInt("clipOrigin", -1);
            int anchor = prefs.getInt("clipAnchorHz", 1000);
            placement = new ClipboardPlacement(origin, length, prefs.getInt("clipLowHz", 0),
                prefs.getInt("clipHighHz", ClipboardPlacement.NYQUIST), anchor, cursor, TakeEditor.spectralClip(clipboard));
            openWorkPanel(WorkPanel.PASTE);
        } catch (IOException e) { notice("Cannot open clipboard · " + e.getMessage()); }
    }
    void pasteAt(int frame, int anchorHz) {
        if (placement == null || !ready()) return;
        placement.place(frame, anchorHz);
        refresh();
    }
    void pasteParameter(boolean time) {
        ClipboardPlacement p = placement;
        if (p == null) return;
        if (time) {
            int maxMs = (Wave.MAX_SAMPLES - p.length) / (Wave.RATE / 1000);
            EditDialogs.number(this, "Start (ms)", 0, maxMs, Math.min(maxMs, Math.round(p.at / 48f)),
                ms -> pasteAt(ms * (Wave.RATE / 1000), p.anchorHz + p.shiftHz));
        } else {
            EditDialogs.number(this, "Frequency offset (Hz)", -p.anchorHz, ClipboardPlacement.NYQUIST - p.anchorHz,
                p.shiftHz, hz -> pasteAt(p.at, p.anchorHz + hz));
        }
    }
    void applyPaste() {
        ClipboardPlacement p = placement;
        if (!ready() || p == null || !p.fits(frames)) return;
        closeWorkPanel();
        edit(TakeEditor.Op.PASTE, p, null);
    }
    void edit(TakeEditor.Op op) {
        if (op == TakeEditor.Op.PASTE) openPaste();
        else edit(op, null, null);
    }
    private void edit(TakeEditor.Op op, ClipboardPlacement target, TimeEdges edgeEdit) {
        int from = edgeEdit != null ? edgeEdit.from : target == null ? start : target.at;
        int to = edgeEdit != null ? edgeEdit.to : target == null ? end : target.at;
        edit(op, target, edgeEdit, from, to, null);
    }
    interface AudioEdit {
        void render(File source, File output) throws IOException;
    }
    void applyStereo(StereoField field) {
        edit(TakeEditor.Op.STEREO, null, null, field.from, field.to, field::render);
    }
    void previewStereo(int at, int limit, StereoField field) {
        stopAudio();
        player = new Audition(source(), at, limit, null, fftSize(), monitorGain(), null, null, field,
            (which, error) -> ui.post(() -> {
                if (player != which) return;
                player = null;
                cursor = at;
                if (error != null) notice(error);
                refresh();
            }));
        player.start();
        refresh();
    }
    private void edit(TakeEditor.Op op, ClipboardPlacement target, TimeEdges edgeEdit,
        int first, int last, AudioEdit render) {
        if (!ready() || selectedLayer != 0
            || (render == null
                && (op == TakeEditor.Op.PASTE ? clipboard == null
                                              : op == TakeEditor.Op.EDGES ? edgeEdit == null : end <= start)))
            return;
        stopAudio();
        final int size = fftSize();
        final SpectralRegion shape = selection;
        File rootTake = take, previous = working, wav = source(), oldClip = clipboard;
        int[] refs = result.requested == null ? Takes.marks(working) : result.requested.clone();
        SpectralRegion[] shapes = result.regions.clone();
        Learned[] models = result.models.clone();
        task = op == TakeEditor.Op.COPY ? "Copying selection…" : "Rendering edit…";
        refresh();
        worker.execute(() -> {
            File stage = null, newClip = null;
            try {
                if (op == TakeEditor.Op.CUT || op == TakeEditor.Op.COPY)
                    newClip = TakeEditor.copy(wav, getFilesDir(), first, last, shape, size);
                if (op != TakeEditor.Op.COPY) {
                    stage = new File(rootTake, "edit-" + UUID.randomUUID());
                    if (!stage.mkdir())
                        throw new IOException("Cannot create edit revision");
                    File audio = new File(stage, "take.wav");
                    if (render != null)
                        render.render(wav, audio);
                    else if (edgeEdit != null)
                        edgeEdit.render(wav, audio);
                    else if (target != null)
                        TakeEditor.paste(wav, audio, oldClip, first, target.shiftHz, target.mix, size);
                    else
                        TakeEditor.render(wav, audio, op, first, last, shape, null, size);
                    int until = last, shift = 0;
                    if (op == TakeEditor.Op.PASTE) {
                        int added = Wave.samples(oldClip);
                        if (target.mix)
                            until = first + added;
                        else
                            shift = added;
                    } else if (op == TakeEditor.Op.CUT && shape == null)
                        shift = first - last;
                    if (edgeEdit != null) edgeEdit.trimMarks(refs, shapes);
                    else if (op != TakeEditor.Op.STEREO) TakeEditor.adjustMarks(refs, shapes, first, until, shift);
                    Takes.saveMarks(stage, refs);
                    File layers = new File(stage, "layers-" + UUID.randomUUID());
                    if (!layers.mkdir())
                        throw new IOException("Cannot create edit analysis");
                    Analysis.run(audio, layers, refs, shapes, size, models, percent -> {});
                    Takes.publish(stage, layers);
                }
                if (newClip != null) {
                    int anchor = ClipboardPlacement.anchor(newClip, shape, size);
                    int lowHz = shape == null ? 0 : (int)Math.floor(SpectralRegion.hzForHeight(shape.low));
                    int highHz = shape == null ? ClipboardPlacement.NYQUIST : (int)Math.ceil(SpectralRegion.hzForHeight(shape.high));
                    if (!getPreferences(MODE_PRIVATE).edit().putString("clip", newClip.getName())
                            .putInt("clipOrigin", first).putInt("clipAnchorHz", anchor)
                            .putInt("clipLowHz", lowHz).putInt("clipHighHz", highHz).commit())
                        throw new IOException("Could not save clipboard");
                }
                if (stage != null) {
                    TakeEditor.label(stage,
                        op == TakeEditor.Op.STEREO ? "Stereo field" : op == TakeEditor.Op.PAINT ? "Gain brush"
                                      : edgeEdit != null
                                ? (edgeEdit.trim ? "Trim / fade" : "Fade")
                                : op == TakeEditor.Op.REMOVE ? "Erase"
                                                             : op == TakeEditor.Op.CUT ? "Cut" : "Paste");
                    TakeEditor.commit(rootTake, stage, previous);
                    stage = null;
                }
                File clip = newClip;
                ui.post(() -> {
                    task = "";
                    if (clip != null) {
                        clipboard = clip;
                        if (oldClip != null)
                            oldClip.delete();
                    }
                    if (op != TakeEditor.Op.COPY) {
                        openTake(rootTake);
                        if (edgeEdit != null && edgeEdit.trim) select(0,0);
                        else if (edgeEdit != null) select(first,last);
                        else select(Math.min(frames, first), Math.min(frames, first));
                    }
                    notice(op == TakeEditor.Op.COPY ? "Selection copied" : "Edit applied · draft");
                });
            } catch (Exception ex) {
                if (stage != null)
                    TakeEditor.discard(stage);
                if (newClip != null) {
                    if (newClip.getName().equals(getPreferences(MODE_PRIVATE).getString("clip", ""))) {
                        File publishedClip = newClip;
                        ui.post(() -> {
                            clipboard = publishedClip;
                            if (oldClip != null)
                                oldClip.delete();
                        });
                    } else
                        newClip.delete();
                }
                taskError(ex);
            }
        });
    }
    void export() {
        if (!task.isEmpty() || take == null || mic != null || (busy() && selectedLayer != 0))
            return;
        stopAudio();
        exportFile = audioFile();
        exportFFT = fftSize();
        exportRate = wavRate();
        exportRegion = selection;
        exportLens = selectedLayer == 0 && end > start ? lens : StereoLens.OFF;
        if (selection != null) {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(
                     new FileOutputStream(new File(getFilesDir(), "export-mask.bin"))))) {
                SpectralRegion.write(out, selection);
            } catch (IOException ex) {
                exportFile = null;
                exportRegion = null;
                notice("Cannot save the export selection");
                return;
            }
        }
        exportStart = end > start ? start : 0;
        exportEnd = end > start ? end : frames;
        Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                          .addCategory(Intent.CATEGORY_OPENABLE)
                          .setType("audio/wav")
                          .putExtra(Intent.EXTRA_TITLE,
                              "SIFT " + take.getName() + " "
                                  + (selection != null ? "spectral " : end > start ? "fragment " : "")
                                  + exportFile.getName());
        startActivityForResult(pick, 22);
    }
    void openWav() {
        if (mic != null || !task.isEmpty())
            return;
        Intent pick =
            new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        pick.putExtra(Intent.EXTRA_MIME_TYPES,
            new String[] {"audio/*", "application/octet-stream", "application/x-wav"});
        try {
            startActivityForResult(pick, OPEN_WAV);
        } catch (ActivityNotFoundException e) {
            notice("No Android file picker available");
        }
    }
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        openIntent(intent);
    }
    private void openIntent(Intent intent) {
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null
            && "content".equals(intent.getData().getScheme()))
            inspectImport(intent.getData());
    }
    private InputStream importStream(Uri uri) throws IOException {
        InputStream in = getContentResolver().openInputStream(uri);
        if (in == null)
            throw new IOException("File provider could not open the WAV");
        return in;
    }
    private String importName(Uri uri) {
        String name = null;
        String column = android.provider.OpenableColumns.DISPLAY_NAME;
        try (android.database.Cursor c =
                 getContentResolver().query(uri, new String[] {column}, null, null, null)) {
            if (c != null && c.moveToFirst())
                name = c.getString(c.getColumnIndexOrThrow(column));
        } catch (RuntimeException ignored) {
        }
        if (name == null || name.trim().isEmpty())
            return "WAV";
        name = name.replaceFirst("(?i)\\.wav$", "").replaceAll("[^\\p{L}\\p{N} ._-]", "_").trim();
        if (name.isEmpty())
            return "WAV";
        return name.substring(0, Math.min(48, name.length()));
    }
    private void inspectImport(Uri uri) {
        if (mic != null || !task.isEmpty()) {
            notice("Finish the current operation before opening a WAV");
            return;
        }
        stopAudio();
        if (browserImport != null && !uri.equals(browserImport.uri)) browserImport = null;
        pendingImport = uri;
        task = "Reading WAV…";
        refresh();
        worker.execute(() -> {
            try (InputStream in = importStream(uri)) {
                WavImport header = new WavImport(in);
                String name = importName(uri);
                ui.post(() -> {
                    if (isDestroyed() || isFinishing())
                        return;
                    boolean ultra = WavImport.ultrasonic(header.rate);
                    String info = ultra ? header.rate / 1000 + " kHz · " + WavImport.expansion(header.rate)
                            + " slower at 48 kHz · all samples retained"
                                        : name;
                    if (ultra && header.channels == 1) {
                        task = "Open ultrasonic WAV";
                        refresh();
                        SiftPopup p = new SiftPopup(this, "Open ultrasonic WAV", info);
                        p.choices(new String[] {"Time-expand recording"}, -1,
                            i -> importAudio(uri, name, WavImport.Channel.MONO));
                        p.setOnCancelListener(d -> cancelImport());
                        p.cancelAction();
                        showEditorDialog(p);
                        return;
                    }
                    if (header.channels == 1) {
                        importAudio(uri, name, WavImport.Channel.MONO);
                        return;
                    }
                    task = "Choose a stereo channel";
                    refresh();
                    WavImport.Channel[] modes = {WavImport.Channel.LINKED, WavImport.Channel.LEFT,
                        WavImport.Channel.RIGHT, WavImport.Channel.MID, WavImport.Channel.SIDE};
                    String[] labels = new String[modes.length];
                    for (int i = 0; i < modes.length; i++)
                        labels[i] = modes[i].label;
                    SiftPopup dialog =
                        new SiftPopup(this, ultra ? "Time-expand stereo WAV" : "Open stereo WAV", info);
                    dialog.choices(labels, -1, i -> importAudio(uri, name, modes[i]));
                    dialog.setOnCancelListener(d -> cancelImport());
                    dialog.cancelAction();
                    showEditorDialog(dialog);
                });
            } catch (Exception e) {
                ui.post(() -> failImport(e));
            }
        });
    }
    private void cancelImport() {
        browserImport = null;
        pendingImport = null;
        task = "";
        refresh();
    }
    private void failImport(Exception ex) {
        browserImport = null;
        pendingImport = null;
        task = "";
        if (!isDestroyed())
            notice(
                "Import failed · " + (ex instanceof EOFException ? "Incomplete WAV file" : ex.getMessage()));
    }
    private void importAudio(Uri uri, String name, WavImport.Channel channel) {
        pendingImport = null;
        SiftFolder.Entry entry = browserImport;
        browserImport = null;
        String key = entry == null || entry.modified <= 0 ? null : entry.fingerprint() + "/" + channel;
        SharedPreferences imports = getSharedPreferences("shared-imports", MODE_PRIVATE);
        String remembered = key == null ? null : imports.getString(key, null);
        if (remembered != null) {
            File existing = new File(root, remembered);
            if (new File(existing, "take.wav").isFile()) {
                task = "";
                openTake(existing);
                navigate(Controls.Page.SELECT);
                return;
            }
        }
        task = "Importing WAV…";
        refresh();
        int[] reported = {-1};
        File stage = new File(root, ".canvas-" + UUID.randomUUID());
        String suffix = channel == WavImport.Channel.MONO ? "" : " · " + channel.name();
        File target = new File(root, Takes.next(root).getName() + " import " + name + suffix);
        worker.execute(() -> {
            try (InputStream in = importStream(uri)) {
                WavImport source = new WavImport(in);
                if (root.getUsableSpace()
                    < (channel == WavImport.Channel.LINKED ? 30L : 15L) * source.outputFrames + 2097152L)
                    throw new IOException("Not enough space for the take and layers");
                if (!stage.mkdir())
                    throw new IOException("Cannot create import");
                source.convert(new File(stage, "take.wav"), channel, p -> {
                    if (isDestroyed() || isFinishing())
                        throw new InterruptedIOException("Import interrupted");
                    if (p != reported[0]) {
                        reported[0] = p;
                        ui.post(() -> {
                            if (!isDestroyed()) {
                                task = "Importing " + p + "%";
                                refresh();
                            }
                        });
                    }
                });
                WavImport.saveRate(stage, source.rate);
                if (entry != null && !WavImport.ultrasonic(source.rate)
                    && (channel == WavImport.Channel.MONO || channel == WavImport.Channel.LINKED))
                    new File(stage, "shared-source").createNewFile();
                Takes.move(stage, target);
                if (key != null) imports.edit().putString(key, target.getName()).apply();
                ui.post(() -> {
                    task = "";
                    if (isDestroyed())
                        return;
                    openTake(target);
                    navigate(Controls.Page.SELECT);
                    notice("Opened " + Takes.title(target));
                });
            } catch (Exception e) {
                TakeEditor.discard(stage);
                ui.post(() -> failImport(e));
            }
        });
    }
    @Override
    protected void onActivityResult(int code, int resultCode, Intent data) {
        super.onActivityResult(code, resultCode, data);
        if (code == SiftFolder.CHOOSE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri tree = data.getData();
                int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                try {
                    getContentResolver().takePersistableUriPermission(tree, flags);
                    connectFolder(tree, true);
                } catch (SecurityException ex) {
                    afterFolder = 0;
                    notice("Choose the library folder with read and write access");
                }
            } else afterFolder = 0;
            return;
        }
        if (code == OPEN_WAV) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null)
                inspectImport(data.getData());
            return;
        }
        if (code != 22)
            return;
        new File(getFilesDir(), "export-mask.bin").delete();
        File source = exportFile;
        int rate = exportRate;
        SpectralRegion shape = exportRegion;
        exportRegion = null;
        exportFile = null;
        if (resultCode != RESULT_OK || data == null || data.getData() == null || source == null)
            return;
        Uri uri = data.getData();
        int first = exportStart, last = exportEnd, size = exportFFT;
        Peel mix = exportLens.filters() ? selectedMix(first,last,shape,exportLens) : null;
        worker.execute(() -> {
            try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null)
                    throw new IOException("No output stream");
                Wave.exportAtRate(source, first, last, shape, size, out,
                    p -> {}, mix == null ? null : new Peel.Live(mix), rate);
            } catch (Exception e) {
                ui.post(() -> notice("Export failed: " + e.getMessage()));
                return;
            }
            ui.post(() -> notice("WAV exported"));
        });
    }
}
