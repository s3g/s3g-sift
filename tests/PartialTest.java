package com.s3g.sift;

import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class PartialTest {
    static final int R = Wave.RATE;
    static void check(boolean ok, String note) {
        if (!ok)
            throw new AssertionError(note);
    }
    static double pitch(int i) {
        return 650 + 110 * i / (double) R;
    }
    static double carrier(int i) {
        double t = i / (double) R;
        return 2 * Math.PI * (650 * t + 55 * t * t);
    }
    static void run(File dir, int size, boolean stereo) throws Exception {
        int n = R * 4 + 71, channels = stereo ? 2 : 1;
        float[] mix = new float[n * channels], wanted = new float[mix.length];
        for (int i = 0; i < n; i++) {
            double t = i / (double) R,
                   gain = t >= 2.8 && t < 3.5 ? 0 : 6500 * (.7 + .3 * Math.cos(2 * Math.PI * t));
            for (int c = 0; c < channels; c++) {
                int j = i * channels + c;
                wanted[j] = (short) Math.round(gain * Math.cos(carrier(i) + (c == 0 ? 0 : Math.PI)));
                mix[j] =
                    (short) (wanted[j] + (int) (3500 * Math.sin(2 * Math.PI * (c == 0 ? 1820 : 2370) * t)));
            }
        }
        File source = new File(dir, "source.wav"), index = new File(dir, "index" + size + "-" + channels);
        try (Wave.Writer out = new Wave.Writer(source, channels)) {
            out.put(mix, n);
        }
        Occurrences.ensureIndex(source, index, size);
        SpectrumViewRange view = new SpectrumViewRange(n);
        Partials p =
            Partials.pick(index, size, n, R, SpectralRegion.heightForHz(pitch(R)), .005f, view, null);
        check(p.tracks.size() == 1, "one partial");
        Partials.Track track = p.tracks.get(0);
        int hop = size / 2;
        for (int i = R / 3; i < 2.5 * R; i += hop) {
            int frame = i / hop;
            double hz = track.at(frame) * R / size;
            check(Math.abs(hz - pitch(frame * hop)) < 1.3 * R / size, "follows moving pitch " + hz);
        }
        check(p.region.end > 2.65 * R && p.region.end < 3.2 * R, "stops at silence");
        File tone = new File(dir, "tone.wav"), rest = new File(dir, "rest.wav");
        p.render(source, tone, Partials.Mix.TONES, -12, x -> {});
        p.render(source, rest, Partials.Mix.RESIDUE, -12, x -> {});
        int duration = p.region.end - p.region.start;
        try (Wave.Reader a = new Wave.Reader(tone); Wave.Reader b = new Wave.Reader(rest)) {
            check(a.count == duration && b.count == duration && a.channels == channels
                    && b.channels == channels,
                "aligned canvas format");
            float[] tones = new float[duration * channels], residue = new float[tones.length];
            a.interleaved(tones, duration, channels);
            b.interleaved(residue, duration, channels);
            for (int db : new int[] {0, -6, -12, -18, -24}) {
                File focus = new File(dir, "foreground.wav");
                p.render(source, focus, Partials.Mix.FOREGROUND, db, x -> {});
                try (Wave.Reader reader = new Wave.Reader(focus)) {
                    check(
                        reader.count == duration && reader.channels == channels, "Foreground canvas bounds");
                    float[] out = new float[tones.length];
                    reader.interleaved(out, duration, channels);
                    double gain = Math.pow(10, db / 20.0);
                    for (int i = 0; i < out.length; i++)
                        check(out[i] == tones[i] + Wave.quantize(gain * residue[i]),
                            "Foreground applies the chosen bed level to both channels");
                }
            }
            double energy = 0, error = 0;
            for (int i = 0; i < tones.length; i++) {
                int j = i + p.region.start * channels;
                check(tones[i] + residue[i] == mix[j], "tone plus residue reconstructs each source channel");
                if (j / channels > R / 4 && j / channels < 2.5 * R) {
                    energy += wanted[j] * (double) wanted[j];
                    double delta = wanted[j] - tones[i];
                    error += delta * delta;
                }
            }
            double snr = 10 * Math.log10(energy / error);
            System.out.printf(Locale.US, "FFT %d, %d ch, tracked chirp %.1f dB SNR%n", size, channels, snr);
            check(snr > 17, "tonal model follows chirp and stereo phase");
        }
        Partials grouped = Partials.pick(index, size, n, R, SpectralRegion.heightForHz(1820), .003f, view, p);
        check(grouped.tracks.size() == 2, "add harmonic");
        grouped.save(dir);
        Partials saved = Partials.load(dir, n);
        check(saved.tracks.size() == 2 && saved.region.cells.bits.equals(grouped.region.cells.bits),
            "recall exact tracks");
        Partials removed =
            Partials.pick(index, size, n, R, SpectralRegion.heightForHz(1820), .003f, view, saved);
        check(removed.tracks.size() == 1 && removed.region.cells.bits.equals(p.region.cells.bits),
            "remove harmonic");
        SpectrumViewRange zoom = view.around(R, R * 2, null);
        Partials cropped = Partials.pick(
            index, size, n, R * 3 / 2, SpectralRegion.heightForHz(pitch(R * 3 / 2)), .004f, zoom, null);
        check(cropped.region.start >= zoom.from - hop && cropped.region.end <= zoom.to + hop, "bounded zoom");
        Partials extended = Partials.pick(
            index, size, n, R / 2, SpectralRegion.heightForHz(pitch(R / 2)), .004f, view, cropped);
        check(extended.tracks.size() == 1 && extended.region.start < cropped.region.start,
            "extend a previously zoomed ridge once");
        try {
            Partials.pick(index, size, n, 3 * R, SpectralRegion.heightForHz(9000), .001f, view, null);
            throw new AssertionError("silent frequency selected");
        } catch (IOException expected) {
        }
    }
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("sift-partial-");
        try {
            for (int s : new int[] {2048, 4096, 8192})
                for (boolean stereo : new boolean[] {false, true})
                    run(dir.toFile(), s, stereo);
        } finally {
            try (java.util.stream.Stream<Path> files = Files.walk(dir)) {
                files.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
            }
        }
    }
}
