#!/usr/bin/env bash
# CI: turns an earlier run's source archive into this commit's tree, touching
# only changed files so siso rebuilds only the diff on top of the base out/.
#
#   GH_TOKEN=... GH_REPO=owner/repo BONE_TOOLCHAIN=<id> \
#     BONE_FULL_BUILD_INPUTS="<space-separated repo paths>" \
#     scripts/ci/incremental.sh <base run id> <artifact prefix> <scratch dir>
#
# Exits 0 on success; exits 3 when a full fetch is required (new Chromium,
# changed fetch inputs/toolchain, expired archive, or patch conflict).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
BASE="${1:?usage: $0 <base run id> <artifact prefix> <scratch dir>}"
PREFIX="${2:?usage: $0 <base run id> <artifact prefix> <scratch dir>}"
SCRATCH="${3:?usage: $0 <base run id> <artifact prefix> <scratch dir>}"
: "${BONE_TOOLCHAIN:?set BONE_TOOLCHAIN}" "${BONE_FULL_BUILD_INPUTS:?set BONE_FULL_BUILD_INPUTS}"
cd "$ROOT"
mkdir -p "$SCRATCH"

step() { echo "==> $* ($(date -u +%H:%M:%S))"; }
TAR="$(command -v gtar || command -v tar)"
"$TAR" --version | grep -q 'GNU tar' || { echo "needs GNU tar" >&2; exit 1; }

archive="$SCRATCH/base-source.tar.zst"
cleanup_archive=1
if [[ -n ${BONE_BASE_ARCHIVE:-} && -f $BONE_BASE_ARCHIVE ]]; then
  step "Checking pre-downloaded base source archive header"
  if zstd -l "$BONE_BASE_ARCHIVE" >/dev/null 2>&1; then
    archive="$BONE_BASE_ARCHIVE"
    cleanup_archive=0
  else
    echo "pre-downloaded archive $BONE_BASE_ARCHIVE failed header check; downloading fresh copy" >&2
    rm -f "$BONE_BASE_ARCHIVE"
  fi
fi

if ((cleanup_archive)); then
  : "${GH_REPO:?set GH_REPO}"
  step "Downloading the source of run $BASE"
  rc=0
  "$ROOT/scripts/ci/download_artifact.sh" "$BASE" "$PREFIX-source.tar.zst" "$archive" || rc=$?
  if ((rc != 0)); then
    exit "$rc"
  fi
fi
ls -lh "$archive"

step "Unpacking base source"
git ls-files -z | xargs -0 rm -f
zstd -dc -q "$archive" | "$TAR" -xf -
if ((cleanup_archive)); then
  rm -f "$archive"
fi

old_chromium="$(tr -d '[:space:]' < CHROMIUM_VERSION)"

