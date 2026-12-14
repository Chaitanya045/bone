#!/usr/bin/env python3
# Copyright 2026 The Bone Authors
# Use of this source code is governed by the MIT license that can be found in
# the LICENSE file.
"""Watches Chromium's Android releases for Bone (.github/workflows/chromium-releases.yml).

Queries chromiumdash for Android Beta and Stable releases newer than the pin in
CHROMIUM_VERSION:

  - a newer milestone at Stable (auto-update target #1);
  - a newer point release of our milestone, Stable or Beta (auto-update target #2).

For each target, runs scripts/ci/check_patches.sh without a Chromium checkout
(fetching only patched files from chromium.googlesource.com).

When a target's patches apply cleanly and it has not already failed a build at
the current repo fingerprint, outputs `build=true` and `target_version=<ver>`
for the workflow to run the full Android ARM64 build (sync, check_defaults,
check_deps, patches, branding, Rust crates, autoninja, APK verification). If
the build passes, the workflow bumps CHROMIUM_VERSION on main and publishes a
new `nightly` pre-release; if anything fails, main and nightly stay untouched,
the `chromium-update` issue records the failure, and the workflow fails so the
maintainer is notified.

Also maintains a report-only `chromium-next-beta` early-warning issue (~4 weeks
before the next milestone reaches Stable), which never fails the workflow.

Usage:
  chromium_releases.py check [--dry-run] [--pin VERSION] [--force-build] [--target VERSION]
  chromium_releases.py record-failure --version VERSION --repo-hash HASH [--stage STAGE] [--dry-run]
  chromium_releases.py record-success --version VERSION [--dry-run]
"""

import argparse
import datetime
import hashlib
import json
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent
RELEASES_URL = (
    'https://chromiumdash.appspot.com/fetch_releases'
    '?channel=%s&platform=Android&num=%d'
)
LABEL = 'chromium-update'
NEXT_LABEL = 'chromium-next-beta'
VERSION_RE = re.compile(r'^\d+\.\d+\.\d+\.\d+$')

IDENTITY = ('pin', 'point', 'milestone', 'patches', 'repo')
FETCH_ATTEMPTS = 4
CHECK_ATTEMPTS = 3

POINT_RELEASE_DAYS = 3
NEW_MILESTONE_DAYS = 14


def version_key(version):
  return tuple(int(part) for part in version.split('.'))


def milestone(version):
  return int(version.split('.')[0])


class Release:

  def __init__(self, version, channel, released_ms, commit=''):
    if not VERSION_RE.match(version):
      raise ValueError('not a Chromium version: %r' % (version,))
    self.version = version
    self.channel = channel
    self.released = datetime.datetime.fromtimestamp(
        released_ms / 1000, datetime.timezone.utc
    )
    self.commit = commit

  @property
  def milestone(self):
    return milestone(self.version)


def parse_releases(channel, entries):
  """The Android releases of one channel from chromiumdash's JSON."""
  return [
      Release(
          e['version'],
          channel,
          e['time'],
          e.get('hashes', {}).get('chromium', ''),
      )
      for e in entries
  ]


def pick_targets(pin, releases):
  """What the pin can move to: {'point': Release, 'milestone': Release}.

  `point` is the newest release of the pin's milestone, Stable or Beta;
  `milestone` is the newest Stable release of a newer milestone.
  """
  pin_milestone = milestone(pin)
  targets = {}
  point = [
      r
      for r in releases
      if r.milestone == pin_milestone
      and version_key(r.version) > version_key(pin)
  ]
  if point:
    targets['point'] = max(
        point, key=lambda r: (version_key(r.version), r.channel == 'Stable')
    )
  newer = [
      r
      for r in releases
      if r.channel == 'Stable' and r.milestone > pin_milestone
  ]
  if newer:
    targets['milestone'] = max(newer, key=lambda r: version_key(r.version))
  return targets


