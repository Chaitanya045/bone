---
name: Gesture prototype
description: What design/prototype/gestures.html is, the locked Bone UI v3 interaction model it encodes, and how to test it headless
---

`design/prototype/gestures.html` is a self-contained, interactive high-fidelity HTML prototype of Bone's UI & gesture
model. Built 2026-12-09, reworked 2026-12-10 for v2, and finalized to the locked **Bone UI v3** spec on 2026-12-16
(`product/design-values-2026-12-15.md`).

Zero customization UI lives inside the phone frame (single opinionated default; AI/JSON customization comes later).

## Encoded Locked v3 Interactions

- **Unified 54dp Floating Glass Dock:** `[ Tabs | • Domain | Reload/Fwd | ••• ]` + detached 54dp Vermilion (`#E8612D`,
  or Violet `#8B5CF6` in Private) `+` circle. Scroll-collapses cleanly; swipe down manually hides; 2-finger swipe up
  (`Shift + drag up` in desktop sim) reveals.
- **Zero-delay swipe-up on `+` → Scan QR:** dragging up from `+` blooms the frosted `Scan QR` bubble above `+`, snaps
  Vermilion at `-44dp` with armed feedback, and releases straight into the QR scanner (normal tap opens New Tab Search).
- **Non-clipping 3D Stacked Horizontal Cards Switcher:** fanned deck with dynamic anchor (`lerp(-44, +44, u)`), C¹
  peel-out arc (`92 * sin(π|d|)^1.35`) preventing card-to-card clipping at `|d|=0.5`, perspective depth dimming,
  flick-up-to-close + Undo, and bottom `Tabs | Private | Closed` segmented bar + detached `+`.
- **Arc-Desktop-Style Pinned Tabs:** side-scrollable bottom Pinned Dock (`📌 PINS  <live> LIVE · <total>` + 56dp tiles,
  strictly side-scrollable / not pull-up-able) in the switcher, plus the same side-scrollable pinned row right above the
  search bar when Search opens empty. Sleeping vs Live (vermilion dot); flick up on live tile closes & resets while
  keeping pin; long-press shows `Reset to Pinned URL / Close Tab (Keep Pin) / Unpin`.
- **Tightened Control Center (`•••`):** header (`Copy`, `Share`), 2×2 toggles (`Ad Shield` Active/Paused with NO count,
  `Darken Sites`, `Desktop Site`, `Pin Tab`), action rows (`Find in Page`, conditional `Open in <App>` only when an
  installed app handles the URL, `Scan QR Code`), and `History · Downloads · Settings` footer.
- **Settings-Only Auto-Close:** `Off / 30d / 60d / 90d` (default `30d`), never expires pinned tabs.

## Headless Testing

`gestures.html#sim=<steps>` runs named gesture steps on a fake clock (`v3_final_sw`, `v3_final_qr`, `v3_cc_app`,
`v3_search_empty`, `v3_settings`, `sw`, `cc`, `priv`, `closed`, `qr`, `search`, `hidebar`, `reveal2f`, `tabhalf`,
`longclose`). Verified visually via `html_preview` in `.tmp/proto-v3/` with zero console errors.

`design/prototype/bottom-ui-options.html` (2026-12-10) is a separate animated prototype for how the bar and bubble
live with a site's own bottom UI (see [prototype-bottom-ui-options.md](prototype-bottom-ui-options.md)).
