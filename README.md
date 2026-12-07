# AURALIS

A customizable Android music player with a glass-inspired interface.

## Implemented

- Kotlin and Jetpack Compose Android app (minimum SDK 26).
- Home, Library, Audio Lab and Customize sections.
- Local audio discovery through Android MediaStore with runtime permission handling.
- Media3 ExoPlayer playback hosted by a MediaSessionService.
- Previous, play/pause, next, shuffle and repeat controls.
- Local album-art loading and media metadata for the player and media session.
- Library search across track, artist and album names.
- Persistent playlists: create, add tracks, browse playlist contents and play a playlist queue.
- Recently played history stored locally.
- Device audio-session graphic EQ integration through Android's Equalizer effect, with presets and saved gain settings.
- Live glass opacity and corner-radius customization saved on the device.
- Unit tests for playlist queue ordering and recent-history behavior.

## Known limitations / remaining work

- Android's Equalizer is device-provided; supported band counts and frequency centers vary. The ten UI controls are mapped to the available device bands and are not a custom DSP engine.
- Parametric EQ, filter types, reverb and compression require a dedicated DSP pipeline and are not implemented.
- Adaptive colors sampled from album art, a more complete Now Playing experience, and advanced layout/widget editing remain in progress.
- Online music integrations require authorized provider APIs, credentials and compliance with provider playback terms. No protected stream scraping or DRM bypass is included.

## Build and verification

- Android Studio, Android SDK 35, JDK 17
- Gradle 8.9 with Android Gradle Plugin 8.7.3

The GitHub Actions workflow is manual-only while development continues. It runs unit tests and assembles a debug APK when explicitly started after the feature work is ready. A successful CI build does not replace real-device testing for background playback, notifications or audio effects.

## Project structure

- `app/` — Android application source
- `.github/workflows/android-build.yml` — manual test and debug-build workflow