def pick_next_beta(pin, releases):
  """The Beta to warn about: newest of the first milestone neither ours nor Stable."""
  stable_top = max(
      (r.milestone for r in releases if r.channel == 'Stable'), default=0
  )
  floor = max(milestone(pin), stable_top)
  betas = [r for r in releases if r.channel == 'Beta' and r.milestone > floor]
  if not betas:
    return None
  first = min(r.milestone for r in betas)
  return max(
      (r for r in betas if r.milestone == first),
      key=lambda r: version_key(r.version),
  )


def parse_check(output):
  """(number of patches, [(status, file)] of those that aren't ok)."""
  total = 0
  bad = []
  for line in output.splitlines():
    match = re.match(r'^(ok|CONFLICT|MISSING|FETCH FAILED)\s+(\S+)$', line)
    if not match:
      continue
    total += 1
    if match.group(1) != 'ok':
      bad.append((match.group(1), match.group(2)))
  return total, bad


def check_complete(result):
  """True iff the patch check produced a real answer (tag existed, no fetch failure)."""
  if result is None:
    return False
  total, bad = result
  return total > 0 and all(status != 'FETCH FAILED' for status, _ in bad)


def check_passed(result):
  return check_complete(result) and len(result[1]) == 0


def summarize_check(result):
  if result is None:
    return 'not checked: tag not found (yet?)'
  total, bad = result
  if total == 0:
    return 'not checked: no result'
  if not bad:
    return 'all %d patches apply' % total
  return '**%d of %d patches fail**: %s' % (
      len(bad),
      total,
      ', '.join(
          '`%s` (%s)' % (f.rsplit('/', 1)[-1], status) for status, f in bad
      ),
  )


def summarize_autobuild(version, check, attempt, building_version=''):
  if version == building_version:
    return 'building now (auto-release to `nightly` on pass)'
  if attempt and attempt.get('status') == 'failed':
    stage = attempt.get('stage') or 'build'
    url = attempt.get('run_url') or ''
    if url:
      return '**failed** at `%s` ([run](%s))' % (stage, url)
    return '**failed** at `%s`' % stage
  if check_passed(check):
    return 'eligible'
  if check_complete(check):
    return 'blocked by patch conflicts'
  return 'waiting for patch check'


def due(release, days):
  return (release.released + datetime.timedelta(days=days)).strftime('%Y-%m-%d')


def render_body(
    pin, targets, checks, attempted, state, run_url='', building_version=''
):
  lines = [
      'Bone is pinned to **%s** (`CHROMIUM_VERSION`). Chromium has newer '
      'Android releases:' % pin,
      '',
      '| What | Version | Channel | Released | Due | Patch check | Auto-nightly |',
      '|---|---|---|---|---|---|---|',
  ]
  rows = [
      ('point', 'Point release of M%d' % milestone(pin), POINT_RELEASE_DAYS),
      ('milestone', 'New milestone at Stable', NEW_MILESTONE_DAYS),
  ]
  for key, what, days in rows:
    release = targets.get(key)
    if release is None:
      continue
    chk = checks.get(release.version)
    att = attempted.get(release.version)
    lines.append(
        '| %s | **%s** | %s | %s | %s | %s | %s |'
        % (
            what,
            release.version,
            release.channel,
            release.released.strftime('%Y-%m-%d'),
            due(release, days),
            summarize_check(chk),
            summarize_autobuild(release.version, chk, att, building_version),
        )
    )
  lines += [
      '',
      'How to rebase manually: [docs/REBASE.md](../blob/main/docs/REBASE.md).',
      'When all patches apply and the full Android ARM64 CI build passes '
      '(sync, `check_defaults.py`, `check_deps.py`, branding, Rust crates, '
      'compile, APK check), this workflow automatically bumps '
      '`CHROMIUM_VERSION` on `main` and publishes `nightly`.',
      '',
  ]
  failing = [(v, c[1]) for v, c in checks.items() if c and c[1]]
  if failing:
    lines.append(
        'Patches that need work: '
        + '; '.join(
            '%s: %s' % (v, ', '.join('`%s`' % f for _, f in bad))
            for v, bad in failing
        )
    )
    lines.append('')
  failed_builds = [
      (v, a) for v, a in sorted(attempted.items()) if a.get('status') == 'failed'
  ]
  if failed_builds:
    lines.append(
        'Auto-builds that failed (won\'t retry until a fix is pushed or '
        '`force_build` is dispatched): '
        + '; '.join(
            '%s (`%s`%s)'
            % (
                v,
                a.get('stage') or 'build',
                ', [run](%s)' % a['run_url'] if a.get('run_url') else '',
            )
            for v, a in failed_builds
        )
    )
    lines.append('')
  if run_url:
    lines.append(
        'Updated by [this run](%s). Maintained by `chromium-releases.yml`; '
        'closes itself once `CHROMIUM_VERSION` catches up.' % run_url
    )
  if not state.get('complete'):
    lines.append(
        'A check could not be completed (tag not on googlesource yet or '
        'transient error); the next run tries again.'
    )
    lines.append('')
  lines.append(
      '<!-- bone-chromium-update: %s -->' % json.dumps(state, sort_keys=True)
  )
  return '\n'.join(lines)


