// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.widget.Toolbar;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.recyclerview.widget.RecyclerView;

import org.chromium.base.version_info.VersionInfo;
import org.chromium.bone.shell.BoneControlCenter;
import org.chromium.bone.switcher.BonePinStore;
import org.chromium.bone.ui.BoneIconDrawable.Glyph;
import org.chromium.bone.ui.BoneMenu;
import org.chromium.bone.ui.BoneSheetHost;
import org.chromium.bone.ui.BoneTheme;
import org.chromium.bone.ui.BoneUiKit;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.R;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.browsing_data.BrowsingDataBridge;
import org.chromium.chrome.browser.browsing_data.BrowsingDataType;
import org.chromium.chrome.browser.browsing_data.TimePeriod;
import org.chromium.chrome.browser.night_mode.NightModeUtils;
import org.chromium.chrome.browser.night_mode.ThemeType;
import org.chromium.chrome.browser.night_mode.WebContentsDarkModeController;
import org.chromium.chrome.browser.preferences.Pref;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.search_engines.TemplateUrlServiceFactory;
import org.chromium.chrome.browser.settings.ChromeBaseSettingsFragment;
import org.chromium.chrome.browser.settings.SettingsActivity;
import org.chromium.components.browser_ui.settings.ChromeSwitchPreference;
import org.chromium.components.browser_ui.settings.search.SettingsIndexData;
import org.chromium.components.browser_ui.site_settings.WebsitePreferenceBridge;
import org.chromium.components.content_settings.ContentSettingsType;
import org.chromium.components.prefs.PrefService;
import org.chromium.components.search_engines.TemplateUrl;
import org.chromium.components.search_engines.TemplateUrlService;
import org.chromium.components.user_prefs.UserPrefs;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/**
 * Bone Settings: 100% in-card Settings, Site Permissions, and Clear Browsing Data pages
 * (zero drops into uncurated Chromium Settings), plus legacy Chromium Settings harmonization.
 */
@NullMarked
public final class BoneSettings {
    private BoneSettings() {}

    private static final String MAIN = "org.chromium.chrome.browser.settings.MainSettings";
    private static final String PRIVACY = "org.chromium.chrome.browser.privacy.settings.PrivacySettings";
    private static final String TABS = "org.chromium.chrome.browser.tasks.tab_management.TabsSettings";
    private static final String APPEARANCE = "org.chromium.chrome.browser.appearance.settings.AppearanceSettingsFragment";
    private static final String ABOUT = "org.chromium.chrome.browser.about_settings.AboutChromeSettings";
    private static final String SEARCH_EMPTY = "org.chromium.chrome.browser.settings.search.EmptyFragment";
    private static final String SEARCH_SUGGESTIONS = "bone_search_suggestions";
    private static final String AUTO_CLOSE_TABS = "bone_auto_close_inactive_tabs";
    private static final String ACCENT_COLOR = "bone_accent_color";

    private static final WeakHashMap<RecyclerView, Boolean> sWatchedLists = new WeakHashMap<>();

    private static final Map<String, String[]> HIDDEN = Map.ofEntries(
            Map.entry(MAIN, new String[] {"account_and_google_services_section", "sign_in", "google_services", "address_bar", "safety_hub"}),
            Map.entry(PRIVACY, new String[] {"privacy_guide", "safe_browsing", "password_leak_detection", "javascript_optimizer", "sync_and_services_link"}),
            Map.entry("org.chromium.chrome.browser.about_settings.LegalInformationSettings",
                    new String[] {"google_terms_of_service", "chrome_additional_terms_of_service", "privacy_policy"}),
            Map.entry(TABS, new String[] {"auto_open_synced_tab_groups_switch", "archive_settings_entrypoint"}),
            Map.entry(APPEARANCE, new String[] {"toolbar_shortcut", "address_bar", "bottom_bar_switch", "glic_bottom_bar_button_switch"}),
            Map.entry("org.chromium.chrome.browser.language.settings.LanguageSettings",
                    new String[] {"translation_settings_section", "translate_switch", "translation_advanced_settings_section", "translate_settings_target_language", "translate_settings_always_languages", "translate_settings_never_languages"}));

    public static boolean hidesHelp() { return true; }

