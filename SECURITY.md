# Security Policy

## Supported Versions

Security fixes are delivered on the latest release built from the `main` branch of `veltz-org/WAdrivesync`. Users should update to the latest APK release from GitHub Releases and keep their optional Google Apps Script copy (`WADriveSync_Linker.gs`) aligned with the app version.

## Reporting a Vulnerability

If you discover a security vulnerability in WADriveSync, the companion HTML viewer, or `WADriveSync_Linker.gs`:

1. **Do not** post active exploit details or sensitive personal data in public issues.
2. Report the issue privately via **GitHub Security Advisories** on the repository (`https://github.com/veltz-org/WAdrivesync/security/advisories/new`).
3. If private advisories are unavailable, open a minimal issue on `https://github.com/veltz-org/WAdrivesync/issues` without including sensitive data or exploit payloads.

Include:
- Affected WADriveSync version (`version.properties` / Settings -> About & Updates).
- Clear reproduction steps and affected component (Android app, HTML viewer, or Apps Script).
- Potential impact and any suggested remediation.

## Security Architecture & Protections

WADriveSync is designed as a local-first Android utility with minimal attack surface:

- **Native Storage Access Framework (SAF):** Google Drive folder syncing uses Android's native `ACTION_OPEN_DOCUMENT_TREE` picker. Core syncing does not use Google Sign-In or developer-hosted OAuth servers.
- **Android Keystore AES-GCM Private Storage:** Cached HTML archives, state JSON files, logs, and thumbnail caches are stored inside app-private directories (`noBackupFilesDir` / `filesDir`), encrypted at rest with Android Keystore `AES/GCM/NoPadding` and isolated from gallery scanners via `.nomedia`. Nothing is written to public `Documents/` storage, and `android:allowBackup` is disabled.
- **Verified APK Updates (SHA-256):** Release builds publish a matching `.sha256` digest asset and verify keystore signing + SHA-256 digests before prompting installation.
- **No Third-Party Backend:** The app does not send chat messages, media, or credentials to any developer-operated server.
- **HTML, CSS & XSS Sanitization:** All message content, sender names, archive titles, attributes, and inline JSON payloads in `index.html`, `messages.html`, and `WADriveSync_Linker.gs` are escaped before rendering. Custom theme colors are strictly validated against `#RRGGBB` before being written into `<style>` blocks.
- **Path & URI Hardening:** Folder names, attachment relative paths, and Google Drive file IDs are sanitized to reject path traversal (`..`), control characters, and malformed identifiers before local or SAF file operations.
- **Redacted Local Diagnostics:** Diagnostic logs stay on-device and redact sensitive message content and personal identifiers before being written.
- **Least-Privilege Permissions:** Permissions are limited to what is required for notification/accessibility capture, local/SAF storage, optional contact card name enrichment, and in-app GitHub release updates.
