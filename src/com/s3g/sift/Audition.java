package com.s3g.sift;

import android.media.*;
import java.io.*;

final class Audition extends Thread {
    interface Done {
        void finished(Audition player, String error);
    }
    final SpectralStream.Source mix;
    private final File file;
    private final TimeEdges edges;
    private final StereoField field;
    private final SpectralRegion region;
    final int start, end, fftSize;
    private final Done done;
    private volatile boolean cancelled;
    volatile int position;
    volatile float outputPeak;
    volatile String route = "";
    volatile double gain;
    private AudioTrack track;
    // Used only for plain, pre-rendered composition previews. The WAV spans one loop.
    boolean repeatPreview;

    Audition(File file, int start, int end, SpectralRegion region, int fftSize, double gain, Done done) {
        this(file,start,end,region,fftSize,gain,null,done);
    }
    Audition(File file, int start, int end, SpectralRegion region, int fftSize, double gain, SpectralStream.Source mix, Done done) {
        this(file, start, end, region, fftSize, gain, mix, null, done);
    }
    Audition(File file, int start, int end, SpectralRegion region, int fftSize, double gain,
        SpectralStream.Source mix, TimeEdges edges, Done done) {
        this(file, start, end, region, fftSize, gain, mix, edges, null, done);
    }
    Audition(File file, int start, int end, SpectralRegion region, int fftSize, double gain,
        SpectralStream.Source mix, TimeEdges edges, StereoField field, Done done) {
        super("SIFT audition");
        this.field = field;
        this.edges = edges == null ? null : edges.snapshot();
        this.mix = mix;
        this.file = file;
        this.region = region;
        this.fftSize = fftSize;
        this.start = start;
        this.end = end;
        this.done = done;
        this.gain = gain;
        position = start;
    }
    synchronized void halt() {
        cancelled = true;
        if (track != null && track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
            track.pause();
            track.flush();
        }
    }
    @Override
    public void run() {
        String error = null;
        try (Wave.Selected in = new Wave.Selected(file, start, region, fftSize, mix)) {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
            StereoField.Stream stereo = field == null ? null : field.new Stream(in.left, start);
            int channels = stereo == null ? in.left.channels : 2;
            int mask = channels == 2 ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
            int buffer = AudioTrack.getMinBufferSize(Wave.RATE, mask, AudioFormat.ENCODING_PCM_FLOAT);
            synchronized (this) {
                if (cancelled)
                    return;
                track = new AudioTrack.Builder()
                            .setAudioAttributes(new AudioAttributes.Builder()
                                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                                    .build())
                            .setAudioFormat(new AudioFormat.Builder()
                                                .setSampleRate(Wave.RATE)
                                                .setChannelMask(mask)
                                                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                                                .build())
                            .setBufferSizeInBytes(Math.max(buffer, 4096))
                            .setTransferMode(AudioTrack.MODE_STREAM)
                            .build();
                track.play();
            }
            float[] block = new float[1024 * channels];
            double currentGain = gain;
            for (int pos = start; pos < end && !cancelled;) {
                int count = Math.min(end - pos, 1024);
                int n = stereo == null ? in.read(block, count) : stereo.read(block, count);
                if (n == 0)
                    throw new IOException("Unexpected end of WAV");
                float peak = 0;
                double targetGain = gain;
                double increment = (targetGain - currentGain) / n;
                for (int i = 0; i < n; i++) {
                    currentGain += increment;
                    int edge = Math.min(pos + i - (repeatPreview ? 0 : start), end - 1 - pos - i);
                    double envelope = Math.min(1.0, edge / 120.0);
                    if (edges != null) envelope *= edges.gain(pos + i);
                    for (int c = 0; c < channels; c++) {
                        int s = i * channels + c;
                        block[s] = Wave.monitorSample(block[s], currentGain * envelope);
                        peak = Math.max(peak, Math.abs(block[s]));
                        block[s] /= 32768f;
                    }
                }
                currentGain = targetGain;
                outputPeak = peak;
                for (int fed = 0; fed < n * channels && !cancelled;) {
                    int written = track.write(block, fed, n * channels - fed, AudioTrack.WRITE_BLOCKING);
                    if (written <= 0 && !cancelled)
                        throw new IOException("Playback write failed");
                    fed += Math.max(0, written);
                }
                pos += n;
                if (repeatPreview && pos == end && !cancelled) {
                    in.left.seek(0);
                    pos = 0;
                }
                long played = Integer.toUnsignedLong(track.getPlaybackHeadPosition()) + start;
                position = repeatPreview ? (int) (played % end) : (int) played;
                if (route.isEmpty()) {
                    AudioDeviceInfo output = track.getRoutedDevice();
                    if (output != null) {
                        switch (output.getType()) {
                            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                                route = "Wired jack";
                                break;
                            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER:
                                route = "Speaker";
                                break;
                            default:
                                route = output.getProductName().toString();
                        }
                    }
                }
            }
            // A short excerpt may end before the streaming track's start threshold.
            // Supply silence to start the device, then finish at the last source frame.
            if (!cancelled && end - start < track.getBufferSizeInFrames()) {
                java.util.Arrays.fill(block, 0f);
                int pad = (track.getBufferSizeInFrames() - (end - start)) * channels;
                while (pad > 0 && !cancelled) {
                    int n = track.write(block, 0, Math.min(block.length, pad), AudioTrack.WRITE_BLOCKING);
                    if (n <= 0 && !cancelled)
                        throw new IOException("Playback did not start");
                    pad -= Math.max(0, n);
                }
            }
            while (!cancelled && position < end) {
                Thread.sleep(8);
                position = start + track.getPlaybackHeadPosition();
            }
        } catch (Exception e) {
            if (!cancelled)
                error = e.getMessage();
        } finally {
            synchronized (this) {
                if (track != null) {
                    track.release();
                    track = null;
                }
            }
            done.finished(this, error);
        }
    }
}
