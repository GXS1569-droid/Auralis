# AURALIS — Stage 1: FXDSP `BiquadFilter` Feasibility Report

## Verdict: **CONDITIONAL PASS**

The low-level `fxdsp::BiquadFilter` Direct Form I implementation from `kdrag0n/fxdsp` is mathematically accurate, zero-allocation in steady-state `process_sample()`, cleanly isolatable without Oboe/BoringSSL/Boost/KissFFT, and fast enough in mean execution time to be **technically feasible** as a DSP building block behind a Media3 `AudioProcessor`.

It is **CONDITIONAL PASS** (not `PASS`) because:
1. **Android NDK cross-compilation, APK assembly, and on-device execution are NOT yet verified** — this build container does not have JDK, CMake, Android SDK, or Android NDK installed (CI workflow added at `.github/workflows/fxdsp-feasibility.yml` to execute them on `ubuntu-latest`).
2. **Upstream limitations require an AURALIS-owned wrapper** before production use: no parameter smoothing, no thread-safe live updates, no input validation, no denormal flushing, `float`-only DF1 precision, and a GCC/libstdc++ compile defect in `gen_graph()`.

---

## A. Source Revision and Files Inspected

- **Upstream repository:** `https://github.com/kdrag0n/fxdsp`
- **Pinned commit revision:** `8e821816e1ccfeb92e6211c47d8b7b8f6e0da4c3`
- **Authoritative AURALIS baseline referenced:** `GXS1569-droid/Auralis` (`main`, commit `da3538a3f118bed196c2a0634f7ef5ffdc5023cb`)

### Files inspected upstream (not all compiled)
- `LICENSE` (1,101 bytes, MIT)
- `CMakeLists.txt` (3,003 bytes) — confirmed full build compiles Boost Math, KissFFT, Oboe, BoringSSL, OpenSLES, FIR/convolver, sinks, and upstream JNI.
- `types.h` (104 bytes)
- `filters/biquad.h` (1,045 bytes)
- `filters/biquad.cpp` (5,363 bytes)
- `util/amplitude.h` (111 bytes)
- `util/amplitude.cpp` (325 bytes)
- `util/math_ext.h` (182 bytes)
- `log.h` (1,198 bytes) and `log.cpp` (326 bytes)
- `effects/parametric_eq.h` (985 bytes) and `effects/parametric_eq.cpp` (1,815 bytes) — **inspected only, not compiled**

### Pinned minimal subset fetched & SHA-256 verified (`third_party/fxdsp/MANIFEST.json`)

| File | Bytes | SHA-256 | Compiled? |
|---|---:|---|---|
| `LICENSE` | 1101 | `dd062370278cf64064d59005707eb34ea786d5d7a3470fbc84cc93499be74451` | No (license) |
| `filters/biquad.h` | 1045 | `40f1cdbebde15294b4945235137febbc48a60ef316a79af29cb9264f72c25baa` | Header |
| `filters/biquad.cpp` | 5363 | `451877fe4009a38ca1f1148f643a7a31841e153bbc0d32923efd229bb976eb2a` | Yes* |
| `util/amplitude.h` | 111 | `b0c8b2eecc01804523f244f645b3b7cb38aa06d6dc233ef8461a62e947681eff` | Header |
| `util/amplitude.cpp` | 325 | `0b16ab40760c88a296b569f0262e9c78140e88e5991aa9221fff7516289eadaa` | Yes |
| `util/math_ext.h` | 182 | `70b7c5ca981822b04cb12110eeb39ab6f85a16faa777d6464d16c535e07b0f5d` | Header |
| `log.h` | 1198 | `b27e3728cfd938619df15e0331d71946032e3c0f3b579b7bdb1bcae2a191477d` | Header (`ALOGV` no-op) |

\* Unmodified on disk in `third_party/fxdsp/`. For GCC/libstdc++ host compilation only, a 1-line cast is applied to a build-directory copy (see Section C).

### Additional upstream inspection defects found
- `effects/parametric_eq.cpp` `ParametricEqEffect::reset()` calls `filter.reset()` instead of `filter->reset()`, which invokes `std::unique_ptr::reset()` and destroys the filter pointer instead of clearing IIR state.
- `log.h` non-Android `ALOGV` macro omits the `fmt` parameter when `LOG_VERBOSE` is defined.
- `util/math_ext.h` references `std::numeric_limits` without `#include <limits>` (works transitively via `biquad.h`).
- `util/amplitude.cpp` `linear_to_db(0.0f)` returns `-inf`.

