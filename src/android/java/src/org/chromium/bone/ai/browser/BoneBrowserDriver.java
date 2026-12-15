// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.browser;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.view.MotionEvent;
import android.view.View;

import org.chromium.bone.ai.core.AiMemoryStore;
import org.chromium.bone.ai.core.SurfaceDriver;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab.TabLaunchType;
import org.chromium.chrome.browser.tab.TabSelectionType;
import org.chromium.chrome.browser.tabmodel.TabModel;
import org.chromium.chrome.browser.tabmodel.TabModelSelector;
import org.chromium.chrome.browser.tabmodel.TabModelUtils;
import org.chromium.content_public.browser.LifecycleState;
import org.chromium.content_public.browser.LoadUrlParams;
import org.chromium.content_public.browser.RenderFrameHost;
import org.chromium.content_public.browser.RenderWidgetHostView;
import org.chromium.content_public.browser.WebContents;
import org.chromium.content_public.common.IsolatedWorldIds;
import org.chromium.ui.base.PageTransition;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Chromium implementation of {@link SurfaceDriver} for Bone.
 *
 * <p>Controls the live active {@link Tab} and {@link WebContents} visually (real taps, scroll,
 * typing, multi-tab navigation, and GPU screenshots via {@link
 * RenderWidgetHostView#writeContentBitmapToDiskAsync}).
 */
@NullMarked
public final class BoneBrowserDriver implements SurfaceDriver {
    public interface VisualFeedback {
        void onTapVisual(float screenX, float screenY);

        void onScreenshotFlash();
    }

    private static final int MAX_SHOT_WIDTH = 540;
    private static final int JPEG_QUALITY = 72;
    /** Dedicated isolated world ID within (GLOBAL, MAX] for Bone's DOM helper. */
    private static final int BONE_ISOLATED_WORLD_ID = IsolatedWorldIds.ISOLATED_WORLD_ID_MAX;

    private final ChromeActivity mActivity;
    private final AiMemoryStore mMemory;
    private final @Nullable VisualFeedback mFeedback;
    private final Handler mUiHandler = new Handler(Looper.getMainLooper());
    private final Map<String, ElementInfo> mLastRefs = new ConcurrentHashMap<>();
    private final AtomicInteger mShotSeq = new AtomicInteger(0);

    public BoneBrowserDriver(
            ChromeActivity activity,
            AiMemoryStore memory,
            @Nullable VisualFeedback feedback) {
        mActivity = activity;
        mMemory = memory;
        mFeedback = feedback;
    }

    private @Nullable Tab currentTabUi() {
        if (mActivity.isActivityFinishingOrDestroyed() || !mActivity.areTabModelsInitialized()) {
            return null;
        }
        return mActivity.getTabModelSelector().getCurrentTab();
    }

    private <T> T onUiSync(Callable<T> task) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return task.call();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Exception> err = new AtomicReference<>();
        mUiHandler.post(
                () -> {
                    try {
                        result.set(task.call());
                    } catch (Exception e) {
                        err.set(e);
                    } finally {
                        latch.countDown();
                    }
                });
        if (!latch.await(15, TimeUnit.SECONDS)) {
            throw new IllegalStateException("UI thread timed out");
        }
        if (err.get() != null) throw err.get();
        return result.get();
    }

    private String evalJsOnActiveTab(String script) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> out = new AtomicReference<>("null");
        AtomicReference<Exception> err = new AtomicReference<>();
        mUiHandler.post(
                () -> {
                    Tab tab = currentTabUi();
                    WebContents wc = tab != null ? tab.getWebContents() : null;
                    RenderFrameHost rfh = wc != null && !wc.isDestroyed() ? wc.getMainFrame() : null;
                    if (rfh == null
                            || !rfh.isRenderFrameLive()
                            || rfh.getLifecycleState() != LifecycleState.ACTIVE) {
                        err.set(new IllegalStateException("No active web page"));
                        latch.countDown();
                        return;
                    }
                    rfh.executeJavaScriptInIsolatedWorld(
                            script,
                            BONE_ISOLATED_WORLD_ID,
                            json -> {
                                out.set(json != null ? json : "null");
                                latch.countDown();
                            });
                });
        if (!latch.await(12, TimeUnit.SECONDS)) {
            throw new IllegalStateException("JS evaluation timed out");
        }
        if (err.get() != null) throw err.get();
        return out.get();
    }

    @Override
    public SurfaceState getState() throws Exception {
        return onUiSync(
                () -> {
                    Tab tab = currentTabUi();
                    int count = 0;
                    if (mActivity.areTabModelsInitialized()) {
                        count = mActivity.getTabModelSelector().getCurrentModel().getCount();
                    }
                    String url = tab != null ? tab.getUrl().getSpec() : "about:blank";
                    String title = tab != null ? tab.getTitle() : "";
                    int w = 390;
                    int h = 844;
                    View v = tab != null ? tab.getView() : null;
                    float dp = mActivity.getResources().getDisplayMetrics().density;
                    if (v != null && v.getWidth() > 0 && dp > 0) {
                        w = Math.round(v.getWidth() / dp);
                        h = Math.round(v.getHeight() / dp);
                    }
                    return new SurfaceState(url, title, count, w, h);
                });
    }

    @Override
    public Snapshot snapshot(boolean includeAll) throws Exception {
        String script =
                "(() => {"
                        + "const all = "
                        + (includeAll ? "true" : "false")
                        + ";"
                        + "const vw = window.innerWidth, vh = window.innerHeight;"
                        + "const sel = 'a[href],button,input,select,textarea,[role=button],"
                        + "[role=link],[role=tab],[role=checkbox],[role=radio],[role=switch],"
                        + "[role=option],[onclick],canvas';"
                        + "const nodes = Array.from(document.querySelectorAll(sel));"
                        + "const els = []; let idx = 1;"
                        + "for (const el of nodes) {"
                        + "  const st = getComputedStyle(el);"
                        + "  if (st.display==='none'||st.visibility==='hidden'||parseFloat(st.opacity)===0) continue;"
                        + "  const r = el.getBoundingClientRect();"
                        + "  if (r.width < 4 || r.height < 4) continue;"
                        + "  const inVp = r.bottom >= -40 && r.top <= vh + 40 && r.right >= 0 && r.left <= vw;"
                        + "  if (!all && !inVp) continue;"
                        + "  const tag = el.tagName.toLowerCase();"
                        + "  const role = el.getAttribute('role') || (tag==='a' ? 'link' : tag==='input' ? 'input['+(el.type||'text')+']' : tag);"
                        + "  const label = (el.getAttribute('aria-label')||el.placeholder||el.innerText||el.textContent||el.getAttribute('name')||el.id||'').replace(/\\s+/g,' ').trim().slice(0,80);"
                        + "  const ref = '@e' + (idx++);"
                        + "  el.setAttribute('data-bone-ref', ref);"
                        + "  const item = { ref, role, text: label, x: Math.round(r.left), y: Math.round(r.top), w: Math.round(r.width), h: Math.round(r.height), disabled: !!el.disabled };"
                        + "  if (tag==='input'||tag==='textarea'||tag==='select') {"
                        + "    if (el.type==='checkbox'||el.type==='radio') item.checked = !!el.checked;"
                        + "    else if (el.value) item.value = el.type==='password' ? '***' : String(el.value).slice(0,60);"
                        + "  }"
                        + "  els.push(item);"
                        + "  if (els.length >= 80) break;"
                        + "}"
                        + "const txt = (document.body ? document.body.innerText : '').replace(/[ \\t]+/g,' ').replace(/\\n{3,}/g,'\\n\\n').trim().slice(0,2200);"
                        + "return JSON.stringify({ url: location.href, title: document.title, vw, vh, sy: Math.round(window.scrollY), sh: Math.round(document.documentElement.scrollHeight), els, txt });"
                        + "})()";

        String rawJsonStr = evalJsOnActiveTab(script);
        // evaluateJavaScriptForTests JSON-encodes the returned string.
        String unwrapped = unquoteJsonString(rawJsonStr);
        JSONObject obj = new JSONObject(unwrapped);
        JSONArray elsArr = obj.optJSONArray("els");
        List<ElementInfo> elements = new ArrayList<>();
        mLastRefs.clear();
        if (elsArr != null) {
            for (int i = 0; i < elsArr.length(); i++) {
                JSONObject e = elsArr.getJSONObject(i);
                Boolean checked = e.has("checked") ? e.getBoolean("checked") : null;
                String val = e.has("value") ? e.optString("value", null) : null;
                ElementInfo info =
                        new ElementInfo(
                                e.getString("ref"),
                                e.optString("role", ""),
                                e.optString("text", ""),
                                val,
                                checked,
                                e.optBoolean("disabled", false),
                                e.optInt("x"),
                                e.optInt("y"),
                                e.optInt("w"),
                                e.optInt("h"));
                elements.add(info);
                mLastRefs.put(info.ref, info);
            }
        }
        return new Snapshot(
                obj.optString("url", ""),
                obj.optString("title", ""),
                obj.optInt("vw", 390),
                obj.optInt("vh", 844),
                obj.optInt("sy", 0),
                obj.optInt("sh", 844),
                elements,
                obj.optString("txt", ""));
    }

    @Override
    public ScreenshotData screenshot() throws Exception {
        if (mFeedback != null) mUiHandler.post(mFeedback::onScreenshotFlash);

        File scratchDir = new File(mMemory.rootDir(), "scratch");
        scratchDir.mkdirs();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> pathRef = new AtomicReference<>("");
        AtomicReference<Exception> errRef = new AtomicReference<>();

        mUiHandler.post(
                () -> {
                    Tab tab = currentTabUi();
                    WebContents wc = tab != null ? tab.getWebContents() : null;
                    RenderWidgetHostView rwhv = wc != null ? wc.getRenderWidgetHostView() : null;
                    if (rwhv == null || !rwhv.isReady()) {
                        errRef.set(new IllegalStateException("Page surface not ready for screenshot"));
                        latch.countDown();
                        return;
                    }
                    rwhv.writeContentBitmapToDiskAsync(
                            MAX_SHOT_WIDTH,
                            0,
                            scratchDir.getAbsolutePath(),
                            saved -> {
                                pathRef.set(saved != null ? saved : "");
                                latch.countDown();
                            });
                });

        if (!latch.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Screenshot timed out");
        }
        if (errRef.get() != null) throw errRef.get();
        String rawPath = pathRef.get();
        if (rawPath == null || rawPath.isEmpty()) {
            throw new IllegalStateException("Screenshot capture returned empty path");
        }

        File rawFile = new File(rawPath);
        Bitmap bmp = BitmapFactory.decodeFile(rawFile.getAbsolutePath());
        if (bmp == null) {
            throw new IllegalStateException("Failed to decode captured bitmap");
        }
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w > MAX_SHOT_WIDTH && w > 0) {
            int nh = Math.max(1, Math.round((float) h * MAX_SHOT_WIDTH / w));
            Bitmap scaled = Bitmap.createScaledBitmap(bmp, MAX_SHOT_WIDTH, nh, true);
            bmp.recycle();
            bmp = scaled;
            w = bmp.getWidth();
            h = bmp.getHeight();
        }
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, jpeg);
        bmp.recycle();
        // Replace raw png with compact jpg in /memory/scratch/shot-XX.jpg.
        rawFile.delete();
        int idx = mShotSeq.incrementAndGet();
        String fname = String.format(Locale.ROOT, "shot-%02d.jpg", idx);
        File jpgFile = new File(scratchDir, fname);
        try (FileOutputStream fos = new FileOutputStream(jpgFile)) {
            fos.write(jpeg.toByteArray());
        }
        String b64 = Base64.encodeToString(jpeg.toByteArray(), Base64.NO_WRAP);
        return new ScreenshotData("image/jpeg", b64, w, h, "/memory/scratch/" + fname);
    }

    @Override
    public String tapRef(String ref) throws Exception {
        String script =
                "(() => {"
                        + "const targetRef = "
                        + JSONObject.quote(ref)
                        + ";"
                        + "let el = null;"
                        + "for (const n of document.querySelectorAll('[data-bone-ref]')) {"
                        + "  if (n.getAttribute('data-bone-ref') === targetRef) { el = n; break; }"
                        + "}"
                        + "if (!el) return JSON.stringify({found:false});"
                        + "el.scrollIntoView({block:'center',inline:'center',behavior:'instant'});"
                        + "const r = el.getBoundingClientRect();"
                        + "const cx = Math.round(r.left + r.width/2);"
                        + "const cy = Math.round(r.top + r.height/2);"
                        + "const evOpts = {bubbles:true,cancelable:true,composed:true,clientX:cx,clientY:cy,button:0};"
                        + "try { el.focus(); } catch {}"
                        + "try { el.dispatchEvent(new PointerEvent('pointerdown', evOpts)); } catch {}"
                        + "try { el.dispatchEvent(new MouseEvent('mousedown', evOpts)); } catch {}"
                        + "try { el.dispatchEvent(new PointerEvent('pointerup', evOpts)); } catch {}"
                        + "try { el.dispatchEvent(new MouseEvent('mouseup', evOpts)); } catch {}"
                        + "el.click();"
                        + "return JSON.stringify({found:true, x: cx, y: cy});"
                        + "})()";
        JSONObject info = new JSONObject(unquoteJsonString(evalJsOnActiveTab(script)));
        if (!info.optBoolean("found", false)) {
            ElementInfo cached = mLastRefs.get(ref);
            if (cached == null) {
                throw new IllegalArgumentException("Element " + ref + " not found; run browser snap");
            }
            return tapPoint(cached.x + cached.w / 2, cached.y + cached.h / 2);
        }
        int cx = info.getInt("x");
        int cy = info.getInt("y");
        emitTapFeedback(cx, cy);
        Thread.sleep(240);
        SurfaceState st = getState();
        return "Tapped " + ref + " (" + cx + ", " + cy + ") -> " + st.url;
    }

    private void emitTapFeedback(int cssX, int cssY) {
        if (mFeedback == null) return;
        float dp = mActivity.getResources().getDisplayMetrics().density;
        mUiHandler.post(
                () -> {
                    Tab tab = currentTabUi();
                    View view = tab != null ? tab.getContentView() : null;
                    if (view == null && tab != null) view = tab.getView();
                    if (view != null) {
                        int[] loc = new int[2];
                        view.getLocationOnScreen(loc);
                        mFeedback.onTapVisual(loc[0] + cssX * dp, loc[1] + cssY * dp);
                    }
                });
    }

    @Override
    public String tapPoint(int cssX, int cssY) throws Exception {
        emitTapFeedback(cssX, cssY);
        String script =
                "(() => {"
                        + "const cx = "
                        + cssX
                        + ", cy = "
                        + cssY
                        + ";"
                        + "const el = document.elementFromPoint(cx, cy);"
                        + "if (!el) return JSON.stringify({ok:false});"
                        + "const evOpts = {bubbles:true,cancelable:true,composed:true,clientX:cx,clientY:cy,button:0};"
                        + "try { el.focus(); } catch {}"
                        + "try { el.dispatchEvent(new PointerEvent('pointerdown', evOpts)); } catch {}"
                        + "try { el.dispatchEvent(new MouseEvent('mousedown', evOpts)); } catch {}"
                        + "try { el.dispatchEvent(new PointerEvent('pointerup', evOpts)); } catch {}"
                        + "try { el.dispatchEvent(new MouseEvent('mouseup', evOpts)); } catch {}"
                        + "if (typeof el.click === 'function') el.click();"
                        + "else el.dispatchEvent(new MouseEvent('click', evOpts));"
                        + "return JSON.stringify({ok:true, tag: el.tagName});"
                        + "})()";
        evalJsOnActiveTab(script);
        Thread.sleep(240);
        SurfaceState st = getState();
        return "Tapped (" + cssX + ", " + cssY + ") -> " + st.url;
    }

    @Override
    public String typeInto(String ref, String text, boolean submit) throws Exception {
        String script =
                "(() => {"
                        + "const targetRef = "
                        + JSONObject.quote(ref)
                        + ";"
                        + "let el = null;"
                        + "for (const n of document.querySelectorAll('[data-bone-ref]')) {"
                        + "  if (n.getAttribute('data-bone-ref') === targetRef) { el = n; break; }"
                        + "}"
                        + "if (!el) return JSON.stringify({ok:false, err:'Element not found'});"
                        + "el.scrollIntoView({block:'center',behavior:'instant'});"
                        + "const r = el.getBoundingClientRect();"
                        + "el.focus();"
                        + "const val = "
                        + JSONObject.quote(text)
                        + ";"
                        + "const proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;"
                        + "const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;"
                        + "if (setter) setter.call(el, val); else el.value = val;"
                        + "el.dispatchEvent(new Event('input', {bubbles:true}));"
                        + "el.dispatchEvent(new Event('change', {bubbles:true}));"
                        + (submit
                                ? "el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,bubbles:true}));"
                                        + "el.dispatchEvent(new KeyboardEvent('keyup',{key:'Enter',code:'Enter',keyCode:13,bubbles:true}));"
                                        + "if (el.form) el.form.requestSubmit ? el.form.requestSubmit() : el.form.submit();"
                                : "")
                        + "return JSON.stringify({ok:true, x: Math.round(r.left + r.width/2), y: Math.round(r.top + r.height/2)});"
                        + "})()";
        JSONObject res = new JSONObject(unquoteJsonString(evalJsOnActiveTab(script)));
        if (!res.optBoolean("ok", false)) {
            throw new IllegalArgumentException(res.optString("err", "Failed to type into " + ref));
        }
        float dp = mActivity.getResources().getDisplayMetrics().density;
        int cx = res.optInt("x", 0);
        int cy = res.optInt("y", 0);
        if (mFeedback != null && cx > 0 && cy > 0) {
            mUiHandler.post(
                    () -> {
                        Tab tab = currentTabUi();
                        View view = tab != null ? tab.getContentView() : null;
                        if (view != null) {
                            int[] loc = new int[2];
                            view.getLocationOnScreen(loc);
                            mFeedback.onTapVisual(loc[0] + cx * dp, loc[1] + cy * dp);
                        }
                    });
        }
        Thread.sleep(submit ? 300 : 120);
        return "Typed \"" + text + "\" into " + ref + (submit ? " and submitted" : "");
    }

    @Override
    public String pressKey(String key) throws Exception {
        String script =
                "(() => {"
                        + "const t = document.activeElement || document.body;"
                        + "const k = "
                        + JSONObject.quote(key)
                        + ";"
                        + "t.dispatchEvent(new KeyboardEvent('keydown',{key:k,code:k,bubbles:true}));"
                        + "t.dispatchEvent(new KeyboardEvent('keyup',{key:k,code:k,bubbles:true}));"
                        + "if (k==='Enter' && t.form) { t.form.requestSubmit ? t.form.requestSubmit() : t.form.submit(); }"
                        + "return 'ok';"
                        + "})()";
        evalJsOnActiveTab(script);
        Thread.sleep(160);
        return "Pressed " + key;
    }

    @Override
    public String scroll(String direction, int amountPx) throws Exception {
        int dx = "right".equals(direction) ? amountPx : "left".equals(direction) ? -amountPx : 0;
        int dy = "down".equals(direction) ? amountPx : "up".equals(direction) ? -amountPx : 0;
        String script =
                "(() => { window.scrollBy({left:"
                        + dx
                        + ",top:"
                        + dy
                        + ",behavior:'smooth'});"
                        + "return JSON.stringify({sy:Math.round(window.scrollY), sh:Math.round(document.documentElement.scrollHeight)}); })()";
        JSONObject o = new JSONObject(unquoteJsonString(evalJsOnActiveTab(script)));
        Thread.sleep(240);
        return "Scrolled "
                + direction
                + " "
                + amountPx
                + "px (scrollY="
                + o.optInt("sy")
                + "/"
                + o.optInt("sh")
                + ")";
    }

    @Override
    public String waitFor(int ms, @Nullable String text, @Nullable String selector)
            throws Exception {
        int clamped = Math.max(50, Math.min(5000, ms));
        if (text == null && selector == null) {
            Thread.sleep(clamped);
            return "Waited " + clamped + "ms";
        }
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            String check =
                    selector != null
                            ? "!!document.querySelector(" + JSONObject.quote(selector) + ")"
                            : "(document.body && document.body.innerText.includes("
                                    + JSONObject.quote(text)
                                    + "))";
            if ("true".equals(evalJsOnActiveTab(check))) {
                return selector != null
                        ? "Selector " + selector + " appeared"
                        : "Text \"" + text + "\" appeared";
            }
            Thread.sleep(200);
        }
        return "Timed out waiting";
    }

    @Override
    public String openUrl(String url) throws Exception {
        String fixed = normalizeUrl(url);
        onUiSync(
                () -> {
                    Tab tab = currentTabUi();
                    if (tab == null) throw new IllegalStateException("No active tab");
                    tab.loadUrl(new LoadUrlParams(fixed, PageTransition.TYPED));
                    return null;
                });
        waitForLoadSettled();
        SurfaceState st = getState();
        return "Opened " + st.url + " — \"" + st.title + "\"";
    }

    @Override
    public String newTab(@Nullable String url) throws Exception {
        String target = url != null && !url.isEmpty() ? normalizeUrl(url) : "about:blank";
        onUiSync(
                () -> {
                    TabModelSelector sel = mActivity.getTabModelSelector();
                    sel.openNewTab(
                            new LoadUrlParams(target, PageTransition.TYPED),
                            TabLaunchType.FROM_CHROME_UI,
                            currentTabUi(),
                            sel.isIncognitoSelected());
                    return null;
                });
        waitForLoadSettled();
        SurfaceState st = getState();
        return "Opened new tab: " + st.url + " — \"" + st.title + "\"";
    }

    @Override
    public List<TabInfo> listTabs() throws Exception {
        return onUiSync(
                () -> {
                    List<TabInfo> out = new ArrayList<>();
                    if (!mActivity.areTabModelsInitialized()) return out;
                    TabModel model = mActivity.getTabModelSelector().getCurrentModel();
                    Tab active = model.getTabAt(model.index());
                    for (int i = 0; i < model.getCount(); i++) {
                        Tab t = model.getTabAt(i);
                        if (t == null || t.isClosing()) continue;
                        out.add(
                                new TabInfo(
                                        i + 1,
                                        t == active,
                                        t.getTitle(),
                                        t.getUrl().getSpec()));
                    }
                    return out;
                });
    }

    @Override
    public String switchTab(int index1Based) throws Exception {
        return onUiSync(
                () -> {
                    TabModelSelector sel = mActivity.getTabModelSelector();
                    TabModel model = sel.getCurrentModel();
                    int idx = index1Based - 1;
                    if (idx < 0 || idx >= model.getCount()) {
                        throw new IllegalArgumentException(
                                "Invalid tab #" + index1Based + " (open: 1.." + model.getCount() + ")");
                    }
                    Tab t = model.getTabAt(idx);
                    if (t == null) throw new IllegalArgumentException("Tab closed");
                    TabModelUtils.selectTabById(sel, t.getId(), TabSelectionType.FROM_USER);
                    return "Switched to tab #" + index1Based + ": " + t.getUrl().getSpec();
                });
    }

    @Override
    public String back() throws Exception {
        onUiSync(
                () -> {
                    Tab tab = currentTabUi();
                    if (tab != null && tab.canGoBack()) tab.goBack();
                    return null;
                });
        waitForLoadSettled();
        return "Back -> " + getState().url;
    }

    @Override
    public String forward() throws Exception {
        onUiSync(
                () -> {
                    Tab tab = currentTabUi();
                    if (tab != null && tab.canGoForward()) tab.goForward();
                    return null;
                });
        waitForLoadSettled();
        return "Forward -> " + getState().url;
    }

    @Override
    public String reload() throws Exception {
        onUiSync(
                () -> {
                    Tab tab = currentTabUi();
                    if (tab != null) tab.reload();
                    return null;
                });
        waitForLoadSettled();
        return "Reloaded " + getState().url;
    }

    @Override
    public String evalJs(String expression) throws Exception {
        String wrapped =
                "(() => { try { const r = (0, eval)("
                        + JSONObject.quote(expression)
                        + "); return JSON.stringify(r === undefined ? null : r); }"
                        + " catch (e) { return JSON.stringify({error: String(e)}); } })()";
        String res = unquoteJsonString(evalJsOnActiveTab(wrapped));
        return res.length() > 4000 ? res.substring(0, 4000) : res;
    }

    private void waitForLoadSettled() throws Exception {
        Thread.sleep(350);
        long deadline = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < deadline) {
            boolean loading =
                    onUiSync(
                            () -> {
                                Tab t = currentTabUi();
                                return t != null && t.isLoading();
                            });
            if (!loading) break;
            Thread.sleep(200);
        }
        Thread.sleep(150);
    }

    private static String normalizeUrl(String raw) {
        String s = raw.trim();
        if (!s.contains("://") && !s.startsWith("about:")) return "https://" + s;
        return s;
    }

    private static String unquoteJsonString(String json) {
        if (json == null || json.isEmpty()) return "";
        if (json.startsWith("\"") && json.endsWith("\"")) {
            try {
                return new JSONArray("[" + json + "]").getString(0);
            } catch (Exception ignored) {
            }
        }
        return json;
    }
}
