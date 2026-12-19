package com.s3g.sift;

import java.io.*;
import java.util.*;

/** Immutable native FFT cells. Runs preserve holes and separate islands through shifts and FFT changes. */
final class SpectralCells {
    final int size, hop, bins, origin, start, end, minBin, maxBin;
    final BitSet bits;
    static int runEnd(BitSet bits, int first, int limit) {
        if (!bits.get(limit - 1))
            return bits.nextClearBit(first);
        int p = first + 1;
        while (p < limit && bits.get(p))
            p++;
        return p;
    }
    private SpectralCells(int size, int hop, int origin, int start, int end, int min, int max, BitSet bits) {
        this.size = size;
        this.hop = hop;
        bins = size / 2 + 1;
        this.origin = origin;
        this.start = start;
        this.end = end;
        minBin = min;
        maxBin = max;
        this.bits = bits;
    }
    static SpectralCells from(BitSet source, int size, int total) {
        return from(source, size, size / 2, total);
    }
    static SpectralCells from(BitSet source, int size, int hop, int total) {
        if (source.isEmpty())
            return null;
        int bins = size / 2 + 1, first = source.nextSetBit(0) / bins, last = (source.length() - 1) / bins;
        BitSet cropped = source.get(first * bins, (last + 1) * bins);
        int min = bins, max = 0;
        for (int p = cropped.nextSetBit(0); p >= 0;) {
            int k = p % bins, q = runEnd(cropped, p, p - k + bins);
            min = Math.min(min, k);
            max = Math.max(max, k + q - p - 1);
            p = cropped.nextSetBit(q);
        }
        int end = (last + 1) * hop >= total ? total : Math.min(total, last * hop + hop / 2);
        return new SpectralCells(
            size, hop, first * hop, Math.max(0, first * hop - hop / 2), end, min, max, cropped);
    }
    SpectralCells warped(Variations.Warp warp) {
        int a = warp.at(start), b = warp.at(end),
            center = a + Math.min(origin - start, Math.max(0, b - a - 1));
        int count = Math.max(1, (b - center + hop / 2 - 1) / hop + 1);
        BitSet grid = new BitSet();
        for (int r = 0; r < count; r++) {
            int pos = center + r * hop;
            if (pos >= b + hop / 2)
                break;
            int row = r == 0
                ? 0
                : pos + hop >= b + hop / 2 ? rows() - 1 : rowAt(warp.inverse(Math.min(b - 1, pos)));
            int old = row * bins;
            for (int p = bits.nextSetBit(old); p >= old && p < old + bins;) {
                int q = runEnd(bits, p, old + bins);
                grid.set(r * bins + p - old, r * bins + q - old);
                p = bits.nextSetBit(q);
            }
        }
        return new SpectralCells(size, hop, center, a, b, minBin, maxBin, grid);
    }
    SpectralCells clipped(int from, int to) {
        return new SpectralCells(
            size, hop, origin, Math.max(start, from), Math.min(end, to), minBin, maxBin, bits);
    }
    SpectralCells shifted(int delta) {
        return new SpectralCells(size, hop, origin + delta, start + delta, end + delta, minBin, maxBin, bits);
    }
    float edge(int k, boolean upper) {
        return SpectralRegion.heightForHz(
            Math.max(0, Math.min(bins - 1, k + (upper ? .5 : -.5))) * Wave.RATE / size);
    }
    int rows() {
        return (bits.length() + bins - 1) / bins;
    }
    int rowAt(int sample) {
        return Math.max(0, Math.min(rows() - 1, Math.floorDiv(sample - origin + hop / 2, hop)));
    }
    boolean contains(int sample, float height) {
        int k = (int) Math.round(SpectralRegion.hzForHeight(height) * size / Wave.RATE);
        return sample >= start && sample < end && k >= 0 && k < bins && bits.get(rowAt(sample) * bins + k);
    }
    void weights(int center, int target, int step, double[] weights) {
        int th = target / 2, lo = Math.max(start, center - step / 2), hi = Math.min(end, center + step / 2);
        if (lo >= hi)
            return;
        int first = rowAt(lo), last = rowAt(hi - 1);
        for (int r = first; r <= last; r++) {
            int a = Math.max(lo, origin + r * hop - hop / 2),
                b = Math.min(hi, r == rows() - 1 ? end : origin + r * hop + hop / 2);
            double fraction = (b - a) / (double) step;
            if (fraction <= 0)
                continue;
            int base = r * bins;
            for (int p = bits.nextSetBit(base); p >= base && p < base + bins;) {
                int q = runEnd(bits, p, base + bins), k = p - base, j = q - base;
                if (size == target) {
                    for (int i = k; i < j; i++)
                        weights[i] += fraction;
                } else {
                    double lower = Math.max(0, k - .5) * target / size,
                           upper = Math.min(bins - 1, j - .5) * target / size;
                    int left = Math.max(0, (int) Math.floor(lower + .5)),
                        right = Math.min(th, (int) Math.ceil(upper + .5) - 1);
                    for (int i = left; i <= right; i++) {
                        double l = Math.max(0, i - .5), u = Math.min(th, i + .5);
                        weights[i] +=
                            fraction * Math.max(0, Math.min(u, upper) - Math.max(l, lower)) / (u - l);
                    }
                }
                p = bits.nextSetBit(q);
            }
        }
    }
    void write(DataOutput out) throws IOException {
        out.writeInt(hop == size / 8 ? -size : size);
        out.writeInt(origin);
        out.writeInt(start);
        out.writeInt(end);
        byte[] data = bits.toByteArray();
        out.writeInt(data.length);
        out.write(data);
    }
    static SpectralCells read(DataInput in, int total) throws IOException {
        int size = in.readInt(), origin = in.readInt(), start = in.readInt(), end = in.readInt(),
            length = in.readInt();
        boolean dense = size < 0;
        if (dense)
            size = -size;
        if (!(Spectrum.supported(size) || dense && (size == 512 || size == 1024)) || start < 0 || start >= end
            || end > total || Math.abs((long) origin - start) > size / 2)
            throw new IOException("Invalid cell selection");
        int hop = dense ? size / 8 : size / 2, bins = size / 2 + 1,
            cap = (int) (((long) (end - start) / hop + 3) * bins + 7 >> 3);
        if (length <= 0 || length > cap)
            throw new IOException("Invalid selection data");
        byte[] data = new byte[length];
        in.readFully(data);
        BitSet bits = BitSet.valueOf(data);
        if (bits.isEmpty() || bits.nextSetBit(0) >= bins)
            throw new IOException("Empty selection data");
        int rows = (bits.length() + bins - 1) / bins;
        long last = (long) origin + (rows - 1L) * hop;
        if (last >= end + hop / 2L || last + hop < end)
            throw new IOException("Invalid selection span");
        int min = bins, max = 0;
        for (int p = bits.nextSetBit(0); p >= 0;) {
            int k = p % bins, q = runEnd(bits, p, p - k + bins);
            min = Math.min(min, k);
            max = Math.max(max, k + q - p - 1);
            p = bits.nextSetBit(q);
        }
        return new SpectralCells(size, hop, origin, start, end, min, max, bits);
    }
}
