#include "auralis_eq_coefficients.hpp"
#include "auralis_eq_engine.hpp"
#include "auralis_eq_kernel.hpp"
#include "auralis_eq_queue.hpp"
#include "auralis_eq_types.hpp"
#include "alloc_tracker.hpp"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <functional>
#include <iomanip>
#include <iostream>
#include <limits>
#include <memory>
#include <numeric>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

namespace {

using namespace auralis::eq;
using auralis::feasibility::ScopedAllocTracker;

constexpr double kPi = 3.1415926535897932384626433832795;

// Documented numerical tolerances:
// - Double-precision TDF-II with float I/O conversion has ~1e-7 relative noise floor.
// - Finite sine RMS over settled cycles adds minor spectral leakage (~0.02-0.1 dB).
// - Band-edge / low-frequency filters at 192 kHz require slightly longer warmup.
constexpr double kPassbandTolDb = 0.25;
constexpr double kCenterGainTolDb = 0.30;
constexpr double kRefAgreementTolDb = 0.25;
constexpr double kStopbandMinAttenDb = -35.0;
constexpr double kAllPassTolDb = 0.05;

struct TestResult {
    std::string section;
    std::string name;
    bool passed = false;
    std::string detail;
};

struct TransitionStats {
    std::string scenario;
    double baseline_max_step = 0.0;
    double post_max_step = 0.0;
    double transition_max_step = 0.0;
    double step_ratio = 0.0;
    double vs_envelope_ratio = 0.0;
    double peak_out = 0.0;
    double rms_out = 0.0;
    double baseline_peak = 0.0;
    double baseline_rms = 0.0;
    double temporary_gain_overshoot_db = 0.0;
    std::size_t transition_frames_observed = 0;
    bool finite_ok = false;
    bool no_instability = false;
    std::string note;
};

struct BenchRow {
    std::string workload;
    int sample_rate = 0;
    int filter_count = 0;
    int block_size = 0;
    int iterations = 0;
    double mean_us = 0.0;
    double p95_us = 0.0;
    double max_us = 0.0;
    double budget_us = 0.0;
    double mean_budget_pct = 0.0;
    double max_budget_pct = 0.0;
};

struct AllocRow {
    std::string operation;
    std::uint64_t new_calls = 0;
    std::uint64_t delete_calls = 0;
    std::uint64_t bytes = 0;
    bool ok = false;
};

struct SuiteData {
    std::vector<TestResult> tests;
    std::vector<TransitionStats> transitions;
    std::vector<AllocRow> allocs;
    std::vector<BenchRow> benches;
    int passed = 0;
    int failed = 0;
    bool tsan_enabled = false;
};

template <typename T>
inline void do_not_optimize(T& value) {
#if defined(__GNUC__) || defined(__clang__)
    asm volatile("" : "+r,m"(value) : : "memory");
#else
    volatile auto sink = value;
    (void)sink;
#endif
}

std::string fmt(double v, int p = 3) {
    if (std::isnan(v)) return "NaN";
    if (std::isinf(v)) return (v > 0) ? "Inf" : "-Inf";
    std::ostringstream os;
    os << std::fixed << std::setprecision(p) << v;
    return os.str();
}

void record(SuiteData& d, const std::string& section, const std::string& name,
            bool ok, const std::string& detail) {
    d.tests.push_back(TestResult{section, name, ok, detail});
    if (ok) {
        ++d.passed;
    } else {
        ++d.failed;
    }
}

bool approx(double a, double b, double tol) {
    return std::isfinite(a) && std::isfinite(b) && std::fabs(a - b) <= tol;
}

// Measures steady-state sine RMS gain (dB) through a full AuralisEqEngine instance.
double measure_engine_gain_db(const FilterParams& p, double test_freq_hz,
                              std::size_t warmup_frames, std::size_t meas_frames) {
    auto engine = std::make_unique<AuralisEqEngine>();
    engine->request_transition_frames(0); // Instant settle for steady-state measurement.
    if (engine->publish_band_params(0, p) != ValidationError::None) {
        return std::numeric_limits<double>::quiet_NaN();
    }

    const std::size_t block = 256;
    std::vector<float> buf(block * 2, 0.0f);
    double sum_in_sq = 0.0;
    double sum_out_sq = 0.0;
    std::size_t total = warmup_frames + meas_frames;
    std::size_t idx = 0;
    constexpr double amp = 0.10; // Keep +12 dB Q=4 BP peak (0.40) inside SoftLimiter linear knee (0.90).

    while (idx < total) {
        std::size_t n = std::min(block, total - idx);
        for (std::size_t i = 0; i < n; ++i) {
            double ph = 2.0 * kPi * test_freq_hz * static_cast<double>(idx + i) / p.sample_rate_hz;
            float s = static_cast<float>(amp * std::sin(ph));
            buf[i * 2] = s;
            buf[i * 2 + 1] = s;
        }
        engine->process_interleaved(buf.data(), n);
        for (std::size_t i = 0; i < n; ++i) {
            if (idx + i >= warmup_frames) {
                double ph = 2.0 * kPi * test_freq_hz * static_cast<double>(idx + i) / p.sample_rate_hz;
                double in = static_cast<double>(static_cast<float>(amp * std::sin(ph)));
                double out = static_cast<double>(buf[i * 2]);
                sum_in_sq += in * in;
                sum_out_sq += out * out;
            }
        }
        idx += n;
    }

    double rms_in = std::sqrt(sum_in_sq / static_cast<double>(meas_frames));
    double rms_out = std::sqrt(sum_out_sq / static_cast<double>(meas_frames));
    double ratio = (rms_in > 0.0) ? (rms_out / rms_in) : 0.0;
    return (ratio <= 1e-12) ? -240.0 : 20.0 * std::log10(ratio);
}

void run_correctness_tests(SuiteData& d) {
    const std::array<double, 4> sample_rates = {44100.0, 48000.0, 96000.0, 192000.0};
    constexpr double q_butter = 0.70710678118654757;

    for (double fs : sample_rates) {
        std::size_t warmup = static_cast<std::size_t>(std::max(8192.0, fs * 0.25));
        std::size_t meas = static_cast<std::size_t>(std::max(8192.0, fs * 0.15));
        std::string sr_tag = " @ " + std::to_string(static_cast<int>(fs)) + " Hz";

        // 1. Low-pass @ 1 kHz
        {
            FilterParams p{FilterType::LowPass, fs, 1000.0, q_butter, 0.0, true};
            auto c = compute_biquad_coefficients(p);
            double low = measure_engine_gain_db(p, 100.0, warmup, meas);
            double fc = measure_engine_gain_db(p, 1000.0, warmup, meas);
            double high = measure_engine_gain_db(p, 10000.0, warmup, meas);
            double ref_fc = evaluate_magnitude_db(c.coeffs, fs, 1000.0);
            bool ok = c.ok() && approx(low, 0.0, kPassbandTolDb) &&
                      approx(fc, -3.01, kCenterGainTolDb) &&
                      (high < kStopbandMinAttenDb) &&
                      approx(fc, ref_fc, kRefAgreementTolDb);
            record(d, "correctness", "LowPass 1kHz" + sr_tag, ok,
                   "100Hz=" + fmt(low, 2) + "dB, 1kHz=" + fmt(fc, 2) + "dB (ref " + fmt(ref_fc, 2) + "), 10kHz=" + fmt(high, 2) + "dB");
        }

        // 2. High-pass @ 1 kHz
        {
            FilterParams p{FilterType::HighPass, fs, 1000.0, q_butter, 0.0, true};
            auto c = compute_biquad_coefficients(p);
            double low = measure_engine_gain_db(p, 100.0, warmup, meas);
            double fc = measure_engine_gain_db(p, 1000.0, warmup, meas);
            double high = measure_engine_gain_db(p, 10000.0, warmup, meas);
            double ref_fc = evaluate_magnitude_db(c.coeffs, fs, 1000.0);
            bool ok = c.ok() && (low < kStopbandMinAttenDb) &&
                      approx(fc, -3.01, kCenterGainTolDb) &&
                      approx(high, 0.0, kPassbandTolDb) &&
                      approx(fc, ref_fc, kRefAgreementTolDb);
            record(d, "correctness", "HighPass 1kHz" + sr_tag, ok,
                   "100Hz=" + fmt(low, 2) + "dB, 1kHz=" + fmt(fc, 2) + "dB (ref " + fmt(ref_fc, 2) + "), 10kHz=" + fmt(high, 2) + "dB");
        }

        // 3. Band-pass (Peak = Q = 4.0 -> +12.04 dB)
        {
            FilterParams p{FilterType::BandPassPeakQ, fs, 1000.0, 4.0, 0.0, true};
            auto c = compute_biquad_coefficients(p);
            double exp_pk = 20.0 * std::log10(4.0);
            double low = measure_engine_gain_db(p, 100.0, warmup, meas);
            double ctr = measure_engine_gain_db(p, 1000.0, warmup, meas);
            double high = measure_engine_gain_db(p, 10000.0, warmup, meas);
            double ref_ctr = evaluate_magnitude_db(c.coeffs, fs, 1000.0);
            bool ok = c.ok() && approx(ctr, exp_pk, kCenterGainTolDb) &&
                      approx(ctr, ref_ctr, kRefAgreementTolDb) &&
                      (low < ctr - 25.0) && (high < ctr - 25.0);
            record(d, "correctness", "BandPassPeakQ 1kHz Q=4" + sr_tag, ok,
                   "100Hz=" + fmt(low, 2) + "dB, 1kHz=" + fmt(ctr, 2) + "dB (ref " + fmt(ref_ctr, 2) + "), 10kHz=" + fmt(high, 2) + "dB");
        }

        // 4. Band-pass (0 dB peak, Q = 4.0)
        {
            FilterParams p{FilterType::BandPassPeak0, fs, 1000.0, 4.0, 0.0, true};
            auto c = compute_biquad_coefficients(p);
            double low = measure_engine_gain_db(p, 100.0, warmup, meas);
            double ctr = measure_engine_gain_db(p, 1000.0, warmup, meas);
            double high = measure_engine_gain_db(p, 10000.0, warmup, meas);
            double ref_ctr = evaluate_magnitude_db(c.coeffs, fs, 1000.0);
            bool ok = c.ok() && approx(ctr, 0.0, kCenterGainTolDb) &&
                      approx(ctr, ref_ctr, kRefAgreementTolDb) &&
                      (low < -25.0) && (high < -25.0);
            record(d, "correctness", "BandPassPeak0 1kHz Q=4" + sr_tag, ok,
                   "100Hz=" + fmt(low, 2) + "dB, 1kHz=" + fmt(ctr, 2) + "dB (ref " + fmt(ref_ctr, 2) + "), 10kHz=" + fmt(high, 2) + "dB");
        }

        // 5. Notch @ 1 kHz, Q=4.0
        {
            FilterParams p{FilterType::Notch, fs, 1000.0, 4.0, 0.0, true};
            auto c = compute_biquad_coefficients(p);
            double low = measure_engine_gain_db(p, 100.0, warmup, meas);
            double ctr = measure_engine_gain_db(p, 1000.0, warmup * 2, meas);
            double high = measure_engine_gain_db(p, 10000.0, warmup, meas);
            bool ok = c.ok() && approx(low, 0.0, kPassbandTolDb) &&
                      (ctr < -40.0) && approx(high, 0.0, kPassbandTolDb);
            record(d, "correctness", "Notch 1kHz Q=4" + sr_tag, ok,
                   "100Hz=" + fmt(low, 2) + "dB, 1kHz=" + fmt(ctr, 2) + "dB, 10kHz=" + fmt(high, 2) + "dB");
        }

        // 6. All-pass @ 1 kHz, Q=1.0
        {
            FilterParams p{FilterType::AllPass, fs, 1000.0, 1.0, 0.0, true};
            auto c = compute_biquad_coefficients(p);
            double low = measure_engine_gain_db(p, 100.0, warmup, meas);
            double ctr = measure_engine_gain_db(p, 1000.0, warmup, meas);
            double high = measure_engine_gain_db(p, 10000.0, warmup, meas);
            bool ok = c.ok() && approx(low, 0.0, kAllPassTolDb) &&
                      approx(ctr, 0.0, kAllPassTolDb) && approx(high, 0.0, kAllPassTolDb);
            record(d, "correctness", "AllPass 1kHz Q=1" + sr_tag, ok,
                   "100Hz=" + fmt(low, 3) + "dB, 1kHz=" + fmt(ctr, 3) + "dB, 10kHz=" + fmt(high, 3) + "dB");
        }

        // 7. Peaking EQ (+6 dB @ 1 kHz, Q=1.414)
        {
            FilterParams p{FilterType::PeakingEq, fs, 1000.0, 1.41421356, 6.0, true};
            auto c = compute_biquad_coefficients(p);
            double low = measure_engine_gain_db(p, 100.0, warmup, meas);
            double ctr = measure_engine_gain_db(p, 1000.0, warmup, meas);
            double high = measure_engine_gain_db(p, 10000.0, warmup, meas);
            double ref_ctr = evaluate_magnitude_db(c.coeffs, fs, 1000.0);
            bool ok = c.ok() && approx(low, 0.0, kPassbandTolDb) &&
                      approx(ctr, 6.0, kCenterGainTolDb) &&
                      approx(high, 0.0, kPassbandTolDb) &&
                      approx(ctr, ref_ctr, kRefAgreementTolDb);
            record(d, "correctness", "PeakingEq 1kHz +6dB" + sr_tag, ok,
                   "100Hz=" + fmt(low, 2) + "dB, 1kHz=" + fmt(ctr, 2) + "dB (ref " + fmt(ref_ctr, 2) + "), 10kHz=" + fmt(high, 2) + "dB");
        }

        // 8. Low shelf (+6 dB @ 250 Hz, Q=0.707)
        {
            FilterParams p{FilterType::LowShelf, fs, 250.0, q_butter, 6.0, true};
            auto c = compute_biquad_coefficients(p);
            double low = measure_engine_gain_db(p, 40.0, warmup * 2, meas);
            double mid = measure_engine_gain_db(p, 250.0, warmup * 2, meas);
            double high = measure_engine_gain_db(p, 8000.0, warmup, meas);
            double ref_mid = evaluate_magnitude_db(c.coeffs, fs, 250.0);
            bool ok = c.ok() && approx(low, 6.0, 0.4) &&
                      approx(mid, 3.0, 0.4) && approx(high, 0.0, kPassbandTolDb) &&
                      approx(mid, ref_mid, kRefAgreementTolDb);
            record(d, "correctness", "LowShelf 250Hz +6dB" + sr_tag, ok,
                   "40Hz=" + fmt(low, 2) + "dB, 250Hz=" + fmt(mid, 2) + "dB (ref " + fmt(ref_mid, 2) + "), 8kHz=" + fmt(high, 2) + "dB");
        }

        // 9. High shelf (-6 dB @ 4 kHz, Q=0.707)
        {
            FilterParams p{FilterType::HighShelf, fs, 4000.0, q_butter, -6.0, true};
            auto c = compute_biquad_coefficients(p);
            double low = measure_engine_gain_db(p, 100.0, warmup, meas);
            double mid = measure_engine_gain_db(p, 4000.0, warmup, meas);
            double high = measure_engine_gain_db(p, 16000.0, warmup, meas);
            double ref_mid = evaluate_magnitude_db(c.coeffs, fs, 4000.0);
            bool ok = c.ok() && approx(low, 0.0, kPassbandTolDb) &&
                      approx(mid, -3.0, 0.4) && approx(high, -6.0, 0.4) &&
                      approx(mid, ref_mid, kRefAgreementTolDb);
            record(d, "correctness", "HighShelf 4kHz -6dB" + sr_tag, ok,
                   "100Hz=" + fmt(low, 2) + "dB, 4kHz=" + fmt(mid, 2) + "dB (ref " + fmt(ref_mid, 2) + "), 16kHz=" + fmt(high, 2) + "dB");
        }
    }

    // Impulse response, silence, and long-duration sine (1,000,000 frames @ 48 kHz)
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(0);
        engine->publish_band_params(0, {FilterType::PeakingEq, 48000.0, 1000.0, 2.0, 6.0, true});
        std::vector<float> buf(4096 * 2, 0.0f);
        buf[0] = 1.0f;
        buf[1] = 1.0f;
        engine->process_interleaved(buf.data(), 4096);
        double peak = 0.0, tail = 0.0;
        bool finite = true;
        for (std::size_t i = 0; i < 4096; ++i) {
            float l = buf[i * 2];
            if (!std::isfinite(l)) finite = false;
            peak = std::max(peak, std::fabs(static_cast<double>(l)));
            if (i >= 3584) tail = std::max(tail, std::fabs(static_cast<double>(l)));
        }
        record(d, "correctness", "Impulse response decay (4096 frames)", finite && peak <= 10.0 && tail < 1e-5,
               "peak=" + fmt(peak, 4) + ", tail=" + fmt(tail, 7));

        // Silence after reset
        engine->reset_audio_thread();
        std::fill(buf.begin(), buf.end(), 0.0f);
        engine->process_interleaved(buf.data(), 4096);
        double max_sil = 0.0;
        for (float v : buf) max_sil = std::max(max_sil, std::fabs(static_cast<double>(v)));
        record(d, "correctness", "Silence after reset() == exact 0.0", max_sil == 0.0,
               "max|out|=" + fmt(max_sil, 9));

        // Long-duration sine (1,000,000 frames)
        engine->publish_band_params(1, {FilterType::LowShelf, 48000.0, 120.0, 0.7071, 6.0, true});
        std::vector<float> blk(512 * 2, 0.0f);
        double long_peak = 0.0;
        bool long_ok = true;
        double ph = 0.0;
        for (std::size_t done = 0; done < 1000000; done += 512) {
            for (std::size_t i = 0; i < 512; ++i) {
                double f = 40.0 + 15000.0 * (static_cast<double>(done + i) / 1000000.0);
                ph += 2.0 * kPi * f / 48000.0;
                float s = static_cast<float>(0.4 * std::sin(ph));
                blk[i * 2] = s;
                blk[i * 2 + 1] = s;
            }
            engine->process_interleaved(blk.data(), 512);
            for (float v : blk) {
                if (!std::isfinite(v) || std::fabs(v) > 20.0f) {
                    long_ok = false;
                }
                long_peak = std::max(long_peak, std::fabs(static_cast<double>(v)));
            }
        }
        record(d, "correctness", "Long-duration sine sweep (1,000,000 frames)", long_ok,
               "max|out|=" + fmt(long_peak, 4));
    }
}

