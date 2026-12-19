package com.s3g.sift;

import java.io.*;
import java.util.*;
import java.util.function.Consumer;

/** Arrangement and local paint controls shared by both displays. */
final class Composition {
    final SiftActivity app;
    Arrangement scene;
    GainBrush brush;
    boolean solo, loop;
    int featherMs, featherHz, offset, loopFrom, loopTo;
    private final ArrayDeque<Arrangement> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private File preview;
    private int previewFirst, previewLast, previewToken;
    Composition(SiftActivity app) {
        this.app = app;
    }
    boolean arranging() {
        return app.page == Controls.Page.ARRANGE && scene != null;
    }
    boolean active() {
        return arranging() || brush != null;
    }
    int length() {
        return arranging() ? scene.frames() : app.frames;
    }
    void invalidate() {
        previewToken++;
        if (preview != null) {
            preview.delete();
            preview = null;
        }
    }
    void cancelPlay() {
        previewToken++;
    }
    void reset() {
        invalidate();
        brush = null;
        solo = false;
        offset = 0;
    }
    void load(File version, int total) throws IOException {
        reset();
        undo.clear();
        redo.clear();
        scene = Arrangement.load(version, total);
        scene.prune();
    }
    void leave() {
        app.stopAudio();
        invalidate();
        boolean detail = brush != null;
        brush = null;
        offset = 0;
        if (detail)
            app.field.resolutionChanged();
    }
    void openBrush() {
        if (!app.ready())
            return;
        app.openWorkPanel(SiftActivity.WorkPanel.BRUSH);
        brush = new GainBrush(app.frames, app.end > app.start ? app.start : app.field.viewFirst(),
            app.end > app.start ? app.end : app.field.viewLast(), app.selection);
        brush.fft = app.fftSize();
        app.field.resolutionChanged();
        app.refresh();
    }
    void number(String title, int min, int max, int value, java.util.function.IntConsumer apply) {
        EditDialogs.number(app, title, min, max, Math.max(min, Math.min(max, value)), apply);
    }
    void choose(String title, String[] names, java.util.function.IntConsumer action) {
        SiftPopup p = new SiftPopup(app, title, null);
        p.choices(names, -1, action);
        p.cancelAction();
        app.showEditorDialog(p);
    }
    void feather(boolean time) {
        int value =
            brush != null ? (time ? brush.featherMs : brush.featherHz) : (time ? featherMs : featherHz);
        number(time ? "Time feather (ms)" : "Frequency feather (Hz)", 0, time ? 500 : 4000, value, n -> {
            if (brush != null) {
                if (time)
                    brush.featherMs = n;
                else
                    brush.featherHz = n;
            } else {
                if (time)
                    featherMs = n;
                else
                    featherHz = n;
            }
            app.refresh();
        });
    }
    void clipFeather() {
        Arrangement.Clip clip = scene.current();
        String[] labels = clip == null ? new String[] {"New clips · time (ms)", "New clips · frequency (Hz)"}
                                       : new String[] {"This clip · time (ms)", "This clip · frequency (Hz)",
                                           "New clips · time (ms)", "New clips · frequency (Hz)"};
        choose("Feather edges", labels, i -> {
            boolean time = i % 2 == 0;
            if (clip == null || i >= 2) {
                feather(time);
                return;
            }
            try {
                int initial = scene.feathers(clip)[i];
                number(time ? "Clip time feather (ms)" : "Clip frequency feather (Hz)", 0, time ? 500 : 4000,
                    initial, v -> {
                        app.stopAudio();
                        Arrangement next = scene.copy();
                        app.task = "Feathering clip…";
                        app.refresh();
                        app.compositionJob(() -> {
                            next.soften(time, v);
                            next.save();
                            app.runOnUiThread(() -> {
                                remember();
                                scene = next;
                                invalidate();
                                app.task = "";
                                app.refresh();
                            });
                        });
                    });
            } catch (IOException e) {
                app.notice(e.getMessage());
            }
        });
    }
    void changeBrushMode(GainBrush.Listen listen) {
        if (brush == null)
            return;
        boolean playing = app.playing();
        app.stopAudio();
        brush.listen = listen;
        invalidate();
        if (playing)
            play();
        app.refresh();
    }
    void paint(int[] times, float[] bands, int radiusT, int radiusF) {
        if (brush == null || !app.ready() || times.length == 0)
            return;
        boolean playing = app.playing();
        app.stopAudio();
        for (int i = 0; i < bands.length; i++)
            bands[i] = (float) SpectralRegion.hzForHeight(bands[i]);
        brush.strokes.add(new DetailAudio.Stroke(
            times, bands, radiusT, radiusF, brush.featherMs, brush.featherHz, brush.db));
        invalidate();
        if (playing)
            play();
        app.refresh();
    }
    void brushFft() {
        choose("Detail FFT",
            new String[] {"512 · 1.3 ms step", "1024 · 2.7 ms step", "2048 · 5.3 ms step",
                "4096 · 10.7 ms step", "8192 · 21.3 ms step"},
            i -> {
                app.stopAudio();
                brush.fft = 512 << i;
                invalidate();
                app.field.resolutionChanged();
                app.refresh();
            });
    }
    void undoStroke() {
        if (brush == null || brush.strokes.isEmpty())
            return;
        app.stopAudio();
        brush.strokes.remove(brush.strokes.size() - 1);
        invalidate();
        app.refresh();
    }
    void add(boolean group, boolean lift) {
        if (!app.ready() || scene == null)
            return;
        ArrayList<Occurrences.Item> items = new ArrayList<>();
        if (group) {
            for (Occurrences.Item i : app.group)
                if (i.included)
                    items.add(i);
        } else if (app.end > app.start)
            items.add(new Occurrences.Item(app.start, app.end, app.selection, false));
        if (items.isEmpty()) {
            app.notice("Select a sound first");
            return;
        }
        boolean fromEvents = group && app.eventGroup();
        File input = fromEvents ? app.eventBed.audio(EventBed.EVENTS) : scene.source;
        int size = app.fftSize(), ms = featherMs, hz = featherHz;
        Arrangement next = scene.copy();
        int max = 0;
        for (Arrangement.Clip c : next.clips)
            max = Math.max(max, c.group);
        final int id = group ? max + 1 : 0;
        app.stopAudio();
        app.task = "Placing " + items.size() + " clip" + (items.size() == 1 ? "" : "s") + "…";
        app.refresh();
        app.compositionJob(() -> {
            ArrayList<File> created = new ArrayList<>();
            try {
                for (Occurrences.Item item : items)
                    created.add(next.asset(next.extract(input, item, lift, id, size, ms, hz)));
                next.save();
            } catch (Exception e) {
                for (File file : created)
                    file.delete();
                throw e;
            }
            app.runOnUiThread(() -> {
                remember();
                scene = next;
                invalidate();
                app.task = "";
                app.navigate(Controls.Page.ARRANGE);
                app.field.arrangeExtent();
                app.notice(items.size() == 1 ? "Clip placed" : items.size() + " clips placed");
            });
        });
    }
    private void remember() {
        undo.addLast(scene);
        if (undo.size() > 50)
            undo.removeFirst();
        redo.clear();
    }
    boolean hasUndo() {
        return !undo.isEmpty();
    }
    boolean hasRedo() {
        return !redo.isEmpty();
    }
    void history(boolean back) {
        ArrayDeque<Arrangement> from = back ? undo : redo, to = back ? redo : undo;
        if (!app.ready() || from.isEmpty())
            return;
        try {
            Arrangement next = from.getLast();
            next.save();
            app.stopAudio();
            invalidate();
            from.removeLast();
            to.addLast(scene);
            scene = next;
            app.field.arrangeExtent();
            app.refresh();
        } catch (IOException e) {
            app.notice(e.getMessage());
        }
    }
    void change(Consumer<Arrangement> edit) {
        if (!app.ready() || scene == null || scene.current() == null)
            return;
        boolean playing = app.playing();
        app.stopAudio();
        Arrangement next = scene.copy();
        edit.accept(next);
        try {
            next.save();
            remember();
            scene = next;
            invalidate();
            app.field.arrangeExtent();
            if (playing)
                play();
            app.refresh();
        } catch (IOException e) {
            app.notice(e.getMessage());
        }
    }
    void select(int i) {
        if (scene == null || i < 0 || i >= scene.clips.size() || i == scene.selected)
            return;
        boolean was = app.playing();
        app.stopAudio();
        scene.selected = i;
        invalidate();
        if (was)
            play();
        app.refresh();
    }
    void duplicate() {
        change(a -> {
            Arrangement.Clip c = a.current().copy();
            c.lift = false;
            a.clips.add(c);
            a.selected = a.clips.size() - 1;
        });
    }
    void delete() {
        change(a -> {
            a.clips.remove(a.selected);
            a.selected = Math.max(0, Math.min(a.selected, a.clips.size() - 1));
        });
    }
    void position() {
        Arrangement.Clip c = scene.current();
        number("Clip start (ms)", 0, (Wave.MAX_SAMPLES - c.length) / 48, c.at / 48,
            ms -> change(a -> a.current().at = ms * 48));
    }
    void gain() {
        number("Clip gain (dB)", -60, 18, scene.current().gain, v -> change(a -> a.current().gain = v));
    }
    void pitch() {
        choose("Vertical movement", new String[] {"Frequency shift (Hz)", "Transpose (semitones)"}, i -> {
            Arrangement.Clip c = scene.current();
            boolean st = i == 1;
            number(st ? "Transpose (semitones)" : "Shift (Hz)", st ? -24 : -24000, st ? 24 : 24000,
                st ? c.semis : c.hz, v -> change(a -> {
                    Arrangement.Clip d = a.current();
                    d.pitched = st;
                    if (st)
                        d.semis = v;
                    else
                        d.hz = v;
                }));
        });
    }
    void group() {
        if (scene.current().group == 0) {
            app.notice("Choose a clip sent from Review");
            return;
        }
        choose("Adjust this match group",
            new String[] {"Spacing (%)", "Gain change (dB)", "Pitch change (semitones)"},
            i
            -> number(i == 0 ? "Spacing (%)" : i == 1 ? "Gain change (dB)" : "Pitch change (semitones)",
                i == 0 ? 0 : i == 1 ? -60 : -24, i == 0 ? 400 : i == 1 ? 18 : 24, i == 0 ? 100 : 0,
                v -> change(a -> {
                    int id = a.current().group, left = Wave.MAX_SAMPLES;
                    for (Arrangement.Clip c : a.clips)
                        if (c.group == id)
                            left = Math.min(left, c.at);
                    for (Arrangement.Clip c : a.clips)
                        if (c.group == id) {
                            if (i == 0)
                                c.at = (int) Math.min(Wave.MAX_SAMPLES - c.length,
                                    left + Math.round((c.at - left) * (v / 100.0)));
                            else if (i == 1)
                                c.gain = Math.max(-60, Math.min(18, c.gain + v));
                            else {
                                c.pitched = true;
                                c.semis = Math.max(-24, Math.min(24, c.semis + v));
                            }
                        }
                })));
    }
    void solo() {
        boolean was = app.playing();
        app.stopAudio();
        solo = !solo;
        invalidate();
        if (was)
            play();
        app.refresh();
    }
    void toggleLoop() {
        boolean was = app.playing();
        app.stopAudio();
        loop = !loop;
        invalidate();
        if (was)
            play();
        app.refresh();
    }
    void play() {
        if (!active() || !app.ready())
            return;
        int first, last;
        if (brush != null) {
            first = brush.from;
            last = brush.to;
        } else if (solo && scene.current() != null) {
            first = scene.current().at;
            last = first + scene.current().length;
        } else if (loop && loopTo > loopFrom && loopFrom < length()) {
            first = loopFrom;
            last = Math.min(length(), loopTo);
        } else {
            first = 0;
            last = length();
        }
        if (preview != null && first == previewFirst && last == previewLast) {
            startPreview(first, last);
            return;
        }
        final int token = ++previewToken, fft = app.fftSize();
        Arrangement arrangement = arranging() ? scene.copy() : null;
        GainBrush paint = brush == null ? null : brush.snapshot();
        File source = app.source();
        boolean only = solo;
        app.task = "Preparing audition…";
        app.refresh();
        app.compositionJob(() -> {
            File file = File.createTempFile("sift-listen-", ".wav", app.getCacheDir());
            try {
                if (paint != null)
                    paint.render(source, file, first, last, paint.listen);
                else
                    arrangement.render(file, first, last, only, fft);
                app.runOnUiThread(() -> {
                    app.task = "";
                    if (token != previewToken || !active() || !app.compositionVisible()) {
                        file.delete();
                        app.refresh();
                        return;
                    }
                    if (preview != null)
                        preview.delete();
                    preview = file;
                    previewFirst = first;
                    previewLast = last;
                    startPreview(first, last);
                });
            } catch (Exception e) {
                file.delete();
                throw e;
            }
        });
    }
    void range(int first, int last) {
        app.stopAudio();
        loopFrom = first;
        loopTo = last;
        invalidate();
        app.seekTransport(first);
        app.refresh();
    }
    private void startPreview(int first, int last) {
        offset = first;
        app.playComposition(preview, first, last, loop);
    }
}
