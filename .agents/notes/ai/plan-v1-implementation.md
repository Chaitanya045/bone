---
name: Bone AI Agent v1 phased implementation plan
description: Modular package layout, zero-patch Chromium integration, and incremental rollout from dock+settings to visual control and evals
---

## Architecture & Module Boundaries

Keep the agent core strictly independent of Chromium (`org.chromium.chrome.*`) so it can be extracted into a standalone Android OS-control app later:

```text
src/android/java/src/org/chromium/bone/ai/
  core/                          # ZERO Chromium imports (extractable)
    SurfaceDriver.java           # Generic visual surface contract
    AiAgentSession.java          # Turn loop, tool dispatch, screenshot pruning, cancel
    AiProviderClient.java        # OpenCode (Go/Zen + multi-protocol /models) & OpenRouter
    AiMemoryStore.java           # files/ai/memory/{values.md, notes/, scratch/} + ZIP export
    AiSandboxBridge.java         # Async command/VFS bridge to just-bash
    AiPrefs.java                 # Private prefs (enabled=false default, provider, lane, key, model)
  browser/                       # Chromium-specific SurfaceDriver
    BoneBrowserDriver.java       # Tab, WebContents, DOM snap (@e1..), writeContentBitmapToDiskAsync,
                                 # visual MotionEvent tap/type/scroll, multi-tab control
    BoneAiSandboxWebContents.java# Hidden WebContents + JavascriptInjector hosting just-bash/browser.js
  ui/                            # Bone frosted liquid-glass UI
    BoneAiComposerSheet.java     # Bottom task composer above keyboard
    BoneAiOverlayView.java       # Perimeter aura, live tap ripples, status pill, expandable CLI drawer
    BoneAiModalSheet.java        # Yield ("ask") & completion ("done") frosted sheets + Resume chip
    BoneAiSettingsFragment.java  # Settings -> AI (enable toggle, provider/key, model picker)
    BoneAiMemoryFragment.java    # In-app viewer/editor + SAF ZIP export & share
```

## Phased Delivery (Simple First, Expanding Cleanly)

### Phase 1 — Dock Ergonomics & Settings Foundation
1. Add long-press menu to `+` in `BoneDockView` / `BoneChromeView` / `BoneBrowser` ("Scan QR code", works whether AI is on or off).
2. Add `AI Agent` entry to `MainSettings` via `BoneSettings` (0 upstream patches), launching `BoneAiSettingsFragment`. Default OFF; never shown in onboarding.
3. Swap slot 4 on `BoneDockView` between QR Scan and monochrome AI glyph based on `AiPrefs.isEnabled()`.
4. Add `AiProviderClient` (OpenCode Go/Zen + OpenRouter `/models` discovery + chat/completions) and `AiMemoryStore` + `BoneAiMemoryFragment` (browse, edit, export ZIP via SAF).

### Phase 2 — Sandbox + Visual Browser Control
1. Bundle `just-bash/browser` (~358 KB gzipped asset) into `//bone/android` assets and host it inside a locked-down hidden `WebContents` (`WebContentsFactory` + `JavascriptInjector`).
2. Implement `BoneBrowserDriver` (compact `@eN` DOM snapshot, `RenderWidgetHostView.writeContentBitmapToDiskAsync` JPEG screenshots, animated visual tap/type/scroll, tab management).
3. Implement `BoneAiComposerSheet`, `BoneAiOverlayView` (with `FLAG_KEEP_SCREEN_ON`, border aura, tap ripples, floating status pill, expandable live CLI drawer, instant Stop), and `BoneAiModalSheet` (`ask` / `done` + floating Resume chip).

### Phase 3 — Hardening & Continuous Evals
1. Promote the `.tmp/ai-discovery/harness/` eval suite into a permanent `evals/ai/` suite in the repo and expand to harder real-world scenarios (multi-frame/iframe, shadow DOM, infinite scroll, error recovery, CAPTCHA/2FA refusal, memory recall & updates).
2. Add Anthropic `messages` + OpenAI `responses` + Google `generate-content` adapters to `AiProviderClient` so every OpenCode Zen/Go model (Claude, GPT, Gemini, DeepSeek, MiMo) works seamlessly via `/models` auto-routing.
3. Optional: add a small C++ JNI helper in `//bone/android` calling `RenderFrameHost::ExecuteJavaScriptInIsolatedWorld` so DOM inspection never touches page globals.
