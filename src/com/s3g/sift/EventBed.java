package com.s3g.sift;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.*;

/** Local spectral contrast against a centered, rolling background estimate. */
final class EventBed {
    static final int EVENTS = 4, BED = 5, DEFAULT_SECONDS = 6, DEFAULT_SENSITIVITY = 50;
    final File dir;
    final int seconds, sensitivity, size;
    final byte[] overlay = new byte[Analysis.WIDTH * Analysis.BANDS];
    final List<Occurrences.Item> items = new ArrayList<>();

    private EventBed(File dir, int seconds, int sensitivity, int size) {
        this.dir = dir;
        this.seconds = seconds;
        this.sensitivity = sensitivity;
        this.size = size;
    }
    File audio(int layer) {
        return new File(dir, layer == EVENTS ? "events.wav" : "bed.wav");
    }
    static EventBed load(File revision, int samples, int channels) {
        File dir = Takes.layers(new File(revision, "event-bed"));
        if (dir == null)
            return null;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                 new FileInputStream(new File(dir, "events.bin"))))) {
            if (in.readInt() != 1 || in.readInt() != samples || in.readInt() != channels)
                return null;
            EventBed result = new EventBed(dir, in.readInt(), in.readInt(), in.readInt());
            int count = in.readInt();
            if (!result.valid() || count < 0 || count > 1 + samples / Spectrum.HOP)
                return null;
            in.readFully(result.overlay);
            int last = 0;
            for (int i = 0; i < count; i++) {
                int a = in.readInt(), b = in.readInt();
                if (a < last || b <= a || b > samples)
                    return null;
                result.items.add(new Occurrences.Item(a, b, null, false));
                last = b;
            }
            for (int layer = EVENTS; layer <= BED; layer++)
                try (Wave.Reader wav = new Wave.Reader(result.audio(layer))) {
                    if (wav.channels != channels || wav.count != samples)
                        return null;
                }
            return result;
        } catch (IOException ignored) {
            return null;
        }
    }
    private boolean valid() {
        return seconds >= 1 && seconds <= 30 && sensitivity >= 0 && sensitivity <= 100
            && Spectrum.supported(size);
    }
    static EventBed separate(File revision, File index, int size, int seconds, int sensitivity,
        Analysis.Progress progress) throws IOException {
        File store = new File(revision, "event-bed");
        File dir = new File(store, "layers-" + UUID.randomUUID());
        EventBed result = new EventBed(dir, seconds, sensitivity, size);
        if (!result.valid())
            throw new IOException("Invalid Events / Bed settings");
        File wav = new File(revision, "take.wav");
        if (revision.getUsableSpace() < 6L * Wave.samples(wav) * Wave.channels(wav) + 2L * 1024 * 1024)
            throw new IOException("Insufficient space for Events and Bed WAVs");
        Occurrences.ensureIndex(wav, index, size);
        if (!dir.mkdirs())
            throw new IOException("Cannot create Events / Bed layers");
        boolean published = false;
        try (Wave.Reader reader = new Wave.Reader(wav);
             Spectrum.Pair pair = new Spectrum.Pair(reader, new Spectrum(size));
             RandomAccessFile file = new RandomAccessFile(index, "r")) {
            ByteBuffer bins = file.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, file.length());
            result.render(pair, bins, progress);
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(
                     new FileOutputStream(new File(dir, "events.bin"))))) {
                for (int n : new int[] {1, pair.count, pair.channels, seconds, sensitivity, size,
                         result.items.size()})
                    out.writeInt(n);
                out.write(result.overlay);
                for (Occurrences.Item hit : result.items) {
                    out.writeInt(hit.start);
                    out.writeInt(hit.end);
                }
            }
            Takes.publish(store, dir);
            published = true;
            prune(revision, false);
            return result;
        } finally {
            if (!published)
                discard(dir);
        }
    }
    static void prune(File revision, boolean all) {
        File store = new File(revision, "event-bed");
        File keep = all ? null : Takes.layers(store);
        File[] dirs = store.listFiles(f -> f.isDirectory() && f.getName().matches("layers-[a-f0-9-]{36}"));
        if (dirs != null)
            for (File d : dirs)
                if (!d.equals(keep))
                    discard(d);
        if (all) {
            new File(store, "current").delete();
            new File(store, "current.tmp").delete();
            store.delete();
        }
    }
    private static void discard(File dir) {
        for (String name : new String[] {"events.wav", "bed.wav", "events.bin"})
            new File(dir, name).delete();
        dir.delete();
    }

    // Cache each bin's quantile and the population below it. Moving the window costs
    // one add and one remove per bin, independently of the requested duration.
    private static final class Background {
        final ByteBuffer index;
        final int bins, first, last, radius;
        final int[] histogram, below, quantile;
        int left, right;
        Background(ByteBuffer index, Spectrum fft, int samples, int seconds) {
            this.index = index;
            bins = fft.bins;
            // Keep zero-padded edge frames out of the reference when a complete window exists.
            first = samples >= fft.size ? 1 : 0;
            last = Math.max(first, (samples - fft.hop) / fft.hop);
            radius = Math.max(1, (int) Math.round(seconds * Wave.RATE / (2.0 * fft.hop)));
            left = right = first;
            histogram = new int[bins * 256];
            below = new int[bins];
            quantile = new int[bins];
        }
        void update(int center) {
            int lo = Math.max(first, Math.min(last, center - radius));
            int hi = Math.min(last, center + radius) + 1;
            while (right < hi)
                change(right++, 1);
            while (left < lo)
                change(left++, -1);
            int rank = (right - left - 1) * 3 / 10;
            for (int k = 0; k < bins; k++) {
                int q = quantile[k], n = below[k], base = k * 256;
                while (n > rank)
                    n -= histogram[base + --q];
                while (n + histogram[base + q] <= rank)
                    n += histogram[base + q++];
                below[k] = n;
                quantile[k] = q;
            }
        }
        void change(int frame, int delta) {
            int offset = frame * bins;
            for (int k = 0; k < bins; k++) {
                int value = index.get(offset + k) & 255;
                histogram[k * 256 + value] += delta;
                if (value < quantile[k])
                    below[k] += delta;
            }
        }
    }
    private void render(Spectrum.Pair pair, ByteBuffer index, Analysis.Progress progress) throws IOException {
        Spectrum fft = pair.first;
        int hop = fft.hop, samples = pair.count;
        int frames = (samples + hop - 1) / hop;
        Background bg = new Background(index, fft, samples, seconds);
        double[] mag = new double[fft.bins], mask = new double[fft.bins], gain = new double[256];
        int[] band = new int[fft.bins];
        double threshold = 18 - .14 * sensitivity;
        for (int d = 0; d < gain.length; d++)
            gain[d] = Math.max(0, 1 - Math.pow(10, (threshold - d * .5) / 10));
        for (int k = 0; k < band.length; k++)
            band[k] = Math.min(Analysis.BANDS - 1,
                (int) (Analysis.BANDS * SpectralRegion.heightForHz(k * (double) Wave.RATE / size)));
        float[] events = new float[hop * pair.channels], bed = new float[events.length];
        double[][] tail = new double[pair.channels][hop];
        int start = -1, end = 0, gap = Math.round(.12f * Wave.RATE);
        pair.seekCenter(0);
        try (Wave.Writer spots = new Wave.Writer(audio(EVENTS), pair.channels);
             Wave.Writer ambience = new Wave.Writer(audio(BED), pair.channels)) {
            for (int frame = 0; frame <= frames; frame++) {
                pair.frame(mag);
                int ref = Math.max(bg.first, Math.min(frame, bg.last));
                bg.update(ref);
                int center = frame * hop;
                int a = Math.min(samples, Math.max(0, center - hop / 2));
                int b = Math.min(samples, center + hop / 2);
                int x0 = (int) ((long) a * Analysis.WIDTH / samples);
                int x1 = Math.min(Analysis.WIDTH, Math.max(x0 + 1,
                    (int) Math.ceil(b * (double) Analysis.WIDTH / samples)));
                double energy = 0, eventEnergy = 0, peak = 0;
                for (int k = 0; k < fft.bins; k++) {
                    int level = index.get(ref * fft.bins + k) & 255;
                    int delta = Math.max(0, level - bg.quantile[k]);
                    double g = mask[k] = gain[delta];
                    double eventMag = mag[k] * g;
                    energy += mag[k] * mag[k];
                    eventEnergy += eventMag * eventMag;
                    peak = Math.max(peak, eventMag);
                    int alpha = (int) (g * Math.max(0, Math.min(210, (level - 44) * 2)));
                    if (alpha > 0)
                        for (int x = x0; x < x1; x++) {
                            int p = band[k] * Analysis.WIDTH + x;
                            if (alpha > (overlay[p] & 255))
                                overlay[p] = (byte) alpha;
                        }
                }
                // Apply one mask to both complex channels. Complement in integer PCM so
                // both stems fit in 24 bits and sum exactly even at full scale.
                for (int ch = 0; ch < pair.channels; ch++) {
                    Spectrum s = ch == 0 ? fft : pair.second;
                    for (int k = 0; k < size; k++) {
                        double g = mask[Math.min(k, size - k)];
                        s.re[k] *= g;
                        s.im[k] *= g;
                    }
                    s.transform(s.re, s.im, true);
                    for (int i = 0; i < hop; i++) {
                        int j = i * pair.channels + ch, dry = Wave.code(s.previous[i]);
                        int wet = Wave.code(s.re[i] * s.window[i] + tail[ch][i]);
                        int lo = Math.max(Wave.MIN_CODE, dry - Wave.MAX_CODE);
                        int hi = Math.min(Wave.MAX_CODE, dry - Wave.MIN_CODE);
                        int event = Math.max(lo, Math.min(hi, wet));
                        events[j] = event / 256f;
                        bed[j] = (dry - event) / 256f;
                        tail[ch][i] = s.re[i + hop] * s.window[i + hop];
                    }
                }
                if (frame > 0) {
                    int n = Math.min(hop, samples - (center - hop));
                    spots.put(events, n);
                    ambience.put(bed, n);
                }
                if (b > a && eventEnergy > .018 * energy && peak > size * .75) {
                    if (start >= 0 && a - end > gap) {
                        items.add(new Occurrences.Item(start, end, null, false));
                        start = -1;
                    }
                    if (start < 0)
                        start = a;
                    end = b;
                }
                if (frame % 16 == 0 || frame == frames)
                    progress.update((int) (100L * frame / frames));
            }
        }
        if (start >= 0)
            items.add(new Occurrences.Item(start, end, null, false));
    }
}
