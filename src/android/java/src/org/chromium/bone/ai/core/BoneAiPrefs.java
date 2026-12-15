// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.core;

import android.content.Context;
import android.content.SharedPreferences;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

/**
 * Private preferences for Bone's built-in AI agent. Disabled by default and never shown during
 * onboarding; users opt in manually under Settings -> AI Agent.
 */
@NullMarked
public final class BoneAiPrefs {
    public static final String PREFS_NAME = "bone_ai_prefs";

    public static final String KEY_ENABLED = "ai_enabled";
    public static final String KEY_PROVIDER = "ai_provider";
    public static final String KEY_OPENCODE_KEY = "ai_opencode_go_key";
    public static final String KEY_OPENROUTER_KEY = "ai_openrouter_key";
    public static final String KEY_OPENCODE_MODEL = "ai_opencode_go_model";
    public static final String KEY_OPENROUTER_MODEL = "ai_openrouter_model";

    public static final String PROVIDER_OPENCODE_GO = "opencode-go";
    public static final String PROVIDER_OPENROUTER = "openrouter";

    public static final String DEFAULT_OPENCODE_MODEL = "deepseek-v4.1-flash";
    public static final String DEFAULT_OPENROUTER_MODEL = "deepseek/deepseek-v4.1-flash";

    private BoneAiPrefs() {}

    public static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context context) {
        return prefs(context).getBoolean(KEY_ENABLED, false);
    }

    public static void setEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    public static String getProvider(Context context) {
        String p = prefs(context).getString(KEY_PROVIDER, PROVIDER_OPENCODE_GO);
        return PROVIDER_OPENROUTER.equals(p) ? PROVIDER_OPENROUTER : PROVIDER_OPENCODE_GO;
    }

    public static void setProvider(Context context, String provider) {
        String clean =
                PROVIDER_OPENROUTER.equals(provider) ? PROVIDER_OPENROUTER : PROVIDER_OPENCODE_GO;
        prefs(context).edit().putString(KEY_PROVIDER, clean).apply();
    }

    public static String getApiKey(Context context, String provider) {
        String key = PROVIDER_OPENROUTER.equals(provider) ? KEY_OPENROUTER_KEY : KEY_OPENCODE_KEY;
        String value = prefs(context).getString(key, "");
        return value != null ? value.trim() : "";
    }

    public static String getActiveApiKey(Context context) {
        return getApiKey(context, getProvider(context));
    }

    public static void setApiKey(Context context, String provider, String apiKey) {
        String key = PROVIDER_OPENROUTER.equals(provider) ? KEY_OPENROUTER_KEY : KEY_OPENCODE_KEY;
        prefs(context).edit().putString(key, apiKey.trim()).apply();
    }

    public static String getModel(Context context, String provider) {
        boolean or = PROVIDER_OPENROUTER.equals(provider);
        String key = or ? KEY_OPENROUTER_MODEL : KEY_OPENCODE_MODEL;
        String fallback = or ? DEFAULT_OPENROUTER_MODEL : DEFAULT_OPENCODE_MODEL;
        String value = prefs(context).getString(key, fallback);
        return (value == null || value.trim().isEmpty()) ? fallback : value.trim();
    }

    public static String getActiveModel(Context context) {
        return getModel(context, getProvider(context));
    }

    public static void setModel(Context context, String provider, String model) {
        String key =
                PROVIDER_OPENROUTER.equals(provider) ? KEY_OPENROUTER_MODEL : KEY_OPENCODE_MODEL;
        prefs(context).edit().putString(key, model.trim()).apply();
    }

    public static String maskedKey(@Nullable String raw) {
        if (raw == null || raw.trim().isEmpty()) return "Not set";
        String k = raw.trim();
        if (k.length() <= 8) return "••••••••";
        return k.substring(0, 4) + "••••••••" + k.substring(k.length() - 4);
    }

    public static void registerListener(
            Context context, SharedPreferences.OnSharedPreferenceChangeListener listener) {
        prefs(context).registerOnSharedPreferenceChangeListener(listener);
    }

    public static void unregisterListener(
            Context context, SharedPreferences.OnSharedPreferenceChangeListener listener) {
        prefs(context).unregisterOnSharedPreferenceChangeListener(listener);
    }
}