void run_stability_and_invalid_tests(SuiteData& d) {
    // 1. Reject invalid parameters (NaN, Inf, zero/negative, out-of-range, bad band index)
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        const double qnan = std::numeric_limits<double>::quiet_NaN();
        const double pinf = std::numeric_limits<double>::infinity();
        const double ninf = -std::numeric_limits<double>::infinity();

        struct InvalidCase {
            const char* name;
            std::size_t band;
            FilterParams params;
            ValidationError expected;
        };
        const std::array<InvalidCase, 13> cases = {{
            {"band_index >= kMaxBands", kMaxBands, {FilterType::PeakingEq, 48000.0, 1000.0, 1.0, 0.0, true}, ValidationError::InvalidBandIndex},
            {"NaN sample rate", 0, {FilterType::LowPass, qnan, 1000.0, 0.707, 0.0, true}, ValidationError::NonFiniteParameter},
            {"Inf center freq", 0, {FilterType::LowPass, 48000.0, pinf, 0.707, 0.0, true}, ValidationError::NonFiniteParameter},
            {"-Inf Q", 0, {FilterType::LowPass, 48000.0, 1000.0, ninf, 0.0, true}, ValidationError::NonFiniteParameter},
            {"NaN gain_db", 0, {FilterType::PeakingEq, 48000.0, 1000.0, 1.0, qnan, true}, ValidationError::NonFiniteParameter},
            {"Zero sample rate", 0, {FilterType::LowPass, 0.0, 1000.0, 0.707, 0.0, true}, ValidationError::InvalidSampleRate},
            {"Negative sample rate", 0, {FilterType::LowPass, -48000.0, 1000.0, 0.707, 0.0, true}, ValidationError::InvalidSampleRate},
            {"Zero frequency", 0, {FilterType::LowPass, 48000.0, 0.0, 0.707, 0.0, true}, ValidationError::InvalidFrequency},
            {"Frequency == Nyquist", 0, {FilterType::LowPass, 48000.0, 24000.0, 0.707, 0.0, true}, ValidationError::InvalidFrequency},
            {"Frequency > Nyquist", 0, {FilterType::LowPass, 48000.0, 30000.0, 0.707, 0.0, true}, ValidationError::InvalidFrequency},
            {"Zero Q", 0, {FilterType::LowPass, 48000.0, 1000.0, 0.0, 0.0, true}, ValidationError::InvalidQ},
            {"Negative Q", 0, {FilterType::LowPass, 48000.0, 1000.0, -2.0, 0.0, true}, ValidationError::InvalidQ},
            {"Gain out of range (+40 dB)", 0, {FilterType::PeakingEq, 48000.0, 1000.0, 1.0, 40.0, true}, ValidationError::InvalidGain},
        }};

        bool all_ok = true;
        std::ostringstream detail;
        for (const auto& c : cases) {
            auto err = engine->publish_band_params(c.band, c.params);
            if (err != c.expected) {
                all_ok = false;
                detail << c.name << ": got " << validation_error_name(err)
                       << " expected " << validation_error_name(c.expected) << "; ";
            }
        }
        // Unstable poles rejected directly by Jury stability validator
        bool unstable_rejected =
            !are_coefficients_valid_and_stable({1.0, 0.0, 0.0, -2.2, 1.05}) &&
            !are_coefficients_valid_and_stable({1.0, 0.0, 0.0, 0.0, 1.0}) &&
            !are_coefficients_valid_and_stable({qnan, 0.0, 0.0, 0.0, 0.0});
        if (!unstable_rejected) {
            all_ok = false;
            detail << "Unstable pole check failed; ";
        }
        record(d, "stability", "Invalid parameter & Jury unstable-pole rejection", all_ok,
               all_ok ? "All 13 invalid inputs + 3 unstable pole sets rejected" : detail.str());
    }

    // 2. Boundary valid extremes: min Q, max Q, near-Nyquist, max +/- gain, long decay, subnormals
    {
        const std::array<FilterParams, 6> extremes = {{
            {FilterType::LowPass, 192000.0, 192000.0 * kNyquistGuardRatio, kMinQ, 0.0, true},
            {FilterType::PeakingEq, 192000.0, 20.0, kMaxQ, kMaxGainDb, true},
            {FilterType::PeakingEq, 44100.0, 44100.0 * kNyquistGuardRatio, kMaxQ, kMinGainDb, true},
            {FilterType::Notch, 48000.0, 1000.0, kMaxQ, 0.0, true},
            {FilterType::LowShelf, 96000.0, 40.0, kMinQ, kMaxGainDb, true},
            {FilterType::HighShelf, 48000.0, 18000.0, kMinQ, kMinGainDb, true},
        }};

        bool all_ok = true;
        int subnormals = 0;
        std::ostringstream detail;
        constexpr std::size_t decay_frames = 262144;
        constexpr std::size_t blk = 512;
        std::vector<float> buf(blk * 2, 0.0f);

        for (std::size_t idx = 0; idx < extremes.size(); ++idx) {
            auto engine = std::make_unique<AuralisEqEngine>();
            engine->request_transition_frames(0);
            auto err = engine->publish_band_params(0, extremes[idx]);
            if (err != ValidationError::None) {
                all_ok = false;
                detail << "case" << idx << " rejected (" << validation_error_name(err) << "); ";
                continue;
            }
            double peak = 0.0;
            bool finite = true;
            for (std::size_t off = 0; off < decay_frames; off += blk) {
                std::fill(buf.begin(), buf.end(), 0.0f);
                if (off == 0) {
                    buf[0] = 0.5f;
                    buf[1] = 0.5f;
                }
                engine->process_interleaved(buf.data(), blk);
                for (float v : buf) {
                    if (!std::isfinite(v)) {
                        finite = false;
                    }
                    if (v != 0.0f && std::fpclassify(v) == FP_SUBNORMAL) {
                        ++subnormals;
                    }
                    peak = std::max(peak, std::fabs(static_cast<double>(v)));
                }
            }
            if (!finite || peak > 500.0) {
                all_ok = false;
                detail << "case" << idx << " unstable(peak=" << fmt(peak) << "); ";
            }
        }
        record(d, "stability", "Extreme boundaries + 262k-frame impulse decay", all_ok && subnormals == 0,
               (all_ok ? "All 6 extremes finite/bounded" : detail.str()) + ", subnormal_outputs=" + std::to_string(subnormals));
    }

    // 3. Very small input amplitudes & subnormal guard
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(0);
        engine->publish_band_params(0, {FilterType::PeakingEq, 48000.0, 1000.0, 4.0, 12.0, true});
        const std::array<float, 3> amps = {1e-10f, 1e-20f, 1e-35f};
        bool ok = true;
        int subnormals = 0;
        std::vector<float> buf(1024 * 2, 0.0f);
        for (float a : amps) {
            for (std::size_t i = 0; i < 1024; ++i) {
                float s = static_cast<float>(a * std::sin(2.0 * kPi * 1000.0 * i / 48000.0));
                buf[i * 2] = s;
                buf[i * 2 + 1] = s;
            }
            engine->process_interleaved(buf.data(), 1024);
            for (float v : buf) {
                if (!std::isfinite(v)) ok = false;
                if (v != 0.0f && std::fpclassify(v) == FP_SUBNORMAL) ++subnormals;
            }
        }
        record(d, "stability", "Tiny amplitudes (1e-10, 1e-20, 1e-35) & subnormal flush",
               ok && subnormals == 0, "subnormal_outputs=" + std::to_string(subnormals));
    }

    // 4. Runtime non-finite input sanitization inside process_interleaved
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(0);
        engine->publish_band_params(0, {FilterType::PeakingEq, 48000.0, 1000.0, 2.0, 6.0, true});
        std::vector<float> buf(256 * 2, 0.25f);
        buf[20] = std::numeric_limits<float>::quiet_NaN();
        buf[21] = std::numeric_limits<float>::infinity();
        buf[40] = -std::numeric_limits<float>::infinity();
        engine->process_interleaved(buf.data(), 256);
        bool all_finite = true;
        for (float v : buf) {
            if (!std::isfinite(v)) all_finite = false;
        }
        auto st = engine->stats();
        record(d, "stability", "Non-finite PCM input sanitization",
               all_finite && st.non_finite_inputs_sanitized == 3,
               "sanitized=" + std::to_string(st.non_finite_inputs_sanitized) +
                   ", guarded_out=" + std::to_string(st.non_finite_outputs_guarded));
    }
}

