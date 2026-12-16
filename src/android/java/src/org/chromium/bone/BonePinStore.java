// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import org.chromium.base.ContextUtils;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab.TabLaunchType;
import org.chromium.chrome.browser.tab.TabSelectionType;
import org.chromium.chrome.browser.tabmodel.TabClosureParams;
import org.chromium.chrome.browser.tabmodel.TabModel;
import org.chromium.chrome.browser.tabmodel.TabModelSelector;
import org.chromium.chrome.browser.tabmodel.TabModelUtils;
import org.chromium.components.embedder_support.util.UrlUtilities;
import org.chromium.content_public.browser.LoadUrlParams;
import org.chromium.ui.base.PageTransition;
import org.chromium.url.GURL;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Persistent store for Bone's Arc-desktop-style Pinned Tabs (unified bookmarks + pinned tabs) and
 * Settings-only inactive-tab auto-close policy.
 *
 * <p>Arc Desktop semantics:
 * <ul>
 *   <li>Pinned sites persist permanently in a single ordered collection — no separate Bookmarks
 *       drawer.
 *   <li>Each pin is either <em>sleeping</em> ({@code liveTabId == Tab.INVALID_TAB_ID}) or
 *       <em>live</em> (bound to an open regular Chromium {@link Tab}).
 *   <li>Tapping a sleeping pin loads its pinned URL and binds the new tab; tapping a live pin jumps
 *       straight back to it without reloading.
 *   <li>Closing a live pinned tab unloads it (closes the underlying {@link Tab}) and resets the pin
 *       back to its sleeping slot without removing the pin.
 *   <li>Unpinning removes the pin record while preserving any live tab as a normal ephemeral tab.
 *   <li>Auto-close inactive tabs only prunes unpinned regular tabs; pinned tabs never expire.
 * </ul>
 */
@NullMarked
public final class BonePinStore {
    private static final String PREFS_NAME = "bone_pins_v1";
    private static final String KEY_PINS_JSON = "pins_json";
    private static final String KEY_AUTO_CLOSE_DAYS = "auto_close_days";

    /** Valid auto-close choices (days). 0 means disabled. Default is 30 days. */
    public static final int[] AUTO_CLOSE_CHOICES = {0, 30, 60, 90};
    public static final int DEFAULT_AUTO_CLOSE_DAYS = 30;
    private static final long MS_PER_DAY = 86_400_000L;

    private static final int[] ACCENT_PALETTE = {
        0xFFD95829, // Bone vermilion
        0xFF2563EB, // Cobalt
        0xFF5E6AD2, // Linear indigo
        0xFF059669, // Emerald
        0xFFDC2626, // Crimson
        0xFFB45309, // Amber
        0xFF7C3AED, // Violet
        0xFF0F766E, // Teal
    };

    public static final class Pin {
        public final String id;
        public final String url;
        public String title;
        public final String domain;
        public final int accentColor;
        public int liveTabId;

        Pin(String id, String url, String title, String domain, int accentColor, int liveTabId) {
            this.id = id;
            this.url = url;
            this.title = title;
            this.domain = domain;
            this.accentColor = accentColor;
            this.liveTabId = liveTabId;
        }

        public boolean isLive() {
            return liveTabId != Tab.INVALID_TAB_ID;
        }

        public String shortLabel() {
            if (!TextUtils.isEmpty(title)) {
                String trimmed = title.trim();
                int sep = trimmed.indexOf(" · ");
                if (sep > 0) trimmed = trimmed.substring(0, sep);
                sep = trimmed.indexOf(" - ");
                if (sep > 0 && sep <= 14) trimmed = trimmed.substring(0, sep);
                if (!trimmed.isEmpty()) return trimmed;
            }
            if (!domain.isEmpty()) {
                int dot = domain.indexOf('.');
                String host = dot > 0 ? domain.substring(0, dot) : domain;
                if (!host.isEmpty()) {
                    return host.substring(0, 1).toUpperCase(Locale.US) + host.substring(1);
                }
            }
            return "Pin";
        }

        public String monogram() {
            String lbl = shortLabel();
            return lbl.isEmpty() ? "•" : lbl.substring(0, 1).toUpperCase(Locale.US);
        }
    }

