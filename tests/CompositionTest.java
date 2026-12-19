package com.s3g.sift;

import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class CompositionTest {
    static final int N = 48000;
    static void check(boolean ok, String msg) {
        if (!ok)
            throw new AssertionError(msg);
    }
    static float[] read(File f) throws Exception {
        try (Wave.Reader r = new Wave.Reader(f)) {
            float[] p = new float[r.count * r.channels];
            r.interleaved(p, r.count, r.channels);
            return p;
        }
    }
    static double projection(float[] p, int from, int to, int hz) {
        double a = 0, b = 0;
        for (int i = from; i < to; i++) {
            double t = 2 * Math.PI * hz * i / N;
            a += p[2 * i] * Math.cos(t);
            b += p[2 * i] * Math.sin(t);
        }
        return 2 * Math.hypot(a, b) / (to - from);
    }
    static void run(File dir) throws Exception {
        File input = new File(dir, "take.wav"), mix = new File(dir, "mix.wav"),
             wet = new File(dir, "wet.wav"), removed = new File(dir, "removed.wav");
        float[] signal = new float[2 * N];
        for (int i = 0; i < N; i++) {
            float v = Wave.quantize(4000 * Math.sin(2 * Math.PI * 1500 * i / N)
                + 1300 * Math.cos(2 * Math.PI * 375 * i / N) + .00390625);
            signal[2 * i] = v;
            signal[2 * i + 1] = -v;
        }
        try (Wave.Writer w = new Wave.Writer(input, 2)) {
            w.put(signal, N);
        }
        for (int fft : new int[] {512, 1024, 2048, 4096, 8192}) {
            DetailAudio.render(input, wet, 37, N - 29, fft, (t, size, g) -> Arrays.fill(g, 1));
            check(Arrays.equals(read(wet), Arrays.copyOfRange(signal, 74, 2 * (N - 29))), "unity at " + fft);
        }
        SpectralRegion outline = SpectralRegion.box(
            6001, SpectralRegion.heightForHz(1250), 28003, SpectralRegion.heightForHz(1800));
        Arrangement a = new Arrangement(dir, N);
        Arrangement.Clip c = a.extract(
            input, new Occurrences.Item(outline.start, outline.end, outline, true), true, 1, 2048, 16, 80);
        a.save();
        a.render(mix, 0, N, false, 2048);
        check(Arrays.equals(signal, read(mix)), "unmoved lift exactly reconstructs source");
        String oldAsset = c.asset;
        a.soften(true, 36);
        check(!oldAsset.equals(c.asset) && a.feathers(c)[0] == 36 && a.feathers(c)[1] == 80,
            "clip re-feather from source");
        a.render(mix, 0, N, false, 2048);
        check(Arrays.equals(signal, read(mix)), "re-feathered lift remains complementary");
        c.at = N - 8000;
        c.hz = 500;
        c.gain = -6;
        Arrangement.Clip other = c.copy();
        other.lift = false;
        other.pitched = true;
        other.semis = 12;
        other.at = 0;
        a.clips.add(other);
        a.selected = 1;
        a.save();
        Arrangement reopened = Arrangement.load(dir, N);
        check(reopened.selected == 1 && reopened.clips.size() == 2 && reopened.clips.get(0).group == 1
                && reopened.current().pitched,
            "restore movable group");
        reopened.render(mix, 0, other.length, true, 2048);
        float[] audio = read(mix);
        check(projection(audio, 3000, 16000, 3000) > 1000 && projection(audio, 3000, 16000, 1500) < 50,
            "pitch ratio, solo and gain");
        reopened.selected = 0;
        reopened.render(mix, c.at, c.at + c.length, true, 2048);
        audio = read(mix);
        check(projection(audio, 3000, 16000, 2000) > 1000 && projection(audio, 3000, 16000, 1500) < 50,
            "linear Hz movement");
        for (int i = 0; i < audio.length; i += 2)
            check(Math.abs(audio[i] + audio[i + 1]) < .02, "linked stereo");
        reopened.render(mix, N - 1000, reopened.frames(), false, 2048);
        check(Wave.samples(mix) == reopened.frames() - N + 1000, "timeline tail");
        GainBrush b = new GainBrush(N, 5000, 39000, null);
        b.fft = 512;
        DetailAudio.Stroke stroke =
            new DetailAudio.Stroke(new int[] {8200, 31000}, new float[] {1500, 1500}, 400, 240, 8, 65, -12);
        b.strokes.add(stroke);
        b.strokes.add(stroke);
        b.render(input, wet, 0, N, GainBrush.Listen.EDITED);
        b.render(input, removed, 0, N, GainBrush.Listen.REMOVED);
        float[] edited = read(wet), diff = read(removed);
        check(projection(edited, 12500, 27000, 1500) < 290 && projection(edited, 12500, 27000, 375) > 1250,
            "stacked gain strokes isolate target");
        for (int i = 0; i < edited.length; i++) {
            check(Math.abs(edited[i] + diff[i] - signal[i]) <= 1 / 256.0, "edited and removed complement");
            if (i < 8000 || i > 80000)
                check(edited[i] == signal[i], "brush passthrough");
        }
        DetailAudio.Stroke dab =
            new DetailAudio.Stroke(new int[] {10000}, new float[] {1500}, 70, 60, 2, 120, -6);
        DetailAudio.Mask m = DetailAudio.brush(Collections.singletonList(dab), 512, false);
        double[] g = new double[257];
        m.frame(10000, 512, g);
        double core = g[16], edge = g[17];
        m.frame(10128, 512, g);
        check(core < edge && edge < 1 && g[16] > core && g[16] < 1,
            "independent feather axes and dense edit grid");
        // Dense wand and fine-grid masks survive disk storage, clip extraction and spectral cut/paste.
        try (Wave.Reader in = new Wave.Reader(input);
             Spectrum.Pair pair = new Spectrum.Pair(in, new Spectrum(512))) {
            SpectralPaint paint = new SpectralPaint(pair, 0, 24000, -55);
            SpectralPaint.WandSelection wand = paint.wand(
                20000, SpectralRegion.heightForHz(1500), new SpectrumViewRange(N), 1000, .01f, true, 12);
            SpectralRegion mask = paint.combine(wand.cells, null, SpectralPaint.Blend.NEW);
            check(mask.cells.hop == 64 && mask.cells.bins == 257
                    && mask.contains(20000, SpectralRegion.heightForHz(1500)),
                "dense wand index and geometry");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            SpectralRegion.write(new DataOutputStream(bytes), mask);
            SpectralRegion restored =
                SpectralRegion.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), N);
            check(restored.cells.hop == 64 && restored.cells.bits.equals(mask.cells.bits),
                "dense mask persistence");
            File clip = TakeEditor.copy(input, dir, mask.start, mask.end, restored, 8192);
            File cut = new File(dir, "cut.wav");
            TakeEditor.render(input, cut, TakeEditor.Op.CUT, mask.start, mask.end, restored, null, 2048);
            TakeEditor.paste(cut, mix, clip, mask.start, 0, true, 2048);
            check(Arrays.equals(signal, read(mix)), "dense-mask cut and paste");
        }
        System.out.println(
            "PASS exact lift, persisted group, solo, Hz and semitone transforms, stereo, timeline extension, five detail hops, feather and complementary brush.");
    }
    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("sift-compose").toFile();
        try {
            run(dir);
        } finally {
            try (java.util.stream.Stream<Path> s = Files.walk(dir.toPath())) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
