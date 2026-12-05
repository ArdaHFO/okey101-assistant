# Development

[English README](../README.md) · [Türkçe README](../README.tr.md)

## Toolchain

| Setting | Checked-in value |
| --- | --- |
| Application ID | `com.okey101.assistant` |
| Version | `1.1.11` / version code `13` |
| Minimum Android | API 26 / Android 8.0 |
| Compile / target SDK | 35 / 35 |
| Build Tools | 35.0.0 |
| Java / Kotlin JVM target | 17 |
| Gradle wrapper | 8.11.1 |
| Android Gradle Plugin | 8.7.3 |
| Kotlin | 1.9.24 |

Install the SDK through Android Studio or Android command-line tools. Keep its machine-specific path in the ignored `local.properties`. The initial Gradle sync downloads dependencies from Google's Maven repository, Maven Central and the Gradle Plugin Portal.

## Build and checks

From the repository root on Windows:

```powershell
.\gradlew.bat assembleDebug
.\gradlew.bat test
.\gradlew.bat testReleaseUnitTest lintRelease assembleRelease
```

On macOS or Linux, replace `.\gradlew.bat` with `./gradlew`. The debug APK is under `app/build/outputs/apk/debug/`. The release configuration has no `signingConfig`, so `assembleRelease` alone does not produce an installable signed release. Configure signing locally or use Android Studio's signed APK flow. Do not commit the keystore or its passwords. Use the same key when updating an installed app.

The JVM tests cover rule handling, partitioning and opening plans, local move choices, turn tracking, pixel recognition, overlay placement, profile paths and AI parsing/HTTP behavior. The HTTP tests use a loopback test server. Image tests use synthetic pixel data or fake OCR where Android recognition is unavailable. These tests do not establish device OCR accuracy, screen-capture permissions, overlay behavior or timing in a real game. Check those separately on the intended device and layout.

The in-app **Bağlantıyı test et** control is a separate, live provider request. A successful JVM test does not confirm a provider key, model or endpoint.

## Source map

The main Kotlin code is under `app/src/main/java/com/okey101/assistant/`.

| Path | Responsibility |
| --- | --- |
| `MainActivity.kt` | Permissions, monitoring controls, profile/rule selection and AI settings |
| `engine/` | Tile and joker rules, group search, opening plans, local moves and turn tracking |
| `vision/` | Rack and tile detection, number/color recognition, templates and ML Kit adapter |
| `capture/AssistantService.kt` | MediaProjection frames, latest-frame analysis, tracked state and AI scheduling |
| `overlay/` | Floating bubble, move panel, tile markers and placement |
| `calibration/` | Setup frame, region selection and explicit tile-label confirmation |
| `model/` | Profile serialization, template storage and file handling |
| `ai/` | Provider requests, response checks, connection settings and encrypted API-key storage |

Unit tests mirror these packages under `app/src/test/java/`. The manifest declares screen-overlay, media-projection foreground-service, notification and network permissions. There is no accessibility service that executes game moves.

## Data flow

Screen capture feeds the on-device recognizer and local engine. The overlay displays the resulting action and markers. When its own overlay overlaps a region being read, the service can hide it briefly to capture a clean frame. A saved profile is rejected when its recorded dimensions differ from the captured screen.

Profiles contain regions, rule choices, a turn-indicator reference and filenames of confirmed tile templates. They live under the app's private `files/profiles/` directory. Calibration frames remain in the setup session's memory. AI settings use private preferences, with the key encrypted through Android Keystore.

There is no independent AI enable flag. A nonempty saved key allows automatic strategy requests and AI-assisted setup, while the second reading is user-triggered. See the README's data-sharing table before testing those paths. The local move remains authoritative when an AI response disagrees.

## Dependencies

Runtime dependencies are AndroidX Core KTX 1.13.1, AppCompat 1.7.0, Material Components 1.12.0, Kotlin Coroutines 1.8.1 and bundled ML Kit Text Recognition 16.0.1. JVM tests use JUnit 4.13.2 and `org.json` 20240303. See [the version catalog](../gradle/libs.versions.toml) and [app build configuration](../app/build.gradle.kts).

The repository does not currently contain a project-level license. Keep upstream Gradle wrapper notices and each dependency's license terms when redistributing a build.
