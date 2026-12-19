package com.s3g.sift;

import java.io.*;
import java.util.Arrays;

// A sine window at both ends of a 50% overlapping transform sums to unit gain.
final class Spectrum {
    static final int N = 2048, HOP = N / 2, BINS = HOP + 1;
    final int size, hop, bins;
    private final Plan plan;
    final double[] window, re, im;
    final float[] previous, next;
    static boolean supported(int size) {
        return size == 2048 || size == 4096 || size == 8192;
    }
    Spectrum() {
        this(N);
    }
    Spectrum(int size) {
        if (!supported(size) && size != 512 && size != 1024)
            throw new IllegalArgumentException("Unsupported FFT size");
        this.size = size;
        hop = size / 2;
        bins = hop + 1;
        plan = new Plan(size);
        window = new double[size];
        re = new double[size];
        im = new double[size];
        previous = new float[hop];
        next = new float[hop];
        for (int i = 0; i < size; i++)
            window[i] = Math.sin(Math.PI * (i + .5) / size);
    }

    void transform(double[] real, double[] imag, boolean inverse) {
        plan.transform(real, imag, inverse);
    }

    // Convolution also uses this transform, with a block sized to its impulse.
    static final class Plan {
        final int size;
        private final int[] reverse;
        private final double[] cos, sin;
        Plan(int size) {
            if (size < 2 || Integer.bitCount(size) != 1)
                throw new IllegalArgumentException("FFT length must be a power of two");
            this.size = size;
            reverse = new int[size];
            cos = new double[size / 2];
            sin = new double[size / 2];
            for (int i = 0; i < size; i++)
                reverse[i] = Integer.reverse(i) >>> (32 - Integer.numberOfTrailingZeros(size));
            for (int i = 0; i < size / 2; i++) {
                cos[i] = Math.cos(-2 * Math.PI * i / size);
                sin[i] = Math.sin(-2 * Math.PI * i / size);
            }
        }
        void transform(double[] real, double[] imag, boolean inverse) {
            for (int i = 0; i < size; i++) {
                int j = reverse[i];
                if (j <= i)
                    continue;
                double t = real[i];
                real[i] = real[j];
                real[j] = t;
                t = imag[i];
                imag[i] = imag[j];
                imag[j] = t;
            }
            for (int span = 2; span <= size; span *= 2) {
                int half = span / 2, stride = size / span;
                for (int base = 0; base < size; base += span) {
                    for (int k = 0; k < half; k++) {
                        int a = base + k, b = a + half, w = k * stride;
                        double s = inverse ? -sin[w] : sin[w];
                        double tr = cos[w] * real[b] - s * imag[b];
                        double ti = s * real[b] + cos[w] * imag[b];
                        real[b] = real[a] - tr;
                        imag[b] = imag[a] - ti;
                        real[a] += tr;
                        imag[a] += ti;
                    }
                }
            }
            if (inverse)
                for (int i = 0; i < size; i++) {
                    real[i] /= size;
                    imag[i] /= size;
                }
        }
    }

    void reset() {
        Arrays.fill(next, 0f);
    }

    void seekCenter(Wave.Reader in, int center) throws IOException {
        reset();
        in.seek(Math.max(0, center - hop));
        if (center >= hop)
            in.read(next, hop);
    }

    void frame(Wave.Reader reader, double[] magnitude) throws IOException {
        System.arraycopy(next, 0, previous, 0, hop);
        reader.read(next, hop);
        for (int i = 0; i < hop; i++) {
            re[i] = previous[i] * window[i];
            re[i + hop] = next[i] * window[i + hop];
        }
        magnitudes(magnitude);
    }

    /** Analyze power across channels and keep each complex frame for linked masks. */
    static final class Pair implements Closeable {
        final Wave.Reader left, right;
        final Spectrum first, second;
        final double[] other;
        final int count, channels;
        private float[] windowPcm;
        Pair(Wave.Reader left, Spectrum first) throws IOException {
            this.left = left;
            this.first = first;
            channels = left.channels;
            count = left.count;
            second = channels == 2 ? new Spectrum(first.size) : null;
            other = channels == 2 ? new double[first.bins] : null;
            right = channels == 2 ? new Wave.Reader(left.file, 1) : null;
        }
        void seekCenter(int center) throws IOException {
            first.seekCenter(left, center);
            if (right != null)
                second.seekCenter(right, center);
        }
        void frame(double[] mag) throws IOException {
            first.frame(left, mag);
            if (right != null) {
                second.frame(right, other);
                combine(mag);
            }
        }
        private void combine(double[] mag) {
            for (int k = 0; k < mag.length; k++)
                mag[k] = Math.sqrt((mag[k] * mag[k] + other[k] * other[k]) * .5);
        }
        void window(int pos, int length, double[] mag) throws IOException {
            if (windowPcm == null)
                windowPcm = new float[first.size];
            window(left, first, pos, length, mag);
            if (right != null) {
                window(right, second, pos, length, other);
                combine(mag);
            }
        }
        private void window(Wave.Reader in, Spectrum fft, int pos, int n, double[] mag) throws IOException {
            in.seek(pos);
            in.read(windowPcm, n);
            for (int i = 0; i < fft.size; i++)
                fft.re[i] = i < n ? windowPcm[i] * fft.window[i] : 0;
            fft.magnitudes(mag);
        }
        final class Display {
            final DisplayFrames a, b;
            Display(int center, int step) throws IOException {
                a = first.new DisplayFrames(left, center, step);
                b = right == null ? null : second.new DisplayFrames(right, center, step);
            }
            void read(double[] mag) throws IOException {
                a.read(mag);
                if (b != null) {
                    b.read(other);
                    combine(mag);
                }
            }
        }
        public void close() throws IOException {
            if (right != null)
                right.close();
        }
    }

    // The display can advance independently of the overlap-add and matching grids.
    final class DisplayFrames {
        private final Wave.Reader reader;
        private final float[] pcm = new float[size];
        private final int step;
        private boolean first = true;

        DisplayFrames(Wave.Reader reader, int center, int step) throws IOException {
            this.reader = reader;
            this.step = step;
            int left = center - size / 2;
            int padding = Math.max(0, -left);
            reader.seek(Math.max(0, left));
            reader.read(pcm, padding, size - padding);
        }
        void read(double[] magnitude) throws IOException {
            if (!first) {
                System.arraycopy(pcm, step, pcm, 0, size - step);
                reader.read(pcm, size - step, step);
            }
            first = false;
            for (int i = 0; i < size; i++)
                re[i] = pcm[i] * window[i];
            magnitudes(magnitude);
        }
    }
    private void magnitudes(double[] magnitude) {
        Arrays.fill(im, 0);
        transform(re, im, false);
        for (int i = 0; i < bins; i++)
            magnitude[i] = Math.sqrt(re[i] * re[i] + im[i] * im[i]);
    }
}
