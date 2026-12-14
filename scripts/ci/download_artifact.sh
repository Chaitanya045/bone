#!/usr/bin/env bash
# CI: reliably downloads a single GitHub Actions artifact with retries,
# fresh redirect resolution, HTTP Range resume (`curl -C -`), and zstd
# integrity verification.
#
#   GH_TOKEN=... GH_REPO=owner/repo \
#     scripts/ci/download_artifact.sh <run id> <artifact name> <dest file>
#
# Exits 0 on success, 3 if the artifact does not exist or has expired,
# and 1 on persistent download/verification failure.
set -euo pipefail

RUN_ID="${1:?usage: $0 <run id> <artifact name> <dest file>}"
NAME="${2:?usage: $0 <run id> <artifact name> <dest file>}"
DEST="${3:?usage: $0 <run id> <artifact name> <dest file>}"
: "${GH_REPO:?set GH_REPO}" "${GH_TOKEN:?set GH_TOKEN}"

# shellcheck source=scripts/ci/gh_api.sh
source "$(dirname "$0")/gh_api.sh"

TRIES="${ARTIFACT_DL_TRIES:-6}"
DELAY="${ARTIFACT_DL_DELAY:-10}"

mkdir -p "$(dirname "$DEST")"
part="$DEST.part"

id="$(gh_api "repos/$GH_REPO/actions/runs/$RUN_ID/artifacts?per_page=100" \
  --jq ".artifacts[] | select(.name == \"$NAME\" and (.expired | not)) | .id" | head -n 1)"
[[ -n $id ]] || { echo "run $RUN_ID has no unexpired artifact '$NAME'" >&2; exit 3; }

verify_file() {
  local f="$1"
  [[ -s $f ]] || return 1
  if [[ $DEST == *.zst ]]; then
    if zstd -t -q "$f" 2>/dev/null; then
      return 0
    fi
    # Handle zip-wrapped artifacts gracefully if GitHub ever wraps them.
    if [[ $(head -c 2 "$f" 2>/dev/null) == PK ]] && command -v unzip >/dev/null 2>&1; then
      local tmpdir inner
      tmpdir="$(mktemp -d "$(dirname "$DEST")/.unzip.XXXXXX")"
      if unzip -q "$f" -d "$tmpdir" 2>/dev/null; then
        inner="$(find "$tmpdir" -type f | head -n 1 || true)"
        if [[ -n $inner ]] && zstd -t -q "$inner" 2>/dev/null; then
          mv -f "$inner" "$f"
          rm -rf "$tmpdir"
          return 0
        fi
      fi
      rm -rf "$tmpdir"
    fi
    return 1
  fi
  return 0
}

delay="$DELAY"
for ((try = 1; try <= TRIES; try++)); do
  # Resolve a fresh Azure Blob SAS redirect URL without leaking GH_TOKEN to Azure.
  headers="$(mktemp)"
  http="$(curl -sS --connect-timeout 30 --max-time 60 -D "$headers" -o /dev/null -w '%{http_code}' \
    -H "Authorization: Bearer $GH_TOKEN" \
    -H "Accept: application/vnd.github+json" \
    -H "X-GitHub-Api-Version: 2022-11-28" \
    "https://api.github.com/repos/$GH_REPO/actions/artifacts/$id/zip")" || http=000
  url="$(awk 'tolower($1) == "location:" { sub(/\r$/, "", $2); print $2; exit }' "$headers")"
  rm -f "$headers"

  if [[ $http == 404 || $http == 410 ]]; then
    rm -f "$part"
    echo "artifact '$NAME' (id $id) expired or missing (HTTP $http)" >&2
    exit 3
  fi

  if [[ -z $url ]]; then
    echo "download_artifact: failed to resolve redirect for '$NAME' (HTTP $http, try $try/$TRIES)" >&2
  else
    rc=0
    curl --fail --location --silent --show-error \
      --continue-at - \
      --connect-timeout 30 \
      --speed-limit 10240 --speed-time 60 \
      --retry 3 --retry-delay 5 --retry-all-errors \
      --output "$part" "$url" || rc=$?

    if ((rc == 0)); then
      if verify_file "$part"; then
        mv -f "$part" "$DEST"
        ls -lh "$DEST"
        exit 0
      fi
      echo "download_artifact: integrity check failed for '$NAME' (try $try/$TRIES); restarting fresh" >&2
      rm -f "$part"
    else
      echo "download_artifact: curl exited $rc for '$NAME' (try $try/$TRIES)" >&2
      # Exit 33 = HTTP range error (server rejected resume offset); restart cleanly.
      if ((rc == 33)); then
        rm -f "$part"
      fi
    fi
  fi

  if ((try < TRIES)); then
    echo "retrying '$NAME' download in ${delay}s..." >&2
    sleep "$delay"
    delay=$((delay * 2 > 120 ? 120 : delay * 2))
  fi
done

rm -f "$part"
echo "download_artifact: failed to download '$NAME' from run $RUN_ID after $TRIES attempts" >&2
exit 1
