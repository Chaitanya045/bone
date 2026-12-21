#!/usr/bin/env bash
# Android CI: packages and verifies ChromePublic.apk as an Obtainium-ready
# bone-arm64-v8a.apk + SHA256SUMS.txt (+ optional mapping file).
#
#   scripts/ci/package_apk.sh <dist dir>
#
# Optional release signing: if ANDROID_KEYSTORE_BASE64, ANDROID_KEYSTORE_NAME,
# and ANDROID_KEYSTORE_PASSWORD are set in the environment, re-signs the APK
# with Chromium's bundled apksigner without ever storing the keystore inside
# cached build artifacts. Otherwise preserves Chromium's deterministic default
# signature (matching v0.1.x releases for seamless Obtainium upgrades).
#
# Writes apk_name=bone-arm64-v8a.apk and sha256=<hex> to $GITHUB_OUTPUT.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
DIST="${1:?usage: $0 <dist dir>}"
PROFILE="${BONE_PROFILE:-ci-arm64}"
APK_SRC="$ROOT/chromium/src/out/$PROFILE/apks/ChromePublic.apk"
MAP_SRC="$ROOT/chromium/src/out/$PROFILE/apks/ChromePublic.apk.mapping"
ASSET_NAME="bone-arm64-v8a.apk"

[[ -f $APK_SRC ]] || { echo "missing APK: $APK_SRC" >&2; exit 1; }
mkdir -p "$DIST"
cp "$APK_SRC" "$DIST/$ASSET_NAME"
if [[ -f $MAP_SRC ]]; then
  cp "$MAP_SRC" "$DIST/ChromePublic.apk.mapping"
fi

# Locate Chromium's bundled Android build-tools (aapt2, apksigner, zipalign).
BT="$(ls -d "$ROOT/chromium/src/third_party/android_sdk/public/build-tools"/* 2>/dev/null | sort -V | tail -n 1 || true)"
JDK_BIN="$ROOT/chromium/src/third_party/jdk/current/bin"
[[ ! -d $JDK_BIN ]] || export PATH="$JDK_BIN:$PATH"

if [[ -n ${ANDROID_KEYSTORE_BASE64:-} ]]; then
  : "${ANDROID_KEYSTORE_NAME:?set ANDROID_KEYSTORE_NAME}"
  : "${ANDROID_KEYSTORE_PASSWORD:?set ANDROID_KEYSTORE_PASSWORD}"
  [[ -n $BT && -x "$BT/apksigner" ]] || { echo "apksigner not found in $BT" >&2; exit 1; }
  ks="$(mktemp "${RUNNER_TEMP:-/tmp}/bone-ks.XXXXXX.jks")"
  trap 'rm -f "$ks"' EXIT
  printf '%s' "$ANDROID_KEYSTORE_BASE64" | base64 -d > "$ks"
  "$BT/apksigner" sign \
    --ks "$ks" \
    --ks-key-alias "$ANDROID_KEYSTORE_NAME" \
    --ks-pass "pass:$ANDROID_KEYSTORE_PASSWORD" \
    --key-pass "pass:${ANDROID_KEY_PASSWORD:-$ANDROID_KEYSTORE_PASSWORD}" \
    "$DIST/$ASSET_NAME"
  echo "Re-signed $ASSET_NAME with configured release keystore"
fi

if [[ -n $BT ]]; then
  if [[ -x "$BT/aapt2" ]]; then
    badging="$("$BT/aapt2" dump badging "$DIST/$ASSET_NAME")"
    echo "$badging" | grep -E "^package:|^sdkVersion:|^native-code:" || true
    grep -q "name='org.bone.browser'" <<<"$badging" || { echo "unexpected package id" >&2; exit 1; }
    grep -q "arm64-v8a" <<<"$badging" || { echo "missing arm64-v8a ABI" >&2; exit 1; }
    if [[ -n ${BONE_VERSION_NAME:-} ]]; then
      grep -q "versionName='$BONE_VERSION_NAME'" <<<"$badging" || {
        echo "APK versionName mismatch (expected '$BONE_VERSION_NAME')" >&2
        exit 1
      }
    fi
    if [[ -n ${BONE_VERSION_CODE:-} ]]; then
      grep -q "versionCode='$BONE_VERSION_CODE'" <<<"$badging" || {
        echo "APK versionCode mismatch (expected '$BONE_VERSION_CODE')" >&2
        exit 1
      }
    fi
  fi
  if [[ -x "$BT/apksigner" ]]; then
    "$BT/apksigner" verify --print-certs "$DIST/$ASSET_NAME" | head -n 6
  fi
fi

(cd "$DIST" && sha256sum "$ASSET_NAME" > SHA256SUMS.txt)
sha="$(cut -d' ' -f1 "$DIST/SHA256SUMS.txt")"
ls -lh "$DIST/$ASSET_NAME" "$DIST/SHA256SUMS.txt"
echo "SHA-256: $sha"

if [[ -n ${GITHUB_OUTPUT:-} ]]; then
  {
    echo "apk_name=$ASSET_NAME"
    echo "sha256=$sha"
  } >> "$GITHUB_OUTPUT"
fi
