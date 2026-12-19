# Bone UI v3.5 — Search Blur & Alignment, Control Center Upward Expand, Native History Sheet

- **Search pill & suggestions alignment** (`src/android/java/src/org/chromium/bone/BoneSearchController.java`):
  - `enforceSearchPillInsets()` aligns `location_bar`'s `paddingStart` relative to `locBar.getLeft()` and zeroes `location_bar_status_icon_view` start margin so the 24dp search/site icon sits 16dp from the pill's left edge and 16dp from the URL text, vertically aligned to the pixel with `BaseSuggestionView` (`paddingStart = 0`, 56dp decoration slot -> 16dp/16dp).
  - Unwraps `DrawableWrapper`/`LayerDrawable` on `location_bar_status_icon` and checks monochrome luminance (`minLuma > 0.60f` for all-white icons on light mode; `maxLuma < 0.40f` for all-black icons on dark mode) so single-color favicons (e.g. white GitHub octocat) stay crisp on light surfaces while two-tone icons (e.g. Wikipedia's black-on-white `[W]`) are untouched.
  - Clears Most Visited carousel tile dark backing (`tile.setBackground(null)`) and unconditionally applies Bone's 14dp squircle on `tile_view_icon_background`.
  - Renders a live GPU-blurred page snapshot (`RenderEffect.createBlurEffect(24dp)`) via `TabContentManager.cacheTabThumbnailWithCallback(tab, true, ...)` underneath the translucent scrim.
- **Control Center upward expand** (`src/android/java/src/org/chromium/bone/BoneControlCenter.java`):
  - Added pull-up drawer below the primary card (`New Private Tab`, `Scan QR Code`, `Reload Page`, `Clear Browsing Data`) driven by zero-relayout `translationY` + alpha spring tracking 1:1 upward and downward, with single-motion dismiss from either Rest or Expanded state (no halfway stop).
- **Native Bone History sheet** (`src/android/java/src/org/chromium/bone/BoneHistorySheet.java`, `patches/chrome/android/java/src/org/chromium/chrome/browser/history/HistoryManagerUtils.java.patch`):
  - Replaces stock Material 3 `HistoryActivity` across all entry points via a 1-line hook in `HistoryManagerUtils.showHistoryManager`, backed by `BrowsingHistoryBridge` and `LargeIconBridge` with live search, date-grouped cards, `BoneMenu`, and infinite pagination.
- **Glass accent Downloads polish** (`src/android/java/src/org/chromium/bone/BoneDownloadsSheet.java`):
  - Selected filter chip and primary Resume/Retry pills render high-contrast frosted white/obsidian in default `BoneAccent.ID_GLASS` mode.
