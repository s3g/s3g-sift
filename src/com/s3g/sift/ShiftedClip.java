package com.s3g.sift;

import java.io.*;
import java.util.Arrays;

/** Translate the analytic signal by a common Hz offset without changing the clip's frame count. */
final class ShiftedClip implements Closeable {
    private final Spectrum.Pair pair;
    private final Spectrum fft;
    private final double[] mag, cos, sin;
    private final double[][] tail;
    private final double omega;
    private final int firstBin, lastBin;
    private int center;

    ShiftedClip(Wave.Reader clip, int size, int offsetHz) throws IOException {
        fft = new Spectrum(size);
        omega = 2 * Math.PI * offsetHz / Wave.RATE;
        double shiftBins = offsetHz * (double)size / Wave.RATE;
        firstBin = Math.max(0, (int)Math.ceil(-shiftBins));
        lastBin = Math.min(fft.hop, (int)Math.floor(fft.hop - shiftBins));
        mag = new double[fft.bins];
        cos = new double[size]; sin = new double[size];
        for (int i = 0; i < size; i++) { cos[i] = Math.cos(omega*i); sin[i] = Math.sin(omega*i); }
        tail = new double[clip.channels][fft.hop];
        pair = new Spectrum.Pair(clip,fft);
        try {
            pair.seekCenter(0);
            frame(null, 0);  // prime the overlap before sample zero
        } catch (IOException error) { pair.close(); throw error; }
    }
    void frame(float[] dest, int outputs) throws IOException {
        pair.frame(mag);
        double angle = omega * (center - fft.hop);
        double c = Math.cos(angle), s = Math.sin(angle);
        for (int ch = 0; ch < pair.channels; ch++) {
            Spectrum f = ch == 0 ? fft : pair.second;
            Arrays.fill(f.re, 0, firstBin, 0);
            Arrays.fill(f.im, 0, firstBin, 0);
            Arrays.fill(f.re, lastBin+1, f.size, 0);
            Arrays.fill(f.im, lastBin+1, f.size, 0);
            for (int k = Math.max(1, firstBin); k <= Math.min(f.hop - 1, lastBin); k++) {
                f.re[k] *= 2;
                f.im[k] *= 2;
            }
            f.transform(f.re, f.im, true);
            for (int i = 0; i < f.size; i++) {
                double real = f.re[i] * (c*cos[i] - s*sin[i]) - f.im[i] * (s*cos[i] + c*sin[i]);
                double sample = real * f.window[i];
                if (i >= f.hop) tail[ch][i-f.hop] = sample;
                else if (dest != null) {
                    float value = Wave.quantize(sample + tail[ch][i]);
                    dest[i*outputs+ch] = value;
                    if (pair.channels == 1 && outputs == 2) dest[i*outputs+1] = value;
                }
            }
        }
        center += fft.hop;
    }
    public void close() throws IOException { pair.close(); }
}
