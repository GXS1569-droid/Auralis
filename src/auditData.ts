export type AuditStatus = 'blocked' | 'missing' | 'present' | 'unverified';

export interface AuditCheck {
  id: string;
  area: string;
  status: AuditStatus;
  summary: string;
  detail: string;
}

export interface ConfigEntry {
  category: 'Identity' | 'SDK & JVM' | 'Plugins' | 'Dependencies' | 'Gradle';
  key: string;
  value: string;
  source: string;
}

export interface SourceFileRecord {
  path: string;
  kind: string;
  lines: number;
  bytes: number;
  content: string;
}

export const AUDIT_META = {
  repository: 'https://github.com/GXS1569-droid/Auralis',
  targetBranch: 'stage-0/android-ci-bootstrap',
  applicationId: 'com.auralis.music',
  versionName: '0.1.0',
  versionCode: '1',
  mainActivityText: 'AURALIS — Native Android foundation',
  runtimeObserved: 'Node.js v22.24.0 · npm 10.9.9 · git (no .git directory)',
};

export const AUDIT_CHECKS: AuditCheck[] = [
  {
    id: 'git-branch',
    area: 'Git Branch & HEAD SHA',
    status: 'blocked',
    summary: 'Not a Git repository (.git directory absent)',
    detail:
      'git rev-parse --abbrev-ref HEAD, git rev-parse HEAD, and git status all exited with code 128: fatal: not a git repository (or any of the parent directories): .git.',
  },
  {
    id: 'workspace-sync',
    area: 'Workspace Sync Status',
    status: 'unverified',
    summary: 'Cannot verify match with stage-0/android-ci-bootstrap',
    detail:
      'The workspace arrived as a flat file snapshot of 9 native Android files without remotes, branches, commit history, or .github/ metadata.',
  },
  {
    id: 'gradle-wrapper',
    area: 'Gradle Wrapper',
    status: 'missing',
    summary: 'Only gradle-wrapper.properties is present',
    detail:
      'Missing gradlew, gradlew.bat, and gradle/wrapper/gradle-wrapper.jar. Properties specify gradle-9.9.3-bin.zip with validateDistributionUrl=true.',
  },
  {
    id: 'ci-workflow',
    area: 'Android CI Workflow',
    status: 'missing',
    summary: 'No .github/workflows/ directory found',
    detail:
      'No GitHub Actions workflow YAML files exist in this workspace snapshot.',
  },
  {
    id: 'android-build',
    area: 'Gradle Debug Build',
    status: 'blocked',
    summary: 'Not run — JDK 17, Gradle, and Android SDK unavailable',
    detail:
      'java, javac, gradle, sdkmanager, and adb are not installed in this container. ANDROID_HOME and ANDROID_SDK_ROOT are unset, and /usr/lib/jvm does not exist.',
  },
  {
    id: 'unit-tests',
    area: 'Unit Tests',
    status: 'blocked',
    summary: 'Not run — missing toolchain and test source files',
    detail:
      'junit:junit:4.13.2 is declared under testImplementation, but no app/src/test/ or app/src/androidTest/ source directories exist yet.',
  },
  {
    id: 'android-scaffold',
    area: 'Android Project Scaffold',
    status: 'present',
    summary: '9 original Android files present and unmodified',
    detail:
      'Includes settings.gradle.kts, build.gradle.kts, gradle.properties, gradle-wrapper.properties, app/build.gradle.kts, AndroidManifest.xml, MainActivity.kt, README.md, and .gitignore.',
  },
  {
    id: 'resources',
    area: 'Android Resources (res/)',
    status: 'missing',
    summary: 'No app/src/main/res/ directory',
    detail:
      'No string resources, theme XML, colors, or adaptive launcher icons exist yet. AndroidManifest.xml uses android:label="AURALIS" and Theme.Material.Light.NoActionBar directly.',
  },
  {
    id: 'artifact-versions',
    area: 'Declared Artifact Versions',
    status: 'unverified',
    summary: 'Cannot resolve versions offline without Gradle/JDK',
    detail:
      'Confirm gradle-9.9.3, AGP 9.6.0, Kotlin Compose plugin 2.5.0, compose-bom:2026.12.00, activity-compose:1.13.0, and compileSdk 37 exist on Google Maven and Maven Central.',
  },
];

