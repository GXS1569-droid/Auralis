# AURALIS Stage 2 — Isolated EQ Engine Architecture

This directory contains an **AURALIS-owned** stereo parametric EQ prototype isolated inside `tools/fxdsp-feasibility/native/auralis_eq/`. Pinned upstream `kdrag0n/fxdsp` (`third_party/fxdsp/`) is kept read-only as a mathematical reference only; this engine has **zero** compile-time dependency on FXDSP, Oboe, BoringSSL, Boost, KissFFT, AndroidX, or Media3.

## 1. Precision & Topology
- **Equations:** Audio EQ Cookbook (Robert Bristow-Johnson) normalized to `a0 = 1`.
- **Precision:** IEEE-754 `double` (64-bit) for coefficient generation, state variables (`s1`, `s2`), and processing accumulator. External audio buffers remain interleaved `float` stereo PCM (`float -> double -> float`).
- **Topology:** Transposed Direct Form II (TDF-II) with independent left/right state (`y = b0*x + s1`, `s1 = b1*x - a1*y + s2`, `s2 = b2*x - a2*y`). Chosen over Stage 1 `float` DF1 for improved low-cutoff/high-sample-rate numerical conditioning and smaller state (2 vs 4 scalars per channel).
- **Denormal strategy:** Explicit threshold flush (`|v| < 1e-24` → `0.0`, ~`-480 dBFS`) on state and output without altering global CPU MXCSR/FPCR control registers.

## 2. Thread Ownership & Wait-Free Handoff
- **Single producer (control/UI thread):**
  - Owns `next_sequence_`, `BandTripleBuffer::producer_slot_`, and `SpscRingBuffer::write_idx_`.
  - Runs all parameter validation, trigonometry, and Jury stability tests **off the audio thread**.
  - Invalid parameters are rejected with a `ValidationError` and never published.
- **Single consumer (audio thread):**
  - Owns `bands_[]`, `transition_frames_`, `master_bypass_`, `stats_`, `BandTripleBuffer::consumer_slot_`, and `SpscRingBuffer::read_idx_`.
  - Drains ordered commands and per-band snapshots at block boundaries. Never allocates, frees, blocks, logs, or throws.
- **Queue capacity, overflow, and coalescing:**
  - `SpscRingBuffer<ControlCommand, 64>`: 63 usable slots for ordered commands (`ResetBand`, `ResetAll`, `SetMasterBypass`, `SetTransitionFrames`). Non-blocking overflow drops the newest command, increments `overflow_count_`, and returns `false`.
  - `BandTripleBuffer` (one per band, 3 inline `BandSnapshot` slots): wait-free `std::atomic<uint8_t>` `exchange(acq_rel)`. Arbitrarily many slider drags coalesce cleanly into the single latest stable snapshot per band with **zero queue overflow** and **zero concurrent read/write overlap** (C++20 data-race-free; no seqlock UB and no `atomic<T*>` reclamation hazard).

## 3. Transition Strategy
- Arbitrary linear interpolation of biquad coefficients (`a1`, `a2`) is **explicitly avoided** because intermediate poles are not guaranteed to preserve stability or monotonic response across arbitrary mode/frequency/Q jumps.
- Each band preallocates two complete stereo TDF-II slots (`active_` and `outgoing_`) plus one coalescing `pending_` snapshot slot.
- On update when idle: `active_` (including **preserved live delay state**) copies to `outgoing_`, incoming validated coefficients load into `active_` with cleared state, and both run in parallel blended via C¹ cubic smoothstep `alpha(t) = t^2 * (3 - 2*t)` (zero endpoint slope, zero trig calls, zero LUT memory).
- On update arriving mid-transition: `outgoing_` is left undisturbed (avoiding pops) and the newest update coalesces into `pending_`, promoting seamlessly when the active crossfade finishes.

## 4. Resource Limits & Memory Layout
- Fixed compile-time limits: `kMaxBands = 16`, `kCommandQueueCapacity = 64` (63 usable), `kDefaultTransitionFrames = 256` (~5.3 ms @ 48 kHz), `kMaxTransitionFrames = 4096`.
- Zero internal heap allocations; exact `sizeof` footprint is reported by `AuralisEqEngine::memory_footprint()` and recorded in `STAGE_2_REPORT.md`.

*Note: Compilation alone does not prove safety or correctness. All claims must be backed by the Stage 2 Part 2 tests, ThreadSanitizer stress run, and Android/device verification recorded in `STAGE_2_REPORT.md`.*
