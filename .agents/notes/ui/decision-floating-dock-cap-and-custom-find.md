# Decision: Floating Dock Cap (Option 2), In-Card Settings & Custom Find Bar

## Decisions
1. **Control Center Sheet Motion — Option 2 (Floating Dock Cap):**
   - `BoneControlCenter` mounts directly in the Activity's overlay parent right before `BoneChromeView` (no separate `Dialog` window, no duplicate `mHomeDock`).
   - The single real `BoneDockView` floats 10dp above the rising sheet top edge (`BoneChromeView.setControlCenterPose`), glides back to its resting home Y on swipe-down while the sheet slides cleanly away beneath it, and fades softly out when expanding to ~88% height or pushing into sub-pages (`Settings`, `History`, `Downloads`).
   - Eliminates top/bottom clipping morph, dock swap snaps, and close-down-then-reopen bounces when tapping `+` / domain / `New Private` while open (`BoneSheetHost.dismissForHandoff()`).
2. **2-Detent Upward Expand & Multi-Level `PageStack`:**
   - All Control Center pages (`Home`, `Settings`, `Site Permissions`, `Clear Browsing Data`, `History`, `Downloads`) support dragging up to ~88% viewport height with fixed-height zero-reflow `PageStack`.
   - Every exposed setting is deliberately Bone-designed in-card (dropped Autofill & raw Chromium "All browser settings").
3. **Darken Websites:**
   - Removed the `isNightModeEnabled(webContents)` gate in `WebContentsThemeClient.java` so explicit Darken works in both Light and Dark themes.
   - Global default lives in Bone Settings > Appearance; Control Center `Darken` tile toggles per-site override on tap and opens a `BoneMenu` on long-press (per-site On / Off / Use global / Global toggle).
4. **Quiet Address Bar & Custom Find Bar:**
   - Removed the emerald dot on normal HTTPS sites (dot only appears on warning/dangerous pages); replaced `PIN` with a 45°-tilted minimal thumbtack.
   - Replaced Chromium's top `FindToolbar` and legacy right-edge `FindResultBar` strip with `BoneFindBar` (54dp bottom liquid-glass pill synced 1:1 to IME via `InsetObserver`, backed directly by `FindInPageBridge`).
5. **Docked Bottom Bar, Two-Finger Hide & Double Swipe-Up:**
   - The bottom bar is docked (always visible by default, never auto-hiding on scroll) and reserves real viewport height (`64dp` above the system nav chin via `BottomControlsStacker` with `LayerScrollBehavior.NEVER_SCROLL_OFF`), so website bottom controls are never occluded behind Bone's bar.
   - A deliberate two-finger swipe down hides the bar and drops reserved height to `0` (full-bleed); a two-finger swipe up (or bottom reveal edge tap/swipe) brings it back.
   - Swipe up on the bottom bar -> Recent Tabs (`BoneSwitcherLayout`); swipe up again on the switcher's bottom `Tabs | Private | Closed` pill -> Control Center sheet (mounted in `android.R.id.content` at higher elevation so switcher UI never bleeds over the sheet).
