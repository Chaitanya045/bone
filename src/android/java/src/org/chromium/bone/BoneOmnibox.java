// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.omnibox.FuseboxSessionState;
import org.chromium.chrome.browser.omnibox.LocationBarDataProvider;
import org.chromium.chrome.browser.omnibox.suggestions.OmniboxLoadUrlParams;
import org.chromium.chrome.browser.tab.Tab;

/**
 * The "+" search: the same search box as the address bubble, but what the user picks opens in a
 * new tab, created only then (no tab, and no new tab page, exists while they type; cancelling
 * leaves everything as it was). Upstream's omnibox already knows how to open a result in a new
 * tab ({@link OmniboxLoadUrlParams#openInNewTab}, used for Alt+Enter on desktop); Bone sets it
 * while the box was opened by "+".
 *
 * <p>Also guards Bone's hidden unfocused address bar against upstream's non-animated focus paths:
 * per-tab suspended Fusebox sessions (which stay active on the old tab after a "+" submit or any
 * tab switch and otherwise resurrect with {@code mUrlFocusedWithoutAnimations = true} on return)
 * and hardware-keyboard NTP standby focus.
 *
 * <p>Compiled into //chrome/browser/ui/android/omnibox:java (one BUILD.gn line), because the
 * omnibox's LocationBarNavigator and LocationBarMediator call it and a separate //bone target
 * would be a dependency cycle. The mode is process-wide: one search box is open at a time on a
 * phone.
 */
@NullMarked
public final class BoneOmnibox {
    private static boolean sNewTabSearch;

    private BoneOmnibox() {}

    /** Set when "+" opens the box, cleared when the box closes. */
    public static void setNewTabSearch(boolean newTab) {
        sNewTabSearch = newTab;
    }

    public static boolean isNewTabSearch() {
        return sNewTabSearch;
    }

    /**
     * Whether focusing the address bar without running focus animations must be skipped. On Bone
     * phones the unfocused location bar is hidden behind the five-button bar (at a narrow stub
     * width), so any non-animated focus pops the keyboard for an invisible, unexpanded field.
     */
    public static boolean disallowsUnanimatedFocus(boolean isTablet) {
        return !isTablet;
    }

    /**
     * On Bone phones, {@code BoneSearchController} owns the full-screen search backdrop (matching
     * {@code OmniboxSuggestionsContainer}'s exact surface color). Keeping upstream's focus scrim
     * transparent avoids a dark veil lingering over the page during/after search dismissal while
     * preserving scrim click-to-dismiss and tab obscuring.
     */
    public static boolean usesTransparentFocusScrim(boolean isTablet) {
        return !isTablet;
    }

    /**
     * Called from LocationBarMediator.onTabChanged() right after {@code suspendInput()}. On
     * tablets, returns the new tab's saved session (upstream behaviour). On Bone phones,
     * deactivates any active Fusebox session on the departed tab (and on the destination tab, in
     * case one was ever left active) and returns null so returning to a tab never resurrects an
     * unexpanded search session or pops the keyboard.
     */
    public static @Nullable FuseboxSessionState sessionToRestore(
            @Nullable Tab previousTab, LocationBarDataProvider dataProvider, boolean isTablet) {
        if (isTablet) return FuseboxSessionState.from(dataProvider);
        deactivateTab(previousTab);
        FuseboxSessionState current = FuseboxSessionState.from(dataProvider);
        if (current != null && current.isSessionActive()) current.deactivate();
        return null;
    }

    private static void deactivateTab(@Nullable Tab tab) {
        if (tab == null || tab.isDestroyed()) return;
        FuseboxSessionState state = tab.getUserDataHost().getUserData(FuseboxSessionState.class);
        if (state != null && state.isSessionActive()) state.deactivate();
    }

    /**
     * Called first in LocationBarNavigator.loadUrl(): while the box was opened by "+", the load
     * goes to a new tab.
     */
    public static OmniboxLoadUrlParams route(OmniboxLoadUrlParams params) {
        if (!sNewTabSearch) return params;
        // One load per "+": a later load from a box upstream opened itself (the flag would only
        // still be set if the box never reported closing) stays in its tab.
        sNewTabSearch = false;
        if (params.openInNewTab || params.openInNewWindow) return params;
        OmniboxLoadUrlParams.Builder builder =
                new OmniboxLoadUrlParams.Builder(params.url, params.transitionType)
                        .setInputStartTimestamp(params.inputStartTimestamp)
                        .setOpenInNewTab(true)
                        .setOpenInBackground(params.openInBackground)
                        .setPostData(params.postData)
                        .setExtraHeaders(params.extraHeaders)
                        .setIsRecentlyClosedTab(params.isRecentlyClosedTab);
        if (params.callback != null) builder.setAutocompleteLoadCallback(params.callback);
        return builder.build();
    }
}
