---
name: QR scan uses Camera2 plus Play services' barcode detector
description: Chromium 159 has no QR scanner on Android; the only decoder in tree is the GMS vision BarcodeDetector, so Bone's scanner works only with Google Play services
---

Found 2026-12-10 (read in source). `chrome/browser/share/qrcode` only generates codes; the only barcode decoder on
Android is `com.google.android.gms.vision.barcode.BarcodeDetector`, used by `services/shape_detection` and already
in the APK (play-services-vision). No ZXing or other decoder in `third_party`; bundling one was ruled out by the task.

`BoneQrScanner.java` (//bone/android:chrome_java): full-screen dialog, Camera2 back camera preview (TextureView,
centre-crop, edge-to-edge cutout), Y plane of a ≤1280×720 YUV ImageReader fed to the GMS detector, QR only, plus a
flashlight toggle when `FLASH_INFO_AVAILABLE` is true and haptic confirm on decode. Camera permission through
WindowAndroid. Result (changed 2026-12-14, see `qr-result-sheet-and-toast.md`): handed to `BoneQrSheet` — a
frosted-glass floating bottom sheet with drag-to-dismiss that handles web URLs (including already-on-this-page,
open-in-another-tab, same-site, empty-state, and plain-HTTP warning), Wi-Fi (`WIFI:`), contacts (vCard/MeCard),
actionable external URIs (`mailto:`, `tel:`, `sms:`, `geo:`, installed browsable apps), and plain text (Search/Copy,
never auto-sending credentials or text to search autocomplete). Lifecycle (review item 12): the scanner closes
when the activity pauses or its preview surface goes away, the preview Surface is made and released on the UI thread,
a decode that lands after close is dropped, and the preview transform follows display rotation. Camera and rotation
are not exercisable on the emulator (no camera scene); compiled only. Without Play services (detector not operational)
it shows "QR scanning needs Google Play services" and recovers if the module finishes loading.
Degoogled devices therefore get no scanning; a bundled decoder (ZXing, Apache-2.0) is the owner's call.
