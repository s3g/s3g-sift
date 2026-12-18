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
    public static void main(String[] args) throws Exception {
        File file = File.createTempFile("sift-import-", ".wav");
        try {
            for (int rate : new int[] {8000, 44100, 48000, 96000, 192000}) {
                for (int fmt : new int[] {8, 16, 24, 32, -32}) {
                    byte[] data = stereo(rate, Math.abs(fmt), fmt < 0, 28001);
                    int j = 0;
                    for (WavImport.Channel c : new WavImport.Channel[] {WavImport.Channel.LEFT,
                             WavImport.Channel.RIGHT, WavImport.Channel.MID, WavImport.Channel.SIDE}) {
                        WavImport r = reader(data);
                        r.convert(file, c, p -> {});
                        short[] audio = EditorTest.read(file);
                        int expected = new int[] {8192, -4096, 2048, 6144}[j++];
                        check(audio.length == Math.round(28001 * 48000.0 / rate), "resampled duration");
                        for (short value : audio)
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
            short[] low = EditorTest.read(file);
            for (int i = 200; i < low.length - 200; i++)
                check(Math.abs(low[i]) < 10, "decimation alias");
            byte[] mono = Arrays.copyOf(Wave.header(2), 48);
            mono[45] = 30;
            mono[47] = 60;
            reader(mono).convert(file, WavImport.Channel.MONO, p -> {});
            check(Arrays.equals(EditorTest.read(file), new short[] {7680, 15360}), "exact mono import");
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
