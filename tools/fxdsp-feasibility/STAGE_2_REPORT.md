# AURALIS — Stage 2 Report: Isolated EQ Engine Architecture & Verification

## 12. Verdict: **CONDITIONAL PASS**

The isolated AURALIS-owned stereo biquad EQ prototype (`auralis_eq_proto`) passed **55/55** deterministic host checks under both Release (`-O3`) and **ThreadSanitizer (`-fsanitize=thread -O1 -g`, exit code `0`, zero data races)**, achieved **zero** heap allocations/deallocations across all tested audio-thread and control-publish paths, eliminated the Stage 1 instant-replacement click discontinuity, eliminated subnormal float outputs, and stayed well under the audio-buffer deadline across all **126** benchmark cells (worst mean: `4.00%`, worst max outlier: `51.31%`).

It is **CONDITIONAL PASS** (not `PASS`) strictly because:
1. **Android NDK `arm64-v8a` cross-compilation, standalone APK assembly, `llvm-readelf` dependency/16 KiB alignment checks, and physical-device execution have NOT been executed in this container** (no JDK, CMake, Android SDK, NDK, or GitHub Actions access here).
2. **Stage 1 `MainActivity.kt` CI build fix** was applied earlier in this isolated project and still requires a passing GitHub Actions run.

Do **not** integrate into production `app/` or Media3 until CI passes and physical `arm64-v8a` device validation completes.

---

## 1. Architecture Implemented

An isolated, AURALIS-owned C++20 stereo parametric EQ engine under `tools/fxdsp-feasibility/native/auralis_eq/`, keeping pinned upstream `kdrag0n/fxdsp` (`third_party/fxdsp/`) read-only as a mathematical reference with **zero** compile-time dependency on FXDSP, Oboe, BoringSSL, Boost, KissFFT, AndroidX, or Media3.

- **Supported filter types (all 8 categories / 9 modes):** `LowPass`, `HighPass`, `BandPassPeakQ`, `BandPassPeak0`, `Notch`, `AllPass`, `PeakingEq`, `LowShelf`, `HighShelf`.
- **Fixed compile-time resource limits:** `kMaxBands = 16`, `kCommandQueueCapacity = 64` (`63` usable slots), `kDefaultTransitionFrames = 256` (~5.3 ms @ 48 kHz), `kMaxTransitionFrames = 4096` (~85.3 ms @ 48 kHz).
- **Measured memory footprint (`AuralisEqEngine::memory_footprint()`):**
  - Total engine size: **`10,432` bytes (~10.2 KiB)**
  - Band runtime storage (`16 × 248 B`): **`3,968` bytes**
  - Triple-buffered per-band mailboxes (`16 × 256 B`): **`4,096` bytes**
  - Bounded SPSC control command queue: **`2,176` bytes**

---

## 2. Files Changed / Created (Strictly Inside `tools/fxdsp-feasibility/`)

- `tools/fxdsp-feasibility/native/auralis_eq/include/auralis_eq_types.hpp`
- `tools/fxdsp-feasibility/native/auralis_eq/include/auralis_eq_coefficients.hpp`
- `tools/fxdsp-feasibility/native/auralis_eq/include/auralis_eq_kernel.hpp`
- `tools/fxdsp-feasibility/native/auralis_eq/include/auralis_eq_queue.hpp`
- `tools/fxdsp-feasibility/native/auralis_eq/include/auralis_eq_engine.hpp`
- `tools/fxdsp-feasibility/native/auralis_eq/src/auralis_eq_coefficients.cpp`
- `tools/fxdsp-feasibility/native/auralis_eq/src/auralis_eq_engine.cpp`
- `tools/fxdsp-feasibility/native/auralis_eq/tests/stage2_tests.cpp`
- `tools/fxdsp-feasibility/native/auralis_eq/ARCHITECTURE.md`
- `tools/fxdsp-feasibility/native/CMakeLists.txt` (added `auralis_eq_proto` and `stage2_eq_tests` CTest target; Stage 1 targets unchanged)
- `tools/fxdsp-feasibility/STAGE_2_REPORT.md` (this report)

