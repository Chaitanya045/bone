#!/usr/bin/env bash
# Publish an Obtainium-compatible GitHub Release for Bone.
# Usage: scripts/release.sh <tag> <apk-path> [notes-file]
# Example: scripts/release.sh v0.1.0 out/bone-rel-arm64.apk
set -euo pipefail

if [ "$#" -lt 2 ]; then
  echo "Usage: $0 <vX.Y.Z> <path-to-arm64-apk> [notes-file]" >&2
  exit 1
fi

TAG="$1"
APK_SRC="$2"
NOTES_FILE="${3:-}"
CHROMIUM_VER="$(tr -d '[:space:]' < "$(dirname "$0")/../CHROMIUM_VERSION")"

if [[ ! "$TAG" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "Error: tag '$TAG' must match SemVer vX.Y.Z for clean Obtainium tracking." >&2
  exit 1
fi
if [ ! -f "$APK_SRC" ]; then
  echo "Error: APK not found at $APK_SRC" >&2
  exit 1
fi

STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT

ASSET_NAME="bone-arm64-v8a.apk"
cp "$APK_SRC" "$STAGE/$ASSET_NAME"
(cd "$STAGE" && sha256sum "$ASSET_NAME" > SHA256SUMS.txt)

ARGS=(release create "$TAG" "$STAGE/$ASSET_NAME" "$STAGE/SHA256SUMS.txt" --title "Bone $TAG (Chromium $CHROMIUM_VER)")
if [ -n "$NOTES_FILE" ]; then
  ARGS+=(--notes-file "$NOTES_FILE")
else
  ARGS+=(--generate-notes)
fi

gh "${ARGS[@]}"

# Clean up any superseded prereleases for this exact stable version (e.g. v0.3.2-nightly*).
for pre in $(gh release list --limit 30 --json tagName,isPrerelease --jq ".[] | select(.isPrerelease and (.tagName | startswith(\"${TAG}-nightly\"))) | .tagName" 2>/dev/null || true); do
  echo "Cleaning up superseded nightly prerelease: $pre"
  gh release delete "$pre" --yes --cleanup-tag || true
done
