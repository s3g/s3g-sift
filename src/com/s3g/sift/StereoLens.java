package com.s3g.sift;

import java.io.*;
import java.util.BitSet;

/** Balance is right-channel power fraction. Coherence averages complex cross-power over five bins. */
final class StereoLens {
    enum Mode { LEVEL, BALANCE, COHERENCE }
    static final StereoLens OFF = new StereoLens(Mode.LEVEL, 0, 100);
    final Mode mode;
    final int low, high;
    StereoLens(Mode mode, int low, int high) {
        this.mode = mode;
        this.low = low;
        this.high = high;
    }
    boolean filters() { return mode != Mode.LEVEL && (low > 0 || high < 100); }
    boolean accepts(byte value) {
        int percent = Math.round((value & 255) * (100f / 255));
        return percent >= low && percent <= high;
    }
    static void measure(Spectrum.Pair pair, Mode mode, byte[] out) {
        Spectrum l = pair.first, r = pair.second;
        if (r == null) throw new IllegalArgumentException("Stereo lens requires two channels");
        double ll = 0, rr = 0, cr = 0, ci = 0;
        int radius = mode == Mode.COHERENCE ? 2 : 0;
        for (int k = -radius; k < out.length; k++) {
            for (int side = 0; side < 2; side++) {
                int b = side == 0 ? k + radius : k - radius - 1;
                if (b < 0 || b >= out.length) continue;
                int sign = side == 0 ? 1 : -1;
                double a = l.re[b], i = l.im[b], c = r.re[b], j = r.im[b];
                ll += sign * (a*a + i*i);
                rr += sign * (c*c + j*j);
                if (radius > 0) {
                    cr += sign * (a*c + i*j);
                    ci += sign * (i*c - a*j);
                }
            }
            if (k < 0) continue;
            double v = mode == Mode.BALANCE ? (ll + rr > 1 ? rr / (ll + rr) : .5)
                : ll > 1 && rr > 1 ? (cr*cr + ci*ci) / (ll*rr) : 0;
            out[k] = (byte)Math.round(255 * Math.max(0, Math.min(1, v)));
        }
    }
    SpectralRegion focus(File wav, int size, int from, int to, SpectralRegion region) throws IOException {
        Spectrum fft = new Spectrum(size);
        BitSet bits = new BitSet();
        byte[] cue = new byte[fft.bins];
        double[] mag = new double[fft.bins];
        SpectralRegion.Mask mask = region == null ? null : region.new Mask(size);
        try (Wave.Reader reader = new Wave.Reader(wav); Spectrum.Pair pair = new Spectrum.Pair(reader, fft)) {
            if (pair.channels != 2) throw new IOException("Choose a linked stereo take");
            int first = from / fft.hop * fft.hop;
            pair.seekCenter(first);
            for (int p = first; p < Math.min(reader.count, to + fft.hop / 2); p += fft.hop) {
                pair.frame(mag);
                if (p + fft.hop / 2 > from) {
                    measure(pair, mode, cue);
                    if (mask != null) mask.at(p);
                    for (int k = 0; k < fft.bins; k++)
                        if (mag[k] > fft.size * .6 && accepts(cue[k]) && (mask == null || mask.weights[k] > 0))
                            bits.set((p / fft.hop) * fft.bins + k);
                }
            }
            SpectralCells cells = SpectralCells.from(bits, size, reader.count);
            if (cells == null) throw new IOException("No audible cells inside that stereo range");
            return new SpectralRegion(cells.clipped(from,to));
        }
    }
}
