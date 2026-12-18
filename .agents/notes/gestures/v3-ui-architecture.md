---
name: Bone UI v3 Android architecture
description: How Bone UI v3 maps onto Chromium 160 Android with zero additional upstream patches
---

Implemented on pinned Chromium `160.0.8195.35` with only a single 1-line addition to the already-patched
`ToolbarPhone.java` (`shouldDrawLocationBarBackground()` returns false while Bone Search is visible) — every v3 file
lives under `src/android/` and is registered in `src/android/chrome_java_sources.gni` and `src/android/BUILD.gn`.

## Module Map (`src/android/`)

- **`BoneAccent.java`**:
  - Centralized accent preset store (`SharedPreferences("bone_accent_v1")`) exposed in **Settings → Appearance → Accent
    color** (`Glass (Default)`, `Graphite`, `Ocean`, `Emerald`, `Violet`, `Rose`, `Amber`, `Vermilion`).
  - Defaults to translucent frosted **Glass** matching the unified dock (no default orange). Incognito mode retains
    Violet (`#7C3AED`) for instant privacy legibility. Live listeners refresh `BoneDockView`, `BoneChromeView`, and
    `BoneSwitcherLayout` immediately when changed.
- **`BoneDockView.java` + `BoneChromeView.java` + `BoneBar.java`**:
  - Unified `54dp` (`BoneBar.PILL_DP = 54`) floating glass pill (`Tabs | shield dot + pin glyph + domain | Reload/Fwd | •••`)
    plus detached `54dp` frosted-glass `+` circle (or chosen `BoneAccent` tint) and integrated bottom loading bar.
  - Zero-delay swipe-up on `+` (`TOUCH_PLUS_QR` mode, arms at `44dp` with `BoneHaptics.armed`) blooms a frosted `Scan QR`
    pill above `+` and launches `BoneQrScanner` on release.
  - Long-press context menus on all 5 browsing dock slots: `Tabs` (Switcher / New Tab / New Private / Close Tab),
    `Domain` (Pin/Unpin / Copy / Share / Paste & Go), `Reload/Fwd` (Tab History / Hard Reload / Copy), `•••` (Settings /
    History / Downloads / Find in Page), and `+` (New Tab / New Private Tab / Scan QR Code).
  - 1:1 horizontal tab-swipe domain slide: `BoneChromeView.wrapDockSwipeHandler` mirrors `ToolbarSwipeLayout`'s exact
    swipe offset, fling kick, edge rubber-band, and settle duration (`500ms * remaining`), driving two clipped `DomainRow`
    views inside `BoneDockView.mDomainSlot` (guarded against `ActivityTabProvider`'s transient
    `onObservingDifferentTab(null)` during `LayoutType.TOOLBAR_SWIPE`).
  - **Seamless in-place cross-morph**: stays locked at `translationY = 0` (no dip-down or bounce-up) while cross-fading
    with `BoneSwitcherLayout`'s identical `54dp` bottom bar.
- **`BoneControlCenter.java`**:
  - Full-width, edge-to-edge theme-aware modal bottom sheet (Dark `#15151A`, Light `#F5F5F8`, Private `#1A1426`, zero
    fake gloss gradient, `FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS` with transparent status/nav bars) driven by an
    interruptible 120Hz `BoneSpring` (`mSheetY`). Single-motion drag down (`>28%` or `>450dp/s`) dismisses completely
    with zero half-way detent; elastic overscroll up (`0.12x`). Browsing dock hides cleanly via
    `BoneChromeView.setControlCenterOpen(true)` while open.
  - Balanced 3-section hierarchy (zero duplicates):
    1. Header: adaptive favicon + domain + title (temporarily flashes inline feedback on copy/toggle) + circular Copy &
       Share buttons.
    2. Uniform 1x4 quick-toggle row: `Shield`, `Darken`, `Desktop`, `Pin` (equal proportions, restrained translucent
       active tints).
    3. Single grouped action list card (`50dp` uniform rows with leading vector icons & chevrons): `Find in Page`,
       conditional `Open in <App>`, `History`, `Downloads`, `Settings`.
- **`BoneMenu.java`**:
  - Unified theme-aware floating popover menu replacing both Switcher stock `AlertDialog`s and browsing dock
    `BasicListMenu`s. Opens cleanly above its anchor (never covering the dock), with uniform `1.75dp` vector icons,
    concise single-line labels, and soft coral destructive tinting.
- **`BonePinStore.java`**:
  - Persistent `SharedPreferences("bone_pins_v1")` store for pinned tabs plus Settings-only `pruneInactiveTabs()`
    (`Off / 30d / 60d / 90d`, default `30d`; never prunes active, empty-state, incognito, or pinned tabs).
  - Pinned tabs live directly in the Recent Tabs stack (no separate `PINS` dock bar in Switcher or Search) and are
    protected from swipe-up-to-close (tight rubber-band resistance + `"Pinned tab · Long-press to unpin"` toast).
