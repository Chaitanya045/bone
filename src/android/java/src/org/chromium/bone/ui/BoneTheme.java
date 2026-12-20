// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.util.concurrent.CopyOnWriteArrayList;

/** Canonical design tokens and customizable accent palette for Obsidian, Alabaster, and Private UI. */
@NullMarked
public final class BoneTheme {
    private static final String PREFS = "bone_prefs_v1";
    private static final String KEY_ACCENT = "accent_id";
    private static final int PRIVATE_GLASS = 0xF01E162C;
    private static final int PRIVATE_TINT = 0xFF8B5CF6;
    private static final int PRIVATE_HI = 0xFFA78BFA;

    public record Preset(String id, String label, int color, int darkHi, boolean isGlass) {}

    public static final Preset[] PRESETS = {
        new Preset("glass", "Glass (Default)", 0xD8202028, 0xE6F4F4F8, true),
        new Preset("graphite", "Graphite", 0xFF3F3F46, 0xFFD4D4D8, false),
        new Preset("ocean", "Ocean", 0xFF2563EB, 0xFF60A5FA, false),
        new Preset("emerald", "Emerald", 0xFF10B981, 0xFF10B981, false),
        new Preset("violet", "Violet", 0xFF7C3AED, 0xFFA78BFA, false),
        new Preset("rose", "Rose", 0xFFE11D48, 0xFFFB7185, false),
        new Preset("amber", "Amber", 0xFFD97706, 0xFFFBBF24, false),
        new Preset("vermilion", "Vermilion", 0xFFE8612D, 0xFFFF7A45, false),
    };

    private static final CopyOnWriteArrayList<Runnable> sAccentListeners = new CopyOnWriteArrayList<>();
    private static @Nullable Preset sAccent;

    public static final Typeface TYPE_REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    public static final Typeface TYPE_MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    public static final Typeface TYPE_MEDIUM_BOLD = Typeface.create("sans-serif-medium", Typeface.BOLD);

    public static final float SHEET_TOP_RADIUS_DP = 28f;
    public static final float CARD_RADIUS_DP = 20f;
    public static final float CONTROL_RADIUS_DP = 16f;
    public static final float SHEET_ELEVATION_DP = 20f;
    public static final float PILL_ELEVATION_DP = 8f;

    // [canvasBg, sheetBg, sheetRim, menuBg, cardBg, surfaceBg, surfaceBorder, hairline,
    //  ink, subInk, ripple, scrim, scrimMenu, handle, destructive, emerald, emeraldFill,
    //  emeraldStroke, warning, warningFill, dockGlass, dockRim, toastBg, toastRim, toastActionBg]
    private static final int[] PRIVATE = {
        0xFF120D1C, 0xFF1A1426, 0x26C4B5FD, 0xFA201830, 0xFF231B33, 0xFF2B2140,
        0x24C4B5FD, 0x1CC4B5FD, 0xFFF5F5F8, 0xFFAFA4C8, 0x22FFFFFF, 0x7A000000,
        0x52000000, 0x42C4B5FD, 0xFFF87171, 0xFF34D399, 0x2222C55E,
        0x5522C55E, 0xFFFBBF24, 0x24FBBF24, 0xF01E162C, 0x2EA78BFA,
        0xF2201732, 0x2EC4B5FD, 0x28C4B5FD,
    };
    private static final int[] DARK = {
        0xFF0D0D11, 0xFF15151A, 0x20FFFFFF, 0xFA1B1B22, 0xFF1E1E26, 0xFF252530,
        0x1AFFFFFF, 0x14FFFFFF, 0xFFF4F4F7, 0xFF9898A6, 0x20FFFFFF, 0x7A000000,
        0x52000000, 0x3AFFFFFF, 0xFFF87171, 0xFF34D399, 0x2222C55E,
        0x5522C55E, 0xFFFBBF24, 0x24FBBF24, 0xF018181E, 0x1FFFFFFF,
        0xF218181F, 0x22FFFFFF, 0x22FFFFFF,
    };
    private static final int[] LIGHT = {
        0xFFF2F2F6, 0xFFF5F5F8, 0x1A000000, 0xFAFFFFFF, 0xFFFFFFFF, 0xFFF1F1F6,
        0x14000000, 0x12000000, 0xFF151519, 0xFF6B6B76, 0x14000000, 0x52000000,
        0x33000000, 0x28000000, 0xFFDC2626, 0xFF15803D, 0x1816A34A,
        0x4416A34A, 0xFFB45309, 0x1AD97706, 0xF4F6F6FA, 0x18000000,
        0xF218181F, 0x22FFFFFF, 0x22FFFFFF,
    };

