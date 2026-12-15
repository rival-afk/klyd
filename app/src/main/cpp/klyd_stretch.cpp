/*
 * Copyright (c) 2026 Klyd Project
 * klyd_stretch.cpp is part of Klyd.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <new>
#include <vector>

#include "signalsmith-stretch.h"

namespace {
constexpr int kMaxChannels = 8;

struct StretchEngine {
    int sampleRate;
    int channels;
    float speed = 1.0f;
    float pitch = 1.0f;
    signalsmith::stretch::SignalsmithStretch<float> stretch;
    std::vector<std::vector<float>> inputPlanar;
    std::vector<std::vector<float>> outputPlanar;

    StretchEngine(int rate, int channelCount) : sampleRate(rate), channels(channelCount) {
        // splitComputation=true spreads the FFT work over the audio callback instead of doing
        // one big burst, which keeps the audio thread from stuttering on slower phones.
        stretch.presetDefault(channels, static_cast<float>(rate), true);
        stretch.setFormantBase(200.0f / static_cast<float>(rate));
        inputPlanar.resize(channels);
        outputPlanar.resize(channels);
    }

    void setParameters(float newSpeed, float newPitch) {
        speed = std::max(0.01f, newSpeed);
        pitch = std::max(0.01f, newPitch);
        stretch.setTransposeFactor(pitch);
        // Music Speed Changer applies pitch shifting without formant correction
        // when its formant slider is at 0. Keep the same behavior so the same
        // pitch setting produces the same vocal character.
        stretch.setFormantFactor(1.0f, false);
    }
};

inline int16_t floatToPcm16(float value) {
    const float scaled = value * 32767.0f;
    if (scaled >= 32767.0f) return 32767;
    if (scaled <= -32768.0f) return -32768;
    return static_cast<int16_t>(std::lrint(scaled));
}

inline StretchEngine* fromHandle(jlong handle) {
    return reinterpret_cast<StretchEngine*>(handle);
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_org_rivalafk_klyd_playback_audio_NativeStretch_nativeCreate(
    JNIEnv*, jclass, jint sampleRate, jint channels) {
    if (sampleRate <= 0 || channels <= 0 || channels > kMaxChannels) return 0;
    auto* engine = new (std::nothrow) StretchEngine(sampleRate, channels);
    return reinterpret_cast<jlong>(engine);
}

extern "C" JNIEXPORT void JNICALL
Java_org_rivalafk_klyd_playback_audio_NativeStretch_nativeDestroy(
    JNIEnv*, jclass, jlong handle) {
    delete fromHandle(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_org_rivalafk_klyd_playback_audio_NativeStretch_nativeReset(
    JNIEnv*, jclass, jlong handle) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return;
    engine->stretch.reset();
    for (auto& channel : engine->inputPlanar) channel.clear();
    for (auto& channel : engine->outputPlanar) channel.clear();
}

extern "C" JNIEXPORT void JNICALL
Java_org_rivalafk_klyd_playback_audio_NativeStretch_nativeSetParameters(
    JNIEnv*, jclass, jlong handle, jfloat speed, jfloat pitch) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return;
    engine->setParameters(speed, pitch);
}

extern "C" JNIEXPORT jint JNICALL
Java_org_rivalafk_klyd_playback_audio_NativeStretch_nativeInputLatency(
    JNIEnv*, jclass, jlong handle) {
    auto* engine = fromHandle(handle);
    return engine == nullptr ? 0 : engine->stretch.inputLatency();
}

extern "C" JNIEXPORT jint JNICALL
Java_org_rivalafk_klyd_playback_audio_NativeStretch_nativeOutputLatency(
    JNIEnv*, jclass, jlong handle) {
    auto* engine = fromHandle(handle);
    return engine == nullptr ? 0 : engine->stretch.outputLatency();
}

extern "C" JNIEXPORT jint JNICALL
Java_org_rivalafk_klyd_playback_audio_NativeStretch_nativeProcess(
    JNIEnv* env,
    jclass,
    jlong handle,
    jobject inputBuffer,
    jint inputFrames,
    jobject outputBuffer,
    jint outputFrames) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || inputFrames <= 0 || outputFrames <= 0) return 0;

    auto* input = static_cast<const int16_t*>(env->GetDirectBufferAddress(inputBuffer));
    auto* output = static_cast<int16_t*>(env->GetDirectBufferAddress(outputBuffer));
    if (input == nullptr || output == nullptr) return 0;

    const int channels = engine->channels;
    for (int c = 0; c < channels; ++c) {
        engine->inputPlanar[c].resize(inputFrames);
        engine->outputPlanar[c].resize(outputFrames);
    }

    for (int i = 0; i < inputFrames; ++i) {
        const int base = i * channels;
        for (int c = 0; c < channels; ++c) {
            engine->inputPlanar[c][i] =
                static_cast<float>(input[base + c]) * (1.0f / 32768.0f);
        }
    }

    const float* inputs[kMaxChannels];
    float* outputs[kMaxChannels];
    for (int c = 0; c < channels; ++c) {
        inputs[c] = engine->inputPlanar[c].data();
        outputs[c] = engine->outputPlanar[c].data();
    }

    engine->stretch.process(inputs, inputFrames, outputs, outputFrames);

    for (int i = 0; i < outputFrames; ++i) {
        const int base = i * channels;
        for (int c = 0; c < channels; ++c) {
            output[base + c] = floatToPcm16(engine->outputPlanar[c][i]);
        }
    }
    return outputFrames;
}

extern "C" JNIEXPORT jint JNICALL
Java_org_rivalafk_klyd_playback_audio_NativeStretch_nativeFlush(
    JNIEnv* env, jclass, jlong handle, jobject outputBuffer, jint outputCapacityFrames) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || outputCapacityFrames <= 0) return 0;

    auto* output = static_cast<int16_t*>(env->GetDirectBufferAddress(outputBuffer));
    if (output == nullptr) return 0;

    const int channels = engine->channels;
    const int inputLatency = engine->stretch.inputLatency();
    const int outputLatency = engine->stretch.outputLatency();

    // Push the input side through to the end with silence, then read the remaining tail.
    const int zeroOutFrames = std::min(
        outputCapacityFrames,
        static_cast<int>(std::ceil(
            static_cast<double>(inputLatency) / static_cast<double>(engine->speed))) +
            2);

    for (int c = 0; c < channels; ++c) {
        engine->inputPlanar[c].assign(std::max(inputLatency, 1), 0.0f);
        engine->outputPlanar[c].resize(std::max(zeroOutFrames, outputLatency));
    }

    const float* inputs[kMaxChannels];
    float* outputs[kMaxChannels];
    for (int c = 0; c < channels; ++c) {
        inputs[c] = engine->inputPlanar[c].data();
        outputs[c] = engine->outputPlanar[c].data();
    }

    if (zeroOutFrames > 0) {
        engine->stretch.process(inputs, std::max(inputLatency, 1), outputs, zeroOutFrames);
        for (int i = 0; i < zeroOutFrames; ++i) {
            const int base = i * channels;
            for (int c = 0; c < channels; ++c) {
                output[base + c] = floatToPcm16(engine->outputPlanar[c][i]);
            }
        }
    }

    const int tailFrames =
        std::min(outputCapacityFrames - zeroOutFrames, outputLatency);
    if (tailFrames > 0) {
        engine->stretch.flush(outputs, tailFrames);
        for (int i = 0; i < tailFrames; ++i) {
            const int base = (zeroOutFrames + i) * channels;
            for (int c = 0; c < channels; ++c) {
                output[base + c] = floatToPcm16(engine->outputPlanar[c][i]);
            }
        }
    }

    return zeroOutFrames + std::max(0, tailFrames);
}