**Production isolation verified:** Zero modifications to `app/`, root `build.gradle.kts`, `settings.gradle.kts`, production `AndroidManifest.xml`, or `.github/workflows/android-ci.yml`. All 7 pinned upstream FXDSP files passed offline SHA-256 verification (`fetch_fxdsp.py --verify-only`).

---

## 3. Coefficient-Generation Equations and Precision

- **Equations:** Normalized Audio EQ Cookbook (Robert Bristow-Johnson), `H(z) = (b0 + b1·z⁻¹ + b2·z⁻²) / (1 + a1·z⁻¹ + a2·z⁻²)`.
- **Precision decision:** IEEE-754 `double` (64-bit) for coefficient generation, state variables (`s1`, `s2`), and processing accumulator. External PCM interface stays interleaved `float` stereo (`float → double → float`).
- **Topology:** Transposed Direct Form II (TDF-II) with independent left/right state (`y = b0·x + s1`, `s1 = b1·x − a1·y + s2`, `s2 = b2·x − a2·y`). Improves conditioning at low cutoffs / 192 kHz vs Stage 1 `float` DF1 and cuts state from 4 to 2 scalars per channel (improving notch depth from `-91.15 dB` in Stage 1 to **`-154.86 dB`** in Stage 2).
- **Pre-publication validation (off audio thread):**
  - Rejects `band_index >= 16`, unknown `FilterType`, and any `NaN`/`±Inf` parameter.
  - Enforces `sample_rate ∈ [8000, 384000] Hz`, `center_freq ∈ [1, 0.499 × fs] Hz`, `Q ∈ [0.05, 50.0]`, and `gain_db ∈ [-36, +36] dB` on gain-sensitive modes (`PeakingEq`, `LowShelf`, `HighShelf`).
  - Rejects `|a0| < 1e-12` or non-finite normalized coefficients.
  - **Jury stability test** with `kStabilityMargin = 1e-10`: requires `|a2| < 1 - margin`, `1 + a1 + a2 > margin`, and `1 - a1 + a2 > margin`.
- **Denormal strategy:** Explicit flush (`|v| < 1e-24 → 0.0`, ~`-480 dBFS`) on state and output without mutating CPU `MXCSR`/`FPCR` registers.

---

## 4. Thread Ownership and Synchronization Design

- **Single producer (control/UI thread):** Exclusively owns `next_sequence_`, `BandTripleBuffer::producer_slot_`, and `SpscRingBuffer::write_idx_`. Computes and validates coefficients off-thread.
- **Single consumer (audio thread):** Exclusively owns `bands_[]`, `transition_frames_`, `master_bypass_`, `stats_`, `BandTripleBuffer::consumer_slot_`, and `SpscRingBuffer::read_idx_`. Telemetry getters (`stats()`, etc.) are documented as audio-thread or post-stop inspection only.
- **Handoff mechanisms (wait-free, lock-free, `static_assert(is_always_lock_free)`):**
  1. **`BandTripleBuffer` (one per band, 3 inline `BandSnapshot` slots):** Encodes `(slot_idx << 1) | dirty` in `std::atomic<uint8_t>` swapped via `exchange(acq_rel)`. Arbitrarily fast slider drags coalesce cleanly into the single latest valid snapshot with zero overflow and zero concurrent read/write overlap (C++20 data-race-free; no seqlock UB, no `atomic<T*>` reclamation hazard).
  2. **`SpscRingBuffer<ControlCommand, 64>` (63 usable slots):** Ordered structural commands (`ResetBand`, `ResetAll`, `SetMasterBypass`, `SetTransitionFrames`) using `acquire`/`release` indices. Overflow policy is non-blocking drop-newest (`try_push()` returns `false` and increments atomic `overflow_count_`).
- **Audio thread never waits for the control thread**, allocates, deallocates, locks, logs, or throws.

---

## 5. Transition Strategy and Limitations

- **No arbitrary linear coefficient interpolation** (pole stability is not guaranteed across intermediate coefficient sets).
- **Dual-filter parallel crossfade per band:** Each band preallocates `active_` and `outgoing_` stereo TDF-II slots plus one coalescing `pending_` snapshot slot.
  - When idle: `active_` (preserving its **live `s1`/`s2` delay state**) copies to `outgoing_`; incoming validated coefficients load into `active_` with zeroed state; both run in parallel blended via C¹ cubic smoothstep `α(t) = t²(3 - 2t)` (zero endpoint slope, zero trig calls, zero LUT memory).
  - When a new update arrives **mid-transition**: `outgoing_` is left undisturbed (preventing pops) and the latest update coalesces into `pending_`, promoting seamlessly when the current crossfade completes.
