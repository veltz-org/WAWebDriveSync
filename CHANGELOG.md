# Changelog

All notable changes to **WADriveSync** are documented in this file.
Version numbers and build codes are sourced from [`version.properties`](version.properties).

---

## [1.0.137] — 2026-12-06 (Build 137)

### Group Editor, Real-Time Sync Progress, Speed & GAS v1.0.137 Update Enforcement
- **1-Tap Reset Nickname / Reset to Actual Name:** Added a trailing reset icon and a dedicated 1-tap **Reset Nickname to Actual Name** button in both the Edit Group settings sheet and Add Group sheet (`MainScreen.kt`) so custom display names can be cleared back to the exact WhatsApp group title without resetting Drive link, Incognito, filters, or group color.
- **Real-Time Per-Group & Overall Sync Progress Bars:** Added weighted `GroupSyncProgress` tracking in `SyncProgressState`, atomic concurrent progress updates in `WADriveSyncRepository`, and fine-grained per-phase / per-media-file progress emission in `FolderSyncManager` (`Opening Drive folder`, `Scanning media`, `Uploading media i/N`, `Uploading messages.html`, `Resolving Drive links`, `Updating index.html`). Rendered smooth animated determinate progress bars with live percentages on **every active group card**, the **main screen status card**, and the **Settings Drive & Sync card**.
- **Faster SAF Sync & Faster HTML / GAS Loading:**
  - `FolderSyncManager`: Added 90s in-memory SAF directory writability caching, 10-minute TTL unique-directory verification across incremental syncs, one-shot root group folder pre-indexing for multi-group syncs, 128 KB SAF write buffers, and up to 3x parallel media uploads per category.
  - `WADriveSync_Linker.gs` & `HtmlGenerator`: Added `preconnect`/`dns-prefetch` hints for `lh3.googleusercontent.com` and `drive.google.com`, memoized `getWebAppBaseUrl_()`, increased hot server cache (`60s`) and client view cache (`120s` / `10s` index), and added hover (`pointerenter`) + staggered idle pre-warming of the top 3 recent chats for near-instant view switching.
- **Forced Google Apps Script `v1.0.137` Parity & Guided Updater:** Bumped `SCRIPT_VERSION`, `CANONICAL_SCRIPT_VERSION`, and `MIN_COMPAT_SCRIPT_VERSION` in lockstep to `1.0.137` (with cache-busted `wa_view_v15:` / `wa_view_hot_v16:`) so older GAS deployments (e.g., `v1.0.117`, `v1.0.136`) are immediately flagged as `OUTDATED` instead of silently passing as compatible. Added an auto-expanding **Update Script → v1.0.137** card in `AppsScriptSetupSection` with 1-tap **Copy v1.0.137 & Open Editor**, Manage Deployments instructions that preserve the existing `/exec` URL, and **Verify v1.0.137 Deployed**.

---

## [1.0.136] — 2026-12-06 (Build 136)

### Theme Customization, Auto-Save & GAS Viewer Sync
- Added flexible hex color normalization (`#RRGGBB`, `RRGGBB`, `#RGB`, `RGB`, `#AARRGGBB`, upper/lowercase, zero false format rejections) and a live Hex input field alongside the HSV Color Wheel + sliders in **Settings → Appearance** (including custom per-group hex input).
- Made every color wheel drag, slider tweak, hex entry, swatch tap, and theme toggle **auto-save immediately** with zero lost edits on exit and removed the `"Blocked (Low Contrast)"` lockout (replaced with a non-blocking contrast hint and 1-tap **Auto-Fix Contrast** helper while keeping text auto-readable).
- Hardened `WADriveSync_Linker.gs` (`v1.0.136`, cache-busted `wa_view_v14:` / `wa_view_hot_v15:`) with explicit GAS iframe viewport rules (`top/right/bottom/left`, `min-height: 100vh`, `.index-view-shell`/`.chat-view-shell` flex constraints), safe `</style` escaping, and blank-root auto-recovery so custom themes and cards render reliably in desktop browsers, iPhone Safari, and GAS `/exec`.
- Added automatic missing-file regeneration in `HtmlReaderScreen` alongside encrypted app-private storage (`filesDir/WADriveSync`).

