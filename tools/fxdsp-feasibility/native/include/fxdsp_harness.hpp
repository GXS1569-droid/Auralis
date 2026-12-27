#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "filters/biquad.h"

namespace auralis::feasibility {

constexpr const char* kFxdspRepo = "https://github.com/kdrag0n/fxdsp";
constexpr const char* kFxdspRevision = "8e821816e1ccfeb92e6211c47d8b7b8f6e0da4c3";
constexpr const char* kFxdspLicense = "MIT";

struct TestCaseResult {
    std::string category;
    std::string name;
    bool passed = false;
    std::string detail;
};

struct FreqResponseSample {
    int sample_rate = 0;
    std::string filter_type;
    float center_freq_hz = 0.0f;
    float q = 0.0f;
    float gain_db = 0.0f;
    float measured_low_db = 0.0f;
    float measured_center_db = 0.0f;
    float measured_high_db = 0.0f;
    float graph_center_db = 0.0f;
    bool passed = false;
    std::string note;
};

struct TransitionMeasurement {
    std::string scenario;
    float peak_step_delta = 0.0f;
    float baseline_step_delta = 0.0f;
    float jump_ratio = 0.0f;
    float post_update_first_sample = 0.0f;
    std::string note;
};

struct RealTimeMeasurement {
    std::string operation;
    uint64_t new_calls = 0;
    uint64_t delete_calls = 0;
    uint64_t bytes_allocated = 0;
    bool rt_safe_alloc = false;
    std::string note;
};

struct BenchmarkRow {
    int sample_rate = 0;
    int filter_count = 0;
    int block_size_frames = 0;
    int iterations = 0;
    double mean_us = 0.0;
    double p95_us = 0.0;
    double max_us = 0.0;
    double budget_us = 0.0;
    double mean_budget_pct = 0.0;
    double max_budget_pct = 0.0;
    bool meets_deadline = false;
};

struct DiagnosticFinding {
    std::string severity; // INFO, WARN, LIMITATION
    std::string area;
    std::string message;
};

struct SuiteReport {
    bool overall_pass = false;
    std::string platform;
    std::string abi;
    std::string compiler;
    int total_checks = 0;
    int passed_checks = 0;
    int failed_checks = 0;
    std::vector<TestCaseResult> tests;
    std::vector<FreqResponseSample> freq_responses;
    std::vector<TransitionMeasurement> transitions;
    std::vector<RealTimeMeasurement> rt_safety;
    std::vector<BenchmarkRow> benchmarks;
    std::vector<DiagnosticFinding> findings;
};

// Interleaved stereo float PCM adapter with independent L/R BiquadFilter state.
class StereoBiquadChain {
public:
    StereoBiquadChain() = default;

    void add_band(fxdsp::BiquadFilterType type, float sample_rate, float center_freq,
                  float q, float gain_db = 0.0f);
    void replace_band(std::size_t idx, fxdsp::BiquadFilterType type, float sample_rate,
                      float center_freq, float q, float gain_db = 0.0f);
    void clear();
    void reset();

    // Processes interleaved stereo PCM [L0, R0, L1, R1, ...] in place.
    void process_interleaved(float* interleaved_pcm, std::size_t frames);

    // Direct accessors for verifying independent L/R state and config.
    fxdsp::BiquadFilter& left_band(std::size_t idx);
    fxdsp::BiquadFilter& right_band(std::size_t idx);
    std::size_t band_count() const;

private:
    std::vector<fxdsp::BiquadFilter> left_;
    std::vector<fxdsp::BiquadFilter> right_;
};

// Executes the complete deterministic feasibility suite.
// bench_iterations controls repetitions per (filter_count, block_size) cell.
SuiteReport run_full_suite(int primary_bench_sample_rate = 48000,
                           int bench_iterations = 200);

std::string format_report_json(const SuiteReport& report);
std::string format_report_markdown(const SuiteReport& report);
std::string format_report_text(const SuiteReport& report);

} // namespace auralis::feasibility
