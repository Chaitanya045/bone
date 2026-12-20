// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.switcher;

import android.content.Context;
import android.content.SharedPreferences;

import org.chromium.base.ContextUtils;
import org.chromium.bone.BoneBrowser;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tabmodel.TabClosureParams;
import org.chromium.chrome.browser.tabmodel.TabModel;
import org.chromium.chrome.browser.tabmodel.TabModelSelector;
import org.chromium.components.embedder_support.util.UrlUtilities;
import org.chromium.url.GURL;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/** Persistent Pinned Tabs store and Settings inactive-tab auto-close policy. */
@NullMarked
public final class BonePinStore {
    private static final String PREFS_NAME = "bone_pins_v1";
    private static final String KEY_PINNED_IDS = "pinned_tab_ids";
    private static final String KEY_AUTO_CLOSE_DAYS = "auto_close_days";

    public static final int[] AUTO_CLOSE_CHOICES = {0, 30, 60, 90};
    public static final int DEFAULT_AUTO_CLOSE_DAYS = 30;
    private static final long MS_PER_DAY = 86_400_000L;

    private static final Set<Integer> sPinnedIds = new HashSet<>();
    private static final CopyOnWriteArrayList<Runnable> sListeners = new CopyOnWriteArrayList<>();
    private static boolean sLoaded;

    private BonePinStore() {}

    public static void addListener(Runnable l) { sListeners.addIfAbsent(l); }
    public static void removeListener(Runnable l) { sListeners.remove(l); }
    private static void notifyChanged() { for (Runnable r : sListeners) r.run(); }

    private static SharedPreferences prefs() {
        return ContextUtils.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static void ensureLoaded() {
        if (sLoaded) return;
        sLoaded = true;
        sPinnedIds.clear();
        Set<String> saved = prefs().getStringSet(KEY_PINNED_IDS, null);
        if (saved != null) {
            for (String s : saved) {
                try { sPinnedIds.add(Integer.parseInt(s)); } catch (NumberFormatException ignored) {}
            }
        }
    }

    private static void persist() {
        Set<String> out = new HashSet<>(sPinnedIds.size());
        for (Integer id : sPinnedIds) out.add(id.toString());
        prefs().edit().putStringSet(KEY_PINNED_IDS, out).apply();
    }

    public static boolean isTabPinned(@Nullable Tab tab) {
        return tab != null && !tab.isIncognitoBranded() && isPinnedTabId(tab.getId());
    }

    public static boolean isPinnedTabId(int tabId) {
        if (tabId == Tab.INVALID_TAB_ID) return false;
        ensureLoaded();
        return sPinnedIds.contains(tabId);
    }

    public static boolean togglePin(@Nullable Tab tab) {
        if (tab == null || tab.isDestroyed() || tab.isIncognitoBranded() || BoneBrowser.isEmptyState(tab)) return false;
        ensureLoaded();
        if (sPinnedIds.remove(tab.getId())) { persist(); notifyChanged(); return false; }
        GURL u = tab.getUrl();
        if (u == null || !u.isValid() || u.isEmpty() || UrlUtilities.isNtpUrl(u)) return false;
        sPinnedIds.add(tab.getId());
        persist();
        notifyChanged();
        return true;
    }

    public static void reconcileWithModels(TabModelSelector selector) {
        ensureLoaded();
        if (!selector.isTabStateInitialized()) return;
        if (sPinnedIds.removeIf(id -> {
            Tab t = selector.getTabById(id);
            return t == null || t.isClosing() || t.isDestroyed() || BoneBrowser.isEmptyState(t);
        })) {
            persist();
            notifyChanged();
        }
    }

    public static void onTabRemoved(int tabId) {
        ensureLoaded();
        if (sPinnedIds.remove(tabId)) { persist(); notifyChanged(); }
    }

    public static int getAutoCloseDays(Context ctx) {
        return Math.max(0, ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_AUTO_CLOSE_DAYS, DEFAULT_AUTO_CLOSE_DAYS));
    }

    public static void setAutoCloseDays(Context ctx, int days) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putInt(KEY_AUTO_CLOSE_DAYS, Math.max(0, days)).apply();
    }

    public static String autoCloseSummary(int days) {
        return days <= 0 ? "Off · Tabs stay open until you close them"
                : "After " + days + " days of inactivity · Pinned tabs never close";
    }

    public static String autoCloseShortLabel(int days) { return days <= 0 ? "Off" : days + " days"; }

    public static int pruneInactiveTabs(Context ctx, TabModelSelector selector) {
        int days = getAutoCloseDays(ctx);
        if (days <= 0 || !selector.isTabStateInitialized()) return 0;
        reconcileWithModels(selector);
        long cutoff = System.currentTimeMillis() - (days * MS_PER_DAY);
        TabModel reg = selector.getModel(false);
        int curId = selector.getCurrentTabId();
        List<Tab> stale = new ArrayList<>();
        for (int i = 0; i < reg.getCount(); i++) {
            Tab t = reg.getTabAt(i);
            if (t == null || t.isClosing() || t.isDestroyed() || t.getId() == curId
                    || BoneBrowser.isEmptyState(t) || isTabPinned(t)) continue;
            long ts = t.getTimestampMillis();
            if (ts > 0 && ts < cutoff) stale.add(t);
        }
        if (stale.isEmpty()) return 0;
        reg.getTabRemover().closeTabs(TabClosureParams.closeTabs(stale).allowUndo(false).build(), false);
        return stale.size();
    }
}