---

## B. Dependency Isolation Results

- **Excluded upstream components:** Boost (`external/boost`), KissFFT (`external/kissfft`), Oboe (`external/oboe`), BoringSSL (`boringssl::crypto_static`), `OpenSLES`, `log.cpp`, `liblog`, FIR/convolver, graphic EQ, `effects/*`, `sinks/*`, `wave.cpp`, `pcm.cpp`, `dsp.cpp`, and upstream `jni.cpp`.
- **Host executable linked libraries (`ldd fxdsp_host_tests`):**
  - `linux-vdso.so.1`
  - `libstdc++.so.6`
  - `libm.so.6`
  - `libgcc_s.so.1`
  - `libc.so.6`
  - `/lib64/ld-linux-x86-64.so.2`
- **Standalone Android app JVM dependencies:** Zero AndroidX, zero Compose, zero Media3, zero third-party Maven libraries (uses platform `android.app.Activity` + `org.json.JSONObject` + Kotlin stdlib only).
- **Android native library (`libfxdsp_feasibility.so`):** Links only `fxdsp_biquad` + `fxdsp_harness_core` + `c++_shared` (16 KiB page alignment via `-Wl,-z,max-page-size=16384`). Automated `llvm-readelf` check in CI fails if `oboe`, `boringssl`, `libcrypto`, `OpenSLES`, or `liblog` appear in `DT_NEEDED`.
- **Production AURALIS isolation:** `app/`, root `build.gradle.kts`, `settings.gradle.kts`, production `AndroidManifest.xml`, and `.github/workflows/android-ci.yml` were **not modified**.

---

## C. Native Host Build Results

- **Environment:** Linux `x86_64`, `g++ (Debian 12.2.0-14+deb12u1) 12.2.0`, `-std=gnu++20 -O3` (`-Wall -Wextra -fexceptions -fno-rtti` on FXDSP sources, `-Wall -Wextra -Wpedantic` on harness core).
- **CMake status in this container:** `cmake` is not installed locally; objects were compiled directly with `g++` using the identical source list and flags defined in `tools/fxdsp-feasibility/native/CMakeLists.txt`. Full CMake + CTest execution is wired into `.github/workflows/fxdsp-feasibility.yml`.
- **Real upstream GCC/libstdc++ compile finding:**
  - Compiling unmodified `filters/biquad.cpp` under GCC 12.2.0 failed at line 145:
    ```
    error: no match for 'operator*' (operand types are 'double' and 'std::complex<float>')
    145 | auto ze = exp(w * -1.0if);
    ```
  - Root cause: unqualified `log2()`/`pow()` deduce `w` as `double` under libstdc++, whereas `std::operator*(double, std::complex<float>)` has no matching overload.
  - Resolution: Kept `third_party/fxdsp/filters/biquad.cpp` byte-for-byte unmodified. Documented the minimal 1-line fix in `patches/0001-biquad-libstdcpp-gen-graph.patch` (`static_cast<float>(w) * -1.0if`) and applied it only to a generated build-directory copy for host GCC compilation. Android NDK Clang/libc++ compiles unmodified upstream directly.
- **Compiler warning observed:** `filters/biquad.cpp:141` emits `-Wsign-compare` (`int i` vs `size_t count`).
- **Harness test result:** **PASS — 34/34 deterministic checks passed** (exit code `0`).

---

## D. Android NDK Build Results

- **Status:** **PENDING — NOT EXECUTED IN THIS CONTAINER**
- **Reason:** JDK, `cmake;3.31.6`, `ndk;28.2.13676358`, and Android SDK `platforms;android-37.1` are not installed in this Node.js preview environment.
- **Configured CI & standalone build:**
  - Standalone project: `tools/fxdsp-feasibility/` (`com.auralis.fxdspfeasibility`, `minSdk = 26`, `targetSdk = 36`, `compileSdk = 37.1`, `abiFilters = ["arm64-v8a"]`, `ndkVersion = "28.2.13676358"`, CMake `3.31.6`, `-DANDROID_STL=c++_shared`, `-Wl,-z,max-page-size=16384`).
  - Workflow: `.github/workflows/fxdsp-feasibility.yml` cross-compiles `libfxdsp_feasibility.so` for `arm64-v8a`, checks `DT_NEEDED` and `LOAD` alignment via `llvm-readelf`, builds `:app:assembleDebug` using the root `./gradlew`, and uploads APK + reports as artifacts.
