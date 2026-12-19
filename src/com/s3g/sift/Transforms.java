package com.s3g.sift;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Offline PCM transforms. Input is the already isolated selection, in the active layer. */
final class Transforms {
    enum Effect {
        RESYNTH("Resynth", "Peak count", 1, 64, 12),
        CONVOLVE("Convolve", "Impulse (ms)", 1, 2000, 500),
        EXPAND("Expand", "Time factor (×)", 1, 8, 2),
        TRANSPOSE("Transpose", "Semitones", -24, 24, 0),
        ACCUMULATE("Accumulate", "Half-life (ms)", 50, 3000, 500);
        final String label, parameter;
        final int min, max, initial;
        Effect(String label, String parameter, int min, int max, int initial) {
            this.label = label;
            this.parameter = parameter;
            this.min = min;
            this.max = max;
            this.initial = initial;
        }
    }
    static String interval(int semitones) {
        return (semitones > 0 ? "+" : "") + semitones + " st";
    }

    static int length(Effect effect, int count, int impulseCount, int value) throws IOException {
        return length(effect, count, impulseCount, value, 0);
    }
    static int length(Effect effect, int count, int impulseCount, int value, int tailMs) throws IOException {
        if (tailMs < 0 || tailMs > 30000 || (tailMs != 0 && effect != Effect.ACCUMULATE))
            throw new IOException("Invalid effect tail");
        if (value < effect.min || value > effect.max)
            throw new IOException(effect.parameter + " must be between " + effect.min + " and " + effect.max);
        long n = count + tailMs * (long) Wave.RATE / 1000;
        if (effect == Effect.EXPAND)
            n *= value;
        if (effect == Effect.CONVOLVE)
            n += Math.min(impulseCount, value * Wave.RATE / 1000) - 1;
        if (n < 1 || n > Wave.MAX_SAMPLES)
            throw new IOException("Result exceeds 15 minutes · select a shorter range");
        return (int) n;
    }

