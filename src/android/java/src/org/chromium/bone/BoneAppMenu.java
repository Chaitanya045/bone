// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.content.Context;

import org.chromium.build.annotations.NullMarked;
import org.chromium.chrome.R;
import org.chromium.chrome.browser.ui.appmenu.AppMenuHandler;
import org.chromium.chrome.browser.ui.appmenu.AppMenuItemProperties;
import org.chromium.ui.modelutil.MVCListAdapter.ListItem;
import org.chromium.ui.modelutil.MVCListAdapter.ModelList;

import java.util.Set;

/** Drops non-essential upstream Chrome app-menu entries and cleans up orphaned dividers. */
@NullMarked
public final class BoneAppMenu {
    private BoneAppMenu() {}

    /** Rows dropped beside Bone's phone bar & switcher (kept on tablets). */
    private static final Set<Integer> HIDDEN_WITH_BAR =
            Set.of(
                    R.id.new_tab_menu_id,
                    R.id.icon_row_menu_id,
                    R.id.add_to_group_menu_id,
                    R.id.create_new_tab_group_menu_id,
                    R.id.new_tab_group_menu_id,
                    R.id.tab_groups_parent_menu_id,
                    R.id.new_window_menu_id,
                    R.id.new_incognito_window_menu_id,
                    R.id.move_to_other_window_menu_id,
                    R.id.manage_all_windows_menu_id);

    /** Rows dropped everywhere to keep the menu to core browsing essentials. */
    private static final Set<Integer> HIDDEN =
            Set.of(
                    R.id.offline_page_id,
                    R.id.all_bookmarks_menu_id,
                    R.id.recent_tabs_menu_id,
                    R.id.downloads_menu_id,
                    R.id.reader_mode_menu_id,
                    R.id.universal_install,
                    R.id.quick_delete_menu_id,
                    R.id.help_id,
                    R.id.help_parent_menu_id,
                    R.id.menu_item_content_filter_help_center_id,
                    R.id.report_issue_menu_id,
                    R.id.get_image_descriptions_id,
                    R.id.translate_id,
                    R.id.google_password_manager_menu_id,
                    R.id.ntp_customization_id);

    public static void filter(ModelList menu, Context context) {
        boolean bar = BoneBar.isInstalledIn(context);
        for (int i = menu.size() - 1; i >= 0; i--) {
            int id = menu.get(i).model.get(AppMenuItemProperties.MENU_ITEM_ID);
            if (HIDDEN.contains(id) || (bar && HIDDEN_WITH_BAR.contains(id))) {
                menu.removeAt(i);
            }
        }
        for (int i = menu.size() - 1; i >= 0; i--) {
            boolean divider = isDivider(menu.get(i));
            boolean dividerAfter = i + 1 < menu.size() && isDivider(menu.get(i + 1));
            if (divider && (i == 0 || i == menu.size() - 1 || dividerAfter)) menu.removeAt(i);
        }
    }

    private static boolean isDivider(ListItem item) {
        return item.type == AppMenuHandler.AppMenuItemType.DIVIDER;
    }
}
