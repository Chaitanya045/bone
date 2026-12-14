# CI Workflow Resilience Hardening (2026-12-14)

Verified in source (`.github/workflows/`, `scripts/ci/`, `scripts/sync.sh`, `scripts/fetch_rust_crates.py`) and against GitHub Actions failure logs for `Release v0.1.10` (run `49244112534`).

## Root Cause of Release `v0.1.10` Failure

`scripts/ci/incremental.sh` downloaded the multi-GB `bone-android-source.tar.zst` base artifact with a bare `gh api repos/$GH_REPO/actions/artifacts/$id/zip > "$archive"` call. When Azure/GitHub dropped the TCP connection mid-stream (`read: connection reset by peer`), there was no retry and no HTTP Range resume, so `incremental.sh` exited 1 and aborted the release immediately.

## Hardening Applied

- **`scripts/ci/download_artifact.sh`**: Reusable artifact downloader backed by `gh_api.sh` (retried metadata lookup), fresh 302 Azure Blob SAS redirect resolution per attempt (never forwarding `GH_TOKEN` to Azure), `curl --continue-at -` byte-range resume with stall detection (`--speed-limit 10240 --speed-time 60`), exponential backoff (6 attempts), and `zstd -t` integrity verification before moving the file into place. Exits `3` when an artifact is missing or expired.
- **`android-chain.yml` & `android-build.yml`**: Primary downloads use `actions/download-artifact@v8` (parallel chunked Azure transfers) with `continue-on-error: true`, falling back automatically to `scripts/ci/download_artifact.sh` for source, previous slice `out/`, and base run `out-final`. `incremental.sh` verifies pre-downloaded `BONE_BASE_ARCHIVE` with `zstd -t` before touching tracked files and unpacks it in-place without duplicating gigabytes.
- **Transient network retries everywhere**:
  - `scripts/ci/runner_setup.sh`: wrapped `apt-get install` in `retry`.
  - `scripts/sync.sh`: wrapped `depot_tools` clone/bootstrap, Chromium `git fetch`, `gclient sync`, and `gclient runhooks` in `retry`.
  - `scripts/fetch_rust_crates.py`: 5-attempt exponential-backoff retry with SHA-256 verification.
  - `scripts/ci/check_patches.sh`: added `--retry-all-errors --connect-timeout 30` to `curl`.
  - `scripts/ci/chromium_releases.py`: 4-attempt retry in `gh()` for transient 5xx/network errors (not retrying 403/404/422).
  - Workflow checkouts (`git fetch` / `git clone`), `cleanup` (`gh_api.sh`), and release uploads (`release.yml`, `android-nightly.yml`, `chromium-releases.yml`) all retry transient errors.
  - `android-nightly.yml` and `chromium-releases.yml` update the existing `nightly` tag/release in-place (`PATCH git/refs/tags/nightly` + `gh release upload --clobber` + `gh release edit`) instead of deleting `nightly` before uploading, and `chromium-releases.yml` retries `git push` after re-fetching `main` if concurrent commits landed during the build.
