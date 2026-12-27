#pragma once

#include <cstddef>
#include <cstdint>

namespace auralis::eq {

// Fixed resource limits (no dynamic resizing on audio or control paths).
inline constexpr std::size_t kMaxBands = 16;
inline constexpr std::size_t kCommandQueueCapacity = 64; // Power of two; 63 usable slots.
inline constexpr std::size_t kMinTransitionFrames = 0;
inline constexpr std::size_t kDefaultTransitionFrames = 256; // ~5.3 ms @ 48 kHz
inline constexpr std::size_t kMaxTransitionFrames = 4096;    // ~85.3 ms @ 48 kHz

// Supported validation bounds.
inline constexpr double kMinSampleRateHz = 8000.0;
inline constexpr double kMaxSampleRateHz = 384000.0;
inline constexpr double kMinCenterFreqHz = 1.0;
inline constexpr double kNyquistGuardRatio = 0.499; // Strictly below fs / 2
inline constexpr double kMinQ = 0.05;
inline constexpr double kMaxQ = 50.0;
inline constexpr double kMinGainDb = -36.0;
inline constexpr double kMaxGainDb = 36.0;

// Numerical thresholds (IEEE-754 double).
inline constexpr double kMinDenominatorAbs = 1e-12;
inline constexpr double kStabilityMargin = 1e-10;
// Flush state below ~-480 dBFS to exact zero; avoids subnormal slowdown
// without mutating platform-specific CPU floating-point control registers.
inline constexpr double kDenormalFlushThreshold = 1e-24;

enum class FilterType : std::uint8_t {
    LowPass = 0,
    HighPass,
    BandPassPeakQ,
    BandPassPeak0,
    Notch,
    AllPass,
    PeakingEq,
    LowShelf,
    HighShelf,
};

enum class ValidationError : std::uint8_t {
    None = 0,
    InvalidBandIndex,
    InvalidFilterType,
    NonFiniteParameter,
    InvalidSampleRate,
    InvalidFrequency,
    InvalidQ,
    InvalidGain,
    DegenerateDenominator,
    NonFiniteCoefficient,
    UnstablePoles,
};

const char* filter_type_name(FilterType type) noexcept;
const char* validation_error_name(ValidationError err) noexcept;

struct FilterParams {
    FilterType type = FilterType::PeakingEq;
    double sample_rate_hz = 48000.0;
    double center_freq_hz = 1000.0;
    double q = 0.70710678118654757;
    double gain_db = 0.0;
    bool enabled = false;
};

// Normalized biquad coefficients for transfer function:
//   H(z) = (b0 + b1*z^-1 + b2*z^-2) / (1 + a1*z^-1 + a2*z^-2)
// Computed and validated exclusively in IEEE-754 double off the audio thread.
struct BiquadCoefficients {
    double b0 = 1.0;
    double b1 = 0.0;
    double b2 = 0.0;
    double a1 = 0.0;
    double a2 = 0.0;

    static constexpr BiquadCoefficients bypass() noexcept {
        return BiquadCoefficients{1.0, 0.0, 0.0, 0.0, 0.0};
    }
};

struct CoefficientResult {
    ValidationError error = ValidationError::None;
    BiquadCoefficients coeffs = BiquadCoefficients::bypass();

    constexpr bool ok() const noexcept {
        return error == ValidationError::None;
    }
};

struct BandSnapshot {
    BiquadCoefficients coeffs = BiquadCoefficients::bypass();
    std::uint64_t sequence = 0;
    bool enabled = false;
};

enum class CommandKind : std::uint8_t {
    None = 0,
    ResetBand,
    ResetAll,
    SetMasterBypass,
    SetTransitionFrames,
};

struct ControlCommand {
    CommandKind kind = CommandKind::None;
    std::size_t band_index = 0;
    std::size_t value = 0; // Frame count for SetTransitionFrames; 0/1 for SetMasterBypass.
    std::uint64_t sequence = 0;
};

struct EngineStats {
    std::uint64_t frames_processed = 0;
    std::uint64_t non_finite_inputs_sanitized = 0;
    std::uint64_t non_finite_outputs_guarded = 0;
    std::uint64_t transitions_started = 0;
    std::uint64_t transitions_completed = 0;
    std::uint64_t pending_coalesced = 0;
    std::uint64_t command_queue_overflows = 0;
    std::uint64_t commands_applied = 0;
    std::uint64_t mailbox_updates_applied = 0;
};

struct MemoryFootprint {
    std::size_t total_engine_bytes = 0;
    std::size_t per_band_slot_bytes = 0;
    std::size_t all_band_slots_bytes = 0;
    std::size_t per_mailbox_bytes = 0;
    std::size_t all_mailboxes_bytes = 0;
    std::size_t command_queue_bytes = 0;
    std::size_t max_bands = kMaxBands;
    std::size_t command_queue_usable_capacity = kCommandQueueCapacity - 1;
};

} // namespace auralis::eq
