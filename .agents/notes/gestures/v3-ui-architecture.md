---
name: Bone UI v3 Android architecture
description: How Bone UI v3 maps onto Chromium 160 Android with zero additional upstream patches
---

Implemented on pinned Chromium `160.0.8195.35` with **zero additional upstream Chromium patches** — every v3 file lives
under `src/android/` and is registered in `src/android/chrome_java_sources.gni` and `src/android/BUILD.gn`.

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
  - Full-width, edge-to-edge modal bottom sheet (`leftMargin = rightMargin = bottomMargin = 0`, top-only `28dp` corner
    radii, bottom padding absorbing nav-bar insets) driven by an interruptible 120Hz `BoneSpring` (`mSheetY`) supporting
    elastic overscroll up (`0.18x`), drag from anywhere on the sheet, and a natural half/peek detent when dragged
    partially down.
  - Real Chromium 160 APIs (verified in source):
    - `WebsitePreferenceBridge.getContentSetting/setContentSettingDefaultScope(..., ContentSettingsType.ADS, ...)` for
      per-site `Ad Shield` (`Active` / `Paused` — never shows a blocked count).
    - `WebContentsDarkModeController.isGlobalUserSettingsEnabled/setGlobalUserSettings(profile.getOriginalProfile(), ...)`
      + `webContents.notifyRendererPreferenceUpdate()` for `Darken Sites` (uses original profile so Incognito toggles
      persist instead of being dropped by `DefaultProvider`).
    - `DesktopSiteUtils.setRequestDesktopSiteContentSettingsForUrl` + `TabUtils.switchUserAgent` for `Desktop Site`.
    - `BonePinStore.pinTab/unpin` for `Pin Tab` (`Protect from close`).
    - Phone-compatible non-browser `PackageManager` `ACTION_VIEW` resolution (filtering out browsers via a probe query +
      `FLAG_ACTIVITY_REQUIRE_NON_BROWSER` on API 35+) for conditional `Open in <App>` (upstream `OpenInAppDelegate` is
      desktop-only on 160).
    - `HistoryManagerUtils`, `DownloadUtils`, `SettingsNavigationFactory` for footer shortcuts.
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
  - 3-bucket switcher chrome (`Tabs | Private | Closed`) with continuous `mBucketPos` spring, plus long-press context
    menus on tab cards (`Pin/Unpin`, `Copy Link`, `Share`, `Duplicate`, `Close`, `Close Other`), segment tabs, `+`
    button, and `Closed` history rows.
- **`BoneSearchController.java` + `BoneSettings.java` + `BoneBrowser.java` + `BoneToast.java`**:
  - **`BoneSearchController`**:
    - Instant keyboard focus on tap (defers thumbnail capture off the tap frame; synchronously reveals `mToolbar`, starts
      fusebox input, focuses `mUrlBar`, and calls `showKeyboard`).
    - Translucent dark frosted scrim (`0x7E0A0A0F` / `0x94140D22`) with transparent `OmniboxSuggestionsContainer` &
      `RecyclerView` so the live webpage stays visible underneath; tapping blank dimmed area above suggestions dismisses
      Search immediately.
    - Floating frosted-glass search capsule matching `BoneDockView`: clears `ToolbarPhone.getBackgroundDrawable()` via
      `OnPreDrawListener`, hides `toolbar_hairline`, clips `mToolbar` to a `12dp`-inset pill outline, and applies a
      matching top specular sheen + hairline glass rim foreground.
  - **`BoneToast`**:
    - Window-coordinate bottom clearance (`BoneChromeView` reports `windowBottom - activeBarTopY`, converted cleanly to
      any snackbar parent including `wrap_content` `BottomContainer`), clamped against full window height (not
      `parent.getHeight()`). Sits `12dp` above the keyboard on web forms, `68dp` above the keyboard only when Bone Search
      is visible, and `12dp` above the `54dp` browsing dock / switcher bar at rest.
  - **`BoneSettings`**: hides Chromium's conflicting 7-day `archive_settings_entrypoint` in `TabsSettings`, adds
    `"Auto-close inactive tabs"` (`Off / 30d / 60d / 90d`), and adds `"Accent color"` to `AppearanceSettingsFragment`.
  - **`BoneBrowser`**: wires `BoneAccent`, `BoneControlCenter`, `BonePinStore` lifecycle + startup pruning, dock
    long-press menus, and static bridges (`openScanFrom`, `openSearchFrom`, `shareTabFrom`, `showSnackbarFrom`).
