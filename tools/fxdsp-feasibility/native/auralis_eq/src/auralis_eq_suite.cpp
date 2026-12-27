#include "auralis_eq_suite.hpp"

#include "auralis_eq_coefficients.hpp"
#include "auralis_eq_engine.hpp"
#include "auralis_eq_kernel.hpp"
#include "auralis_eq_types.hpp"

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <iomanip>
#include <limits>
#include <memory>
#include <numeric>
#include <sstream>
#include <string>
#include <vector>

namespace auralis::eq {
namespace {

constexpr double kPi = 3.1415926535897932384626433832795;

struct SuiteCheck {
    std::string category;
    std::string name;
    bool passed = false;
    std::string detail;
};

struct SuiteBench {
    int filters = 0;
    int block_frames = 0;
    double mean_us = 0.0;
    double p95_us = 0.0;
    double max_us = 0.0;
    double budget_us = 0.0;
    double mean_budget_pct = 0.0;
};

struct SuiteTransition {
    std::string scenario;
    double pre_step = 0.0;
    double trans_step = 0.0;
    double vs_env = 0.0;
    double peak = 0.0;
    std::uint64_t limited_samples = 0;
    std::uint64_t chained_accel = 0;
    std::string note;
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

std::string json_escape(const std::string& s) {
    std::ostringstream out;
    for (char c : s) {
        switch (c) {
            case '\"': out << "\\\""; break;
            case '\\': out << "\\\\"; break;
            case '\n': out << "\\n"; break;
            case '\r': out << "\\r"; break;
            case '\t': out << "\\t"; break;
            default: out << c; break;
        }
    }
    return out.str();
}

std::string fmt(double v, int p = 3) {
    if (std::isnan(v)) return "NaN";
    if (std::isinf(v)) return (v > 0) ? "Inf" : "-Inf";
    std::ostringstream os;
    os << std::fixed << std::setprecision(p) << v;
    return os.str();
}

bool approx(double a, double b, double tol) {
    return std::isfinite(a) && std::isfinite(b) && std::fabs(a - b) <= tol;
}

const char* detect_abi() {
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

double measure_gain_db(const FilterParams& p, double test_freq_hz,
                       std::size_t warmup_frames, std::size_t meas_frames) {
    auto engine = std::make_unique<AuralisEqEngine>();
    engine->request_transition_frames(0);
    if (engine->publish_band_params(0, p) != ValidationError::None) {
        return std::numeric_limits<double>::quiet_NaN();
    }

    constexpr std::size_t block = 256;
    // Keep amplitude inside the SoftLimiter linear transparent zone even for +12 dB Q=4 BP.
    constexpr double amp = 0.10;
    std::vector<float> buf(block * 2, 0.0f);
    double sum_in_sq = 0.0;
    double sum_out_sq = 0.0;
    const std::size_t total = warmup_frames + meas_frames;
    std::size_t idx = 0;

    while (idx < total) {
        const std::size_t n = std::min(block, total - idx);
        for (std::size_t i = 0; i < n; ++i) {
            const double ph = 2.0 * kPi * test_freq_hz * static_cast<double>(idx + i) / p.sample_rate_hz;
            const float s = static_cast<float>(amp * std::sin(ph));
            buf[i * 2] = s;
            buf[i * 2 + 1] = s;
        }
        engine->process_interleaved(buf.data(), n);
        for (std::size_t i = 0; i < n; ++i) {
            if (idx + i >= warmup_frames) {
                const double ph = 2.0 * kPi * test_freq_hz * static_cast<double>(idx + i) / p.sample_rate_hz;
                const double in = static_cast<double>(static_cast<float>(amp * std::sin(ph)));
                const double out = static_cast<double>(buf[i * 2]);
                sum_in_sq += in * in;
                sum_out_sq += out * out;
            }
        }
        idx += n;
    }

    const double rms_in = std::sqrt(sum_in_sq / static_cast<double>(meas_frames));
    const double rms_out = std::sqrt(sum_out_sq / static_cast<double>(meas_frames));
    const double ratio = (rms_in > 0.0) ? (rms_out / rms_in) : 0.0;
    return (ratio <= 1e-12) ? -240.0 : 20.0 * std::log10(ratio);
}

void add_check(std::vector<SuiteCheck>& checks, int& passed, int& failed,
               const std::string& cat, const std::string& name, bool ok,
               const std::string& detail) {
    checks.push_back(SuiteCheck{cat, name, ok, detail});
    if (ok) {
        ++passed;
    } else {
        ++failed;
    }
}

} // namespace

std::string run_stage2_suite_json(int sample_rate, int bench_iterations) {
    const double fs = (sample_rate >= 8000 && sample_rate <= 384000)
        ? static_cast<double>(sample_rate)
        : 48000.0;
    const int iters = (bench_iterations > 0) ? std::min(bench_iterations, 500) : 100;

    std::vector<SuiteCheck> checks;
    std::vector<SuiteTransition> transitions;
    std::vector<SuiteBench> benches;
    int passed = 0;
    int failed = 0;

    constexpr double q_butter = 0.70710678118654757;
    const std::size_t warmup = static_cast<std::size_t>(std::max(4096.0, fs * 0.15));
    const std::size_t meas = static_cast<std::size_t>(std::max(4096.0, fs * 0.10));

    // 1. All 9 filter modes at requested sample rate.
    {
        const double fc_lp = 1000.0;
        FilterParams lp{FilterType::LowPass, fs, fc_lp, q_butter, 0.0, true};
        double low = measure_gain_db(lp, 100.0, warmup, meas);
        double fc = measure_gain_db(lp, fc_lp, warmup, meas);
        double high = measure_gain_db(lp, 10000.0, warmup, meas);
        add_check(checks, passed, failed, "correctness", "LowPass 1kHz",
                  approx(low, 0.0, 0.30) && approx(fc, -3.01, 0.35) && high < -35.0,
                  "100Hz=" + fmt(low, 2) + "dB 1kHz=" + fmt(fc, 2) + "dB 10kHz=" + fmt(high, 2) + "dB");

        FilterParams hp{FilterType::HighPass, fs, 1000.0, q_butter, 0.0, true};
        low = measure_gain_db(hp, 100.0, warmup, meas);
        fc = measure_gain_db(hp, 1000.0, warmup, meas);
        high = measure_gain_db(hp, 10000.0, warmup, meas);
        add_check(checks, passed, failed, "correctness", "HighPass 1kHz",
                  low < -35.0 && approx(fc, -3.01, 0.35) && approx(high, 0.0, 0.30),
                  "100Hz=" + fmt(low, 2) + "dB 1kHz=" + fmt(fc, 2) + "dB 10kHz=" + fmt(high, 2) + "dB");

        FilterParams bpq{FilterType::BandPassPeakQ, fs, 1000.0, 4.0, 0.0, true};
        fc = measure_gain_db(bpq, 1000.0, warmup, meas);
        add_check(checks, passed, failed, "correctness", "BandPassPeakQ Q=4",
                  approx(fc, 20.0 * std::log10(4.0), 0.35),
                  "1kHz=" + fmt(fc, 2) + "dB");

        FilterParams bp0{FilterType::BandPassPeak0, fs, 1000.0, 4.0, 0.0, true};
        fc = measure_gain_db(bp0, 1000.0, warmup, meas);
        add_check(checks, passed, failed, "correctness", "BandPassPeak0 Q=4",
                  approx(fc, 0.0, 0.35),
                  "1kHz=" + fmt(fc, 2) + "dB");

        FilterParams notch{FilterType::Notch, fs, 1000.0, 4.0, 0.0, true};
        fc = measure_gain_db(notch, 1000.0, warmup * 2, meas);
        add_check(checks, passed, failed, "correctness", "Notch 1kHz Q=4",
                  fc < -38.0,
                  "1kHz=" + fmt(fc, 2) + "dB");

        FilterParams ap{FilterType::AllPass, fs, 1000.0, 1.0, 0.0, true};
        fc = measure_gain_db(ap, 1000.0, warmup, meas);
        add_check(checks, passed, failed, "correctness", "AllPass 1kHz Q=1",
                  approx(fc, 0.0, 0.08),
                  "1kHz=" + fmt(fc, 3) + "dB");

        FilterParams pk{FilterType::PeakingEq, fs, 1000.0, 1.41421356, 6.0, true};
        fc = measure_gain_db(pk, 1000.0, warmup, meas);
        add_check(checks, passed, failed, "correctness", "PeakingEq +6dB 1kHz",
                  approx(fc, 6.0, 0.35),
                  "1kHz=" + fmt(fc, 2) + "dB");

        FilterParams ls{FilterType::LowShelf, fs, 250.0, q_butter, 6.0, true};
        low = measure_gain_db(ls, 40.0, warmup * 2, meas);
        add_check(checks, passed, failed, "correctness", "LowShelf +6dB 250Hz",
                  approx(low, 6.0, 0.45),
                  "40Hz=" + fmt(low, 2) + "dB");

        FilterParams hs{FilterType::HighShelf, fs, 4000.0, q_butter, -6.0, true};
        high = measure_gain_db(hs, 16000.0, warmup, meas);
        add_check(checks, passed, failed, "correctness", "HighShelf -6dB 4kHz",
                  approx(high, -6.0, 0.45),
                  "16kHz=" + fmt(high, 2) + "dB");
    }

    // 2. Stage 2.1: Reset & stale pre-reset mailbox drop.
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(256);
        std::vector<float> buf(64 * 2, 0.25f);
        engine->publish_band_params(0, {FilterType::PeakingEq, fs, 1000.0, 2.0, 6.0, true});
        engine->process_interleaved(buf.data(), 64);
        // Queue a pending update while mid-transition.
        engine->publish_band_params(0, {FilterType::PeakingEq, fs, 2000.0, 2.0, -6.0, true});
        engine->process_interleaved(buf.data(), 64);
        const bool had_pending = engine->has_any_pending_update();
        // Publish a stale pre-reset update and immediately request ResetBand.
        engine->publish_band_params(0, {FilterType::PeakingEq, fs, 4000.0, 2.0, 12.0, true});
        engine->request_reset_band(0);
        engine->process_interleaved(buf.data(), 64);
        const auto st = engine->stats();
        const bool ok = had_pending && !engine->has_any_pending_update() &&
                        !engine->is_any_band_transitioning() && st.stale_snapshots_dropped >= 1;
        add_check(checks, passed, failed, "reset", "Reset clears pending & drops stale snapshot",
                  ok,
                  "had_pending=" + std::string(had_pending ? "1" : "0") +
                      " stale_dropped=" + std::to_string(st.stale_snapshots_dropped));
    }

