# Decision: Obtainium-Native Bone Versioning

## Context
Previously Bone shipped Chromium's own `android:versionName` (`160.0.8195.60`) and `android:versionCode` (`819506004`), while GitHub releases used SemVer tags (`v0.3.1`) and a rolling `nightly` tag. That forced `"versionDetection": false` hacks in Obtainium links and showed Chromium's version in Android App Info, Obtainium, and Bone Settings.

## Decision
1. **Bone owns `BONE_VERSION` (`X.Y.Z`)** and passes `bone_version_name` / `bone_version_code` GN args to `chrome_public_apk` in `chrome/android/BUILD.gn`, keeping `chrome/VERSION` untouched so web `User-Agent` and `chrome://version` remain real Chromium.
2. **Monotonic `versionCode` (`scripts/version.py`):**
   - `base = 1_000_000_000 + major * 10_000_000 + minor * 100_000 + patch * 1_000`
   - Stable `vX.Y.Z`: `versionName = X.Y.Z`, `versionCode = base + 999`
   - Nightly `vX.Y.Z-nightlyN`: `versionName = X.Y.Z-nightlyN`, `versionCode = base + N` (`1..998`)
   - Starts above legacy `819506004` (`v0.3.1`) so Android upgrades seamlessly; fits under `INT32_MAX` through `v99.99.99`.
3. **No dot in `-nightlyN` (verified in Obtainium's `lib/services/version_service.dart`):**
   - Obtainium's `_strictStandardVersionRegExes` matches `[0-9]+\.[0-9]+\.[0-9]+-nightly[0-9]+` (no dot before `N`), allowing native `versionDetection: true` and native switching between Stable and Nightly purely via Obtainium's **Include prereleases** toggle.
4. **In-app display:** `BoneSettings.versionLabel()` displays `Bone <versionName> · Chromium <VersionInfo.getProductVersion()>`.
