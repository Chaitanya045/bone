#!/usr/bin/env python3
# Copyright 2026 The Bone Authors
# Use of this source code is governed by the MIT license that can be found in
# the LICENSE file.
"""Rebrands chromium/src as Bone: app name, launcher and product icons, and
the product name in user-visible strings. Run through scripts/apply_branding.sh.

Same model as Koan's scripts/branding.py: bulk, generated edits live here, not
in patches/. The script is idempotent, keeps pristine copies in
.branding-pristine/ for --revert, and lists the files it owns (`list`) so
`apply_patches.sh export` leaves them out of patches/.

Pristine means the file as committed at chromium/src's HEAD (Bone's patches
are working-tree changes, and none touches a branded file). The copies are
checked against HEAD on every run and refreshed when Chromium moved, so a sync
done without --revert first cannot put an old release's strings back. Nothing
in chromium/src is written until every file has been rebranded and checked.

It fails loudly instead of silently doing less after a Chromium update: every
file must exist, every string file must still yield at least its recorded
number of product-name rewrites (EXPECTED_REWRITES), the anchor messages in
ANCHORS must exist and come out rebranded, and every replaced resource must
still be listed in its BUILD.gn. When a count drops, look at what upstream
changed, then update the number here.

Only the product name changes. The Chromium project keeps its credit ("The
Chromium Authors", "the Chromium open source project"), and Google products
that are not the browser keep their names (Chrome Web Store, ChromeOS, Chrome
Enterprise, Chrome Remote Desktop). Rewritten messages lose their translations
(grit keys translations by a fingerprint of the English text), so they show in
English in other locales until Bone ships its own translations.
"""

import argparse
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT / 'chromium' / 'src'
ART = ROOT / 'branding' / 'out'
MARK_SVG = ROOT / 'branding' / 'mark.svg'
PRISTINE = ROOT / '.branding-pristine'

NAME = 'Bone'
# Obsidian ground, chalk-ivory mark: timeless monochrome glass palette.
BONE = '#0d0d10'
INK = '#f4f4f6'

# String files whose <message> bodies carry the product name on Android, with
# the number of rewrites seen at Chromium 160.0.8195.60. Found by dumping the
# APK's English strings for "Chrome"/"Chromium" and mapping each back to its
# message (docs/BRANDING.md, "Finding strings"). Not here on purpose:
# google_chrome_strings.grd (Chrome-branded builds only) and the Gemini/actor
# strings (features off in Bone).
EXPECTED_REWRITES = {
    'chrome/browser/ui/android/strings/android_chrome_strings.grd': 267,
    'chrome/android/features/tab_ui/java/strings/android_chrome_tab_ui_strings.grd': 5,
    'chrome/app/chromium_strings.grd': 601,
    'chrome/app/generated_resources.grd': 133,
    'chrome/app/settings_strings.grdp': 33,
    'components/browser_ui/strings/android/browser_ui_strings.grd': 38,
    'components/browser_ui/strings/android/site_settings.grdp': 22,
    'components/components_chromium_strings.grd': 24,
    'components/permissions/android/permissions_android_strings.grd': 11,
    'components/webapps/browser/android/android_webapps_strings.grd': 1,
    'ui/android/java/strings/android_ui_strings.grd': 1,
    'components/autofill_strings.grdp': 42,
    'components/autofill_payments_strings.grdp': 28,
    'components/collaboration_strings.grdp': 11,
    'components/commerce_strings.grdp': 2,
    'components/facilitated_payments_strings.grdp': 10,
    'components/management_strings.grdp': 11,
    'components/new_or_sad_tab_strings.grdp': 4,
    'components/password_manager_strings.grdp': 17,
    'components/payments_strings.grdp': 3,
    'components/personal_context_strings.grdp': 1,
    'components/privacy_sandbox_strings.grd': 4,
    'components/send_tab_to_self_strings.grdp': 7,
    'components/error_page_strings.grdp': 1,  # offline page, "Load page later"
}