export const CONFIG_ENTRIES: ConfigEntry[] = [
  { category: 'Identity', key: 'rootProject.name', value: 'AURALIS', source: 'settings.gradle.kts' },
  { category: 'Identity', key: 'namespace / applicationId', value: 'com.auralis.music', source: 'app/build.gradle.kts' },
  { category: 'Identity', key: 'versionName / versionCode', value: '0.1.0 (1)', source: 'app/build.gradle.kts' },
  { category: 'Identity', key: 'LAUNCHER Activity', value: '.MainActivity (exported=true)', source: 'app/src/main/AndroidManifest.xml' },
  { category: 'SDK & JVM', key: 'compileSdk', value: '37', source: 'app/build.gradle.kts' },
  { category: 'SDK & JVM', key: 'targetSdk', value: '36', source: 'app/build.gradle.kts' },
  { category: 'SDK & JVM', key: 'minSdk', value: '26', source: 'app/build.gradle.kts' },
  { category: 'SDK & JVM', key: 'Java source / target', value: 'JavaVersion.VERSION_17', source: 'app/build.gradle.kts' },
  { category: 'SDK & JVM', key: 'kotlin.jvmToolchain', value: '17', source: 'app/build.gradle.kts' },
  { category: 'SDK & JVM', key: 'buildFeatures.compose', value: 'true', source: 'app/build.gradle.kts' },
  { category: 'Plugins', key: 'com.android.application', value: '9.6.0', source: 'build.gradle.kts' },
  { category: 'Plugins', key: 'org.jetbrains.kotlin.plugin.compose', value: '2.5.0', source: 'build.gradle.kts' },
  { category: 'Dependencies', key: 'androidx.compose:compose-bom', value: '2026.12.00 (platform)', source: 'app/build.gradle.kts' },
  { category: 'Dependencies', key: 'androidx.activity:activity-compose', value: '1.13.0', source: 'app/build.gradle.kts' },
  { category: 'Dependencies', key: 'androidx.compose.material3:material3', value: 'BOM managed', source: 'app/build.gradle.kts' },
  { category: 'Dependencies', key: 'androidx.compose.ui:ui', value: 'BOM managed', source: 'app/build.gradle.kts' },
  { category: 'Dependencies', key: 'androidx.compose.ui:ui-tooling-preview', value: 'BOM managed', source: 'app/build.gradle.kts' },
  { category: 'Dependencies', key: 'androidx.compose.ui:ui-tooling', value: 'BOM managed (debug)', source: 'app/build.gradle.kts' },
  { category: 'Dependencies', key: 'junit:junit', value: '4.13.2 (test)', source: 'app/build.gradle.kts' },
  { category: 'Gradle', key: 'distributionUrl', value: 'gradle-9.9.3-bin.zip', source: 'gradle/wrapper/gradle-wrapper.properties' },
  { category: 'Gradle', key: 'org.gradle.jvmargs', value: '-Xmx3g -Dfile.encoding=UTF-8', source: 'gradle.properties' },
  { category: 'Gradle', key: 'org.gradle.parallel / caching', value: 'true / true', source: 'gradle.properties' },
  { category: 'Gradle', key: 'android.useAndroidX', value: 'true', source: 'gradle.properties' },
  { category: 'Gradle', key: 'android.nonTransitiveRClass', value: 'true', source: 'gradle.properties' },
];

export const EXACT_BLOCKERS: string[] = [
  'This container is provisioned for Node.js web apps and has no JDK 17, Gradle, or Android SDK installed.',
  'Workspace lacks .git/ repository metadata, so branch stage-0/android-ci-bootstrap cannot be verified or synced here.',
  'Gradle wrapper scripts (gradlew, gradlew.bat) and gradle/wrapper/gradle-wrapper.jar are missing.',
  'No .github/workflows/ Android CI workflow file exists in this snapshot.',
  'No unit tests exist under app/src/test/ yet.',
];

export const NEXT_TASKS: string[] = [
  'Confirm checkout of stage-0/android-ci-bootstrap in a Git-connected Android environment or GitHub Actions and inspect .github/workflows/.',
  'Add and commit gradlew, gradlew.bat, and gradle/wrapper/gradle-wrapper.jar, and verify the declared Gradle, AGP, Kotlin, Compose BOM, and compileSdk versions resolve.',
  'Add a baseline JUnit test under app/src/test/java/com/auralis/music/ and verify ./gradlew assembleDebug testDebugUnitTest passes in CI.',
];

