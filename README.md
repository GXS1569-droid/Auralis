# AURALIS

A customizable Android music-player project with a glass-inspired interface.

## Current status

This repository starts with an Android Studio / Kotlin / Jetpack Compose UI prototype. It is a foundation for the planned AURALIS app, not a finished music player or release APK.

### Prototype screens
- Home
- Library (visual placeholder)
- Audio Lab (control UI prototype)
- Customize (visual settings prototype)

### Planned development
- Local-device music indexing and playback
- Authorized online music-provider integrations
- Album-art-driven adaptive colors
- Editable home layout and saved customization
- Dedicated audio processing engine, starting with a 12-band parametric EQ
- Additional effects, reverb, and compressor processing

**Important:** Audio Lab controls are currently UI-only. They do not process audio yet. The Library is also a placeholder; device scanning and playback are not implemented.

## Requirements
- Android Studio with Android SDK 35
- JDK 17
- Gradle (Android Studio can import the project and configure Gradle)

## Open the project
1. Clone or download this repository.
2. Open the project root in Android Studio.
3. Allow Gradle sync to complete.
4. Run the `app` configuration on an Android device or emulator.

The project has not yet been verified by a build in this repository. Treat it as an early starter project.

## Project structure
- `app/` — Android application source
- `gradle/` — Gradle project configuration
