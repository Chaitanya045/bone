// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import org.chromium.build.annotations.NullMarked;
import org.chromium.chrome.browser.flags.ChromeFeatureList;
import org.chromium.chrome.browser.preferences.ChromePreferenceKeys;

/**
 * Bone's product defaults, in one place: which Chromium features are on or off, with which
 * params, and which app settings start with a non-Chromium value. {@link BoneInitHook} applies
 * them at every start; nothing else in Bone should flip a flag.
 *
 * <p>How each kind of entry lands (details in .agents/notes/config/feature-flags.md):
 *
 * <ul>
 *   <li>Features go on the command line as --enable-features / --disable-features, which beats
 *       Chromium's defaults and field trial configs. A disable also beats a chrome://flags
 *       enable; a chrome://flags disable beats Bone's enable. A feature already named in a
 *       developer's command-line file is left to that file.
 *   <li>Each feature (and param) is also written to the Java cached-flag prefs, so the launch
 *       that first carries it already runs with it; Chromium otherwise caches native values one
 *       run late. Written once per Bone value (a first install, or an update that adds or changes
 *       the entry), then left to the cache native keeps.
 *   <li>App prefs are written only if absent: they are user settings, and the user's change wins.
 *       Forced app prefs are written at every start: settings Bone does not offer.
 * </ul>
 *
 * <p>Param values are booleans or ints only (written unescaped into the switch, and typed for the
 * cached-param prefs).
 */
@NullMarked
final class BoneDefaults {
    private BoneDefaults() {}

    /** Features Bone turns on, with params. Upstream default in brackets. */
    static final Feature[] ENABLED_FEATURES = {
        // The first-run notification ask: no Chrome-branded rationale sheet on first run (the
        // "Chrome notifications make things easier" dialog). The first ask waits a week and is the
        // plain Android prompt. The startup and in-context asks (downloads, incognito) share these
        // params, so in-context asks wait too; sites' own notification requests are separate.
        // [off: rationale first, no delay, max 2 asks 7 days apart]
        new Feature(
                ChromeFeatureList.NOTIFICATION_PERMISSION_VARIANT,
                value("always_show_rationale_before_requesting_permission", false),
                value("initial_prompt_delay_days", 7)),
        // Swiping the bottom toolbar down hides the browser controls (swipe up already opens the
        // tab switcher). [off]
        new Feature(ChromeFeatureList.BROWSER_CONTROLS_EXTRA_HIDE_GESTURES),
        // A new tab the user opens starts with the keyboard up in the omnibox. Not the NTP shown
        // at startup: that needs a hook. [off]
        new Feature(ChromeFeatureList.ANDROID_OMNIBOX_FOCUSED_NEW_TAB_PAGE),
        // "Darken websites" checkbox in Settings > Theme (opt-in, OFF by default so sites keep
        // their own colours unless the user chooses to darken them). [off]
        new Feature(
                ChromeFeatureList.DARKEN_WEBSITES_CHECKBOX_IN_THEMES_SETTING,
                value("opt_out", false)),
        // Put "Search settings" inside MainSettings' own list header instead of the shared AppBar,
        // eliminating the 64 dp layout jump when opening Settings or entering/leaving every submenu
        // (SettingsSearchCoordinator otherwise animates search_box VISIBLE/GONE after transitions).
        // [off]
        new Feature(ChromeFeatureList.SETTINGS_SEARCH_COLLAPSIBLE_SEARCH_BOX),
        // No home button and no Settings > Homepage row (or its search entry), whatever the
        // country: Bone has no new tab page to go home to. The pref below already hides the
        // button; this removes the setting too (HomepageManager.isHomepageEnabled). [off]
        new Feature(
                ChromeFeatureList.HOME_BUTTON_REMOVAL,
                value("remove_home_button_everywhere", true),
                value("apply_to_all_countries", true)),
        // Background play: a paused media notification outlives the foreground service Android
        // stops ~1 min after the pause, so Play from the shade or a headset still works.
        // Upstream hides every media notification when that service goes
        // (.agents/notes/media/finding-paused-notification-dies.md). [off]
        new Feature(ChromeFeatureList.ALLOW_MULTIPLE_MEDIA_NOTIFICATIONS),
    };

