#!/usr/bin/env python3
# Copyright 2026 The Bone Authors
# Use of this source code is governed by the MIT license that can be found in
# the LICENSE file.
"""Fetch the crates.io crates Bone builds itself into src/third_party/rust/vendor/.

Chromium's own crates (//third_party/rust) are used where they fit; this
fetches only the ones Chromium 159 lacks. Versions and sha256 checksums come
from src/third_party/brave/adblock_cxx/Cargo.lock (the single pin for Bone's
Rust tree), so the result is the same on every machine. GN targets for these
crates are hand-written in src/third_party/rust/<crate>/<epoch>/BUILD.gn.

Idempotent and offline once fetched: each crate dir holds a stamp with
name, version and checksum. Run by scripts/build.sh before `gn gen`.

  fetch_rust_crates.py          fetch what is missing or stale
  fetch_rust_crates.py --check  exit 1 if anything is missing or stale
"""

import argparse
import hashlib
import io
import os
import re
import shutil
import sys
import tarfile
import tempfile
import time
import urllib.error
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LOCK = os.path.join(ROOT, 'src/third_party/brave/adblock_cxx/Cargo.lock')
VENDOR = os.path.join(ROOT, 'src/third_party/rust/vendor')
CHROMIUM_VENDOR = os.path.join(
    ROOT, 'chromium/src/third_party/rust/chromium_crates_io/vendor')
STAMP = '.bone-crate'

# crate name -> vendor dir (gnrt-style epoch naming, referenced by BUILD.gn).
FETCHED = {
    'adblock': 'adblock-v0_13',
    'arrayvec': 'arrayvec-v0_7',
    'flatbuffers': 'flatbuffers-v25',
    'percent-encoding': 'percent-encoding-v2',
    'rustc-hash': 'rustc-hash-v2',
    'seahash': 'seahash-v4',
    'thiserror': 'thiserror-v1',
    'thiserror-impl': 'thiserror-impl-v1',
}

# Crates Bone builds with its own GN target but from Chromium's vendored
# source (Chromium's target is testonly, does not compile for Android, or
# lacks a feature adblock needs).
# The lock must agree with Chromium's copy, or the BUILD.gn needs a look.
FROM_CHROMIUM = {
    'aho-corasick': 'aho-corasick-v1',
    'bitflags': 'bitflags-v2',
    'regex': 'regex-v1',
    'regex-automata': 'regex-automata-v0_4',
}


def parse_lock(path):
  packages = {}
  text = open(path, encoding='utf-8').read()
  for block in text.split('[[package]]')[1:]:
    name = re.search(r'^name = "([^"]+)"', block, re.M).group(1)
    version = re.search(r'^version = "([^"]+)"', block, re.M).group(1)
    checksum = re.search(r'^checksum = "([^"]+)"', block, re.M)
    packages.setdefault(name, []).append(
        (version, checksum.group(1) if checksum else None))
  return packages


def lock_entry(packages, name):
  entries = packages.get(name)
  if not entries or len(entries) != 1:
    sys.exit(f'Cargo.lock: expected exactly one {name}, found {entries}')
  return entries[0]


def stamp_text(name, version, checksum):
  return f'{name} {version} {checksum}\n'


def is_current(dest, name, version, checksum):
  try:
    with open(os.path.join(dest, STAMP), encoding='utf-8') as f:
      return f.read() == stamp_text(name, version, checksum)
  except FileNotFoundError:
    return False


def fetch(name, version, checksum, dest):
  url = f'https://static.crates.io/crates/{name}/{name}-{version}.crate'
  req = urllib.request.Request(url, headers={'User-Agent': 'bone-ci'})
  data = None
  for attempt in range(5):
    try:
      with urllib.request.urlopen(req, timeout=60) as response:
        data = response.read()
      digest = hashlib.sha256(data).hexdigest()
      if digest == checksum:
        break
      if attempt == 4:
        sys.exit(f'{name} {version}: sha256 {digest} != Cargo.lock {checksum}')
      print(
          f'{name} {version}: checksum mismatch on try {attempt + 1}; retrying',
          file=sys.stderr,
      )
    except (urllib.error.URLError, OSError) as e:
      if attempt == 4:
        raise
      print(
          f'fetching {name} {version} failed ({e}); retrying in {5 * 2**attempt}s',
          file=sys.stderr,
      )
    time.sleep(5 * 2**attempt)
  os.makedirs(VENDOR, exist_ok=True)
  tmp = tempfile.mkdtemp(prefix=f'.{name}-', dir=VENDOR)
  try:
    with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as tar:
      tar.extractall(tmp, filter='data')
    top = os.path.join(tmp, f'{name}-{version}')
    with open(os.path.join(top, STAMP), 'w', encoding='utf-8') as f:
      f.write(stamp_text(name, version, checksum))
    shutil.rmtree(dest, ignore_errors=True)
    os.rename(top, dest)
  finally:
    shutil.rmtree(tmp, ignore_errors=True)


def chromium_version(vendor_dir):
  toml = os.path.join(CHROMIUM_VENDOR, vendor_dir, 'Cargo.toml')
  text = open(toml, encoding='utf-8').read()
  package = text.split('[package]', 1)[1]
  return re.search(r'^version = "([^"]+)"', package, re.M).group(1)


def main():
  parser = argparse.ArgumentParser(description=__doc__.split('\n')[0])
  parser.add_argument('--check', action='store_true')
  args = parser.parse_args()

  packages = parse_lock(LOCK)
  stale = []
  for name, dirname in sorted(FETCHED.items()):
    version, checksum = lock_entry(packages, name)
    dest = os.path.join(VENDOR, dirname)
    if is_current(dest, name, version, checksum):
      continue
    if args.check:
      stale.append(f'{name} {version}')
      continue
    print(f'fetching {name} {version}')
    fetch(name, version, checksum, dest)

  for name, dirname in sorted(FROM_CHROMIUM.items()):
    version, _ = lock_entry(packages, name)
    have = chromium_version(dirname)
    if have != version:
      stale.append(f'{name}: Cargo.lock {version}, Chromium vendors {have} '
                   f'(update the lock and src/third_party/rust/{name}/)')

  if stale:
    print('rust crates out of date:\n  ' + '\n  '.join(stale), file=sys.stderr)
    return 1
  return 0


if __name__ == '__main__':
  sys.exit(main())
