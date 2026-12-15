// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.browser;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;

import org.chromium.base.Log;
import org.chromium.base.version_info.VersionInfo;
import org.chromium.bone.ai.core.AiMemoryStore;
import org.chromium.bone.ai.core.AiSandboxExecutor;
import org.chromium.bone.ai.core.SurfaceDriver;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.build.annotations.UsedByReflection;
import org.chromium.chrome.browser.content.WebContentsFactory;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.components.embedder_support.view.ContentView;
import org.chromium.content_public.browser.GlobalRenderFrameHostId;
import org.chromium.content_public.browser.JavaScriptCallback;
import org.chromium.content_public.browser.JavascriptInjector;
import org.chromium.content_public.browser.LifecycleState;
import org.chromium.content_public.browser.LoadUrlParams;
import org.chromium.content_public.browser.Page;
import org.chromium.content_public.browser.RenderFrameHost;
import org.chromium.content_public.browser.WebContents;
import org.chromium.content_public.browser.WebContentsObserver;
import org.chromium.content_public.common.IsolatedWorldIds;
import org.chromium.ui.base.ViewAndroidDelegate;
import org.chromium.ui.base.WindowAndroid;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;

/**
 * Hosts {@code vercel-labs/just-bash} inside a dedicated, hidden, CSP-locked Chromium
 * {@link WebContents} renderer process.
 *
 * <p>Uses {@link RenderFrameHost#executeJavaScriptInIsolatedWorld} (which is compiled into official
 * release builds, unlike {@code evaluateJavaScriptForTests}) to inject {@code just-bash} into the
 * sandbox's main world where {@code __boneBridge} lives, and dispatches commands via {@code
 * CustomEvent} on {@code document}. Outbound network requests are blocked by CSP.
 */
@NullMarked
public final class BoneAiSandboxWebContents implements AiSandboxExecutor {
    private static final String TAG = "BoneAiSandbox";
    private static final String ASSET_NAME = "bone_just_bash.js.gz";
    private static final int SANDBOX_WORLD_ID = IsolatedWorldIds.ISOLATED_WORLD_ID_MAX;

    /** Locked-down sandbox page: blocks all network I/O via CSP, wires CustomEvent listeners. */
    private static final String SANDBOX_HTML =
            "<!doctype html><html><head>"
                    + "<meta http-equiv=\"Content-Security-Policy\""
                    + " content=\"default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval'\">"
                    + "</head><body><script>"
                    + "document.addEventListener('bone-exec', function(e) {"
                    + "  var d = JSON.parse(e.detail);"
                    + "  if (globalThis.__boneExec) globalThis.__boneExec(d.id, d.cmd);"
                    + "});"
                    + "document.addEventListener('bone-resolve', function(e) {"
                    + "  var d = JSON.parse(e.detail);"
                    + "  if (globalThis.__boneResolve) globalThis.__boneResolve(d.id, d.json);"
                    + "});"
                    + "</script></body></html>";

    private static @Nullable String sCachedBundleJs;

    private final Context mContext;
    private final Profile mProfile;
    private final @Nullable WindowAndroid mWindowAndroid;
    private final SurfaceDriver mDriver;
    private final AiMemoryStore mMemory;
    private final FallbackShell mFallback;
    private final Handler mUiHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mBridgePool = Executors.newCachedThreadPool();
    private final AtomicInteger mExecSeq = new AtomicInteger(0);
    private final Map<Integer, PendingExec> mPendingExecs = new ConcurrentHashMap<>();

    private @Nullable WebContents mWebContents;
    private @Nullable WebContentsObserver mObserver;
    private volatile boolean mReady;
    private volatile boolean mDestroyed;
    private final AtomicReference<SurfaceDriver.@Nullable ScreenshotData> mLastShot =
            new AtomicReference<>();

    private static final class PendingExec {
        final CountDownLatch latch = new CountDownLatch(1);
        @Nullable String resultJson;
    }

    public BoneAiSandboxWebContents(
            Context context,
            Profile profile,
            @Nullable WindowAndroid windowAndroid,
            SurfaceDriver driver,
            AiMemoryStore memory) {
        mContext = context.getApplicationContext();
        mProfile = profile;
        mWindowAndroid = windowAndroid;
        mDriver = driver;
        mMemory = memory;
        mFallback = new FallbackShell(driver, memory);
    }