- **Known limitations:**
  - Rapid updates during a transition wait up to `transition_frames_` (~5.3 ms at default 256 frames / 48 kHz) before starting the coalesced next fade.
  - Both `active_` and `outgoing_` run simultaneously during a fade, temporarily raising per-band CPU cost while transitioning (measured in Section 9).
  - Incoming `active_` resets its internal delay state at fade start; output stays continuous via `outgoing_`, but phase-shifted modes (e.g., high-Q notch/all-pass) still exhibit a brief parallel-sum comb effect during the crossfade window.

---

## 6. Allocation Measurements (Global `operator new`/`delete` Tracker)

| Operation | `new()` | `delete()` | Bytes | Result |
|---|---:|---:|---:|---|
| `process_interleaved` (drain + transition start) | 0 | 0 | 0 | PASS |
| `process_interleaved × 200` (steady state, 51,200 frames) | 0 | 0 | 0 | PASS |
| `publish_band_params × 16` (control thread) | 0 | 0 | 0 | PASS |
| `reset_audio_thread()` | 0 | 0 | 0 | PASS |

**Linked host libraries (`ldd stage2_eq_tests`):** `libstdc++.so.6`, `libm.so.6`, `libgcc_s.so.1`, `libc.so.6` only.

---

## 7. Stability and Numerical Test Results (Host `x86_64`, GCC 12.2.0)

**Documented tolerances:** passband `±0.25 dB`, center/corner `±0.30 dB` (shelves `±0.40 dB` at finite settled RMS), analytical reference agreement `±0.25 dB`, stopband attenuation `< -35.0 dB`, all-pass unity magnitude `±0.05 dB`.

- **All 9 filter modes × 4 sample rates (`44.1 / 48 / 96 / 192 kHz`):** **36/36 PASS**
  - Notch rejection at 1 kHz (Q=4): **`-153.85 dB` to `-154.86 dB`** across all 4 rates (vs `-91.15 dB` in Stage 1 `float` DF1).
  - All-pass magnitude error: **`≤ 0.002 dB`** across all 4 rates.
  - Peaking EQ `+6.0 dB` @ 1 kHz: **`6.00 dB`** (ref `6.00 dB`) across all 4 rates.
  - Low-pass / High-pass corner: **`-3.01 dB`** (ref `-3.01 dB`) across all 4 rates.
- **Impulse response decay (4,096 frames):** `peak=1.0225`, `tail=0.0000000` (PASS).
- **Silence after `reset()`:** exact `0.000000000` (PASS).
- **Long-duration sine sweep (1,000,000 frames):** `max|out|=0.7983`, finite throughout (PASS).
- **Invalid inputs & Jury unstable poles:** All **13** invalid inputs (`band >= 16`, `NaN`/`±Inf`, zero/negative `fs`/`fc`/`Q`, `fc >= fs/2`, gain `+40 dB`) and **3** unstable pole sets rejected before publication (PASS).
- **Extreme valid boundaries + 262,144-frame impulse decay** (`Q=0.05`, `Q=50`, `fc=0.499×fs`, `±36 dB` gain): All 6 finite & bounded, **`subnormal_outputs=0`** (PASS).
- **Tiny amplitudes (`1e-10`, `1e-20`, `1e-35`):** **`subnormal_outputs=0`** (PASS).
- **Non-finite PCM input injection (`NaN`, `+Inf`, `-Inf`):** `sanitized=3`, `guarded_out=0`, zero non-finite output (PASS).
- **SPSC overflow policy:** `pushed=63/63`, `overflows=11`, non-blocking drop-newest (PASS).
- **ThreadSanitizer concurrent stress test (`-fsanitize=thread -O1 -g`, `TSAN_RC=0`):**
  - `771,455` concurrent producer publications across 16 bands + `23,790` live mailbox updates + `15,069` live SPSC commands during `192,000` stereo frames.
  - **`non_finite=0`**, **zero ThreadSanitizer data-race warnings**, **55/55 checks passed**.
  - *Note on run 1:* An initial overly tight stress bound (`|v| > 250.0f`) tripped once because 16 random cascaded bands can legitimately sum to huge finite gain (`+18 dB × N`, observed `finite_max_peak=9085.45` under TSan). Separated into a hard `non_finite == 0` invariant plus reported `finite_max_peak`.

