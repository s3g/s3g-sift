package com.s3g.sift;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.*;

/** A time-shifted example. The polygon is shared until it is needed for audition or export. */
final class Occurrences {
    static final class Item {
        final int start, end;
        final SpectralRegion region;
        final boolean seed;
        final Variations.Warp warp;
        private SpectralRegion aligned;
        boolean included = true;
        int similarity = 100;
        Item(int start, int end, SpectralRegion region, boolean seed) {
            this(start, end, region, seed, null);
        }
        Item(int start, int end, SpectralRegion region, boolean seed, Variations.Warp warp) {
            this.warp = warp;
            this.start = start;
            this.end = end;
            this.region = region;
            this.seed = seed;
        }
        SpectralRegion outline() {
            if (warp != null && region != null) {
                if (aligned == null)
                    aligned = region.warped(warp);
                return aligned;
            }
            return region == null || region.start == start ? region : region.shifted(start - region.start);
        }
    }
    static final String INDEX = "search.bin";

    // Half-dB log magnitudes, stored per native bin and hop. Memory mapping avoids a take-sized Java heap.
    static void writeFrame(OutputStream out, double[] magnitudes, byte[] bytes, int size) throws IOException {
        encodeFrame(magnitudes, bytes, size);
        out.write(bytes);
    }
    static void encodeFrame(double[] magnitudes, byte[] bytes, int size) {
        double scale = 1 / (32768 * size * .32);
        for (int k = 0; k < bytes.length; k++)
            bytes[k] = (byte) Math.min(
                255, Math.max(0, 192 + 40 * Math.log10(Math.max(1e-8, magnitudes[k] * scale))));
    }
    static void ensureIndex(File audio, File index, int size) throws IOException {
        Spectrum fft = new Spectrum(size);
        try (Wave.Reader in = new Wave.Reader(audio); Spectrum.Pair pair = new Spectrum.Pair(in, fft)) {
            long expected = ((in.count + fft.hop - 1L) / fft.hop) * fft.bins;
            if (index.length() == expected)
                return;
            File temp = File.createTempFile("search-", ".part", index.getParentFile());
            try {
                try (OutputStream out = new BufferedOutputStream(new FileOutputStream(temp))) {
                    double[] bins = new double[fft.bins];
                    byte[] bytes = new byte[fft.bins];
                    for (int p = 0; p < in.count; p += fft.hop) {
                        pair.frame(bins);
                        writeFrame(out, bins, bytes, size);
                    }
                }
                Takes.move(temp, index);
            } finally {
                temp.delete();
            }
        }
    }
    static List<Item> find(File index, int samples, int size, int from, int to, SpectralRegion shape)
        throws IOException {
        return new Search(index, samples, size, from, to, shape).at(DEFAULT_SIMILARITY);
    }
    static final int MIN_SIMILARITY = 40, DEFAULT_SIMILARITY = 64;
    static final class Search {
        final List<Item> candidates;
        final SpectralRegion shape;
        final byte[] mask;
        final int maskSize;
        int reviewVersion;
        Search(File index, int samples, int size, int from, int to, SpectralRegion shape) throws IOException {
            this.shape = shape;
            candidates = ranked(index, samples, size, from, to, shape);
            maskSize = shape == null ? 1 : 256;
            mask = new byte[maskSize * maskSize];
            for (int y = 0; y < maskSize; y++)
                for (int x = 0; x < maskSize; x++)
                    if (shape == null || shape.contains(from + (int)((x + .5) * (to - from) / maskSize),
                        (float)(shape.low + (y + .5) * (shape.high - shape.low) / maskSize)))
                        mask[y * maskSize + x] = (byte)255;
        }
        List<Item> at(int cutoff) {
            List<Item> result = new ArrayList<>();
            for (Item item : candidates)
                if (item.seed || item.similarity >= cutoff) result.add(item);
            return result;
        }
        // One lookup per display column. The shader reuses it while the cutoff moves.
        byte[] columns(SpectrumViewRange view, int width, boolean showSeed) {
            byte[] out = new byte[2 * width];
            for (Item hit : candidates) {
                if ((hit.seed && !showSeed) || !hit.included || hit.end <= view.from || hit.start >= view.to) continue;
                int left = Math.max(0, (int)Math.floor(view.timeFraction(hit.start) * width));
                int right = Math.min(width, (int)Math.ceil(view.timeFraction(hit.end) * width));
                for (int x = left; x < right; x++) {
                    double phase = (view.timeAt((x + .5) / width) - hit.start) / (hit.end - hit.start);
                    if (phase < 0 || phase >= 1) continue;
                    out[x * 2] = (byte)(hit.seed ? 255 : hit.similarity);
                    out[x * 2 + 1] = (byte)Math.round(phase * 255);
                }
            }
            return out;
        }
    }
    private static List<Item> ranked(File index, int samples, int size, int from, int to, SpectralRegion shape)
        throws IOException {
        if (from < 0 || to <= from || to > samples)
            throw new IOException("Select a sound first");
        int hop = size / 2, bins = hop + 1, frames = (samples + hop - 1) / hop;
        try (RandomAccessFile in = new RandomAccessFile(index, "r")) {
            if (in.length() != (long) frames * bins)
                throw new IOException("Incomplete search index");
            ByteBuffer data = in.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, in.length());
            Template query = new Template(data, from, to, shape, hop, bins, frames);
            int duration = to - from, phase = from % hop;
            int count = (samples - duration - phase) / hop + 1;
            List<Candidate> candidates = new ArrayList<>();
            double[] scores = new double[count];
            for (int i = 0; i < count; i++) {
                int start = i * hop + phase;
                if (start < to && start + duration > from)
                    continue;
                scores[i] = query.score(data, i, bins);
            }
            for (int i = 0; i < count; i++) {
                if (scores[i] * 100 >= MIN_SIMILARITY && (i == 0 || scores[i] >= scores[i - 1])
                    && (i + 1 == count || scores[i] >= scores[i + 1]))
                    candidates.add(new Candidate(i * hop + phase, scores[i]));
            }
            candidates.sort((a, b) -> Double.compare(b.score, a.score));
            TreeMap<Integer, Item> accepted = new TreeMap<>();
            accepted.put(from, new Item(from, to, shape, true));
            for (Candidate c : candidates) {
                Map.Entry<Integer, Item> earlier = accepted.floorEntry(c.start),
                                         later = accepted.ceilingEntry(c.start);
                if (earlier != null && earlier.getValue().end > c.start
                    || later != null && c.start + duration > later.getKey())
                    continue;
                Item item = new Item(c.start, c.start + duration, shape, false);
                item.similarity = (int)Math.floor(100 * c.score);
                accepted.put(c.start, item);
            }
            return new ArrayList<>(accepted.values());
        }
    }
    private static final class Candidate {
        final int start;
        final double score;
        Candidate(int start, double score) {
            this.start = start;
            this.score = score;
        }
    }
    // Describe the spectral peaks inside the actual outline at successive points in the example.
    // Compare their level pattern and local peak contrast, allowing a quieter/louder recurrence.
    static final class Template {
        final int[] offsets, levels, contrasts;
        int used;
        Template(ByteBuffer data, int from, int to, SpectralRegion region, int hop, int bins, int frames)
            throws IOException {
            this(data, from, to, region, hop, bins, frames, false);
        }
        Template(ByteBuffer data, int from, int to, SpectralRegion region, int hop, int bins, int frames,
            boolean allowQuiet) throws IOException {
            int first = from / hop, last = Math.min(frames - 1, (to - 1) / hop);
            int slices = Math.min(12, last - first + 1);
            offsets = new int[slices * 8];
            levels = new int[offsets.length];
            contrasts = new int[offsets.length];
            SpectralRegion.Mask mask = region == null ? null : region.new Mask(hop * 2);
            int[] strength = new int[bins];
            for (int s = 0; s < slices; s++) {
                int frame = slices == 1
                    ? first
                    : first + (int) Math.round((last - first) * s / (double) (slices - 1));
                int base = frame * bins;
                if (mask != null)
                    mask.at(Math.max(from, Math.min(to - 1, frame * hop)));
                for (int k = 0; k < bins; k++) {
                    int value = data.get(base + k) & 255;
                    strength[k] = mask != null && mask.weights[k] <= 0 ? 0 : value;
                }
                int top = 0;
                for (int peak = 0; peak < 8; peak++) {
                    int k = 0;
                    for (int b = 1; b < bins; b++)
                        if (strength[b] > strength[k])
                            k = b;
                    int level = strength[k];
                    if (peak == 0)
                        top = level;
                    if (level < 12 || level < top - 36)
                        break;
                    levels[used] = level;
                    offsets[used] = (frame - first) * bins + k;
                    contrasts[used++] = contrast(data, base, k, bins, level);
                    Arrays.fill(strength, Math.max(0, k - 2), Math.min(bins, k + 3), 0);
                }
            }
            if (used == 0 && !allowQuiet)
                throw new IOException("The example contains too little sound to match");
        }
        private static int contrast(ByteBuffer data, int base, int k, int bins, int level) {
            int left = data.get(base + Math.max(0, k - 3)) & 255,
                right = data.get(base + Math.min(bins - 1, k + 3)) & 255;
            return level - (left + right) / 2;
        }
        double score(ByteBuffer data, int first, int bins) {
            int base = first * bins;
            double sum = 0, squares = 0, shapeError = 0;
            for (int i = 0; i < used; i++) {
                int at = base + offsets[i], value = data.get(at) & 255, delta = value - levels[i],
                    k = offsets[i] % bins;
                sum += delta;
                squares += delta * delta;
                shapeError += Math.min(64, Math.abs(contrast(data, at - k, k, bins, value) - contrasts[i]));
            }
            double gain = sum / used, variation = Math.sqrt(Math.max(0, squares / used - gain * gain));
            double loss = variation + .75 * shapeError / used + .9 * Math.max(0, Math.abs(gain) - 16);
            return Math.exp(-loss / 31);
        }
    }
}