def title_for(targets):
  versions = [
      targets[k].version for k in ('point', 'milestone') if k in targets
  ]
  return 'Chromium update available: ' + ', '.join(versions)


def state_of(pin, targets, patches_tree, repo_hash):
  return {
      'pin': pin,
      'point': targets['point'].version if 'point' in targets else '',
      'milestone': (
          targets['milestone'].version if 'milestone' in targets else ''
      ),
      'patches': patches_tree,
      'repo': repo_hash,
  }


def marker_of(state, checks, attempted, notified=True):
  marker = dict(state)
  marker['checks'] = {
      v: None if c is None else {'total': c[0], 'bad': [list(b) for b in c[1]]}
      for v, c in sorted(checks.items())
  }
  marker['attempted'] = attempted
  marker['complete'] = bool(checks) and all(
      check_complete(c) for c in checks.values()
  )
  marker['notified'] = notified
  return marker


def same_issue(old, state):
  return (
      bool(old)
      and old.get('complete') is True
      and old.get('notified', True) is True
      and all(old.get(k) == state[k] for k in IDENTITY)
  )


def marker_state(body, kind='chromium-update'):
  match = re.search(r'<!-- bone-%s: (\{.*?\}) -->' % kind, body or '')
  if not match:
    return None
  try:
    return json.loads(match.group(1))
  except ValueError:
    return None


def render_next_beta_body(pin, beta, check, marker, run_url=''):
  lines = [
      'Report only; nothing to do yet. **M%d reached Android Beta**: %s '
      '(%s, %s). Chrome promotes a Beta to Stable in about 4 weeks, and '
      'Bone is pinned to **%s** (M%d).'
      % (
          beta.milestone,
          beta.version,
          beta.channel,
          beta.released.strftime('%Y-%m-%d'),
          pin,
          milestone(pin),
      ),
      '',
      'Patch check against %s: %s' % (beta.version, summarize_check(check)),
      '',
  ]
  if check and check[1]:
    lines += [
        'Fix these before M%d reaches Stable so auto-update can take it '
        'cleanly. See [docs/REBASE.md](../blob/main/docs/REBASE.md).'
        % beta.milestone,
        '',
    ]
  else:
    lines += [
        'All patches apply cleanly at the file level. API, feature-flag, or '
        'branding changes are verified when M%d reaches Stable.'
        % beta.milestone,
        '',
    ]
  if run_url:
    lines.append(
        'Updated by [this run](%s). Maintained by `chromium-releases.yml`; '
        'moves on when M%d reaches Stable.' % (run_url, beta.milestone)
    )
  if not marker.get('complete'):
    lines.append('The check could not be completed; the next run tries again.')
    lines.append('')
  lines.append(
      '<!-- bone-chromium-next-beta: %s -->'
      % json.dumps(marker, sort_keys=True)
  )
  return '\n'.join(lines)


