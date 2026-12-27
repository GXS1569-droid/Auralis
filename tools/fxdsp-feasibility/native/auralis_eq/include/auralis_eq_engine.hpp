#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

#include "auralis_eq_coefficients.hpp"
#include "auralis_eq_kernel.hpp"
#include "auralis_eq_queue.hpp"
#include "auralis_eq_types.hpp"

namespace auralis::eq {

// Isolated AURALIS-owned stereo parametric EQ engine prototype.
//
// Threading model:
// - Exactly ONE control/producer thread calls publish_*() / request_*().
// - Exactly ONE audio/consumer thread calls process_interleaved() / reset_audio_thread().
// - Zero heap allocations, zero locks, zero blocking waits, zero I/O, zero logging
//   and zero Android framework calls inside process_interleaved().
//
// Transition strategy:
// - Does NOT linearly interpolate arbitrary biquad coefficients.
// - Each band preallocates two complete stereo TDF-II filter slots (active_ and
//   outgoing_) plus one pending_ snapshot slot.
// - On parameter update when idle, active_ (with live delay state!) moves to
//   outgoing_, the new validated coefficients load into active_ with cleared
//   state, and output crossfades via C1 cubic smoothstep over fade_length_frames_.
// - If further updates arrive mid-transition, they coalesce in pending_ without
//   disturbing the in-flight crossfade and are promoted seamlessly once it completes.
class AuralisEqEngine {
public:
    AuralisEqEngine() noexcept;

    AuralisEqEngine(const AuralisEqEngine&) = delete;
    AuralisEqEngine& operator=(const AuralisEqEngine&) = delete;

    // ----- Control / Producer thread API (off audio thread) -----

    // Validates params, computes normalized double coefficients, verifies Jury
    // stability, and publishes to the band's wait-free triple-buffer mailbox.
    // Returns ValidationError::None on success; invalid params are NEVER published.
    ValidationError publish_band_params(std::size_t band_index,
                                        const FilterParams& params) noexcept;

    // Convenience: publishes an explicit bypass snapshot for band_index.
    bool publish_band_bypass(std::size_t band_index) noexcept;

    // Ordered control commands (SPSC ring buffer, non-blocking).
    bool request_reset_band(std::size_t band_index) noexcept;
    bool request_reset_all() noexcept;
    bool request_master_bypass(bool bypass) noexcept;
    bool request_transition_frames(std::size_t frames) noexcept;

    // ----- Audio / Consumer thread API (real-time safe) -----

    // Drains queued commands & per-band mailboxes at the start of the block and
    // processes interleaved stereo float PCM [L0, R0, L1, R1, ...] in place.
    void process_interleaved(float* interleaved_pcm, std::size_t frames) noexcept;

    // Clears all delay state while preserving configured coefficients & enabled flags.
    void reset_audio_thread() noexcept;

    // ----- Inspection / Telemetry (audio-thread or post-stop inspection only) -----

    EngineStats stats() const noexcept;
    bool is_any_band_transitioning() const noexcept;
    std::size_t transition_frames() const noexcept;
    bool master_bypass() const noexcept;
    static MemoryFootprint memory_footprint() noexcept;

private:
    struct BandRuntime {
        StereoBiquadSlot active{};
        StereoBiquadSlot outgoing{};
        BandSnapshot pending{};
        bool has_pending = false;
        bool transitioning = false;
        std::size_t fade_pos = 0;
        std::size_t fade_len = 0;
        double fade_inv_len = 0.0;

        void clear_state_preserve_params() noexcept;
    };

    void drain_control_messages() noexcept;
    void apply_command(const ControlCommand& cmd) noexcept;
    void apply_band_snapshot(std::size_t idx, const BandSnapshot& snap) noexcept;
    void start_transition(BandRuntime& band, const BandSnapshot& next) noexcept;
    void process_band_frame(BandRuntime& band, double& l, double& r) noexcept;

    // Audio-thread-owned DSP state (never touched by producer thread).
    std::array<BandRuntime, kMaxBands> bands_{};
    std::size_t transition_frames_ = kDefaultTransitionFrames;
    bool master_bypass_ = false;
    EngineStats stats_{};

    // Wait-free cross-thread handoff structures (preallocated inline).
    std::array<BandTripleBuffer, kMaxBands> mailboxes_{};
    SpscRingBuffer<ControlCommand, kCommandQueueCapacity> command_queue_{};

    // Producer-thread-only sequence counter.
    std::uint64_t next_sequence_ = 1;
};

} // namespace auralis::eq
