#!/usr/bin/env python3
"""Bone Android version resolver (Obtainium-native SemVer + monotonic versionCode).

Scheme (verified against Obtainium's version_service.dart):
  - Stable:  tag vX.Y.Z           -> versionName = X.Y.Z,           versionCode = base + 999
  - Nightly: tag vX.Y.Z-nightlyN  -> versionName = X.Y.Z-nightlyN,  versionCode = base + N (1..998)
  - Dev:     (local build)        -> versionName = X.Y.Z-dev,       versionCode = base + 1

Where:
  base = 1_000_000_000 + X * 10_000_000 + Y * 100_000 + Z * 1_000

Why:
  - Previous v0.3.1 shipped with Chromium's versionCode (819506004), so starting
    at 1_000_000_000 guarantees clean Android upgrades over v0.3.1 and fits
    under INT32_MAX (2_147_483_647) up to v99.99.99.
  - Obtainium's strict standard version regex accepts `X.Y.Z-nightlyN` (no dot
    between `nightly` and `N`), so Obtainium natively tracks both stable and
    prerelease nightlies with versionDetection=true and zero custom regexes.
"""

import argparse
import json
import os
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
VERSION_FILE = ROOT / "BONE_VERSION"

STABLE_RE = re.compile(r"^v?(\d+)\.(\d+)\.(\d+)$")
NIGHTLY_RE = re.compile(r"^v(\d+)\.(\d+)\.(\d+)-nightly\.?(\d+)$")
LEGACY_VERSION_CODE_FLOOR = 819_506_004
INT32_MAX = 2_147_483_647


def read_bone_version(path: Path = VERSION_FILE) -> tuple[int, int, int]:
    raw = path.read_text(encoding="utf-8").strip()
    m = STABLE_RE.match(raw)
    if not m:
        raise ValueError(f"Invalid BONE_VERSION '{raw}' (expected X.Y.Z)")
    return tuple(int(g) for g in m.groups())  # type: ignore[return-value]


def compute_version_code(major: int, minor: int, patch: int, nightly: int | None) -> int:
    if not (0 <= major <= 99 and 0 <= minor <= 99 and 0 <= patch <= 99):
        raise ValueError(f"Version component out of range (0..99): {major}.{minor}.{patch}")
    if nightly is not None and not (1 <= nightly <= 998):
        raise ValueError(f"Nightly build number out of range (1..998): {nightly}")
    base = 1_000_000_000 + major * 10_000_000 + minor * 100_000 + patch * 1_000
    code = base + (999 if nightly is None else nightly)
    assert LEGACY_VERSION_CODE_FLOOR < code <= INT32_MAX, f"versionCode {code} out of bounds"
    return code


def resolve_dev(bone_ver: tuple[int, int, int]) -> dict[str, str]:
    maj, mn, pat = bone_ver
    name = f"{maj}.{mn}.{pat}-dev"
    code = compute_version_code(maj, mn, pat, 1)
    return {"tag": f"v{name}", "version_name": name, "version_code": str(code)}


def resolve_stable(tag: str) -> dict[str, str]:
    if not re.match(r"^v\d+\.\d+\.\d+$", tag):
        raise ValueError(f"Stable tag '{tag}' must match vX.Y.Z")
    m = STABLE_RE.match(tag)
    assert m is not None
    maj, mn, pat = (int(g) for g in m.groups())
    name = f"{maj}.{mn}.{pat}"
    code = compute_version_code(maj, mn, pat, None)
    return {"tag": f"v{name}", "version_name": name, "version_code": str(code)}


def resolve_nightly(bone_ver: tuple[int, int, int], existing_tags: list[str]) -> dict[str, str]:
    maj, mn, pat = bone_ver

    # Ensure nightly target is strictly ahead of every published stable tag vA.B.C.
    highest_stable: tuple[int, int, int] | None = None
    for t in existing_tags:
        m = re.match(r"^v(\d+)\.(\d+)\.(\d+)$", t.strip())
        if m:
            v = (int(m.group(1)), int(m.group(2)), int(m.group(3)))
            if highest_stable is None or v > highest_stable:
                highest_stable = v

    if highest_stable is not None and (maj, mn, pat) <= highest_stable:
        maj, mn, pat = highest_stable[0], highest_stable[1], highest_stable[2] + 1

    max_n = 0
    for t in existing_tags:
        m = NIGHTLY_RE.match(t.strip())
        if m and (int(m.group(1)), int(m.group(2)), int(m.group(3))) == (maj, mn, pat):
            max_n = max(max_n, int(m.group(4)))

    next_n = max_n + 1
    name = f"{maj}.{mn}.{pat}-nightly{next_n}"
    code = compute_version_code(maj, mn, pat, next_n)
    return {"tag": f"v{name}", "version_name": name, "version_code": str(code)}


