package com.s3g.sift;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Independent left/right mixtures, opposite polarity, nonuniform recurrence timing and scene changes. */
public final class LinkedAnalysisTest {
    static final int R = Wave.RATE, H = 1024;
    static final Analysis.Progress quiet = p -> {};
    static void check(boolean yes, String message) {
        if (!yes)
            throw new AssertionError(message);
    }
    static short[] read(File file) throws IOException {
        try (Wave.Reader r = new Wave.Reader(file)) {
            check(r.channels == 2, "stereo WAV " + file);
            short[] samples = new short[r.count * 2];
            r.interleaved(samples, r.count, 2);
            return samples;
        }
    }
    static File export(File source, File out, int a, int b, SpectralRegion mask) throws IOException {
        try (OutputStream stream = new FileOutputStream(out)) {
            Wave.export(source, a, b, mask, 2048, stream);
        }
        return out;
    }
    static double note(int i, double hz) {
        return Math.sin(2 * Math.PI * hz * i / R);
    }
    static void addCall(short[] data, int start, int[] counts) {
        int pos = start, k = 0;
        for (int length : counts) {
            double hz = new int[] {1400, 2850, 1900, 3600}[k++];
            for (int i = 0; i < length; i++) {
                int wave = (int) (6500 * note(i, hz) * Math.min(1, Math.min(i, length - i) / 150.0));
                data[2 * (pos + i)] += wave;
                data[2 * (pos + i) + 1] -= wave;
            }
            pos += length;
        }
    }
    static void run(File root) throws Exception {
        int n = 12 * R + 57, start = 24 * H, duration = 28 * H, second = 104 * H, var = 216 * H;
        short[] audio = new short[2 * n];
        for (int i = 0; i < n; i++) {
            audio[2 * i] = (short) (2500 * note(i, 260) + (i >= 6 * R ? 2700 * note(i, 680) : 0));
            audio[2 * i + 1] = (short) (1250 * note(i, 375) + (i >= 6 * R ? 3500 * note(i, 870) : 0));
        }
        addCall(audio, start, new int[] {7 * H, 7 * H, 7 * H, 7 * H});
        addCall(audio, second, new int[] {7 * H, 7 * H, 7 * H, 7 * H});
        addCall(audio, var, new int[] {10 * H, 8 * H, 12 * H, 9 * H});
        File take = new File(root, "take.wav");
        try (Wave.Writer w = new Wave.Writer(take, 2)) {
            w.put(audio, n);
        }
        check(Wave.samples(take) == n, "timeline uses stereo frames");
        check(Arrays.equals(audio, read(take)), "stereo round trip");
        File converted = new File(root, "import.wav");
        for (int rate : new int[] {44100, 48000, 96000}) {
            new WavImport(new ByteArrayInputStream(WavImportTest.stereo(rate, 24, false, rate)))
                .convert(converted, WavImport.Channel.LINKED, quiet);
            short[] stereo = read(converted);
            check(stereo.length == 2 * R, "sample-rate conversion");
            for (int j = 0; j < stereo.length; j += 2)
                check(stereo[j] == 8192 && stereo[j + 1] == -4096, "channel order and rate");
        }
        SpectralRegion mask = SpectralRegion.box(
            start, SpectralRegion.heightForHz(1100), start + duration, SpectralRegion.heightForHz(3900));
        File selection = export(take, new File(root, "selection.wav"), start, start + duration, mask);
        short[] part = read(selection);
        double signal = 0, difference = 0;
        for (int i = 0; i < part.length; i += 2) {
            signal += part[i] * (double) part[i];
            double sum = part[i] + part[i + 1];
            difference += sum * sum;
        }
        check(signal > 1e10 && difference < signal * .01, "opposite-polarity selection survives both masks");
        File copy = TakeEditor.copy(take, root, start, start + duration, null, 2048);
        File edit = new File(root, "edit.wav");
        TakeEditor.render(take, edit, TakeEditor.Op.CUT, start, start + duration, null, null, 2048);
        File paste = new File(root, "paste.wav");
        TakeEditor.render(edit, paste, TakeEditor.Op.PASTE, start, start, null, copy, 2048);
        check(Arrays.equals(audio, read(paste)), "ripple cut/paste restores both channels exactly");
        TakeEditor.render(take, edit, TakeEditor.Op.REMOVE, start, start + duration, mask, null, 2048);
        short[] removed = read(edit);
        for (int i = 0; i < part.length; i++)
            check(removed[2 * start + i] + part[i] == audio[2 * start + i], "spectral edit subtracts both");
        int[] refs = {start, start + duration, 8 * R, 9 * R};
        SpectralRegion[] shapes = {mask, null};
        File layers = new File(root, "layers");
        layers.mkdir();
        Analysis.Result basic = Analysis.run(take, layers, refs, shapes, 2048, quiet);
        File index = new File(layers, Occurrences.INDEX);
        List<Occurrences.Item> repeated = Occurrences.find(index, n, 2048, start, start + duration, mask);
        check(repeated.stream().anyMatch(i -> Math.abs(i.start - second) <= H),
            "opposite-polarity exact search");
        List<Occurrences.Item> variants = Variations.find(index, n, 2048, start, start + duration, mask);
        Occurrences.Item stretched =
            variants.stream()
                .filter(i -> Math.abs(i.start - var) < 4 * H && i.end - i.start > duration * 1.2)
                .findFirst()
                .orElseThrow(() -> new AssertionError("duration-varying DTW match: " + variants.size()));
        check(stretched.outline().start == stretched.start && stretched.outline().end == stretched.end,
            "warped outline spans match");
        check(read(export(take, new File(root, "group.wav"), stretched.start, stretched.end,
                       stretched.outline()))
                    .length
                == 2 * (stretched.end - stretched.start),
            "stereo group export");
        List<Occurrences.Item> accepted =
            Arrays.asList(new Occurrences.Item(start, start + duration, mask, true),
                new Occurrences.Item(second, second + duration, mask, false), stretched);
        Learned repeats = Learned.train(take, 2048, accepted, true);
        Learned evolving = Learned.train(
            take, 2048, Collections.singletonList(new Occurrences.Item(8 * R, 9 * R, null, true)), false);
        Analysis.run(take, layers, refs, shapes, 2048, new Learned[] {repeats, evolving}, quiet);
        Analysis.Result back = Analysis.Result.load(new File(layers, "index.bin"));
        check(back.models[0].reviewed && back.models[0].examples == 3 && !back.models[1].reviewed,
            "models survive reopening");
        check(back.models[1].at(2049)[0].length == 2049, "dictionary moves to new FFT grid");
        short[] a = read(new File(layers, Analysis.FILES[1])), b = read(new File(layers, Analysis.FILES[2])),
                rest = read(new File(layers, Analysis.FILES[3]));
        for (int i = 0; i < a.length; i++)
            check(a[i] + b[i] + rest[i] == audio[i], "sample-exact stereo reconstruction");
        double found = 0, leak = 0;
        for (int i = var + H; i < var + 9 * H; i++) {
            found += a[2 * i] * note(i - var, 1400);
            leak += b[2 * i] * note(i - var, 1400);
        }
        check(Math.abs(found) > 1e6 && Math.abs(found) > 4 * Math.abs(leak),
            "group-trained A recovers chirp from mixture");
        check(Arrays.stream(basic.scenes).anyMatch(i -> Math.abs(i - 6 * R) < R),
            "scene boundary at background change");
        // Frequency-bin masks retain holes after a nonlinear warp, including through index serialization.
        BitSet bits = new BitSet();
        int bins = H + 1;
        for (int r = start / H; r < start / H + 28; r++) {
            bits.set(r * bins + 75, r * bins + 80);
            if (r % 4 == 0)
                bits.set(r * bins + 99);
        }
        SpectralRegion painted = new SpectralRegion(SpectralCells.from(bits, 2048, n));
        Variations.Warp warp =
            new Variations.Warp(new int[] {painted.start, (painted.start + painted.end) / 2, painted.end},
                new int[] {var, var + 13 * H, var + 39 * H});
        SpectralRegion warped = painted.warped(warp);
        ByteArrayOutputStream serialized = new ByteArrayOutputStream();
        SpectralRegion.write(new DataOutputStream(serialized), warped);
        SpectralRegion roundTrip =
            SpectralRegion.read(new DataInputStream(new ByteArrayInputStream(serialized.toByteArray())), n);
        check(roundTrip.cells.bits.equals(warped.cells.bits) && roundTrip.start == var
                && roundTrip.end == var + 39 * H,
            "warped paint persistence");
        File dry = new File(root, "antiphase.wav");
        short[] anti = new short[2 * duration];
        for (int i = 0; i < duration; i++) {
            short x = (short) (10000 * note(i, 1275));
            anti[i * 2] = x;
            anti[i * 2 + 1] = (short) -x;
        }
        try (Wave.Writer w = new Wave.Writer(dry, 2)) {
            w.put(anti, duration);
        }
        File out = new File(root, "fx.wav");
        for (Transforms.Effect effect : Transforms.Effect.values()) {
            int value = effect == Transforms.Effect.TRANSPOSE ? -7 : effect.initial;
            Transforms.render(selection, out, null, effect, value, 2048, quiet);
            if (effect != Transforms.Effect.CONVOLVE) {
                Transforms.render(dry, out, null, effect, value, 2048, quiet);
                short[] processed = read(out);
                long power = 0;
                for (int i = 0; i < processed.length; i += 2) {
                    check(Math.abs(processed[i] + processed[i + 1]) <= 1, "Stereo phase " + effect);
                    power += Math.abs(processed[i]);
                }
                check(power > 1000000, "Audible stereo render " + effect);
            }
            check(read(out).length == 2 * Transforms.length(effect, duration, duration, value),
                "stereo transform " + effect);
        }
        System.out.println(
            "Passed linked stereo import, mask, edit, clipboard, export, transform, stem reconstruction, reviewed learning, NMF, DTW and scene checks.");
    }
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("sift-linked-test-");
        try {
            run(root.toFile());
        } finally {
            try (java.util.stream.Stream<Path> files = Files.walk(root)) {
                files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
