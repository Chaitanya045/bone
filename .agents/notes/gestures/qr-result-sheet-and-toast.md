---
name: QR result bottom sheet and BoneToast snackbar fixes
description: Why QR results moved from a snackbar to BoneQrSheet, all handled QR payload/tab cases, and the Chromium 160 floating_snackbar bugs fixed in BoneToast
---

Updated 2026-12-14 (verified in source and compiled against Chromium 160 `dev-arm64`).

## Root causes of the missing/squished QR popup

1. **`BoneToast.style()` wiped out its own styling**: In Chromium 160's `floating_snackbar.xml`, the root `<LinearLayout android:id="@+id/snackbar">` is both `mContainerView` and `mSnackbarView` (`container == card`). Calling `container.setBackground(null)`, `container.setPadding(0, 0, 0, 0)`, and `container.setElevation(0f)` at the end of `BoneToast.style()` erased the dark frosted-glass background, padding, and elevation that had just been applied to `card`, leaving white text invisible on light pages.
2. **Collapsed message width**: `floating_snackbar.xml` gives `snackbar_message` `layout_width="0dp"` and `layout_weight="1"`. Switching the root `LinearLayout` to `WRAP_CONTENT` in `BoneToast.position()` caused the weighted `0dp` message to collapse, leaving only a tiny action pill.
3. **Late/clobbered positioning**: `SnackbarView.show()` did not call `adjustViewPosition()` before the first layout pass, and `SnackbarView.updateBottomMargin()` overwrote `lp.bottomMargin` without deferring to `BoneToast.position()`.

Fixed in `src/android/java/src/org/chromium/bone/BoneToast.java` (guard `container != card`, switch `message` to `WRAP_CONTENT`/`weight=0`/zero margins with dynamic `setMaxWidth`) and `patches/.../SnackbarView.java.patch` (`adjustViewPosition()` in `show()`, `BoneToast.position()` guard in `updateBottomMargin()`).

## `BoneQrSheet` (`src/android/java/src/org/chromium/bone/BoneQrSheet.java`)

Replaces the transient snackbar for QR results with an edge-to-edge transparent `Dialog` hosting a monochrome frosted-glass bottom card (`0xF0151519` + top sheen + `1dp` rim, 26dp corners) with dimmed scrim, interruptible 1:1 drag-to-dismiss with haptics, and header **Rescan** / **Close** buttons.

Cases handled:
- **Web URL (`http://`, `https://`, or bare `www.<host>`)**:
  - **Already on this page** (normalized host ignoring `www.`, normalized trailing slash, matching port/path/query/ref against current live tab): `"Already on this page"` badge → **Reload page** (primary), **Open in new tab** + **Copy link** (secondary).
  - **Open in another tab** (same `TabModel`, respecting normal/incognito isolation): `"Open in another tab"` badge → **Switch to tab** (primary), **Open in new tab** + **Copy link** (secondary).
  - **Empty-state tab**: `"Link"` badge → **Open** (loads in current empty tab), **Copy link**.
  - **Different page** (either `"Same site"` when host matches current tab with a different path/query, or `"Link"`): **Open in new tab** (primary), **Open here** + **Copy link** (secondary).
  - Plain `http://` shows an amber `"Not secure · HTTP"` (or `"... · HTTP"`) badge and full `http://host...` detail.
  - Leaves `LayoutType.BONE_SWITCHER` automatically when opening/reloading/switching from the card switcher.
- **Wi-Fi (`WIFI:...`)**: Parses SSID, security (`WPA/WPA2`, `WPA3`/`SAE`, `WEP`, `Open`), hidden flag, and password without sending credentials to Search. Shows tap-to-reveal password, launches `Settings.ACTION_WIFI_ADD_NETWORKS` (`WifiNetworkSuggestion`, falling back to `ACTION_WIFI_SETTINGS` + sensitive copy for WEP/invalid config), and copies passwords with `Clipboard.setPassword()` (`EXTRA_IS_SENSITIVE`).
- **Contacts (`BEGIN:VCARD` / `MECARD:`)**: Opens `ContactsContract.Intents.Insert.ACTION` prefilled or copies summary.
- **External URIs**: `mailto:` (`ACTION_SENDTO`), `tel:` (`ACTION_DIAL`, never `ACTION_CALL`), `sms:`/`smsto:` (`ACTION_SENDTO`), `geo:` (`ACTION_VIEW`), and installed `CATEGORY_BROWSABLE` external apps (never resolving back to Bone). Dangerous/internal schemes (`javascript:`, `data:`, `file:`, `content:`, `chrome:`, `about:`, `blob:`, `intent:`, `android-app:`) are treated as non-executable plain text.
- **Plain text**: Scrollable preview (capped height) → **Search** (opens Bone search after sheet dismisses) + **Copy text**.
- **Empty/whitespace**: Dismisses with a brief `"Empty QR code"` snackbar.
