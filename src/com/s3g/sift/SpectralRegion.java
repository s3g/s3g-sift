package com.s3g.sift;

import java.io.*;
import java.util.*;

/** A closed polygon in source samples and the spectrogram's log-frequency coordinate. */
final class SpectralRegion {
    static final int MAX_POINTS = 256;
    private static final double LOG_SPAN = Math.log1p((Wave.RATE / 2.0) / 120);
    private final int[] samples;
    private final float[] heights;
    final SpectralCells cells;
    final int start, end;
    final float low, high;

    SpectralRegion(int[] samples, float[] heights) {
        if (samples.length < 3 || samples.length > MAX_POINTS || heights.length != samples.length)
            throw new IllegalArgumentException("Draw a closed area.");
        cells = null;
        this.samples = samples.clone();
        this.heights = heights.clone();
        int first = Wave.MAX_SAMPLES, last = 0;
        float bottom = 1, top = 0;
        for (int i = 0; i < samples.length; i++) {
            if (samples[i] < 0 || samples[i] > Wave.MAX_SAMPLES || !(heights[i] >= 0 && heights[i] <= 1))
                throw new IllegalArgumentException("Selection outside the spectrogram");
            first = Math.min(first, samples[i]);
            last = Math.max(last, samples[i]);
            bottom = Math.min(bottom, heights[i]);
            top = Math.max(top, heights[i]);
        }
        if (last <= first || top <= bottom)
            throw new IllegalArgumentException("Draw a wider area.");
        int left = 0, right = 0;
        for (int i = 0; i < samples.length; i++) {
            if (samples[i] == first)
                left = i;
            if (samples[i] == last)
                right = i;
        }
        double spread = 0;
        for (int i = 0; i < samples.length; i++) {
            double along = (samples[i] - (double) first) / (last - first);
            double line = heights[left] + along * (heights[right] - heights[left]);
            spread = Math.max(spread, Math.abs(line - heights[i]));
        }
        if (spread < 1e-6)
            throw new IllegalArgumentException("Draw around a sound to enclose an area.");
        start = first;
        end = last;
        low = bottom;
        high = top;
    }

    SpectralRegion(SpectralCells cells) {
        this.cells = cells;
        samples = new int[0];
        heights = new float[0];
        start = cells.start;
        end = cells.end;
        low = cells.edge(cells.minBin, false);
        high = cells.edge(cells.maxBin, true);
    }
    int size() {
        return samples.length;
    }
    int sample(int i) {
        return samples[i];
    }
    float height(int i) {
        return heights[i];
    }

    static float heightForHz(double hz) {
        return (float) (Math.log1p(hz / 120) / LOG_SPAN);
    }
    static double hzForHeight(double height) {
        return 120 * Math.expm1(height * LOG_SPAN);
    }

    static SpectralRegion box(int x1, float y1, int x2, float y2) {
        return new SpectralRegion(new int[] {x1, x2, x2, x1}, new float[] {y1, y1, y2, y2});
    }

    boolean contains(int sample, float height) {
        if (cells != null)
            return cells.contains(sample, height);
        if (sample < start || sample > end || height < low || height > high)
            return false;
        boolean inside = false;
        for (int i = 0, j = size() - 1; i < size(); j = i++) {
            if ((samples[j] > sample) == (samples[i] > sample))
                continue;
            double y = heights[j]
                + (sample - (double) samples[j]) / (samples[i] - samples[j]) * (heights[i] - heights[j]);
            if (height < y)
                inside = !inside;
        }
        return inside;
    }