TransitionStats measure_transition_scenario(
    const std::string& scenario,
    double sample_rate,
    double sine_hz,
    std::size_t fade_frames,
    const std::function<void(AuralisEqEngine&, std::size_t block_idx)>& drive_fn,
    const std::string& note) {
    auto engine = std::make_unique<AuralisEqEngine>();
    engine->request_transition_frames(fade_frames);

    constexpr std::size_t block = 64;
    constexpr std::size_t total_blocks = 96; // 6144 frames (~128 ms @ 48 kHz)
    constexpr std::size_t switch_block = 32; // start scenario at frame 2048

    std::vector<float> buf(block * 2, 0.0f);
    std::vector<double> out_l;
    std::vector<double> out_r;
    std::vector<double> base_l;
    out_l.reserve(block * total_blocks);
    out_r.reserve(block * total_blocks);
    base_l.reserve(block * total_blocks);

    bool finite_ok = true;
    for (std::size_t b = 0; b < total_blocks; ++b) {
        drive_fn(*engine, b);
        for (std::size_t i = 0; i < block; ++i) {
            std::size_t frame = b * block + i;
            double ph = 2.0 * kPi * sine_hz * static_cast<double>(frame) / sample_rate;
            float s_l = static_cast<float>(0.4 * std::sin(ph));
            float s_r = static_cast<float>(0.4 * std::sin(ph * 1.5));
            buf[i * 2] = s_l;
            buf[i * 2 + 1] = s_r;
            base_l.push_back(s_l);
        }
        engine->process_interleaved(buf.data(), block);
        for (std::size_t i = 0; i < block; ++i) {
            float l = buf[i * 2];
            float r = buf[i * 2 + 1];
            if (!std::isfinite(l) || !std::isfinite(r)) {
                finite_ok = false;
            }
            out_l.push_back(l);
            out_r.push_back(r);
        }
    }

    const std::size_t start_meas = switch_block * block;
    double base_max_step = 0.0;
    double post_max_step = 0.0;
    double trans_max_step = 0.0;
    double pre_peak = 0.0;
    double post_peak = 0.0;
    double trans_peak = 0.0;
    double sum_sq = 0.0;
    double base_sum_sq = 0.0;
    double base_peak = 0.0;

    for (std::size_t i = start_meas - 512; i < start_meas; ++i) {
        if (i > 0) {
            base_max_step = std::max(base_max_step, std::fabs(out_l[i] - out_l[i - 1]));
        }
        pre_peak = std::max(pre_peak, std::fabs(out_l[i]));
    }
    for (std::size_t i = start_meas; i < out_l.size(); ++i) {
        double step = std::fabs(out_l[i] - out_l[i - 1]);
        trans_max_step = std::max(trans_max_step, step);
        trans_peak = std::max(trans_peak, std::fabs(out_l[i]));
        sum_sq += out_l[i] * out_l[i];
        base_sum_sq += base_l[i] * base_l[i];
        base_peak = std::max(base_peak, std::fabs(base_l[i]));
        if (i >= out_l.size() - 1024) {
            post_peak = std::max(post_peak, std::fabs(out_l[i]));
            post_max_step = std::max(post_max_step, step);
        }
    }
    double n = static_cast<double>(out_l.size() - start_meas);
    double ref_steady_peak = std::max({pre_peak, post_peak, 1e-6});
    double ref_steady_step = std::max({base_max_step, post_max_step, 1e-6});
    double overshoot_db = 20.0 * std::log10(std::max(trans_peak, 1e-12) / ref_steady_peak);
    double ratio = (base_max_step > 1e-6) ? (trans_max_step / base_max_step) : 0.0;
    double vs_env = trans_max_step / ref_steady_step;

    TransitionStats ts{};
    ts.scenario = scenario;
    ts.baseline_max_step = base_max_step;
    ts.post_max_step = post_max_step;
    ts.transition_max_step = trans_max_step;
    ts.step_ratio = ratio;
    ts.vs_envelope_ratio = vs_env;
    ts.peak_out = trans_peak;
    ts.rms_out = std::sqrt(sum_sq / n);
    ts.baseline_peak = base_peak;
    ts.baseline_rms = std::sqrt(base_sum_sq / n);
    ts.temporary_gain_overshoot_db = std::max(0.0, overshoot_db);
    ts.transition_frames_observed = fade_frames;
    ts.finite_ok = finite_ok;
    ts.no_instability = finite_ok && (trans_peak < 10.0) && (vs_env < 1.25);
    ts.note = note;
    return ts;
}

