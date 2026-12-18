package com.s3g.sift;

import java.io.*;
import java.util.*;

final class Analysis {
    static final int WIDTH = 640, BANDS = 72, CELL = 12 * Spectrum.HOP;
    static final String[] FILES = {"take.wav", "example-a.wav", "change-b.wav", "remainder.wav"};

    interface Progress {
        void update(int percent) throws IOException;
    }

    static final class Result {
        int samples, fftSize = Spectrum.N;
        int[] refs = new int[4]; // A start/end, B start/end, in source samples.
        int[] requested; // Includes automatic (-1) slots. Older indices use the take's marks file.
        SpectralRegion[] regions = new SpectralRegion[2];
        int[] cuts, scenes;
        Learned[] models = new Learned[2];
        final byte[] image = new byte[WIDTH * BANDS];
        byte[][] texture;

        void save(File file) throws IOException {
            try (DataOutputStream out =
                     new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file)))) {
                out.writeInt(6);
                out.writeInt(samples);
                for (int p : refs)
                    out.writeInt(p);
                out.writeInt(cuts.length);
                for (int p : cuts)
                    out.writeInt(p);
                out.write(image);
                for (byte[] cell : texture)
                    out.write(cell);
                for (int p : requested)
                    out.writeInt(p);
                for (SpectralRegion region : regions)
                    SpectralRegion.write(out, region);
                out.writeInt(fftSize);
                for (Learned model : models)
                    Learned.write(out, model);
            }
        }

        static Result load(File file) throws IOException {
            try (DataInputStream in =
                     new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
                int version = in.readInt();
                if (version < 2 || version > 6)
                    throw new IOException("Unknown analysis format");
                Result r = new Result();
                r.samples = in.readInt();
                if (r.samples <= 0 || r.samples > Wave.MAX_SAMPLES)
                    throw new IOException("Invalid take length");
                for (int i = 0; i < 4; i++)
                    r.refs[i] = in.readInt();
                int n = in.readInt();
                if (n < 2 || n > 256)
                    throw new IOException("Invalid fragment index");
                r.cuts = new int[n];
                for (int i = 0; i < n; i++)
                    r.cuts[i] = in.readInt();
                in.readFully(r.image);
                r.texture = new byte[(r.samples + CELL - 1) / CELL][BANDS];
                for (byte[] cell : r.texture)
                    in.readFully(cell);
                if (version >= 3) {
                    r.requested = new int[4];
                    for (int i = 0; i < 4; i++)
                        r.requested[i] = in.readInt();
                    for (int slot = 0; slot < 2; slot++)
                        r.regions[slot] = SpectralRegion.read(in, r.samples);
                }
                if (version >= 4) {
                    r.fftSize = in.readInt();
                    if (!Spectrum.supported(r.fftSize))
                        throw new IOException("Invalid FFT size");
                }
                if (version >= 6)
                    for (int i = 0; i < 2; i++)
                        r.models[i] = Learned.read(in);
                r.scenes = sceneCuts(r.texture, r.samples);
                return r;
            }
        }

        // Compare spectral shape and its variation through time. Center the mean
        // across bands so a quieter recurrence can still be a close match.
        private double[] describe(int from, int to) {
            int first = from / CELL, last = (to - 1) / CELL;
            double[] features = new double[BANDS * 2];
            int length = last - first + 1;
            double overall = 0;
            for (int band = 0; band < BANDS; band++) {
                double sum = 0, squares = 0;
                for (int i = first; i <= last; i++) {
                    double value = texture[i][band] & 255;
                    sum += value;
                    squares += value * value;
                }
                double mean = sum / length;
                features[band] = mean;
                features[BANDS + band] = Math.sqrt(Math.max(0, squares / length - mean * mean));
                overall += mean / BANDS;
            }
            for (int band = 0; band < BANDS; band++)
                features[band] -= overall;
            return features;
        }

        List<Integer> similar(int from, int to) {
            return similar(from, to, cuts);
        }
        List<Integer> similar(int from, int to, int[] cuts) {
            int point = Math.min(from, samples - 1);
            int seed = 0;
            while (seed + 2 < cuts.length && point >= cuts[seed + 1])
                seed++;
            if (to <= from) {
                from = cuts[seed];
                to = cuts[seed + 1];
            }
            double[] wanted = describe(from, to);
            double[] scores = new double[cuts.length - 1];
            List<Integer> matches = new ArrayList<>();
            for (int i = 0; i < scores.length; i++) {
                if (cuts[i] < to && cuts[i + 1] > from)
                    continue;
                double[] candidate = describe(cuts[i], cuts[i + 1]);
                for (int j = 0; j < wanted.length; j++) {
                    double difference = candidate[j] - wanted[j];
                    scores[i] += difference * difference;
                }
                matches.add(i);
            }
            matches.sort((a, b) -> Double.compare(scores[a], scores[b]));
            return matches;
        }
    }

    static Result run(File take, File output, int[] requested, Progress progress) throws IOException {
        return run(take, output, requested, new SpectralRegion[2], progress);
    }

    static Result run(File take, File output, int[] requested, SpectralRegion[] regions, Progress progress)
        throws IOException {
        return run(take, output, requested, regions, Spectrum.N, progress);
    }
    static Result run(File take, File output, int[] requested, SpectralRegion[] regions, int size,
        Progress progress) throws IOException {
        return run(take, output, requested, regions, size, new Learned[2], progress);
    }
    static Result run(File take, File output, int[] requested, SpectralRegion[] regions, int size,
        Learned[] models, Progress progress) throws IOException {
        Spectrum fft = new Spectrum(size);
        Result r = new Result();
        r.models = models.clone();
        r.fftSize = size;
        r.requested = requested.clone();
        r.regions = regions.clone();
        try (Wave.Reader reader = new Wave.Reader(take); Spectrum.Pair in = new Spectrum.Pair(reader, fft)) {
            r.samples = in.count;
            float[][] cells;
            try (OutputStream search =
                     new BufferedOutputStream(new FileOutputStream(new File(output, Occurrences.INDEX)))) {
                cells = scan(in, fft, r, progress, search);
            }
            chooseRegions(cells, requested, r);
            double[][] a = models[0] != null
                ? models[0].at(fft.bins)
                : regions[0] == null ? new double[][] {profile(in, fft, r.refs[0], r.refs[1])}
                                     : regions[0].profiles(in, fft);
            double[][] b = models[1] != null
                ? models[1].at(fft.bins)
                : regions[1] == null ? new double[][] {profile(in, fft, r.refs[2], r.refs[3])}
                                     : regions[1].profiles(in, fft);
            if (regions[1] == null && models[0] == null && models[1] == null)
                removeShared(a[0], b[0]);
            render(in, fft, a, b, output, models[0] != null || models[1] != null, progress);
            r.scenes = sceneCuts(r.texture, r.samples);
        }
        r.save(new File(output, "index.bin"));
        return r;
    }

    private static float[][] scan(
        Spectrum.Pair in, Spectrum fft, Result r, Progress progress, OutputStream search) throws IOException {
        int[] band = new int[fft.bins];
        for (int k = 0; k < band.length; k++) {
            double hz = k * (double) Wave.RATE / fft.size;
            band[k] = Math.min(BANDS - 1, (int) (BANDS * SpectralRegion.heightForHz(hz)));
        }
        float[][] cells = new float[(in.count + CELL - 1) / CELL][BANDS];
        double[] mag = new double[fft.bins], peak = new double[BANDS];
        byte[] searchFrame = new byte[fft.bins];
        int[] cellCounts = new int[cells.length];
        for (int pos = 0; pos < in.count; pos += fft.hop) {
            in.frame(mag);
            Occurrences.writeFrame(search, mag, searchFrame, fft.size);
            Arrays.fill(peak, 0);
            for (int k = 0; k < mag.length; k++)
                peak[band[k]] = Math.max(peak[band[k]], mag[k]);
            int cell = pos / CELL;
            int x = (int) ((long) pos * WIDTH / in.count);
            int nextX = Math.min(WIDTH, Math.max(x + 1, (int) ((long) (pos + fft.hop) * WIDTH / in.count)));
            cellCounts[cell]++;
            for (int y = 0; y < BANDS; y++) {
                float db =
                    (float) Math.max(-85, 20 * Math.log10(Math.max(1, peak[y]) / (32768 * fft.size * .32)));
                cells[cell][y] += db;
                int value = Math.min(255, (int) ((db + 85) * 3));
                for (int col = x; col < nextX; col++) {
                    int index = y * WIDTH + col;
                    if (value > (r.image[index] & 255))
                        r.image[index] = (byte) value;
                }
            }
            if (pos % (fft.hop * 64) == 0)
                progress.update((int) (35L * pos / in.count));
        }
        r.texture = new byte[cells.length][BANDS];
        for (int i = 0; i < cells.length; i++) {
            for (int j = 0; j < BANDS; j++) {
                cells[i][j] /= cellCounts[i];
                r.texture[i][j] = (byte) Math.min(255, Math.max(0, (cells[i][j] + 85) * 3));
            }
        }
        return cells;
    }

    private static double distance(float[] a, float[] b) {
        double sum = 0;
        for (int j = 0; j < BANDS; j++) {
            double d = a[j] - b[j];
            sum += d * d;
        }
        return Math.sqrt(sum / BANDS);
    }

    private static void chooseRegions(float[][] cells, int[] request, Result r) {
        int count = cells.length;
        float[] typical = new float[BANDS], sorted = new float[count];
        for (int j = 0; j < BANDS; j++) {
            for (int i = 0; i < count; i++)
                sorted[i] = cells[i][j];
            Arrays.sort(sorted);
            typical[j] = sorted[count / 2];
        }
        int bestA = 0, bestB = 0;
        double best = Double.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            double d = distance(cells[i], typical);
            if (d < best) {
                best = d;
                bestA = i;
            }
        }
        setRange(r, 0, bestA, request);
        float[] base = new float[BANDS];
        int from = r.refs[0] / CELL, to = (r.refs[1] - 1) / CELL;
        for (int i = from; i <= to; i++)
            for (int j = 0; j < BANDS; j++)
                base[j] += cells[i][j] / (to - from + 1);
        best = -1;
        for (int i = 0; i < count; i++) {
            if (i >= from && i <= to && to - from + 1 < count)
                continue;
            double d = distance(cells[i], base);
            if (d > best) {
                best = d;
                bestB = i;
            }
        }
        setRange(r, 2, bestB, request);

        // Pick prominent local changes, back off one cell to retain the attack.
        double[] novelty = new double[count];
        List<Integer> peaks = new ArrayList<>();
        for (int i = 1; i < count; i++)
            novelty[i] = distance(cells[i], cells[i - 1]);
        for (int i = 1; i < count - 1; i++)
            if (novelty[i] >= 3 && novelty[i] >= novelty[i - 1] && novelty[i] > novelty[i + 1])
                peaks.add(i);
        peaks.sort((i, j) -> Double.compare(novelty[j], novelty[i]));
        TreeSet<Integer> cuts = new TreeSet<>(Arrays.asList(0, r.samples));
        for (int i : peaks) {
            int p = Math.max(0, i * CELL - r.fftSize / 2);
            if (p - cuts.floor(p) > Wave.RATE / 2 && cuts.ceiling(p) - p > Wave.RATE / 2)
                cuts.add(p);
            if (cuts.size() == 250)
                break;
        }
        r.cuts = new int[cuts.size()];
        int index = 0;
        for (int p : cuts)
            r.cuts[index++] = p;
    }

    // Linear-kernel checkerboard novelty: distance between mean spectral textures on either side.
    static int[] sceneCuts(byte[][] texture, int samples) {
        int window = 8, n = texture.length;
        double[] scores = new double[n];
        for (int i = window; i <= n - window; i++) {
            double sum = 0;
            for (int k = 0; k < BANDS; k++) {
                int delta = 0;
                for (int t = 0; t < window; t++)
                    delta += (texture[i + t][k] & 255) - (texture[i - 1 - t][k] & 255);
                sum += delta * (double) delta;
            }
            scores[i] = Math.sqrt(sum / BANDS) / window;
        }
        double[] sorted = scores.clone();
        Arrays.sort(sorted);
        double median = sorted[n / 2];
        for (int i = 0; i < n; i++)
            sorted[i] = Math.abs(scores[i] - median);
        Arrays.sort(sorted);
        double floor = Math.max(4, median + 2.5 * sorted[n / 2]);
        ArrayList<Integer> peaks = new ArrayList<>();
        for (int i = window; i < n - window + 1 && i + 1 < n; i++)
            if (scores[i] >= floor && scores[i] >= scores[i - 1] && scores[i] > scores[i + 1])
                peaks.add(i);
        peaks.sort((a, b) -> Double.compare(scores[b], scores[a]));
        TreeSet<Integer> cuts = new TreeSet<>(Arrays.asList(0, samples));
        for (int i : peaks) {
            int p = i * CELL;
            if (p - cuts.floor(p) >= 2 * Wave.RATE && cuts.ceiling(p) - p >= 2 * Wave.RATE)
                cuts.add(p);
        }
        int[] result = new int[cuts.size()];
        int j = 0;
        for (int p : cuts)
            result[j++] = p;
        return result;
    }
    private static void setRange(Result r, int at, int cell, int[] request) {
        if (request[at] >= 0 && request[at + 1] > request[at] && request[at + 1] <= r.samples) {
            r.refs[at] = request[at];
            r.refs[at + 1] = request[at + 1];
        } else {
            r.refs[at] = cell * CELL;
            r.refs[at + 1] = Math.min(r.samples, (cell + 2) * CELL);
        }
    }

    private static double[] profile(Spectrum.Pair in, Spectrum fft, int start, int end) throws IOException {
        double[] sum = new double[fft.bins];
        int frames = 0;
        double[] mag = new double[fft.bins];
        for (int p = start; p < end; p += fft.hop) {
            int n = Math.min(fft.size, end - p);
            if (n < fft.hop && frames > 0)
                break;
            in.window(p, n, mag);
            for (int k = 0; k < sum.length; k++)
                sum[k] += mag[k];
            frames++;
        }
        for (int k = 0; k < sum.length; k++)
            sum[k] /= Math.max(1, frames);
        return sum;
    }

    // B can be marked while A continues underneath. Estimate the common A level
    // from B/A ratios in A's active bands before fitting the two examples.
    private static void removeShared(double[] a, double[] b) {
        double strongest = 0;
        for (double value : a)
            strongest = Math.max(value, strongest);
        double[] ratios = new double[a.length];
        int n = 0;
        for (int k = 0; k < a.length; k++)
            if (a[k] > Math.max(1, strongest * .025))
                ratios[n++] = b[k] / a[k];
        if (n == 0)
            return;
        Arrays.sort(ratios, 0, n);
        double common = ratios[(n - 1) / 4];
        for (int k = 0; k < a.length; k++)
            b[k] = Math.max(0, b[k] - common * a[k]);
    }

    // Fit one local spectrum per example to each frame. Ordinary time marks
    // have one candidate each and retain the original two-template fit.
    private static final class Fit {
        final double[][] a, b, cross;
        final double[] aa, bb, am, bm, weights;
        double[] chosenA, chosenB;
        double scaleA, scaleB;
        Fit(double[][] a, double[][] b) {
            weights = new double[a[0].length];
            this.a = a;
            this.b = b;
            aa = new double[a.length];
            am = new double[a.length];
            bb = new double[b.length];
            bm = new double[b.length];
            cross = new double[a.length][b.length];
            double peak = 1;
            for (int k = 0; k < weights.length; k++) {
                double maxA = 0, maxB = 0;
                for (double[] v : a)
                    maxA = Math.max(maxA, v[k]);
                for (double[] v : b)
                    maxB = Math.max(maxB, v[k]);
                weights[k] = maxA + maxB;
                peak = Math.max(peak, weights[k]);
            }
            for (int k = 0; k < weights.length; k++)
                weights[k] = 1 / (weights[k] + .025 * peak);
            for (int i = 0; i < a.length; i++) {
                aa[i] = 1e-12 + dot(a[i], a[i]);
                for (int j = 0; j < b.length; j++)
                    cross[i][j] = dot(a[i], b[j]);
            }
            for (int j = 0; j < b.length; j++)
                bb[j] = 1e-12 + dot(b[j], b[j]);
        }
        double dot(double[] x, double[] y) {
            double v = 0;
            for (int k = 0; k < x.length; k++)
                v += x[k] * y[k] * weights[k];
            return v;
        }
        void match(double[] magnitude) {
            for (int i = 0; i < a.length; i++)
                am[i] = dot(a[i], magnitude);
            for (int j = 0; j < b.length; j++)
                bm[j] = dot(b[j], magnitude);
            double best = -1;
            for (int i = 0; i < a.length; i++)
                for (int j = 0; j < b.length; j++) {
                    double ab = cross[i][j];
                    double sb =
                        Math.max(0, (bm[j] - ab * am[i] / aa[i]) / Math.max(1e-12, bb[j] - ab * ab / aa[i]));
                    double sa = Math.max(0, (am[i] - ab * sb) / aa[i]);
                    if (sa == 0)
                        sb = bm[j] / bb[j];
                    double explained = sa * am[i] + sb * bm[j];
                    if (explained > best) {
                        best = explained;
                        chosenA = a[i];
                        chosenB = b[j];
                        scaleA = sa;
                        scaleB = sb;
                    }
                }
        }
    }
    private static void render(Spectrum.Pair in, Spectrum fft, double[][] a, double[][] b, File dir,
        boolean learned, Progress progress) throws IOException {
        int hop = fft.hop;
        Fit fit = learned ? null : new Fit(a, b);
        Learned.Fit dictionary = learned ? new Learned.Fit(a, b) : null;
        double[] mag = new double[fft.bins];
        int channels = in.channels;
        double[][] real = new double[2][fft.size], imag = new double[2][fft.size];
        double[][][] tail = new double[channels][2][hop];
        short[][] pcm = new short[3][channels * hop];
        in.seekCenter(0);
        try (Wave.Writer wa = new Wave.Writer(new File(dir, FILES[1]), channels);
             Wave.Writer wb = new Wave.Writer(new File(dir, FILES[2]), channels);
             Wave.Writer wr = new Wave.Writer(new File(dir, FILES[3]), channels)) {
            double[][] mask = new double[2][fft.bins];
            for (int pos = -hop; pos < in.count; pos += hop) {
                in.frame(mag);
                if (learned)
                    dictionary.match(mag);
                else
                    fit.match(mag);
                for (int k = 0; k < fft.bins; k++) {
                    double ea = learned ? dictionary.layers[0][k] : fit.scaleA * fit.chosenA[k];
                    double eb = learned ? dictionary.layers[1][k] : fit.scaleB * fit.chosenB[k];
                    double denom = Math.max(1, Math.max(mag[k], ea + eb));
                    mask[0][k] = ea / denom;
                    mask[1][k] = eb / denom;
                }
                for (int c = 0; c < channels; c++) {
                    Spectrum source = c == 0 ? fft : in.second;
                    for (int layer = 0; layer < 2; layer++) {
                        for (int k = 0; k < fft.size; k++) {
                            double gain = mask[layer][Math.min(k, fft.size - k)];
                            real[layer][k] = source.re[k] * gain;
                            imag[layer][k] = source.im[k] * gain;
                        }
                        fft.transform(real[layer], imag[layer], true);
                        for (int i = 0; i < hop; i++) {
                            int j = i * channels + c;
                            pcm[layer][j] =
                                clip(Math.round(real[layer][i] * fft.window[i] + tail[c][layer][i]));
                            tail[c][layer][i] = real[layer][hop + i] * fft.window[hop + i];
                        }
                    }
                    for (int i = 0; i < hop; i++) {
                        int j = i * channels + c;
                        int remain = source.previous[i] - pcm[0][j] - pcm[1][j];
                        pcm[2][j] = clip(remain);
                        int adjusted = pcm[1][j] + remain - pcm[2][j];
                        pcm[1][j] = clip(adjusted);
                        pcm[0][j] = clip(pcm[0][j] + adjusted - pcm[1][j]);
                    }
                }
                if (pos < 0)
                    continue;
                int n = Math.min(hop, in.count - pos);
                wa.put(pcm[0], n);
                wb.put(pcm[1], n);
                wr.put(pcm[2], n);
                if (pos % (64 * hop) == 0)
                    progress.update(35 + (int) (64L * pos / in.count));
            }
        }
    }
    private static short clip(long n) {
        return (short) Math.max(-32768, Math.min(32767, n));
    }
}
