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

/** Keeps adjacent tab thumbnails resident in TabContentManager's GPU cache for frame-0 swipes. */
@NullMarked
public final class BoneThumbnails {
    private BoneThumbnails() {}

    public static List<Integer> visibleIds(@Nullable TabModelSelector sel, int tabId, boolean useLive) {
        if (sel == null || !sel.isTabStateInitialized()) {
            return useLive ? Collections.emptyList() : Collections.singletonList(tabId);
        }
        TabModel m = sel.getCurrentModel();
        int n = m.getCount(), idx = -1;
        for (int i = 0; i < n; i++) {
            Tab t = m.getTabAt(i);
            if (t != null && t.getId() == tabId) { idx = i; break; }
        }
        List<Integer> ids = new ArrayList<>(5);
        if (!useLive) ids.add(tabId);
        if (idx >= 0) {
            for (int d : new int[] {-1, 1, -2, 2}) {
                int j = idx + d;
                if (j >= 0 && j < n) {
                    Tab nb = m.getTabAt(j);
                    if (nb != null && !nb.isClosing()) ids.add(nb.getId());
                }
            }
        }
        return ids;
    }

    public static void capture(@Nullable TabContentManager mgr, @Nullable Tab tab) {
        if (mgr == null || tab == null || !tab.isInitialized() || tab.isDestroyed()
                || tab.isClosing() || tab.isHidden() || tab.isFrozen() || BoneBrowser.isEmptyState(tab)) return;
        if (!tab.isNativePage() && (tab.getWebContents() == null || tab.getWebContents().getTopLevelNativeWindow() == null)) return;
        mgr.cacheTabThumbnail(tab, false);
    }

    public static void prewarmNeighbors(@Nullable TabContentManager mgr, @Nullable TabModelSelector sel, @Nullable Tab cur) {
        if (mgr == null || sel == null || cur == null || cur.isDestroyed()) return;
        mgr.updateVisibleIds(visibleIds(sel, cur.getId(), !cur.isNativePage() && !cur.isFrozen()), cur.getId());
    }
}