    SpectralRegion warped(Variations.Warp warp) {
        if (cells != null)
            return new SpectralRegion(cells.warped(warp));
        int[] x = new int[MAX_POINTS];
        float[] y = new float[MAX_POINTS];
        int n = 0;
        // A sloping lasso edge bends when the local tempo changes. Keep its original vertices
        // and insert the internal alignment knots while the polygon has room.
        for (int i = 0; i < size(); i++) {
            int j = (i + 1) % size(), a = samples[i], b = samples[j];
            x[n] = warp.at(a);
            y[n++] = heights[i];
            if (a == b || heights[i] == heights[j])
                continue;
            for (int k = 1; k < warp.source.length - 1 && n + size() - i - 1 < MAX_POINTS; k++) {
                int at = warp.source[a < b ? k : warp.source.length - 1 - k];
                if (at <= Math.min(a, b) || at >= Math.max(a, b))
                    continue;
                x[n] = warp.at(at);
                y[n++] = (float) (heights[i] + (heights[j] - heights[i]) * (at - (double) a) / (b - a));
            }
        }
        return new SpectralRegion(Arrays.copyOf(x, n), Arrays.copyOf(y, n));
    }
    SpectralRegion shifted(int delta) {
        if (cells != null)
            return new SpectralRegion(cells.shifted(delta));
        int[] x = samples.clone();
        for (int i = 0; i < x.length; i++)
            x[i] += delta;
        return new SpectralRegion(x, heights);
    }
    static void write(DataOutput out, SpectralRegion region) throws IOException {
        if (region != null && region.cells != null) {
            out.writeInt(-1);
            region.cells.write(out);
            return;
        }
        out.writeInt(region == null ? 0 : region.size());
        if (region != null)
            for (int i = 0; i < region.size(); i++) {
                out.writeInt(region.sample(i));
                out.writeFloat(region.height(i));
            }
    }

    static SpectralRegion read(DataInput in, int sampleCount) throws IOException {
        int n = in.readInt();
        if (n == -1)
            return new SpectralRegion(SpectralCells.read(in, sampleCount));
        if (n == 0)
            return null;
        if (n < 3 || n > MAX_POINTS)
            throw new IOException("Invalid spectral selection");
        int[] x = new int[n];
        float[] y = new float[n];
        for (int i = 0; i < n; i++) {
            x[i] = in.readInt();
            y[i] = in.readFloat();
            if (x[i] > sampleCount)
                throw new IOException("Selection exceeds the take");
        }
        try {
            return new SpectralRegion(x, y);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid spectral coordinates", e);
        }
    }

    /** Compute fractional FFT-bin coverage using the even-odd fill rule, including concavities. */
    final class Mask {
        final int size, hop, bins;
        final double[] weights;
        Mask() {
            this(Spectrum.N);
        }
        Mask(int size) {
            this(size, size / 2);
        }
        Mask(int size, int step) {
            this.size = size;
            hop = step;
            bins = size / 2 + 1;
            weights = new double[bins];
        }
        private final double[] crossings = new double[size()];

        void at(int center) {
            Arrays.fill(weights, 0);
            if (cells != null) {
                cells.weights(center, size, hop, weights);
                return;
            }
            int left = Math.max(start, center - hop / 2);
            int right = Math.min(end, center + hop / 2);
            if (left >= right)
                return;
            double time = (left + (double) right) / 2;
            double fraction = (right - left) / (double) hop;
            int n = 0;
            for (int i = 0, j = size() - 1; i < size(); j = i++) {
                int a = samples[j], b = samples[i];
                if ((a > time) == (b > time))
                    continue;
                double y = heights[j] + (time - a) / (b - a) * (heights[i] - heights[j]);
                crossings[n++] = hzForHeight(y) * size / Wave.RATE;
            }
            Arrays.sort(crossings, 0, n);
            for (int i = 0; i + 1 < n; i += 2) {
                double lo = crossings[i], hi = crossings[i + 1];
                int first = Math.max(0, (int) Math.floor(lo + .5));
                int last = Math.min(bins - 1, (int) Math.ceil(hi + .5) - 1);
                for (int k = first; k <= last; k++) {
                    double lowerEdge = Math.max(0, k - .5), upperEdge = Math.min(bins - 1, k + .5);
                    double overlap = Math.min(hi, upperEdge) - Math.max(lo, lowerEdge);
                    if (overlap > 0)
                        weights[k] += fraction * overlap / (upperEdge - lowerEdge);
                }
            }
        }
    }