def next_beta_marker(beta, patches_tree, check):
  return {
      'version': beta.version,
      'milestone': beta.milestone,
      'patches': patches_tree,
      'failing': sorted(f for _, f in check[1]) if check else [],
      'complete': check_complete(check),
  }


def next_beta_title(beta, check):
  if check is None or not check_complete(check):
    return 'M%d Beta early warning: %s (not checked yet)' % (
        beta.milestone,
        beta.version,
    )
  bad = len(check[1])
  return 'M%d Beta early warning: %s, %s' % (
      beta.milestone,
      beta.version,
      '%d of %d patches fail' % (bad, check[0])
      if bad
      else 'all %d patches apply' % check[0],
  )


def fetch_channel(channel):
  request = urllib.request.Request(
      RELEASES_URL % (channel, 40), headers={'User-Agent': 'bone-ci'}
  )
  for attempt in range(FETCH_ATTEMPTS):
    try:
      with urllib.request.urlopen(request, timeout=60) as response:
        return parse_releases(channel, json.load(response))
    except (urllib.error.URLError, OSError, ValueError, KeyError) as e:
      if attempt == FETCH_ATTEMPTS - 1:
        raise
      print('chromiumdash %s: %s; trying again' % (channel, e), file=sys.stderr)
      time.sleep(5 * 4**attempt)


def fetch_releases():
  return fetch_channel('Beta') + fetch_channel('Stable')


def run_check(version):
  """(total, bad) from check_patches.sh; None if tag doesn't exist (yet)."""
  with tempfile.TemporaryDirectory() as cache:
    env = dict(os.environ, BONE_CHROMIUM_FILE_CACHE=cache)
    proc = subprocess.run(
        [str(ROOT / 'scripts/ci/check_patches.sh'), version],
        capture_output=True,
        text=True,
        env=env,
        check=False,
    )
  if proc.returncode == 2:
    return None
  return parse_check(proc.stdout)


def check_with_retries(version):
  for attempt in range(CHECK_ATTEMPTS):
    result = run_check(version)
    if check_complete(result) or attempt == CHECK_ATTEMPTS - 1:
      return result
    print('%s: no complete answer; trying again' % version, file=sys.stderr)
    time.sleep(60 * 2**attempt)


def git_output(*args):
  return subprocess.run(
      ['git', *args], cwd=ROOT, capture_output=True, text=True, check=True
  ).stdout.strip()


def compute_repo_hash():
  """Fingerprint of build-relevant repo trees (changes whenever a fix lands)."""
  h = hashlib.sha256()
  for path in ('src', 'patches', 'scripts', 'branding', 'config'):
    tree = git_output('rev-parse', 'HEAD:%s' % path)
    h.update(('%s:%s\n' % (path, tree)).encode())
  return h.hexdigest()[:16]


def gh(*args, dry_run=False, stdin=None):
  if dry_run:
    print('[dry run] gh', ' '.join(args))
    return ''
  for attempt in range(FETCH_ATTEMPTS):
    try:
      return subprocess.run(
          ['gh', *args],
          cwd=ROOT,
          input=stdin,
          capture_output=True,
          text=True,
          check=True,
      ).stdout
    except subprocess.CalledProcessError as e:
      stderr = (e.stderr or '').strip()
      # Don't retry permanent client errors (404/422); retry 5xx/network hiccups.
      permanent = any(code in stderr for code in ('HTTP 404', 'HTTP 422', 'HTTP 403'))
      if permanent or attempt == FETCH_ATTEMPTS - 1:
        print('gh %s failed: %s' % (args[0], stderr), file=sys.stderr)
        raise
      delay = 5 * 2**attempt
      print(
          'gh %s failed (try %d/%d, retrying in %ds): %s'
          % (args[0], attempt + 1, FETCH_ATTEMPTS, delay, stderr),
          file=sys.stderr,
      )
      time.sleep(delay)


