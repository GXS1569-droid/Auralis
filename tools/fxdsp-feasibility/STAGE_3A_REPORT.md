# AURALIS — FXDSP Feasibility Stage 3A Report
**Real Music Playback & EQ Listening-Test Harness**

*Date: 2026-12-27 | Target device: Realme 12 5G, Android 16 (not yet tested on hardware)*

---

## 0. Critical Source-Audit Disclosure

Before implementation, all sources inside `tools/fxdsp-feasibility/` were inspected:

- **Pinned upstream `kdrag0n/fxdsp` (`third_party/fxdsp/`, commit `8e821816e1ccfeb92e6211c47d8b7b8f6e0da4c3`, MIT):** contains **only** the minimal single-channel Direct Form I `fxdsp::BiquadFilter` subset (`filters/biquad.{h,cpp}`, `util/amplitude.{h,cpp}`, `util/math_ext.h`, `log.h`, `LICENSE`). It has **no** built-in parameter smoothing, bypass, preamp, output protection, stereo adapter, or thread-safe live update mechanism.
- **Existing isolated EQ engine (`native/auralis_eq/`, Stage 2.1 `auralis_eq_proto`):** `auralis::eq::AuralisEqEngine` (unmodified) provides stereo interleaved `float` processing (`process_interleaved()`), 16 bands, 9 filter modes, wait-free triple-buffer live updates, smoothed preamp gain (`[-36, +12] dB`), default `SoftLimiter` (`knee=0.90`, `limit=1.0`), and reset/stale-snapshot handling.

Stage 3A therefore connects real-time Android music playback directly to the **unmodified existing `auralis::eq::AuralisEqEngine` (`auralis_eq_proto`)** rather than inventing a new DSP engine or rewriting `BiquadFilter`. Both the UI and diagnostics explicitly identify this engine.

---

## 1. Exact Changed Files

All changes remain strictly inside `tools/fxdsp-feasibility/` and `.github/workflows/fxdsp-feasibility.yml`. Zero production files (`app/`, root Gradle files, `.github/workflows/android-ci.yml`) and zero pinned FXDSP files were modified.

**New files:**
- `tools/fxdsp-feasibility/native/include/stage3a_playback_core.hpp`
- `tools/fxdsp-feasibility/native/src/stage3a_playback_core.cpp`
- `tools/fxdsp-feasibility/native/tests/stage3a_tests.cpp`
- `tools/fxdsp-feasibility/app/src/main/java/com/auralis/fxdspfeasibility/PlaybackService.kt`
- `tools/fxdsp-feasibility/app/src/main/java/com/auralis/fxdspfeasibility/ListeningTestActivity.kt`
- `tools/fxdsp-feasibility/STAGE_3A_REPORT.md` *(this report)*

**Modified files:**
- `tools/fxdsp-feasibility/native/CMakeLists.txt` — added `stage3a_playback_core` static lib, linked it into Android `libfxdsp_feasibility.so`, registered `stage3a_tests` + CTest entry.
- `tools/fxdsp-feasibility/native/src/jni_bridge.cpp` — added Stage 3A `DirectByteBuffer` JNI entrypoints with strict pointer/bounds validation.
- `tools/fxdsp-feasibility/app/src/main/java/com/auralis/fxdspfeasibility/NativeHarness.kt` — declared Stage 3A external native methods.
- `tools/fxdsp-feasibility/app/src/main/AndroidManifest.xml` — added `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `WAKE_LOCK`, `ListeningTestActivity`, and foreground `PlaybackService`.
- `tools/fxdsp-feasibility/app/src/main/java/com/auralis/fxdspfeasibility/MainActivity.kt` — added **Stage 3A: Real Music Listening Test** launcher button (Stage 1 and Stage 2 EQ buttons preserved).
- `.github/workflows/fxdsp-feasibility.yml` — runs `stage3a_tests --json artifacts/stage3a-host-report.json` under existing `set -euo pipefail` and verifies `nativeCreatePlayer` and `Stage3aPlaybackProcessor::render_stereo_float` symbols in `libfxdsp_feasibility.so`.

---

## 2. Architecture & Data Flow

Both **EQ Enabled** and **True Bypass** paths share the exact same decoder, conversion, ring buffer, render thread, and `AudioTrack` output route:

```text
EQ ENABLED:
  SAF Uri → MediaExtractor → MediaCodec → convert_pcm_to_stereo_float()
          → StereoFloatRingBuffer (32,768 fr, SPSC)
          → AuralisEqEngine::process_interleaved()
          → AudioTrack (ENCODING_PCM_FLOAT, stereo, WRITE_BLOCKING)

