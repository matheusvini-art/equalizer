#include <jni.h>
#include <aaudio/AAudio.h>
#include <fluidsynth.h>
#include <algorithm>
#include <array>
#include <mutex>
#include <cstdint>

static std::mutex gLifecycleMutex;
static std::mutex gEventMutex;
static fluid_settings_t* gSettings = nullptr;
static fluid_synth_t* gSynth = nullptr;
static int gSoundFont = FLUID_FAILED;
static int gGeneralSoundFont = FLUID_FAILED;
static int gSampleRate = 48000;
static AAudioStream* gAudioStream = nullptr;

enum EventType : uint8_t { EV_NOTE_ON, EV_NOTE_OFF, EV_CC, EV_PITCH, EV_PROGRAM, EV_TONE, EV_EFFECTS, EV_GAIN };
struct MidiEvent { EventType type; int a, b, c; float x, y; };
static std::array<MidiEvent, 1024> gEvents{};
static size_t gEventHead = 0;
static size_t gEventTail = 0;

static bool enqueue(const MidiEvent& e) {
    std::lock_guard<std::mutex> lock(gEventMutex);
    const size_t next = (gEventHead + 1) % gEvents.size();
    if (next == gEventTail) return false;
    gEvents[gEventHead] = e;
    gEventHead = next;
    return true;
}

static void applyEvent(const MidiEvent& e) {
    if (!gSynth) return;
    switch (e.type) {
        case EV_NOTE_ON: fluid_synth_noteon(gSynth, e.a & 15, e.b & 127, e.c & 127); break;
        case EV_NOTE_OFF: fluid_synth_noteoff(gSynth, e.a & 15, e.b & 127); break;
        case EV_CC: fluid_synth_cc(gSynth, e.a & 15, e.b & 127, e.c & 127); break;
        case EV_PITCH: fluid_synth_pitch_bend(gSynth, e.a & 15, e.b & 16383); break;
        case EV_PROGRAM: {
            static const int programs[] = {0,1,4,5,6,7,11,12,16,17,19,18,24,25,27,48,50,50,52,53,89,96,61,73,65,8};
            int program = e.a;
            int channel = e.b;
            int index = program < 0 || program >= 26 ? 0 : programs[program];
            int sfid = (program == 0 || gGeneralSoundFont == FLUID_FAILED) ? gSoundFont : gGeneralSoundFont;
            if (channel >= 0 && channel < 16) {
                if (channel != 9) fluid_synth_program_select(gSynth, channel, sfid, 0, index);
            } else {
                for (int ch = 0; ch < 16; ++ch) if (ch != 9)
                    fluid_synth_program_select(gSynth, ch, sfid, 0, index);
            }
            break;
        }
        case EV_TONE: {
            int tone = e.a;
            double room = tone == 1 ? 0.18 : (tone == 2 ? 0.34 : 0.25);
            double level = tone == 1 ? 0.18 : (tone == 2 ? 0.38 : 0.28);
            fluid_synth_set_reverb(gSynth, room, 0.28, 85.0, level);
            fluid_synth_set_chorus(gSynth, 3, tone == 1 ? 0.05 : (tone == 2 ? 0.18 : 0.12), 0.25, 8.0, FLUID_CHORUS_MOD_SINE);
            break;
        }
        case EV_EFFECTS: {
            double room = std::clamp((double)e.x, 0.0, 1.0);
            double chorus = std::clamp((double)e.y, 0.0, 1.0);
            fluid_synth_set_reverb(gSynth, 0.15 + room * 0.75, 0.35, 95.0, room * 0.45);
            fluid_synth_set_chorus(gSynth, 3, chorus * 0.28, 0.25, 8.0, FLUID_CHORUS_MOD_SINE);
            break;
        }
        case EV_GAIN: fluid_synth_set_gain(gSynth, std::clamp((double)e.x, 0.0, 1.0)); break;
    }
}

