package com.s3g.sift;

import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class PlacementEdgesTest {
    private static void check(boolean yes, String why) { if (!yes) throw new AssertionError(why); }
    private static void write(File f, int channels, float[] pcm) throws Exception {
        try (Wave.Writer w=new Wave.Writer(f,channels)) { w.put(pcm,pcm.length/channels); }
    }
    private static float[] read(File f) throws Exception {
        try (Wave.Reader r=new Wave.Reader(f)) {
            float[] data=new float[r.channels*r.count]; r.interleaved(data,r.count,r.channels); return data;
        }
    }
    private static void paste(File dir) throws Exception {
        File dry=new File(dir,"base.wav"), clip=new File(dir,"clip-band-test.wav"), out=new File(dir,"paste.wav");
        int n=48000;
        float[] stereo=new float[2*n];
        for(int i=0;i<n;i++) {
            stereo[2*i]=(short)Math.round(4000*Math.cos(2*Math.PI*1500*i/Wave.RATE));
            stereo[2*i+1]=(short)-stereo[2*i];
        }
        write(clip,2,stereo); write(dry,1,new float[]{10,20,30,40});
        for(int hz:new int[]{733,-461}) {
            TakeEditor.paste(dry,out,clip,8,hz,true,4096);
            float[] pcm=read(out);
            check(pcm.length==2*(8+n) && pcm[0]==10 && pcm[1]==10 && pcm[14]==0,"gap, duration and stereo promotion");
            double error=0, reference=0;
            for(int i=4096;i<n-4096;i++){
                double expected=4000*Math.cos(2*Math.PI*(1500+hz)*i/Wave.RATE);
                double delta=pcm[(8+i)*2]-expected;
                error+=delta*delta; reference+=expected*expected;
                check(Math.abs(pcm[(8+i)*2]+pcm[(8+i)*2+1])<=1,"linked phase");
            }
            check(error/reference<.0001,"Hz translation "+hz);
        }
        for(int hz:new int[]{-4500,23000}){
            TakeEditor.paste(dry,out,clip,0,hz,false,2048);
            float[] pcm=read(out);
            for(int i=4096;i<n-4096;i++) check(Math.abs(pcm[2*i])<10,"out-of-band reflection "+hz);
        }
        check(Math.abs(ClipboardPlacement.anchor(clip,null,8192)-1500)<7,"time clip energy anchor");
        write(clip,1,new float[]{1,2,3});
        TakeEditor.paste(dry,out,clip,1,0,true,2048);
        check(Arrays.equals(read(out),new float[]{10,21,32,43}),"mix");
        TakeEditor.paste(dry,out,clip,1,0,false,2048);
        check(Arrays.equals(read(out),new float[]{10,1,2,3,20,30,40}),"insert");
        TakeEditor.paste(dry,out,clip,6,0,false,2048);
        check(Arrays.equals(read(out),new float[]{10,20,30,40,0,0,1,2,3}),"insert beyond end");
        ClipboardPlacement target=new ClipboardPlacement(1,3,900,1100,1000,0,true);
        target.place(2,1400);
        check(target.at==2 && target.shiftHz==400,"new position");
        target.place(target.origin,target.anchorHz);
        check(target.at==1 && target.shiftHz==0,"original position");
        check(TakeEditor.pasteLength(Wave.MAX_SAMPLES,0,3,false)>Wave.MAX_SAMPLES,"insert limit");
    }
    private static void edges(File dir) throws Exception {
        File wav=new File(dir,"edges.wav"), out=new File(dir,"result.wav");
        float[] source=new float[160];
        for(int i=0;i<80;i++){ source[2*i]=(short)(1000+17*i); source[2*i+1]=(short)(-3000+19*i); }
        write(wav,2,source);
        for(int[] bounds:new int[][]{{0,50},{12,80},{12,50},{79,80}}){
            TimeEdges e=new TimeEdges(80,bounds[0],bounds[1]); e.render(wav,out);
            check(Arrays.equals(read(out),Arrays.copyOfRange(source,2*e.from,2*e.to)),"sample-exact trim");
        }
        for(boolean trim:new boolean[]{false,true}) for(int[] fades:new int[][]{{8,0},{0,9},{6,7},{1,1},{32,32}}){
            TimeEdges e=new TimeEdges(80,12,44); e.trim=trim; e.fadeIn=fades[0]; e.fadeOut=fades[1]; e.render(wav,out);
            float[] pcm=read(out);
            int first=trim?12:0,last=trim?44:80;
            check(pcm.length==2*(last-first),"edge revision length");
            for(int i=first;i<last;i++) for(int c=0;c<2;c++) {
                double g=1;
                if(i>=12 && i<44){
                    if(i<12+fades[0]) g*= (i-12)/(double)Math.max(1,fades[0]-1);
                    if(i>=44-fades[1]) g*= (43-i)/(double)Math.max(1,fades[1]-1);
                }
                check(pcm[2*(i-first)+c]==Wave.quantize(source[2*i+c]*g),"fade envelope and unchanged surroundings");
            }
        }
        TimeEdges e=new TimeEdges(80,12,44);
        int[] marks={10,20,24,34};
        SpectralRegion[] shapes={null,SpectralRegion.box(24,.1f,34,.3f)};
        e.trimMarks(marks,shapes);
        check(Arrays.equals(marks,new int[]{-1,-1,12,22}) && shapes[1].start==12,"trim learning coordinates");
    }
    public static void main(String[] args) throws Exception {
        Path dir=Files.createTempDirectory("sift-placements-");
        try { paste(dir.toFile()); edges(dir.toFile()); }
        finally { for(File f:dir.toFile().listFiles()) Files.delete(f.toPath()); Files.delete(dir); }
        System.out.println("PASS original / relocated mix and insert, arbitrary Hz shift, stereo, band limits, trim, fades and marks");
    }
}
