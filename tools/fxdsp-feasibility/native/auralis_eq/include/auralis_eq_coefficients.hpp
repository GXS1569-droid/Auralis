#pragma once

#include "auralis_eq_types.hpp"

namespace auralis::eq {

// Returns true iff every coefficient is finite and the monic denominator
// (1 + a1*z^-1 + a2*z^-2) passes the Jury stability test with margin.
bool are_coefficients_valid_and_stable(const BiquadCoefficients& c) noexcept;

// Computes normalized Audio EQ Cookbook biquad coefficients in IEEE-754 double.
// Strictly off-audio-thread: performs validation, trigonometry, and stability checks.
// On failure, returns the specific ValidationError and safe bypass coefficients.
CoefficientResult compute_biquad_coefficients(const FilterParams& params) noexcept;

// Evaluates theoretical magnitude response |H(e^(jw))| in dB at freq_hz.
// Off-audio-thread helper for UI curves and verification tests.
double evaluate_magnitude_db(const BiquadCoefficients& c,
                             double sample_rate_hz,
                             double freq_hz) noexcept;

// Helper conversion utilities matching FXDSP reference math (double precision).
double octave_bw_to_q(double octaves) noexcept;
double bw_to_q(double sample_rate_hz, double center_freq_hz, double bw_octaves) noexcept;
double slope_to_q(double gain_db, double slope) noexcept;

} // namespace auralis::eq
