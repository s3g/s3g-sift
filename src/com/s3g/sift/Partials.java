package com.s3g.sift;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.*;

/** A user-picked set of tonal ridges, measured on the source's linked-power spectrum. */
final class Partials {
    static final String FILE = "partials.bin";
    static final int MAX_TRACKS = 64;
    static final class Track {
        final int first;
        final float[] bins;
        Track(int first, float[] bins) {
            this.first = first;
            this.bins = bins;
        }
        float at(int frame) {
            return frame < first || frame >= first + bins.length ? -1 : bins[frame - first];
        }
    }
    final List<Track> tracks;
    final int size, total;
    final SpectralRegion region;
    final int lowHz, highHz;

    private Partials(int size, int total, List<Track> tracks) {
        this.size = size;
        this.total = total;
        this.tracks = Collections.unmodifiableList(tracks);
        int hop = size / 2, stride = hop + 1;
        float low = Float.POSITIVE_INFINITY, high = 0;
        BitSet cells = new BitSet();
        for (Track track : tracks)
            for (int i = 0; i < track.bins.length; i++) {
                low = Math.min(low, track.bins[i]);
                high = Math.max(high, track.bins[i]);
                int row = (track.first + i) * stride, k = Math.round(track.bins[i]);
                cells.set(row + Math.max(0, k - 2), row + Math.min(stride, k + 3));
            }
        lowHz = tracks.isEmpty() ? 0 : Math.round(low * Wave.RATE / size);
        highHz = Math.round(high * Wave.RATE / size);
        region = cells.isEmpty() ? null : new SpectralRegion(SpectralCells.from(cells, size, total));
    }

