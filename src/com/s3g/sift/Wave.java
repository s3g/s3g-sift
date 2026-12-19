package com.s3g.sift;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Locale;

// New WAVs use packed little-endian PCM24. Existing PCM16 takes are read in place. All timeline positions and lengths count frames.
final class Wave {
    static final int RATE = 48000;
    static final int HEADER = 44;
    static final int MAX_SAMPLES = RATE * 60 * 15;

    // DSP amplitudes keep the original scale (32768 = 0 dBFS). A float exactly
    // represents every PCM24 code on this grid, including a one-code quiet signal.
    static final int MIN_CODE = -8388608, MAX_CODE = 8388607;
    static final float MAX_LEVEL = MAX_CODE / 256f;
    static int code(double sample) {
        return (int)Math.round(Math.max(MIN_CODE, Math.min(MAX_CODE, sample * 256)));
    }
    static float quantize(double sample) {
        return code(sample) / 256f;
    }
    static float unpack24(byte[] bytes, int at) {
        return ((bytes[at] & 255) | (bytes[at + 1] & 255) << 8 | bytes[at + 2] << 16) / 256f;
    }
    private static void pack(float[] data, int samples, byte[] bytes) {
        for (int i = 0, at = 0; i < samples; i++) {
            int v = code(data[i]);
            bytes[at++] = (byte)v;
            bytes[at++] = (byte)(v >> 8);
            bytes[at++] = (byte)(v >> 16);
        }
    }

    static String dbfs(double amplitude) {
        return amplitude == 0 ? "−∞" : String.format(Locale.US, "%.0f", 20 * Math.log10(amplitude / 32768));
    }

    static final class Levels {
        final float peak;
        final double rms, monitorGain;
        Levels(float peak, double sumSquares, int count) {
            this.peak = peak;
            rms = Math.sqrt((double) sumSquares / count);
            // Fixed gain across the take. Aim for -24 dBFS RMS, with 9 dB peak headroom
            // and a 42 dB maximum boost. Preserve the recorded dynamics.
            monitorGain =
                peak == 0 ? 1 : Math.max(1, Math.min(125.89, Math.min(2067.5 / rms, 11627 / (double) peak)));
        }
    }

    static Levels levels(File source) throws IOException {
        double squares = 0;
        float peak = 0;
        float[] block = new float[16384];
        try (Reader in = new Reader(source)) {
            for (int n; (n = in.interleaved(block, block.length / in.channels, in.channels)) > 0;) {
                for (int i = 0; i < n * in.channels; i++) {
                    float sample = block[i];
                    peak = Math.max(peak, Math.abs(sample));
                    squares += sample * (double) sample;
                }
            }
            return new Levels(peak, squares, in.count * in.channels);
        }
    }

    static float monitorSample(float sample, double gain) {
        return (float)Math.max(-32768, Math.min(MAX_LEVEL, sample * gain));
    }

