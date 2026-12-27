# FXDSP BiquadFilter Feasibility Run

- Status: **PASS** (34/34 checks passed)
- Platform / ABI: `Linux` / `x86_64`
- Compiler: `GCC 12.2.0`
- FXDSP Revision: `8e821816e1ccfeb92e6211c47d8b7b8f6e0da4c3` (`MIT`)

## Test Checks

| Category | Test | Result | Detail |
|---|---|---|---|
| correctness | BIQUAD_LOW_PASS (1 kHz, Q=0.707) | PASS | 100Hz=-0.00dB, 1kHz=-3.00dB, 10kHz=-42.74dB |
| correctness | BIQUAD_HIGH_PASS (1 kHz, Q=0.707) | PASS | 100Hz=-40.03dB, 1kHz=-3.00dB, 10kHz=-0.00dB |
| correctness | BIQUAD_BAND_PASS_PEAK_Q (1 kHz, Q=4) | PASS | 100Hz=-19.90dB, 1kHz=12.04dB (exp 12.04dB), 10kHz=-21.31dB |
| correctness | BIQUAD_BAND_PASS_PEAK_0 (1 kHz, Q=4) | PASS | 100Hz=-31.94dB, 1kHz=-0.00dB, 10kHz=-33.35dB |
| correctness | BIQUAD_NOTCH (1 kHz, Q=4) | PASS | 100Hz=-0.00dB, 1kHz=-91.15dB, 10kHz=-0.00dB |
| correctness | BIQUAD_ALL_PASS (1 kHz, Q=1) | PASS | 100Hz=-0.00dB, 1kHz=0.00dB, 10kHz=-0.00dB, max|y-x|=1.000 |
| correctness | BIQUAD_PEAKING_EQ (1 kHz, 6.0 dB) | PASS | 100Hz=0.03dB, 1kHz=6.00dB, 10kHz=0.02dB |
| correctness | BIQUAD_PEAKING_EQ (1 kHz, -6.0 dB) | PASS | 100Hz=-0.03dB, 1kHz=-6.00dB, 10kHz=-0.02dB |
| correctness | BIQUAD_LOW_SHELF (250 Hz, +6 dB) | PASS | 40Hz=6.00dB, 250Hz=2.99dB, 8kHz=0.00dB |
| correctness | BIQUAD_HIGH_SHELF (4 kHz, -6 dB) | PASS | 100Hz=-0.00dB, 4kHz=-3.00dB, 16kHz=-6.00dB |
| correctness | Helper math (octave_bw_to_q, bw_to_q, s_to_q, dB) | PASS | q_oct=1.4142, q_bw=1.4100, q_s=0.7071, rt_dB=-12.000 |
| correctness | gen_graph() vs measured DFT/RMS response | PASS | gen_graph=6.00dB, measured=6.00dB |
| frequency_response | LOW_PASS @ 44100 Hz | PASS | pass=-0.00dB, fc=-3.01dB, stop=-47.23dB, graph=-3.00dB |
| frequency_response | PEAKING_EQ +6dB @ 44100 Hz | PASS | 100Hz=0.02dB, 1kHz=6.00dB, 12kHz=0.01dB, graph=6.00dB |
| frequency_response | HIGH_PASS 200Hz @ 44100 Hz | PASS | 25Hz=-36.12dB, 200Hz=-3.01dB, 4kHz=-0.00dB, graph=-3.01dB |
| frequency_response | LOW_PASS @ 48000 Hz | PASS | pass=-0.00dB, fc=-3.01dB, stop=-44.77dB, graph=-3.00dB |
| frequency_response | PEAKING_EQ +6dB @ 48000 Hz | PASS | 100Hz=0.02dB, 1kHz=6.00dB, 12kHz=0.01dB, graph=6.00dB |
| frequency_response | HIGH_PASS 200Hz @ 48000 Hz | PASS | 25Hz=-36.12dB, 200Hz=-3.01dB, 4kHz=-0.00dB, graph=-3.01dB |
| frequency_response | LOW_PASS @ 96000 Hz | PASS | pass=-0.00dB, fc=-3.01dB, stop=-37.80dB, graph=-3.02dB |
| frequency_response | PEAKING_EQ +6dB @ 96000 Hz | PASS | 100Hz=0.02dB, 1kHz=6.00dB, 12kHz=0.01dB, graph=6.00dB |
| frequency_response | HIGH_PASS 200Hz @ 96000 Hz | PASS | 25Hz=-36.12dB, 200Hz=-3.01dB, 4kHz=-0.00dB, graph=-3.01dB |
| frequency_response | LOW_PASS @ 192000 Hz | PASS | pass=-0.00dB, fc=-3.01dB, stop=-36.52dB, graph=-3.02dB |
| frequency_response | PEAKING_EQ +6dB @ 192000 Hz | PASS | 100Hz=0.02dB, 1kHz=6.00dB, 12kHz=0.01dB, graph=6.00dB |
| frequency_response | HIGH_PASS 200Hz @ 192000 Hz | PASS | 25Hz=-36.12dB, 200Hz=-3.01dB, 4kHz=-0.00dB, graph=-3.03dB |
| stability | Impulse response decay (all 9 modes) | PASS | All 9 modes finite, peak <= 10.0, tail < 1e-4 after 4096 samples |
| stability | Silence input (100k samples) | PASS | Exact 0.0f output throughout |
| stability | Long sweep sequence (1,000,000 samples) | PASS | max|y|=1.9835 (limit 10.0) |
| stability | Extreme valid parameter combinations | PASS | 20Hz LP @ 192kHz, Q=0.707 ok(peak=0.000); 20Hz Peak +18dB @ 192kHz, Q=10 ok(peak=0.500); 0.49*fs Peak -24dB @ 44.1kHz, Q=8 ok(peak=0.493, subnormals); 1kHz Low-shelf +24dB @ 96kHz, Q=0.5 ok(peak=0.549, subnormals); 1kHz Notch Q=40 @ 48kHz ok(peak=0.499, subnormals); 100Hz HP Q=0.1 @ 192kHz ok(peak=0.492);  |
| stereo | Interleaved stereo matches independent mono L/R | PASS | max_abs_err=0.00000000 |
| stereo | Channel isolation (L impulse, R silence) | PASS | max|L|=0.09282, max|R|=0.00000000 |
| stereo | reset() clears IIR delay state | PASS | max|out| on silence after reset=0.00000000 |
| transitions | Discontinuity measured under replacement API | PASS | worst_jump_ratio=11.13x baseline sample step (no built-in smoothing) |
| realtime_safety | Zero allocations in process_sample() | PASS | new=0, delete=0 |
| performance | Stereo benchmark grid (20 cells @ 48000 Hz) | PASS | All mean processing times within real-time buffer budget |

