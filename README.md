# AURALIS

A customizable Android music player with a glass-inspired interface.

## Implemented

- Kotlin and Jetpack Compose Android app (minimum SDK 26).
- Local audio discovery through Android MediaStore with runtime permission handling.
- Media3 ExoPlayer playback hosted by a MediaSessionService.
- Previous, play/pause, next, shuffle, repeat, seek and playback progress controls.
- Album artwork loaded from the local media library and displayed in the player.
- Adaptive player background accent sampled from album artwork.
- Library search across track, artist and album names.
- User-added HTTPS audio stream URLs, saved locally and played through Media3; HLS sources are supported when the server permits access.
- Persistent playlists: create, add tracks, browse contents and play a playlist-specific queue.
- Recently played history stored locally.
- Playback-linked twelve-band PCM parametric EQ with editable per-band frequency, gain, Q, filter type (peaking, shelves, low-pass, band-pass and notch), bypass and saved presets.
- Additional Android bass boost, stereo virtualizer and preset reverb effects, with locally persisted settings.
- Live glass opacity, corner radius and panel spacing customization.
- Home-card visibility controls for artwork and recently played sections.
- Unit tests for playlist queue ordering and recent-history behavior.

## Known limitations / remaining work

- The custom parametric EQ processes decoded PCM through Media3. It does not process encoded passthrough/offload paths; the supported playback path and clipping behavior need device testing.
- The PCM compressor currently uses a fixed threshold and adjustable ratio; advanced attack/release, side-chain routing and DSP metering remain in progress.
- Full drag-and-drop widget editing and broader layout presets remain in progress. Navigation tab ordering and home-section ordering are available.
- Official online music-provider OAuth/API integrations are not connected yet. The current stream feature accepts direct HTTPS audio URLs only; provider catalogues, account sign-in and provider-specific playback require the provider API and credentials.
- Background playback and audio-effect behavior still need real-device testing across Android versions and audio outputs.

## Build and verification

- Android Studio, Android SDK 35, JDK 17
- Gradle 8.9 with Android Gradle Plugin 8.7.3

GitHub Actions runs unit tests and assembles a debug APK on pushes to main, pull requests, or a manual workflow dispatch. CI compilation does not replace real-device playback and audio-effect testing.

## Project structure

- `app/` — Android application source
- `.github/workflows/android-build.yml` — manual test and debug-build workflow
