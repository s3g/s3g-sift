package com.s3g.sift;

import java.io.*;

/** Linked FFT gain processing shared by audition and offline rendering. */
final class SpectralStream implements Closeable {
    private final Spectrum.Pair pair;
    private final Spectrum fft;
    interface Gains {
        void compute(double[] magnitudes, int center, double[] gains);
    }
    interface Source {
        Gains open(Spectrum.Pair pair);
    }
    private final Gains filter;
    private final double[] mag, weights;
    private final double[][] tail;
    private final float[] block;
    private int center, offset;
    SpectralStream(Wave.Reader reader, int from, int size, Source source) throws IOException {
        fft = new Spectrum(size);
        pair = new Spectrum.Pair(reader, fft);
        mag = new double[fft.bins];
        weights = new double[fft.bins];
        filter = source.open(pair);
        tail = new double[pair.channels][fft.hop];
        block = new float[fft.hop * pair.channels];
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
        filter.compute(mag, center, weights);
        for (int ch=0; ch<pair.channels; ch++) {
            Spectrum transform = ch == 0 ? fft : pair.second;
            for (int k=0; k<fft.size; k++) {
                double gain = weights[Math.min(k,fft.size-k)];
                transform.re[k] *= gain;
                transform.im[k] *= gain;
            }
            transform.transform(transform.re,transform.im,true);
            for (int i=0; i<fft.hop; i++) {
                double value = tail[ch][i] + transform.re[i]*fft.window[i];
                block[i*pair.channels+ch] = Wave.quantize(value);
                tail[ch][i] = transform.re[i+fft.hop] * fft.window[i+fft.hop];
            }
        }
        center += fft.hop;
        offset = 0;
    }
    int read(float[] dest, int count) throws IOException {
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
