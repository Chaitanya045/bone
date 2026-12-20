#!/usr/bin/env bash
# Android CI: packs and unpacks build state between chained workflow slices
# using GNU POSIX tar (preserving nanosecond mtimes for siso) + zstd.
#
#   scripts/ci/archive.sh pack-source <file.tar.zst>
#   scripts/ci/archive.sh pack-out <file.tar.zst>
#   scripts/ci/archive.sh unpack <file.tar.zst>    (deletes the archive)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
MODE="${1:-}"
FILE="${2:-}"
PROFILE="${BONE_PROFILE:-ci-arm64}"
[[ -n $FILE ]] || { echo "usage: $0 pack-source|pack-out|unpack <file>" >&2; exit 2; }
cd "$ROOT"

pack() {
  mkdir -p "$(dirname "$FILE")"
  tar --format=posix -cf - "$@" | zstd -T0 -1 -q -o "$FILE"
  ls -lh "$FILE"
}

case "$MODE" in
  pack-source)
    entries=()
    for e in * .[!.]*; do
      if [[ -e $e && $e != .git ]]; then entries+=("$e"); fi
    done
    # CIPD cache only holds already-installed packages.
    pack --anchored --exclude=./chromium/src/out \
      --exclude=./.cache/android/cipd-cache "${entries[@]/#/./}"
    ;;
  pack-out)
    [[ -d "chromium/src/out/$PROFILE" ]] || { echo "no chromium/src/out/$PROFILE" >&2; exit 1; }
    pack "./chromium/src/out/$PROFILE"
    ;;
  unpack)
    zstd -dc -q "$FILE" | tar -xf -
    rm -f "$FILE"
    ;;
  *)
    echo "usage: $0 pack-source|pack-out|unpack <file>" >&2
    exit 2
    ;;
esac
