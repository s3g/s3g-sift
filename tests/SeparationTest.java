package com.s3g.sift;

import java.io.*;
import java.nio.file.*;
import java.util.*;

// Known isolated sources make leakage measurable. This is not a field-data benchmark.
public final class SeparationTest {
    private static final int R = Wave.RATE;
    private static void check(boolean ok, String msg) {
        if (!ok)
            throw new AssertionError(msg);
    }
    private static double db(double energy, double error) {
        return 10 * Math.log10(energy / Math.max(1, error));
    }
    private static double tone(double hz, double t) {
        return Math.sin(2 * Math.PI * hz * t);
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("sift-audio-test").toFile();
        try {
            fixture(dir);
            boundaries(dir);
            recovery(dir);
            relatedFragments();
            playbackLevels(dir);
            spectralSelection(dir);
            spectrumZoom(dir);
            System.out.println(
                "Passed reconstruction, example isolation, automatic indexing, fragment export, boundary and recovery checks.");
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(dir.toPath())) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
    private static void spectralSelection(File root) throws Exception {
        File dir = new File(root, "lasso");
        check(dir.mkdir(), "spectral fixture directory");
        int count = R * 2, first = 1301, last = count - 2303;
        int t1 = count * 4 / 10, t2 = count * 6 / 10;
        float lo = SpectralRegion.heightForHz(870), hi = SpectralRegion.heightForHz(4200);
        float loTop = SpectralRegion.heightForHz(1150), hiBottom = SpectralRegion.heightForHz(3800);
        SpectralRegion lasso = new SpectralRegion(new int[] {first, t1, t2, last, last, t2, t1, first},
            new float[] {lo, lo, hiBottom, hiBottom, hi, hi, loTop, loTop});
        SpectralRegion box = SpectralRegion.box(last, hi, first, lo);
        SpectralRegion.Mask mask = lasso.new Mask();
        int middleBin = Math.round(2600f * Spectrum.N / R);
        mask.at(count / 5);
        check(mask.weights[middleBin] == 0 && mask.weights[Math.round(1000f * Spectrum.N / R)] > .99,
            "lasso contour");
        mask.at(count * 4 / 5);
        check(mask.weights[middleBin] == 0 && mask.weights[Math.round(4000f * Spectrum.N / R)] > .99,
            "moving contour");
        SpectralRegion.Mask rectangle = box.new Mask();
        rectangle.at(count / 5);
        check(rectangle.weights[middleBin] > .99, "bounding box comparison");

        File source = new File(dir, "take.wav");
        short[] mixture = new short[count], wanted = new short[count], distractor = new short[count];
        for (int i = 0; i < count; i++) {
            double t = i / (double) R;
            if (i < count * .35 || i > count * .65) {
                wanted[i] = (short) (4500 * tone(i < count / 2 ? 1000 : 4000, t));
                distractor[i] = (short) (9000 * tone(2600, t));
            }
            mixture[i] = (short) (wanted[i] + distractor[i]);
        }
        try (Wave.Writer out = new Wave.Writer(source)) {
            out.put(mixture, count);
        }
        try (Wave.Reader in = new Wave.Reader(source)) {
            double[] polygon = lasso.profiles(in, new Spectrum())[0],
                     full = box.profiles(in, new Spectrum())[0];
            check(
                full[middleBin] > 1000 * polygon[middleBin], "training excludes in-box off-contour material");
        }
        ByteArrayOutputStream cropped = new ByteArrayOutputStream();
        Wave.export(source, first, last, lasso, cropped);
        byte[] wav = cropped.toByteArray();
        check(wav.length == Wave.HEADER + (last - first) * 2, "spectral WAV length");
        double signal = 0, noise = 0;
        for (int i = first; i < last; i++) {
            if (i < first + Spectrum.N || i > last - Spectrum.N)
                continue;
            int at = Wave.HEADER + 2 * (i - first);
            short sample = (short) ((wav[at] & 255) | wav[at + 1] << 8);
            signal += wanted[i] * (double) wanted[i];
            noise += Math.pow(sample - wanted[i], 2);
        }
        check(db(signal, noise) > 22, "spectral preview isolates the traced material");
        int[] refs = {first, last, first, last};
        SpectralRegion other = SpectralRegion.box(
            first, SpectralRegion.heightForHz(2300), last, SpectralRegion.heightForHz(2900));
        Analysis.run(source, dir, refs, new SpectralRegion[] {lasso, other}, p -> {});
        Analysis.Result back = Analysis.Result.load(new File(dir, "index.bin"));
        check(
            Arrays.equals(back.requested, refs) && back.regions[1].size() == 4, "saved learning assignments");
        for (int i = 0; i < lasso.size(); i++)
            check(
                back.regions[0].sample(i) == lasso.sample(i) && back.regions[0].height(i) == lasso.height(i),
                "saved lasso vertices");
        int[] sum = new int[count];
        double aError = 0, bError = 0;
        for (int slot = 1; slot <= 3; slot++) {
            short[] pcm = new short[count];
            try (Wave.Reader in = new Wave.Reader(new File(dir, Analysis.FILES[slot]))) {
                in.read(pcm, count);
            }
            for (int i = 0; i < count; i++) {
                sum[i] += pcm[i];
                if (slot == 1)
                    aError += Math.pow(pcm[i] - wanted[i], 2);
                if (slot == 2)
                    bError += Math.pow(pcm[i] - distractor[i], 2);
            }
        }
        for (int i = 0; i < count; i++)
            check(sum[i] == mixture[i], "lasso stem reconstruction");
        check(db(signal, aError) > 18 && db(4 * signal, bError) > 18, "learned spectral stem isolation");
        System.out.printf(Locale.US, "Lasso preview %.1f dB SNR; learned A/B %.1f / %.1f dB%n",
            db(signal, noise), db(signal, aError), db(4 * signal, bError));
        File index = new File(dir, "index.bin");
        try (RandomAccessFile old = new RandomAccessFile(index, "rw")) {
            old.seek(0);
            old.writeInt(3);
            old.setLength(old.length() - 4);
            Analysis.Result v3 = Analysis.Result.load(index);
            check(v3.fftSize == 2048 && v3.regions[0].size() == lasso.size(), "legacy lasso and FFT default");
            old.seek(0);
            old.writeInt(2);
            old.setLength(old.length() - 16 - 8 - 8L * (lasso.size() + other.size()));
        }
        Analysis.Result legacy = Analysis.Result.load(index);
        check(legacy.requested == null && legacy.regions[0] == null && legacy.regions[1] == null,
            "unmasked version 2 index");
    }
    private static void spectrumZoom(File root) throws Exception {
        int count = 2 * R;
        SpectrumViewRange full = new SpectrumViewRange(count);
        SpectrumViewRange zoom = full.scale(4, .23, .62);
        check(Math.abs(zoom.timeAt(.23) - full.timeAt(.23)) < 1
                && Math.abs(zoom.bandAt(.62) - full.bandAt(.62)) < 1e-9,
            "pinch anchor");
        SpectrumViewRange pan =
            zoom.place(zoom.to - zoom.from, zoom.high - zoom.low, zoom.timeAt(.5), zoom.bandAt(.5), .2, .7);
        check(Math.abs(pan.timeAt(.2) - zoom.timeAt(.5)) < 1
                && Math.abs(pan.bandAt(.7) - zoom.bandAt(.5)) < 1e-9,
            "two-finger pan");
        check(zoom.scale(.001, .1, .9).full(), "zoom out stops at whole take");
        SpectrumViewRange tiny = zoom.scale(1e6, .5, .5);
        check(tiny.to - tiny.from == 6 * Spectrum.HOP && Math.abs(tiny.high - tiny.low - .004) < 1e-6,
            "detail limits");
        SpectralRegion area = SpectralRegion.box(
            R / 10, SpectralRegion.heightForHz(900), R / 2, SpectralRegion.heightForHz(1100));
        SpectrumViewRange fit = full.around(area.start, area.end, area);
        check(fit.from < area.start && fit.to > area.end && fit.low < area.low && fit.high > area.high,
            "fit encloses whole outline");
        check(Math.abs(fit.bandAt(fit.bandFraction(area.low)) - area.low) < 1e-8
                && Math.abs(fit.timeAt(fit.timeFraction(area.end)) - area.end) < 1,
            "selection coordinate round trip");
        File wav = new File(root, "lasso/take.wav");
        byte[] image = fit.detail(wav, () -> false);
        int x = SpectrumViewRange.WIDTH / 2, peak = 0, peakRow = -1;
        for (int y = 0; y < SpectrumViewRange.ROWS; y++) {
            int value = image[y * SpectrumViewRange.WIDTH + x] & 255;
            if (value > peak) {
                peak = value;
                peakRow = y;
            }
        }
        double peakHz = SpectralRegion.hzForHeight(fit.bandAt((peakRow + .5) / SpectrumViewRange.ROWS));
        check(peak > 150 && Math.abs(peakHz - 1000) < 30 && peak - (image[x] & 255) > 45,
            "detail from original resolves the 1 kHz line");
        check(fit.detail(wav, () -> true) == null, "stale detail cancelled");
        System.out.printf(
            Locale.US, "Zoom anchor, pan, limits and selection-fit passed; detail peak %.0f Hz%n", peakHz);
    }
    private static void playbackLevels(File dir) throws Exception {
        File file = new File(dir, "levels.wav");
        short[] samples = new short[Wave.RATE];
        for (int i = 0; i < samples.length; i++)
            samples[i] = (short) (i % 2 == 0 ? 20 : -20);
        try (Wave.Writer out = new Wave.Writer(file)) {
            out.put(samples, samples.length);
        }
        Wave.Levels levels = Wave.levels(file);
        check(levels.rms == 20 && levels.peak == 20, "quiet recording measured exactly");
        check(Math.abs(Wave.monitorSample(samples[0], levels.monitorGain) - 2068) <= 1,
            "quiet take gains audible monitor level");
        check(Wave.monitorSample((short) -32768, 1) == -32768, "unity audition");
        check(new Wave.Levels(0, 0, 1).monitorGain == 1, "digital silence remains silent");
        check(new Wave.Levels(32768, 32768L * 32768, 1).monitorGain == 1, "full-scale take retains unity");
        Wave.Levels transientTake = new Wave.Levels(1000, 1000L * 1000, 48000);
        check(Wave.monitorSample((short) 1000, transientTake.monitorGain) <= 11628, "peak headroom");
        check(Wave.monitorSample((short) -32768, 5) == -32768, "layer overload cannot wrap");
    }
    private static void relatedFragments() {
        Analysis.Result r = new Analysis.Result();
        r.samples = 6 * Analysis.CELL;
        r.cuts = new int[] {0, 2 * Analysis.CELL, 4 * Analysis.CELL, r.samples};
        r.texture = new byte[6][Analysis.BANDS];
        for (int i = 0; i < 6; i++)
            for (int j = 0; j < Analysis.BANDS; j++) {
                boolean low = j < Analysis.BANDS / 2;
                boolean strong = i / 2 == 1 ? !low : low;
                r.texture[i][j] = (byte) ((strong ? 160 : 40) - (i / 2 == 2 ? 12 : 0));
            }
        check(r.similar(0, 0).equals(Arrays.asList(2, 1)), "quieter related fragment ranked first");
        check(r.similar(0, r.samples).isEmpty(), "whole-take search handles overlapping candidates");
    }
    private static void fixture(File dir) throws Exception {
        // A pulsed two-band chorus persists. B swells with a moving tone and broadband noise.
        // C is a new material outside both marked examples.
        Random random = new Random(713);
        int count = 8 * R + 713;
        short[] mixed = new short[count], insect = new short[count], flyover = new short[count],
                transientSound = new short[count];
        double phase = 0, filtered = 0;
        for (int i = 0; i < count; i++) {
            double t = (double) i / R;
            double pulse = .16 + .84 * Math.pow(.5 + .5 * tone(29, t), 2);
            insect[i] = (short) (4800 * pulse * (tone(4120, t) + .47 * tone(4480, t)));
            double swell = Math.max(0, 1 - Math.abs(t - 4) / 2.5);
            phase += 2 * Math.PI * (180 + 75 * swell) / R;
            filtered = .96 * filtered + .04 * (random.nextDouble() * 2 - 1);
            flyover[i] = (short) (swell * (4900 * Math.sin(phase) + 3400 * tone(370, t) + 13500 * filtered));
            if (t > 6.6 && t < 6.85)
                transientSound[i] = (short) (6500 * tone(1860, t));
            mixed[i] = (short) (insect[i] + flyover[i] + transientSound[i]);
        }
        File source = new File(dir, "take.wav"), manual = new File(dir, "manual"),
             auto = new File(dir, "auto");
        check(manual.mkdir() && auto.mkdir(), "fixture dirs");
        try (Wave.Writer out = new Wave.Writer(source)) {
            out.put(mixed, count);
        }
        int[] refs = {R / 4, R, R * 3, R * 5};
        Analysis.Result res = Analysis.run(source, manual, refs, p -> {});
        check(Arrays.equals(res.refs, refs), "example sample positions");
        short[][] layers = new short[3][count];
        for (int i = 0; i < 3; i++)
            try (Wave.Reader in = new Wave.Reader(new File(manual, Analysis.FILES[i + 1]))) {
                check(in.count == count, "output length");
                in.read(layers[i], count);
            }
        double[] energy = new double[3], error = new double[3], baseline = new double[3];
        short[][] truth = {insect, flyover, transientSound};
        for (int i = 0; i < count; i++) {
            check(mixed[i] == layers[0][i] + layers[1][i] + layers[2][i], "sum at " + i);
            for (int k = 0; k < 3; k++) {
                energy[k] += truth[k][i] * (double) truth[k][i];
                error[k] += Math.pow(layers[k][i] - truth[k][i], 2);
                baseline[k] += Math.pow(mixed[i] - truth[k][i], 2);
            }
        }
        for (int k = 0; k < 3; k++) {
            double measured = db(energy[k], error[k]), unprocessed = db(energy[k], baseline[k]);
            System.out.printf(
                Locale.US, "Fixture layer %d: %.1f dB SNR, mix %.1f dB%n", k + 1, measured, unprocessed);
            check(measured > unprocessed + 3, "isolation improvement " + k);
        }
        Analysis.Result automatic = Analysis.run(source, auto, Takes.AUTO, p -> {});
        check(automatic.refs[0] != automatic.refs[2], "independent automatic reference locations");
        check(automatic.cuts.length > 2 && automatic.cuts[0] == 0
                && automatic.cuts[automatic.cuts.length - 1] == count,
            "fragment indexing");
        check(Arrays.equals(automatic.cuts, Analysis.Result.load(new File(auto, "index.bin")).cuts),
            "saved index");
        ByteArrayOutputStream excerpt = new ByteArrayOutputStream();
        Wave.export(source, 471, 1489, excerpt);
        check(excerpt.size() == 44 + 2 * (1489 - 471), "excerpt header length");
        byte[] bytes = excerpt.toByteArray();
        for (int i = 471; i < 1489; i++) {
            int at = 44 + (i - 471) * 2;
            check((short) ((bytes[at] & 255) | (bytes[at + 1] << 8)) == mixed[i], "excerpt PCM");
        }
    }
    private static void boundaries(File dir) throws Exception {
        for (int count : new int[] {1, 1024, 2048, 4599}) {
            File run = new File(dir, "edge-" + count);
            check(run.mkdir(), "edge dir");
            short[] original = new short[count];
            if (count > 1) {
                original[0] = -32768;
                original[count - 1] = 32767;
            }
            File wav = new File(run, "take.wav");
            try (Wave.Writer f = new Wave.Writer(wav)) {
                f.put(original, count);
            }
            Analysis.run(wav, run, Takes.AUTO, p -> {});
            int[] sum = new int[count];
            for (int k = 1; k <= 3; k++)
                try (Wave.Reader in = new Wave.Reader(new File(run, Analysis.FILES[k]))) {
                    short[] layer = new short[count];
                    check(in.read(layer, count) == count, "short take length");
                    for (int i = 0; i < count; i++)
                        sum[i] += layer[i];
                }
            for (int i = 0; i < count; i++)
                check(sum[i] == original[i], "edge recombination");
        }
    }
    private static void recovery(File root) throws Exception {
        File take = Takes.next(root);
        check(take.mkdir(), "recovery dir");
        File part = new File(take, "capture.part");
        try (FileOutputStream raw = new FileOutputStream(part)) {
            raw.write(Wave.header(0));
            raw.write(new byte[] {42, 0, 17, 0, 1});
        }
        Takes.recover(root);
        File saved = new File(take, "take.wav");
        try (Wave.Reader in = new Wave.Reader(saved)) {
            short[] data = new short[2];
            check(in.count == 2 && in.read(data, 2) == 2 && data[1] == 17, "crash recovery");
        }
    }
}
