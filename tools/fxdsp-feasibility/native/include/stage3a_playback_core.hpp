#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "auralis_eq_engine.hpp"
#include "auralis_eq_types.hpp"

namespace auralis::stage3a {

// Mirror of android.media.AudioFormat ENCODING_PCM_* constants (host-portable).
enum class PcmEncoding : std::int32_t {
    Invalid = 0,
    Pcm16Bit = 2,      // AudioFormat.ENCODING_PCM_16BIT
    Pcm8Bit = 3,       // AudioFormat.ENCODING_PCM_8BIT
    PcmFloat = 4,      // AudioFormat.ENCODING_PCM_FLOAT
    Pcm24BitPacked = 21, // AudioFormat.ENCODING_PCM_24BIT_PACKED
    Pcm32Bit = 22,     // AudioFormat.ENCODING_PCM_32BIT
};

const char* pcm_encoding_name(PcmEncoding encoding) noexcept;
std::size_t bytes_per_sample(PcmEncoding encoding) noexcept;

enum class ConfigError : std::int32_t {
    Ok = 0,
    InvalidSampleRate = -1,
    UnsupportedChannels = -2,
    UnsupportedEncoding = -3,
};

const char* config_error_name(ConfigError err) noexcept;

// Converts interleaved mono (1 ch) or stereo (2 ch) PCM bytes into interleaved
// stereo float32 frames ([L0, R0, L1, R1, ...]).
// Non-finite float samples are sanitized to 0.0f (counted in sanitized_out).
// Returns number of decoded stereo frames written, or 0 on invalid arguments.
// Real-time safe: zero heap allocations, zero locks, zero I/O.
std::size_t convert_pcm_to_stereo_float(
    const std::uint8_t* src_bytes,
    std::size_t src_size_bytes,
    PcmEncoding encoding,
    int channels,
    float* dst_stereo_float,
    std::size_t dst_max_frames,
    std::uint64_t& sanitized_out,
    bool& error_out) noexcept;

// Fixed-capacity wait-free SPSC ring buffer for interleaved stereo float PCM.
// Threading contract:
// - Single producer thread calls write() exclusively.
// - Single consumer thread calls read() exclusively.
// - reset() may only be called when both threads are stopped.
// - Zero heap allocations after allocate().
class StereoFloatRingBuffer {
public:
    static constexpr std::size_t kDefaultCapacityFrames = 32768; // ~682 ms @ 48 kHz (256 KiB)

    StereoFloatRingBuffer() = default;

    bool allocate(std::size_t power_of_two_capacity_frames);
    void reset() noexcept;

    std::size_t capacity_frames() const noexcept { return capacity_; }
    std::size_t available_to_read() const noexcept;
    std::size_t available_to_write() const noexcept;

    // Writes up to `frames` interleaved stereo float frames.
    // Returns frames actually written. If insufficient space, drops excess and increments overruns.
    std::size_t write(const float* src_stereo, std::size_t frames) noexcept;

    // Reads up to `frames` interleaved stereo float frames.
    // If fewer frames are available, fills remainder with exact 0.0f and increments underruns.
    // Returns number of real (non-zeroed) frames read.
    std::size_t read(float* dst_stereo, std::size_t frames) noexcept;

    std::uint64_t overrun_count() const noexcept { return overruns_.load(std::memory_order_relaxed); }
    std::uint64_t overrun_frames() const noexcept { return overrun_frames_.load(std::memory_order_relaxed); }
    std::uint64_t underrun_count() const noexcept { return underruns_.load(std::memory_order_relaxed); }
    std::uint64_t underrun_frames() const noexcept { return underrun_frames_.load(std::memory_order_relaxed); }
    std::size_t high_water_frames() const noexcept { return high_water_.load(std::memory_order_relaxed); }
    std::size_t low_water_frames() const noexcept { return low_water_.load(std::memory_order_relaxed); }
    void reset_counters() noexcept;

private:
    std::vector<float> storage_; // 2 * capacity_ floats, preallocated once.
    std::size_t capacity_ = 0;
    std::size_t mask_ = 0;

