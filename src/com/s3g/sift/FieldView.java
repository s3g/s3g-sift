package com.s3g.sift;

import android.content.Context;
import android.graphics.*;
import android.view.*;
import java.io.*;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.*;

final class FieldView extends View {
    final SiftActivity app;
    final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    final RectF plot = new RectF();
    private Bitmap image, detail, fullDetail, eventOverlay;
    final GpuSpectrum gpu;
    private SpectrumTiles tiles;
    private SpectrumTiles.Image atlas, overview;
    private int cacheEpoch, workerEpoch = -1, displayWidth;
    private EventBed displayedEvents;
    private SpectrumTiles.Image toneSource, toneImage;
    private SpectralTone.Settings toneSettings;
    private SpectrumViewRange toneView;
    private Bitmap toneDetail;
    private volatile int toneRevision;
    private Runnable pendingTone;
    private boolean toneQueued, onToneTrack;
    private SpectralTone toneDrag;
    private int initialTone;
    private float toneDownX;
    private final RectF toneTrack = new RectF();
    private SpectrumViewRange view, pinchStart;
    private boolean navigating;
    private double pinchDistance, pinchTime, pinchBand;
    private final ExecutorService renderer = Executors.newSingleThreadExecutor();
    private volatile int revision;
    private Runnable pending;
    private int dragEnd;
    private Analysis.Result shown;
    private final float[] levels = new float[140];
    private int levelIndex, anchor;
    private boolean dragging;
    private final int[] strokeTime = new int[SpectralRegion.MAX_POINTS];
    private final float[] strokeBand = new float[strokeTime.length];
    private int points;
    private float downX, downY;
    private SiftActivity.Tool strokeTool;
    private final Path outline = new Path();
    private final android.util.LruCache<SpectralCells, Bitmap> cellImages = new android.util.LruCache<>(12);
    private final java.util.Set<SpectralCells> rendering =
        java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    FieldView(Context c, SiftActivity app) {
        super(c);
        this.app = app;
        setContentDescription("Take spectrogram. Choose a tool on the lower Select page.");
        gpu = new GpuSpectrum(c, this);
    }
    int viewFirst() {
        return view == null ? 0 : view.from;
    }
    int viewLast() {
        return view == null ? app.frames : view.to;
    }
    int displayFft() {
        return app.compose.brush != null ? app.compose.brush.fft
                                         : app.detailSelection() ? app.selectionFFT : app.fftSize();
    }
    SpectrumViewRange.Overlap displayOverlap() {
        return app.compose.brush == null && !app.detailSelection() ? app.displayOverlap
                                                                   : SpectrumViewRange.Overlap.SEVEN_EIGHTHS;
    }
    void arrangeExtent() {
        int total = app.timeline();
        if (total > 0 && view != null && view.total != total)
            showTake(total);
    }
    void showTake(int total) {
        dragging = navigating = false;
        view = null;
        resetDetail();
        changeView(total > 0 ? new SpectrumViewRange(total) : null);
    }
    void resolutionChanged() {
        SpectrumViewRange range = view;
        view = null;
        resetDetail();
        changeView(range);
    }
    private void resetDetail() {
        fullDetail = null;
        atlas = overview = null;
        gpu.clearFrame();
        cacheEpoch++;
    }
    void gpuFailed() {
        android.util.Log.w("SiftGPU", "Using the Canvas spectrogram");
        resolutionChanged();
    }
    void close() {
        toneRevision++;
        if (pendingTone != null) removeCallbacks(pendingTone);
        gpu.close();
        revision++;
        if (pending != null)
            removeCallbacks(pending);
        renderer.shutdownNow();
    }
    boolean zoomed() {
        return view != null && !view.full();
    }
    void zoom(double factor) {
        if (view == null)
            return;
        double x = .5, y = .5;
        if (app.end > app.start) {
            double f = view.timeFraction((app.start + (double) app.end) * .5);
            if (f >= 0 && f <= 1)
                x = f;
            if (app.selection != null) {
                f = view.bandFraction((app.selection.low + app.selection.high) * .5);
                if (f >= 0 && f <= 1)
                    y = f;
            }
        }
        changeView(view.scale(factor, x, y));
    }
    void fitSelection() {
        if (view != null && app.end > app.start)
            changeView(view.around(app.start, app.end, app.selection));
    }
    void fullView() {
        if (view != null)
            changeView(new SpectrumViewRange(view.total));
    }
    private void changeView(SpectrumViewRange next) {
        if (view != null && next != null && view.total == next.total && view.from == next.from
            && view.to == next.to && view.low == next.low && view.high == next.high)
            return;
        view = next;
        detail = next != null && next.full() ? fullDetail : null;
        final int ticket = ++revision;
        if (pending != null)
            removeCallbacks(pending);
        int width = Math.max(1, Math.min(4096, gpu.getWidth()));
        int hop = displayOverlap().step(displayFft());
        boolean useGpu = !gpu.failed;
        boolean needAtlas = useGpu && next != null && (atlas == null || !atlas.covers(next, width, hop));
        if (needAtlas && overview != null && overview.covers(next, width, hop)) {
            atlas = overview;
            needAtlas = false;
        }
        if (next != null && (useGpu ? needAtlas && gpu.getWidth() > 0 : detail == null)) {
            final int epoch = cacheEpoch;
            final StereoLens.Mode mode = app.lens.mode;
            final File wav = app.source();
            final int size = displayFft();
            final SpectrumViewRange.Overlap overlap = displayOverlap();
            pending = () -> renderer.execute(() -> {
                try {
                    if (useGpu) {
                        if (workerEpoch != epoch) {
                            tiles = new SpectrumTiles(wav, size, overlap, mode);
                            workerEpoch = epoch;
                        }
                        SpectrumTiles.Image fresh = tiles.read(next, width, () -> ticket != revision);
                        if (fresh != null) post(() -> {
                            if (ticket != revision) return;
                            atlas = fresh;
                            if (next.full()) overview = fresh;
                            invalidate();
                        });
                        return;
                    }
                    byte[] data = next.detail(wav, size, overlap, () -> ticket != revision);
                    if (data == null || ticket != revision)
                        return;
                    Bitmap fresh = bitmap(data, SpectrumViewRange.WIDTH, SpectrumViewRange.ROWS);
                    post(() -> {
                        if (ticket != revision)
                            return;
                        detail = fresh;
                        if (next.full())
                            fullDetail = fresh;
                        invalidate();
                    });
                } catch (IOException ex) {
                    post(() -> {
                        if (ticket == revision)
                            app.notice("Could not read spectrum detail");
                    });
                }
            });
            postDelayed(pending, navigating ? 70 : 0);
        }
        app.refresh();
    }
    android.widget.FrameLayout screen(Context c) {
        android.widget.FrameLayout stack = new android.widget.FrameLayout(c) {
            @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
                int w = r - l, h = b - t;
                float s = Math.max(.6f, Math.min(w / 660f, h / 300f));
                plot.set(Math.round(34*s), Math.round(3*s), w-Math.round(3*s), h-Math.round(16*s));
                gpu.layout((int)plot.left, (int)plot.top, (int)plot.right, (int)plot.bottom);
                FieldView.this.layout(0, 0, w, h);
                if (displayWidth != gpu.getWidth()) {
                    displayWidth = gpu.getWidth();
                    SpectrumViewRange current = view;
                    view = null;
                    if (current != null) changeView(current);
                }
            }
        };
        stack.setBackgroundColor(0xff171b13);
        stack.addView(gpu);
        stack.addView(this);
        return stack;
    }
    private static Bitmap bitmap(byte[] raw, int width, int rows) {
        int[] pixels = new int[width * rows];
        for (int y = 0; y < rows; y++)
            for (int x = 0; x < width; x++) {
                float v = (raw[y * width + x] & 255) / 255f;
                pixels[(rows - 1 - y) * width + x] = Color.rgb((int) (24 + 210 * v),
                    (int) (31 + 205 * Math.sqrt(v) * (.6 + .4 * v)), (int) (22 + 125 * v * v));
            }
        return Bitmap.createBitmap(pixels, width, rows, Bitmap.Config.ARGB_8888);
    }
    void level(float value) {
        levels[levelIndex] = value;
        levelIndex = (levelIndex + 1) % levels.length;
    }
    private void ink(int color) {
        pen.setColor(color);
        pen.setStyle(Paint.Style.FILL);
    }
    private void label(String text, float x, float y, float size, int color) {
        ink(color);
        pen.setTypeface(app.mono);
        pen.setTextSize(size);
        canvas.drawText(text, x, y, pen);
    }
    // Keep the unprocessed atlas resident in Java so dragging never re-reads the WAV on Vulkan.
    private void previewTone(SpectrumTiles.Image raw) {
        SpectralTone tone = app.tone;
        SpectralTone.Settings settings = tone == null || tone.bypass || tone.settings.neutral ? null : tone.settings;
        SpectrumViewRange range = view;
        if (settings == null) { raw = null; range = null; }
        if (settings == toneSettings && raw == toneSource && range == toneView) return;
        if (toneQueued && settings != null && raw == toneSource && range == toneView) return;
        toneQueued = false;
        if (raw != toneSource || range != toneView || settings == null) { toneImage = null; toneDetail = null; }
        toneSettings = settings;
        toneSource = raw;
        toneView = range;
        int ticket = ++toneRevision;
        if (pendingTone != null) removeCallbacks(pendingTone);
        if (settings == null || range == null || raw == null && !gpu.failed) return;
        SpectrumTiles.Image source = raw;
        SpectrumViewRange viewport = range;
        SpectralTone snapshot = tone.snapshot();
        int size = app.fftSize();
        File wav = app.source();
        SpectrumViewRange.Overlap overlap = app.displayOverlap;
        toneQueued = true;
        pendingTone = () -> renderer.execute(() -> {
            try {
                Bitmap raster = null;
                SpectrumTiles.Image graded = null;
                if (ticket != toneRevision) return;
                if (source != null) graded = source.preview(snapshot, () -> ticket != toneRevision);
                else {
                    byte[] data = viewport.detail(wav, size, overlap, () -> ticket != toneRevision, snapshot);
                    if (data != null) raster = bitmap(data, SpectrumViewRange.WIDTH, SpectrumViewRange.ROWS);
                }
                Bitmap image = raster;
                SpectrumTiles.Image atlas = graded;
                post(() -> {
                    if (ticket != toneRevision) return;
                    toneQueued = false;
                    toneDetail = image; toneImage = atlas;
                    invalidate();
                });
            } catch (IOException e) {
                post(() -> { if (ticket == toneRevision) { toneQueued = false; app.notice("Could not read tone preview"); } });
            }
        });
        postDelayed(pendingTone, 24);
    }
    private Canvas canvas;
    @Override
    protected void onDraw(Canvas c) {
        canvas = c;
        float w = getWidth(), h = getHeight(), s = Math.max(0.6f, Math.min(w / 660f, h / 300f));
        float pad = 3 * s;
        if (plot.height() < 10)
            return;
        boolean live = app.mic != null;
        SpectrumTiles.Image current = atlas;
        if (current != null && view != null && (view.from < current.from || view.to > current.to))
            current = overview;
        previewTone(gpu.failed ? null : current);
        if (toneImage != null) current = toneImage;
        boolean gpuVisible = !live && app.result != null && current != null && view != null &&
            gpu.present(current, view, app.exactSearch, app.similarity, app.lens);
        if (!gpuVisible) {
            ink(0xff181f16);
            c.drawRect(plot, pen);
        }
        if (live) {
            float mid = plot.centerY();
            for (int i = 0; i < levels.length; i++) {
                float v = levels[(i + levelIndex) % levels.length];
                float x = plot.left + i * plot.width() / levels.length;
                ink(i > levels.length * 0.92 ? SiftActivity.ACCENT : SiftActivity.MINT);
                c.drawLine(x, mid - v * plot.height() * .46f, x, mid + v * plot.height() * .46f, pen);
            }
            return;
        }
        Analysis.Result result = app.result;
        if (result != shown) {
            shown = result;
            image = result == null ? null : bitmap(result.image, Analysis.WIDTH, Analysis.BANDS);
        }
        if (image != null && view != null) {
            ink(Color.WHITE);
            pen.setFilterBitmap(true);
            c.save();
            c.clipRect(plot);
            if (!gpuVisible && toneDetail != null)
                c.drawBitmap(toneDetail, null, plot, pen);
            else if (!gpuVisible && detail != null)
                c.drawBitmap(detail, null, plot, pen);
            else if (!gpuVisible)
                c.drawBitmap(fullDetail != null ? fullDetail : image, null,
                    new RectF(x(0), y(1), x(app.frames), y(0)), pen);
            EventBed events = app.separating() || app.eventGroup() || app.selectedLayer >= EventBed.EVENTS
                ? app.eventBed : null;
            if (events != displayedEvents) {
                displayedEvents = events;
                eventOverlay = null;
                if (events != null) {
                    int[] pixels = new int[events.overlay.length];
                    for (int row = 0; row < Analysis.BANDS; row++)
                        for (int x = 0; x < Analysis.WIDTH; x++)
                            pixels[(Analysis.BANDS - 1 - row) * Analysis.WIDTH + x] =
                                (events.overlay[row * Analysis.WIDTH + x] << 24) | 0xff973c;
                    eventOverlay = Bitmap.createBitmap(pixels, Analysis.WIDTH, Analysis.BANDS, Bitmap.Config.ARGB_8888);
                }
            }
            if (eventOverlay != null)
                c.drawBitmap(eventOverlay, null, new RectF(x(0), y(1), x(app.frames), y(0)), pen);
            c.restore();
            int[] hz = {25, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000};
            float previous = Float.POSITIVE_INFINITY;
            for (int f : hz) {
                float line = y(SpectralRegion.heightForHz(f));
                if (line < plot.top || line > plot.bottom || previous - line < 16 * s)
                    continue;
                previous = line;
                ink(0x503a453b);
                c.drawLine(plot.left, line, plot.right, line, pen);
                int axisHz = (int) Math.round(f * (double) app.captureRate / Wave.RATE);
                label(axisHz < 1000 ? Integer.toString(axisHz)
                                    : axisHz % 1000 == 0 ? axisHz / 1000 + "k"
                                                         : String.format(Locale.US, "%.1fk", axisHz / 1000.0),
                    pad, line + 3 * s, 10 * s, SiftActivity.MUTED);
            }
            c.save();
            c.clipRect(plot);
            for (int p : app.boundaries()) {
                ink(0x9079887c);
                c.drawLine(x(p), plot.bottom, x(p), plot.bottom - 6 * s, pen);
            }
            range(result.refs[0], result.refs[1], plot.top, 0xffd8f1a6, "A", s);
            range(result.refs[2], result.refs[3], plot.top + 14 * s, 0xff8ee6ce, "B", s);
            region(result.regions[0], SiftActivity.ACCENT, s);
            region(result.regions[1], SiftActivity.MINT, s);
            for (Occurrences.Item hit : app.group) {
                if (gpuVisible && app.exactSearch != null && app.lens.filters()) break;
                if (!hit.included || hit.end < view.from || hit.start > view.to)
                    continue;
                int color = hit.seed ? SiftActivity.TEXT : 0xffffa659;
                if (hit.region != null) {
                    if (hit.warp != null)
                        drawRegion(hit.outline(), 0, color, s);
                    else
                        drawRegion(hit.region, hit.start - hit.region.start, color, s);
                } else {
                    ink((color & 0xffffff) | (app.eventGroup() ? 0x10000000 : 0x40000000));
                    c.drawRect(x(hit.start), plot.top, x(hit.end), plot.bottom, pen);
                    ink(color);
                    c.drawRect(x(hit.start), plot.bottom - 5 * s, x(hit.end), plot.bottom, pen);
                }
            }
            c.restore();
        }
        if (view != null) {
            c.save();
            c.clipRect(plot);
            boolean timeDrag = dragging && app.tool == SiftActivity.Tool.TIME;
            int first = timeDrag ? Math.min(anchor, dragEnd) : app.start,
                last = timeDrag ? Math.max(anchor, dragEnd) : app.end;
            if (dragging && app.tool != SiftActivity.Tool.TIME && points > 0) {
                if ((app.tool == SiftActivity.Tool.BRUSH || app.tool == SiftActivity.Tool.WAND)
                    && app.blend() != SpectralPaint.Blend.NEW && app.selection != null)
                    region(app.selection, SiftActivity.TEXT, s);
                outline.rewind();
                if (app.tool == SiftActivity.Tool.BRUSH || app.tool == SiftActivity.Tool.WAND) {
                    float radius = Math.max(2 * s, toolRadiusPixels());
                    ink(0x668ee6ce);
                    pen.setStrokeWidth(radius * 2);
                    pen.setStrokeCap(Paint.Cap.ROUND);
                    pen.setStrokeJoin(Paint.Join.ROUND);
                    pen.setStyle(Paint.Style.STROKE);
                    outline.moveTo(x(strokeTime[0]), y(strokeBand[0]));
                    for (int i = 1; i < points; i++)
                        outline.lineTo(x(strokeTime[i]), y(strokeBand[i]));
                    if (points > 1)
                        c.drawPath(outline, pen);
                    pen.setStyle(Paint.Style.FILL);
                    if (points == 1)
                        c.drawCircle(x(strokeTime[0]), y(strokeBand[0]), radius, pen);
                    pen.setStrokeWidth(0);
                    pen.setStrokeCap(Paint.Cap.BUTT);
                } else if (app.tool == SiftActivity.Tool.BOX) {
                    float left = x(Math.min(strokeTime[0], strokeTime[points - 1]));
                    float right = x(Math.max(strokeTime[0], strokeTime[points - 1]));
                    float a = y(strokeBand[0]), b = y(strokeBand[points - 1]);
                    outline.addRect(left, Math.min(a, b), right, Math.max(a, b), Path.Direction.CW);
                } else {
                    outline.moveTo(x(strokeTime[0]), y(strokeBand[0]));
                    for (int i = 1; i < points; i++)
                        outline.lineTo(x(strokeTime[i]), y(strokeBand[i]));
                    outline.close();
                }
                if (app.tool == SiftActivity.Tool.LASSO || app.tool == SiftActivity.Tool.BOX)
                    paintOutline(SiftActivity.TEXT, s);
            } else if (!timeDrag && app.selection != null) {
                region(app.selection, SiftActivity.TEXT, s);
            } else if (last > first) {
                ink(0x38eaf0e5);
                c.drawRect(x(first), plot.top, x(last), plot.bottom, pen);
                ink(SiftActivity.TEXT);
                c.drawLine(x(first), plot.top, x(first), plot.bottom, pen);
                c.drawLine(x(last), plot.top, x(last), plot.bottom, pen);
            }
            if (app.trackedSelection())
                drawPartials(app.partials, s);
            ink(Color.WHITE);
            float pos = x(app.playFrame());
            c.drawLine(pos, plot.top, pos, plot.bottom, pen);
            c.restore();
            String leftTime = axisTime(view.from), rightTime = axisTime(view.to);
            label(leftTime, plot.left, plot.bottom + 12 * s, 10 * s, SiftActivity.MUTED);
            label(rightTime, plot.right - pen.measureText(rightTime), plot.bottom + 12 * s, 10 * s,
                SiftActivity.MUTED);
            if (app.compose.arranging())
                drawClips(s);
            if (app.compose.brush != null)
                drawStrokes(s);
            if (app.captureRate != Wave.RATE)
                label("Source Hz · " + WavImport.expansion(app.captureRate) + " slow", plot.left + 4 * s,
                    plot.top + 12 * s, 10 * s, SiftActivity.MINT);
            if (app.tone != null) drawTone(s);
            if (app.placement != null) drawPaste(app.placement, s);
            if (app.edges != null) drawEdges(app.edges, s);
            if (!view.full()) {
                String span = String.format(Locale.US, "%.0f – %.0f Hz",
                    SpectralRegion.hzForHeight(view.low) * app.captureRate / Wave.RATE,
                    SpectralRegion.hzForHeight(view.high) * app.captureRate / Wave.RATE);
                label(span, plot.centerX() - pen.measureText(span) / 2, plot.bottom + 12 * s, 10 * s,
                    SiftActivity.MUTED);
            }
        }
    }
    private int movingClip = -1, dragTime, ghostTime, ghostPitch;
    private float dragHz;
    private boolean movedClip, resumeMix, painting;
    private float eventHz(float py) {
        return (float) SpectralRegion.hzForHeight(view.bandAt(unit((plot.bottom - py) / plot.height())));
    }
    private RectF clipRect(Arrangement.Clip c, int at, int pitch) {
        double lo = c.pitched ? c.low * Math.pow(2, pitch / 12.0) : c.low + pitch;
        double hi = c.pitched ? c.high * Math.pow(2, pitch / 12.0) : c.high + pitch;
        return new RectF(x(at), y(SpectralRegion.heightForHz(Math.min(24000, Math.max(0, hi)))),
            Math.max(x(at) + 2, x(at + c.length)),
            y(SpectralRegion.heightForHz(Math.max(0, Math.min(24000, lo)))));
    }
    private void drawClips(float s) {
        Arrangement a = app.compose.scene;
        canvas.save();
        canvas.clipRect(plot);
        if (app.compose.loop && app.compose.loopTo > app.compose.loopFrom)
            range(
                app.compose.loopFrom, app.compose.loopTo, plot.bottom - 13 * s, SiftActivity.MINT, "Loop", s);
        for (int i = 0; i < a.clips.size(); i++) {
            Arrangement.Clip c = a.clips.get(i);
            boolean moving = i == movingClip && movedClip;
            RectF r =
                clipRect(c, moving ? ghostTime : c.at, moving ? ghostPitch : c.pitched ? c.semis : c.hz);
            boolean focus = i == a.selected;
            ink(focus ? 0x408ee6ce : 0x30efa75e);
            canvas.drawRect(r, pen);
            ink(focus ? SiftActivity.MINT : 0xffefa75e);
            pen.setStyle(Paint.Style.STROKE);
            pen.setStrokeWidth((focus ? 2 : 1) * s);
            canvas.drawRect(r, pen);
            pen.setStyle(Paint.Style.FILL);
            pen.setStrokeWidth(0);
            label(Integer.toString(i + 1), r.left + 3 * s, r.top + 12 * s, 11 * s,
                focus ? SiftActivity.MINT : 0xffefa75e);
        }
        canvas.restore();
    }
    private void drawStrokes(float s) {
        canvas.save();
        canvas.clipRect(plot);
        for (DetailAudio.Stroke stroke : app.compose.brush.strokes) {
            outline.rewind();
            for (int j = 0; j < stroke.time.length; j++) {
                float px = x(stroke.time[j]), py = y(SpectralRegion.heightForHz(stroke.hz[j]));
                if (j == 0)
                    outline.moveTo(px, py);
                else
                    outline.lineTo(px, py);
            }
            ink(0x80ffb365);
            pen.setStyle(Paint.Style.STROKE);
            pen.setStrokeWidth(3 * s);
            canvas.drawPath(outline, pen);
            pen.setStyle(Paint.Style.FILL);
            pen.setStrokeWidth(0);
            if (stroke.time.length == 1)
                canvas.drawCircle(x(stroke.time[0]), y(SpectralRegion.heightForHz(stroke.hz[0])), 3 * s, pen);
        }
        if (painting && points > 0) {
            ink(SiftActivity.MINT);
            for (int i = 0; i < points; i++) {
                if (i > 0)
                    canvas.drawLine(
                        x(strokeTime[i - 1]), y(strokeBand[i - 1]), x(strokeTime[i]), y(strokeBand[i]), pen);
            }
            canvas.drawCircle(
                x(strokeTime[points - 1]), y(strokeBand[points - 1]), toolRadiusPixels(), penOutline());
            pen.setStyle(Paint.Style.FILL);
        }
        canvas.restore();
    }
    private Paint penOutline() {
        pen.setStyle(Paint.Style.STROKE);
        return pen;
    }
    private boolean composeTouch(MotionEvent e) {
        int action = e.getActionMasked(), t = sample(e.getX());
        float hz = eventHz(e.getY());
        if (action == MotionEvent.ACTION_DOWN && !plot.contains(e.getX(), e.getY()))
            return false;
        if (app.compose.brush != null) {
            if (action == MotionEvent.ACTION_DOWN) {
                painting = true;
                points = 0;
                point(e.getX(), e.getY());
            } else if (painting && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
                for (int i = 0; i < e.getHistorySize(); i++)
                    point(e.getHistoricalX(i), e.getHistoricalY(i));
                point(e.getX(), e.getY());
                if (action == MotionEvent.ACTION_UP) {
                    painting = false;
                    float radius = toolRadiusPixels();
                    int rt = Math.max(1, Math.round(radius * (view.to - view.from) / plot.width()));
                    int rf = Math.max(1,
                        Math.round(Math.abs(eventHz(e.getY() - radius) - eventHz(e.getY() + radius)) * .5f));
                    app.compose.paint(
                        Arrays.copyOf(strokeTime, points), Arrays.copyOf(strokeBand, points), rt, rf);
                    performClick();
                }
            } else if (action == MotionEvent.ACTION_CANCEL)
                painting = false;
            invalidate();
            return true;
        }
        Arrangement a = app.compose.scene;
        if (action == MotionEvent.ACTION_DOWN) {
            movingClip = -1;
            movedClip = false;
            dragTime = t;
            dragHz = hz;
            downX = e.getX();
            downY = e.getY();
            resumeMix = app.playing();
            for (int pass = 0; pass < a.clips.size(); pass++) {
                int i = Math.floorMod(a.selected - pass, a.clips.size());
                Arrangement.Clip c = a.clips.get(i);
                RectF r = clipRect(c, c.at, c.pitched ? c.semis : c.hz);
                r.inset(-4, -6);
                if (r.contains(e.getX(), e.getY())) {
                    app.stopAudio();
                    app.compose.select(i);
                    movingClip = i;
                    break;
                }
            }
        } else if (action == MotionEvent.ACTION_CANCEL) {
            movingClip = -1;
            movedClip = false;
        } else if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            if (movingClip >= 0 && movingClip < a.clips.size()) {
                Arrangement.Clip c = a.clips.get(movingClip);
                movedClip |= Math.hypot(e.getX() - downX, e.getY() - downY)
                    > ViewConfiguration.get(getContext()).getScaledTouchSlop();
                ghostTime = Math.max(0, Math.min(Wave.MAX_SAMPLES - c.length, c.at + t - dragTime));
                ghostPitch = c.pitched
                    ? Math.max(-24,
                        Math.min(24,
                            c.semis
                                + (int) Math.round(
                                    12 * Math.log(Math.max(1, hz) / Math.max(1, dragHz)) / Math.log(2))))
                    : Math.max(-24000, Math.min(24000, c.hz + Math.round(hz - dragHz)));
                if (action == MotionEvent.ACTION_UP) {
                    if (movedClip)
                        app.compose.change(next -> {
                            Arrangement.Clip d = next.current();
                            d.at = ghostTime;
                            if (d.pitched)
                                d.semis = ghostPitch;
                            else
                                d.hz = ghostPitch;
                        });
                    if (resumeMix && !app.playing())
                        app.compose.play();
                    movingClip = -1;
                    movedClip = false;
                    performClick();
                }
            } else if (action == MotionEvent.ACTION_UP) {
                if (Math.abs(e.getX() - downX) > ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
                    app.compose.range(Math.min(t, dragTime), Math.max(t, dragTime));
                } else
                    app.seekTransport(t);
            }
        }
        invalidate();
        return true;
    }
    private int edgeHandle, edgeAnchor;
    private boolean edgeDrag;
    private void drawEdges(TimeEdges e, float scale) {
        float l=x(e.from), r=x(e.to), top=plot.top, b=plot.bottom;
        canvas.save();
        canvas.clipRect(plot);
        ink(e.trim ? 0xaa131815 : 0x33131815);
        canvas.drawRect(plot.left,top,l,b,pen);
        canvas.drawRect(r,top,plot.right,b,pen);
        ink(SiftActivity.MINT);
        pen.setStrokeWidth(2*scale);
        canvas.drawLine(l,top,l,b,pen);
        canvas.drawLine(r,top,r,b,pen);
        if (e.inLength() > 0) canvas.drawLine(l,b,x(e.from+e.inLength()),top,pen);
        if (e.outLength() > 0) canvas.drawLine(x(e.to-e.outLength()),top,r,b,pen);
        float handleY = top + 8*scale;
        canvas.drawCircle(x(e.from+e.inLength()),handleY,4*scale,pen);
        canvas.drawCircle(x(e.to-e.outLength()),handleY,4*scale,pen);
        pen.setStrokeWidth(0);
        canvas.restore();
    }
    private void drawPaste(ClipboardPlacement p, float scale) {
        float left = x(p.at), right = x(p.at + p.length);
        int hz = p.anchorHz + p.shiftHz;
        float top = y(SpectralRegion.heightForHz(Math.min(ClipboardPlacement.NYQUIST, p.highHz + p.shiftHz)));
        float bottom = y(SpectralRegion.heightForHz(Math.max(0, p.lowHz + p.shiftHz)));
        float anchor = y(SpectralRegion.heightForHz(hz));
        canvas.save();
        canvas.clipRect(plot);
        ink(0x338ee6ce);
        canvas.drawRect(left, top, right, bottom, pen);
        ink(SiftActivity.MINT);
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeWidth(1.5f * scale);
        canvas.drawRect(left, top, right, bottom, pen);
        canvas.drawLine(left, anchor, right, anchor, pen);
        // Keep the destination marker visible when appending at or beyond the right edge.
        float marker = Math.max(plot.left + 3*scale, Math.min(plot.right - 3*scale, left));
        canvas.drawCircle(marker, anchor, 4*scale, pen);
        pen.setStrokeWidth(0);
        pen.setStyle(Paint.Style.FILL);
        canvas.restore();
    }
    private void drawTone(float s) {
        SpectralTone.Control control = app.toneControl;
        int value = app.tone.settings.get(control);
        float left = plot.left + 6*s, top = plot.top + 5*s;
        float w = Math.min(plot.width()-12*s, 200*s);
        toneTrack.set(left, top, left+w, top+33*s);
        ink(0xeb22281f);
        canvas.drawRoundRect(toneTrack, 3*s, 3*s, pen);
        String text = control.label + "  " + control.format(value) + (app.tone.bypass ? "  BYPASS" : "");
        label(text, left+7*s, top+13*s, 10*s, SiftActivity.TEXT);
        float a = left+7*s, b = left+w-7*s, y = top+24*s;
        float x = a + (b-a) * (.5f + .5f * value / control.limit);
        ink(SiftActivity.MUTED);
        canvas.drawLine(a, y, b, y, pen);
        canvas.drawLine((a+b)/2, y-3*s, (a+b)/2, y+3*s, pen);
        ink(SiftActivity.ACCENT);
        canvas.drawCircle(x, y, 4*s, pen);
    }
    private void drawPartials(Partials group, float scale) {
        int hop = group.size / 2;
        ink(SiftActivity.MINT);
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeWidth(1.5f * scale);
        for (Partials.Track t : group.tracks) {
            int lo = Math.max(0, view.from / hop - t.first - 1);
            int hi = Math.min(t.bins.length - 1, view.to / hop - t.first + 1);
            if (hi < lo)
                continue;
            int step = Math.max(1, (int) ((hi - lo) / Math.max(1, plot.width())));
            outline.rewind();
            for (int i = lo;; i = Math.min(hi, i + step)) {
                float px = x((t.first + i) * hop),
                      py = y(SpectralRegion.heightForHz(t.bins[i] * Wave.RATE / group.size));
                if (i == lo)
                    outline.moveTo(px, py);
                else
                    outline.lineTo(px, py);
                if (i == hi)
                    break;
            }
            canvas.drawPath(outline, pen);
        }
        pen.setStyle(Paint.Style.FILL);
        pen.setStrokeWidth(0);
    }
    private String axisTime(int sample) {
        if (view.to - view.from > Wave.RATE * 10)
            return SiftActivity.time(sample);
        return String.format(Locale.US, "%.2f s", sample / (double) Wave.RATE);
    }
    private float y(float height) {
        return plot.bottom - (float) view.bandFraction(height) * plot.height();
    }
    private void region(SpectralRegion shape, int color, float scale) {
        drawRegion(shape, 0, color, scale);
    }
    private void drawRegion(SpectralRegion shape, int shift, int color, float scale) {
        if (shape == null)
            return;
        if (shape.cells != null) {
            SpectralCells cells = shape.cells;
            Bitmap mask = cellImages.get(cells);
            if (mask != null) {
                ink((color & 0xffffff) | 0x9e000000);
                pen.setFilterBitmap(false);
                canvas.drawBitmap(mask, null,
                    new RectF(x(shape.start + shift), y(shape.high), x(shape.end + shift), y(shape.low)),
                    pen);
            } else if (!renderer.isShutdown() && rendering.add(cells)) {
                renderer.execute(() -> {
                    Bitmap image = maskImage(cells);
                    post(() -> {
                        rendering.remove(cells);
                        cellImages.put(cells, image);
                        invalidate();
                    });
                });
            }
            return;
        }
        outline.rewind();
        outline.moveTo(x(shape.sample(0) + shift), y(shape.height(0)));
        for (int i = 1; i < shape.size(); i++)
            outline.lineTo(x(shape.sample(i) + shift), y(shape.height(i)));
        outline.close();
        paintOutline(color, scale);
    }
    private static Bitmap maskImage(SpectralCells cells) {
        int w = Math.max(1, Math.min(640, cells.rows() * 2)), h = 240;
        Bitmap img = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8);
        Canvas target = new Canvas(img);
        Paint p = new Paint();
        p.setColor(Color.WHITE);
        float lo = cells.edge(cells.minBin, false), hi = cells.edge(cells.maxBin, true);
        int[] lower = new int[cells.bins], upper = new int[cells.bins];
        for (int k = cells.minBin; k <= cells.maxBin; k++) {
            lower[k] = (int) Math.ceil((hi - cells.edge(k, false)) / (hi - lo) * h);
            upper[k] = (int) Math.floor((hi - cells.edge(k, true)) / (hi - lo) * h);
        }
        float scale = w / (float) (cells.end - cells.start);
        for (int bit = cells.bits.nextSetBit(0); bit >= 0;) {
            int row = bit / cells.bins, k = bit % cells.bins,
                q = SpectralCells.runEnd(cells.bits, bit, (row + 1) * cells.bins);
            int center = cells.origin + row * cells.hop;
            target.drawRect((int) Math.floor((center - cells.hop / 2 - cells.start) * scale), upper[k],
                row + 1 == cells.rows() ? w : (int) Math.ceil((center + cells.hop / 2 - cells.start) * scale),
                lower[k + q - bit - 1], p);
            bit = cells.bits.nextSetBit(q);
        }
        return img;
    }
    private float toolRadiusPixels() {
        return (app.compose.brush == null && app.tool == SiftActivity.Tool.WAND ? app.wandReach
                                                                                : app.brushRadius)
            * getResources().getDisplayMetrics().density;
    }
    private void paintOutline(int color, float scale) {
        outline.setFillType(Path.FillType.EVEN_ODD);
        ink((color & 0x00ffffff) | 0x28000000);
        canvas.drawPath(outline, pen);
        ink(color);
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeWidth(scale);
        canvas.drawPath(outline, pen);
        pen.setStrokeWidth(0);
        pen.setStyle(Paint.Style.FILL);
    }
    private void range(int from, int to, float y, int color, String name, float s) {
        ink(color);
        canvas.drawRect(x(from), y, Math.max(x(from) + 2 * s, x(to)), y + 3 * s, pen);
        label(name, x(from) + 2 * s, y + 12 * s, 9 * s, color);
    }
    private float x(int frame) {
        return plot.left + plot.width() * (float) view.timeFraction(frame);
    }
    private int sample(float x) {
        return (int) Math.round(view.timeAt(unit((x - plot.left) / plot.width())));
    }
    private double unit(double value) {
        return Math.max(0, Math.min(1, value));
    }
    private double middleX(MotionEvent e) {
        return unit(((e.getX(0) + e.getX(1)) * .5 - plot.left) / plot.width());
    }
    private double middleY(MotionEvent e) {
        return unit((plot.bottom - (e.getY(0) + e.getY(1)) * .5) / plot.height());
    }
    private double distance(MotionEvent e) {
        return Math.max(1, Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)));
    }
    private void point(float px, float py) {
        int frame = sample(px);
        float band = (float) view.bandAt(unit((plot.bottom - py) / plot.height()));
        if (!painting && app.tool == SiftActivity.Tool.BOX && points > 1)
            points = 1;
        if (points > 0 && frame == strokeTime[points - 1] && band == strokeBand[points - 1])
            return;
        if (points == strokeTime.length) {
            int keep = 1;
            for (int i = 2; i < points; i += 2) {
                strokeTime[keep] = strokeTime[i];
                strokeBand[keep++] = strokeBand[i];
            }
            points = keep;
        }
        strokeTime[points] = frame;
        strokeBand[points++] = band;
    }
    private boolean pinch(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount() == 2
            && (dragging || app.compose.active())) {
            navigating = true;
            movingClip = -1;
            movedClip = painting = false;
            dragging = false;
            pinchStart = view;
            pinchDistance = distance(e);
            pinchTime = view.timeAt(middleX(e));
            pinchBand = view.bandAt(middleY(e));
            invalidate();
            return true;
        }
        if (navigating && action != MotionEvent.ACTION_DOWN) {
            if (action == MotionEvent.ACTION_MOVE && e.getPointerCount() == 2 && pinchStart != null) {
                double scale = distance(e) / pinchDistance;
                changeView(pinchStart.place((pinchStart.to - pinchStart.from) / scale,
                    (pinchStart.high - pinchStart.low) / scale, pinchTime, pinchBand, middleX(e),
                    middleY(e)));
            }
            if (action == MotionEvent.ACTION_POINTER_UP)
                pinchStart = null;
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                navigating = false;
            return true;
        }
        return false;
    }
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!app.task.isEmpty() || app.mic != null || view == null)
            return false;
        if (app.compose.active())
            return pinch(e) || composeTouch(e);
        if (app.edges != null) {
            TimeEdges edges = app.edges;
            int action = e.getActionMasked(), at = sample(e.getX());
            if (action == MotionEvent.ACTION_DOWN) {
                if (!plot.contains(e.getX(), e.getY())) return false;
                app.stopAudio();
                dragging = navigating = false;
                edgeDrag = true;
                edgeAnchor = at;
                float reach = 16*getResources().getDisplayMetrics().density;
                float dl = Math.abs(e.getX()-x(edges.from)), dr = Math.abs(e.getX()-x(edges.to));
                edgeHandle = Math.min(dl,dr) > reach ? 0 : dl <= dr ? -1 : 1;
                if (e.getY() < plot.top + 2*reach) {
                    float fadeLeft = Math.abs(e.getX()-x(edges.from+edges.inLength()));
                    float fadeRight = Math.abs(e.getX()-x(edges.to-edges.outLength()));
                    if (Math.min(fadeLeft,fadeRight) <= reach) edgeHandle = fadeLeft <= fadeRight ? -2 : 2;
                }
            } else if (edgeDrag && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
                if (edgeHandle == -2) app.edgeFadeFrames(true, at-edges.from);
                else if (edgeHandle == 2) app.edgeFadeFrames(false, edges.to-at);
                else if (edgeHandle < 0) app.edgeRange(Math.min(at,edges.to-1), edges.to);
                else if (edgeHandle > 0) app.edgeRange(edges.from, Math.max(edges.from+1,at));
                else if (at != edgeAnchor) app.edgeRange(Math.min(at,edgeAnchor), Math.max(at,edgeAnchor));
            }
            if (action == MotionEvent.ACTION_UP) performClick();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) edgeDrag = false;
            return true;
        }
        if (app.placement != null) {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN && !plot.contains(e.getX(), e.getY())) return false;
            dragging = navigating = false;
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
                float band = (float)view.bandAt(unit((plot.bottom - e.getY()) / plot.height()));
                app.pasteAt(sample(e.getX()), (int)Math.round(SpectralRegion.hzForHeight(band)));
            }
            if (action == MotionEvent.ACTION_UP) performClick();
            return true;
        }
        if (app.tone != null) {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (!plot.contains(e.getX(), e.getY())) return false;
                dragging = navigating = false;
                toneDrag = app.tone;
                toneDownX = e.getX();
                onToneTrack = toneTrack.contains(toneDownX, e.getY());
                initialTone = toneDrag.settings.get(app.toneControl);
            }
            if (toneDrag != app.tone) return false;
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
                int limit = app.toneControl.limit;
                if (onToneTrack) {
                    float inset = toneTrack.height() * 7 / 33;
                    app.toneValue(Math.round(limit * (2*(e.getX()-toneTrack.left-inset)/(toneTrack.width()-2*inset) - 1)));
                } else app.toneValue(initialTone + Math.round(2*limit*(e.getX()-toneDownX)/plot.width()));
            }
            if (action == MotionEvent.ACTION_UP) performClick();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) toneDrag = null;
            return true;
        }
        if (dragging && e.getActionMasked() != MotionEvent.ACTION_DOWN && strokeTool != app.tool) {
            dragging = false;
            invalidate();
            return false;
        }
        if (pinch(e))
            return true;
        int at = sample(e.getX());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!plot.contains(e.getX(), e.getY()))
                    return false;
                app.stopAudio();
                navigating = false;
                dragging = true;
                strokeTool = app.tool;
                anchor = dragEnd = at;
                downX = e.getX();
                downY = e.getY();
                points = 0;
                if (app.tool != SiftActivity.Tool.TIME)
                    point(downX, downY);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging)
                    return false;
                if (app.tool == SiftActivity.Tool.TIME) {
                    dragEnd = at;
                    invalidate();
                } else {
                    for (int i = 0; i < e.getHistorySize(); i++)
                        point(e.getHistoricalX(i), e.getHistoricalY(i));
                    point(e.getX(), e.getY());
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!dragging)
                    return false;
                dragging = false;
                int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                if (app.tool == SiftActivity.Tool.PARTIAL) {
                    float band = (float) view.bandAt(unit((plot.bottom - e.getY()) / plot.height()));
                    float reach = (float) ((view.high - view.low) * 12
                        * getResources().getDisplayMetrics().density / plot.height());
                    app.pickPartial(at, band, reach, view);
                    performClick();
                    return true;
                }
                if (app.tool != SiftActivity.Tool.BRUSH && app.tool != SiftActivity.Tool.WAND
                    && Math.hypot(e.getX() - downX, e.getY() - downY) < slop
                    && (app.tool == SiftActivity.Tool.TIME || points <= 2)
                    && app.pickMatch(
                        at, (float) view.bandAt(unit((plot.bottom - e.getY()) / plot.height())))) {
                    performClick();
                    return true;
                }
                if (app.tool == SiftActivity.Tool.TIME) {
                    if (Math.abs(x(anchor) - x(at)) < slop)
                        app.select(at, at);
                    else
                        app.select(Math.min(anchor, at), Math.max(anchor, at));
                } else if (app.tool == SiftActivity.Tool.WAND || app.tool == SiftActivity.Tool.BRUSH) {
                    if (app.tool == SiftActivity.Tool.BRUSH)
                        point(e.getX(), e.getY());
                    float radius = toolRadiusPixels();
                    int radiusTime = Math.round(radius * (view.to - view.from) / plot.width());
                    float radiusBand = (float) (radius * (view.high - view.low) / plot.height());
                    app.paintSelection(Arrays.copyOf(strokeTime, points), Arrays.copyOf(strokeBand, points),
                        radiusTime, radiusBand, view);
                } else {
                    point(e.getX(), e.getY());
                    if (points <= 2 && Math.hypot(e.getX() - downX, e.getY() - downY) < slop)
                        app.select(at, at);
                    else
                        try {
                            SpectralRegion shape = app.tool == SiftActivity.Tool.BOX
                                ? SpectralRegion.box(strokeTime[0], strokeBand[0], strokeTime[points - 1],
                                    strokeBand[points - 1])
                                : new SpectralRegion(
                                    Arrays.copyOf(strokeTime, points), Arrays.copyOf(strokeBand, points));
                            app.select(shape);
                        } catch (IllegalArgumentException empty) {
                            android.widget.Toast
                                .makeText(getContext(), empty.getMessage(), android.widget.Toast.LENGTH_SHORT)
                                .show();
                        }
                }
                invalidate();
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                invalidate();
                return true;
            default:
                return false;
        }
    }
    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }
}
