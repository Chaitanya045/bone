# Bone

A gesture-first mobile browser built as a thin layer on upstream Chromium for **Android 15+ (ARM64)**.

One hand, bottom of the screen, everything reachable by a swipe. Full-bleed pages under a monochrome liquid-glass floating dock, a 3-bucket 3D tab switcher, an in-card Control Center, built-in Rust ad blocker, Brave Search by default, background media playback, and zero telemetry unless you opt in.

- **Website:** [bone.sharath.page](https://bone.sharath.page)
- **Releases:** [github.com/tnfssc/bone/releases](https://github.com/tnfssc/bone/releases)

## Demo Video

[![Watch the 30-second Bone v4 Launch Film](docs/media/film-poster.jpg)](https://bone.sharath.page/#film)

> **[Watch the 30s launch film](https://bone.sharath.page/#film)** ([direct MP4](https://bone.sharath.page/demo.mp4)) — or try the interactive Bone v4 simulator live at **[bone.sharath.page](https://bone.sharath.page)**.

## Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/media/01-browse.png" width="180" alt="Full-bleed browsing with floating liquid-glass dock" /><br /><sub><b>Floating Glass Dock</b></sub></td>
    <td align="center"><img src="docs/media/02-search.png" width="180" alt="120Hz keyboard-synced bottom search" /><br /><sub><b>120Hz Search</b></sub></td>
    <td align="center"><img src="docs/media/03-switcher.png" width="180" alt="3D 3-bucket tab switcher" /><br /><sub><b>3D Tab Switcher</b></sub></td>
    <td align="center"><img src="docs/media/04-control-center.png" width="180" alt="Edge-to-edge Control Center sheet" /><br /><sub><b>Control Center</b></sub></td>
    <td align="center"><img src="docs/media/05-settings.png" width="180" alt="In-card sliding Settings page" /><br /><sub><b>In-Card Settings</b></sub></td>
  </tr>
</table>

## Download & Auto-Updates

- **Direct APK (Android 15+, ARM64):** [`bone-arm64-v8a.apk`](https://github.com/tnfssc/bone/releases/latest/download/bone-arm64-v8a.apk)
- **Install & auto-update with [Obtainium](https://obtainium.imranr.dev/):**
  - **[Add Bone to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fapp%2F%7B%22id%22%3A%22org.bone.browser%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Ftnfssc%2Fbone%22%2C%22author%22%3A%22tnfssc%22%2C%22name%22%3A%22Bone%22%2C%22additionalSettings%22%3A%22%7B%7D%22%7D)** — or simply paste `https://github.com/tnfssc/bone` into Obtainium (native SemVer version detection works out of the box).
  - **Want nightly builds?** Just turn **Include prereleases** ON for Bone inside Obtainium (nightlies publish as `vX.Y.Z-nightlyN` prereleases with monotonic Android version codes).

## Highlights

- **Floating Liquid-Glass Dock:** Edge-to-edge web pages behind a single floating monochrome glass pill (`[Tabs • domain ↻ ⋯] +`) that glides away on scroll and stays constant in tone across swipes.
- **Gestures & 3-Bucket Switcher:** Swipe sideways on the dock for 1:1 page and domain switching; swipe up for the dark 3D card switcher (`Tabs | Private | Closed`) with pinned tab continuity; flick cards away with a floating frosted-glass Undo toast.
- **Unified In-Card Control Center:** Tap `⋯` for per-site `Shield`, `Darken`, `Desktop`, `Pin`, `Copy Link`, `Share`, `New Private`, `Scan QR`, and zero-shift horizontal in-card slides for **History**, **Downloads**, and **Settings** — with a continuous card-to-pill morph on swipe-down dismiss.
- **120Hz Keyboard-Synced Search:** Bone-owned search overlay locked pixel-for-pixel to Android's IME via `InsetObserver`, with inline URL autocompletion and closest matches stacked above your thumb.
- **Built-in Ad & Malware Blocker:** Powered by `adblock-rust` with EasyList, EasyPrivacy, uBlock Origin, Brave, and URLHaus lists (cosmetic filtering + YouTube scriptlets + automatic list updates).
- **Privacy & Opt-In Defaults:** Brave Search by default; search suggestions, page preloading, third-party cookies, hyperlink auditing, Google sign-in, Discover feed, and usage/crash telemetry are all off by default.
- **Background Playback:** Audio and video keep playing with the screen locked or Bone backgrounded.

## Building from Source

```sh
scripts/sync.sh                                # fetch Chromium at CHROMIUM_VERSION
scripts/apply_patches.sh apply                 # link //bone and apply hook patches
scripts/apply_branding.sh                      # apply Bone name and geometric icon
scripts/build.sh rel-arm64 chrome_public_apk   # build release ARM64 APK (dev-arm64 for dev)
```

See [docs/REBASE.md](docs/REBASE.md) and [docs/BRANDING.md](docs/BRANDING.md) for architecture and maintenance details.

## Publishing an Obtainium-Compatible Release

**Automatic via GitHub Actions (recommended):** push a SemVer tag (`git tag v0.3.0 && git push origin v0.3.0`) or create a release on GitHub—`.github/workflows/release.yml` automatically builds `bone-arm64-v8a.apk` on free runners (reusing the warm incremental base from `android-nightly.yml`) and attaches `bone-arm64-v8a.apk` + `SHA256SUMS.txt`.

**Manual local release:**

```sh
scripts/release.sh v0.3.0 out/bone-rel-arm64.apk
```

Every release uses a clean SemVer tag (`vX.Y.Z`), stays non-prerelease, and attaches `bone-arm64-v8a.apk` plus `SHA256SUMS.txt`.

## License

Bone's own code is MIT ([LICENSE](LICENSE)). Bundled third-party components and filter lists retain their own licenses.