    private synchronized boolean ensureBooted() {
        if (mReady && mWebContents != null && !mWebContents.isDestroyed()) return true;
        if (mDestroyed) return false;
        try {
            String bundle = loadBundleJs(mContext);
            CountDownLatch loaded = new CountDownLatch(1);
            AtomicReference<@Nullable Exception> err = new AtomicReference<>();

            mUiHandler.post(
                    () -> {
                        try {
                            WebContents wc =
                                    WebContentsFactory.createWebContents(
                                            mProfile,
                                            /* initiallyHidden= */ true,
                                            /* initializeRenderer= */ false);
                            ContentView cv = ContentView.createContentView(mContext, wc);
                            wc.setDelegates(
                                    VersionInfo.getProductVersion(),
                                    ViewAndroidDelegate.createBasicDelegate(cv),
                                    cv,
                                    mWindowAndroid,
                                    WebContents.createDefaultInternalsHolder());
                            mWebContents = wc;

                            JavascriptInjector injector = JavascriptInjector.fromWebContents(wc);
                            if (injector != null) {
                                injector.addPossiblyUnsafeInterface(
                                        new JsBridge(), "__boneBridge", JavascriptInterface.class);
                            }

                            mObserver =
                                    new WebContentsObserver(wc) {
                                        private boolean mInjected;

                                        @Override
                                        public void documentLoadedInPrimaryMainFrame(
                                                Page page,
                                                GlobalRenderFrameHostId rfhId,
                                                @LifecycleState int rfhLifecycleState) {
                                            if (mInjected || mDestroyed || wc.isDestroyed()) return;
                                            mInjected = true;
                                            injectIntoMainWorld(
                                                    wc,
                                                    bundle + "\n" + buildBootstrapJs(),
                                                    res -> {
                                                        if (!"\"ready\"".equals(res)) {
                                                            err.set(
                                                                    new IllegalStateException(
                                                                            "Bootstrap returned: "
                                                                                    + res));
                                                        }
                                                        loaded.countDown();
                                                    });
                                        }
                                    };

                            wc.getNavigationController()
                                    .loadUrl(
                                            LoadUrlParams.createLoadDataParams(
                                                    SANDBOX_HTML, "text/html", false));
                        } catch (Exception e) {
                            err.set(e);
                            loaded.countDown();
                        }
                    });

            if (!loaded.await(10, TimeUnit.SECONDS) || err.get() != null) {
                Log.w(TAG, "Sandbox boot fell back: %s", err.get());
                destroyWebContentsOnUi();
                return false;
            }
            mReady = true;
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Sandbox boot failed, using fallback shell", e);
            return false;
        }
    }

    /**
     * Runs {@code mainWorldCode} inside the sandbox page's main world (where {@code __boneBridge}
     * lives) by appending a {@code <script>} element from our isolated world.
     */
    private static void injectIntoMainWorld(
            WebContents wc,
            String mainWorldCode,
            @Nullable JavaScriptCallback cb) {
        RenderFrameHost rfh = wc.getMainFrame();
        if (rfh == null
                || !rfh.isRenderFrameLive()
                || rfh.getLifecycleState() != LifecycleState.ACTIVE) {
            if (cb != null) cb.handleJavaScriptResult("\"no_frame\"");
            return;
        }
        String loader =
                "(() => {"
                        + "const s = document.createElement('script');"
                        + "s.textContent = "
                        + JSONObject.quote(mainWorldCode)
                        + ";"
                        + "(document.head || document.documentElement).appendChild(s);"
                        + "s.remove();"
                        + "return document.documentElement.getAttribute('data-bone-ready') || 'err';"
                        + "})()";
        rfh.executeJavaScriptInIsolatedWorld(loader, SANDBOX_WORLD_ID, cb);
    }

    private static void dispatchEventToMainWorld(WebContents wc, String eventName, String detailJson) {
        RenderFrameHost rfh = wc.getMainFrame();
        if (rfh == null
                || !rfh.isRenderFrameLive()
                || rfh.getLifecycleState() != LifecycleState.ACTIVE) {
            return;
        }
        String script =
                "document.dispatchEvent(new CustomEvent("
                        + JSONObject.quote(eventName)
                        + ", { detail: "
                        + JSONObject.quote(detailJson)
                        + " }));";
        rfh.executeJavaScriptInIsolatedWorld(script, SANDBOX_WORLD_ID, null);
    }

