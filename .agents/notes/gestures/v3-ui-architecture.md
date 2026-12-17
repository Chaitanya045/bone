---
name: Bone UI v3 Android architecture
description: How Bone UI v3 maps onto Chromium 160 Android with zero additional upstream patches
---

Implemented on pinned Chromium `160.0.8195.35` with **zero additional upstream Chromium patches** — every v3 file lives
under `src/android/` and is registered in `src/android/chrome_java_sources.gni` and `src/android/BUILD.gn`.

## Module Map (`src/android/`)

- **`BoneDockView.java` + `BoneChromeView.java` + `BoneBar.java`**:
  - Unified `54dp` (`BoneBar.PILL_DP = 54`) floating glass pill (`Tabs | shield dot + pin glyph + domain | Reload/Fwd | •••`)
    plus detached `54dp` Vermilion/Violet `+` circle and integrated bottom loading bar.
  - Zero-delay swipe-up on `+` (`TOUCH_PLUS_QR` mode, arms at `44dp` with `BoneHaptics.armed`) blooms a frosted `Scan QR`
    pill above `+` and launches `BoneQrScanner` on release.
  - 1:1 horizontal tab-swipe domain slide: `BoneChromeView.wrapDockSwipeHandler` mirrors `ToolbarSwipeLayout`'s exact
    swipe offset, fling kick, edge rubber-band, and settle duration (`500ms * remaining`), driving two clipped `DomainRow`
    views inside `BoneDockView.mDomainSlot` so outgoing and adjacent tab domains slide smoothly in lockstep with the page
    (guarded against `ActivityTabProvider`'s transient `onObservingDifferentTab(null)` during `LayoutType.TOOLBAR_SWIPE`).
  - Fades smoothly out as `BoneSwitcherLayout` opens (`setSwitcherProgress`).
- **`BoneControlCenter.java`**:
  - Swipe-down-to-dismiss frosted bottom `Dialog` replacing Chrome's legacy kebab menu on phones (scrollable body below
    grab handle so landscape & large fonts never clip).
  - Real Chromium 160 APIs (verified in source):
    - `WebsitePreferenceBridge.getContentSetting/setContentSettingDefaultScope(..., ContentSettingsType.ADS, ...)` for
      per-site `Ad Shield` (`Active` / `Paused` — never shows a blocked count).
    - `WebContentsDarkModeController.isGlobalUserSettingsEnabled/setGlobalUserSettings(profile.getOriginalProfile(), ...)`
      + `webContents.notifyRendererPreferenceUpdate()` for `Darken Sites` (uses original profile so Incognito toggles
      persist instead of being dropped by `DefaultProvider`).
    - `DesktopSiteUtils.setRequestDesktopSiteContentSettingsForUrl` + `TabUtils.switchUserAgent` for `Desktop Site`.
    - `BonePinStore.pinTab/unpin` for `Pin Tab`.
    - Phone-compatible non-browser `PackageManager` `ACTION_VIEW` resolution (filtering out browsers via a probe query +
      `FLAG_ACTIVITY_REQUIRE_NON_BROWSER` on API 35+) for conditional `Open in <App>` (upstream `OpenInAppDelegate` is
      desktop-only on 160).
    - `HistoryManagerUtils`, `DownloadUtils`, `SettingsNavigationFactory` for footer shortcuts.
- **`BonePinStore.java` + `BonePinDockView.java`**:
  - Persistent `SharedPreferences("bone_pins_v1")` store for Arc-desktop-style pinned tabs (live vs sleeping binding,
    reconciliation against `TabModelSelector`, close-live-tab-keep-pin, reset URL, unpin) plus Settings-only
    `pruneInactiveTabs()` (`Off / 30d / 60d / 90d`, default `30d`; never prunes active, empty-state, incognito, or
    pinned tabs).
  - `BonePinDockView`: reusable side-scrollable `HorizontalScrollView` dock used in switcher (`compact = false`: header
    `PINS  <live> LIVE · <total>`, 56dp tiles, tap to wake/jump, flick up on live tile to close & reset while keeping
    pin, long-press Reset/Close/Unpin dialog) and in empty Search (`compact = true`: frosted 46dp strip above search
    pill). Loads favicons via `TabFavicon.getBitmap` or `FaviconHelper.getLocalFaviconImageForURL` (5-arg API, destroyed
    in `onDetachedFromWindow()`).
- **`BoneSwitcherLayout.java` + `BoneSwitcherSceneLayer.java` + `switcher/bone_switcher_scene_layer.{h,cc}`**:
  - **Compositor constraint (verified in `cc/slim/layer.cc:231-232`)**: `cc::slim::Layer::SetTransform()` enforces
    `CHECK(transform.Is2dTransform())` — perspective and `RotateAboutYAxis` crash at runtime! `BoneSwitcherSceneLayer`
    therefore uses strictly 2D `gfx::Transform::MakeScale(scale_x, scale_y)` for horizontal foreshortening
    (`scaleX = scaleY * cos(ry_rad)`) plus a `cc::slim::SolidColorLayer` `dim` child for depth shading.
  - Non-clipping C¹ peel-out arc (`92u * sin(π|d|)^1.35`), dynamic anchor `lerp(-44u, +44u, u)`, strict back-to-front
    draw order, front-to-back hit-testing, and focused-card title below the front card.
  - 3-bucket switcher chrome inside `mOverlay` (attached to `android.R.id.content`): `Tabs` (all open regular tabs —
    including live pinned tabs for 1:1 swipe-up spatial continuity — plus `BonePinDockView`; flicking a live pinned card
    closed still sleeps it and keeps the pin), `Private` (incognito tabs, Violet `+`), `Closed` (scrollable list backed
    by `RecentlyClosedBridge` with immediate commit on tab switch and foreground restore via
    `openRecentlyClosedTab(..., NEW_FOREGROUND_TAB)`), plus 54dp `SegmentPillView` with a continuous `mBucketPos` spring
    (`0 = Tabs`, `1 = Private`, `2 = Closed`): tapping or horizontally scrubbing the segmented pill glides the sliding
    thumb (interpolating White ↔ Violet and `+` Vermilion ↔ Violet) while sliding cards, peer deck, `BonePinDockView`,
    empty hints, focus label, and `Closed` list together horizontally across the viewport (downward drag on the pill still
    zooms the front card back to fullscreen).
  - Strict front-card authority: vertical gestures (drag down to zoom back, flick up to close) always operate solely on
    the focused front card (`frontIndex()`), never hijacking or switching to peeking background cards mid-drag; tapping
    a peeking background card brings it cleanly to the front, and tapping the front card opens it.
- **`BoneSearchController.java` + `BoneSettings.java` + `BoneBrowser.java`**:
  - `BoneSearchController`: mounts compact `BonePinDockView` directly above `mControls` when Search is open with an
    empty non-incognito query; tracks `mControls` via `OnPreDrawListener` in 120Hz lockstep and pads
    `OmniboxSuggestionsContainer` bottom so reversed zero-prefix suggestions stay unobstructed.
  - `BoneSettings`: hides Chromium's conflicting 7-day `archive_settings_entrypoint` in `TabsSettings` and adds Bone's
    searchable `"Auto-close inactive tabs"` picker (`Off / 30d / 60d / 90d`).
  - `BoneBrowser`: wires `BoneControlCenter`, `BonePinStore` lifecycle + startup inactive-tab pruning, `openScanFrom` /
    `openSearchFrom(..., incognito)` / `showSnackbarFrom` static bridges.
