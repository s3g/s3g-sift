package com.s3g.sift;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

public final class EventBedTest {
    private static final int R = Wave.RATE;
    private static void check(boolean ok, String what) {
        if (!ok)
            throw new AssertionError(what);
    }
    private static float[] read(File wav, int channels, int frames) throws IOException {
        try (Wave.Reader r = new Wave.Reader(wav)) {
            check(r.count == frames && r.channels == channels, "WAV layout");
            float[] pcm = new float[frames * channels];
            check(r.interleaved(pcm, frames, channels) == frames, "full stem");
            return pcm;
        }
    }
    private static void fixture(File dir, int size, int channels) throws Exception {
        check(dir.mkdir(), "fixture directory");
        int n = R * 8 + 177;
        float[] mix = new float[n * channels];
        double[] target = new double[n];
        Random random = new Random(7);
        for (int i = 0; i < n; i++) {
            double t = i / (double) R;
            double room = 4500 * Math.sin(2 * Math.PI * 240 * t) + 150 * random.nextGaussian();
            double spot = t >= 3 && t < 4.5 ? 4400 * Math.sin(2 * Math.PI * 1800 * t) : 0;
            if (t >= 6 && t < 6.18)
                spot = 3200 * random.nextGaussian();
            target[i] = spot;
            mix[i * channels] = (short) (room + spot);
            if (channels == 2)
                mix[2 * i + 1] = (short) (room - spot);
        }
        File wav = new File(dir, "take.wav"), index = new File(dir, "search.bin");
        try (Wave.Writer w = new Wave.Writer(wav, channels)) {
            w.put(mix, n);
        }
        EventBed longWindow = EventBed.separate(dir, index, size, 6, 50, pct -> {});
        float[] events = read(longWindow.audio(EventBed.EVENTS), channels, n);
        float[] bed = read(longWindow.audio(EventBed.BED), channels, n);
        for (int i = 0; i < mix.length; i++)
            check(events[i] + bed[i] == mix[i], "sample-exact sum");
        double error = 0, signal = 0, leak = 0;
        for (int i = 0; i < n; i++) {
            if (i >= 3.1 * R && i < 4.4 * R) {
                signal += target[i] * target[i];
                for (int ch = 0; ch < channels; ch++) {
                    double e = events[channels * i + ch] - (ch == 0 ? target[i] : -target[i]);
                    error += e * e / channels;
                }
            }
            if (i >= R && i < R * 2)
                leak += events[channels * i] * (double) events[channels * i];
        }
        check(error < signal * .025 && leak < signal * .002, "linked transient and bed isolation");
        check(longWindow.items.size() == 2, "expected tone and hiss, found " + longWindow.items.size());
        check(longWindow.items.get(0).start <= R * 3.1 && longWindow.items.get(0).end >= R * 4.4
                && longWindow.items.get(1).start < 6.1 * R, "review spans cover events");
        boolean colored = false;
        for (byte alpha : longWindow.overlay)
            colored |= alpha != 0;
        check(colored, "event overlay");
        double originalRms = Wave.levels(longWindow.audio(EventBed.EVENTS)).rms;
        EventBed loaded = EventBed.load(dir, n, channels);
        check(loaded != null && loaded.items.size() == 2 && Arrays.equals(loaded.overlay, longWindow.overlay),
            "reopen");
        try {
            EventBed.separate(dir, index, size, 2, 50, pct -> { throw new IOException("cancel"); });
            throw new AssertionError("interruption");
        } catch (IOException expected) {
            check("cancel".equals(expected.getMessage()), "simulated canceled render");
        }
        check(EventBed.load(dir, n, channels).dir.equals(loaded.dir), "failed render keeps old stems");
        EventBed shorter = EventBed.separate(dir, index, size, 1, 50, pct -> {});
        float[] shortEvents = read(shorter.audio(EventBed.EVENTS), channels, n);
        double middle = 0;
        for (int i = (int) (R * 3.6); i < R * 3.9; i++)
            middle += shortEvents[i * channels] * (double) shortEvents[i * channels];
        check(middle < signal * .01, "shorter window absorbs the sustained tone");
        EventBed sensitive = EventBed.separate(dir, index, size, 6, 90, pct -> {});
        check(Wave.levels(sensitive.audio(EventBed.EVENTS)).rms > originalRms,
            "sensitivity includes more material");
        check(!loaded.dir.exists(), "old render pruned");
    }
    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("sift-event-bed");
        try {
            fixture(temp.resolve("mono").toFile(), 2048, 1);
            fixture(temp.resolve("stereo").toFile(), 8192, 2);
            File dir = temp.resolve("short").toFile();
            check(dir.mkdir(), "short directory");
            for (int frames : new int[] {1, 1024, 2048, 8203}) {
                try (Wave.Writer w = new Wave.Writer(new File(dir, "take.wav"))) {
                    w.put(new float[frames], frames);
                }
                EventBed split = EventBed.separate(dir, new File(dir, "search-" + frames), 4096, 30, 100, pct -> {});
                check(split.items.isEmpty() && Wave.samples(split.audio(EventBed.BED)) == frames,
                    "short silent input");
            }
            System.out.println("PASS Events / Bed mono, stereo, reconstruction, window, sensitivity, review, reopen and recovery");
        } finally {
            try (Stream<Path> paths = Files.walk(temp)) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
