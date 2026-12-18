package com.s3g.sift;

import android.media.*;
import java.io.*;

final class Audition extends Thread {
    interface Done {
        void finished(Audition player, String error);
    }
    final Peel.Live peel;
    private final File file;
    private final SpectralRegion region;
    final int start, end, fftSize;
    private final Done done;
    private volatile boolean cancelled;
    volatile int position;
    volatile int outputPeak;
    volatile String route = "";
    volatile double gain;
    private AudioTrack track;

    Audition(File file, int start, int end, SpectralRegion region, int fftSize, double gain, Done done) {
        this(file,start,end,region,fftSize,gain,null,done);
    }
    Audition(File file, int start, int end, SpectralRegion region, int fftSize, double gain, Peel.Live peel, Done done) {
        super("SIFT audition");
        this.peel = peel;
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
        try (Wave.Selected in = new Wave.Selected(file, start, region, fftSize, peel)) {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
            int channels = in.left.channels;
            int mask = channels == 2 ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
            int buffer = AudioTrack.getMinBufferSize(Wave.RATE, mask, AudioFormat.ENCODING_PCM_16BIT);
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
                                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                                .build())
                            .setBufferSizeInBytes(Math.max(buffer, 4096))
                            .setTransferMode(AudioTrack.MODE_STREAM)
                            .build();
                track.play();
            }
            short[] block = new short[1024 * channels];
            double currentGain = gain;
            for (int pos = start; pos < end && !cancelled;) {
                int count = Math.min(end - pos, 1024);
                int n = in.read(block, count);
                if (n == 0)
                    throw new IOException("Unexpected end of WAV");
                int peak = 0;
                double targetGain = gain;
                double increment = (targetGain - currentGain) / n;
                for (int i = 0; i < n; i++) {
                    currentGain += increment;
                    int edge = Math.min(pos + i - start, end - 1 - pos - i);
                    double envelope = Math.min(1.0, edge / 120.0);
                    for (int c = 0; c < channels; c++) {
                        int s = i * channels + c;
                        block[s] = Wave.monitorSample(block[s], currentGain * envelope);
                        peak = Math.max(peak, Math.abs((int) block[s]));
                    }
                }
                currentGain = targetGain;
                outputPeak = peak;
                for (int fed = 0; fed < n * channels && !cancelled;) {
                    int written = track.write(block, fed, n * channels - fed);
                    if (written <= 0 && !cancelled)
                        throw new IOException("Playback write failed");
                    fed += Math.max(0, written);
                }
                pos += n;
                position = start + track.getPlaybackHeadPosition();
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
                java.util.Arrays.fill(block, (short) 0);
                int pad = (track.getBufferSizeInFrames() - (end - start)) * channels;
                while (pad > 0 && !cancelled) {
                    int n = track.write(block, 0, Math.min(block.length, pad));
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
