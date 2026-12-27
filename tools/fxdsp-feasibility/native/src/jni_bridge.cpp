#include "auralis_eq_suite.hpp"
#include "fxdsp_harness.hpp"

#include <jni.h>

#include <string>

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
