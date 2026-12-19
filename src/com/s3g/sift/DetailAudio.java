package com.s3g.sift;

import java.io.*;
import java.util.*;

/** Local, linked-channel overlap-add on a fixed absolute time grid. */
final class DetailAudio {
    interface Mask {
        void frame(int center, int size, double[] gain);
    }

    /** Read arbitrary excerpts with the same absolute transform grid as a whole-take render. */
    static final class Stream {
        final Wave.Reader in;
        final int size, hop;
        final Mask mask;
        final Spectrum.Plan fft;
        final double[] window, re, im, gain;
        final double[][] accum;
        final float[] input, block;
        final boolean midOnly;
        final int outputs;
        int pos, offset;
        Stream(Wave.Reader in, int from, int size, Mask mask) throws IOException {
            this(in, from, size, mask, false);
        }
        Stream(Wave.Reader in, int from, int size, Mask mask, boolean midOnly) throws IOException {
            if (size < 512 || size > 8192 || Integer.bitCount(size) != 1)
                throw new IOException("Invalid detail FFT");
            this.in = in;
            this.size = size;
            this.mask = mask;
            hop = size / 8;
            fft = new Spectrum.Plan(size);
            window = new double[size];
            re = new double[size];
            im = new double[size];
            gain = new double[size / 2 + 1];
            for (int i = 0; i < size; i++)
                window[i] = Math.sin(Math.PI * (i + .5) / size);
            this.midOnly = midOnly;
            outputs = midOnly ? 1 : in.channels;
            accum = new double[outputs][size];
            input = new float[size * in.channels];
            block = new float[hop * outputs];
            pos = from / hop * hop - size + hop;
            do {
                next();
            } while (pos <= from);
            offset = from % hop;
        }
        void next() throws IOException {
            if (Thread.currentThread().isInterrupted())
                throw new InterruptedIOException();
            int left = Math.max(0, -pos),
                count = Math.max(0, Math.min(size - left, in.count - Math.max(0, pos)));
            in.seek(Math.max(0, pos));
            in.interleaved(input, count, in.channels);
            mask.frame(pos + size / 2, size, gain);
            for (int c = 0; c < outputs; c++) {
                Arrays.fill(re, 0);
                Arrays.fill(im, 0);
                for (int i = 0; i < count; i++) {
                    int at = i * in.channels;
                    double sample = input[at + c];
                    if (midOnly && in.channels == 2)
                        sample = .5 * (sample + input[at + 1]);
                    re[left + i] = sample * window[left + i];
                }
                fft.transform(re, im, false);
                for (int k = 0; k < size; k++) {
                    double g = gain[Math.min(k, size - k)];
                    re[k] *= g;
                    im[k] *= g;
                }
                fft.transform(re, im, true);
                // Eight overlaps of squared sine windows sum to four.
                for (int i = 0; i < size; i++)
                    accum[c][(pos + i) & (size - 1)] += re[i] * window[i] * .25;
                for (int i = 0; i < hop; i++) {
                    int at = (pos + i) & (size - 1);
                    // A mid-derived side signal is limited when it is mixed into the dry channels.
                    block[i * outputs + c] = midOnly ? (float) accum[c][at] : Wave.quantize(accum[c][at]);
                    accum[c][at] = 0;
                }
            }
            pos += hop;
            offset = 0;
        }
        int read(float[] data, int frames) throws IOException {
            int wrote = 0;
            while (wrote < frames) {
                if (offset == hop)
                    next();
                int n = Math.min(frames - wrote, hop - offset);
                System.arraycopy(block, offset * outputs, data, wrote * outputs, n * outputs);
                offset += n;
                wrote += n;
            }
            return wrote;
        }
    }
    static void render(File input, File output, int from, int to, int size, Mask mask) throws IOException {
        try (Wave.Reader in = new Wave.Reader(input);
             Wave.Writer out = new Wave.Writer(output, in.channels)) {
            if (from < 0 || to <= from || to > in.count)
                throw new IOException("Invalid detail range");
            Stream stream = new Stream(in, from, size, mask);
            float[] buffer = new float[4096 * in.channels];
            for (int p = from; p < to; p += 4096) {
                int n = stream.read(buffer, Math.min(4096, to - p));
                out.put(buffer, n);
            }
        }
    }
    /** Feather in Hz across band edges and in samples at the selection ends. */
    static Mask selection(int from, int to, SpectralRegion region, int size, int featherMs, int featherHz) {
        SpectralRegion.Mask shape = region == null ? null : region.new Mask(size, size / 8);
        int radius = (int) Math.round(featherHz * (double) size / Wave.RATE);
        double[] sum = new double[size / 2 + 2];
        return (t, n, g) -> {
            if (shape != null)
                shape.at(t);
            double edge = featherMs == 0
                ? 1
                : Math.max(0, Math.min(1, Math.min(t - from, to - t) / (featherMs * 48.0)));
            if (shape == null) {
                Arrays.fill(g, edge);
                return;
            }
            for (int k = 0; k < g.length; k++)
                sum[k + 1] = sum[k] + shape.weights[k];
            for (int k = 0; k < g.length; k++) {
                int a = Math.max(0, k - radius), b = Math.min(g.length, k + radius + 1);
                g[k] = edge * (sum[b] - sum[a]) / (b - a);
            }
        };
    }

