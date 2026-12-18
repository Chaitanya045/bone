// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.widget.SwitchCompat;
import androidx.appcompat.widget.Toolbar;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.recyclerview.widget.RecyclerView;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.R;
import org.chromium.chrome.browser.preferences.Pref;
import org.chromium.chrome.browser.settings.ChromeBaseSettingsFragment;
import org.chromium.components.browser_ui.settings.ChromeSwitchPreference;
import org.chromium.components.browser_ui.settings.search.SettingsIndexData;
import org.chromium.components.prefs.PrefService;
import org.chromium.components.user_prefs.UserPrefs;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Bone Settings curation & visual harmonization:
 *
 * <ul>
 *   <li>Hides Chrome/Google-only rows via {@link #pruner()}, {@link #pruneIndex}, and
 *       {@link #hidesHelp()}.
 *   <li>Harmonizes Chromium's SettingsActivity canvas, AppBar, containment cards, icons, and
 *       switches to match Bone's calm monochrome obsidian/alabaster visual language (no clashing
 *       Material You lavender surfaces).
 *   <li>Replaces stock {@code AlertDialog} pickers with native Bone bottom sheets (including a live
 *       visual swatch grid for Accent color).
 * </ul>
 */
@NullMarked
public final class BoneSettings {
    private BoneSettings() {}

    private static final String MAIN = "org.chromium.chrome.browser.settings.MainSettings";
    private static final String PRIVACY =
            "org.chromium.chrome.browser.privacy.settings.PrivacySettings";
    private static final String TABS =
            "org.chromium.chrome.browser.tasks.tab_management.TabsSettings";
    private static final String APPEARANCE =
            "org.chromium.chrome.browser.appearance.settings.AppearanceSettingsFragment";

    private static final WeakHashMap<RecyclerView, Boolean> sStyledLists = new WeakHashMap<>();

    /** Fragment class name to the preference keys Bone hides on it. */
    private static final Map<String, String[]> HIDDEN =
            Map.ofEntries(
                    Map.entry(
                            MAIN,
                            new String[] {
                                "account_and_google_services_section",
                                "sign_in",
                                "google_services",
                                "address_bar",
                                "safety_hub",
                            }),
                    Map.entry(
                            PRIVACY,
                            new String[] {
                                "privacy_guide",
                                "safe_browsing",
                                "password_leak_detection",
                                "javascript_optimizer",
                                "sync_and_services_link",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.about_settings.LegalInformationSettings",
                            new String[] {
                                "google_terms_of_service",
                                "chrome_additional_terms_of_service",
                                "privacy_policy",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.autofill.settings"
                                    + ".AutofillAndPasswordsFragment",
                            new String[] {
                                "autofill_and_passwords_gpm",
                                "autofill_and_passwords_identity_docs",
                                "autofill_and_passwords_travel",
                                "autofill_and_passwords_shopping",
                                "autofill_and_passwords_personal_context",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.autofill.settings"
                                    + ".AutofillPaymentMethodsFragment",
                            new String[] {
                                "card_benefits",
                                "payment_apps",
                                "loyalty_cards",
                                "wallet_reminder_notice",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.autofill.settings"
                                    + ".AutofillProfilesFragment",
                            new String[] {
                                "autofill_email_verification_section",
                                "autofill_email_verification_enabled",
                                "autofill_email_verification_info",
                                "autofill_email_verification_empty",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.autofill.settings.options"
                                    + ".AutofillOptionsFragment",
                            new String[] {
                                "autofill_ai_category",
                                "autofill_ai_switch",
                                "autofill_ai_authentication_switch",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.tasks.tab_management.TabsSettings",
                            new String[] {
                                "auto_open_synced_tab_groups_switch",
                                "archive_settings_entrypoint",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.appearance.settings"
                                    + ".AppearanceSettingsFragment",
                            new String[] {
                                "toolbar_shortcut",
                                "address_bar",
                                "bottom_bar_switch",
                                "glic_bottom_bar_button_switch",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.language.settings.LanguageSettings",
                            new String[] {
                                "translation_settings_section",
                                "translate_switch",
                                "translation_advanced_settings_section",
                                "translate_settings_target_language",
                                "translate_settings_always_languages",
                                "translate_settings_never_languages",
                            }));

    private static final String SEARCH_EMPTY =
            "org.chromium.chrome.browser.settings.search.EmptyFragment";
    private static final String SEARCH_SUGGESTIONS = "bone_search_suggestions";
    private static final String AUTO_CLOSE_TABS = "bone_auto_close_inactive_tabs";
    private static final String ACCENT_COLOR = "bone_accent_color";

    public static boolean hidesHelp() {
        return true;
    }

    /** For SettingsActivity's fragment manager, registered recursively. */
    public static FragmentManager.FragmentLifecycleCallbacks pruner() {
        return new FragmentManager.FragmentLifecycleCallbacks() {
            @Override
            public void onFragmentViewCreated(
                    FragmentManager fm, Fragment f, View v, @Nullable Bundle savedInstanceState) {
                prune(f);
                styleFragment(f);
            }

            @Override
            public void onFragmentStarted(FragmentManager fm, Fragment f) {
                prune(f);
                styleFragment(f);
            }

            @Override
            public void onFragmentResumed(FragmentManager fm, Fragment f) {
                prune(f);
                styleFragment(f);
            }
        };
    }

    // ---------------------------------------------------------------------------------------
    // Bone visual harmonization for SettingsActivity & Preference lists.

    private static boolean isDarkMode(Context context) {
        return (context.getResources().getConfiguration().uiMode
                        & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private static int canvasColor(boolean dark) {
        return dark ? 0xFF0D0D11 : 0xFFF2F2F6;
    }

    private static int cardColor(boolean dark) {
        return dark ? 0xFF17171E : 0xFFFFFFFF;
    }

    private static int inkColor(boolean dark) {
        return dark ? 0xFFF4F4F7 : 0xFF141418;
    }

    private static int mutedColor(boolean dark) {
        return dark ? 0x90F4F4F7 : 0x7A141418;
    }

    private static int categoryColor(boolean dark) {
        return dark ? 0x85F4F4F7 : 0x6E141418;
    }

    private static void styleFragment(Fragment fragment) {
        Activity activity = fragment.getActivity();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        boolean dark = isDarkMode(activity);
        int canvas = canvasColor(dark);
        int ink = inkColor(dark);

        Window window = activity.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(canvas));
            window.setStatusBarColor(canvas);
            window.setNavigationBarColor(canvas);
            WindowInsetsController ctrl = window.getInsetsController();
            if (ctrl != null) {
                int lightBits =
                        dark
                                ? 0
                                : (WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
                ctrl.setSystemBarsAppearance(
                        lightBits,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        }

        View root = activity.findViewById(R.id.settings_activity);
        if (root != null) root.setBackgroundColor(canvas);
        View content = activity.findViewById(R.id.settings_content);
        if (content != null) content.setBackgroundColor(canvas);

        View appBar = activity.findViewById(R.id.app_bar_layout);
        if (appBar != null) {
            appBar.setBackgroundColor(canvas);
            appBar.setElevation(0f);
            appBar.setStateListAnimator(null);
        }

        View tbView = activity.findViewById(R.id.action_bar);
        if (tbView instanceof Toolbar toolbar) {
            toolbar.setBackgroundColor(canvas);
            toolbar.setTitleTextColor(ink);
            Drawable navIcon = toolbar.getNavigationIcon();
            if (navIcon != null) navIcon.setTint(ink);
            Drawable overflow = toolbar.getOverflowIcon();
            if (overflow != null) overflow.setTint(ink);
            Menu menu = toolbar.getMenu();
            if (menu != null) {
                for (int i = 0; i < menu.size(); i++) {
                    MenuItem item = menu.getItem(i);
                    Drawable ic = item.getIcon();
                    if (ic != null) ic.setTint(ink);
                }
            }
        }

        View fragView = fragment.getView();
        if (fragView != null) fragView.setBackgroundColor(canvas);

        if (!(fragment instanceof PreferenceFragmentCompat page)) return;
        page.setDivider(null);
        page.setDividerHeight(0);
        RecyclerView list = page.getListView();
        if (list == null) return;
        list.setBackgroundColor(canvas);
        list.setItemAnimator(null);

        if (sStyledLists.put(list, Boolean.TRUE) == null) {
            list.addOnChildAttachStateChangeListener(
                    new RecyclerView.OnChildAttachStateChangeListener() {
                        @Override
                        public void onChildViewAttachedToWindow(View child) {
                            if (HIDDEN.containsKey(fragment.getClass().getName())) {
                                prune(fragment);
                            }
                            styleRowView(child, dark);
                            // Re-run after SettingsContainmentHelper's layout pass finishes
                            // painting rounded containment cards.
                            child.post(() -> styleRowView(child, dark));
                        }

                        @Override
                        public void onChildViewDetachedFromWindow(View child) {}
                    });
        }
        list.post(
                () -> {
                    for (int i = 0; i < list.getChildCount(); i++) {
                        styleRowView(list.getChildAt(i), dark);
                    }
                });
    }

    private static void styleRowView(View row, boolean dark) {
        Context ctx = row.getContext();
        int card = cardColor(dark);
        int ink = inkColor(dark);
        int muted = mutedColor(dark);
        int cat = categoryColor(dark);
        int ripple = dark ? 0x1EFFFFFF : 0x14000000;

        // Re-tint Chromium's rounded containment RippleDrawable card surface cleanly to Bone's
        // neutral obsidian / pure white card color while preserving its grouped corner radii.
        Drawable bg = row.getBackground();
        if (bg instanceof RippleDrawable rd) {
            rd.setColor(ColorStateList.valueOf(ripple));
            if (rd.getNumberOfLayers() > 0) {
                recolorDrawableSurface(rd.getDrawable(0), card);
            }
        } else if (bg instanceof GradientDrawable gd) {
            gd.setColor(card);
        }

        TextView title = row.findViewById(android.R.id.title);
        TextView summary = row.findViewById(android.R.id.summary);
        boolean isCategory = !row.isClickable() && !row.isFocusable() && summary == null;
        if (title != null) {
            title.setTextColor(isCategory ? cat : ink);
            if (isCategory) {
                title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                title.setLetterSpacing(0.03f);
            }
        }
        if (summary != null) {
            summary.setTextColor(muted);
        }

        ImageView icon = row.findViewById(android.R.id.icon);
        if (icon != null && icon.getDrawable() != null) {
            Drawable d = icon.getDrawable();
            if (!(d instanceof SwatchDrawable)) {
                d.mutate().setTint(dark ? 0xCCF4F4F7 : 0xCC141418);
            }
        }

        restyleControlsRecursive(row, ctx, dark);
    }

    private static void recolorDrawableSurface(@Nullable Drawable d, int color) {
        if (d instanceof GradientDrawable gd) {
            gd.mutate();
            gd.setColor(color);
        } else if (d instanceof LayerDrawable ld) {
            for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                recolorDrawableSurface(ld.getDrawable(i), color);
            }
        }
    }

    private static void restyleControlsRecursive(View view, Context ctx, boolean dark) {
        if (view instanceof SwitchCompat sw) {
            int active =
                    BoneAccent.isGlass(ctx)
                            ? (dark ? 0xFFE4E4EC : 0xFF18181F)
                            : BoneAccent.highlight(ctx, dark, false);
            int offTrack = dark ? 0xFF32323D : 0xFFD4D4DC;
            int onThumb =
                    BoneAccent.isGlass(ctx) ? (dark ? 0xFF141418 : Color.WHITE) : Color.WHITE;
            int offThumb = dark ? 0xFFB8B8C4 : Color.WHITE;
            int[][] states =
                    new int[][] {
                        new int[] {android.R.attr.state_checked}, new int[] {}
                    };
            sw.setTrackTintList(new ColorStateList(states, new int[] {active, offTrack}));
            sw.setThumbTintList(new ColorStateList(states, new int[] {onThumb, offThumb}));
            return;
        }
        if (view instanceof CompoundButton cb) {
            int active =
                    BoneAccent.isGlass(ctx)
                            ? (dark ? 0xFFF4F4F7 : 0xFF141418)
                            : BoneAccent.highlight(ctx, dark, false);
            int off = dark ? 0x66F4F4F7 : 0x55141418;
            int[][] states =
                    new int[][] {
                        new int[] {android.R.attr.state_checked}, new int[] {}
                    };
            cb.setButtonTintList(new ColorStateList(states, new int[] {active, off}));
            return;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                restyleControlsRecursive(group.getChildAt(i), ctx, dark);
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Preference pruning & Bone custom rows.

    private static void prune(Fragment fragment) {
        String name = fragment.getClass().getName();
        if (SEARCH_EMPTY.equals(name)) {
            View view = fragment.getView();
            View link = view == null ? null : view.findViewById(R.id.empty_state_text_description);
            if (link != null) link.setVisibility(View.GONE);
            return;
        }
        if (!(fragment instanceof PreferenceFragmentCompat page)) return;
        String[] keys = HIDDEN.get(name);
        if (keys != null) {
            for (String key : keys) {
                Preference preference = page.findPreference(key);
                if (preference != null && preference.isVisible()) preference.setVisible(false);
            }
        }
        if (PRIVACY.equals(name) && fragment instanceof ChromeBaseSettingsFragment settings) {
            addSearchSuggestions(settings);
        }
        if (TABS.equals(name)) {
            addAutoCloseTabs(page);
        }
        if (APPEARANCE.equals(name)) {
            addAccentColor(page);
        }
    }

    private static void addSearchSuggestions(ChromeBaseSettingsFragment page) {
        if (page.findPreference(SEARCH_SUGGESTIONS) != null) return;
        Preference anchor = page.findPreference("do_not_track");
        PreferenceGroup group = anchor == null ? null : anchor.getParent();
        if (group == null) group = page.getPreferenceScreen();
        if (group == null) return;
        Context context = page.getPreferenceManager().getContext();
        PrefService prefs = UserPrefs.get(page.getProfile());
        ChromeSwitchPreference toggle = new ChromeSwitchPreference(context);
        toggle.setKey(SEARCH_SUGGESTIONS);
        toggle.setTitle(R.string.improve_search_suggestions_title);
        toggle.setSummary(R.string.improve_search_suggestions_summary);
        toggle.setPersistent(false);
        toggle.setChecked(prefs.getBoolean(Pref.SEARCH_SUGGEST_ENABLED));
        toggle.setEnabled(!prefs.isManagedPreference(Pref.SEARCH_SUGGEST_ENABLED));
        if (anchor != null) toggle.setOrder(anchor.getOrder());
        toggle.setOnPreferenceChangeListener(
                (preference, value) -> {
                    prefs.setBoolean(Pref.SEARCH_SUGGEST_ENABLED, (Boolean) value);
                    return true;
                });
        group.addPreference(toggle);
    }

    private static void addAutoCloseTabs(PreferenceFragmentCompat page) {
        if (page.findPreference(AUTO_CLOSE_TABS) != null) return;
        PreferenceGroup group = page.getPreferenceScreen();
        if (group == null) return;
        Context context = page.getPreferenceManager().getContext();
        Preference row = new Preference(context);
        row.setKey(AUTO_CLOSE_TABS);
        row.setTitle("Auto-close inactive tabs");
        row.setSummary(BonePinStore.autoCloseSummary(BonePinStore.getAutoCloseDays(context)));
        row.setPersistent(false);
        row.setOrder(0);
        row.setOnPreferenceClickListener(
                pref -> {
                    Activity activity = page.getActivity();
                    if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
                        showAutoCloseSheet(activity, row);
                    }
                    return true;
                });
        group.addPreference(row);
    }

    private static void addAccentColor(PreferenceFragmentCompat page) {
        if (page.findPreference(ACCENT_COLOR) != null) return;
        PreferenceGroup group = page.getPreferenceScreen();
        if (group == null) return;
        Context context = page.getPreferenceManager().getContext();
        float dp = context.getResources().getDisplayMetrics().density;
        BoneAccent.Preset cur = BoneAccent.current(context);
        Preference row = new Preference(context);
        row.setKey(ACCENT_COLOR);
        row.setTitle("Accent color");
        row.setSummary(cur.label);
        row.setIcon(new SwatchDrawable(dp, cur, isDarkMode(context), false));
        row.setPersistent(false);
        row.setOrder(0);
        row.setOnPreferenceClickListener(
                pref -> {
                    Activity activity = page.getActivity();
                    if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
                        showAccentPickerSheet(activity, page, row);
                    }
                    return true;
                });
        group.addPreference(row);
    }

    // ---------------------------------------------------------------------------------------
    // Native Bone bottom-sheet pickers (Accent Swatch Grid & Auto-close Policy).

    private static void showAccentPickerSheet(
            Activity activity, PreferenceFragmentCompat page, Preference row) {
        boolean dark = isDarkMode(activity);
        float dp = activity.getResources().getDisplayMetrics().density;
        BoneAccent.Preset current = BoneAccent.current(activity);
        BoneAccent.Preset[] presets = BoneAccent.PRESETS;

        int sheetBg = dark ? 0xFF16161C : 0xFFF7F7FA;
        int rim = dark ? 0x1FFFFFFF : 0x14000000;
        int ink = inkColor(dark);
        int muted = mutedColor(dark);
        int ripple = dark ? 0x22FFFFFF : 0x16000000;

        Dialog dialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);
        LinearLayout content = buildSheetContainer(activity, dialog, sheetBg, rim, dark, "Accent color");

        // 2 rows x 4 columns circular visual swatch grid.
        for (int r = 0; r < 2; r++) {
            LinearLayout gridRow = new LinearLayout(activity);
            gridRow.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 4; c++) {
                int idx = r * 4 + c;
                if (idx >= presets.length) break;
                BoneAccent.Preset preset = presets[idx];
                boolean selected = preset.id.equals(current.id);

                LinearLayout cell = new LinearLayout(activity);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setPadding(Math.round(4 * dp), Math.round(10 * dp), Math.round(4 * dp), Math.round(10 * dp));
                GradientDrawable mask = new GradientDrawable();
                mask.setCornerRadius(16 * dp);
                mask.setColor(Color.WHITE);
                cell.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), null, mask));
                cell.setClickable(true);
                cell.setOnClickListener(
                        v -> {
                            BoneHaptics.tick(v);
                            BoneAccent.set(activity, preset.id);
                            row.setSummary(preset.label);
                            row.setIcon(new SwatchDrawable(dp, preset, dark, false));
                            styleFragment(page);
                            dialog.dismiss();
                        });

                ImageView swatch = new ImageView(activity);
                swatch.setImageDrawable(new SwatchDrawable(dp, preset, dark, selected));
                LinearLayout.LayoutParams swLp =
                        new LinearLayout.LayoutParams(Math.round(46 * dp), Math.round(46 * dp));
                swLp.bottomMargin = Math.round(7 * dp);
                cell.addView(swatch, swLp);

                TextView lbl = new TextView(activity);
                lbl.setText(preset.isGlass ? "Glass" : preset.label);
                lbl.setTextColor(selected ? ink : muted);
                lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                lbl.setTypeface(
                        Typeface.create(
                                "sans-serif-medium", selected ? Typeface.BOLD : Typeface.NORMAL));
                lbl.setSingleLine(true);
                lbl.setEllipsize(TextUtils.TruncateAt.END);
                lbl.setGravity(Gravity.CENTER);
                cell.addView(lbl);

                gridRow.addView(cell, new LinearLayout.LayoutParams(0, -2, 1f));
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (r == 0) rowLp.bottomMargin = Math.round(6 * dp);
            content.addView(gridRow, rowLp);
        }

        dialog.show();
    }

    private static void showAutoCloseSheet(Activity activity, Preference row) {
        boolean dark = isDarkMode(activity);
        float dp = activity.getResources().getDisplayMetrics().density;
        int current = BonePinStore.getAutoCloseDays(activity);
        int[] choices = BonePinStore.AUTO_CLOSE_CHOICES;

        int sheetBg = dark ? 0xFF16161C : 0xFFF7F7FA;
        int card = cardColor(dark);
        int rim = dark ? 0x1FFFFFFF : 0x14000000;
        int ink = inkColor(dark);
        int divider = dark ? 0x14FFFFFF : 0x12000000;
        int ripple = dark ? 0x22FFFFFF : 0x16000000;

        Dialog dialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);
        LinearLayout content =
                buildSheetContainer(activity, dialog, sheetBg, rim, dark, "Auto-close inactive tabs");

        LinearLayout group = new LinearLayout(activity);
        group.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable groupBg = new GradientDrawable();
        groupBg.setCornerRadius(18 * dp);
        groupBg.setColor(card);
        group.setBackground(groupBg);
        group.setClipToOutline(true);
        group.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 18 * dp);
                    }
                });

        for (int i = 0; i < choices.length; i++) {
            int days = choices[i];
            boolean selected = days == current;

            LinearLayout itemRow = new LinearLayout(activity);
            itemRow.setOrientation(LinearLayout.HORIZONTAL);
            itemRow.setGravity(Gravity.CENTER_VERTICAL);
            itemRow.setPadding(Math.round(16 * dp), 0, Math.round(16 * dp), 0);
            GradientDrawable mask = new GradientDrawable();
            mask.setColor(Color.WHITE);
            itemRow.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), null, mask));
            itemRow.setClickable(true);
            itemRow.setOnClickListener(
                    v -> {
                        BoneHaptics.tick(v);
                        BonePinStore.setAutoCloseDays(activity, days);
                        row.setSummary(BonePinStore.autoCloseSummary(days));
                        dialog.dismiss();
                    });

            TextView tv = new TextView(activity);
            tv.setText(BonePinStore.autoCloseShortLabel(days));
            tv.setTextColor(ink);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            tv.setTypeface(
                    Typeface.create(
                            "sans-serif-medium", selected ? Typeface.BOLD : Typeface.NORMAL));
            itemRow.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));

            if (selected) {
                ImageView check = new ImageView(activity);
                check.setImageDrawable(
                        new CheckDrawable(
                                dp,
                                BoneAccent.isGlass(activity)
                                        ? ink
                                        : BoneAccent.highlight(activity, dark, false)));
                itemRow.addView(
                        check,
                        new LinearLayout.LayoutParams(Math.round(20 * dp), Math.round(20 * dp)));
            }

            group.addView(itemRow, new LinearLayout.LayoutParams(-1, Math.round(52 * dp)));
            if (i < choices.length - 1) {
                View div = new View(activity);
                div.setBackgroundColor(divider);
                LinearLayout.LayoutParams divLp =
                        new LinearLayout.LayoutParams(-1, Math.max(1, Math.round(0.75f * dp)));
                divLp.setMarginStart(Math.round(16 * dp));
                group.addView(div, divLp);
            }
        }
        content.addView(group, new LinearLayout.LayoutParams(-1, -2));

        dialog.show();
    }

    private static LinearLayout buildSheetContainer(
            Activity activity,
            Dialog dialog,
            int sheetBg,
            int rim,
            boolean dark,
            String titleText) {
        float dp = activity.getResources().getDisplayMetrics().density;
        FrameLayout root = new FrameLayout(activity);
        View scrim = new View(activity);
        scrim.setBackgroundColor(dark ? 0x7A000000 : 0x52000000);
        scrim.setOnClickListener(v -> dialog.dismiss());
        root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true);
        float r = 28f * dp;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadii(new float[] {r, r, r, r, 0f, 0f, 0f, 0f});
        bg.setColor(sheetBg);
        bg.setStroke(Math.max(1, Math.round(0.75f * dp)), rim);
        sheet.setBackground(bg);
        sheet.setPadding(
                Math.round(18 * dp), Math.round(10 * dp), Math.round(18 * dp), Math.round(24 * dp));

        View handle = new View(activity);
        GradientDrawable hbg = new GradientDrawable();
        hbg.setCornerRadius(2 * dp);
        hbg.setColor(dark ? 0x38FFFFFF : 0x2E000000);
        handle.setBackground(hbg);
        LinearLayout.LayoutParams hlp =
                new LinearLayout.LayoutParams(Math.round(36 * dp), Math.round(4 * dp));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = Math.round(14 * dp);
        sheet.addView(handle, hlp);

        TextView title = new TextView(activity);
        title.setText(titleText);
        title.setTextColor(inkColor(dark));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.bottomMargin = Math.round(14 * dp);
        sheet.addView(title, tlp);

        FrameLayout.LayoutParams slp =
                new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        root.addView(sheet, slp);
        root.setOnApplyWindowInsetsListener(
                (v, insets) -> {
                    int navB = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                    sheet.setPadding(
                            Math.round(18 * dp),
                            Math.round(10 * dp),
                            Math.round(18 * dp),
                            Math.round(22 * dp) + navB);
                    return insets;
                });

        dialog.setContentView(root);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.setDecorFitsSystemWindows(false);
            w.setNavigationBarContrastEnforced(false);
            WindowManager.LayoutParams attrs = w.getAttributes();
            attrs.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            w.setAttributes(attrs);
            WindowInsetsController ctrl = w.getInsetsController();
            if (ctrl != null) {
                int lightNav = dark ? 0 : WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(
                        lightNav,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        }
        return sheet;
    }

    private static final class SwatchDrawable extends Drawable {
        private final float mDp;
        private final BoneAccent.Preset mPreset;
        private final boolean mDark;
        private final boolean mSelected;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();

        SwatchDrawable(float dp, BoneAccent.Preset preset, boolean dark, boolean selected) {
            mDp = dp;
            mPreset = preset;
            mDark = dark;
            mSelected = selected;
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round(24 * mDp);
        }

        @Override
        public int getIntrinsicHeight() {
            return Math.round(24 * mDp);
        }

        @Override
        public void draw(Canvas c) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            float r = Math.min(getBounds().width(), getBounds().height()) * 0.5f - 2.5f * mDp;
            if (r <= 1f) return;

            if (mSelected) {
                mPaint.setStyle(Paint.Style.STROKE);
                mPaint.setStrokeWidth(2.2f * mDp);
                mPaint.setColor(mDark ? 0xFFF4F4F7 : 0xFF141418);
                c.drawCircle(cx, cy, r + 1.4f * mDp, mPaint);
            }

            float innerR = mSelected ? r - 2.6f * mDp : r;
            mPaint.setStyle(Paint.Style.FILL);
            if (mPreset.isGlass) {
                // Clean monochrome split circle representing adaptive Glass mode.
                mPaint.setColor(mDark ? 0xFF282832 : 0xFFE6E6EE);
                c.drawCircle(cx, cy, innerR, mPaint);
                c.save();
                c.clipRect(cx, cy - innerR, cx + innerR, cy + innerR);
                mPaint.setColor(mDark ? 0xFFEAEAF2 : 0xFF1A1A22);
                c.drawCircle(cx, cy, innerR, mPaint);
                c.restore();
                mPaint.setStyle(Paint.Style.STROKE);
                mPaint.setStrokeWidth(1f * mDp);
                mPaint.setColor(mDark ? 0x44FFFFFF : 0x26000000);
                c.drawCircle(cx, cy, innerR, mPaint);
            } else {
                mPaint.setColor(mPreset.color);
                c.drawCircle(cx, cy, innerR, mPaint);
            }

            if (mSelected && innerR >= 10f * mDp) {
                mPaint.setStyle(Paint.Style.STROKE);
                mPaint.setStrokeCap(Paint.Cap.ROUND);
                mPaint.setStrokeJoin(Paint.Join.ROUND);
                mPaint.setStrokeWidth(2.1f * mDp);
                mPaint.setColor(mPreset.isGlass ? (mDark ? 0xFF141418 : Color.WHITE) : Color.WHITE);
                if (mPreset.isGlass) {
                    // Subtle center pill behind checkmark for crisp legibility on split circle.
                    mPaint.setStyle(Paint.Style.FILL);
                    mPaint.setColor(mDark ? 0xE6141418 : 0xE6FFFFFF);
                    c.drawCircle(cx, cy, 7.5f * mDp, mPaint);
                    mPaint.setStyle(Paint.Style.STROKE);
                    mPaint.setColor(mDark ? Color.WHITE : 0xFF141418);
                }
                mPath.rewind();
                mPath.moveTo(cx - 3.6f * mDp, cy + 0.2f * mDp);
                mPath.lineTo(cx - 0.8f * mDp, cy + 3.0f * mDp);
                mPath.lineTo(cx + 4.0f * mDp, cy - 2.6f * mDp);
                c.drawPath(mPath, mPaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(@Nullable ColorFilter filter) {}

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class CheckDrawable extends Drawable {
        private final float mDp;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();

        CheckDrawable(float dp, int color) {
            mDp = dp;
            mPaint.setColor(color);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setStrokeWidth(2.1f * dp);
        }

        @Override
        public void draw(Canvas c) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            mPath.rewind();
            mPath.moveTo(cx - 5.2f * mDp, cy + 0.3f * mDp);
            mPath.lineTo(cx - 1.2f * mDp, cy + 4.3f * mDp);
            mPath.lineTo(cx + 5.6f * mDp, cy - 3.6f * mDp);
            c.drawPath(mPath, mPaint);
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(@Nullable ColorFilter filter) {}

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    public static void pruneIndex(SettingsIndexData index) {
        for (Map.Entry<String, String[]> page : HIDDEN.entrySet()) {
            for (String key : page.getValue()) index.removeEntryForKey(page.getKey(), key);
        }
        index.addEntryForKey(
                PRIVACY,
                SEARCH_SUGGESTIONS,
                R.string.improve_search_suggestions_title,
                R.string.improve_search_suggestions_summary);
        index.addEntryForKey(
                TABS,
                AUTO_CLOSE_TABS,
                "Auto-close inactive tabs",
                "Close stale unpinned tabs after 30, 60, or 90 days");
        index.addEntryForKey(
                APPEARANCE,
                ACCENT_COLOR,
                "Accent color",
                "Glass default or custom tint for Bone buttons and highlights");
    }
}
