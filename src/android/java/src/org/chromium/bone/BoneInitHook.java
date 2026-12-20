// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.content.Context;
import android.content.SharedPreferences;

import org.chromium.base.CommandLine;
import org.chromium.base.ContextUtils;
import org.chromium.base.StrictModeContext;
import org.chromium.base.shared_preferences.SharedPreferencesManager;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.build.annotations.ServiceImpl;
import org.chromium.chrome.browser.base.ApplicationInitHook;
import org.chromium.chrome.browser.flags.ChromeSwitches;
import org.chromium.chrome.browser.preferences.ChromeSharedPreferences;
import org.chromium.components.cached_flags.CachedFlagsSharedPreferences;

import java.util.HashSet;
import java.util.Set;

/**
 * Applies {@link BoneDefaults} at every start of the browser process.
 *
 * <p>Found by {@code ServiceLoaderUtil.maybeCreate(ApplicationInitHook.class)} in
 * SplitCompatApplication.attachBaseContext(), right after the Java command line is read and before
 * performBrowserProcessPreloading() loads the native library (which copies the Java command line to
 * native) and, in non-Chrome-branded builds, builds the native FeatureList. Upstream calls the hook
 * at the end of attachBaseContext(), after that, where feature switches are silently ignored; Bone's
 * patch to SplitCompatApplication moves the call (see docs/REBASE.md).
 */
@ServiceImpl(ApplicationInitHook.class)
@NullMarked
public class BoneInitHook implements ApplicationInitHook {
    // base::switches::kEnableFeatures / kDisableFeatures.
    private static final String ENABLE_FEATURES = "enable-features";
    private static final String DISABLE_FEATURES = "disable-features";

    /**
     * Full-size thumbnails TabContentManager keeps (upstream default_thumbnail_cache_size: 2).
     * Holds both adjacent tabs for instant horizontal swipe plus cards for the switcher.
     */
    static final int THUMBNAIL_CACHE_SIZE = 8;

    @Override
    public void onAttachBaseContext(boolean isBrowserProcess, boolean isIsolatedProcess) {
        // Child processes get their features from the browser process.
        if (!isBrowserProcess) return;

        CommandLine commandLine = CommandLine.getInstance();
        Set<String> named = appendFeatureSwitches(commandLine);
        for (String name : BoneDefaults.SWITCHES) {
            if (!commandLine.hasSwitch(name)) commandLine.appendSwitch(name);
        }
        if (!commandLine.hasSwitch(ChromeSwitches.THUMBNAILS)) {
            commandLine.appendSwitchWithValue(
                    ChromeSwitches.THUMBNAILS, String.valueOf(THUMBNAIL_CACHE_SIZE));
        }
        // The prefs file is already being read in the background (attachBaseContext starts it);
        // contains() waits for it.
        try (StrictModeContext ignored = StrictModeContext.allowDiskReads()) {
            seedCachedFlags(CachedFlagsSharedPreferences.getInstance(), named);
            SharedPreferencesManager prefs = ChromeSharedPreferences.getInstance();
            for (BoneDefaults.Value pref : BoneDefaults.APP_PREFS) {
                if (!prefs.contains(pref.key)) write(prefs, pref.key, pref.value);
            }
            for (BoneDefaults.Value pref : BoneDefaults.FORCED_APP_PREFS) {
                write(prefs, pref.key, pref.value);
            }
        }
    }

    /**
     * Adds Bone's features to the switches, keeping any feature the command line names. Returns
     * the features the command line named before (a developer's command-line file).
     */
    private static Set<String> appendFeatureSwitches(CommandLine commandLine) {
        String enabled = commandLine.getSwitchValue(ENABLE_FEATURES);
        String disabled = commandLine.getSwitchValue(DISABLE_FEATURES);
        Set<String> named = new HashSet<>();
        addFeatureNames(enabled, named);
        addFeatureNames(disabled, named);

        StringBuilder enable = new StringBuilder(enabled == null ? "" : enabled);
        for (BoneDefaults.Feature feature : BoneDefaults.ENABLED_FEATURES) {
            if (!named.contains(feature.name)) appendEntry(enable, feature.toSwitchEntry());
        }
        StringBuilder disable = new StringBuilder(disabled == null ? "" : disabled);
        for (String name : BoneDefaults.DISABLED_FEATURES) {
            if (!named.contains(name)) appendEntry(disable, name);
        }

        // A switch appended again replaces the earlier value, so these carry the old entries.
        if (enable.length() > 0) {
            commandLine.appendSwitchWithValue(ENABLE_FEATURES, enable.toString());
        }
        if (disable.length() > 0) {
            commandLine.appendSwitchWithValue(DISABLE_FEATURES, disable.toString());
        }
        return named;
    }

