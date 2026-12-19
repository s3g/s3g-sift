package com.s3g.sift;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Reads external RIFF/WAVE documents without assuming the private take format or a seekable file. */
final class WavImport {
    enum Channel {
        MONO("Mono"),
        LINKED("Linked stereo"),
        LEFT("Left"),
        RIGHT("Right"),
        MID("Mid (L + R) / 2"),
        SIDE("Side (L − R) / 2");
        final String label;
        Channel(String label) {
            this.label = label;
        }
    }
    final int channels, rate, bits, frames, outputFrames;
    static boolean ultrasonic(int rate) {
        return rate == 256000 || rate == 384000;
    }
    static String expansion(int rate) {
        return rate == 384000 ? "8×" : "5⅓×";
    }
    static void saveRate(File take, int rate) throws IOException {
        if (ultrasonic(rate))
            try (DataOutputStream out =
                     new DataOutputStream(new FileOutputStream(new File(take, "capture-rate")))) {
                out.writeInt(rate);
            }
    }
    static int loadRate(File take) throws IOException {
        File info = new File(take, "capture-rate");
        if (!info.exists())
            return Wave.RATE;
        try (DataInputStream in = new DataInputStream(new FileInputStream(info))) {
            int rate = in.readInt();
            if (!ultrasonic(rate))
                throw new IOException("Invalid capture rate");
            return rate;
        }
    }
    private final int format, align;
    private final DataInputStream data;
    private final byte[] block;
    private int remaining, at, limit;