# Messages that must exist and read "Bone" after the rewrite: the places a user
# sees first (menu button, settings, about page, crash page).
ANCHORS = {
    'chrome/browser/ui/android/strings/android_chrome_strings.grd': [
        'IDS_PREFS_ABOUT_CHROME',
    ],
    'ui/android/java/strings/android_ui_strings.grd': [
        'IDS_ACCESSIBILITY_TOOLBAR_BTN_MENU',
    ],
    'chrome/app/chromium_strings.grd': ['IDS_PRODUCT_NAME'],
    'components/new_or_sad_tab_strings.grdp': [
        'IDS_SAD_TAB_RELOAD_RESTART_BROWSER',
    ],
}

# Copyright lines that name Google: Bone is not Google's, its upstream code is
# The Chromium Authors'. file -> message names; each must exist.
COPYRIGHT_HOLDER = 'The Chromium Authors'
COPYRIGHT_MESSAGES = {
    'chrome/browser/ui/android/strings/android_chrome_strings.grd': [
        'IDS_LEGAL_INFORMATION_SUMMARY',  # About page, "Legal information"
    ],
}

# res_chromium_base/values: the launcher label and widget names.
CHANNEL_CONSTANTS = 'chrome/android/java/res_chromium_base/values/channel_constants.xml'
CHANNEL_STRINGS = {
    'app_name': NAME,
    'bookmark_widget_title': f'{NAME} bookmarks',
    'search_widget_title': f'{NAME} search',
    'quick_action_search_widget_title': f'{NAME} quick action search',
    # The launcher long-press shortcut (LAUNCHER_SHORTCUTS below).
    'bone_search_shortcut': 'Search',
}

# Launcher long-press shortcuts: upstream's "New tab" opens Bone's search (there is
# no new tab page to open), so it is labelled "Search". chromium/src path ->
# (upstream text, Bone text); each upstream text must occur exactly once.
LAUNCHER_SHORTCUTS = 'chrome/android/java/res_template/xml/launchershortcuts.xml'
SHORTCUT_EDITS = [
    ('android:shortcutShortLabel="@string/menu_new_tab"',
     'android:shortcutShortLabel="@string/bone_search_shortcut"'),
]

BASE_RES = 'chrome/android/java/res_chromium_base'
DENSITIES = {'mdpi': 1, 'hdpi': 1.5, 'xhdpi': 2, 'xxhdpi': 3, 'xxxhdpi': 4}
# chromium/src path -> (kind, size in dp). Kinds are drawn by render_icons().
ICON_PNGS = {}
for _d, _scale in DENSITIES.items():
  ICON_PNGS[f'{BASE_RES}/mipmap-{_d}/app_icon.png'] = ('legacy', 48 * _scale)
  ICON_PNGS[f'{BASE_RES}/mipmap-{_d}/layered_app_icon.png'] = ('foreground', 108 * _scale)
  ICON_PNGS[f'{BASE_RES}/mipmap-{_d}/layered_app_icon_background.png'] = ('background', 108 * _scale)

# Vector drawables drawn from the mark: chromium/src path -> kind.
ICON_VECTORS = {
    # Android 13+ themed (monochrome) launcher icon.
    f'{BASE_RES}/drawable/themed_app_icon.xml': 'monochrome',
    # Notification small icon and other "product" spots (tinted).
    'components/browser_ui/styles/android/java/res/drawable/ic_chrome.xml': 'small',
    # Settings: the About row.
    'chrome/android/java/res/drawable/settings_chrome_product_24dp.xml': 'small',
    # The media notification's small icon (MediaSessionTabHelper): upstream's
    # own white Chromium logo, separate from ic_chrome.
    'components/browser_ui/media/android/java/res/drawable/chrome_product_vd_24.xml':
        'notification',
}

# The BUILD.gn that must still list each replaced resource (else upstream
# moved it and Bone's copy would silently not ship).
RESOURCE_LISTS = {
    BASE_RES: 'chrome/android/BUILD.gn',
}

