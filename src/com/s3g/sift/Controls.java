package com.s3g.sift;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.ArrayList;
import java.util.EnumMap;

final class Controls extends LinearLayout {
    enum Page { TAKES, SELECT, EDIT, SIFT, ARRANGE, EXPORT, SETUP }
    static final int TAKES_PER_PAGE = 4, HITS_PER_PAGE = 2;
    static final String[] LAYERS = {"Source", "A", "B", "Rest", "Events", "Bed"};
    private static final int FACE = 0xff292c22, ACTIVE = 0xff3d432d, LINE = 0xff505341, LABEL = 0xffe3e4cf,
                             DIM = 0xffb0b39e, LIGHT = 0xffdae6a0, FOCUS = 0xff8ee6ce;
    private static final int[] FFT = {2048, 4096, 8192};
    private final SiftActivity app;
    private final LinearLayout tabs, transport;
    private final FrameLayout pages;
    private final LinearLayout[] sheets = new LinearLayout[Page.values().length];
    private final Key[] tabKeys = new Key[sheets.length], tools = new Key[SiftActivity.Tool.values().length],
                        sizes = new Key[FFT.length];
    private final Key[][] layerKeys = new Key[3][LAYERS.length];
    private final Key[] takeKeys = new Key[TAKES_PER_PAGE], hitKeys = new Key[HITS_PER_PAGE];
    private final Key[] overlaps = new Key[SpectrumViewRange.Overlap.values().length];
    private final EnumMap<TaskGroup,LinearLayout> groupPanels = new EnumMap<>(TaskGroup.class);
    private final EnumMap<TaskGroup,Key> groupKeys = new EnumMap<>(TaskGroup.class);
    private final LinearLayout[] groupColumns = new LinearLayout[Page.values().length];
    private final ArrayList<LinearLayout> commonRows = new ArrayList<>();
    private final Key[] effects = new Key[Transforms.Effect.values().length];
    private final Key reviewExport, exportMix, goToMatches;
    private final EnumMap<TaskGroup,TextView> purposes = new EnumMap<>(TaskGroup.class);
    private final LinearLayout timeRail, exportLayers, rateRow;
    private final TextView elapsed, duration;
    private final RecorderDisplay lcd;
    private final SeekBar scrub, similarity;
    private final LinearLayout matchRow, lensSheet, peelSheet;
    private final LinearLayout brushSheet;
    private final Key rateChoice;
    private final Key selectionGrid;
    private final LinearLayout refineModes;
    private final Key[] modeKeys = new Key[SpectralPaint.Blend.values().length];
    private final Key sceneUndo, sceneRedo;
    private final Key openBrush, sendClips, liftClip, duplicateSelection, copyClip, dropClip, previousClip,
        nextClip, clipTime, clipPitch, clipGain, soloClip, loopScene, groupEdit, clipFeather, mixExport;
    private final Key brushGain, timeSoft, freqSoft, detailFft, brushUndo, brushApply, brushLoop;
    private final Key[] listens = new Key[GainBrush.Listen.values().length];
    private final LinearLayout edgeSheet;
    private final Key edgeEdit, edgeTrim, fades, edgeApply;
    private final Key edgeStart, edgeEnd, stereoField;
    private final LinearLayout pasteSheet;
    private final Key pasteOriginal, pasteMode, pasteTime, pasteShift, pasteApply;
    private final TextView pasteReadout;
    private final LinearLayout toneSheet;
    private final Key toneEdit, toneApply, toneReset, toneBypass;
    private final Key[] toneKeys = new Key[SpectralTone.Control.values().length];
    private final SliderRow toneLevel;
    private final Key selectLens, siftLens, openPeel, focusLens, applyPeel, peelLens, family, tolerance;
    private final Key[] lensModes = new Key[StereoLens.Mode.values().length];
    private final SliderRow lensLow, lensHigh, matchGain, restGain, peelCutoff;
    private final TextView matchValue;
    private final Key arm, record, play, pause, stop, zoomIn, zoomOut, fit, full, previous, next, whole,
        similar, cut, copy, paste, erase, undo, redo, saveWork, editProcess;
    private final Key find, review, learnA, learnB, export, groupExport, exportReview, exportWhole, input,
        listen, takePrev, takeNext, hitPrev, hitNext;
    private final Key newCanvas, params, radius, threshold, minHz, maxHz, blend, gate;
    private final LinearLayout configSheet, reviewSheet;
    private final LinearLayout partialSheet;
    private final Key replaceTrack, addTrack, recallTrack, clearTrack, toneCanvas, residueCanvas, foreground,
        bed, libraryKey;
    private final LinearLayout about;
    private final Key variations, evolveA, evolveB, groupA, groupB, scene;
    private final Key aboutKey, back, openWav, libraryFolder, usbShare, wifiShare, saveAs;
    private final Key process, previewOriginal, previewEvents, previewBed, eventReview,
        eventExport, bedExport;
    private final SeekBar durationSlider, sensitivitySlider;
    private final TextView durationValue, sensitivityValue;
    private final TextView takeCounter, hitCounter;
    private boolean dragging, resume;
    private boolean largeDisplay;

