---
name: Product design values and locked Bone UI v3 spec (2026-12-16)
description: Owner's locked Bone UI v3 feature & gesture decisions — unified 54dp dock, zero-delay swipe-up Scan QR, non-clipping 3D stacked horizontal cards, Arc-desktop-style pinned tabs, tightened Control Center, and Settings-only auto-close
---

Decided by owner across 2026-12-15 and 2026-12-16 (voice specs + interactive mockup iterations).

## Core Values

1. **Zero customization UI bloat — one opinionated default.**
   - Do NOT build toolbar editors, tab-bar editors, menu customizers, or layout pickers into the browser UI.
   - Ship one rock-solid default experience tuned for the owner.
   - Customization comes later through an AI/agent layer (user prompts the agent; agent edits JSON config).
2. **Gestures are the product.**
   - Everything is finger-driven, interruptible, and spring-animated in the thumb zone.
3. **Core browsing experience first — no feature dump.**

## Locked Bone UI v3 Spec (Implemented in `design/prototype/gestures.html` & `src/android/`)

1. **Unified 54dp Floating Glass Dock (`BoneDockView` / `BoneChromeView`):**
   - `[ Tabs | shield dot + pin glyph + domain | Reload/Fwd | ••• ]` + detached 54dp Vermilion `#E8612D` (`#8B5CF6` in Private mode) `+` circle.
   - Adaptive light / dark / Private frosted glass; integrated bottom loading bar; scroll-collapse; downward swipe manual hide; 2-finger swipe-up InputVizard reveal.
2. **Zero-Delay Swipe-Up on `+` → Scan QR:**
   - No long-press delay. Touch down on `+` (in either browsing dock or switcher bar) and swipe up: frosted `Scan QR` pill blooms right above `+`, snaps Vermilion with armed haptic at `-44dp`, release opens camera QR scanner immediately. Normal tap on `+` still opens New Tab Search.
3. **Non-Clipping 3D Stacked Horizontal Cards Switcher (`BoneSwitcherLayout` / `BoneSwitcherSceneLayer`):**
   - Dynamic left/right anchor (`lerp(-44u, +44u, u)`), C¹ peel-out arc (`92u * sin(π|d|)^1.35`) so outgoing and incoming cards smoothly sweep around each other at `|d|=0.5` without clipping, depth scaling (`0.91^|d|`), 2D horizontal foreshortening (`scaleX = scaleY * cos(ry)` — strictly 2D because `cc::slim::Layer::SetTransform` CHECKs `Is2dTransform()`), depth dimming, strict back-to-front draw order, front-to-back hit-testing, flick-up-to-close + Undo.
   - Bottom 54dp switcher bar: `[ Tabs | Private | Closed ]` + detached `+` circle (with swipe-up Scan QR).
   - `Closed` bucket: frosted scrollable list backed by Chromium's `RecentlyClosedBridge` with 1-tap foreground restore.
4. **Arc-Desktop-Style Pinned Tabs (Unified Pinned Tabs + Bookmarks — `BonePinStore` / `BonePinDockView`):**
   - No separate Bookmarks drawer.
   - **Side-scrollable bottom Pinned Dock** inside the switcher (`PINS  <live> LIVE · <total>` + horizontally scrollable 56×56dp rounded glass tiles — **NOT pull-up-able**).
   - Sleeping (dimmed) vs Live (bright + Vermilion dot). Tap wakes or jumps to live tab; flick up on a live tile closes & resets tab while **keeping the pin intact**; long-press → `Reset to Pinned URL` / `Close Tab (Keep Pin)` / `Unpin Site`.
   - Same compact **side-scrollable pinned row** sits directly above the search pill when Search opens with an empty query (hides as soon as the user types).
5. **Tightened Control Center Bottom Card (`•••` — `BoneControlCenter`):**
   - Swipe-down-to-dismiss frosted card replacing Chrome's legacy kebab menu on phones.
   - Header: favicon + domain + title + `Copy` + `Share`.
   - 2×2 quick toggles: `Ad Shield` (`Active` / `Paused` — **NO live blocked count ever**), `Darken Sites`, `Desktop Site`, `Pin Tab` / `Pinned`.
   - Action rows: `Find in Page`, `Open in <App>` (**ONLY shown inside Control Center when a non-browser installed Android app handles the URL — NEVER inline**), `Scan QR Code`.
   - Footer: `History` · `Downloads` · `Settings`.
6. **Settings-Only Auto-Close Inactive Tabs (`BoneSettings` / `BonePinStore`):**
   - Lives strictly under `Settings → Tabs` (`Off / 30 days / 60 days / 90 days`, default `30 days`).
   - Quietly closes stale unpinned regular tabs on startup; pinned tabs never expire. Chromium's conflicting 7-day `archive_settings_entrypoint` is hidden.
7. **Explicitly Cut / Deferred:**
   - Element Zapper: **CUT**.
   - Live Adblock Count: **NEVER**.
   - Inline Open-in-App banner: **NO**.
   - Reader Mode: **DEFERRED**.