    // 3. Stage 2.1: Output protection under extreme 16-band +18 dB cascade.
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(0);
        for (std::size_t b = 0; b < kMaxBands; ++b) {
            engine->publish_band_params(b, {FilterType::PeakingEq, fs, 1000.0, 0.7071, 18.0, true});
        }
        std::vector<float> buf(512 * 2, 0.0f);
        for (std::size_t i = 0; i < 512; ++i) {
            const float s = static_cast<float>(0.5 * std::sin(2.0 * kPi * 1000.0 * static_cast<double>(i) / fs));
            buf[i * 2] = s;
            buf[i * 2 + 1] = -s;
        }
        engine->process_interleaved(buf.data(), 512);
        bool all_finite = true;
        double peak = 0.0;
        for (float v : buf) {
            if (!std::isfinite(v)) all_finite = false;
            peak = std::max(peak, std::fabs(static_cast<double>(v)));
        }
        const auto st = engine->stats();
        add_check(checks, passed, failed, "headroom", "SoftLimiter bounds 16x +18dB cascade <= 1.0",
                  all_finite && peak <= 1.0 && st.samples_limited > 0,
                  "peak=" + fmt(peak, 4) + " limited=" + std::to_string(st.samples_limited));
    }

    // 4. Stage 2.1: Preamp validation + attenuation.
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        const bool rejects_bad = !engine->request_preamp_gain_db(std::numeric_limits<double>::quiet_NaN()) &&
                                 !engine->request_preamp_gain_db(20.0) &&
                                 !engine->request_preamp_gain_db(-50.0);
        const bool accepts_ok = engine->request_preamp_gain_db(-12.0);
        std::vector<float> buf(256 * 2, 0.5f);
        for (int b = 0; b < 8; ++b) {
            std::fill(buf.begin(), buf.end(), 0.5f);
            engine->process_interleaved(buf.data(), 256);
        }
        const double ratio = std::fabs(static_cast<double>(buf.back())) / 0.5;
        const double db = 20.0 * std::log10(std::max(ratio, 1e-12));
        add_check(checks, passed, failed, "headroom", "Preamp validation & -12dB attenuation",
                  rejects_bad && accepts_ok && approx(db, -12.0, 0.08),
                  "measured=" + fmt(db, 2) + "dB");
    }