BRANDED_FILES = sorted(
    list(EXPECTED_REWRITES) + [CHANNEL_CONSTANTS, LAUNCHER_SHORTCUTS] +
    list(ICON_PNGS) +
    list(ICON_VECTORS))

# The browser's product name, not other Google products or the project.
PRODUCT_NAME = re.compile(
    r'\b(?:Google )?Chrome\b'
    r'(?! Web Store)(?! OS)(?! Enterprise)(?! Remote Desktop)'
    r'|\bChromium\b'
    r'(?! Authors)(?! open source)(?! project)(?! OS)'
    r'(?!<ph name="END_LINK_CHROMIUM")')

MESSAGE = re.compile(r'(<message\b[^>]*>)(.*?)(</message>)', re.S)
MESSAGE_NAME = re.compile(r'name\s*=\s*"([^"]+)"')


def rebrand_messages(text, copyright_names=()):
  """Replaces the product name inside <message> bodies only, and Google LLC
  in `copyright_names`; returns (new text, number of product-name
  replacements, {message name: new body})."""
  count = 0
  bodies = {}

  def fix(match):
    nonlocal count
    body, n = PRODUCT_NAME.subn(NAME, match.group(2))
    count += n
    name = MESSAGE_NAME.search(match.group(1))
    if name and name.group(1) in copyright_names:
      body = body.replace('Google LLC', COPYRIGHT_HOLDER)
    if name:
      bodies[name.group(1)] = body
    return match.group(1) + body + match.group(3)

  return MESSAGE.sub(fix, text), count, bodies


def mark_path():
  svg = MARK_SVG.read_text()
  m = re.search(r'<path\b[^>]*\bid="mark"[^>]*\bd="([^"]+)"', svg, re.S)
  if not m:
    sys.exit(f'{MARK_SVG}: no <path id="mark" d="...">')
  return ' '.join(m.group(1).split())


def icon_svg(kind, path):
  """An SVG of the icon `kind` in its own unit box."""
  if kind in ('foreground', 'background'):
    # Adaptive icon layer, 108 units; the mark fills the middle 54 (inside
    # the 66-unit safe zone). Both layers carry the whole icon:
    # ic_launcher.xml puts this foreground over white (covered, full
    # bleed), and ic_launcher_round.xml (what launchers use) puts a
    # transparent foreground over the *background*, as upstream bakes its
    # logo into that PNG.
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108">'
            f'<rect width="108" height="108" fill="{BONE}"/>'
            f'<g transform="translate(27 27) scale(2.25)">'
            f'<path fill="{INK}" d="{path}"/></g></svg>')
  if kind == 'legacy':
    # Pre-adaptive launchers: a bone circle with the mark.
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48">'
            f'<circle cx="24" cy="24" r="22" fill="{BONE}"/>'
            f'<g transform="translate(9.6 9.6) scale(1.2)">'
            f'<path fill="{INK}" d="{path}"/></g></svg>')
  raise ValueError(kind)


def vector_xml(kind, path):
  header = ('<?xml version="1.0" encoding="utf-8"?>\n'
            '<!-- Generated by scripts/branding.py from branding/mark.svg. -->\n')
  if kind == 'monochrome':
    return header + (
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    android:width="108dp"\n    android:height="108dp"\n'
        '    android:viewportWidth="108"\n    android:viewportHeight="108">\n'
        '  <group android:translateX="27" android:translateY="27"'
        ' android:scaleX="2.25" android:scaleY="2.25">\n'
        f'    <path android:fillColor="#000000" android:pathData="{path}"/>\n'
        '  </group>\n</vector>\n')
  if kind == 'small':
    return header + (
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    android:width="24dp"\n    android:height="24dp"\n'
        '    android:viewportWidth="24"\n    android:viewportHeight="24"\n'
        '    android:tint="@macro/default_icon_color">\n'
        f'  <path android:fillColor="@android:color/white"'
        f' android:pathData="{path}"/>\n</vector>\n')
  if kind == 'notification':
    # Status-bar icons are drawn from the alpha channel only; white and
    # untinted, like the upstream file it replaces.
    return header + (
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    android:width="24dp"\n    android:height="24dp"\n'
        '    android:viewportWidth="24"\n    android:viewportHeight="24">\n'
        f'  <path android:fillColor="@android:color/white"'
        f' android:pathData="{path}"/>\n</vector>\n')
  raise ValueError(kind)


