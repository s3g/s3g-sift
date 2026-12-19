package com.s3g.sift;

import java.util.Arrays;
import java.util.Locale;

/** Photographic adjustments expressed as linked per-bin gains. One session has a fixed selection. */
final class SpectralTone implements SpectralStream.Source {
    enum Control {
        EXPOSURE("Exposure", 18), BRIGHTNESS("Brightness", 12),
        CONTRAST("Contrast", 100), SATURATION("Saturation", 100);
        final String label;
        final int limit;
        Control(String label, int limit) { this.label = label; this.limit = limit; }
        String format(int value) {
            if (this == BRIGHTNESS) return String.format(Locale.US, "%+.2f dB/oct", value / 4.0);
            return String.format(Locale.US, this == EXPOSURE ? "%+d dB" : "%+d%%", value);
        }
    }

    static final class Settings {
        static final Settings FLAT = new Settings(new int[Control.values().length]);
        private final int[] values;
        final boolean neutral;
        private Settings(int[] values) {
            this.values = values;
            neutral = Arrays.stream(values).allMatch(v -> v == 0);
        }
        int get(Control c) { return values[c.ordinal()]; }
        Settings with(Control c, int value) {
            int[] next = values.clone();
            next[c.ordinal()] = Math.max(-c.limit, Math.min(c.limit, value));
            return new Settings(next);
        }
    }

    final int from, to, total;
    final SpectralRegion region;
    volatile Settings settings = Settings.FLAT;
    volatile boolean bypass;

    SpectralTone(int from, int to, int total, SpectralRegion region) {
        this.from = from;
        this.to = to;
        this.total = total;
        this.region = region;
    }
    SpectralTone snapshot() {
        SpectralTone copy = new SpectralTone(from, to, total, region);
        copy.settings = settings;
        copy.bypass = bypass;
        return copy;
    }
    public SpectralStream.Gains open(Spectrum.Pair pair) { return new Bins(pair.first.size); }

    final class Bins implements SpectralStream.Gains {
        private final int size;
        private final double scale;
        private final int[] low, high;
        private final double[] db, sum, octave;
        private final SpectralRegion.Mask mask;
        Bins(int size) {
            this.size = size;
            int n = size / 2 + 1;
            scale = 1.0 / (32768 * size * .32);
            db = new double[n]; sum = new double[n + 1]; octave = new double[n];
            low = new int[n]; high = new int[n];
            mask = region == null ? null : region.new Mask(size);
            double halfBand = Math.pow(2, 1.0 / 6);
            for (int k = 0; k < n; k++) {
                octave[k] = Math.log(Math.max(40, k * (double) Wave.RATE / size) / 1000) / Math.log(2);
                low[k] = Math.max(0, Math.min(k - 1, (int)Math.floor(k / halfBand)));
                high[k] = Math.min(n, Math.max(k + 2, 1 + (int)Math.ceil(k * halfBand)));
            }
        }
        // A fractional mask blends dry and wet amplitudes. Time selections taper at their edges.
        private double coverage(int center) {
            if (mask != null) { mask.at(center); return 1; }
            int half = size / 4;
            int left = center - half, right = center + half;
            int head = from == 0 ? left : Math.max(from, left);
            int tail = to == total ? right : Math.min(to, right);
            return Math.max(0, tail - head) / (double)(right - left);
        }
        private void envelope() {
            sum[0] = 0;
            for (int k = 0; k < db.length; k++) sum[k+1] = sum[k] + db[k];
        }
        private double delta(Settings s, int k) {
            double local = (sum[high[k]] - sum[low[k]]) / (high[k] - low[k]);
            double change = s.get(Control.EXPOSURE) + .25 * s.get(Control.BRIGHTNESS) * octave[k]
                + .0075 * s.get(Control.CONTRAST) * (db[k] + 36)
                + .01 * s.get(Control.SATURATION) * (db[k] - local);
            return Math.max(-30, Math.min(24, change));
        }
        public void compute(double[] mag, int center, double[] gains) {
            Settings s = settings;
            if (bypass || s.neutral) { Arrays.fill(gains, 1); return; }
            double time = coverage(center);
            if (s.get(Control.BRIGHTNESS) == 0 && s.get(Control.CONTRAST) == 0 && s.get(Control.SATURATION) == 0) {
                double delta = Math.pow(10, s.get(Control.EXPOSURE)/20.0) - 1;
                if (mask == null) Arrays.fill(gains, 1 + time * delta);
                else for (int k = 0; k < gains.length; k++) gains[k] = 1 + mask.weights[k] * delta;
                return;
            }
            for (int k = 0; k < db.length; k++) db[k] = 20 * Math.log10(Math.max(.00001, mag[k] * scale));
            envelope();
            for (int k = 0; k < db.length; k++) {
                double w = mask == null ? time : mask.weights[k];
                gains[k] = w == 0 ? 1 : 1 + w * (Math.pow(10, delta(s,k) / 20) - 1);
            }
        }
        // Display tiles store one byte per level (-85..0 dB) and optionally one stereo cue byte.
        void shade(byte[] cells, int offset, int stride, int center) {
            Settings s = settings;
            double time = coverage(center);
            if (time == 0) return;
            for (int k = 0; k < db.length; k++) db[k] = (cells[offset + k*stride] & 255) / 3.0 - 85;
            envelope();
            for (int k = 0; k < db.length; k++) {
                int at = offset + k*stride;
                int level = cells[at] & 255;
                if (level == 0) continue;
                double w = mask == null ? time : mask.weights[k];
                if (w <= 0) continue;
                double change = delta(s, k);
                if (w < 1) change = 20 * Math.log10(1 + w * (Math.pow(10, change/20) - 1));
                cells[at] = (byte)Math.max(0, Math.min(255, level + Math.round(3 * change)));
            }
        }
    }
}