---

## 8. Transition Measurements (48 kHz, 256-frame smoothstep default)

`vs_env = trans_step / max(pre_step, post_step)` distinguishes legitimate passband slope increases from true click discontinuities.

| Scenario | Pre Step | Post Step | Trans Step | `vs_pre` | `vs_env` | Peak | RMS | Overshoot | Result |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---|
| 1. LP cutoff `300 Hz → 4,000 Hz` | 0.0047 | 0.0522 | 0.0522 | 11.16×\* | **1.00×** | 0.3990 | 0.2767 | **0.00 dB** | PASS |
| 2. Peaking EQ `+12 dB → -12 dB` | 0.2079 | 0.0131 | 0.2060 | **0.99×** | **0.99×** | 1.5915 | 0.1919 | **0.00 dB** | PASS |
| 3. Repeated freq jumps mid-fade | 0.0557 | 0.0531 | 0.0588 | 1.06× | **1.06×** | 0.4494 | 0.2919 | **0.46 dB** | PASS |
| 4. Rapid enable/bypass toggles | 0.2079 | 0.0522 | 0.2073 | **1.00×** | **1.00×** | 1.5917 | 0.4296 | **0.00 dB** | PASS |
| 5. Faster-than-fade coalescing | — | — | — | — | — | — | — | `pending_coalesced=3, overflows=0` | PASS |
| 6. Independent L/R state | — | — | — | — | — | `max\|L\|=0.09282` | `max\|R\|=0.000000000` | Zero leakage | PASS |

\* On a 1 kHz sine, LP 300 Hz attenuates by ~`-21 dB` while LP 4 kHz passes at `0 dB`, so `0.0522` is the exact normal steady-state slope of the post-transition signal (`vs_env = 1.00×`). Compare Peaking EQ `+12 dB → -12 dB` directly against Stage 1 instant replacement: **`1.1660` (`4.49×`) → `0.2060` (`0.99×`)**, a **5.66× reduction** in peak step.

---

## 9. Performance Results (Host `x86_64`, GCC 12.2.0 `-O3`, 200 iters/cell, 126 cells)

*Measured on a shared Linux container host; no outliers are hidden. Cells exceeding 100% of buffer budget (max): **`0/126`**.*

- **Worst mean % budget:** `repeated_updates 192 kHz 16f × 256 fr` — mean `53.32 µs`, p95 `56.77 µs`, max `201.20 µs` / `1,333.3 µs` (**`4.00%` mean**, `15.09%` max).
- **Worst max % budget (OS scheduling outlier):** `normal 96 kHz 12f × 128 fr` — mean `19.67 µs`, p95 `19.92 µs`, max `684.08 µs` / `1,333.3 µs` (`1.48%` mean, **`51.31%` max**).

Selected rows across all 4 sample rates and all 3 workloads (full 126-cell dataset written to `native/build-stage2/stage2-report.json`):