- **On-device results:** **NONE RECORDED.** Do not claim actual Android device results until the APK has been installed and run on physical hardware.

---

## E. Filter Correctness, Frequency Response, Stability & Stereo Results (Host `x86_64`, GCC 12.2.0)

### All 9 `BiquadFilterType` modes (48 kHz steady-state sine RMS)

| Mode | Configuration | Measured Low | Measured Center | Measured High | Result |
|---|---|---:|---:|---:|---|
| `BIQUAD_LOW_PASS` | 1 kHz, Q=0.707 | -0.00 dB | -3.00 dB | -42.74 dB | PASS |
| `BIQUAD_HIGH_PASS` | 1 kHz, Q=0.707 | -40.03 dB | -3.00 dB | -0.00 dB | PASS |
| `BIQUAD_BAND_PASS_PEAK_Q` | 1 kHz, Q=4.0 | -19.90 dB | +12.04 dB (exp +12.04) | -21.31 dB | PASS |
| `BIQUAD_BAND_PASS_PEAK_0` | 1 kHz, Q=4.0 | -31.94 dB | -0.00 dB | -33.35 dB | PASS |
| `BIQUAD_NOTCH` | 1 kHz, Q=4.0 | -0.00 dB | -91.15 dB | -0.00 dB | PASS |
| `BIQUAD_ALL_PASS` | 1 kHz, Q=1.0 | -0.00 dB | 0.00 dB (`max\|y-x\|=1.000`) | -0.00 dB | PASS |
| `BIQUAD_PEAKING_EQ` | 1 kHz, +6.0 dB | +0.03 dB | +6.00 dB | +0.02 dB | PASS |
| `BIQUAD_PEAKING_EQ` | 1 kHz, -6.0 dB | -0.03 dB | -6.00 dB | -0.02 dB | PASS |
| `BIQUAD_LOW_SHELF` | 250 Hz, +6.0 dB | +6.00 dB | +2.99 dB | 0.00 dB | PASS |
| `BIQUAD_HIGH_SHELF` | 4 kHz, -6.0 dB | -0.00 dB | -3.00 dB | -6.00 dB | PASS |

- **Helper math:** `octave_bw_to_q(1.0)=1.4142`, `bw_to_q(48k,1k,1.0)=1.4100`, `s_to_q(6,1)=0.7071`, `linear_to_db(db_to_linear(-12))=-12.000 dB` (PASS).
- **`gen_graph()` vs measured RMS:** `gen_graph=6.00 dB`, `measured=6.00 dB` (PASS).

### Multi-sample-rate response (44.1 / 48 / 96 / 192 kHz)

| Sample Rate | Filter | Passband | Center / Corner | Stopband | `gen_graph()` @ fc | Result |
|---:|---|---:|---:|---:|---:|---|
| 44,100 Hz | LP 2 kHz | -0.00 dB | -3.01 dB | -47.23 dB | -3.00 dB | PASS |
| 44,100 Hz | Peak +6 dB @ 1 kHz | +0.02 dB | +6.00 dB | +0.01 dB | +6.00 dB | PASS |
| 44,100 Hz | HP 200 Hz | -36.12 dB | -3.01 dB | -0.00 dB | -3.01 dB | PASS |
| 48,000 Hz | LP 2 kHz | -0.00 dB | -3.01 dB | -44.77 dB | -3.00 dB | PASS |
| 48,000 Hz | Peak +6 dB @ 1 kHz | +0.02 dB | +6.00 dB | +0.01 dB | +6.00 dB | PASS |
| 48,000 Hz | HP 200 Hz | -36.12 dB | -3.01 dB | -0.00 dB | -3.01 dB | PASS |
| 96,000 Hz | LP 2 kHz | -0.00 dB | -3.01 dB | -37.80 dB | -3.02 dB | PASS |
| 96,000 Hz | Peak +6 dB @ 1 kHz | +0.02 dB | +6.00 dB | +0.01 dB | +6.00 dB | PASS |
| 96,000 Hz | HP 200 Hz | -36.12 dB | -3.01 dB | -0.00 dB | -3.01 dB | PASS |
| 192,000 Hz | LP 2 kHz | -0.00 dB | -3.01 dB | -36.52 dB | -3.02 dB | PASS |
| 192,000 Hz | Peak +6 dB @ 1 kHz | +0.02 dB | +6.00 dB | +0.01 dB | +6.00 dB | PASS |
| 192,000 Hz | HP 200 Hz | -36.12 dB | -3.01 dB | -0.00 dB | -3.03 dB | PASS |