    /** Features Bone turns off. Upstream default in brackets. */
    static final String[] DISABLED_FEATURES = {
        // Chrome's new bottom app bar (Gemini, New tab, Tabs, Menu) under the address bar. Off so
        // the bottom is one row: the bottom-anchored toolbar (address bar, tabs, menu), where the
        // toolbar swipe gestures live. Must be explicit: the Java CachedFlag defaults to on in
        // non-official builds. [off; Java CachedFlag default on in non-official builds]
        ChromeFeatureList.ANDROID_BOTTOM_BAR,
        // Gemini in Chrome: its kill switch, so the bar's Gemini slot, context menu entry and
        // tab-switcher entry points all go. [on for Android; Java CachedFlag default on]
        ChromeFeatureList.GLIC,
        // AI Mode in the omnibox, Google's and the third-party-search entry point, and its
        // eligibility request to www.google.com (omnibox::kAimEnabled, native only). [on]
        "AimEnabled",
        // Price-change module on the new tab page. [on; Java CachedFlag default on]
        ChromeFeatureList.PRICE_CHANGE_MODULE,
        // Auto-dark website education banners (both opt-out and opt-in): users can toggle
        // "Darken websites" in Settings > Appearance > Theme without a nag banner. [on]
        "IPH_AutoDarkUserEducationMessage",
        "IPH_AutoDarkUserEducationMessageOptIn",
        // The NTP theme bubble, shown once the tip sheet is off (see NewTabPageCustomizationV2
        // above; NtpCustomizationPromoManager.canShowCustomizationIph). [on]
        "IPH_NewTabPageThemeCustomization",
        // The "View site information and permissions" bubble on the menu button. It tells Chrome
        // users that Page info moved from the lock icon to the app menu
        // (AndroidPageInfoAsAppMenuItem, on upstream); Bone users never had the lock there, so
        // it reads as a bubble pointing at the wrong button. [on]
        "IPH_SiteControls",
        // Chrome's "tips" notifications: promos for Lens, Enhanced Safe Browsing, quick delete
        // and the bottom omnibox, features Bone lacks or has differently. [on]
        ChromeFeatureList.ANDROID_TIPS_NOTIFICATIONS,
        // Background play: Blink freezes a hidden page about a minute after its audio stops,
        // and nothing unfreezes it when the media session resumes, so Play after a pause in the
        // background reported "playing" but stayed silent. Hidden pages still get timer
        // throttling. Battery cost not measured (finding-paused-notification-dies.md). The
        // feature's name has dashes (blink::features::kStopInBackground). [on for Android]
        "stop-in-background",
        // Contextual page actions (reader mode, price tracking, translate...) in the toolbar's
        // optional button slot. Bone's bar has five fixed places; the action would inflate a
        // sixth. Reader mode and translate stay in the menu. [on]
        ChromeFeatureList.CONTEXTUAL_PAGE_ACTIONS,
        // Pinned off, as they are upstream: each reworks toolbar code Bone hooks. The phone
        // toolbar animation refactor replaces ToolbarPhone's location bar layout and focus
        // animation paths around BoneBar's hooks; the in-browser swipe mock slides the real
        // toolbar view with the page in ToolbarSwipeLayout. If upstream turns either on, the pin
        // holds until the hooks move. [off]
        ChromeFeatureList.TOOLBAR_PHONE_ANIMATION_REFACTOR,
        ChromeFeatureList.CONTROLS_IN_BROWSER_TOOLBAR_SWIPE_MOCK,
        // While a video plays in picture-in-picture, upstream moves the bottom toolbar to the
        // top of the page (ToolbarPositionController), so the PiP window does not cover it.
        // Bone's bar has no top form: it jumped to the top without the address bubble (seen).
        // The PiP window is movable instead. [on; Java CachedFlag default on]
        ChromeFeatureList.PICTURE_IN_PICTURE_MOVES_TOOLBAR_ANDROID,
    };