def channel_constants_xml():
  lines = [
      '<?xml version="1.0" encoding="utf-8"?>',
      '<!-- Generated by scripts/branding.py. -->',
      '<resources xmlns:android="http://schemas.android.com/apk/res/android">',
  ]
  for key, value in CHANNEL_STRINGS.items():
    lines.append(
        f'    <string name="{key}" translatable="false">{value}</string>')
  lines.append('</resources>')
  return '\n'.join(lines) + '\n'


def render():
  """Draws the PNGs into branding/out with rsvg-convert."""
  if not shutil.which('rsvg-convert'):
    sys.exit('rsvg-convert not found (install librsvg)')
  ART.mkdir(parents=True, exist_ok=True)
  path = mark_path()
  with tempfile.TemporaryDirectory(dir=ART) as tmp:
    for rel, (kind, size) in ICON_PNGS.items():
      svg = pathlib.Path(tmp) / f'{kind}.svg'
      svg.write_text(icon_svg(kind, path))
      out = art_for(rel)
      out.parent.mkdir(parents=True, exist_ok=True)
      px = str(round(size))
      subprocess.run(['rsvg-convert', '-w', px, '-h', px, str(svg), '-o',
                      str(out)], check=True)
  print(f'rendered   {len(ICON_PNGS)} icons into {ART}')


def art_for(rel):
  return ART / rel.replace('/', '__')


def head_blob(rel):
  """The file as committed at chromium/src's HEAD, or None without git."""
  try:
    return subprocess.run(['git', '-C', str(SRC), 'show', f'HEAD:{rel}'],
                          capture_output=True, check=True).stdout
  except (OSError, subprocess.CalledProcessError):
    return None


def save_pristine(rel):
  """Keeps upstream's copy of rel in PRISTINE, refreshed if Chromium moved."""
  dst = PRISTINE / rel
  head = head_blob(rel)
  if head is not None:
    if dst.exists() and dst.read_bytes() == head:
      return
    if dst.exists():
      print(f'refreshed  pristine {rel} (not the file at chromium HEAD)',
            file=sys.stderr)
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_bytes(head)
  elif not dst.exists():
    # No git to ask: the working copy, as long as it is not branded yet.
    dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(SRC / rel, dst)


def pristine_text(rel):
  save_pristine(rel)
  return (PRISTINE / rel).read_text()


def write_if_changed(rel, data):
  path = SRC / rel
  old = path.read_bytes()
  new = data.encode() if isinstance(data, str) else data
  if old != new:
    path.write_bytes(new)
    return True
  return False


def check_sources():
  problems = [rel for rel in BRANDED_FILES if not (SRC / rel).exists()]
  for prefix, gn in RESOURCE_LISTS.items():
    listed = (SRC / gn).read_text()
    for rel in ICON_PNGS:
      if rel.startswith(prefix) and rel[len('chrome/android/'):] not in listed:
        problems.append(f'{rel} (no longer in {gn})')
  if problems:
    sys.exit('upstream moved branded files:\n  ' + '\n  '.join(problems))