| Workload | Rate (Hz) | Filters | Block | Budget (µs) | Mean (µs) | p95 (µs) | Max (µs) | Mean % | Max % |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `normal` | 44,100 | 16 | 64 | 1,451.2 | 9.95 | 9.81 | 35.38 | 0.69% | 2.44% |
| `normal` | 44,100 | 16 | 256 | 5,805.0 | 40.06 | 43.98 | 86.99 | 0.69% | 1.50% |
| `normal` | 48,000 | 1 | 64 | 1,333.3 | 1.58 | 1.46 | 23.86 | 0.12% | 1.79% |
| `normal` | 48,000 | 8 | 256 | 5,333.3 | 22.16 | 26.42 | 51.51 | 0.42% | 0.97% |
| `normal` | 48,000 | 16 | 64 | 1,333.3 | 10.12 | 9.81 | 54.09 | 0.76% | 4.06% |
| `normal` | 48,000 | 16 | 256 | 5,333.3 | 39.27 | 40.40 | 46.52 | 0.74% | 0.87% |
| `normal` | 96,000 | 16 | 64 | 666.7 | 10.99 | 19.79 | 47.03 | 1.65% | 7.05% |
| `normal` | 96,000 | 16 | 256 | 2,666.7 | 41.21 | 47.23 | 143.75 | 1.55% | 5.39% |
| `normal` | 192,000 | 16 | 64 | 333.3 | 10.85 | 10.88 | 79.90 | 3.25% | 23.97% |
| `normal` | 192,000 | 16 | 256 | 1,333.3 | 39.41 | 42.87 | 47.53 | 2.96% | 3.56% |
| `transition` | 48,000 | 16 | 64 | 1,333.3 | 10.48 | 11.28 | 19.81 | 0.79% | 1.49% |
| `transition` | 48,000 | 16 | 256 | 5,333.3 | 42.36 | 45.26 | 177.22 | 0.79% | 3.32% |
| `transition` | 192,000 | 16 | 256 | 1,333.3 | 40.85 | 48.21 | 74.18 | 3.06% | 5.56% |
| `repeated_updates` | 48,000 | 16 | 64 | 1,333.3 | 13.34 | 13.51 | 59.26 | 1.00% | 4.44% |
| `repeated_updates` | 48,000 | 16 | 256 | 5,333.3 | 54.79 | 57.75 | 180.53 | 1.03% | 3.38% |
| `repeated_updates` | 192,000 | 16 | 256 | 1,333.3 | 53.32 | 56.77 | 201.20 | 4.00% | 15.09% |

---

## 10. Android Build Results

- **Status:** **PENDING — NOT EXECUTED IN THIS CONTAINER**
- **Reason:** No JDK, CMake, Android SDK (`platforms;android-37.1`), Android NDK (`28.2.13676358`), or GitHub Actions runner is installed in this environment.
- **Configured CI build:** `.github/workflows/fxdsp-feasibility.yml` builds `native/CMakeLists.txt` (which now compiles `auralis_eq_proto` for `arm64-v8a` alongside `libfxdsp_feasibility.so` and runs `stage2_eq_tests` via CTest on host), checks `DT_NEEDED` and 16 KiB ELF alignment via `llvm-readelf`, and assembles `:app:assembleDebug` via the repository Gradle wrapper.
- **Physical-device validation:** **None performed.** No device claims are made.

---

## 11. Known Issues & Remaining Items

