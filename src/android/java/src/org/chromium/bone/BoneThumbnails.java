// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab_ui.TabContentManager;
import org.chromium.chrome.browser.tabmodel.TabModel;
import org.chromium.chrome.browser.tabmodel.TabModelSelector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Keeps adjacent tab thumbnails captured and hot in GPU memory so horizontal tab swiping
 * (ToolbarSwipeLayout) renders the neighbour tab on frame 0 instead of a blank card.
 *
 * <p>Upstream StaticLayout wipes {@code visible_ids_} to empty during browsing, causing native
 * {@code ThumbnailCache::PruneCache()} to evict all neighbours and {@code ThumbnailCache::Put()}
 * to discard newly read-back bitmaps from GPU memory. Including the immediate neighbours here keeps
 * them resident in the GPU cache (sized to 6 via {@code BoneInitHook.THUMBNAIL_CACHE_SIZE}).
 */
@NullMarked
public final class BoneThumbnails {
    private BoneThumbnails() {}

    /**
     * Called from StaticLayout.updateVisibleIdsCheckingLiveLayer(): returns the tab IDs that
     * should stay resident in TabContentManager's GPU thumbnail cache while {@code tabId} is
     * browsing (adjacent left/right tabs, plus {@code tabId} itself when not using a live layer).
     */
    public static List<Integer> visibleIds(
            @Nullable TabModelSelector selector, int tabId, boolean useLiveTexture) {
        if (selector == null || !selector.isTabStateInitialized()) {
            return useLiveTexture ? Collections.emptyList() : Collections.singletonList(tabId);
        }
        TabModel model = selector.getCurrentModel();
        int count = model.getCount();
        int idx = -1;
        for (int i = 0; i < count; i++) {
            Tab t = model.getTabAt(i);
            if (t != null && t.getId() == tabId) {
                idx = i;
                break;
            }
        }
        List<Integer> ids = new ArrayList<>(4);
        if (!useLiveTexture) ids.add(tabId);
        if (idx > 0) {
            Tab prev = model.getTabAt(idx - 1);
            if (prev != null && !prev.isClosing()) ids.add(prev.getId());
        }
        if (idx >= 0 && idx + 1 < count) {
            Tab next = model.getTabAt(idx + 1);
            if (next != null && !next.isClosing()) ids.add(next.getId());
        }
        // Keep one more slot on each side warm so rapid double-swipes also hit GPU cache.
        if (idx > 1) {
            Tab prev2 = model.getTabAt(idx - 2);
            if (prev2 != null && !prev2.isClosing()) ids.add(prev2.getId());
        }
        if (idx >= 0 && idx + 2 < count) {
            Tab next2 = model.getTabAt(idx + 2);
            if (next2 != null && !next2.isClosing()) ids.add(next2.getId());
        }
        return ids;
    }

    /**
     * Captures a clean thumbnail of {@code tab} while it is visible and unobscured (e.g. right
     * before search opens, or shortly after a page finishes loading).
     */
    public static void capture(@Nullable TabContentManager manager, @Nullable Tab tab) {
        if (manager == null
                || tab == null
                || !tab.isInitialized()
                || tab.isDestroyed()
                || tab.isClosing()
                || tab.isHidden()
                || tab.isFrozen()
                || BoneBrowser.isEmptyState(tab)) {
            return;
        }
        if (!tab.isNativePage()) {
            if (tab.getWebContents() == null
                    || tab.getWebContents().getTopLevelNativeWindow() == null) {
                return;
            }
        }
        manager.cacheTabThumbnail(tab, /* deferUntilNextFrame= */ false);
    }

    /** Refreshes the GPU cache's visible IDs for {@code tab}'s neighbours while browsing. */
    public static void prewarmNeighbors(
            @Nullable TabContentManager manager,
            @Nullable TabModelSelector selector,
            @Nullable Tab currentTab) {
        if (manager == null || selector == null || currentTab == null || currentTab.isDestroyed()) {
            return;
        }
        boolean useLive = !currentTab.isNativePage() && !currentTab.isFrozen();
        List<Integer> ids = visibleIds(selector, currentTab.getId(), useLive);
        manager.updateVisibleIds(ids, currentTab.getId());
    }
}
