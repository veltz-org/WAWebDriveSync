# Contributing to WADriveSync

Thank you for helping improve WADriveSync!

## Core Architecture Rules

1. **Zero-OAuth SAF-Only Sync**: All Google Drive sync must use Android Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE` / `DocumentFile`). Never add Google Sign-In, OAuth client IDs, or `play-services-auth`.
2. **App-Private Encrypted Storage Only**: Never write user chat data, HTML archives, JSON state, or logs to public `Documents/` or external storage. Use `PrivateEncryptedStorage` (`noBackupFilesDir` / `filesDir` with `.nomedia`).
3. **No Personal Data / Secrets**: Never commit personal Drive folder IDs, Apps Script `/exec` URLs, OAuth tokens, real phone numbers/chat titles, or signing keystores.
4. **Single Version Source of Truth**: Bump `VERSION_CODE` and `VERSION_NAME` in `version.properties`, and keep `SCRIPT_VERSION` in `app/src/main/assets/WADriveSync_Linker.gs` and `CANONICAL_SCRIPT_VERSION` in `DriveLinkerScript.kt` synchronized.

## Local Build & Verification

Requires **JDK 17** and **Android SDK 35** (`minSdk 26`, `targetSdk 35`).

```powershell
# Windows (PowerShell): full unit test suite, debug APK assembly, and Android lint
.\gradlew.bat testDebugUnitTest assembleDebug lintDebug --no-daemon
```

```bash
# Linux / macOS
./gradlew testDebugUnitTest assembleDebug lintDebug --no-daemon
```

## Pull Request Checklist

- Ensure all new and existing unit tests pass without skipped assertions.
- Verify no plaintext PII or secrets exist in your diff (`git diff`).
- Keep changes focused, clean, and well-tested.
