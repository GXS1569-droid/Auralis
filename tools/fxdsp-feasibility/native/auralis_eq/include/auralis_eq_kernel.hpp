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
