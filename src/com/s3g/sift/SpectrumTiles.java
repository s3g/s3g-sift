package com.s3g.sift;

import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** One worker owns the cache for one source revision, FFT size and display hop. */
final class SpectrumTiles {
    static final int TILE = 32, CACHE_BYTES = 16 * 1024 * 1024;
    static final class Image {
        final byte[] data;
        final int bins, columns, step, from, to;
        final StereoLens.Mode mode;
        final float center;
        Image(int bins, int columns, int from, int to, int hop, int group, StereoLens.Mode mode) {
            this.mode = mode;
            this.bins = bins;
            this.columns = columns;
            this.from = from;
            this.to = to;
            this.step = group * hop;
            center = from + (group - 1) * hop * .5f;
            data = new byte[bins * columns * (mode == StereoLens.Mode.LEVEL ? 1 : 2)];
        }
        private Image(Image raw) {
            bins = raw.bins; columns = raw.columns; from = raw.from; to = raw.to;
            step = raw.step; center = raw.center; mode = raw.mode;
            data = raw.data.clone();
        }
        Image preview(SpectralTone tone, BooleanSupplier cancelled) {
            Image image = new Image(this);
            int stride = mode == StereoLens.Mode.LEVEL ? 1 : 2;
            SpectralTone.Bins gains = tone.new Bins((bins - 1) * 2);
            for (int col = 0; col < columns; col++) {
                if (cancelled.getAsBoolean()) return null;
                gains.shade(image.data, col * bins * stride, stride, Math.round(center + col * (float)step));
            }
            return image;
        }
        boolean covers(SpectrumViewRange view, int width, int hop) {
            return view.from >= from && view.to <= to && step == hop * grouping(view, width, hop);
        }
    }
    private final File wav;
    private final int hop;
    private final Spectrum fft;
    private final StereoLens.Mode mode;
    private final LinkedHashMap<Integer, byte[]> tiles = new LinkedHashMap<>(32, .75f, true);
    SpectrumTiles(File wav, int size, SpectrumViewRange.Overlap overlap) {
        this(wav, size, overlap, StereoLens.Mode.LEVEL);
    }
    SpectrumTiles(File wav, int size, SpectrumViewRange.Overlap overlap, StereoLens.Mode mode) {
        this.mode = mode;
        this.wav = wav;
        fft = new Spectrum(size);
        hop = overlap.step(size);
    }
    private static int grouping(SpectrumViewRange view, int width, int hop) {
        return Math.max(1, (int) Math.ceil((view.to - view.from) / (double) (hop * (long)Math.max(1, width))));
    }
    Image read(SpectrumViewRange view, int width, BooleanSupplier cancelled) throws IOException {
        int group = grouping(view, width, hop);
        int first = Math.max(0, view.from / hop / group - 1) * group;
        int last = Math.min((view.total - 1) / hop, ((view.to / hop / group) + 2) * group - 1);
        Image out = new Image(fft.bins, (last - first) / group + 1, first * hop,
            Math.min(view.total, (last + 1) * hop), hop, group, mode);
        int channels = mode == StereoLens.Mode.LEVEL ? 1 : 2;
        int stride = channels * fft.bins;
        byte[] cue = channels == 2 ? new byte[fft.bins] : null;
        double[] mag = new double[fft.bins];
        try (Wave.Reader in = new Wave.Reader(wav); Spectrum.Pair pair = new Spectrum.Pair(in, fft)) {
            for (int index = first / TILE; index <= last / TILE; index++) {
                if (cancelled.getAsBoolean()) return null;
                int start = index * TILE;
                byte[] tile = tiles.get(index);
                if (tile == null) {
                    int count = Math.min(TILE, (view.total - 1) / hop + 1 - start);
                    tile = new byte[count * stride];
                    Spectrum.Pair.Display frames = pair.new Display(start * hop, hop);
                    for (int f = 0; f < count; f++) {
                        if (cancelled.getAsBoolean()) return null;
                        frames.read(mag);
                        if (cue != null) StereoLens.measure(pair,mode,cue);
                        double scale = 1.0 / (32768 * fft.size * .32);
                        for (int k = 0; k < fft.bins; k++) {
                            double db = 20 * Math.log10(Math.max(1e-8, mag[k] * scale));
                            int cell = f * stride + k * channels;
                            if (cue != null) tile[cell+1] = cue[k];
                            tile[cell] = (byte)Math.max(0, Math.min(255, Math.round((db + 85) * 3)));
                        }
                    }
                    tiles.put(index, tile);
                    if (tiles.size() > CACHE_BYTES / (TILE * stride))
                        tiles.remove(tiles.keySet().iterator().next());
                }
                for (int f = Math.max(first, start); f <= Math.min(last, start + TILE - 1); f++) {
                    int src = (f - start) * stride, dst = (f - first) / group * stride;
                    if ((f - first) % group == 0)
                        System.arraycopy(tile, src, out.data, dst, stride);
                    else for (int k = 0; k < stride; k += channels)
                        if ((tile[src + k] & 255) > (out.data[dst + k] & 255)) {
                            out.data[dst + k] = tile[src + k];
                            if (cue != null) out.data[dst+k+1] = tile[src+k+1];
                        }
                }
            }
        }
        return out;
    }
}
