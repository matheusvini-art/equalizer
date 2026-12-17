#include <jni.h>
#include <aaudio/AAudio.h>
#include <fluidsynth.h>
#include <algorithm>
#include <array>
#include <mutex>
#include <atomic>
#include <cstdint>
#include <android/log.h>

static std::mutex gLifecycleMutex;
static fluid_settings_t* gSettings = nullptr;
static fluid_synth_t* gSynth = nullptr;
static int gSoundFont = FLUID_FAILED;
static int gGeneralSoundFont = FLUID_FAILED;
static int gSampleRate = 48000;
static AAudioStream* gAudioStream = nullptr;
#define AUDIO_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "KeysWorshipAudio", __VA_ARGS__)
#define AUDIO_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "KeysWorshipAudio", __VA_ARGS__)

enum EventType : uint8_t { EV_NOTE_ON, EV_NOTE_OFF, EV_CC, EV_PITCH, EV_PROGRAM, EV_MIDI_PROGRAM, EV_TONE, EV_EFFECTS, EV_GAIN };
struct MidiEvent { EventType type; int a, b, c; float x, y; };
// Bounded lock-free MPMC queue: MIDI/UI producers never make the audio callback wait.
static constexpr size_t EVENT_QUEUE_SIZE = 1024;
struct EventCell {
    std::atomic<size_t> sequence{0};
    MidiEvent event{};
};
static std::array<EventCell, EVENT_QUEUE_SIZE> gEventQueue{};
static std::atomic<size_t> gEnqueuePos{0};
static std::atomic<size_t> gDequeuePos{0};

static void resetEventQueue() {
    gEnqueuePos.store(0, std::memory_order_relaxed);
    gDequeuePos.store(0, std::memory_order_relaxed);
    for (size_t i = 0; i < EVENT_QUEUE_SIZE; ++i)
        gEventQueue[i].sequence.store(i, std::memory_order_relaxed);
}

static bool enqueue(const MidiEvent& event) {
    EventCell* cell;
    size_t pos = gEnqueuePos.load(std::memory_order_relaxed);
    for (;;) {
        cell = &gEventQueue[pos % EVENT_QUEUE_SIZE];
        const size_t seq = cell->sequence.load(std::memory_order_acquire);
        const intptr_t diff = static_cast<intptr_t>(seq) - static_cast<intptr_t>(pos);
        if (diff == 0) {
            if (gEnqueuePos.compare_exchange_weak(pos, pos + 1,
                    std::memory_order_relaxed)) break;
        } else if (diff < 0) {
            return false; // queue full; never block the MIDI producer
        } else {
            pos = gEnqueuePos.load(std::memory_order_relaxed);
        }
    }
    cell->event = event;
    cell->sequence.store(pos + 1, std::memory_order_release);
    return true;
}

static bool dequeue(MidiEvent& event) {
    EventCell* cell;
    size_t pos = gDequeuePos.load(std::memory_order_relaxed);
    for (;;) {
        cell = &gEventQueue[pos % EVENT_QUEUE_SIZE];
        const size_t seq = cell->sequence.load(std::memory_order_acquire);
        const intptr_t diff = static_cast<intptr_t>(seq) - static_cast<intptr_t>(pos + 1);
        if (diff == 0) {
            if (gDequeuePos.compare_exchange_weak(pos, pos + 1,
                    std::memory_order_relaxed)) break;
        } else if (diff < 0) {
            return false; // queue empty
        } else {
            pos = gDequeuePos.load(std::memory_order_relaxed);
        }
    }
    event = cell->event;
    cell->sequence.store(pos + EVENT_QUEUE_SIZE, std::memory_order_release);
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
        case EV_MIDI_PROGRAM:
            if (e.a != 9 && gGeneralSoundFont != FLUID_FAILED)
                fluid_synth_program_select(gSynth, e.a & 15, gGeneralSoundFont, 0, e.b & 127);
            break;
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

    // Render short slices and poll the lock-free MIDI queue between them.
    // This avoids waiting for an entire hardware burst before applying a note.
    // No locks, allocations, logging, or UI work occur on this realtime thread.
    constexpr int32_t MIDI_SLICE_FRAMES = 32;
    auto* samples = static_cast<int16_t*>(audioData);
    int32_t rendered = 0;
    while (rendered < numFrames) {
        MidiEvent event;
        while (dequeue(event)) applyEvent(event);

        const int32_t slice = std::min(MIDI_SLICE_FRAMES, numFrames - rendered);
        int16_t* sliceSamples = samples + (rendered * 2);
        fluid_synth_write_s16(synth, slice, sliceSamples, 0, 2,
                              sliceSamples, 1, 2);
        rendered += slice;
    }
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
    resetEventQueue();
}

extern "C" {
JNIEXPORT jboolean JNICALL Java_com_keysworship_NativeSynth_nativeInit(JNIEnv*, jclass, jint sampleRate) {
    std::lock_guard<std::mutex> lock(gLifecycleMutex);
    if (gSynth) return JNI_TRUE;
    shutdownLocked();
    resetEventQueue();
    gSettings = new_fluid_settings();
    if (!gSettings) return JNI_FALSE;
    gSampleRate = (sampleRate >= 44100 && sampleRate <= 96000) ? sampleRate : 48000;
    fluid_settings_setnum(gSettings, "synth.sample-rate", (double)gSampleRate);
    fluid_settings_setnum(gSettings, "synth.gain", 0.75);
    fluid_settings_setint(gSettings, "synth.polyphony", 64);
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

    // Use the rate actually negotiated by Android. Rejecting a valid stream merely
    // because it differs from AudioManager's preferred rate forced the app onto
    // the much slower Java fallback engine on some devices.
    const int32_t actualRate = AAudioStream_getSampleRate(gAudioStream);
    const int32_t burst = AAudioStream_getFramesPerBurst(gAudioStream);
    const aaudio_sharing_mode_t actualSharing = AAudioStream_getSharingMode(gAudioStream);
    if (actualRate <= 0 || burst <= 0) {
        AUDIO_LOGE("Invalid audio stream: rate=%d burst=%d", actualRate, burst);
        stopAudioLocked();
        return JNI_FALSE;
    }
    if (actualRate != gSampleRate) {
        fluid_synth_set_sample_rate(gSynth, (float)actualRate);
        gSampleRate = actualRate;
    }

    // Start at one hardware burst for live MIDI response. Android may clamp
    // this to its safe minimum; log the negotiated value for diagnostics.
    const int32_t requestedBuffer = burst;
    const int32_t bufferResult = AAudioStream_setBufferSizeInFrames(gAudioStream, requestedBuffer);
    const int32_t actualBuffer = AAudioStream_getBufferSizeInFrames(gAudioStream);
    AUDIO_LOGI("Audio stream: rate=%d burst=%d buffer=%d requestedBuffer=%d sharing=%s bufferSet=%d",
               actualRate, burst, actualBuffer, requestedBuffer,
               actualSharing == AAUDIO_SHARING_MODE_EXCLUSIVE ? "exclusive" : "shared",
               bufferResult);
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
JNIEXPORT void JNICALL Java_com_keysworship_NativeSynth_nativeMidiProgram(JNIEnv*, jclass, jint ch, jint program) {
    enqueue({EV_MIDI_PROGRAM, ch, program, 0, 0.f, 0.f});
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
