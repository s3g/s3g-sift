package com.s3g.sift;

import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class PaintTest {
    static void check(boolean v, String msg) {
        if (!v)
            throw new AssertionError(msg);
    }
    static void wandSensitivity(File dir, int size) throws Exception {
        int hop = size / 2, bins = hop + 1, n = 22, f = 8, k = 80;
        SpectrumViewRange view = new SpectrumViewRange(n * hop);
        // Quiet ridge at -64 dBFS, a connected skirt at -79, a loud but disconnected event later.
        byte[] grid = new byte[n * bins];
        for (int i = 3; i <= 13; i++) {
            grid[i * bins + k] = 64;
            grid[i * bins + k + 1] = 34;
        }
        grid[(f + 8) * bins + k] = (byte) 160;
        File file = new File(dir, "wand-grid-" + size);
        Files.write(file.toPath(), grid);
        SpectralPaint p = new SpectralPaint(file, view.total, size, 0, Wave.RATE / 2, -48);
        float direct = SpectralRegion.heightForHz(k * (double) Wave.RATE / size);
        float off = SpectralRegion.heightForHz((k - 2) * (double) Wave.RATE / size);
        float reach = (direct - off) * 1.4f;
        SpectralPaint.WandSelection pick = p.wand(f * hop, off, view, hop, reach, true, 12);
        check(pick.snapped && pick.seedLevel == 64 && pick.floor == 40 && pick.cells.cardinality() == 11
                && pick.cells.get(f * bins + k),
            "auto acquires quiet nearby ridge only");
        check(p.wand(f * hop, direct, view, 0, 0, true, 18).cells.cardinality() == 22,
            "wider spread picks up quieter skirt");
        try {
            p.wand(f * hop, off, view, 0, 0, true, 12);
            throw new AssertionError("zero tap reach");
        } catch (IOException e) {
            check(e.getMessage().contains("No measurable sound"), "silence feedback");
        }
        try {
            p.wand(f * hop, off, view, hop, reach, false, 12);
            throw new AssertionError("fixed floor respected");
        } catch (IOException e) {
            check(e.getMessage().contains("-64.0 dBFS"), "fixed miss reports nearby level");
        }
        p = new SpectralPaint(file, view.total, size, 0, Wave.RATE / 2, -70);
        check(p.wand(f * hop, off, view, hop, reach, false, 12).cells.equals(pick.cells),
            "fixed snaps to qualifying cell");
        check(!p.wand(f * hop, direct, view, hop, reach, false, 12).snapped, "fixed keeps qualifying tap");
    }
    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("sift-paint").toFile();
        try {
            File wav = new File(dir, "take.wav");
            EditorTest.fixture(wav);
            for (int size : new int[] {2048, 4096, 8192}) {
                wandSensitivity(dir, size);
                SpectrumViewRange view = new SpectrumViewRange(EditorTest.N);
                File index = new File(dir, "search-" + size);
                Occurrences.ensureIndex(wav, index, size);
                int hop = size / 2;
                SpectralPaint p = new SpectralPaint(index, EditorTest.N, size, 850, 2100, -40);
                int seed = EditorTest.FIRST + EditorTest.D / 2;
                double hz = 1100 + 1300 * (seed - EditorTest.FIRST) / (double) Wave.RATE;
                BitSet connected = p.wand(seed, SpectralRegion.heightForHz(hz), view, 0, 0, false, 12).cells;
                SpectralRegion wand = p.combine(connected, null, SpectralPaint.Blend.NEW);
                check(wand.contains(seed, SpectralRegion.heightForHz(hz))
                        && !wand.contains(seed, SpectralRegion.heightForHz(280)),
                    "wand respects frequency gate");
                check(wand.start >= EditorTest.FIRST - 2 * hop
                        && wand.end <= EditorTest.FIRST + EditorTest.D + 2 * hop,
                    "wand stops at quiet gap");
                boolean rejected = false;
                try {
                    p.wand(seed, SpectralRegion.heightForHz(280), view, hop, .1f, true, 12);
                } catch (IOException e) {
                    rejected = true;
                }
                check(rejected, "out-of-range seed");
                SpectralPaint high = new SpectralPaint(index, EditorTest.N, size, 0, 24000, -1);
                rejected = false;
                try {
                    high.wand(seed, SpectralRegion.heightForHz(hz), view, 0, 0, false, 12);
                } catch (IOException e) {
                    rejected = true;
                }
                check(rejected, "high amplitude threshold rejects seed");
                SpectralPaint paint = new SpectralPaint(index, EditorTest.N, size, 0, 24000, -40);
                float band = SpectralRegion.heightForHz(4000);
                BitSet stroke = paint.brush(
                    new int[] {seed - hop, seed + hop}, new float[] {band, band}, hop * 2, .025f, false);
                check(!stroke.isEmpty()
                        && paint.brush(new int[] {seed}, new float[] {band}, hop * 2, .025f, true).isEmpty(),
                    "brush gate filters quiet frequencies");
                SpectralRegion added = paint.combine(stroke, wand, SpectralPaint.Blend.ADD);
                check(added.contains(seed, band) && added.contains(seed, SpectralRegion.heightForHz(hz))
                        && !added.contains(seed, SpectralRegion.heightForHz(2600)),
                    "separate islands");
                SpectralRegion minus = paint.combine(stroke, added, SpectralPaint.Blend.SUBTRACT);
                check(!minus.contains(seed, band) && minus.contains(seed, SpectralRegion.heightForHz(hz)),
                    "subtract keeps other island");
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                SpectralRegion.write(new DataOutputStream(bytes), added);
                SpectralRegion back = SpectralRegion.read(
                    new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), EditorTest.N);
                check(
                    back.shifted(731).contains(seed + 731, band) && back.cells.bits.equals(added.cells.bits),
                    "serialization and off-grid shift");
                SpectralRegion.Mask other = back.new Mask(size == 8192 ? 2048 : 8192);
                other.at(seed);
                check(other.weights[(int) Math.round(4000.0 * other.size / Wave.RATE)] > .7
                        && other.weights[(int) Math.round(2600.0 * other.size / Wave.RATE)] == 0,
                    "mask translates across FFT sizes");
                File out = new File(dir, "out-" + size);
                out.mkdir();
                Analysis.run(wav, out, new int[] {wand.start, wand.end, -1, -1},
                    new SpectralRegion[] {wand, null}, size, n -> {});
                check(Analysis.Result.load(new File(out, "index.bin"))
                          .regions[0]
                          .cells.bits.equals(wand.cells.bits),
                    "mask survives learning");
                List<Occurrences.Item> items =
                    Occurrences.find(index, EditorTest.N, size, wand.start, wand.end, wand);
                check(items.size() >= 2, "wand can find repeats");
                File clip = TakeEditor.copy(wav, dir, wand.start, wand.end, wand, size);
                short[] pcm = EditorTest.read(clip);
                long energy = 0;
                for (short v : pcm)
                    energy += v * (long) v;
                check(energy > 10000L * pcm.length, "audible masked export");
                System.out.println(
                    "FFT " + size + " passed wand, brush, learn, find, export and persistence");
            }
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(dir.toPath())) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