# Bone's branding.py keeps .branding-pristine/ in the source archive, so any
# branding change (counts, icons, strings, or file list updates) can re-apply
# cleanly without needing chromium/src/.git.
branding_only_changed() {
  local entry path
  [[ -d .branding-pristine ]] || { echo "missing .branding-pristine"; return 1; }
  while IFS= read -r entry; do
    path="${entry:3}"
    case "$path" in
      branding/* | scripts/branding.py | scripts/apply_branding.sh) ;;
      *) echo "$entry"; return 1 ;;
    esac
  done <<<"$1"
}

# shellcheck disable=SC2086
changed_inputs="$(git status --porcelain=v1 --untracked-files=all --no-renames -- $BONE_FULL_BUILD_INPUTS)"
rebrand=0
old_branded="$SCRATCH/old-branded.txt"
rm -f "$old_branded"
if [[ -n $changed_inputs ]]; then
  if not_branding="$(branding_only_changed "$changed_inputs")"; then
    echo "only branding inputs changed since run $BASE: re-applying branding incrementally"
    echo "$changed_inputs"
    python3 -I scripts/branding.py list > "$old_branded" 2>/dev/null || : > "$old_branded"
    rebrand=1
  else
    echo "inputs of the fetch changed since run $BASE: a full build" >&2
    echo "$changed_inputs" >&2
    echo "not a branding-only change: $not_branding" >&2
    exit 3
  fi
fi

if [[ $BONE_TOOLCHAIN != any && "$(cat .cache/ci-toolchain 2>/dev/null)" != "$BONE_TOOLCHAIN" ]]; then
  echo "run $BASE built with '$(cat .cache/ci-toolchain 2>/dev/null)', not '$BONE_TOOLCHAIN': a full build" >&2
  exit 3
fi

old_patches="$SCRATCH/base-patches"
rm -rf "$old_patches"
cp -R patches "$old_patches"

step "Bringing in this commit's changes"
restored=0 removed=0
while IFS= read -r -d '' entry; do
  code="${entry:0:2}" path="${entry:3}"
  case "$code" in
    '??') rm -rf -- "$path"; echo "removed $path"; removed=$((removed + 1)) ;;
    *) git checkout -q -- "$path"; echo "updated $path"; restored=$((restored + 1)) ;;
  esac
done < <(git status --porcelain=v1 -z --untracked-files=all --no-renames)
echo "$restored files updated, $removed removed"
git status --porcelain=v1 | grep . && { echo "the tree still differs from HEAD" >&2; exit 1; }

if [[ -n ${BONE_CHROMIUM_OVERRIDE:-} ]]; then
  printf '%s\n' "$BONE_CHROMIUM_OVERRIDE" > CHROMIUM_VERSION
fi
new_chromium="$(tr -d '[:space:]' < CHROMIUM_VERSION)"

upstream_touched="$SCRATCH/upstream-touched.txt"
upstream_branded="$SCRATCH/upstream-branded.flag"
: > "$upstream_touched"
echo "0" > "$upstream_branded"
chromium_moved=0
if [[ $old_chromium != "$new_chromium" ]]; then
  step "Updating Chromium incrementally ($old_chromium -> $new_chromium)"
  rc=0
  python3 -I "$ROOT/scripts/ci/update_chromium_incremental.py" \
    "$old_chromium" "$new_chromium" \
    --touched-out "$upstream_touched" \
    --branded-flag "$upstream_branded" || rc=$?
  if ((rc != 0)); then
    echo "incremental Chromium update exited $rc: falling back to full fetch" >&2
    exit 3
  fi
  chromium_moved=1
  if [[ $(cat "$upstream_branded") == 1 ]]; then
    rebrand=1
  fi
fi

step "Updating Bone's upstream patches"
apply_c() {
  if GIT_CEILING_DIRECTORIES="$ROOT" git -C chromium/src apply --check "$@" 2>/dev/null; then
    GIT_CEILING_DIRECTORIES="$ROOT" git -C chromium/src apply "$@"
  elif GIT_CEILING_DIRECTORIES="$ROOT" git -C chromium/src apply -C1 --check "$@" 2>/dev/null; then
    GIT_CEILING_DIRECTORIES="$ROOT" git -C chromium/src apply -C1 "$@"
  else
    return 1
  fi
}
changed=0
while IFS= read -r rel; do
  [[ -n $rel ]] || continue
  target="${rel%.patch}"
  o="$old_patches/$rel" n="$ROOT/patches/$rel"
  if grep -qxF "$target" "$upstream_touched"; then
    # Upstream file was just replaced with pristine new version; re-apply new patch only.
    if [[ -f $n ]]; then
      apply_c "$n" || { echo "can't apply patch $rel to updated upstream file" >&2; exit 3; }
      echo "re-applied $target (updated upstream)"
      changed=$((changed + 1))
    fi
    continue
  fi
  if [[ -f $o && -f $n ]] && cmp -s "$o" "$n"; then continue; fi
  if [[ -f $o ]]; then
    apply_c --reverse "$o" || { echo "can't reverse base patch $rel" >&2; exit 3; }
  fi
  if [[ -f $n ]]; then
    apply_c "$n" || { echo "can't apply patch $rel" >&2; exit 3; }
  fi
  echo "updated $target"
  changed=$((changed + 1))
done < <({ (cd "$old_patches" && find . -name '*.patch'); (cd patches && find . -name '*.patch'); } |
  sed 's#^\./##' | LC_ALL=C sort -u)
echo "$changed patches changed"
rm -rf "$old_patches" "$upstream_touched" "$upstream_branded"

if ((rebrand)); then
  step "Re-applying branding"
  if [[ -f $old_branded ]]; then
    new_branded="$SCRATCH/new-branded.txt"
    python3 -I scripts/branding.py list > "$new_branded" 2>/dev/null || : > "$new_branded"
    while IFS= read -r rel; do
      [[ -n $rel ]] || continue
      if ! grep -qxF "$rel" "$new_branded" && [[ -f ".branding-pristine/$rel" ]]; then
        cp ".branding-pristine/$rel" "chromium/src/$rel"
        echo "restored unbranded $rel"
      fi
    done < "$old_branded"
    rm -f "$old_branded" "$new_branded"
  fi
  scripts/apply_branding.sh || { echo "re-applying branding failed" >&2; exit 3; }
fi

if ((chromium_moved)); then
  step "Checking BoneDefaults against updated Chromium"
  python3 -I "$ROOT/scripts/check_defaults.py"
fi

step "Verifying Rust crates"
python3 "$ROOT/scripts/fetch_rust_crates.py"
