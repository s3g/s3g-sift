package com.s3g.sift;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Locale;

// Internal WAVs are PCM16 at 48 kHz. All timeline positions and lengths count frames.
final class Wave {
    static final int RATE = 48000;
    static final int HEADER = 44;
    static final int MAX_SAMPLES = RATE * 60 * 15;

    static String dbfs(double amplitude) {
        return amplitude == 0 ? "−∞" : String.format(Locale.US, "%.0f", 20 * Math.log10(amplitude / 32768));
    }

    static final class Levels {
        final int peak;
        final double rms, monitorGain;
        Levels(int peak, long sumSquares, int count) {
            this.peak = peak;
            rms = Math.sqrt((double) sumSquares / count);
            // Fixed gain across the take. Aim for -24 dBFS RMS, with 9 dB peak headroom
            // and a 42 dB maximum boost. Preserve the recorded dynamics.
            monitorGain =
                peak == 0 ? 1 : Math.max(1, Math.min(125.89, Math.min(2067.5 / rms, 11627 / (double) peak)));
        }
    }

    static Levels levels(File source) throws IOException {
        long squares = 0;
        int peak = 0;
        short[] block = new short[16384];
        try (Reader in = new Reader(source)) {
            for (int n; (n = in.interleaved(block, block.length / in.channels, in.channels)) > 0;) {
                for (int i = 0; i < n * in.channels; i++) {
                    int sample = block[i];
                    peak = Math.max(peak, Math.abs(sample));
                    squares += sample * (long) sample;
                }
            }
            return new Levels(peak, squares, in.count * in.channels);
        }
    }

    static short monitorSample(short sample, double gain) {
        return (short) Math.max(-32768L, Math.min(32767L, Math.round(sample * gain)));
    }

    static byte[] header(int frames) {
        return header(frames, 1);
    }
    static byte[] header(int frames, int channels) {
        int stride = channels * 2, bytes = frames * stride;
        ByteBuffer b = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x46464952).putInt(36 + bytes).putInt(0x45564157);
        b.putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) channels);
        b.putInt(RATE).putInt(RATE * stride).putShort((short) stride).putShort((short) 16);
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

    static void repair(File file) throws IOException {
        try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
            if (out.length() <= HEADER)
                throw new IOException("Empty take");
            int n = (int) Math.min((out.length() - HEADER) / 2, MAX_SAMPLES);
            out.setLength(HEADER + 2L * n);
            out.seek(0);
            out.write(header(n));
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

        void put(short[] data, int length) throws IOException {
            if (count + length > MAX_SAMPLES)
                throw new IOException("Take limit reached");
            int samples = length * channels;
            if (bytes.length < samples * 2)
                bytes = new byte[samples * 2];
            for (int i = 0; i < samples; i++) {
                bytes[2 * i] = (byte) data[i];
                bytes[2 * i + 1] = (byte) (data[i] >> 8);
            }
            out.write(bytes, 0, samples * 2);
            count += length;
        }

        public void close() throws IOException {
            try {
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
        final int count, channels, channel;
        final File file;
        byte[] bytes = new byte[8192];
        Reader(File file) throws IOException {
            this(file, 0);
        }
        Reader(File file, int channel) throws IOException {
            this.file = file;
            in = new RandomAccessFile(file, "r");
            try {
                in.seek(22);
                channels = in.readUnsignedByte();
                long size = in.length() - HEADER;
                if ((channels != 1 && channels != 2) || size <= 0 || size % (2 * channels) != 0
                    || size > 2L * channels * MAX_SAMPLES)
                    throw new IOException("Incomplete take");
                count = (int) (size / (2 * channels));
                this.channel = Math.min(channel, channels - 1);
                seek(0);
            } catch (IOException e) {
                in.close();
                throw e;
            }
        }
        void seek(int frame) throws IOException {
            in.seek(HEADER + 2L * channels * frame);
        }
        private int fetch(int length) throws IOException {
            int n = (int) Math.max(0, Math.min(length, (in.length() - in.getFilePointer()) / (2 * channels)));
            int size = n * 2 * channels;
            if (bytes.length < size)
                bytes = new byte[size];
            in.readFully(bytes, 0, size);
            return n;
        }
        short sample(int frame, int ch) {
            int i = 2 * (frame * channels + ch);
            return (short) ((bytes[i] & 255) | (bytes[i + 1] << 8));
        }
        int read(short[] dest, int length) throws IOException {
            return read(dest, 0, length);
        }
        int read(short[] dest, int offset, int length) throws IOException {
            int n = fetch(length);
            for (int i = 0; i < n; i++)
                dest[offset + i] = sample(i, channel);
            Arrays.fill(dest, offset + n, offset + length, (short) 0);
            return n;
        }
        int interleaved(short[] dest, int frames, int outputs) throws IOException {
            int n = fetch(frames);
            for (int i = 0; i < n; i++)
                for (int c = 0; c < outputs; c++)
                    dest[i * outputs + c] = sample(i, Math.min(c, channels - 1));
            Arrays.fill(dest, n * outputs, frames * outputs, (short) 0);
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
        private Peel.Stream peel;
        private SpectralRegion.Excerpt a, b;
        private short[] l = new short[0], r = new short[0];
        Selected(File file, int from, SpectralRegion region, int fftSize) throws IOException {
            this(file, from, region, fftSize, null);
        }
        Selected(File file, int from, SpectralRegion region, int fftSize, Peel.Live mix) throws IOException {
            left = new Reader(file);
            try {
                if (mix != null) {
                    peel = new Peel.Stream(left,from,fftSize,mix);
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
        int read(short[] dest, int n) throws IOException {
            if (peel != null) return peel.read(dest,n);
            if (a == null)
                return left.interleaved(dest, n, left.channels);
            if (b == null)
                return a.read(dest, n);
            if (l.length < n) {
                l = new short[n];
                r = new short[n];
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
                if (peel != null) peel.close();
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
        try (Selected in = new Selected(source, start, region, fftSize, mix == null ? null : new Peel.Live(mix))) {
            if (start < 0 || end <= start || end > in.left.count)
                throw new IOException("Invalid selection");
            int channels = in.left.channels;
            output.write(header(end - start, channels));
            short[] pcm = new short[4096 * channels];
            byte[] bytes = new byte[pcm.length * 2];
            for (int pos = start; pos < end;) {
                int n = in.read(pcm, Math.min(4096, end - pos));
                if (n <= 0)
                    throw new EOFException("Incomplete WAV");
                for (int i = 0; i < n * channels; i++) {
                    bytes[2 * i] = (byte) pcm[i];
                    bytes[2 * i + 1] = (byte) (pcm[i] >> 8);
                }
                output.write(bytes, 0, n * channels * 2);
                pos += n;
                progress.update((int) (100L * (pos - start) / (end - start)));
            }
        }
    }
}
