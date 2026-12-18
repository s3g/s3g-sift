package com.s3g.sift;

import java.io.*;
import java.util.*;

/**
 * Compact spectral dictionaries. Reviewed repetitions and a changing example train different dictionaries.
 */
final class Learned {
    final boolean reviewed;
    final int examples;
    final double[][] bases;
    Learned(boolean reviewed, int examples, double[][] bases) {
        this.reviewed = reviewed;
        this.examples = examples;
        this.bases = bases;
    }

    static Learned train(File file, int size, List<Occurrences.Item> examples, boolean reviewed)
        throws IOException {
        if (examples.size() < (reviewed ? 2 : 1))
            throw new IOException(reviewed ? "Include at least two occurrences" : "Select a sound first");
        Spectrum fft = new Spectrum(size);
        try (Wave.Reader reader = new Wave.Reader(file);
             Spectrum.Pair pair = new Spectrum.Pair(reader, fft)) {
            int bins = fft.bins;
            Occurrences.Item first = examples.get(0);
            if (reviewed) {
                int phases = Math.min(6, Math.max(1, (first.end - first.start) / fft.hop));
                // Median across occurrences at corresponding relative times rejects one-off interference.
                int[][] hist = new int[phases][bins * 64];
                for (Occurrences.Item hit : examples) {
                    SpectralRegion shape = hit.outline();
                    SpectralRegion.Mask mask = shape == null ? null : shape.new Mask(size);
                    double[] mag = new double[bins];
                    for (int t = 0; t < phases; t++) {
                        double[] mean = new double[bins];
                        for (int j = 0; j < 3; j++) {
                            double fraction = (t + (j + .5) / 3) / phases;
                            int center = hit.start + (int) ((hit.end - hit.start) * fraction);
                            if (hit.warp != null) {
                                int[] anchors = hit.warp.source;
                                center = hit.warp.at(anchors[0]
                                    + (int) ((anchors[anchors.length - 1] - anchors[0]) * fraction));
                            }
                            measure(pair, hit, mask, center, mag);
                            for (int k = 0; k < bins; k++)
                                mean[k] += mag[k];
                        }
                        double peak = 0;
                        for (double v : mean)
                            peak = Math.max(peak, v);
                        for (int k = 0; k < bins; k++) {
                            int level = peak <= 0
                                ? 0
                                : (int) Math.max(
                                    0, Math.min(63, 63 + 8 * Math.log(Math.max(1e-12, mean[k] / peak))));
                            hist[t][k * 64 + level]++;
                        }
                    }
                }
                double[][] basis = new double[phases][bins];
                for (int t = 0; t < phases; t++)
                    for (int k = 0; k < bins; k++) {
                        int sum = 0;
                        for (int level = 0; level < 64; level++) {
                            sum += hist[t][k * 64 + level];
                            if (sum * 2 >= examples.size()) {
                                basis[t][k] = level == 0 ? 0 : Math.exp((level - 63) / 8.0);
                                break;
                            }
                        }
                    }
                return checked(true, examples.size(), basis);
            }
            int frames = Math.min(48, Math.max(1, (first.end - first.start + fft.hop - 1) / fft.hop));
            double[][] v = new double[frames][bins];
            SpectralRegion shape = first.outline();
            SpectralRegion.Mask mask = shape == null ? null : shape.new Mask(size);
            double peak = 0;
            for (int t = 0; t < frames; t++) {
                int center =
                    first.start + (int) ((long) (first.end - first.start) * (2 * t + 1) / (2 * frames));
                measure(pair, first, mask, center, v[t]);
                for (double x : v[t])
                    peak = Math.max(peak, x);
            }
            if (peak == 0)
                throw new IOException("No energy in the example");
            for (double[] row : v)
                for (int k = 0; k < bins; k++)
                    row[k] /= peak;
            // Euclidean NMF, initialized with spectra from across the selection. Alternating
            // nonnegative coordinate descent solves H given W, then W given H.
            int rank = Math.min(3, frames);
            double[][] w = new double[rank][bins], h = new double[frames][rank];
            for (int j = 0; j < rank; j++) {
                int strongest = j * frames / rank;
                double max = -1;
                for (int t = strongest; t < (j + 1) * frames / rank; t++) {
                    double energy = Fit.dot(v[t], v[t]);
                    if (energy > max) {
                        max = energy;
                        strongest = t;
                    }
                }
                w[j] = v[strongest].clone();
            }
            double[][] residual = new double[frames][];
            for (int t = 0; t < frames; t++)
                residual[t] = v[t].clone();
            for (int pass = 0; pass < 16; pass++)
                for (int j = 0; j < rank; j++) {
                    double ww = 1e-14;
                    for (double x : w[j])
                        ww += x * x;
                    double hh = 1e-14;
                    for (int t = 0; t < frames; t++) {
                        double corr = 0;
                        for (int k = 0; k < bins; k++)
                            corr += residual[t][k] * w[j][k];
                        double next = Math.max(0, h[t][j] + corr / ww), delta = next - h[t][j];
                        for (int k = 0; k < bins; k++)
                            residual[t][k] -= delta * w[j][k];
                        h[t][j] = next;
                        hh += next * next;
                    }
                    for (int k = 0; k < bins; k++) {
                        double corr = 0;
                        for (int t = 0; t < frames; t++)
                            corr += h[t][j] * residual[t][k];
                        double next = Math.max(0, w[j][k] + corr / hh), delta = next - w[j][k];
                        for (int t = 0; t < frames; t++)
                            residual[t][k] -= h[t][j] * delta;
                        w[j][k] = next;
                    }
                }
            return checked(false, 1, w);
        }
    }
    private static void measure(Spectrum.Pair pair, Occurrences.Item hit, SpectralRegion.Mask mask,
        int center, double[] mag) throws IOException {
        // Restrict training to samples inside each accepted occurrence.
        int n = Math.min(pair.first.size, hit.end - hit.start);
        int pos = Math.max(hit.start, Math.min(hit.end - n, center - n / 2));
        pair.window(pos, n, mag);
        if (mask != null) {
            mask.at(center);
            for (int k = 0; k < mag.length; k++)
                mag[k] *= mask.weights[k];
        }
    }
    private static Learned checked(boolean reviewed, int count, double[][] bases) throws IOException {
        double peak = 0;
        for (double[] b : bases)
            for (double x : b)
                peak = Math.max(peak, x);
        if (peak <= 0)
            throw new IOException("No shared spectral energy in the examples");
        return new Learned(reviewed, count, bases);
    }
    double[][] at(int bins) {
        if (bases[0].length == bins)
            return bases;
        double[][] out = new double[bases.length][bins];
        for (int j = 0; j < bases.length; j++)
            for (int k = 0; k < bins; k++) {
                double p = k * (bases[j].length - 1.0) / (bins - 1);
                int a = (int) p, b = Math.min(bases[j].length - 1, a + 1);
                out[j][k] = bases[j][a] + (p - a) * (bases[j][b] - bases[j][a]);
            }
        return out;
    }
    static void write(DataOutput out, Learned model) throws IOException {
        out.writeBoolean(model != null);
        if (model == null)
            return;
        out.writeBoolean(model.reviewed);
        out.writeInt(model.examples);
        out.writeInt(model.bases.length);
        out.writeInt(model.bases[0].length);
        for (double[] b : model.bases)
            for (double x : b)
                out.writeFloat((float) x);
    }
    static Learned read(DataInput in) throws IOException {
        if (!in.readBoolean())
            return null;
        boolean reviewed = in.readBoolean();
        int count = in.readInt(), rank = in.readInt(), bins = in.readInt();
        if (count < 1 || rank < 1 || rank > 6 || !Spectrum.supported((bins - 1) * 2))
            throw new IOException("Invalid learned model");
        double[][] w = new double[rank][bins];
        for (double[] b : w)
            for (int k = 0; k < bins; k++) {
                float x = in.readFloat();
                if (!Float.isFinite(x) || x < 0)
                    throw new IOException("Invalid learned spectrum");
                b[k] = x;
            }
        return new Learned(reviewed, count, w);
    }

