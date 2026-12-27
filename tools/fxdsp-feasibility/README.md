# AURALIS Stage 1 — FXDSP `BiquadFilter` Feasibility Harness

Completely isolated native C++20 and standalone Android test harness evaluating **only** the low-level `fxdsp::BiquadFilter` implementation from [`kdrag0n/fxdsp`](https://github.com/kdrag0n/fxdsp) pinned at commit `8e821816e1ccfeb92e6211c47d8b7b8f6e0da4c3` (MIT license).

This project is **not** wired into production `settings.gradle.kts`, `app/`, or Media3 playback.

## Pinned Upstream Subset

Only the minimal source subset required to compile `BiquadFilter` is fetched and SHA-256 verified by `scripts/fetch_fxdsp.py`:

- `LICENSE` (MIT)
- `filters/biquad.h`
- `filters/biquad.cpp`
- `util/amplitude.h`
- `util/amplitude.cpp`
- `util/math_ext.h`
- `log.h` (`ALOGV` is a no-op when `LOG_VERBOSE` is unset; `log.cpp` and `liblog` are not required)

Excluded: Boost, KissFFT, Oboe, BoringSSL, OpenSLES, FIR/convolver, graphic EQ, effects, sinks, wave/PCM, and upstream JNI.

## Usage

### 1. Fetch & verify pinned upstream sources

```bash
python3 tools/fxdsp-feasibility/scripts/fetch_fxdsp.py
```

Or verify cached files offline:

```bash
python3 tools/fxdsp-feasibility/scripts/fetch_fxdsp.py --verify-only
```

### 2. Host-side native tests (CMake, C++20)

```bash
cmake -S tools/fxdsp-feasibility/native -B tools/fxdsp-feasibility/native/build-host -DCMAKE_BUILD_TYPE=Release
cmake --build tools/fxdsp-feasibility/native/build-host -j
ctest --test-dir tools/fxdsp-feasibility/native/build-host --output-on-failure
./tools/fxdsp-feasibility/native/build-host/fxdsp_host_tests --strict \
  --json tools/fxdsp-feasibility/native/build-host/host-report.json \
  --md tools/fxdsp-feasibility/native/build-host/host-report.md
```

### 3. Standalone Android APK (repository Gradle wrapper)

Requires Android SDK `platforms;android-37.1`, `build-tools;36.0.0`, `ndk;28.2.13676358`, and `cmake;3.31.6`.

```bash
./gradlew --no-daemon -p tools/fxdsp-feasibility :app:assembleDebug
```

APK output: `tools/fxdsp-feasibility/app/build/outputs/apk/debug/app-debug.apk`

## CI Workflow

See `.github/workflows/fxdsp-feasibility.yml` (separate from `.github/workflows/android-ci.yml`).
