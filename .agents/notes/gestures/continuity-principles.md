# Gesture Visual Continuity Principles

Non-negotiable rules for Bone's gesture-driven UI (established through real-device testing):

1. **Never visually alter a surface traveling under the finger.**
   When the user grabs the dock, switcher card, or Control Center sheet and drags it, its background color, border, icon tint, icon alpha, and enabled/disabled appearance MUST remain completely constant from touch-down through release and settle.
   - Never tie dock button enabled/alpha state (like Reload) to transient layout flips (`LayoutType.BONE_SWITCHER` vs `LayoutType.BROWSING`). Guard actions in click handlers if needed, not by dimming icons mid-drag.
   - Never apply `RippleDrawable` or pressed-state color washes to the floating dock pill or dock buttons that flash on swipe start/end.
   - Never sample volatile upstream toolbar colors mid-gesture.

2. **One continuous physical surface, never pop-close-reopen.**
   - Control Center sub-pages (History, Downloads, Settings) slide horizontally inside the exact same card at the exact same height (`0px` vertical shift).
   - Swiping down on Control Center morphs the sheet continuously back into the dock pill (no fading ghost rectangle).
   - Swiping up from a pinned tab keeps that pinned tab in the switcher deck so continuity never breaks.

3. **Zero unrequested screen bobbing or music-beat pulsing in demos/videos.**
   Camera and phone framing move only for purposeful gesture choreography—never bob or scale-pulse on beats.
