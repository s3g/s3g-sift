package com.s3g.sift;

import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class SpectralToneTest {
    private static void check(boolean test, String message) {
        if (!test) throw new AssertionError(message);
    }
    private static double[] gains(SpectralTone tone, Spectrum.Pair pair, double[] mag, int at) {
        double[] result = new double[mag.length];
        tone.open(pair).compute(mag, at, result);
        return result;
    }
    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("sift-tone").toFile();
        try {
            int n = Wave.RATE, size = 4096;
            float[] stereo = new float[n*2];
            for (int i = 0; i < n; i++) {
                stereo[2*i] = (short)(5800*Math.sin(2*Math.PI*750*i/Wave.RATE));
                stereo[2*i+1] = (short)(-stereo[2*i]/2);
            }
            File wav = new File(dir,"source.wav");
            try (Wave.Writer w = new Wave.Writer(wav,2)) { w.put(stereo,n); }
            SpectralTone tone = new SpectralTone(0,n,n,null);
            for (int fftSize : new int[]{2048,4096,8192}) {
                tone.settings = SpectralTone.Settings.FLAT;
                try (Wave.Selected input = new Wave.Selected(wav,113,null,fftSize,tone)) {
                    float[] block = new float[12000];
                    input.read(block,6000);
                    for (int i = 0; i < block.length; i++)
                        check(Math.abs(block[i] - stereo[226+i]) <= 1,"neutral stereo seek");
                }
            }
            tone.settings = tone.settings.with(SpectralTone.Control.EXPOSURE,-6);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            Wave.exportMixed(wav,0,n,null,size,bytes,p -> {},tone);
            byte[] out = bytes.toByteArray();
            check(out.length == Wave.HEADER+6*n,"duration and channels");
            double gain = Math.pow(10,-6/20.0);
            for (int i = 0; i < stereo.length; i++) {
                float v = Wave.unpack24(out, Wave.HEADER + i*3);
                check(Math.abs(v - stereo[i]*gain) <= 1,"full-frame exposure and stereo phase");
            }
            try (Wave.Reader r = new Wave.Reader(wav); Spectrum.Pair pair = new Spectrum.Pair(r,new Spectrum(size))) {
                double[] mag = new double[pair.first.bins];
                Arrays.fill(mag,.01*32768*size*.32);
                mag[200] *= 10;
                tone.settings = SpectralTone.Settings.FLAT.with(SpectralTone.Control.BRIGHTNESS,8);
                double[] g = gains(tone,pair,mag,n/2);
                check(Math.abs(20*Math.log10(g[256]/g[128])-2)<.001,"tilt per octave");
                tone.settings = SpectralTone.Settings.FLAT.with(SpectralTone.Control.CONTRAST,80);
                g = gains(tone,pair,mag,n/2);
                check(g[200]>1 && g[100]<1,"contrast pivot");
                tone.settings = SpectralTone.Settings.FLAT.with(SpectralTone.Control.SATURATION,65);
                g = gains(tone,pair,mag,n/2);
                check(g[200]>2 && g[201]<1 && Math.abs(g[60]-1)<1e-8,"local spectral peaks");
                tone.bypass=true;
                check(gains(tone,pair,mag,n/2)[200]==1,"bypass");
                SpectralRegion shape = SpectralRegion.box(n/4,SpectralRegion.heightForHz(650),
                    n*3/4,SpectralRegion.heightForHz(900));
                SpectralTone masked = new SpectralTone(shape.start,shape.end,n,shape);
                masked.settings = SpectralTone.Settings.FLAT.with(SpectralTone.Control.EXPOSURE,-12);
                g = gains(masked,pair,mag,n/2);
                check(g[64]<.3 && g[170]==1 && gains(masked,pair,mag,0)[64]==1,"spectral and time mask");
                SpectrumTiles.Image raw = new SpectrumTiles.Image(mag.length,1,n/2,n,size/2,1,StereoLens.Mode.BALANCE);
                Arrays.fill(raw.data,(byte)140);
                SpectrumTiles.Image view = raw.preview(masked,() -> false);
                check((raw.data[128]&255)==140 && (view.data[128]&255)==104 && (view.data[129]&255)==140
                    && (view.data[340]&255)==140,"preview levels, stereo cue, unmodified atlas");
            }
            System.out.println("PASS spectral tone controls, linked stereo, masks, bypass and visual preview");
        } finally { TakeEditor.discard(dir); }
    }
}
