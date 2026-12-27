#include "stage3a_playback_core.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <iomanip>
#include <sstream>

namespace auralis::stage3a {
namespace {

inline bool is_power_of_two(std::size_t n) noexcept {
    return n > 0 && (n & (n - 1)) == 0;
}

inline float sanitize_float(float s, std::uint64_t& sanitized_out) noexcept {
    if (!std::isfinite(s)) {
        ++sanitized_out;
        return 0.0f;
    }
    return s;
}

inline float read_sample_as_float(const std::uint8_t* ptr,
                                  PcmEncoding encoding,
                                  std::uint64_t& sanitized_out) noexcept {
    switch (encoding) {
        case PcmEncoding::Pcm8Bit: {
            // Android AudioFormat.ENCODING_PCM_8BIT is unsigned [0, 255], silence at 128.
            const int v = static_cast<int>(ptr[0]) - 128;
            return static_cast<float>(v) * (1.0f / 128.0f);
        }
        case PcmEncoding::Pcm16Bit: {
            const std::uint16_t u = static_cast<std::uint16_t>(ptr[0]) |
                                    (static_cast<std::uint16_t>(ptr[1]) << 8);
            const std::int16_t s = static_cast<std::int16_t>(u);
            return static_cast<float>(s) * (1.0f / 32768.0f);
        }
        case PcmEncoding::Pcm24BitPacked: {
            std::int32_t s = static_cast<std::int32_t>(ptr[0]) |
                             (static_cast<std::int32_t>(ptr[1]) << 8) |
                             (static_cast<std::int32_t>(ptr[2]) << 16);
            if (s & 0x00800000) {
                s |= ~0x00FFFFFF; // Sign-extend 24-bit two's complement.
            }
            return static_cast<float>(s) * (1.0f / 8388608.0f);
        }
        case PcmEncoding::Pcm32Bit: {
            const std::uint32_t u = static_cast<std::uint32_t>(ptr[0]) |
                                    (static_cast<std::uint32_t>(ptr[1]) << 8) |
                                    (static_cast<std::uint32_t>(ptr[2]) << 16) |
                                    (static_cast<std::uint32_t>(ptr[3]) << 24);
            const std::int32_t s = static_cast<std::int32_t>(u);
            return static_cast<float>(static_cast<double>(s) / 2147483648.0);
        }
        case PcmEncoding::PcmFloat: {
            float f = 0.0f;
            std::memcpy(&f, ptr, sizeof(float));
            return sanitize_float(f, sanitized_out);
        }
        case PcmEncoding::Invalid:
            return 0.0f;
    }
    return 0.0f;
}

inline void update_max_atomic(std::atomic<std::uint64_t>& target, std::uint64_t value) noexcept {
    std::uint64_t cur = target.load(std::memory_order_relaxed);
    while (value > cur &&
           !target.compare_exchange_weak(cur, value, std::memory_order_relaxed, std::memory_order_relaxed)) {
    }
}

inline void update_max_size_atomic(std::atomic<std::size_t>& target, std::size_t value) noexcept {
    std::size_t cur = target.load(std::memory_order_relaxed);
    while (value > cur &&
           !target.compare_exchange_weak(cur, value, std::memory_order_relaxed, std::memory_order_relaxed)) {
    }
}

inline void update_min_size_atomic(std::atomic<std::size_t>& target, std::size_t value) noexcept {
    std::size_t cur = target.load(std::memory_order_relaxed);
    while (value < cur &&
           !target.compare_exchange_weak(cur, value, std::memory_order_relaxed, std::memory_order_relaxed)) {
    }
}

std::string fmt_double(double v, int prec = 2) {
    if (!std::isfinite(v)) return "0.0";
    std::ostringstream os;
    os << std::fixed << std::setprecision(prec) << v;
    return os.str();
}

} // namespace

const char* pcm_encoding_name(PcmEncoding encoding) noexcept {
    switch (encoding) {
        case PcmEncoding::Pcm8Bit: return "PCM_8BIT";
        case PcmEncoding::Pcm16Bit: return "PCM_16BIT";
        case PcmEncoding::Pcm24BitPacked: return "PCM_24BIT_PACKED";
        case PcmEncoding::Pcm32Bit: return "PCM_32BIT";
        case PcmEncoding::PcmFloat: return "PCM_FLOAT";
        case PcmEncoding::Invalid: return "INVALID";
    }
    return "UNKNOWN";
}

std::size_t bytes_per_sample(PcmEncoding encoding) noexcept {
    switch (encoding) {
        case PcmEncoding::Pcm8Bit: return 1;
        case PcmEncoding::Pcm16Bit: return 2;
        case PcmEncoding::Pcm24BitPacked: return 3;
        case PcmEncoding::Pcm32Bit: return 4;
        case PcmEncoding::PcmFloat: return 4;
        case PcmEncoding::Invalid: return 0;
    }
    return 0;
}

const char* config_error_name(ConfigError err) noexcept {
    switch (err) {
        case ConfigError::Ok: return "OK";
        case ConfigError::InvalidSampleRate: return "INVALID_SAMPLE_RATE";
        case ConfigError::UnsupportedChannels: return "UNSUPPORTED_CHANNELS";
        case ConfigError::UnsupportedEncoding: return "UNSUPPORTED_ENCODING";
    }
    return "UNKNOWN";
}

std::size_t convert_pcm_to_stereo_float(
    const std::uint8_t* src_bytes,
    std::size_t src_size_bytes,
    PcmEncoding encoding,
    int channels,
    float* dst_stereo_float,
    std::size_t dst_max_frames,
    std::uint64_t& sanitized_out,
    bool& error_out) noexcept {
    error_out = false;
    if (!src_bytes || !dst_stereo_float || dst_max_frames == 0 || src_size_bytes == 0) {
        if (src_size_bytes > 0 && (!src_bytes || !dst_stereo_float)) {
            error_out = true;
        }
        return 0;
    }
    const std::size_t bps = bytes_per_sample(encoding);
    if (bps == 0 || (channels != 1 && channels != 2)) {
        error_out = true;
        return 0;
    }
    const std::size_t frame_bytes = bps * static_cast<std::size_t>(channels);
    if (src_size_bytes < frame_bytes) {
        error_out = true;
        return 0;
    }
    if ((src_size_bytes % frame_bytes) != 0) {
        // Flag trailing partial frame while still safely converting complete frames.
        error_out = true;
    }

    const std::size_t available_frames = src_size_bytes / frame_bytes;
    const std::size_t frames = std::min(available_frames, dst_max_frames);
    if (channels == 2 && encoding == PcmEncoding::PcmFloat) {
        // Fast path: bulk copy then sanitize any non-finite samples.
        std::memcpy(dst_stereo_float, src_bytes, frames * 2 * sizeof(float));
        const std::size_t samples = frames * 2;
        for (std::size_t i = 0; i < samples; ++i) {
            if (!std::isfinite(dst_stereo_float[i])) {
                dst_stereo_float[i] = 0.0f;
                ++sanitized_out;
            }
        }
        return frames;
    }

    const std::uint8_t* ptr = src_bytes;
    if (channels == 1) {
        for (std::size_t i = 0; i < frames; ++i) {
            const float mono = read_sample_as_float(ptr, encoding, sanitized_out);
            dst_stereo_float[i * 2] = mono;
            dst_stereo_float[i * 2 + 1] = mono;
            ptr += bps;
        }
    } else {
        for (std::size_t i = 0; i < frames; ++i) {
            const float l = read_sample_as_float(ptr, encoding, sanitized_out);
            ptr += bps;
            const float r = read_sample_as_float(ptr, encoding, sanitized_out);
            ptr += bps;
            dst_stereo_float[i * 2] = l;
            dst_stereo_float[i * 2 + 1] = r;
        }
    }
    return frames;
}

bool StereoFloatRingBuffer::allocate(std::size_t power_of_two_capacity_frames) {
    if (!is_power_of_two(power_of_two_capacity_frames) || power_of_two_capacity_frames < 64) {
        return false;
    }
    storage_.assign(power_of_two_capacity_frames * 2, 0.0f);
    capacity_ = power_of_two_capacity_frames;
    mask_ = capacity_ - 1;
    reset();
    return true;
}

void StereoFloatRingBuffer::reset() noexcept {
    write_idx_.store(0, std::memory_order_relaxed);
    read_idx_.store(0, std::memory_order_relaxed);
    reset_counters();
}

void StereoFloatRingBuffer::reset_counters() noexcept {
    overruns_.store(0, std::memory_order_relaxed);
    overrun_frames_.store(0, std::memory_order_relaxed);
    underruns_.store(0, std::memory_order_relaxed);
    underrun_frames_.store(0, std::memory_order_relaxed);
    high_water_.store(0, std::memory_order_relaxed);
    low_water_.store(capacity_, std::memory_order_relaxed);
    saw_read_.store(false, std::memory_order_relaxed);
}

std::size_t StereoFloatRingBuffer::available_to_read() const noexcept {
    const std::size_t w = write_idx_.load(std::memory_order_acquire);
    const std::size_t r = read_idx_.load(std::memory_order_relaxed);
    return w - r;
}

std::size_t StereoFloatRingBuffer::available_to_write() const noexcept {
    const std::size_t w = write_idx_.load(std::memory_order_relaxed);
    const std::size_t r = read_idx_.load(std::memory_order_acquire);
    return capacity_ - (w - r);
}

std::size_t StereoFloatRingBuffer::write(const float* src_stereo, std::size_t frames) noexcept {
    if (!src_stereo || frames == 0 || capacity_ == 0) {
        return 0;
    }
    const std::size_t w = write_idx_.load(std::memory_order_relaxed);
    const std::size_t r = read_idx_.load(std::memory_order_acquire);
    const std::size_t used = w - r;
    const std::size_t free_frames = capacity_ - used;
    const std::size_t to_write = std::min(frames, free_frames);

    if (to_write < frames) {
        overruns_.fetch_add(1, std::memory_order_relaxed);
        overrun_frames_.fetch_add(frames - to_write, std::memory_order_relaxed);
    }

    if (to_write > 0) {
        const std::size_t pos = w & mask_;
        const std::size_t first = std::min(to_write, capacity_ - pos);
        const std::size_t second = to_write - first;
        std::memcpy(storage_.data() + pos * 2, src_stereo, first * 2 * sizeof(float));
        if (second > 0) {
            std::memcpy(storage_.data(), src_stereo + first * 2, second * 2 * sizeof(float));
        }
        write_idx_.store(w + to_write, std::memory_order_release);
        update_max_size_atomic(high_water_, used + to_write);
    }
    return to_write;
}

std::size_t StereoFloatRingBuffer::read(float* dst_stereo, std::size_t frames) noexcept {
    if (!dst_stereo || frames == 0) {
        return 0;
    }
    if (capacity_ == 0) {
        std::memset(dst_stereo, 0, frames * 2 * sizeof(float));
        underruns_.fetch_add(1, std::memory_order_relaxed);
        underrun_frames_.fetch_add(frames, std::memory_order_relaxed);
        return 0;
    }

    const std::size_t r = read_idx_.load(std::memory_order_relaxed);
    const std::size_t w = write_idx_.load(std::memory_order_acquire);
    const std::size_t avail = w - r;
    const std::size_t to_read = std::min(frames, avail);

    if (to_read > 0) {
        const std::size_t pos = r & mask_;
        const std::size_t first = std::min(to_read, capacity_ - pos);
        const std::size_t second = to_read - first;
        std::memcpy(dst_stereo, storage_.data() + pos * 2, first * 2 * sizeof(float));
        if (second > 0) {
            std::memcpy(dst_stereo + first * 2, storage_.data(), second * 2 * sizeof(float));
        }
        read_idx_.store(r + to_read, std::memory_order_release);
    }

    const std::size_t remaining_after = avail - to_read;
    if (!saw_read_.exchange(true, std::memory_order_relaxed)) {
        low_water_.store(remaining_after, std::memory_order_relaxed);
    } else {
        update_min_size_atomic(low_water_, remaining_after);
    }

    if (to_read < frames) {
        std::memset(dst_stereo + to_read * 2, 0, (frames - to_read) * 2 * sizeof(float));
        underruns_.fetch_add(1, std::memory_order_relaxed);
        underrun_frames_.fetch_add(frames - to_read, std::memory_order_relaxed);
    }
    return to_read;
}

Stage3aPlaybackProcessor::Stage3aPlaybackProcessor(std::size_t ring_capacity_frames)
    : engine_(std::make_unique<auralis::eq::AuralisEqEngine>()),
      decoder_staging_(kStagingFrames * 2, 0.0f) {
    if (!ring_.allocate(ring_capacity_frames)) {
        ring_.allocate(StereoFloatRingBuffer::kDefaultCapacityFrames);
    }
    engine_->request_transition_frames(auralis::eq::kDefaultTransitionFrames);
    engine_->request_output_protection(auralis::eq::OutputProtectionMode::SoftLimiter,
                                       auralis::eq::kDefaultOutputLimit);
}

ConfigError Stage3aPlaybackProcessor::configure(int sample_rate_hz,
                                                int channels,
                                                PcmEncoding encoding) {
    if (sample_rate_hz < static_cast<int>(auralis::eq::kMinSampleRateHz) ||
        sample_rate_hz > static_cast<int>(auralis::eq::kMaxSampleRateHz)) {
        configured_.store(false, std::memory_order_release);
        return ConfigError::InvalidSampleRate;
    }
    if (channels != 1 && channels != 2) {
        configured_.store(false, std::memory_order_release);
        return ConfigError::UnsupportedChannels;
    }
    if (bytes_per_sample(encoding) == 0) {
        configured_.store(false, std::memory_order_release);
        return ConfigError::UnsupportedEncoding;
    }

    std::lock_guard<std::mutex> lock(control_mutex_);
    last_sample_rate_hz_ = static_cast<double>(sample_rate_hz);
    sample_rate_hz_.store(sample_rate_hz, std::memory_order_relaxed);
    channel_count_.store(channels, std::memory_order_relaxed);
    source_encoding_.store(static_cast<std::int32_t>(encoding), std::memory_order_relaxed);
    ring_.reset();
    engine_->reset_audio_thread();
    was_eq_enabled_ = false;
    configured_.store(true, std::memory_order_release);
    return ConfigError::Ok;
}

void Stage3aPlaybackProcessor::reset_buffers() noexcept {
    ring_.reset();
    engine_->reset_audio_thread();
    was_eq_enabled_ = false;
}

std::size_t Stage3aPlaybackProcessor::push_encoded_pcm(const std::uint8_t* pcm_bytes,
                                                       std::size_t size_bytes,
                                                       PcmEncoding encoding,
                                                       int channels) noexcept {
    if (!configured_.load(std::memory_order_acquire) || !pcm_bytes || size_bytes == 0) {
        if (size_bytes > 0 && !pcm_bytes) {
            pcm_convert_errors_.fetch_add(1, std::memory_order_relaxed);
        }
        return 0;
    }

    const std::size_t bps = bytes_per_sample(encoding);
    if (bps == 0 || (channels != 1 && channels != 2)) {
        pcm_convert_errors_.fetch_add(1, std::memory_order_relaxed);
        return 0;
    }

    const std::size_t frame_bytes = bps * static_cast<std::size_t>(channels);
    std::size_t offset = 0;
    std::size_t total_written = 0;
    std::uint64_t sanitized = 0;
    bool had_error = false;

    while (offset + frame_bytes <= size_bytes) {
        const std::size_t remaining_frames = (size_bytes - offset) / frame_bytes;
        const std::size_t chunk_frames = std::min(remaining_frames, kStagingFrames);
        const std::size_t chunk_bytes = chunk_frames * frame_bytes;
        bool chunk_err = false;
        const std::size_t converted = convert_pcm_to_stereo_float(
            pcm_bytes + offset, chunk_bytes, encoding, channels,
            decoder_staging_.data(), chunk_frames, sanitized, chunk_err);
        if (chunk_err) {
            had_error = true;
        }
        if (converted > 0) {
            total_written += ring_.write(decoder_staging_.data(), converted);
        }
        offset += chunk_bytes;
    }

    if (offset < size_bytes) {
        // Trailing partial frame bytes.
        had_error = true;
    }
    if (had_error) {
        pcm_convert_errors_.fetch_add(1, std::memory_order_relaxed);
    }
    if (sanitized > 0) {
        non_finite_inputs_sanitized_.fetch_add(sanitized, std::memory_order_relaxed);
    }
    if (total_written > 0) {
        frames_pushed_.fetch_add(total_written, std::memory_order_relaxed);
    }
    return total_written;
}

std::size_t Stage3aPlaybackProcessor::render_stereo_float(float* out_stereo,
                                                          std::size_t frames) noexcept {
    if (!out_stereo || frames == 0) {
        return 0;
    }

    const auto t0 = std::chrono::steady_clock::now();
    const std::size_t real_frames = ring_.read(out_stereo, frames);
    const bool enabled = eq_enabled_.load(std::memory_order_acquire);

    if (enabled && configured_.load(std::memory_order_acquire)) {
        if (!was_eq_enabled_) {
            // Clear stale delay state when transitioning from true bypass -> EQ active.
            engine_->reset_audio_thread();
            was_eq_enabled_ = true;
        }
        // Real DSP processing via unmodified Stage 2.1 AuralisEqEngine.
        engine_->process_interleaved(out_stereo, frames);
        frames_eq_processed_.fetch_add(frames, std::memory_order_relaxed);

        // Mirror engine telemetry into atomics on the audio thread itself
        // so UI diagnostics reads never race on plain uint64_t fields.
        const auralis::eq::EngineStats st = engine_->stats();
        non_finite_inputs_sanitized_.store(
            st.non_finite_inputs_sanitized, std::memory_order_relaxed);
        non_finite_outputs_guarded_.store(
            st.non_finite_outputs_guarded + st.post_cast_non_finite_guarded,
            std::memory_order_relaxed);
        samples_limited_.store(st.samples_limited, std::memory_order_relaxed);
    } else {
        // TRUE BYPASS: AuralisEqEngine::process_interleaved() is NOT called.
        was_eq_enabled_ = false;
        frames_bypassed_.fetch_add(frames, std::memory_order_relaxed);
    }

    const auto t1 = std::chrono::steady_clock::now();
    const std::uint64_t elapsed_ns = static_cast<std::uint64_t>(
        std::max<std::int64_t>(0, std::chrono::duration_cast<std::chrono::nanoseconds>(t1 - t0).count()));
    render_calls_.fetch_add(1, std::memory_order_relaxed);
    render_total_ns_.fetch_add(elapsed_ns, std::memory_order_relaxed);
    render_last_ns_.store(elapsed_ns, std::memory_order_relaxed);
    update_max_atomic(render_max_ns_, elapsed_ns);
    frames_rendered_.fetch_add(frames, std::memory_order_relaxed);
    return real_frames;
}

void Stage3aPlaybackProcessor::set_eq_enabled(bool enabled) noexcept {
    eq_enabled_.store(enabled, std::memory_order_release);
}

auralis::eq::ValidationError Stage3aPlaybackProcessor::set_band_params(
    std::size_t band_index,
    auralis::eq::FilterType type,
    double center_freq_hz,
    double q,
    double gain_db,
    bool enabled) {
    std::lock_guard<std::mutex> lock(control_mutex_);
    const auralis::eq::FilterParams params{
        type, last_sample_rate_hz_, center_freq_hz, q, gain_db, enabled
    };
    return engine_->publish_band_params(band_index, params);
}

bool Stage3aPlaybackProcessor::set_band_bypass(std::size_t band_index) {
    std::lock_guard<std::mutex> lock(control_mutex_);
    return engine_->publish_band_bypass(band_index);
}

bool Stage3aPlaybackProcessor::set_preamp_gain_db(double gain_db) {
    std::lock_guard<std::mutex> lock(control_mutex_);
    const bool ok = engine_->request_preamp_gain_db(gain_db);
    if (ok) {
        preamp_db_.store(gain_db, std::memory_order_relaxed);
    }
    return ok;
}

bool Stage3aPlaybackProcessor::set_output_protection(auralis::eq::OutputProtectionMode mode,
                                                     double limit) {
    std::lock_guard<std::mutex> lock(control_mutex_);
    const bool ok = engine_->request_output_protection(mode, limit);
    if (ok) {
        protection_mode_.store(static_cast<int>(mode), std::memory_order_relaxed);
    }
    return ok;
}

bool Stage3aPlaybackProcessor::request_reset_all() {
    std::lock_guard<std::mutex> lock(control_mutex_);
    return engine_->request_reset_all();
}

void Stage3aPlaybackProcessor::reset_diagnostics() noexcept {
    ring_.reset_counters();
    frames_pushed_.store(0, std::memory_order_relaxed);
    frames_rendered_.store(0, std::memory_order_relaxed);
    frames_eq_processed_.store(0, std::memory_order_relaxed);
    frames_bypassed_.store(0, std::memory_order_relaxed);
    pcm_convert_errors_.store(0, std::memory_order_relaxed);
    processing_errors_.store(0, std::memory_order_relaxed);
    render_calls_.store(0, std::memory_order_relaxed);
    render_total_ns_.store(0, std::memory_order_relaxed);
    render_last_ns_.store(0, std::memory_order_relaxed);
    render_max_ns_.store(0, std::memory_order_relaxed);
}

DiagnosticsSnapshot Stage3aPlaybackProcessor::get_diagnostics() const noexcept {
    DiagnosticsSnapshot d{};
    d.configured = configured_.load(std::memory_order_acquire);
    d.eq_enabled = eq_enabled_.load(std::memory_order_acquire);
    d.sample_rate_hz = sample_rate_hz_.load(std::memory_order_relaxed);
    d.channel_count = channel_count_.load(std::memory_order_relaxed);
    d.source_encoding = static_cast<PcmEncoding>(source_encoding_.load(std::memory_order_relaxed));
    d.ring_capacity_frames = ring_.capacity_frames();
    d.ring_buffered_frames = ring_.available_to_read();
    d.ring_high_water_frames = ring_.high_water_frames();
    d.ring_low_water_frames = ring_.low_water_frames();
    d.ring_overruns = ring_.overrun_count();
    d.ring_overrun_frames = ring_.overrun_frames();
    d.ring_underruns = ring_.underrun_count();
    d.ring_underrun_frames = ring_.underrun_frames();
    d.frames_pushed = frames_pushed_.load(std::memory_order_relaxed);
    d.frames_rendered = frames_rendered_.load(std::memory_order_relaxed);
    d.frames_eq_processed = frames_eq_processed_.load(std::memory_order_relaxed);
    d.frames_bypassed = frames_bypassed_.load(std::memory_order_relaxed);
    d.pcm_convert_errors = pcm_convert_errors_.load(std::memory_order_relaxed);
    d.processing_errors = processing_errors_.load(std::memory_order_relaxed);
    d.non_finite_inputs_sanitized = non_finite_inputs_sanitized_.load(std::memory_order_relaxed);
    d.non_finite_outputs_guarded = non_finite_outputs_guarded_.load(std::memory_order_relaxed);
    d.samples_limited = samples_limited_.load(std::memory_order_relaxed);
    d.render_calls = render_calls_.load(std::memory_order_relaxed);
    const std::uint64_t total_ns = render_total_ns_.load(std::memory_order_relaxed);
    d.render_mean_us = (d.render_calls > 0)
        ? (static_cast<double>(total_ns) / static_cast<double>(d.render_calls)) / 1000.0
        : 0.0;
    d.render_last_us = static_cast<double>(render_last_ns_.load(std::memory_order_relaxed)) / 1000.0;
    d.render_max_us = static_cast<double>(render_max_ns_.load(std::memory_order_relaxed)) / 1000.0;
    d.preamp_db = preamp_db_.load(std::memory_order_relaxed);
    d.protection_mode = protection_mode_.load(std::memory_order_relaxed);
    return d;
}

std::string Stage3aPlaybackProcessor::get_diagnostics_json() const {
    const DiagnosticsSnapshot d = get_diagnostics();
    std::ostringstream out;
    out << "{"
        << "\"configured\":" << (d.configured ? "true" : "false")
        << ",\"eq_enabled\":" << (d.eq_enabled ? "true" : "false")
        << ",\"sample_rate_hz\":" << d.sample_rate_hz
        << ",\"channel_count\":" << d.channel_count
        << ",\"source_encoding\":\"" << pcm_encoding_name(d.source_encoding) << "\""
        << ",\"ring_capacity_frames\":" << d.ring_capacity_frames
        << ",\"ring_buffered_frames\":" << d.ring_buffered_frames
        << ",\"ring_high_water_frames\":" << d.ring_high_water_frames
        << ",\"ring_low_water_frames\":" << d.ring_low_water_frames
        << ",\"ring_overruns\":" << d.ring_overruns
        << ",\"ring_overrun_frames\":" << d.ring_overrun_frames
        << ",\"ring_underruns\":" << d.ring_underruns
        << ",\"ring_underrun_frames\":" << d.ring_underrun_frames
        << ",\"frames_pushed\":" << d.frames_pushed
        << ",\"frames_rendered\":" << d.frames_rendered
        << ",\"frames_eq_processed\":" << d.frames_eq_processed
        << ",\"frames_bypassed\":" << d.frames_bypassed
        << ",\"pcm_convert_errors\":" << d.pcm_convert_errors
        << ",\"processing_errors\":" << d.processing_errors
        << ",\"non_finite_inputs_sanitized\":" << d.non_finite_inputs_sanitized
        << ",\"non_finite_outputs_guarded\":" << d.non_finite_outputs_guarded
        << ",\"samples_limited\":" << d.samples_limited
        << ",\"render_calls\":" << d.render_calls
        << ",\"render_mean_us\":" << fmt_double(d.render_mean_us, 2)
        << ",\"render_last_us\":" << fmt_double(d.render_last_us, 2)
        << ",\"render_max_us\":" << fmt_double(d.render_max_us, 2)
        << ",\"preamp_db\":" << fmt_double(d.preamp_db, 2)
        << ",\"protection_mode\":" << d.protection_mode
        << "}";
    return out.str();
}

} // namespace auralis::stage3a
