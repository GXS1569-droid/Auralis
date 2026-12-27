#include "auralis_eq_engine.hpp"

#include <algorithm>
#include <cmath>

namespace auralis::eq {

void AuralisEqEngine::BandRuntime::clear_state_preserve_params(std::uint64_t reset_seq) noexcept {
    // Preserve active.coeffs and active.enabled while clearing all transient
    // runtime state: delay lines, outgoing slot, active crossfade, and any
    // queued pending snapshot (so stale pre-reset updates can never fire later).
    active.reset_state();
    outgoing.reset_state();
    outgoing.coeffs = BiquadCoefficients::bypass();
    outgoing.enabled = false;
    pending = BandSnapshot{};
    has_pending = false;
    transitioning = false;
    fade_pos = 0;
    fade_len = 0;
    fade_inv_len = 0.0;
    if (reset_seq > last_reset_sequence) {
        last_reset_sequence = reset_seq;
    }
}

AuralisEqEngine::AuralisEqEngine() noexcept {
    for (auto& band : bands_) {
        band.active.coeffs = BiquadCoefficients::bypass();
        band.active.enabled = false;
        band.outgoing.coeffs = BiquadCoefficients::bypass();
        band.outgoing.enabled = false;
    }
}

ValidationError AuralisEqEngine::publish_band_params(std::size_t band_index,
                                                     const FilterParams& params) noexcept {
    if (band_index >= kMaxBands) {
        return ValidationError::InvalidBandIndex;
    }
    const CoefficientResult res = compute_biquad_coefficients(params);
    if (!res.ok()) {
        return res.error;
    }

    BandSnapshot snap{};
    snap.coeffs = res.coeffs;
    snap.enabled = params.enabled;
    snap.sequence = next_sequence_++;
    mailboxes_[band_index].publish(snap);
    return ValidationError::None;
}

bool AuralisEqEngine::publish_band_bypass(std::size_t band_index) noexcept {
    if (band_index >= kMaxBands) {
        return false;
    }
    BandSnapshot snap{};
    snap.coeffs = BiquadCoefficients::bypass();
    snap.enabled = false;
    snap.sequence = next_sequence_++;
    mailboxes_[band_index].publish(snap);
    return true;
}

bool AuralisEqEngine::request_reset_band(std::size_t band_index) noexcept {
    if (band_index >= kMaxBands) {
        return false;
    }
    ControlCommand cmd{};
    cmd.kind = CommandKind::ResetBand;
    cmd.band_index = band_index;
    cmd.sequence = next_sequence_++;
    return command_queue_.try_push(cmd);
}

bool AuralisEqEngine::request_reset_all() noexcept {
    ControlCommand cmd{};
    cmd.kind = CommandKind::ResetAll;
    cmd.sequence = next_sequence_++;
    return command_queue_.try_push(cmd);
}

bool AuralisEqEngine::request_master_bypass(bool bypass) noexcept {
    ControlCommand cmd{};
    cmd.kind = CommandKind::SetMasterBypass;
    cmd.value = bypass ? 1u : 0u;
    cmd.sequence = next_sequence_++;
    return command_queue_.try_push(cmd);
}

bool AuralisEqEngine::request_transition_frames(std::size_t frames) noexcept {
    if (frames > kMaxTransitionFrames) {
        return false;
    }
    ControlCommand cmd{};
    cmd.kind = CommandKind::SetTransitionFrames;
    cmd.value = frames;
    cmd.sequence = next_sequence_++;
    return command_queue_.try_push(cmd);
}

bool AuralisEqEngine::request_preamp_gain_db(double gain_db) noexcept {
    if (!std::isfinite(gain_db) || gain_db < kMinPreampGainDb || gain_db > kMaxPreampGainDb) {
        return false;
    }
    ControlCommand cmd{};
    cmd.kind = CommandKind::SetPreampGainDb;
    cmd.fvalue = gain_db;
    cmd.sequence = next_sequence_++;
    return command_queue_.try_push(cmd);
}

bool AuralisEqEngine::request_output_protection(OutputProtectionMode mode, double limit) noexcept {
    if (mode != OutputProtectionMode::Off &&
        mode != OutputProtectionMode::HardClip &&
        mode != OutputProtectionMode::SoftLimiter) {
        return false;
    }
    if (!std::isfinite(limit) || limit < kMinOutputLimit || limit > kMaxOutputLimit) {
        return false;
    }
    ControlCommand cmd{};
    cmd.kind = CommandKind::SetOutputProtection;
    cmd.value = static_cast<std::size_t>(mode);
    cmd.fvalue = limit;
    cmd.sequence = next_sequence_++;
    return command_queue_.try_push(cmd);
}

void AuralisEqEngine::drain_control_messages() noexcept {
    // 1. Apply ordered structural commands first (bounded loop <= kCommandQueueCapacity).
    ControlCommand cmd{};
    std::size_t drained = 0;
    while (drained < kCommandQueueCapacity && command_queue_.try_pop(cmd)) {
        apply_command(cmd);
        ++stats_.commands_applied;
        ++drained;
    }

    // 2. Consume latest coalesced per-band snapshots from wait-free triple buffers.
    for (std::size_t i = 0; i < kMaxBands; ++i) {
        BandSnapshot snap{};
        if (mailboxes_[i].consume(snap)) {
            if (snap.sequence != 0 && snap.sequence <= bands_[i].last_reset_sequence) {
                // Discard snapshot published prior to a ResetBand/ResetAll command.
                ++stats_.stale_snapshots_dropped;
                continue;
            }
            ++stats_.mailbox_updates_applied;
            apply_band_snapshot(i, snap);
        }
    }
}

void AuralisEqEngine::apply_command(const ControlCommand& cmd) noexcept {
    switch (cmd.kind) {
        case CommandKind::ResetBand:
            if (cmd.band_index < kMaxBands) {
                bands_[cmd.band_index].clear_state_preserve_params(cmd.sequence);
            }
            break;
        case CommandKind::ResetAll:
            for (auto& band : bands_) {
                band.clear_state_preserve_params(cmd.sequence);
            }
            break;
        case CommandKind::SetMasterBypass:
            master_bypass_ = (cmd.value != 0u);
            break;
        case CommandKind::SetTransitionFrames:
            transition_frames_ = std::min(cmd.value, kMaxTransitionFrames);
            break;
        case CommandKind::SetPreampGainDb:
            if (std::isfinite(cmd.fvalue) &&
                cmd.fvalue >= kMinPreampGainDb &&
                cmd.fvalue <= kMaxPreampGainDb) {
                preamp_target_linear_ = std::pow(10.0, cmd.fvalue / 20.0);
            }
            break;
        case CommandKind::SetOutputProtection:
            if (std::isfinite(cmd.fvalue) &&
                cmd.fvalue >= kMinOutputLimit &&
                cmd.fvalue <= kMaxOutputLimit) {
                protection_mode_ = static_cast<OutputProtectionMode>(cmd.value);
                output_limit_ = cmd.fvalue;
            }
            break;
        case CommandKind::None:
            break;
    }
}

void AuralisEqEngine::apply_band_snapshot(std::size_t idx, const BandSnapshot& snap) noexcept {
    BandRuntime& band = bands_[idx];

    // Defense-in-depth on audio thread: never activate non-finite/unstable coefficients
    // even if a caller bypassed normal control validation.
    if (!are_coefficients_valid_and_stable(snap.coeffs)) {
        return;
    }

    if (transition_frames_ == 0) {
        band.active.coeffs = snap.coeffs;
        band.active.enabled = snap.enabled;
        band.active.reset_state();
        band.outgoing.reset_state();
        band.outgoing.coeffs = BiquadCoefficients::bypass();
        band.outgoing.enabled = false;
        band.pending = BandSnapshot{};
        band.transitioning = false;
        band.has_pending = false;
        band.fade_pos = 0;
        band.fade_len = 0;
        band.fade_inv_len = 0.0;
        return;
    }

    const bool matches_active =
        (snap.enabled == band.active.enabled) &&
        (!snap.enabled || coefficients_nearly_equal(snap.coeffs, band.active.coeffs));

    if (!band.transitioning) {
        if (matches_active) {
            ++stats_.redundant_updates_skipped;
            return;
        }
        start_transition(band, snap, /*chained=*/false);
        return;
    }

    // Already transitioning: do not disturb outgoing_ mid-crossfade (prevents pops).
    if (matches_active) {
        // Target reverted to current active filter; cancel any queued pending update.
        band.pending = BandSnapshot{};
        band.has_pending = false;
        ++stats_.redundant_updates_skipped;
        return;
    }

    if (band.has_pending) {
        ++stats_.pending_coalesced;
    }
    band.pending = snap;
    band.has_pending = true;
}

void AuralisEqEngine::start_transition(BandRuntime& band,
                                       const BandSnapshot& next,
                                       bool chained) noexcept {
    // Preserve the live outgoing filter's coefficients, enabled state, and delay state.
    band.outgoing = band.active;

    // Install incoming pre-validated coefficients with clean delay state.
    band.active.coeffs = next.coeffs;
    band.active.enabled = next.enabled;
    band.active.reset_state();

    std::size_t len = transition_frames_;
    if (chained && transition_frames_ > kMinChainedTransitionFrames) {
        // Shorten chained transitions during rapid slider drags while preserving
        // C1 smoothstep continuity, reducing worst-case tracking latency.
        len = std::max(kMinChainedTransitionFrames, transition_frames_ / 2);
        ++stats_.chained_transitions_accelerated;
    }

    band.fade_pos = 0;
    band.fade_len = len;
    band.fade_inv_len = 1.0 / static_cast<double>(len);
    band.transitioning = true;
    ++stats_.transitions_started;
}

void AuralisEqEngine::process_band_frame(BandRuntime& band, double& l, double& r) noexcept {
    if (!band.transitioning) {
        if (!band.active.enabled) {
            return;
        }
        l = process_tdf2_sample(band.active.coeffs, band.active.left, l,
                                stats_.non_finite_inputs_sanitized,
                                stats_.non_finite_outputs_guarded);
        r = process_tdf2_sample(band.active.coeffs, band.active.right, r,
                                stats_.non_finite_inputs_sanitized,
                                stats_.non_finite_outputs_guarded);
        return;
    }

    double old_l = l;
    double old_r = r;
    if (band.outgoing.enabled) {
        old_l = process_tdf2_sample(band.outgoing.coeffs, band.outgoing.left, old_l,
                                    stats_.non_finite_inputs_sanitized,
                                    stats_.non_finite_outputs_guarded);
        old_r = process_tdf2_sample(band.outgoing.coeffs, band.outgoing.right, old_r,
                                    stats_.non_finite_inputs_sanitized,
                                    stats_.non_finite_outputs_guarded);
    }

    double new_l = l;
    double new_r = r;
    if (band.active.enabled) {
        new_l = process_tdf2_sample(band.active.coeffs, band.active.left, new_l,
                                    stats_.non_finite_inputs_sanitized,
                                    stats_.non_finite_outputs_guarded);
        new_r = process_tdf2_sample(band.active.coeffs, band.active.right, new_r,
                                    stats_.non_finite_inputs_sanitized,
                                    stats_.non_finite_outputs_guarded);
    }

    const double t = static_cast<double>(band.fade_pos) * band.fade_inv_len;
    const double alpha = smoothstep(t);
    l = flush_denormal(old_l + alpha * (new_l - old_l));
    r = flush_denormal(old_r + alpha * (new_r - old_r));

    ++band.fade_pos;
    if (band.fade_pos >= band.fade_len) {
        band.transitioning = false;
        band.fade_pos = 0;
        band.fade_len = 0;
        band.fade_inv_len = 0.0;
        band.outgoing.reset_state();
        band.outgoing.coeffs = BiquadCoefficients::bypass();
        band.outgoing.enabled = false;
        ++stats_.transitions_completed;

        if (band.has_pending) {
            const BandSnapshot next = band.pending;
            band.pending = BandSnapshot{};
            band.has_pending = false;
            start_transition(band, next, /*chained=*/true);
        }
    }
}

void AuralisEqEngine::process_interleaved(float* interleaved_pcm, std::size_t frames) noexcept {
    if (!interleaved_pcm || frames == 0) {
        return;
    }

    drain_control_messages();

    for (std::size_t i = 0; i < frames; ++i) {
        double l = static_cast<double>(interleaved_pcm[i * 2]);
        double r = static_cast<double>(interleaved_pcm[i * 2 + 1]);

        if (!std::isfinite(l)) {
            l = 0.0;
            ++stats_.non_finite_inputs_sanitized;
        }
        if (!std::isfinite(r)) {
            r = 0.0;
            ++stats_.non_finite_inputs_sanitized;
        }

        // Smooth one-pole preamp/headroom gain ramp (no step clicks).
        if (std::fabs(preamp_target_linear_ - preamp_current_linear_) > 1e-9) {
            preamp_current_linear_ += kPreampRampCoeff * (preamp_target_linear_ - preamp_current_linear_);
        } else {
            preamp_current_linear_ = preamp_target_linear_;
        }

        if (!master_bypass_) {
            l *= preamp_current_linear_;
            r *= preamp_current_linear_;
            for (std::size_t b = 0; b < kMaxBands; ++b) {
                process_band_frame(bands_[b], l, r);
            }
        }

        interleaved_pcm[i * 2] = protect_and_cast_output(
            l, protection_mode_, output_limit_,
            stats_.samples_limited, stats_.post_cast_non_finite_guarded);
        interleaved_pcm[i * 2 + 1] = protect_and_cast_output(
            r, protection_mode_, output_limit_,
            stats_.samples_limited, stats_.post_cast_non_finite_guarded);
    }

    stats_.frames_processed += static_cast<std::uint64_t>(frames);
}

void AuralisEqEngine::reset_audio_thread() noexcept {
    for (auto& band : bands_) {
        band.clear_state_preserve_params();
    }
}

EngineStats AuralisEqEngine::stats() const noexcept {
    EngineStats s = stats_;
    s.command_queue_overflows = command_queue_.overflow_count();
    return s;
}

bool AuralisEqEngine::is_any_band_transitioning() const noexcept {
    for (const auto& band : bands_) {
        if (band.transitioning) {
            return true;
        }
    }
    return false;
}

bool AuralisEqEngine::has_any_pending_update() const noexcept {
    for (const auto& band : bands_) {
        if (band.has_pending) {
            return true;
        }
    }
    return false;
}

std::size_t AuralisEqEngine::transition_frames() const noexcept {
    return transition_frames_;
}

bool AuralisEqEngine::master_bypass() const noexcept {
    return master_bypass_;
}

double AuralisEqEngine::preamp_target_linear() const noexcept {
    return preamp_target_linear_;
}

OutputProtectionMode AuralisEqEngine::output_protection_mode() const noexcept {
    return protection_mode_;
}

double AuralisEqEngine::output_limit() const noexcept {
    return output_limit_;
}

MemoryFootprint AuralisEqEngine::memory_footprint() noexcept {
    MemoryFootprint m{};
    m.total_engine_bytes = sizeof(AuralisEqEngine);
    m.per_band_slot_bytes = sizeof(BandRuntime);
    m.all_band_slots_bytes = sizeof(std::array<BandRuntime, kMaxBands>);
    m.per_mailbox_bytes = sizeof(BandTripleBuffer);
    m.all_mailboxes_bytes = sizeof(std::array<BandTripleBuffer, kMaxBands>);
    m.command_queue_bytes = sizeof(SpscRingBuffer<ControlCommand, kCommandQueueCapacity>);
    m.max_bands = kMaxBands;
    m.command_queue_usable_capacity = SpscRingBuffer<ControlCommand, kCommandQueueCapacity>::kUsableCapacity;
    return m;
}

} // namespace auralis::eq
