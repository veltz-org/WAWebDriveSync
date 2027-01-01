# WAWebDriveSync

**Current Version:** `v2.0.7` (build `8` — see [version.properties](version.properties))

Android-only fork of [WADriveSync](https://github.com/veltz-org/WAdrivesync) that keeps the exact same Material 3 UI, adaptive icon, appearance themes, encrypted HTML generator, SAF Google Drive sync, and Apps Script viewer — while replacing Notification Access & Accessibility scraping with a **persistent embedded WhatsApp Web engine** (`WebView` + JS observer bridge).

---

## Key Highlights

- **Exact WADriveSync UI & Icon**: Same `WADriveSyncTheme` (System, Light, Dark, Pure Black AMOLED + 6 accent colors), `AppTopBar`, borderless Material 3 layout, `GroupHistoryScreen`, `HtmlReaderScreen`, `SettingsScreen`, and adaptive app icon (`com.veltz_org.wawebdrivesync`).
- **Embedded WhatsApp Web Engine (No Notification / Accessibility Permissions)**:
  - Hosts a single persistent desktop-viewport WhatsApp Web `WebView` (`app/src/main/assets/wa_web_observer.js` + `WhatsAppWebBridge` + `WhatsAppWebParser`) inside the Android app so it stays alive while navigating between screens.
  - Captures messages from tracked groups only (with real `data-pre-plain-text` timestamps, quoted replies, reactions, polls, document filenames, edited/deleted flags, and best-effort image extraction).
  - Supports auto-visiting tracked chats with unread messages when idle (or manually via **Scan Tracked** in **Settings → WhatsApp Web & Battery**).
  - Requires **no Notification Access** and **no Accessibility Service** — eliminating Android 13–15 Restricted Settings blocks.
- **4-Step Quick Setup Wizard**:
  1. **Folder** — Pick a Google Drive backup folder using Android's native Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`, no Google Sign-In or OAuth).
  2. **WhatsApp** — Open the built-in WhatsApp Web screen and link your phone (QR or phone-number linking code).
  3. **Battery** — Allow Battery Optimization exemption for reliable background monitoring.
  4. **Script (Optional)** — Deploy [`app/src/main/assets/WADriveSync_Linker.gs`](app/src/main/assets/WADriveSync_Linker.gs) (`v1.0.169`) at [script.google.com](https://script.google.com/home/start) for instant Drive links and the PC/Safari/iPhone Web Viewer.
- **Encrypted App-Private Archive & SAF Drive Sync**: Same Android Keystore `AES/GCM/NoPadding` storage, incremental HTML generation (`index.html` + per-chat `messages.html`), media subdirectories, and WorkManager Drive mirroring.
- **In-App Auto-Updater**: Checks GitHub Releases on `veltz-org/WAWebDriveSync` with `.apk.sha256` verification. Because this repository is public, **no GitHub token is required** for auto-updates.

---

## Building from Source

### Prerequisites
- **JDK 17**
- **Android SDK** (`compileSdk = 35`, `minSdk = 26`, `targetSdk = 35`)

### Build & Test

```bash
# Run unit tests and build debug APK
./gradlew testDebugUnitTest assembleDebug --no-daemon

# Build signed release APK (with keystore env/properties)
./gradlew assembleRelease --no-daemon
```

### Versioning & CI
- `version.properties` (`VERSION_CODE` and `VERSION_NAME`) is the single source of truth for Gradle and [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml).
- The GitHub Actions workflow uses `concurrency: cancel-in-progress: true`, runs `testDebugUnitTest`, builds a signed release APK when `KEYSTORE_BASE64` + `KEYSTORE_PASSWORD` secrets are configured (falling back to debug APK otherwise), attaches `WAWebDriveSync-v<VERSION>-build<CODE>.apk` and `.sha256` as artifacts, and publishes a GitHub Release.

---

## License

Copyright 2026 veltz-org. See [LICENSE](LICENSE), [NOTICE](NOTICE), [PRIVACY.md](PRIVACY.md), and [SECURITY.md](SECURITY.md).
