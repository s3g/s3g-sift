package com.s3g.sift;

import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class LensPeelTest {
    static void check(boolean ok,String msg) { if (!ok) throw new AssertionError(msg); }
    static byte[] render(File audio, int first, int end, Peel mix) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Wave.export(audio,first,end,null,4096,out,p -> {},mix);
        return out.toByteArray();
    }
    static int pcm(byte[] wav,int i) {
        int j = Wave.HEADER + 2*i;
        return (short)((wav[j]&255) | wav[j+1]<<8);
    }
    static void run(File dir) throws Exception {
        int n = 2*Wave.RATE, size = 4096;
        File wav = new File(dir,"stereo.wav");
        short[] stereo = new short[2*n];
        for (int i=0; i<n; i++) {
            double t = i/(double)Wave.RATE;
            double phase = 2*Math.PI*(350*t+16*t*t);
            stereo[2*i] = (short)(4500*Math.sin(phase) + 2700*Math.sin(2*phase) + 1850*Math.sin(3*phase));
            stereo[2*i+1] = (short)(5100*Math.sin(2*Math.PI*2650*t));
        }
        try (Wave.Writer w = new Wave.Writer(wav,2)) { w.put(stereo,n); }
        SpectrumViewRange view = new SpectrumViewRange(n);
        SpectrumTiles.Image tiles = new SpectrumTiles(wav,size,SpectrumViewRange.Overlap.HALF,
            StereoLens.Mode.BALANCE).read(view,1000,() -> false);
        int col = Math.round((Wave.RATE-tiles.center)/tiles.step);
        int leftBin = Math.round(382f*size/Wave.RATE), rightBin = Math.round(2650f*size/Wave.RATE);
        check((tiles.data[(col*tiles.bins+leftBin)*2+1]&255) < 5,"left spectral color");
        check((tiles.data[(col*tiles.bins+rightBin)*2+1]&255) > 250,"right spectral color");
        StereoLens left = new StereoLens(StereoLens.Mode.BALANCE,0,15);
        SpectralRegion focused = left.focus(wav,size,721,n-249,null);
        check(focused.start>=721 && focused.end<=n-249 &&
            focused.contains(Wave.RATE,SpectralRegion.heightForHz(382)) &&
            !focused.contains(Wave.RATE,SpectralRegion.heightForHz(2650)),"focus geometry and time bounds");
        List<Occurrences.Item> items = Collections.singletonList(new Occurrences.Item(0,n,null,true));
        Peel part = new Peel(items,left,0,-60), rest = new Peel(items,left,-60,0);
        byte[] a = render(wav,0,n,part), b = render(wav,0,n,rest), both = render(wav,0,n,new Peel(items,left,0,0));
        long leftPow=0, rightPow=0;
        for (int i=0; i<n*2; i++) {
            check(Math.abs(pcm(both,i)-stereo[i])<=1,"unity reconstruction");
            check(Math.abs(pcm(a,i)+pcm(b,i)-stereo[i])<=1,"complement reconstruction");
            if (i>size*2 && i<(n-size)*2) {
                long v = pcm(a,i);
                if ((i&1)==0) leftPow+=v*v; else rightPow+=v*v;
            }
        }
        check(leftPow > 10000*rightPow,"left selection rejects simultaneous right tone");
        int from=7181;
        byte[] chunk=render(wav,from,from+5231,part);
        check(Arrays.equals(Arrays.copyOfRange(chunk,Wave.HEADER,chunk.length),
            Arrays.copyOfRange(a,Wave.HEADER+from*4,Wave.HEADER+(from+5231)*4)),"audition seek / export alignment");
        Peel.Live live = new Peel.Live(part);
        try (Wave.Selected preview = new Wave.Selected(wav,0,null,size,live)) {
            short[] block = new short[8192];
            preview.read(block,4096);
            for (int i=0;i<block.length;i++) check(block[i]==pcm(a,i),"preview equals exported match");
            live.mix = rest;
            preview.read(block,4096);
            preview.read(block,4096);
            for (int i=0;i<block.length;i++) check(block[i]==pcm(b,8192*2+i),"live fader change");
        }
        File index = new File(dir,"search.bin");
        Occurrences.ensureIndex(wav,index,size);
        Partials base = Partials.pick(index,size,n,Wave.RATE,SpectralRegion.heightForHz(382),.01f,view,null);
        Partials family = Partials.family(index,base,30);
        int row=Wave.RATE/(size/2);
        boolean h2=false,h3=false;
        for (Partials.Track track:family.tracks) {
            float bin=track.at(row);
            if (bin<0) continue;
            double ratio=bin/base.tracks.get(0).at(row);
            h2 |= Math.abs(ratio-2)<.03;
            h3 |= Math.abs(ratio-3)<.03;
            check(Math.abs(bin-rightBin)>1,"reject unrelated line");
        }
        check(h2 && h3,"drifting second and third harmonics");
        Spectrum f = new Spectrum(size);
        try (Wave.Reader in=new Wave.Reader(wav); Spectrum.Pair pair=new Spectrum.Pair(in,f)) {
            Random rng=new Random(74);
            byte[] cue=new byte[f.bins];
            for(int k=0;k<f.bins;k++) {
                f.re[k]=100*rng.nextGaussian(); f.im[k]=100*rng.nextGaussian();
                pair.second.re[k]=-f.re[k]; pair.second.im[k]=-f.im[k];
            }
            StereoLens.measure(pair,StereoLens.Mode.COHERENCE,cue);
            for(byte c:cue) check((c&255)==255,"anti-phase is coherent");
            for(int k=0;k<f.bins;k++) {
                pair.second.re[k]=100*rng.nextGaussian(); pair.second.im[k]=100*rng.nextGaussian();
            }
            StereoLens.measure(pair,StereoLens.Mode.COHERENCE,cue);
            long sum=0;
            for(byte c:cue) sum+=c&255;
            check(sum<90L*cue.length,"independent stereo spectra");
        }
        System.out.println("PASS stereo bins and selection, coherence, live peel / export, unity and complementary reconstruction, drifting harmonic family");
    }
    public static void main(String[] args) throws Exception {
        File dir=Files.createTempDirectory("sift-lens").toFile();
        try { run(dir); } finally {
            try (java.util.stream.Stream<Path> paths=Files.walk(dir.toPath())) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
