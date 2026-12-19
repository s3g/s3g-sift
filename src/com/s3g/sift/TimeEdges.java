package com.s3g.sift;

import java.io.*;

/** Sample-accurate, full-band range and linked linear gain envelopes. */
final class TimeEdges {
    final int total;
    int from, to, fadeIn, fadeOut;
    boolean trim = true;

    TimeEdges(int total, int from, int to) {
        this.total = total;
        range(from,to);
    }
    void range(int a, int b) {
        from = Math.max(0, Math.min(total - 1, a));
        to = Math.max(from + 1, Math.min(total, b));
    }
    int inLength() { return Math.min(fadeIn, to-from); }
    int outLength() { return Math.min(fadeOut, to-from); }
    boolean changes() { return trim && (from > 0 || to < total) || fadeIn > 0 || fadeOut > 0; }
    TimeEdges snapshot() {
        TimeEdges copy = new TimeEdges(total, from, to);
        copy.fadeIn = inLength(); copy.fadeOut = outLength(); copy.trim = trim;
        return copy;
    }
    double gain(int frame) {
        if (frame < from || frame >= to) return 1;
        int in = inLength(), out = outLength(), head = frame - from, tail = to - 1 - frame;
        double g = head < in ? head / (double)Math.max(1, in-1) : 1;
        return tail < out ? g * tail / Math.max(1, out-1) : g;
    }
    void render(File source, File output) throws IOException {
        try (Wave.Reader dry = new Wave.Reader(source); Wave.Writer result = new Wave.Writer(output, dry.channels)) {
            if (dry.count != total) throw new IOException("Source length changed");
            int first = trim ? from : 0, last = trim ? to : total;
            dry.seek(first);
            float[] data = new float[4096 * dry.channels];
            for (int pos = first; pos < last;) {
                int n = Math.min(4096, last - pos);
                if (dry.interleaved(data,n,dry.channels) != n) throw new EOFException("Incomplete source WAV");
                if (fadeIn > 0 || fadeOut > 0) {
                    for (int i = 0; i < n; i++) {
                        double g = gain(pos+i);
                        for (int c = 0; c < dry.channels; c++) {
                            int j = i*dry.channels+c;
                            data[j] = Wave.quantize(data[j]*g);
                        }
                    }
                }
                result.put(data,n);
                pos += n;
            }
        }
    }
    void trimMarks(int[] refs, SpectralRegion[] shapes) {
        if (!trim) return;
        for (int i = 0; i < refs.length; i += 2) {
            if (refs[i] < 0) continue;
            if (refs[i] < from || refs[i+1] > to) {
                refs[i] = refs[i+1] = -1;
                shapes[i/2] = null;
            } else {
                refs[i] -= from; refs[i+1] -= from;
                if (shapes[i/2] != null) shapes[i/2] = shapes[i/2].shifted(-from);
            }
        }
    }
}
