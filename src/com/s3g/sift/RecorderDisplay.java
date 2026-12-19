package com.s3g.sift;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import java.util.Locale;

/** Backlit readout. The transport supplies the time and the activity supplies the actual peak. */
final class RecorderDisplay extends View {
    private static final int INK = 0xff26301d, SECONDARY = 0xff435335, GLASS = 0xffb7c69a, GHOST = 0xffa8b88c;
    private static final int[] DIGITS = {0x3f, 0x06, 0x5b, 0x4f, 0x66, 0x6d, 0x7d, 0x07, 0x7f, 0x6f};
    private final SiftActivity app;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path segment = new Path();
    private LinearGradient light;
    private int position;
    RecorderDisplay(Context c, SiftActivity app) {
        super(c);
        this.app = app;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }
    void update(int position) {
        this.position = position;
        invalidate();
    }
    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        if (h > 0)
            light = new LinearGradient(0, 0, w * .3f, h, 0xffc3d0a8, GLASS, Shader.TileMode.CLAMP);
    }
    private void label(
        Canvas c, String s, float x, float baseline, float size, int color, float available, boolean medium) {
        paint.setColor(color);
        paint.setTypeface(medium ? app.medium : app.mono);
        paint.setTextSize(size);
        if (available <= 0)
            return;
        if (paint.measureText(s) > available) {
            float dots = paint.measureText("…");
            int len = paint.breakText(s, true, Math.max(0, available - dots), null);
            s = s.substring(0, len) + "…";
        }
        c.drawText(s, x, baseline, paint);
    }
    private void centeredBar(Canvas c, float x, float y, boolean vertical, boolean lit) {
        c.save();
        c.translate(x, y);
        if (vertical)
            c.rotate(90);
        segment.rewind();
        segment.moveTo(-5.9f, 0);
        segment.lineTo(-4.4f, -1.45f);
        segment.lineTo(4.4f, -1.45f);
        segment.lineTo(5.9f, 0);
        segment.lineTo(4.4f, 1.45f);
        segment.lineTo(-4.4f, 1.45f);
        segment.close();
        paint.setColor(lit ? INK : GHOST);
        c.drawPath(segment, paint);
        c.restore();
    }
    private void digitalTime(Canvas c, int samples, float x, float y, float scale) {
        int tenths = Math.max(0, samples) / (Wave.RATE / 10);
        int minutes = tenths / 600, seconds = tenths / 10 % 60;
        int[] digits = {minutes / 10, minutes % 10, seconds / 10, seconds % 10, tenths % 10};
        c.save();
        c.translate(x, y);
        c.scale(scale, scale);
        for (int i = 0; i < digits.length; i++) {
            int bits = DIGITS[digits[i] % 10];
            centeredBar(c, 7, 1.5f, false, (bits & 1) != 0);
            centeredBar(c, 13.7f, 8.4f, true, (bits & 2) != 0);
            centeredBar(c, 13.7f, 22.6f, true, (bits & 4) != 0);
            centeredBar(c, 7, 29.5f, false, (bits & 8) != 0);
            centeredBar(c, .3f, 22.6f, true, (bits & 16) != 0);
            centeredBar(c, .3f, 8.4f, true, (bits & 32) != 0);
            centeredBar(c, 7, 15.5f, false, (bits & 64) != 0);
            c.translate(19, 0);
            if (i == 1 || i == 3) {
                paint.setColor(INK);
                if (i == 1)
                    c.drawRect(0, 8, 2.8f, 11, paint);
                float tip = i == 1 ? 21 : 27;
                c.drawRect(0, tip, 2.8f, tip + 3, paint);
                c.translate(7.5f, 0);
            }
        }
        c.restore();
    }
    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0)
            return;
        float u = Math.min(w / 500f, h / 143f), margin = 12 * u, right = w - margin;
        paint.setColor(0xff555f43);
        c.drawRect(0, 0, w, h, paint);
        paint.setShader(light);
        paint.setColor(0xffffffff);
        c.drawRect(2 * u, 2 * u, w - 2 * u, h - 2 * u, paint);
        paint.setShader(null);
        boolean mic = app.mic != null, rec = mic && app.mic.recording();
        String state = rec ? "REC" : mic ? "ARMED" : app.playing() ? "PLAY" : "STOP";
        String identity = app.take == null || mic
            ? "BUILT-IN MIC"
            : (app.channels == 2 ? "STEREO  " : "TAKE  ") + app.library.name(app.take);
        float header = h * .15f, divider = h * .21f;
        label(c, identity, margin, header, 11 * u, SECONDARY, w * .73f, true);
        paint.setTypeface(app.medium);
        paint.setTextSize(11 * u);
        float stateWidth = paint.measureText(state), sx = right - stateWidth;
        label(c, state, sx, header, 11 * u, INK, stateWidth + 1, true);
        paint.setColor(INK);
        if (rec || mic)
            c.drawCircle(sx - 8 * u, header - 4 * u, 3 * u, paint);
        else
            c.drawRect(sx - 11 * u, header - 7 * u, sx - 5 * u, header - u, paint);
        paint.setColor(GHOST);
        c.drawRect(margin, divider, right, divider + u, paint);
        int at = mic ? (rec ? app.mic.frames : 0) : position;
        String role, value, detail;
        if (app.compose.brush != null) {
            GainBrush b = app.compose.brush;
            role = "DETAIL EDIT";
            value = b.listen.name();
            detail =
                String.format(Locale.US, "%d strokes · %.1f ms step", b.strokes.size(), b.fft / 8 / 48.0);
        } else if (app.page == Controls.Page.SELECT && app.tool == SiftActivity.Tool.PARTIAL) {
            role = "TONAL PARTIALS";
            int n = app.trackedSelection() ? app.partials.tracks.size() : 0;
            value = n == 0 ? "TAP A RIDGE" : n + (n == 1 ? " PARTIAL" : " PARTIALS");
            detail = n == 0 ? (app.addPartials ? "Tap to add or remove" : "Tap to replace selection")
                            : String.format(Locale.US, "%d–%d Hz · %.2f s", app.partials.lowHz,
                                app.partials.highHz, (app.end - app.start) / (double) Wave.RATE);
        } else if (app.toolSettings) {
            role = "TOOL PARAMETERS";
            value = app.tool.name();
            detail = app.lowHz + "–" + app.highHz + " Hz";
        } else if (app.reviewing && !app.group.isEmpty()) {
            role = "GROUP REVIEW";
            value = app.group.size() + " ITEMS";
            detail = "Check items for export";
        } else
            switch (app.page) {
                case ARRANGE:
                    Arrangement a = app.compose.scene;
                    Arrangement.Clip clip = a == null ? null : a.current();
                    role = "ARRANGEMENT";
                    value = clip == null ? "NO CLIPS" : "CLIP " + (a.selected + 1) + "/" + a.clips.size();
                    detail = clip == null
                        ? "Select a sound, then Lift"
                        : String.format(Locale.US, "%.3f s · %+d %s · %+d dB", clip.at / (double) Wave.RATE,
                            clip.pitched ? clip.semis : clip.hz, clip.pitched ? "st" : "Hz", clip.gain);
                    break;
                case TAKES:
                    role = "LIBRARY";
                    value = app.savedTakes.length + (app.savedTakes.length == 1 ? " TAKE" : " TAKES");
                    detail = app.take == null ? "No recording yet"
                                              : app.take.getName().contains(" import ")
                            ? "Imported WAV"
                            : app.take.getName().endsWith(" canvas") ? "Extracted canvas" : "Saved recording";
                    if (app.takeBits > 0 && app.take != null) detail += " · " + app.takeBits + "-bit";
                    break;
                case SELECT:
                    role = "SELECTION TOOL";
                    value = app.tool.name();
                    detail = app.end > app.start
                        ? SiftActivity.time(app.start) + " – " + SiftActivity.time(app.end)
                        : "Whole take";
                    if (app.selection != null)
                        detail = String.format(Locale.US, "%.2f–%.2f s  %.0f–%.0f Hz",
                            app.start / (double) Wave.RATE, app.end / (double) Wave.RATE,
                            SpectralRegion.hzForHeight(app.selection.low),
                            SpectralRegion.hzForHeight(app.selection.high));
                    else if (app.tool == SiftActivity.Tool.BRUSH || app.tool == SiftActivity.Tool.WAND)
                        detail = app.blend().name() + " · "
                            + (app.tool == SiftActivity.Tool.WAND && app.wandAuto
                                    ? "auto · " + app.wandSpread + " dB"
                                    : (app.tool == SiftActivity.Tool.WAND || app.brushGate)
                                        ? app.floorDb + " dB"
                                        : "gate off");
                    break;
                case EDIT:
                    role = app.history == null ? "EDIT"
                                               : (app.history.dirty() ? "DRAFT" : "SAVED") + " · "
                            + (app.history.cursor + 1) + "/" + app.history.revisions.size();
                    value = app.selectedLayer == 0 && app.history != null
                        ? app.revisionLabel.toUpperCase(Locale.US)
                        : Controls.LAYERS[app.selectedLayer].toUpperCase(Locale.US);
                    detail = app.clipboard == null
                        ? "Clipboard empty"
                        : TakeEditor.spectralClip(app.clipboard) ? "Spectral clip ready" : "Time clip ready";
                    break;
                case SIFT:
                    if (app.separating || app.eventGroup()) {
                        role = "EVENTS / BED";
                        value = Controls.LAYERS[app.selectedLayer].toUpperCase(Locale.US);
                        detail = app.eventSettingsReady() ? app.eventBed.items.size() + " events · amber"
                                                          : "Tap Events or Bed to separate";
                        break;
                    }
                    role = "MATCH GROUP";
                    value = app.group.isEmpty() ? "NO GROUP" : app.group.size() + " ITEMS";
                    detail = app.group.isEmpty()
                        ? (app.end > app.start ? "Example selected" : "Select an example")
                        : Math.max(0, app.group.size() - 1) + " matches + example";
                    if (app.result != null && (app.selectedLayer == 1 || app.selectedLayer == 2)) {
                        Learned model = app.result.models[app.selectedLayer - 1];
                        if (model != null)
                            detail = Controls.LAYERS[app.selectedLayer]
                                + (model.reviewed ? " · " + model.examples + " reviewed occurrences"
                                                  : " · evolving spectrum");
                    }
                    break;
                case EXPORT:
                    role = "WAV EXPORT";
                    int count = 0;
                    for (Occurrences.Item hit : app.group)
                        if (hit.included)
                            count++;
                    value = count > 0 ? count + (count == 1 ? " ITEM" : " ITEMS")
                                      : Controls.LAYERS[app.selectedLayer].toUpperCase(Locale.US);
                    detail = count > 0 ? "Projects · Documents/s3g SIFT"
                                       : app.end > app.start ? "Selection ready" : "Whole take";
                    break;
                default:
                    role = "SPECTROGRAM";
                    value = "FFT " + app.fftSize();
                    detail = String.format(Locale.US, "%.1f Hz/bin · %.1f ms/step",
                        Wave.RATE / (double) app.fftSize(),
                        app.displayOverlap.step(app.fftSize()) * 1000.0 / Wave.RATE);
            }
        float mid = w * .52f;
        label(c, mic ? "CAPTURE TIME" : "PLAYHEAD", margin, h * .325f, 10 * u, SECONDARY, mid - margin, true);
        label(c, role, mid, h * .325f, 10 * u, SECONDARY, right - mid, true);
        float digitScale = Math.min((mid - margin - 15 * u) / 106, h * .25f / 31);
        digitalTime(c, at, margin + u, h * .37f, digitScale);
        label(c, value, mid, h * .55f, 23 * u, INK, right - mid, true);
        String left =
            mic ? (rec ? "48 kHz · 24-bit WAV" : "2 s pre-roll") : "OF  " + SiftActivity.time(app.timeline());
        label(c, left, margin, h * .735f, 11 * u, SECONDARY, mid - margin, false);
        label(c, detail, mid, h * .72f, 11 * u, INK, right - mid, false);
        float y = h * .80f;
        paint.setColor(GHOST);
        c.drawRect(margin, y, right, y + u, paint);
        float peak = app.meterPeak();
        double db = peak > 0 ? 20 * Math.log10(peak / 32768.0) : -100;
        int lit = (int) Math.round(28 * Math.max(0, Math.min(1, (db + 60) / 60)));
        String meter = mic ? "IN" : app.playing() ? "OUT" : "SRC";
        label(c, meter, margin, h * .925f, 10 * u, INK, 28 * u, true);
        float x = margin + 29 * u, limit = mid - 55 * u, step = (limit - x) / 28;
        for (int i = 0; i < 28; i++) {
            paint.setColor(i < lit ? INK : GHOST);
            c.drawRect(x + i * step, h * .86f, x + (i + 1) * step - u, h * .934f, paint);
        }
        label(c, peak == 0 ? "−∞ dB" : Math.round(db) + " dB", limit + 5 * u, h * .925f, 10 * u, INK, 45 * u,
            false);
        String status = !app.task.isEmpty()
            ? app.task
            : app.busy() ? "Analyzing " + app.progress() + "%"
                         : mic ? (app.mic.ready ? app.mic.input : "Opening microphone") : app.status;
        if (app.page == Controls.Page.SETUP && !app.busy() && app.task.isEmpty())
            status = app.levelReadout();
        label(c, status, mid, h * .925f, 10 * u, SECONDARY, right - mid, false);
        String summary =
            state + ", " + SiftActivity.time(at) + ", " + role + ", " + value + ", " + detail + ", " + status;
        if (!summary.contentEquals(getContentDescription() == null ? "" : getContentDescription()))
            setContentDescription(summary);
    }
}