    static void render(File input, File output, File impulse, Effect effect, int value, int fftSize,
        Analysis.Progress progress) throws IOException {
        render(input, output, impulse, effect, value, fftSize, 0, progress);
    }
    static void render(File input, File output, File impulse, Effect effect, int value, int fftSize,
        int tailMs, Analysis.Progress progress) throws IOException {
        File response = impulse == null ? input : impulse;
        int count = Wave.samples(input);
        int total =
            length(effect, count, effect == Effect.CONVOLVE ? Wave.samples(response) : 0, value, tailMs);
        if (effect == Effect.TRANSPOSE && value == 0) {
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(output))) {
                Wave.export(input, 0, count, null, fftSize, out, progress);
            }
            return;
        }
        int channels =
            Math.max(Wave.channels(input), effect == Effect.CONVOLVE ? Wave.channels(response) : 1);
        File[] scratch = {new File(output.getParentFile(), "render.f32"),
            new File(output.getParentFile(), "render-right.f32")};
        try {
            double peak = 0;
            double irPower = effect == Effect.CONVOLVE ? impulsePower(response, value) : 1;
            if (effect == Effect.ACCUMULATE || (effect == Effect.EXPAND && Integer.bitCount(value) != 1)
                || effect == Effect.TRANSPOSE || channels == 2 && effect != Effect.CONVOLVE) {
                try (Wave.Reader in = new Wave.Reader(input); FloatOutput l = new FloatOutput(scratch[0]);
                     FloatOutput r = channels == 2 ? new FloatOutput(scratch[1]) : null) {
                    linkedSpectral(in, fftSize, effect, value, total, l, r, progress);
                    peak = Math.max(l.peak, r == null ? 0 : r.peak);
                }
            } else
                for (int c = 0; c < channels; c++) {
                    final int channel = c;
                    Analysis.Progress pass = p -> progress.update((88 * channel + p) / channels);
                    try (FloatOutput raw = new FloatOutput(scratch[c]);
                         Wave.Reader in = new Wave.Reader(input, c)) {
                        if (effect == Effect.CONVOLVE)
                            convolve(in, response, c, irPower, value, raw, pass);
                        else
                            spectral(in, fftSize, effect, value, total, raw, pass);
                        peak = Math.max(peak, raw.peak);
                    }
                }
            for (int c = 0; c < channels; c++)
                if (scratch[c].length() != 4L * total)
                    throw new IOException("Incomplete audio render");
            encode(scratch, channels, output, total, peak, progress);
        } finally {
            for (File f : scratch)
                f.delete();
        }
    }

    // One normalization for the stereo impulse preserves its channel balance, including a silent side.
    private static double impulsePower(File impulse, int ms) throws IOException {
        double max = 0;
        for (int c = 0; c < Wave.channels(impulse); c++)
            try (Wave.Reader ir = new Wave.Reader(impulse, c)) {
                float[] pcm = new float[Math.min(ir.count, ms * Wave.RATE / 1000)];
                ir.read(pcm, pcm.length);
                double power = 0;
                for (float x : pcm)
                    power += x * (double) x;
                max = Math.max(max, power);
            }
        if (max == 0)
            throw new IOException("Silent impulse · choose a different clip or IR length");
        return max;
    }

    private static void linkedSpectral(Wave.Reader in, int size, Effect effect, int value, int total,
        FloatOutput left, FloatOutput right, Analysis.Progress progress) throws IOException {
        Spectrum fft = new Spectrum(size);
        boolean transpose = effect == Effect.TRANSPOSE;
        double pitchRatio = transpose ? Math.pow(2, value / 12.0) : 1;
        double stretch = effect == Effect.EXPAND ? value : pitchRatio;
        int step = (int) Math.max(1, Math.floor(size / (4 * Math.max(1, stretch))));
        int stretchedLength = Math.max(1, (int) Math.round(total * pitchRatio));
        SincKernel kernel = transpose ? new SincKernel(pitchRatio) : null;
        int channels = in.channels;
        try (Spectrum.Pair pair = new Spectrum.Pair(in, fft)) {
            Spectrum.Pair.Display frames = pair.new Display(0, step);
            FloatOutput[] outputs = {left, right};
            ResampledOutput[] resampled = new ResampledOutput[channels];
            if (transpose)
                for (int c = 0; c < channels; c++)
                    resampled[c] = new ResampledOutput(outputs[c], kernel, pitchRatio, total);
            double[] mag = new double[fft.bins], rotation = new double[fft.bins];
            double[][] previousRe = new double[channels][fft.bins],
                       previousIm = new double[channels][fft.bins], signal = new double[channels][size];
            double[] weights = new double[size], block = new double[size];
            int[] peaks = new int[effect == Effect.RESYNTH ? value : 0];
            boolean[] keep = new boolean[fft.bins];
            // Place each synthesis frame on the stretched timeline, then resample back to source length.
            // Absolute frame positions avoid accumulating pitch error at noninteger ratios.
            Accumulator accumulator =
                effect == Effect.ACCUMULATE ? new Accumulator(fft, channels, step, value) : null;
            int center = 0, previousHop = 0;
            for (int frame = 0; center < stretchedLength + size / 2; frame++) {
                int next = (int) Math.round((frame + 1L) * step * stretch), hop = next - center;
                frames.read(mag);
                if (accumulator != null) {
                    accumulator.apply(pair, mag, previousRe, previousIm);
                } else if (effect != Effect.RESYNTH) {
                    // The complex dot product measures inter-frame phase advance across both channels.
                    // Apply one rotation per peak region to both spectra, retaining inter-channel phase.
                    for (int k = 1; k < fft.bins - 1; k++) {
                        double real = 0, imag = 0;
                        for (int c = 0; c < channels; c++) {
                            Spectrum f = c == 0 ? fft : pair.second;
                            real += f.re[k] * previousRe[c][k] + f.im[k] * previousIm[c][k];
                            imag += f.im[k] * previousRe[c][k] - f.re[k] * previousIm[c][k];
                            previousRe[c][k] = f.re[k];
                            previousIm[c][k] = f.im[k];
                        }
                        if (center > 0) {
                            double tau = 2 * Math.PI, expected = tau * k * step / size;
                            double error = Math.atan2(imag, real) - expected;
                            error -= tau * Math.rint(error / tau);
                            rotation[k] = Math.IEEEremainder(
                                rotation[k] + (expected + error) * (previousHop - step) / step, tau);
                        }
                    }
                    int start = 1, peak = -1;
                    for (int k = 1; k < fft.bins - 1; k++) {
                        if (mag[k] <= mag[k - 1] || mag[k] < mag[k + 1])
                            continue;
                        if (peak >= 0) {
                            int end = (peak + k) / 2 + 1;
                            rotate(pair, start, end, rotation[peak]);
                            start = end;
                        }
                        peak = k;
                    }
                    rotate(pair, start, fft.bins - 1, peak < 0 ? 0 : rotation[peak]);
                } else {
                    retainPeaks(fft, mag, peaks, keep);
                    retainPeaks(pair.second, mag, peaks, keep);
                }
                for (int i = 0; i < size; i++)
                    weights[i] += fft.window[i] * fft.window[i];
                for (int c = 0; c < channels; c++) {
                    Spectrum f = c == 0 ? fft : pair.second;
                    f.transform(f.re, f.im, true);
                    for (int i = 0; i < size; i++)
                        signal[c][i] += f.re[i] * fft.window[i];
                    int start = center - size / 2;
                    int offset = Math.max(0, -start);
                    int n = Math.min(hop, stretchedLength - start) - offset;
                    if (n > 0) {
                        for (int i = 0; i < n; i++)
                            block[i] = signal[c][offset + i] / weights[offset + i];
                        if (effect == Effect.ACCUMULATE && total > in.count) {
                            int fade = Math.min(total - in.count, Wave.RATE / 200);
                            for (int i = Math.max(0, total - fade - start - offset); i < n; i++)
                                block[i] *= (total - 1 - start - offset - i) / (double) fade;
                        }
                        if (transpose)
                            resampled[c].put(block, n);
                        else
                            outputs[c].put(block, n);
                    }
                    System.arraycopy(signal[c], hop, signal[c], 0, size - hop);
                    Arrays.fill(signal[c], size - hop, size, 0);
                }
                System.arraycopy(weights, hop, weights, 0, size - hop);
                Arrays.fill(weights, size - hop, size, 0);
                center = next;
                previousHop = hop;
                progress.update((int) Math.min(88, 88L * center / stretchedLength));
            }
            if (transpose)
                for (ResampledOutput channel : resampled)
                    channel.finish();
        }
    }
    /** Hold the strongest decaying band in linked stereo. Advance its phase even through silence. */
    private static final class Accumulator {
        final double decay;
        final double[] level, turnRe, turnIm, binRe, binIm;
        final double[][] heldRe, heldIm;
        Accumulator(Spectrum fft, int channels, int step, int halfLifeMs) {
            decay = Math.pow(.5, 1000.0 * step / ((double) Wave.RATE * halfLifeMs));
            level = new double[fft.bins];
            turnRe = new double[fft.bins];
            turnIm = new double[fft.bins];
            binRe = new double[fft.bins];
            binIm = new double[fft.bins];
            heldRe = new double[channels][fft.bins];
            heldIm = new double[channels][fft.bins];
            for (int k = 0; k < fft.bins; k++) {
                double phase = 2 * Math.PI * k * step / fft.size;
                binRe[k] = Math.cos(phase);
                binIm[k] = Math.sin(phase);
            }
        }
        void apply(Spectrum.Pair pair, double[] mag, double[][] prevRe, double[][] prevIm) {
            for (int k = 0; k < mag.length; k++) {
                boolean capture = mag[k] >= level[k] * decay;
                double dot = 0, cross = 0;
                for (int c = 0; c < pair.channels; c++) {
                    Spectrum f = c == 0 ? pair.first : pair.second;
                    double re = f.re[k], im = f.im[k];
                    dot += re * prevRe[c][k] + im * prevIm[c][k];
                    cross += im * prevRe[c][k] - re * prevIm[c][k];
                    prevRe[c][k] = re;
                    prevIm[c][k] = im;
                    if (!capture) {
                        re = decay * (heldRe[c][k] * turnRe[k] - heldIm[c][k] * turnIm[k]);
                        im = decay * (heldRe[c][k] * turnIm[k] + heldIm[c][k] * turnRe[k]);
                        f.re[k] = re;
                        f.im[k] = im;
                        if (k > 0 && k < f.size / 2) {
                            f.re[f.size - k] = re;
                            f.im[f.size - k] = -im;
                        }
                    }
                    heldRe[c][k] = re;
                    heldIm[c][k] = im;
                }
                if (capture) {
                    level[k] = mag[k];
                    double norm = Math.hypot(dot, cross);
                    turnRe[k] = norm > 1e-12 ? dot / norm : binRe[k];
                    turnIm[k] = norm > 1e-12 ? cross / norm : binIm[k];
                } else
                    level[k] *= decay;
            }
        }
    }

    private static void rotate(Spectrum.Pair pair, int from, int to, double angle) {
        double cos = Math.cos(angle), sin = Math.sin(angle);
        for (int c = 0; c < pair.channels; c++) {
            Spectrum f = c == 0 ? pair.first : pair.second;
            for (int k = from; k < to; k++) {
                double re = f.re[k], im = f.im[k];
                f.re[k] = f.re[f.size - k] = re * cos - im * sin;
                f.im[k] = re * sin + im * cos;
                f.im[f.size - k] = -f.im[k];
            }
        }
    }

    /** Stream the stretched frames through a band-limited resampler into the existing render staging. */
    private static final class ResampledOutput {
        private final FloatOutput out;
        private final SincKernel kernel;
        private final double ratio;
        private final int length;
        private final double[] ring, block = new double[4096];
        private int loaded = -1, written, buffered, slot;
        private double last;
        ResampledOutput(FloatOutput out, SincKernel kernel, double ratio, int length) {
            this.out = out;
            this.kernel = kernel;
            this.ratio = ratio;
            this.length = length;
            ring = new double[kernel.taps * 2];
        }
        void put(double[] data, int n) throws IOException {
            for (int i = 0; i < n; i++)
                push(data[i]);
        }
        private void push(double sample) throws IOException {
            if (loaded < 0)
                Arrays.fill(ring, sample);
            last = sample;
            loaded++;
            ring[slot] = ring[slot + kernel.taps] = sample;
            if (++slot == kernel.taps)
                slot = 0;
            while (written < length) {
                double position = written * ratio;
                int center = (int) position;
                if (center + kernel.radius > loaded)
                    break;
                // At first availability the ring starts at center - radius. Multiple
                // fractional phases may share this same center when pitching down.
                double[] weights = kernel.weights[(int) ((position - center) * SincKernel.PHASES)];
                double sum = 0;
                for (int j = 0; j < kernel.taps; j++)
                    sum += ring[slot + j] * weights[j];
                block[buffered++] = sum;
                written++;
                if (buffered == block.length) {
                    out.put(block, buffered);
                    buffered = 0;
                }
            }
        }
        void finish() throws IOException {
            while (written < length)
                push(last);
            out.put(block, buffered);
        }
    }

    private static void spectral(Wave.Reader in, int size, Effect effect, int value, int total,
        FloatOutput raw, Analysis.Progress progress) throws IOException {
        Spectrum fft = new Spectrum(size);
        int hop = size / 4, step = effect == Effect.EXPAND ? hop / value : hop;
        Spectrum.DisplayFrames frames = fft.new DisplayFrames(in, 0, step);
        double[] mag = new double[fft.bins], previous = new double[fft.bins], phase = new double[fft.bins];
        int[] peaks = new int[value];
        boolean[] keep = new boolean[fft.bins];
        double[] signal = new double[size], weights = new double[size], block = new double[hop];
        for (int center = 0; center < total + size / 2; center += hop) {
            frames.read(mag);
            if (effect == Effect.EXPAND)
                advancePhase(fft, mag, previous, phase, step, hop, center == 0);
            else
                retainPeaks(fft, mag, peaks, keep);
            fft.transform(fft.re, fft.im, true);
            for (int i = 0; i < size; i++) {
                double w = fft.window[i];
                signal[i] += fft.re[i] * w;
                weights[i] += w * w;
            }
            int start = center - size / 2;
            if (start >= 0) {
                int n = Math.min(hop, total - start);
                for (int i = 0; i < n; i++)
                    block[i] = signal[i] / weights[i];
                raw.put(block, n);
            }
            System.arraycopy(signal, hop, signal, 0, size - hop);
            System.arraycopy(weights, hop, weights, 0, size - hop);
            Arrays.fill(signal, size - hop, size, 0);
            Arrays.fill(weights, size - hop, size, 0);
            progress.update((int) Math.min(88, 88L * center / total));
        }
    }

    // Preserve the measured frequency of each bin as the synthesis hop gets longer.
    private static void advancePhase(
        Spectrum fft, double[] mag, double[] previous, double[] phase, int step, int hop, boolean first) {
        double tau = 2 * Math.PI;
        for (int k = 1; k < fft.bins - 1; k++) {
            double angle = Math.atan2(fft.im[k], fft.re[k]), expected = tau * k * step / fft.size;
            if (first)
                phase[k] = angle;
            else {
                double error = angle - previous[k] - expected;
                error -= tau * Math.rint(error / tau);
                phase[k] += (expected + error) * hop / step;
                phase[k] -= tau * Math.rint(phase[k] / tau);
            }
            previous[k] = angle;
        }
        // Bins belonging to one tonal peak need their original phase differences when they overlap.
        int start = 1, peak = -1;
        for (int k = 1; k < fft.bins - 1; k++) {
            if (mag[k] <= mag[k - 1] || mag[k] < mag[k + 1])
                continue;
            if (peak >= 0) {
                int boundary = (k + peak) / 2 + 1;
                lockPeak(fft, mag, previous, phase, peak, start, boundary);
                start = boundary;
            }
            peak = k;
        }
        lockPeak(fft, mag, previous, phase, peak, start, fft.bins - 1);
    }
    private static void lockPeak(
        Spectrum fft, double[] mag, double[] inputPhase, double[] phase, int peak, int start, int end) {
        double shift = peak < 0 ? 0 : phase[peak] - inputPhase[peak];
        for (int k = start; k < end; k++) {
            if (peak >= 0)
                phase[k] = inputPhase[k] + shift;
            fft.re[k] = fft.re[fft.size - k] = mag[k] * Math.cos(phase[k]);
            fft.im[k] = mag[k] * Math.sin(phase[k]);
            fft.im[fft.size - k] = -fft.im[k];
        }
    }

    private static void retainPeaks(Spectrum fft, double[] mag, int[] peaks, boolean[] keep) {
        int n = 0;
        for (int k = 0; k < mag.length; k++) {
            if (mag[k] <= 0 || k > 0 && mag[k] <= mag[k - 1] || k + 1 < mag.length && mag[k] < mag[k + 1])
                continue;
            if (n == peaks.length && mag[k] <= mag[peaks[n - 1]])
                continue;
            int j = Math.min(n, peaks.length - 1);
            while (j > 0 && mag[peaks[j - 1]] < mag[k]) {
                peaks[j] = peaks[j - 1];
                j--;
            }
            peaks[j] = k;
            if (n < peaks.length)
                n++;
        }
        Arrays.fill(keep, false);
        for (int i = 0; i < n; i++)
            Arrays.fill(keep, Math.max(0, peaks[i] - 1), Math.min(keep.length, peaks[i] + 2), true);
        for (int k = 0; k < fft.bins; k++) {
            if (keep[k])
                continue;
            fft.re[k] = fft.im[k] = 0;
            if (k > 0 && k != fft.size / 2)
                fft.re[fft.size - k] = fft.im[fft.size - k] = 0;
        }
    }

    private static void convolve(Wave.Reader in, File impulse, int channel, double power, int ms,
        FloatOutput raw, Analysis.Progress progress) throws IOException {
        int m = Math.min(Wave.samples(impulse), ms * Wave.RATE / 1000);
        int size = Math.max(2048, Integer.highestOneBit(2 * m - 1) << 1);
        int block = size - m + 1;
        Spectrum.Plan fft = new Spectrum.Plan(size);
        double[] kernel = new double[size], kernelIm = new double[size], real = new double[size],
                 imag = new double[size];
        float[] pcm = new float[Math.max(block, m)];
        try (Wave.Reader ir = new Wave.Reader(impulse, channel)) {
            ir.read(pcm, m);
        }
        double gain = 1 / Math.sqrt(power);
        for (int i = 0; i < m; i++)
            kernel[i] = pcm[i] * gain;
        fft.transform(kernel, kernelIm, false);
        double[] tail = new double[m - 1];
        for (int pos = 0; pos < in.count; pos += block) {
            int n = in.read(pcm, Math.min(block, in.count - pos));
            for (int i = 0; i < n; i++)
                real[i] = pcm[i];
            Arrays.fill(real, n, size, 0);
            Arrays.fill(imag, 0);
            fft.transform(real, imag, false);
            for (int i = 0; i < size; i++) {
                double a = real[i], b = imag[i];
                real[i] = a * kernel[i] - b * kernelIm[i];
                imag[i] = a * kernelIm[i] + b * kernel[i];
            }
            fft.transform(real, imag, true);
            for (int i = 0; i < tail.length; i++)
                real[i] += tail[i];
            raw.put(real, n);
            System.arraycopy(real, n, tail, 0, tail.length);
            progress.update((int) (88L * (pos + n) / in.count));
        }
        raw.put(tail, tail.length);
    }

    // Keep headroom through the entire render. Apply one gain only if the result would clip PCM24.
    private static final class FloatOutput implements Closeable {
        final OutputStream stream;
        final ByteBuffer buffer = ByteBuffer.allocate(32768);
        double peak;
        FloatOutput(File file) throws IOException {
            stream = new BufferedOutputStream(new FileOutputStream(file));
        }
        void put(double[] data, int count) throws IOException {
            for (int at = 0; at < count;) {
                buffer.clear();
                int n = Math.min(buffer.capacity() / 4, count - at);
                for (int i = 0; i < n; i++) {
                    float v = (float) data[at + i];
                    peak = Math.max(peak, Math.abs(v));
                    buffer.putFloat(v);
                }
                stream.write(buffer.array(), 0, n * 4);
                at += n;
            }
        }
        public void close() throws IOException {
            stream.close();
        }
    }
    private static void encode(File[] scratch, int channels, File output, int total, double peak,
        Analysis.Progress progress) throws IOException {
        double gain = peak > Wave.MAX_LEVEL ? Wave.MAX_LEVEL / peak : 1;
        float[] pcm = new float[8192 * channels];
        ByteBuffer bytes = ByteBuffer.allocate(8192 * 4);
        try (DataInputStream left =
                 new DataInputStream(new BufferedInputStream(new FileInputStream(scratch[0])));
             DataInputStream right = channels == 2
                 ? new DataInputStream(new BufferedInputStream(new FileInputStream(scratch[1])))
                 : null;
             Wave.Writer out = new Wave.Writer(output, channels)) {
            for (int pos = 0; pos < total; pos += 8192) {
                int n = Math.min(8192, total - pos);
                for (int c = 0; c < channels; c++) {
                    (c == 0 ? left : right).readFully(bytes.array(), 0, n * 4);
                    bytes.rewind();
                    for (int i = 0; i < n; i++)
                        pcm[i * channels + c] = Wave.quantize(bytes.getFloat() * gain);
                }
                out.put(pcm, n);
                progress.update(88 + (int) (12L * (pos + n) / total));
            }
        }
    }
}