## Parameter Transitions

| Scenario | Baseline Step | Peak Step | Jump Ratio | Notes |
|---|---:|---:|---:|---|
| Peaking EQ 1 kHz: 0 dB -> +12 dB (replacement API, zeroed state) | 0.0653 | 0.0658 | 1.01x | State reset to 0 + instant coefficient step causes audible click/discontinuity. |
| Low-pass cutoff jump: 300 Hz -> 4000 Hz (replacement API, zeroed state) | 0.0058 | 0.0651 | 11.13x | No coefficient interpolation or state preservation in BiquadFilter/ParametricEqEffect. |
| Peaking EQ 1 kHz: +12 dB -> -12 dB (worst-case polarity/gain flip) | 0.2598 | 1.1660 | 4.49x | Large discontinuity confirms external parameter smoothing/crossfade is required. |

## Real-Time Safety (Allocation Measurements)

| Operation | new() | delete() | Bytes | Zero-Alloc? | Note |
|---|---:|---:|---:|---|---|
| process_sample() x100,000 (steady state) | 0 | 0 | 0 | YES | Pure Direct Form I arithmetic; zero heap activity. |
| BiquadFilter stack ctor + dtor | 0 | 0 | 0 | YES | No heap allocation, though uses trig/pow/sqrt in ctor (best computed off audio thread). |
| BiquadFilter::reset() | 0 | 0 | 0 | YES | Clears 4 floats (x1, y1, x2, y2). Note: upstream ParametricEqEffect::reset() has a bug calling unique_ptr::reset()! |
| update_filter() replacement (std::make_unique + swap + free) | 1 | 1 | 36 | NO | NOT RT-safe: allocates & frees BiquadFilter on heap and is non-atomic. |
| gen_graph(256 pts) incl. caller vector alloc | 2 | 0 | 2048 | NO | UI-only helper using pow/log2/complex exp; must remain off audio thread. |