    /**
     * Browser command-line switches Bone adds unless already present. Renderers get the ones
     * Chromium forwards to them.
     */
    static final String[] SWITCHES = {
        // Background play: audible video keeps playing with Bone in the background or the screen
        // locked, as on Chromium tablets and desktop; muted video still pauses. Phones pause it
        // upstream (content::IsBackgroundMediaSuspendEnabled). media::switches::
        // kDisableBackgroundMediaSuspend, forwarded to renderers by RenderProcessHostImpl
        // (.agents/notes/media/finding-background-suspend-switch.md). YouTube also needs its
        // visibility scriptlet, in Bone's own filter list (src/adblock/data/lists/bone.txt).
        "disable-background-media-suspend",
    };

    /**
     * App settings Bone holds at its value, written at every start. Only for settings Bone hides,
     * so the value cannot be a user's choice (only an older build's, or a stray write).
     */
    static final Value[] FORCED_APP_PREFS = {
        // Address bar at the bottom: with it, swipe sideways switches tabs and swipe up opens
        // the switcher, and Bone has no top bar (Settings > Address bar is hidden). Value is
        // ToolbarPositionAndSource.BOTTOM_SETTINGS (3), a persisted value; the class is in the
        // toolbar module, out of the base module's reach. [top]
        value(ChromePreferenceKeys.TOOLBAR_TOP_ANCHORED, 3),
        // No "toolbar shortcut" button (upstream picks New tab, Share or Voice for the toolbar's
        // optional slot): Bone's bar has five fixed places, and Settings > Toolbar shortcut is
        // hidden (BoneSettings). Forced, not a default: a "true" left by an older build would
        // keep a sixth button with no setting to remove it. Contextual page actions in that slot
        // are a feature, off above. [on]
        value(ChromePreferenceKeys.ADAPTIVE_TOOLBAR_CUSTOMIZATION_ENABLED, false),
    };

    /** App settings (Chrome SharedPreferences) Bone starts with; written only if absent. */
    static final Value[] APP_PREFS = {
        // Archive tabs not used for a week. Arc's default is one day, but the settings radio
        // offers only Never/7/14/21 days and would show "Never" for 24 h; move to 24 once a
        // patch adds shorter options. [21 days]
        value(ChromePreferenceKeys.TAB_DECLUTTER_ARCHIVE_TIME_DELTA_HOURS, 7 * 24),
        // No home button: keeps the bottom toolbar to address bar, Tabs, Menu. [on, phones]
        value(ChromePreferenceKeys.HOMEPAGE_ENABLED, false),
        // No cards under the shortcuts on the new tab page ("Chrome tips", safety check, tab
        // resumption...). The user can turn them back on from the page's Customize sheet. [on]
        value(ChromePreferenceKeys.HOME_MODULE_CARDS_ENABLED, false),
        // No first-run screens. Chromium's are Chrome's: Google's terms of service, a Google
        // sign-in offer and a line saying usage and crash data go to Google, which is not even
        // true here (non-Google-branded builds compile metrics upload out and have no crash
        // upload URL). Bone has no terms and no account to offer, so there is nothing to agree
        // to. Marking the flow complete (rather than --disable-fre) keeps every "after first
        // run" path normal: FirstRunUtils.cacheFirstRunPrefs() then sets the native EULA pref.
        // Details: docs/BRANDING.md. [absent: first run shows]
        value(ChromePreferenceKeys.FIRST_RUN_FLOW_COMPLETE, true),
    };

    /** A feature to enable, with field trial params. */
    static final class Feature {
        final String name;
        final Value[] params;

        Feature(String name, Value... params) {
            this.name = name;
            this.params = params;
        }

        /** The --enable-features entry: Name or Name:param1/value1/param2/value2. */
        String toSwitchEntry() {
            if (params.length == 0) return name;
            StringBuilder entry = new StringBuilder(name).append(':');
            for (int i = 0; i < params.length; i++) {
                if (i > 0) entry.append('/');
                entry.append(params[i].key).append('/').append(params[i].value);
            }
            return entry.toString();
        }
    }

    /** A key with a Boolean or Integer value: a feature param or a pref. */
    static final class Value {
        final String key;
        final Object value;

        private Value(String key, Object value) {
            this.key = key;
            this.value = value;
        }
    }

    static Value value(String key, boolean value) {
        return new Value(key, value);
    }

    static Value value(String key, int value) {
        return new Value(key, value);
    }
}
