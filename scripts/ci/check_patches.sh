#!/usr/bin/env bash
# Checks that every hook patch in patches/ applies cleanly to a Chromium
# revision, without a Chromium checkout: only the patched files are fetched
# from chromium.googlesource.com.
#
#   scripts/ci/check_patches.sh               # the pin (CHROMIUM_VERSION)
#   scripts/ci/check_patches.sh 159.0.8154.80 # a release tag
#   scripts/ci/check_patches.sh <40-hex-sha>  # a commit hash
#   scripts/ci/check_patches.sh refs/branch-heads/8154
#
# One line per patch: ok, CONFLICT (with git's reason), MISSING (the upstream
# file doesn't exist at that revision) or FETCH FAILED. Exits 0 if every
# patch is ok, 1 if not, 2 if the revision doesn't exist (no such tag, maybe
# not yet), 3 if googlesource couldn't be reached (try again).
#
# Files at a commit never change, so with BONE_CHROMIUM_FILE_CACHE set they
# are kept there and only new ones are fetched, with backoff on 429s/5xx.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
GITILES="https://chromium.googlesource.com/chromium/src"

is_release_version() { [[ $1 =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]]; }
is_commit() { [[ $1 =~ ^[0-9a-f]{40}$ ]]; }

resolve_commit() {
  local ref=$1 out http json
  if is_commit "$ref"; then
    echo "$ref"
    return 0
  fi
  if is_release_version "$ref"; then
    ref="refs/tags/$ref"
  elif [[ $ref == branch-heads/* || $ref == tags/* ]]; then
    ref="refs/$ref"
  fi
  out="$(mktemp)"
  http="$(curl -sSL --connect-timeout 30 --retry 6 --retry-delay 10 --retry-max-time 180 --retry-all-errors \
    -o "$out" -w '%{http_code}' "$GITILES/+/$ref?format=JSON")" || http=000
  json="$(cat "$out")"
  rm -f "$out"
  case $http in
    200) ;;
    404) return 1 ;;
    *) return 2 ;;
  esac
  json="$(sed -n 's/^  "commit": "\([0-9a-f]\{40\}\)".*/\1/p' <<<"$json" | head -n 1)"
  [[ -n $json ]] || return 1
  echo "$json"
}

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

TARGET="${1:-$(tr -d '[:space:]' < "$ROOT/CHROMIUM_VERSION")}"
rc=0
COMMIT="$(resolve_commit "$TARGET")" || rc=$?
if [[ $rc == 1 ]]; then
  echo "no Chromium revision '$TARGET'" >&2
  exit 2
elif [[ $rc != 0 ]] || ! is_commit "$COMMIT"; then
  echo "cannot reach chromium.googlesource.com to resolve '$TARGET'" >&2
  exit 3
fi
echo "Checking patches against Chromium $TARGET ($COMMIT)"

CACHE="${BONE_CHROMIUM_FILE_CACHE:+$BONE_CHROMIUM_FILE_CACHE/$COMMIT}"

# fetch <file>: puts the revision's <file> at ./<file>.
# Returns 1 if missing (404), 2 if it couldn't be fetched.
fetch() {
  if [[ -n $CACHE && -f $CACHE/$1 ]]; then
    cp "$CACHE/$1" "$1"
    return 0
  fi
  local http
  http="$(curl -sSL --connect-timeout 30 --retry 6 --retry-delay 10 --retry-max-time 180 --retry-all-errors \
    -o "$1.b64" -w '%{http_code}' \
    "$GITILES/+/$COMMIT/$1?format=TEXT")" || return 2
  [[ $http == 404 ]] && return 1
  [[ $http == 200 ]] || return 2
  base64 -d < "$1.b64" > "$1" || return 2
  rm -f "$1.b64"
  if [[ -n $CACHE ]]; then
    mkdir -p "$(dirname "$CACHE/$1")"
    cp "$1" "$CACHE/$1.tmp.$$" && mv "$CACHE/$1.tmp.$$" "$CACHE/$1" || true
  fi
  return 0
}

cd "$WORK"
git init -q
status=0
while IFS= read -r patch; do
  [[ -n $patch ]] || continue
  rel="${patch#"$ROOT/patches/"}"
  file="${rel%.patch}"
  mkdir -p "$(dirname "$file")"
  rc=0
  fetch "$file" || rc=$?
  if [[ $rc == 1 ]]; then
    echo "MISSING       $file"
    status=1
    continue
  elif [[ $rc != 0 ]]; then
    echo "FETCH FAILED  $file"
    status=1
    continue
  fi
  if git apply --check "$patch" 2>/dev/null; then
    echo "ok            $file"
  elif git apply -C1 --check "$patch" 2>/dev/null; then
    echo "ok (-C1)      $file"
  else
    echo "CONFLICT      $file"
    git apply -C1 --check "$patch" || true
    status=1
  fi
done < <(find "$ROOT/patches" -name '*.patch' -type f | LC_ALL=C sort)
exit "$status"
