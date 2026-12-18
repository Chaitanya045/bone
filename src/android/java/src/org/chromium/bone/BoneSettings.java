// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.view.View;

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

/**
 * The Settings rows Bone does not show: Chrome's that only work with Google's servers or keys, or
 * that offer what Bone's design rules out. One table, used three ways so a row never comes back
 * through a side door:
 *
 * <ul>
 *   <li>{@link #pruner()}: registered on SettingsActivity's fragments (one upstream line), hides
 *       the rows whenever a page is shown. Hidden, not removed: MainSettings re-adds rows it
 *       manages if they are missing, but leaves an invisible one alone.
 *   <li>{@link #pruneIndex}: called before the settings search index is resolved (one upstream
 *       line), so the rows are not search results either. Dropping a row that opens a page drops
 *       the whole page from the index (its entries become orphans, which upstream prunes).
 *   <li>{@link #hidesHelp()}: every page's help icon opens Chrome's help centre on
 *       support.google.com; SettingsMenuHelper removes them, as it already does for settings
 *       shown in a tab.
 * </ul>
 *
 * <p>Why each row goes: .agents/notes/config/chrome-surface-audit.md. To bring one back, delete
 * its key here. Rows are matched by fragment class name and preference key; a key upstream
 * renames silently stops matching (re-check after a rebase with the walk in that note).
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

    /** Fragment class name to the preference keys Bone hides on it. */
    private static final Map<String, String[]> HIDDEN =
            Map.ofEntries(
                    Map.entry(
                            MAIN,
                            new String[] {
                                // "You and Google": sign-in is off, the rest is Google's
                                // services. Its one useful row (search suggestions) moves to
                                // Privacy, see addSearchSuggestions().
                                "account_and_google_services_section",
                                "sign_in",
                                "google_services",
                                // Top or bottom: Bone's bar is bottom-only by design.
                                "address_bar",
                                // Its checks are dead or false here: passwords (no store),
                                // updates (no updater), Safe Browsing (no Google key).
                                "safety_hub",
                            }),
                    Map.entry(
                            PRIVACY,
                            new String[] {
                                // A tour of Safe Browsing, sync and Google toggles.
                                "privacy_guide",
                                // Does nothing without Google's keys; Bone's malware and phishing
                                // block is its ad-block engine (adblock/decision-badware-*).
                                "safe_browsing",
                                // Needs Google's leak check and a password store.
                                "password_leak_detection",
                                // Same switch as Site settings > JavaScript optimization.
                                "javascript_optimizer",
                                // "More settings ... Google services": the page is hidden.
                                "sync_and_services_link",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.about_settings.LegalInformationSettings",
                            new String[] {
                                // Google's terms and privacy policy are not Bone's.
                                "google_terms_of_service",
                                "chrome_additional_terms_of_service",
                                "privacy_policy",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.autofill.settings"
                                    + ".AutofillAndPasswordsFragment",
                            new String[] {
                                // "Stopped working on this device": needs Play services' store.
                                // Passwords fill through Android autofill services instead
                                // (Bone sets autofill.using_virtual_view_structure).
                                "autofill_and_passwords_gpm",
                                // Autofill AI: shown disabled, needs Google's servers.
                                "autofill_and_passwords_identity_docs",
                                "autofill_and_passwords_travel",
                                "autofill_and_passwords_shopping",
                                "autofill_and_passwords_personal_context",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.autofill.settings"
                                    + ".AutofillPaymentMethodsFragment",
                            new String[] {
                                // Google Pay server data, Android payment apps, Google Wallet.
                                "card_benefits",
                                "payment_apps",
                                "loyalty_cards",
                                "wallet_reminder_notice",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.autofill.settings"
                                    + ".AutofillProfilesFragment",
                            new String[] {
                                // Email-provider verification, Google-led.
                                "autofill_email_verification_section",
                                "autofill_email_verification_enabled",
                                "autofill_email_verification_info",
                                "autofill_email_verification_empty",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.autofill.settings.options"
                                    + ".AutofillOptionsFragment",
                            new String[] {
                                // "Smarter form understanding" and its lock: Google's servers.
                                "autofill_ai_category",
                                "autofill_ai_switch",
                                "autofill_ai_authentication_switch",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.tasks.tab_management.TabsSettings",
                            new String[] {
                                // Sync only.
                                "auto_open_synced_tab_groups_switch",
                                // Replaced by Bone's Settings-only Off/30d/60d/90d auto-close.
                                "archive_settings_entrypoint",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.appearance.settings"
                                    + ".AppearanceSettingsFragment",
                            new String[] {
                                // Bone's bar has fixed slots, at the bottom, with no app bar.
                                "toolbar_shortcut",
                                "address_bar",
                                "bottom_bar_switch",
                                "glic_bottom_bar_button_switch",
                            }),
                    Map.entry(
                            "org.chromium.chrome.browser.language.settings.LanguageSettings",
                            new String[] {
                                // Google Translate needs a key Bone can't ship.
                                "translation_settings_section",
                                "translate_switch",
                                "translation_advanced_settings_section",
                                "translate_settings_target_language",
                                "translate_settings_always_languages",
                                "translate_settings_never_languages",
                            }));

    /** Settings search's "no results" page links to Chrome's help centre. */
    private static final String SEARCH_EMPTY =
            "org.chromium.chrome.browser.settings.search.EmptyFragment";

    /** Bone's key for "Improve search suggestions", moved from Google services to Privacy. */
    private static final String SEARCH_SUGGESTIONS = "bone_search_suggestions";

    /** Bone's key for Settings-only "Auto-close inactive tabs" policy (Off / 30d / 60d / 90d). */
    private static final String AUTO_CLOSE_TABS = "bone_auto_close_inactive_tabs";

    /** Bone's key for customizable accent color (defaults to frosted Glass). */
    private static final String ACCENT_COLOR = "bone_accent_color";

    /** Whether Settings drops its help icons everywhere (SettingsMenuHelper). */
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
                pruneOnRebuild(f);
            }

            @Override
            public void onFragmentStarted(FragmentManager fm, Fragment f) {
                prune(f);
            }

            @Override
            public void onFragmentResumed(FragmentManager fm, Fragment f) {
                prune(f);
            }
        };
    }

    /**
     * Pages that rebuild their rows while shown (payment methods and addresses after an edit, as
     * the PersonalDataManager reports back) bring hidden rows back as new, visible preferences.
     * Any row the list binds is a sign the screen may have changed: prune again then. Cheap (a
     * few key lookups); hiding a row only schedules the adapter's next sync.
     */
    private static void pruneOnRebuild(Fragment fragment) {
        if (!(fragment instanceof PreferenceFragmentCompat page)) return;
        if (!HIDDEN.containsKey(fragment.getClass().getName())) return;
        RecyclerView list = page.getListView();
        if (list == null) return;
        // Suppress DefaultItemAnimator row-slide jank when hidden rows are pruned on submenus
        // (MainSettings already nulls its item animator; submenus like Privacy/Appearance do not).
        list.setItemAnimator(null);
        list.addOnChildAttachStateChangeListener(
                new RecyclerView.OnChildAttachStateChangeListener() {
                    @Override
                    public void onChildViewAttachedToWindow(View view) {
                        prune(fragment);
                    }

                    @Override
                    public void onChildViewDetachedFromWindow(View view) {}
                });
    }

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

    /**
     * Google services' one row that is not about Google: sending what is typed in the address
     * bar to the search engine for suggestions (Brave by default). Added to Privacy, after
     * "Send a Do Not Track request", as a switch on the same pref.
     */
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

    /**
     * Settings-only inactive-tab auto-close policy (Off / 30 days / 60 days / 90 days; default
     * 30 days). Pinned tabs never expire.
     */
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
                    int current = BonePinStore.getAutoCloseDays(context);
                    int[] choices = BonePinStore.AUTO_CLOSE_CHOICES;
                    String[] labels = new String[choices.length];
                    int checked = 1; // default 30d
                    for (int i = 0; i < choices.length; i++) {
                        labels[i] = BonePinStore.autoCloseShortLabel(choices[i]);
                        if (choices[i] == current) checked = i;
                    }
                    new AlertDialog.Builder(context)
                            .setTitle("Auto-close inactive tabs")
                            .setSingleChoiceItems(
                                    labels,
                                    checked,
                                    (dialog, which) -> {
                                        if (which >= 0 && which < choices.length) {
                                            int days = choices[which];
                                            BonePinStore.setAutoCloseDays(context, days);
                                            row.setSummary(BonePinStore.autoCloseSummary(days));
                                        }
                                        dialog.dismiss();
                                    })
                            .setNegativeButton(android.R.string.cancel, null)
                            .show();
                    return true;
                });
        group.addPreference(row);
    }

    /** Customizable accent theme picker in Settings -> Appearance (default: frosted Glass). */
    private static void addAccentColor(PreferenceFragmentCompat page) {
        if (page.findPreference(ACCENT_COLOR) != null) return;
        PreferenceGroup group = page.getPreferenceScreen();
        if (group == null) return;
        Context context = page.getPreferenceManager().getContext();
        Preference row = new Preference(context);
        row.setKey(ACCENT_COLOR);
        row.setTitle("Accent color");
        row.setSummary(BoneAccent.current(context).label);
        row.setPersistent(false);
        row.setOrder(0);
        row.setOnPreferenceClickListener(
                pref -> {
                    BoneAccent.Preset current = BoneAccent.current(context);
                    BoneAccent.Preset[] presets = BoneAccent.PRESETS;
                    String[] labels = new String[presets.length];
                    int checked = 0;
                    for (int i = 0; i < presets.length; i++) {
                        labels[i] = presets[i].label;
                        if (presets[i].id.equals(current.id)) checked = i;
                    }
                    new AlertDialog.Builder(context)
                            .setTitle("Accent color")
                            .setSingleChoiceItems(
                                    labels,
                                    checked,
                                    (dialog, which) -> {
                                        if (which >= 0 && which < presets.length) {
                                            BoneAccent.set(context, presets[which].id);
                                            row.setSummary(presets[which].label);
                                        }
                                        dialog.dismiss();
                                    })
                            .setNegativeButton(android.R.string.cancel, null)
                            .show();
                    return true;
                });
        group.addPreference(row);
    }

    /**
     * Called in SettingsSearchCoordinator before the index is resolved: drops Bone's hidden rows
     * (and with a page's row, that page), and indexes the moved search-suggestions switch.
     */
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