    static byte[] header(int frames) {
        return header(frames, 1);
    }
    static byte[] header(int frames, int channels) {
        return header(frames, channels, 24);
    }
    static byte[] header(int frames, int channels, int bits) {
        return header(frames, channels, bits, RATE);
    }
    private static byte[] header(int frames, int channels, int bits, int rate) {
        int stride = channels * (bits / 8), bytes = frames * stride;
        ByteBuffer b = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x46464952).putInt(36 + bytes + (bytes & 1)).putInt(0x45564157);
        b.putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) channels);
        b.putInt(rate).putInt(rate * stride).putShort((short) stride).putShort((short) bits);
        b.putInt(0x61746164).putInt(bytes);
        return b.array();
    }

    static int samples(File file) throws IOException {
        try (Reader reader = new Reader(file)) {
            return reader.count;
        }
    }
    static int channels(File file) throws IOException {
        try (Reader reader = new Reader(file)) {
            return reader.channels;
        }
    }

    // Only internal, canonical WAVs enter this reader. WavImport handles external chunk layouts.
    private static ByteBuffer format(RandomAccessFile file) throws IOException {
        byte[] header = new byte[HEADER];
        file.seek(0);
        file.readFully(header);
        ByteBuffer b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int bits = b.getShort(34), channels = b.getShort(22);
        if (b.getInt(0) != 0x46464952 || b.getInt(8) != 0x45564157 || b.getInt(12) != 0x20746d66
            || b.getInt(16) != 16 || b.getShort(20) != 1 || b.getInt(24) != RATE
            || (channels != 1 && channels != 2) || (bits != 16 && bits != 24)
            || b.getShort(32) != channels * (bits / 8) || b.getInt(36) != 0x61746164)
            throw new IOException("Unsupported internal WAV");
        return b;
    }
    static void repair(File file) throws IOException {
        try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
            ByteBuffer b = format(out);
            int channels = b.getShort(22), bits = b.getShort(34), stride = b.getShort(32);
            int n = (int)Math.min((out.length() - HEADER) / stride, MAX_SAMPLES);
            if (n == 0) throw new IOException("Empty take");
            int bytes = n * stride;
            out.setLength(HEADER + bytes);
            if ((bytes & 1) != 0) {
                out.seek(HEADER + bytes);
                out.write(0);
            }
            out.seek(0);
            out.write(header(n, channels, bits));
            out.getFD().sync();
        }
    }

    static final class Writer implements Closeable {
        final RandomAccessFile out;
        byte[] bytes = new byte[8192];
        int count;
        final int channels;

        Writer(File file) throws IOException {
            this(file, 1);
        }
        Writer(File file, int channels) throws IOException {
            this.channels = channels;
            out = new RandomAccessFile(file, "rw");
            out.setLength(0);
            out.write(header(0, channels));
        }

        void put(float[] data, int length) throws IOException {
            if (count + length > MAX_SAMPLES)
                throw new IOException("Take limit reached");
            int samples = length * channels;
            if (bytes.length < samples * 3)
                bytes = new byte[samples * 3];
            pack(data, samples, bytes);
            out.write(bytes, 0, samples * 3);
            count += length;
        }

        public void close() throws IOException {
            try {
                if ((count * channels & 1) != 0) out.write(0);
                out.seek(0);
                out.write(header(count, channels));
                out.getFD().sync();
            } finally {
                out.close();
            }
        }
    }

    static final class Reader implements Closeable {
        final RandomAccessFile in;
        final int count, channels, channel, bits, stride;
        final File file;
        byte[] bytes = new byte[8192];
        Reader(File file) throws IOException {
            this(file, 0);
        }
        Reader(File file, int channel) throws IOException {
            this.file = file;
            in = new RandomAccessFile(file, "r");
            try {
                ByteBuffer b = format(in);
                channels = b.getShort(22);
                bits = b.getShort(34);
                stride = b.getShort(32);
                int size = b.getInt(40);
                if (size <= 0 || size % stride != 0 || size / stride > MAX_SAMPLES
                    || in.length() != HEADER + (long)size + (size & 1))
                    throw new IOException("Incomplete take");
                count = size / stride;
                this.channel = Math.min(channel, channels - 1);
                seek(0);
            } catch (IOException e) {
                in.close();
                throw e;
            }
        }
        void seek(int frame) throws IOException {
            in.seek(HEADER + (long)stride * frame);
        }
        private int fetch(int length) throws IOException {
            int n = (int) Math.max(0, Math.min(length, count - (in.getFilePointer() - HEADER) / stride));
            int size = n * stride;
            if (bytes.length < size)
                bytes = new byte[size];
            in.readFully(bytes, 0, size);
            return n;
        }
        float sample(int frame, int ch) {
            int i = frame * stride + ch * (bits / 8);
            if (bits == 24) return unpack24(bytes, i);
            return (short) ((bytes[i] & 255) | (bytes[i + 1] << 8));
        }
        int read(float[] dest, int length) throws IOException {
            return read(dest, 0, length);
        }
        int read(float[] dest, int offset, int length) throws IOException {
            int n = fetch(length);
            for (int i = 0; i < n; i++)
                dest[offset + i] = sample(i, channel);
            Arrays.fill(dest, offset + n, offset + length, 0f);
            return n;
        }
        int interleaved(float[] dest, int frames, int outputs) throws IOException {
            int n = fetch(frames);
            for (int i = 0; i < n; i++)
                for (int c = 0; c < outputs; c++)
                    dest[i * outputs + c] = sample(i, Math.min(c, channels - 1));
            Arrays.fill(dest, n * outputs, frames * outputs, 0f);
            return n;
        }
        public void close() throws IOException {
            in.close();
        }
    }

    /** One frame clock and one selection for playback, clipboard and every export. */
    static final class Selected implements Closeable {
        final Reader left;
        private Reader right;
        private SpectralStream spectral;
        private DetailAudio.Stream detail;
        private SpectralRegion.Excerpt a, b;
        private float[] l = new float[0], r = new float[0];
        Selected(File file, int from, SpectralRegion region, int fftSize) throws IOException {
            this(file, from, region, fftSize, null);
        }
        Selected(File file, int from, SpectralRegion region, int fftSize, SpectralStream.Source mix) throws IOException {
            left = new Reader(file);
            try {
                if (mix != null) {
                    spectral = new SpectralStream(left,from,fftSize,mix);
                    return;
                }
                if (region != null && region.cells != null && region.cells.hop == region.cells.size / 8) {
                    int n = region.cells.size;
                    detail = new DetailAudio.Stream(
                        left, from, n, DetailAudio.selection(region.start, region.end, region, n, 0, 0));
                    return;
                }
                left.seek(from);
                if (region != null) {
                    a = region.new Excerpt(left, from, fftSize);
                    if (left.channels == 2) {
                        right = new Reader(file, 1);
                        b = region.new Excerpt(right, from, fftSize);
                    }
                }
            } catch (IOException ex) {
                close();
                throw ex;
            }
        }
        int read(float[] dest, int n) throws IOException {
            if (detail != null)
                return detail.read(dest, n);
            if (spectral != null) return spectral.read(dest,n);
            if (a == null)
                return left.interleaved(dest, n, left.channels);
            if (b == null)
                return a.read(dest, n);
            if (l.length < n) {
                l = new float[n];
                r = new float[n];
            }
            int len = a.read(l, n);
            b.read(r, len);
            for (int i = 0; i < len; i++) {
                dest[2 * i] = l[i];
                dest[2 * i + 1] = r[i];
            }
            return len;
        }
        public void close() throws IOException {
            try {
                left.close();
            } finally {
                if (right != null) right.close();
                if (spectral != null) spectral.close();
            }
        }
    }
    static void export(File source, int start, int end, OutputStream output) throws IOException {
        export(source, start, end, null, Spectrum.N, output);
    }
    static void export(File source, int start, int end, SpectralRegion region, OutputStream output)
        throws IOException {
        export(source, start, end, region, Spectrum.N, output);
    }
    static void export(File source, int start, int end, SpectralRegion region, int fftSize,
        OutputStream output) throws IOException {
        export(source, start, end, region, fftSize, output, p -> {});
    }
    static void export(File source, int start, int end, SpectralRegion region, int fftSize,
        OutputStream output, Analysis.Progress progress) throws IOException {
        export(source, start, end, region, fftSize, output, progress, null);
    }
    static void export(File source, int start, int end, SpectralRegion region, int fftSize,
        OutputStream output, Analysis.Progress progress, Peel mix) throws IOException {
        exportMixed(source, start, end, region, fftSize, output, progress, mix == null ? null : new Peel.Live(mix));
    }
    static void exportMixed(File source, int start, int end, SpectralRegion region, int fftSize,
        OutputStream output, Analysis.Progress progress, SpectralStream.Source mix) throws IOException {
        exportAtRate(source, start, end, region, fftSize, output, progress, mix, RATE);
    }
    static void exportAtRate(File source, int start, int end, SpectralRegion region, int fftSize,
        OutputStream output, Analysis.Progress progress, SpectralStream.Source mix, int rate)
        throws IOException {
        if (rate != RATE && !WavImport.ultrasonic(rate))
            throw new IOException("Unknown export rate");
        try (Selected in = new Selected(source, start, region, fftSize, mix)) {
            if (start < 0 || end <= start || end > in.left.count)
                throw new IOException("Invalid selection");
            int channels = in.left.channels;
            output.write(header(end - start, channels, 24, rate));
            float[] pcm = new float[4096 * channels];
            byte[] bytes = new byte[pcm.length * 3];
            for (int pos = start; pos < end;) {
                int n = in.read(pcm, Math.min(4096, end - pos));
                if (n <= 0)
                    throw new EOFException("Incomplete WAV");
                pack(pcm, n * channels, bytes);
                output.write(bytes, 0, n * channels * 3);
                pos += n;
                progress.update((int) (100L * (pos - start) / (end - start)));
            }
            if (((end - start) * channels & 1) != 0) output.write(0);
        }
    }
}
