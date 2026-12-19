package com.s3g.sift;

import java.io.*;

/** Source coordinates belong to the clipboard. The movable target belongs to the open Paste page. */
final class ClipboardPlacement {
    static final int NYQUIST = Wave.RATE / 2;
    final int origin, length, lowHz, highHz, anchorHz;
    int at, shiftHz;
    boolean mix;

    ClipboardPlacement(int origin, int length, int lowHz, int highHz, int anchorHz, int cursor, boolean mix) {
        this.origin = origin;
        this.length = length;
        this.lowHz = lowHz;
        this.highHz = highHz;
        this.anchorHz = anchorHz;
        this.at = cursor;
        this.mix = mix;
    }
    void place(int frame, int hz) {
        at = Math.max(0, Math.min(Wave.MAX_SAMPLES - length, frame));
        shiftHz = Math.max(0, Math.min(NYQUIST, hz)) - anchorHz;
    }
    boolean fits(int total) {
        return TakeEditor.pasteLength(total, at, length, mix) <= Wave.MAX_SAMPLES;
    }
    static int anchor(File clip, SpectralRegion region, int fftSize) throws IOException {
        if (region != null)
            return (int)Math.round(SpectralRegion.hzForHeight((region.low + region.high) * .5));
        // Time selections have no frequency coordinate. Use the strongest sampled band across both channels.
        Spectrum fft = new Spectrum(fftSize);
        double[] mag = new double[fft.bins], energy = new double[fft.bins];
        try (Wave.Reader in = new Wave.Reader(clip); Spectrum.Pair pair = new Spectrum.Pair(in, fft)) {
            int span = Math.min(in.count, fftSize);
            int windows = Math.min(24, (in.count + span - 1) / span);
            for (int i = 0; i < windows; i++) {
                int start = windows == 1 ? 0 : (int)((long)i * (in.count - span) / (windows - 1));
                pair.window(start, span, mag);
                for (int k = 0; k < mag.length; k++) energy[k] += mag[k] * mag[k];
            }
        }
        int peak = 0;
        for (int k = 1; k < energy.length; k++) if (energy[k] > energy[peak]) peak = k;
        return energy[peak] == 0 ? 1000 : (int)Math.round(peak * (double)Wave.RATE / fftSize);
    }
}
