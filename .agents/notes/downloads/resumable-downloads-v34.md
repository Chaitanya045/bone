# Resumable Downloads & Native Downloads Sheet (v3.4)

## Decisions

1. **Native Bone Downloads Sheet (`src/android/java/src/org/chromium/bone/BoneDownloadsSheet.java`)**:
   - Replaces stock Chrome's `DownloadActivity` via a 2-line hook in `DownloadUtils.showDownloadManager()` (so Control Center, BoneMenu, download progress banners, and notifications all open Bone's native obsidian/alabaster sheet).
   - Connects directly to `OfflineContentAggregatorFactory.get()` (`OfflineContentProvider`) with live observer updates (coalesced at 160ms so fast downloads never thrash UI).
   - Pins active/paused/interrupted/failed downloads at the top with Pause / Resume / Retry / Cancel pills and live progress; groups completed downloads by date (`TODAY`, `YESTERDAY`, `EARLIER`) with tap-to-open and a `BoneMenu` (Open, Share, Copy download link, Download again, Delete).
   - When a download is non-resumable (`!item.isResumable`) or failed/cancelled, Retry falls back cleanly to re-initiating from `item.originalUrl` / `item.url`.

2. **Maximized C++ Download Resumability (4 minimal patches)**:
   - `components/download/internal/common/download_item_impl.cc`: raised `kMaxAutoResumeAttempts` from `5` to `25` and allowed `CanResume()` for any non-`INVALID` interrupted `ResumeMode` so user-initiated Resume works even on transient errors.
   - `components/download/internal/common/download_utils.cc`: expanded `IsInterruptedDownloadAutoResumable()` to cover `NETWORK_SERVER_DOWN`, `SERVER_FAILED`, `SERVER_UNREACHABLE`, `SERVER_CONTENT_LENGTH_MISMATCH`, and `FILE_TRANSIENT_ERROR`.
   - `chrome/browser/download/android/download_utils.cc`: raised `kDefaultAutoResumptionSizeLimit` from `10 MB` to `256 MB` so larger downloads are not silently throttled out of auto-resumption.
   - `components/download/public/common/android/auto_resumption_handler.cc`: cut `kAutoResumeStartupDelay` from `10s` to `2s` and extended `kAutoResumptionExpireInterval` from `7d` to `14d`.

## Related v3.4 Gesture & Search Polish

- **Bottom-to-top drag-to-close (`BoneSwitcherLayout.barMove`)**: latched `mBarCloseLocked` once entering the close corridor so sideways thumb drift no longer hits the old 38dp cliff and snaps the card back down; added a 16dp horizontal deadzone during initial upward lift.
- **Switcher drag-down URL sync (`BoneSwitcherLayout.previewTabId` + `BoneBrowser.displayTab`)**: resolves the focused switcher card's tab metadata from frame 0 while dragging down into fullscreen, and fades switcher chrome out cleanly by `sw = 0.44` before the browsing dock fades in.
- **New-tab animation (`LayoutManagerChromePhone.tabCreating`)**: skips `NewTabAnimationLayout` on Bone phones so new tabs never grow from the bottom-left corner.
- **Search backdrop & suggestions (`BoneSearchController`)**: removed the `mImeAnimListener.onStart()` immediate backdrop hide, deepened the dimmed veil, and styled `BaseSuggestionView` and carousel tiles as opaque 16dp rounded Bone cards aligned to the 12dp search pill with symmetric left/right padding and no black icon boxes.
