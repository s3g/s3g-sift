package com.s3g.sift;

import java.io.*;
import java.util.function.BooleanSupplier;

/** Visible source samples and log-frequency limits. The selection remains in source coordinates. */
final class SpectrumViewRange {
    static final int WIDTH = 640, ROWS = 180;
    enum Overlap {
        HALF(2, "50%"),
        THREE_QUARTERS(4, "75%"),
        SEVEN_EIGHTHS(8, "87.5%");
        final int divisor;
        final String label;
        Overlap(int divisor, String label) {
            this.divisor = divisor;
            this.label = label;
        }
        int step(int size) {
            return size / divisor;
        }
    }
    final int total, from, to;
    final double low, high;

    SpectrumViewRange(int total) {
        this(total, 0, total, 0, 1);
    }
    private SpectrumViewRange(int total, int from, int to, double low, double high) {
        this.total = total;
        this.from = from;
        this.to = to;
        this.low = low;
        this.high = high;
    }
    boolean full() {
        return from == 0 && to == total && low == 0 && high == 1;
    }
    double timeAt(double x) {
        return from + x * (to - from);
    }
    double bandAt(double y) {
        return low + y * (high - low);
    }
    double timeFraction(double sample) {
        return (sample - from) / (to - from);
    }
    double bandFraction(double band) {
        return (band - low) / (high - low);
    }
    private static double clamp(double n, double lo, double hi) {
        return Math.max(lo, Math.min(hi, n));
    }

    // Keep the source anchor under a specific screen coordinate, including while panning.
    SpectrumViewRange place(double timeSpan, double bandSpan, double time, double band, double x, double y) {
        int width = (int) Math.round(clamp(timeSpan, Math.min(6 * Spectrum.HOP, total), total));
        double height = clamp(bandSpan, .004, 1);
        int left = (int) Math.round(clamp(time - x * width, 0, total - width));
        double bottom = clamp(band - y * height, 0, 1 - height);
        return new SpectrumViewRange(total, left, left + width, bottom, bottom + height);
    }
    SpectrumViewRange scale(double factor, double x, double y) {
        return place((to - from) / factor, (high - low) / factor, timeAt(x), bandAt(y), x, y);
    }
    SpectrumViewRange around(int start, int end, SpectralRegion region) {
        double bottom = region == null ? low : region.low, top = region == null ? high : region.high;
        return place((end - start) * 1.15, region == null ? high - low : (top - bottom) * 1.15,
            (start + (double) end) / 2, (top + bottom) / 2, .5, .5);
    }

    /** Rasterize visible FFT frames from the original WAV, taking the peak per pixel. */
    byte[] detail(File file, BooleanSupplier cancelled) throws IOException {
        return detail(file, Spectrum.N, Overlap.SEVEN_EIGHTHS, cancelled);
    }
    byte[] detail(File file, int size, Overlap overlap, BooleanSupplier cancelled) throws IOException {
        return detail(file, size, overlap, cancelled, null);
    }
    byte[] detail(File file, int size, Overlap overlap, BooleanSupplier cancelled, SpectralTone tone) throws IOException {
        if (cancelled.getAsBoolean())
            return null;
        Spectrum fft = new Spectrum(size);
        int step = overlap.step(size);
        int[] firstBin = new int[ROWS], lastBin = new int[ROWS];
        for (int row = 0; row < ROWS; row++) {
            double left = SpectralRegion.hzForHeight(bandAt(row / (double) ROWS)) * fft.size / Wave.RATE;
            double right =
                SpectralRegion.hzForHeight(bandAt((row + 1) / (double) ROWS)) * fft.size / Wave.RATE;
            int nearest = (int) Math.round((left + right) * .5);
            firstBin[row] = Math.min(fft.bins - 1, Math.min(nearest, (int) Math.ceil(left)));
            lastBin[row] = Math.min(fft.bins - 1, Math.max(nearest, (int) Math.ceil(right) - 1));
        }
        byte[] image = new byte[WIDTH * ROWS];

        double[] magnitude = new double[fft.bins];
        try (Wave.Reader in = new Wave.Reader(file); Spectrum.Pair pair = new Spectrum.Pair(in, fft)) {
            SpectralStream.Gains filter = tone == null ? null : tone.open(pair);
            double[] gains = filter == null ? null : new double[fft.bins];
            int first = (from / step) * step;
            Spectrum.Pair.Display frames = pair.new Display(first, step);
            for (int center = first; center < to + step / 2; center += step) {
                if (cancelled.getAsBoolean())
                    return null;
                frames.read(magnitude);
                if (filter != null) {
                    filter.compute(magnitude, center, gains);
                    for (int k = 0; k < gains.length; k++) magnitude[k] *= gains[k];
                }
                int x0 = Math.max(0, (int) Math.floor(WIDTH * timeFraction(center - step / 2)));
                int x1 = Math.min(WIDTH, (int) Math.ceil(WIDTH * timeFraction(center + step / 2)));
                if (x1 <= x0)
                    continue;
                for (int row = 0; row < ROWS; row++) {
                    double peak = 0;
                    for (int k = firstBin[row]; k <= lastBin[row]; k++)
                        peak = Math.max(peak, magnitude[k]);
                    float db =
                        (float) Math.max(-85, 20 * Math.log10(Math.max(1, peak) / (32768 * fft.size * .32)));
                    int value = Math.min(255, (int) ((db + 85) * 3));
                    int offset = row * WIDTH;
                    for (int x = x0; x < x1; x++)
                        if (value > (image[offset + x] & 255))
                            image[offset + x] = (byte) value;
                }
            }
        }
        return image;
    }
}
