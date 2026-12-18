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
    static final class Live {
        volatile Peel mix;
        Live(Peel mix) { this.mix = mix; }
    }
    static final class Stream implements Closeable {
        private final Spectrum.Pair pair;
        private final Spectrum fft;
        private final Live live;
        private final double[] mag, weights;
        private final byte[] cue;
        private final double[][] tail;
        private final short[] block;
        private Span cached;
        private SpectralRegion.Mask mask;
        private int center, offset;
        Stream(Wave.Reader reader, int from, int size, Live live) throws IOException {
            this.live = live;
            fft = new Spectrum(size);
            pair = new Spectrum.Pair(reader, fft);
            mag = new double[fft.bins];
            weights = new double[fft.bins];
            cue = new byte[fft.bins];
            tail = new double[pair.channels][fft.hop];
            block = new short[fft.hop * pair.channels];
            center = from - from % fft.hop;
            try {
                pair.seekCenter(center);
                next();
                next();
                offset = from % fft.hop;
            } catch (IOException ex) {
                pair.close();
                throw ex;
            }
        }
        private void next() throws IOException {
            pair.frame(mag);
            Peel mix = live.mix;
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
            for (int ch=0; ch<pair.channels; ch++) {
                Spectrum transform = ch == 0 ? fft : pair.second;
                for (int k=0; k<fft.size; k++) {
                    double gain = weights[Math.min(k,fft.size-k)];
                    transform.re[k] *= gain;
                    transform.im[k] *= gain;
                }
                transform.transform(transform.re,transform.im,true);
                for (int i=0; i<fft.hop; i++) {
                    int value = (int)Math.round(tail[ch][i] + transform.re[i]*fft.window[i]);
                    block[i*pair.channels+ch] = (short)Math.max(-32768,Math.min(32767,value));
                    tail[ch][i] = transform.re[i+fft.hop] * fft.window[i+fft.hop];
                }
            }
            center += fft.hop;
            offset = 0;
        }
        int read(short[] dest, int count) throws IOException {
            int done = 0;
            while (done < count) {
                if (offset == fft.hop) next();
                int n = Math.min(fft.hop-offset,count-done);
                System.arraycopy(block,offset*pair.channels,dest,done*pair.channels,n*pair.channels);
                offset += n;
                done += n;
            }
            return done;
        }
        public void close() throws IOException { pair.close(); }
    }
}