TRUE BYPASS:
  SAF Uri → MediaExtractor → MediaCodec → convert_pcm_to_stereo_float()
          → StereoFloatRingBuffer (32,768 fr, SPSC)
          → direct copy (process_interleaved() NOT called)
          → AudioTrack (ENCODING_PCM_FLOAT, stereo, WRITE_BLOCKING)
```

- When switching `TRUE BYPASS → EQ ENABLED`, `engine_->reset_audio_thread()` clears stale IIR delay state before resuming processing.
- `PlaybackService` runs as a `mediaPlayback` foreground service with a `PARTIAL_WAKE_LOCK`, `AudioFocusRequest`, `AudioDeviceCallback`, and `ACTION_AUDIO_BECOMING_NOISY` receiver so playback survives activity recreation and screen lock without silently restarting or resetting EQ state.
- `ListeningTestActivity` binds to `PlaybackService`, provides SAF `ACTION_OPEN_DOCUMENT` file picking, Play/Pause/Resume/Stop, **True Bypass** switch, 5-band live EQ controls (all 9 existing filter types, log frequency 20 Hz–20 kHz, gain ±18 dB, Q 0.2–12.0, preamp −18 to +6 dB, band enable), live 500 ms diagnostics polling, clipboard copy, and SAF `ACTION_CREATE_DOCUMENT` report export.

---

## 3. Existing Engine API Functions Actually Used

From unmodified `auralis::eq::AuralisEqEngine` (`native/auralis_eq/include/auralis_eq_engine.hpp`):
- `process_interleaved(float* interleaved_pcm, std::size_t frames)` *(audio thread; skipped entirely in true bypass)*
- `reset_audio_thread()` *(on session configure/reset and bypass→enabled transition)*
- `publish_band_params(std::size_t band_index, const FilterParams& params)`
- `publish_band_bypass(std::size_t band_index)`
- `request_transition_frames(std::size_t frames)` *(default 256 frames)*
- `request_preamp_gain_db(double gain_db)`
- `request_output_protection(OutputProtectionMode mode, double limit)` *(default `SoftLimiter`, `1.0`)*
- `request_reset_all()`
- `stats()` *(called ONLY on the audio render thread right after `process_interleaved()`, then mirrored into `std::atomic` telemetry fields)*

No `fxdsp::BiquadFilter` API is invoked on the live music path; Stage 1 `fxdsp_host_tests` remains preserved separately.

---

## 4. PCM Formats & Sample Rates Supported

- **Source decoder PCM encodings (converted to interleaved stereo `float32`):**
  - `PCM_8BIT` (unsigned `[0..255]`, centered at `128`)
  - `PCM_16BIT` (signed little-endian 16-bit)
  - `PCM_24BIT_PACKED` (signed little-endian 24-bit, sign-extended)
  - `PCM_32BIT` (signed little-endian 32-bit)
  - `PCM_FLOAT` (IEEE-754 little-endian `float`, bulk copy + `NaN`/`Inf` sanitization)
- **Channels:** `1` (mono → dual-mono stereo) and `2` (stereo interleaved). Other channel counts (`0`, `>2`) are rejected cleanly with `ConfigError::UnsupportedChannels`.
- **Sample rates:** Engine supports `8,000`–`384,000 Hz`. Original file sample rate is preserved directly on `AudioTrack` (`ENCODING_PCM_FLOAT`, `CHANNEL_OUT_STEREO`); if a device rejects the rate/format, playback fails visibly with the exact error instead of silently crashing.

---

## 5. Threading & Real-Time Safety Analysis

- **Decoder thread (`Stage3A-Decoder`):** exclusively calls `push_encoded_pcm()`. Preallocated `decoder_staging_` (`4,096 × 2` floats = `32 KiB`). Direct `ByteBuffer` JNI access (`GetDirectBufferAddress`) avoids array copies; a single reusable fallback direct buffer handles rare non-direct `MediaCodec` output buffers. Paces itself when ring buffer is `>= 75%` full.
- **Audio render thread (`Stage3A-AudioRender`, `Process.THREAD_PRIORITY_URGENT_AUDIO`):** exclusively calls `render_stereo_float()` into a single preallocated `4,096 B` (`512` stereo float frames) direct `ByteBuffer`, then `AudioTrack.write(..., WRITE_BLOCKING)`. **Zero heap allocations, zero locks, zero file I/O, zero logging inside `render_stereo_float()`.**
- **Control callers (UI thread):** serialize producer-side `AuralisEqEngine` calls via `control_mutex_` (never acquired by decoder or audio threads). `set_eq_enabled()` is a lock-free atomic store.
- **Diagnostics polling (UI thread):** `get_diagnostics()` / `get_diagnostics_json()` read **only `std::atomic` fields** (data-race-free under ThreadSanitizer).

---

## 6. Buffer Sizes & Latency Design

- **Native SPSC ring buffer:** `32,768` stereo `float` frames (`256 KiB` preallocated once).
  - Max capacity: `~743 ms` @ `44.1 kHz`, `~682 ms` @ `48 kHz`, `~341 ms` @ `96 kHz`, `~170 ms` @ `192 kHz`.
  - Steady-state fill (decoder paces at 75%): `<= ~512 ms` @ `48 kHz` (typically lower during active playback).
- **Render block:** `512` stereo float frames (`10.67 ms` @ `48 kHz`, `5.33 ms` @ `96 kHz`, `2.67 ms` @ `192 kHz`).
- **`AudioTrack` internal buffer:** `max(minBufferSize * 2, blockBytes * 8)` aligned up to `512`-frame multiples; actual runtime buffer frames and latency estimate are displayed live in diagnostics.
- *Exact physical-device latency measurements have **not** yet been captured.*

---

## 7. Automated Host Test Results

**Stage 3A Release (`g++ -std=c++20 -O3 -fno-rtti -Wall -Wextra -Wpedantic`, 0 warnings):** **`13/13 PASS`** (`native/build-stage3a/stage3a-report.json`):
- `pcm :: PCM_8BIT stereo conversion` — PASS
- `pcm :: PCM_16BIT stereo & mono->dual-mono` — PASS
- `pcm :: PCM_24BIT_PACKED sign-extension` — PASS
- `pcm :: PCM_32BIT stereo conversion` — PASS
- `pcm :: PCM_FLOAT copy & NaN/Inf sanitization` — PASS (`sanitized=2`)
- `pcm :: Unsupported channels, encoding & misaligned buffer` — PASS
- `ring :: Underrun zero-fill, overrun drop & wrap-around` — PASS (`overruns=1 underruns=1 hi=256`)
- `bypass :: True bypass is bit-exact & skips DSP completely` — PASS (`bit_exact=1 eq_frames=0 bypass_frames=512`)
- `eq :: Live EQ +6dB boost & -12dB preamp update` — PASS (`boost=6.00dB net_with_preamp=-6.00dB`)
- `eq :: Bypass->Enable clears stale delay state` — PASS (`max|silence_tail|=0.000000`)
- `errors :: Invalid config, unconfigured push & bad params rejected` — PASS
- `lifecycle :: Repeated sessions (44.1/48/96/192 kHz) & zero RT alloc` — PASS (`new=0 delete=0`)
- `concurrency :: 3-thread stress (decoder + render + control/diag)` — PASS (`rendered=153600 eq=125440 bypass=28160 diag_reads=3155 bad=0`)

**Preserved existing tests:**
- `fetch_fxdsp.py --verify-only`: all 7 pinned files verified at `8e821816e1ccfeb92e6211c47d8b7b8f6e0da4c3`.
- `test_check_elf_alignment.py`: **`8/8 OK`**.
- `fxdsp_host_tests --strict` (Stage 1): **`34/34 PASS`** (0 failed; 1 expected subnormal `[WARN]`).
- `stage2_eq_tests --skip-bench` (Stage 2.1): **`63/63 PASS`** (0 failed).
- Production isolation grep: zero `fxdsp` references outside `tools/fxdsp-feasibility/`.

---

## 8. Host ThreadSanitizer Results *(Host Only — Not Android)*

- Command: `g++ -std=c++20 -fsanitize=thread -O1 -g -Wall -Wextra -Wpedantic -pthread` running `stage3a_tests` (3-thread concurrent decoder + render + control/diagnostics stress).
- Result: **`TSAN_RC=0`**, **`13/13 PASS`**, **0 data-race warnings**, **0 errors** (`rendered=153600 eq=140800 bypass=12800 diag_reads=8104 bad=0`).
- *Host TSan validates C++ thread safety on `x86_64` Linux only; it is distinct from Android runtime/device testing.*

---

## 9. Android Build & Packaging Results

- **Status:** **PENDING — NOT EXECUTED IN THIS CONTAINER**
- **Reason:** No JDK, Gradle, CMake, Android SDK, or Android NDK is installed in this environment.
- **Configured CI verification (`.github/workflows/fxdsp-feasibility.yml`, `set -euo pipefail`):**
  1. `test_check_elf_alignment.py` (`8/8`)
  2. CTest + `fxdsp_host_tests --strict`, `stage2_eq_tests --iterations 200`, `stage3a_tests`
  3. NDK `arm64-v8a` build of `libfxdsp_feasibility.so` with `stage3a_playback_core` + `auralis_eq_proto` + `fxdsp_harness_core`
  4. `check_elf_alignment.py` enforcing power-of-two `p_align >= 0x4000` and modulo `p_align` congruence
  5. `llvm-nm -C` verifying Stage 2.1 and Stage 3A symbols are linked
  6. `DT_NEEDED` check rejecting `oboe`, `boringssl`, `libcrypto`, `OpenSLES`, and `liblog`
  7. `:app:assembleDebug` and artifact upload

---

## 10. Known Limitations

1. **Source distinction:** Pinned `kdrag0n/fxdsp` does not provide a complete EQ engine; Stage 3A exercises `auralis_eq_proto` (`AuralisEqEngine`, unmodified).
2. **No resampling:** Tracks with sample rates unsupported by a device's `AudioTrack` (`ENCODING_PCM_FLOAT`, stereo) report an explicit initialization error instead of silently resampling.
3. **Stereo/mono only:** Multichannel (>2 ch) audio files are rejected cleanly with `UnsupportedChannels`.
4. **No seek bar / gapless / metadata art:** Intentionally minimal listening-test harness.
5. **Android 13+ notification visibility:** Without requesting `POST_NOTIFICATIONS`, Android 16 may hide the ongoing notification chip visually, though `mediaPlayback` foreground service execution and `PARTIAL_WAKE_LOCK` still function when started from the visible activity.
6. **Hardware validation pending:** Actual sound quality, route transitions, lock/unlock behavior, and Realme 12 5G latency/underrun measurements cannot be verified in this container.

---

## 11. Physical-Device Testing Instructions (Realme 12 5G, Android 16)

1. Download the debug APK from the `fxdsp-feasibility-artifacts` GitHub Actions artifact and install it.
2. Open **FXDSP Feasibility** → tap **Stage 3A: Real Music Listening Test** → **Pick Audio (SAF)** → select a local stereo FLAC/MP3/WAV track.
3. Execute and copy/export the diagnostic report after each run:
   - **Test A (Bypass):** Keep **EQ ENABLED** off (`TRUE BYPASS`), tap **Play**, listen ≥ 60 s, verify `EQ Frames: 0`, `Bypass Frames > 0`, underruns = 0.
   - **Test B (EQ Enabled):** Toggle **EQ ENABLED** on, boost/cut Bands 0–4, listen ≥ 60 s, verify audible difference and `EQ Frames > 0`.
   - **Test C (Live Parameter Changes):** Sweep Frequency, Gain, Q, Filter Type, and Preamp during active playback; listen for clicks/zipper noise/dropouts.
   - **Test D (Lock/Unlock, EQ On):** Lock screen ≥ 30 s with EQ enabled, unlock, confirm zero unexpected pause/restart/EQ reset and check underruns/interruptions.
   - **Test E (Lock/Unlock, Bypass):** Repeat Test D in `TRUE BYPASS`.
   - **Test F (Routes):** Repeat Tests A/B/D on **Builtin Speaker** and **Wired 3.5 mm earphones** (confirm route-change log updates and unplug triggers `AUDIO_BECOMING_NOISY` pause while preserving EQ state).

---

## 12. Verified Results vs. Untested Claims

| Area | Status |
|---|---|
| Host PCM conversion (8/16/24/32/float, mono/stereo, errors) | **Verified (host Release + TSan)** |
| Ring buffer underrun/overrun/wrap-around | **Verified (host Release + TSan)** |
| True bypass bit-exactness (`process_interleaved()` skipped) | **Verified (host Release + TSan)** |
| Live EQ boost, preamp attenuation, bypass→enable reset | **Verified (host Release + TSan)** |
| Zero heap alloc/free in hot path & repeated sessions | **Verified (host Release)** |
| 3-thread data-race freedom (`decoder` + `render` + `control/diag`) | **Verified (host TSan only)** |
| Stage 1 / Stage 2.1 / ELF script preservation & isolation | **Verified** |
| Android NDK `arm64-v8a` build, APK assembly, ELF alignment of `.so` | **Untested (CI pending)** |
| Physical-device audio quality, Realme 12 5G lock/unlock & 3.5 mm/speaker routing | **Untested (device listening required)** |
