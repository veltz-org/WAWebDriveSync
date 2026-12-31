# WAWebDriveSync — Agent Rules

## GitHub sync (always)
- Remote: `origin` → https://github.com/veltz-org/WAWebDriveSync (branch `main`).
- After every completed change to this repository (once the build/tests pass), always:
  1. `git add -A`
  2. `git commit -m "<conventional-commit message describing the change>"`
  3. `git push origin main`
- Never commit `local.properties`, `build/` outputs, or APKs (already in `.gitignore`).
- If a push fails (auth, conflicts, rejected), report the error to the user instead of force-pushing.
- App version single source of truth: `version.properties` (`VERSION_CODE` and `VERSION_NAME`, used by both Gradle and `.github/workflows/build-apk.yml`). Keep it updated when cutting a new release/change and always report the current version.