def find_issue(dry_run, label=LABEL):
  if dry_run:
    return None
  out = gh(
      'issue',
      'list',
      '--label',
      label,
      '--state',
      'open',
      '--json',
      'number,body',
      '--limit',
      '1',
  )
  issues = json.loads(out)
  return issues[0] if issues else None


def current_run_url():
  server = os.environ.get('GITHUB_SERVER_URL', 'https://github.com')
  repo = os.environ.get('GITHUB_REPOSITORY', '')
  run_id = os.environ.get('GITHUB_RUN_ID', '')
  return '%s/%s/actions/runs/%s' % (server, repo, run_id) if run_id else ''


def write_summary(title, body):
  summary = os.environ.get('GITHUB_STEP_SUMMARY')
  if summary:
    with open(summary, 'a') as f:
      f.write('## %s\n\n%s\n' % (title, body))


def write_output(values):
  out_path = os.environ.get('GITHUB_OUTPUT')
  if not out_path:
    return
  with open(out_path, 'a') as f:
    for k, v in values.items():
      clean = str(v).replace('\n', ' ')
      f.write('%s=%s\n' % (k, clean))


def cached_check(old, version, patches_tree):
  """Reuse a complete patch-check result from the issue marker if patches didn't change."""
  if not old or old.get('patches') != patches_tree:
    return None
  raw = (old.get('checks') or {}).get(version)
  if not raw:
    return None
  res = (int(raw['total']), [tuple(b) for b in raw['bad']])
  return res if check_complete(res) else None


def upsert_issue(issue, label, color, desc, title, body, comment=None, dry_run=False):
  if dry_run:
    print('=== ISSUE [%s] ===' % label)
    print(title)
    print(body)
    if comment:
      print('[comment]', comment)
    return
  if issue is None:
    gh('label', 'create', label, '--color', color, '--description', desc, '--force')
    gh('issue', 'create', '--title', title, '--label', label, '--body-file', '-', stdin=body)
    return
  gh('issue', 'edit', str(issue['number']), '--title', title, '--body-file', '-', stdin=body)
  if comment:
    gh('issue', 'comment', str(issue['number']), '--body', comment)