    private static final List<Pin> sPins = new ArrayList<>();
    private static final CopyOnWriteArrayList<Runnable> sListeners = new CopyOnWriteArrayList<>();
    private static boolean sLoaded;

    private BonePinStore() {}

    public static void addListener(Runnable listener) {
        sListeners.addIfAbsent(listener);
    }

    public static void removeListener(Runnable listener) {
        sListeners.remove(listener);
    }

    private static void notifyChanged() {
        for (Runnable r : sListeners) r.run();
    }

    private static SharedPreferences prefs() {
        return ContextUtils.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static void ensureLoaded() {
        if (sLoaded) return;
        sLoaded = true;
        sPins.clear();
        String raw = prefs().getString(KEY_PINS_JSON, null);
        if (TextUtils.isEmpty(raw)) return;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                String url = o.optString("url", "");
                if (id.isEmpty() || url.isEmpty()) continue;
                String domain = o.optString("domain", hostOf(url));
                String title = o.optString("title", domain);
                int color = o.optInt("color", accentFor(domain));
                int liveTabId = o.optInt("liveTabId", Tab.INVALID_TAB_ID);
                sPins.add(new Pin(id, url, title, domain, color, liveTabId));
            }
        } catch (JSONException ignored) {
            // Corrupted pref falls back cleanly to empty list.
        }
    }

    private static void persist() {
        JSONArray arr = new JSONArray();
        for (Pin p : sPins) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("url", p.url);
                o.put("title", p.title);
                o.put("domain", p.domain);
                o.put("color", p.accentColor);
                o.put("liveTabId", p.liveTabId);
                arr.put(o);
            } catch (JSONException ignored) {
            }
        }
        prefs().edit().putString(KEY_PINS_JSON, arr.toString()).apply();
    }

    public static List<Pin> getPins() {
        ensureLoaded();
        return Collections.unmodifiableList(new ArrayList<>(sPins));
    }

    public static int livePinCount() {
        ensureLoaded();
        int count = 0;
        for (Pin p : sPins) {
            if (p.isLive()) count++;
        }
        return count;
    }

    public static @Nullable Pin findById(String pinId) {
        ensureLoaded();
        for (Pin p : sPins) {
            if (p.id.equals(pinId)) return p;
        }
        return null;
    }

    public static @Nullable Pin findByTabId(int tabId) {
        if (tabId == Tab.INVALID_TAB_ID) return null;
        ensureLoaded();
        for (Pin p : sPins) {
            if (p.liveTabId == tabId) return p;
        }
        return null;
    }

    public static @Nullable Pin findByUrl(String url) {
        if (TextUtils.isEmpty(url)) return null;
        ensureLoaded();
        String norm = normalizeUrl(url);
        for (Pin p : sPins) {
            if (normalizeUrl(p.url).equals(norm)) return p;
        }
        return null;
    }

    public static boolean isTabPinned(@Nullable Tab tab) {
        if (tab == null || tab.isIncognitoBranded()) return false;
        return findByTabId(tab.getId()) != null;
    }

    public static boolean isPinnedTabId(int tabId) {
        return findByTabId(tabId) != null;
    }

    /** Pins a regular web tab (or binds an existing pin with the same URL to this tab). */
    public static @Nullable Pin pinTab(Tab tab) {
        if (tab.isIncognitoBranded() || BoneBrowser.isEmptyState(tab)) return null;
        GURL gurl = tab.getUrl();
        if (gurl == null || !gurl.isValid() || gurl.isEmpty() || UrlUtilities.isNtpUrl(gurl)) {
            return null;
        }
        ensureLoaded();
        Pin existingByTab = findByTabId(tab.getId());
        if (existingByTab != null) return existingByTab;

        String spec = gurl.getSpec();
        Pin existingByUrl = findByUrl(spec);
        if (existingByUrl != null) {
            existingByUrl.liveTabId = tab.getId();
            if (!TextUtils.isEmpty(tab.getTitle())) existingByUrl.title = tab.getTitle();
            persist();
            notifyChanged();
            return existingByUrl;
        }

        String domain = hostOf(spec);
        String title = !TextUtils.isEmpty(tab.getTitle()) ? tab.getTitle() : domain;
        Pin pin =
                new Pin(
                        UUID.randomUUID().toString(),
                        spec,
                        title,
                        domain,
                        accentFor(domain),
                        tab.getId());
        sPins.add(0, pin);
        persist();
        notifyChanged();
        return pin;
    }

    /** Removes a pin permanently. Any currently open live tab remains open as a normal tab. */
    public static boolean unpin(Pin pin) {
        ensureLoaded();
        boolean removed = sPins.remove(pin);
        if (removed) {
            pin.liveTabId = Tab.INVALID_TAB_ID;
            persist();
            notifyChanged();
        }
        return removed;
    }

    /**
     * Opens or activates {@code pin} with Arc desktop semantics: jumps to the live tab if already
     * open, otherwise creates a regular tab loading {@code pin.url} (reusing an empty-state tab if
     * that is all that exists).
     */
    public static @Nullable Tab openPin(Pin pin, TabModelSelector selector) {
        ensureLoaded();
        if (!selector.isTabStateInitialized()) return null;
        TabModel regular = selector.getModel(/* incognito= */ false);

        if (pin.liveTabId != Tab.INVALID_TAB_ID) {
            Tab live = selector.getTabById(pin.liveTabId);
            if (live != null && !live.isClosing() && !live.isDestroyed()) {
                TabModelUtils.selectTabById(selector, live.getId(), TabSelectionType.FROM_USER);
                return live;
            }
            pin.liveTabId = Tab.INVALID_TAB_ID;
        }

        // Reuse an active empty-state tab if present so we don't spawn a dead tab behind the pin.
        Tab current = regular.getTabAt(regular.index());
        Tab created;
        if (current != null && !current.isClosing() && BoneBrowser.isEmptyState(current)) {
            selector.selectModel(/* incognito= */ false);
            current.loadUrl(new LoadUrlParams(pin.url, PageTransition.AUTO_BOOKMARK));
            created = current;
        } else {
            selector.selectModel(/* incognito= */ false);
            created =
                    selector.openNewTab(
                            new LoadUrlParams(pin.url, PageTransition.AUTO_BOOKMARK),
                            TabLaunchType.FROM_CHROME_UI,
                            /* parent= */ null,
                            /* incognito= */ false);
        }
        if (created != null) {
            pin.liveTabId = created.getId();
            persist();
            notifyChanged();
        }
        return created;
    }

    /**
     * Closes the live tab of {@code pin} while keeping the pin slot intact (Arc desktop close).
     * Returns true if a live tab was unloaded.
     */
    public static boolean closeLiveTabKeepPin(Pin pin, TabModelSelector selector) {
        ensureLoaded();
        if (pin.liveTabId == Tab.INVALID_TAB_ID || !selector.isTabStateInitialized()) {
            return false;
        }
        Tab live = selector.getTabById(pin.liveTabId);
        pin.liveTabId = Tab.INVALID_TAB_ID;
        persist();
        if (live == null || live.isClosing() || live.isDestroyed()) {
            notifyChanged();
            return false;
        }
        TabModel regular = selector.getModel(/* incognito= */ false);
        boolean isLastTab = countNonClosingTabs(selector) <= 1;
        if (isLastTab) {
            BoneBrowser.openEmptyState(selector);
        }
        regular.getTabRemover()
                .closeTabs(
                        TabClosureParams.closeTab(live).allowUndo(false).build(),
                        /* allowDialog= */ false);
        notifyChanged();
        return true;
    }

    /** Resets a live pinned tab back to its pinned root URL (or opens it if sleeping). */
    public static void resetPinUrl(Pin pin, TabModelSelector selector) {
        ensureLoaded();
        if (!selector.isTabStateInitialized()) return;
        Tab live = pin.liveTabId != Tab.INVALID_TAB_ID ? selector.getTabById(pin.liveTabId) : null;
        if (live != null && !live.isClosing() && !live.isDestroyed()) {
            live.loadUrl(new LoadUrlParams(pin.url, PageTransition.AUTO_BOOKMARK));
            TabModelUtils.selectTabById(selector, live.getId(), TabSelectionType.FROM_USER);
        } else {
            openPin(pin, selector);
        }
    }

    /** Reconciles stored {@code liveTabId} pointers against Chromium's live {@link TabModel}. */
    public static void reconcileWithModels(TabModelSelector selector) {
        ensureLoaded();
        if (!selector.isTabStateInitialized()) return;
        boolean changed = false;
        for (Pin p : sPins) {
            if (p.liveTabId == Tab.INVALID_TAB_ID) continue;
            Tab t = selector.getTabById(p.liveTabId);
            if (t == null || t.isClosing() || t.isDestroyed() || BoneBrowser.isEmptyState(t)) {
                p.liveTabId = Tab.INVALID_TAB_ID;
                changed = true;
            }
        }
        if (changed) {
            persist();
            notifyChanged();
        }
    }

    /** Clears {@code liveTabId} when Chromium finishes removing a tab. */
    public static void onTabRemoved(int tabId) {
        ensureLoaded();
        boolean changed = false;
        for (Pin p : sPins) {
            if (p.liveTabId == tabId) {
                p.liveTabId = Tab.INVALID_TAB_ID;
                changed = true;
            }
        }
        if (changed) {
            persist();
            notifyChanged();
        }
    }

    // ---------------------------------------------------------------------------------------
    // Settings-only inactive-tab auto-close (never touches pinned tabs).

    public static int getAutoCloseDays(Context context) {
        SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        int days = sp.getInt(KEY_AUTO_CLOSE_DAYS, DEFAULT_AUTO_CLOSE_DAYS);
        return days < 0 ? 0 : days;
    }

    public static void setAutoCloseDays(Context context, int days) {
        int clean = Math.max(0, days);
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_AUTO_CLOSE_DAYS, clean)
                .apply();
    }

    public static String autoCloseSummary(int days) {
        if (days <= 0) return "Off · Tabs stay open until you close them";
        return "After " + days + " days of inactivity · Pinned tabs never close";
    }

    public static String autoCloseShortLabel(int days) {
        return days <= 0 ? "Off" : days + " days";
    }

    /**
     * Quietly closes regular unpinned tabs whose last-shown timestamp is older than the configured
     * auto-close threshold. Never closes the active tab, empty-state tabs, incognito tabs, or any
     * pinned tab.
     */
    public static int pruneInactiveTabs(Context context, TabModelSelector selector) {
        int days = getAutoCloseDays(context);
        if (days <= 0 || !selector.isTabStateInitialized()) return 0;
        reconcileWithModels(selector);
        long cutoff = System.currentTimeMillis() - (days * MS_PER_DAY);
        TabModel regular = selector.getModel(/* incognito= */ false);
        int currentId = selector.getCurrentTabId();
        List<Tab> stale = new ArrayList<>();
        for (int i = 0; i < regular.getCount(); i++) {
            Tab tab = regular.getTabAt(i);
            if (tab == null || tab.isClosing() || tab.isDestroyed()) continue;
            if (tab.getId() == currentId) continue;
            if (BoneBrowser.isEmptyState(tab)) continue;
            if (isTabPinned(tab)) continue;
            long ts = tab.getTimestampMillis();
            if (ts > 0 && ts < cutoff) {
                stale.add(tab);
            }
        }
        if (stale.isEmpty()) return 0;
        regular.getTabRemover()
                .closeTabs(
                        TabClosureParams.closeTabs(stale).allowUndo(false).build(),
                        /* allowDialog= */ false);
        return stale.size();
    }

    // ---------------------------------------------------------------------------------------
    // Helpers.

    private static int countNonClosingTabs(TabModelSelector selector) {
        int total = 0;
        for (TabModel model : selector.getModels()) {
            for (int i = 0; i < model.getCount(); i++) {
                Tab t = model.getTabAt(i);
                if (t != null && !t.isClosing() && !BoneBrowser.isEmptyState(t)) total++;
            }
        }
        return total;
    }

    private static String hostOf(String url) {
        GURL gurl = new GURL(url);
        if (gurl.isValid()) {
            String host = gurl.getHost();
            if (host.startsWith("www.")) host = host.substring(4);
            if (!host.isEmpty()) return host;
        }
        return url;
    }

    private static String normalizeUrl(String url) {
        String s = url.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static int accentFor(String domain) {
        if (TextUtils.isEmpty(domain)) return ACCENT_PALETTE[0];
        int h = 0;
        for (int i = 0; i < domain.length(); i++) {
            h = 31 * h + domain.charAt(i);
        }
        int idx = Math.floorMod(h, ACCENT_PALETTE.length);
        int base = ACCENT_PALETTE[idx];
        return Color.argb(0xFF, Color.red(base), Color.green(base), Color.blue(base));
    }
}
