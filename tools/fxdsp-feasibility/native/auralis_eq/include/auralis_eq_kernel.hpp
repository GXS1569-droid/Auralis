#pragma once

#include <cmath>
#include <cstdint>

#include "auralis_eq_types.hpp"

namespace auralis::eq {

// Flush subnormal or near-zero values below kDenormalFlushThreshold (~-480 dBFS)
// to exact 0.0 without mutating global CPU FP control registers (MXCSR/FPCR).
inline double flush_denormal(double v) noexcept {
    return (std::fabs(v) < kDenormalFlushThreshold) ? 0.0 : v;
}

inline bool coefficients_nearly_equal(const BiquadCoefficients& a,
                                      const BiquadCoefficients& b,
                                      double eps = kCoeffMatchEpsilon) noexcept {
    return std::fabs(a.b0 - b.b0) <= eps &&
           std::fabs(a.b1 - b.b1) <= eps &&
           std::fabs(a.b2 - b.b2) <= eps &&
           std::fabs(a.a1 - b.a1) <= eps &&
           std::fabs(a.a2 - b.a2) <= eps;
}

// Per-channel state for Transposed Direct Form II (TDF-II) biquad:
//   y[n]  = b0 * x[n] + s1[n-1]
//   s1[n] = b1 * x[n] - a1 * y[n] + s2[n-1]
//   s2[n] = b2 * x[n] - a2 * y[n]
// TDF-II offers superior numerical conditioning over Direct Form I under
// low-cutoff / high-sample-rate poles and time-varying transitions, while
// requiring only two state variables per channel.
struct BiquadChannelState {
    double s1 = 0.0;
    double s2 = 0.0;

    void reset() noexcept {
        s1 = 0.0;
        s2 = 0.0;
    }
};

struct StereoBiquadSlot {
    BiquadCoefficients coeffs = BiquadCoefficients::bypass();
    BiquadChannelState left{};
    BiquadChannelState right{};
    bool enabled = false;

    void reset_state() noexcept {
        left.reset();
        right.reset();
    }
};

// Processes a single sample through one channel of a TDF-II biquad.
// Audio-thread contract: noexcept, zero alloc, zero locks, zero I/O, zero logging.
inline double process_tdf2_sample(const BiquadCoefficients& c,
                                  BiquadChannelState& state,
                                  double input,
                                  std::uint64_t& non_finite_input_count,
                                  std::uint64_t& non_finite_output_count) noexcept {
    double x = input;
    if (!std::isfinite(x)) {
        x = 0.0;
        ++non_finite_input_count;
    }

    const double y = c.b0 * x + state.s1;
    const double next_s1 = c.b1 * x - c.a1 * y + state.s2;
    const double next_s2 = c.b2 * x - c.a2 * y;

    if (!std::isfinite(y) || !std::isfinite(next_s1) || !std::isfinite(next_s2)) {
        state.reset();
        ++non_finite_output_count;
        return 0.0;
    }

    state.s1 = flush_denormal(next_s1);
    state.s2 = flush_denormal(next_s2);
    return flush_denormal(y);
}

// Applies explicit output-range protection and safely converts double -> float.
// - Off: no amplitude shaping; still prevents float overflow to +/-Inf or NaN.
// - HardClip: clamps strictly to [-limit, +limit].
// - SoftLimiter: bit-exact transparent for |x| <= knee; C1 rational soft-knee
//   asymptotically approaching ceiling = limit above knee (zero trig calls).
inline float protect_and_cast_output(double sample,
                                     OutputProtectionMode mode,
                                     double limit,
                                     std::uint64_t& samples_limited,
                                     std::uint64_t& post_cast_non_finite_guarded) noexcept {
    if (!std::isfinite(sample)) {
        ++post_cast_non_finite_guarded;
        return 0.0f;
    }

    double out = sample;
    if (mode == OutputProtectionMode::HardClip) {
        if (out > limit) {
            out = limit;
            ++samples_limited;
        } else if (out < -limit) {
            out = -limit;
            ++samples_limited;
        }
    } else if (mode == OutputProtectionMode::SoftLimiter) {
        const double knee = limit * kDefaultSoftKnee;
        const double mag = std::fabs(out);
        if (mag > knee) {
            const double headroom = limit - knee;
            const double excess = mag - knee;
            const double shaped = knee + headroom * (excess / (excess + headroom));
            out = (out >= 0.0) ? shaped : -shaped;
            ++samples_limited;
        }
    }

    float f = static_cast<float>(out);
    if (!std::isfinite(f)) {
        ++post_cast_non_finite_guarded;
        return (out >= 0.0) ? static_cast<float>(limit) : static_cast<float>(-limit);
    }
    if (mode != OutputProtectionMode::Off) {
        const float flimit = static_cast<float>(limit);
        if (f > flimit) {
            f = flimit;
        } else if (f < -flimit) {
            f = -flimit;
        }
    }
    return f;
}

// C1-continuous cubic smoothstep curve on t in [0, 1]:
//   f(t) = t^2 * (3 - 2*t), f(0)=0, f(1)=1, f'(0)=0, f'(1)=0.
// Chosen for click-free crossfades with zero trig calls and zero LUT memory.
inline double smoothstep(double t) noexcept {
    if (t <= 0.0) {
        return 0.0;
    }
    if (t >= 1.0) {
        return 1.0;
    }
    return t * t * (3.0 - 2.0 * t);
}

} // namespace auralis::eq