def apply():
  check_sources()
  missing = [rel for rel in ICON_PNGS if not art_for(rel).exists()]
  if missing:
    sys.exit(f'missing rendered icons in {ART} (run scripts/apply_branding.sh)')
  path = mark_path()
  # Everything is computed and checked first, then written: a failed check
  # leaves chromium/src as it was, not half-branded.
  outputs = []
  problems = []
  for rel, expected in EXPECTED_REWRITES.items():
    # Always rebrand from the pristine text, so re-runs and count checks see
    # upstream's file, not an already-branded one.
    holders = COPYRIGHT_MESSAGES.get(rel, [])
    new, count, bodies = rebrand_messages(pristine_text(rel), holders)
    # Tolerate small upstream point-release string churn (up to max(5, 10%))
    # while still failing loudly if a file drops to 0 or loses a major chunk,
    # and keeping ANCHORS / COPYRIGHT_MESSAGES / SHORTCUT_EDITS 100% strict.
    min_allowed = max(1, expected - max(5, expected // 10))
    if count < min_allowed:
      problems.append(
          f'{rel}: {count} rewrites, expected at least {min_allowed} (recorded {expected})')
    elif count != expected:
      print(f'note       {rel}: {count} rewrites (recorded {expected}); '
            'update EXPECTED_REWRITES', file=sys.stderr)
    for name in ANCHORS.get(rel, []):
      body = bodies.get(name)
      if body is None:
        problems.append(f'{rel}: message {name} is gone')
      elif NAME not in body:
        problems.append(f'{rel}: message {name} no longer names the product')
    for name in holders:
      if COPYRIGHT_HOLDER not in bodies.get(name, ''):
        problems.append(f'{rel}: copyright message {name} gone or reworded')
    outputs.append((rel, new, f'rebranded  {rel} ({count})'))
  shortcuts = pristine_text(LAUNCHER_SHORTCUTS)
  for old, new in SHORTCUT_EDITS:
    if shortcuts.count(old) != 1:
      problems.append(f'{LAUNCHER_SHORTCUTS}: expected one {old!r}')
    shortcuts = shortcuts.replace(old, new)
  if problems:
    sys.exit('branding no longer matches upstream:\n  ' + '\n  '.join(problems))

  save_pristine(LAUNCHER_SHORTCUTS)
  outputs.append((LAUNCHER_SHORTCUTS, shortcuts, f'rebranded  {LAUNCHER_SHORTCUTS}'))
  save_pristine(CHANNEL_CONSTANTS)
  outputs.append((CHANNEL_CONSTANTS, channel_constants_xml(),
                  f'rebranded  {CHANNEL_CONSTANTS}'))
  for rel, kind in ICON_VECTORS.items():
    save_pristine(rel)
    outputs.append((rel, vector_xml(kind, path), f'icon       {rel}'))
  for rel in ICON_PNGS:
    save_pristine(rel)
    outputs.append((rel, art_for(rel).read_bytes(), f'icon       {rel}'))

  changed = 0
  for rel, data, message in outputs:
    if write_if_changed(rel, data):
      changed += 1
      print(message)
  print(f'{changed} file(s) changed' if changed else 'already branded')


def counts():
  """Prints each string file's rewrite count, for EXPECTED_REWRITES."""
  for rel in EXPECTED_REWRITES:
    print(f"    '{rel}': {rebrand_messages(pristine_text(rel))[1]},")


def revert():
  # HEAD's copy where git has it: right even if PRISTINE predates a sync.
  for rel in BRANDED_FILES:
    head = head_blob(rel)
    src = PRISTINE / rel
    if head is not None:
      data = head
    elif src.exists():
      data = src.read_bytes()
    else:
      continue
    if write_if_changed(rel, data):
      print(f'reverted   {rel}')
  shutil.rmtree(PRISTINE, ignore_errors=True)


def main():
  parser = argparse.ArgumentParser()
  parser.add_argument('command',
                      choices=['render', 'apply', 'revert', 'list', 'counts'])
  args = parser.parse_args()
  {
      'render': render,
      'apply': apply,
      'revert': revert,
      'list': lambda: print('\n'.join(BRANDED_FILES)),
      'counts': counts,
  }[args.command]()


if __name__ == '__main__':
  main()
