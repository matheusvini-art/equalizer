package com.keysworship;

import android.content.Context;
import android.media.AudioManager;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

final class NativeSynth {
    static { System.loadLibrary("keysynth"); }

    private volatile boolean ready;

    boolean initialize(Context context) {
        try {
            AudioManager audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            int outputRate = 48000;
            if (audioManager != null) {
                try {
                    String property = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
                    if (property != null) outputRate = Integer.parseInt(property);
                } catch (Exception ignored) {}
            }
            if (!nativeInit(outputRate)) return false;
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
            boolean audioStarted = loaded && nativeStartAudio();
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

    private void closeAudioOutput() {
        try { nativeStopAudio(); } catch (Throwable ignored) {}
    }

    void noteOn(int channel, int note, int velocity) { if (ready) nativeNoteOn(channel, note, velocity); }
    void noteOff(int channel, int note) { if (ready) nativeNoteOff(channel, note); }
    void controlChange(int channel, int cc, int value) { if (ready) nativeCC(channel, cc, value); }
    void pitchBend(int channel, int value) { if (ready) nativePitchBend(channel, value); }
    void setMidiProgram(int channel, int program) {
        if (ready && channel >= 0 && channel < 16 && channel != 9)
            nativeMidiProgram(channel, Math.max(0, Math.min(127, program)));
    }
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

    private static native boolean nativeInit(int outputSampleRate);
    private static native boolean nativeLoadSoundFont(String path);
    private static native boolean nativeLoadGeneralSoundFont(String path);
    private static native boolean nativeStartAudio();
    private static native void nativeStopAudio();
    private static native void nativeNoteOn(int channel, int note, int velocity);
    private static native void nativeNoteOff(int channel, int note);
    private static native void nativeCC(int channel, int controller, int value);
    private static native void nativePitchBend(int channel, int value);
    private static native void nativeMidiProgram(int channel, int program);
    private static native void nativeGain(float value);
    private static native void nativeTone(int tone);
    private static native void nativeProgram(int program, int channel);
    private static native void nativeEffects(float room, float chorus);
    private static native void nativeShutdown();
}
