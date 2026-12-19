package com.s3g.sift;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class EditorTest {
    static final int R = Wave.RATE, N = 8 * R, D = 24576, FIRST = 32768;
    // Grid-aligned repeats, a quieter repeat, a higher-pitched distractor, and an overlapping drone.
    static void fixture(File file) throws Exception {
        float[] audio = new float[N];
        for (int i = 0; i < N; i++) {
            double v = 2600 * Math.sin(2 * Math.PI * 280 * i / R);
            for (int j = 0; j < 4; j++) {
                int x = i - FIRST - j * 98304;
                if (x < 0 || x >= D)
                    continue;
                double t = x / (double) R, f = j == 2 ? 2400 : 1100;
                v += (j == 1 ? 3200 : 6100) * Math.sin(2 * Math.PI * (f * t + 650 * t * t))
                    * Math.pow(Math.sin(Math.PI * x / D), .7);
            }
            audio[i] = (short) v;
        }
        try (Wave.Writer out = new Wave.Writer(file)) {
            out.put(audio, N);
        }
    }
    static SpectralRegion shape() {
        return new SpectralRegion(
            new int[] {FIRST, FIRST + D / 2, FIRST + D, FIRST + D, FIRST + D / 2, FIRST},
            new float[] {h(980), h(1300), h(1620), h(1910), h(1560), h(1230)});
    }
    static float h(double hz) {
        return SpectralRegion.heightForHz(hz);
    }
    static void check(boolean ok, String msg) {
        if (!ok)
            throw new AssertionError(msg);
    }
    static float[] read(File f) throws Exception {
        try (Wave.Reader r = new Wave.Reader(f)) {
            float[] pcm = new float[r.count];
            r.read(pcm, pcm.length);
            return pcm;
        }
    }
    static double projection(float[] pcm, double hz, int start, int end) {
        double a = 0, b = 0;
        for (int i = start; i < end; i++) {
            a += pcm[i] * Math.cos(2 * Math.PI * hz * i / R);
            b += pcm[i] * Math.sin(2 * Math.PI * hz * i / R);
        }
        return Math.hypot(a, b);
    }
    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("sift-editor").toFile();
        try {
            run(dir);
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(dir.toPath())) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
    static void run(File dir) throws Exception {
        File source = new File(dir, "take.wav");
        fixture(source);
        float[] orig = read(source);
        displayOverlap(source, orig);
        for (int size : new int[] {2048, 4096, 8192}) {
            File layers = new File(dir, "res-" + size);
            check(layers.mkdir(), "create analysis");
            int[] starts = {FIRST, FIRST + D, -1, -1};
            Analysis.run(source, layers, starts, new SpectralRegion[] {shape(), null}, size, p -> {});
            check(Analysis.Result.load(new File(layers, "index.bin")).fftSize == size, "FFT persisted");
            long begin = System.nanoTime();
            List<Occurrences.Item> hits =
                Occurrences.find(new File(layers, Occurrences.INDEX), N, size, FIRST, FIRST + D, shape());
            System.out.printf(Locale.US, "FFT %d, %d group items, %.0f ms, starts ", size, hits.size(),
                (System.nanoTime() - begin) / 1e6);
            for (Occurrences.Item hit : hits)
                System.out.print(hit.start + " ");
            System.out.println();
            check(hits.size() == 3, "exactly three occurrences including seed");
            for (int i = 0; i < 3; i++)
                check(Math.abs(hits.get(i).start - FIRST - (i == 2 ? 3 : i) * 98304) <= size / 2,
                    "match bounds");
            Occurrences.Search scored = new Occurrences.Search(new File(layers, Occurrences.INDEX),
                N, size, FIRST, FIRST + D, shape());
            List<Occurrences.Item> normal = scored.at(64);
            check(normal.size() == hits.size() && scored.at(40).size() >= normal.size()
                && scored.at(100).size() < normal.size(), "monotonic cutoff retains seed");
            normal.get(1).included = false;
            check(!scored.at(64).get(1).included, "review exclusions survive cutoff changes");
            double[] sum = new double[N];
            for (int i = 1; i < 4; i++) {
                float[] stem = read(new File(layers, Analysis.FILES[i]));
                for (int j = 0; j < N; j++)
                    sum[j] += stem[j];
            }
            for (int i = 0; i < N; i++)
                check(sum[i] == orig[i], "sum exact at every FFT size");
        }
        File mixed = new File(dir, "pair.wav");
        float[] pair = new float[R * 2];
        for (int i = 0; i < pair.length; i++)
            pair[i] = (short) (7000
                * (Math.sin(2 * Math.PI * 1000 * i / R) + Math.sin(2 * Math.PI * 1020 * i / R)));
        try (Wave.Writer out = new Wave.Writer(mixed)) {
            out.put(pair, pair.length);
        }
        SpectralRegion narrow = SpectralRegion.box(0, h(992), pair.length, h(1008));
        double[] separation = new double[2];
        for (int j = 0; j < 2; j++) {
            File clip = TakeEditor.copy(mixed, dir, 0, pair.length, narrow, j == 0 ? 2048 : 8192);
            float[] pcm = read(clip);
            separation[j] = 20
                * Math.log10(
                    projection(pcm, 1000, R / 2, 3 * R / 2) / projection(pcm, 1020, R / 2, 3 * R / 2));
        }
        check(separation[1] > separation[0] + 12 && separation[1] > 25,
            "larger FFT improves actual spectral audio isolation");
        System.out.printf(
            Locale.US, "Two-tone lasso isolation 2048 %.1f dB, 8192 %.1f dB%n", separation[0], separation[1]);
        File clip = TakeEditor.copy(source, dir, FIRST, FIRST + D, shape(), 4096),
             cut = new File(dir, "cut.wav"), pasted = new File(dir, "paste.wav");
        TakeEditor.render(source, cut, TakeEditor.Op.CUT, FIRST, FIRST + D, shape(), null, 4096);
        TakeEditor.render(cut, pasted, TakeEditor.Op.PASTE, FIRST, FIRST, null, clip, 4096);
        check(
            Arrays.equals(orig, read(pasted)), "spectral cut/paste restores source exactly without clipping");
        File time = TakeEditor.copy(source, dir, FIRST, FIRST + D, null, 2048);
        TakeEditor.render(source, cut, TakeEditor.Op.CUT, FIRST, FIRST + D, null, null, 2048);
        check(Wave.samples(cut) == N - D, "time cut ripples");
        TakeEditor.render(cut, pasted, TakeEditor.Op.PASTE, FIRST, FIRST, null, time, 2048);
        check(Arrays.equals(orig, read(pasted)), "time cut/paste restores source");
        TakeEditor.render(source, cut, TakeEditor.Op.REMOVE, FIRST, FIRST + D, null, null, 2048);
        float[] erased = read(cut);
        for (int i = 0; i < N; i++)
            check(erased[i] == (i >= FIRST && i < FIRST + D ? 0 : orig[i]), "erase keeps timeline");
        File version = new File(dir, "edit-" + UUID.randomUUID());
        version.mkdir();
        Files.copy(cut.toPath(), new File(version, "take.wav").toPath());
        // A pre-history SIFT take used two UTF revision names and already treated its current edit as saved.
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream(new File(dir, "edit-state")))) {
            out.writeUTF(version.getName());
            out.writeUTF(TakeEditor.ORIGINAL);
        }
        check(TakeEditor.history(dir).saved.equals(version), "migrate old saved edit");
        TakeEditor.step(dir, -1);
        check(TakeEditor.active(dir).equals(dir) && version.exists(), "undo retains redo");
        TakeEditor.step(dir, 1);
        check(TakeEditor.active(dir).equals(version), "redo survives reopening");
        TakeEditor.step(dir, -1);
        File branch = new File(dir, "edit-" + UUID.randomUUID());
        branch.mkdir();
        Files.copy(cut.toPath(), new File(branch, "take.wav").toPath());
        TakeEditor.commit(dir, branch, dir);
        check(TakeEditor.history(dir).revisions.size() == 2 && version.exists(),
            "branch preserves separate save point");
        TakeEditor.save(dir, true);
        check(!version.exists() && TakeEditor.history(dir).revisions.size() == 2, "keep reachable history");
        TakeEditor.step(dir, -1);
        TakeEditor.save(dir, false);
        check(TakeEditor.active(dir).equals(dir) && !branch.exists()
                && TakeEditor.history(dir).revisions.size() == 1,
            "clean save removes redo");
        check(source.isFile(), "original capture retained");
        File dry = wave(dir, "dry-fixture", new float[] {1, 2, 100, 100, 10, 12, 14});
        File removed = wave(dir, "removed-fixture", new float[] {30, 40});
        File wet = wave(dir, "wet-fixture", new float[] {20, 21, 22, 23});
        File joined = new File(dir, "joined.wav");
        TakeEditor.apply(dry, removed, wet, joined, 2, 4, true, p -> {});
        check(Arrays.equals(read(joined), new float[] {1, 2, 90, 81, 32, 35, 14}),
            "band replacement and tail over following audio");
        TakeEditor.apply(dry, removed, wet, joined, 5, 7, true, p -> {});
        check(Arrays.equals(read(joined), new float[] {1, 2, 100, 100, 10, 2, -5, 22, 23}),
            "extend tail past EOF");
        TakeEditor.apply(dry, removed, wet, joined, 2, 4, false, p -> {});
        check(Arrays.equals(read(joined), new float[] {1, 2, 90, 81, 22, 23, 10, 12, 14}),
            "ripple expansion preserves suffix");
        System.out.println("Passed edit, undo, search, export-mask and FFT checks.");
    }
    static File wave(File dir, String name, float[] samples) throws IOException {
        File wav = new File(dir, name + ".wav");
        try (Wave.Writer out = new Wave.Writer(wav)) {
            out.put(samples, samples.length);
        }
        return wav;
    }
    static void displayOverlap(File source, float[] audio) throws Exception {
        SpectrumViewRange range = new SpectrumViewRange(audio.length).around(FIRST, FIRST + D, shape());
        int previousChanges = 0;
        for (SpectrumViewRange.Overlap overlap : SpectrumViewRange.Overlap.values()) {
            for (int size : new int[] {2048, 4096, 8192}) {
                Spectrum fft = new Spectrum(size);
                int step = overlap.step(size), bin = 12;
                for (int anchor : new int[] {0, FIRST + 37, audio.length - step}) {
                    try (Wave.Reader reader = new Wave.Reader(source)) {
                        Spectrum.DisplayFrames frames = fft.new DisplayFrames(reader, anchor, step);
                        double[] mag = new double[fft.bins];
                        for (int i = 0; i < 3; i++) {
                            frames.read(mag);
                            int left = anchor + i * step - size / 2;
                            double re = 0, im = 0;
                            for (int k = 0; k < size; k++) {
                                if (left + k < 0 || left + k >= audio.length)
                                    continue;
                                double v = audio[left + k] * fft.window[k],
                                       phase = 2 * Math.PI * bin * k / size;
                                re += v * Math.cos(phase);
                                im += v * Math.sin(phase);
                            }
                            check(Math.abs(mag[bin] - Math.hypot(re, im)) < 1e-5,
                                "display frame timing and edge padding");
                        }
                    }
                }
            }
            SpectrumTiles tiles = new SpectrumTiles(source, 8192, overlap);
            SpectrumTiles.Image atlas = tiles.read(range, 1920, () -> false);
            check(atlas.bins == 4097 && atlas.covers(range, 1920, overlap.step(8192)), "native bin texture");
            check(Arrays.equals(atlas.data, tiles.read(range, 1920, () -> false).data), "cached tile identity");
            check(tiles.read(range, 320, () -> true) == null, "cancel cached render");
            byte[] image = range.detail(source, 8192, overlap, () -> false);
            int changes = 0;
            for (int x = 1; x < SpectrumViewRange.WIDTH; x++)
                for (int y = 0; y < SpectrumViewRange.ROWS; y++) {
                    int at = y * SpectrumViewRange.WIDTH + x;
                    if (image[at] != image[at - 1]) {
                        changes++;
                        break;
                    }
                }
            check(changes > previousChanges * 1.5, "more distinct measured columns with " + overlap.label);
            previousChanges = changes;
            System.out.printf(
                "8192-point chirp at %s overlap: %d visible column transitions%n", overlap.label, changes);
        }
    }
}