    WavImport(InputStream input) throws IOException {
        data = new DataInputStream(new BufferedInputStream(input));
        byte[] head = new byte[12];
        data.readFully(head);
        if (!tag(head, 0, "RIFF") || !tag(head, 8, "WAVE"))
            throw new IOException("Choose a RIFF WAV file");
        long left = u32(head, 4) - 4;
        int encoding = 0, ch = 0, hz = 0, width = 0, bytes = 0;
        long length = -1;
        while (left >= 8) {
            data.readFully(head, 0, 8);
            long n = u32(head, 4), padded = n + (n & 1);
            left -= 8;
            if (n > left)
                throw new IOException("Invalid WAV chunk length");
            if (tag(head, 0, "data")) {
                if (encoding == 0)
                    throw new IOException("Missing WAV format");
                length = n;
                break;
            }
            if (padded > left)
                throw new IOException("Invalid WAV padding");
            if (tag(head, 0, "fmt ")) {
                if (n < 16 || encoding != 0)
                    throw new IOException("Invalid WAV format");
                byte[] fmt = new byte[(int) Math.min(n, 40)];
                data.readFully(fmt);
                encoding = u16(fmt, 0);
                ch = u16(fmt, 2);
                hz = (int) u32(fmt, 4);
                bytes = u16(fmt, 12);
                width = u16(fmt, 14);
                if (encoding == 65534) {
                    byte[] guid = {0, 0, 0, 0, 16, 0, (byte) 128, 0, 0, (byte) 170, 0, 56, (byte) 155, 113};
                    if (fmt.length < 40 || u16(fmt, 16) < 22 || u16(fmt, 18) > width
                        || !Arrays.equals(guid, Arrays.copyOfRange(fmt, 26, 40)))
                        throw new IOException("Unsupported extensible WAV format");
                    encoding = u16(fmt, 24);
                }
                if (!((encoding == 1 && (width == 8 || width == 16 || width == 24 || width == 32))
                        || (encoding == 3 && width == 32)))
                    throw new IOException("Use uncompressed PCM or 32-bit float WAV");
                if (ch != 1 && ch != 2)
                    throw new IOException("Choose a mono or stereo WAV");
                if (hz < 8000 || (hz > 192000 && !ultrasonic(hz)) || bytes != ch * (width / 8))
                    throw new IOException("Unsupported WAV rate or frame size");
                skip(padded - fmt.length);
            } else
                skip(padded);
            left -= padded;
        }
        if (length < 1 || length % bytes != 0)
            throw new IOException("Missing or incomplete WAV audio");
        long count = length / bytes;
        if (count > 900L * hz)
            throw new IOException("WAV exceeds the 15-minute take limit");
        if (ultrasonic(hz) && count > Wave.MAX_SAMPLES)
            throw new IOException(
                "Time-expanded audio exceeds 15 minutes · choose a shorter ultrasonic recording");
        channels = ch;
        rate = hz;
        bits = width;
        align = bytes;
        format = encoding;
        frames = (int) count;
        remaining = frames;
        outputFrames = ultrasonic(rate) ? frames : (int) Math.max(1, (count * Wave.RATE + rate / 2) / rate);
        block = new byte[4096 * align];
    }
    private void skip(long n) throws IOException {
        while (n > 0) {
            long consumed = data.skip(n);
            if (consumed == 0) {
                data.readUnsignedByte();
                consumed = 1;
            }
            n -= consumed;
        }
    }
    private static boolean tag(byte[] b, int off, String s) {
        return new String(b, off, 4, StandardCharsets.US_ASCII).equals(s);
    }
    private static int u16(byte[] b, int i) {
        return (b[i] & 255) | ((b[i + 1] & 255) << 8);
    }
    private static long u32(byte[] b, int i) {
        return u16(b, i) | ((long) u16(b, i + 2) << 16);
    }
    private double sample(int i) {
        if (format == 3) {
            float f = Float.intBitsToFloat((int) u32(block, i));
            return Float.isFinite(f) ? 32768.0 * f : 0;
        }
        switch (bits) {
            case 8:
                return ((block[i] & 255) - 128) * 256;
            case 16:
                return (short) u16(block, i);
            case 24:
                return (u16(block, i) + (block[i + 2] << 16)) / 256.0;
            default:
                return ((int) u32(block, i)) / 65536.0;
        }
    }
    private double right;
    private double next(Channel mode) throws IOException {
        if (at == limit) {
            int n = Math.min(remaining, 4096);
            if (n == 0)
                throw new EOFException("Truncated WAV audio");
            limit = n * align;
            at = 0;
            data.readFully(block, 0, limit);
            remaining -= n;
        }
        double l = sample(at), r = channels == 2 ? sample(at + bits / 8) : l;
        right = r;
        at += align;
        switch (mode) {
            case RIGHT:
                return r;
            case MID:
                return (l + r) * .5;
            case SIDE:
                return (l - r) * .5;
            default:
                return l;
        }
    }
    void convert(File output, Channel channel, Analysis.Progress progress) throws IOException {
        if ((channels == 1) != (channel == Channel.MONO))
            throw new IOException("Source channel count changed");
        // Low-pass before decimation. Each output frame needs only a small ring of nearby input frames.
        SincKernel kernel =
            rate == Wave.RATE || ultrasonic(rate) ? null : new SincKernel(rate / (double) Wave.RATE);
        int radius = kernel == null ? 0 : kernel.radius, taps = 2 * radius + 1;
        int outputs = channel == Channel.LINKED ? 2 : 1;
        double[][] ring = new double[outputs][taps];
        float[] out = new float[4096 * outputs];
        int loaded = -1;
        try (Wave.Writer writer = new Wave.Writer(output, outputs)) {
            for (int pos = 0; pos < outputFrames; pos += 4096) {
                int n = Math.min(4096, outputFrames - pos);
                for (int i = 0; i < n; i++) {
                    if (kernel == null) {
                        out[i * outputs] = Wave.quantize(next(channel));
                        if (outputs == 2)
                            out[i * 2 + 1] = Wave.quantize(right);
                        continue;
                    }
                    long time = (long) (pos + i) * rate;
                    int center = (int) (time / Wave.RATE);
                    int stop = Math.min(frames - 1, center + radius);
                    while (loaded < stop) {
                        loaded++;
                        ring[0][loaded % taps] = next(channel);
                        if (outputs == 2)
                            ring[1][loaded % taps] = right;
                    }
                    double[] weights =
                        kernel.weights[(int) ((time % Wave.RATE) * SincKernel.PHASES / Wave.RATE)];
                    for (int c = 0; c < outputs; c++) {
                        double sum = 0;
                        for (int j = 0; j < taps; j++) {
                            int index = Math.max(0, Math.min(frames - 1, center - radius + j));
                            sum += ring[c][index % taps] * weights[j];
                        }
                        out[i * outputs + c] = Wave.quantize(sum);
                    }
                }
                writer.put(out, n);
                progress.update((int) (100L * (pos + n) / outputFrames));
            }
        }
    }
}