    public static String versionLabel(Context ctx) {
        String bone = "";
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (pi != null && !TextUtils.isEmpty(pi.versionName)) bone = pi.versionName;
        } catch (Exception ignored) {}
        String chromium = VersionInfo.getProductVersion();
        if (!TextUtils.isEmpty(bone) && !TextUtils.isEmpty(chromium) && !bone.equals(chromium)) {
            return "Bone " + bone + " · Chromium " + chromium;
        }
        if (!TextUtils.isEmpty(bone)) return "Bone " + bone;
        if (!TextUtils.isEmpty(chromium)) return "Bone · Chromium " + chromium;
        return "Bone";
    }

    public static FragmentManager.FragmentLifecycleCallbacks pruner() {
        return new FragmentManager.FragmentLifecycleCallbacks() {
            @Override public void onFragmentViewCreated(FragmentManager fm, Fragment f, View v, @Nullable Bundle b) { refresh(f); }
            @Override public void onFragmentStarted(FragmentManager fm, Fragment f) { refresh(f); }
            @Override public void onFragmentResumed(FragmentManager fm, Fragment f) { refresh(f); }
        };
    }

    private static void refresh(Fragment f) {
        prune(f);
        Activity a = f.getActivity();
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        boolean dark = BoneTheme.isNightMode(a);
        int canvas = BoneTheme.of(a, dark, false).canvasBg;
        if (a instanceof SettingsActivity sa && sa.getEdgeToEdgeManager() != null) {
            var helper = sa.getEdgeToEdgeManager().getEdgeToEdgeSystemBarColorHelper();
            helper.setStatusBarColor(canvas);
            helper.setNavigationBarColor(canvas);
            helper.setNavigationBarDividerColor(canvas);
        }
        Window w = a.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(canvas));
            w.setStatusBarColor(canvas);
            w.setNavigationBarColor(canvas);
            WindowInsetsController ic = w.getInsetsController();
            if (ic != null) {
                int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ic.setSystemBarsAppearance(dark ? 0 : light, light);
            }
        }
        for (int id : new int[] {R.id.settings_activity, R.id.settings_content, R.id.app_bar_layout}) {
            View v = a.findViewById(id);
            if (v != null) v.setBackgroundColor(canvas);
        }
        if (a.findViewById(R.id.action_bar) instanceof Toolbar tb) tb.setBackgroundColor(canvas);
        if (f.getView() != null) f.getView().setBackgroundColor(canvas);
        if (!(f instanceof PreferenceFragmentCompat page)) return;
        page.setDivider(null);
        RecyclerView list = page.getListView();
        if (list == null) return;
        list.setBackgroundColor(canvas);
        list.setItemAnimator(null);
        if (sWatchedLists.put(list, Boolean.TRUE) == null) {
            list.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
                @Override public void onChildViewAttachedToWindow(View c) {
                    if (HIDDEN.containsKey(f.getClass().getName())) list.post(() -> prune(f));
                }
                @Override public void onChildViewDetachedFromWindow(View c) {}
            });
        }
        if (HIDDEN.containsKey(f.getClass().getName())) list.post(() -> prune(f));
    }

    private static void prune(Fragment f) {
        String name = f.getClass().getName();
        if (SEARCH_EMPTY.equals(name)) {
            View link = f.getView() != null ? f.getView().findViewById(R.id.empty_state_text_description) : null;
            if (link != null) link.setVisibility(View.GONE);
            return;
        }
        if (!(f instanceof PreferenceFragmentCompat page)) return;
        boolean changed = false;
        String[] keys = HIDDEN.get(name);
        if (keys != null) {
            for (String k : keys) {
                Preference p = page.findPreference(k);
                if (p != null && p.isVisible()) { p.setVisible(false); changed = true; }
            }
        }
        if (ABOUT.equals(name)) {
            Preference p = page.findPreference("application_version");
            if (p != null) {
                String lbl = versionLabel(page.getPreferenceManager().getContext());
                if (!lbl.equals(p.getSummary())) { p.setSummary(lbl); changed = true; }
            }
        }
        if (PRIVACY.equals(name) && f instanceof ChromeBaseSettingsFragment s) changed |= addSearchSuggestions(s);
        if (changed && f.getActivity() instanceof SettingsActivity sa) {
            sa.onPreferencesUpdated(page);
        }
    }

    private static boolean addSearchSuggestions(ChromeBaseSettingsFragment page) {
        if (page.findPreference(SEARCH_SUGGESTIONS) != null) return false;
        Preference anchor = page.findPreference("do_not_track");
        PreferenceGroup group = anchor != null && anchor.getParent() != null ? anchor.getParent() : page.getPreferenceScreen();
        if (group == null) return false;
        PrefService prefs = UserPrefs.get(page.getProfile());
        ChromeSwitchPreference sw = new ChromeSwitchPreference(page.getPreferenceManager().getContext());
        sw.setKey(SEARCH_SUGGESTIONS);
        sw.setTitle(R.string.improve_search_suggestions_title);
        sw.setSummary(R.string.improve_search_suggestions_summary);
        sw.setPersistent(false);
        sw.setChecked(prefs.getBoolean(Pref.SEARCH_SUGGEST_ENABLED));
        sw.setEnabled(!prefs.isManagedPreference(Pref.SEARCH_SUGGEST_ENABLED));
        if (anchor != null) sw.setOrder(anchor.getOrder());
        sw.setOnPreferenceChangeListener((p, v) -> { prefs.setBoolean(Pref.SEARCH_SUGGEST_ENABLED, (Boolean) v); return true; });
        group.addPreference(sw);
        return true;
    }

    public static void pruneIndex(SettingsIndexData index) {
        for (var e : HIDDEN.entrySet()) for (String k : e.getValue()) index.removeEntryForKey(e.getKey(), k);
        index.addEntryForKey(PRIVACY, SEARCH_SUGGESTIONS, R.string.improve_search_suggestions_title, R.string.improve_search_suggestions_summary);
        index.addEntryForKey(TABS, AUTO_CLOSE_TABS, "Auto-close inactive tabs", "Close stale unpinned tabs after 30, 60, or 90 days");
        index.addEntryForKey(APPEARANCE, ACCENT_COLOR, "Accent color", "Glass default or custom tint for Bone buttons and highlights");
    }

    /** Native in-card Settings page mounted directly inside Control Center's multi-level PageStack. */
    public static BoneSheetHost.Page createPage(
            ChromeActivity ca, @Nullable Profile profile, Runnable onBack,
            Consumer<BoneSheetHost.Page> pushSubPage, Consumer<@Nullable Runnable> dismissHost) {
        return new SettingsPage(ca, profile, onBack, pushSubPage, dismissHost);
    }

    // -------------------------------------------------------------------------
    // Shared in-card Settings UI builders
    // -------------------------------------------------------------------------

    private static LinearLayout buildSwitchRow(
            Activity a, BoneTheme t, List<Runnable> accentRefreshers,
            String title, String summary, boolean initial, boolean enabled, Consumer<Boolean> onToggle) {
        LinearLayout row = BoneUiKit.row(a, Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(t.dp(56));
        row.setPaddingRelative(t.dp(16), t.dp(10), t.dp(16), t.dp(10));
        row.setBackground(BoneUiKit.rippleRow(t.ripple));
        row.setEnabled(enabled);
        row.setAlpha(enabled ? 1f : 0.45f);

        LinearLayout col = BoneUiKit.col(a);
        col.addView(BoneUiKit.singleLine(a, title, 15f, t.ink, BoneTheme.TYPE_MEDIUM));
        col.addView(BoneUiKit.text(a, summary, 12.5f, t.subInk, BoneTheme.TYPE_REGULAR));
        LinearLayout.LayoutParams cLp = BoneUiKit.lpWeight(0, -2, 1f);
        cLp.setMarginEnd(t.dp(12));
        row.addView(col, cLp);

        int tw = t.dp(44), th = t.dp(26), knobSz = t.dp(20), inset = t.dp(3);
        FrameLayout sw = new FrameLayout(a);
        View knob = new View(a);
        sw.addView(knob, new FrameLayout.LayoutParams(knobSz, knobSz, Gravity.CENTER_VERTICAL | Gravity.START));
        row.addView(sw, BoneUiKit.lp(tw, th));

        boolean[] checked = {initial};
        Runnable sync = () -> {
            boolean on = checked[0];
            int onBg = BoneTheme.accentHighlight(a, t.dark, t.incognito);
            sw.setBackground(BoneUiKit.roundedRect(
                    on ? onBg : t.surfaceBg, on ? 0 : t.surfaceBorder, t.hairlinePx(), 999f * t.dp));
            int knobColor = on && onBg == 0xFFF4F4F8 ? 0xFF141418 : Color.WHITE;
            knob.setBackground(BoneUiKit.oval(knobColor, on ? 0 : t.surfaceBorder, on ? 0 : t.hairlinePx()));
            knob.setTranslationX(on ? (tw - knobSz - inset) : inset);
        };
        accentRefreshers.add(sync);
        sync.run();

        row.setClickable(enabled);
        if (enabled) {
            row.setOnClickListener(v -> {
                BoneUiKit.hapticTick(v);
                checked[0] = !checked[0];
                sync.run();
                onToggle.accept(checked[0]);
            });
        }
        return row;
    }

    private static LinearLayout buildSegmentedRow(
            Activity a, BoneTheme t, List<Runnable> accentRefreshers,
            String[] labels, int initialIdx, java.util.function.IntConsumer onPick) {
        LinearLayout track = BoneUiKit.row(a, Gravity.CENTER_VERTICAL);
        track.setBackground(BoneUiKit.roundedRect(t.surfaceBg, t.surfaceBorder, t.hairlinePx(), t.dp(12)));
        int p = t.dp(3);
        track.setPadding(p, p, p, p);

        TextView[] btns = new TextView[labels.length];
        int[] selected = {initialIdx};

        Runnable sync = () -> {
            int fill = BoneTheme.buttonFill(a, t.dark, t.incognito);
            int stroke = BoneTheme.buttonStroke(a, t.dark, t.incognito);
            int selInk = BoneTheme.iconOnButton(a, t.dark, t.incognito);
            for (int i = 0; i < btns.length; i++) {
                boolean sel = i == selected[0];
                btns[i].setBackground(sel ? BoneUiKit.roundedRect(fill, stroke, t.hairlinePx(), t.dp(9)) : null);
                btns[i].setTextColor(sel ? selInk : t.subInk);
                btns[i].setTypeface(sel ? BoneTheme.TYPE_MEDIUM_BOLD : BoneTheme.TYPE_MEDIUM);
            }
        };
        accentRefreshers.add(sync);

        for (int i = 0; i < labels.length; i++) {
            int idx = i;
            TextView b = BoneUiKit.singleLine(a, labels[i], 12.5f, t.subInk, BoneTheme.TYPE_MEDIUM);
            b.setGravity(Gravity.CENTER);
            b.setClickable(true);
            b.setOnClickListener(v -> {
                if (selected[0] == idx) return;
                BoneUiKit.hapticTick(v);
                selected[0] = idx;
                sync.run();
                onPick.accept(idx);
            });
            btns[i] = b;
            track.addView(b, BoneUiKit.lpWeight(0, -1, 1f));
        }
        sync.run();
        return track;
    }

    private static void addSectionLabel(Activity a, BoneTheme t, LinearLayout parent, String text) {
        TextView tv = BoneUiKit.singleLine(a, text, 11.5f, t.subInk, BoneTheme.TYPE_MEDIUM_BOLD);
        tv.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams lp = BoneUiKit.lp(-1, -2);
        lp.topMargin = parent.getChildCount() == 0 ? t.dp(4) : t.dp(14);
        lp.bottomMargin = t.dp(6);
        lp.setMarginStart(t.dp(4));
        parent.addView(tv, lp);
    }

    // -------------------------------------------------------------------------
    // Root In-Card Settings Page
    // -------------------------------------------------------------------------

    private static final class SettingsPage implements BoneSheetHost.Page {
        private final ChromeActivity mActivity;
        private final @Nullable Profile mProfile;
        private final BoneTheme mTheme;
        private final Runnable mOnBack;
        private final Consumer<BoneSheetHost.Page> mPushSubPage;
        private final Consumer<@Nullable Runnable> mDismissHost;
        private final LinearLayout mRoot, mContent;
        private final ScrollView mScroll;
        private final List<Runnable> mAccentRefreshers = new ArrayList<>();
        private @Nullable BoneMenu mActiveMenu;

        SettingsPage(
                ChromeActivity ca, @Nullable Profile profile, Runnable onBack,
                Consumer<BoneSheetHost.Page> pushSubPage, Consumer<@Nullable Runnable> dismissHost) {
            mActivity = ca;
            mProfile = profile;
            mOnBack = onBack;
            mPushSubPage = pushSubPage;
            mDismissHost = dismissHost;
            mTheme = BoneTheme.resolve(ca, profile != null && profile.isOffTheRecord());
            mRoot = BoneUiKit.col(ca);

            TextView[] subRef = new TextView[1];
            mRoot.addView(BoneUiKit.sheetHeader(ca, mTheme, "Settings", subRef, true, onBack), BoneUiKit.lp(-1, -2));
            if (subRef[0] != null) subRef[0].setText(versionLabel(ca));

            mScroll = new ScrollView(ca);
            mScroll.setFillViewport(true);
            mScroll.setVerticalScrollBarEnabled(false);
            mScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);

            mContent = BoneUiKit.col(ca);
            mContent.setPadding(0, mTheme.dp(4), 0, mTheme.dp(24));
            mScroll.addView(mContent, new FrameLayout.LayoutParams(-1, -2));
            mRoot.addView(mScroll, BoneUiKit.lpWeight(-1, 0, 1f));

            buildBody();
        }

        private void buildBody() {
            BoneTheme t = mTheme;
            Profile regProfile = mProfile != null ? mProfile.getOriginalProfile() : null;
            PrefService prefs = regProfile != null ? UserPrefs.get(regProfile) : null;

            // --- APPEARANCE ---
            addSectionLabel(mActivity, t, mContent, "APPEARANCE");
            LinearLayout appCard = BoneUiKit.groupedCard(mActivity, t);
            appCard.addView(buildThemeSection(), BoneUiKit.lp(-1, -2));
            if (regProfile != null) {
                appCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
                appCard.addView(buildSwitchRow(
                        mActivity, t, mAccentRefreshers,
                        "Darken websites", "Global default (long-press Darken tile for per-site)",
                        WebContentsDarkModeController.isGlobalUserSettingsEnabled(regProfile), true,
                        v -> {
                            WebContentsDarkModeController.setGlobalUserSettings(regProfile, v);
                            BoneControlCenter.notifyAllTabsDarkenChanged(mActivity);
                        }), BoneUiKit.lp(-1, -2));
            }
            appCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
            appCard.addView(buildAccentSection(), BoneUiKit.lp(-1, -2));
            mContent.addView(appCard, BoneUiKit.lp(-1, -2));

            // --- SEARCH & TABS ---
            addSectionLabel(mActivity, t, mContent, "SEARCH & TABS");
            LinearLayout searchCard = BoneUiKit.groupedCard(mActivity, t);
            boolean hasItem = false;
            if (regProfile != null) {
                searchCard.addView(buildSearchEngineRow(regProfile), BoneUiKit.lp(-1, -2));
                hasItem = true;
            }
            if (prefs != null) {
                if (hasItem) searchCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
                searchCard.addView(buildSwitchRow(
                        mActivity, t, mAccentRefreshers,
                        "Search suggestions", "Show query suggestions as you type",
                        prefs.getBoolean(Pref.SEARCH_SUGGEST_ENABLED),
                        !prefs.isManagedPreference(Pref.SEARCH_SUGGEST_ENABLED),
                        v -> prefs.setBoolean(Pref.SEARCH_SUGGEST_ENABLED, v)), BoneUiKit.lp(-1, -2));
                hasItem = true;
            }
            if (hasItem) searchCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
            searchCard.addView(buildAutoCloseSection(), BoneUiKit.lp(-1, -2));
            mContent.addView(searchCard, BoneUiKit.lp(-1, -2));

            // --- PRIVACY & BROWSER ---
            addSectionLabel(mActivity, t, mContent, "PRIVACY & BROWSER");
            LinearLayout privCard = BoneUiKit.groupedCard(mActivity, t);
            boolean pItem = false;
            if (prefs != null) {
                privCard.addView(buildSwitchRow(
                        mActivity, t, mAccentRefreshers,
                        "Do Not Track", "Send a Do Not Track request with browsing traffic",
                        prefs.getBoolean(Pref.ENABLE_DO_NOT_TRACK),
                        !prefs.isManagedPreference(Pref.ENABLE_DO_NOT_TRACK),
                        v -> prefs.setBoolean(Pref.ENABLE_DO_NOT_TRACK, v)), BoneUiKit.lp(-1, -2));
                pItem = true;
            }
            if (regProfile != null) {
                if (pItem) privCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
                privCard.addView(buildNavRow("Site permissions", "JavaScript, pop-ups, camera, mic, location",
                        () -> mPushSubPage.accept(new SitePermissionsPage(mActivity, regProfile, mTheme, mOnBack))),
                        BoneUiKit.lp(-1, -2));
                privCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
                privCard.addView(buildNavRow("Clear browsing data", "History, cookies, and cached files",
                        () -> mPushSubPage.accept(new ClearDataPage(mActivity, regProfile, mTheme, mOnBack))),
                        BoneUiKit.lp(-1, -2));
                pItem = true;
            }
            if (pItem) privCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
            privCard.addView(buildNavRow("Default browser", "Choose Bone in system defaults", () -> {
                try {
                    mActivity.startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
                } catch (RuntimeException ignored) {}
            }), BoneUiKit.lp(-1, -2));
            mContent.addView(privCard, BoneUiKit.lp(-1, -2));
        }

        private LinearLayout buildThemeSection() {
            BoneTheme t = mTheme;
            LinearLayout box = BoneUiKit.col(mActivity);
            box.setPadding(t.dp(16), t.dp(14), t.dp(16), t.dp(14));
            TextView lbl = BoneUiKit.singleLine(mActivity, "Theme", 15f, t.ink, BoneTheme.TYPE_MEDIUM);
            LinearLayout.LayoutParams lLp = BoneUiKit.lp(-1, -2);
            lLp.bottomMargin = t.dp(10);
            box.addView(lbl, lLp);

            int[] types = {ThemeType.SYSTEM_DEFAULT, ThemeType.LIGHT, ThemeType.DARK};
            String[] names = {"System", "Light", "Dark"};
            int cur = NightModeUtils.getThemeSetting();
            int curIdx = 0;
            for (int i = 0; i < types.length; i++) if (types[i] == cur) { curIdx = i; break; }

            box.addView(buildSegmentedRow(mActivity, t, mAccentRefreshers, names, curIdx, idx -> {
                if (NightModeUtils.getThemeSetting() != types[idx]) {
                    mDismissHost.accept(() -> NightModeUtils.setThemeSetting(types[idx]));
                }
            }), BoneUiKit.lp(-1, t.dp(38)));
            return box;
        }

        private LinearLayout buildAccentSection() {
            BoneTheme t = mTheme;
            LinearLayout box = BoneUiKit.col(mActivity);
            box.setPadding(t.dp(16), t.dp(14), t.dp(16), t.dp(12));
            TextView lbl = BoneUiKit.singleLine(mActivity, "Accent color", 15f, t.ink, BoneTheme.TYPE_MEDIUM);
            LinearLayout.LayoutParams lLp = BoneUiKit.lp(-1, -2);
            lLp.bottomMargin = t.dp(8);
            box.addView(lbl, lLp);

            FrameLayout[] swatches = new FrameLayout[BoneTheme.PRESETS.length];
            TextView[] labels = new TextView[BoneTheme.PRESETS.length];

            Runnable syncSwatches = () -> {
                BoneTheme.Preset cur = BoneTheme.accent(mActivity);
                for (int i = 0; i < BoneTheme.PRESETS.length; i++) {
                    BoneTheme.Preset p = BoneTheme.PRESETS[i];
                    boolean sel = p.id().equals(cur.id());
                    FrameLayout sw = swatches[i];
                    if (sw == null) continue;
                    sw.removeAllViews();
                    int fill = p.isGlass() ? (t.dark ? 0xFF24242E : 0xFFE5E5EE) : p.color();
                    sw.setBackground(BoneUiKit.oval(fill, sel ? t.ink : (p.isGlass() ? t.handle : t.surfaceBorder),
                            t.dp(sel ? 2.5f : 1.25f)));
                    if (sel) {
                        sw.addView(BoneUiKit.iconView(mActivity, t, Glyph.CHECK, 16f, 2.2f,
                                p.isGlass() ? t.ink : Color.WHITE),
                                new FrameLayout.LayoutParams(t.dp(18), t.dp(18), Gravity.CENTER));
                    }
                    if (labels[i] != null) {
                        labels[i].setTextColor(sel ? t.ink : t.subInk);
                        labels[i].setTypeface(sel ? BoneTheme.TYPE_MEDIUM_BOLD : BoneTheme.TYPE_MEDIUM);
                    }
                }
            };

            for (int r = 0; r < 2; r++) {
                LinearLayout grid = BoneUiKit.row(mActivity, Gravity.CENTER_VERTICAL);
                for (int c = 0; c < 4 && r * 4 + c < BoneTheme.PRESETS.length; c++) {
                    int idx = r * 4 + c;
                    BoneTheme.Preset preset = BoneTheme.PRESETS[idx];
                    LinearLayout cell = BoneUiKit.col(mActivity);
                    cell.setGravity(Gravity.CENTER_HORIZONTAL);
                    cell.setPadding(t.dp(2), t.dp(6), t.dp(2), t.dp(6));
                    cell.setBackground(BoneUiKit.ripple(Color.TRANSPARENT, 0, 0, t.dp(14), t.ripple));
                    cell.setClickable(true);
                    cell.setOnClickListener(v -> {
                        BoneUiKit.hapticTick(v);
                        BoneTheme.setAccent(mActivity, preset.id());
                        syncSwatches.run();
                        for (Runnable ref : mAccentRefreshers) ref.run();
                    });
                    FrameLayout sw = new FrameLayout(mActivity);
                    swatches[idx] = sw;
                    LinearLayout.LayoutParams swLp = BoneUiKit.lp(t.dp(38), t.dp(38));
                    swLp.bottomMargin = t.dp(5);
                    cell.addView(sw, swLp);

                    TextView l = BoneUiKit.singleLine(mActivity, preset.isGlass() ? "Glass" : preset.label(),
                            11.5f, t.subInk, BoneTheme.TYPE_MEDIUM);
                    l.setGravity(Gravity.CENTER);
                    labels[idx] = l;
                    cell.addView(l);
                    grid.addView(cell, BoneUiKit.lpWeight(0, -2, 1f));
                }
                LinearLayout.LayoutParams rLp = BoneUiKit.lp(-1, -2);
                if (r == 0) rLp.bottomMargin = t.dp(4);
                box.addView(grid, rLp);
            }
            syncSwatches.run();
            return box;
        }

        private LinearLayout buildSearchEngineRow(Profile regProfile) {
            BoneTheme t = mTheme;
            TemplateUrlService tus = TemplateUrlServiceFactory.getForProfile(regProfile);
            TemplateUrl cur = tus != null ? tus.getDefaultSearchEngineTemplateUrl() : null;
            String curName = cur != null && !TextUtils.isEmpty(cur.getShortName()) ? cur.getShortName() : "Brave";

            LinearLayout row = BoneUiKit.row(mActivity, Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(t.dp(54));
            row.setPaddingRelative(t.dp(16), t.dp(10), t.dp(14), t.dp(10));
            row.setBackground(BoneUiKit.rippleRow(t.ripple));
            row.setClickable(true);

            LinearLayout textCol = BoneUiKit.col(mActivity);
            textCol.addView(BoneUiKit.singleLine(mActivity, "Search engine", 15f, t.ink, BoneTheme.TYPE_MEDIUM));
            TextView val = BoneUiKit.singleLine(mActivity, curName, 12.5f, t.subInk, BoneTheme.TYPE_REGULAR);
            textCol.addView(val);
            row.addView(textCol, BoneUiKit.lpWeight(0, -2, 1f));
            row.addView(BoneUiKit.iconView(mActivity, t, Glyph.CHEVRON_RIGHT, 14f, 1.8f, t.subInk),
                    BoneUiKit.lp(t.dp(16), t.dp(16)));

            row.setOnClickListener(v -> {
                if (tus == null) return;
                BoneUiKit.hapticTick(v);
                List<TemplateUrl> all = tus.getTemplateUrls();
                Map<String, TemplateUrl> unique = new LinkedHashMap<>();
                for (TemplateUrl u : all) {
                    if (u == null || !u.getIsPrepopulated() || TextUtils.isEmpty(u.getShortName())
                            || TextUtils.isEmpty(u.getKeyword())) continue;
                    unique.putIfAbsent(u.getKeyword(), u);
                }
                if (unique.isEmpty()) return;
                TemplateUrl active = tus.getDefaultSearchEngineTemplateUrl();
                String activeKw = active != null ? active.getKeyword() : "";
                BoneMenu menu = new BoneMenu(mActivity).incognito(t.incognito).header("Search engine");
                for (TemplateUrl u : unique.values()) {
                    boolean sel = u.getKeyword().equals(activeKw);
                    menu.add(sel ? Glyph.CHECK : Glyph.FIND, u.getShortName(), () -> {
                        tus.setSearchEngine(u.getKeyword());
                        val.setText(u.getShortName());
                    });
                }
                if (mActiveMenu != null) mActiveMenu.dismiss();
                mActiveMenu = menu;
                menu.show(row);
            });
            return row;
        }

        private LinearLayout buildAutoCloseSection() {
            BoneTheme t = mTheme;
            LinearLayout box = BoneUiKit.col(mActivity);
            box.setPadding(t.dp(16), t.dp(14), t.dp(16), t.dp(14));
            LinearLayout hdr = BoneUiKit.col(mActivity);
            hdr.addView(BoneUiKit.singleLine(mActivity, "Auto-close inactive tabs", 15f, t.ink, BoneTheme.TYPE_MEDIUM));
            hdr.addView(BoneUiKit.singleLine(mActivity, "Pinned tabs never close", 12.5f, t.subInk, BoneTheme.TYPE_REGULAR));
            LinearLayout.LayoutParams hLp = BoneUiKit.lp(-1, -2);
            hLp.bottomMargin = t.dp(10);
            box.addView(hdr, hLp);

            int cur = BonePinStore.getAutoCloseDays(mActivity);
            String[] labels = new String[BonePinStore.AUTO_CLOSE_CHOICES.length];
            int curIdx = 0;
            for (int i = 0; i < BonePinStore.AUTO_CLOSE_CHOICES.length; i++) {
                int d = BonePinStore.AUTO_CLOSE_CHOICES[i];
                labels[i] = d <= 0 ? "Off" : (d + "d");
                if (d == cur) curIdx = i;
            }
            box.addView(buildSegmentedRow(mActivity, t, mAccentRefreshers, labels, curIdx, idx ->
                    BonePinStore.setAutoCloseDays(mActivity, BonePinStore.AUTO_CLOSE_CHOICES[idx])),
                    BoneUiKit.lp(-1, t.dp(38)));
            return box;
        }

        private LinearLayout buildNavRow(String title, String summary, Runnable onClick) {
            BoneTheme t = mTheme;
            LinearLayout row = BoneUiKit.row(mActivity, Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(t.dp(54));
            row.setPaddingRelative(t.dp(16), t.dp(10), t.dp(14), t.dp(10));
            row.setBackground(BoneUiKit.rippleRow(t.ripple));
            row.setClickable(true);
            row.setOnClickListener(v -> { BoneUiKit.hapticTick(v); onClick.run(); });

            LinearLayout col = BoneUiKit.col(mActivity);
            col.addView(BoneUiKit.singleLine(mActivity, title, 15f, t.ink, BoneTheme.TYPE_MEDIUM));
            col.addView(BoneUiKit.singleLine(mActivity, summary, 12.5f, t.subInk, BoneTheme.TYPE_REGULAR));
            row.addView(col, BoneUiKit.lpWeight(0, -2, 1f));
            row.addView(BoneUiKit.iconView(mActivity, t, Glyph.CHEVRON_RIGHT, 14f, 1.8f, t.subInk),
                    BoneUiKit.lp(t.dp(16), t.dp(16)));
            return row;
        }

        @Override public View view() { return mRoot; }
        @Override public ScrollView scrollView() { return mScroll; }
        @Override public void setBottomPadding(int bottomPx) {
            mContent.setPadding(mContent.getPaddingLeft(), mTheme.dp(4), mContent.getPaddingRight(), bottomPx);
        }
        @Override public void setHorizontalPadding(int leftPx, int rightPx) {
            mRoot.setPadding(leftPx, 0, rightPx, 0);
        }
        @Override public void destroy() {
            if (mActiveMenu != null) { mActiveMenu.dismiss(); mActiveMenu = null; }
        }
    }

    // -------------------------------------------------------------------------
    // Native In-Card Site Permissions Sub-Page
    // -------------------------------------------------------------------------

    private static final class SitePermissionsPage implements BoneSheetHost.Page {
        private final BoneTheme mTheme;
        private final LinearLayout mRoot, mContent;
        private final ScrollView mScroll;

        SitePermissionsPage(ChromeActivity ca, Profile regProfile, BoneTheme theme, Runnable onBack) {
            mTheme = theme;
            mRoot = BoneUiKit.col(ca);
            TextView[] subRef = new TextView[1];
            mRoot.addView(BoneUiKit.sheetHeader(ca, theme, "Site permissions", subRef, true, onBack), BoneUiKit.lp(-1, -2));
            if (subRef[0] != null) subRef[0].setText("Default permissions for websites");

            mScroll = new ScrollView(ca);
            mScroll.setFillViewport(true);
            mScroll.setVerticalScrollBarEnabled(false);
            mScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);

            mContent = BoneUiKit.col(ca);
            mContent.setPadding(0, theme.dp(4), 0, theme.dp(24));
            mScroll.addView(mContent, new FrameLayout.LayoutParams(-1, -2));
            mRoot.addView(mScroll, BoneUiKit.lpWeight(-1, 0, 1f));

            List<Runnable> refreshers = new ArrayList<>();
            addSectionLabel(ca, theme, mContent, "CONTENT");
            LinearLayout contentCard = BoneUiKit.groupedCard(ca, theme);
            addPermSwitch(ca, theme, regProfile, refreshers, contentCard, false,
                    ContentSettingsType.JAVASCRIPT, "JavaScript", "Allow sites to run scripts");
            addPermSwitch(ca, theme, regProfile, refreshers, contentCard, true,
                    ContentSettingsType.POPUPS, "Pop-ups & redirects", "Allow sites to open pop-ups");
            mContent.addView(contentCard, BoneUiKit.lp(-1, -2));

            addSectionLabel(ca, theme, mContent, "SENSORS & PROMPTS");
            LinearLayout permCard = BoneUiKit.groupedCard(ca, theme);
            addPermSwitch(ca, theme, regProfile, refreshers, permCard, false,
                    ContentSettingsType.GEOLOCATION, "Location", "Ask before accessing your location");
            addPermSwitch(ca, theme, regProfile, refreshers, permCard, true,
                    ContentSettingsType.MEDIASTREAM_CAMERA, "Camera", "Ask before using your camera");
            addPermSwitch(ca, theme, regProfile, refreshers, permCard, true,
                    ContentSettingsType.MEDIASTREAM_MIC, "Microphone", "Ask before using your microphone");
            addPermSwitch(ca, theme, regProfile, refreshers, permCard, true,
                    ContentSettingsType.NOTIFICATIONS, "Notifications", "Ask before sending notifications");
            mContent.addView(permCard, BoneUiKit.lp(-1, -2));
        }

        private static void addPermSwitch(
                Activity a, BoneTheme t, Profile p, List<Runnable> refreshers, LinearLayout card,
                boolean div, @ContentSettingsType.EnumType int type, String title, String summary) {
            if (div) card.addView(BoneUiKit.divider(a, t, t.dp(16)));
            boolean on = WebsitePreferenceBridge.isContentSettingEnabled(p, type);
            boolean enabled = !WebsitePreferenceBridge.isContentSettingManaged(p, type);
            card.addView(buildSwitchRow(a, t, refreshers, title, summary, on, enabled,
                    v -> WebsitePreferenceBridge.setContentSettingEnabled(p, type, v)),
                    BoneUiKit.lp(-1, -2));
        }

        @Override public View view() { return mRoot; }
        @Override public ScrollView scrollView() { return mScroll; }
        @Override public void setBottomPadding(int bottomPx) {
            mContent.setPadding(mContent.getPaddingLeft(), mTheme.dp(4), mContent.getPaddingRight(), bottomPx);
        }
        @Override public void setHorizontalPadding(int leftPx, int rightPx) {
            mRoot.setPadding(leftPx, 0, rightPx, 0);
        }
    }

    // -------------------------------------------------------------------------
    // Native In-Card Clear Browsing Data Sub-Page
    // -------------------------------------------------------------------------

    private static final class ClearDataPage implements BoneSheetHost.Page {
        private final BoneTheme mTheme;
        private final LinearLayout mRoot, mContent;
        private final ScrollView mScroll;
        private int mTimePeriod = TimePeriod.LAST_HOUR;
        private boolean mClearHistory = true, mClearCookies = true, mClearCache = true;

        ClearDataPage(ChromeActivity ca, Profile regProfile, BoneTheme theme, Runnable onBack) {
            mTheme = theme;
            mRoot = BoneUiKit.col(ca);
            TextView[] subRef = new TextView[1];
            mRoot.addView(BoneUiKit.sheetHeader(ca, theme, "Clear browsing data", subRef, true, onBack), BoneUiKit.lp(-1, -2));
            if (subRef[0] != null) subRef[0].setText("Remove local history, cookies, and cache");

            mScroll = new ScrollView(ca);
            mScroll.setFillViewport(true);
            mScroll.setVerticalScrollBarEnabled(false);
            mScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);

            mContent = BoneUiKit.col(ca);
            mContent.setPadding(0, theme.dp(4), 0, theme.dp(24));
            mScroll.addView(mContent, new FrameLayout.LayoutParams(-1, -2));
            mRoot.addView(mScroll, BoneUiKit.lpWeight(-1, 0, 1f));

            List<Runnable> refreshers = new ArrayList<>();
            int[] periods = {TimePeriod.LAST_15_MINUTES, TimePeriod.LAST_HOUR, TimePeriod.LAST_DAY, TimePeriod.LAST_WEEK, TimePeriod.ALL_TIME};
            String[] labels = {"15m", "1h", "24h", "7d", "All"};

            addSectionLabel(ca, theme, mContent, "TIME RANGE");
            LinearLayout rangeCard = BoneUiKit.groupedCard(ca, theme);
            LinearLayout rangePad = BoneUiKit.col(ca);
            rangePad.setPadding(theme.dp(14), theme.dp(12), theme.dp(14), theme.dp(12));
            rangePad.addView(buildSegmentedRow(ca, theme, refreshers, labels, 1, idx -> mTimePeriod = periods[idx]),
                    BoneUiKit.lp(-1, theme.dp(38)));
            rangeCard.addView(rangePad, BoneUiKit.lp(-1, -2));
            mContent.addView(rangeCard, BoneUiKit.lp(-1, -2));

            addSectionLabel(ca, theme, mContent, "DATA TO CLEAR");
            LinearLayout dataCard = BoneUiKit.groupedCard(ca, theme);
            TextView[] clearBtnRef = new TextView[1];
            Runnable syncBtn = () -> {
                if (clearBtnRef[0] == null) return;
                boolean any = mClearHistory || mClearCookies || mClearCache;
                clearBtnRef[0].setEnabled(any);
                clearBtnRef[0].setAlpha(any ? 1f : 0.4f);
            };
            dataCard.addView(buildSwitchRow(ca, theme, refreshers,
                    "Browsing history", "Visited pages and search entries", true, true,
                    v -> { mClearHistory = v; syncBtn.run(); }), BoneUiKit.lp(-1, -2));
            dataCard.addView(BoneUiKit.divider(ca, theme, theme.dp(16)));
            dataCard.addView(buildSwitchRow(ca, theme, refreshers,
                    "Cookies & site data", "Signs you out of most websites", true, true,
                    v -> { mClearCookies = v; syncBtn.run(); }), BoneUiKit.lp(-1, -2));
            dataCard.addView(BoneUiKit.divider(ca, theme, theme.dp(16)));
            dataCard.addView(buildSwitchRow(ca, theme, refreshers,
                    "Cached images & files", "Frees storage; pages reload fresh", true, true,
                    v -> { mClearCache = v; syncBtn.run(); }), BoneUiKit.lp(-1, -2));
            mContent.addView(dataCard, BoneUiKit.lp(-1, -2));

            TextView clearBtn = BoneUiKit.singleLine(ca, "Clear browsing data", 15f, Color.WHITE, BoneTheme.TYPE_MEDIUM_BOLD);
            clearBtn.setGravity(Gravity.CENTER);
            clearBtn.setClickable(true);
            clearBtn.setBackground(BoneUiKit.ripple(theme.destructive, 0, 0, theme.dp(14), theme.ripple));
            clearBtnRef[0] = clearBtn;
            clearBtn.setOnClickListener(v -> {
                List<Integer> types = new ArrayList<>();
                if (mClearHistory) types.add(BrowsingDataType.HISTORY);
                if (mClearCookies) types.add(BrowsingDataType.SITE_DATA);
                if (mClearCache) types.add(BrowsingDataType.CACHE);
                if (types.isEmpty()) return;
                BoneUiKit.hapticTick(v);
                int[] arr = new int[types.size()];
                for (int i = 0; i < types.size(); i++) arr[i] = types.get(i);
                clearBtn.setEnabled(false);
                clearBtn.setText("Clearing…");
                BrowsingDataBridge.getForProfile(regProfile).clearBrowsingData(() -> {
                    if (ca.isActivityFinishingOrDestroyed()) return;
                    clearBtn.setEnabled(true);
                    clearBtn.setText("Clear browsing data");
                    BoneBrowser.showSnackbarFrom(ca, "Browsing data cleared");
                    onBack.run();
                }, arr, mTimePeriod);
            });
            LinearLayout.LayoutParams bLp = BoneUiKit.lp(-1, theme.dp(48));
            bLp.topMargin = theme.dp(16);
            mContent.addView(clearBtn, bLp);
        }

        @Override public View view() { return mRoot; }
        @Override public ScrollView scrollView() { return mScroll; }
        @Override public void setBottomPadding(int bottomPx) {
            mContent.setPadding(mContent.getPaddingLeft(), mTheme.dp(4), mContent.getPaddingRight(), bottomPx);
        }
        @Override public void setHorizontalPadding(int leftPx, int rightPx) {
            mRoot.setPadding(leftPx, 0, rightPx, 0);
        }
    }
}