void run_transition_tests(SuiteData& d) {
    constexpr double fs = 48000.0;
    constexpr std::size_t fade = 256;

    // 1. Low-pass cutoff 300 Hz -> 4,000 Hz
    {
        auto t = measure_transition_scenario(
            "1. Low-pass cutoff: 300 Hz -> 4,000 Hz (256-frame smoothstep)",
            fs, 1000.0, fade,
            [&](AuralisEqEngine& e, std::size_t b) {
                if (b == 0) {
                    e.publish_band_params(0, {FilterType::LowPass, fs, 300.0, 0.7071, 0.0, true});
                } else if (b == 32) {
                    e.publish_band_params(0, {FilterType::LowPass, fs, 4000.0, 0.7071, 0.0, true});
                }
            },
            "Compare against Stage 1 instant replacement (11.13x step ratio).");
        d.transitions.push_back(t);
        record(d, "transitions", t.scenario, t.no_instability && t.step_ratio < 15.0,
               "step=" + fmt(t.transition_max_step, 4) + " (base=" + fmt(t.baseline_max_step, 4) +
                   ", ratio=" + fmt(t.step_ratio, 2) + "x, overshoot=" + fmt(t.temporary_gain_overshoot_db, 2) + "dB)");
    }

    // 2. Peaking EQ +12 dB -> -12 dB
    {
        auto t = measure_transition_scenario(
            "2. Peaking EQ 1 kHz: +12 dB -> -12 dB (256-frame smoothstep)",
            fs, 1000.0, fade,
            [&](AuralisEqEngine& e, std::size_t b) {
                if (b == 0) {
                    e.publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 2.0, 12.0, true});
                } else if (b == 32) {
                    e.publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 2.0, -12.0, true});
                }
            },
            "Compare against Stage 1 instant replacement (step=1.1660, 4.49x).");
        d.transitions.push_back(t);
        record(d, "transitions", t.scenario, t.no_instability && t.transition_max_step < 0.6,
               "step=" + fmt(t.transition_max_step, 4) + " (base=" + fmt(t.baseline_max_step, 4) +
                   ", ratio=" + fmt(t.step_ratio, 2) + "x, overshoot=" + fmt(t.temporary_gain_overshoot_db, 2) + "dB)");
    }

    // 3. Repeated frequency changes during active transition
    {
        std::uint64_t accel_seen = 0;
        std::uint64_t coalesced_seen = 0;
        auto t = measure_transition_scenario(
            "3. Repeated frequency jumps during active transition",
            fs, 1000.0, 512,
            [&](AuralisEqEngine& e, std::size_t b) {
                if (b == 0) {
                    e.publish_band_params(0, {FilterType::PeakingEq, fs, 400.0, 2.0, 9.0, true});
                } else if (b >= 32 && b <= 40) {
                    double fc = 500.0 + static_cast<double>(b - 32) * 500.0;
                    e.publish_band_params(0, {FilterType::PeakingEq, fs, fc, 2.0, 9.0, true});
                } else if (b == 95) {
                    auto st = e.stats();
                    accel_seen = st.chained_transitions_accelerated;
                    coalesced_seen = st.pending_coalesced;
                }
            },
            "Updates coalesce into pending_ slot and accelerate chained fades.");
        d.transitions.push_back(t);
        record(d, "transitions", t.scenario, t.no_instability,
               "step=" + fmt(t.transition_max_step, 4) + ", peak=" + fmt(t.peak_out, 4) +
                   ", overshoot=" + fmt(t.temporary_gain_overshoot_db, 2) +
                   "dB, accel=" + std::to_string(accel_seen) +
                   ", coalesced=" + std::to_string(coalesced_seen));
    }

    // 4. Rapid enable/bypass toggles
    {
        auto t = measure_transition_scenario(
            "4. Rapid enable/bypass toggles (every block)",
            fs, 1000.0, fade,
            [&](AuralisEqEngine& e, std::size_t b) {
                if (b == 0) {
                    e.publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 1.5, 12.0, true});
                } else if (b >= 32 && b < 48) {
                    bool en = (b % 2 == 0);
                    e.publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 1.5, 12.0, en});
                }
            },
            "Zero clicks or instability during rapid enable/disable toggling.");
        d.transitions.push_back(t);
        record(d, "transitions", t.scenario, t.no_instability,
               "step=" + fmt(t.transition_max_step, 4) + ", peak=" + fmt(t.peak_out, 4) +
                   ", overshoot=" + fmt(t.temporary_gain_overshoot_db, 2) + "dB");
    }

    // 5. Updates arriving much faster than transition can finish (coalescing proof)
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(512);
        engine->publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 1.5, 0.0, true});
        std::vector<float> buf(64 * 2, 0.0f);
        engine->process_interleaved(buf.data(), 64);

        // Push 200 rapid updates before audio thread processes next block
        for (int i = 0; i < 200; ++i) {
            double g = -6.0 + 18.0 * (static_cast<double>(i) / 199.0); // ends at +12 dB
            engine->publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 1.5, g, true});
        }
        // Also blast during active transition
        for (int b = 0; b < 4; ++b) {
            engine->publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 1.5, 6.0 + b * 2.0, true});
            engine->process_interleaved(buf.data(), 64);
        }
        auto st = engine->stats();
        record(d, "transitions", "5. Coalescing faster-than-fade updates",
               st.pending_coalesced > 0 && st.command_queue_overflows == 0,
               "mailbox_applied=" + std::to_string(st.mailbox_updates_applied) +
                   ", pending_coalesced=" + std::to_string(st.pending_coalesced) +
                   ", overflows=" + std::to_string(st.command_queue_overflows));
    }

    // 6. Simultaneous L/R signal processing & independent channel state
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(0);
        engine->publish_band_params(0, {FilterType::LowPass, fs, 1000.0, 2.0, 0.0, true});
        std::vector<float> buf(1024 * 2, 0.0f);
        buf[0] = 1.0f; // L impulse only; R stays silence
        engine->process_interleaved(buf.data(), 1024);
        double max_l = 0.0, max_r = 0.0;
        for (std::size_t i = 0; i < 1024; ++i) {
            max_l = std::max(max_l, std::fabs(static_cast<double>(buf[i * 2])));
            max_r = std::max(max_r, std::fabs(static_cast<double>(buf[i * 2 + 1])));
        }
        record(d, "transitions", "6. Independent L/R state (zero cross-channel leakage)",
               max_l > 0.001 && max_r == 0.0,
               "max|L|=" + fmt(max_l, 5) + ", max|R|=" + fmt(max_r, 9));
    }
}