def cmd_check(args):
  pin = args.pin or (ROOT / 'CHROMIUM_VERSION').read_text().strip()
  releases = fetch_releases()
  if not any(r.milestone == milestone(pin) for r in releases):
    sys.exit(
        'chromiumdash lists no M%d Android release in Beta or Stable; '
        'not touching tracking issues' % milestone(pin)
    )

  patches_tree = git_output('rev-parse', 'HEAD:patches')
  repo_hash = compute_repo_hash()
  is_manual = (
      os.environ.get('GITHUB_EVENT_NAME') == 'workflow_dispatch'
      or args.force_build
      or bool(args.target)
  )

  # 1. Early-warning Next Beta issue (report-only; never blocks/fails).
  try:
    update_next_beta_issue(args, pin, releases, patches_tree)
  except Exception as e:  # pylint: disable=broad-except
    print('update_next_beta_issue failed (non-fatal): %r' % (e,), file=sys.stderr)

  # 2. Main Chromium update check & auto-nightly decision.
  if args.target:
    now_ms = int(time.time() * 1000)
    matched = [r for r in releases if r.version == args.target]
    rel = matched[0] if matched else Release(args.target, 'Manual', now_ms)
    key = 'milestone' if rel.milestone > milestone(pin) else 'point'
    targets = {key: rel}
  else:
    targets = pick_targets(pin, releases)

  issue = find_issue(args.dry_run)
  print(
      'pin %s; point release: %s; new milestone: %s'
      % (
          pin,
          targets['point'].version if 'point' in targets else '-',
          targets['milestone'].version if 'milestone' in targets else '-',
      )
  )

  if not targets:
    if issue:
      gh(
          'issue',
          'close',
          str(issue['number']),
          '--comment',
          'Bone is on %s, the newest Android release of M%d, and no newer '
          'milestone is at Stable.' % (pin, milestone(pin)),
          dry_run=args.dry_run,
      )
    write_output({
        'build': 'false',
        'target_version': '',
        'target_kind': '',
        'repo_hash': repo_hash,
        'has_unbuilt_conflict': 'false',
        'fail_check': 'false',
        'fail_reason': '',
    })
    return 0

  state = state_of(pin, targets, patches_tree, repo_hash)
  old = marker_state(issue['body']) if issue else None
  old_attempted = (old or {}).get('attempted') or {}
  # Keep only failed-attempt records matching the current repo_hash and active targets.
  active_versions = {r.version for r in targets.values()}
  attempted = {
      v: rec
      for v, rec in old_attempted.items()
      if v in active_versions and rec.get('repo') == repo_hash
  }

  checks = {}
  for rel in targets.values():
    reused = None if args.force_build else cached_check(old, rel.version, patches_tree)
    if reused is not None:
      print('Reusing cached patch check for %s: %s' % (rel.version, summarize_check(reused)))
      checks[rel.version] = reused
    else:
      checks[rel.version] = check_with_retries(rel.version)

  # Pick highest-priority candidate whose patches pass and hasn't already failed build at repo_hash.
  target_version = ''
  target_kind = ''
  for kind in ('milestone', 'point'):
    rel = targets.get(kind)
    if rel is None:
      continue
    if not check_passed(checks.get(rel.version)):
      continue
    prev = attempted.get(rel.version)
    if prev and prev.get('status') == 'failed' and not args.force_build:
      print(
          'Skipping auto-build for %s: already failed at repo %s (%s)'
          % (rel.version, repo_hash, prev.get('run_url', ''))
      )
      continue
    target_version = rel.version
    target_kind = kind
    break

  # Check if any other target (e.g. a newer Stable milestone while we only build a point release)
  # failed patches or previously failed a build.
  unbuilt_reasons = []
  for kind in ('milestone', 'point'):
    rel = targets.get(kind)
    if rel is None or rel.version == target_version:
      continue
    chk = checks.get(rel.version)
    if check_complete(chk) and chk[1]:
      unbuilt_reasons.append(
          '%s (%s): %d patch conflict(s)' % (rel.version, kind, len(chk[1]))
      )
    elif (attempted.get(rel.version) or {}).get('status') == 'failed':
      unbuilt_reasons.append(
          '%s (%s): auto-build failed at repo %s'
          % (rel.version, kind, repo_hash)
      )

  already_reported = same_issue(old, state)
  has_new_failure = bool(unbuilt_reasons) and (not already_reported or is_manual)
  # If we are building another target right now (e.g. a clean point release while
  # a newer milestone has patch conflicts), keep the build run green so its 14-day
  # warm base stays trusted, and mark notified=False so the next check run fails
  # quickly (~1 min) and notifies about the remaining milestone conflict.
  fail_check = (not target_version) and has_new_failure
  marker = marker_of(
      state, checks, attempted, notified=(not bool(target_version) or not unbuilt_reasons)
  )
  title = title_for(targets)
  body = render_body(
      pin,
      targets,
      checks,
      attempted,
      marker,
      current_run_url(),
      building_version=target_version,
  )
  write_summary(title, body)

  should_update_issue = (
      not already_reported
      or bool(target_version)
      or args.force_build
      or (old is None)
  )
  if should_update_issue:
    comment = None
    if issue is not None:
      if old is None or (old.get('point'), old.get('milestone')) != (
          state['point'],
          state['milestone'],
      ):
        comment = 'New Android Chromium release detected: ' + title.split(': ', 1)[1]
    upsert_issue(
        issue,
        LABEL,
        '4285F4',
        'Chromium has a newer Android release to take',
        title,
        body,
        comment=comment,
        dry_run=args.dry_run,
    )
  else:
    print('Same state as last completed run; issue unchanged.')

  fail_reason = '; '.join(unbuilt_reasons)

  print(
      'Decision: build=%s target=%s (%s) fail_check=%s reason=%s'
      % (
          bool(target_version),
          target_version or '-',
          target_kind or '-',
          fail_check,
          fail_reason or '-',
      )
  )
  write_output({
      'build': 'true' if target_version else 'false',
      'target_version': target_version,
      'target_kind': target_kind,
      'repo_hash': repo_hash,
      'fail_check': 'true' if fail_check else 'false',
      'fail_reason': fail_reason,
  })
  return 0


