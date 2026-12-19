package com.s3g.sift;

import java.io.*;
import java.util.*;

/** The audition thread and offline writer consume the same linked-channel overlap-add stream. */
final class Peel {
    static final class Span {
        final int from, to;
        final SpectralRegion shape;
        Span(Occurrences.Item item) {
            from = item.start;
            to = item.end;
            shape = item.outline();
        }
    }
    final Span[] spans;
    final StereoLens lens;
    final double matches, remainder;
    Peel(List<Occurrences.Item> group, StereoLens lens, int matchDb, int remainderDb) {
        ArrayList<Span> selected = new ArrayList<>();
        for (Occurrences.Item item : group) if (item.included) selected.add(new Span(item));
        selected.sort(Comparator.comparingInt(s -> s.from));
        spans = selected.toArray(new Span[0]);
        this.lens = lens;
        matches = gain(matchDb);
        remainder = gain(remainderDb);
    }
    Peel(Peel prior, StereoLens lens, int matchDb, int remainderDb) {
        spans = prior.spans;
        this.lens = lens;
        matches = gain(matchDb);
        remainder = gain(remainderDb);
    }
    private static double gain(int db) { return db <= -60 ? 0 : Math.pow(10, db / 20.0); }
    static final class Live implements SpectralStream.Source {
        volatile Peel mix;
        Live(Peel mix) { this.mix = mix; }

        public SpectralStream.Gains open(Spectrum.Pair pair) {
            Spectrum fft = pair.first;
            return new SpectralStream.Gains() {
                final byte[] cue = new byte[fft.bins];
                Span cached;
                SpectralRegion.Mask mask;
                public void compute(double[] mag, int center, double[] weights) {
                    Peel mix = Live.this.mix;
                    Arrays.fill(weights,0);
                    int left = center - fft.hop/2, right = left + fft.hop;
                    int lo = 0, hi = mix.spans.length;
                    // Occurrence groups are non-overlapping and sorted on the source timeline.
                    while (lo < hi) {
                        int mid = (lo + hi) >>> 1;
                        if (mix.spans[mid].to <= left) lo = mid + 1; else hi = mid;
                    }
                    for (int i = lo; i < mix.spans.length && mix.spans[i].from < right; i++) {
                        Span span = mix.spans[i];
                        if (span != cached) {
                            cached = span;
                            mask = span.shape == null ? null : span.shape.new Mask(fft.size);
                        }
                        double coverage = (Math.min(span.to,right) - Math.max(span.from,left)) / (double)fft.hop;
                        if (mask != null) mask.at(center);
                        for (int k=0; k<fft.bins; k++)
                            weights[k] = Math.min(1, weights[k] + (mask == null ? coverage : mask.weights[k]));
                    }
                    if (mix.lens.filters() && pair.channels == 2) {
                        StereoLens.measure(pair,mix.lens.mode,cue);
                        for (int k=0; k<fft.bins; k++) if (!mix.lens.accepts(cue[k])) weights[k] = 0;
                    }
                    for (int k=0; k<fft.bins; k++)
                        weights[k] = mix.remainder + (mix.matches - mix.remainder) * weights[k];
                }
            };
        }
    }
}