    /** Feature names in a --enable-features value: "*Name<Study.Group:p/v" gives "Name". */
    private static void addFeatureNames(@Nullable String switchValue, Set<String> names) {
        if (switchValue == null) return;
        for (String entry : switchValue.split(",")) {
            String name = entry.trim();
            if (name.startsWith("*")) name = name.substring(1);
            for (char separator : new char[] {'<', '.', ':'}) {
                int index = name.indexOf(separator);
                if (index >= 0) name = name.substring(0, index);
            }
            if (!name.isEmpty()) names.add(name);
        }
    }

    private static void appendEntry(StringBuilder list, String entry) {
        if (list.length() > 0) list.append(',');
        list.append(entry);
    }

    /**
     * Writes each feature's state and params where Java's cached flags read them (CachedFlag and
     * CachedFeatureParam keys), once per Bone value: on a first install, and on an update that
     * adds an entry or changes its value. Native rewrites these caches from the real feature
     * state at every run, one run late; without this, an update that adds a Bone default runs
     * its first start on the old cached value (seen: the Homepage settings row until the second
     * start). Between Bone updates the cache is native's, so chrome://flags still works. A
     * feature the developer's command-line file names is left to that file.
     */
    private static void seedCachedFlags(SharedPreferencesManager prefs, Set<String> named) {
        SharedPreferences seeded =
                ContextUtils.getApplicationContext()
                        .getSharedPreferences(SEEDED_PREFS, Context.MODE_PRIVATE);
        SharedPreferences.Editor marks = seeded.edit();
        boolean changed = false;
        for (BoneDefaults.Feature feature : BoneDefaults.ENABLED_FEATURES) {
            if (named.contains(feature.name)) continue;
            String key = CachedFlagsSharedPreferences.FLAGS_CACHED.createKey(feature.name);
            changed |= seedOnce(prefs, seeded, marks, key, true);
            for (BoneDefaults.Value param : feature.params) {
                String paramKey =
                        CachedFlagsSharedPreferences.FLAGS_FEATURE_PARAM_CACHED.createKey(
                                feature.name + ":" + param.key);
                changed |= seedOnce(prefs, seeded, marks, paramKey, param.value);
            }
        }
        for (String name : BoneDefaults.DISABLED_FEATURES) {
            if (named.contains(name)) continue;
            String key = CachedFlagsSharedPreferences.FLAGS_CACHED.createKey(name);
            changed |= seedOnce(prefs, seeded, marks, key, false);
        }
        if (changed) marks.apply();
    }

    /**
     * Bone's own record of the cached-flag values it has written, key to value. A file of its own:
     * Chrome's prefs file only takes keys registered in ChromePreferenceKeys.
     */
    private static final String SEEDED_PREFS = "bone_seeded_defaults";

    /** Writes {@code value} unless this same value was written for {@code key} before. */
    private static boolean seedOnce(
            SharedPreferencesManager prefs,
            SharedPreferences seeded,
            SharedPreferences.Editor marks,
            String key,
            Object value) {
        String mark = String.valueOf(value);
        if (mark.equals(seeded.getString(key, null))) return false;
        write(prefs, key, value);
        marks.putString(key, mark);
        return true;
    }

    /** Writes a Boolean or Integer value. */
    private static void write(SharedPreferencesManager prefs, String key, Object value) {
        if (value instanceof Boolean booleanValue) {
            prefs.writeBoolean(key, booleanValue);
        } else if (value instanceof Integer intValue) {
            prefs.writeInt(key, intValue);
        } else {
            throw new IllegalArgumentException("Unsupported value type for " + key);
        }
    }
}