    static Partials pick(File index, int size, int total, int sample, float height, float reach,
        SpectrumViewRange view, Partials prior) throws IOException {
        int hop = size / 2, stride = hop + 1, frames = (total + hop - 1) / hop;
        if (prior != null && (prior.size != size || prior.total != total))
            throw new IOException("Choose Replace to start tracks at this FFT size");
        int lo = Math.max(2, (int) Math.ceil(SpectralRegion.hzForHeight(view.low) * size / Wave.RATE));
        int hi =
            Math.min(hop - 2, (int) Math.floor(SpectralRegion.hzForHeight(view.high) * size / Wave.RATE));
        int lowFrame = Math.min(frames - 1, (view.from + hop - 1) / hop),
            highFrame = Math.min(frames - 1, (view.to - 1) / hop);
        int frame = Math.max(lowFrame, Math.min(highFrame, (sample + hop / 2) / hop));
        ArrayList<Track> tracks = new ArrayList<>();
        if (prior != null)
            tracks.addAll(prior.tracks);
        try (RandomAccessFile f = new RandomAccessFile(index, "r")) {
            if (f.length() != (long) frames * stride)
                throw new IOException("Incomplete partial analysis index");
            ByteBuffer data = f.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, f.length());
            int left = Math.max(lo,
                (int) Math.floor(
                    SpectralRegion.hzForHeight(Math.max(view.low, height - reach)) * size / Wave.RATE));
            int right = Math.min(hi,
                (int) Math.ceil(
                    SpectralRegion.hzForHeight(Math.min(view.high, height + reach)) * size / Wave.RATE));
            float wanted = (float) (SpectralRegion.hzForHeight(height) * size / Wave.RATE);
            int seed = -1;
            double best = Double.POSITIVE_INFINITY;
            for (int k = left; k <= right; k++) {
                int level = peak(data, frame * stride, k, hop);
                if (level < 36)
                    continue;
                double cost = Math.abs(refine(data, frame * stride, k) - wanted);
                if (cost < best) {
                    best = cost;
                    seed = k;
                }
            }
            if (seed < 0 || highFrame < lowFrame)
                throw new IOException("No tonal peak here · tap a clear ridge or zoom in");
            for (Iterator<Track> it = tracks.iterator(); it.hasNext();) {
                Track t = it.next();
                if (Math.abs(t.at(frame) - seed) < 1) {
                    it.remove();
                    return new Partials(size, total, tracks);
                }
            }

            float[] path = new float[highFrame - lowFrame + 1];
            int floor = Math.max(26, (data.get(frame * stride + seed) & 255) - 72);
            path[frame - lowFrame] = refine(data, frame * stride, seed);
            int first = follow(data, hop, frame, lowFrame, -1, lo, hi, floor, path, lowFrame);
            int last = follow(data, hop, frame, highFrame, 1, lo, hi, floor, path, lowFrame);
            if (last - first < 2)
                throw new IOException("Peak is too brief to track · try a sustained tone");
            Track incoming =
                new Track(first, Arrays.copyOfRange(path, first - lowFrame, last - lowFrame + 1));
            // Picking beyond a previously zoomed selection may rediscover part of the same ridge.
            for (Iterator<Track> it = tracks.iterator(); it.hasNext();) {
                Track old = it.next();
                int begin = Math.max(old.first, incoming.first);
                int end = Math.min(old.first + old.bins.length, incoming.first + incoming.bins.length);
                if (end - begin < 3)
                    continue;
                int shared = 0;
                for (int i = begin; i < end; i++)
                    if (Math.abs(old.at(i) - incoming.at(i)) < .25)
                        shared++;
                if (shared < .8 * Math.min(old.bins.length, incoming.bins.length))
                    continue;
                int start = Math.min(old.first, incoming.first);
                float[] joined =
                    new float[Math.max(old.first + old.bins.length, incoming.first + incoming.bins.length)
                        - start];
                System.arraycopy(old.bins, 0, joined, old.first - start, old.bins.length);
                System.arraycopy(incoming.bins, 0, joined, incoming.first - start, incoming.bins.length);
                incoming = new Track(start, joined);
                it.remove();
            }
            if (tracks.size() >= MAX_TRACKS)
                throw new IOException("Selection holds 64 tracks · remove one or choose Replace");
            tracks.add(incoming);
        }
        return new Partials(size, total, tracks);
    }
    /** Treat the picked ridge as the fundamental. Only observed peaks enter the family. */
    static Partials family(File index, Partials base, int cents) throws IOException {
        if (base.tracks.isEmpty()) throw new IOException("Tap a fundamental first");
        Track root = base.tracks.get(0);
        int hop = base.size / 2, stride = hop + 1;
        List<Track> family = new ArrayList<>();
        family.add(root);
        double ratio = Math.pow(2, cents / 1200.0);
        try (RandomAccessFile file = new RandomAccessFile(index,"r")) {
            if (file.length() != ((base.total + hop - 1L) / hop) * stride)
                throw new IOException("Incomplete partial index");
            ByteBuffer data = file.getChannel().map(FileChannel.MapMode.READ_ONLY,0,file.length());
            float[] line = new float[root.bins.length];
            for (int harmonic = 2; harmonic <= 16 && family.size() < MAX_TRACKS; harmonic++) {
                int begin = -1;
                for (int i = 0; i <= line.length; i++) {
                    float best = -1;
                    if (i < line.length) {
                        double f = root.bins[i], target = harmonic * f;
                        // Less than half the harmonic spacing prevents adjacent families crossing.
                        double reach = Math.min(.45*f, Math.max(.8, target*(ratio-1)));
                        int row = (root.first+i)*stride;
                        int floor = Math.max(36, (data.get(row+Math.round(root.bins[i])) & 255) - 80);
                        double nearest = reach;
                        for (int k=Math.max(2,(int)Math.floor(target-reach)); k<=Math.min(hop-2,(int)Math.ceil(target+reach)); k++) {
                            if (peak(data,row,k,hop) < floor) continue;
                            float bin = refine(data,row,k);
                            double distance = Math.abs(bin-target);
                            if (distance <= nearest) { nearest = distance; best = bin; }
                        }
                    }
                    if (best >= 0) {
                        if (begin < 0) begin = i;
                        line[i] = best;
                    } else if (begin >= 0) {
                        if (i-begin >= 3 && followsFundamental(root,line,begin,i,harmonic))
                            family.add(new Track(root.first+begin,Arrays.copyOfRange(line,begin,i)));
                        begin = -1;
                        if (family.size() == MAX_TRACKS) break;
                    }
                }
            }
        }
        return new Partials(base.size,base.total,family);
    }
    private static boolean followsFundamental(Track root, float[] line, int first, int end, int harmonic) {
        // A stationary line can briefly cross the tolerance band of a drifting overtone.
        // Once the expected movement is measurable, require the observed line to move with it.
        double xMean = 0, yMean = 0, variance = 0, covariance = 0;
        for (int i = first; i < end; i++) {
            double x = harmonic * root.bins[i], y = line[i];
            double dx = x - xMean;
            int n = i - first + 1;
            xMean += dx / n;
            yMean += (y - yMean) / n;
            variance += dx * (x - xMean);
            covariance += dx * (y - yMean);
        }
        return variance < .3 * (end - first) || covariance >= .55 * variance && covariance <= 1.6 * variance;
    }
    // Require local prominence on both sides to reject broad noise and shoulders of stronger tones.
    private static int peak(ByteBuffer data, int row, int k, int nyquist) {
        int v = data.get(row + k) & 255, left = data.get(row + k - 1) & 255,
            right = data.get(row + k + 1) & 255;
        if (v < left || v <= right)
            return -1;
        int surround = Math.max(
            data.get(row + Math.max(0, k - 3)) & 255, data.get(row + Math.min(nyquist, k + 3)) & 255);
        return v - surround >= 10 ? v : -1;
    }
    private static float refine(ByteBuffer data, int row, int k) {
        int l = data.get(row + k - 1) & 255, c = data.get(row + k) & 255, r = data.get(row + k + 1) & 255;
        double d = l - 2 * c + r;
        return (float) (k + (d == 0 ? 0 : Math.max(-.5, Math.min(.5, .5 * (l - r) / d))));
    }
    private static int follow(ByteBuffer data, int hop, int frame, int limit, int direction, int lo, int hi,
        int floor, float[] path, int origin) {
        int stride = hop + 1;
        float previous = path[frame - origin], slope = 0;
        int level = data.get(frame * stride + Math.round(previous)) & 255;
        while (frame != limit) {
            int next = frame + direction, row = next * stride;
            double predicted = previous + slope, reach = Math.min(10, 2 + .018 * previous);
            int winner = -1;
            double best = Double.POSITIVE_INFINITY;
            for (int k = Math.max(lo, (int) Math.ceil(predicted - reach));
                 k <= Math.min(hi, (int) Math.floor(predicted + reach)); k++) {
                int v = peak(data, row, k, hop);
                if (v < floor || Math.abs(v - level) > 36)
                    continue;
                double cost = Math.abs(refine(data, row, k) - predicted) + .025 * Math.abs(v - level);
                if (cost < best) {
                    winner = k;
                    best = cost;
                }
            }
            if (winner < 0)
                break;
            float position = refine(data, row, winner);
            slope = .5f * slope + .5f * (position - previous);
            previous = position;
            level = data.get(row + winner) & 255;
            path[next - origin] = position;
            frame = next;
        }
        return frame;
    }

    void save(File dir) throws IOException {
        File dst = new File(dir, FILE), tmp = new File(dir, "partials.tmp");
        try {
            try (DataOutputStream out =
                     new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
                out.writeInt(1);
                out.writeInt(size);
                out.writeInt(total);
                out.writeInt(tracks.size());
                for (Track track : tracks) {
                    out.writeInt(track.first);
                    out.writeInt(track.bins.length);
                    for (float bin : track.bins)
                        out.writeFloat(bin);
                }
            }
            Takes.move(tmp, dst);
        } finally {
            tmp.delete();
        }
    }
    static Partials load(File dir, int total) throws IOException {
        try (DataInputStream in =
                 new DataInputStream(new BufferedInputStream(new FileInputStream(new File(dir, FILE))))) {
            if (in.readInt() != 1)
                throw new IOException("Unknown partial track format");
            int size = in.readInt(), samples = in.readInt(), count = in.readInt();
            if (samples != total || !Spectrum.supported(size) || count < 0 || count > MAX_TRACKS)
                throw new IOException("Invalid partial track file");
            int frames = (total + size / 2 - 1) / (size / 2);
            ArrayList<Track> tracks = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int first = in.readInt(), n = in.readInt();
                if (first < 0 || n < 3 || (long) first + n > frames)
                    throw new IOException("Invalid partial track length");
                float[] bins = new float[n];
                for (int j = 0; j < n; j++) {
                    bins[j] = in.readFloat();
                    if (!(bins[j] >= 1 && bins[j] < size / 2))
                        throw new IOException("Invalid partial frequency");
                }
                tracks.add(new Track(first, bins));
            }
            return new Partials(size, total, tracks);
        }
    }

    // Frequency in radians/sample and measured amplitude and phase at the frame center, per channel.
    private static final class Point {
        double omega;
        final double[] amp, phase;
        Point(int channels) {
            amp = new double[channels];
            phase = new double[channels];
        }
        void measure(Track track, int frame, Spectrum.Pair pair, double windowSum) {
            float bin = track.at(frame);
            omega = 0;
            Arrays.fill(amp, 0);
            if (bin < 0)
                return;
            int k = Math.round(bin);
            double offset = bin - k;
            omega = 2 * Math.PI * bin / pair.first.size;
            // Frequency response of the sine window at the fractional-bin offset.
            double gain = Math.abs(Math.abs(offset) - .5) < 1e-5
                ? Math.PI / 4
                : Math.cos(Math.PI * offset) / (1 - 4 * offset * offset);
            double phaseResponse = -Math.PI * offset / pair.first.size;
            float before = track.at(frame - 1), after = track.at(frame + 1);
            double slope =
                before < 0 ? (after < 0 ? 0 : after - bin) : after < 0 ? bin - before : (after - before) * .5;
            // Integrate the sine window response to a linear frequency sweep. Its phase matters on long
            // windows.
            if (Math.abs(slope) > .025) {
                double xsum = 0, ysum = 0, wsum = 0;
                for (int q = 0; q < 48; q++) {
                    double u = (q + .5) / 48.0 - .5, x = u - .5 / pair.first.size, w = Math.cos(Math.PI * u);
                    double angle = 2 * Math.PI * (offset * x + slope * x * x);
                    xsum += w * Math.cos(angle);
                    ysum += w * Math.sin(angle);
                    wsum += w;
                }
                gain = Math.max(.2, Math.hypot(xsum, ysum) / wsum);
                phaseResponse = Math.atan2(ysum, xsum);
            }
            for (int c = 0; c < amp.length; c++) {
                Spectrum f = c == 0 ? pair.first : pair.second;
                amp[c] = 2 * Math.hypot(f.re[k], f.im[k]) / (windowSum * gain);
                phase[c] = Math.atan2(f.im[k], f.re[k]) + Math.PI * k - phaseResponse;
            }
        }
    }

    enum Mix {
        TONES("Tones"),
        RESIDUE("Residue"),
        FOREGROUND("Foreground");
        final String label;
        Mix(String label) {
            this.label = label;
        }
    }

    /** Add phase-continuous sinusoidal tracks, or subtract exactly the same PCM estimate. */
    void render(File source, File output, Mix mode, int bedDb, Analysis.Progress progress)
        throws IOException {
        if (bedDb > 0 || bedDb < -24)
            throw new IOException("Background level must be between −24 and 0 dB");
        double bedGain = Math.pow(10, bedDb / 20.0);
        if (region == null)
            throw new IOException("Select a partial first");
        int hop = size / 2, from = region.start, to = region.end;
        Spectrum fft = new Spectrum(size);
        double windowSum = 0;
        for (double w : fft.window)
            windowSum += w;
        try (Wave.Reader left = new Wave.Reader(source); Spectrum.Pair pair = new Spectrum.Pair(left, fft);
             Wave.Reader original = new Wave.Reader(source);
             Wave.Writer out = new Wave.Writer(output, left.channels)) {
            if (left.count != total)
                throw new IOException("Partial source length changed");
            int channels = left.channels;
            int firstFrame = from / hop;
            Spectrum.Pair.Display frames = pair.new Display(firstFrame * hop, hop);
            Point[] prev = new Point[tracks.size()], next = new Point[tracks.size()];
            for (int j = 0; j < prev.length; j++) {
                prev[j] = new Point(channels);
                next[j] = new Point(channels);
            }
            double[] mag = new double[fft.bins], mix = new double[hop * channels];
            float[] pcm = new float[mix.length];
            original.seek(from);
            frames.read(mag);
            for (int j = 0; j < prev.length; j++)
                prev[j].measure(tracks.get(j), firstFrame, pair, windowSum);
            for (int frame = firstFrame; frame * hop < to; frame++) {
                int pos = frame * hop, offset = Math.max(0, from - pos), n = Math.min(hop, to - pos) - offset;
                frames.read(mag);
                Arrays.fill(mix, 0);
                for (int j = 0; j < prev.length; j++) {
                    Point a = prev[j], b = next[j];
                    b.measure(tracks.get(j), frame + 1, pair, windowSum);
                    if (a.omega != 0 || b.omega != 0)
                        addSegment(a, b, hop, offset, n, channels, mix);
                    prev[j] = b;
                    next[j] = a;
                }
                original.interleaved(pcm, n, channels);
                for (int i = 0; i < n * channels; i++) {
                    int raw = Wave.code(pcm[i]);
                    int tone = Math.max(Math.max(Wave.MIN_CODE, raw - Wave.MAX_CODE),
                        Math.min(Math.min(Wave.MAX_CODE, raw - Wave.MIN_CODE), Wave.code(mix[i])));
                    int bed = raw - tone;
                    pcm[i] = (mode == Mix.TONES
                            ? tone
                            : mode == Mix.RESIDUE ? bed : tone + Math.round(bedGain * bed)) / 256f;
                }
                out.put(pcm, n);
                progress.update((int) (100L * (pos + offset + n - from) / (to - from)));
            }
        }
    }

    private static void addSegment(Point a, Point b, int hop, int offset, int n, int channels, double[] mix) {
        double wa = a.omega == 0 ? b.omega : a.omega, wb = b.omega == 0 ? wa : b.omega,
               advance = .5 * (wa + wb) * hop;
        for (int c = 0; c < channels; c++) {
            double phase = a.omega == 0 ? b.phase[c] - advance : a.phase[c];
            double correction =
                b.omega == 0 ? 0 : Math.IEEEremainder(b.phase[c] - phase - advance, 2 * Math.PI);
            for (int i = 0; i < n; i++) {
                double t = (offset + i) / (double) hop, amp = a.amp[c] + t * (b.amp[c] - a.amp[c]);
                if (a.omega == 0)
                    amp = b.amp[c] * Math.max(0, 2 * t - 1);
                if (b.omega == 0)
                    amp = a.amp[c] * Math.max(0, 1 - 2 * t);
                double angle = phase + hop * t * (wa + .5 * (wb - wa) * t) + correction * t * t * (3 - 2 * t);
                mix[i * channels + c] += amp * Math.cos(angle);
            }
        }
    }
}
