#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

#include "auralis_eq_coefficients.hpp"
#include "auralis_eq_kernel.hpp"
#include "auralis_eq_queue.hpp"
#include "auralis_eq_types.hpp"

namespace auralis::eq {

// Isolated AURALIS-owned stereo parametric EQ engine prototype (Stage 2.1).
//
// Threading model:
// - Exactly ONE control/producer thread calls publish_*() / request_*().
// - Exactly ONE audio/consumer thread calls process_interleaved() / reset_audio_thread().
// - Zero heap allocations, zero locks, zero blocking waits, zero I/O, zero logging
//   and zero Android framework calls inside process_interleaved().
//
// Transition & reset model:
// - Does NOT linearly interpolate arbitrary biquad coefficients.
// - Each band preallocates active_, outgoing_, and one coalescing pending_ slot.
// - Reset clears active & outgoing delay state, stops any active transition,
//   clears pending_ / has_pending, records last_reset_sequence so older pre-reset
//   mailbox snapshots are dropped deterministically, and preserves active params.
// - Redundant identical snapshots are skipped to avoid unnecessary crossfades.
// - Chained pending updates promote cleanly with accelerated fade length
//   (max(kMinChainedTransitionFrames, transition_frames_ / 2)) to cut drag lag.
//
// Output protection:
// - Optional smoothed preamp/headroom gain (default 0.0 dB).
// - Default OutputProtectionMode::SoftLimiter (knee = 0.90 * limit, limit = 1.0),
//   bit-exact transparent below -0.9 dBFS while strictly preventing overflow.
class AuralisEqEngine {
public:
    AuralisEqEngine() noexcept;

    AuralisEqEngine(const AuralisEqEngine&) = delete;
    AuralisEqEngine& operator=(const AuralisEqEngine&) = delete;

    // ----- Control / Producer thread API (off audio thread) -----

    ValidationError publish_band_params(std::size_t band_index,
                                        const FilterParams& params) noexcept;
    bool publish_band_bypass(std::size_t band_index) noexcept;

    bool request_reset_band(std::size_t band_index) noexcept;
    bool request_reset_all() noexcept;
    bool request_master_bypass(bool bypass) noexcept;
    bool request_transition_frames(std::size_t frames) noexcept;
    bool request_preamp_gain_db(double gain_db) noexcept;
    bool request_output_protection(OutputProtectionMode mode,
                                   double limit = kDefaultOutputLimit) noexcept;

    // ----- Audio / Consumer thread API (real-time safe) -----

    void process_interleaved(float* interleaved_pcm, std::size_t frames) noexcept;
    void reset_audio_thread() noexcept;

    // ----- Inspection / Telemetry (audio-thread or post-stop inspection only) -----

    EngineStats stats() const noexcept;
    bool is_any_band_transitioning() const noexcept;
    bool has_any_pending_update() const noexcept;
    std::size_t transition_frames() const noexcept;
    bool master_bypass() const noexcept;
    double preamp_target_linear() const noexcept;
    OutputProtectionMode output_protection_mode() const noexcept;
    double output_limit() const noexcept;
    static MemoryFootprint memory_footprint() noexcept;

private:
    struct BandRuntime {
        StereoBiquadSlot active{};
        StereoBiquadSlot outgoing{};
        BandSnapshot pending{};
        std::uint64_t last_reset_sequence = 0;
        bool has_pending = false;
        bool transitioning = false;
        std::size_t fade_pos = 0;
        std::size_t fade_len = 0;
        double fade_inv_len = 0.0;

        void clear_state_preserve_params(std::uint64_t reset_seq = 0) noexcept;
    };

    void drain_control_messages() noexcept;
    void apply_command(const ControlCommand& cmd) noexcept;
    void apply_band_snapshot(std::size_t idx, const BandSnapshot& snap) noexcept;
    void start_transition(BandRuntime& band, const BandSnapshot& next, bool chained) noexcept;
    void process_band_frame(BandRuntime& band, double& l, double& r) noexcept;

    // Audio-thread-owned DSP state (never touched by producer thread).
    std::array<BandRuntime, kMaxBands> bands_{};
    std::size_t transition_frames_ = kDefaultTransitionFrames;
    bool master_bypass_ = false;
    double preamp_current_linear_ = 1.0;
    double preamp_target_linear_ = 1.0;
    OutputProtectionMode protection_mode_ = OutputProtectionMode::SoftLimiter;
    double output_limit_ = kDefaultOutputLimit;
    EngineStats stats_{};

    // Wait-free cross-thread handoff structures (preallocated inline).
    std::array<BandTripleBuffer, kMaxBands> mailboxes_{};
    SpscRingBuffer<ControlCommand, kCommandQueueCapacity> command_queue_{};

    // Producer-thread-only sequence counter.
    std::uint64_t next_sequence_ = 1;
};

} // namespace auralis::eq
