# AURALIS five-stage implementation audit

This checklist is the source of truth for the implementation progress chart.

**Overall implementation audit: 58 / 63 = 92%.**

## Counting rules

- Each implementation checklist row is one equally weighted deliverable.
- `[x]` means the implementation deliverable is present in repository code, with required test coverage authored where applicable.
- `[ ]` means the implementation deliverable is missing or incomplete.
- Stage percentage = completed implementation rows / total implementation rows × 100, rounded to the nearest whole percent.
- Authored tests are not represented as executed tests. Build/test validation and physical-device verification are tracked separately and do not reduce implementation-completion percentages.
- Percentages measure implementation completion of the agreed five-stage scope, not verification or release readiness. No build, test, CI run, or merge is started as part of this audit.

## Stage 1 — Stable foundation

- [x] Scan local audio through MediaStore, with supported Android-version handling.
- [x] Request and handle the required local-audio permissions.
- [x] Provide Media3-backed playback through the playback service.
- [x] Support background playback and a media session.
- [x] Persist playback-related preferences and recent-history state.
- [x] Support saved playlists and safe queue operations with unit-test coverage.

**Implementation audit result: 6 / 6 = 100%.**

**Deferred final validation:** current feature-branch build and unit tests; physical-device scanning, playback, and background-resume checks.

## Stage 2 — Complete interface and library

- [x] Provide the six agreed destinations: Home, Library, Player, Equalizer, Audio Lab, and Settings.
- [x] Provide Songs, Albums, Artists, Folders, and Genres library views.
- [x] Queue the selected album, artist, folder, or genre collection.
- [x] Provide player transport, progress, queue overview, direct selection, and safe upcoming-item removal.
- [x] Support playlist creation, track assignment/removal, rename, and confirmed deletion.
- [x] Support interface customization for appearance, card visibility/order, spacing, and navigation order.
- [x] Add accessible button roles and spoken action labels to primary playback, lyrics-seek, upcoming-queue play, library-play, and navigation controls; label playback-position, custom sleep-duration, and per-band EQ sliders for screen readers.
- [x] Scale the Player screen's album-artwork height against available screen height while retaining scroll access to all controls and queue content.
- [x] Adapt navigation spacing, tab sizing, header, and mini-player controls for compact-width screens.
- [x] Make the Library stream-source editor collapsible so the track list has more usable space when stream entry is not needed.
- [x] Adapt Player artwork height, control sizing, and spacing for compact-width screens while preserving vertical access to playback, lyrics, timer, and queue controls.
- [x] Add screen-reader descriptions for Audio Lab frequency, Q-factor, compressor, bass-boost, and stereo-widening controls.
- [x] Add track-specific screen-reader action labels for Library metadata editing, artwork selection, favorites, playlist assignment, and removal.
- [x] Keep long plain-text and timestamped lyrics compact in Player with explicit expand/collapse controls.
- [x] Bound Library search input to 256 characters and expose its supported search fields.
- [x] Bound Library metadata editor fields to the supported title, artist, and album lengths.
- [x] Validate playlist names before creation, provide duplicate/length/cap feedback, and cover the validation rules with unit tests.
- [x] Add descriptive screen-reader labels to Home section and navigation reorder controls in Settings.
- [ ] Complete small-screen interaction review and visual verification on supported Android devices.

**Implementation audit result: 18 / 19 = 95%.**

## Stage 3 — Advanced audio and playback

- [x] Implement the 12-band parametric PCM equalizer with per-band controls and bypass.
- [x] Provide the Flat, Bass, Vocal, Bright, and Warm EQ presets.
- [x] Integrate compressor, bass, reverb, and virtualizer/stereo effects.
- [x] Persist and restore playback speed controls.
- [x] Provide the PCM-fed Audio Lab visualizer without microphone permission.
- [x] Add PCM-boundary and non-finite-value safeguards with authored unit-test coverage.
- [ ] Implement genuine crossfade between simultaneously playing tracks.
- [ ] Verify gapless transitions and DSP behavior on actual supported device audio paths.

