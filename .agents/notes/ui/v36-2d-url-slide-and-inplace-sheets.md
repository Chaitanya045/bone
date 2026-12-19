# Bone UI v3.6 — 2D Swipe-Up URL Slide & In-Place Sliding History/Downloads

- **1:1 URL slide during slight-up + sideways swipe** (`BoneSwitcherLayout.java`, `BoneChromeView.java`, `BoneBrowser.java`):
  - Added `BoneSwitcherLayout.DomainSlide` (`domainSlide(mLayouts)`) returning continuous `(baseTabId, incomingTabId, progress)` directly from `mPos.x` (including edge overscroll rubber-band and release spring settle) and narrowed the low-lift horizontal deadzone (`6dp` for `mSw.x < 0.35`, `16dp` higher up).
  - `BoneBrowser.onSwitcherProgress` feeds `DomainSlide` directly into `BoneChromeView.setSwitcherDomainSlide` -> `BoneDockView.setSwipePreview`, so the URL domain pill slides 1:1 with the finger across tab boundaries instead of snapping at the midpoint.
- **In-place sliding History & Downloads inside Control Center** (`BoneControlCenter.java`, `BoneHistorySheet.java`, `BoneDownloadsSheet.java`):
  - Added `BoneControlCenter.SubPage` and `BoneHistorySheet.createEmbedded` / `BoneDownloadsSheet.createEmbedded`.
  - Tapping **History** or **Downloads** inside Control Center keeps the exact same bottom sheet container at the exact same height and slides right-to-left in place (matching Settings), with `<` Back and Android 15 `OnBackInvokedCallback` sliding back left-to-right to Control Center Home. Dragging up expands the sheet taller; dragging down from top dismisses in one motion.
  - Removed `Clear Browsing Data` from Control Center's expanded drawer and removed the `Clear` header pill from History.
