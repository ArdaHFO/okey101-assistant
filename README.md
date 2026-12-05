Okey 101 Assistant reads the tiles on your Android screen and shows a suggested move over the game.

<h1 align="center">Okey 101 Assistant</h1>

<p align="center">
  <strong>English</strong> · <a href="README.tr.md">Türkçe</a><br />
  <a href="#build-and-install">Build and install</a> ·
  <a href="#set-up-a-game">Set up a game</a> ·
  <a href="docs/DEVELOPMENT.md">Development</a> ·
  <a href="https://github.com/ArdaHFO/okey101-assistant/issues">Report an issue</a>
</p>

The app uses screen capture, a floating panel and a local Okey 101 engine. You make the moves yourself. The interface is in Turkish, and the current source version is **1.1.11** for **Android 8.0 or later**. No API key is needed for local tile reading and move suggestions.

**Download the current APK:** [Okey101Asistan-1.1.11.apk](https://github.com/ArdaHFO/okey101-assistant/releases/download/v1.1.11/Okey101Asistan-1.1.11.apk) · [Release notes](https://github.com/ArdaHFO/okey101-assistant/releases/tag/v1.1.11)

This APK is signed with an Android debug certificate and is intended for testing. To update an existing installation, its signing certificate must match.

## Preview

<p align="center">
  <img src="docs/images/stacked-opening.png" width="900" alt="Synthetic two-row Okey board with a 101 opening suggestion and numbered group markers" />
</p>

Synthetic two-row Okey board shown in the 1.1.11 test report (5 December 2026). This is a test fixture, not a live game.

## What it does

- Reads a calibrated one-row or two-row rack using number recognition, color analysis, confirmed tile templates and bundled ML Kit OCR.
- Suggests drawing from the pile, taking the visible discard, opening with 101 points, placing groups or discarding a tile.
- Shows one instruction on your turn, with boxes around relevant tiles and numbered markers for groups to place.
- Tracks changes in the hand, the visible discard and an optional turn indicator to confirm actions. You can scan one frame, pause tracking or correct the opened-hand state with **Açtım**.
- Saves separate game profiles with screen regions, confirmed templates and rule settings.

Under **Oyun profilleri ve kurallar**, you can change whether 12–13–1 is a valid run and allow 0–3 jokers per group. The defaults are no wraparound and at most one joker. Opening requires 101 points, all-joker groups are disallowed, and a joker contributes the value it represents. The indicator's next value determines the okey tile, with 13 wrapping to 1. The false joker represents that concrete tile.

## Build and install

Use **JDK 17**, **Android SDK Platform 35** and **Build Tools 35.0.0**. Open the project in Android Studio and let it configure the SDK, or set your SDK path in an untracked `local.properties` file. The repository includes the Gradle wrapper.

```powershell
git clone https://github.com/ArdaHFO/okey101-assistant.git
cd okey101-assistant
.\gradlew.bat assembleDebug
```

On macOS or Linux, use `./gradlew assembleDebug` instead. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Copy it to your phone and follow Android's installation prompts, or install it on a connected device with USB debugging enabled:

```powershell
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Updating an existing installation requires a matching signing key. The checked-in release configuration does not include a signing key. See the [development guide](docs/DEVELOPMENT.md) for release builds and checks.

## Set up a game

1. Open the app and tap **Üstte gösterme izni ver** to allow the floating panel. Tap **İzlemeyi başlat** and approve Android's screen capture prompt.
2. Return to the game, tap the **101** bubble, then **Oyun kurulumu**. When the setup frame is ready, use **Kurulum karesini aç**, or return to the app and tap **Kuruluma devam et**.
3. Check that the selected rack includes empty spaces where new tiles can appear. Use **Taşları Algıla**, then confirm or correct individual tile labels. Only labels you explicitly confirm become recognition templates.
4. Select the indicator region and, if visible, the top discarded tile and your turn indicator. Capture the turn indicator while it is your turn. Save with **Profili kaydet**.
5. Follow the panel's instruction and tile markers. **Ayarlar ve ayrıntılar** contains the single-frame scan, tracking pause and **Açtım** controls. Stop the service when you finish.

A turn indicator lets the app recognize your turn before you draw. Without one, it relies on confirmed hand changes. Recalibrate when the game's layout, orientation or captured screen size changes. Leave the API key blank if you want to use only local analysis.

## Optional AI and data sharing

In **AI ayarları**, you can save your own API key, model name and an OpenAI-compatible base URL. The source defaults are `https://api.openai.com/v1` and `gpt-6-luna`. These are configurable values in the app, not a guarantee that your provider or account offers that model.

**Saving a key enables automatic strategy requests during analysis and can enable AI region suggestions during setup.** There is no separate AI on/off switch. Clear the key and save to disable subsequent AI requests.

| Feature | What is sent to the configured provider |
| --- | --- |
| Strategy explanation | Recognized hand tiles, joker, opening and turn state, visible discard/history, rule settings and local analysis. Requests follow state changes with an 8-second cooldown. |
| Automatic setup / **✨ AI** region finder | A resized **full captured screen**, which may include content outside the rack. Automatic setup can send it when a rack is found and a key is saved. |
| **AI ile doğrula** | An image cropped to the rack for a second reading, with a 30-second cooldown. Differences are shown without overwriting the local reading. |
| **Bağlantıyı test et** | A short text request using the entered key, model and URL. This is a real provider request, even before you save the settings. |

The local engine keeps control of the main move instruction. An AI explanation is shown only when its proposed action agrees with the local move. Provider requests need internet access and may incur charges.

The key is encrypted with an Android Keystore key before storage. Profiles and confirmed tile-image templates are stored in the app's private files. The full setup frame is held in memory during setup. Screen capture requires your approval, and monitoring runs as a foreground service with an Android notification. Optional AI uploads are separate from that local processing.

## Current limits

- Recognition depends on calibration, tile artwork, size, colors and unobstructed frames. Animations, unreadable tiles or missed state changes can delay or invalidate a suggestion. Review the recognized hand before acting.
- Profiles are not a list of verified compatible games. Universal game support and a fixed response time such as 250 ms are not guaranteed.
- The app does not read all open groups on the table, suggest adding tiles to opponents' groups, or model opponents' hidden hands. Its suggestions use the hand and visible state it can read.
- It shows advice and markers without tapping, dragging or playing on your behalf. Check the rules of the game you use it with. The app itself warns that assistants may lead to account restrictions in online games.

## Development and credits

The [development guide](docs/DEVELOPMENT.md) covers the source layout, test commands and signing setup. Recognition issues are easier to investigate with the Android version, screen dimensions and a cropped example with personal information removed.

The app uses Kotlin, AndroidX, Material Components, Kotlin Coroutines and Google's bundled ML Kit Text Recognition. Tests use JUnit and `org.json`. Versions are recorded in [the version catalog](gradle/libs.versions.toml) and [the app build file](app/build.gradle.kts). The Gradle wrapper retains its upstream notices.

This repository currently has no project-level `LICENSE` file. Third-party dependencies retain their own licenses.
