#include "auralis_eq_coefficients.hpp"

#include <cmath>
#include <complex>
#include <limits>

namespace auralis::eq {

namespace {
constexpr double kPi = 3.1415926535897932384626433832795;
constexpr double kLn2 = 0.69314718055994530941723212145818;

bool is_gain_sensitive(FilterType type) noexcept {
    return type == FilterType::PeakingEq ||
           type == FilterType::LowShelf ||
           type == FilterType::HighShelf;
}

bool is_known_filter_type(FilterType type) noexcept {
    switch (type) {
        case FilterType::LowPass:
        case FilterType::HighPass:
        case FilterType::BandPassPeakQ:
        case FilterType::BandPassPeak0:
        case FilterType::Notch:
        case FilterType::AllPass:
        case FilterType::PeakingEq:
        case FilterType::LowShelf:
        case FilterType::HighShelf:
            return true;
    }
    return false;
}
} // namespace

const char* filter_type_name(FilterType type) noexcept {
    switch (type) {
        case FilterType::LowPass: return "LOW_PASS";
        case FilterType::HighPass: return "HIGH_PASS";
        case FilterType::BandPassPeakQ: return "BAND_PASS_PEAK_Q";
        case FilterType::BandPassPeak0: return "BAND_PASS_PEAK_0";
        case FilterType::Notch: return "NOTCH";
        case FilterType::AllPass: return "ALL_PASS";
        case FilterType::PeakingEq: return "PEAKING_EQ";
        case FilterType::LowShelf: return "LOW_SHELF";
        case FilterType::HighShelf: return "HIGH_SHELF";
    }
    return "INVALID";
}

const char* validation_error_name(ValidationError err) noexcept {
    switch (err) {
        case ValidationError::None: return "NONE";
        case ValidationError::InvalidBandIndex: return "INVALID_BAND_INDEX";
        case ValidationError::InvalidFilterType: return "INVALID_FILTER_TYPE";
        case ValidationError::NonFiniteParameter: return "NON_FINITE_PARAMETER";
        case ValidationError::InvalidSampleRate: return "INVALID_SAMPLE_RATE";
        case ValidationError::InvalidFrequency: return "INVALID_FREQUENCY";
        case ValidationError::InvalidQ: return "INVALID_Q";
        case ValidationError::InvalidGain: return "INVALID_GAIN";
        case ValidationError::DegenerateDenominator: return "DEGENERATE_DENOMINATOR";
        case ValidationError::NonFiniteCoefficient: return "NON_FINITE_COEFFICIENT";
        case ValidationError::UnstablePoles: return "UNSTABLE_POLES";
    }
    return "UNKNOWN";
}

bool are_coefficients_valid_and_stable(const BiquadCoefficients& c) noexcept {
    if (!std::isfinite(c.b0) || !std::isfinite(c.b1) || !std::isfinite(c.b2) ||
        !std::isfinite(c.a1) || !std::isfinite(c.a2)) {
        return false;
    }

    // Jury stability criteria for monic 2nd-order polynomial D(z) = z^2 + a1*z + a2:
    //   1) |a2| < 1
    //   2) D(1)  = 1 + a1 + a2 > 0
    //   3) D(-1) = 1 - a1 + a2 > 0
    // All roots lie strictly inside the unit circle iff (1)-(3) hold.
    if (std::fabs(c.a2) >= (1.0 - kStabilityMargin)) {
        return false;
    }
    if ((1.0 + c.a1 + c.a2) <= kStabilityMargin) {
        return false;
    }
    if ((1.0 - c.a1 + c.a2) <= kStabilityMargin) {
        return false;
    }
    return true;
}

CoefficientResult compute_biquad_coefficients(const FilterParams& params) noexcept {
    CoefficientResult result{};

    if (!is_known_filter_type(params.type)) {
        result.error = ValidationError::InvalidFilterType;
        return result;
    }

    if (!std::isfinite(params.sample_rate_hz) ||
        !std::isfinite(params.center_freq_hz) ||
        !std::isfinite(params.q) ||
        !std::isfinite(params.gain_db)) {
        result.error = ValidationError::NonFiniteParameter;
        return result;
    }

    if (params.sample_rate_hz < kMinSampleRateHz || params.sample_rate_hz > kMaxSampleRateHz) {
        result.error = ValidationError::InvalidSampleRate;
        return result;
    }

    const double max_freq = params.sample_rate_hz * kNyquistGuardRatio;
    if (params.center_freq_hz < kMinCenterFreqHz || params.center_freq_hz > max_freq) {
        result.error = ValidationError::InvalidFrequency;
        return result;
    }

    if (params.q < kMinQ || params.q > kMaxQ) {
        result.error = ValidationError::InvalidQ;
        return result;
    }

    if (is_gain_sensitive(params.type) &&
        (params.gain_db < kMinGainDb || params.gain_db > kMaxGainDb)) {
        result.error = ValidationError::InvalidGain;
        return result;
    }

    // Audio EQ Cookbook (Robert Bristow-Johnson) computed in IEEE-754 double.
    const double fs = params.sample_rate_hz;
    const double fc = params.center_freq_hz;
    const double q = params.q;
    const double w0 = 2.0 * kPi * (fc / fs);
    const double cos_w0 = std::cos(w0);
    const double sin_w0 = std::sin(w0);
    const double alpha = sin_w0 / (2.0 * q);

    const double A = is_gain_sensitive(params.type)
                         ? std::pow(10.0, params.gain_db / 40.0)
                         : 1.0;
    const double sqrt_A = is_gain_sensitive(params.type) ? std::sqrt(A) : 1.0;

    if (!std::isfinite(alpha) || !std::isfinite(A) || !std::isfinite(sqrt_A)) {
        result.error = ValidationError::NonFiniteCoefficient;
        return result;
    }

    double b0 = 0.0, b1 = 0.0, b2 = 0.0;
    double a0 = 1.0, a1 = 0.0, a2 = 0.0;

    switch (params.type) {
        case FilterType::LowPass:
            b0 = (1.0 - cos_w0) * 0.5;
            b1 = 1.0 - cos_w0;
            b2 = (1.0 - cos_w0) * 0.5;
            a0 = 1.0 + alpha;
            a1 = -2.0 * cos_w0;
            a2 = 1.0 - alpha;
            break;

        case FilterType::HighPass:
            b0 = (1.0 + cos_w0) * 0.5;
            b1 = -(1.0 + cos_w0);
            b2 = (1.0 + cos_w0) * 0.5;
            a0 = 1.0 + alpha;
            a1 = -2.0 * cos_w0;
            a2 = 1.0 - alpha;
            break;

        case FilterType::BandPassPeakQ:
            b0 = q * alpha;
            b1 = 0.0;
            b2 = -q * alpha;
            a0 = 1.0 + alpha;
            a1 = -2.0 * cos_w0;
            a2 = 1.0 - alpha;
            break;

        case FilterType::BandPassPeak0:
            b0 = alpha;
            b1 = 0.0;
            b2 = -alpha;
            a0 = 1.0 + alpha;
            a1 = -2.0 * cos_w0;
            a2 = 1.0 - alpha;
            break;

        case FilterType::Notch:
            b0 = 1.0;
            b1 = -2.0 * cos_w0;
            b2 = 1.0;
            a0 = 1.0 + alpha;
            a1 = -2.0 * cos_w0;
            a2 = 1.0 - alpha;
            break;

        case FilterType::AllPass:
            b0 = 1.0 - alpha;
            b1 = -2.0 * cos_w0;
            b2 = 1.0 + alpha;
            a0 = 1.0 + alpha;
            a1 = -2.0 * cos_w0;
            a2 = 1.0 - alpha;
            break;

        case FilterType::PeakingEq:
            b0 = 1.0 + alpha * A;
            b1 = -2.0 * cos_w0;
            b2 = 1.0 - alpha * A;
            a0 = 1.0 + alpha / A;
            a1 = -2.0 * cos_w0;
            a2 = 1.0 - alpha / A;
            break;

        case FilterType::LowShelf: {
            const double two_sqrt_A_alpha = 2.0 * sqrt_A * alpha;
            b0 = A * ((A + 1.0) - (A - 1.0) * cos_w0 + two_sqrt_A_alpha);
            b1 = 2.0 * A * ((A - 1.0) - (A + 1.0) * cos_w0);
            b2 = A * ((A + 1.0) - (A - 1.0) * cos_w0 - two_sqrt_A_alpha);
            a0 = (A + 1.0) + (A - 1.0) * cos_w0 + two_sqrt_A_alpha;
            a1 = -2.0 * ((A - 1.0) + (A + 1.0) * cos_w0);
            a2 = (A + 1.0) + (A - 1.0) * cos_w0 - two_sqrt_A_alpha;
            break;
        }

        case FilterType::HighShelf: {
            const double two_sqrt_A_alpha = 2.0 * sqrt_A * alpha;
            b0 = A * ((A + 1.0) + (A - 1.0) * cos_w0 + two_sqrt_A_alpha);
            b1 = -2.0 * A * ((A - 1.0) + (A + 1.0) * cos_w0);
            b2 = A * ((A + 1.0) + (A - 1.0) * cos_w0 - two_sqrt_A_alpha);
            a0 = (A + 1.0) - (A - 1.0) * cos_w0 + two_sqrt_A_alpha;
            a1 = 2.0 * ((A - 1.0) - (A + 1.0) * cos_w0);
            a2 = (A + 1.0) - (A - 1.0) * cos_w0 - two_sqrt_A_alpha;
            break;
        }
    }

    if (!std::isfinite(a0) || std::fabs(a0) < kMinDenominatorAbs) {
        result.error = ValidationError::DegenerateDenominator;
        return result;
    }

    const double inv_a0 = 1.0 / a0;
    const BiquadCoefficients normalized{
        b0 * inv_a0,
        b1 * inv_a0,
        b2 * inv_a0,
        a1 * inv_a0,
        a2 * inv_a0,
    };

    if (!std::isfinite(normalized.b0) || !std::isfinite(normalized.b1) ||
        !std::isfinite(normalized.b2) || !std::isfinite(normalized.a1) ||
        !std::isfinite(normalized.a2)) {
        result.error = ValidationError::NonFiniteCoefficient;
        return result;
    }

    if (!are_coefficients_valid_and_stable(normalized)) {
        result.error = ValidationError::UnstablePoles;
        return result;
    }

    result.error = ValidationError::None;
    result.coeffs = normalized;
    return result;
}

double evaluate_magnitude_db(const BiquadCoefficients& c,
                             double sample_rate_hz,
                             double freq_hz) noexcept {
    if (!std::isfinite(sample_rate_hz) || sample_rate_hz <= 0.0 ||
        !std::isfinite(freq_hz) || freq_hz < 0.0) {
        return std::numeric_limits<double>::quiet_NaN();
    }
    const double w = 2.0 * kPi * (freq_hz / sample_rate_hz);
    const std::complex<double> z_inv1(std::cos(w), -std::sin(w));
    const std::complex<double> z_inv2 = z_inv1 * z_inv1;
    const std::complex<double> num = c.b0 + c.b1 * z_inv1 + c.b2 * z_inv2;
    const std::complex<double> den = 1.0 + c.a1 * z_inv1 + c.a2 * z_inv2;
    const double den_mag = std::abs(den);
    if (den_mag <= 1e-18) {
        return std::numeric_limits<double>::infinity();
    }
    const double mag = std::abs(num) / den_mag;
    if (mag <= 1e-12) {
        return -240.0;
    }
    return 20.0 * std::log10(mag);
}

double octave_bw_to_q(double octaves) noexcept {
    if (!std::isfinite(octaves) || octaves <= 0.0) {
        return std::numeric_limits<double>::quiet_NaN();
    }
    const double pow_n = std::pow(2.0, octaves);
    return std::sqrt(pow_n) / (pow_n - 1.0);
}

double bw_to_q(double sample_rate_hz, double center_freq_hz, double bw_octaves) noexcept {
    if (!std::isfinite(sample_rate_hz) || sample_rate_hz <= 0.0 ||
        !std::isfinite(center_freq_hz) || center_freq_hz <= 0.0 ||
        center_freq_hz >= sample_rate_hz * 0.5 ||
        !std::isfinite(bw_octaves) || bw_octaves <= 0.0) {
        return std::numeric_limits<double>::quiet_NaN();
    }
    const double w0 = 2.0 * kPi * (center_freq_hz / sample_rate_hz);
    return 1.0 / (2.0 * std::sinh((kLn2 * 0.5) * bw_octaves * (w0 / std::sin(w0))));
}

double slope_to_q(double gain_db, double slope) noexcept {
    if (!std::isfinite(gain_db) || !std::isfinite(slope) || slope <= 0.0) {
        return std::numeric_limits<double>::quiet_NaN();
    }
    const double A = std::pow(10.0, gain_db / 40.0);
    const double inside = (A + (1.0 / A)) * ((1.0 / slope) - 1.0) + 2.0;
    if (inside <= 0.0 || !std::isfinite(inside)) {
        return std::numeric_limits<double>::quiet_NaN();
    }
    return 1.0 / std::sqrt(inside);
}

} // namespace auralis::eq