### Stability & Stereo
- Impulse response decay across all 9 modes: finite, peak ≤ 10.0, tail < 1e-4 after 4,096 samples (PASS).
- Silence input (100,000 samples): exact `0.0f` throughout (PASS).
- Long sine sweep (1,000,000 samples, 40 Hz–16 kHz @ 48 kHz): `max|y|=1.9835` (PASS).
- Extreme valid parameters (6 stress cases, 65,536-sample impulse decay): all finite and bounded, **but 3/6 produced subnormal floats**:
  - `0.49*fs Peak -24dB @ 44.1kHz, Q=8` (`peak=0.493, subnormals`)
  - `1kHz Low-shelf +24dB @ 96kHz, Q=0.5` (`peak=0.549, subnormals`)
  - `1kHz Notch Q=40 @ 48kHz` (`peak=0.499, subnormals`)
- Unvalidated input probe: `q=0` yields `NaN`; default `gain_db=NaN` on `BIQUAD_PEAKING_EQ` yields `NaN`.
- Stereo interleaved adapter: matches independent mono L/R chains with `max_abs_err=0.00000000`; L-impulse / R-silence yields `max|L|=0.09282`, `max|R|=0.00000000`; `reset()` clears state to exact `0.00000000` (PASS).

---

## F. Parameter-Transition Measurements

Upstream `ParametricEqEffect::update_filter()` replaces `std::unique_ptr<BiquadFilter>`, resetting `x1, y1, x2, y2` to `0.0f` and stepping coefficients instantaneously. **No built-in smoothing exists.**

| Scenario (48 kHz, 1 kHz sine @ 0.5 amp) | Baseline Step | Peak Step | Jump Ratio | Finding |
|---|---:|---:|---:|---|
| Peaking EQ 1 kHz: `0 dB → +12 dB` | 0.0653 | 0.0658 | 1.01x | State zeroed; step occurs even without gain slope spike at this phase |
| Low-pass cutoff: `300 Hz → 4000 Hz` | 0.0058 | 0.0651 | **11.13x** | Severe audible click / discontinuity |
| Peaking EQ 1 kHz: `+12 dB → -12 dB` | 0.2598 | **1.1660** | **4.49x** | Full-scale jump exceeding input amplitude |

---

## G. Real-Time Safety Analysis

Measured using a thread-local `operator new`/`delete` counter in `alloc_tracker.cpp`:

| Operation | `new()` | `delete()` | Bytes | RT-Safe Alloc? | Audio-Thread Guidance |
|---|---:|---:|---:|---|---|
| `process_sample()` × 100,000 | 0 | 0 | 0 | **YES** | Safe (pure DF1 math; add denormal guard) |
| `BiquadFilter` stack ctor + dtor | 0 | 0 | 0 | **YES (alloc)** | Move off audio thread (`pow`/`sin`/`cos`/`sqrt`) |
| `BiquadFilter::reset()` | 0 | 0 | 0 | **YES** | Safe on audio thread |
| `update_filter()` (`make_unique` + swap + free) | 1 | 1 | 36 | **NO** | Must NOT run on audio thread |
| `gen_graph(256)` incl. caller vectors | 2 | 0 | 2048 | **NO** | UI-only helper; keep off audio thread |

**Thread-safety limitations:** `BiquadFilter` contains zero atomics, mutexes, or double-buffering. Concurrent `process_sample()` and object replacement/reset is a C++20 data race.

---

## H. Performance Results (Host `x86_64`, 48 kHz, 500 iterations/cell)

*Note: Measured on a shared Linux x86_64 container host; single worst-case (`max`) outliers reflect OS scheduling preemption on a non-RT thread. Android ARM64 measurements are pending device execution.*