def fetch_github_tags() -> list[str]:
    repo = os.environ.get("GH_REPO") or os.environ.get("GITHUB_REPOSITORY")
    if not repo:
        # Fallback to local git tags
        out = subprocess.check_output(["git", "tag", "-l"], cwd=ROOT, text=True)
        return [line.strip() for line in out.splitlines() if line.strip()]

    tags: set[str] = set()
    for endpoint, jq_expr in [
        (f"repos/{repo}/releases?per_page=100", ".[].tag_name"),
        (f"repos/{repo}/tags?per_page=100", ".[].name"),
    ]:
        res = subprocess.run(
            ["gh", "api", endpoint, "--jq", jq_expr],
            capture_output=True,
            text=True,
            check=False,
        )
        if res.returncode == 0:
            for line in res.stdout.splitlines():
                if line.strip():
                    tags.add(line.strip())
    return sorted(tags)


def emit(data: dict[str, str], fmt: str) -> None:
    if fmt == "json":
        print(json.dumps(data))
    elif fmt == "github-output":
        out_path = os.environ.get("GITHUB_OUTPUT")
        lines = [f"{k}={v}\n" for k, v in data.items()]
        if out_path:
            with open(out_path, "a", encoding="utf-8") as f:
                f.writelines(lines)
        for line in lines:
            sys.stdout.write(line)
    else:  # shell
        for k, v in data.items():
            print(f"{k.upper()}={v}")


def self_test() -> None:
    # Monotonic progression across legacy v0.3.1 -> nightlies -> stable -> next nightlies
    n1 = resolve_nightly((0, 3, 2), ["v0.3.0", "v0.3.1"])
    assert n1["tag"] == "v0.3.2-nightly1"
    assert n1["version_name"] == "0.3.2-nightly1"
    assert int(n1["version_code"]) == 1_000_302_001
    assert int(n1["version_code"]) > LEGACY_VERSION_CODE_FLOOR

    n2 = resolve_nightly((0, 3, 2), ["v0.3.1", "v0.3.2-nightly1"])
    assert n2["tag"] == "v0.3.2-nightly2"
    assert int(n2["version_code"]) == 1_000_302_002
    assert int(n2["version_code"]) > int(n1["version_code"])

    s2 = resolve_stable("v0.3.2")
    assert s2["version_name"] == "0.3.2"
    assert int(s2["version_code"]) == 1_000_302_999
    assert int(s2["version_code"]) > int(n2["version_code"])

    # Even if BONE_VERSION wasn't bumped yet after v0.3.2 shipped, nightly auto-advances to 0.3.3-nightly1!
    n3 = resolve_nightly((0, 3, 2), ["v0.3.1", "v0.3.2"])
    assert n3["tag"] == "v0.3.3-nightly1"
    assert int(n3["version_code"]) == 1_000_303_001
    assert int(n3["version_code"]) > int(s2["version_code"])

    # Obtainium strict standard-version regex check: [0-9]+\.[0-9]+\.[0-9]+(-nightly[0-9]+)?
    obtainium_strict = re.compile(r"^[0-9]+\.[0-9]+\.[0-9]+(-nightly[0-9]+)?$")
    for d in (n1, n2, s2, n3):
        assert obtainium_strict.match(d["version_name"]), f"Failed Obtainium regex: {d['version_name']}"

    print("version.py self-test OK")


def main() -> int:
    ap = argparse.ArgumentParser(description="Resolve Bone Android versionName / versionCode.")
    ap.add_argument("mode", nargs="?", choices=["dev", "stable", "nightly"], help="Resolution mode")
    ap.add_argument("tag", nargs="?", help="Stable tag vX.Y.Z (required for mode=stable)")
    ap.add_argument("--existing-tags", default="", help="Comma-separated existing tags (for nightly)")
    ap.add_argument("--from-github", action="store_true", help="Fetch existing tags/releases via gh api")
    ap.add_argument("--format", choices=["shell", "github-output", "json"], default="shell")
    ap.add_argument("--self-test", action="store_true")
    args = ap.parse_args()

    if args.self_test:
        self_test()
        return 0
    if not args.mode:
        ap.error("mode is required unless --self-test is passed")

    if args.mode == "dev":
        res = resolve_dev(read_bone_version())
    elif args.mode == "stable":
        if not args.tag:
            ap.error("stable mode requires tag vX.Y.Z")
        res = resolve_stable(args.tag)
    else:
        tags = [t.strip() for t in args.existing_tags.split(",") if t.strip()]
        if args.from_github:
            tags.extend(fetch_github_tags())
        res = resolve_nightly(read_bone_version(), tags)

    emit(res, args.format)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
