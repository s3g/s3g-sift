package com.s3g.sift;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.util.*;

/** Raster tools operate on the same half-dB FFT index as Find All. */
final class SpectralPaint {
    enum Blend { NEW, ADD, SUBTRACT }
    final int size, hop, bins, total, frames, low, high, threshold;
    private ByteBuffer index;
    private Spectrum.Pair detail;
    private final LinkedHashMap<Integer, byte[][]> tiles = new LinkedHashMap<>(16, .75f, true);
    private double[] magnitude;
    private SpectralPaint(int total, int size, int hop, int lowHz, int highHz, int floorDb)
        throws IOException {
        this.size = size;
        this.hop = hop;
        bins = size / 2 + 1;
        this.total = total;
        frames = (total + hop - 1) / hop;
        low = lowHz <= 0 ? 0 : (int) Math.ceil(lowHz * (double) size / Wave.RATE + .5);
        high = highHz >= Wave.RATE / 2 ? bins - 1 : (int) Math.floor(highHz * (double) size / Wave.RATE - .5);
        threshold = 192 + floorDb * 2;
        if (low > high)
            throw new IOException("Frequency range is narrower than an FFT bin");
    }
    SpectralPaint(Spectrum.Pair detail, int lowHz, int highHz, int floorDb) throws IOException {
        this(detail.count, detail.first.size, detail.first.size / 8, lowHz, highHz, floorDb);
        this.detail = detail;
        magnitude = new double[bins];
    }
    SpectralPaint(File file, int total, int size, int lowHz, int highHz, int floorDb) throws IOException {
        this(total, size, size / 2, lowHz, highHz, floorDb);
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            if (in.length() != (long) frames * bins)
                throw new IOException("Incomplete spectral index");
            index = in.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, in.length());
        }
    }
    private int frame(int sample) {
        return Math.max(0, Math.min(frames - 1, (sample + hop / 2) / hop));
    }
    private boolean loud(int f, int k) {
        return level(f, k) >= threshold;
    }
    private int level(int f, int k) {
        if (index != null)
            return index.get(f * bins + k) & 255;
        // Visit only the frames the gesture queries. Keep bounded tiles when a wand
        // follows a long connected sound or a field take is zoomed out.
        int id = f / 32;
        byte[][] tile = tiles.get(id);
        if (tile == null) {
            try {
                int first = id * 32;
                tile = new byte[Math.min(32, frames - first)][bins];
                Spectrum.Pair.Display display = detail.new Display(first * hop, hop);
                for (byte[] row : tile) {
                    display.read(magnitude);
                    Occurrences.encodeFrame(magnitude, row, size);
                }
                if (tiles.size() >= 12)
                    tiles.remove(tiles.keySet().iterator().next());
                tiles.put(id, tile);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return tile[f % 32][k] & 255;
    }
    BitSet brush(int[] samples, float[] bands, int radiusTime, float radiusBand, boolean gate) {
        BitSet out = new BitSet();
        for (int i = 0; i < samples.length; i++) {
            int j = Math.max(0, i - 1);
            double x0 = samples[j] / (double) radiusTime, x1 = samples[i] / (double) radiusTime;
            double y0 = bands[j] / radiusBand, y1 = bands[i] / radiusBand, dx = x1 - x0, dy = y1 - y0,
                   dist = dx * dx + dy * dy;
            int first = frame(Math.min(samples[j], samples[i]) - radiusTime),
                last = frame(Math.max(samples[j], samples[i]) + radiusTime);
            for (int f = first; f <= last; f++) {
                double x = f * hop / (double) radiusTime;
                double ta = 0, tb = 1;
                if (dx != 0) {
                    double a = (x - 1 - x0) / dx, b = (x + 1 - x0) / dx;
                    ta = Math.max(0, Math.min(a, b));
                    tb = Math.min(1, Math.max(a, b));
                }
                if (ta > tb)
                    continue;
                double a = y0 + dy * ta, b = y0 + dy * tb;
                int from = Math.max(low,
                    (int) Math.floor(
                        SpectralRegion.hzForHeight(Math.max(0, (Math.min(a, b) - 1) * radiusBand)) * size
                        / Wave.RATE));
                int to = Math.min(high,
                    (int) Math.ceil(SpectralRegion.hzForHeight(Math.min(1, (Math.max(a, b) + 1) * radiusBand))
                        * size / Wave.RATE));
                for (int k = from; k <= to; k++) {
                    double y = SpectralRegion.heightForHz(k * (double) Wave.RATE / size) / radiusBand;
                    double t =
                        dist == 0 ? 0 : Math.max(0, Math.min(1, ((x - x0) * dx + (y - y0) * dy) / dist));
                    double ex = x - x0 - t * dx, ey = y - y0 - t * dy;
                    if (ex * ex + ey * ey <= 1 && (!gate || loud(f, k)))
                        out.set(f * bins + k);
                }
            }
        }
        return out;
    }
    static final class WandSelection {
        final BitSet cells;
        final int seedLevel, floor;
        final boolean snapped;
        WandSelection(BitSet cells, int seedLevel, int floor, boolean snapped) {
            this.cells = cells;
            this.seedLevel = seedLevel;
            this.floor = floor;
            this.snapped = snapped;
        }
        String readout() {
            return (snapped ? "Snap " : "Tap ") + db(seedLevel) + " · floor " + db(floor) + " dBFS";
        }
    }
    private static String db(int level) {
        return String.format(Locale.US, "%.1f", (level - 192) / 2.0);
    }

    WandSelection wand(int sample, float band, SpectrumViewRange view, int timeReach, float bandReach,
        boolean auto, int spreadDb) throws IOException {
        int f = frame(sample), k = (int) Math.round(SpectralRegion.hzForHeight(band) * size / Wave.RATE);
        int first = frame(view.from), last = frame(view.to - 1);
        int bottom =
            Math.max(low, (int) Math.ceil(SpectralRegion.hzForHeight(view.low) * size / Wave.RATE - 1e-5));
        int top =
            Math.min(high, (int) Math.floor(SpectralRegion.hzForHeight(view.high) * size / Wave.RATE + 1e-5));
        if (k < bottom || k > top)
            throw new IOException("Tap inside the frequency range");
        f = Math.max(first, Math.min(last, f));
        // A fingertip on a whole-take view can span seconds. Keep the search local in time.
        timeReach = Math.min(timeReach, Wave.RATE / 8);
        int seedF = f, seedK = k, strongest = level(f, k);
        // Index bytes represent half-dB steps above -96 dBFS. Exclude the quantized noise floor.
        int minimum = auto ? 12 : threshold;
        double best = Double.NEGATIVE_INFINITY;
        int lo = Math.max(bottom,
            Math.min(k, (int) Math.ceil(SpectralRegion.hzForHeight(band - bandReach) * size / Wave.RATE)));
        int hi = Math.min(top,
            Math.max(k, (int) Math.floor(SpectralRegion.hzForHeight(band + bandReach) * size / Wave.RATE)));
        int left = Math.max(first, Math.min(f, frame(sample - timeReach)));
        int right = Math.min(last, Math.max(f, frame(sample + timeReach)));
        for (int j = lo; j <= hi; j++) {
            double dy =
                j == k ? 0 : (SpectralRegion.heightForHz(j * (double) Wave.RATE / size) - band) / bandReach;
            for (int i = left; i <= right; i++) {
                double dx = i == f ? 0 : (i * (double) hop - sample) / timeReach;
                double distance = Math.sqrt(dx * dx + dy * dy);
                if (distance > 1)
                    continue;
                int energy = level(i, j);
                strongest = Math.max(strongest, energy);
                if (energy < minimum)
                    continue;
                // In Auto a candidate at the rim must be 12 dB stronger to win over the tap.
                // Fixed selects the nearest qualifying bin, with energy breaking ties.
                double score = auto ? energy - 24 * distance : -distance;
                if (score > best || (score == best && energy > level(seedF, seedK))) {
                    best = score;
                    seedF = i;
                    seedK = j;
                }
            }
        }
        if (best == Double.NEGATIVE_INFINITY) {
            if (strongest == 0)
                throw new IOException("No measurable sound here · tap closer");
            if (auto)
                throw new IOException("Peak " + db(strongest) + " dBFS · tap closer");
            throw new IOException("Peak " + db(strongest) + " dBFS · lower floor or use Auto");
        }
        int seedLevel = level(seedF, seedK);
        int floor = auto ? Math.max(minimum, seedLevel - 2 * spreadDb) : threshold;
        return new WandSelection(
            grow(seedF, seedK, first, last, bottom, top, floor), seedLevel, floor, seedF != f || seedK != k);
    }

    private BitSet grow(int f, int k, int first, int last, int bottom, int top, int floor) {
        BitSet out = new BitSet();
        int[] stack = new int[128];
        int count = 0;
        int a = k, b = k;
        while (a > bottom && level(f, a - 1) >= floor)
            a--;
        while (b < top && level(f, b + 1) >= floor)
            b++;
        out.set(f * bins + a, f * bins + b + 1);
        stack[count++] = f;
        stack[count++] = a;
        stack[count++] = b;
        while (count > 0) {
            int right = stack[--count], left = stack[--count], row = stack[--count];
            for (int direction = -1; direction <= 1; direction += 2) {
                int n = row + direction;
                if (n < first || n > last)
                    continue;
                int base = n * bins;
                for (int q = Math.max(bottom, left - 1); q <= Math.min(top, right + 1); q++) {
                    if (out.get(base + q) || level(n, q) < floor)
                        continue;
                    a = q;
                    b = q;
                    while (a > bottom && !out.get(base + a - 1) && level(n, a - 1) >= floor)
                        a--;
                    while (b < top && !out.get(base + b + 1) && level(n, b + 1) >= floor)
                        b++;
                    out.set(base + a, base + b + 1);
                    if (count + 3 > stack.length)
                        stack = Arrays.copyOf(stack, stack.length * 2);
                    stack[count++] = n;
                    stack[count++] = a;
                    stack[count++] = b;
                    q = b;
                }
            }
        }
        return out;
    }
    SpectralRegion combine(BitSet stroke, SpectralRegion previous, Blend blend) throws IOException {
        if (stroke.isEmpty())
            throw new IOException("No cells in this stroke · widen the brush or lower the threshold");
        BitSet mask = stroke;
        if (blend != Blend.NEW && previous != null) {
            mask = new BitSet();
            SpectralCells cells = previous.cells;
            if (cells != null && cells.size == size && cells.hop == hop && cells.origin % hop == 0) {
                int offset = (cells.origin / hop) * bins;
                for (int p = cells.bits.nextSetBit(0); p >= 0;) {
                    int q = cells.bits.nextClearBit(p);
                    int from = Math.max(0, offset + p), to = Math.min(frames * bins, offset + q);
                    if (from < to)
                        mask.set(from, to);
                    p = cells.bits.nextSetBit(q);
                }
            } else {
                SpectralRegion.Mask old = previous.new Mask(size, hop);
                for (int row = frame(previous.start); row <= frame(previous.end); row++) {
                    old.at(row * hop);
                    for (int k = 0; k < bins; k++)
                        if (old.weights[k] >= .5)
                            mask.set(row * bins + k);
                }
            }
            if (blend == Blend.ADD)
                mask.or(stroke);
            else
                mask.andNot(stroke);
        } else if (blend == Blend.SUBTRACT)
            return null;
        SpectralCells cells = SpectralCells.from(mask, size, hop, total);
        return cells == null ? null : new SpectralRegion(cells);
    }
}