void run_realtime_and_concurrency_tests(SuiteData& d) {
    // 1. Allocation instrumentation: zero alloc/dealloc in audio-thread paths
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(256);
        for (std::size_t b = 0; b < 8; ++b) {
            engine->publish_band_params(b, {FilterType::PeakingEq, 48000.0, 120.0 * (b + 1), 1.4, 3.0, true});
        }
        std::vector<float> buf(256 * 2, 0.2f);
        // Steady-state drain + process
        {
            ScopedAllocTracker tr;
            engine->process_interleaved(buf.data(), 256);
            auto c = tr.snapshot();
            bool ok = (c.new_calls == 0 && c.delete_calls == 0);
            d.allocs.push_back({"process_interleaved (drain + transition start)", c.new_calls, c.delete_calls, c.bytes_allocated, ok});
            record(d, "rt_safety", "Zero alloc/free during transition drain + process", ok,
                   "new=" + std::to_string(c.new_calls) + ", delete=" + std::to_string(c.delete_calls));
        }
        // Steady state after transition
        for (int i = 0; i < 4; ++i) engine->process_interleaved(buf.data(), 256);
        {
            ScopedAllocTracker tr;
            for (int i = 0; i < 200; ++i) {
                engine->process_interleaved(buf.data(), 256);
            }
            auto c = tr.snapshot();
            bool ok = (c.new_calls == 0 && c.delete_calls == 0);
            d.allocs.push_back({"process_interleaved x200 (steady state)", c.new_calls, c.delete_calls, c.bytes_allocated, ok});
            record(d, "rt_safety", "Zero alloc/free during steady-state (51,200 frames)", ok,
                   "new=" + std::to_string(c.new_calls) + ", delete=" + std::to_string(c.delete_calls));
        }
        // Control publish off-thread
        {
            ScopedAllocTracker tr;
            for (std::size_t b = 0; b < kMaxBands; ++b) {
                engine->publish_band_params(b, {FilterType::PeakingEq, 48000.0, 500.0, 1.0, -3.0, true});
            }
            auto c = tr.snapshot();
            bool ok = (c.new_calls == 0 && c.delete_calls == 0);
            d.allocs.push_back({"publish_band_params x16 (control thread)", c.new_calls, c.delete_calls, c.bytes_allocated, ok});
            record(d, "rt_safety", "Zero alloc/free during control publish_band_params x16", ok,
                   "new=" + std::to_string(c.new_calls) + ", delete=" + std::to_string(c.delete_calls));
        }
        // reset_audio_thread
        {
            ScopedAllocTracker tr;
            engine->reset_audio_thread();
            auto c = tr.snapshot();
            bool ok = (c.new_calls == 0 && c.delete_calls == 0);
            d.allocs.push_back({"reset_audio_thread()", c.new_calls, c.delete_calls, c.bytes_allocated, ok});
            record(d, "rt_safety", "Zero alloc/free during reset_audio_thread()", ok,
                   "new=" + std::to_string(c.new_calls) + ", delete=" + std::to_string(c.delete_calls));
        }
    }

    // 2. Bounded SPSC ring buffer overflow behavior test
    {
        SpscRingBuffer<ControlCommand, kCommandQueueCapacity> q;
        std::size_t pushed = 0;
        for (std::size_t i = 0; i < kCommandQueueCapacity + 10; ++i) {
            ControlCommand cmd{CommandKind::ResetBand, i % kMaxBands, 0, 0.0, i};
            if (q.try_push(cmd)) ++pushed;
        }
        bool ok = (pushed == kCommandQueueCapacity - 1) && (q.overflow_count() == 11);
        record(d, "rt_safety", "SPSC ring buffer overflow policy (drop-newest)", ok,
               "pushed=" + std::to_string(pushed) + "/63, overflows=" + std::to_string(q.overflow_count()));
    }

    // 3. Concurrent producer/audio stress test (data-race freedom under TSAN)
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(128);
        std::atomic<bool> stop{false};
        std::atomic<std::uint64_t> published{0};
        std::atomic<std::uint64_t> rejected{0};
        std::atomic<bool> bad_audio{false};

        std::thread producer([&]() {
            std::uint64_t iter = 0;
            while (!stop.load(std::memory_order_relaxed)) {
                std::size_t band = iter % kMaxBands;
                double fc = 40.0 + static_cast<double>((iter * 173) % 18000);
                double q = 0.2 + static_cast<double>((iter * 19) % 150) * 0.1;
                double gain = -18.0 + static_cast<double>((iter * 13) % 360) * 0.1;
                FilterType type = static_cast<FilterType>(iter % 9);
                FilterParams p{type, 48000.0, fc, q, gain, (iter % 5 != 0)};
                auto err = engine->publish_band_params(band, p);
                if (err == ValidationError::None) {
                    published.fetch_add(1, std::memory_order_relaxed);
                } else {
                    rejected.fetch_add(1, std::memory_order_relaxed);
                }
                if (iter % 64 == 0) {
                    engine->request_reset_band(band);
                }
                if (iter % 256 == 0) {
                    engine->request_master_bypass((iter / 256) % 2 == 1);
                }
                ++iter;
            }
        });

        std::vector<float> buf(128 * 2, 0.0f);
        std::uint64_t non_finite_count = 0;
        float max_peak = 0.0f;
        for (std::size_t blk = 0; blk < 1500; ++blk) {
            for (std::size_t i = 0; i < 128; ++i) {
                float s = static_cast<float>(0.3 * std::sin(2.0 * kPi * 440.0 * (blk * 128 + i) / 48000.0));
                buf[i * 2] = s;
                buf[i * 2 + 1] = -s;
            }
            engine->process_interleaved(buf.data(), 128);
            for (float v : buf) {
                if (!std::isfinite(v)) {
                    ++non_finite_count;
                    bad_audio.store(true, std::memory_order_relaxed);
                } else {
                    max_peak = std::max(max_peak, std::fabs(v));
                }
            }
        }
        stop.store(true, std::memory_order_relaxed);
        producer.join();

        auto st = engine->stats();
        bool ok = (non_finite_count == 0) &&
                  (st.non_finite_outputs_guarded == 0) &&
                  (st.post_cast_non_finite_guarded == 0) &&
                  (max_peak <= 1.0f);
        record(d, "rt_safety", "Concurrent producer/audio stress (192k frames)", ok,
               "published=" + std::to_string(published.load()) +
                   ", mailbox_applied=" + std::to_string(st.mailbox_updates_applied) +
                   ", cmds_applied=" + std::to_string(st.commands_applied) +
                   ", stale_dropped=" + std::to_string(st.stale_snapshots_dropped) +
                   ", limited=" + std::to_string(st.samples_limited) +
                   ", non_finite=" + std::to_string(non_finite_count) +
                   ", finite_max_peak=" + fmt(max_peak, 4));
    }
}

