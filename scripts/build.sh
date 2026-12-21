#!/usr/bin/env bash
# Build a Chromium target with one of the arg profiles in config/args/.
# Usage: scripts/build.sh [--gen] <profile> [target...]
#   e.g. scripts/build.sh dev-arm64 chrome_public_apk
#        scripts/build.sh --gen ci-arm64
set -euo pipefail
source "$(dirname "$0")/env.sh"

gen_only=0
if [ "${1:-}" = "--gen" ]; then
  gen_only=1
  shift
fi

profile="${1:?profile name, one of: $(ls "$BONE_ROOT/config/args" | sed 's/\.gn$//' | tr '\n' ' ')}"
shift
targets=("$@")
[ "${#targets[@]}" -gt 0 ] || targets=(chrome_public_apk)

args_file="$BONE_ROOT/config/args/$profile.gn"
[ -f "$args_file" ] || { echo "no such profile: $args_file" >&2; exit 1; }

out="out/$profile"
# Crates.io crates Bone builds itself (no-op once fetched; see the script).
python3 "$BONE_ROOT/scripts/fetch_rust_crates.py"

# Resolve Bone's Android versionName / versionCode (from CI env or local dev default).
bone_ver_name="${BONE_VERSION_NAME:-}"
bone_ver_code="${BONE_VERSION_CODE:-}"
if [ -z "$bone_ver_name" ] || [ -z "$bone_ver_code" ]; then
  eval "$(python3 "$BONE_ROOT/scripts/version.py" dev --format shell)"
  bone_ver_name="${bone_ver_name:-$VERSION_NAME}"
  bone_ver_code="${bone_ver_code:-$VERSION_CODE}"
fi

cd "$CHROMIUM_SRC"
mkdir -p "$out"
# Rewrite args.gn only when the profile or Bone version changed, so GN does not regenerate needlessly.
tmp_args="$(mktemp)"
trap 'rm -f "$tmp_args"' EXIT
cat "$args_file" > "$tmp_args"
printf '\nbone_version_name = "%s"\nbone_version_code = "%s"\n' "$bone_ver_name" "$bone_ver_code" >> "$tmp_args"
if ! cmp -s "$tmp_args" "$out/args.gn"; then
  cp "$tmp_args" "$out/args.gn"
fi
rm -f "$tmp_args"
trap - EXIT
gn gen "$out"
if [ "$gen_only" -eq 1 ]; then
  echo "GEN_DONE $profile"
  exit 0
fi
ninja_args=(-C "$out")
if [ -n "${JOBS:-${BONE_JOBS:-}}" ]; then
  ninja_args+=(-j "${JOBS:-$BONE_JOBS}")
fi
autoninja "${ninja_args[@]}" "${targets[@]}"
echo "BUILD_DONE $profile ${targets[*]}"