export const ORIGINAL_FILES: SourceFileRecord[] = [
  {
    path: 'app/src/main/java/com/auralis/music/MainActivity.kt',
    kind: 'Kotlin',
    lines: 34,
    bytes: 1117,
    content: `package com.auralis.music

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(text = "AURALIS — Native Android foundation")
                    }
                }
            }
        }
    }
}`,
  },
  {
    path: 'app/build.gradle.kts',
    kind: 'Gradle Kotlin DSL',
    lines: 44,
    bytes: 1003,
    content: `plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.auralis.music"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.auralis.music"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
}`,
  },
  {
    path: 'build.gradle.kts',
    kind: 'Gradle Kotlin DSL',
    lines: 4,
    bytes: 148,
    content: `plugins {
    id("com.android.application") version "9.6.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}`,
  },
  {
    path: 'settings.gradle.kts',
    kind: 'Gradle Kotlin DSL',
    lines: 18,
    bytes: 327,
    content: `pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "AURALIS"
include(":app")`,
  },
  {
    path: 'gradle.properties',
    kind: 'Properties',
    lines: 5,
    bytes: 155,
    content: `org.gradle.jvmargs=-Xmx3g -Dfile.encoding=UTF-8
org.gradle.parallel=true
org.gradle.caching=true
android.useAndroidX=true
android.nonTransitiveRClass=true`,
  },
  {
    path: 'gradle/wrapper/gradle-wrapper.properties',
    kind: 'Properties',
    lines: 7,
    bytes: 252,
    content: `distributionBase=GRADLE_USER_HOME
distributionPath=wrapper/dists
distributionUrl=https\\://services.gradle.org/distributions/gradle-9.9.3-bin.zip
networkTimeout=10000
validateDistributionUrl=true
zipStoreBase=GRADLE_USER_HOME
zipStorePath=wrapper/dists`,
  },
  {
    path: 'app/src/main/AndroidManifest.xml',
    kind: 'XML',
    lines: 19,
    bytes: 654,
    content: `<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <application
        android:allowBackup="false"
        android:label="AURALIS"
        android:supportsRtl="true"
        android:theme="@android:style/Theme.Material.Light.NoActionBar">

        <activity
            android:name=".MainActivity"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>`,
  },
  {
    path: 'README.md',
    kind: 'Markdown',
    lines: 33,
    bytes: 1257,
    content: `# AURALIS

AURALIS is a free and open-source native Android music player.

## Project status

This repository currently contains the initial native Android project scaffold. It is a foundation for the staged engineering work; it is not yet a complete or usable music player.

## Platform and technology direction

- Native Android application
- Kotlin
- Jetpack Compose and Material 3
- Android Gradle Plugin
- AndroidX Media3 for the planned playback architecture

Web frontends, React, Vite, and WebView-based app replacements are out of scope.

## Development principles

- Keep GitHub \`main\` as the source of truth.
- Make changes in small, reviewable stages.
- Build and test before treating a feature as complete.
- Do not represent placeholder controls as working functionality.
- Respect media-provider terms, licensing, user privacy, and Android platform requirements.

## Initial setup

The initial project scaffold is intentionally minimal. The Gradle build configuration and Android entry point are present; the Gradle wrapper binaries and first verified build are still pending setup in the development environment.

## License

A project license has not yet been selected. Do not assume or apply a license until the project owner approves it.`,
  },
  {
    path: '.gitignore',
    kind: 'Git Ignore',
    lines: 20,
    bytes: 235,
    content: `# Gradle
.gradle/
**/build/

# Android Studio / IntelliJ
.idea/
*.iml
local.properties
captures/
.externalNativeBuild/
.cxx/

# Generated APKs and bundles
*.apk
*.aab

# Local signing configuration
keystore.properties
*.jks
*.keystore`,
  },
];

export function buildMarkdownReport(): string {
  const lines = [
    '# AURALIS — Stage 0: Environment Audit',
    '',
    `Repository: ${AUDIT_META.repository}`,
    `Target branch: ${AUDIT_META.targetBranch}`,
    `Application ID: ${AUDIT_META.applicationId} (${AUDIT_META.versionName})`,
    '',
    '## Checks',
    ...AUDIT_CHECKS.map(
      (check) => `- [${check.status.toUpperCase()}] ${check.area}: ${check.summary} — ${check.detail}`,
    ),
    '',
    '## Exact Blockers',
    ...EXACT_BLOCKERS.map((b, i) => `${i + 1}. ${b}`),
    '',
    '## Recommended Next Task',
    ...NEXT_TASKS.map((t, i) => `${i + 1}. ${t}`),
  ];
  return lines.join('\n');
}