**Audit result: 6 / 8 = 75%.**

## Stage 4 — Music management

- [x] Support Favorites, Recently played, and Most played collections with deterministic ordering.
- [x] Support plain lyrics and timestamped LRC display, highlighting, and seek interaction.
- [x] Bound stored lyrics, parser input, and editor input to 256 KiB, with regression coverage for oversized text.
- [x] Cap parsed timed-lyric lines at 5,000 to bound rendered lyric rows, with regression coverage for oversized LRC input.
- [x] Support per-track title, artist, and album display-metadata overrides.
- [x] Bound persisted and newly edited track metadata fields, with surrogate-safe truncation and regression coverage.
- [x] Support per-track custom artwork selection and persisted URI access.
- [x] Export tagged MP3 copies with validated ID3 metadata and supported JPEG/PNG cover art, without overwriting the source.
- [x] Make MP3 export header inspection resilient to zero-progress input streams, with regression coverage preserving the audio payload.
- [x] Make MP3 audio-payload copying resilient to zero-progress input streams, with regression coverage for complete payload preservation.
- [x] Provide a playback-service-owned sleep timer with persisted deadline and restart restoration.
- [x] Extend embedded tag writing to native FLAC Vorbis comments; preserve unrelated metadata blocks and existing FLAC picture blocks, with authored regression coverage.
- [x] Embed selected JPEG/PNG artwork as a FLAC front-cover PICTURE block while retaining existing picture and unrelated metadata blocks, with authored regression coverage and 24-bit block-size validation.

**Implementation audit result: 13 / 13 = 100%.**

**Deferred final validation:** current feature-branch unit tests and runtime verification of metadata, artwork, and timer flows.

## Stage 5 — Android integration and release readiness

- [x] Expose the media-library browse hierarchy and paged collections to compatible media browsers.
- [x] Support bounded media-browser search, media-item resolution, and saved collection lookup.
- [x] Complete media-browser search notifications with a zero-result fallback when library lookup fails or the controller disconnects.
- [x] Declare Android Auto media-app metadata and searchable media-browser metadata.
- [x] Expose MediaStore album-art URIs in media-session metadata, with per-track custom artwork taking precedence.
- [x] Integrate the media session with system notification and lock-screen controls.
- [x] Handle audio focus and pause on headset disconnect.
- [x] Provide a home-screen widget with app launch and playback toggle/state.
- [x] Add screen-reader descriptions to widget track, app-launch, and playback-toggle controls.
- [x] Bound widget track-title text, including legacy preference values, without splitting Unicode surrogate pairs; add regression coverage.
- [x] Restore saved queue, current item, position, repeat, shuffle, and playback speed.
- [x] Restrict saved network streams to HTTPS and disable cleartext traffic.
- [ ] Complete physical Android Auto, widget, notification/lock-screen, and Bluetooth/headset checks.
- [x] Declare Android 13+ notification permission and request it only after the user's first explicit playback action; playback proceeds even if permission is denied.
- [x] Preserve the pending play request through Activity recreation while the notification permission prompt is active.
- [x] Bound temporary memory while normalizing persisted favorite, playlist-membership, and playlist-name sets; retain deterministic capped entries.
- [ ] Produce and verify a signed release build and distribution-readiness checks.

**Implementation audit result: 15 / 17 = 88%.**

**Deferred final validation:** physical Android Auto, widget, notification/lock-screen, Bluetooth/headset, and Android 13+ notification-permission checks; signed release build and distribution readiness.

## Audit boundary

This audit is based on source and test-file inspection on `stage-2/interface-completion`, plus the existing implementation-status record. The widget now exposes spoken descriptions for the current track, app-launch action, and state-dependent playback toggle. Widget track titles are trimmed and capped at 160 UTF-16 code units, with surrogate-pair-safe truncation and a safe fallback; playback updates and legacy preference reads both use the bound. It does not claim that newly authored tests pass, that current-branch code builds, or that device integrations work. Those checks remain explicitly open above.
