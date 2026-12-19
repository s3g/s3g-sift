package com.s3g.sift;

import java.io.*;
import java.util.*;

/** Editable placements over one immutable take revision. Clip assets are shared by duplicates. */
final class Arrangement {
    static final class Clip {
        String asset;
        int origin, at, length, low, high, anchor, hz, semis, gain, group;
        boolean lift, pitched;
        Clip copy() {
            Clip c = new Clip();
            c.asset = asset;
            c.origin = origin;
            c.at = at;
            c.length = length;
            c.low = low;
            c.high = high;
            c.anchor = anchor;
            c.hz = hz;
            c.semis = semis;
            c.gain = gain;
            c.group = group;
            c.lift = lift;
            c.pitched = pitched;
            return c;
        }
        double frequency(double f) {
            return pitched ? f * Math.pow(2, semis / 12.0) : f + hz;
        }
    }
    final File source, dir;
    final int total;
    final ArrayList<Clip> clips = new ArrayList<>();
    int selected;
    Arrangement(File revision, int total) {
        source = new File(revision, "take.wav");
        dir = new File(revision, "arrangement");
        this.total = total;
    }
    Clip current() {
        return clips.isEmpty() ? null : clips.get(selected);
    }
    Arrangement copy() {
        Arrangement a = new Arrangement(source.getParentFile(), total);
        a.selected = selected;
        for (Clip c : clips)
            a.clips.add(c.copy());
        return a;
    }
    int frames() {
        int n = total;
        for (Clip c : clips)
            n = Math.max(n, c.at + c.length);
        return n;
    }
    void ensureDir() throws IOException {
        if (!dir.isDirectory() && !dir.mkdir())
            throw new IOException("Cannot create arrangement folder");
    }
    static Arrangement load(File revision, int total) throws IOException {
        Arrangement a = new Arrangement(revision, total);
        File file = new File(a.dir, "clips");
        if (!file.exists())
            return a;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            if (in.readInt() != 0x53415231)
                throw new IOException("Unknown arrangement format");
            int count = in.readInt();
            a.selected = in.readInt();
            if (count < 0 || count > file.length() / 48 || a.selected < 0 || a.selected >= Math.max(1, count))
                throw new IOException("Invalid clip list");
            for (int i = 0; i < count; i++) {
                Clip c = new Clip();
                c.asset = in.readUTF();
                c.origin = in.readInt();
                c.at = in.readInt();
                c.length = in.readInt();
                c.low = in.readInt();
                c.high = in.readInt();
                c.anchor = in.readInt();
                c.hz = in.readInt();
                c.semis = in.readInt();
                c.gain = in.readInt();
                c.group = in.readInt();
                c.lift = in.readBoolean();
                c.pitched = in.readBoolean();
                if (!c.asset.matches("[a-f0-9-]{36}") || c.origin < 0 || c.at < 0 || c.length <= 0
                    || c.origin + (long) c.length > total || c.at + (long) c.length > Wave.MAX_SAMPLES
                    || Math.abs((long) c.hz) > 24000 || Math.abs((long) c.semis) > 24 || c.gain < -60
                    || c.gain > 18 || !a.asset(c).isFile())
                    throw new IOException("Invalid or missing arrangement clip");
                a.clips.add(c);
            }
        }
        return a;
    }
    void save() throws IOException {
        ensureDir();
        File temp = File.createTempFile("list-", ".part", dir);
        try {
            try (FileOutputStream file = new FileOutputStream(temp);
                 DataOutputStream out = new DataOutputStream(new BufferedOutputStream(file))) {
                out.writeInt(0x53415231);
                out.writeInt(clips.size());
                out.writeInt(selected);
                for (Clip c : clips) {
                    out.writeUTF(c.asset);
                    out.writeInt(c.origin);
                    out.writeInt(c.at);
                    out.writeInt(c.length);
                    out.writeInt(c.low);
                    out.writeInt(c.high);
                    out.writeInt(c.anchor);
                    out.writeInt(c.hz);
                    out.writeInt(c.semis);
                    out.writeInt(c.gain);
                    out.writeInt(c.group);
                    out.writeBoolean(c.lift);
                    out.writeBoolean(c.pitched);
                }
                out.flush();
                file.getFD().sync();
            }
            Takes.move(temp, new File(dir, "clips"));
        } finally {
            temp.delete();
        }
    }
    File asset(Clip c) {
        return new File(dir, c.asset + ".wav");
    }
    Clip extract(File input, Occurrences.Item item, boolean lift, int group, int size, int ms, int hz)
        throws IOException {
        ensureDir();
        Clip c = new Clip();
        c.asset = UUID.randomUUID().toString();
        c.origin = c.at = item.start;
        c.length = item.end - item.start;
        c.lift = lift;
        c.group = group;
        SpectralRegion region = item.outline();
        if (region != null && region.cells != null && region.cells.hop == region.cells.size / 8)
            size = region.cells.size;
        c.low = region == null ? 0 : (int) SpectralRegion.hzForHeight(region.low);
        c.high = region == null ? 24000 : (int) Math.ceil(SpectralRegion.hzForHeight(region.high));
        File file = asset(c);
        File recipe = new File(dir, c.asset + ".mask");
        try {
            try (DataOutputStream spec =
                     new DataOutputStream(new BufferedOutputStream(new FileOutputStream(recipe)))) {
                spec.writeUTF(source.getParentFile().toPath().relativize(input.toPath()).toString());
                spec.writeInt(size);
                spec.writeInt(ms);
                spec.writeInt(hz);
                SpectralRegion.write(spec, region);
            }
            if (region == null && ms == 0) {
                try (OutputStream out = new BufferedOutputStream(new FileOutputStream(file))) {
                    Wave.export(input, item.start, item.end, out);
                }
            } else
                DetailAudio.render(input, file, item.start, item.end, size,
                    DetailAudio.selection(item.start, item.end, region, size, ms, hz));
            c.anchor =
                Math.max(1, ClipboardPlacement.anchor(file, region, Spectrum.supported(size) ? size : 2048));
            clips.add(c);
            selected = clips.size() - 1;
            return c;
        } catch (IOException | RuntimeException e) {
            file.delete();
            recipe.delete();
            throw e;
        }
    }
    /** Re-extract the selected clip from its original outline, independent of previous feather settings. */
    void soften(boolean time, int value) throws IOException {
        Clip old = current();
        try (DataInputStream spec = new DataInputStream(
                 new BufferedInputStream(new FileInputStream(new File(dir, old.asset + ".mask"))))) {
            File home = source.getParentFile().getCanonicalFile();
            File input = new File(home, spec.readUTF()).getCanonicalFile();
            if (!input.toPath().startsWith(home.toPath()) || !input.isFile())
                throw new IOException("The original layer is unavailable");
            int fft = spec.readInt(), ms = spec.readInt(), hz = spec.readInt();
            SpectralRegion region = SpectralRegion.read(spec, total);
            int index = selected;
            Clip updated =
                extract(input, new Occurrences.Item(old.origin, old.origin + old.length, region, true),
                    old.lift, old.group, fft, time ? value : ms, time ? hz : value);
            clips.remove(clips.size() - 1);
            selected = index;
            old.asset = updated.asset;
        }
    }
    int[] feathers(Clip c) throws IOException {
        try (DataInputStream spec = new DataInputStream(
                 new BufferedInputStream(new FileInputStream(new File(dir, c.asset + ".mask"))))) {
            spec.readUTF();
            spec.readInt();
            return new int[] {spec.readInt(), spec.readInt()};
        }
    }
    void prune() {
        Set<String> keep = new HashSet<>();
        for (Clip c : clips)
            keep.add(c.asset);
        File[] files = dir.listFiles();
        if (files == null)
            return;
        for (File f : files)
            if (f.getName().matches("[a-f0-9-]{36}(_(hz|st)-?[0-9]+(_[0-9]+)?)?\\.(wav|mask)")
                && !keep.contains(f.getName().substring(0, 36)))
                f.delete();
    }
    File sound(Clip c, int fft) throws IOException {
        int shift = c.pitched ? c.semis : c.hz;
        if (shift == 0)
            return asset(c);
        File cached = new File(dir, c.asset + (c.pitched ? "_st" : "_hz") + shift + "_" + fft + ".wav");
        if (cached.isFile())
            return cached;
        File temp = File.createTempFile("shift-", ".part", dir);
        try {
            if (c.pitched)
                Transforms.render(asset(c), temp, null, Transforms.Effect.TRANSPOSE, shift, fft, p -> {});
            else
                try (Wave.Reader r = new Wave.Reader(asset(c));
                     Wave.Writer out = new Wave.Writer(temp, r.channels);
                     ShiftedClip sh = new ShiftedClip(r, fft, shift)) {
                    int block = fft / 2;
                    float[] pcm = new float[block * r.channels];
                    for (int pos = 0; pos < r.count; pos += block) {
                        sh.frame(pcm, r.channels);
                        out.put(pcm, Math.min(block, r.count - pos));
                    }
                }
            Takes.move(temp, cached);
        } finally {
            temp.delete();
        }
        return cached;
    }
    private static final class Voice {
        final File file;
        final int at, end;
        final double gain;
        Wave.Reader reader;
        Voice(File f, int at, int length, double gain) {
            this.file = f;
            this.at = at;
            end = at + length;
            this.gain = gain;
        }
        void close() throws IOException {
            if (reader != null) {
                reader.close();
                reader = null;
            }
        }
    }
    void render(File output, int from, int to, boolean solo, int fft) throws IOException {
        if (from < 0 || to <= from || to > frames())
            throw new IOException("Invalid arrangement range");
        int channels = Wave.channels(source), block = 2048;
        ArrayList<Voice> voices = new ArrayList<>();
        if (!solo)
            voices.add(new Voice(source, 0, total, 1));
        for (Clip c : clips) {
            if (!solo && c.lift && c.origin < to && c.origin + c.length > from)
                voices.add(new Voice(asset(c), c.origin, c.length, -1));
            if ((!solo || c == current()) && c.at < to && c.at + c.length > from)
                voices.add(new Voice(sound(c, fft), c.at, c.length, Math.pow(10, c.gain / 20.0)));
        }
        double[] sum = new double[channels * block];
        float[] pcm = new float[sum.length];
        try (Wave.Writer out = new Wave.Writer(output, channels)) {
            for (int p = from; p < to; p += block) {
                Arrays.fill(sum, 0);
                int n = Math.min(block, to - p);
                for (Voice v : voices) {
                    int a = Math.max(p, v.at), b = Math.min(p + n, v.end);
                    if (a >= b)
                        continue;
                    if (v.reader == null) {
                        v.reader = new Wave.Reader(v.file);
                        v.reader.seek(a - v.at);
                    }
                    v.reader.interleaved(pcm, b - a, channels);
                    for (int j = 0; j < (b - a) * channels; j++)
                        sum[(a - p) * channels + j] += pcm[j] * v.gain;
                    if (b == v.end)
                        v.close();
                }
                for (int i = 0; i < n * channels; i++)
                    pcm[i] = Wave.quantize(sum[i]);
                out.put(pcm, n);
            }
        } finally {
            for (Voice v : voices)
                v.close();
        }
    }
}