    /** One brush gesture is a union of soft dabs. Separate gestures accumulate in dB. */
    static final class Stroke {
        final int[] time;
        final float[] hz;
        final int radiusT, fadeT, radiusF, fadeF, db, from, to;
        Stroke(int[] time, float[] hz, int radiusT, int radiusF, int fadeMs, int fadeHz, int db) {
            if (time.length == 0 || time.length != hz.length)
                throw new IllegalArgumentException("Empty stroke");
            this.time = time.clone();
            this.hz = hz.clone();
            this.radiusT = Math.max(1, radiusT);
            this.radiusF = Math.max(1, radiusF);
            this.fadeT = fadeMs * 48;
            this.fadeF = fadeHz;
            this.db = db;
            int lo = time[0], hi = time[0];
            for (int t : time) {
                lo = Math.min(lo, t);
                hi = Math.max(hi, t);
            }
            from = lo - this.radiusT - fadeT;
            to = hi + this.radiusT + fadeT + 1;
        }
        void paint(int center, int size, double[] row) {
            int rt = radiusT + fadeT, rf = radiusF + fadeF;
            for (int j = 0; j < time.length; j++) {
                int i = Math.max(0, j - 1), a = time[i], b = time[j];
                if (center < Math.min(a, b) - rt || center > Math.max(a, b) + rt)
                    continue;
                double x0 = (center - a) / (double) rt, dx = (b - a) / (double) rt, dy = (hz[j] - hz[i]) / rf;
                double length = dx * dx + dy * dy;
                int lo =
                    Math.max(0, (int) Math.floor((Math.min(hz[i], hz[j]) - rf) * size / (double) Wave.RATE));
                int hi = Math.min(row.length - 1,
                    (int) Math.ceil((Math.max(hz[i], hz[j]) + rf) * size / (double) Wave.RATE));
                for (int k = lo; k <= hi; k++) {
                    double y0 = (k * (double) Wave.RATE / size - hz[i]) / rf;
                    double u = length == 0 ? 0 : Math.max(0, Math.min(1, (x0 * dx + y0 * dy) / length));
                    double x = x0 - u * dx, y = y0 - u * dy, outer = Math.hypot(x, y);
                    if (outer >= 1)
                        continue;
                    double core = Math.hypot(x * rt / radiusT, y * rf / radiusF);
                    double w = core <= 1 ? 1 : (1 - outer) / (1 - outer / core);
                    row[k] = Math.max(row[k], w);
                }
            }
        }
    }
    static Mask brush(List<Stroke> strokes, int size, boolean removed) {
        double[] row = new double[size / 2 + 1];
        return (t, n, g) -> {
            Arrays.fill(g, 0);
            for (Stroke s : strokes)
                if (t >= s.from && t < s.to) {
                    Arrays.fill(row, 0);
                    s.paint(t, n, row);
                    for (int k = 0; k < g.length; k++)
                        g[k] += s.db * row[k];
                }
            for (int k = 0; k < g.length; k++) {
                double value = Math.pow(10, Math.max(-120, g[k]) / 20);
                g[k] = removed ? 1 - value : value;
            }
        };
    }
}
