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
  - `SpscRingBuffer<ControlCommand, 64>`: 63 usable slots for ordered commands (`ResetBand`, `ResetAll`, `SetMasterBypass`, `SetTransitionFrames`, `SetPreampGainDb`, `SetOutputProtection`). Non-blocking overflow drops the newest command, increments `overflow_count_`, and returns `false`.
  - `BandTripleBuffer` (one per band, 3 inline `BandSnapshot` slots): wait-free `std::atomic<uint8_t>` `exchange(acq_rel)`. Arbitrarily many slider drags coalesce cleanly into the single latest stable snapshot per band with **zero queue overflow** and **zero concurrent read/write overlap** (C++20 data-race-free; no seqlock UB and no `atomic<T*>` reclamation hazard).
  - **Reset ordering:** `ResetBand` and `ResetAll` clear `active_` & `outgoing_` delay states, reset `outgoing_` coefficients/enabled, cancel any active transition and queued `pending_` snapshot, preserve `active_` coefficients/enabled, and record `last_reset_sequence`. Any mailbox snapshot with `sequence <= last_reset_sequence` is discarded deterministically on the audio thread (`stale_snapshots_dropped`).

## 3. Transition & Output Protection Strategy
- Arbitrary linear interpolation of biquad coefficients (`a1`, `a2`) is **explicitly avoided** because intermediate poles are not guaranteed to preserve stability or monotonic response across arbitrary mode/frequency/Q jumps.
- Each band preallocates two complete stereo TDF-II slots (`active_` and `outgoing_`) plus one coalescing `pending_` snapshot slot.
- **Redundant update suppression:** Identical snapshots matching the active state skip unnecessary crossfades (`redundant_updates_skipped`); reverting to `active_` mid-transition cancels any queued `pending_` update.
- On update when idle: `active_` (including **preserved live delay state**) copies to `outgoing_`, incoming validated coefficients load into `active_` with cleared state, and both run in parallel blended via C¹ cubic smoothstep `alpha(t) = t^2 * (3 - 2*t)` (zero endpoint slope, zero trig calls, zero LUT memory).
- On update arriving mid-transition: `outgoing_` is left undisturbed (avoiding pops) and the newest update coalesces into `pending_`, promoting with accelerated fade length `max(kMinChainedTransitionFrames, transition_frames_ / 2)` (`chained_transitions_accelerated`) to reduce drag lag.
- **Preamp & Output Protection:** Optional smoothed preamp/headroom gain (`[-36, +12] dB`, one-pole ramp `kPreampRampCoeff = 0.01`). Output conversion passes through `protect_and_cast_output()`:
  - `Off`: linear passthrough with `double -> float` overflow/non-finite guard.
  - `HardClip`: strict clamp to `[-limit, +limit]` (post-cast float ceiling clamped).
  - `SoftLimiter` *(default, `knee = 0.90 * limit`, `limit = 1.0`)*: bit-exact transparent below `-0.9 dBFS`, C¹ rational soft-knee above knee, post-cast float ceiling clamped to `[-flimit, +flimit]`.

## 4. Resource Limits & Memory Layout
- Fixed compile-time limits: `kMaxBands = 16`, `kCommandQueueCapacity = 64` (63 usable), `kDefaultTransitionFrames = 256` (~5.3 ms @ 48 kHz), `kMinChainedTransitionFrames = 64`, `kMaxTransitionFrames = 4096`.
- Zero internal heap allocations; exact `sizeof` footprint is reported by `AuralisEqEngine::memory_footprint()` and recorded in `STAGE_2_REPORT.md` (`11,136 B` in Stage 2.1, up from `10,432 B` in Stage 2 baseline).

*Note: Compilation alone does not prove safety or correctness. All claims must be backed by the Stage 2 / Stage 2.1 tests, ThreadSanitizer stress run, and Android/device verification recorded in `STAGE_2_REPORT.md`.*
