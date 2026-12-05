package com.keysworship;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Process;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

final class NativeSynth {
    private static final int SAMPLE_RATE = 44100;
    private static final int FRAMES_PER_BLOCK = 256;
    static { System.loadLibrary("keysynth"); }

    private volatile boolean ready;
    private volatile boolean audioRunning;
    private boolean nativeAudioActive;
    private AudioTrack audioTrack;
    private Thread audioThread;
    private final short[] audioBuffer = new short[FRAMES_PER_BLOCK * 2];

    boolean initialize(Context context) {
        try {
            if (!nativeInit()) return false;
            File sf = new File(context.getFilesDir(), "KawaiStereoGrand.sf3");
            if (!sf.exists() || sf.length() < 100000) {
                try (InputStream in = context.getAssets().open("KawaiStereoGrand.sf3");
                     FileOutputStream out = new FileOutputStream(sf)) {
                    byte[] buffer = new byte[16384];
                    int n;
                    while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                }
            }
            boolean loaded = nativeLoadSoundFont(sf.getAbsolutePath());
            if (loaded) {
                File gm = new File(context.getFilesDir(), "GeneralUser-GS.sf2");
                if (!gm.exists() || gm.length() < 10000000) {
                    try (InputStream in = context.getAssets().open("GeneralUser-GS.sf2");
                         FileOutputStream out = new FileOutputStream(gm)) {
                        byte[] buffer = new byte[32768];
                        int n;
                        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                    }
                }
                loaded = nativeLoadGeneralSoundFont(gm.getAbsolutePath());
            }
            boolean audioStarted = false;
            if (loaded) {
                if (Build.VERSION.SDK_INT >= 26) {
                    nativeAudioActive = nativeStartAudio();
                    audioStarted = nativeAudioActive;
                } else {
                    audioStarted = startLegacyAudioOutput();
                }
            }
            if (!loaded || !audioStarted) {
                closeAudioOutput();
                nativeShutdown();
                return false;
            }
            ready = true;
            return true;
        } catch (Throwable error) {
            closeAudioOutput();
            try { nativeShutdown(); } catch (Throwable ignored) {}
            ready = false;
            return false;
        }
    }

    private boolean startLegacyAudioOutput() {
        int min = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) return false;
        int bufferBytes = Math.max(min, FRAMES_PER_BLOCK * 2 * 4);
        AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
        AudioFormat format = new AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build();
        audioTrack = new AudioTrack(attributes, format, bufferBytes,
                AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
        if (audioTrack.getState() != AudioTrack.STATE_INITIALIZED) {
            audioTrack.release();
            audioTrack = null;
            return false;
        }
        audioTrack.play();
        audioRunning = true;
        audioThread = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            while (audioRunning) {
                nativeRender(audioBuffer, FRAMES_PER_BLOCK);
                int written = audioTrack.write(audioBuffer, 0, audioBuffer.length,
                        AudioTrack.WRITE_BLOCKING);
                if (written < 0) {
                    audioRunning = false;
                    break;
                }
            }
        }, "KeysWorship-PCM-Legacy");
        audioThread.start();
        return true;
    }

    private void closeAudioOutput() {
        audioRunning = false;
        if (audioThread != null) {
            try { audioThread.join(500); } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            audioThread = null;
        }
        if (audioTrack != null) {
            try { audioTrack.pause(); audioTrack.flush(); } catch (Throwable ignored) {}
            audioTrack.release();
            audioTrack = null;
        }
        if (nativeAudioActive) {
            try { nativeStopAudio(); } catch (Throwable ignored) {}
            nativeAudioActive = false;
        }
    }

    void noteOn(int channel, int note, int velocity) { if (ready) nativeNoteOn(channel, note, velocity); }
    void noteOff(int channel, int note) { if (ready) nativeNoteOff(channel, note); }
    void controlChange(int channel, int cc, int value) { if (ready) nativeCC(channel, cc, value); }
    void pitchBend(int channel, int value) { if (ready) nativePitchBend(channel, value); }
    void setVolume(float value) {
        if (ready) {
            int level = Math.round(Math.max(0f, Math.min(1f, value)) * 127f);
            for (int ch = 0; ch < 16; ch++) if (ch != 9) nativeCC(ch, 7, level);
        }
    }
    void setTone(int tone) { if (ready) { nativeProgram(tone, -1); nativeTone(tone); } }
    void setChannelTone(int channel, int tone) { if (ready) nativeProgram(tone, channel); }
    void setEffects(float room, float chorus) { if (ready) nativeEffects(room, chorus); }
    void setSustain(boolean enabled) {
        for (int ch = 0; ch < 16; ch++) if (ch != 9)
            controlChange(ch, 64, enabled ? 127 : 0);
    }
    void close() {
        ready = false;
        closeAudioOutput();
        nativeShutdown();
    }

    private static native boolean nativeInit();
    private static native boolean nativeLoadSoundFont(String path);
    private static native boolean nativeLoadGeneralSoundFont(String path);
    private static native boolean nativeStartAudio();
    private static native void nativeStopAudio();
    private static native void nativeRender(short[] output, int frames);
    private static native void nativeNoteOn(int channel, int note, int velocity);
    private static native void nativeNoteOff(int channel, int note);
    private static native void nativeCC(int channel, int controller, int value);
    private static native void nativePitchBend(int channel, int value);
    private static native void nativeGain(float value);
    private static native void nativeTone(int tone);
    private static native void nativeProgram(int program, int channel);
    private static native void nativeEffects(float room, float chorus);
    private static native void nativeShutdown();
}
