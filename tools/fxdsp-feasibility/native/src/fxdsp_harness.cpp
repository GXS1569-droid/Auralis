#include "fxdsp_harness.hpp"
#include "alloc_tracker.hpp"

#include "util/amplitude.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <iomanip>
#include <limits>
#include <memory>
#include <numeric>
#include <sstream>
#include <stdexcept>

namespace auralis::feasibility {

namespace {

constexpr double kPi = 3.14159265358979323846;

template <typename T>
inline void do_not_optimize(T& value) {
#if defined(__GNUC__) || defined(__clang__)
    asm volatile("" : "+r,m"(value) : : "memory");
#else
    volatile auto sink = value;
    (void)sink;
#endif
}

const char* filter_type_name(fxdsp::BiquadFilterType t) {
    switch (t) {
        case fxdsp::BIQUAD_LOW_PASS: return "LOW_PASS";
        case fxdsp::BIQUAD_HIGH_PASS: return "HIGH_PASS";
        case fxdsp::BIQUAD_BAND_PASS_PEAK_Q: return "BAND_PASS_PEAK_Q";
        case fxdsp::BIQUAD_BAND_PASS_PEAK_0: return "BAND_PASS_PEAK_0";
        case fxdsp::BIQUAD_NOTCH: return "NOTCH";
        case fxdsp::BIQUAD_ALL_PASS: return "ALL_PASS";
        case fxdsp::BIQUAD_PEAKING_EQ: return "PEAKING_EQ";
        case fxdsp::BIQUAD_LOW_SHELF: return "LOW_SHELF";
        case fxdsp::BIQUAD_HIGH_SHELF: return "HIGH_SHELF";
    }
    return "UNKNOWN";
}

std::string detect_abi() {
#if defined(__aarch64__)
    return "arm64-v8a";
#elif defined(__arm__)
    return "armeabi-v7a";
#elif defined(__x86_64__)
    return "x86_64";
#elif defined(__i386__)
    return "x86";
#else
    return "unknown";
#endif
}

std::string detect_platform() {
#if defined(__ANDROID__)
    return "Android";
#elif defined(__linux__)
    return "Linux";
#elif defined(__APPLE__)
    return "macOS";
#elif defined(_WIN32)
    return "Windows";
#else
    return "Unknown";
#endif
}

std::string detect_compiler() {
    std::ostringstream os;
#if defined(__clang__)
    os << "Clang " << __clang_major__ << "." << __clang_minor__ << "." << __clang_patchlevel__;
#elif defined(__GNUC__)
    os << "GCC " << __GNUC__ << "." << __GNUC_MINOR__ << "." << __GNUC_PATCHLEVEL__;
#else
    os << "Unknown";
#endif
    return os.str();
}

std::string json_escape(const std::string& input) {
    std::ostringstream out;
    for (char c : input) {
        switch (c) {
            case '"': out << "\\\""; break;
            case '\\': out << "\\\\"; break;
            case '\b': out << "\\b"; break;
            case '\f': out << "\\f"; break;
            case '\n': out << "\\n"; break;
            case '\r': out << "\\r"; break;
            case '\t': out << "\\t"; break;
            default:
                if (static_cast<unsigned char>(c) < 0x20) {
                    out << "\\u" << std::hex << std::setw(4) << std::setfill('0')
                        << static_cast<int>(static_cast<unsigned char>(c)) << std::dec;
                } else {
                    out << c;
                }
        }
    }
    return out.str();
}

std::string fmt_float(double v, int prec = 2) {
    if (std::isnan(v)) return "NaN";
    if (std::isinf(v)) return (v > 0) ? "Inf" : "-Inf";
    std::ostringstream os;
    os << std::fixed << std::setprecision(prec) << v;
    return os.str();
}

// Measures steady-state magnitude response in dB at freq_hz using a sine wave
// through BiquadFilter::process_sample and RMS ratio over settled cycles.
double measure_sine_gain_db(fxdsp::BiquadFilterType type, float fs, float fc,
                            float q, float gain_db, double test_freq_hz,
                            int warmup_samples = 4096, int measure_samples = 4096) {
    fxdsp::BiquadFilter filter(type, fs, fc, q, gain_db);
    constexpr double amp = 0.25;
    double sum_in_sq = 0.0;
    double sum_out_sq = 0.0;
    int total = warmup_samples + measure_samples;
    for (int i = 0; i < total; ++i) {
        double phase = 2.0 * kPi * test_freq_hz * static_cast<double>(i) / static_cast<double>(fs);
        float in = static_cast<float>(amp * std::sin(phase));
        float out = filter.process_sample(in);
        if (i >= warmup_samples) {
            sum_in_sq += static_cast<double>(in) * static_cast<double>(in);
            sum_out_sq += static_cast<double>(out) * static_cast<double>(out);
        }
    }
    double rms_in = std::sqrt(sum_in_sq / static_cast<double>(measure_samples));
    double rms_out = std::sqrt(sum_out_sq / static_cast<double>(measure_samples));
    double ratio = (rms_in > 0.0) ? (rms_out / rms_in) : 0.0;
    if (ratio <= 1e-12) {
        return -240.0;
    }
    return 20.0 * std::log10(ratio);
}

// Evaluates BiquadFilter::gen_graph at the closest point to target_freq_hz.
float eval_gen_graph_db(fxdsp::BiquadFilterType type, float fs, float fc,
                        float q, float gain_db, float target_freq_hz) {
    fxdsp::BiquadFilter filter(type, fs, fc, q, gain_db);
    const std::size_t n = 2048;
    std::vector<float> out_x(n, 0.0f);
    std::vector<float> out_y(n, 0.0f);
    float max_freq = fs * 0.5f;
    filter.gen_graph(out_x, out_y, max_freq);

    // Invert FXDSP's log-scale mapping:
    // out_x[i] = (log2(freq) - log2(20)) / (log2(max_freq) - log2(20)) * max_freq
    float log_min = std::log2(20.0f);
    float log_max = std::log2(max_freq);
    float best_err = std::numeric_limits<float>::max();
    float best_db = 0.0f;
    for (std::size_t i = 0; i < n; ++i) {
        float norm = out_x[i] / max_freq;
        float freq = std::pow(2.0f, log_min + norm * (log_max - log_min));
        float err = std::fabs(freq - target_freq_hz);
        if (err < best_err) {
            best_err = err;
            best_db = out_y[i];
        }
    }
    return best_db;
}

bool approx_eq(double a, double b, double tol) {
    return std::isfinite(a) && std::isfinite(b) && std::fabs(a - b) <= tol;
}

void push_test(SuiteReport& report, const std::string& category,
               const std::string& name, bool passed, const std::string& detail) {
    report.tests.push_back(TestCaseResult{category, name, passed, detail});
    ++report.total_checks;
    if (passed) {
        ++report.passed_checks;
    } else {
        ++report.failed_checks;
    }
}

void run_filter_correctness_tests(SuiteReport& report) {
    constexpr float fs = 48000.0f;
    constexpr float q_butter = 0.70710678f;

    // 1. Low-pass at 1 kHz
    {
        double low = measure_sine_gain_db(fxdsp::BIQUAD_LOW_PASS, fs, 1000.0f, q_butter, 0.0f, 100.0);
        double fc_db = measure_sine_gain_db(fxdsp::BIQUAD_LOW_PASS, fs, 1000.0f, q_butter, 0.0f, 1000.0);
        double high = measure_sine_gain_db(fxdsp::BIQUAD_LOW_PASS, fs, 1000.0f, q_butter, 0.0f, 10000.0);
        bool ok = approx_eq(low, 0.0, 0.3) && approx_eq(fc_db, -3.01, 0.35) && (high < -35.0);
        push_test(report, "correctness", "BIQUAD_LOW_PASS (1 kHz, Q=0.707)", ok,
                  "100Hz=" + fmt_float(low) + "dB, 1kHz=" + fmt_float(fc_db) + "dB, 10kHz=" + fmt_float(high) + "dB");
    }

    // 2. High-pass at 1 kHz
    {
        double low = measure_sine_gain_db(fxdsp::BIQUAD_HIGH_PASS, fs, 1000.0f, q_butter, 0.0f, 100.0);
        double fc_db = measure_sine_gain_db(fxdsp::BIQUAD_HIGH_PASS, fs, 1000.0f, q_butter, 0.0f, 1000.0);
        double high = measure_sine_gain_db(fxdsp::BIQUAD_HIGH_PASS, fs, 1000.0f, q_butter, 0.0f, 10000.0);
        bool ok = (low < -35.0) && approx_eq(fc_db, -3.01, 0.35) && approx_eq(high, 0.0, 0.3);
        push_test(report, "correctness", "BIQUAD_HIGH_PASS (1 kHz, Q=0.707)", ok,
                  "100Hz=" + fmt_float(low) + "dB, 1kHz=" + fmt_float(fc_db) + "dB, 10kHz=" + fmt_float(high) + "dB");
    }

    // 3. Band-pass (peak gain = Q) at 1 kHz, Q=4.0 -> +12.04 dB at center
    {
        double q = 4.0;
        double expected_peak = 20.0 * std::log10(q);
        double low = measure_sine_gain_db(fxdsp::BIQUAD_BAND_PASS_PEAK_Q, fs, 1000.0f, static_cast<float>(q), 0.0f, 100.0);
        double center = measure_sine_gain_db(fxdsp::BIQUAD_BAND_PASS_PEAK_Q, fs, 1000.0f, static_cast<float>(q), 0.0f, 1000.0);
        double high = measure_sine_gain_db(fxdsp::BIQUAD_BAND_PASS_PEAK_Q, fs, 1000.0f, static_cast<float>(q), 0.0f, 10000.0);
        bool ok = approx_eq(center, expected_peak, 0.4) && (low < center - 20.0) && (high < center - 20.0);
        push_test(report, "correctness", "BIQUAD_BAND_PASS_PEAK_Q (1 kHz, Q=4)", ok,
                  "100Hz=" + fmt_float(low) + "dB, 1kHz=" + fmt_float(center) + "dB (exp " + fmt_float(expected_peak) + "dB), 10kHz=" + fmt_float(high) + "dB");
    }

    // 4. Band-pass (0 dB peak) at 1 kHz, Q=4.0
    {
        double low = measure_sine_gain_db(fxdsp::BIQUAD_BAND_PASS_PEAK_0, fs, 1000.0f, 4.0f, 0.0f, 100.0);
        double center = measure_sine_gain_db(fxdsp::BIQUAD_BAND_PASS_PEAK_0, fs, 1000.0f, 4.0f, 0.0f, 1000.0);
        double high = measure_sine_gain_db(fxdsp::BIQUAD_BAND_PASS_PEAK_0, fs, 1000.0f, 4.0f, 0.0f, 10000.0);
        bool ok = approx_eq(center, 0.0, 0.35) && (low < -25.0) && (high < -25.0);
        push_test(report, "correctness", "BIQUAD_BAND_PASS_PEAK_0 (1 kHz, Q=4)", ok,
                  "100Hz=" + fmt_float(low) + "dB, 1kHz=" + fmt_float(center) + "dB, 10kHz=" + fmt_float(high) + "dB");
    }

    // 5. Notch at 1 kHz, Q=4.0
    {
        double low = measure_sine_gain_db(fxdsp::BIQUAD_NOTCH, fs, 1000.0f, 4.0f, 0.0f, 100.0);
        double center = measure_sine_gain_db(fxdsp::BIQUAD_NOTCH, fs, 1000.0f, 4.0f, 0.0f, 1000.0, 8192, 8192);
        double high = measure_sine_gain_db(fxdsp::BIQUAD_NOTCH, fs, 1000.0f, 4.0f, 0.0f, 10000.0);
        bool ok = approx_eq(low, 0.0, 0.25) && (center < -40.0) && approx_eq(high, 0.0, 0.25);
        push_test(report, "correctness", "BIQUAD_NOTCH (1 kHz, Q=4)", ok,
                  "100Hz=" + fmt_float(low) + "dB, 1kHz=" + fmt_float(center) + "dB, 10kHz=" + fmt_float(high) + "dB");
    }

    // 6. All-pass at 1 kHz, Q=1.0 (unity magnitude everywhere, phase shift at fc)
    {
        double low = measure_sine_gain_db(fxdsp::BIQUAD_ALL_PASS, fs, 1000.0f, 1.0f, 0.0f, 100.0);
        double center = measure_sine_gain_db(fxdsp::BIQUAD_ALL_PASS, fs, 1000.0f, 1.0f, 0.0f, 1000.0);
        double high = measure_sine_gain_db(fxdsp::BIQUAD_ALL_PASS, fs, 1000.0f, 1.0f, 0.0f, 10000.0);
        // Verify phase is shifted at 1 kHz (output != input)
        fxdsp::BiquadFilter ap(fxdsp::BIQUAD_ALL_PASS, fs, 1000.0f, 1.0f, 0.0f);
        double max_diff = 0.0;
        for (int i = 0; i < 4096; ++i) {
            float in = static_cast<float>(0.5 * std::sin(2.0 * kPi * 1000.0 * i / fs));
            float out = ap.process_sample(in);
            if (i >= 2048) {
                max_diff = std::max(max_diff, std::fabs(static_cast<double>(out - in)));
            }
        }
        bool ok = approx_eq(low, 0.0, 0.1) && approx_eq(center, 0.0, 0.1) &&
                  approx_eq(high, 0.0, 0.1) && (max_diff > 0.5);
        push_test(report, "correctness", "BIQUAD_ALL_PASS (1 kHz, Q=1)", ok,
                  "100Hz=" + fmt_float(low) + "dB, 1kHz=" + fmt_float(center) + "dB, 10kHz=" + fmt_float(high) + "dB, max|y-x|=" + fmt_float(max_diff, 3));
    }

    // 7. Peaking EQ (+6 dB and -6 dB at 1 kHz, Q=1.414)
    for (float g : {6.0f, -6.0f}) {
        double low = measure_sine_gain_db(fxdsp::BIQUAD_PEAKING_EQ, fs, 1000.0f, 1.4142f, g, 100.0);
        double center = measure_sine_gain_db(fxdsp::BIQUAD_PEAKING_EQ, fs, 1000.0f, 1.4142f, g, 1000.0);
        double high = measure_sine_gain_db(fxdsp::BIQUAD_PEAKING_EQ, fs, 1000.0f, 1.4142f, g, 10000.0);
        bool ok = approx_eq(low, 0.0, 0.25) && approx_eq(center, g, 0.25) && approx_eq(high, 0.0, 0.25);
        push_test(report, "correctness",
                  "BIQUAD_PEAKING_EQ (1 kHz, " + fmt_float(g, 1) + " dB)", ok,
                  "100Hz=" + fmt_float(low) + "dB, 1kHz=" + fmt_float(center) + "dB, 10kHz=" + fmt_float(high) + "dB");
    }

    // 8. Low shelf (+6 dB at 250 Hz, Q=0.707)
    {
        double low = measure_sine_gain_db(fxdsp::BIQUAD_LOW_SHELF, fs, 250.0f, q_butter, 6.0f, 40.0, 8192, 8192);
        double mid = measure_sine_gain_db(fxdsp::BIQUAD_LOW_SHELF, fs, 250.0f, q_butter, 6.0f, 250.0, 8192, 8192);
        double high = measure_sine_gain_db(fxdsp::BIQUAD_LOW_SHELF, fs, 250.0f, q_butter, 6.0f, 8000.0, 8192, 8192);
        bool ok = approx_eq(low, 6.0, 0.4) && approx_eq(mid, 3.0, 0.4) && approx_eq(high, 0.0, 0.2);
        push_test(report, "correctness", "BIQUAD_LOW_SHELF (250 Hz, +6 dB)", ok,
                  "40Hz=" + fmt_float(low) + "dB, 250Hz=" + fmt_float(mid) + "dB, 8kHz=" + fmt_float(high) + "dB");
    }

    // 9. High shelf (-6 dB at 4 kHz, Q=0.707)
    {
        double low = measure_sine_gain_db(fxdsp::BIQUAD_HIGH_SHELF, fs, 4000.0f, q_butter, -6.0f, 100.0);
        double mid = measure_sine_gain_db(fxdsp::BIQUAD_HIGH_SHELF, fs, 4000.0f, q_butter, -6.0f, 4000.0);
        double high = measure_sine_gain_db(fxdsp::BIQUAD_HIGH_SHELF, fs, 4000.0f, q_butter, -6.0f, 16000.0);
        bool ok = approx_eq(low, 0.0, 0.2) && approx_eq(mid, -3.0, 0.4) && approx_eq(high, -6.0, 0.4);
        push_test(report, "correctness", "BIQUAD_HIGH_SHELF (4 kHz, -6 dB)", ok,
                  "100Hz=" + fmt_float(low) + "dB, 4kHz=" + fmt_float(mid) + "dB, 16kHz=" + fmt_float(high) + "dB");
    }

    // 10. Q helper utilities and amplitude conversions
    {
        float q1 = fxdsp::octave_bw_to_q(1.0f); // ~1.4142
        float q2 = fxdsp::bw_to_q(48000.0f, 1000.0f, 1.0f); // ~1.4142 at low fc/fs
        float q3 = fxdsp::s_to_q(6.0f, 1.0f); // 1/sqrt(2) ~ 0.7071
        float db_lin = fxdsp::amplitude::linear_to_db(fxdsp::amplitude::db_to_linear(-12.0f));
        bool ok = approx_eq(q1, 1.4142, 0.01) && approx_eq(q2, 1.4142, 0.02) &&
                  approx_eq(q3, 0.7071, 0.01) && approx_eq(db_lin, -12.0, 0.01);
        push_test(report, "correctness", "Helper math (octave_bw_to_q, bw_to_q, s_to_q, dB)", ok,
                  "q_oct=" + fmt_float(q1, 4) + ", q_bw=" + fmt_float(q2, 4) + ", q_s=" + fmt_float(q3, 4) + ", rt_dB=" + fmt_float(db_lin, 3));
    }

    // 11. gen_graph matches measured steady-state response
    {
        float g_db = eval_gen_graph_db(fxdsp::BIQUAD_PEAKING_EQ, fs, 1000.0f, 2.0f, 6.0f, 1000.0f);
        double m_db = measure_sine_gain_db(fxdsp::BIQUAD_PEAKING_EQ, fs, 1000.0f, 2.0f, 6.0f, 1000.0);
        bool ok = approx_eq(g_db, m_db, 0.25);
        push_test(report, "correctness", "gen_graph() vs measured DFT/RMS response", ok,
                  "gen_graph=" + fmt_float(g_db) + "dB, measured=" + fmt_float(m_db) + "dB");
    }
}

void run_frequency_response_tests(SuiteReport& report) {
    const std::array<int, 4> sample_rates = {44100, 48000, 96000, 192000};
    constexpr float q_butter = 0.70710678f;

    for (int sr : sample_rates) {
        float fs = static_cast<float>(sr);
        int warmup = std::max(4096, sr / 10);
        int meas = std::max(4096, sr / 10);

        // Low-pass @ 2 kHz
        {
            double low = measure_sine_gain_db(fxdsp::BIQUAD_LOW_PASS, fs, 2000.0f, q_butter, 0.0f, 200.0, warmup, meas);
            double ctr = measure_sine_gain_db(fxdsp::BIQUAD_LOW_PASS, fs, 2000.0f, q_butter, 0.0f, 2000.0, warmup, meas);
            double high = measure_sine_gain_db(fxdsp::BIQUAD_LOW_PASS, fs, 2000.0f, q_butter, 0.0f, 16000.0, warmup, meas);
            float g_ctr = eval_gen_graph_db(fxdsp::BIQUAD_LOW_PASS, fs, 2000.0f, q_butter, 0.0f, 2000.0f);
            bool ok = approx_eq(low, 0.0, 0.3) && approx_eq(ctr, -3.01, 0.35) && (high < -32.0) &&
                      approx_eq(g_ctr, ctr, 0.3);
            report.freq_responses.push_back(FreqResponseSample{
                sr, filter_type_name(fxdsp::BIQUAD_LOW_PASS), 2000.0f, q_butter, 0.0f,
                static_cast<float>(low), static_cast<float>(ctr), static_cast<float>(high),
                g_ctr, ok, "200Hz/2kHz/16kHz"});
            push_test(report, "frequency_response",
                      "LOW_PASS @ " + std::to_string(sr) + " Hz", ok,
                      "pass=" + fmt_float(low) + "dB, fc=" + fmt_float(ctr) + "dB, stop=" + fmt_float(high) + "dB, graph=" + fmt_float(g_ctr) + "dB");
        }

        // Peaking EQ +6 dB @ 1 kHz, Q=2.0
        {
            double low = measure_sine_gain_db(fxdsp::BIQUAD_PEAKING_EQ, fs, 1000.0f, 2.0f, 6.0f, 100.0, warmup, meas);
            double ctr = measure_sine_gain_db(fxdsp::BIQUAD_PEAKING_EQ, fs, 1000.0f, 2.0f, 6.0f, 1000.0, warmup, meas);
            double high = measure_sine_gain_db(fxdsp::BIQUAD_PEAKING_EQ, fs, 1000.0f, 2.0f, 6.0f, 12000.0, warmup, meas);
            float g_ctr = eval_gen_graph_db(fxdsp::BIQUAD_PEAKING_EQ, fs, 1000.0f, 2.0f, 6.0f, 1000.0f);
            bool ok = approx_eq(low, 0.0, 0.25) && approx_eq(ctr, 6.0, 0.25) && approx_eq(high, 0.0, 0.25) &&
                      approx_eq(g_ctr, ctr, 0.25);
            report.freq_responses.push_back(FreqResponseSample{
                sr, filter_type_name(fxdsp::BIQUAD_PEAKING_EQ), 1000.0f, 2.0f, 6.0f,
                static_cast<float>(low), static_cast<float>(ctr), static_cast<float>(high),
                g_ctr, ok, "100Hz/1kHz/12kHz"});
            push_test(report, "frequency_response",
                      "PEAKING_EQ +6dB @ " + std::to_string(sr) + " Hz", ok,
                      "100Hz=" + fmt_float(low) + "dB, 1kHz=" + fmt_float(ctr) + "dB, 12kHz=" + fmt_float(high) + "dB, graph=" + fmt_float(g_ctr) + "dB");
        }

        // High-pass @ 200 Hz
        {
            double low = measure_sine_gain_db(fxdsp::BIQUAD_HIGH_PASS, fs, 200.0f, q_butter, 0.0f, 25.0, warmup, meas);
            double ctr = measure_sine_gain_db(fxdsp::BIQUAD_HIGH_PASS, fs, 200.0f, q_butter, 0.0f, 200.0, warmup, meas);
            double high = measure_sine_gain_db(fxdsp::BIQUAD_HIGH_PASS, fs, 200.0f, q_butter, 0.0f, 4000.0, warmup, meas);
            float g_ctr = eval_gen_graph_db(fxdsp::BIQUAD_HIGH_PASS, fs, 200.0f, q_butter, 0.0f, 200.0f);
            bool ok = (low < -32.0) && approx_eq(ctr, -3.01, 0.45) && approx_eq(high, 0.0, 0.25) &&
                      approx_eq(g_ctr, ctr, 0.45);
            report.freq_responses.push_back(FreqResponseSample{
                sr, filter_type_name(fxdsp::BIQUAD_HIGH_PASS), 200.0f, q_butter, 0.0f,
                static_cast<float>(low), static_cast<float>(ctr), static_cast<float>(high),
                g_ctr, ok, "25Hz/200Hz/4kHz"});
            push_test(report, "frequency_response",
                      "HIGH_PASS 200Hz @ " + std::to_string(sr) + " Hz", ok,
                      "25Hz=" + fmt_float(low) + "dB, 200Hz=" + fmt_float(ctr) + "dB, 4kHz=" + fmt_float(high) + "dB, graph=" + fmt_float(g_ctr) + "dB");
        }
    }
}

void run_stability_tests(SuiteReport& report) {
    // 1. Impulse response decay across all 9 modes
    {
        const std::array<fxdsp::BiquadFilterType, 9> all_types = {
            fxdsp::BIQUAD_LOW_PASS,
            fxdsp::BIQUAD_HIGH_PASS,
            fxdsp::BIQUAD_BAND_PASS_PEAK_Q,
            fxdsp::BIQUAD_BAND_PASS_PEAK_0,
            fxdsp::BIQUAD_NOTCH,
            fxdsp::BIQUAD_ALL_PASS,
            fxdsp::BIQUAD_PEAKING_EQ,
            fxdsp::BIQUAD_LOW_SHELF,
            fxdsp::BIQUAD_HIGH_SHELF,
        };
        bool all_ok = true;
        std::ostringstream detail;
        for (auto t : all_types) {
            fxdsp::BiquadFilter f(t, 48000.0f, 1000.0f, 1.0f, 6.0f);
            float max_abs = 0.0f;
            float tail_abs = 0.0f;
            bool bad = false;
            for (int i = 0; i < 4096; ++i) {
                float x = (i == 0) ? 1.0f : 0.0f;
                float y = f.process_sample(x);
                if (!std::isfinite(y)) {
                    bad = true;
                    break;
                }
                max_abs = std::max(max_abs, std::fabs(y));
                if (i >= 3584) {
                    tail_abs = std::max(tail_abs, std::fabs(y));
                }
            }
            if (bad || max_abs > 10.0f || tail_abs > 1e-4f) {
                all_ok = false;
                detail << filter_type_name(t) << "(FAIL peak=" << max_abs << " tail=" << tail_abs << ") ";
            }
        }
        if (all_ok) {
            detail << "All 9 modes finite, peak <= 10.0, tail < 1e-4 after 4096 samples";
        }
        push_test(report, "stability", "Impulse response decay (all 9 modes)", all_ok, detail.str());
    }

    // 2. Silence produces exact zero and no drift
    {
        fxdsp::BiquadFilter f(fxdsp::BIQUAD_PEAKING_EQ, 48000.0f, 1000.0f, 4.0f, 18.0f);
        bool ok = true;
        for (int i = 0; i < 100000; ++i) {
            float y = f.process_sample(0.0f);
            if (!std::isfinite(y) || y != 0.0f) {
                ok = false;
                break;
            }
        }
        push_test(report, "stability", "Silence input (100k samples)", ok,
                  ok ? "Exact 0.0f output throughout" : "Unexpected non-zero or non-finite output");
    }

    // 3. Long sequence (1,000,000 samples) multi-tone sine sweep at 48 kHz
    {
        fxdsp::BiquadFilter f(fxdsp::BIQUAD_PEAKING_EQ, 48000.0f, 800.0f, 6.0f, 12.0f);
        float max_abs = 0.0f;
        bool ok = true;
        double phase = 0.0;
        for (int i = 0; i < 1000000; ++i) {
            double freq = 40.0 + (16000.0 - 40.0) * (static_cast<double>(i) / 1000000.0);
            phase += 2.0 * kPi * freq / 48000.0;
            float x = static_cast<float>(0.5 * std::sin(phase));
            float y = f.process_sample(x);
            if (!std::isfinite(y) || std::fabs(y) > 10.0f) {
                ok = false;
                max_abs = y;
                break;
            }
            max_abs = std::max(max_abs, std::fabs(y));
        }
        push_test(report, "stability", "Long sweep sequence (1,000,000 samples)", ok,
                  "max|y|=" + fmt_float(max_abs, 4) + " (limit 10.0)");
    }

    // 4. Extreme valid parameter combinations (including float DF1 precision stress)
    struct ExtremeCase {
        const char* label;
        fxdsp::BiquadFilterType type;
        float fs;
        float fc;
        float q;
        float gain_db;
    };
    const std::array<ExtremeCase, 6> extremes = {{
        {"20Hz LP @ 192kHz, Q=0.707", fxdsp::BIQUAD_LOW_PASS, 192000.0f, 20.0f, 0.7071f, 0.0f},
        {"20Hz Peak +18dB @ 192kHz, Q=10", fxdsp::BIQUAD_PEAKING_EQ, 192000.0f, 20.0f, 10.0f, 18.0f},
        {"0.49*fs Peak -24dB @ 44.1kHz, Q=8", fxdsp::BIQUAD_PEAKING_EQ, 44100.0f, 44100.0f * 0.49f, 8.0f, -24.0f},
        {"1kHz Low-shelf +24dB @ 96kHz, Q=0.5", fxdsp::BIQUAD_LOW_SHELF, 96000.0f, 1000.0f, 0.5f, 24.0f},
        {"1kHz Notch Q=40 @ 48kHz", fxdsp::BIQUAD_NOTCH, 48000.0f, 1000.0f, 40.0f, 0.0f},
        {"100Hz HP Q=0.1 @ 192kHz", fxdsp::BIQUAD_HIGH_PASS, 192000.0f, 100.0f, 0.1f, 0.0f},
    }};
    bool ext_ok = true;
    int denormal_cases = 0;
    std::ostringstream ext_detail;
    for (const auto& c : extremes) {
        fxdsp::BiquadFilter f(c.type, c.fs, c.fc, c.q, c.gain_db);
        float peak = 0.0f;
        bool bad = false;
        bool saw_subnormal = false;
        for (int i = 0; i < 65536; ++i) {
            float x = (i == 0) ? 0.5f : 0.0f;
            float y = f.process_sample(x);
            if (!std::isfinite(y) || std::fabs(y) > 250.0f) {
                bad = true;
                peak = y;
                break;
            }
            if (y != 0.0f && std::fpclassify(y) == FP_SUBNORMAL) {
                saw_subnormal = true;
            }
            peak = std::max(peak, std::fabs(y));
        }
        if (saw_subnormal) {
            ++denormal_cases;
        }
        if (bad) {
            ext_ok = false;
            ext_detail << c.label << " FAILED (peak=" << peak << "); ";
        } else {
            ext_detail << c.label << " ok(peak=" << fmt_float(peak, 3)
                       << (saw_subnormal ? ", subnormals" : "") << "); ";
        }
    }
    push_test(report, "stability", "Extreme valid parameter combinations", ext_ok, ext_detail.str());
    if (denormal_cases > 0) {
        report.findings.push_back(DiagnosticFinding{
            "WARN", "stability/denormals",
            "Observed subnormal float outputs in " + std::to_string(denormal_cases) +
                "/6 extreme impulse-decay cases; FXDSP BiquadFilter does not flush denormals to zero."
        });
    }

    // 5. Informational probe for unvalidated upstream inputs (does NOT fail suite; documents risk)
    {
        fxdsp::BiquadFilter f_q0(fxdsp::BIQUAD_LOW_PASS, 48000.0f, 1000.0f, 0.0f, 0.0f);
        float y_q0 = f_q0.process_sample(1.0f);
        fxdsp::BiquadFilter f_nan(fxdsp::BIQUAD_PEAKING_EQ, 48000.0f, 1000.0f, 1.0f);
        float y_nan = f_nan.process_sample(1.0f);
        report.findings.push_back(DiagnosticFinding{
            "LIMITATION", "input_validation",
            "Upstream BiquadFilter lacks input validation: q=0 yields " + fmt_float(y_q0) +
                ", default gain_db=NaN on BIQUAD_PEAKING_EQ yields " + fmt_float(y_nan) +
                ". Production wrapper must validate sample_rate, center_freq, q, and gain_db."
        });
    }
}

void run_stereo_tests(SuiteReport& report) {
    constexpr float fs = 48000.0f;
    constexpr std::size_t frames = 2048;

    // 1. Interleaved stereo equals independent mono L/R chains
    {
        StereoBiquadChain stereo;
        stereo.add_band(fxdsp::BIQUAD_PEAKING_EQ, fs, 400.0f, 1.4f, 6.0f);
        stereo.add_band(fxdsp::BIQUAD_HIGH_SHELF, fs, 4000.0f, 0.707f, -4.0f);

        fxdsp::BiquadFilter mono_l1(fxdsp::BIQUAD_PEAKING_EQ, fs, 400.0f, 1.4f, 6.0f);
        fxdsp::BiquadFilter mono_l2(fxdsp::BIQUAD_HIGH_SHELF, fs, 4000.0f, 0.707f, -4.0f);
        fxdsp::BiquadFilter mono_r1(fxdsp::BIQUAD_PEAKING_EQ, fs, 400.0f, 1.4f, 6.0f);
        fxdsp::BiquadFilter mono_r2(fxdsp::BIQUAD_HIGH_SHELF, fs, 4000.0f, 0.707f, -4.0f);

        std::vector<float> buf(frames * 2, 0.0f);
        std::vector<float> ref_l(frames, 0.0f);
        std::vector<float> ref_r(frames, 0.0f);
        for (std::size_t i = 0; i < frames; ++i) {
            float l = static_cast<float>(0.4 * std::sin(2.0 * kPi * 350.0 * i / fs));
            float r = static_cast<float>(0.3 * std::sin(2.0 * kPi * 5200.0 * i / fs));
            buf[i * 2] = l;
            buf[i * 2 + 1] = r;
            ref_l[i] = mono_l2.process_sample(mono_l1.process_sample(l));
            ref_r[i] = mono_r2.process_sample(mono_r1.process_sample(r));
        }

        stereo.process_interleaved(buf.data(), frames);
        float max_err = 0.0f;
        for (std::size_t i = 0; i < frames; ++i) {
            max_err = std::max(max_err, std::fabs(buf[i * 2] - ref_l[i]));
            max_err = std::max(max_err, std::fabs(buf[i * 2 + 1] - ref_r[i]));
        }
        bool ok = (max_err == 0.0f);
        push_test(report, "stereo", "Interleaved stereo matches independent mono L/R", ok,
                  "max_abs_err=" + fmt_float(max_err, 8));
    }

    // 2. Zero cross-channel leakage (impulse on L, silence on R)
    {
        StereoBiquadChain stereo;
        stereo.add_band(fxdsp::BIQUAD_LOW_PASS, fs, 1000.0f, 2.0f, 0.0f);
        std::vector<float> buf(frames * 2, 0.0f);
        buf[0] = 1.0f; // Impulse on L only
        stereo.process_interleaved(buf.data(), frames);

        float max_r = 0.0f;
        float max_l = 0.0f;
        for (std::size_t i = 0; i < frames; ++i) {
            max_l = std::max(max_l, std::fabs(buf[i * 2]));
            max_r = std::max(max_r, std::fabs(buf[i * 2 + 1]));
        }
        bool ok = (max_l > 0.001f) && (max_r == 0.0f);
        push_test(report, "stereo", "Channel isolation (L impulse, R silence)", ok,
                  "max|L|=" + fmt_float(max_l, 5) + ", max|R|=" + fmt_float(max_r, 8));
    }

    // 3. Reset clears state independently without altering coefficients
    {
        StereoBiquadChain stereo;
        stereo.add_band(fxdsp::BIQUAD_PEAKING_EQ, fs, 1000.0f, 2.0f, 9.0f);
        std::vector<float> warm(256 * 2, 0.5f);
        stereo.process_interleaved(warm.data(), 256);
        stereo.reset();
        std::vector<float> sil(256 * 2, 0.0f);
        stereo.process_interleaved(sil.data(), 256);
        float max_after = 0.0f;
        for (float v : sil) {
            max_after = std::max(max_after, std::fabs(v));
        }
        push_test(report, "stereo", "reset() clears IIR delay state", max_after == 0.0f,
                  "max|out| on silence after reset=" + fmt_float(max_after, 8));
    }
}

void run_transition_tests(SuiteReport& report) {
    constexpr float fs = 48000.0f;
    constexpr int total = 4096;
    constexpr int switch_idx = 2048;

    auto measure_switch = [&](const std::string& scenario,
                              fxdsp::BiquadFilterType t1, float fc1, float q1, float g1,
                              fxdsp::BiquadFilterType t2, float fc2, float q2, float g2,
                              double sine_hz, const std::string& note) {
        std::unique_ptr<fxdsp::BiquadFilter> f = std::make_unique<fxdsp::BiquadFilter>(t1, fs, fc1, q1, g1);
        float prev_y = 0.0f;
        float baseline_max_step = 0.0f;
        float transition_step = 0.0f;
        float post_first = 0.0f;

        for (int i = 0; i < total; ++i) {
            float x = static_cast<float>(0.5 * std::sin(2.0 * kPi * sine_hz * i / fs));
            if (i == switch_idx) {
                // Mirrors upstream ParametricEqEffect::update_filter replacement pattern.
                f = std::make_unique<fxdsp::BiquadFilter>(t2, fs, fc2, q2, g2);
            }
            float y = f->process_sample(x);
            float step = std::fabs(y - prev_y);
            if (i >= switch_idx - 512 && i < switch_idx) {
                baseline_max_step = std::max(baseline_max_step, step);
            } else if (i == switch_idx) {
                transition_step = step;
                post_first = y;
            }
            prev_y = y;
        }
        float ratio = (baseline_max_step > 1e-6f) ? (transition_step / baseline_max_step) : 0.0f;
        report.transitions.push_back(TransitionMeasurement{
            scenario, transition_step, baseline_max_step, ratio, post_first, note
        });
    };

    measure_switch(
        "Peaking EQ 1 kHz: 0 dB -> +12 dB (replacement API, zeroed state)",
        fxdsp::BIQUAD_PEAKING_EQ, 1000.0f, 1.4f, 0.0f,
        fxdsp::BIQUAD_PEAKING_EQ, 1000.0f, 1.4f, 12.0f,
        1000.0,
        "State reset to 0 + instant coefficient step causes audible click/discontinuity."
    );
    measure_switch(
        "Low-pass cutoff jump: 300 Hz -> 4000 Hz (replacement API, zeroed state)",
        fxdsp::BIQUAD_LOW_PASS, 300.0f, 0.707f, 0.0f,
        fxdsp::BIQUAD_LOW_PASS, 4000.0f, 0.707f, 0.0f,
        1000.0,
        "No coefficient interpolation or state preservation in BiquadFilter/ParametricEqEffect."
    );
    measure_switch(
        "Peaking EQ 1 kHz: +12 dB -> -12 dB (worst-case polarity/gain flip)",
        fxdsp::BIQUAD_PEAKING_EQ, 1000.0f, 2.0f, 12.0f,
        fxdsp::BIQUAD_PEAKING_EQ, 1000.0f, 2.0f, -12.0f,
        1000.0,
        "Large discontinuity confirms external parameter smoothing/crossfade is required."
    );

    bool measured_all = report.transitions.size() == 3;
    float worst_ratio = 0.0f;
    for (const auto& t : report.transitions) {
        worst_ratio = std::max(worst_ratio, t.jump_ratio);
    }
    push_test(report, "transitions", "Discontinuity measured under replacement API",
              measured_all,
              "worst_jump_ratio=" + fmt_float(worst_ratio, 2) + "x baseline sample step (no built-in smoothing)");

    report.findings.push_back(DiagnosticFinding{
        "LIMITATION", "parameter_transitions",
        "Upstream ParametricEqEffect::update_filter constructs a new std::unique_ptr<BiquadFilter>, "
        "which resets delay state (x1,y1,x2,y2=0) and switches coefficients instantaneously with no smoothing. "
        "Measured worst step jump: " + fmt_float(worst_ratio, 2) + "x normal signal slope."
    });
}

void run_realtime_safety_tests(SuiteReport& report) {
    // 1. Steady-state process_sample (100,000 samples)
    {
        fxdsp::BiquadFilter f(fxdsp::BIQUAD_PEAKING_EQ, 48000.0f, 1000.0f, 1.5f, 6.0f);
        float acc = 0.0f;
        ScopedAllocTracker tracker;
        for (int i = 0; i < 100000; ++i) {
            float x = static_cast<float>(0.25 * (i % 64) / 64.0);
            acc += f.process_sample(x);
        }
        auto c = tracker.snapshot();
        do_not_optimize(acc);
        bool ok = (c.new_calls == 0 && c.delete_calls == 0);
        report.rt_safety.push_back(RealTimeMeasurement{
            "process_sample() x100,000 (steady state)",
            c.new_calls, c.delete_calls, c.bytes_allocated, ok,
            ok ? "Pure Direct Form I arithmetic; zero heap activity." : "UNEXPECTED allocation!"
        });
        push_test(report, "realtime_safety", "Zero allocations in process_sample()", ok,
                  "new=" + std::to_string(c.new_calls) + ", delete=" + std::to_string(c.delete_calls));
    }

    // 2. Stack construction + destruction
    {
        ScopedAllocTracker tracker;
        {
            fxdsp::BiquadFilter f(fxdsp::BIQUAD_LOW_SHELF, 48000.0f, 200.0f, 0.707f, 6.0f);
            float y = f.process_sample(0.5f);
            do_not_optimize(y);
        }
        auto c = tracker.snapshot();
        bool ok = (c.new_calls == 0 && c.delete_calls == 0);
        report.rt_safety.push_back(RealTimeMeasurement{
            "BiquadFilter stack ctor + dtor",
            c.new_calls, c.delete_calls, c.bytes_allocated, ok,
            "No heap allocation, though uses trig/pow/sqrt in ctor (best computed off audio thread)."
        });
    }

    // 3. reset()
    {
        fxdsp::BiquadFilter f(fxdsp::BIQUAD_HIGH_PASS, 48000.0f, 120.0f, 0.707f, 0.0f);
        ScopedAllocTracker tracker;
        f.reset();
        auto c = tracker.snapshot();
        report.rt_safety.push_back(RealTimeMeasurement{
            "BiquadFilter::reset()",
            c.new_calls, c.delete_calls, c.bytes_allocated,
            c.new_calls == 0 && c.delete_calls == 0,
            "Clears 4 floats (x1, y1, x2, y2). Note: upstream ParametricEqEffect::reset() has a bug calling unique_ptr::reset()!"
        });
    }

    // 4. Simulated ParametricEqEffect::update_filter replacement (std::make_unique)
    {
        auto slot = std::make_unique<fxdsp::BiquadFilter>(fxdsp::BIQUAD_PEAKING_EQ, 48000.0f, 1000.0f, 1.0f, 0.0f);
        ScopedAllocTracker tracker;
        auto replacement = std::make_unique<fxdsp::BiquadFilter>(fxdsp::BIQUAD_PEAKING_EQ, 48000.0f, 1000.0f, 1.0f, 6.0f);
        slot.swap(replacement);
        replacement.reset();
        auto c = tracker.snapshot();
        do_not_optimize(slot);
        report.rt_safety.push_back(RealTimeMeasurement{
            "update_filter() replacement (std::make_unique + swap + free)",
            c.new_calls, c.delete_calls, c.bytes_allocated,
            c.new_calls == 0 && c.delete_calls == 0,
            "NOT RT-safe: allocates & frees BiquadFilter on heap and is non-atomic."
        });
    }

    // 5. gen_graph() UI frequency curve helper
    {
        fxdsp::BiquadFilter f(fxdsp::BIQUAD_PEAKING_EQ, 48000.0f, 1000.0f, 1.0f, 6.0f);
        ScopedAllocTracker tracker;
        std::vector<float> x(256, 0.0f);
        std::vector<float> y(256, 0.0f);
        f.gen_graph(x, y, 24000.0f);
        auto c = tracker.snapshot();
        do_not_optimize(y);
        report.rt_safety.push_back(RealTimeMeasurement{
            "gen_graph(256 pts) incl. caller vector alloc",
            c.new_calls, c.delete_calls, c.bytes_allocated,
            c.new_calls == 0 && c.delete_calls == 0,
            "UI-only helper using pow/log2/complex exp; must remain off audio thread."
        });
    }

    report.findings.push_back(DiagnosticFinding{
        "LIMITATION", "thread_safety",
        "BiquadFilter has no mutex, atomic, or lock-free double-buffering. Concurrent calls to "
        "process_sample() and replacement/reset() constitute a data race in C++20. "
        "An AURALIS wrapper should compute coefficients off-thread and swap atomically/lock-free "
        "(e.g., SPSC queue or double-buffered coefficient struct) with parameter ramping."
    });
}

void run_benchmarks(SuiteReport& report, int sample_rate, int iterations) {
    const std::array<int, 5> filter_counts = {1, 4, 8, 12, 16};
    const std::array<int, 4> block_sizes = {64, 128, 256, 512};

    bool all_met_deadline = true;
    int total_cells = 0;

    for (int fc : filter_counts) {
        for (int bs : block_sizes) {
            StereoBiquadChain chain;
            for (int b = 0; b < fc; ++b) {
                float freq = 60.0f * std::pow(1.45f, static_cast<float>(b));
                if (freq > sample_rate * 0.42f) {
                    freq = sample_rate * 0.42f;
                }
                float gain = (b % 2 == 0) ? 3.0f : -2.5f;
                chain.add_band(fxdsp::BIQUAD_PEAKING_EQ, static_cast<float>(sample_rate), freq, 1.4f, gain);
            }

            std::vector<float> pcm(static_cast<std::size_t>(bs) * 2, 0.0f);
            for (int i = 0; i < bs; ++i) {
                pcm[static_cast<std::size_t>(i) * 2] = static_cast<float>(0.25 * std::sin(2.0 * kPi * 440.0 * i / sample_rate));
                pcm[static_cast<std::size_t>(i) * 2 + 1] = static_cast<float>(0.25 * std::cos(2.0 * kPi * 880.0 * i / sample_rate));
            }

            // Warm-up
            for (int w = 0; w < 10; ++w) {
                chain.process_interleaved(pcm.data(), static_cast<std::size_t>(bs));
            }

            std::vector<double> timings_us;
            timings_us.reserve(static_cast<std::size_t>(iterations));

            for (int it = 0; it < iterations; ++it) {
                // Keep input bounded and non-constant without contaminating timing measurement.
                pcm[0] = static_cast<float>(0.25 * ((it & 1) ? 1.0 : -1.0));
                auto t0 = std::chrono::steady_clock::now();
                chain.process_interleaved(pcm.data(), static_cast<std::size_t>(bs));
                auto t1 = std::chrono::steady_clock::now();
                double us = std::chrono::duration<double, std::micro>(t1 - t0).count();
                timings_us.push_back(us);
                float guard = pcm[static_cast<std::size_t>(bs) * 2 - 1];
                do_not_optimize(guard);
            }

            std::sort(timings_us.begin(), timings_us.end());
            double sum = std::accumulate(timings_us.begin(), timings_us.end(), 0.0);
            double mean_us = sum / static_cast<double>(timings_us.size());
            std::size_t p95_idx = static_cast<std::size_t>(std::ceil(0.95 * static_cast<double>(timings_us.size()))) - 1;
            p95_idx = std::min(p95_idx, timings_us.size() - 1);
            double p95_us = timings_us[p95_idx];
            double max_us = timings_us.back();
            double budget_us = (static_cast<double>(bs) / static_cast<double>(sample_rate)) * 1e6;
            double mean_pct = (mean_us / budget_us) * 100.0;
            double max_pct = (max_us / budget_us) * 100.0;
            bool meets = mean_us < budget_us;
            if (!meets) {
                all_met_deadline = false;
            }
            ++total_cells;

            report.benchmarks.push_back(BenchmarkRow{
                sample_rate, fc, bs, iterations,
                mean_us, p95_us, max_us, budget_us,
                mean_pct, max_pct, meets
            });
        }
    }

    push_test(report, "performance",
              "Stereo benchmark grid (" + std::to_string(total_cells) + " cells @ " + std::to_string(sample_rate) + " Hz)",
              all_met_deadline,
              all_met_deadline ? "All mean processing times within real-time buffer budget"
                               : "One or more cells exceeded real-time buffer budget");
}

} // namespace

// StereoBiquadChain implementation
void StereoBiquadChain::add_band(fxdsp::BiquadFilterType type, float sample_rate,
                                 float center_freq, float q, float gain_db) {
    left_.emplace_back(type, sample_rate, center_freq, q, gain_db);
    right_.emplace_back(type, sample_rate, center_freq, q, gain_db);
}

void StereoBiquadChain::replace_band(std::size_t idx, fxdsp::BiquadFilterType type,
                                     float sample_rate, float center_freq,
                                     float q, float gain_db) {
    left_.at(idx) = fxdsp::BiquadFilter(type, sample_rate, center_freq, q, gain_db);
    right_.at(idx) = fxdsp::BiquadFilter(type, sample_rate, center_freq, q, gain_db);
}

void StereoBiquadChain::clear() {
    left_.clear();
    right_.clear();
}

void StereoBiquadChain::reset() {
    for (auto& f : left_) {
        f.reset();
    }
    for (auto& f : right_) {
        f.reset();
    }
}

void StereoBiquadChain::process_interleaved(float* interleaved_pcm, std::size_t frames) {
    const std::size_t bands = left_.size();
    for (std::size_t i = 0; i < frames; ++i) {
        float l = interleaved_pcm[i * 2];
        float r = interleaved_pcm[i * 2 + 1];
        for (std::size_t b = 0; b < bands; ++b) {
            l = left_[b].process_sample(l);
            r = right_[b].process_sample(r);
        }
        interleaved_pcm[i * 2] = l;
        interleaved_pcm[i * 2 + 1] = r;
    }
}

fxdsp::BiquadFilter& StereoBiquadChain::left_band(std::size_t idx) {
    return left_.at(idx);
}

fxdsp::BiquadFilter& StereoBiquadChain::right_band(std::size_t idx) {
    return right_.at(idx);
}

std::size_t StereoBiquadChain::band_count() const {
    return left_.size();
}

SuiteReport run_full_suite(int primary_bench_sample_rate, int bench_iterations) {
    SuiteReport report;
    report.platform = detect_platform();
    report.abi = detect_abi();
    report.compiler = detect_compiler();

    run_filter_correctness_tests(report);
    run_frequency_response_tests(report);
    run_stability_tests(report);
    run_stereo_tests(report);
    run_transition_tests(report);
    run_realtime_safety_tests(report);
    run_benchmarks(report, primary_bench_sample_rate, bench_iterations);

    report.overall_pass = (report.failed_checks == 0 && report.total_checks > 0);
    return report;
}

std::string format_report_json(const SuiteReport& r) {
    std::ostringstream os;
    os << std::fixed << std::setprecision(4);
    os << "{\n";
    os << "  \"overall_pass\": " << (r.overall_pass ? "true" : "false") << ",\n";
    os << "  \"fxdsp_repo\": \"" << json_escape(kFxdspRepo) << "\",\n";
    os << "  \"fxdsp_revision\": \"" << json_escape(kFxdspRevision) << "\",\n";
    os << "  \"fxdsp_license\": \"" << json_escape(kFxdspLicense) << "\",\n";
    os << "  \"platform\": \"" << json_escape(r.platform) << "\",\n";
    os << "  \"abi\": \"" << json_escape(r.abi) << "\",\n";
    os << "  \"compiler\": \"" << json_escape(r.compiler) << "\",\n";
    os << "  \"total_checks\": " << r.total_checks << ",\n";
    os << "  \"passed_checks\": " << r.passed_checks << ",\n";
    os << "  \"failed_checks\": " << r.failed_checks << ",\n";

    os << "  \"tests\": [\n";
    for (std::size_t i = 0; i < r.tests.size(); ++i) {
        const auto& t = r.tests[i];
        os << "    {\"category\": \"" << json_escape(t.category)
           << "\", \"name\": \"" << json_escape(t.name)
           << "\", \"passed\": " << (t.passed ? "true" : "false")
           << ", \"detail\": \"" << json_escape(t.detail) << "\"}"
           << (i + 1 < r.tests.size() ? "," : "") << "\n";
    }
    os << "  ],\n";

    os << "  \"freq_responses\": [\n";
    for (std::size_t i = 0; i < r.freq_responses.size(); ++i) {
        const auto& f = r.freq_responses[i];
        os << "    {\"sample_rate\": " << f.sample_rate
           << ", \"filter_type\": \"" << json_escape(f.filter_type)
           << "\", \"center_freq_hz\": " << f.center_freq_hz
           << ", \"q\": " << f.q
           << ", \"gain_db\": " << f.gain_db
           << ", \"measured_low_db\": " << f.measured_low_db
           << ", \"measured_center_db\": " << f.measured_center_db
           << ", \"measured_high_db\": " << f.measured_high_db
           << ", \"graph_center_db\": " << f.graph_center_db
           << ", \"passed\": " << (f.passed ? "true" : "false") << "}"
           << (i + 1 < r.freq_responses.size() ? "," : "") << "\n";
    }
    os << "  ],\n";

    os << "  \"transitions\": [\n";
    for (std::size_t i = 0; i < r.transitions.size(); ++i) {
        const auto& t = r.transitions[i];
        os << "    {\"scenario\": \"" << json_escape(t.scenario)
           << "\", \"peak_step_delta\": " << t.peak_step_delta
           << ", \"baseline_step_delta\": " << t.baseline_step_delta
           << ", \"jump_ratio\": " << t.jump_ratio
           << ", \"post_update_first_sample\": " << t.post_update_first_sample
           << ", \"note\": \"" << json_escape(t.note) << "\"}"
           << (i + 1 < r.transitions.size() ? "," : "") << "\n";
    }
    os << "  ],\n";

    os << "  \"rt_safety\": [\n";
    for (std::size_t i = 0; i < r.rt_safety.size(); ++i) {
        const auto& m = r.rt_safety[i];
        os << "    {\"operation\": \"" << json_escape(m.operation)
           << "\", \"new_calls\": " << m.new_calls
           << ", \"delete_calls\": " << m.delete_calls
           << ", \"bytes_allocated\": " << m.bytes_allocated
           << ", \"rt_safe_alloc\": " << (m.rt_safe_alloc ? "true" : "false")
           << ", \"note\": \"" << json_escape(m.note) << "\"}"
           << (i + 1 < r.rt_safety.size() ? "," : "") << "\n";
    }
    os << "  ],\n";

    os << "  \"benchmarks\": [\n";
    for (std::size_t i = 0; i < r.benchmarks.size(); ++i) {
        const auto& b = r.benchmarks[i];
        os << "    {\"sample_rate\": " << b.sample_rate
           << ", \"filter_count\": " << b.filter_count
           << ", \"block_size_frames\": " << b.block_size_frames
           << ", \"iterations\": " << b.iterations
           << ", \"mean_us\": " << b.mean_us
           << ", \"p95_us\": " << b.p95_us
           << ", \"max_us\": " << b.max_us
           << ", \"budget_us\": " << b.budget_us
           << ", \"mean_budget_pct\": " << b.mean_budget_pct
           << ", \"max_budget_pct\": " << b.max_budget_pct
           << ", \"meets_deadline\": " << (b.meets_deadline ? "true" : "false") << "}"
           << (i + 1 < r.benchmarks.size() ? "," : "") << "\n";
    }
    os << "  ],\n";

    os << "  \"findings\": [\n";
    for (std::size_t i = 0; i < r.findings.size(); ++i) {
        const auto& d = r.findings[i];
        os << "    {\"severity\": \"" << json_escape(d.severity)
           << "\", \"area\": \"" << json_escape(d.area)
           << "\", \"message\": \"" << json_escape(d.message) << "\"}"
           << (i + 1 < r.findings.size() ? "," : "") << "\n";
    }
    os << "  ]\n";
    os << "}\n";
    return os.str();
}

std::string format_report_markdown(const SuiteReport& r) {
    std::ostringstream os;
    os << "# FXDSP BiquadFilter Feasibility Run\n\n";
    os << "- Status: **" << (r.overall_pass ? "PASS" : "FAIL") << "** ("
       << r.passed_checks << "/" << r.total_checks << " checks passed)\n";
    os << "- Platform / ABI: `" << r.platform << "` / `" << r.abi << "`\n";
    os << "- Compiler: `" << r.compiler << "`\n";
    os << "- FXDSP Revision: `" << kFxdspRevision << "` (`" << kFxdspLicense << "`)\n\n";

    os << "## Test Checks\n\n| Category | Test | Result | Detail |\n|---|---|---|---|\n";
    for (const auto& t : r.tests) {
        os << "| " << t.category << " | " << t.name << " | "
           << (t.passed ? "PASS" : "FAIL") << " | " << t.detail << " |\n";
    }

    os << "\n## Parameter Transitions\n\n| Scenario | Baseline Step | Peak Step | Jump Ratio | Notes |\n|---|---:|---:|---:|---|\n";
    for (const auto& t : r.transitions) {
        os << "| " << t.scenario << " | " << fmt_float(t.baseline_step_delta, 4)
           << " | " << fmt_float(t.peak_step_delta, 4)
           << " | " << fmt_float(t.jump_ratio, 2) << "x | " << t.note << " |\n";
    }

    os << "\n## Real-Time Safety (Allocation Measurements)\n\n| Operation | new() | delete() | Bytes | Zero-Alloc? | Note |\n|---|---:|---:|---:|---|---|\n";
    for (const auto& m : r.rt_safety) {
        os << "| " << m.operation << " | " << m.new_calls << " | " << m.delete_calls
           << " | " << m.bytes_allocated << " | " << (m.rt_safe_alloc ? "YES" : "NO")
           << " | " << m.note << " |\n";
    }

    os << "\n## Stereo Benchmarks (" << (r.benchmarks.empty() ? 0 : r.benchmarks[0].sample_rate)
       << " Hz)\n\n| Filters | Block (frames) | Budget (us) | Mean (us) | p95 (us) | Max (us) | Mean % | Max % |\n|---:|---:|---:|---:|---:|---:|---:|---:|\n";
    for (const auto& b : r.benchmarks) {
        os << "| " << b.filter_count << " | " << b.block_size_frames
           << " | " << fmt_float(b.budget_us, 1)
           << " | " << fmt_float(b.mean_us, 2)
           << " | " << fmt_float(b.p95_us, 2)
           << " | " << fmt_float(b.max_us, 2)
           << " | " << fmt_float(b.mean_budget_pct, 2) << "%"
           << " | " << fmt_float(b.max_budget_pct, 2) << "% |\n";
    }

    os << "\n## Findings & Limitations\n\n";
    for (const auto& d : r.findings) {
        os << "- **[" << d.severity << "] " << d.area << "**: " << d.message << "\n";
    }
    return os.str();
}

std::string format_report_text(const SuiteReport& r) {
    std::ostringstream os;
    os << "=== FXDSP BiquadFilter Feasibility Suite ===\n";
    os << "Result: " << (r.overall_pass ? "PASS" : "FAIL")
       << " (" << r.passed_checks << "/" << r.total_checks << " passed)\n";
    os << "Platform: " << r.platform << " | ABI: " << r.abi << " | Compiler: " << r.compiler << "\n";
    os << "FXDSP Revision: " << kFxdspRevision << "\n\n";
    for (const auto& t : r.tests) {
        os << "[" << (t.passed ? "PASS" : "FAIL") << "] " << t.category << " :: "
           << t.name << " — " << t.detail << "\n";
    }
    os << "\n--- Parameter Transitions ---\n";
    for (const auto& t : r.transitions) {
        os << "* " << t.scenario << ": step=" << fmt_float(t.peak_step_delta, 4)
           << " (baseline=" << fmt_float(t.baseline_step_delta, 4)
           << ", ratio=" << fmt_float(t.jump_ratio, 2) << "x)\n";
    }
    os << "\n--- RT Safety Allocations ---\n";
    for (const auto& m : r.rt_safety) {
        os << "* " << m.operation << ": new=" << m.new_calls
           << ", delete=" << m.delete_calls << ", bytes=" << m.bytes_allocated << "\n";
    }
    os << "\n--- Stereo Benchmarks ---\n";
    for (const auto& b : r.benchmarks) {
        os << "* " << b.filter_count << " filters x " << b.block_size_frames
           << " frames: mean=" << fmt_float(b.mean_us, 2)
           << "us, p95=" << fmt_float(b.p95_us, 2)
           << "us, max=" << fmt_float(b.max_us, 2)
           << "us / budget=" << fmt_float(b.budget_us, 1)
           << "us (" << fmt_float(b.mean_budget_pct, 2) << "%)\n";
    }
    os << "\n--- Findings ---\n";
    for (const auto& d : r.findings) {
        os << "[" << d.severity << "] " << d.area << ": " << d.message << "\n";
    }
    return os.str();
}

} // namespace auralis::feasibility
