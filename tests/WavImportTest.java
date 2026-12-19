package com.s3g.sift;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

/** External WAVs with metadata and independent channels; all fixtures are generated. */
public final class WavImportTest {
    static void check(boolean ok, String text) {
        if (!ok)
            throw new AssertionError(text);
    }
    static byte[] stereo(int rate, int bits, boolean floating, int count) {
        int frameBytes = 2 * bits / 8, len = count * frameBytes;
        ByteBuffer b = ByteBuffer.allocate(56 + len).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x46464952).putInt(b.capacity() - 8).putInt(0x45564157);
        b.putInt(0x4b4e554a).putInt(3).putInt(0x030201);
        b.putInt(0x20746d66)
            .putInt(16)
            .putShort((short) (floating ? 3 : 1))
            .putShort((short) 2)
            .putInt(rate)
            .putInt(rate * frameBytes)
            .putShort((short) frameBytes)
            .putShort((short) bits);
        b.putInt(0x61746164).putInt(len);
        for (int i = 0; i < count; i++) {
            for (int channel = 0; channel < 2; channel++) {
                int s = channel == 0 ? 8192 : -4096;
                if (floating)
                    b.putFloat(s / 32768f);
                else
                    switch (bits) {
                        case 8:
                            b.put((byte) (128 + s / 256));
                            break;
                        case 16:
                            b.putShort((short) s);
                            break;
                        case 24:
                            b.put((byte) 0).putShort((short) s);
                            break;
                        default:
                            b.putInt(s << 16);
                    }
            }
        }
        return b.array();
    }
    static WavImport reader(byte[] data) throws IOException {
        return new WavImport(new ByteArrayInputStream(data));
    }
    // Build the payload independently of Wave.Writer. Include both signs, the rails and
    // values below a 16-bit least significant bit on independently changing stereo channels.
    static void precision(File file) throws Exception {
        int n = 4099;
        int[] codes = {1, -1, 127, -128, 255, -257, 8388607, -8388608, 135791, -314159};
        byte[] input = stereo(48000, 24, false, n);
        for (int i = 0; i < n * 2; i++) {
            int code = codes[i % codes.length], at = 56 + i * 3;
            input[at] = (byte)code;
            input[at + 1] = (byte)(code >> 8);
            input[at + 2] = (byte)(code >> 16);
        }
        reader(input).convert(file, WavImport.Channel.LINKED, p -> {});
        ByteArrayOutputStream exported = new ByteArrayOutputStream();
        Wave.export(file, 0, n, exported);
        byte[] wav = exported.toByteArray();
        ByteBuffer header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        check(header.getShort(34) == 24 && header.getShort(32) == 6, "24-bit stereo WAV");
        check(Arrays.equals(Arrays.copyOfRange(input, 56, input.length),
            Arrays.copyOfRange(wav, 44, wav.length)), "all 24 bits survive import and export");

        ByteArrayOutputStream neutral = new ByteArrayOutputStream();
        Wave.exportMixed(file, 0, n, null, 4096, neutral, p -> {}, new SpectralTone(0, n, n, null));
        check(Arrays.equals(wav, neutral.toByteArray()), "neutral stereo spectral render preserves low bits");

        File edit = File.createTempFile("sift-24-edit-", ".wav");
        try {
            TimeEdges edges = new TimeEdges(n, 17, n - 19);
            edges.trim = true;
            edges.fadeIn = 9;
            edges.render(file, edit);
            try (Wave.Reader r = new Wave.Reader(edit)) {
                float[] pcm = new float[r.count * 2];
                r.interleaved(pcm, r.count, 2);
                for (int i = 0; i < r.count; i++)
                    for (int c = 0; c < 2; c++) {
                        int original = codes[((i + 17) * 2 + c) % codes.length];
                        check(pcm[i * 2 + c] * 256 == Math.round(original * edges.gain(i + 17)),
                            "trim and fade at 24-bit precision");
                    }
            }
            byte[] legacy = Arrays.copyOf(Wave.header(3, 1, 16), 50);
            legacy[44] = 3; legacy[47] = (byte)128; legacy[48] = (byte)255; legacy[49] = 127;
            Files.write(file.toPath(), legacy);
            exported.reset();
            Wave.export(file, 0, 3, exported);
            wav = exported.toByteArray();
            header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
            check(wav.length == 54 && header.getInt(4) == 46 && header.getInt(40) == 9 && wav[53] == 0,
                "odd mono RIFF size and padding");
            check(Arrays.equals(Arrays.copyOfRange(wav, 44, 53),
                new byte[]{0, 3, 0, 0, 0, (byte)128, 0, (byte)255, 127}), "legacy take amplitude");
            check(Arrays.equals(legacy, Files.readAllBytes(file.toPath())), "legacy file untouched");
            Files.write(edit.toPath(), Arrays.copyOf(wav, 52));
            try (RandomAccessFile raw = new RandomAccessFile(edit, "rw")) {
                raw.write(Wave.header(0));
            }
            Wave.repair(edit);
            try (Wave.Reader r = new Wave.Reader(edit)) {
                check(r.bits == 24 && r.count == 2, "recover complete PCM24 frames");
            }
        } finally {
            Files.deleteIfExists(edit.toPath());
        }
    }
    static byte[] ultrasound(int rate, int frames) {
        ByteBuffer b = ByteBuffer.allocate(44 + 2 * frames).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x46464952).putInt(b.capacity() - 8).putInt(0x45564157);
        b.putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) 1);
        b.putInt(rate).putInt(2 * rate).putShort((short) 2).putShort((short) 16);
        b.putInt(0x61746164).putInt(frames * 2);
        for (int i = 0; i < frames; i++)
            b.putShort((short) Math.round(9000 * Math.cos(2 * Math.PI * 96000 * i / rate)));
        return b.array();
    }
    static void ultrasonicRoundTrip(File file) throws Exception {
        for (int rate : new int[] {256000, 384000}) {
            int n = 48001;
            byte[] source = ultrasound(rate, n);
            WavImport wave = reader(source);
            check(wave.outputFrames == n, "every ultrasonic frame retained");
            wave.convert(file, WavImport.Channel.MONO, p -> {});
            float[] audible = EditorTest.read(file);
            double measured = 2 * EditorTest.projection(audible, 96000.0 * 48000 / rate, 0, 48000) / 48000;
            check(Math.abs(measured - 9000) < 2, "ultrasound shifts to audible pitch");
            ByteArrayOutputStream exported = new ByteArrayOutputStream();
            Wave.exportAtRate(file, 0, n, null, 2048, exported, p -> {}, null, rate);
            ByteBuffer result = ByteBuffer.wrap(exported.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer original = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
            check(result.getInt(24) == rate && result.getInt(28) == 3 * rate && result.getInt(40) == 3 * n,
                "original-rate PCM24");
            for (int i = 0; i < n; i++)
                check(result.get(44 + i * 3) == 0
                        && result.getShort(45 + i * 3) == original.getShort(44 + 2 * i),
                    "original-rate PCM payload");
        }
    }
    public static void main(String[] args) throws Exception {
        File file = File.createTempFile("sift-import-", ".wav");
        try {
            precision(file);
            ultrasonicRoundTrip(file);
            for (int rate : new int[] {8000, 44100, 48000, 96000, 192000}) {
                for (int fmt : new int[] {8, 16, 24, 32, -32}) {
                    byte[] data = stereo(rate, Math.abs(fmt), fmt < 0, 28001);
                    int j = 0;
                    for (WavImport.Channel c : new WavImport.Channel[] {WavImport.Channel.LEFT,
                             WavImport.Channel.RIGHT, WavImport.Channel.MID, WavImport.Channel.SIDE}) {
                        WavImport r = reader(data);
                        r.convert(file, c, p -> {});
                        float[] audio = EditorTest.read(file);
                        int expected = new int[] {8192, -4096, 2048, 6144}[j++];
                        check(audio.length == Math.round(28001 * 48000.0 / rate), "resampled duration");
                        for (float value : audio)
                            check(value == expected, "channel or sample boundary error");
                    }
                }
            }
            byte[] inverted = stereo(48000, 16, false, 1);
            ByteBuffer.wrap(inverted).order(ByteOrder.LITTLE_ENDIAN).putShort(58, (short) -8192);
            reader(inverted).convert(file, WavImport.Channel.MID, p -> {});
            check(EditorTest.read(file)[0] == 0, "opposite-polarity channels cancel in Mid");
            reader(inverted).convert(file, WavImport.Channel.SIDE, p -> {});
            check(EditorTest.read(file)[0] == 8192, "opposite-polarity channels survive in Side");
            byte[] data = stereo(96000, 16, false, 96000);
            ByteBuffer raw = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < 96000; i++)
                raw.putShort(56 + 4 * i, (short) (9000 * Math.sin(2 * Math.PI * 34000 * i / 96000)));
            reader(data).convert(file, WavImport.Channel.LEFT, p -> {});
            float[] low = EditorTest.read(file);
            for (int i = 200; i < low.length - 200; i++)
                check(Math.abs(low[i]) < 10, "decimation alias");
            byte[] mono = Arrays.copyOf(Wave.header(2, 1, 16), 48);
            mono[45] = 30;
            mono[47] = 60;
            reader(mono).convert(file, WavImport.Channel.MONO, p -> {});
            check(Arrays.equals(EditorTest.read(file), new float[] {7680, 15360}), "exact mono import");
            byte[] ext = stereo(48000, 24, false, 91);
            byte[] widened = new byte[ext.length + 24];
            System.arraycopy(ext, 0, widened, 0, 48);
            System.arraycopy(ext, 48, widened, 72, ext.length - 48);
            ByteBuffer e = ByteBuffer.wrap(widened).order(ByteOrder.LITTLE_ENDIAN);
            e.putInt(4, widened.length - 8)
                .putInt(28, 40)
                .putShort(32, (short) -2)
                .putShort(48, (short) 22)
                .putShort(50, (short) 24)
                .putInt(52, 3)
                .putInt(56, 1);
            byte[] tail = {0, 0, 16, 0, (byte) 128, 0, 0, (byte) 170, 0, 56, (byte) 155, 113};
            System.arraycopy(tail, 0, widened, 60, 12);
            reader(widened).convert(file, WavImport.Channel.RIGHT, p -> {});
            check(EditorTest.read(file)[0] == -4096, "extensible PCM");
            try {
                reader(Arrays.copyOf(data, data.length - 5)).convert(file, WavImport.Channel.RIGHT, p -> {});
                throw new AssertionError("accepted truncated file");
            } catch (EOFException expected) {
            }
            System.out.println(
                "Passed mono, L/R/Mid/Side, PCM/float/extensible WAV, chunk padding, truncation and resampling checks.");
        } finally {
            Files.delete(file.toPath());
        }
    }
}
