---
name: Chromium hooks, just-bash V8 sandbox, and modular SurfaceDriver findings
description: Verified Chromium APIs in pinned 159.x source, just-bash/browser V8 benchmark, and zero-upstream-patch architecture with Android OS extraction path
---

All Chromium APIs below were verified directly in `chromium/src` (pinned at `CHROMIUM_VERSION`), and `just-bash` was benchmarked inside real Chromium V8 (`chromium-1228`).

## 1. Zero upstream Chromium patches needed

Every piece of Bone's in-browser AI agent can live inside `//bone` (`src/android/chrome_java_sources.gni`) with **0 lines** of upstream Chromium patches:

- **Dock & `+` long-press:** `BoneDockView.java`, `BoneChromeView.java`, `BoneBrowser.java` are already Bone-owned. Long-press on `+` uses `ListMenuHost` (same pattern as `BoneBrowser.showTabsMenu`).
- **Settings entry & sub-screen:** `BoneSettings.java` is already hooked into `SettingsActivity` via `BoneSettings.pruner()` and `SettingsSearchCoordinator`. Adding an "AI" row to `MainSettings` that opens `BoneAiSettingsFragment` (`extends ChromeBaseSettingsFragment`) via `SettingsNavigation.startSettings(context, BoneAiSettingsFragment.class)` requires no upstream XML or Java changes.
- **Screenshots:** `WebContents.getRenderWidgetHostView().writeContentBitmapToDiskAsync(width, height, path, callback)` is a public `content_public` Java API (`RenderWidgetHostViewAndroid::WriteContentBitmapToDiskAsync` -> `CopyFromSurface` -> async compress & save on thread pool).
- **Page JS evaluation (verified on official release APK + Android 16 emulator):**
  - `WebContents.evaluateJavaScript()` is **WebUI-only** (`CHECK(CanExecuteJavaScript())` in `RenderFrameHostImpl::ExecuteJavaScript`). Do NOT use it on web pages.
  - `WebContents.evaluateJavaScriptForTests()` is **stripped by `jni_zero` in official release builds** (`is_official_build = true`) and throws `RuntimeException: Native method not present` at runtime. Do NOT use `*ForTests` methods.
  - **Working production API:** `RenderFrameHost.executeJavaScriptInIsolatedWorld(script, worldId, callback)` is compiled and JNI-registered in official release builds (`libchrome__jni_registration.cc`). Two C++ `CHECK`s MUST be satisfied:
    1. `ISOLATED_WORLD_ID_GLOBAL (0) < world_id <= ISOLATED_WORLD_ID_MAX (11)` (`IsolatedWorldIds.ISOLATED_WORLD_ID_MAX` works cleanly without colliding with Chrome worlds `2..7`).
    2. `AssertFrameWasCommitted()` — guard with `rfh.isRenderFrameLive() && rfh.getLifecycleState() == LifecycleState.ACTIVE`.
  - **Sandbox main-world bridge:** In `BoneAiSandboxWebContents`, the hidden `WebContents` must be initialized with `ContentView.createContentView` + `wc.setDelegates(..., windowAndroid, ...)` and observed via `WebContentsObserver.documentLoadedInPrimaryMainFrame`. From isolated world `ISOLATED_WORLD_ID_MAX`, append an inline `<script>` to run `just-bash` in the sandbox page's main world (where `JavascriptInjector`'s `__boneBridge` lives; CSP `default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval'` allows inline scripts while blocking all network/fetch), and communicate between isolated world and main world using `CustomEvent` with JSON string `detail` (`bone-exec` / `bone-resolve`). Keep `@UsedByReflection("JavascriptInjector")` on `public final class JsBridge` and its `@JavascriptInterface` methods so R8 does not strip them.
- **Keep screen awake:** `activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)` while agent is executing; clear immediately on yield (`ask`), `done`, stop, error, or activity pause/destroy.
- **Private storage & export:** `context.getFilesDir()/ai/memory/` (`values.md`, `notes/`, `scratch/`). Export via Android Storage Access Framework (`Intent.ACTION_CREATE_DOCUMENT` with `application/zip` or `text/markdown`) needs zero storage permissions and zero `file_paths.xml` patches.

## 2. `just-bash` inside Chromium's own V8 sandbox (measured)

Tested `just-bash@3.6.4` (`just-bash/browser` entry point) bundled with `Bun.build({ target: "browser", minify: true })`:

- Only one Node builtin import remains in `just-bash/dist/bundle/browser.js`: `node:zlib` (shimmed in 3 lines when gzip isn't needed inside the shell).
- **Bundle size:** 1,237.9 KB raw, **358.9 KB gzipped** (negligible on a 183 MB APK).
- **Measured inside real Chromium V8:**
  - One-time parse + load: **216.5 ms** (lazy-loaded only when the user opens AI).
  - `new Bash({ fs, customCommands })`: **16.1 ms**.
  - 3 full pipelines (`ls -la && cat`, `browser snap | jq | grep`, `echo > file && grep -rn`): **32.6 ms total (~10 ms/cmd)**.
- **Hosting inside Bone:** Spawn a dedicated hidden `WebContents` via `WebContentsFactory.createWebContents(profile, /* initiallyHidden= */ true, /* initializeRenderer= */ true)` (or `createWebContentsWithSeparateStoragePartitionForExperiment`), attach a `@JavascriptInterface` bridge via `JavascriptInjector.fromWebContents(wc)` on a locked-down local sandbox document (`Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'`), and resolve async `browser` / `fs` calls back to JS via Promise callbacks. Verified in real Chromium V8: `fetch("https://example.com")` inside the sandbox is blocked by CSP (`cspBlockedFetch: true`), while piped `browser snap | grep > /memory/found.txt` executes and syncs cleanly back across the bridge. Crashes or runaway scripts stay confined to that hidden renderer process and can be recycled without affecting user tabs.
- **Pure-Java memory store verified:** Prototyped and tested `AiMemoryStore.java` with zero Chromium/Android dependencies (`javac` + `java`): path-traversal guard (`resolveSafe` blocks `/memory/../../etc/passwd`), Bruv-style startup index (`values.md` + `notes/*.md` titles), and standard `java.util.zip.ZipOutputStream` export.

## 3. Modular extraction path (Android OS control later)

Keep the implementation split into three strictly separated packages so the agent core can later be extracted into a standalone Android OS-control app:

1. **Agent Core** (zero Chromium imports): `SurfaceDriver` interface, `AiAgentSession` loop + screenshot pruning, `AiProviderClient`, `AiMemoryStore`, `AiSandboxBridge` (`just-bash`).
2. **Surface Drivers:**
   - Now: `BoneBrowserDriver` (`Tab`, `WebContents`, `RenderWidgetHostView`, `MotionEvent`, tabs/navigation/page JS).
   - Later (standalone app): `AndroidOsDriver` using Android 15 `AccessibilityService` (`getRootInActiveWindow()` -> `snapshot()`, `takeScreenshot()` respecting ~333 ms throttle and `FLAG_SECURE`, `dispatchGesture()` -> tap/scroll, `ACTION_SET_TEXT` -> type) + `SYSTEM_ALERT_WINDOW` floating overlay. Note: Play Store restricts `AccessibilityService` automation; sideloaded/open-source APK distribution is unaffected.
3. **Host UI Shell:** `BoneDockView` / `BoneBrowser` integration, `BoneAiComposerSheet`, `BoneAiOverlayView` (border aura + tap ripples + floating status pill + expandable CLI drawer), `BoneAiModalSheet`, `BoneAiSettingsFragment`, `BoneAiMemoryFragment`.