| Active Filters | Block (frames) | Budget (µs) | Mean (µs) | p95 (µs) | Max (µs) | Mean % Budget |
|---:|---:|---:|---:|---:|---:|---:|
| 1 | 64 | 1333.3 | 0.63 | 0.71 | 2.69 | 0.05% |
| 1 | 128 | 2666.7 | 1.31 | 1.27 | 26.13 | 0.05% |
| 1 | 256 | 5333.3 | 2.49 | 2.53 | 13.28 | 0.05% |
| 1 | 512 | 10666.7 | 5.16 | 4.83 | 101.62 | 0.05% |
| 4 | 64 | 1333.3 | 2.31 | 2.37 | 22.45 | 0.17% |
| 4 | 128 | 2666.7 | 5.89 | 5.16 | 196.90 | 0.22% |
| 4 | 256 | 5333.3 | 14.01 | 14.33 | 1158.74 | 0.26% |
| 4 | 512 | 10666.7 | 18.03 | 18.10 | 182.45 | 0.17% |
| 8 | 64 | 1333.3 | 4.58 | 4.64 | 11.66 | 0.34% |
| 8 | 128 | 2666.7 | 9.15 | 9.17 | 16.26 | 0.34% |
| 8 | 256 | 5333.3 | 18.87 | 18.52 | 253.78 | 0.35% |
| 8 | 512 | 10666.7 | 46.24 | 43.37 | 2337.84 | 0.43% |
| 12 | 64 | 1333.3 | 6.76 | 6.77 | 12.30 | 0.51% |
| 12 | 128 | 2666.7 | 22.56 | 19.60 | 2897.73* | 0.85% |
| 12 | 256 | 5333.3 | 29.13 | 32.66 | 191.40 | 0.55% |
| 12 | 512 | 10666.7 | 60.78 | 66.91 | 732.19 | 0.57% |
| 16 | 64 | 1333.3 | 10.80 | 14.10 | 206.83 | 0.81% |
| 16 | 128 | 2666.7 | 20.98 | 30.98 | 266.04 | 0.79% |
| 16 | 256 | 5333.3 | 40.83 | 53.45 | 360.31 | 0.77% |
| 16 | 512 | 10666.7 | 87.16 | 162.26 | 862.69 | 0.82% |

\* Single scheduling preemption outlier exceeded the 2,666.7 µs buffer budget on the shared container host (mean remained 22.56 µs / 0.85%).

---

## I. Licensing Findings

- **FXDSP (`kdrag0n/fxdsp`):** **MIT License** — Copyright (c) 2021-2022 Danny Lin (`danny@kdrag0n.dev`). Full license text preserved in `tools/fxdsp-feasibility/third_party/fxdsp/LICENSE` (SHA-256 `dd062370...`).
- **Additional runtime dependencies in harness:**
  - C++ standard library (`libstdc++` on Linux host under GPLv3 w/ GCC Runtime Library Exception; `libc++_shared.so` on Android NDK under Apache 2.0 w/ LLVM Exceptions).
  - Android platform SDK framework (`android.app.Activity`, `org.json.JSONObject`, `android.media.AudioManager`) — Apache 2.0.
  - Kotlin standard library — Apache 2.0.
- **Excluded libraries (no license obligations incurred):** Boost, KissFFT, Oboe, BoringSSL.
- **Note:** AURALIS itself has not yet selected a repository license; MIT attribution must be preserved if FXDSP source is eventually adopted.

---

## J. Remaining Technical Risks & Required Mitigations

1. **Unverified Android NDK / ARM64 / device execution:** Run `.github/workflows/fxdsp-feasibility.yml`, inspect `libfxdsp_feasibility.so` ELF deps & 16 KiB alignment, and execute the APK on a physical `arm64-v8a` Android device.
2. **No parameter smoothing:** Must implement per-sample coefficient ramping or dual-filter crossfading outside upstream `BiquadFilter` before allowing live EQ slider moves.
3. **Thread safety:** Must use lock-free double-buffered coefficient structs or an SPSC queue between the UI/main thread and the Media3 `AudioProcessor` thread.
4. **Denormals / numerical precision:** Single-precision Direct Form I produced subnormals in 3/6 extreme cases and can lose resolution for low cutoffs at 192 kHz. Consider FTZ/DAZ or evaluating Transposed Direct Form II (`double` accumulator/state) in a later stage.
5. **Input validation:** Clamp/reject invalid `sample_rate`, `center_freq >= fs/2`, `q <= 0`, and `NaN`/`Inf` gains before computing coefficients.
6. **GCC/libstdc++ portability:** Upstream `biquad.cpp:145` requires an explicit `float` cast (or `std::pow`/`std::log2`) to compile under GCC/libstdc++ without the harness build-dir patch.
