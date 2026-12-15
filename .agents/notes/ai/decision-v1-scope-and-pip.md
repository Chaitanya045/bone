---
name: Owner decisions on AI agent UX, PiP background mode, and provider scope
description: Locked-in v1 decisions from 2026-12-14 review: monochrome UI, dedicated Stop button, auto-PiP when swiping home, + long-press menu, OpenCode Go + OpenRouter
---

Decided by the owner on 2026-12-14 after reviewing the 6-state mockup board and `design/prototype/ai-agent.html`:

1. **Visual direction:** Approved as mocked (monochrome frosted dark/light liquid-glass aura, tap ripples, floating status pill with expandable CLI peek, frosted composer & yield/done modals).
2. **Interrupt / control model:** Dedicated control button (**Stop**) rather than accidental touch-to-interrupt, so the user can interact deliberately.
3. **Background running + PiP mini-window:** When the user swipes Home while the agent is running, Bone should keep executing and automatically shrink into a floating **Picture-in-Picture** mini-window (like Google Maps).
   - Verified in pinned Chromium 159: `ChromeTabbedActivity` already declares `android:supportsPictureInPicture="true"`, and Chromium 159 ships `androidx.core.pip.BasicPictureInPicture` + `OffscreenRenderingManager` (`ActorPictureInPictureController.java`), which keeps the tab rendering at full phone dimensions while the activity is in PiP so page layouts, DOM snaps, and screenshots stay intact.
   - PiP window gets a `RemoteAction` Stop button and shows live status; if the agent yields (`ask`) or completes (`done`) while in PiP, show status in PiP and post a notification to jump back to the modal.
4. **`+` long-press menu:** Approved as a 2-item menu (`Scan QR code` + `New incognito tab`), active regardless of whether AI is enabled or disabled.
5. **Providers (v1):** **OpenCode Go** (single API key, no Zen/Go lane toggle; users who want pay-as-you-go overflow can enable it on their OpenCode key in the OpenCode dashboard) + **OpenRouter** (single API key).
6. **System WebView question (fact-checked):** Owner asked about a System WebView mode so logins transfer over. Verified Android security model: `android.webkit.WebView` isolates cookies per app (`/data/data/<pkg>/app_webview/`), so it does **not** share logins with Chrome or other apps. Recommendation: do not add a duplicate WebView engine inside Bone; rely on Bone's own Chromium cookie jar + Android Autofill (`autofill.using_virtual_view_structure`), and solve "use logins from Chrome / other apps" via the future extracted `AccessibilityService` Android OS-control app (`SurfaceDriver`).