    alignas(64) std::atomic<std::size_t> write_idx_{0};
    alignas(64) std::atomic<std::size_t> read_idx_{0};

    std::atomic<std::uint64_t> overruns_{0};
    std::atomic<std::uint64_t> overrun_frames_{0};
    std::atomic<std::uint64_t> underruns_{0};
    std::atomic<std::uint64_t> underrun_frames_{0};
    std::atomic<std::size_t> high_water_{0};
    std::atomic<std::size_t> low_water_{0};
    std::atomic<bool> saw_read_{false};
};

struct DiagnosticsSnapshot {
    bool configured = false;
    bool eq_enabled = false;
    int sample_rate_hz = 0;
    int channel_count = 0;
    PcmEncoding source_encoding = PcmEncoding::Invalid;
    std::size_t ring_capacity_frames = 0;
    std::size_t ring_buffered_frames = 0;
    std::size_t ring_high_water_frames = 0;
    std::size_t ring_low_water_frames = 0;
    std::uint64_t ring_overruns = 0;
    std::uint64_t ring_overrun_frames = 0;
    std::uint64_t ring_underruns = 0;
    std::uint64_t ring_underrun_frames = 0;
    std::uint64_t frames_pushed = 0;
    std::uint64_t frames_rendered = 0;
    std::uint64_t frames_eq_processed = 0;
    std::uint64_t frames_bypassed = 0;
    std::uint64_t pcm_convert_errors = 0;
    std::uint64_t processing_errors = 0;
    std::uint64_t non_finite_inputs_sanitized = 0;
    std::uint64_t non_finite_outputs_guarded = 0;
    std::uint64_t samples_limited = 0;
    std::uint64_t render_calls = 0;
    double render_mean_us = 0.0;
    double render_last_us = 0.0;
    double render_max_us = 0.0;
    double preamp_db = 0.0;
    int protection_mode = static_cast<int>(auralis::eq::OutputProtectionMode::SoftLimiter);
};

// Stage 3A real-time playback processor wrapping the EXISTING unmodified
// Stage 2.1 auralis::eq::AuralisEqEngine (auralis_eq_proto).
//
// IMPORTANT SOURCE DISCLOSURE:
//   Pinned upstream kdrag0n/fxdsp (third_party/fxdsp/) only contains raw
//   single-channel Direct Form I BiquadFilter with no smoothing, bypass,
//   preamp, or thread-safe update API. This processor therefore reuses
//   auralis::eq::AuralisEqEngine directly (unmodified) for live listening.
//
// Bypass guarantee:
//   When eq_enabled_ == false, render_stereo_float() copies decoded stereo
//   PCM directly to the output buffer and DOES NOT call
//   engine_->process_interleaved(). When switching false -> true, delay
//   state is reset on the audio thread before resuming EQ processing.
//
// Thread-safety contract:
//   - Exactly one decoder thread calls push_encoded_pcm().
//   - Exactly one audio render thread calls render_stereo_float().
//   - Control callers serialize on control_mutex_ (NEVER acquired on
//     decoder or audio threads) before calling AuralisEqEngine producer APIs.
//   - get_diagnostics() reads ONLY std::atomic fields (data-race-free under TSan).
//   - configure() and reset_buffers() must be called while playback threads are stopped.
class Stage3aPlaybackProcessor {
public:
    static constexpr std::size_t kStagingFrames = 4096; // 32 KiB preallocated decoder conversion buffer.

    explicit Stage3aPlaybackProcessor(
        std::size_t ring_capacity_frames = StereoFloatRingBuffer::kDefaultCapacityFrames);

    Stage3aPlaybackProcessor(const Stage3aPlaybackProcessor&) = delete;
    Stage3aPlaybackProcessor& operator=(const Stage3aPlaybackProcessor&) = delete;