def cmd_record_failure(args):
  version = args.version
  repo_hash = args.repo_hash
  stage = args.stage
  run_url = current_run_url()
  pin = (ROOT / 'CHROMIUM_VERSION').read_text().strip()
  patches_tree = git_output('rev-parse', 'HEAD:patches')
  releases = fetch_releases()
  targets = pick_targets(pin, releases)
  if version not in {r.version for r in targets.values()}:
    matched = [r for r in releases if r.version == version]
    rel = matched[0] if matched else Release(version, 'Android', int(time.time() * 1000))
    targets['milestone' if rel.milestone > milestone(pin) else 'point'] = rel

  issue = find_issue(args.dry_run)
  old = marker_state(issue['body']) if issue else None
  attempted = dict((old or {}).get('attempted') or {})
  attempted[version] = {
      'repo': repo_hash,
      'status': 'failed',
      'stage': stage,
      'run_url': run_url,
  }
  checks = {}
  for rel in targets.values():
    cached = cached_check(old, rel.version, patches_tree)
    checks[rel.version] = cached

  state = state_of(pin, targets, patches_tree, repo_hash)
  marker = marker_of(state, checks, attempted)
  # Even if a cached check wasn't stored yet, mark complete so we don't loop-build.
  marker['complete'] = True
  title = title_for(targets)
  body = render_body(pin, targets, checks, attempted, marker, run_url)
  comment = (
      'Auto-update build for Chromium **%s** failed at `%s` ([Actions run](%s)). '
      '`main` and `nightly` were left untouched. Push a fix (or dispatch with '
      '`force_build=true`) to retry.' % (version, stage, run_url)
  )
  upsert_issue(
      issue,
      LABEL,
      '4285F4',
      'Chromium has a newer Android release to take',
      title,
      body,
      comment=comment,
      dry_run=args.dry_run,
  )
  write_summary('Auto-update failed for Chromium %s' % version, comment)
  return 0


def cmd_record_success(args):
  version = args.version
  run_url = current_run_url()
  repo = os.environ.get('GITHUB_REPOSITORY', '')
  server = os.environ.get('GITHUB_SERVER_URL', 'https://github.com')
  nightly_url = '%s/%s/releases/tag/nightly' % (server, repo) if repo else ''
  releases = fetch_releases()
  targets = pick_targets(version, releases)
  issue = find_issue(args.dry_run)

  note = (
      'Auto-updated `CHROMIUM_VERSION` to **%s** and published a fresh '
      '[`nightly`](%s) APK ([Actions run](%s)).' % (version, nightly_url, run_url)
  )
  if not targets:
    if issue:
      gh(
          'issue',
          'close',
          str(issue['number']),
          '--comment',
          note,
          dry_run=args.dry_run,
      )
    write_summary('Auto-updated to Chromium %s' % version, note)
    return 0

  # A newer milestone still remains (we auto-shipped a point release).
  patches_tree = git_output('rev-parse', 'HEAD:patches')
  repo_hash = compute_repo_hash()
  old = marker_state(issue['body']) if issue else None
  attempted = {
      v: rec
      for v, rec in ((old or {}).get('attempted') or {}).items()
      if v in {r.version for r in targets.values()}
      and rec.get('repo') == repo_hash
  }
  checks = {
      r.version: cached_check(old, r.version, patches_tree)
      for r in targets.values()
  }
  state = state_of(version, targets, patches_tree, repo_hash)
  # Mark notified=False so the next scheduled check fails quickly (~1 min) and
  # notifies about the remaining newer milestone without invalidating this run's
  # warm 14-day incremental base.
  marker = marker_of(state, checks, attempted, notified=False)
  title = title_for(targets)
  body = render_body(version, targets, checks, attempted, marker, run_url)
  upsert_issue(
      issue,
      LABEL,
      '4285F4',
      'Chromium has a newer Android release to take',
      title,
      body,
      comment=note,
      dry_run=args.dry_run,
  )
  write_summary('Auto-updated to Chromium %s (newer milestone remains)' % version, note)
  return 0


