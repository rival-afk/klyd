/*
 * Copyright (c) 2026 Klyd Project
 * stretch_shim.cpp is part of Klyd.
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

#include <algorithm>
#include <cmath>
#include <cstdint>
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
        // splitComputation spreads the FFT work over the audio callback instead of
        // doing one big burst, matching the Android playback engine.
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
        // when its formant control is at 0.
        stretch.setFormantFactor(1.0f, false);
    }

    void prepare(int inFrames, int outFrames) {
        for (int c = 0; c < channels; ++c) {
            inputPlanar[c].resize(inFrames);
            outputPlanar[c].resize(outFrames);
        }
    }
};

StretchEngine* fromHandle(void* handle) {
    return static_cast<StretchEngine*>(handle);
}
}  // namespace

extern "C" {

void* klyd_stretch_create(int sampleRate, int channels) {
    if (sampleRate <= 0 || channels <= 0 || channels > kMaxChannels) return nullptr;
    return new StretchEngine(sampleRate, channels);
}

void klyd_stretch_destroy(void* handle) {
    delete fromHandle(handle);
}

void klyd_stretch_reset(void* handle) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return;
    engine->stretch.reset();
    for (auto& channel : engine->inputPlanar) channel.clear();
    for (auto& channel : engine->outputPlanar) channel.clear();
}

void klyd_stretch_set_params(void* handle, float speed, float pitch) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return;
    engine->setParameters(speed, pitch);
}

int klyd_stretch_input_latency(void* handle) {
    auto* engine = fromHandle(handle);
    return engine == nullptr ? 0 : engine->stretch.inputLatency();
}

int klyd_stretch_output_latency(void* handle) {
    auto* engine = fromHandle(handle);
    return engine == nullptr ? 0 : engine->stretch.outputLatency();
}

void klyd_stretch_process(
    void* handle,
    const float* input,
    int inputFrames,
    float* output,
    int outputFrames) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || input == nullptr || output == nullptr) return;
    if (inputFrames <= 0 || outputFrames <= 0) return;

    const int channels = engine->channels;
    engine->prepare(inputFrames, outputFrames);

    for (int i = 0; i < inputFrames; ++i) {
        const int base = i * channels;
        for (int c = 0; c < channels; ++c) {
            engine->inputPlanar[c][i] = input[base + c];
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
            output[base + c] = engine->outputPlanar[c][i];
        }
    }
}

int klyd_stretch_flush(void* handle, float* output, int capacityFrames) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || output == nullptr || capacityFrames <= 0) return 0;

    const int channels = engine->channels;
    const int inputLatency = engine->stretch.inputLatency();
    const int outputLatency = engine->stretch.outputLatency();

    // Push the input side through to the end with silence, then read the
    // remaining tail. Same protocol as the Android nativeFlush().
    const int zeroOutFrames = std::min(
        capacityFrames,
        static_cast<int>(std::ceil(
            static_cast<double>(inputLatency) / static_cast<double>(engine->speed))) +
            2);

    const int maxOut = std::max(std::max(zeroOutFrames, outputLatency), 1);
    for (int c = 0; c < channels; ++c) {
        engine->inputPlanar[c].assign(std::max(inputLatency, 1), 0.0f);
        engine->outputPlanar[c].resize(maxOut);
    }

    const float* inputs[kMaxChannels];
    float* outputs[kMaxChannels];
    for (int c = 0; c < channels; ++c) {
        inputs[c] = engine->inputPlanar[c].data();
        outputs[c] = engine->outputPlanar[c].data();
    }

    int written = 0;
    if (zeroOutFrames > 0) {
        engine->stretch.process(inputs, std::max(inputLatency, 1), outputs, zeroOutFrames);
        for (int i = 0; i < zeroOutFrames; ++i) {
            const int base = i * channels;
            for (int c = 0; c < channels; ++c) {
                output[base + c] = engine->outputPlanar[c][i];
            }
        }
        written = zeroOutFrames;
    }

    const int tailFrames = std::min(capacityFrames - zeroOutFrames, outputLatency);
    if (tailFrames > 0) {
        engine->stretch.flush(outputs, tailFrames);
        for (int i = 0; i < tailFrames; ++i) {
            const int base = (zeroOutFrames + i) * channels;
            for (int c = 0; c < channels; ++c) {
                output[base + c] = engine->outputPlanar[c][i];
            }
        }
        written += tailFrames;
    }

    return written;
}

}  // extern "C"
