# UI v3.7 — Full Physical Continuity Pass

## Context
After inspecting the v3.6 walkthrough video, five motion/continuity breaks were identified and fixed without touching any upstream Chromium files (pure `//bone` Java):

1. **Tab-swipe URL continuity (horizontal + 2D slight-up + sideways)**
   - **Root cause (read in source)**: `BoneSwitcherLayout.openCard()` called `TabModelUtils.selectTabById()` while `BONE_SWITCHER` was still active. Upstream `ActivityTabProvider` suppresses `didSelectTab` while `BONE_SWITCHER` is active, leaving `urlText` frozen on the previous tab. On the next frame, `BoneBrowser.Host.label()` read the stale `urlText` while `isRunningAnimations()` waited for sub-pixel spring tails (`mPos`, `mBarFollowX`) to settle (~1s snap).
   - **Fix**:
     - `BoneSwitcherLayout`: removed premature `selectTabById` from `openCard()` (selection now runs solely in `finishToPage()` right before entering `BROWSING`), snapped sub-pixel spring tails in `updateLayout()`/`startHiding()` to finish on the same frame, anchored `domainSlide()` to `Math.round(pos)` symmetrically across `0.5`, and zeroed end-card overshoot velocity.
     - `BoneBrowser`: `Host.label()` returns `labelForTab(tab)` synchronously and guards `urlText`/`BoneBar.pillColor()` fallback behind `tab == mTabProvider.get() && active == LayoutType.BROWSING`.
     - `BoneDockView`: rewrote `applySwipeTransforms()` using inner padded width, `0.90 * slotW` travel, and symmetric center-distance alpha (`clamp(1 - dist * 1.75, 0, 1)`).

2. **Swipe-up from bottom bar → Recent Tabs (and drag-down inverse)**
   - `BoneSwitcherLayout.dockMotion()` exposes live `(sw, cardBottomDeltaY, cardScale, followX)` from `frame()` + front card `lift`.
   - `BoneChromeView.applyDockState()` attaches `mDock` (bottom-center pivot, scaling `1 -> cardScale`, tracking card bottom + `followX`) so the browsing bar rides UP with the lifting card, staying 100% crisp through the slight-up + sideways tab-swipe band (`sw <= 0.22`) before dissolving (`0.22 -> 0.58`), while `BoneSwitcherLayout.updateViews()` rises `mBottomStack` (`Tabs | Private | Closed` + `+`) cleanly UP from below the bottom edge (`sw: 0.28 -> 0.85`).
   - `BoneChromeView.dispatchTouchEvent()` passes touches through when `mSwitcherProgress > 0.15f` so the lifted dock never intercepts switcher touches.

3. **3-dots (`⋮`) Control Center physical continuity**
   - `BoneControlCenter` mounts a live `BoneDockView` (`mHomeDock`, mirrored via `BoneDockView.copyStateFrom()`) directly at the top of `mBody`, replacing the duplicate domain header with a compact 2-up `Copy Link | Share` row below the 1x4 Quick Toggles.
   - `dockClosedY()` + atomic `OnPreDrawListener` `onDockHandoff(true/false)` lifts the bar from its exact resting screen Y (pixel-matched X and Y) and glides it straight back into place on dismiss.
   - Card surface (`cardP = smoothstep(0.08, 0.40, openP)`) and controls (`contentP = smoothstep(0.20, 0.52, openP)`) bloom cleanly after the bar clears the bottom margin so quick toggles never ghost below the landing dock.

4. **Zero-overlap full-width side-by-side slide (Home ↔ History / Downloads)**
   - Replaced the overlapping `-28%` alpha cross-fade in `pushSubPage()` / `popSubPage()` with a single interruptible `ValueAnimator` translating `mBodyScroll` (`0 -> -w`, carrying `mHomeDock` off left) and `subView` (`+w -> 0`) at `alpha = 1f`.

5. **Consistent height & zero cutoff (including Light Mode)**
   - Added `PageViewport` measuring Home first and locking pushed sub-pages to Home's exact measured height, plus `effectiveMaxExpand()` accounting for scroll overflow so `Downloads`/`Settings` are never clipped on Back or IME changes.

## Verification
- Built `dev-x64`, recorded `bone-v3.7-walkthrough.mp4` on `bone_audit` (API 35, `1080x2400 @ 420dpi`), and visually audited both the video and 6fps contact sheets across all 5 scenarios (Dark + Light mode).