1. **Unverified Android NDK / APK / physical-device execution:** Requires running `.github/workflows/fxdsp-feasibility.yml` after committing to `main` and testing the resulting `arm64-v8a` APK on hardware.
2. **Parallel-sum phase interaction during crossfade:** Dual-filter crossfading avoids coefficient-interpolation instability and clicks, but phase-shifted modes briefly sum old + new responses during the fade window (`0.46 dB` overshoot in repeated-jump test #3).
3. **Coalesced multi-update latency:** Rapid parameter drags arriving mid-transition wait until the active crossfade finishes (~5.3 ms default) before promoting the latest coalesced snapshot.
4. **No preamp/limiter head-room protection:** Cascading 16 high-gain peaking filters can produce very large finite amplitudes (observed in randomized concurrent stress test). Production EQ integration should include optional auto-preamp or soft limiting downstream.
5. **No git repository in this container:** Commit SHA must be recorded when these files are committed to `GXS1569-droid/Auralis` `main`.

---

## Stage 2.1 — Corrective Engineering

*Stage 2 baseline sections above are preserved verbatim. Baseline JSON is preserved at `native/build-stage2/stage2-baseline-report.json`; Stage 2.1 JSON is written to `native/build-stage2/stage2-1-report.json`.*

### S2.1-1. Finding Verification Summary

| # | Independent Review Finding | Status | Verified Source Cause |
|---|---|---|---|
| 1 | Reset & pending-update state handling | **CONFIRMED** | `clear_state_preserve_params()` stopped `transitioning` without clearing `pending_`/`has_pending` or `outgoing_.coeffs/enabled`; pre-reset mailbox snapshots could also apply immediately after `ResetBand`/`ResetAll`. |
| 2 | Output-range protection & headroom | **CONFIRMED** | `process_interleaved()` performed raw `static_cast<float>(l)` with no preamp gain, no limiting/clamping, and no float-overflow guard (Stage 2 baseline TSan stress saw `finite_max_peak=9085.45`). |
| 3 | CI ELF 16 KiB alignment check non-enforcing | **CONFIRMED** | `.github/workflows/fxdsp-feasibility.yml` only ran `llvm-readelf -l \| grep -E "LOAD\|Align"` with zero failure condition; a 4 KiB-aligned `.so` would pass silently. |
| 4 | Repeated-update transition drag lag & redundant fades | **PARTIALLY CONFIRMED** | Redundant identical updates triggered unnecessary crossfades, and chained pending updates always used full `transition_frames_`; keeping `outgoing_` undisturbed mid-fade remains intentional to avoid pops. |
| 5 | Android APK did not link `auralis_eq_proto` | **CONFIRMED** | `native/CMakeLists.txt` compiled `auralis_eq_proto` as an unlinked static library on Android; `libfxdsp_feasibility.so` only linked `fxdsp_harness_core`. |

### S2.1-2. Changes Made

All edits are strictly inside `tools/fxdsp-feasibility/` and `.github/workflows/fxdsp-feasibility.yml`. Production `app/`, root Gradle files, `.github/workflows/android-ci.yml`, and all 7 SHA-256-verified pinned FXDSP files are untouched.

- `native/auralis_eq/include/auralis_eq_types.hpp` — Added `kMinChainedTransitionFrames = 64`, preamp bounds (`[-36, +12]` dB), output limit bounds (`[0.1, 4.0]`, default `1.0`), `kDefaultSoftKnee = 0.90`, `kPreampRampCoeff = 0.01`, `kCoeffMatchEpsilon = 1e-15`, `OutputProtectionMode::{Off, HardClip, SoftLimiter}`, `CommandKind::{SetPreampGainDb, SetOutputProtection}`, `ControlCommand::fvalue`, and Stage 2.1 `EngineStats` counters.
- `native/auralis_eq/include/auralis_eq_kernel.hpp` — Added `coefficients_nearly_equal()` and `protect_and_cast_output()` (with non-finite/overflow guard and post-cast float ceiling clamp in `HardClip`/`SoftLimiter` so IEEE-754 float rounding cannot overshoot non-power-of-two ceilings).
- `native/auralis_eq/include/auralis_eq_engine.hpp` & `src/auralis_eq_engine.cpp` — Fixed `clear_state_preserve_params(reset_seq)` to clear `outgoing_` coefficients/enabled, `pending_`/`has_pending`, and record `last_reset_sequence`; dropped stale pre-reset mailbox snapshots (`snap.sequence <= band.last_reset_sequence`); added smoothed preamp gain and default `SoftLimiter` (`knee=0.90`, `limit=1.0`); added redundant-update skipping and mid-transition pending revert cancellation; accelerated chained pending fades to `max(64, transition_frames_ / 2)`; added inspection getters.
- `native/auralis_eq/include/auralis_eq_suite.hpp` & `src/auralis_eq_suite.cpp` — Added self-contained Stage 2.1 suite runner (`run_stage2_suite_json()`) with zero FXDSP dependency.
- `native/CMakeLists.txt`, `native/src/jni_bridge.cpp`, `app/src/main/java/com/auralis/fxdspfeasibility/{NativeHarness,MainActivity}.kt` — Linked `auralis_eq_proto` into `libfxdsp_feasibility.so`, exposed `runStage2SuiteJson()`, and added a **"Stage 2 EQ"** button using the immutable `SuiteUiResult` pattern (Stage 1 button preserved).
- `scripts/check_elf_alignment.py` — Strict stdlib verifier parsing `readelf -l -W` `PT_LOAD` segments; fails on missing segments, non-power-of-two or `< 0x4000` (16 KiB) alignment, or incongruent `p_offset % 0x4000 != p_vaddr % 0x4000`.
- `.github/workflows/fxdsp-feasibility.yml` — Runs `stage2_eq_tests --iterations 200 --json artifacts/stage2-host-report.json`, enforces `check_elf_alignment.py`, and verifies both `Java_com_auralis_fxdspfeasibility_NativeHarness_runStage2SuiteJson` and `auralis::eq::AuralisEqEngine::process_interleaved` exist inside `libfxdsp_feasibility.so` via `llvm-nm -C`.
- `native/auralis_eq/tests/stage2_tests.cpp` — Fixed `measure_engine_gain_db()` amplitude (`0.25 -> 0.10`) so `+12 dB Q=4` BP remains inside the `0.90` SoftLimiter linear knee, fixed `ControlCommand` aggregate initializer for `double fvalue`, tightened concurrent stress assertion to `max_peak <= 1.0f`, and added 8 Stage 2.1 regression checks.
- `native/auralis_eq/ARCHITECTURE.md` — Updated threading, reset, transition, output protection, and memory-footprint notes.

### S2.1-3. Host Test & Verification Results

- **Release (`g++ -std=c++20 -O3 -fno-rtti -Wall -Wextra -Wpedantic`):** **`63/63 PASS`**, 0 warnings, 0 heap alloc/free in tested paths.
- **ThreadSanitizer (`-fsanitize=thread -O1 -g -pthread`):** **`63/63 PASS`**, **`TSAN_RC=0`**, **0 data-race warnings** (`published=1,027,535`, `mailbox_applied=23,700`, `cmds_applied=20,053`, `stale_dropped=300`, `limited=25,934`, `non_finite=0`, `finite_max_peak=1.0000`).
- **Android-linked suite smoke test (`run_stage2_suite_json(48000, 10)`):** **`14/14 PASS`**, valid JSON, `memory_total_bytes=11,136`, `benches=20`.
- **Engine memory footprint:** `10,432 B` → **`11,136 B`** (`+704 B` total).
- **Stage 2.1 regression highlights:**
  - `ResetBand` mid-transition: `had_pending=1, sil=0.000000, extra_trans=0, active_gain=11.97dB`
  - `ResetAll` mid-transition: `had_pending=1, sil=0.000000`
  - Stale pre-reset mailbox drop: `stale_dropped=1, post_applied=1`
  - `OutputProtectionMode::Off`: `raw_peak=1.592, ovf_guarded=3`
  - `OutputProtectionMode::HardClip (limit=0.5)`: `peak=0.5000, limited=792`
  - `SoftLimiter` (`knee=0.90, limit=1.0`): `linear_0.89_exact=1`, 16× `+18 dB` cascade `cascade_peak=1.00000, limited=1022` (note: in IEEE-754 `float32`, `1.0 - 4e-16` rounds to `1.00000f`; post-cast ceiling clamp guarantees `<= flimit` even for non-power-of-two limits)
  - Preamp `-12 dB`: `measured=-12.000dB, max_ramp_step=0.00371` (rejects `NaN`, `+Inf`, `+20 dB`, `-50 dB`)
  - Redundant skip, pending revert cancel & chained accel: `skipped=2, pending_before=1, pending_after=0, chained_accel=1`
- **`scripts/check_elf_alignment.py` self-test (5/5 PASS):** synthetic valid 16 KiB (`rc=0`), synthetic 4 KiB (`rc=1`), synthetic incongruent offset/vaddr (`rc=1`), synthetic empty (`rc=1`), real host ELF `stage2_eq_tests` 4 KiB (`rc=1`).
- **Stage 1 & isolation preservation:** `fetch_fxdsp.py --verify-only` verified all 7 pinned files at `8e821816e1ccfeb92e6211c47d8b7b8f6e0da4c3`; `fxdsp_host_tests --strict` passed; production grep confirmed zero `fxdsp` references outside `tools/fxdsp-feasibility/`.

### S2.1-4. Before / After Comparison (Transitions & 126-Cell Benchmarks)

| Transition Scenario | Stage 2 Baseline Peak / RMS / Step | Stage 2.1 Peak / RMS / Step |
|---|---|---|
| 1. LP `300 -> 4,000 Hz` | `0.3990` / `0.2767` / `0.0522` (`11.16x`, `0.00 dB`) | `0.3990` / `0.2767` / `0.0522` (`11.16x`, `0.00 dB`) |
| 2. Peak `+12 -> -12 dB` | `1.5915` / `0.1919` / `0.2060` (`0.99x`, `0.00 dB`) | **`0.9874`** / `0.1648` / `0.2060` (`0.99x`, `0.00 dB`) |
| 3. Repeated freq jumps | `0.4494` / `0.2919` / `0.0588` (`1.06x`, `0.46 dB`) | `0.4494` / `0.2911` / `0.0590` (`1.06x`, `0.46 dB`) |
| 4. Rapid enable/bypass | `1.5917` / `0.4296` / `0.2073` (`1.00x`, `0.00 dB`) | **`0.9874`** / `0.4145` / `0.2079` (`1.00x`, `0.00 dB`) |

Selected Release `-O3` (`--iterations 200`, solo host run) benchmark comparisons vs Stage 2 baseline:

| Workload / Corner | Stage 2 Baseline Mean (% budget) | Stage 2.1 Solo Mean (% budget) | Stage 2.1 p95 / Max (µs) |
|---|---:|---:|---:|
| `normal 48kHz 1f x 64fr` | `1.58 µs` (`0.12%`) | `1.95 µs` (`0.15%`) | `1.90` / `12.22` |
| `normal 48kHz 16f x 256fr` | `39.27 µs` (`0.74%`) | `38.44 µs` (`0.72%`) | `38.43` / `48.05` |
| `normal 192kHz 16f x 256fr` | `39.41 µs` (`2.96%`) | `39.52 µs` (`2.96%`) | `43.10` / `126.60` |
| `transition 48kHz 16f x 256fr` | `42.36 µs` (`0.79%`) | `42.85 µs` (`0.80%`) | `57.93` / `238.72` |
| `repeated_updates 48kHz 16f x 256fr` | `54.79 µs` (`1.03%`) | `53.25 µs` (`1.00%`) | `57.04` / `104.82` |
| `repeated_updates 192kHz 16f x 256fr` | `53.32 µs` (`4.00%`) | `53.12 µs` (`3.98%`) | `56.36` / `225.04` |

- **Solo run summary:** Worst mean `3.98%` (`repeated_updates 192kHz 16f x 256fr`), worst max `28.76%` (`normal 192kHz 8f x 512fr`, `766.88 µs`), **`0/126`** cells >100% budget.
- **Note on shared-container noise:** One earlier run executed concurrently alongside other container processes recorded an OS scheduling spike (`repeated_updates 48kHz 12f x 64fr`, `max=1391.64 µs`, `104.37%`); the uncontended solo run immediately afterward showed `0/126` cells >100%.

### S2.1-5. Remaining Limitations & Exact Android Validation Requirements

- **No Android NDK / APK / physical-device validation completed in this container** (no JDK, Gradle, CMake, Android SDK/NDK, or `.git` repo present).
- **Exact Android validation required in CI & on hardware:**
  1. Commit Stage 2.1 changes to `GXS1569-droid/Auralis` `main` (record commit SHA).
  2. Run `.github/workflows/fxdsp-feasibility.yml` and confirm:
     - Host CTest (`fxdsp_host_tests --strict` and `stage2_eq_tests --iterations 200`) passes and uploads `stage2-host-report.json`.
     - NDK `arm64-v8a` build succeeds and `check_elf_alignment.py` exits `0` with all `PT_LOAD` segments `>= 0x4000` (16 KiB) aligned.
     - `llvm-nm -C` confirms `runStage2SuiteJson` and `auralis::eq::AuralisEqEngine::process_interleaved` are linked in `libfxdsp_feasibility.so`.
     - `DT_NEEDED` excludes `oboe`, `boringssl`, `libcrypto`, `OpenSLES`, and `liblog`.
     - `:app:assembleDebug` succeeds (confirming Stage 1 `MainActivity.kt` fix and new Stage 2.1 UI compile under Kotlin).
  3. Install the uploaded debug APK on a physical `arm64-v8a` Android device (ideally API 35+ / 16 KiB page-size kernel if available), run both **Stage 1** and **Stage 2 EQ** buttons at `44,100`, `48,000`, `96,000`, and `192,000 Hz`, and record device results before considering Stage 3.
- **Residual DSP trade-offs:** Parallel-sum crossfade retains brief phase-interaction overshoot (`0.46 dB` in repeated-jump test #3), and `SoftLimiter` is a static memoryless waveshaper (not a lookahead true-peak dynamics limiter). Stage 3 / production integration has **not** been started.