- **`BoneSwitcherLayout.java` + `BoneSwitcherSceneLayer.java` + `switcher/bone_switcher_scene_layer.{h,cc}`**:
  - **Compositor constraint (verified in `cc/slim/layer.cc:231-232`)**: `cc::slim::Layer::SetTransform()` enforces
    `CHECK(transform.Is2dTransform())` — perspective and `RotateAboutYAxis` crash at runtime! `BoneSwitcherSceneLayer`
    uses strictly 2D `gfx::Transform::MakeScale(scale_x, scale_y)` plus a `cc::slim::SolidColorLayer` `dim` child for
    depth shading.
  - **iOS Recent Apps flat horizontal stack**: monotonic overlap (`0 -> N-1` draw order, front-to-back `N-1 -> 0`
    hit-testing, older cards shingled neatly to the left behind newer cards with gentle depth scale & shading — zero
    peel-out arc, zero Z-order swapping).
  - **2D 1:1 swipe-up gesture**: swiping up from the bottom dock tracks both Y and X (`tx` + `ty`) 1:1 via `mBarFollowX`
    + `dragTabs`, so swiping up-and-sideways in one continuous arc lands straight on the adjacent tab.
  - **In-place bottom bar cross-morph**: `mBottomStack` stays anchored at `translationY = 0` at the exact same pixel
    position as the browsing dock.
  - **1:1 sliding card title & domain deck**: `mFocusDeck` hosts two `FocusSlot` views driven continuously by `mPos.x`
    (`floor(mPos.x)` and `floor(mPos.x) + 1`), gliding 1:1 horizontally with cards under the finger and yielding cleanly
    whenever `BoneToast.isAnyShowing()` is true so toast text never collides with card titles.
  - **Clean materials**: zero fake top-to-bottom white gloss gradients anywhere (dock, search, switcher, control center,
    toasts); Chromium's stock `R.id.toolbar_progress_bar` is hidden in `BoneBrowser.init()` so no stray 2px line appears
    at the bottom of the Switcher.
  - 3-bucket switcher chrome (`Tabs | Private | Closed`) with continuous `mBucketPos` spring, plus unified `BoneMenu`
    long-press menus on tab cards, segment tabs, `+` button, and `Closed` history rows.
- **`BoneSearchController.java` + `BoneSettings.java` + `BoneBrowser.java` + `BoneToast.java`**:
  - **`BoneSearchController`**:
    - Instant keyboard focus on tap (defers thumbnail capture off the tap frame; synchronously reveals `mToolbar`, starts
      fusebox input, focuses `mUrlBar`, and calls `showKeyboard`).
    - Clean plain translucent search capsule (`0xEE1B1B22` dark / `0xF5F5F5F8` light / `0xF0221933` private) with zero
      gloss gradient and zero inner Chromium box (`ToolbarPhone.shouldDrawLocationBarBackground()` returns false while
      search is visible). `enforceSearchPillInsets()` keeps `location_bar` padded strictly inside the `12dp`-inset
      capsule (`18dp` start, `20dp` end) so the leading icon and trailing mic / clear buttons sit symmetrically inside.
  - **`BoneToast`**:
    - Window-coordinate bottom clearance (`BoneChromeView` reports `windowBottom - activeBarTopY`, converted cleanly to
      any snackbar parent including `wrap_content` `BottomContainer`), clamped against full window height (not
      `parent.getHeight()`). Sits `12dp` above the keyboard on web forms, `68dp` above the keyboard only when Bone Search
      is visible, and `12dp` above the `54dp` browsing dock / switcher bar at rest. Exposes `isAnyShowing()` /
      `addVisibilityListener()` so Switcher focus labels yield cleanly while a toast is visible.
  - **`BoneSettings`**:
    - Harmonizes `SettingsActivity` (obsidian `#0D0D11` / alabaster `#F2F2F6` canvas, `#17171E` / `#FFFFFF` containment
      cards, neutral category labels, monochrome icons, Bone-accented switches/radios) to match Bone's design system.
    - Replaces stock `AlertDialog` pickers with native Bone bottom sheets: a 4x2 visual circular swatch grid for
      `"Accent color"` (with live swatch icon on the Appearance row) and a grouped list sheet for `"Auto-close inactive
      tabs"` (`Off / 30d / 60d / 90d`).
  - **`BoneBrowser`**: wires `BoneAccent`, `BoneControlCenter`, `BoneMenu`, `BonePinStore` lifecycle + startup pruning,
    hides Chromium's stock progress bar, and exposes static bridges (`openScanFrom`, `openSearchFrom`, `shareTabFrom`,
    `showSnackbarFrom`).