    private String buildBootstrapJs() {
        Map<String, String> files = mMemory.snapshotTextFiles();
        JSONObject initial = new JSONObject(files);
        return "(() => {"
                + "const { Bash, InMemoryFs, defineCommand } = globalThis.BoneBash;"
                + "const initFiles = "
                + initial.toString()
                + ";"
                + "const fs = new InMemoryFs(initFiles);"
                + "fs.mkdirSync('/memory/notes', { recursive: true });"
                + "fs.mkdirSync('/memory/scratch', { recursive: true });"
                + "let nextCallId = 1;"
                + "const pending = new Map();"
                + "globalThis.__boneResolve = (id, json) => {"
                + "  const fn = pending.get(id);"
                + "  if (fn) { pending.delete(id); fn(JSON.parse(json)); }"
                + "};"
                + "function bridgeBrowser(args) {"
                + "  return new Promise((resolve) => {"
                + "    const id = nextCallId++;"
                + "    pending.set(id, resolve);"
                + "    globalThis.__boneBridge.callBrowser(id, JSON.stringify(args));"
                + "  });"
                + "}"
                + "const browserCmd = defineCommand('browser', async (args) => {"
                + "  return await bridgeBrowser(args);"
                + "});"
                + "const jsCmd = defineCommand('js', async (args) => {"
                + "  try {"
                + "    const code = args[0] === '-e' ? args.slice(1).join(' ') : args.join(' ');"
                + "    if (!code) return { stdout: '', stderr: 'Usage: js -e <expr>\\n', exitCode: 1 };"
                + "    const val = (new Function('\"use strict\"; return (' + code + ');'))();"
                + "    const out = typeof val === 'string' ? val : JSON.stringify(val, null, 2);"
                + "    return { stdout: out + '\\n', stderr: '', exitCode: 0 };"
                + "  } catch (e) { return { stdout: '', stderr: 'js error: ' + e.message + '\\n', exitCode: 1 }; }"
                + "});"
                + "const bash = new Bash({ fs, cwd: '/memory', customCommands: [browserCmd, jsCmd] });"
                + "let knownFiles = new Set(Object.keys(initFiles));"
                + "async function walkMem(dir, acc) {"
                + "  let entries = []; try { entries = await fs.readdir(dir); } catch { return; }"
                + "  for (const name of entries) {"
                + "    const p = dir === '/' ? '/' + name : dir + '/' + name;"
                + "    const st = await fs.stat(p);"
                + "    if (st.isDirectory) await walkMem(p, acc);"
                + "    else if (st.isFile) { try { acc[p] = await fs.readFile(p); } catch {} }"
                + "  }"
                + "}"
                + "globalThis.__boneExec = async (execId, cmd) => {"
                + "  try {"
                + "    const r = await bash.exec(cmd);"
                + "    const cur = {}; await walkMem('/memory', cur);"
                + "    const deleted = [];"
                + "    for (const k of knownFiles) { if (!(k in cur)) deleted.push(k); }"
                + "    knownFiles = new Set(Object.keys(cur));"
                + "    globalThis.__boneBridge.onExecDone(execId, JSON.stringify({ stdout: r.stdout, stderr: r.stderr, exitCode: r.exitCode, files: cur, deleted }));"
                + "  } catch (e) {"
                + "    globalThis.__boneBridge.onExecDone(execId, JSON.stringify({ stdout: '', stderr: String(e), exitCode: 1, files: {}, deleted: [] }));"
                + "  }"
                + "};"
                + "document.addEventListener('bone-exec', (ev) => {"
                + "  try { const d = JSON.parse(ev.detail); globalThis.__boneExec(d.id, d.cmd); } catch (e) {}"
                + "});"
                + "document.addEventListener('bone-resolve', (ev) => {"
                + "  try { const d = JSON.parse(ev.detail); globalThis.__boneResolve(d.id, d.json); } catch (e) {}"
                + "});"
                + "document.documentElement.setAttribute('data-bone-ready', 'ready');"
                + "})();";
    }

