package com.s3g.sift;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

public final class StereoFieldTest {
    private static final int N = 48000;
    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }
    private static double sine(int i, double hz) {
        return Math.sin(2 * Math.PI * i * hz / Wave.RATE);
    }
    private static double energy(float[] stereo, int channel, double hz, int a, int b) {
        double sin = 0, cos = 0;
        for (int i = a; i < b; i++) {
            sin += stereo[2*i + channel] * sine(i, hz);
            cos += stereo[2*i + channel] * Math.cos(2 * Math.PI * i * hz / Wave.RATE);
        }
        return Math.hypot(sin, cos);
    }
    private static void favors(float[] s, int ch, double hz, int a, int b) {
        check(energy(s, ch, hz, a, b) > 5 * energy(s, 1-ch, hz, a, b),
            hz + " Hz should favor " + (ch == 0 ? "left" : "right"));
    }
    private static StereoField field(StereoField.Recipe recipe, int from, int to, SpectralRegion mask,
        int rate, int width, boolean mirror, int ref) {
        return new StereoField(recipe, from, to, mask, 2048, rate, width, mirror, ref,
            1600, 100, -100, 0, 1000);
    }
    private static float[] render(File src, File dst, StereoField f) throws Exception {
        f.render(src, dst);
        try (Wave.Reader in = new Wave.Reader(dst)) {
            check(in.count == N && in.channels == 2 && in.bits == 24, "Stereo WAV metadata");
            float[] result = new float[2 * N];
            in.interleaved(result, N, 2);
            return result;
        }
    }
    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("sift-stereo-field").toFile();
        File src = new File(dir, "input.wav"), dst = new File(dir, "output.wav");
        try {
            float[] mono = new float[N];
            for (int i = 0; i < N; i++)
                mono[i] = Wave.quantize(1700 * (sine(i, 375) + sine(i, 750) + sine(i, 3000)));
            try (Wave.Writer w = new Wave.Writer(src)) { w.put(mono, N); }
            int a = 4000, b = 40000;
            for (StereoField.Recipe recipe : StereoField.Recipe.values()) {
                int ref = recipe == StereoField.Recipe.TILT ? 1000 : recipe == StereoField.Recipe.CUSTOM ? 500 : 375;
                StereoField f = field(recipe, 0, N, null, Wave.RATE, 100, false, ref);
                float[] s = render(src, dst, f);
                for (int i = 0; i < N; i++)
                    check(Wave.code(s[2*i]) + Wave.code(s[2*i+1]) == 2 * Wave.code(mono[i]), "Mono sum");
                if (recipe == StereoField.Recipe.ORBIT) {
                    favors(s, 0, 375, 800, 3200);
                    favors(s, 1, 375, 23200, 25600);
                } else if (recipe == StereoField.Recipe.CUSTOM) {
                    favors(s, 1, 375, a, b);
                    favors(s, 0, 750, a, b);
                    double ratio = energy(s, 1, 3000, a, b) / energy(s, 0, 3000, a, b);
                    check(Math.abs(1 - ratio) < .005, "High custom band centered");
                } else {
                    favors(s, 0, 375, a, b);
                    favors(s, 1, recipe == StereoField.Recipe.TILT ? 3000 : 750, a, b);
                }
                // A non-hop-aligned preview must reproduce a slice of the saved result.
                try (Wave.Reader in = new Wave.Reader(src)) {
                    StereoField.Stream preview = f.new Stream(in, 5071);
                    float[] block = new float[1582];
                    for (int i = 5071; i < 30000; i += 791) {
                        check(preview.read(block, 791) == 791, "Read preview");
                        for (int j = 0; j < block.length; j++) check(block[j] == s[i*2+j], "Preview alignment");
                    }
                }
                float[] reverse = render(src, dst, field(recipe, 0, N, null, Wave.RATE, 100, true, ref));
                for (int i = 0; i < N; i++)
                    check(Math.abs(Wave.code(s[2*i])-Wave.code(reverse[2*i+1])) <= 1, "Mirror");
            }
            SpectralRegion mask = SpectralRegion.box(a, SpectralRegion.heightForHz(280), b, SpectralRegion.heightForHz(510));
            float[] s = render(src, dst, field(StereoField.Recipe.TILT, a, b, mask, 384000, 100, false, 8000));
            favors(s, 0, 375, 8000, 36000);
            double ratio = energy(s, 0, 3000, 8000, 36000) / energy(s, 1, 3000, 8000, 36000);
            check(Math.abs(1 - ratio) < .005, "Unselected frequencies stay centered");
            for (int i = 0; i < N; i++) if (i < a || i >= b)
                check(s[2*i] == mono[i] && s[2*i+1] == mono[i], "Unselected time stays centered");
            // Native-clock 1600 Hz lies below a 3 kHz working tone, but above the 375 Hz component.
            s = render(src, dst, field(StereoField.Recipe.TILT, 0, N, null, 384000, 100, false, 12800));
            favors(s, 0, 375, a, b);
            favors(s, 1, 3000, a, b);
            float[] pair = new float[N*2];
            for (int i = 0; i < N; i++) {
                pair[2*i] = i < a ? mono[i] : (i % 3 == 0 ? Wave.MAX_LEVEL : -32768);
                pair[2*i+1] = i < a ? Wave.quantize(-mono[i]) : mono[i];
            }
            try (Wave.Writer w = new Wave.Writer(src, 2)) { w.put(pair, N); }
            check(Arrays.equals(pair, render(src, dst, field(StereoField.Recipe.TILT, 0, N, null, Wave.RATE, 0, false, 1000))), "Width zero is identity");
            s = render(src, dst, field(StereoField.Recipe.TILT, 0, N, null, Wave.RATE, 100, false, 1000));
            for (int i = 0; i < N; i++) {
                check(Wave.code(s[2*i]) + Wave.code(s[2*i+1]) == Wave.code(pair[2*i]) + Wave.code(pair[2*i+1]), "Stereo sum near full scale");
                if (i < a - 2048) check(s[2*i] == pair[2*i] && s[2*i+1] == pair[2*i+1], "Side-only content preserved");
            }
            System.out.println("PASS stereo recipes, mirrored bands, acoustic Hz, selection, headroom, fold-down and preview alignment");
        } finally {
            src.delete();
            dst.delete();
            dir.delete();
        }
    }
}
