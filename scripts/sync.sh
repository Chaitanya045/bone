#!/usr/bin/env bash
# Fetch depot_tools and the Chromium source pinned in CHROMIUM_VERSION (Android target, no git history).
# Re-run after bumping CHROMIUM_VERSION. Patches are applied separately by scripts/apply-patches.sh.
set -euo pipefail
source "$(dirname "$0")/env.sh"

retry() {
  local what="$1" tries="${2:-4}" delay=15 n
  shift 2
  for ((n = 1; n <= tries; n++)); do
    "$@" && return 0
    if ((n < tries)); then
      echo "$what failed (try $n of $tries), retrying in ${delay}s..." >&2
      sleep "$delay"
      delay=$((delay * 2))
    fi
  done
  echo "$what failed $tries times" >&2
  return 1
}

if [ ! -d "$BONE_ROOT/depot_tools/.git" ]; then
  rm -rf "$BONE_ROOT/depot_tools"
  retry "clone depot_tools" 4 git clone --depth 1 https://chromium.googlesource.com/chromium/tools/depot_tools.git "$BONE_ROOT/depot_tools"
fi
# gn, autoninja and friends need depot_tools' bundled Python; DEPOT_TOOLS_UPDATE=0 skips the implicit bootstrap.
[ -f "$BONE_ROOT/depot_tools/python3_bin_reldir.txt" ] || retry "depot_tools bootstrap" 3 "$BONE_ROOT/depot_tools/ensure_bootstrap"

mkdir -p "$CHROMIUM_DIR"
if [ ! -f "$CHROMIUM_DIR/.gclient" ]; then
  cat > "$CHROMIUM_DIR/.gclient" <<GCLIENT
solutions = [
  {
    "name": "src",
    "url": "https://chromium.googlesource.com/chromium/src.git",
    "managed": False,
    "custom_deps": {},
    "custom_vars": {"checkout_pgo_profiles": True},
  },
]
target_os = ["android"]
GCLIENT
fi

tag="refs/tags/$BONE_CHROMIUM_VERSION"
if [ ! -d "$CHROMIUM_SRC/.git" ]; then
  git init -q "$CHROMIUM_SRC"
  git -C "$CHROMIUM_SRC" remote add origin https://chromium.googlesource.com/chromium/src.git
fi
retry "fetch Chromium $BONE_CHROMIUM_VERSION" 4 git -C "$CHROMIUM_SRC" fetch --depth 1 origin "$tag:$tag"
git -C "$CHROMIUM_SRC" checkout -q --force "$BONE_CHROMIUM_VERSION"

cd "$CHROMIUM_DIR"
retry "gclient sync" 3 gclient sync --nohooks --no-history --shallow --delete_unversioned_trees --force --reset --jobs "${BONE_SYNC_JOBS:-6}"
retry "gclient runhooks" 3 gclient runhooks
echo "SYNC_DONE $BONE_CHROMIUM_VERSION"
# Every feature and param BoneDefaults sets must still exist upstream; a
# renamed one would be ignored without a word.
python3 -I "$BONE_ROOT/scripts/check_defaults.py"
