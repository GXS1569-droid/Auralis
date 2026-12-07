# AURALIS

A customizable Android music player with a glass-inspired interface.

## Implemented

- Kotlin and Jetpack Compose Android app (minimum SDK 26).
- Home, Library, Audio Lab and Customize sections.
- Local audio discovery through Android MediaStore with runtime permission handling.
- AndroidX Media3 ExoPlayer playback through a MediaSessionService.
- Previous, play/pause and next controls for the loaded local queue.
- Device audio-session graphic EQ integration through Android's Equalizer effect, with ten UI controls, presets and locally persisted gain settings. The number of effective bands and supported range are device-dependent.

## In progress

- More robust playback queue, search, playlists and recently played history.
- Adaptive album-art colors and a richer Now Playing screen.
- Persistent, live customization controls and layout editing.
- A dedicated DSP pipeline for parametric filters, reverb and compression.
- Authorized online provider integrations.

The current graphic EQ uses the Android device's audio-effect implementation. It is not a custom 10-band DSP engine, and some devices may expose a different band count or may not support the effect. Parametric EQ, reverb and compression are not implemented yet.

Online music services must be integrated through authorized APIs and in accordance with their playback terms. The app does not scrape protected streams or bypass provider restrictions.

## Build requirements

- Android Studio with Android SDK 35
- JDK 17
- Gradle 8.9 with Android Gradle Plugin 8.7.3

Open the repository root in Android Studio, sync Gradle, then run the app on a device or emulator.

GitHub Actions assembles a debug APK on pushes and pull requests. CI verifies compilation; real-device playback and audio-effect behavior still require device testing.

## Project structure

- `app/` — Android application source
- `.github/workflows/android-build.yml` — automated debug build
