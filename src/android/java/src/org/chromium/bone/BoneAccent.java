// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Bone's customizable accent theme. Defaults to translucent frosted {@link #GLASS} so the bottom
 * dock, {@code +} button, loading line, and Control Center share a unified glassy aesthetic, while
 * letting users pick a custom tint in Settings -> Appearance -> Accent color.
 */
@NullMarked
public final class BoneAccent {
    private static final String PREFS = "bone_prefs_v1";
    private static final String KEY_ACCENT = "accent_id";

    public static final String ID_GLASS = "glass";
    public static final String ID_GRAPHITE = "graphite";

    public static final int PRIVATE_GLASS_FILL = 0xD8352552;
    public static final int PRIVATE_TINT = 0xFF8B5CF6;
    public static final int PRIVATE_HIGHLIGHT = 0xFFA78BFA;

    public static final class Preset {
        public final String id;
        public final String label;
        public final int color;
        public final boolean isGlass;

        Preset(String id, String label, int color, boolean isGlass) {
            this.id = id;
            this.label = label;
            this.color = color;
            this.isGlass = isGlass;
        }
    }

    public static final Preset[] PRESETS =
            new Preset[] {
                new Preset(ID_GLASS, "Glass (Default)", 0xD8202028, true),
                new Preset(ID_GRAPHITE, "Graphite", 0xFF3F3F46, false),
                new Preset("ocean", "Ocean", 0xFF2563EB, false),
                new Preset("emerald", "Emerald", 0xFF10B981, false),
                new Preset("violet", "Violet", 0xFF7C3AED, false),
                new Preset("rose", "Rose", 0xFFE11D48, false),
                new Preset("amber", "Amber", 0xFFD97706, false),
                new Preset("vermilion", "Vermilion", 0xFFE8612D, false),
            };

    private static final CopyOnWriteArrayList<Runnable> sListeners = new CopyOnWriteArrayList<>();
    private static @Nullable Preset sCached;

    private BoneAccent() {}

    public static Preset current(Context context) {
        if (sCached != null) return sCached;
        SharedPreferences prefs =
                context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String id = prefs.getString(KEY_ACCENT, ID_GLASS);
        sCached = findById(id);
        return sCached;
    }

    public static void set(Context context, String id) {
        Preset next = findById(id);
        sCached = next;
        context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ACCENT, next.id)
                .apply();
        for (Runnable listener : sListeners) listener.run();
    }

    public static boolean isGlass(Context context) {
        return current(context).isGlass;
    }

    /** Primary button fill (e.g., detached "+" circle on dock & switcher). */
    public static int buttonFill(Context context, boolean darkSurface, boolean incognito) {
        Preset p = current(context);
        if (incognito) {
            return p.isGlass ? PRIVATE_GLASS_FILL : PRIVATE_TINT;
        }
        if (p.isGlass) {
            return darkSurface ? 0xD81B1B22 : 0xDCF7F7FC;
        }
        return p.color;
    }

    /** Rim stroke around the detached "+" circle. */
    public static int buttonStroke(Context context, boolean darkSurface, boolean incognito) {
        Preset p = current(context);
        if (incognito) {
            return p.isGlass ? 0x55A78BFA : 0x38FFFFFF;
        }
        if (p.isGlass) {
            return darkSurface ? 0x2EFFFFFF : 0x26000000;
        }
        return 0x33FFFFFF;
    }

    /** Top specular sheen tint for the "+" circle. */
    public static int buttonSheenTop(Context context, boolean darkSurface, boolean incognito) {
        Preset p = current(context);
        if (p.isGlass) {
            return (darkSurface || incognito) ? 0x26FFFFFF : 0x58FFFFFF;
        }
        return 0x28FFFFFF;
    }

    /** Foreground glyph color inside the detached "+" circle. */
    public static int iconOnButton(Context context, boolean darkSurface, boolean incognito) {
        Preset p = current(context);
        if (incognito) return Color.WHITE;
        if (p.isGlass) return darkSurface ? 0xFFF5F5F8 : 0xFF141418;
        return Color.WHITE;
    }

    /** Subtle accent for progress line, pin glyph, Restore text, QR scanner reticle, armed pill. */
    public static int highlight(Context context, boolean darkSurface, boolean incognito) {
        Preset p = current(context);
        if (incognito) return PRIVATE_HIGHLIGHT;
        if (p.isGlass) return darkSurface ? 0xE6F4F4F8 : 0xCC18181F;
        if (darkSurface) {
            if (ID_GRAPHITE.equals(p.id)) return 0xFFD4D4D8;
            if ("ocean".equals(p.id)) return 0xFF60A5FA;
            if ("violet".equals(p.id)) return 0xFFA78BFA;
            if ("rose".equals(p.id)) return 0xFFFB7185;
            if ("amber".equals(p.id)) return 0xFFFBBF24;
            if ("vermilion".equals(p.id)) return 0xFFFF7A45;
        }
        return p.color;
    }

    /** Armed floating bubble fill (e.g., Scan QR armed state, Control Center active tile). */
    public static int armedBubbleFill(Context context) {
        return armedBubbleFill(context, false);
    }

    public static int armedBubbleFill(Context context, boolean incognito) {
        if (incognito) return PRIVATE_TINT;
        Preset p = current(context);
        if (p.isGlass) return 0xF2F2F2F7;
        return p.color;
    }

    /** Armed floating bubble text/icon ink. */
    public static int armedBubbleInk(Context context) {
        return armedBubbleInk(context, false);
    }

    public static int armedBubbleInk(Context context, boolean incognito) {
        if (incognito) return Color.WHITE;
        return current(context).isGlass ? 0xFF141418 : Color.WHITE;
    }

    /** Armed floating bubble rim stroke (dark hairline on light glass fill so border stays visible). */
    public static int armedBubbleStroke(Context context, boolean incognito) {
        if (!incognito && current(context).isGlass) return 0x26000000;
        return 0x44FFFFFF;
    }

    public static void addListener(Runnable listener) {
        sListeners.addIfAbsent(listener);
    }

    public static void removeListener(Runnable listener) {
        sListeners.remove(listener);
    }

    private static Preset findById(@Nullable String id) {
        if (id != null) {
            for (Preset p : PRESETS) {
                if (p.id.equals(id)) return p;
            }
        }
        return PRESETS[0];
    }
}