    // 5. Transitions: redundant skip + chained acceleration.
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(256);
        std::vector<float> buf(64 * 2, 0.0f);
        std::size_t frame = 0;
        double pre_step = 0.0, trans_step = 0.0, peak = 0.0;
        double prev = 0.0;
        for (int b = 0; b < 64; ++b) {
            if (b == 0) {
                engine->publish_band_params(0, {FilterType::PeakingEq, fs, 400.0, 2.0, 9.0, true});
            } else if (b == 16) {
                // Redundant identical update should be skipped.
                engine->publish_band_params(0, {FilterType::PeakingEq, fs, 400.0, 2.0, 9.0, true});
            } else if (b >= 24 && b <= 32) {
                engine->publish_band_params(0, {FilterType::PeakingEq, fs, 500.0 + (b - 24) * 400.0, 2.0, 9.0, true});
            }
            for (std::size_t i = 0; i < 64; ++i) {
                const float s = static_cast<float>(0.4 * std::sin(2.0 * kPi * 1000.0 * static_cast<double>(frame + i) / fs));
                buf[i * 2] = s;
                buf[i * 2 + 1] = s;
            }
            engine->process_interleaved(buf.data(), 64);
            for (std::size_t i = 0; i < 64; ++i) {
                const double v = static_cast<double>(buf[i * 2]);
                const double step = std::fabs(v - prev);
                prev = v;
                if (b >= 18 && b < 24) pre_step = std::max(pre_step, step);
                if (b >= 24) {
                    trans_step = std::max(trans_step, step);
                    peak = std::max(peak, std::fabs(v));
                }
            }
            frame += 64;
        }
        const auto st = engine->stats();
        const double vs_env = (pre_step > 1e-6) ? (trans_step / pre_step) : 1.0;
        transitions.push_back(SuiteTransition{
            "Repeated freq jumps (with redundant skip & chained accel)",
            pre_step, trans_step, vs_env, peak, st.samples_limited,
            st.chained_transitions_accelerated,
            "redundant_skipped=" + std::to_string(st.redundant_updates_skipped) +
                ", coalesced=" + std::to_string(st.pending_coalesced)
        });
        add_check(checks, passed, failed, "transitions", "Redundant skip & chained accel",
                  st.redundant_updates_skipped >= 1 && st.chained_transitions_accelerated >= 1 && peak < 1.0,
                  "skipped=" + std::to_string(st.redundant_updates_skipped) +
                      " accel=" + std::to_string(st.chained_transitions_accelerated) +
                      " peak=" + fmt(peak, 4));
    }

    // 6. Non-finite input sanitization & L/R independence.
    {
        auto engine = std::make_unique<AuralisEqEngine>();
        engine->request_transition_frames(0);
        engine->publish_band_params(0, {FilterType::LowPass, fs, 1000.0, 2.0, 0.0, true});
        std::vector<float> buf(256 * 2, 0.0f);
        buf[0] = 0.8f; // L only
        engine->process_interleaved(buf.data(), 256);
        double max_l = 0.0, max_r = 0.0;
        for (std::size_t i = 0; i < 256; ++i) {
            max_l = std::max(max_l, std::fabs(static_cast<double>(buf[i * 2])));
            max_r = std::max(max_r, std::fabs(static_cast<double>(buf[i * 2 + 1])));
        }
        buf[10] = std::numeric_limits<float>::quiet_NaN();
        buf[11] = std::numeric_limits<float>::infinity();
        engine->process_interleaved(buf.data(), 256);
        bool all_finite = true;
        for (float v : buf) {
            if (!std::isfinite(v)) all_finite = false;
        }
        const auto st = engine->stats();
        add_check(checks, passed, failed, "stability", "L/R independence & non-finite sanitization",
                  max_l > 0.01 && max_r == 0.0 && all_finite && st.non_finite_inputs_sanitized == 2,
                  "maxL=" + fmt(max_l, 4) + " maxR=" + fmt(max_r, 6) +
                      " sanitized=" + std::to_string(st.non_finite_inputs_sanitized));
    }

    // 7. Compact stereo benchmark grid at selected sample rate.
    const std::array<int, 5> filter_counts = {1, 4, 8, 12, 16};
    const std::array<int, 4> block_sizes = {64, 128, 256, 512};
    for (int fc : filter_counts) {
        for (int bs : block_sizes) {
            auto engine = std::make_unique<AuralisEqEngine>();
            engine->request_transition_frames(256);
            for (int b = 0; b < fc; ++b) {
                double freq = 60.0 * std::pow(1.42, static_cast<double>(b));
                if (freq > fs * 0.42) freq = fs * 0.42;
                engine->publish_band_params(
                    static_cast<std::size_t>(b),
                    {FilterType::PeakingEq, fs, freq, 1.4, (b % 2 == 0) ? 3.0 : -2.5, true});
            }
            std::vector<float> pcm(static_cast<std::size_t>(bs) * 2, 0.0f);
            for (int i = 0; i < bs; ++i) {
                pcm[static_cast<std::size_t>(i) * 2] = static_cast<float>(0.25 * std::sin(2.0 * kPi * 440.0 * i / fs));
                pcm[static_cast<std::size_t>(i) * 2 + 1] = static_cast<float>(0.25 * std::cos(2.0 * kPi * 880.0 * i / fs));
            }
            for (int warm = 0; warm < 8; ++warm) {
                engine->process_interleaved(pcm.data(), static_cast<std::size_t>(bs));
            }
            std::vector<double> times;
            times.reserve(static_cast<std::size_t>(iters));
            for (int it = 0; it < iters; ++it) {
                pcm[0] = static_cast<float>(0.25 * ((it & 1) ? 1.0 : -1.0));
                const auto t0 = std::chrono::steady_clock::now();
                engine->process_interleaved(pcm.data(), static_cast<std::size_t>(bs));
                const auto t1 = std::chrono::steady_clock::now();
                times.push_back(std::chrono::duration<double, std::micro>(t1 - t0).count());
                float guard = pcm[static_cast<std::size_t>(bs) * 2 - 1];
                do_not_optimize(guard);
            }
            std::sort(times.begin(), times.end());
            const double mean = std::accumulate(times.begin(), times.end(), 0.0) / static_cast<double>(times.size());
            const std::size_t p95_i = std::min(times.size() - 1,
                static_cast<std::size_t>(std::ceil(0.95 * static_cast<double>(times.size()))) - 1);
            const double budget = (static_cast<double>(bs) / fs) * 1e6;
            benches.push_back(SuiteBench{fc, bs, mean, times[p95_i], times.back(), budget, (mean / budget) * 100.0});
        }
    }

    const MemoryFootprint mem = AuralisEqEngine::memory_footprint();
    std::ostringstream out;
    out << "{\n"
        << "  \"engine\": \"auralis_eq_proto (Stage 2.1)\",\n"
        << "  \"abi\": \"" << detect_abi() << "\",\n"
        << "  \"sample_rate\": " << static_cast<int>(fs) << ",\n"
        << "  \"overall_pass\": " << (failed == 0 ? "true" : "false") << ",\n"
        << "  \"passed_checks\": " << passed << ",\n"
        << "  \"total_checks\": " << (passed + failed) << ",\n"
        << "  \"memory_total_bytes\": " << mem.total_engine_bytes << ",\n"
        << "  \"tests\": [\n";
    for (std::size_t i = 0; i < checks.size(); ++i) {
        const auto& c = checks[i];
        out << "    {\"category\": \"" << json_escape(c.category)
            << "\", \"name\": \"" << json_escape(c.name)
            << "\", \"passed\": " << (c.passed ? "true" : "false")
            << ", \"detail\": \"" << json_escape(c.detail) << "\"}"
            << (i + 1 < checks.size() ? "," : "") << "\n";
    }
    out << "  ],\n  \"transitions\": [\n";
    for (std::size_t i = 0; i < transitions.size(); ++i) {
        const auto& t = transitions[i];
        out << "    {\"scenario\": \"" << json_escape(t.scenario)
            << "\", \"pre_step\": " << t.pre_step
            << ", \"trans_step\": " << t.trans_step
            << ", \"vs_env\": " << t.vs_env
            << ", \"peak\": " << t.peak
            << ", \"limited_samples\": " << t.limited_samples
            << ", \"chained_accel\": " << t.chained_accel
            << ", \"note\": \"" << json_escape(t.note) << "\"}"
            << (i + 1 < transitions.size() ? "," : "") << "\n";
    }
    out << "  ],\n  \"benchmarks\": [\n";
    for (std::size_t i = 0; i < benches.size(); ++i) {
        const auto& b = benches[i];
        out << "    {\"filter_count\": " << b.filters
            << ", \"block_size_frames\": " << b.block_frames
            << ", \"mean_us\": " << b.mean_us
            << ", \"p95_us\": " << b.p95_us
            << ", \"max_us\": " << b.max_us
            << ", \"budget_us\": " << b.budget_us
            << ", \"mean_budget_pct\": " << b.mean_budget_pct << "}"
            << (i + 1 < benches.size() ? "," : "") << "\n";
    }
    out << "  ],\n  \"findings\": [\n"
        << "    {\"severity\": \"INFO\", \"area\": \"Linkage\", \"message\": \"Executed directly via linked auralis_eq_proto inside libfxdsp_feasibility.so.\"},\n"
        << "    {\"severity\": \"INFO\", \"area\": \"Protection\", \"message\": \"Default SoftLimiter (knee=0.90, limit=1.0) is linear below -0.9 dBFS and strictly < 1.0 under extreme boost.\"}\n"
        << "  ]\n}\n";
    return out.str();
}

} // namespace auralis::eq