    @Override
    public ExecResult exec(String command) throws Exception {
        if (!ensureBooted()) {
            return mFallback.exec(command);
        }
        mLastShot.set(null);
        int execId = mExecSeq.incrementAndGet();
        PendingExec pe = new PendingExec();
        mPendingExecs.put(execId, pe);

        String detail = new JSONObject().put("id", execId).put("cmd", command).toString();
        mUiHandler.post(
                () -> {
                    WebContents wc = mWebContents;
                    if (wc == null || wc.isDestroyed()) {
                        pe.resultJson =
                                "{\"stdout\":\"\",\"stderr\":\"Sandbox destroyed\",\"exitCode\":1}";
                        pe.latch.countDown();
                        return;
                    }
                    dispatchEventToMainWorld(wc, "bone-exec", detail);
                });

        boolean ok = pe.latch.await(30, TimeUnit.SECONDS);
        mPendingExecs.remove(execId);
        if (!ok || pe.resultJson == null) {
            return ExecResult.err("Sandbox command timed out after 30s\n", 124);
        }
        JSONObject obj = new JSONObject(pe.resultJson);
        JSONObject filesObj = obj.optJSONObject("files");
        if (filesObj != null) {
            Map<String, String> map = new HashMap<>();
            Iterator<String> it = filesObj.keys();
            while (it.hasNext()) {
                String k = it.next();
                map.put(k, filesObj.optString(k, ""));
            }
            Set<String> deleted = new HashSet<>();
            JSONArray delArr = obj.optJSONArray("deleted");
            if (delArr != null) {
                for (int i = 0; i < delArr.length(); i++) {
                    deleted.add(delArr.optString(i, ""));
                }
            }
            mMemory.syncTextFilesFromSandbox(map, deleted);
        }
        return new ExecResult(
                obj.optString("stdout", ""),
                obj.optString("stderr", ""),
                obj.optInt("exitCode", 0),
                mLastShot.getAndSet(null),
                null);
    }

    private void destroyWebContentsOnUi() {
        mUiHandler.post(
                () -> {
                    if (mObserver != null) {
                        mObserver.observe(null);
                        mObserver = null;
                    }
                    if (mWebContents != null && !mWebContents.isDestroyed()) {
                        mWebContents.destroy();
                    }
                    mWebContents = null;
                });
    }

    @Override
    public void destroy() {
        mDestroyed = true;
        mReady = false;
        mBridgePool.shutdownNow();
        for (PendingExec pe : mPendingExecs.values()) {
            pe.latch.countDown();
        }
        mPendingExecs.clear();
        destroyWebContentsOnUi();
    }

    @UsedByReflection("JavascriptInjector")
    public final class JsBridge {
        @JavascriptInterface
        @UsedByReflection("JavascriptInjector")
        public void callBrowser(int callId, String argsJson) {
            mBridgePool.execute(
                    () -> {
                        JSONObject reply = new JSONObject();
                        try {
                            JSONArray arr = new JSONArray(argsJson);
                            List<String> args = new ArrayList<>(arr.length());
                            for (int i = 0; i < arr.length(); i++) args.add(arr.optString(i, ""));
                            ExecResult res = BrowserCli.dispatch(mDriver, args);
                            if (res.screenshot != null) mLastShot.set(res.screenshot);
                            reply.put("stdout", res.stdout);
                            reply.put("stderr", res.stderr);
                            reply.put("exitCode", res.exitCode);
                        } catch (Exception e) {
                            try {
                                reply.put("stdout", "");
                                reply.put("stderr", "bridge error: " + e.getMessage() + "\n");
                                reply.put("exitCode", 1);
                            } catch (Exception ignored) {
                            }
                        }
                        String detail;
                        try {
                            detail =
                                    new JSONObject()
                                            .put("id", callId)
                                            .put("json", reply.toString())
                                            .toString();
                        } catch (Exception e) {
                            return;
                        }
                        mUiHandler.post(
                                () -> {
                                    WebContents wc = mWebContents;
                                    if (wc != null && !wc.isDestroyed()) {
                                        dispatchEventToMainWorld(wc, "bone-resolve", detail);
                                    }
                                });
                    });
        }

        @JavascriptInterface
        @UsedByReflection("JavascriptInjector")
        public void onExecDone(int execId, String resultJson) {
            PendingExec pe = mPendingExecs.get(execId);
            if (pe != null) {
                pe.resultJson = resultJson;
                pe.latch.countDown();
            }
        }
    }

    private static synchronized String loadBundleJs(Context context) throws Exception {
        if (sCachedBundleJs != null) return sCachedBundleJs;
        try (InputStream raw = context.getAssets().open(ASSET_NAME);
                GZIPInputStream gz = new GZIPInputStream(raw);
                ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = gz.read(buf)) > 0) bos.write(buf, 0, n);
            sCachedBundleJs = bos.toString(StandardCharsets.UTF_8.name());
            return sCachedBundleJs;
        }
    }
}