### Live WhatsApp Detection, Ordering, Album & Drive Folder Fixes
- **Inline Date-Divider Leak & Misdated Duplicate Fix:** `WhatsAppAccessibilityService` now detects and strips inline date-divider headers (`Thursday`, `Yesterday`, `Today`, Hebrew days, full dates, `:id/conversation_row_date_divider`) embedded inside a day's first message bubble and marks past-section rows cleanly; `MessageAnomalyReconciler` automatically strips existing leaked weekday prefixes (`"Thursday\n..."` / `"Thursday ..."`) and removes resulting misdated duplicates.
- **4-Photo / >4-Photo HD Album Capture Fix:** Prevented `FILE_SIZE_REGEX` download pills (e.g. `"4.2 MB"`) on HD photo/video/album bubbles from misclassifying albums as Documents; stripped `"HD"`/`"SD"`/`"Download"` overlays and expanded album grid tile detection (`media_grid`, `thumb_image`, `image_holder`).
- **Deleted-Message Isolation & URL Recovery Fix:** Prevented ambiguous multi-message notification deletion fallbacks from falsely flagging adjacent live messages as Deleted, and added explicit URL-intersection matching to `resolveFalselyDeletedRecoveryTimestamp` so live URL messages recover cleanly.
- **Quoted Sticker Attribution Fix:** Preserved outer `name_in_group` sender nodes nested inside sticker quote containers and prioritized stored-message sender lookup before inheriting the previous speaker when a profile avatar or reply quote is present.
- **Duplicate `Images`/`Documents` Drive Subfolder Fix:** Hardened `FolderSyncManager.resolveOrCreateSafSubdir()` to never create a folder on transient `null` SAF query failures, collect/merge all normalized duplicates (exact + case/spacing variants), and re-check SAF visibility before directory creation.

---

## [1.0.135] — 2026-12-06 (Build 135)

### Critical Encrypted Storage & HTML Generation Fix
- Fixed Android Keystore `AES/GCM/NoPadding` encryption in `PrivateEncryptedStorage.encryptBytes()`: removed caller-provided `GCMParameterSpec` on `ENCRYPT_MODE` so Keystore (`setRandomizedEncryptionRequired(true)`) generates a fresh 12-byte IV (`cipher.iv`), resolving `InvalidAlgorithmParameterException` that silently blocked writing `index.html`, `<Group>/messages.html`, `wadrivesync_state.json`, `tracked_groups.json`, and `pending_events.jsonl` on physical Android devices.
- Hardened `PrivateEncryptedStorage.migrateLegacyAndSweepPublicStorage()` to track per-file migration failures and only delete legacy public `/sdcard/Documents/WADriveSync/` after zero-error verification; added legacy `filesDir/wadrivesync_state.json` fallback loading and a one-time `v135` recovery pass that regenerates local encrypted HTML and heals missing Drive `index.html`/`messages.html` files.
- Hardened `HtmlReaderScreen` to never fall back to raw `webView.loadUrl(fileUrl)` on encrypted/missing files, pass `loadTracker` consistently, and generate missing group `messages.html` on demand when tapped from `index.html`.
- Wrapped `encryptSecretString` safely in `WADriveSyncRepository.setGithubToken()` and `setWebAppUrl()`.