void run_stage2_1_regression_tests(SuiteData& d) {
    constexpr double fs = 48000.0;

    // 1. ResetBand mid-transition clears pending_, delay state, and active transition,
    //    preserves active params, and never fires a delayed transition afterward.
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(256);
        std::vector<float> buf(64 * 2, 0.0f);

        // Settle band 0 at +6 dB @ 1 kHz.
        engine->publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 1.5, 6.0, true});
        for (int b = 0; b < 8; ++b) {
            std::fill(buf.begin(), buf.end(), 0.25f);
            engine->process_interleaved(buf.data(), 64);
        }

        // Start a transition to +12 dB and queue a pending update to -12 dB.
        engine->publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 1.5, 12.0, true});
        engine->process_interleaved(buf.data(), 64);
        engine->publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 1.5, -12.0, true});
        engine->process_interleaved(buf.data(), 64);
        const bool had_pending = engine->has_any_pending_update();
        const bool was_transitioning = engine->is_any_band_transitioning();

        // Issue ResetBand mid-transition and process silence.
        engine->request_reset_band(0);
        std::fill(buf.begin(), buf.end(), 0.0f);
        engine->process_interleaved(buf.data(), 64);
        double max_sil = 0.0;
        for (float v : buf) max_sil = std::max(max_sil, std::fabs(static_cast<double>(v)));

        // Process more blocks; the cleared pending update must NOT fire later.
        const auto started_after_reset = engine->stats().transitions_started;
        for (int b = 0; b < 12; ++b) {
            std::fill(buf.begin(), buf.end(), 0.0f);
            engine->process_interleaved(buf.data(), 64);
        }
        const auto st = engine->stats();

        // Verify active params (+12 dB @ 1 kHz, which had already been installed as active) were preserved.
        double sum_sq = 0.0;
        constexpr std::size_t n_blocks = 32;
        for (std::size_t b = 0; b < n_blocks; ++b) {
            for (std::size_t i = 0; i < 64; ++i) {
                float s = static_cast<float>(0.10 * std::sin(2.0 * kPi * 1000.0 * static_cast<double>(b * 64 + i) / fs));
                buf[i * 2] = s;
                buf[i * 2 + 1] = s;
            }
            engine->process_interleaved(buf.data(), 64);
            if (b >= 16) {
                for (std::size_t i = 0; i < 64; ++i) {
                    sum_sq += static_cast<double>(buf[i * 2]) * static_cast<double>(buf[i * 2]);
                }
            }
        }
        double rms_out = std::sqrt(sum_sq / static_cast<double>(16 * 64));
        double rms_in = 0.10 / std::sqrt(2.0);
        double gain_db = 20.0 * std::log10(rms_out / rms_in);

        bool ok = had_pending && was_transitioning &&
                  !engine->has_any_pending_update() &&
                  !engine->is_any_band_transitioning() &&
                  max_sil == 0.0 &&
                  st.transitions_started == started_after_reset &&
                  approx(gain_db, 12.0, 0.35);
        record(d, "stage2.1", "ResetBand mid-transition clears pending & preserves active params", ok,
               "had_pending=" + std::string(had_pending ? "1" : "0") +
                   ", sil=" + fmt(max_sil, 6) +
                   ", extra_trans=" + std::to_string(st.transitions_started - started_after_reset) +
                   ", active_gain=" + fmt(gain_db, 2) + "dB");
    }

    // 2. ResetAll clears all bands' pending updates & delay states.
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(256);
        std::vector<float> buf(64 * 2, 0.25f);
        for (std::size_t b = 0; b < 4; ++b) {
            engine->publish_band_params(b, {FilterType::PeakingEq, fs, 500.0 + b * 400.0, 1.5, 6.0, true});
        }
        engine->process_interleaved(buf.data(), 64);
        for (std::size_t b = 0; b < 4; ++b) {
            engine->publish_band_params(b, {FilterType::PeakingEq, fs, 600.0 + b * 400.0, 1.5, -6.0, true});
        }
        engine->process_interleaved(buf.data(), 64);
        const bool had_pending = engine->has_any_pending_update();
        engine->request_reset_all();
        std::fill(buf.begin(), buf.end(), 0.0f);
        engine->process_interleaved(buf.data(), 64);
        double max_sil = 0.0;
        for (float v : buf) max_sil = std::max(max_sil, std::fabs(static_cast<double>(v)));
        record(d, "stage2.1", "ResetAll mid-transition clears all pending & delay state",
               had_pending && !engine->has_any_pending_update() &&
                   !engine->is_any_band_transitioning() && max_sil == 0.0,
               "had_pending=" + std::string(had_pending ? "1" : "0") + ", sil=" + fmt(max_sil, 6));
    }

    // 3. Stale pre-reset mailbox snapshot dropped; post-reset snapshot applied.
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(0);
        std::vector<float> buf(64 * 2, 0.1f);
        engine->publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 1.5, 0.0, true});
        engine->process_interleaved(buf.data(), 64);

        // Publish stale snapshot BEFORE ResetBand, both drained together on next block.
        engine->publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 1.5, 12.0, true});
        engine->request_reset_band(0);
        engine->process_interleaved(buf.data(), 64);
        auto st1 = engine->stats();

        // Publish fresh snapshot AFTER ResetBand; must apply cleanly.
        engine->publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 1.5, -6.0, true});
        engine->process_interleaved(buf.data(), 64);
        auto st2 = engine->stats();

        record(d, "stage2.1", "Stale pre-reset mailbox snapshot dropped & post-reset applied",
               st1.stale_snapshots_dropped == 1 &&
                   st2.mailbox_updates_applied == st1.mailbox_updates_applied + 1,
               "stale_dropped=" + std::to_string(st1.stale_snapshots_dropped) +
                   ", post_applied=" + std::to_string(st2.mailbox_updates_applied - st1.mailbox_updates_applied));
    }

    // 4. OutputProtectionMode::Off, HardClip, SoftLimiter & invalid config rejection.
    {
        // Off mode: linear > 1.0 untouched AND double->float overflow guarded directly.
        auto eng_off = std::make_unique<AuralisEqEngine>();
        const bool bad_cfg_rejected =
            !eng_off->request_output_protection(static_cast<OutputProtectionMode>(99), 1.0) &&
            !eng_off->request_output_protection(OutputProtectionMode::HardClip, std::numeric_limits<double>::quiet_NaN()) &&
            !eng_off->request_output_protection(OutputProtectionMode::HardClip, 0.05) &&
            !eng_off->request_output_protection(OutputProtectionMode::HardClip, 10.0);
        eng_off->request_output_protection(OutputProtectionMode::Off, 1.0);
        eng_off->request_transition_frames(0);
        eng_off->publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 1.0, 12.0, true});
        std::vector<float> buf(512 * 2, 0.0f);
        for (std::size_t i = 0; i < 512; ++i) {
            float s = static_cast<float>(0.4 * std::sin(2.0 * kPi * 1000.0 * static_cast<double>(i) / fs));
            buf[i * 2] = s;
            buf[i * 2 + 1] = s;
        }
        eng_off->process_interleaved(buf.data(), 512);
        double off_peak = 0.0;
        for (float v : buf) off_peak = std::max(off_peak, std::fabs(static_cast<double>(v)));

        std::uint64_t lim_cnt = 0, guard_cnt = 0;
        float ovf_pos = protect_and_cast_output(1e300, OutputProtectionMode::Off, 1.0, lim_cnt, guard_cnt);
        float ovf_neg = protect_and_cast_output(-1e300, OutputProtectionMode::Off, 1.0, lim_cnt, guard_cnt);
        float ovf_nan = protect_and_cast_output(std::numeric_limits<double>::quiet_NaN(), OutputProtectionMode::Off, 1.0, lim_cnt, guard_cnt);
        bool off_ok = bad_cfg_rejected && off_peak > 1.4 &&
                      std::isfinite(ovf_pos) && std::isfinite(ovf_neg) && ovf_nan == 0.0f &&
                      guard_cnt == 3 && lim_cnt == 0;
        record(d, "stage2.1", "OutputProtectionMode::Off passthrough & float overflow guard", off_ok,
               "raw_peak=" + fmt(off_peak, 3) + ", ovf_guarded=" + std::to_string(guard_cnt));

        // HardClip mode: strictly [-0.5, +0.5].
        auto eng_clip = std::make_unique<AuralisEqEngine>();
        eng_clip->request_output_protection(OutputProtectionMode::HardClip, 0.5);
        eng_clip->request_transition_frames(0);
        eng_clip->publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 1.0, 12.0, true});
        for (std::size_t i = 0; i < 512; ++i) {
            float s = static_cast<float>(0.4 * std::sin(2.0 * kPi * 1000.0 * static_cast<double>(i) / fs));
            buf[i * 2] = s;
            buf[i * 2 + 1] = -s;
        }
        eng_clip->process_interleaved(buf.data(), 512);
        double clip_peak = 0.0;
        for (float v : buf) clip_peak = std::max(clip_peak, std::fabs(static_cast<double>(v)));
        auto st_clip = eng_clip->stats();
        record(d, "stage2.1", "OutputProtectionMode::HardClip (limit=0.5)",
               clip_peak <= 0.500001 && clip_peak >= 0.499 && st_clip.samples_limited > 0,
               "peak=" + fmt(clip_peak, 4) + ", limited=" + std::to_string(st_clip.samples_limited));

        // SoftLimiter mode: bit-exact linear below 0.90 knee, strictly < 1.0 under 16x +18 dB cascade.
        lim_cnt = 0;
        guard_cnt = 0;
        float lin_sample = protect_and_cast_output(0.89, OutputProtectionMode::SoftLimiter, 1.0, lim_cnt, guard_cnt);
        bool bit_exact = (lin_sample == static_cast<float>(0.89)) && (lim_cnt == 0);
        auto eng_soft = std::make_unique<AuralisEqEngine>();
        eng_soft->request_transition_frames(0);
        for (std::size_t b = 0; b < kMaxBands; ++b) {
            eng_soft->publish_band_params(b, {FilterType::PeakingEq, fs, 1000.0, 0.7071, 18.0, true});
        }
        for (std::size_t i = 0; i < 512; ++i) {
            float s = static_cast<float>(0.5 * std::sin(2.0 * kPi * 1000.0 * static_cast<double>(i) / fs));
            buf[i * 2] = s;
            buf[i * 2 + 1] = -s;
        }
        eng_soft->process_interleaved(buf.data(), 512);
        double soft_peak = 0.0;
        bool soft_finite = true;
        for (float v : buf) {
            if (!std::isfinite(v)) soft_finite = false;
            soft_peak = std::max(soft_peak, std::fabs(static_cast<double>(v)));
        }
        auto st_soft = eng_soft->stats();
        record(d, "stage2.1", "SoftLimiter linear <0.90 & bounds 16x +18dB cascade <=1.0",
               bit_exact && soft_finite && soft_peak <= 1.0 && st_soft.samples_limited > 0,
               "linear_0.89_exact=" + std::string(bit_exact ? "1" : "0") +
                   ", cascade_peak=" + fmt(soft_peak, 5) +
                   ", limited=" + std::to_string(st_soft.samples_limited));
    }

    // 5. Preamp/headroom gain validation, accuracy (-12 dB), and smooth ramp.
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        bool rejects = !engine->request_preamp_gain_db(std::numeric_limits<double>::quiet_NaN()) &&
                       !engine->request_preamp_gain_db(std::numeric_limits<double>::infinity()) &&
                       !engine->request_preamp_gain_db(20.0) &&
                       !engine->request_preamp_gain_db(-50.0);
        bool accepts = engine->request_preamp_gain_db(-12.0);
        std::vector<float> buf(256 * 2, 0.5f);
        engine->process_interleaved(buf.data(), 256);
        double max_step = 0.0;
        for (std::size_t i = 1; i < 256; ++i) {
            max_step = std::max(max_step, std::fabs(static_cast<double>(buf[i * 2] - buf[(i - 1) * 2])));
        }
        // Finish settling over 8 more blocks (~2048 more frames).
        for (int b = 0; b < 8; ++b) {
            std::fill(buf.begin(), buf.end(), 0.5f);
            engine->process_interleaved(buf.data(), 256);
        }
        double measured_db = 20.0 * std::log10(std::fabs(static_cast<double>(buf.back())) / 0.5);
        record(d, "stage2.1", "Preamp validation, -12dB accuracy & click-free ramp",
               rejects && accepts && approx(measured_db, -12.0, 0.05) && max_step < 0.01,
               "measured=" + fmt(measured_db, 3) + "dB, max_ramp_step=" + fmt(max_step, 5));
    }

    // 6. Redundant update skip, mid-transition revert cancels pending, and chained accel.
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(256);
        std::vector<float> buf(64 * 2, 0.25f);
        FilterParams p1{FilterType::PeakingEq, fs, 1000.0, 1.5, 6.0, true};
        FilterParams p2{FilterType::PeakingEq, fs, 2000.0, 1.5, -6.0, true};
        FilterParams p3{FilterType::PeakingEq, fs, 3000.0, 1.5, 3.0, true};

        engine->publish_band_params(0, p1);
        for (int b = 0; b < 8; ++b) engine->process_interleaved(buf.data(), 64);

        // Redundant identical update when settled must skip.
        engine->publish_band_params(0, p1);
        engine->process_interleaved(buf.data(), 64);
        const auto skipped1 = engine->stats().redundant_updates_skipped;

        // Start transition p1 -> p2, queue p3, then revert to p2 (matches active) -> cancels pending.
        engine->publish_band_params(0, p2);
        engine->process_interleaved(buf.data(), 64);
        engine->publish_band_params(0, p3);
        engine->process_interleaved(buf.data(), 64);
        const bool pending_before_revert = engine->has_any_pending_update();
        engine->publish_band_params(0, p2);
        engine->process_interleaved(buf.data(), 64);
        const bool pending_after_revert = engine->has_any_pending_update();

        // Trigger chained acceleration: finish transition to p2, start p2 -> p3, queue p1, let finish.
        for (int b = 0; b < 8; ++b) engine->process_interleaved(buf.data(), 64);
        engine->publish_band_params(0, p3);
        engine->process_interleaved(buf.data(), 64);
        engine->publish_band_params(0, p1);
        for (int b = 0; b < 12; ++b) engine->process_interleaved(buf.data(), 64);
        const auto st = engine->stats();

        bool ok = (skipped1 == 1) && pending_before_revert && !pending_after_revert &&
                  (st.redundant_updates_skipped >= 2) && (st.chained_transitions_accelerated == 1);
        record(d, "stage2.1", "Redundant skip, pending revert cancel & chained accel", ok,
               "skipped=" + std::to_string(st.redundant_updates_skipped) +
                   ", pending_before=" + std::string(pending_before_revert ? "1" : "0") +
                   ", pending_after=" + std::string(pending_after_revert ? "1" : "0") +
                   ", chained_accel=" + std::to_string(st.chained_transitions_accelerated));
    }
}