    Controls(Context context, SiftActivity app) {
        super(context);
        this.app = app;
        setOrientation(VERTICAL);
        setBackgroundColor(0xff191c16);
        tabs = new LinearLayout(context);
        addView(tabs);
        for (Page p : Page.values()) {
            Key tab = key(tabs, p.name(), () -> app.navigate(p), Key.TAB);
            tabKeys[p.ordinal()] = tab;
            if (p != Page.TAKES) tab.setOnLongClickListener(v -> {
                app.showTaskMenu(p);
                return true;
            });
        }
        lcd = new RecorderDisplay(context, app);
        addView(lcd, new LayoutParams(-1, 0, 1));
        pages = new FrameLayout(context);
        addView(pages);
        for (Page p : Page.values())
            sheets[p.ordinal()] = sheet();
        for (Page p : Page.values()) if (p != Page.TAKES) buildGroups(p);
        LinearLayout page = sheets[Page.TAKES.ordinal()];
        for (int i = 0; i < TAKES_PER_PAGE; i += 2) {
            LinearLayout row = row(page);
            for (int j = i; j < i + 2; j++) {
                final int slot = j;
                takeKeys[j] = key(row, "", () -> {
                    int at = app.takePage * TAKES_PER_PAGE + slot;
                    if (at < app.savedTakes.length)
                        app.openSavedTake(app.savedTakes[at]);
                });
            }
        }
        LinearLayout r = row(page);
        libraryKey = key(r, "Browse", app::browseTakes);
        openWav = key(r, "Open WAV", app::openWav);
        takePrev = key(r, "‹ Prev", () -> {
            app.takePage = Math.max(0, app.takePage - 1);
            app.refresh();
        });
        takeCounter = counter(r);
        takeNext = key(r, "Next ›", () -> {
            app.takePage++;
            app.refresh();
        });

        page = groupPanels.get(TaskGroup.MARK);
        for (SiftActivity.Tool t : SiftActivity.Tool.values()) {
            if (t.ordinal() % 3 == 0) r = row(page);
            tools[t.ordinal()] = key(r, t.name(), () -> app.chooseTool(t), Key.CHOICE);
        }
        refineModes = row(groupPanels.get(TaskGroup.REFINE));
        for (SpectralPaint.Blend mode : SpectralPaint.Blend.values()) {
            String label = mode == SpectralPaint.Blend.NEW ? "Replace" : mode == SpectralPaint.Blend.ADD ? "Add" : "Subtract";
            modeKeys[mode.ordinal()] = key(refineModes, label, () -> app.setBlend(mode), Key.CHOICE);
        }
        r = row(groupPanels.get(TaskGroup.REFINE));
        params = key(r, "Params", () -> app.configureTool(true));
        whole = key(r, "Clear selection", app::whole);
        page = groupPanels.get(TaskGroup.VIEW);
        r = row(page);
        zoomOut = key(r, "Zoom −", () -> app.field.zoom(.5));
        zoomIn = key(r, "Zoom +", () -> app.field.zoom(2));
        fit = key(r, "Fit selection", () -> app.field.fitSelection());
        r = row(page);
        full = key(r, "Full view", () -> app.field.fullView());
        selectLens = key(r, "Stereo lens", () -> app.openWorkPanel(SiftActivity.WorkPanel.LENS));
        r = row(page);
        scene = key(r, "Fragments", app::toggleScenes, Key.CHOICE);
        previous = key(r, "‹ Frag", () -> app.fragment(-1));
        next = key(r, "Frag ›", () -> app.fragment(1));
        similar = key(r, "Similar", app::similar);

        page = groupPanels.get(TaskGroup.CUT);
        r = row(page);
        cut = key(r, "Cut", () -> app.edit(TakeEditor.Op.CUT));
        copy = key(r, "Copy", () -> app.edit(TakeEditor.Op.COPY));
        paste = key(r, "Paste", app::openPaste);
        r = row(page);
        erase = key(r, "Erase", () -> app.edit(TakeEditor.Op.REMOVE));
        newCanvas = key(r, "New canvas", app::newCanvas);
        r = row(groupPanels.get(TaskGroup.SHAPE));
        openBrush = key(r, "Gain brush", app.compose::openBrush);
        toneEdit = key(r, "Tone", () -> app.openWorkPanel(SiftActivity.WorkPanel.TONE));
        edgeEdit = key(r, "Trim/Fade", () -> app.openWorkPanel(SiftActivity.WorkPanel.EDGES));
        page = groupPanels.get(TaskGroup.PROCESS);
        for (Transforms.Effect effect : Transforms.Effect.values()) {
            if (effect.ordinal() % 3 == 0) r = row(page);
            effects[effect.ordinal()] = key(r, effect.label, () -> EditDialogs.process(app, effect));
        }
        stereoField = key(r, "Stereo", () -> new StereoDialog(app).show());
        layerRow(commonRow(Page.EDIT), 0);
        r = commonRow(Page.EDIT);
        undo = key(r, "Undo", () -> app.historyAction(SiftActivity.HistoryAction.UNDO));
        redo = key(r, "Redo", () -> app.historyAction(SiftActivity.HistoryAction.REDO));
        saveWork = key(r, "Save work", () -> EditDialogs.save(app));
        editProcess = key(r, "Cancel render", app::cancelRender);

        page = groupPanels.get(TaskGroup.CLIPS);
        r = row(page);
        liftClip = key(r, "Lift", () -> app.compose.add(false, true));
        duplicateSelection = key(r, "Duplicate", () -> app.compose.add(false, false));
        r = row(page);
        copyClip = key(r, "Copy clip", app.compose::duplicate);
        dropClip = key(r, "Delete clip", app.compose::delete);
        r = commonRow(Page.ARRANGE);
        sceneUndo = key(r, "Undo", () -> app.compose.history(true));
        sceneRedo = key(r, "Redo", () -> app.compose.history(false));
        page = groupPanels.get(TaskGroup.PLACEMENT);
        r = row(page);
        previousClip = key(r, "‹ Clip", () -> app.compose.select(app.compose.scene.selected - 1));
        nextClip = key(r, "Clip ›", () -> app.compose.select(app.compose.scene.selected + 1));
        r = row(page);
        clipTime = key(r, "Start", app.compose::position);
        clipPitch = key(r, "Pitch", app.compose::pitch);
        r = row(page);
        clipGain = key(r, "Gain", app.compose::gain);
        clipFeather = key(r, "Feather", app.compose::clipFeather);
        page = groupPanels.get(TaskGroup.GROUPS);
        r = row(page);
        soloClip = key(r, "Solo", app.compose::solo);
        loopScene = key(r, "Loop", app.compose::toggleLoop);
        r = row(page);
        groupEdit = key(r, "Group", app.compose::group);
        mixExport = key(r, "Export mix", app::exportArrangement);

        brushSheet = sheet();
        r = row(brushSheet);
        for (GainBrush.Listen m : GainBrush.Listen.values())
            listens[m.ordinal()] = key(r, m.name(), () -> app.compose.changeBrushMode(m), Key.CHOICE);
        brushLoop = key(r, "Loop", app.compose::toggleLoop);
        r = row(brushSheet);
        brushGain = key(r, "Stroke dB",
            () -> app.compose.number("Gain per stroke (dB)", -48, 0, app.compose.brush.db, n -> {
                app.compose.brush.db = n;
                app.refresh();
            }));
        timeSoft = key(r, "Time feather", () -> app.compose.feather(true));
        freqSoft = key(r, "Hz feather", () -> app.compose.feather(false));
        detailFft = key(r, "Detail FFT", app.compose::brushFft);
        r = row(brushSheet);
        key(r, "Zoom −", () -> app.field.zoom(.5));
        key(r, "Zoom +", () -> app.field.zoom(2));
        brushUndo = key(r, "Undo stroke", app.compose::undoStroke);
        brushApply = key(r, "Apply brush", app::applyBrush);
        page = groupPanels.get(TaskGroup.REPEATS);
        r = row(page);
        find = key(r, "Find all", app::findAll);
        variations = key(r, "Variations", () -> app.findAll(true));
        r = row(page);
        review = key(r, "Review", () -> app.showReview(true));
        siftLens = key(r, "Stereo lens", () -> app.openWorkPanel(SiftActivity.WorkPanel.LENS));
        matchRow = row(page);
        matchValue = counter(matchRow);
        page = groupPanels.get(TaskGroup.LEARN);
        r = row(page);
        learnA = learn(r, "Learn A", 0);
        learnB = learn(r, "Learn B", 2);
        r = row(page);
        evolveA = key(r, "Evolve A", () -> app.learnExamples(0, false));
        evolveB = key(r, "Evolve B", () -> app.learnExamples(1, false));
        process = key(r, "Process layer", app::process);
        layerRow(row(page), 1);
        similarity = new SeekBar(context);
        similarity.setMax(100 - Occurrences.MIN_SIMILARITY);
        similarity.setContentDescription("Similarity cutoff");
        similarity.setProgressTintList(ColorStateList.valueOf(LIGHT));
        similarity.setThumbTintList(ColorStateList.valueOf(FOCUS));
        similarity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {}
            public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                if (user) app.setSimilarity(progress + Occurrences.MIN_SIMILARITY);
            }
        });
        addCell(matchRow, similarity, 7);
        openPeel = key(matchRow,"Spectral peel",() -> app.openWorkPanel(SiftActivity.WorkPanel.PEEL));
        matchRow.setVisibility(GONE);

        edgeSheet = sheet();
        r = row(edgeSheet);
        key(r, "Whole take", () -> app.edgeRange(0,app.frames));
        edgeTrim = key(r, "Trim on", () -> { app.edges.trim = !app.edges.trim; app.refresh(); }, Key.CHOICE);
        r = row(edgeSheet);
        fades = key(r, "Fades…", () -> EditDialogs.fades(app));
        edgeApply = key(r, "Apply edges", app::applyEdges);
        r = row(edgeSheet);
        edgeStart = key(r, "Start", () -> app.edgeParameter(true));
        edgeEnd = key(r, "End", () -> app.edgeParameter(false));
        pasteSheet = sheet();
        r = row(pasteSheet);
        pasteOriginal = key(r, "Original", () -> app.pasteAt(app.placement.origin, app.placement.anchorHz));
        key(r, "Playhead", () -> app.pasteAt(app.playFrame(), app.placement.anchorHz + app.placement.shiftHz));
        pasteMode = key(r, "Mix", () -> { app.placement.mix = !app.placement.mix; app.refresh(); }, Key.CHOICE);
        r = row(pasteSheet);
        pasteTime = key(r, "Start", () -> app.pasteParameter(true));
        pasteShift = key(r, "Shift", () -> app.pasteParameter(false));
        pasteApply = key(r, "Apply paste", app::applyPaste);
        pasteReadout = counter(row(pasteSheet));
        toneSheet = sheet();
        r = row(toneSheet);
        for (SpectralTone.Control control : SpectralTone.Control.values()) {
            toneKeys[control.ordinal()] = key(r, control.label, () -> {
                app.toneControl = control;
                app.refresh();
            }, Key.CHOICE);
        }
        toneLevel = new SliderRow(row(toneSheet), "Tone amount", 200,
            value -> app.toneValue(value - app.toneControl.limit));
        r = row(toneSheet);
        toneBypass = key(r, "Bypass", () -> { app.tone.bypass = !app.tone.bypass; app.refresh(); }, Key.CHOICE);
        toneReset = key(r, "Reset", () -> {
            app.tone.settings = SpectralTone.Settings.FLAT;
            app.tone.bypass = false;
            app.refresh();
        });
        toneApply = key(r, "Apply tone", app::applyTone);

        lensSheet = sheet();
        r = row(lensSheet);
        for (StereoLens.Mode mode : StereoLens.Mode.values()) {
            String label = mode == StereoLens.Mode.LEVEL ? "Level" : mode == StereoLens.Mode.BALANCE ? "Balance" : "Coherence";
            lensModes[mode.ordinal()] = key(r,label,() -> app.changeLens(mode,0,100),Key.CHOICE);
        }
        focusLens = key(r,"Focus selection",app::focusLens);
        lensLow = new SliderRow(row(lensSheet),"Stereo minimum",100,
            v -> app.changeLens(app.lens.mode, Math.min(v,app.lens.high),app.lens.high));
        lensHigh = new SliderRow(row(lensSheet),"Stereo maximum",100,
            v -> app.changeLens(app.lens.mode,app.lens.low,Math.max(v,app.lens.low)));

        peelSheet = sheet();
        r = row(peelSheet);
        peelLens = key(r,"Stereo lens",() -> app.openWorkPanel(SiftActivity.WorkPanel.LENS));
        applyPeel = key(r,"Apply mix",app::applyPeel);
        r = row(peelSheet);
        matchGain = new SliderRow(r,"Matches",60,v -> app.peelLevel(true,v-60));
        restGain = new SliderRow(r,"Remainder",60,v -> app.peelLevel(false,v-60));
        peelCutoff = new SliderRow(row(peelSheet),"Peel similarity",100-Occurrences.MIN_SIMILARITY,
            v -> app.setSimilarity(v+Occurrences.MIN_SIMILARITY));

        page = groupPanels.get(TaskGroup.SINGLE);
        r = row(page);
        exportWhole = key(r, "Whole take", app::whole);
        r = row(page);
        export = key(r, "Export WAV", app::exportSingle);
        saveAs = key(r, "Save as…", app::export);
        r = row(groupPanels.get(TaskGroup.BATCH));
        exportReview = key(r, "Review group", () -> app.showReview(true));
        groupExport = key(r, "Export group", app::exportGroup);
        goToMatches = key(row(groupPanels.get(TaskGroup.BATCH)), "Go to matches", () -> app.chooseGroup(TaskGroup.REPEATS));
        exportMix = key(row(groupPanels.get(TaskGroup.MIX)), "Export mix", app::exportArrangement);
        exportLayers = commonRow(Page.EXPORT);
        layerRow(exportLayers, 2);
        rateRow = commonRow(Page.EXPORT);
        rateChoice = key(rateRow, "WAV rate", app::toggleWavRate);

        r = row(groupPanels.get(TaskGroup.AUDIO));
        input = setupKey(r, "Input mic", app::toggleInput, Key.CHOICE);
        listen = setupKey(r, "Listen auto", app::toggleListen, Key.CHOICE);
        page = groupPanels.get(TaskGroup.SPECTRUM);
        r = row(page);
        for (int i = 0; i < FFT.length; i++) {
            final int size = FFT[i];
            sizes[i] = setupKey(r, "FFT " + size, () -> app.setFft(size), Key.CHOICE);
        }
        r = row(page);
        for (SpectrumViewRange.Overlap overlap : SpectrumViewRange.Overlap.values())
            overlaps[overlap.ordinal()] =
                setupKey(r, "Overlap " + overlap.label, () -> app.setDisplayOverlap(overlap), Key.CHOICE);
        page = groupPanels.get(TaskGroup.FILES);
        r = row(page);
        libraryFolder = setupKey(r, "Library folder", app::chooseFolder, Key.ACTION);
        aboutKey = setupKey(r, "About", () -> app.showAbout(true), Key.ACTION);
        r = row(page);
        usbShare = setupKey(r, "Share USB", app::toggleUsbShare, Key.CHOICE);
        wifiShare = setupKey(r, "Share WiFi", app::wifiTransfer, Key.CHOICE);
        configSheet = sheet();
        r = row(configSheet);
        selectionGrid = key(r, "Grid", app::selectGrid);
        blend = key(r, "Blend", app::cycleBlend, Key.CHOICE);
        r = row(configSheet);
        threshold = key(r, "Threshold",
            ()
                -> app.parameter(app.tool == SiftActivity.Tool.WAND && app.wandAuto
                        ? SiftActivity.Param.SPREAD
                        : SiftActivity.Param.FLOOR),
            Key.CHOICE);
        minHz = key(r, "Low", () -> app.parameter(SiftActivity.Param.LOW), Key.CHOICE);
        maxHz = key(r, "High", () -> app.parameter(SiftActivity.Param.HIGH), Key.CHOICE);
        r = row(configSheet);
        radius = key(r, "Radius",
            ()
                -> app.parameter(app.tool == SiftActivity.Tool.WAND ? SiftActivity.Param.REACH
                                                                    : SiftActivity.Param.RADIUS),
            Key.CHOICE);
        gate = key(r, "Level gate", app::toggleToolLevel, Key.CHOICE);

        partialSheet = sheet();
        r = row(partialSheet);
        replaceTrack = key(r, "Replace", () -> {
            app.harmonicFamily = false;
            app.addPartials = false;
            app.refresh();
        }, Key.CHOICE);
        addTrack = key(r, "Add / remove", () -> {
            app.harmonicFamily = false;
            app.addPartials = true;
            app.refresh();
        }, Key.CHOICE);
        family = key(r,"Family",app::familyMode,Key.CHOICE);
        tolerance = key(r,"Tolerance",app::familyTolerance);
        bed = key(r, "Bed", app::bedParameter, Key.CHOICE);
        r = row(partialSheet);
        foreground = key(r, "Foreground", () -> app.partialCanvas(Partials.Mix.FOREGROUND));
        toneCanvas = key(r, "Keep tones", () -> app.partialCanvas(Partials.Mix.TONES));
        residueCanvas = key(r, "Keep residue", () -> app.partialCanvas(Partials.Mix.RESIDUE));
        r = row(partialSheet);
        clearTrack = key(r, "Deselect", () -> {
            if (app.processJob)
                app.cancelRender();
            else
                app.whole();
        });
        recallTrack = key(r, "Recall tracks", app::recallPartials);

        LinearLayout separationSheet = groupPanels.get(TaskGroup.EVENTS);
        r = row(separationSheet);
        durationValue = counter(r);
        durationSlider = separationSlider(r, "Ambience duration", 29, true);
        r = row(separationSheet);
        sensitivityValue = counter(r);
        sensitivitySlider = separationSlider(r, "Sensitivity", 100, false);
        r = row(separationSheet);
        previewOriginal = key(r, "Original", () -> app.previewSeparation(0), Key.CHOICE);
        previewEvents = key(r, "Events", () -> app.previewSeparation(EventBed.EVENTS), Key.CHOICE);
        previewBed = key(r, "Bed", () -> app.previewSeparation(EventBed.BED), Key.CHOICE);
        r = row(separationSheet);
        eventReview = key(r, "Review events", app::reviewEvents);
        eventExport = key(r, "Export events", () -> {
            app.setGroup(app.eventBed.items);
            app.exportGroup();
        });
        bedExport = key(r, "Export bed", () -> app.exportItems(true));

        reviewSheet = sheet();
        r = row(reviewSheet);
        sendClips = key(r, "Send to Arrange", () -> app.compose.add(true, true));
        groupA = key(r, "Learn group A", () -> app.learnExamples(0, true));
        groupB = key(r, "Learn group B", () -> app.learnExamples(1, true));
        r = row(reviewSheet);
        reviewExport = key(r, "Export checked", () -> app.chooseGroup(TaskGroup.BATCH));
        r = row(reviewSheet);
        for (int i = 0; i < HITS_PER_PAGE; i++) {
            final int slot = i;
            hitKeys[i] = key(r, "", () -> {
                int at = app.reviewPage * HITS_PER_PAGE + slot;
                if (at < app.group.size()) {
                    Occurrences.Item h = app.group.get(at);
                    h.included = !h.included;
                    if (app.exactSearch != null) app.exactSearch.reviewVersion++;
                    app.refresh();
                }
            }, Key.CHOICE);
        }
        r = row(reviewSheet);
        hitPrev = key(r, "‹ Prev", () -> {
            app.reviewPage = Math.max(0, app.reviewPage - 1);
            app.refresh();
        });
        hitCounter = counter(r);
        hitNext = key(r, "Next ›", () -> {
            app.reviewPage++;
            app.refresh();
        });

        about = new LinearLayout(context);
        about.setOrientation(VERTICAL);
        addView(about, new LayoutParams(-1, 0, 1));
        LinearLayout credits = new LinearLayout(context);
        credits.setOrientation(VERTICAL);
        credits.setPadding(dp(12), dp(5), dp(12), dp(6));
        credits.setBackgroundColor(0xffbdcba2);
        about.addView(credits, new LayoutParams(-1, 0, 1));
        LinearLayout header = new LinearLayout(context);
        credits.addView(header, new LayoutParams(-1, 0, 1));
        TextView title = aboutText("s3g SIFT", true, 23);
        header.addView(title, new LayoutParams(0, -1, 1));
        TextView version = aboutText(app.versionLabel(), false, 14);
        version.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        header.addView(version, new LayoutParams(0, -1, 1));
        View rule = new View(context);
        rule.setBackgroundColor(0xff859470);
        credits.addView(rule, new LayoutParams(-1, dp(1)));
        aboutRow(credits, "AUDIO",
            "Android AudioRecord / AudioTrack · 48 kHz · 24-bit WAV\nBuilt-in mic / linked stereo WAV");
        aboutRow(credits, "ANALYSIS",
            "Java short-time Fourier transform · wgpu / Vulkan spectrogram.");
        aboutRow(credits, "MATCHING", "Spectral peaks, subsequence DTW, repeat templates and seeded NMF.");
        aboutRow(credits, "PROCESS",
            "Partial tracking, sine synthesis, spectral accumulation, convolution, phase-vocoder pitch and time.");
        aboutRow(credits, "TYPE", "IBM Plex Mono by IBM Corp.\nSIL Open Font License 1.1");
        scrub = new SeekBar(context);
        scrub.setContentDescription("Playback position");
        scrub.setProgressTintList(ColorStateList.valueOf(LIGHT));
        scrub.setThumbTintList(ColorStateList.valueOf(LIGHT));
        scrub.setProgressBackgroundTintList(ColorStateList.valueOf(LINE));
        scrub.setKeyProgressIncrement(Wave.RATE / 4);
        timeRail = new LinearLayout(context);
        timeRail.setGravity(Gravity.CENTER_VERTICAL);
        addView(timeRail);
        back = key(timeRail, "Back", app::returnToParent, Key.BACK);
        back.setText("‹ Back");
        LayoutParams backSlot = new LayoutParams(dp(78), -1);
        backSlot.rightMargin = dp(8);
        backSlot.bottomMargin = dp(3);
        back.setLayoutParams(backSlot);
        elapsed = clockLabel();
        duration = clockLabel();
        timeRail.addView(elapsed);
        timeRail.addView(scrub, new LayoutParams(0, -1, 1));
        timeRail.addView(duration);
        bindScrub();
        transport = new LinearLayout(context);
        addView(transport);
        play = key(transport, "Play", app::transportPlay, Key.PLAY);
        pause = key(transport, "Pause", app::stopAudio, Key.PAUSE);
        stop = key(transport, "Stop", app::transportStop, Key.STOP);
        arm = key(transport, "Arm", app::arm, Key.ARM);
        record = key(transport, "Record", app::record, Key.RECORD);
        for (LinearLayout group : groupPanels.values())
            group.setWeightSum(Math.max(3, group.getChildCount() - 1));
        refresh();
    }
    private void bindScrub() {
        scrub.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
                resume = app.playing();
                app.stopAudio();
            }
            public void onProgressChanged(SeekBar bar, int pos, boolean user) {
                if (!user)
                    return;
                if (dragging) {
                    lcd.update(pos);
                    elapsed.setText(SiftActivity.time(pos));
                }
                else {
                    boolean playing = app.playing();
                    app.stopAudio();
                    app.seekTransport(pos);
                    if (playing && pos < app.frames)
                        app.transportPlay();
                }
            }
            public void onStopTrackingTouch(SeekBar bar) {
                int at = bar.getProgress();
                dragging = false;
                app.seekTransport(at);
                if (resume && at < app.frames)
                    app.transportPlay();
            }
        });
    }
    private TextView clockLabel() {
        TextView label = new TextView(getContext());
        label.setTextSize(12);
        label.setTypeface(app.mono);
        label.setTextColor(DIM);
        label.setSingleLine();
        return label;
    }
    private void buildGroups(Page page) {
        LinearLayout sheet = sheets[page.ordinal()];
        sheet.setOrientation(HORIZONTAL);
        LinearLayout rail = new LinearLayout(getContext());
        rail.setOrientation(VERTICAL);
        rail.setWeightSum(4);
        sheet.addView(rail, new LayoutParams(0, -1, 1));
        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(VERTICAL);
        LayoutParams right = new LayoutParams(0, -1, 2.9f);
        right.leftMargin = dp(10);
        sheet.addView(column, right);
        groupColumns[page.ordinal()] = column;
        FrameLayout stack = new FrameLayout(getContext());
        column.addView(stack, new LayoutParams(-1, 0, 1));
        for (TaskGroup group : TaskGroup.values()) {
            if (group.page != page) continue;
            groupKeys.put(group, key(row(rail), group.label, () -> app.chooseGroup(group), Key.GROUP));
            LinearLayout panel = new LinearLayout(getContext());
            panel.setOrientation(VERTICAL);
            stack.addView(panel, new FrameLayout.LayoutParams(-1, -1));
            groupPanels.put(group, panel);
            TextView purpose = clockLabel();
            purpose.setTypeface(app.medium);
            purpose.setSingleLine(false);
            purpose.setMaxLines(2);
            purpose.setText(group.purpose);
            panel.addView(purpose);
            purposes.put(group, purpose);
        }
    }
    private LinearLayout commonRow(Page page) {
        LinearLayout r = row(groupColumns[page.ordinal()]);
        LayoutParams lp = (LayoutParams) r.getLayoutParams();
        lp.weight = 0;
        lp.height = dp(38);
        commonRows.add(r);
        return r;
    }
    private LinearLayout sheet() {
        LinearLayout page = new LinearLayout(getContext());
        page.setOrientation(VERTICAL);
        pages.addView(page, new FrameLayout.LayoutParams(-1, -1));
        return page;
    }
    private LinearLayout row(LinearLayout parent) {
        LinearLayout r = new LinearLayout(getContext());
        LayoutParams lp = new LayoutParams(-1, 0, 1);
        if (parent.getChildCount() > 0)
            lp.topMargin = dp(7);
        parent.addView(r, lp);
        return r;
    }
    private final class SliderRow {
        final TextView label;
        final SeekBar slider;
        SliderRow(LinearLayout row, String name, int max, java.util.function.IntConsumer change) {
            label = counter(row);
            slider = new SeekBar(getContext());
            slider.setContentDescription(name);
            slider.setMax(max);
            slider.setKeyProgressIncrement(1);
            slider.setProgressTintList(ColorStateList.valueOf(LIGHT));
            slider.setThumbTintList(ColorStateList.valueOf(FOCUS));
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onStartTrackingTouch(SeekBar bar) {}
                public void onStopTrackingTouch(SeekBar bar) {}
                public void onProgressChanged(SeekBar bar,int value,boolean user) {
                    if (user) change.accept(value);
                }
            });
            addCell(row,slider,5);
        }
        void show(String text,int value,boolean enabled) {
            label.setText(text);
            slider.setProgress(value);
            slider.setEnabled(enabled);
        }
    }
    private String cueLabel(int value) {
        if (app.lens.mode != StereoLens.Mode.BALANCE) return value + "%";
        int pan = (value-50)*2;
        return pan == 0 ? "Center" : Math.abs(pan) + (pan < 0 ? "% L" : "% R");
    }
    private static String gainLabel(int db) { return db == -60 ? "Mute" : db + " dB"; }
    private SeekBar separationSlider(LinearLayout row, String name, int max, boolean duration) {
        SeekBar slider = new SeekBar(getContext());
        slider.setContentDescription(name);
        slider.setMax(max);
        slider.setKeyProgressIncrement(1);
        slider.setThumbTintList(ColorStateList.valueOf(LIGHT));
        slider.setProgressTintList(ColorStateList.valueOf(LIGHT));
        slider.setProgressBackgroundTintList(ColorStateList.valueOf(LINE));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                if (!user)
                    return;
                if (duration)
                    app.ambienceSeconds = value + 1;
                else
                    app.eventSensitivity = value;
                app.refresh();
            }
        });
        addCell(row, slider, 7);
        return slider;
    }
    private void layerRow(LinearLayout r, int index) {
        for (int i = 0; i < LAYERS.length; i++) {
            final int which = i;
            layerKeys[index][i] = key(r, LAYERS[i], () -> app.layer(which), Key.CHOICE);
        }
    }
    private Key learn(LinearLayout row, String name, int at) {
        Key b = key(row, name, () -> app.assign(at));
        b.setOnTouchListener((v, e) -> {
            if (app.mic == null || !app.mic.recording())
                return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                    app.mark(at, true);
                    v.setPressed(true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    app.mark(at, false);
                    v.setPressed(false);
                    return true;
                default:
                    return true;
            }
        });
        return b;
    }
    private void addCell(LinearLayout row, View child, int gap) {
        LayoutParams lp = new LayoutParams(0, -1, 1);
        if (row.getChildCount() > 0)
            lp.leftMargin = dp(gap);
        row.addView(child, lp);
    }
    private TextView aboutText(String text, boolean heading, int maxSp) {
        TextView v = new TextView(getContext());
        v.setText(text);
        v.setTypeface(heading ? app.medium : app.mono);
        v.setTextColor(heading ? 0xff26301d : 0xff34432a);
        v.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        v.setIncludeFontPadding(false);
        v.setAutoSizeTextTypeUniformWithConfiguration(9, maxSp, 1, TypedValue.COMPLEX_UNIT_SP);
        return v;
    }
    private void aboutRow(LinearLayout credits, String name, String text) {
        LinearLayout row = new LinearLayout(getContext());
        credits.addView(row, new LayoutParams(-1, 0, 1));
        row.addView(aboutText(name, true, 12), new LayoutParams(0, -1, 1));
        row.addView(aboutText(text, false, 14), new LayoutParams(0, -1, 4));
    }
    private TextView counter(LinearLayout row) {
        TextView v = new TextView(getContext());
        v.setTypeface(app.mono);
        v.setGravity(Gravity.CENTER);
        v.setTextColor(DIM);
        v.setTextSize(12);
        v.setSingleLine();
        addCell(row, v, 5);
        return v;
    }
    private Key setupKey(LinearLayout row, String name, Runnable action, int kind) {
        Key key = key(row, name, action, kind);
        key.flatSetting = true;
        return key;
    }

    private Key key(LinearLayout row, String name, Runnable action) {
        return key(row, name, action, Key.ACTION);
    }
    private Key key(LinearLayout row, String name, Runnable action, int kind) {
        Key b = new Key(getContext(), kind);
        b.setTypeface(app.medium);
        b.setText(name);
        b.setContentDescription(name);
        b.setOnClickListener(v -> action.run());
        addCell(row, b, kind == Key.TAB ? 1 : 5);
        return b;
    }
    private int dp(float n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }
    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int h = MeasureSpec.getSize(hSpec), w = MeasureSpec.getSize(wSpec);
        float scale = Math.min(1, h / (float) dp(405));
        int margin = Math.min(dp(18), Math.round(w * .034f));
        setPadding(margin, Math.round(dp(7) * scale), margin, Math.round(dp(7) * scale));
        tabs.getLayoutParams().height = Math.round(dp(43) * scale);
        ((LayoutParams) about.getLayoutParams()).topMargin = Math.round(dp(12) * scale);
        LayoutParams card = (LayoutParams) lcd.getLayoutParams();
        card.topMargin = Math.round(dp(8) * scale);
        card.bottomMargin = Math.round(dp(8) * scale);
        card.height = largeDisplay ? 0 : Math.round(dp(35) * scale);
        card.weight = largeDisplay ? 1 : 0;
        LayoutParams body = (LayoutParams) pages.getLayoutParams();
        body.height = largeDisplay ? 3 * Math.round(dp(42) * scale) + 2 * dp(7) : 0;
        body.weight = largeDisplay ? 0 : 1;
        for (LinearLayout row : commonRows)
            row.getLayoutParams().height = Math.round(dp(38) * scale);
        LayoutParams rail = (LayoutParams) timeRail.getLayoutParams();
        rail.topMargin = Math.round(dp(6) * scale);
        rail.height = Math.round(dp(back.getVisibility() == VISIBLE ? 51 : 28) * scale);
        transport.getLayoutParams().height = Math.round(dp(49) * scale);
        super.onMeasure(wSpec, hSpec);
    }
    private void updateLibrary(boolean enabled) {
        int total = app.savedTakes.length, pages = Math.max(1, (total + TAKES_PER_PAGE - 1) / TAKES_PER_PAGE);
        app.takePage = Math.min(app.takePage, pages - 1);
        for (int i = 0; i < TAKES_PER_PAGE; i++) {
            int at = app.takePage * TAKES_PER_PAGE + i;
            File take = at < total ? app.savedTakes[at] : null;
            Key b = takeKeys[i];
            b.setVisibility(take == null ? INVISIBLE : VISIBLE);
            if (take != null) {
                String kind = Takes.canvasKind(take);
                b.caption((kind.isEmpty() ? "" : kind + " ") + app.library.name(take));
                b.state(enabled, take.equals(app.take));
            }
        }
        libraryKey.state(enabled && !app.closingCapture(), false);
        openWav.state(enabled, false);
        takePrev.state(enabled && app.takePage > 0, false);
        takeNext.state(enabled && app.takePage + 1 < pages, false);
        takeCounter.setText((app.takePage + 1) + " / " + pages);
    }
    private void updateReview(boolean enabled) {
        int total = app.group.size(), pages = Math.max(1, (total + HITS_PER_PAGE - 1) / HITS_PER_PAGE);
        app.reviewPage = Math.min(app.reviewPage, pages - 1);
        for (int i = 0; i < HITS_PER_PAGE; i++) {
            int at = app.reviewPage * HITS_PER_PAGE + i;
            Key b = hitKeys[i];
            b.setVisibility(at < total ? VISIBLE : INVISIBLE);
            if (at < total) {
                Occurrences.Item h = app.group.get(at);
                b.caption((h.included ? "✓ " : "○ ") + (app.eventGroup() ? "Event " : h.seed ? "Example " : "Match ")
                    + SiftActivity.time(h.start));
                b.state(enabled, h.included);
            }
        }
        hitPrev.state(enabled && app.reviewPage > 0, false);
        hitNext.state(enabled && app.reviewPage + 1 < pages, false);
        hitCounter.setText((app.reviewPage + 1) + " / " + pages);
    }
    private void groupPurpose(TaskGroup group, String text) {
        TextView label = purposes.get(group);
        if (!text.contentEquals(label.getText())) label.setText(text);
    }
    void refresh() {
        if (record == null)
            return;
        boolean configOpen = app.page == Page.SELECT && app.toolSettings;
        boolean reviewOpen = app.reviewing && !app.group.isEmpty();
        boolean separationOpen = app.separating() && !reviewOpen;
        boolean lensOpen = app.workPanel == SiftActivity.WorkPanel.LENS;
        boolean peelOpen = app.workPanel == SiftActivity.WorkPanel.PEEL;
        boolean toneOpen = app.workPanel == SiftActivity.WorkPanel.TONE && app.tone != null;
        boolean placing = app.workPanel == SiftActivity.WorkPanel.PASTE && app.placement != null;
        boolean edging = app.workPanel == SiftActivity.WorkPanel.EDGES && app.edges != null;
        boolean painting = app.workPanel == SiftActivity.WorkPanel.BRUSH && app.compose.brush != null;
        brushSheet.setVisibility(painting ? VISIBLE : GONE);
        boolean specialized = painting || lensOpen || peelOpen || toneOpen || placing || edging;
        edgeSheet.setVisibility(edging ? VISIBLE : GONE);
        pasteSheet.setVisibility(placing ? VISIBLE : GONE);
        toneSheet.setVisibility(toneOpen ? VISIBLE : GONE);
        lensSheet.setVisibility(lensOpen ? VISIBLE : GONE);
        peelSheet.setVisibility(peelOpen ? VISIBLE : GONE);
        boolean adjust = !specialized && app.activeGroup() == TaskGroup.REPEATS && app.exactSearch != null && !reviewOpen;
        matchRow.setVisibility(adjust ? VISIBLE : GONE);
        if (adjust) {
            matchValue.setText("Similarity " + app.similarity + "%");
            similarity.setProgress(app.similarity - Occurrences.MIN_SIMILARITY);
            similarity.setEnabled(app.ready());
        }
        boolean aboutOpen = app.aboutOpen && app.page == Page.SETUP;
        boolean aboutChanged = (about.getVisibility() == VISIBLE) != aboutOpen;
        boolean restoreAboutFocus = aboutChanged && (aboutKey.hasFocus() || back.hasFocus());
        back.setVisibility(specialized || reviewOpen || configOpen || aboutOpen ? VISIBLE : GONE);
        if (largeDisplay != (app.page == Page.TAKES)) {
            largeDisplay = app.page == Page.TAKES;
            requestLayout();
        }
        lcd.setVisibility(aboutOpen && app.mic == null ? GONE : VISIBLE);
        pages.setVisibility(aboutOpen ? GONE : VISIBLE);
        about.setVisibility(aboutOpen ? VISIBLE : GONE);
        for (Page p : Page.values()) {
            boolean selected = app.page == p;
            tabKeys[p.ordinal()].state(true, selected);
            sheets[p.ordinal()].setVisibility(selected && !specialized && !reviewOpen && !configOpen ? VISIBLE : GONE);
        }
        boolean partialOpen = configOpen && app.tool == SiftActivity.Tool.PARTIAL;
        configSheet.setVisibility(configOpen && !partialOpen ? VISIBLE : GONE);
        partialSheet.setVisibility(partialOpen ? VISIBLE : GONE);
        if (app.activeGroup() != null) {
            for (TaskGroup group : TaskGroup.values()) {
                if (group.page != app.page) continue;
                boolean current = app.activeGroup() == group;
                groupKeys.get(group).state(true, current);
                groupPanels.get(group).setVisibility(current ? VISIBLE : GONE);
            }
        }
        reviewSheet.setVisibility(reviewOpen ? VISIBLE : GONE);
        if (restoreAboutFocus)
            (aboutOpen ? back : aboutKey).requestFocus();
        boolean free = app.task.isEmpty(), idle = app.mic == null && free, has = app.frames > 0,
                analyzed = app.result != null;
        boolean selected = app.end > app.start, ready = app.ready(), source = app.selectedLayer == 0;
        boolean rec = app.mic != null && app.mic.recording(), armed = app.mic != null && !rec;
        boolean canPlay = idle && has, canSelect = idle && analyzed;
        play.state(canPlay && !app.playing(), app.playing());
        pause.state(canPlay && app.playing(), false);
        stop.state(canPlay, false);
        arm.caption(armed ? "Disarm" : "Arm");
        record.caption(rec ? "Save" : "Record");
        arm.state(free && !rec && !app.closingCapture(), armed);
        record.state(free && !app.closingCapture(), rec);
        scrub.setEnabled(canPlay);
        if (!dragging) {
            scrub.setMax(Math.max(1, app.timeline()));
            scrub.setProgress(app.mic != null ? 0 : app.playFrame());
        }
        int at = dragging ? scrub.getProgress() : app.playFrame();
        elapsed.setText(SiftActivity.time(app.mic == null ? at : rec ? app.mic.frames : 0));
        duration.setText(app.mic == null ? SiftActivity.time(app.timeline()) : rec ? "REC" : "ARM");
        lcd.update(at);
        boolean wand = app.tool == SiftActivity.Tool.WAND, brush = app.tool == SiftActivity.Tool.BRUSH;
        if (painting) {
            GainBrush b = app.compose.brush;
            for (GainBrush.Listen mode : GainBrush.Listen.values())
                listens[mode.ordinal()].state(ready, mode == b.listen);
            brushGain.caption("Stroke " + b.db + " dB");
            timeSoft.caption("Edge " + b.featherMs + " ms");
            freqSoft.caption("Edge " + b.featherHz + " Hz");
            detailFft.caption("FFT " + b.fft);
            brushLoop.state(ready, app.compose.loop);
            brushUndo.state(ready && !b.strokes.isEmpty(), false);
            brushApply.state(brushUndo.isEnabled(), false);
            return;
        }
        if (edging) {
            TimeEdges e = app.edges;
            edgeTrim.caption(e.trim ? "Trim on" : "Trim off");
            edgeTrim.state(ready, e.trim);
            fades.caption("Fades… " + Math.round(e.inLength()/48f) + " / " + Math.round(e.outLength()/48f) + " ms");
            edgeApply.state(ready && e.changes(), false);
            edgeStart.caption(String.format(java.util.Locale.US, "Start %.3f s", e.from/(double)Wave.RATE));
            edgeEnd.caption(String.format(java.util.Locale.US, "End %.3f s", e.to/(double)Wave.RATE));
            return;
        }
        if (placing) {
            ClipboardPlacement p = app.placement;
            pasteOriginal.state(ready && p.origin >= 0, false);
            pasteMode.caption(p.mix ? "Mix" : "Insert");
            pasteMode.state(ready, p.mix);
            pasteTime.caption(String.format(java.util.Locale.US, "Start %.3f s", p.at / (double)Wave.RATE));
            pasteShift.caption("Shift " + (p.shiftHz > 0 ? "+" : "") + p.shiftHz + " Hz");
            pasteApply.state(ready && p.fits(app.frames), false);
            pasteReadout.setText(p.fits(app.frames)
                ? "Tap or drag on the plot · anchor " + (p.anchorHz + p.shiftHz) + " Hz"
                : "Placement exceeds 15 minutes");
            return;
        }
        if (toneOpen) {
            SpectralTone tone = app.tone;
            SpectralTone.Control control = app.toneControl;
            for (SpectralTone.Control c : SpectralTone.Control.values())
                toneKeys[c.ordinal()].state(ready, c == control);
            toneLevel.slider.setMax(2 * control.limit);
            int value = tone.settings.get(control);
            toneLevel.show(control.format(value), value + control.limit, ready);
            toneBypass.state(ready, tone.bypass);
            toneReset.state(ready && (!tone.settings.neutral || tone.bypass), false);
            toneApply.state(ready && !tone.bypass && !tone.settings.neutral, false);
            return;
        }
        if (lensOpen) {
            boolean active = ready && app.channels == 2 && app.lens.mode != StereoLens.Mode.LEVEL;
            for (StereoLens.Mode mode : StereoLens.Mode.values())
                lensModes[mode.ordinal()].state(ready,mode == app.lens.mode);
            lensLow.show("Min " + cueLabel(app.lens.low),app.lens.low,active);
            lensHigh.show("Max " + cueLabel(app.lens.high),app.lens.high,active);
            focusLens.state(active && selected,false);
            return;
        }
        if (peelOpen) {
            matchGain.show("Matches " + gainLabel(app.matchDb),app.matchDb+60,ready);
            restGain.show("Remainder " + gainLabel(app.remainderDb),app.remainderDb+60,ready);
            peelCutoff.show("Similarity " + app.similarity + "%",app.similarity-Occurrences.MIN_SIMILARITY,ready);
            applyPeel.state(ready && app.exactSearch != null,false);
            peelLens.state(ready && app.channels == 2,false);
            return;
        }
        if (separationOpen) {
            durationValue.setText("Ambience " + app.ambienceSeconds + " s");
            sensitivityValue.setText("Sensitivity " + app.eventSensitivity);
            durationSlider.setProgress(app.ambienceSeconds - 1);
            sensitivitySlider.setProgress(app.eventSensitivity);
            durationSlider.setEnabled(ready);
            sensitivitySlider.setEnabled(ready);
            boolean current = ready && app.eventSettingsReady();
            boolean events = current && !app.eventBed.items.isEmpty();
            previewOriginal.state(ready, source);
            previewEvents.state(ready, current && app.selectedLayer == EventBed.EVENTS);
            previewBed.state(ready, current && app.selectedLayer == EventBed.BED);
            eventReview.state(events, false);
            eventExport.state(events, false);
            bedExport.state(current, false);
            return;
        }
        if (partialOpen) {
            replaceTrack.state(ready, !app.addPartials && !app.harmonicFamily);
            family.state(ready,app.harmonicFamily);
            tolerance.caption("±" + app.harmonicCents + " cents");
            tolerance.state(ready && app.harmonicFamily,false);
            addTrack.state(ready, app.addPartials);
            bed.caption("Bed " + app.bedDb + " dB");
            bed.state(ready, false);
            foreground.state(ready && app.trackedSelection(), false);
            toneCanvas.state(ready && app.trackedSelection(), false);
            residueCanvas.state(ready && app.trackedSelection(), false);
            clearTrack.caption(app.processJob ? "Cancel render" : "Deselect");
            clearTrack.state(app.processJob || (ready && app.trackedSelection()), false);
            recallTrack.state(ready && new File(app.working, Partials.FILE).isFile(), false);
            return;
        }
        if (configOpen) {
            blend.caption("Mode · " + app.blend().name());
            blend.state(idle, false);
            radius.caption(
                wand ? "Tap reach " + app.wandReach + " dp" : "Radius · " + app.brushRadius + " dp");
            radius.state(idle, false);
            threshold.caption(
                wand && app.wandAuto ? "Spread " + app.wandSpread + " dB" : "Floor " + app.floorDb + " dB");
            threshold.state(idle, false);
            minHz.caption("Low " + app.lowHz + " Hz");
            maxHz.caption("High " + app.highHz + " Hz");
            minHz.state(idle, false);
            maxHz.state(idle, false);
            selectionGrid.caption(app.selectionFFT == 0 ? "Take grid" : "Grid " + app.selectionFFT);
            selectionGrid.state(idle, false);
            gate.caption(wand ? (app.wandAuto ? "Level · auto" : "Level · fixed")
                              : app.brushGate ? "Gate · on" : "Gate · off");
            gate.state(idle, wand ? app.wandAuto : app.brushGate);
            return;
        }
        if (reviewOpen) {
            int checked = app.includedCount();
            reviewExport.primary = true;
            reviewExport.state(ready && checked > 0, false);
            sendClips.state(ready && checked > 0 && app.compose.scene != null, false);
            groupA.state(ready && checked >= 2, false);
            groupB.state(ready && checked >= 2, false);
            updateReview(ready);
            return;
        }
        switch (app.page) {
            case TAKES:
                updateLibrary(idle);
                break;
            case SELECT:
                for (SiftActivity.Tool t : SiftActivity.Tool.values())
                    tools[t.ordinal()].state(canSelect, app.tool == t);
                boolean partial = app.tool == SiftActivity.Tool.PARTIAL;
                refineModes.setVisibility(wand || brush ? VISIBLE : GONE);
                for (SpectralPaint.Blend mode : SpectralPaint.Blend.values())
                    modeKeys[mode.ordinal()].state(idle, mode == app.blend());
                params.caption(partial ? "Tracks" : "Params");
                params.state(idle && (wand || brush || partial), false);
                selectLens.state(ready && app.channels == 2,app.lens.mode != StereoLens.Mode.LEVEL);
                zoomIn.state(canSelect, false);
                zoomOut.state(canSelect && app.field.zoomed(), false);
                fit.state(canSelect && selected, false);
                full.state(canSelect && app.field.zoomed(), false);
                whole.state(idle && has, false);
                previous.state(canSelect, false);
                next.state(canSelect, false);
                scene.caption(app.sceneMode ? "Scenes" : "Fragments");
                scene.state(ready, app.sceneMode);
                previous.caption(app.sceneMode ? "‹ Scene" : "‹ Frag");
                next.caption(app.sceneMode ? "Scene ›" : "Frag ›");
                similar.state(canSelect && app.selection == null && app.boundaries().length > 2, false);
                break;
            case ARRANGE:
                Arrangement a = app.compose.scene;
                Arrangement.Clip c = a == null ? null : a.current();
                for (Key k :
                    new Key[] {copyClip, dropClip, clipTime, clipPitch, clipGain, soloClip, mixExport})
                    k.state(ready && c != null, false);
                sceneUndo.state(ready && app.compose.hasUndo(), false);
                sceneRedo.state(ready && app.compose.hasRedo(), false);
                liftClip.state(ready && selected && a != null, false);
                duplicateSelection.state(liftClip.isEnabled(), false);
                previousClip.state(ready && c != null && a.selected > 0, false);
                nextClip.state(ready && c != null && a.selected + 1 < a.clips.size(), false);
                soloClip.state(ready && c != null, app.compose.solo);
                loopScene.state(ready, app.compose.loop);
                clipFeather.state(ready, false);
                groupEdit.state(ready && c != null && c.group != 0, false);
                break;
            case EDIT:
                openBrush.state(ready && source, false);
                stereoField.state(ready && source, false);
                toneEdit.state(ready && source, false);
                edgeEdit.state(ready && source, false);
                newCanvas.state(ready && selected, false);
                cut.state(ready && source && selected, false);
                copy.state(cut.isEnabled(), false);
                erase.state(cut.isEnabled(), false);
                paste.state(ready && source && app.clipboard != null, false);
                undo.state(ready && app.history.cursor > 0, false);
                redo.state(ready && app.history.cursor + 1 < app.history.revisions.size(), false);
                saveWork.state(ready, false);
                editProcess.setVisibility(app.processJob ? VISIBLE : GONE);
                editProcess.state(app.processJob, false);
                for (Key effect : effects) effect.state(ready, false);
                updateLayers(0, idle, has, analyzed);
                break;
            case SIFT:
                siftLens.state(ready && app.channels == 2,app.lens.mode != StereoLens.Mode.LEVEL);
                openPeel.state(ready && app.exactSearch != null,false);
                process.caption(app.processJob ? "Cancel render" : "Process layer");
                process.state(ready || app.processJob, false);
                find.primary = app.group.isEmpty();
                review.primary = !app.group.isEmpty();
                groupPurpose(TaskGroup.REPEATS, app.group.isEmpty()
                    ? (selected ? "Find close matches or allow timing variations." : TaskGroup.REPEATS.purpose)
                    : app.exactSearch != null ? "Adjust similarity, then review the sounds to keep."
                                              : "Review the sounds to keep or select a new example.");
                find.state(ready && selected, false);
                variations.state(ready && selected, false);
                evolveA.state(ready && selected, false);
                evolveB.state(ready && selected, false);
                review.state(ready && !app.group.isEmpty(), false);
                learnA.state(rec || ready && selected, rec && app.markOpen(0));
                learnB.state(rec || ready && selected, rec && app.markOpen(2));
                updateLayers(1, idle, has, analyzed);
                break;
            case EXPORT:
                rateRow.setVisibility(app.captureRate == Wave.RATE ? GONE : VISIBLE);
                exportLayers.setVisibility(app.activeGroup() == TaskGroup.MIX
                    || (app.activeGroup() == TaskGroup.BATCH && app.eventGroup()) ? GONE : VISIBLE);
                goToMatches.setVisibility(app.group.isEmpty() ? VISIBLE : GONE);
                goToMatches.state(ready, false);
                groupPurpose(TaskGroup.BATCH, app.group.isEmpty() ? "Find repeats or review events to build a group."
                    : TaskGroup.BATCH.purpose);
                groupExport.primary = true;
                exportMix.state(ready && app.compose.scene != null && !app.compose.scene.clips.isEmpty(), false);
                rateChoice.caption("WAV " + app.wavRate() / 1000 + " kHz");
                rateChoice.state(ready, app.originalSpeed);
                exportWhole.state(idle && has, false);
                exportReview.state(ready && !app.group.isEmpty(), false);
                groupExport.state(ready && app.includedCount() > 0, false);
                export.state(idle && has && (!app.busy() || source), false);
                saveAs.state(export.isEnabled(), false);
                updateLayers(2, idle, has, analyzed);
                break;
            case SETUP:
                libraryFolder.state(idle && !app.closingCapture() && !app.sharingUsb() && !app.sharingWifi(), false);
                wifiShare.state(app.sharingWifi() || idle && !app.closingCapture(),app.sharingWifi());
                usbShare.state(app.sharingUsb() || (idle && !app.closingCapture()), app.sharingUsb());
                for (SpectrumViewRange.Overlap overlap : SpectrumViewRange.Overlap.values())
                    overlaps[overlap.ordinal()].state(idle, app.displayOverlap == overlap);
                input.caption(app.rawMic ? "Input · raw" : "Input · mic");
                input.state(idle, app.rawMic);
                listen.caption(app.autoListen && has
                        ? "Listen auto +" + Math.round(20 * Math.log10(app.monitorGain())) + " dB"
                        : app.autoListen ? "Listen · auto" : "Listen · unity");
                listen.state(idle && has, app.autoListen);
                for (int i = 0; i < FFT.length; i++)
                    sizes[i].state(idle && (!has || ready), app.fftSize() == FFT[i]);
                break;
        }
    }
    private void updateLayers(int bank, boolean idle, boolean has, boolean analyzed) {
        for (int i = 0; i < LAYERS.length; i++) {
            boolean available = i < EventBed.EVENTS || app.eventBed != null;
            layerKeys[bank][i].setVisibility(available ? VISIBLE : GONE);
            layerKeys[bank][i].state(available && idle && has && (i == 0 || analyzed), app.selectedLayer == i);
        }
    }

    boolean controller(KeyEvent e) {
        int k = e.getKeyCode(), dir;
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                dir = FOCUS_LEFT;
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                dir = FOCUS_RIGHT;
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                dir = FOCUS_UP;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                dir = FOCUS_DOWN;
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_ENTER:
                dir = 0;
                break;
            default:
                return false;
        }
        View focused = findFocus();
        if (focused == null || !focused.isShown() || !focused.isEnabled()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN)
                tabKeys[app.page.ordinal()].requestFocusFromTouch();
            return true;
        }
        if (dir == 0) {
            focused.dispatchKeyEvent(new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(),
                KeyEvent.KEYCODE_DPAD_CENTER, e.getRepeatCount(), e.getMetaState(), e.getDeviceId(),
                e.getScanCode(), e.getFlags(), e.getSource()));
        } else if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (!(focused instanceof SeekBar) || (dir != FOCUS_LEFT && dir != FOCUS_RIGHT)
                || !focused.onKeyDown(k, e)) {
                View next = FocusFinder.getInstance().findNextFocus(this, focused, dir);
                if (next != null && next.isEnabled())
                    next.requestFocusFromTouch();
            }
        }
        return true;
    }
    /** One native focus/touch target draws its own underline, command face and independent focus ring. */
    private final class Key extends Button {
        static final int BACK = -2, GROUP = -1, ACTION = 0, CHOICE = 1, TAB = 2, PLAY = 3, PAUSE = 4, STOP = 5, ARM = 6, RECORD = 7;
        final int kind;
        boolean primary, flatSetting;
        final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path triangle = new Path();
        Key(Context c, int kind) {
            super(c);
            this.kind = kind;
            setSingleLine();
            setHorizontallyScrolling(false);
            setAllCaps(true);
            setEllipsize(android.text.TextUtils.TruncateAt.END);
            setIncludeFontPadding(false);
            setMinHeight(0);
            setMinimumHeight(0);
            setMinWidth(0);
            setMinimumWidth(0);
            setBackground(null);
            setStateListAnimator(null);
            setGravity(kind == GROUP ? Gravity.START | Gravity.CENTER_VERTICAL : Gravity.CENTER);
            setPadding(dp(kind == GROUP ? 8 : 3), 0, dp(3), 0);
            setAutoSizeTextTypeUniformWithConfiguration(
                10, kind >= PLAY ? 11 : 14, 1, TypedValue.COMPLEX_UNIT_SP);
            setFocusable(true);
            setDefaultFocusHighlightEnabled(false);
            state(isEnabled(), isSelected());
        }
        void caption(String label) {
            if (!label.contentEquals(getText())) {
                setText(label);
                setContentDescription(label);
            }
        }
        void state(boolean enabled, boolean selected) {
            if (isEnabled() != enabled) {
                setEnabled(enabled);
                setFocusable(enabled);
            }
            setSelected(selected);
            int fg = enabled ? (selected ? LIGHT : LABEL) : 0xff868b77;
            if (primary && enabled) fg = 0xff23301f;
            if (kind == BACK) fg = 0xfff1f6e9;
            if (kind >= PLAY && (enabled || selected))
                fg = kind == RECORD || kind == ARM ? 0xffffd9bf : 0xffe8eed8;
            if (getCurrentTextColor() != fg)
                setTextColor(fg);
        }
        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            int face = primary && isEnabled() ? LIGHT : isSelected() ? ACTIVE : FACE;
            if (flatSetting) face = isSelected() ? 0xff202720 : 0xff191c16;
            if (kind >= PLAY) {
                if (kind == PLAY)
                    face = 0xff394a32;
                else if (kind == RECORD)
                    face = isSelected() ? 0xff96432e : 0xff5c3930;
                else if (kind == ARM)
                    face = isSelected() ? 0xff81623c : 0xff493e2d;
                if (!isEnabled() && !isSelected())
                    face = 0xff24271f;
            }
            if (isPressed())
                face = primary && isEnabled() ? 0xffb5c88d : 0xff5a6246;
            if (kind == BACK) face = isPressed() ? 0xff4c625c : 0xff374943;
            ink.setStyle(Paint.Style.FILL);
            ink.setColor(kind == TAB && !isPressed() ? 0xff191c16 : face);
            c.drawRect(0, 0, w, h, ink);
            if (kind == GROUP && isSelected()) {
                ink.setColor(LIGHT);
                c.drawRect(0, 0, dp(3), h, ink);
            }
            if (kind == TAB || kind == CHOICE) {
                ink.setColor(isSelected() ? LIGHT : LINE);
                c.drawRect(0, h - (flatSetting ? PopupInk.hairline(getContext()) : dp(isSelected() ? 2 : 1)), w, h, ink);
            }
            if (!flatSetting && (kind == ACTION || kind == CHOICE)) {
                ink.setColor(0xff3c4032);
                c.drawRect(0, 0, w, dp(1), ink);
            }
            if (kind >= PLAY) {
                float x = w / 2, y = h * .33f, r = Math.min(dp(7), h * .14f);
                ink.setColor(getCurrentTextColor());
                switch (kind) {
                    case PLAY:
                        triangle.rewind();
                        triangle.moveTo(x - r * .7f, y - r);
                        triangle.lineTo(x + r, y);
                        triangle.lineTo(x - r * .7f, y + r);
                        triangle.close();
                        c.drawPath(triangle, ink);
                        break;
                    case PAUSE:
                        c.drawRect(x - r, y - r, x - r * .25f, y + r, ink);
                        c.drawRect(x + r * .25f, y - r, x + r, y + r, ink);
                        break;
                    case STOP:
                        c.drawRect(x - r, y - r, x + r, y + r, ink);
                        break;
                    case ARM:
                        ink.setStyle(Paint.Style.STROKE);
                        ink.setStrokeWidth(dp(2));
                        c.drawCircle(x, y, r, ink);
                        ink.setStyle(Paint.Style.FILL);
                        break;
                    case RECORD:
                        c.drawCircle(x, y, r, ink);
                        break;
                }
                c.save();
                c.translate(0, h * .20f);
                super.onDraw(c);
                c.restore();
            } else
                super.onDraw(c);
            if (hasFocus()) {
                float d = dp(1);
                ink.setStyle(Paint.Style.STROKE);
                ink.setStrokeWidth(2 * d);
                ink.setColor(FOCUS);
                c.drawRect(d, d, w - d, h - d - (kind == TAB ? dp(2) : 0), ink);
                ink.setStyle(Paint.Style.FILL);
            }
        }
    }
}
