// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import org.chromium.build.annotations.NullMarked;
import org.chromium.chrome.R;
import org.chromium.ui.listmenu.ListMenuItemProperties;
import org.chromium.ui.modelutil.MVCListAdapter.ModelList;
import org.chromium.ui.modelutil.PropertyModel;

import java.util.List;
import java.util.Set;

/**
 * The long-press (context) menu entries Bone drops. Called last in
 * ChromeContextMenuPopulator.buildContextMenu() (one upstream line). Why each goes:
 * .agents/notes/config/chrome-surface-audit.md. To bring one back, delete it here.
 */
@NullMarked
public final class BoneContextMenu {
    private BoneContextMenu() {}

    /** By menu item id (ChromeContextMenuItem.MENU_IDS; that class is package-private). */
    private static final Set<Integer> HIDDEN_MENU_IDS =
            Set.of(
                    // Bone's switcher shows tabs flat; no tab groups.
                    R.id.contextmenu_open_in_new_tab_in_group,
                    // A one-window phone browser.
                    R.id.contextmenu_open_in_new_window,
                    R.id.contextmenu_open_in_other_window,
                    R.id.contextmenu_open_in_incognito_window,
                    // Reading list duplicates bookmarks.
                    R.id.contextmenu_read_later,
                    // Sync, Google Help, and Google Translate without a key.
                    R.id.contextmenu_learn_more,
                    R.id.contextmenu_send_tab_to_self,
                    R.id.contextmenu_translate);

    /** Removes Bone's hidden entries, and any group left empty, from a built context menu. */
    public static List<ModelList> filter(List<ModelList> groups) {
        for (int g = groups.size() - 1; g >= 0; g--) {
            ModelList group = groups.get(g);
            for (int i = group.size() - 1; i >= 0; i--) {
                PropertyModel model = group.get(i).model;
                if (model.containsKey(ListMenuItemProperties.MENU_ITEM_ID)
                        && HIDDEN_MENU_IDS.contains(
                                model.get(ListMenuItemProperties.MENU_ITEM_ID))) {
                    group.removeAt(i);
                }
            }
            if (group.size() == 0) groups.remove(g);
        }
        return groups;
    }
}