## Stereo Benchmarks (48000 Hz)

| Filters | Block (frames) | Budget (us) | Mean (us) | p95 (us) | Max (us) | Mean % | Max % |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 64 | 1333.3 | 0.63 | 0.71 | 2.69 | 0.05% | 0.20% |
| 1 | 128 | 2666.7 | 1.31 | 1.27 | 26.13 | 0.05% | 0.98% |
| 1 | 256 | 5333.3 | 2.49 | 2.53 | 13.28 | 0.05% | 0.25% |
| 1 | 512 | 10666.7 | 5.16 | 4.83 | 101.62 | 0.05% | 0.95% |
| 4 | 64 | 1333.3 | 2.31 | 2.37 | 22.45 | 0.17% | 1.68% |
| 4 | 128 | 2666.7 | 5.89 | 5.16 | 196.90 | 0.22% | 7.38% |
| 4 | 256 | 5333.3 | 14.01 | 14.33 | 1158.74 | 0.26% | 21.73% |
| 4 | 512 | 10666.7 | 18.03 | 18.10 | 182.45 | 0.17% | 1.71% |
| 8 | 64 | 1333.3 | 4.58 | 4.64 | 11.66 | 0.34% | 0.87% |
| 8 | 128 | 2666.7 | 9.15 | 9.17 | 16.26 | 0.34% | 0.61% |
| 8 | 256 | 5333.3 | 18.87 | 18.52 | 253.78 | 0.35% | 4.76% |
| 8 | 512 | 10666.7 | 46.24 | 43.37 | 2337.84 | 0.43% | 21.92% |
| 12 | 64 | 1333.3 | 6.76 | 6.77 | 12.30 | 0.51% | 0.92% |
| 12 | 128 | 2666.7 | 22.56 | 19.60 | 2897.73 | 0.85% | 108.66% |
| 12 | 256 | 5333.3 | 29.13 | 32.66 | 191.40 | 0.55% | 3.59% |
| 12 | 512 | 10666.7 | 60.78 | 66.91 | 732.19 | 0.57% | 6.86% |
| 16 | 64 | 1333.3 | 10.80 | 14.10 | 206.83 | 0.81% | 15.51% |
| 16 | 128 | 2666.7 | 20.98 | 30.98 | 266.04 | 0.79% | 9.98% |
| 16 | 256 | 5333.3 | 40.83 | 53.45 | 360.31 | 0.77% | 6.76% |
| 16 | 512 | 10666.7 | 87.16 | 162.26 | 862.69 | 0.82% | 8.09% |

## Findings & Limitations

- **[WARN] stability/denormals**: Observed subnormal float outputs in 3/6 extreme impulse-decay cases; FXDSP BiquadFilter does not flush denormals to zero.
- **[LIMITATION] input_validation**: Upstream BiquadFilter lacks input validation: q=0 yields NaN, default gain_db=NaN on BIQUAD_PEAKING_EQ yields NaN. Production wrapper must validate sample_rate, center_freq, q, and gain_db.
- **[LIMITATION] parameter_transitions**: Upstream ParametricEqEffect::update_filter constructs a new std::unique_ptr<BiquadFilter>, which resets delay state (x1,y1,x2,y2=0) and switches coefficients instantaneously with no smoothing. Measured worst step jump: 11.13x normal signal slope.
- **[LIMITATION] thread_safety**: BiquadFilter has no mutex, atomic, or lock-free double-buffering. Concurrent calls to process_sample() and replacement/reset() constitute a data race in C++20. An AURALIS wrapper should compute coefficients off-thread and swap atomically/lock-free (e.g., SPSC queue or double-buffered coefficient struct) with parameter ramping.
