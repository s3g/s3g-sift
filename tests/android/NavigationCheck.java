package com.s3g.sift;

import android.app.*;
import android.content.Intent;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.*;

/** Runs only in the isolated hardware-test APK. Audio fixtures are synthetic except for the optional microphone check. */
public final class NavigationCheck extends Instrumentation {
    private SiftActivity app;
    private Controls panel;
    private Presentation lower;
    private Rect backBounds;
    private static void check(boolean condition, String what) {
        if (!condition)
            throw new AssertionError(what);
    }
    private boolean popupLayoutOnly, navigationOnly, gpuOnly, lensOnly, wifiOnly, toneOnly, placementOnly, depthOnly, compositionOnly, stereoOnly;
    public void onCreate(Bundle args) {
        popupLayoutOnly = args != null && "true".equals(args.getString("popupLayout"));
        navigationOnly = args != null && "true".equals(args.getString("navigation"));
        stereoOnly = args != null && "true".equals(args.getString("stereoField"));
        compositionOnly = args != null && "true".equals(args.getString("composition"));
        depthOnly = args != null && "true".equals(args.getString("depth"));
        placementOnly = args != null && "true".equals(args.getString("placement"));
        toneOnly = args != null && "true".equals(args.getString("tone"));
        lensOnly = args != null && "true".equals(args.getString("lens"));
        wifiOnly = args != null && "true".equals(args.getString("wifi"));
        gpuOnly = args != null && "true".equals(args.getString("gpu"));
        super.onCreate(args);
        start();
    }
    private void main(Runnable run) {
        final Throwable[] failure = {null};
        runOnMainSync(() -> {
            try {
                run.run();
            } catch (Throwable e) {
                failure[0] = e;
            }
        });
        waitForIdleSync();
        if (failure[0] != null)
            throw new AssertionError(failure[0]);
    }
    private void ready() {
        for (int i = 0; i < 300; i++) {
            final boolean[] ok = {false};
            main(() -> ok[0] = app.ready());
            if (ok[0])
                return;
            SystemClock.sleep(40);
        }
        throw new AssertionError(app.status);
    }
    private Object field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }
    private View find(View v, String name) {
        if (!v.isShown())
            return null;
        if (v.getContentDescription() != null && name.equalsIgnoreCase(v.getContentDescription().toString()))
            return v;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), name);
                if (found != null)
                    return found;
            }
        }
        return null;
    }
    private View key(String name) {
        View v = find(panel, name);
        check(v != null, "Missing " + name + " on " + app.page);
        return v;
    }
    private Rect rect(View v) {
        int[] a = new int[2], b = new int[2];
        v.getLocationInWindow(a);
        panel.getLocationInWindow(b);
        int x = a[0] - b[0], y = a[1] - b[1];
        return new Rect(x, y, x + v.getWidth(), y + v.getHeight());
    }
    private void tap(View v, int x, int y) {
        long now = SystemClock.uptimeMillis();
        for (int a : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent e = MotionEvent.obtain(now, now + (a == 0 ? 0 : 40), a, x, y, 0);
            e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            v.dispatchTouchEvent(e);
            e.recycle();
        }
    }
    private void checkBackPosition() {
        Rect current = rect(key("Back")), play = rect(key("Play")), scrub = rect(key("Playback position"));
        check(current.left == play.left && current.bottom < play.top && current.right < scrub.left
                && Math.abs(current.centerY() - scrub.centerY()) < current.height() / 8,
            "Back sits above Play to the left of the scrub bar");
        if (backBounds == null) backBounds = current;
        else check(current.equals(backBounds), "Back moved from " + backBounds + " to " + current);
    }
    private void press(String name) {
        main(() -> {
            if (find(panel, "Back") != null) checkBackPosition();
            View b = key(name);
            check(b.isEnabled(), name + " disabled");
            Rect r = rect(b);
            tap(panel, r.centerX(), r.centerY());
        });
    }
    private void fieldTap(double t, double hz) throws Exception {
        SpectrumViewRange view = (SpectrumViewRange) field(app.field, "view");
        RectF p = app.field.plot;
        int x = (int) (p.left + p.width() * view.timeFraction(t * Wave.RATE));
        int y = (int) (p.bottom - p.height() * view.bandFraction(SpectralRegion.heightForHz(hz)));
        main(() -> tap(app.field, x, y));
        ready();
    }
    private void assertFits(View v) {
        if (!v.isShown())
            return;
        if (v instanceof ScrollView)
            throw new AssertionError("Scrolling console");
        if (v instanceof Button || v instanceof SeekBar) {
            Rect r = rect(v);
            check(r.width() > 0 && r.height() > 0 && r.left >= 0 && r.right <= panel.getWidth() && r.top >= 0
                    && r.bottom <= panel.getHeight(),
                "Clipped " + v.getContentDescription() + " " + r + " inside " + panel.getWidth() + "x"
                    + panel.getHeight());
        }
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++)
                assertFits(group.getChildAt(i));
        }
    }
    private Bitmap capture(Window window) throws Exception {
        View decor = window.getDecorView();
        Bitmap b = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
        CountDownLatch latch = new CountDownLatch(1);
        int[] status = {-1};
        PixelCopy.request(window, b, n -> {
            status[0] = n;
            latch.countDown();
        }, new Handler(Looper.getMainLooper()));
        check(latch.await(4, TimeUnit.SECONDS) && status[0] == PixelCopy.SUCCESS, "screen capture");
        return b;
    }
    private void screenshot(String name, Window window) throws Exception {
        Bitmap b = capture(window);
        try (OutputStream f = new FileOutputStream(new File(app.getFilesDir(), name + ".png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, f);
        }
    }
    private void checkAbout(Rect footer) throws Exception {
        press("Files");
        press("About");
        check(key("Back").isShown() && footer.equals(rect(key("Play"))), "About and stationary transport");
        main(() -> {
            assertFits(panel);
            for (String line : new String[] {app.versionLabel(), "AudioRecord", "short-time Fourier",
                     "subsequence DTW", "phase-vocoder", "SIL Open Font License"}) {
                ArrayList<View> hits = new ArrayList<>();
                panel.findViewsWithText(hits, line, View.FIND_VIEWS_WITH_TEXT);
                boolean shown = false;
                for (View hit : hits)
                    if (hit.isShown() && hit instanceof TextView) {
                        TextView text = (TextView) hit;
                        android.text.Layout layout = text.getLayout();
                        shown = layout != null
                            && layout.getLineEnd(layout.getLineCount() - 1) == text.length()
                            && layout.getHeight() <= text.getHeight();
                        if (shown)
                            break;
                    }
                check(shown, "Readable About entry " + line);
            }
        });
        screenshot("sift-about", lower.getWindow());
        press("Back");
        main(() -> key("About").requestFocusFromTouch());
        arrows(KeyEvent.KEYCODE_BUTTON_A);
        check(app.aboutOpen && key("Back").hasFocus(), "Controller opens About");
        arrows(KeyEvent.KEYCODE_BUTTON_B);
        check(!app.aboutOpen && key("About").hasFocus(), "Controller returns to About opener");
        press("About");
        press("SELECT");
        press("SETUP");
        check(!app.aboutOpen && key("About").isShown(), "Tab navigation exits About");
    }
    private void checkBackLabel() throws Exception {
        Bitmap image = capture(lower.getWindow());
        Rect r = rect(key("Back"));
        int[] offset = new int[2];
        panel.getLocationInWindow(offset);
        r.offset(offset[0], offset[1]);
        int face = image.getPixel(r.left + r.width() / 8, r.centerY());
        check(Color.green(face) > Color.red(face) && Color.blue(face) > Color.red(face),
            "Back has a distinct cool face");
        int text = ((TextView) key("Back")).getCurrentTextColor();
        check((Color.luminance(text) + .05) / (Color.luminance(face) + .05) >= 4.5, "Back text contrast");
        r.inset(r.width() / 4, r.height() / 4);
        int bright = 0;
        for (int y = r.top; y < r.bottom; y++)
            for (int x = r.left; x < r.right; x++)
                if (Color.luminance(image.getPixel(x, y)) > .58)
                    bright++;
        check(bright > 20, "Back label must render light text on its dark face");
    }
    private void longPressTab(String name) {
        long down = SystemClock.uptimeMillis();
        Rect button = rect(key(name));
        for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            main(() -> {
                MotionEvent e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    button.centerX(), button.centerY(), 0);
                e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                panel.dispatchTouchEvent(e);
                e.recycle();
            });
            if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 140);
        }
        check(app.parameterDialog != null, "Holding " + name + " opens its tasks");
    }
    private void arrows(int k) {
        main(() -> {
            app.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, k));
            app.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, k));
        });
    }
    private void open(File dir) throws Exception {
        java.lang.reflect.Method m = SiftActivity.class.getDeclaredMethod("openTake", File.class);
        m.setAccessible(true);
        main(() -> {
            try {
                m.invoke(app, dir);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        ready();
    }
    private ListView channelList(View view) {
        if (view instanceof ListView)
            return (ListView) view;
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) {
                ListView list = channelList(g.getChildAt(i));
                if (list != null)
                    return list;
            }
        }
        return null;
    }
    private SiftFolder qaFolder;
    private String qaPath;
    private void pickerClick(String text) {
        for (int attempt = 0; attempt < 80; attempt++) {
            android.view.accessibility.AccessibilityNodeInfo root = getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                for (android.view.accessibility.AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(text))
                    if (node.isEnabled() && node.isClickable() && node.getText() != null
                        && text.equalsIgnoreCase(node.getText().toString())
                        && node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) return;
            }
            SystemClock.sleep(120);
        }
        throw new AssertionError("Folder picker " + text);
    }
    private void connectQaFolder() throws Exception {
        String documents = "Documents/SIFT-QA-" + UUID.randomUUID() + "/Documents";
        qaPath = documents + "/s3g SIFT";
        try (InputStream out = new ParcelFileDescriptor.AutoCloseInputStream(getUiAutomation()
                 .executeShellCommand("mkdir -p /sdcard/" + documents))) {
            while (out.read() != -1) {}
        }
        android.net.Uri initial = android.provider.DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents", "primary:" + documents);
        main(() -> app.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, initial), SiftFolder.CHOOSE));
        pickerClick("Use this folder");
        pickerClick("Allow");
        for (int i = 0; i < 100; i++) {
            boolean[] ok = {false};
            main(() -> ok[0] = app.folderLinked() && app.task.isEmpty());
            if (ok[0]) {
                android.net.Uri tree = android.net.Uri.parse(app.getPreferences(0).getString("sharedTree", ""));
                if (("primary:" + documents).equals(android.provider.DocumentsContract.getTreeDocumentId(tree))) {
                    SiftFolder candidate = new SiftFolder(app,tree);
                    check(android.provider.DocumentsContract.getDocumentId(candidate.root).equals("primary:" + qaPath),
                        "Test confined to disposable library");
                    qaFolder = candidate;
                    return;
                }
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Folder link failed: " + app.status);
    }
    private void checkEventBed(File take) throws Exception {
        press("SIFT");
        press("Events / bed");
        main(() -> assertFits(panel));
        main(() -> {
            app.eventSensitivity = EventBed.DEFAULT_SENSITIVITY;
            app.refresh();
            key("Sensitivity").requestFocusFromTouch();
        });
        arrows(KeyEvent.KEYCODE_DPAD_RIGHT);
        check(app.eventSensitivity == 51, "Sensitivity slider via controller");
        press("Events");
        ready();
        check(app.selectedLayer == EventBed.EVENTS && app.eventBed.items.size() == 4,
            "Four event ranges on the fixture");
        press("Original");
        check(app.selectedLayer == 0 && app.playing(), "One-touch original audition");
        press("Bed");
        press("Pause");
        press("Review events");
        Occurrences.Item skipped = app.group.get(0);
        press("✓ Event " + SiftActivity.time(skipped.start));
        press("Back");
        press("Bed");
        press("Pause");
        String folder = "QA-events-" + UUID.randomUUID();
        for (boolean bed : new boolean[] {false, true}) {
            press(bed ? "Export bed" : "Export events");
            main(() -> {
                ((EditText) control("Project folder")).setText(folder);
                ((EditText) control("Item group prefix")).setText(bed ? "bed" : "event");
            });
            popupPress("Export");
            ready();
        }
        List<SiftFolder.Entry> files = qaFolder.wavs();
        int found = 0;
        for (SiftFolder.Entry entry : files) {
            String prefix = "Projects/" + folder + "/";
            if (!entry.path.startsWith(prefix)) continue;
            boolean bed = found == 0;
            String name = entry.path.substring(prefix.length());
            check(name.equals(bed ? "bed-001.wav" : String.format(Locale.US, "event-%03d.wav", found)),
                "Sequential name " + name);
            Occurrences.Item item = bed ? null : app.group.get(found);
            ByteArrayOutputStream expected = new ByteArrayOutputStream(), got = new ByteArrayOutputStream();
            Wave.export(app.eventBed.audio(bed ? EventBed.BED : EventBed.EVENTS),
                bed ? 0 : item.start, bed ? app.frames : item.end, expected);
            try (InputStream in = app.getContentResolver().openInputStream(entry.uri)) {
                byte[] block = new byte[8192];
                for (int n; (n = in.read(block)) != -1;) got.write(block, 0, n);
            }
            check(Arrays.equals(expected.toByteArray(), got.toByteArray()), "Exported " + name);
            found++;
        }
        check(found == 4, "Bed and three included events under Documents");
        press("TAKES");
        press("Browse");
        browserPress("Folder WAVs");
        main(() -> ((EditText) find(app.browser.dialog.getWindow().getDecorView(), "Search takes"))
            .setText(folder + "/event-001"));
        ListView list = (ListView) find(app.browser.dialog.getWindow().getDecorView(), "Take list");
        for (int i = 0; i < 80 && list.getCount() == 0; i++) SystemClock.sleep(100);
        check(list.getCount() == 1, "Recursive folder search");
        browserPress("Open");
        ready();
        check(app.frames == appLength(files, folder + "/event-001.wav"), "Open exported event from browser");
        open(take);
        check(app.eventBed != null && app.eventSensitivity == 51, "Working revision reopens split");
    }
    private int appLength(List<SiftFolder.Entry> files, String suffix) throws IOException {
        for (SiftFolder.Entry entry : files)
            if (entry.path.endsWith(suffix))
                try (InputStream in = app.getContentResolver().openInputStream(entry.uri)) {
                    return new WavImport(in).outputFrames;
                }
        throw new AssertionError("Missing exported WAV");
    }
    private void checkImport() throws Exception {
        android.content.ContentResolver resolver = app.getContentResolver();
        android.content.ContentValues meta = new android.content.ContentValues();
        meta.put("_display_name", "SIFT stereo QA.wav");
        meta.put("mime_type", "audio/wav");
        android.net.Uri uri =
            resolver.insert(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, meta);
        check(uri != null, "Synthetic import document");
        try {
            try (OutputStream out = resolver.openOutputStream(uri)) {
                out.write(WavImportTest.stereo(44100, 24, false, 44100));
            }
            press("TAKES");
            android.content.IntentFilter filter =
                new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
            filter.addCategory(Intent.CATEGORY_OPENABLE);
            filter.addDataType("*/*");
            ActivityMonitor picker =
                addMonitor(filter, new ActivityResult(Activity.RESULT_OK, new Intent().setData(uri)), true);
            try {
                press("Open WAV");
                check(picker.getHits() == 1, "Open WAV opens the system picker");
            } finally {
                removeMonitor(picker);
            }
            boolean chosen = false;
            for (int i = 0; i < 100 && !chosen; i++) {
                boolean[] found = {false};
                main(() -> {
                    for (View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                        ListView list = channelList(root);
                        if (list != null && list.getCount() == 5) {
                            int pos = 0;
                            check("Linked stereo".equals(list.getAdapter().getItem(pos)),
                                "Stereo channel choices");
                            list.performItemClick(list.getChildAt(pos), pos, list.getItemIdAtPosition(pos));
                            found[0] = true;
                            break;
                        }
                    }
                });
                chosen = found[0];
                if (!chosen)
                    SystemClock.sleep(40);
            }
            check(chosen, "Channel selection dialog");
            ready();
            check(app.page == Controls.Page.SELECT && app.frames == 48000
                    && Takes.title(app.take).endsWith("LINKED"),
                "Imported named take");
            try (Wave.Reader input = new Wave.Reader(app.source())) {
                check(input.channels == 2, "Import retains stereo");
                float[] audio = new float[input.count * 2];
                input.interleaved(audio, input.count, 2);
                for (int i = 0; i < input.count; i++)
                    check(audio[i * 2] == 8192 && audio[i * 2 + 1] == -4096, "Imported L/R samples");
            }
            // Run the real AudioTrack silently while checking its channel configuration.
            Audition player = new Audition(app.source(), 0, app.frames, null, 2048, 0, (which, error) -> {});
            player.start();
            try {
                boolean stereo = false;
                for (int i = 0; i < 50 && !stereo; i++) {
                    synchronized (player) {
                        android.media.AudioTrack track = (android.media.AudioTrack) field(player, "track");
                        stereo = track != null && track.getChannelCount() == 2;
                    }
                    if (!stereo)
                        SystemClock.sleep(10);
                }
                check(stereo, "Android stereo playback track");
            } finally {
                player.halt();
                player.join(2000);
            }
        } finally {
            resolver.delete(uri, null, null);
        }
    }
    private Bitmap waitDetail() throws Exception {
        GpuSpectrum gpu = app.field.gpu;
        for (int i = 0; i < 400; i++) {
            if (gpu.failed) throw new AssertionError("Vulkan initialization or presentation failed");
            GpuSpectrum.Frame frame = gpu.presented;
            if (frame != null && frame.view == field(app.field, "view") && frame.image == field(app.field,"atlas")
                && frame.cutoff == app.similarity && frame.search == app.exactSearch && frame.lens == app.lens) {
                SystemClock.sleep(55);
                Bitmap[] b = {null};
                main(() -> b[0] = gpu.getBitmap());
                if (b[0] != null) return b[0];
            }
            SystemClock.sleep(20);
        }
        throw new AssertionError("Timed out waiting for the wgpu presentation");
    }
    // Measure the first upper-screen draw and the first draw with new detail.
    // Both paths start at a resolved full view of the same linked-stereo take.
    private long[] timeZoom(boolean vulkan) throws Exception {
        final FieldView field = app.field;
        long[] elapsed = {-1,-1}, start = new long[1], previous = new long[1];
        ViewTreeObserver.OnDrawListener firstDraw = () -> {
            if (elapsed[0] < 0) elapsed[0] = (SystemClock.elapsedRealtimeNanos() - start[0]) / 1000000;
        };
        java.lang.reflect.Field range = FieldView.class.getDeclaredField("view");
        java.lang.reflect.Field detail = FieldView.class.getDeclaredField("detail");
        range.setAccessible(true);
        detail.setAccessible(true);
        main(() -> {
            previous[0] = field.gpu.textureFrames;
            field.getViewTreeObserver().addOnDrawListener(firstDraw);
            start[0] = SystemClock.elapsedRealtimeNanos();
            field.fitSelection();
        });
        try {
            for (int i = 0; i < 1000; i++) {
                runOnMainSync(() -> {
                    try {
                        GpuSpectrum.Frame f = field.gpu.presented;
                        boolean ready = vulkan ? f != null && f.view == range.get(field)
                            && field.gpu.textureFrames > previous[0] : detail.get(field) != null;
                        if (ready && elapsed[0] >= 0)
                            elapsed[1] = (SystemClock.elapsedRealtimeNanos() - start[0]) / 1000000;
                    } catch (IllegalAccessException ex) { throw new AssertionError(ex); }
                });
                if (elapsed[1] >= 0) break;
                SystemClock.sleep(2);
            }
            GpuSpectrum.Frame front = field.gpu.presented;
            check(elapsed[1] >= 0, "Zoom timing, GPU=" + vulkan + ", first draw=" + elapsed[0]
                + ", texture updates=" + (field.gpu.textureFrames-previous[0]) + ", selected="
                + (app.end-app.start) + ", zoomed=" + field.zoomed() + ", current frame="
                + (front != null && front.view == range.get(field)));
        } finally { main(() -> field.getViewTreeObserver().removeOnDrawListener(firstDraw)); }
        return elapsed;
    }
    private String zoomComparison() throws Exception {
        StringBuilder result = new StringBuilder();
        for (boolean vulkan : new boolean[]{false,true}) {
            main(() -> {
                app.field.gpu.failed = !vulkan;
                app.field.resolutionChanged();
            });
            long[] first = new long[5], detailed = new long[first.length];
            for (int i = 0; i < first.length; i++) {
                main(() -> app.field.fullView());
                if (vulkan) waitDetail();
                else {
                    boolean ready = false;
                    for (int retry=0; retry<400; retry++) {
                        if (field(app.field,"detail") != null) { ready = true; break; }
                        SystemClock.sleep(20);
                    }
                    check(ready,"Canvas overview");
                }
                long[] latency = timeZoom(vulkan);
                first[i] = latency[0];
                detailed[i] = latency[1];
            }
            Arrays.sort(first);
            Arrays.sort(detailed);
            result.append(vulkan ? " wgpu " : " Canvas ").append(first[2]).append("/")
                .append(detailed[2]).append(" ms.");
        }
        return result.toString();
    }
    private String gpuChecks() throws Exception {
        File dir = new File(app.getFilesDir(), "gpu-qa");
        dir.mkdirs();
        File mono = new File(dir,"fixture.wav"), wav = new File(dir,"take.wav");
        EditorTest.fixture(mono);
        float[] samples = EditorTest.read(mono), stereo = new float[samples.length * 2];
        for (int i = 0; i < samples.length; i++) {
            stereo[i*2] = samples[i];
            stereo[i*2+1] = (short)-samples[i];
        }
        try (Wave.Writer w = new Wave.Writer(wav,2)) { w.put(stereo,samples.length); }
        File layers = new File(dir,"layers-" + UUID.randomUUID());
        layers.mkdir();
        Analysis.run(wav, layers, Takes.AUTO, new SpectralRegion[2], 8192, p -> {});
        Takes.publish(dir,layers);
        open(dir);
        main(() -> app.setDisplayOverlap(SpectrumViewRange.Overlap.SEVEN_EIGHTHS));
        Bitmap full = waitDetail();
        check(full.getHeight() > 180 && app.field.gpu.presented.image.bins == 4097, "plot resolution and FFT bins");
        main(() -> app.select(EditorTest.shape()));
        String timing = zoomComparison();
        Bitmap zoom = waitDetail();
        check(!zoom.sameAs(full), "Zoom changes the spectrum");
        int bright = 0;
        for (int y=0; y<zoom.getHeight(); y+=5)
            for (int x=0; x<zoom.getWidth(); x+=5)
                if (Color.green(zoom.getPixel(x,y)) > 100) bright++;
        check(bright > 25, "Anti-phase stereo chirp visible");
        main(() -> app.navigate(Controls.Page.SIFT));
        press("Find repeats"); press("Find all");
        ready();
        check(app.group.size() == 3, "Three lasso group items at 64%");
        Bitmap matches = waitDetail();
        main(() -> { assertFits(panel); key("Similarity cutoff").requestFocusFromTouch(); });
        arrows(KeyEvent.KEYCODE_DPAD_RIGHT);
        check(app.similarity > Occurrences.DEFAULT_SIMILARITY, "Slider responds to controller");
        main(() -> app.setSimilarity(100));
        Bitmap strict = waitDetail();
        check(!strict.sameAs(matches) && app.group.size() < 3, "Moving cutoff changes GPU pixels and reviewed group");
        main(() -> app.setSimilarity(64));
        check(app.group.size() == 3, "Restoring cutoff restores matches");
        waitDetail();
        screenshot("gpu-matches",app.getWindow());
        screenshot("gpu-cutoff",lower.getWindow());
        return "PASS Vulkan plot " + full.getWidth() + "x" + full.getHeight()
            + ", 4097 bins, linked anti-phase stereo, zoom, lasso, live cutoff and matching pixels. Median first draw / resolved zoom (5 runs):" + timing;
    }
    private void chooseRow(int i) {
        main(() -> {
            ListView list = (ListView) control("Choices");
            list.performItemClick(list.getChildAt(i), i, list.getItemIdAtPosition(i));
        });
    }
    private void verifyMixExport() throws Exception {
        connectQaFolder();
        ready();
        press("EXPORT"); press("Mix");
        press("Export mix");
        String folder = "Mix-" + UUID.randomUUID();
        main(() -> {
            ((EditText) control("Project folder")).setText(folder);
            ((EditText) control("Item group prefix")).setText("Scene");
        });
        popupPress("Export");
        ready();
        File expected = File.createTempFile("expected-", ".wav", app.getCacheDir());
        try {
            app.compose.scene.render(expected, 0, app.compose.scene.frames(), false, app.fftSize());
            for (SiftFolder.Entry e : qaFolder.wavs())
                if (e.path.equals("Projects/" + folder + "/Scene-001.wav")) {
                    try (InputStream in = app.getContentResolver().openInputStream(e.uri);
                         InputStream local = new FileInputStream(expected)) {
                        DataInputStream got = new DataInputStream(in);
                        byte[] a = new byte[8192], b = new byte[8192];
                        for (int n; (n = local.read(a)) != -1;) {
                            got.readFully(b, 0, n);
                            for (int i = 0; i < n; i++)
                                check(a[i] == b[i], "Exported mix payload");
                        }
                        check(got.read() == -1, "Exported mix duration");
                        return;
                    }
                }
            throw new AssertionError("Missing named mix export");
        } finally {
            expected.delete();
        }
    }
    private void openUltrasound() throws Exception {
        android.content.ContentResolver resolver = app.getContentResolver();
        android.content.ContentValues values = new android.content.ContentValues();
        values.put("_display_name", "SIFT ultrasonic test " + UUID.randomUUID() + ".wav");
        values.put("mime_type", "audio/wav");
        android.net.Uri uri =
            resolver.insert(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values);
        check(uri != null, "Create ultrasonic WAV fixture");
        try {
            try (OutputStream out = resolver.openOutputStream(uri)) {
                out.write(WavImportTest.ultrasound(384000, 48001));
            }
            main(() -> app.onNewIntent(new Intent(Intent.ACTION_VIEW, uri)));
            for (int i = 0; i < 150 && app.parameterDialog == null; i++)
                SystemClock.sleep(20);
            chooseRow(0);
            ready();
            check(app.captureRate == 384000 && app.frames == 48001, "Open real 384 kHz document");
            press("EXPORT");
            press("WAV 384 kHz");
            check(app.wavRate() == 48000, "Audible export rate");
            press("WAV 48 kHz");
            check(app.wavRate() == 384000, "Original export rate");
            open(app.take);
            check(app.captureRate == 384000, "Capture rate reopens");
        } finally {
            resolver.delete(uri, null, null);
        }
    }
    private String compositionChecks() throws Exception {
        File dir = new File(new File(app.getFilesDir(), "takes"), "composition-qa-" + UUID.randomUUID());
        check(dir.mkdirs(), "fixture");
        File wav = new File(dir, "take.wav");
        EditorTest.fixture(wav);
        File layers = new File(dir, "layers-" + UUID.randomUUID());
        check(layers.mkdir(), "layers");
        Analysis.run(wav, layers, Takes.AUTO, p -> {});
        Takes.publish(dir, layers);
        open(dir);
        main(() -> app.select(EditorTest.shape()));
        press("ARRANGE");
        press("Clips"); press("Lift");
        ready();
        press("Copy clip");
        press("Placement"); press("Start");
        setNumber("Clip start (ms)", 1600);
        popupPress("Apply");
        press("Pitch");
        chooseRow(1);
        setNumber("Transpose (semitones)", 7);
        popupPress("Apply");
        main(() -> {
            assertFits(panel);
            check(app.compose.scene.current().semis == 7 && app.compose.scene.current().at == 76800,
                "clip parameters");
        });
        press("Groups"); press("Solo");
        press("Loop");
        press("Play");
        ready();
        SystemClock.sleep(950);
        main(() -> check(app.playing(), "solo running past loop end"));
        press("Stop");
        press("Groups"); press("Solo");
        press("Loop");
        press("Undo");
        main(() -> check(app.compose.scene.current().semis == 0, "arrangement undo"));
        press("Redo");
        main(() -> check(app.compose.scene.current().semis == 7, "arrangement redo"));
        open(dir);
        check(app.compose.scene.clips.size() == 2 && app.compose.scene.current().semis == 7, "reopen");
        main(() -> app.select(EditorTest.shape()));
        press("SIFT");
        press("Find repeats"); press("Find all");
        ready();
        press("Review");
        int wanted = 0;
        for (Occurrences.Item item : app.group)
            if (item.included)
                wanted++;
        press("Send to Arrange");
        ready();
        check(app.compose.scene.clips.size() == 2 + wanted && app.compose.scene.current().group != 0,
            "review to arrangement");
        press("Groups"); press("Group");
        chooseRow(0);
        setNumber("Spacing (%)", 50);
        popupPress("Apply");
        press("Placement"); press("Feather");
        chooseRow(0);
        setNumber("Clip time feather (ms)", 13);
        popupPress("Apply");
        ready();
        check(app.compose.scene.feathers(app.compose.scene.current())[0] == 13, "Editable clip feather");
        screenshot("arrangement", lower.getWindow());
        verifyMixExport();
        main(() -> app.select(0, Wave.RATE * 2));
        press("EDIT");
        press("Shape"); press("Gain brush");
        press("FFT " + app.compose.brush.fft);
        chooseRow(0);
        fieldTap(.86, 1450);
        main(() -> {
            assertFits(panel);
            check(
                app.compose.brush.fft == 512 && app.compose.brush.strokes.size() == 1, "dense brush stroke");
        });
        press("REMOVED");
        press("Loop");
        press("Play");
        ready();
        main(() -> check(app.playing(), "removed audition"));
        press("EDITED");
        ready();
        main(() -> check(app.playing(), "edited audition after comparison"));
        press("Stop");
        screenshot("detail-brush", lower.getWindow());
        press("Apply brush");
        ready();
        check(!Arrays.equals(EditorTest.read(wav), EditorTest.read(app.source())), "brush affected audio");
        press("Undo");
        ready();
        check(Arrays.equals(EditorTest.read(wav), EditorTest.read(app.source()))
                && app.compose.scene.clips.size() == 2 + wanted,
            "gain undo and saved arrangement");
        press("SELECT");
        press("Mark"); press("Wand");
        press("Refine"); press("Params");
        press(app.selectionFFT == 0 ? "Take grid" : "Grid " + app.selectionFFT);
        chooseRow(1);
        press("Back");
        fieldTap(.91, 1460);
        check(app.selection != null && app.selection.cells != null && app.selection.cells.hop == 64,
            "on-device dense wand");
        File testWav = File.createTempFile("ultrasonic-", ".wav", app.getCacheDir());
        try {
            WavImportTest.ultrasonicRoundTrip(testWav);
        } finally {
            testWav.delete();
        }
        openUltrasound();
        cleanQa();
        return "PASS lift, copy, positioning, semitones, solo loop, edit history, reopen, match group and spacing, dense brush, comparison, Apply/Undo, fine-grid wand and ultrasonic WAV round-trip.";
    }
    private String stereoFieldChecks() throws Exception {
        File dir = new File(new File(app.getFilesDir(), "takes"), "stereo-qa-" + UUID.randomUUID());
        check(dir.mkdirs(), "Create stereo test take");
        File wav = new File(dir, "take.wav");
        EditorTest.fixture(wav);
        float[] mono = EditorTest.read(wav);
        File layers = new File(dir, "layers-" + UUID.randomUUID());
        check(layers.mkdir(), "Create stereo test layers");
        Analysis.run(wav, layers, Takes.AUTO, p -> {});
        Takes.publish(dir, layers);
        open(dir);
        press("EDIT");
        main(() -> { assertFits(panel); app.select(0, 0); });
        press("Process"); press("Stereo");
        main(() -> ((Spinner) control("Stereo recipe")).setSelection(StereoField.Recipe.CUSTOM.ordinal()));
        main(() -> {
            Button apply = (Button)control("Apply");
            check("APPLY".contentEquals(apply.getTransformationMethod().getTransformation(apply.getText(), apply)), "Uppercase command");
            View page = app.parameterDialog.getWindow().findViewById(android.R.id.content);
            View screen = app.getWindow().findViewById(android.R.id.content);
            check(page.getWidth() == screen.getWidth() && page.getHeight() == screen.getHeight(), "Stereo fills upper display");
            View p = control("High pan slider");
            while (p.getParent() instanceof View) {
                p = (View)p.getParent();
                if (p instanceof ScrollView) check(!p.canScrollVertically(1), "Custom stereo controls fit");
            }
        });
        setNumber("Width (%)", 85);
        setNumber("Low crossover (Hz)", 500);
        setNumber("High crossover (Hz)", 350);
        popupPress("Apply");
        main(() -> check(((EditText) control("High crossover (Hz)")).getError() != null, "Crossovers validated"));
        setNumber("High crossover (Hz)", 3000);
        setNumber("Low pan", -60);
        setNumber("Mid pan", 25);
        setNumber("High pan", 100);
        popupPress("Original");
        main(() -> check(app.playing(), "Dry audition"));
        popupPress("Preview");
        Audition player = (Audition) field(app, "player");
        boolean stereo = false;
        for (int i = 0; i < 120 && !stereo; i++) {
            synchronized (player) {
                android.media.AudioTrack track = (android.media.AudioTrack) field(player, "track");
                stereo = track != null && track.getChannelCount() == 2 && track.getPlaybackHeadPosition() > 0;
            }
            if (!stereo) SystemClock.sleep(10);
        }
        check(stereo, "Stereo preview playback clock");
        popupPress("Stop");
        main(() -> check(!app.playing(), "Stop preview"));
        popupPress("Back");
        main(() -> check(app.channels == 1 && app.working.equals(dir), "Back preserves mono audio"));
        press("Process"); press("Stereo");
        main(() -> ((Spinner) control("Stereo recipe")).setSelection(StereoField.Recipe.TILT.ordinal()));
        setNumber("Width (%)", 75);
        popupPress("Apply");
        ready();
        File rendered = app.source();
        try (Wave.Reader in = new Wave.Reader(rendered)) {
            check(in.channels == 2 && in.bits == 24 && in.count == mono.length, "24-bit stereo revision");
            float[] s = new float[2 * in.count];
            in.interleaved(s, in.count, 2);
            int spread = 0;
            for (int i = 0; i < in.count; i++) {
                check(Wave.code(s[2*i]) + Wave.code(s[2*i+1]) == 2 * Wave.code(mono[i]), "Exact fold-down");
                if (s[2*i] != s[2*i+1]) spread++;
            }
            check(spread > 4000, "Mono source spread across channels");
        }
        press("Undo"); ready();
        check(app.channels == 1 && app.source().equals(wav), "Undo restores mono");
        press("Redo"); ready();
        check(app.channels == 2 && rendered.equals(app.source()), "Redo restores stereo");
        open(dir);
        check(rendered.equals(app.source()) && app.channels == 2, "Reopen stereo revision");
        return "PASS stereo controls, crossover validation, Original and stereo AudioTrack preview, Stop, Back, 24-bit Apply, exact fold-down, Undo, Redo and reopen.";
    }
    private String navigationChecks() throws Exception {
        File take = new File(new File(app.getFilesDir(), "takes"), "navigation-" + UUID.randomUUID());
        check(take.mkdirs(), "Create navigation fixture");
        File wav = new File(take, "take.wav");
        EditorTest.fixture(wav);
        File layers = new File(take, "layers-" + UUID.randomUUID());
        check(layers.mkdir(), "Create analysis");
        Analysis.run(wav, layers, Takes.AUTO, pct -> {});
        Takes.publish(take, layers);
        open(take);
        SpectralRegion seed = EditorTest.shape();
        main(() -> app.select(seed));
        press("TAKES");
        RecorderDisplay lcd = (RecorderDisplay) field(panel, "lcd");
        int large = lcd.getHeight();
        Rect transport = rect(key("Play"));
        screenshot("navigation-takes", lower.getWindow());
        for (Controls.Page page : Controls.Page.values()) {
            if (page == Controls.Page.TAKES) continue;
            press(page.name());
            for (TaskGroup group : TaskGroup.values()) {
                if (group.page != page) continue;
                press(group.label);
                main(() -> {
                    check(app.activeGroup() == group && key(group.label).isSelected(), "Group " + group);
                    check(find(panel, "Back") == null, "Back is hidden on task groups");
                    check(transport.equals(rect(key("Play"))) && lcd.getHeight() * 2 < large, "Compact LCD and fixed transport");
                    check(app.selection == seed, "Group navigation preserves the spectral example");
                    assertFits(panel);
                });
            }
        }
        press("SELECT"); press("Mark"); press("Brush"); press("Refine");
        press("Subtract");
        check(app.blend() == SpectralPaint.Blend.SUBTRACT && app.selection == seed, "Direct brush blend");
        press("Add");
        press("EDIT"); press("Process"); press("Transpose");
        main(() -> check(((Spinner) control("Processor")).getSelectedItemPosition() ==
            Transforms.Effect.TRANSPOSE.ordinal(), "Process opens selected parameters"));
        popupPress("Cancel");
        // Hold an inactive tab and cancel without leaving the current task.
        longPressTab("SIFT");
        popupPress("Cancel");
        check(app.activeGroup() == TaskGroup.PROCESS && app.selection == seed, "Cancel preserves page and example");
        longPressTab("EDIT");
        chooseRow(1);
        check(app.activeGroup() == TaskGroup.SHAPE && app.selection == seed, "Jump directly to Shape");
        press("Gain brush");
        screenshot("navigation-back", lower.getWindow());
        press("Back");
        check(app.activeGroup() == TaskGroup.SHAPE && key("Tone").isShown(), "Returns to Shape");
        press("SIFT"); press("Find repeats"); press("Find all"); ready();
        check(app.group.size() >= 2, "Matches found");
        press("Review");
        Occurrences.Item first = app.group.get(0);
        press("✓ " + (first.seed ? "Example " : "Match ") + SiftActivity.time(first.start));
        int count = app.includedCount();
        press("Export checked");
        check(app.activeGroup() == TaskGroup.BATCH && !first.included, "Checked selection reaches Batch");
        press("Review group"); press("Back");
        check(!first.included && app.includedCount() == count, "Review retains checked items");
        press("Export group");
        String folder = "Navigation-" + UUID.randomUUID();
        main(() -> {
            ((EditText) control("Project folder")).setText(folder);
            ((EditText) control("Item group prefix")).setText("Chirp");
        });
        popupPress("Export"); ready();
        int files = 0;
        for (SiftFolder.Entry entry : qaFolder.wavs()) {
            if (!entry.path.startsWith("Projects/" + folder + "/")) continue;
            check(entry.path.endsWith(String.format(Locale.US,"/Chirp-%03d.wav",++files)), "Batch filename");
        }
        check(files == count, "Only checked WAVs exported");
        press("SIFT");
        check(app.activeGroup() == TaskGroup.REPEATS && !first.included, "Find repeats state retained");
        screenshot("navigation-matches", lower.getWindow());
        main(() -> key("Learn A / B").requestFocusFromTouch());
        arrows(KeyEvent.KEYCODE_BUTTON_A);
        check(app.activeGroup() == TaskGroup.LEARN && key("Learn A").isShown(), "D-pad group activation");
        return "PASS all 18 task groups, compact LCD geometry, fixed transport, preserved selection and review, process preset, controller activation and checked WAVs on disk.";
    }
    private String placementChecks() throws Exception {
        File dir = new File(new File(app.getFilesDir(), "takes"), "placement-qa-" + UUID.randomUUID());
        check(dir.mkdirs(), "Create isolated edit fixture");
        File wav = new File(dir, "take.wav");
        EditorTest.fixture(wav);
        float[] original = EditorTest.read(wav);
        File layers = new File(dir, "layers-" + UUID.randomUUID());
        check(layers.mkdir(), "Create layers");
        Analysis.run(wav, layers, Takes.AUTO, p -> {});
        Takes.publish(dir,layers);
        open(dir);
        main(() -> { app.navigate(Controls.Page.EDIT); app.select(EditorTest.shape()); });
        press("Cut & place"); press("Cut"); ready();
        float[] cut = EditorTest.read(app.source());
        main(() -> app.select(0,0));
        press("Paste");
        main(() -> {
            assertFits(panel);
            check(app.placement.origin == EditorTest.FIRST && app.placement.mix, "Stored spectral origin");
        });
        press("Original"); press("Apply paste"); ready();
        check(Arrays.equals(original,EditorTest.read(app.source())), "Paste at original coordinates restores source");
        press("Undo"); ready();
        press("Paste");
        fieldTap(2.0,3100);
        int position=app.placement.at;
        check(Math.abs(position-2*Wave.RATE)<800 && app.placement.shiftHz>1000,"Touch sets both axes");
        press("Apply paste"); ready();
        float[] relocated=EditorTest.read(app.source());
        check(relocated.length==cut.length,"Spectral paste retains take duration");
        int changed=0;
        for(int i=0;i<cut.length;i++) {
            if(i<position || i>=position+EditorTest.D) check(relocated[i]==cut[i],"Scoped paste");
            else if(relocated[i]!=cut[i]) changed++;
        }
        check(changed>5000,"Shifted clip rendered at target");
        press("Undo"); ready();
        check(Arrays.equals(cut,EditorTest.read(app.source())),"Undo placement");
        press("Undo"); ready();
        main(() -> app.select(Wave.RATE, 3*Wave.RATE));
        press("Shape"); press("Trim/Fade");
        main(() -> { assertFits(panel); check(app.edges.from==Wave.RATE && app.edges.to==3*Wave.RATE,"Trim selection"); });
        press("Fades… 0 / 0 ms");
        setNumber("Fade in (ms)", 100);
        setNumber("Fade out (ms)", 201);
        popupPress("Cancel");
        check(app.edges.fadeIn == 0 && app.edges.fadeOut == 0, "Cancel discards both edits");
        main(() -> app.edgeFadeFrames(true, 4799));
        press("Fades… 100 / 0 ms");
        setNumber("Fade out (ms)", 3000);
        popupPress("Set fades");
        check(app.parameterDialog != null && app.edges.fadeOut == 0, "Out-of-range fade stays in the form");
        setNumber("Fade out (ms)", 200);
        popupPress("Set fades");
        check(app.edges.fadeIn == 4799 && app.edges.fadeOut == 9600, "Untouched handle stays sample-accurate");
        press("Fades… 100 / 200 ms");
        setNumber("Fade in (ms)", 101);
        setNumber("Fade out (ms)", 199);
        screenshot("navigation-fades", app.parameterDialog.getWindow());
        popupPress("Set fades");
        check(app.edges.fadeIn == 4848 && app.edges.fadeOut == 9552, "Both fades set together");
        press("Play");
        main(() -> check(app.playing(),"Audition fades"));
        press("Stop");
        press("Apply edges"); ready();
        float[] edited=EditorTest.read(app.source());
        check(edited.length==2*Wave.RATE && edited[0]==0 && edited[edited.length-1]==0,"Trim and fades");
        for (int i=Wave.RATE/4;i<Wave.RATE;i++) check(edited[i]==original[Wave.RATE+i],"Untouched trim interior");
        press("Undo"); ready();
        check(Arrays.equals(original,EditorTest.read(app.source())),"Undo trim and fades");
        press("Redo"); ready();
        check(Arrays.equals(edited,EditorTest.read(app.source())),"Redo trim and fades");
        return "PASS original and spectrogram-target paste, trim, dual fades, audition and undo/redo.";
    }
    private String toneChecks() throws Exception {
        File dir = new File(new File(app.getFilesDir(), "takes"), "tone-qa-" + UUID.randomUUID());
        check(dir.mkdirs(), "Isolated tone take");
        try {
            File wav = new File(dir, "take.wav");
            EditorTest.fixture(wav);
            float[] original = EditorTest.read(wav);
            File layers = new File(dir, "layers-" + UUID.randomUUID());
            check(layers.mkdir(), "Tone analysis folder");
            Analysis.run(wav, layers, Takes.AUTO, p -> {});
            Takes.publish(dir, layers);
            open(dir);
            press("SETUP"); press("Files");
            main(() -> {
                Rect usb = rect(key("Share USB")), wifi = rect(key("Share WiFi"));
                check(usb.top == wifi.top && usb.right <= wifi.left, "Adjacent abbreviated sharing controls");
            });
            press("EDIT");
            int first = app.frames / 5, last = app.frames * 4 / 5;
            main(() -> app.select(first, last));
            press("Shape"); press("Tone");
            main(() -> {
                assertFits(panel);
                check(!key("Apply tone").isEnabled(), "Neutral tone disables Apply");
                FieldView field = app.field;
                float x = field.plot.centerX(), y = field.plot.centerY();
                long now = SystemClock.uptimeMillis();
                for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP}) {
                    MotionEvent e = MotionEvent.obtain(now, now, action, action == MotionEvent.ACTION_DOWN ? x :
                        x-field.plot.width()/4, y, 0);
                    field.onTouchEvent(e);
                    e.recycle();
                }
                check(app.tone.settings.get(SpectralTone.Control.EXPOSURE) == -9, "Upper drag adjusts gain");
                check(app.start == first && app.end == last, "Drag retains time selection");
            });
            boolean displayed = false;
            for (int i=0; i<150 && !displayed; i++) {
                displayed = field(app.field,"toneImage") != null || field(app.field,"toneDetail") != null;
                if (!displayed) SystemClock.sleep(60);
            }
            check(displayed,"Graded spectrogram preview");
            press("Bypass");
            main(() -> check(!key("Apply tone").isEnabled(), "Bypass audition"));
            press("Bypass");
            press("Play");
            main(() -> check(app.playing(), "Live audition"));
            press("Brightness");
            main(() -> app.toneValue(4));
            press("Stop");
            press("Apply tone");
            ready();
            check(app.history.cursor == 1 && !app.working.equals(dir), "Single undoable revision");
            float[] edited = EditorTest.read(app.source());
            check(edited.length == original.length && !Arrays.equals(original, edited), "Audio changed");
            for (int i=0; i<original.length; i++)
                if (i<first || i>=last) check(original[i]==edited[i],"Samples outside the selection");
            press("Undo");
            ready();
            check(Arrays.equals(original, EditorTest.read(app.source())), "Undo restores source");
            press("Redo");
            ready();
            check(Arrays.equals(edited, EditorTest.read(app.source())), "Redo restores tone");
            return "PASS upper spectrogram gesture and preview, live audition, bypass, range edit, undo/redo and sharing labels.";
        } finally {
            main(() -> app.stopAudio());
        }
    }
    private String lensChecks() throws Exception {
        File dir = new File(new File(app.getFilesDir(),"takes"),"lens-qa-" + UUID.randomUUID());
        dir.mkdirs();
        File mono = new File(dir,"example.wav"), wav = new File(dir,"take.wav");
        EditorTest.fixture(mono);
        float[] samples = EditorTest.read(mono), stereo = new float[samples.length*2];
        for (int i=0;i<samples.length;i++) {
            double t=i/(double)Wave.RATE, phase=2*Math.PI*(355*t+4*t*t);
            stereo[i*2] = samples[i];
            stereo[i*2+1] = (short)(-samples[i] + 3900*Math.sin(phase) + 2350*Math.sin(2*phase));
        }
        try (Wave.Writer w = new Wave.Writer(wav,2)) { w.put(stereo,samples.length); }
        File layers = new File(dir,"layers-" + UUID.randomUUID());
        layers.mkdir();
        Analysis.run(wav,layers,Takes.AUTO,new SpectralRegion[2],4096,p -> {});
        Takes.publish(dir,layers);
        open(dir);
        main(() -> { app.navigate(Controls.Page.SELECT); app.select(EditorTest.shape()); });
        Bitmap level = waitDetail();
        press("View"); press("Stereo lens");
        press("Balance");
        Bitmap balance = waitDetail();
        press("Coherence");
        Bitmap coherence = waitDetail();
        check(!balance.sameAs(level) && !coherence.sameAs(balance),"Both stereo lenses render different GPU pixels");
        press("Balance");
        main(() -> app.changeLens(StereoLens.Mode.BALANCE,40,60));
        press("Focus selection");
        ready();
        check(app.selection != null && app.selection.cells != null,"Focused lasso produces FFT cells");
        main(() -> app.select(EditorTest.shape()));
        press("SIFT");
        press("Find repeats"); press("Find all");
        ready();
        check(app.group.size() >= 2,"Repeated chirps found");
        press("Spectral peel");
        main(() -> assertFits(panel));
        press("Play");
        main(() -> { key("Remainder").requestFocusFromTouch(); });
        arrows(KeyEvent.KEYCODE_DPAD_RIGHT);
        check(app.playing() && app.remainderDb == -59,"Live remainder fader");
        press("Stereo lens");
        check(app.playing(),"Lens can be adjusted during peel");
        main(() -> app.changeLens(StereoLens.Mode.BALANCE,35,65));
        press("Back");
        check(app.workPanel == SiftActivity.WorkPanel.PEEL && app.playing(),"Return to playing peel");
        main(() -> key("Peel similarity").requestFocusFromTouch());
        arrows(KeyEvent.KEYCODE_DPAD_RIGHT);
        check(app.similarity == 65 && app.playing(),"Live similarity");
        press("Pause");
        Peel expected = new Peel(app.group,app.lens,app.matchDb,app.remainderDb);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Wave.export(wav,0,samples.length,null,4096,bytes,p -> {},expected);
        screenshot("lens-peel-panel",lower.getWindow());
        screenshot("lens-peel-spectrum",app.getWindow());
        press("Apply mix");
        ready();
        check(Arrays.equals(bytes.toByteArray(),java.nio.file.Files.readAllBytes(app.source().toPath())),"Committed peel WAV");
        press("Undo"); ready();
        check(Arrays.equals(java.nio.file.Files.readAllBytes(wav.toPath()),
            java.nio.file.Files.readAllBytes(app.source().toPath())),"Undo restores source");
        press("SELECT"); press("Mark"); press("Partial"); press("Refine"); press("Tracks"); press("Family"); press("Back");
        fieldTap(2,371);
        check(app.trackedSelection() && app.partials.tracks.size() >= 2,"Harmonic family from touch");
        press("Refine"); press("Tracks");
        check(key("±35 cents").isEnabled(),"Family tolerance available");
        return "PASS Vulkan balance/coherence, focused lasso, live peel gain, lens and similarity during playback, committed WAV, undo and harmonic-family touch selection.";
    }
    private String wifiChecks() throws Exception {
        press("SETUP"); press("Files");
        press("Share WiFi");
        for(int i=0; i<100 && app.parameterDialog == null; i++) SystemClock.sleep(50);
        check(app.wifiShare != null && app.parameterDialog != null,"Wi-Fi session: " + app.status);
        File session = new File(app.getFilesDir(),"wifi-session");
        try {
            popupPress("Done");
            java.nio.file.Files.write(session.toPath(),(app.wifiShare.url()+"\n"+app.wifiShare.code).getBytes("UTF-8"));
            boolean complete = false;
            for(int i=0; i<240; i++) {
                for (SiftFolder.Entry e:qaFolder.files(false))
                    if (e.path.equals("Imports/transfer-complete.txt")) complete = true;
                if (complete) break;
                SystemClock.sleep(250);
            }
            check(complete,"Waiting for Wi-Fi round trip from Mac");
            press("Share WiFi");
            popupPress("Stop sharing");
            check(!app.sharingWifi(),"Stop ends session");
        } finally { session.delete(); }
        return "PASS paired Wi-Fi transfer and explicit stop";
    }
    private void partialChecks(File root) throws Exception {
        File parent = new File(root, "2099-01-01 00-00-01 partial QA");
        parent.mkdirs();
        File wav = new File(parent, "take.wav");
        int length = 2 * Wave.RATE;
        float[] source = new float[length * 2];
        for (int i = 0; i < length; i++) {
            double t = i / (double) Wave.RATE;
            short low = (short) (4200 * Math.sin(2 * Math.PI * 750 * t)),
                  high = (short) (2300 * Math.cos(2 * Math.PI * 1800 * t));
            source[2 * i] = (short) (low + high);
            source[2 * i + 1] = (short) (-low + high);
        }
        try (Wave.Writer out = new Wave.Writer(wav, 2)) {
            out.put(source, length);
        }
        open(parent);
        press("SELECT");
        press("Mark"); press("Partial");
        fieldTap(.8, 750);
        check(app.trackedSelection() && app.partials.tracks.size() == 1, "Tap a stereo partial");
        press("Refine"); press("Tracks");
        press("Add / remove");
        fieldTap(.8, 1800);
        check(app.trackedSelection() && app.partials.tracks.size() == 2, "Add a second partial");
        main(() -> assertFits(panel));
        fieldTap(.8, 1800);
        check(app.partials.tracks.size() == 1, "Remove the second partial");
        int start = app.start, count = app.end - start;
        press("Deselect");
        check(!app.trackedSelection(), "Clear the active partials");
        press("Recall tracks");
        ready();
        check(app.trackedSelection() && app.start == start, "Recall the saved group");
        int takeCount = Takes.list(root).length;
        press("Keep tones");
        ready();
        check(parent.equals(app.take) && app.history.dirty() && app.channels == 2, "Tones applied in place");
        float[] tones = new float[2 * count];
        try (Wave.Reader a = new Wave.Reader(app.source())) {
            a.seek(start);
            a.interleaved(tones, count, 2);
        }
        press("Undo");
        ready();
        press("SELECT");
        press("Mark"); press("Partial");
        press("Refine"); press("Tracks");
        press("Recall tracks");
        ready();
        press("Keep residue");
        ready();
        try (Wave.Reader b = new Wave.Reader(app.source())) {
            float[] rest = new float[tones.length];
            b.seek(start);
            b.interleaved(rest, count, 2);
            for (int i = 0; i < rest.length; i++)
                check(tones[i] + rest[i] == source[2 * start + i], "Tones and residue reconstruct excerpt");
        }
        press("Undo");
        ready();
        press("SELECT");
        press("Mark"); press("Partial");
        press("Refine"); press("Tracks");
        press("Recall tracks");
        ready();
        press("Bed -12 dB");
        setNumber("Background level (dB)", -17);
        popupPress("Apply");
        press("Foreground");
        ready();
        check(app.bedDb == -17 && app.take.equals(parent) && Wave.samples(app.source()) == length
                && Takes.list(root).length == takeCount,
            "Foreground edits a single take");
        press("Cut & place"); press("New canvas");
        ready();
        check(!parent.equals(app.take), "Independent copy remains explicit");
    }
    private void browserPress(String name) {
        main(() -> {
            View v = find(app.browser.dialog.getWindow().getDecorView(), name);
            check(v != null && v.isEnabled(), "Browser action " + name);
            v.performClick();
        });
    }
    private void browserChecks(File root) throws Exception {
        File current = app.take;
        press("TAKES");
        press("Browse");
        check(app.browser.dialog.isShowing(), "Upper-screen library opens");
        browserPress("Canvases");
        browserPress("Rename");
        SiftPopup editor = (SiftPopup) field(app.browser, "editor");
        main(() -> {
            ((EditText) find(editor.getWindow().getDecorView(), "Take name")).setText("Insect study");
            find(editor.getWindow().getDecorView(), "Save").performClick();
        });
        main(()
                 -> ((EditText) find(app.browser.dialog.getWindow().getDecorView(), "Search takes"))
                        .setText("insect study"));
        ListView list = (ListView) find(app.browser.dialog.getWindow().getDecorView(), "Take list");
        check(list.getCount() == 1, "Search renamed canvas");
        browserPress("Archive");
        check(list.getCount() == 0 && !Arrays.asList(app.library.active()).contains(current),
            "Hide archived take");
        browserPress("Archived");
        check(list.getCount() == 1, "Find archived take");
        browserPress("Restore");
        browserPress("All");
        browserPress("Close");
        check(app.browser == null && Arrays.asList(app.savedTakes).contains(current)
                && app.library.name(current).equals("Insect study"),
            "Restored take retains its name and audio");
        File silent = new File(root, "2025-01-01 00-00-00 silent QA");
        main(() -> app.library.rename(silent, "Silent browser QA"));
        press("Browse");
        browserPress("Sources");
        main(()
                 -> ((EditText) find(app.browser.dialog.getWindow().getDecorView(), "Search takes"))
                        .setText("Silent browser QA"));
        browserPress("Audition");
        check(current.equals(app.take), "Preview preserves current edit");
        browserPress("Stop");
        browserPress("Open");
        ready();
        check(silent.equals(app.take) && app.browser == null, "Explicitly open a different take");
    }
    private View control(String name) {
        View v = find(app.parameterDialog.getWindow().getDecorView(), name);
        check(v != null, "Dialog control " + name);
        return v;
    }
    private void setNumber(String name, int value) {
        main(() -> ((EditText) control(name)).setText(Integer.toString(value)));
    }
    private void popupPress(String label) {
        main(() -> control(label).performClick());
    }
    private void chooseEffect(Transforms.Effect effect) {
        main(() -> ((Spinner) control("Processor")).setSelection(effect.ordinal()));
    }
    private void processChecks(File take, SpectralRegion shape) throws Exception {
        open(take);
        main(() -> app.select(shape));
        press("EDIT");
        press("Cut & place"); press("Copy");
        ready();
        File copied = app.clipboard;
        check(copied != null, "Selected IR copied");
        int count = Takes.list(take.getParentFile()).length;
        String[] fields = {"Peak count", "Impulse (ms)", "Time factor (×)", "Semitones", "Half-life (ms)"};
        int[] values = {7, 157, 3, -11, 580};
        File dry = app.source();
        for (Transforms.Effect effect : Transforms.Effect.values()) {
            main(() -> app.select(shape));
            press("SIFT"); press("Learn A / B");
            if (effect == Transforms.Effect.RESYNTH)
                press("A");
            File source = app.audioFile();
            press("Process layer");
            chooseEffect(effect);
            int value = values[effect.ordinal()], tail = effect == Transforms.Effect.ACCUMULATE ? 1500 : 0;
            setNumber(fields[effect.ordinal()], value);
            if (effect == Transforms.Effect.CONVOLVE)
                main(() -> control("Use clipboard impulse").performClick());
            if (effect == Transforms.Effect.ACCUMULATE) {
                setNumber("Tail (ms)", 31000);
                popupPress("Apply to take");
                check(app.parameterDialog != null && !app.processJob, "Invalid tail stays editable");
                setNumber("Tail (ms)", tail);
                main(()
                         -> check(((SeekBar) control("Tail (ms) slider")).getProgress() == tail,
                             "Typed tail updates slider"));
                main(() -> {
                    Spinner picker = (Spinner) control("Processor");
                    TextView row =
                        (TextView) picker.getAdapter().getDropDownView(effect.ordinal(), null, picker);
                    check(
                        row.getTypeface().equals(app.mono) && row.getCurrentTextColor() == SiftActivity.TEXT,
                        "Processor menu uses the browser typeface and text color");
                });
                screenshot("process-accumulate", app.parameterDialog.getWindow());
            }
            popupPress("Apply to take");
            ready();
            check(app.page == Controls.Page.EDIT && app.take.equals(take) && app.history.dirty()
                    && Takes.list(take.getParentFile()).length == count,
                "Apply to same working take");
            File dir = app.getCacheDir(), excerpt = new File(dir, "excerpt.wav"),
                 expected = new File(dir, "effect.wav"), joined = new File(dir, "joined.wav");
            try (OutputStream out = new FileOutputStream(excerpt)) {
                Wave.export(source, shape.start, shape.end, shape, 2048, out);
            }
            Transforms.render(excerpt, expected, effect == Transforms.Effect.CONVOLVE ? copied : null, effect,
                value, 2048, tail, n -> {});
            TakeEditor.apply(dry, excerpt, expected, joined, shape.start, shape.end,
                effect == Transforms.Effect.ACCUMULATE || effect == Transforms.Effect.CONVOLVE, n -> {});
            check(Arrays.equals(EditorTest.read(joined), EditorTest.read(app.source())),
                "Mask, surrounding audio, layer, duration and IR");
            File revision = app.working;
            press("Undo");
            ready();
            check(app.source().equals(dry), "Undo effect");
            press("Redo");
            ready();
            check(revision.equals(app.working), "Redo exact revision");
            press("Undo");
            ready();
        }
        press("Redo");
        ready();
        press("Save work");
        screenshot("popup-save", app.parameterDialog.getWindow());
        popupPress("Revert…");
        main(() -> {
            ListView choices = (ListView) control("Choices");
            check(choices.getCount() == 2 && choices.getChildAt(1) != null, "Revert audio choices fit");
            app.parameterDialog.dispatchKeyEvent(
                new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B));
            app.parameterDialog.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_B));
        });
        check(app.parameterDialog == null && key("Save work").isEnabled(),
            "Controller closes nested window and returns to Edit");
        press("Save work");
        main(() -> {
            Button save = (Button) control("Save");
            check(save.getTypeface().equals(app.medium) && save.getCurrentTextColor() == SiftActivity.ACCENT,
                "Browser type and primary action color");
            save.requestFocusFromTouch();
            check(save.hasFocus(), "Save action accepts controller focus");
            app.parameterDialog.dispatchKeyEvent(
                new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A));
            app.parameterDialog.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A));
        });
        ready();
        check(!app.history.dirty() && app.history.revisions.size() > 1, "Save with history");
        press("Undo");
        ready();
        press("Save work");
        main(() -> {
            ListView options = (ListView) control("Choices");
            options.performItemClick(options.getChildAt(1), 1, options.getItemIdAtPosition(1));
        });
        popupPress("Save");
        ready();
        check(!app.history.dirty() && app.history.revisions.size() == 1 && !key("Redo").isEnabled(),
            "Clean save");
        press("Process"); press("Accumulate");
        chooseEffect(Transforms.Effect.EXPAND);
        setNumber("Time factor (×)", 8);
        main(() -> {
            control("Apply to take").performClick();
            key("Cancel render").performClick();
        });
        ready();
        check(app.take.equals(take) && app.history.revisions.size() == 1
                && Takes.list(take.getParentFile()).length == count,
            "Cancel leaves draft untouched");
    }
    private String captureDepth(boolean raw) throws Exception {
        File dir = new File(app.getCacheDir(), "depth-" + UUID.randomUUID());
        String[] failure = {null};
        Mic mic = new Mic(app, dir, false, raw, (saved, error) -> failure[0] = error);
        try {
            mic.start();
            long deadline = SystemClock.elapsedRealtime() + 4500;
            while (!mic.ready && mic.isAlive() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20);
            check(mic.ready, "Arm: " + failure[0]);
            SystemClock.sleep(250);
            mic.record();
            SystemClock.sleep(700);
            mic.finish();
            mic.join(3000);
            check(!mic.isAlive() && failure[0] == null, "Capture: " + failure[0]);
            try (Wave.Reader r = new Wave.Reader(new File(dir, "take.wav"))) {
                check(r.bits == 24 && r.channels == 1 && r.count > Wave.RATE / 2, "24-bit mono capture");
                float[] block = new float[2048];
                int fine = 0, active = 0;
                for (int n; (n = r.read(block, block.length)) > 0;)
                    for (int i = 0; i < n; i++) {
                        int code = Wave.code(block[i]);
                        if (code != 0) active++;
                        if ((code & 255) != 0) fine++;
                    }
                return mic.input + ", " + r.count + " frames, " + active + " nonzero, " + fine + " with low bits";
            }
        } finally {
            mic.finish();
            mic.join(3000);
            if (!mic.isAlive()) {
                File[] files = dir.listFiles();
                if (files != null) for (File f : files) f.delete();
                dir.delete();
            }
        }
    }
    private void cleanQa() {
        if (qaFolder != null
            && android.provider.DocumentsContract.getDocumentId(qaFolder.root).equals("primary:" + qaPath)) {
            qaFolder.discard(qaFolder.root);
            String parent = qaPath.substring(0, qaPath.lastIndexOf('/'));
            try (ParcelFileDescriptor ignored = getUiAutomation().executeShellCommand("rmdir /sdcard/"
                     + parent + " /sdcard/" + parent.substring(0, parent.lastIndexOf('/')))) {
            } catch (IOException ignored) {
            }
        }
    }
    private static void checkInk(ViewGroup root, View view, Bitmap image, String message) {
        int[] child = new int[2], parent = new int[2];
        view.getLocationInWindow(child);
        root.getLocationInWindow(parent);
        Rect box = new Rect(0, 0, view.getWidth(), view.getHeight());
        box.offset(child[0]-parent[0], child[1]-parent[1]);
        check(box.intersect(0, 0, image.getWidth(), image.getHeight()), message);
        int total = 0;
        for (int y=box.top+box.height()/5; y<box.bottom-box.height()/5; y++)
            for (int x=box.left; x<box.right; x++) if (Color.green(image.getPixel(x,y)) > 135) total++;
        check(total > 12, message);
    }

    // Attach the production widgets to a private display so Android runs its normal layout,
    // text scrolling and drawing passes without opening either of the performer's screens.
    private void popupLayout() throws Exception {
        android.content.Context target = getTargetContext();
        int width = SiftPopup.dp(target, 602), height = SiftPopup.dp(target, 400);
        android.media.ImageReader surface = android.media.ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        android.hardware.display.DisplayManager displays = target.getSystemService(android.hardware.display.DisplayManager.class);
        android.hardware.display.VirtualDisplay display = displays.createVirtualDisplay("SIFT popup check", width, height,
                target.getResources().getDisplayMetrics().densityDpi, surface.getSurface(),
                android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION |
                android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY);
        final Presentation[] preview = new Presentation[1];
        try {
            check(display != null, "Private test display");
            CountDownLatch drawn = new CountDownLatch(1);
            main(() -> {
                Presentation window = new Presentation(target, display.getDisplay());
                preview[0] = window;
                try {
                    Intent intent = new Intent().setClassName(target.getPackageName(), SiftActivity.class.getName());
                    android.content.pm.ActivityInfo info = target.getPackageManager().getActivityInfo(intent.getComponent(), 0);
                    SiftActivity owner = (SiftActivity) newActivity(SiftActivity.class, window.getContext(), new Binder(),
                            (Application) target.getApplicationContext(), intent, info, "Popup layout", null, null, null);
                    owner.setTheme(info.getThemeResource());
                    owner.mono = Typeface.createFromAsset(owner.getAssets(), "fonts/IBMPlexMono-Regular.ttf");
                    owner.medium = Typeface.createFromAsset(owner.getAssets(), "fonts/IBMPlexMono-Medium.ttf");
                    TimeEdges edges = new TimeEdges(Wave.RATE, 0, Wave.RATE);
                    edges.fadeIn = 101 * (Wave.RATE / 1000);
                    edges.fadeOut = 199 * (Wave.RATE / 1000);
                    SiftPopup dialog = EditDialogs.fadeDialog(owner, edges);
                    ViewGroup holder = dialog.findViewById(android.R.id.content);
                    View panel = holder.getChildAt(0);
                    holder.removeView(panel);
                    window.requestWindowFeature(Window.FEATURE_NO_TITLE);
                    window.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
                    window.setContentView(panel);
                    panel.getViewTreeObserver().addOnDrawListener(drawn::countDown);
                    window.show();
                    panel.requestFocusFromTouch();
                } catch (Exception e) { throw new AssertionError(e); }
            });
            check(drawn.await(8, TimeUnit.SECONDS), "Android rendered popup on private display");
            main(() -> {
                ViewGroup content = preview[0].findViewById(android.R.id.content);
                ViewGroup panel = (ViewGroup) content.getChildAt(0);
                EditDialogs.Range first = (EditDialogs.Range) find(panel, "Fade in (ms) slider").getParent();
                EditDialogs.Range second = (EditDialogs.Range) find(panel, "Fade out (ms) slider").getParent();
                check(Math.abs(first.getWidth() - second.getWidth()) <= 1 &&
                    second.getLeft() - first.getRight() == SiftPopup.dp(target, 5), "Equal width with engine grid gutter");
                check(first.getTop() == second.getTop() && first.getBottom() == second.getBottom(), "Aligned card edges");
                int[] a = new int[2], b = new int[2];
                for (View[] pair : new View[][]{{first.label,second.label}, {first.field,second.field}, {first.slider,second.slider}}) {
                    pair[0].getLocationInWindow(a);
                    pair[1].getLocationInWindow(b);
                    check(a[1] == b[1] && a[0] - first.getLeft() == b[0] - second.getLeft(), "Matching content insets");
                }
                check(first.field.getBaseline() == second.field.getBaseline(), "Aligned numeric baselines");
                check(first.label.getText().equals("FADE IN") && second.label.getText().equals("FADE OUT"), "Card labels");
                check(first.slider.getHeight() >= SiftPopup.dp(target, 40), "Slider touch target");
                check(first.slider.getThumb().getIntrinsicWidth() == SiftPopup.dp(target, 4), "Engine parameter marker");
                Bitmap image = Bitmap.createBitmap(panel.getWidth(), panel.getHeight(), Bitmap.Config.ARGB_8888);
                try {
                    panel.draw(new Canvas(image));
                    Rect bounds = new Rect(0, 0, first.slider.getWidth(), first.slider.getHeight());
                    panel.offsetDescendantRectToMyCoords(first.slider, bounds);
                    check(image.getPixel(bounds.centerX(), bounds.top+1) == PopupInk.PARAMETER_FILL, "Continuous parameter box face");
                    check(image.getPixel(bounds.centerX(), bounds.centerY()) != PopupInk.PARAMETER_FILL ||
                          image.getPixel(bounds.centerX(), bounds.centerY()-1) != PopupInk.PARAMETER_FILL, "Visible rail");
                    try (FileOutputStream out = new FileOutputStream(new File(target.getCacheDir(), "popup-layout.png"))) {
                        image.compress(Bitmap.CompressFormat.PNG, 100, out);
                    }
                    checkInk(panel, first.field, image, "Numeric entry is legible");
                    checkInk(panel, second.field, image, "Second value is legible");
                    ArrayList<View> confirm = new ArrayList<>();
                    panel.findViewsWithText(confirm, "Set fades", View.FIND_VIEWS_WITH_TEXT);
                    check(confirm.size()==1, "Apply action present");
                    checkInk(panel, confirm.get(0), image, "Apply action is legible");
                    first.field.setText("325");
                    check(first.slider.getProgress()==325 && second.slider.getProgress()==199, "Exact entry changes only fade in");
                    tap(second.slider, second.slider.getWidth()*3/4, second.slider.getHeight()/2);
                    check(second.slider.getProgress()>700 && second.slider.getProgress()<800 &&
                        Integer.toString(second.slider.getProgress()).contentEquals(second.field.getText()) &&
                        first.slider.getProgress()==325, "Touch changes only fade out and updates its value");
                    second.field.setText("1001");
                    check(second.value(true)==null && second.field.getError()!=null, "Duration bounded by the selection");
                } catch (IOException e) { throw new AssertionError(e); }
                finally { image.recycle(); }
            });
        } finally {
            main(() -> { if (preview[0]!=null) preview[0].dismiss(); });
            if (display!=null) display.release();
            surface.close();
        }
    }

    public void onStart() {
        Bundle report = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            String pkg = getTargetContext().getPackageName();
            check(pkg.equals("com.s3g.sift.navigationtest"), "Requires isolated package");
            if (popupLayoutOnly) {
                popupLayout();
                report.putString("stream", "PASS SIFT popup rendering, slider touch area and exact entry");
                finish(Activity.RESULT_OK, report);
                return;
            }
            app = (SiftActivity) startActivitySync(new Intent()
                                                       .setClassName(pkg, "com.s3g.sift.SiftActivity")
                                                       .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            waitForIdleSync();
            if (depthOnly) {
                File fixture = File.createTempFile("depth-", ".wav", app.getCacheDir());
                try { WavImportTest.precision(fixture); } finally { fixture.delete(); }
                report.putString("stream", "PASS 24-bit import, edit, export and capture. "
                    + captureDepth(false) + ". " + captureDepth(true) + ".");
                finish(Activity.RESULT_OK, report);
                return;
            }
            if (gpuOnly || lensOnly || toneOnly || placementOnly || compositionOnly || stereoOnly) {
                lower = (Presentation) field(app, "lower");
                panel = (Controls) field(app, "panel");
                report.putString("stream",
                    stereoOnly ? stereoFieldChecks() : compositionOnly
                        ? compositionChecks()
                        : placementOnly ? placementChecks()
                                        : toneOnly ? toneChecks() : lensOnly ? lensChecks() : gpuChecks());
                finish(Activity.RESULT_OK,report);
                return;
            }
            connectQaFolder();
            lower = (Presentation) field(app, "lower");
            panel = (Controls) field(app, "panel");
            check(lower != null && panel.getDisplay().getDisplayId() != 0, "Second display");
            if (navigationOnly) {
                report.putString("stream", navigationChecks());
                code = Activity.RESULT_OK;
            } else if (wifiOnly) {
                report.putString("stream",wifiChecks());
                code = Activity.RESULT_OK;
            } else {
            SystemClock.sleep(350);
            waitForIdleSync();
            Rect footer = rect(key("Play"));
            for (Controls.Page page : Controls.Page.values()) {
                press(page.name());
                main(() -> assertFits(panel));
                check(footer.equals(rect(key("Play"))) && rect(key("Record")).bottom == footer.bottom
                        && rect(key("Arm")).bottom == footer.bottom,
                    "Stationary transport");
            }
            screenshot("no-take-setup", lower.getWindow());
            checkAbout(footer);
            checkImport();
            File root = new File(app.getFilesDir(), "takes");
            for (int i = 0; i < 4; i++) {
                File d = new File(root, "2025-01-01 00-00-0" + i + " silent QA");
                d.mkdirs();
                try (Wave.Writer w = new Wave.Writer(new File(d, "take.wav"))) {
                    w.put(new float[Wave.RATE * 2], Wave.RATE * 2);
                }
            }
            File take = new File(root, "2099-01-01 00-00-00 field QA");
            take.mkdirs();
            File wav = new File(take, "take.wav");
            EditorTest.fixture(wav);
            File layers = new File(take, "layers-" + UUID.randomUUID());
            layers.mkdir();
            Analysis.run(wav, layers, Takes.AUTO, v -> {});
            Takes.publish(take, layers);
            open(take);
            checkEventBed(take);
            press("TAKES");
            press("Next ›");
            check(app.takePage == 1, "Library paging");
            press("‹ Prev");
            press("SELECT");
            press("SETUP");
            press("Spectrum");
            check(key("Overlap 87.5%").isSelected(), "Dense default");
            press("Spectrum"); press("FFT 8192");
            ready();
            SpectralRegion chirp = EditorTest.shape();
            main(() -> {
                app.select(chirp);
                app.field.fitSelection();
                app.whole();
            });
            press("Overlap 50%");
            Bitmap coarse = waitDetail();
            screenshot("spectrum-overlap-50", app.getWindow());
            press("Overlap 75%");
            Bitmap middle = waitDetail();
            check(!coarse.sameAs(middle), "75 percent recomputes spectrum");
            press("Overlap 87.5%");
            Bitmap dense = waitDetail();
            check(!middle.sameAs(dense), "87.5 percent recomputes spectrum");
            check(app.getPreferences(0).getString("displayOverlap", "").equals("SEVEN_EIGHTHS"),
                "Saved display setting");
            screenshot("spectrum-overlap-87", app.getWindow());
            screenshot("lcd-setup", lower.getWindow());
            main(() -> app.field.fullView());
            waitDetail();
            press("FFT 2048");
            ready();
            press("SELECT");
            Rect edit = rect(key("EDIT"));
            main(() -> tap(panel, edit.left, edit.top + 1));
            check(app.page == Controls.Page.EDIT, "First pixel of tab");
            press("SELECT");
            main(() -> tap(panel, edit.right - 1, edit.bottom - 1));
            check(app.page == Controls.Page.EDIT, "Last pixel of tab");
            main(() -> tap(panel, edit.right, edit.centerY()));
            check(app.page == Controls.Page.EDIT, "Tab gap");
            main(() -> key("EDIT").requestFocusFromTouch());
            arrows(KeyEvent.KEYCODE_DPAD_RIGHT);
            check(key("SIFT").hasFocus() && app.page == Controls.Page.EDIT,
                "D-pad focus separate from selection");
            Bitmap ui = capture(lower.getWindow());
            int[] xy = new int[2];
            panel.getLocationInWindow(xy);
            Rect unselected = rect(key("SELECT"));
            check(ui.getPixel(xy[0] + edit.centerX(), xy[1] + edit.bottom - 2)
                    != ui.getPixel(xy[0] + unselected.centerX(), xy[1] + unselected.bottom - 2),
                "Selected underline pixels");
            arrows(KeyEvent.KEYCODE_BUTTON_A);
            check(app.page == Controls.Page.SIFT, "Controller activation");
            press("SELECT");
            press("Mark"); press("Wand");
            press("Refine"); press("Params");
            check(key("Tap reach 14 dp") != null && key("Spread 12 dB") != null, "Auto wand defaults");
            checkBackLabel();
            screenshot("wand-params", lower.getWindow());
            press("Level · auto");
            check(key("Floor -48 dB") != null && !app.getPreferences(0).getBoolean("wandAuto", true),
                "Fixed threshold persists");
            press("Back");
            double seconds = (EditorTest.FIRST + EditorTest.D * .5) / Wave.RATE;
            File quiet = new File(root, "2025-01-01 00-01-00 quiet QA");
            quiet.mkdirs();
            float[] samples = EditorTest.read(wav);
            for (int i = 0; i < samples.length; i++)
                samples[i] = (short) (samples[i] / 256);
            try (Wave.Writer w = new Wave.Writer(new File(quiet, "take.wav"))) {
                w.put(samples, samples.length);
            }
            open(quiet);
            fieldTap(seconds, 1480);
            check(app.selection == null && app.status.contains("lower floor"),
                "Fixed reports the measured miss");
            press("Refine"); press("Params");
            press("Level · fixed");
            press("Back");
            fieldTap(seconds, 1480);
            check(app.selection != null && app.status.startsWith("Snap "),
                "Auto snaps off-center to the quiet chirp: " + app.status);
            open(take);
            fieldTap(seconds, 1430);
            check(app.selection != null && app.selection.cells != null, "Wand tap");
            SpectralRegion wand = app.selection;
            press("SIFT");
            press("Find repeats"); press("Find all");
            ready();
            check(app.group.size() >= 2, "Search wand");
            press("Review");
            checkBackLabel();
            check(key("Back") != null, "Group review");
            press("Back");
            check(app.page == Controls.Page.SIFT && !app.reviewing, "Return to opener");
            press("SELECT");
            press("Mark"); press("Brush");
            fieldTap(seconds, 280);
            check(app.selection.contains((int) (seconds * Wave.RATE), SpectralRegion.heightForHz(280)),
                "Brush adds a separate band");
            SpectralRegion shape = app.selection;
            for (Controls.Page page : Controls.Page.values()) {
                press(page.name());
                check(app.selection == shape, "Navigation retains selection");
            }
            press("EDIT");
            screenshot("lcd-edit", lower.getWindow());
            press("Cut & place"); press("New canvas");
            ready();
            check(!app.take.equals(take) && app.take.getName().endsWith(" canvas") && app.playFrame() == 0,
                "Independent canvas");
            File canvas = app.take;
            ByteArrayOutputStream expected = new ByteArrayOutputStream();
            Wave.export(wav, shape.start, shape.end, shape, 2048, expected);
            check(Arrays.equals(
                      expected.toByteArray(), java.nio.file.Files.readAllBytes(app.source().toPath())),
                "Canvas contains exact selected audio");
            open(take);
            main(() -> app.select(wand));
            press("SIFT");
            press("Find repeats"); press("Find all");
            ready();
            press("EXPORT");
            press("Batch"); press("Export group");
            screenshot("popup-export", app.parameterDialog.getWindow());
            main(() -> {
                EditText folder = (EditText) control("Project folder"),
                         prefix = (EditText) control("Item group prefix");
                check(folder.getTypeface().equals(app.mono) && prefix.getTypeface().equals(app.mono),
                    "Styled export fields");
                folder.setText("");
                control("Export").performClick();
                check(folder.getError() != null, "Invalid group folder stays editable");
            });
            popupPress("Cancel");
            press("SIFT");
            screenshot("lcd-sift", lower.getWindow());
            screenshot("lcd-spectrum", app.getWindow());
            check(new File(canvas, "take.wav").exists() && Wave.samples(wav) == EditorTest.N,
                "Both canvases reopen");
            press("Review");
            press("Learn group A");
            ready();
            check(
                app.result.models[0] != null && app.result.models[0].reviewed, "Learn from accepted matches");
            press("Learn A / B"); press("Evolve B");
            ready();
            check(app.result.models[1] != null && !app.result.models[1].reviewed, "Fit a changing example");
            press("Find repeats"); press("Variations");
            ready();
            check(!app.group.isEmpty(), "Find timing variations");
            press("SELECT");
            press("View"); press("Fragments");
            check(app.sceneMode && app.end > app.start, "Browse scenes");
            press("Scenes");
            check(!app.sceneMode, "Return to fragments");
            processChecks(take, shape);
            partialChecks(root);
            browserChecks(root);
            press("SELECT");
            press("Mark"); press("Lasso");
            screenshot("lcd-select", lower.getWindow());
            // Exercise record-state actions without starting an input stream.
            main(() -> {
                app.mic = new Mic(app, new File(root, "test-unused"), false, false, (f, e) -> {});
                app.mic.ready = true;
                app.refresh();
            });
            check(key("Disarm").isSelected(), "Armed transport");
            press("Record");
            check(app.mic.recording() && key("Save").isSelected(), "Record while armed");
            press("SETUP");
            check(key("Save").isSelected(), "Record state across pages");
            capture(lower.getWindow());
            check(((RecorderDisplay) field(panel, "lcd")).getContentDescription().toString().contains("REC · IN"),
                "Compact LCD shows capture state and input level");
            main(() -> {
                app.mic = null;
                app.refresh();
            });
            open(new File(root, "2025-01-01 00-00-00 silent QA"));
            press("Play");
            SystemClock.sleep(220);
            press("Pause");
            int paused = app.playFrame();
            check(paused > 0 && !app.playing(), "Pause holds silent take");
            press("EXPORT");
            check(app.playFrame() == paused, "Pause retained on page change");
            press("Stop");
            check(app.playFrame() == 0, "Stop resets");
            report.putString("stream",
                "PASS Events / Bed audition, sliders, review, project WAV contents, reopening, styled pop-ups, controller focus, save and revert navigation, group export validation, linked stereo partial picking, add/remove, recall, sample-exact tones and residue edits, linked stereo import/playback, reviewed learning, evolving learning, variations, scenes, navigation, display overlap, wand and brush, foreground partial mix, library browse/search/rename/archive/restore/audition/open, in-place processing of all five effects, Accumulate tails, undo/redo, keep/clean save, semitone transposition from masked audio, layer and clipboard IR, cancel, capture controls and silent playback.");
            code = Activity.RESULT_OK;
            }
        } catch (Throwable e) {
            report.putString("stream", android.util.Log.getStackTraceString(e));
        }
        cleanQa();
        finish(code, report);
    }
}
