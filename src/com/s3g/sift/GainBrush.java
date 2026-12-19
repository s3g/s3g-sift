package com.s3g.sift;

import java.io.*;
import java.util.*;

/** A local paint session. Preview and Apply use the same mask and absolute frame clock. */
final class GainBrush {
    enum Listen { ORIGINAL, EDITED, REMOVED }
    final ArrayList<DetailAudio.Stroke> strokes = new ArrayList<>();
    int fft = 2048, db = -6, featherMs = 12, featherHz = 80, from, to;
    Listen listen = Listen.EDITED;
    final int total;
    final SpectralRegion constraint;
    GainBrush(int total, int from, int to, SpectralRegion constraint) {
        this.total = total;
        this.from = from;
        this.to = to;
        this.constraint = constraint;
    }
    GainBrush snapshot() {
        GainBrush b = new GainBrush(total, from, to, constraint);
        b.fft = fft;
        b.db = db;
        b.featherMs = featherMs;
        b.featherHz = featherHz;
        b.listen = listen;
        b.strokes.addAll(strokes);
        return b;
    }
    private DetailAudio.Mask mask(boolean removed) {
        DetailAudio.Mask brush = DetailAudio.brush(strokes, fft, removed);
        SpectralRegion.Mask selected = constraint == null ? null : constraint.new Mask(fft, fft / 8);
        return (t, size, g) -> {
            brush.frame(t, size, g);
            if (selected != null)
                selected.at(t);
            for (int k = 0; k < g.length; k++) {
                double w = t < from || t >= to ? 0 : selected == null ? 1 : selected.weights[k];
                g[k] = removed ? g[k] * w : 1 + (g[k] - 1) * w;
            }
        };
    }
    void render(File source, File output, int first, int last, Listen mode) throws IOException {
        if (mode == Listen.ORIGINAL) {
            try (OutputStream dst = new BufferedOutputStream(new FileOutputStream(output))) {
                Wave.export(source, first, last, dst);
            }
            return;
        }
        int head = last, tail = first;
        for (DetailAudio.Stroke s : strokes) {
            head = Math.min(head, Math.max(Math.max(first, from), s.from - fft));
            tail = Math.max(tail, Math.min(Math.min(last, to), s.to + fft));
        }
        File part = null;
        try (Wave.Reader in = new Wave.Reader(source);
             Wave.Writer out = new Wave.Writer(output, in.channels)) {
            head = Math.min(last, head);
            tail = Math.max(head, tail);
            float[] data = new float[4096 * in.channels];
            transfer(in, out, first, head, mode == Listen.REMOVED, data);
            if (tail > head) {
                part = File.createTempFile("detail-", ".part", output.getParentFile());
                DetailAudio.render(source, part, head, tail, fft, mask(mode == Listen.REMOVED));
                try (Wave.Reader wet = new Wave.Reader(part)) {
                    transfer(wet, out, 0, tail - head, false, data);
                }
            }
            transfer(in, out, tail, last, mode == Listen.REMOVED, data);
        } finally {
            if (part != null)
                part.delete();
        }
    }
    private static void transfer(Wave.Reader in, Wave.Writer out, int a, int b, boolean silence, float[] data)
        throws IOException {
        in.seek(a);
        if (silence)
            Arrays.fill(data, 0);
        while (a < b) {
            int n = Math.min(4096, b - a);
            if (!silence)
                in.interleaved(data, n, out.channels);
            out.put(data, n);
            a += n;
        }
    }
}