    public final float dp;
    public final boolean dark, incognito;
    public final int canvasBg, sheetBg, sheetRim, menuBg, cardBg, surfaceBg, surfaceBorder;
    public final int hairline, ink, subInk, ripple, scrim, scrimMenu, handle, destructive;
    public final int emerald, emeraldFill, emeraldStroke, warning, warningFill;
    public final int dockGlass, dockRim, toastBg, toastRim, toastActionBg;

    private BoneTheme(float dp, boolean dark, boolean incognito) {
        this.dp = dp;
        this.dark = dark;
        this.incognito = incognito;
        int[] p = incognito ? PRIVATE : (dark ? DARK : LIGHT);
        canvasBg = p[0]; sheetBg = p[1]; sheetRim = p[2]; menuBg = p[3];
        cardBg = p[4]; surfaceBg = p[5]; surfaceBorder = p[6]; hairline = p[7];
        ink = p[8]; subInk = p[9]; ripple = p[10]; scrim = p[11];
        scrimMenu = p[12]; handle = p[13]; destructive = p[14]; emerald = p[15];
        emeraldFill = p[16]; emeraldStroke = p[17]; warning = p[18]; warningFill = p[19];
        dockGlass = p[20]; dockRim = p[21]; toastBg = p[22]; toastRim = p[23];
        toastActionBg = p[24];
    }

    public static BoneTheme resolve(Context ctx, boolean incognito) {
        return of(ctx, isNightMode(ctx), incognito);
    }

    public static BoneTheme of(Context ctx, boolean dark, boolean incognito) {
        return new BoneTheme(ctx.getResources().getDisplayMetrics().density, incognito || dark, incognito);
    }

    public static boolean isNightMode(Context ctx) {
        return (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    public static boolean isDarkColor(int c) {
        return 0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c) < 132.6;
    }

    public static Preset accent(Context ctx) {
        if (sAccent != null) return sAccent;
        String id = ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ACCENT, "glass");
        return sAccent = findPreset(id);
    }

    public static void setAccent(Context ctx, String id) {
        Preset next = sAccent = findPreset(id);
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_ACCENT, next.id).apply();
        for (Runnable r : sAccentListeners) r.run();
    }

    public static void addAccentListener(Runnable r) { sAccentListeners.addIfAbsent(r); }
    public static void removeAccentListener(Runnable r) { sAccentListeners.remove(r); }

    public static int accentHighlight(Context ctx, boolean dark, boolean incognito) {
        if (incognito) return PRIVATE_HI;
        Preset p = accent(ctx);
        return p.isGlass ? (dark ? 0xE6F4F4F8 : 0xCC18181F) : (dark ? p.darkHi : p.color);
    }

    public static int buttonFill(Context ctx, boolean dark, boolean incognito) {
        Preset p = accent(ctx);
        if (incognito) return p.isGlass ? PRIVATE_GLASS : PRIVATE_TINT;
        return p.isGlass ? (dark ? 0xF018181E : 0xF4F6F6FA) : p.color;
    }

    public static int buttonStroke(Context ctx, boolean dark, boolean incognito) {
        Preset p = accent(ctx);
        if (incognito) return p.isGlass ? 0x2EA78BFA : 0x28FFFFFF;
        return p.isGlass ? (dark ? 0x1FFFFFFF : 0x18000000) : 0x26FFFFFF;
    }

    public static int iconOnButton(Context ctx, boolean dark, boolean incognito) {
        return (!incognito && accent(ctx).isGlass && !dark) ? 0xFF141418 : Color.WHITE;
    }

    public static int activeTileFill(Context ctx, boolean dark, boolean incognito) {
        if (!incognito && accent(ctx).isGlass) return dark ? 0x22FFFFFF : 0x16000000;
        return withAlpha(accentHighlight(ctx, dark, incognito), dark ? 0x2E : 0x22);
    }

    public static int activeTileStroke(Context ctx, boolean dark, boolean incognito) {
        if (!incognito && accent(ctx).isGlass) return dark ? 0x48FFFFFF : 0x33000000;
        return withAlpha(accentHighlight(ctx, dark, incognito), dark ? 0x66 : 0x55);
    }

    public static int withAlpha(int color, int alpha) {
        return (alpha << 24) | (color & 0x00FFFFFF);
    }

    public int dp(float v) { return Math.round(v * dp); }
    public int hairlinePx() { return Math.max(1, dp(0.75f)); }

    private static Preset findPreset(@Nullable String id) {
        if (id != null) for (Preset p : PRESETS) if (p.id.equals(id)) return p;
        return PRESETS[0];
    }
}
