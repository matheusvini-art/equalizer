#include <jni.h>
#include <mutex>
#include <fluidsynth.h>

static std::mutex gMutex;
static fluid_settings_t* gSettings = nullptr;
static fluid_synth_t* gSynth = nullptr;
static int gSoundFont = FLUID_FAILED;
static int gGeneralSoundFont = FLUID_FAILED;

static void shutdownLocked() {
    if (gSynth) {
        if (gGeneralSoundFont != FLUID_FAILED) fluid_synth_sfunload(gSynth, gGeneralSoundFont, 1);
        if (gSoundFont != FLUID_FAILED) fluid_synth_sfunload(gSynth, gSoundFont, 1);
        delete_fluid_synth(gSynth); gSynth = nullptr;
    }
    if (gSettings) { delete_fluid_settings(gSettings); gSettings = nullptr; }
    gSoundFont = FLUID_FAILED;
    gGeneralSoundFont = FLUID_FAILED;
}

extern "C" {
JNIEXPORT jboolean JNICALL Java_com_keysworship_NativeSynth_nativeInit(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(gMutex);
    if (gSynth) return JNI_TRUE;
    shutdownLocked();
    gSettings = new_fluid_settings();
    if (!gSettings) return JNI_FALSE;
    fluid_settings_setnum(gSettings, "synth.sample-rate", 44100.0);
    fluid_settings_setnum(gSettings, "synth.gain", 0.75);
    fluid_settings_setint(gSettings, "synth.polyphony", 128);
    fluid_settings_setint(gSettings, "synth.cpu-cores", 2);
    gSynth = new_fluid_synth(gSettings);
    if (!gSynth) { shutdownLocked(); return JNI_FALSE; }
    fluid_synth_set_reverb(gSynth, 0.25, 0.25, 80.0, 0.28);
    fluid_synth_set_chorus(gSynth, 3, 0.12, 0.25, 8.0, FLUID_CHORUS_MOD_SINE);
    return JNI_TRUE;
}
JNIEXPORT jboolean JNICALL Java_com_keysworship_NativeSynth_nativeLoadSoundFont(JNIEnv* env, jclass, jstring path) {
    if (!path) return JNI_FALSE;
    const char* file = env->GetStringUTFChars(path, nullptr);
    std::lock_guard<std::mutex> lock(gMutex);
    if (!gSynth) { env->ReleaseStringUTFChars(path, file); return JNI_FALSE; }
    int id = fluid_synth_sfload(gSynth, file, 1);
    env->ReleaseStringUTFChars(path, file);
    if (id == FLUID_FAILED) return JNI_FALSE;
    gSoundFont = id;
    for (int ch = 0; ch < 16; ++ch) fluid_synth_program_change(gSynth, ch, 0);
    return JNI_TRUE;
}
JNIEXPORT jboolean JNICALL Java_com_keysworship_NativeSynth_nativeLoadGeneralSoundFont(JNIEnv* env, jclass, jstring path) {
    if (!path) return JNI_FALSE;
    const char* file = env->GetStringUTFChars(path, nullptr);
    std::lock_guard<std::mutex> lock(gMutex);
    if (!gSynth) { env->ReleaseStringUTFChars(path, file); return JNI_FALSE; }
    int id = fluid_synth_sfload(gSynth, file, 0);
    env->ReleaseStringUTFChars(path, file);
    if (id == FLUID_FAILED) return JNI_FALSE;
    gGeneralSoundFont = id;
    fluid_synth_program_select(gSynth, 9, gGeneralSoundFont, 128, 0);
    return JNI_TRUE;
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeRender(JNIEnv* env, jclass, jshortArray output, jint frames) {
    if (!output || frames <= 0) return;
    jshort* samples = env->GetShortArrayElements(output, nullptr);
    if (!samples) return;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        if (gSynth) {
            fluid_synth_write_s16(gSynth, frames, samples, 0, 2, samples, 1, 2);
        } else {
            for (int i = 0; i < frames * 2; ++i) samples[i] = 0;
        }
    }
    env->ReleaseShortArrayElements(output, samples, 0);
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeNoteOn(JNIEnv*, jclass, jint ch, jint note, jint velocity) {
    std::lock_guard<std::mutex> lock(gMutex); if (gSynth) fluid_synth_noteon(gSynth, ch & 15, note & 127, velocity & 127);
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeNoteOff(JNIEnv*, jclass, jint ch, jint note) {
    std::lock_guard<std::mutex> lock(gMutex); if (gSynth) fluid_synth_noteoff(gSynth, ch & 15, note & 127);
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeCC(JNIEnv*, jclass, jint ch, jint cc, jint value) {
    std::lock_guard<std::mutex> lock(gMutex); if (gSynth) fluid_synth_cc(gSynth, ch & 15, cc & 127, value & 127);
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativePitchBend(JNIEnv*, jclass, jint ch, jint value) {
    std::lock_guard<std::mutex> lock(gMutex); if (gSynth) fluid_synth_pitch_bend(gSynth, ch & 15, value & 16383);
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeGain(JNIEnv*, jclass, jfloat value) {
    std::lock_guard<std::mutex> lock(gMutex); if (gSynth) fluid_synth_set_gain(gSynth, value);
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeProgram(JNIEnv*, jclass, jint program, jint channel) {
    std::lock_guard<std::mutex> lock(gMutex);
    if (!gSynth) return;
    static const int programs[] = {0,1,4,5,6,7,11,12,16,17,19,18,24,25,27,48,50,50,52,53,89,96,61,73,65,8};
    int index = program < 0 || program >= 26 ? 0 : programs[program];
    int sfid = (program == 0 || gGeneralSoundFont == FLUID_FAILED) ? gSoundFont : gGeneralSoundFont;
    if (channel >= 0 && channel < 16) {
        if (channel != 9) fluid_synth_program_select(gSynth, channel, sfid, 0, index);
    } else {
        for (int ch = 0; ch < 16; ++ch) if (ch != 9)
            fluid_synth_program_select(gSynth, ch, sfid, 0, index);
    }
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeTone(JNIEnv*, jclass, jint tone) {
    std::lock_guard<std::mutex> lock(gMutex);
    if (!gSynth) return;
    double room = tone == 1 ? 0.18 : (tone == 2 ? 0.34 : 0.25);
    double level = tone == 1 ? 0.18 : (tone == 2 ? 0.38 : 0.28);
    fluid_synth_set_reverb(gSynth, room, 0.28, 85.0, level);
    fluid_synth_set_chorus(gSynth, 3, tone == 1 ? 0.05 : (tone == 2 ? 0.18 : 0.12), 0.25, 8.0, FLUID_CHORUS_MOD_SINE);
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeEffects(JNIEnv*, jclass, jfloat room, jfloat chorus) {
    std::lock_guard<std::mutex> lock(gMutex);
    if (!gSynth) return;
    double r = room < 0 ? 0 : (room > 1 ? 1 : room);
    double ch = chorus < 0 ? 0 : (chorus > 1 ? 1 : chorus);
    fluid_synth_set_reverb(gSynth, 0.15 + r * 0.75, 0.35, 95.0, r * 0.45);
    fluid_synth_set_chorus(gSynth, 3, ch * 0.28, 0.25, 8.0, FLUID_CHORUS_MOD_SINE);
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeShutdown(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(gMutex); shutdownLocked();
}
}
