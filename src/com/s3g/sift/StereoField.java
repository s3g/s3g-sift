package com.s3g.sift;

import java.io.File;
import java.io.IOException;

/** Frequency-dependent mid-to-side routing. Positive pan adds to the right channel. */
final class StereoField {
    enum Recipe {
        TILT("Low left / high right", "The pivot is centered. One octave below goes left and one above goes right."),
        OCTAVES("Alternating octaves", "The reference goes left. Each octave above or below switches sides."),
        HARMONICS("Odd / even harmonics", "Odd multiples of the fundamental go left. Even multiples go right."),
        ORBIT("Orbiting octaves", "Octaves move between left and right in opposite directions over one cycle."),
        CUSTOM("Custom three-band", "Set two crossovers and pan each band from −100 (left) to +100 (right).");

        final String label, description;
        Recipe(String label, String description) {
            this.label = label;
            this.description = description;
        }
    }

    final Recipe recipe;
    final int from, to, fft, rate, width, reference, upper, lowPan, midPan, highPan, periodMs;
    final boolean mirror;
    final SpectralRegion region;

    StereoField(Recipe recipe, int from, int to, SpectralRegion region, int fft, int rate, int width,
        boolean mirror, int reference, int upper, int lowPan, int midPan, int highPan, int periodMs) {
        this.recipe = recipe;
        this.from = from;
        this.to = to;
        this.region = region;
        this.fft = region != null && region.cells != null && region.cells.hop == region.cells.size / 8
            ? region.cells.size : fft;
        this.rate = rate;
        this.width = width;
        this.mirror = mirror;
        this.reference = reference;
        this.upper = upper;
        this.lowPan = lowPan;
        this.midPan = midPan;
        this.highPan = highPan;
        this.periodMs = periodMs;
    }

    private static double log2(double ratio) {
        return Math.log(ratio) / Math.log(2);
    }
    // Crossfade across one third of an octave, centered on the crossover.
    private static double transition(double octaves) {
        double t = Math.max(0, Math.min(1, .5 + 3 * octaves));
        return t * t * (3 - 2 * t);
    }

    private DetailAudio.Mask mask() {
        int bins = fft / 2 + 1;
        double[] pan = new double[bins], quadrature = new double[bins];
        double amount = width * (mirror ? -.01 : .01);
        for (int k = 0; k < bins; k++) {
            double hz = k * (double) rate / fft;
            // The half-bin floor keeps the octave rules well-defined at DC.
            double octaves = log2(Math.max(rate * .5 / fft, hz) / reference);
            switch (recipe) {
                case TILT:
                    pan[k] = Math.sin(Math.PI * .5 * Math.max(-1, Math.min(1, octaves)));
                    break;
                case OCTAVES:
                case ORBIT:
                    pan[k] = -Math.cos(Math.PI * octaves);
                    if (recipe == Recipe.ORBIT)
                        quadrature[k] = Math.sin(Math.PI * octaves);
                    break;
                case HARMONICS:
                    pan[k] = Math.cos(Math.PI * hz / reference);
                    break;
                case CUSTOM:
                    double lo = transition(octaves);
                    double hi = transition(log2(Math.max(rate * .5 / fft, hz) / upper));
                    pan[k] = (lowPan * (1 - lo) + midPan * (lo - hi) + highPan * hi) / 100.0;
                    break;
            }
            pan[k] *= amount;
            quadrature[k] *= amount;
        }
        SpectralRegion.Mask selected = region == null ? null : region.new Mask(fft, fft / 8);
        return (center, n, gains) -> {
            double x = 1, y = 0;
            if (recipe == Recipe.ORBIT) {
                double phase = 2 * Math.PI * (center - from) / (periodMs * (Wave.RATE / 1000.0));
                x = Math.cos(phase);
                y = Math.sin(phase);
            }
            if (selected != null)
                selected.at(center);
            for (int k = 0; k < gains.length; k++) {
                double balance = pan[k] * x + quadrature[k] * y;
                gains[k] = selected == null ? balance : balance * selected.weights[k];
            }
        };
    }

    /** The caller owns the reader. Both the dry read and each analysis frame seek explicitly. */
    final class Stream {
        private final Wave.Reader in;
        private int pos;
        private DetailAudio.Stream side;
        private float[] change = new float[0];

        Stream(Wave.Reader in, int start) {
            this.in = in;
            pos = start;
        }
        int read(float[] stereo, int frames) throws IOException {
            in.seek(pos);
            int n = in.interleaved(stereo, frames, 2);
            int a = Math.max(pos, from), b = Math.min(pos + n, to);
            if (width != 0 && b > a) {
                if (side == null)
                    side = new DetailAudio.Stream(in, a, fft, mask(), true);
                if (change.length < b - a)
                    change = new float[b - a];
                side.read(change, b - a);
                for (int t = a; t < b; t++) {
                    int i = (t - pos) * 2;
                    int l = Wave.code(stereo[i]), r = Wave.code(stereo[i + 1]);
                    double edge = 1;
                    if (from > 0) edge = Math.min(edge, (t - from) / 120.0);
                    if (to < in.count) edge = Math.min(edge, (to - 1 - t) / 120.0);
                    long shift = Math.round(change[t - a] * (256.0 * edge));
                    int lower = Math.max(l - Wave.MAX_CODE, Wave.MIN_CODE - r);
                    int upper = Math.min(l - Wave.MIN_CODE, Wave.MAX_CODE - r);
                    int delta = (int) Math.max(lower, Math.min(upper, shift));
                    stereo[i] = (l - delta) / 256f;
                    stereo[i + 1] = (r + delta) / 256f;
                }
            }
            pos += n;
            return n;
        }
    }

    void render(File source, File output) throws IOException {
        try (Wave.Reader in = new Wave.Reader(source); Wave.Writer out = new Wave.Writer(output, 2)) {
            Stream stream = new Stream(in, 0);
            float[] block = new float[8192];
            for (int n; (n = stream.read(block, 4096)) > 0;)
                out.put(block, n);
        }
    }
}