static aaudio_data_callback_result_t audioCallback(
        AAudioStream*, void* userData, void* audioData, int32_t numFrames) {
    auto* synth = static_cast<fluid_synth_t*>(userData);
    if (!synth || !audioData || numFrames <= 0) return AAUDIO_CALLBACK_RESULT_CONTINUE;

    // Never wait for UI/MIDI threads on the real-time audio callback.
    if (gEventMutex.try_lock()) {
        while (gEventTail != gEventHead) {
            MidiEvent event = gEvents[gEventTail];
            gEventTail = (gEventTail + 1) % gEvents.size();
            applyEvent(event);
        }
        gEventMutex.unlock();
    }

    auto* samples = static_cast<int16_t*>(audioData);
    fluid_synth_write_s16(synth, numFrames, samples, 0, 2, samples, 1, 2);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void stopAudioLocked() {
    if (gAudioStream) {
        AAudioStream_requestStop(gAudioStream);
        AAudioStream_close(gAudioStream);
        gAudioStream = nullptr;
    }
}

static void shutdownLocked() {
    stopAudioLocked();
    if (gSynth) {
        if (gGeneralSoundFont != FLUID_FAILED) fluid_synth_sfunload(gSynth, gGeneralSoundFont, 1);
        if (gSoundFont != FLUID_FAILED) fluid_synth_sfunload(gSynth, gSoundFont, 1);
        delete_fluid_synth(gSynth);
        gSynth = nullptr;
    }
    if (gSettings) { delete_fluid_settings(gSettings); gSettings = nullptr; }
    gSoundFont = FLUID_FAILED;
    gGeneralSoundFont = FLUID_FAILED;
    std::lock_guard<std::mutex> eventsLock(gEventMutex);
    gEventHead = gEventTail = 0;
}

extern "C" {
JNIEXPORT jboolean JNICALL Java_com_keysworship_NativeSynth_nativeInit(JNIEnv*, jclass, jint sampleRate) {
    std::lock_guard<std::mutex> lock(gLifecycleMutex);
    if (gSynth) return JNI_TRUE;
    shutdownLocked();
    gSettings = new_fluid_settings();
    if (!gSettings) return JNI_FALSE;
    gSampleRate = (sampleRate >= 44100 && sampleRate <= 96000) ? sampleRate : 48000;
    fluid_settings_setnum(gSettings, "synth.sample-rate", (double)gSampleRate);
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
    if (!file) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(gLifecycleMutex);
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
    if (!file) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(gLifecycleMutex);
    if (!gSynth) { env->ReleaseStringUTFChars(path, file); return JNI_FALSE; }
    int id = fluid_synth_sfload(gSynth, file, 0);
    env->ReleaseStringUTFChars(path, file);
    if (id == FLUID_FAILED) return JNI_FALSE;
    gGeneralSoundFont = id;
    fluid_synth_program_select(gSynth, 9, gGeneralSoundFont, 128, 0);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL Java_com_keysworship_NativeSynth_nativeStartAudio(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(gLifecycleMutex);
    if (!gSynth) return JNI_FALSE;
    if (gAudioStream) return JNI_TRUE;

    auto openStream = [](aaudio_sharing_mode_t sharing, AAudioStream** stream) -> aaudio_result_t {
        AAudioStreamBuilder* builder = nullptr;
        aaudio_result_t result = AAudio_createStreamBuilder(&builder);
        if (result != AAUDIO_OK || !builder) return result;
        AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
        AAudioStreamBuilder_setSharingMode(builder, sharing);
        AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
        AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
        AAudioStreamBuilder_setChannelCount(builder, 2);
        AAudioStreamBuilder_setSampleRate(builder, gSampleRate);
        AAudioStreamBuilder_setDataCallback(builder, audioCallback, gSynth);
        result = AAudioStreamBuilder_openStream(builder, stream);
        AAudioStreamBuilder_delete(builder);
        return result;
    };

    aaudio_result_t result = openStream(AAUDIO_SHARING_MODE_EXCLUSIVE, &gAudioStream);
    if (result != AAUDIO_OK || !gAudioStream) {
        gAudioStream = nullptr;
        result = openStream(AAUDIO_SHARING_MODE_SHARED, &gAudioStream);
    }
    if (result != AAUDIO_OK || !gAudioStream) {
        gAudioStream = nullptr;
        return JNI_FALSE;
    }

    int32_t burst = AAudioStream_getFramesPerBurst(gAudioStream);
    if (burst > 0) AAudioStream_setBufferSizeInFrames(gAudioStream, burst * 2);
    result = AAudioStream_requestStart(gAudioStream);
    if (result != AAUDIO_OK) {
        stopAudioLocked();
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeStopAudio(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(gLifecycleMutex);
    stopAudioLocked();
}

JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeNoteOn(JNIEnv*, jclass, jint ch, jint note, jint velocity) {
    enqueue({EV_NOTE_ON, ch, note, velocity, 0.f, 0.f});
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeNoteOff(JNIEnv*, jclass, jint ch, jint note) {
    enqueue({EV_NOTE_OFF, ch, note, 0, 0.f, 0.f});
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeCC(JNIEnv*, jclass, jint ch, jint cc, jint value) {
    enqueue({EV_CC, ch, cc, value, 0.f, 0.f});
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativePitchBend(JNIEnv*, jclass, jint ch, jint value) {
    enqueue({EV_PITCH, ch, value, 0, 0.f, 0.f});
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeGain(JNIEnv*, jclass, jfloat value) {
    enqueue({EV_GAIN, 0, 0, 0, value, 0.f});
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeTone(JNIEnv*, jclass, jint tone) {
    enqueue({EV_TONE, tone, 0, 0, 0.f, 0.f});
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeProgram(JNIEnv*, jclass, jint program, jint channel) {
    enqueue({EV_PROGRAM, program, channel, 0, 0.f, 0.f});
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeEffects(JNIEnv*, jclass, jfloat room, jfloat chorus) {
    enqueue({EV_EFFECTS, 0, 0, 0, room, chorus});
}
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeShutdown(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(gLifecycleMutex);
    shutdownLocked();
}
}
