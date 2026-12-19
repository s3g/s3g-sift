package com.s3g.sift;

import android.content.Context;
import android.media.*;
import java.io.*;
import java.nio.*;
import java.util.Arrays;

final class Mic extends Thread {
    interface Done {
        void finished(File saved, String error);
    }
    final File dir;
    private final AudioManager manager;
    private final Done done;
    private final boolean preferRaw;
    private volatile boolean stopping, writeTake;
    volatile boolean ready;
    volatile int frames;
    volatile float peak;
    volatile String input = "Opening built-in mic";
    final int[] marks = Takes.AUTO.clone();

    Mic(Context context, File dir, boolean record, boolean preferRaw, Done done) {
        super("SIFT capture");
        manager = context.getSystemService(AudioManager.class);
        this.dir = dir;
        writeTake = record;
        this.done = done;
        this.preferRaw = preferRaw;
    }

    void record() {
        writeTake = true;
    }
    boolean recording() {
        return writeTake;
    }
    void finish() {
        stopping = true;
    }

    private AudioRecord open() throws IOException {
        AudioDeviceInfo builtIn = null;
        for (AudioDeviceInfo d : manager.getDevices(AudioManager.GET_DEVICES_INPUTS))
            if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                builtIn = d;
                break;
            }
        if (builtIn == null)
            throw new IOException("Built-in microphone unavailable");
        boolean raw = "true".equalsIgnoreCase(
            manager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED));
        int[] sources = raw && preferRaw
            ? new int[] {MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC}
            : new int[] {MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.VOICE_RECOGNITION};
        int[] formats = android.os.Build.VERSION.SDK_INT >= 31
            ? new int[] {AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_16BIT}
            : new int[] {AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_16BIT};
        for (int source : sources) {
            for (int format : formats) {
                int min = AudioRecord.getMinBufferSize(Wave.RATE, AudioFormat.CHANNEL_IN_MONO, format);
                if (min <= 0) continue;
                AudioRecord r = null;
                try {
                    r = new AudioRecord.Builder().setAudioSource(source)
                        .setAudioFormat(new AudioFormat.Builder().setSampleRate(Wave.RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(format).build())
                        .setBufferSizeInBytes(Math.max(min * 2, 2048 * sampleBytes(format))).build();
                    if (r.getState() == AudioRecord.STATE_INITIALIZED && r.setPreferredDevice(builtIn)) {
                        r.startRecording();
                        if (r.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) return r;
                    }
                } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException ignored) {
                    // Try the next encoding on this source.
                }
                if (r != null) r.release();
            }
        }
        throw new IOException("Could not open built-in microphone");
    }

    private static int sampleBytes(int format) {
        if (format == AudioFormat.ENCODING_PCM_24BIT_PACKED) return 3;
        return format == AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2;
    }
    private static String name(int format) {
        switch (format) {
            case AudioFormat.ENCODING_PCM_16BIT: return "16-bit";
            case AudioFormat.ENCODING_PCM_24BIT_PACKED: return "24-bit";
            case AudioFormat.ENCODING_PCM_FLOAT: return "float";
            case AudioFormat.ENCODING_PCM_32BIT: return "32-bit";
            default: return "unknown";
        }
    }
    private static String inputLabel(AudioRecord r) {
        String mic = r.getAudioSource() == MediaRecorder.AudioSource.UNPROCESSED ? "Raw" : "Mic";
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            AudioRecordingConfiguration config = r.getActiveRecordingConfiguration();
            if (config != null) return mic + " · " + name(config.getFormat().getEncoding()) + " device";
        }
        return mic + " · " + name(r.getAudioFormat()) + " stream";
    }

    @Override
    public void run() {
        AudioRecord recorder = null;
        Wave.Writer writer = null;
        File saved = null;
        String error = null;
        try {
            recorder = open();
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
            float[] block = new float[1024], ring = new float[Wave.RATE * 2];
            int format = recorder.getAudioFormat(), width = sampleBytes(format);
            ByteBuffer pcm = ByteBuffer.allocateDirect(block.length * width).order(ByteOrder.nativeOrder());
            int ringPos = 0, buffered = 0, blocks = 0;
            while (!stopping) {
                pcm.clear();
                int bytes = recorder.read(pcm, pcm.capacity(), AudioRecord.READ_BLOCKING);
                if (bytes <= 0 || bytes % width != 0)
                    throw new IOException("Microphone read failed (" + bytes + ")");
                int n = bytes / width;
                for (int i = 0; i < n; i++) {
                    if (format == AudioFormat.ENCODING_PCM_FLOAT) block[i] = pcm.getFloat() * 32768f;
                    else if (width == 3) {
                        int sample = (pcm.get() & 255) | (pcm.get() & 255) << 8 | pcm.get() << 16;
                        block[i] = sample / 256f;
                    } else block[i] = pcm.getShort();
                }
                if (blocks++ % 8 == 0) {
                    AudioDeviceInfo route = recorder.getRoutedDevice();
                    if (route == null || route.getType() != AudioDeviceInfo.TYPE_BUILTIN_MIC)
                        throw new IOException("Built-in mic route unavailable");
                    input = inputLabel(recorder);
                }
                ready = true;
                float level = 0;
                for (int i = 0; i < n; i++)
                    level = Math.max(level, Math.abs(block[i]));
                peak = level;
                if (!writeTake) {
                    for (int i = 0; i < n; i++) {
                        ring[ringPos] = block[i];
                        ringPos = (ringPos + 1) % ring.length;
                    }
                    buffered = Math.min(ring.length, buffered + n);
                    continue;
                }
                if (writer == null) {
                    if (!dir.mkdir())
                        throw new IOException("Could not create take");
                    writer = new Wave.Writer(new File(dir, "capture.part"));
                    if (buffered > 0) {
                        float[] pre = new float[buffered];
                        int offset = (ringPos - buffered + ring.length) % ring.length;
                        for (int i = 0; i < buffered; i++)
                            pre[i] = ring[(offset + i) % ring.length];
                        writer.put(pre, pre.length);
                    }
                }
                writer.put(block, Math.min(n, Wave.MAX_SAMPLES - writer.count));
                frames = writer.count;
                if (frames == Wave.MAX_SAMPLES)
                    break;
            }
        } catch (Exception e) {
            error = e.getMessage();
        } finally {
            if (recorder != null) {
                try {
                    recorder.stop();
                } catch (IllegalStateException ignored) {
                }
                recorder.release();
            }
            if (writer != null) {
                try {
                    writer.close();
                    if (writer.count > 0) {
                        File wav = new File(dir, "take.wav");
                        Takes.move(new File(dir, "capture.part"), wav);
                        saved = dir;
                        synchronized (marks) {
                            int[] ranges = Arrays.copyOf(marks, 4);
                            for (int i = 0; i < 4; i += 2)
                                if (ranges[i] >= 0 && ranges[i + 1] < 0)
                                    ranges[i + 1] = writer.count;
                            Takes.saveMarks(dir, ranges);
                        }
                    }
                } catch (IOException failure) {
                    error = failure.getMessage();
                }
            }
            done.finished(saved, error);
        }
    }
}
