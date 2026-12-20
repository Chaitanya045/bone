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
import org.chromium.chrome.browser.night_mode.NightModeUtils;
import org.chromium.chrome.browser.night_mode.ThemeType;
import org.chromium.chrome.browser.preferences.Pref;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.search_engines.TemplateUrlServiceFactory;
import org.chromium.chrome.browser.settings.ChromeBaseSettingsFragment;
import org.chromium.chrome.browser.settings.SettingsActivity;
import org.chromium.chrome.browser.settings.SettingsNavigationFactory;
import org.chromium.components.browser_ui.settings.ChromeSwitchPreference;
import org.chromium.components.browser_ui.settings.SettingsNavigation.SettingsFragment;
import org.chromium.components.browser_ui.settings.search.SettingsIndexData;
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

/** Bone Settings curation, Obsidian/Alabaster canvas harmonization, and native spring pickers. */
@NullMarked
public final class BoneSettings {
    private BoneSettings() {}

    private static final String MAIN = "org.chromium.chrome.browser.settings.MainSettings";
    private static final String PRIVACY = "org.chromium.chrome.browser.privacy.settings.PrivacySettings";
    private static final String TABS = "org.chromium.chrome.browser.tasks.tab_management.TabsSettings";
    private static final String APPEARANCE = "org.chromium.chrome.browser.appearance.settings.AppearanceSettingsFragment";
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
            Map.entry("org.chromium.chrome.browser.autofill.settings.AutofillAndPasswordsFragment",
                    new String[] {"autofill_and_passwords_gpm", "autofill_and_passwords_identity_docs", "autofill_and_passwords_travel", "autofill_and_passwords_shopping", "autofill_and_passwords_personal_context"}),
            Map.entry("org.chromium.chrome.browser.autofill.settings.AutofillPaymentMethodsFragment",
                    new String[] {"card_benefits", "payment_apps", "loyalty_cards", "wallet_reminder_notice"}),
            Map.entry("org.chromium.chrome.browser.autofill.settings.AutofillProfilesFragment",
                    new String[] {"autofill_email_verification_section", "autofill_email_verification_enabled", "autofill_email_verification_info", "autofill_email_verification_empty"}),
            Map.entry("org.chromium.chrome.browser.autofill.settings.options.AutofillOptionsFragment",
                    new String[] {"autofill_ai_category", "autofill_ai_switch", "autofill_ai_authentication_switch"}),
            Map.entry(TABS, new String[] {"auto_open_synced_tab_groups_switch", "archive_settings_entrypoint"}),
            Map.entry(APPEARANCE, new String[] {"toolbar_shortcut", "address_bar", "bottom_bar_switch", "glic_bottom_bar_button_switch"}),
            Map.entry("org.chromium.chrome.browser.language.settings.LanguageSettings",
                    new String[] {"translation_settings_section", "translate_switch", "translation_advanced_settings_section", "translate_settings_target_language", "translate_settings_always_languages", "translate_settings_never_languages"}));

    public static boolean hidesHelp() { return true; }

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
        if (PRIVACY.equals(name) && f instanceof ChromeBaseSettingsFragment s) changed |= addSearchSuggestions(s);
        if (TABS.equals(name)) {
            changed |= addActionPref(page, AUTO_CLOSE_TABS, "Auto-close inactive tabs",
                    BonePinStore.autoCloseSummary(BonePinStore.getAutoCloseDays(page.getPreferenceManager().getContext())),
                    (a, row) -> showAutoCloseSheet(a, row));
        }
        if (APPEARANCE.equals(name)) {
            changed |= addActionPref(page, ACCENT_COLOR, "Accent color",
                    BoneTheme.accent(page.getPreferenceManager().getContext()).label(),
                    (a, row) -> showAccentPickerSheet(a, row));
        }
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

    private static boolean addActionPref(
            PreferenceFragmentCompat page, String key, String title, String summary,
            java.util.function.BiConsumer<Activity, Preference> onClick) {
        if (page.findPreference(key) != null || page.getPreferenceScreen() == null) return false;
        Context ctx = page.getPreferenceManager().getContext();
        Preference row = new Preference(ctx);
        row.setKey(key);
        row.setTitle(title);
        row.setSummary(summary);
        row.setPersistent(false);
        row.setOrder(0);
        row.setOnPreferenceClickListener(p -> {
            Activity a = page.getActivity();
            if (a != null && !a.isFinishing() && !a.isDestroyed()) onClick.accept(a, row);
            return true;
        });
        page.getPreferenceScreen().addPreference(row);
        return true;
    }

    private static void showAccentPickerSheet(Activity a, Preference row) {
        BoneTheme t = BoneTheme.resolve(a, false);
        BoneTheme.Preset cur = BoneTheme.accent(a);
        LinearLayout body = makePickerBody(a, t, "Accent color");
        BoneSheetHost[] hostRef = new BoneSheetHost[1];

        for (int r = 0; r < 2; r++) {
            LinearLayout grid = BoneUiKit.row(a, Gravity.CENTER_VERTICAL);
            for (int c = 0; c < 4 && r * 4 + c < BoneTheme.PRESETS.length; c++) {
                BoneTheme.Preset preset = BoneTheme.PRESETS[r * 4 + c];
                boolean sel = preset.id().equals(cur.id());
                LinearLayout cell = BoneUiKit.col(a);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setPadding(t.dp(4), t.dp(10), t.dp(4), t.dp(10));
                cell.setBackground(BoneUiKit.ripple(Color.TRANSPARENT, 0, 0, t.dp(16), t.ripple));
                cell.setClickable(true);
                cell.setOnClickListener(v -> {
                    BoneUiKit.hapticTick(v);
                    BoneTheme.setAccent(a, preset.id());
                    row.setSummary(preset.label());
                    if (hostRef[0] != null) hostRef[0].dismissAnimated(null);
                });

                FrameLayout sw = new FrameLayout(a);
                int fill = preset.isGlass() ? (t.dark ? 0xFF24242E : 0xFFE5E5EE) : preset.color();
                sw.setBackground(BoneUiKit.oval(fill, sel ? t.ink : (preset.isGlass() ? t.handle : t.surfaceBorder),
                        t.dp(sel ? 2.5f : 1.25f)));
                if (sel) {
                    int checkInk = preset.isGlass() ? t.ink : Color.WHITE;
                    sw.addView(BoneUiKit.iconView(a, t, Glyph.CHECK, 18f, 2.2f, checkInk),
                            new FrameLayout.LayoutParams(t.dp(20), t.dp(20), Gravity.CENTER));
                }
                LinearLayout.LayoutParams swLp = BoneUiKit.lp(t.dp(44), t.dp(44));
                swLp.bottomMargin = t.dp(7);
                cell.addView(sw, swLp);
                TextView lbl = BoneUiKit.singleLine(a, preset.isGlass() ? "Glass" : preset.label(), 12f,
                        sel ? t.ink : t.subInk, sel ? BoneTheme.TYPE_MEDIUM_BOLD : BoneTheme.TYPE_MEDIUM);
                lbl.setGravity(Gravity.CENTER);
                cell.addView(lbl);
                grid.addView(cell, BoneUiKit.lpWeight(0, -2, 1f));
            }
            LinearLayout.LayoutParams rLp = BoneUiKit.lp(-1, -2);
            if (r == 0) rLp.bottomMargin = t.dp(6);
            body.addView(grid, rLp);
        }
        hostRef[0] = BoneSheetHost.showSimpleSheet(a, t, body);
    }

    private static void showAutoCloseSheet(Activity a, Preference row) {
        BoneTheme t = BoneTheme.resolve(a, false);
        int cur = BonePinStore.getAutoCloseDays(a);
        LinearLayout body = makePickerBody(a, t, "Auto-close inactive tabs");
        BoneSheetHost[] hostRef = new BoneSheetHost[1];
        LinearLayout group = BoneUiKit.groupedCard(a, t);

        for (int i = 0; i < BonePinStore.AUTO_CLOSE_CHOICES.length; i++) {
            int days = BonePinStore.AUTO_CLOSE_CHOICES[i];
            boolean sel = days == cur;
            LinearLayout item = BoneUiKit.row(a, Gravity.CENTER_VERTICAL);
            item.setMinimumHeight(t.dp(52));
            item.setPaddingRelative(t.dp(16), t.dp(12), t.dp(16), t.dp(12));
            item.setBackground(BoneUiKit.rippleRow(t.ripple));
            item.setClickable(true);
            item.setFocusable(true);
            item.setOnClickListener(v -> {
                BoneUiKit.hapticTick(v);
                BonePinStore.setAutoCloseDays(a, days);
                row.setSummary(BonePinStore.autoCloseSummary(days));
                if (hostRef[0] != null) hostRef[0].dismissAnimated(null);
            });
            item.addView(BoneUiKit.text(a, BonePinStore.autoCloseShortLabel(days), 15f, t.ink,
                    sel ? BoneTheme.TYPE_MEDIUM_BOLD : BoneTheme.TYPE_MEDIUM), BoneUiKit.lpWeight(0, -2, 1f));
            if (sel) {
                LinearLayout.LayoutParams ckLp = BoneUiKit.lp(t.dp(20), t.dp(20));
                ckLp.setMarginStart(t.dp(12));
                item.addView(BoneUiKit.iconView(a, t, Glyph.CHECK, 20f, 2.1f, BoneTheme.accentHighlight(a, t.dark, false)), ckLp);
            }
            group.addView(item, BoneUiKit.lp(-1, -2));
            if (i < BonePinStore.AUTO_CLOSE_CHOICES.length - 1) group.addView(BoneUiKit.divider(a, t, t.dp(16)));
        }
        body.addView(group, BoneUiKit.lp(-1, -2));
        hostRef[0] = BoneSheetHost.showSimpleSheet(a, t, body);
    }

    private static LinearLayout makePickerBody(Activity a, BoneTheme t, String titleText) {
        LinearLayout body = BoneUiKit.col(a);
        TextView title = BoneUiKit.text(a, titleText, 16.5f, t.ink, BoneTheme.TYPE_MEDIUM_BOLD);
        LinearLayout.LayoutParams lp = BoneUiKit.lp(-1, -2);
        lp.bottomMargin = t.dp(14);
        body.addView(title, lp);
        return body;
    }

    public static void pruneIndex(SettingsIndexData index) {
        for (var e : HIDDEN.entrySet()) for (String k : e.getValue()) index.removeEntryForKey(e.getKey(), k);
        index.addEntryForKey(PRIVACY, SEARCH_SUGGESTIONS, R.string.improve_search_suggestions_title, R.string.improve_search_suggestions_summary);
        index.addEntryForKey(TABS, AUTO_CLOSE_TABS, "Auto-close inactive tabs", "Close stale unpinned tabs after 30, 60, or 90 days");
        index.addEntryForKey(APPEARANCE, ACCENT_COLOR, "Accent color", "Glass default or custom tint for Bone buttons and highlights");
    }

    /** Native in-card Settings page mounted directly inside Control Center (same height & back slide). */
    public static BoneSheetHost.Page createPage(
            ChromeActivity ca, @Nullable Profile profile, Runnable onBack,
            Consumer<@Nullable Runnable> dismissHost) {
        return new SettingsPage(ca, profile, onBack, dismissHost);
    }

    private static final class SettingsPage implements BoneSheetHost.Page {
        private final ChromeActivity mActivity;
        private final @Nullable Profile mProfile;
        private final BoneTheme mTheme;
        private final Consumer<@Nullable Runnable> mDismissHost;
        private final LinearLayout mRoot, mContent;
        private final ScrollView mScroll;
        private final List<Runnable> mAccentRefreshers = new ArrayList<>();
        private @Nullable BoneMenu mActiveMenu;

        SettingsPage(
                ChromeActivity ca, @Nullable Profile profile, Runnable onBack,
                Consumer<@Nullable Runnable> dismissHost) {
            mActivity = ca;
            mProfile = profile;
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
            addSectionLabel("APPEARANCE");
            LinearLayout appCard = BoneUiKit.groupedCard(mActivity, t);
            appCard.addView(buildThemeSection(), BoneUiKit.lp(-1, -2));
            appCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
            appCard.addView(buildAccentSection(), BoneUiKit.lp(-1, -2));
            mContent.addView(appCard, cardLp());

            // --- SEARCH & TABS ---
            addSectionLabel("SEARCH & TABS");
            LinearLayout searchCard = BoneUiKit.groupedCard(mActivity, t);
            boolean hasItem = false;
            if (regProfile != null) {
                searchCard.addView(buildSearchEngineRow(regProfile), BoneUiKit.lp(-1, -2));
                hasItem = true;
            }
            if (prefs != null) {
                if (hasItem) searchCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
                searchCard.addView(buildSwitchRow(
                        "Search suggestions", "Show query suggestions as you type",
                        prefs.getBoolean(Pref.SEARCH_SUGGEST_ENABLED),
                        !prefs.isManagedPreference(Pref.SEARCH_SUGGEST_ENABLED),
                        v -> prefs.setBoolean(Pref.SEARCH_SUGGEST_ENABLED, v)), BoneUiKit.lp(-1, -2));
                hasItem = true;
            }
            if (hasItem) searchCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
            searchCard.addView(buildAutoCloseSection(), BoneUiKit.lp(-1, -2));
            mContent.addView(searchCard, cardLp());

            // --- PRIVACY & BROWSER ---
            addSectionLabel("PRIVACY & BROWSER");
            LinearLayout privCard = BoneUiKit.groupedCard(mActivity, t);
            boolean pItem = false;
            if (prefs != null) {
                privCard.addView(buildSwitchRow(
                        "Do Not Track", "Send a Do Not Track request with browsing traffic",
                        prefs.getBoolean(Pref.ENABLE_DO_NOT_TRACK),
                        !prefs.isManagedPreference(Pref.ENABLE_DO_NOT_TRACK),
                        v -> prefs.setBoolean(Pref.ENABLE_DO_NOT_TRACK, v)), BoneUiKit.lp(-1, -2));
                pItem = true;
            }
            if (pItem) privCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
            privCard.addView(buildNavRow("Default browser", "Choose Bone in system defaults", () -> {
                try {
                    mActivity.startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
                } catch (RuntimeException ignored) {}
            }), BoneUiKit.lp(-1, -2));
            privCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
            privCard.addView(buildNavRow("Clear browsing data", "History, cookies, and cached files",
                    () -> openChromiumSettings(SettingsFragment.CLEAR_BROWSING_DATA)), BoneUiKit.lp(-1, -2));
            mContent.addView(privCard, cardLp());

            // --- ADVANCED ---
            addSectionLabel("ADVANCED");
            LinearLayout advCard = BoneUiKit.groupedCard(mActivity, t);
            advCard.addView(buildNavRow("Site settings", "Permissions, cookies, and JavaScript",
                    () -> openChromiumSettings(SettingsFragment.SITE)), BoneUiKit.lp(-1, -2));
            advCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
            advCard.addView(buildNavRow("Passwords & autofill", "Saved logins, payment methods, addresses",
                    () -> openChromiumSettings(SettingsFragment.AUTOFILL_AND_PASSWORDS)), BoneUiKit.lp(-1, -2));
            advCard.addView(BoneUiKit.divider(mActivity, t, t.dp(16)));
            advCard.addView(buildNavRow("All browser settings", "Accessibility, languages, downloads, about",
                    () -> openChromiumSettings(SettingsFragment.MAIN)), BoneUiKit.lp(-1, -2));
            mContent.addView(advCard, cardLp());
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

            box.addView(buildSegmentedRow(names, curIdx, idx -> {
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
            box.addView(buildSegmentedRow(labels, curIdx, idx ->
                    BonePinStore.setAutoCloseDays(mActivity, BonePinStore.AUTO_CLOSE_CHOICES[idx])),
                    BoneUiKit.lp(-1, t.dp(38)));
            return box;
        }

        private LinearLayout buildSegmentedRow(String[] labels, int initialIdx, java.util.function.IntConsumer onPick) {
            BoneTheme t = mTheme;
            LinearLayout track = BoneUiKit.row(mActivity, Gravity.CENTER_VERTICAL);
            track.setBackground(BoneUiKit.roundedRect(t.surfaceBg, t.surfaceBorder, t.hairlinePx(), t.dp(12)));
            int p = t.dp(3);
            track.setPadding(p, p, p, p);

            TextView[] btns = new TextView[labels.length];
            int[] selected = {initialIdx};

            Runnable sync = () -> {
                int fill = BoneTheme.buttonFill(mActivity, t.dark, t.incognito);
                int stroke = BoneTheme.buttonStroke(mActivity, t.dark, t.incognito);
                int selInk = BoneTheme.iconOnButton(mActivity, t.dark, t.incognito);
                for (int i = 0; i < btns.length; i++) {
                    boolean sel = i == selected[0];
                    btns[i].setBackground(sel ? BoneUiKit.roundedRect(fill, stroke, t.hairlinePx(), t.dp(9)) : null);
                    btns[i].setTextColor(sel ? selInk : t.subInk);
                    btns[i].setTypeface(sel ? BoneTheme.TYPE_MEDIUM_BOLD : BoneTheme.TYPE_MEDIUM);
                }
            };
            mAccentRefreshers.add(sync);

            for (int i = 0; i < labels.length; i++) {
                int idx = i;
                TextView b = BoneUiKit.singleLine(mActivity, labels[i], 13f, t.subInk, BoneTheme.TYPE_MEDIUM);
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

        private LinearLayout buildSwitchRow(
                String title, String summary, boolean initial, boolean enabled, Consumer<Boolean> onToggle) {
            BoneTheme t = mTheme;
            LinearLayout row = BoneUiKit.row(mActivity, Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(t.dp(56));
            row.setPaddingRelative(t.dp(16), t.dp(10), t.dp(16), t.dp(10));
            row.setBackground(BoneUiKit.rippleRow(t.ripple));
            row.setEnabled(enabled);
            row.setAlpha(enabled ? 1f : 0.45f);

            LinearLayout col = BoneUiKit.col(mActivity);
            col.addView(BoneUiKit.singleLine(mActivity, title, 15f, t.ink, BoneTheme.TYPE_MEDIUM));
            TextView sub = BoneUiKit.text(mActivity, summary, 12.5f, t.subInk, BoneTheme.TYPE_REGULAR);
            col.addView(sub);
            LinearLayout.LayoutParams cLp = BoneUiKit.lpWeight(0, -2, 1f);
            cLp.setMarginEnd(t.dp(12));
            row.addView(col, cLp);

            // Clean Bone pill switch (44x26dp track + 20dp sliding knob).
            int tw = t.dp(44), th = t.dp(26), knobSz = t.dp(20), inset = t.dp(3);
            FrameLayout sw = new FrameLayout(mActivity);
            View knob = new View(mActivity);
            sw.addView(knob, new FrameLayout.LayoutParams(knobSz, knobSz, Gravity.CENTER_VERTICAL | Gravity.START));
            row.addView(sw, BoneUiKit.lp(tw, th));

            boolean[] checked = {initial};
            Runnable sync = () -> {
                boolean on = checked[0];
                int onBg = BoneTheme.accentHighlight(mActivity, t.dark, t.incognito);
                sw.setBackground(BoneUiKit.roundedRect(
                        on ? onBg : t.surfaceBg, on ? 0 : t.surfaceBorder, t.hairlinePx(), 999f * t.dp));
                int knobColor = on && onBg == 0xFFF4F4F8 ? 0xFF141418 : Color.WHITE;
                knob.setBackground(BoneUiKit.oval(knobColor, on ? 0 : t.surfaceBorder, on ? 0 : t.hairlinePx()));
                knob.setTranslationX(on ? (tw - knobSz - inset) : inset);
            };
            mAccentRefreshers.add(sync);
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

        private void openChromiumSettings(@SettingsFragment int fragment) {
            mDismissHost.accept(() -> SettingsNavigationFactory.createSettingsNavigation().startSettings(mActivity, fragment));
        }

        private void addSectionLabel(String text) {
            TextView tv = BoneUiKit.singleLine(mActivity, text, 11.5f, mTheme.subInk, BoneTheme.TYPE_MEDIUM_BOLD);
            tv.setLetterSpacing(0.06f);
            LinearLayout.LayoutParams lp = BoneUiKit.lp(-1, -2);
            lp.topMargin = mContent.getChildCount() == 0 ? mTheme.dp(4) : mTheme.dp(14);
            lp.bottomMargin = mTheme.dp(6);
            lp.setMarginStart(mTheme.dp(4));
            mContent.addView(tv, lp);
        }

        private LinearLayout.LayoutParams cardLp() {
            return BoneUiKit.lp(-1, -2);
        }

        private static String versionLabel(Context ctx) {
            try {
                PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
                if (pi != null && !TextUtils.isEmpty(pi.versionName)) return "Bone " + pi.versionName;
            } catch (Exception ignored) {}
            return "Bone";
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
}
