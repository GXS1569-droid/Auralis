# AURALIS

A customizable Android music player with a glass-inspired interface.

## Implemented

- Kotlin and Jetpack Compose Android app (minimum SDK 26).
- Home, Library, Audio Lab and Customize sections.
- Local audio discovery through Android MediaStore.
- Runtime audio permission handling on Android 13+ and legacy Android.
- Foreground playback of selected local tracks using AndroidX Media3 ExoPlayer.
- Previous, play/pause and next controls for the loaded queue.

## Still in development

This is not yet a finished release. Playback currently runs while the app process/activity remains active; a MediaSessionService and persistent media notification are still needed for robust background playback. Audio Lab controls are UI prototypes and do not yet process sound. Online provider integrations, album-art adaptive theming, persistent customization, playlists and full DSP are not implemented yet.

Online music services must be integrated through authorized APIs and in accordance with their playback terms.

## Build requirements

- Android Studio with Android SDK 35
- JDK 17
- Gradle 8.9 with Android Gradle Plugin 8.7.3

Open the repository root in Android Studio, sync Gradle, then run the app on a device or emulator.

GitHub Actions is configured to assemble a debug APK on pushes and pull requests. This source update has not been compiled locally in this environment; check the Actions tab for the CI result.

## Project structure

- app/ — Android application source
- .github/workflows/android-build.yml — automated debug build