void run_benchmarks(SuiteData& d, int iterations) {
    const std::array<int, 4> sample_rates = {44100, 48000, 96000, 192000};
    const std::array<int, 5> filter_counts = {1, 4, 8, 12, 16};
    const std::array<int, 4> block_sizes = {64, 128, 256, 512};
    const std::array<const char*, 3> workloads = {"normal", "transition", "repeated_updates"};

    for (const char* wl : workloads) {
        std::string w(wl);
        for (int sr : sample_rates) {
            // Normal runs full 5x4 grid across all 4 sample rates.
            // Transition & repeated_updates run full 5x4 grid at 48 kHz + 16-band corner across all rates
            // (keeps total CI runtime snappy while still covering every requested axis).
            for (int fc : filter_counts) {
                for (int bs : block_sizes) {
                    if (w != "normal" && sr != 48000 && !(fc == 16 && bs == 256)) {
                        continue;
                    }
                    auto engine = std::make_unique<AuralisEqEngine>();
                    engine->request_transition_frames(256);
                    for (int b = 0; b < fc; ++b) {
                        double freq = 60.0 * std::pow(1.42, static_cast<double>(b));
                        if (freq > sr * 0.42) freq = sr * 0.42;
                        engine->publish_band_params(
                            static_cast<std::size_t>(b),
                            {FilterType::PeakingEq, static_cast<double>(sr), freq, 1.4, (b % 2 == 0) ? 3.0 : -2.5, true});
                    }

                    std::vector<float> pcm(static_cast<std::size_t>(bs) * 2, 0.0f);
                    for (int i = 0; i < bs; ++i) {
                        pcm[static_cast<std::size_t>(i) * 2] = static_cast<float>(0.25 * std::sin(2.0 * kPi * 440.0 * i / sr));
                        pcm[static_cast<std::size_t>(i) * 2 + 1] = static_cast<float>(0.25 * std::cos(2.0 * kPi * 880.0 * i / sr));
                    }

                    // Settle initial publish before timing normal steady state.
                    for (int warm = 0; warm < 12; ++warm) {
                        engine->process_interleaved(pcm.data(), static_cast<std::size_t>(bs));
                    }

                    std::vector<double> times;
                    times.reserve(static_cast<std::size_t>(iterations));

                    for (int it = 0; it < iterations; ++it) {
                        if (w == "transition" && it % 8 == 0) {
                            double g = (it % 16 == 0) ? 6.0 : -6.0;
                            engine->publish_band_params(
                                0, {FilterType::PeakingEq, static_cast<double>(sr), 1000.0, 1.4, g, true});
                        } else if (w == "repeated_updates") {
                            for (int b = 0; b < std::min(fc, 4); ++b) {
                                double g = -4.0 + static_cast<double>((it + b) % 9);
                                engine->publish_band_params(
                                    static_cast<std::size_t>(b),
                                    {FilterType::PeakingEq, static_cast<double>(sr), 250.0 * (b + 1), 1.4, g, true});
                            }
                        }
                        pcm[0] = static_cast<float>(0.25 * ((it & 1) ? 1.0 : -1.0));
                        auto t0 = std::chrono::steady_clock::now();
                        engine->process_interleaved(pcm.data(), static_cast<std::size_t>(bs));
                        auto t1 = std::chrono::steady_clock::now();
                        double us = std::chrono::duration<double, std::micro>(t1 - t0).count();
                        times.push_back(us);
                        float guard = pcm[static_cast<std::size_t>(bs) * 2 - 1];
                        do_not_optimize(guard);
                    }

                    std::sort(times.begin(), times.end());
                    double mean = std::accumulate(times.begin(), times.end(), 0.0) / static_cast<double>(times.size());
                    std::size_t p95_i = std::min(times.size() - 1, static_cast<std::size_t>(std::ceil(0.95 * static_cast<double>(times.size()))) - 1);
                    double p95 = times[p95_i];
                    double mx = times.back();
                    double budget = (static_cast<double>(bs) / static_cast<double>(sr)) * 1e6;
                    d.benches.push_back(BenchRow{
                        w, sr, fc, bs, iterations, mean, p95, mx, budget,
                        (mean / budget) * 100.0, (mx / budget) * 100.0
                    });
                }
            }
        }
    }
}