def update_next_beta_issue(args, pin, releases, patches_tree):
  beta = pick_next_beta(pin, releases)
  issue = find_issue(args.dry_run, NEXT_LABEL)
  old = marker_state(issue['body'], 'chromium-next-beta') if issue else None
  if beta is None:
    print('no next-milestone Android Beta')
    stable_top = max(
        (r.milestone for r in releases if r.channel == 'Stable'), default=0
    )
    if (
        issue
        and old
        and old.get('milestone') is not None
        and old['milestone'] <= max(milestone(pin), stable_top)
    ):
      gh(
          'issue',
          'close',
          str(issue['number']),
          '--comment',
          'M%d is at Stable or behind the pin now and no later Beta exists; '
          'the `chromium-update` issue takes it from here.' % old['milestone'],
          dry_run=args.dry_run,
      )
    return

  print('next-milestone Android Beta: %s' % beta.version)
  if (
      old
      and old.get('complete') is True
      and old.get('version') == beta.version
      and old.get('patches') == patches_tree
  ):
    print('Next-beta check unchanged; skipping.')
    return

  check = check_with_retries(beta.version)
  marker = next_beta_marker(beta, patches_tree, check)
  body = render_next_beta_body(pin, beta, check, marker, current_run_url())
  title = next_beta_title(beta, check)
  write_summary(title, body)
  comment = None
  if issue is not None:
    if old is None or old.get('milestone') != beta.milestone:
      comment = 'M%d is the next milestone now: %s' % (beta.milestone, title)
    elif check_complete(check) and old.get('failing') != marker['failing']:
      comment = (
          'Failing patches changed: '
          + ', '.join('`%s`' % f for f in marker['failing'])
          if marker['failing']
          else 'No patch conflicts with %s any more.' % beta.version
      )
  upsert_issue(
      issue,
      NEXT_LABEL,
      'FBCA04',
      "Report only: do Bone's patches apply to the next milestone's Beta?",
      title,
      body,
      comment=comment,
      dry_run=args.dry_run,
  )


def main(argv=None):
  parser = argparse.ArgumentParser(description=__doc__.split('\n')[0])
  sub = parser.add_subparsers(dest='cmd')

  p_check = sub.add_parser('check', help='Check chromiumdash & decide auto-build')
  p_check.add_argument('--dry-run', action='store_true')
  p_check.add_argument('--pin', help='Override CHROMIUM_VERSION for testing')
  p_check.add_argument('--force-build', action='store_true')
  p_check.add_argument('--target', default='', help='Explicit Chromium version to test')

  p_fail = sub.add_parser('record-failure', help='Record failed auto-build on issue')
  p_fail.add_argument('--version', required=True)
  p_fail.add_argument('--repo-hash', required=True)
  p_fail.add_argument('--stage', default='build')
  p_fail.add_argument('--dry-run', action='store_true')

  p_ok = sub.add_parser('record-success', help='Update/close issue after auto-release')
  p_ok.add_argument('--version', required=True)
  p_ok.add_argument('--dry-run', action='store_true')

  args = parser.parse_args(argv)
  if args.cmd in (None, 'check'):
    if args.cmd is None:
      args = p_check.parse_args([])
    return cmd_check(args)
  if args.cmd == 'record-failure':
    return cmd_record_failure(args)
  if args.cmd == 'record-success':
    return cmd_record_success(args)
  parser.error('unknown command')
  return 2


if __name__ == '__main__':
  sys.exit(main())