    // Lifecycle (call only while decoder & audio threads are stopped).
    ConfigError configure(int sample_rate_hz, int channels, PcmEncoding encoding);
    void reset_buffers() noexcept;

    // Decoder producer thread (zero heap allocations, zero locks).
    std::size_t push_encoded_pcm(const std::uint8_t* pcm_bytes,
                                 std::size_t size_bytes,
                                 PcmEncoding encoding,
                                 int channels) noexcept;

    // Audio render consumer thread (zero heap allocations, zero locks).
    // Writes exactly `frames` interleaved stereo float frames to `out_stereo`.
    // Returns number of real (non-underrun) frames read from the ring buffer.
    std::size_t render_stereo_float(float* out_stereo, std::size_t frames) noexcept;

    std::size_t buffered_frames() const noexcept { return ring_.available_to_read(); }
    std::size_t capacity_frames() const noexcept { return ring_.capacity_frames(); }

    // Control path (off audio thread; serialized by control_mutex_).
    void set_eq_enabled(bool enabled) noexcept;
    bool is_eq_enabled() const noexcept { return eq_enabled_.load(std::memory_order_acquire); }

    auralis::eq::ValidationError set_band_params(std::size_t band_index,
                                                 auralis::eq::FilterType type,
                                                 double center_freq_hz,
                                                 double q,
                                                 double gain_db,
                                                 bool enabled);
    bool set_band_bypass(std::size_t band_index);
    bool set_preamp_gain_db(double gain_db);
    bool set_output_protection(auralis::eq::OutputProtectionMode mode,
                               double limit = auralis::eq::kDefaultOutputLimit);
    bool request_reset_all();

    // Diagnostics (TSan-safe: reads only atomics).
    void reset_diagnostics() noexcept;
    DiagnosticsSnapshot get_diagnostics() const noexcept;
    std::string get_diagnostics_json() const;

private:
    std::unique_ptr<auralis::eq::AuralisEqEngine> engine_;
    StereoFloatRingBuffer ring_;
    std::vector<float> decoder_staging_; // Preallocated once: kStagingFrames * 2 floats.

    // Control-path-only mutex (NEVER acquired on decoder or audio threads).
    std::mutex control_mutex_;
    double last_sample_rate_hz_ = 48000.0;

    // Atomic configuration & state.
    std::atomic<bool> configured_{false};
    std::atomic<bool> eq_enabled_{false};
    std::atomic<int> sample_rate_hz_{0};
    std::atomic<int> channel_count_{0};
    std::atomic<std::int32_t> source_encoding_{static_cast<std::int32_t>(PcmEncoding::Invalid)};
    std::atomic<double> preamp_db_{0.0};
    std::atomic<int> protection_mode_{static_cast<int>(auralis::eq::OutputProtectionMode::SoftLimiter)};

    // Audio-thread-only state.
    bool was_eq_enabled_ = false;

    // Atomic telemetry (data-race-free reads from UI thread).
    std::atomic<std::uint64_t> frames_pushed_{0};
    std::atomic<std::uint64_t> frames_rendered_{0};
    std::atomic<std::uint64_t> frames_eq_processed_{0};
    std::atomic<std::uint64_t> frames_bypassed_{0};
    std::atomic<std::uint64_t> pcm_convert_errors_{0};
    std::atomic<std::uint64_t> processing_errors_{0};
    std::atomic<std::uint64_t> non_finite_inputs_sanitized_{0};
    std::atomic<std::uint64_t> non_finite_outputs_guarded_{0};
    std::atomic<std::uint64_t> samples_limited_{0};
    std::atomic<std::uint64_t> render_calls_{0};
    std::atomic<std::uint64_t> render_total_ns_{0};
    std::atomic<std::uint64_t> render_last_ns_{0};
    std::atomic<std::uint64_t> render_max_ns_{0};
};

} // namespace auralis::stage3a
