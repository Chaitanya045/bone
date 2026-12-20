#!/usr/bin/env bash
# CI: prepares a GitHub-hosted ubuntu-24.04 runner for Bone's Android chain.
#
# Frees ~45 GB by stripping unused preinstalled SDKs (Chromium brings its own
# hermetic Android SDK, NDK, JDK, clang, Rust, and node), installs zstd and
# librsvg2-bin (for scripts/apply_branding.sh), sets up 4 GB swap for R8/lld
# peak memory on 16 GB runners, and exports BONE_SCRATCH to $GITHUB_ENV.
set -euo pipefail

if [[ ${GITHUB_ACTIONS:-} != true || $(uname -s) != Linux ]]; then
  echo "runner_setup.sh only runs on a GitHub Actions Linux runner" >&2
  exit 1
fi

retry() {
  local what="$1" n
  shift
  for n in 1 2 3 4; do
    "$@" && return 0
    [[ $n == 4 ]] || { echo "$what failed (try $n of 4), retrying in 15 s" >&2; sleep 15; }
  done
  echo "$what failed 4 times" >&2
  return 1
}

echo "==> Machine"
. /etc/os-release && echo "$PRETTY_NAME"
echo "CPUs: $(nproc), memory: $(free -g | awk '/^Mem:/ { print $2 }') GB"
df -h / /mnt 2>/dev/null || df -h /

echo "==> Freeing disk space & installing packages (in parallel)"
(
  sudo rm -rf /usr/local/lib/android /usr/share/dotnet /opt/ghc /usr/local/.ghcup \
    /usr/share/swift /usr/local/share/powershell /usr/local/share/chromium \
    /usr/local/lib/node_modules /opt/microsoft /opt/google /opt/az \
    /usr/lib/jvm /usr/local/julia* /opt/hostedtoolcache/CodeQL \
    /opt/hostedtoolcache/go /opt/hostedtoolcache/PyPy /opt/hostedtoolcache/Ruby \
    /usr/local/share/boost /usr/local/aws-cli /usr/local/share/vcpkg || true
  sudo docker image prune --all --force >/dev/null 2>&1 || true
) &
cleanup_pid=$!

sudo swapoff -a 2>/dev/null || true
sudo rm -f /mnt/swapfile /swapfile /swapfile-bone || true

pkgs=()
command -v zstd >/dev/null 2>&1 || pkgs+=(zstd)
command -v rsvg-convert >/dev/null 2>&1 || pkgs+=(librsvg2-bin)
if ((${#pkgs[@]})); then
  apt_sources="$RUNNER_TEMP/bone-apt-sources"
  "$(dirname "$0")/apt_sources.sh" /etc/apt "$apt_sources"
  apt_opts=(-o "Dir::Etc::SourceList=/dev/null" -o "Dir::Etc::SourceParts=$apt_sources"
    -o Acquire::Retries=3)
  retry "apt-get update" sudo apt-get update -qq "${apt_opts[@]}"
  retry "apt-get install" sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends \
    "${apt_opts[@]}" "${pkgs[@]}" >/dev/null
fi
wait "$cleanup_pid" || true

# 4 GB swap: keeps R8 Java shrinking and libchrome.so linking safe on 16 GB RAM.
scratch="$RUNNER_TEMP"
if mountpoint -q /mnt; then
  swap_path=/mnt/bone-swap
  sudo mkdir -p /mnt/bone
  sudo chown "$(id -u):$(id -g)" /mnt/bone
  scratch=/mnt/bone
else
  swap_path=/swapfile-bone
fi
if sudo fallocate -l 4G "$swap_path" && sudo chmod 600 "$swap_path" &&
    sudo mkswap -q "$swap_path"; then
  sudo swapon "$swap_path" || true
fi

echo "BONE_SCRATCH=$scratch" >> "$GITHUB_ENV"
echo "archives go to $scratch"
df -h / /mnt 2>/dev/null || df -h /
free -h