void write_json(const std::string& path, const SuiteData& d) {
    std::ofstream out(path);
    auto m = AuralisEqEngine::memory_footprint();
    out << "{\n"
        << "  \"overall_pass\": " << (d.failed == 0 ? "true" : "false") << ",\n"
        << "  \"tsan_enabled\": " << (d.tsan_enabled ? "true" : "false") << ",\n"
        << "  \"passed\": " << d.passed << ",\n"
        << "  \"failed\": " << d.failed << ",\n"
        << "  \"memory\": {\"total_bytes\": " << m.total_engine_bytes
        << ", \"per_band_bytes\": " << m.per_band_slot_bytes
        << ", \"all_bands_bytes\": " << m.all_band_slots_bytes
        << ", \"per_mailbox_bytes\": " << m.per_mailbox_bytes
        << ", \"all_mailboxes_bytes\": " << m.all_mailboxes_bytes
        << ", \"command_queue_bytes\": " << m.command_queue_bytes << "},\n"
        << "  \"allocs\": [\n";
    for (std::size_t i = 0; i < d.allocs.size(); ++i) {
        const auto& a = d.allocs[i];
        out << "    {\"op\": \"" << a.operation << "\", \"new\": " << a.new_calls
            << ", \"delete\": " << a.delete_calls << ", \"bytes\": " << a.bytes
            << ", \"ok\": " << (a.ok ? "true" : "false") << "}"
            << (i + 1 < d.allocs.size() ? "," : "") << "\n";
    }
    out << "  ],\n  \"transitions\": [\n";
    for (std::size_t i = 0; i < d.transitions.size(); ++i) {
        const auto& t = d.transitions[i];
        out << "    {\"scenario\": \"" << t.scenario
            << "\", \"base_step\": " << t.baseline_max_step
            << ", \"trans_step\": " << t.transition_max_step
            << ", \"ratio\": " << t.step_ratio
            << ", \"peak\": " << t.peak_out
            << ", \"rms\": " << t.rms_out
            << ", \"overshoot_db\": " << t.temporary_gain_overshoot_db
            << ", \"fade_frames\": " << t.transition_frames_observed
            << ", \"ok\": " << (t.no_instability ? "true" : "false") << "}"
            << (i + 1 < d.transitions.size() ? "," : "") << "\n";
    }
    out << "  ],\n  \"benchmarks\": [\n";
    for (std::size_t i = 0; i < d.benches.size(); ++i) {
        const auto& b = d.benches[i];
        out << "    {\"workload\": \"" << b.workload
            << "\", \"sr\": " << b.sample_rate
            << ", \"filters\": " << b.filter_count
            << ", \"block\": " << b.block_size
            << ", \"mean_us\": " << b.mean_us
            << ", \"p95_us\": " << b.p95_us
            << ", \"max_us\": " << b.max_us
            << ", \"budget_us\": " << b.budget_us
            << ", \"mean_pct\": " << b.mean_budget_pct
            << ", \"max_pct\": " << b.max_budget_pct << "}"
            << (i + 1 < d.benches.size() ? "," : "") << "\n";
    }
    out << "  ]\n}\n";
}

} // namespace

int main(int argc, char** argv) {
    int iterations = 150;
    std::string json_path;
    bool skip_bench = false;

    for (int i = 1; i < argc; ++i) {
        std::string arg = argv[i];
        if (arg == "--iterations" && i + 1 < argc) {
            iterations = std::atoi(argv[++i]);
        } else if (arg == "--json" && i + 1 < argc) {
            json_path = argv[++i];
        } else if (arg == "--skip-bench") {
            skip_bench = true;
        }
    }

    SuiteData d;
#if defined(__SANITIZE_THREAD__)
    d.tsan_enabled = true;
#elif defined(__has_feature)
#if __has_feature(thread_sanitizer)
    d.tsan_enabled = true;
#endif
#endif

    auto mem = AuralisEqEngine::memory_footprint();
    std::cout << "=== AURALIS Stage 2 EQ Engine Verification ===\n";
    std::cout << "TSAN: " << (d.tsan_enabled ? "ENABLED" : "OFF") << "\n";
    std::cout << "Memory footprint: total=" << mem.total_engine_bytes
              << "B (bands=" << mem.all_band_slots_bytes
              << "B, mailboxes=" << mem.all_mailboxes_bytes
              << "B, cmd_queue=" << mem.command_queue_bytes << "B)\n\n";

    run_correctness_tests(d);
    run_stability_and_invalid_tests(d);
    run_transition_tests(d);
    run_realtime_and_concurrency_tests(d);
    run_stage2_1_regression_tests(d);
    if (!skip_bench) {
        run_benchmarks(d, iterations);
    }

    for (const auto& t : d.tests) {
        std::cout << "[" << (t.passed ? "PASS" : "FAIL") << "] " << t.section
                  << " :: " << t.name << " — " << t.detail << "\n";
    }
    std::cout << "\n--- Summary: " << d.passed << "/" << (d.passed + d.failed)
              << " checks passed (" << d.failed << " failed) ---\n";

    if (!d.transitions.empty()) {
        std::cout << "\n--- Transitions ---\n";
        for (const auto& t : d.transitions) {
            std::cout << "* " << t.scenario << ": pre_step=" << fmt(t.baseline_max_step, 4)
                      << " post_step=" << fmt(t.post_max_step, 4)
                      << " trans_step=" << fmt(t.transition_max_step, 4)
                      << " vs_pre=" << fmt(t.step_ratio, 2) << "x"
                      << " vs_env=" << fmt(t.vs_envelope_ratio, 2) << "x"
                      << " peak=" << fmt(t.peak_out, 4)
                      << " rms=" << fmt(t.rms_out, 4)
                      << " overshoot=" << fmt(t.temporary_gain_overshoot_db, 2) << "dB\n";
        }
    }

    if (!d.benches.empty()) {
        std::cout << "\n--- Benchmarks (" << d.benches.size() << " cells) ---\n";
        for (const auto& b : d.benches) {
            if (b.sample_rate == 48000 || (b.filter_count == 16 && b.block_size == 256)) {
                std::cout << b.workload << " " << b.sample_rate << "Hz " << b.filter_count
                          << "f x " << b.block_size << "fr: mean=" << fmt(b.mean_us, 2)
                          << "us p95=" << fmt(b.p95_us, 2)
                          << "us max=" << fmt(b.max_us, 2)
                          << "us / " << fmt(b.budget_us, 1) << "us ("
                          << fmt(b.mean_budget_pct, 2) << "% mean, "
                          << fmt(b.max_budget_pct, 2) << "% max)\n";
            }
        }
    }

    if (!json_path.empty()) {
        write_json(json_path, d);
    }

    return (d.failed == 0) ? 0 : 1;
}
