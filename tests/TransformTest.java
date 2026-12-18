package com.s3g.sift;

import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class TransformTest {
    static final int RATE = Wave.RATE;
    static void check(boolean ok, String message) {
        if (!ok)
            throw new AssertionError(message);
    }
    static File wave(File dir, String name, short[] data) throws IOException {
        File f = new File(dir, name);
        try (Wave.Writer w = new Wave.Writer(f)) {
            w.put(data, data.length);
        }
        return f;
    }
    static double projection(short[] data, double hz, int from, int length) {
        double a = 0, b = 0;
        for (int i = 0; i < length; i++) {
            double phase = 2 * Math.PI * hz * i / RATE;
            a += data[from + i] * Math.cos(phase);
            b += data[from + i] * Math.sin(phase);
        }
        return 2 * Math.hypot(a, b) / length;
    }
    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("sift-transforms").toFile();
        try {
            File output = new File(dir, "result.wav");
            short[] signal = new short[17013];
            Random random = new Random(817);
            for (int i = 0; i < signal.length; i++)
                signal[i] = (short) (random.nextInt(2000) - 1000);
            File input = wave(dir, "source.wav", signal);
            short[] response = new short[51];
            response[0] = 3;
            response[50] = 4;
            File ir = wave(dir, "ir.wav", response);
            Transforms.render(input, output, ir, Transforms.Effect.CONVOLVE, 100, 2048, p -> {});
            short[] mixed = EditorTest.read(output);
            check(mixed.length == signal.length + 50, "linear convolution tail");
            for (int i = 0; i < mixed.length; i++) {
                double expected =
                    (i < signal.length ? .6 * signal[i] : 0) + (i >= 50 ? .8 * signal[i - 50] : 0);
                check(Math.abs(mixed[i] - expected) < .501, "FIR sample including block boundaries at " + i);
            }
            Transforms.render(input, output, wave(dir, "delta.wav", new short[] {23}),
                Transforms.Effect.CONVOLVE, 500, 8192, p -> {});
            check(Arrays.equals(signal, EditorTest.read(output)), "unit impulse identity");
            boolean failed = false;
            try {
                Transforms.render(input, output, wave(dir, "silent.wav", new short[300]),
                    Transforms.Effect.CONVOLVE, 100, 2048, p -> {});
            } catch (IOException e) {
                failed = e.getMessage().contains("Silent impulse");
            }
            check(failed, "silent IR actionable");
            short[] notes = new short[RATE];
            for (int i = 0; i < notes.length; i++) {
                double sum = 0;
                for (int j = 1; j <= 8; j++)
                    sum += (9000.0 / j) * Math.sin(2 * Math.PI * (j * 375) * i / RATE);
                notes[i] = (short) sum;
            }
            File chord = wave(dir, "chord.wav", notes);
            for (int size : new int[] {2048, 4096, 8192}) {
                double[] weakest = new double[2];
                for (int j = 0; j < 2; j++) {
                    Transforms.render(
                        chord, output, null, Transforms.Effect.RESYNTH, j == 0 ? 4 : 32, size, p -> {});
                    short[] pcm = EditorTest.read(output);
                    check(pcm.length == notes.length && projection(pcm, 375, 12000, 24000) > 7500,
                        "resynth retains dominant pitch");
                    weakest[j] = projection(pcm, 3000, 12000, 24000);
                }
                check(weakest[0] < 3 && weakest[1] > 950, "peak control changes actual spectrum");
            }
            double hz = 453.125;
            for (int i = 0; i < notes.length; i++)
                notes[i] = (short) (7800 * Math.sin(2 * Math.PI * hz * i / RATE) * (i < RATE / 2 ? 1 : .15));
            input = wave(dir, "sustain.wav", notes);
            for (int ratio : new int[] {2, 4, 8}) {
                Transforms.render(input, output, null, Transforms.Effect.EXPAND, ratio, 2048, p -> {});
                short[] pcm = EditorTest.read(output);
                int at = RATE * ratio / 4;
                double fundamental = projection(pcm, hz, at, 12000);
                System.out.printf(Locale.US, "%dx fundamental %.1f, subharmonic %.1f%n", ratio, fundamental,
                    projection(pcm, hz / ratio, at, 12000));
                check(pcm.length == notes.length * ratio, "expansion duration");
                check(fundamental > 5000 && projection(pcm, hz / ratio, at, 12000) < 100,
                    "preserves non-bin-centred pitch");
                check(projection(pcm, hz, 3 * at, 12000) < fundamental * .25, "expands envelope in time");
            }
            for (int size : new int[] {2048, 4096, 8192}) {
                for (int semitones : new int[] {-24, -12, -7, -1, 1, 7, 12, 24}) {
                    Transforms.render(
                        input, output, null, Transforms.Effect.TRANSPOSE, semitones, size, p -> {});
                    short[] pcm = EditorTest.read(output);
                    check(pcm.length == notes.length, "Transpose duration");
                    double wanted = hz * Math.pow(2, semitones / 12.0);
                    double actual = projection(pcm, wanted, 5000, 16000);
                    check(actual > 4000 && actual > 5 * projection(pcm, hz, 5000, 16000),
                        "Transpose pitch " + semitones + " st at FFT " + size + ": " + actual);
                    check(projection(pcm, wanted, 30000, 16000) < actual * .3, "Transpose envelope timing");
                }
            }
            Transforms.render(input, output, null, Transforms.Effect.TRANSPOSE, 0, 2048, p -> {});
            check(Arrays.equals(Files.readAllBytes(input.toPath()), Files.readAllBytes(output.toPath())),
                "Unity transpose is sample-exact");
            short[] high = new short[RATE];
            for (int i = 0; i < high.length; i++)
                high[i] = (short) (8000 * Math.cos(2 * Math.PI * 16000 * i / RATE));
            Transforms.render(
                wave(dir, "high.wav", high), output, null, Transforms.Effect.TRANSPOSE, 12, 2048, p -> {});
            check(projection(EditorTest.read(output), 16000, 10000, 24000) < 10,
                "Pitch-up rejects folded ultrasonics");
            check(Arrays.equals(notes, EditorTest.read(input)), "source invariant");
            short[] burst = new short[2 * RATE];
            for (int i = RATE / 8; i < RATE / 2; i++)
                burst[i] = (short) (7000 * Math.sin(2 * Math.PI * 913.0 * i / RATE));
            File tap = wave(dir, "brief-tone.wav", burst);
            for (int size : new int[] {2048, 4096, 8192}) {
                double previous = 0;
                for (int ms : new int[] {150, 500, 1500}) {
                    Transforms.render(tap, output, null, Transforms.Effect.ACCUMULATE, ms, size, p -> {});
                    short[] held = EditorTest.read(output);
                    double trail = projection(held, 913, RATE, RATE / 4);
                    check(held.length == burst.length && trail > 120 && trail > previous * 1.4,
                        "Pitched accumulator trail and increasing half-life at " + size + " / " + ms + " = "
                            + trail);
                    previous = trail;
                }
            }
            for (int size : new int[] {2048, 4096, 8192}) {
                short[] edge = Arrays.copyOfRange(burst, RATE / 5, RATE / 2);
                File atEnd = wave(dir, "at-end.wav", edge);
                Transforms.render(
                    atEnd, output, null, Transforms.Effect.ACCUMULATE, 500, size, 1250, p -> {});
                short[] extended = EditorTest.read(output);
                check(extended.length == edge.length + 60000 && extended[extended.length - 1] == 0,
                    "Accumulate tail length and ending");
                check(projection(extended, 913, edge.length + RATE / 5, RATE / 4) > 700,
                    "Pitched tail decays past EOF");
            }
            for (Transforms.Effect effect : Transforms.Effect.values()) {
                File tiny = wave(dir, "tiny.wav", new short[] {42});
                int value = effect == Transforms.Effect.TRANSPOSE ? 7 : effect.initial;
                Transforms.render(tiny, output, null, effect, value, 8192, p -> {});
                check(Wave.samples(output) == Transforms.length(effect, 1, 1, value), "one-sample input");
            }
            failed = false;
            try {
                Transforms.length(Transforms.Effect.EXPAND, Wave.MAX_SAMPLES, 0, 2);
            } catch (IOException e) {
                failed = true;
            }
            check(failed, "oversize result rejected");
            try {
                Transforms.render(input, output, null, Transforms.Effect.RESYNTH, 12, 2048,
                    p -> { throw new InterruptedIOException(); });
            } catch (InterruptedIOException expected) {
            }
            check(!new File(dir, "render.f32").exists(), "float staging cleaned on cancellation");
            System.out.println(
                "Passed spectral accumulation decay, resynthesis peak retention, FIR and tail, time expansion, bidirectional pitch transposition, envelope timing, anti-aliasing, input bounds and staging.");
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(dir.toPath())) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
