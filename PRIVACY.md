# WADriveSync Privacy Policy

**Last Updated:** December 6, 2026

**WADriveSync** is an open-source, local-only Android application licensed under the Apache License 2.0. It is designed to archive selected WhatsApp and WhatsApp Business chats on your own device and sync them directly to a Google Drive folder you choose.

## 1. Local-Only Operation & Zero Data Collection

- **No Third-Party Servers:** WADriveSync does **not** operate any developer-hosted backend servers, cloud databases, or relay services.
- **No Telemetry or Tracking:** WADriveSync contains **no** analytics SDKs, crash-reporting trackers, advertising libraries, or behavioral telemetry.
- **No Data Collection or Sharing:** We do not collect, transmit, store, sell, rent, or share any of your messages, contacts, media, or settings.

## 2. How Permissions & Data Are Used On-Device

- **Notification Access & Optional Accessibility Service:** Used strictly locally on your Android device to capture messages from the specific WhatsApp chats or groups you explicitly add to your tracked list. Unselected chats are ignored.
- **Storage Access Framework (SAF) Google Drive Sync:** WADriveSync uses Android's native Storage Access Framework folder picker (`ACTION_OPEN_DOCUMENT_TREE`) to write generated HTML archives (`index.html`, `messages.html`) and media files directly into the Google Drive folder you select. Core syncing does not use Google Sign-In.
- **Encrypted App-Private Storage:** Stores your cached HTML archive, media copies, and app state inside app-private storage (`AES/GCM/NoPadding` backed by Android Keystore with `.nomedia` isolation). Nothing is written to public `Documents/` storage.
- **Optional Contacts Permission:** Used locally to resolve names on shared WhatsApp contact cards. Contact data never leaves your device except inside the archive files you control.
- **Optional Google Apps Script Web Viewer (`WADriveSync_Linker.gs`):** If you choose to deploy the companion script, it runs exclusively inside your own Google account against your own Drive folder.
- **Optional GitHub Release Updates:** When checking for updates, the app queries GitHub Releases over HTTPS (`api.github.com`) for the latest APK and `.sha256` metadata. If you optionally configure a read-only GitHub Access Token for private-repo updates, it is stored locally on your device and only sent to `api.github.com`. No chat data or personal information is included in update checks.
- **Local Diagnostics:** Diagnostic logs are stored locally on your device with sensitive content redacted and are only shared if you manually export or copy them.

## 3. Data Control & Deletion

Because all data lives exclusively on your device and in your own Google Drive folder, you retain full control at all times:
- Delete individual messages, clear chat history, or remove tracked groups inside WADriveSync.
- Delete the synced archive folder directly in Google Drive or uninstall the app to remove local app data.

## 4. Questions

For privacy questions or concerns, please open an issue at https://github.com/veltz-org/WAdrivesync.