    double[][] profiles(Wave.Reader in, Spectrum fft) throws IOException {
        try (Spectrum.Pair pair = new Spectrum.Pair(in, fft)) {
            return profiles(pair, fft);
        }
    }
    double[][] profiles(Spectrum.Pair in, Spectrum fft) throws IOException {
        // Retain local spectra as well as the average. A rising call may occupy
        // only one end of the drawn band at a time when it recurs.
        int parts = Math.min(4, (end - start) / (4 * fft.hop));
        double[][] spectra = new double[1 + parts][fft.bins];
        double[] magnitude = new double[fft.bins];
        int[] frames = new int[spectra.length];
        int first = (start / fft.hop) * fft.hop;
        in.seekCenter(first);
        Mask mask = new Mask(fft.size);
        boolean energy = false;
        for (int center = first; center < end + fft.hop / 2; center += fft.hop) {
            in.frame(magnitude);
            mask.at(center);
            int part = parts == 0 ? 0
                                  : 1
                    + Math.min(
                        parts - 1, (int) (Math.max(0L, center - (long) start) * parts / (end - start)));
            for (int k = 0; k < magnitude.length; k++) {
                double v = magnitude[k] * mask.weights[k];
                spectra[0][k] += v;
                if (part != 0)
                    spectra[part][k] += v;
                if (v > 0)
                    energy = true;
            }
            frames[0]++;
            if (part != 0)
                frames[part]++;
        }
        if (!energy)
            throw new IOException("No spectral energy in the selection. Draw a larger area.");
        List<double[]> keep = new ArrayList<>();
        for (int p = 0; p < spectra.length; p++) {
            if (frames[p] == 0)
                continue;
            double[] candidate = spectra[p];
            for (int k = 0; k < candidate.length; k++)
                candidate[k] /= frames[p];
            double energyHere = dot(candidate, candidate);
            if (p != 0 && energyHere < .001 * dot(spectra[0], spectra[0]))
                continue;
            boolean duplicate = false;
            for (double[] existing : keep) {
                double overlap = dot(existing, candidate);
                if (overlap * overlap >= .98 * .98 * energyHere * dot(existing, existing)) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate)
                keep.add(candidate);
        }
        return keep.toArray(new double[0][]);
    }
    private static double dot(double[] a, double[] b) {
        double sum = 0;
        for (int k = 0; k < a.length; k++)
            sum += a[k] * b[k];
        return sum;
    }

    /** Overlap-add reconstruction of a masked excerpt. Shared by audition and WAV export. */
    final class Excerpt {
        private final Wave.Reader source;
        private final Spectrum fft;
        private final Mask mask;
        private final double[] magnitude, tail;
        private final float[] block;
        private int center, offset;
        Excerpt(Wave.Reader source, int from, int size) throws IOException {
            fft = new Spectrum(size);
            mask = new Mask(size);
            magnitude = new double[fft.bins];
            tail = new double[fft.hop];
            block = new float[fft.hop];
            this.source = source;
            center = from - from % fft.hop;
            fft.seekCenter(source, center);
            synthesize();
            synthesize();
            offset = from % fft.hop;
        }

        private void synthesize() throws IOException {
            fft.frame(source, magnitude);
            mask.at(center);
            for (int k = 0; k < fft.size; k++) {
                double gain = mask.weights[Math.min(k, fft.size - k)];
                fft.re[k] *= gain;
                fft.im[k] *= gain;
            }
            fft.transform(fft.re, fft.im, true);
            for (int i = 0; i < fft.hop; i++) {
                double sample = tail[i] + fft.re[i] * fft.window[i];
                block[i] = Wave.quantize(sample);
                tail[i] = fft.re[i + fft.hop] * fft.window[i + fft.hop];
            }
            center += fft.hop;
            offset = 0;
        }

        int read(float[] out, int length) throws IOException {
            int written = 0;
            while (written < length) {
                if (offset == block.length)
                    synthesize();
                int count = Math.min(length - written, block.length - offset);
                System.arraycopy(block, offset, out, written, count);
                offset += count;
                written += count;
            }
            return written;
        }
    }
}
