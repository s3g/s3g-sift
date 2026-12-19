package com.s3g.sift;

import java.io.*;
import java.util.*;

/** One atomically published history identifies the working revision, redo steps and saved checkpoint. */
final class TakeEditor {
    enum Op { COPY, CUT, REMOVE, PASTE, EDGES, PAINT, STEREO }
    static final String ORIGINAL = "capture";
    static final class History {
        final ArrayList<File> revisions = new ArrayList<>();
        int cursor;
        File saved;
        File current() {
            return revisions.get(cursor);
        }
        boolean dirty() {
            return !current().equals(saved);
        }
    }
    private static final String FORMAT = "SIFT edit history 1";
    static File active(File take) {
        return history(take).current();
    }
    static History history(File take) {
        try {
            return read(take);
        } catch (IOException e) {
            return initial(take);
        }
    }
    private static History initial(File take) {
        History h = new History();
        h.revisions.add(take);
        h.saved = take;
        return h;
    }
    private static History read(File take) throws IOException {
        File pointer = new File(take, "edit-state");
        if (!pointer.exists())
            return initial(take);
        try (
            DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(pointer)))) {
            String first = in.readUTF();
            History h = new History();
            if (!FORMAT.equals(first)) {
                File current = version(take, first);
                String back = in.readUTF();
                if (!back.isEmpty() && !back.equals(first))
                    h.revisions.add(version(take, back));
                h.revisions.add(current);
                h.cursor = h.revisions.size() - 1;
                h.saved = current;
            } else {
                h.cursor = in.readInt();
                int count = in.readInt();
                if (count <= 0 || h.cursor < 0 || h.cursor >= count || count > pointer.length() / 2)
                    throw new IOException("Invalid edit history");
                h.saved = version(take, in.readUTF());
                for (int i = 0; i < count; i++)
                    h.revisions.add(version(take, in.readUTF()));
            }
            return h;
        }
    }
    private static File version(File take, String name) throws IOException {
        if (name.equals(ORIGINAL))
            return take;
        File dir = new File(take, name);
        if (!name.matches("edit-[a-f0-9-]{36}") || !new File(dir, "take.wav").isFile())
            throw new IOException("Missing edit revision");
        return dir;
    }
    private static String id(File take, File dir) {
        return dir.equals(take) ? ORIGINAL : dir.getName();
    }
    private static void write(File take, History h) throws IOException {
        File tmp = new File(take, "edit-state.tmp");
        try (FileOutputStream file = new FileOutputStream(tmp);
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(file))) {
            out.writeUTF(FORMAT);
            out.writeInt(h.cursor);
            out.writeInt(h.revisions.size());
            out.writeUTF(id(take, h.saved));
            for (File f : h.revisions)
                out.writeUTF(id(take, f));
            out.flush();
            file.getFD().sync();
        }
        Takes.move(tmp, new File(take, "edit-state"));
        prune(take, h);
    }
    static synchronized void commit(File take, File active, File expected) throws IOException {
        History h = read(take);
        if (!h.current().equals(expected))
            throw new IOException("Working take changed during edit");
        if (!version(take, id(take, active)).equals(active))
            throw new IOException("Revision belongs to a different take");
        if (active.equals(expected))
            return;
        h.revisions.subList(h.cursor + 1, h.revisions.size()).clear();
        h.revisions.add(active);
        h.cursor++;
        write(take, h);
    }
    static synchronized void step(File take, int direction) throws IOException {
        History h = read(take);
        int next = h.cursor + direction;
        if (Math.abs(direction) != 1 || next < 0 || next >= h.revisions.size())
            throw new IOException("No edit in this direction");
        h.cursor = next;
        write(take, h);
    }
    static synchronized void save(File take, boolean keep) throws IOException {
        History h = read(take);
        h.saved = h.current();
        if (!keep) {
            h.revisions.clear();
            h.revisions.add(h.saved);
            h.cursor = 0;
        }
        write(take, h);
    }
    static synchronized void prune(File take) {
        try {
            prune(take, read(take));
        } catch (IOException ignored) {
        }
    }
    private static void prune(File take, History h) {
        HashSet<File> keep = new HashSet<>(h.revisions);
        keep.add(h.saved);
        File[] dirs = take.listFiles(d -> d.isDirectory() && d.getName().matches("edit-[a-f0-9-]{36}"));
        if (dirs != null)
            for (File d : dirs)
                if (!keep.contains(d))
                    discard(d);
    }
    static void label(File revision, String operation) throws IOException {
        try (DataOutputStream out =
                 new DataOutputStream(new FileOutputStream(new File(revision, "operation")))) {
            out.writeUTF(operation);
        }
    }
    static String label(File take, File revision) {
        if (take.equals(revision))
            return "Original";
        try (DataInputStream in = new DataInputStream(new FileInputStream(new File(revision, "operation")))) {
            return in.readUTF();
        } catch (IOException ex) {
            return "Edited audio";
        }
    }
    static void discard(File revision) {
        EventBed.prune(revision, true);
        File arrangement = new File(revision, "arrangement");
        File[] assets = arrangement.listFiles();
        if (assets != null)
            for (File asset : assets)
                asset.delete();
        arrangement.delete();
        File[] layers =
            revision.listFiles(d -> d.isDirectory() && d.getName().matches("layers-[a-f0-9-]{36}"));
        if (layers != null)
            for (File d : layers)
                Takes.discardLayers(d);
        for (String name : new String[] {"take.wav", "capture-rate", "operation", "process-input.wav",
                 "processed.wav", "render.f32", "render-right.f32", "shared-source", Partials.FILE,
                 "partials.tmp", "marks", "current", "current.tmp", "marks.tmp"})
            new File(revision, name).delete();
        revision.delete();
    }
    static File copy(File source, File home, int from, int to, SpectralRegion region, int size)
        throws IOException {
        File clip = File.createTempFile(region == null ? "clip-time-" : "clip-band-", ".wav", home);
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(clip))) {
            Wave.export(source, from, to, region, size, out);
        } catch (IOException ex) {
            clip.delete();
            throw ex;
        }
        return clip;
    }
    static boolean spectralClip(File clip) {
        return clip != null && clip.getName().startsWith("clip-band-");
    }
    static void render(File source, File output, Op op, int from, int to, SpectralRegion region, File clip,
        int size) throws IOException {
        if (op == Op.PASTE) {
            paste(source, output, clip, from, 0, spectralClip(clip), size);
            return;
        }
        if (op != Op.CUT && op != Op.REMOVE) throw new IOException("Invalid edit operation");
        int total = Wave.samples(source);
        if (from < 0 || to <= from || to > total) throw new IOException("Select material to edit");
        boolean ripple = op == Op.CUT && region == null;
        if (ripple && to - from == total) throw new IOException("A take needs at least one sample");
        int channels = Wave.channels(source);
        try (Wave.Reader in = new Wave.Reader(source); Wave.Writer out = new Wave.Writer(output, channels)) {
            transfer(in, out, from);
            if (ripple)
                in.seek(to);
            else if (region != null) {
                try (Wave.Selected selected = new Wave.Selected(source, from, region, size)) {
                    float[] raw = new float[4096 * channels], part = new float[raw.length];
                    for (int left = to - from; left > 0;) {
                        int n = Math.min(4096, left);
                        in.interleaved(raw, n, channels);
                        selected.read(part, n);
                        for (int i = 0; i < n * channels; i++)
                            raw[i] = Wave.quantize(raw[i] - part[i]);
                        out.put(raw, n);
                        left -= n;
                    }
                }
            } else {
                float[] zeros = new float[4096 * channels];
                for (int left = to - from; left > 0;) {
                    int n = Math.min(left, 4096);
                    out.put(zeros, n);
                    left -= n;
                }
                in.seek(to);
            }
            transfer(in, out, total - to);
        }
    }
    /** Replace only the chosen signal. Effect tails overlay the following audio; expansion moves it later. */
    static void apply(File source, File removed, File processed, File output, int from, int to,
        boolean overlayTail, Analysis.Progress progress) throws IOException {
        int length = Wave.samples(processed), span = to - from;
        int channels = Math.max(Wave.channels(source), Wave.channels(processed));
        try (Wave.Reader dry = new Wave.Reader(source); Wave.Reader wet = new Wave.Reader(processed);
             Wave.Reader part = removed == null ? null : new Wave.Reader(removed);
             Wave.Writer out = new Wave.Writer(output, channels)) {
            if (from < 0 || to > dry.count || span < 1 || length < span)
                throw new IOException("Invalid processed range");
            if ((overlayTail ? Math.max(dry.count, from + length) : dry.count - span + length)
                > Wave.MAX_SAMPLES)
                throw new IOException("Edited take exceeds 15 minutes");
            transfer(dry, out, from);
            float[] base = new float[4096 * channels], delta = new float[base.length],
                    result = new float[base.length];
            for (int pos = 0; pos < length;) {
                boolean inside = pos < span;
                int n = Math.min(4096, (inside ? span : length) - pos);
                wet.interleaved(result, n, channels);
                if (inside && part != null) {
                    dry.interleaved(base, n, channels);
                    part.interleaved(delta, n, channels);
                    for (int i = 0; i < n * channels; i++)
                        result[i] = Wave.quantize((double)base[i] - delta[i] + result[i]);
                } else if (!inside && overlayTail) {
                    dry.interleaved(base, n, channels);
                    for (int i = 0; i < n * channels; i++)
                        result[i] = Wave.quantize(base[i] + result[i]);
                }
                out.put(result, n);
                pos += n;
                if (pos == span)
                    dry.seek(to);
                progress.update((int) (pos * 100L / length));
            }
            int resume = overlayTail ? Math.min(dry.count, from + length) : to;
            dry.seek(resume);
            transfer(dry, out, dry.count - resume);
        }
    }

    static long pasteLength(int total, int at, int length, boolean mix) {
        return mix ? Math.max(total, (long)at + length) : (long)Math.max(total, at) + length;
    }
    static void paste(File source, File output, File clip, int at, int hz, boolean mix, int size)
        throws IOException {
        try (Wave.Reader dry = new Wave.Reader(source); Wave.Reader part = new Wave.Reader(clip)) {
            if (at < 0 || Math.abs((long)hz) > Wave.RATE/2 || pasteLength(dry.count,at,part.count,mix) > Wave.MAX_SAMPLES)
                throw new IOException("Placement exceeds the 15-minute timeline or frequency range");
            int channels = Math.max(dry.channels, part.channels);
            try (Wave.Writer out = new Wave.Writer(output, channels);
                 ShiftedClip shifted = hz == 0 ? null : new ShiftedClip(part, size, hz)) {
                transfer(dry, out, Math.min(at, dry.count));
                int block = hz == 0 ? 4096 : size / 2;
                float[] samples = new float[block*channels], base = mix ? new float[samples.length] : null;
                for (int gap = at - dry.count; gap > 0; gap -= block) out.put(samples, Math.min(block,gap));
                for (int left = part.count; left > 0; left -= block) {
                    int n = Math.min(left, block);
                    if (shifted == null) part.interleaved(samples,n,channels);
                    else shifted.frame(samples,channels);
                    if (mix) {
                        dry.interleaved(base,n,channels);
                        for (int i = 0; i < n*channels; i++) samples[i] = Wave.quantize(base[i]+samples[i]);
                    }
                    out.put(samples,n);
                }
                transfer(dry,out,Math.max(0, dry.count-at-(mix ? part.count : 0)));
            }
        }
    }
    private static void transfer(Wave.Reader in, Wave.Writer out, int count) throws IOException {
        float[] block = new float[8192 * out.channels];
        for (int left = count; left > 0;) {
            int n = Math.min(8192, left);
            if (in.interleaved(block, n, out.channels) != n)
                throw new EOFException("Incomplete edit source");
            out.put(block, n);
            left -= n;
        }
    }
    static void adjustMarks(int[] refs, SpectralRegion[] shapes, int from, int to, int shift) {
        for (int i = 0; i < 4; i += 2) {
            if (refs[i] < 0 || refs[i + 1] <= from)
                continue;
            if (refs[i] >= to) {
                refs[i] += shift;
                refs[i + 1] += shift;
                if (shapes[i / 2] != null)
                    shapes[i / 2] = shapes[i / 2].shifted(shift);
            } else {
                refs[i] = refs[i + 1] = -1;
                shapes[i / 2] = null;
            }
        }
    }
}