    /** Fixed-basis nonnegative activations. Scale columns before forming the Gram matrix. */
    static final class Fit {
        final double[][] bases, gram, layers;
        final double[] h, projection;
        final int split;
        Fit(double[][] a, double[][] b) {
            split = a.length;
            bases = new double[a.length + b.length][];
            for (int j = 0; j < bases.length; j++) {
                bases[j] = (j < split ? a[j] : b[j - split]).clone();
                double norm = Math.sqrt(Math.max(1e-24, dot(bases[j], bases[j])));
                for (int k = 0; k < bases[j].length; k++)
                    bases[j][k] /= norm;
            }
            gram = new double[bases.length][bases.length];
            for (int i = 0; i < bases.length; i++)
                for (int j = 0; j < bases.length; j++)
                    gram[i][j] = dot(bases[i], bases[j]);
            layers = new double[2][a[0].length];
            h = new double[bases.length];
            projection = h.clone();
        }
        static double dot(double[] a, double[] b) {
            double s = 0;
            for (int k = 0; k < a.length; k++)
                s += a[k] * b[k];
            return s;
        }
        void match(double[] mag) {
            Arrays.fill(h, 0);
            for (int j = 0; j < h.length; j++)
                projection[j] = dot(bases[j], mag);
            for (int pass = 0; pass < 10; pass++)
                for (int j = 0; j < h.length; j++)
                    h[j] =
                        Math.max(0, h[j] + (projection[j] - dot(gram[j], h)) / Math.max(1e-12, gram[j][j]));
            Arrays.fill(layers[0], 0);
            Arrays.fill(layers[1], 0);
            for (int j = 0; j < h.length; j++) {
                double[] layer = layers[j < split ? 0 : 1];
                for (int k = 0; k < mag.length; k++)
                    layer[k] += h[j] * bases[j][k];
            }
        }
    }
}
