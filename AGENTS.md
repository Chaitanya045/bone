# AGENTS.md — Bone

## What Bone is

A gesture-first mobile browser on Chromium. Android 15+ (API 35+, ARM64 only) first; iPhone may follow. One hand, bottom of the screen,
everything reachable by a swipe. Ships with an ad blocker and Brave Search as default. Few settings: a default set of
things that work, not a feature list. The bar to clear is Arc Search (on iPhone, which was the better one); see
[gestures/arc-baseline.md](.agents/notes/gestures/arc-baseline.md).

Open source. Bone's own code is MIT; picked third-party patches and bundled filter lists keep their own licences,
which decide the licence of the shipped APK.

The team is the owner plus agents.

## How it is built

Bone is a thin layer on plain upstream Chromium, same model as the owner's desktop browser Koan
(`~/Code/koan`, read its AGENTS.md for the reasoning; it applies here):

- `CHROMIUM_VERSION` pins the upstream release. `scripts/sync.sh` fetches it into `chromium/` (gitignored).
- `src/` is Bone's own code, linked into the checkout as GN `//bone`.
- `patches/<upstream path>.patch` holds one hook patch per upstream file, managed by `scripts/apply_patches.sh`
  (`apply`, `check`, `reverse`, `export`).
- `config/args/*.gn` are build profiles for `scripts/build.sh`.
- `scripts/apply_branding.sh` renames Chrome/Chromium to Bone in upstream strings and draws the icons from
  `branding/mark.svg`, from pristine copies, failing when upstream moved what it expects. Generated, never in
  `patches/`. See `docs/BRANDING.md`.

From nothing to an APK, in order (details and the rebase procedure in `docs/REBASE.md`):

```sh
scripts/sync.sh                          # Chromium at CHROMIUM_VERSION into chromium/
scripts/apply_patches.sh apply           # links //bone, applies hook patches
scripts/apply_branding.sh                # Bone name and icons
scripts/build.sh dev-arm64 chrome_public_apk  # fetches the adblock Rust crates first; rel-arm64 for release
```

Before `sync.sh` or `apply_patches.sh reverse`, run `scripts/apply_branding.sh --revert`. After editing upstream
files in `chromium/src`, `scripts/apply_patches.sh export` (not during a build) writes them back to `patches/`.
- `design/prototype/gestures.html` is the interactive gesture prototype; see
  [gestures/prototype.md](.agents/notes/gestures/prototype.md).

Chromium ships a milestone every two weeks, and every upstream line Bone touches is paid for again at each one. So
configuration (GN arg, feature override, pref default) beats code, an upstream extension point beats a patch, and a
patch that is needed is a short call into `//bone`, never copied upstream logic. Patches picked from other projects
(Vanadium, Cromite, Brave, ungoogled-chromium) are the exception: keep them unchanged with source and reason, so a
break is fixed by taking the source's refreshed copy.

Feel is the product: motion follows the finger, is interruptible, preserves visual continuity (see
[gestures/continuity-principles.md](.agents/notes/gestures/continuity-principles.md) — never flash, dim, or recolor
a surface mid-gesture), and is judged on a device in motion, not from screenshots or from code that compiles.

## Working here

- Everything lives in this directory, including the Chromium checkout and build output.
- Agent memory is `.agents/notes/<feature>/<slug>.md`, one fact per file. Read a feature's notes before touching
  it; write decisions and findings there in the same change. Start with
  [engine/decision-patched-chromium.md](.agents/notes/engine/decision-patched-chromium.md).
- Research notes mark what was read in source versus inferred. When a note and the code disagree, the code wins;
  fix the note.
- `reference/` (gitignored) holds third-party APKs, recordings and screenshots for study. Never commit them.
- Scratch goes in `.tmp/` with unique names.
- A full build takes hours on this machine (8 cores, 30 GB RAM). Check Chromium APIs against the pinned source
  before spending one, and don't run `apply_patches.sh` or `sync.sh` while a build is running.
- Never commit or push unless asked.
