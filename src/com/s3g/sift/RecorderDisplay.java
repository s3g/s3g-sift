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
    private String scope() {
        if (app.end <= app.start) return "Whole take";
        return String.format(Locale.US, "%s · %.2f s", app.selection == null ? "Time" : "Spectral",
            (app.end - app.start) / (double) Wave.RATE);
    }
    private String checked() {
        return app.includedCount() + " of " + app.group.size() + " checked";
    }
    private void compact(Canvas c, float w, float h) {
        float u = Math.min(h / 34f, w / 420f);
        float size = 14 * u, pad = 10 * u, baseline = h / 2 + size * .35f;
        String layer = Controls.LAYERS[app.selectedLayer];
        String left = app.take == null ? "No take" : layer;
        String right = "";
        boolean mic = app.mic != null, rec = mic && app.mic.recording();
        TaskGroup group = app.activeGroup();
        if (app.reviewing) {
            left = checked();
            right = app.eventGroup() ? "Event review" : "Match review";
        } else if (app.workPanel != SiftActivity.WorkPanel.NONE) {
            left = app.workPanel == SiftActivity.WorkPanel.BRUSH ? "Gain brush" :
                app.workPanel == SiftActivity.WorkPanel.EDGES ? "Trim / Fade" : app.workPanel.name();
            right = scope();
            if (app.compose.brush != null)
                right = app.compose.brush.strokes.size() + " strokes · " + app.compose.brush.listen.name();
        } else if (group != null) {
            switch (group.page) {
                case SELECT:
                    left = app.tool.name() + " · " + scope();
                    if (app.tool == SiftActivity.Tool.PARTIAL && app.trackedSelection())
                        right = app.partials.tracks.size() + " partials";
                    else if (app.selection != null)
                        right = String.format(Locale.US, "%.0f–%.0f Hz",
                            SpectralRegion.hzForHeight(app.selection.low) * app.captureRate / Wave.RATE,
                            SpectralRegion.hzForHeight(app.selection.high) * app.captureRate / Wave.RATE);
                    else if (app.tool == SiftActivity.Tool.BRUSH || app.tool == SiftActivity.Tool.WAND)
                        right = app.blend().name();
                    break;
                case EDIT:
                    left = layer + " · " + scope();
                    right = app.history == null ? "" : (app.history.dirty() ? "Draft" : "Saved") + " · rev " +
                        (app.history.cursor + 1);
                    break;
                case SIFT:
                    if (group == TaskGroup.REPEATS) {
                        left = app.group.isEmpty() ? (app.end > app.start ? "Example · " + scope() : "Select an example")
                            : checked();
                        right = app.eventGroup() ? "Events" : app.take == null ? "" : app.library.name(app.take);
                    } else if (group == TaskGroup.LEARN) {
                        left = "Listening · " + layer;
                        right = app.end > app.start ? scope() : "Select an example";
                        if (app.result != null && (app.selectedLayer == 1 || app.selectedLayer == 2)) {
                            Learned model = app.result.models[app.selectedLayer - 1];
                            if (model != null) right = model.examples + " examples";
                        }
                    } else {
                        left = "Events / bed · " + layer;
                        right = app.eventSettingsReady() ? app.eventBed.items.size() + " events" : "Choose Events or Bed";
                    }
                    break;
                case ARRANGE:
                    Arrangement scene = app.compose.scene;
                    Arrangement.Clip clip = scene == null ? null : scene.current();
                    left = clip == null ? "No clip selected" : "Clip " + (scene.selected + 1) + " of " + scene.clips.size();
                    right = clip == null ? "" : String.format(Locale.US, "%.2f s · %+d %s · %+d dB",
                        clip.at / (double) Wave.RATE, clip.pitched ? clip.semis : clip.hz,
                        clip.pitched ? "st" : "Hz", clip.gain);
                    break;
                case EXPORT:
                    left = group == TaskGroup.BATCH ? checked() + " · " + (app.eventGroup() ? "Events" : layer)
                        : group == TaskGroup.MIX ? "Arrangement mix" : layer + " · " + scope();
                    right = app.wavRate() / 1000 + " kHz · WAV";
                    break;
                case SETUP:
                    if (group == TaskGroup.SPECTRUM) {
                        left = "FFT " + app.fftSize() + " · " + app.displayOverlap.label;
                        right = String.format(Locale.US, "%.1f Hz/bin · %.1f ms/step",
                            app.captureRate / (double) app.fftSize(), app.displayOverlap.step(app.fftSize()) * 1000.0 / Wave.RATE);
                    } else if (group == TaskGroup.FILES) {
                        left = app.folderLinked() ? "Library linked" : "Choose a library";
                        right = (app.sharingUsb() ? "USB on" : "USB off") + " · " + (app.sharingWifi() ? "WiFi on" : "WiFi off");
                    } else {
                        left = app.rawMic ? "Built-in mic · raw" : "Built-in mic";
                        right = app.levelReadout();
                    }
                    break;
                default: break;
            }
        }
        if (app.take == null && app.page != Controls.Page.SETUP) {
            left = "No take";
            right = "Record or open a WAV";
        }
        if (!app.task.isEmpty() || app.busy())
            left = app.task.isEmpty() ? "Analyzing " + app.progress() + "%" : app.task;
        if (mic) {
            float peak = app.meterPeak();
            right = (rec ? "● REC" : "● ARMED") + " · IN " + Wave.dbfs(peak) + " dB";
        }
        paint.setColor(GLASS);
        c.drawRect(0, 0, w, h, paint);
        paint.setTextSize(size * .88f);
        paint.setTypeface(app.mono);
        float rightWidth = Math.min(w * .47f, paint.measureText(right));
        label(c, left, pad, baseline, size, INK, w - 3 * pad - rightWidth, true);
        label(c, right, w - pad - rightWidth, baseline, size * .88f, mic ? 0xff653423 : SECONDARY, rightWidth + 1, false);
        String description = left + ", " + right;
        if (!description.equals(getContentDescription())) setContentDescription(description);
    }
    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0)
            return;
        if (app.page != Controls.Page.TAKES) {
            compact(c, w, h);
            return;
        }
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
        String role = "LIBRARY";
        String value = app.savedTakes.length + (app.savedTakes.length == 1 ? " TAKE" : " TAKES");
        String detail = app.take == null ? "No recording yet" : app.take.getName().contains(" import ")
            ? "Imported WAV" : app.take.getName().endsWith(" canvas") ? "Extracted canvas" : "Saved recording";
        if (app.take != null && app.takeBits > 0) detail += " · " + app.takeBits + "-bit";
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
        label(c, status, mid, h * .925f, 10 * u, SECONDARY, right - mid, false);
        String summary =
            state + ", " + SiftActivity.time(at) + ", " + role + ", " + value + ", " + detail + ", " + status;
        if (!summary.contentEquals(getContentDescription() == null ? "" : getContentDescription()))
            setContentDescription(summary);
    }
}