### Spec Audit Fixes
- Wired `repository.syncProgress` into `MainViewModel.mainUiState` so live per-group progress bars and the top sync banner render during active scans and uploads.
- Added structured Community/Announcement separator matching (`•`, `·`, `|`, `—`, `–`) to `NotificationParser.TrackedGroupIndex.match()` so `WhatsAppNotificationListener` never pre-drops Community notifications.
- Fixed preference key typo (`"tracked_groups"` → `"tracked_groups_json"`) in `KeepAliveForegroundService.shouldRunMonitoringService()` and updated stale KDoc comments in `KeepAliveForegroundService` and `ServiceWatchdogWorker`.
- Persisted `obfuscateFolderName`, `mentionAlertEnabled`, `initialHistoryScannedAtMs`, and `CapturedMessage.mentions` in `WADriveSyncRepository` state and `FullBackupManager`.
- Added bounded, interruptible initial history scroll-back (`performBoundedInitialHistoryScan`) in `WhatsAppAccessibilityService` when a newly tracked group is first opened.
- Updated remaining Settings local archive label from `Documents/WADriveSync/` to `App-Private Encrypted Storage`, and bumped `WADriveSync_Linker.gs` to `1.0.135`.

---

## [1.0.134] — 2026-12-06 (Build 134)

### Security & Storage
- Added `PrivateEncryptedStorage` using hardware-backed Android Keystore (`AES/GCM/NoPadding`) inside app-private storage (`filesDir/WADriveSync` and `noBackupFilesDir/WADriveSyncSecure`) with `.nomedia` isolation and one-time startup migration away from legacy public `Documents/WADriveSync/`.
- Added `.sha256` checksum generation and release-certificate verification to CI (`.github/workflows/build-apk.yml`) and APK SHA-256 verification to `AppUpdater` before launching the package installer.
- Added optional Drive folder name obfuscation (`vault_<hash>`) for Incognito chats.

### Reliability & Capture
- Added `MessageAnomalyReconciler` to detect and repair reply-teaser ghost lines, timestamp collisions/chronological inversions, missing `@mention` metadata, incomplete albums, and empty poll shells.
- Hardened 24/7 background recovery via `KeepAliveForegroundService`, 15-minute `ServiceWatchdogWorker`, `BootCompletedReceiver`, and screen/unlock/Doze wake catch-up (`resumePendingWorkAfterWake`), plus `@mention` priority notifications.
- Added Android notification channel mute guidance for silencing WhatsApp alerts without breaking Notification Listener capture.

### Filters, UI & Theme
- Added **WhatsApp** accent preset (`AppAccentPreset.WHATSAPP`) in `Models.kt`, `Theme.kt`, and **Settings → Appearance**.
- Upgraded per-group content filters with 1-tap presets (**Everything**, **Study Mode**, **Docs & Links Only**), media-type toggles, keyword/sender blocklists, `@mention` alerts, and **Run Retroactive Cleanup Now**.
- Added drag-to-reorder handles on tracked group cards and real-time per-group sync progress indicators.
- Removed unused `GoogleAppsScriptProvisioner.kt` and updated `WADriveSync_Linker.gs` (`SCRIPT_VERSION = 1.0.134`) + `DriveLinkerScript.kt`.
- Added `CONTRIBUTING.md`, `NOTICE`, and `.github/ISSUE_TEMPLATE/` templates.

---

## [1.0.133] — 2026-12-02 (Build 133)

- Fixed GitHub access token normalization and persistence in **Settings → About & Updates**.
- Simplified main screen and group menu UI, marked incognito groups clearly in generated HTML, and fixed Drive media links and sticker handling.

---

## [1.0.132] — 2026-12-01 (Build 132)

- Fixed iPhone Web Viewer header layout and clear (`X`) button alignment.
- Improved sticker handling, Drive verification compatibility, and Google Apps Script viewer speed.

---

## [1.0.131] — 2026-12-01 (Build 131)

- Stopped writing plain-text `.gs` script files into Google Drive, cleaned up legacy `.gs` files in Drive, and fixed SAF cache retention.

---

## [1.0.130] — 2026-12-01 (Build 130)

- Consolidated duplicate UI actions and card outlines, unified setup/settings tabs, and aligned documentation.

---

## [1.0.126] — 2026-12-01 (Build 126)

- Added Apache 2.0 `LICENSE`, `SECURITY.md`, `PRIVACY.md`, and in-app license and AI attribution notices.
