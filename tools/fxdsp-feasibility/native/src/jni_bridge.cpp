#include "auralis_eq_suite.hpp"
#include "fxdsp_harness.hpp"
#include "stage3a_playback_core.hpp"

#include <jni.h>

#include <cstdint>
#include <string>

namespace {

inline auralis::stage3a::Stage3aPlaybackProcessor* as_player(jlong handle) noexcept {
    if (handle == 0) {
        return nullptr;
    }
    return reinterpret_cast<auralis::stage3a::Stage3aPlaybackProcessor*>(static_cast<std::uintptr_t>(handle));
}

} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_runSuiteJson(
    JNIEnv* env,
    jobject /* thiz */,
    jint sample_rate,
    jint bench_iterations) {
    int sr = (sample_rate > 0) ? static_cast<int>(sample_rate) : 48000;
    int iters = (bench_iterations > 0) ? static_cast<int>(bench_iterations) : 150;
    auto report = auralis::feasibility::run_full_suite(sr, iters);
    std::string json = auralis::feasibility::format_report_json(report);
    return env->NewStringUTF(json.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_runStage2SuiteJson(
    JNIEnv* env,
    jobject /* thiz */,
    jint sample_rate,
    jint bench_iterations) {
    int sr = (sample_rate > 0) ? static_cast<int>(sample_rate) : 48000;
    int iters = (bench_iterations > 0) ? static_cast<int>(bench_iterations) : 100;
    std::string json = auralis::eq::run_stage2_suite_json(sr, iters);
    return env->NewStringUTF(json.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_getPinnedRevision(
    JNIEnv* env,
    jobject /* thiz */) {
    return env->NewStringUTF(auralis::feasibility::kFxdspRevision);
}

// ----- Stage 3A Real-Time Playback JNI -----

extern "C" JNIEXPORT jlong JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativeCreatePlayer(
    JNIEnv* /* env */,
    jobject /* thiz */) {
    auto* player = new auralis::stage3a::Stage3aPlaybackProcessor();
    return static_cast<jlong>(reinterpret_cast<std::uintptr_t>(player));
}

extern "C" JNIEXPORT void JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativeDestroyPlayer(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle) {
    delete as_player(handle);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativeConfigurePlayer(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle,
    jint sample_rate,
    jint channels,
    jint pcm_encoding) {
    auto* player = as_player(handle);
    if (!player) {
        return -10;
    }
    const auto err = player->configure(
        static_cast<int>(sample_rate),
        static_cast<int>(channels),
        static_cast<auralis::stage3a::PcmEncoding>(pcm_encoding));
    return static_cast<jint>(err);
}

extern "C" JNIEXPORT void JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativeResetBuffers(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle) {
    auto* player = as_player(handle);
    if (player) {
        player->reset_buffers();
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativePushEncodedPcm(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jobject direct_buffer,
    jint offset_bytes,
    jint size_bytes,
    jint pcm_encoding,
    jint channels) {
    auto* player = as_player(handle);
    if (!player || !direct_buffer || offset_bytes < 0 || size_bytes <= 0) {
        return 0;
    }
    auto* addr = static_cast<std::uint8_t*>(env->GetDirectBufferAddress(direct_buffer));
    const jlong cap = env->GetDirectBufferCapacity(direct_buffer);
    if (!addr || cap < 0) {
        return 0;
    }
    const jlong end = static_cast<jlong>(offset_bytes) + static_cast<jlong>(size_bytes);
    if (end > cap) {
        return 0;
    }
    const std::size_t pushed = player->push_encoded_pcm(
        addr + offset_bytes,
        static_cast<std::size_t>(size_bytes),
        static_cast<auralis::stage3a::PcmEncoding>(pcm_encoding),
        static_cast<int>(channels));
    return static_cast<jint>(pushed);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativeRenderStereoFloat(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jobject direct_out_buffer,
    jint frames) {
    auto* player = as_player(handle);
    if (!player || !direct_out_buffer || frames <= 0) {
        return 0;
    }
    auto* addr = static_cast<float*>(env->GetDirectBufferAddress(direct_out_buffer));
    const jlong cap = env->GetDirectBufferCapacity(direct_out_buffer);
    const jlong required_bytes = static_cast<jlong>(frames) * 2L * static_cast<jlong>(sizeof(float));
    if (!addr || cap < required_bytes) {
        return 0;
    }
    const std::size_t real_frames = player->render_stereo_float(addr, static_cast<std::size_t>(frames));
    return static_cast<jint>(real_frames);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativeGetBufferedFrames(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle) {
    auto* player = as_player(handle);
    return player ? static_cast<jint>(player->buffered_frames()) : 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativeGetCapacityFrames(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle) {
    auto* player = as_player(handle);
    return player ? static_cast<jint>(player->capacity_frames()) : 0;
}

extern "C" JNIEXPORT void JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativeSetEqEnabled(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle,
    jboolean enabled) {
    auto* player = as_player(handle);
    if (player) {
        player->set_eq_enabled(enabled == JNI_TRUE);
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativeSetBandParams(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle,
    jint band_index,
    jint filter_type,
    jdouble freq_hz,
    jdouble q,
    jdouble gain_db,
    jboolean enabled) {
    auto* player = as_player(handle);
    if (!player || band_index < 0 || filter_type < 0 || filter_type > 8) {
        return static_cast<jint>(auralis::eq::ValidationError::InvalidBandIndex);
    }
    const auto err = player->set_band_params(
        static_cast<std::size_t>(band_index),
        static_cast<auralis::eq::FilterType>(filter_type),
        static_cast<double>(freq_hz),
        static_cast<double>(q),
        static_cast<double>(gain_db),
        enabled == JNI_TRUE);
    return static_cast<jint>(err);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativeSetPreampDb(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle,
    jdouble gain_db) {
    auto* player = as_player(handle);
    if (!player) {
        return JNI_FALSE;
    }
    return player->set_preamp_gain_db(static_cast<double>(gain_db)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativeSetOutputProtection(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle,
    jint mode,
    jdouble limit) {
    auto* player = as_player(handle);
    if (!player || mode < 0 || mode > 2) {
        return JNI_FALSE;
    }
    return player->set_output_protection(
        static_cast<auralis::eq::OutputProtectionMode>(mode),
        static_cast<double>(limit)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativeResetDiagnostics(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle) {
    auto* player = as_player(handle);
    if (player) {
        player->reset_diagnostics();
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_auralis_fxdspfeasibility_NativeHarness_nativeGetDiagnosticsJson(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle) {
    auto* player = as_player(handle);
    if (!player) {
        return env->NewStringUTF("{}");
    }
    const std::string json = player->get_diagnostics_json();
    return env->NewStringUTF(json.c_str());
}
