// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.app.Activity;
import android.content.Context;
import android.graphics.Insets;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;

import org.chromium.base.ContextUtils;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.util.WeakHashMap;

/** Minimal host contract between Chromium's toolbar module and Bone's floating bottom chrome. */
@NullMarked
public final class BoneBar {
    private BoneBar() {}

    public static final float PILL_DP = 54;
    public static final float DOCKED_EXTRA_DP = 10;
    public static final float ROW_TOP_DP = 4;
    public static final float GESTURE_MARGIN_DP = 16;

    public static final int NAV_RELOAD = 0;
    public static final int NAV_STOP = 1;
    public static final int NAV_FORWARD = 2;

    public record DockInsets(int navBottom, int gestureLift, int sideLeft, int sideRight) {
        public int totalBottom() { return navBottom + gestureLift; }
    }

    private static final class Host {
        @Nullable Runnable onColorChanged;
        @Nullable Runnable onHeightChanged;
        int pillColor;
        boolean searchVisible;
        boolean incognito;
        boolean manualHidden;
    }

    private static final WeakHashMap<View, Host> sHosts = new WeakHashMap<>();

    private static @Nullable Host hostFor(Context ctx) {
        if (sHosts.isEmpty()) return null;
        Activity a = ContextUtils.activityFromContext(ctx);
        if (a == null) return null;
        for (var e : sHosts.entrySet()) {
            View tb = e.getKey();
            if (tb != null && ContextUtils.activityFromContext(tb.getContext()) == a) return e.getValue();
        }
        return null;
    }

    public static boolean isInstalledIn(Context ctx) { return hostFor(ctx) != null; }
    public static boolean floatingBottomBar(Context ctx) { return isInstalledIn(ctx); }
    public static boolean suppressesCompositorToolbar(Context ctx) { return isInstalledIn(ctx); }
    public static boolean keepsBarAtBottom() { return true; }
    public static boolean showsAccountButton() { return false; }
    public static boolean showsTabGroupStrip() { return false; }

    /**
     * Reserved bottom viewport height (above the system navigation chin) so webpages never
     * render underneath Bone's docked bottom bar; drops to 0 only when manually hidden.
     */
    public static int bottomReservedHeightPx(Context ctx, int fallbackHeight) {
        Host h = hostFor(ctx);
        if (h == null) return fallbackHeight;
        if (h.manualHidden) return 0;
        return Math.round((PILL_DP + DOCKED_EXTRA_DP) * ctx.getResources().getDisplayMetrics().density);
    }

    public static void setManualHidden(Context ctx, boolean hidden) {
        Host h = hostFor(ctx);
        if (h == null || h.manualHidden == hidden) return;
        h.manualHidden = hidden;
        if (h.onHeightChanged != null) h.onHeightChanged.run();
    }

    public static boolean isManualHidden(Context ctx) {
        Host h = hostFor(ctx);
        return h != null && h.manualHidden;
    }

    public static void registerHeightRefresher(Context ctx, @Nullable Runnable refresher) {
        Host h = hostFor(ctx);
        if (h != null) h.onHeightChanged = refresher;
    }

    public static void registerToolbar(ViewGroup tb) {
        if (sHosts.containsKey(tb)) return;
        sHosts.put(tb, new Host());
        tb.setVisibility(View.INVISIBLE);
    }

    public static void unregisterToolbar(View tb) {
        Host h = sHosts.remove(tb);
        if (h != null) { h.onColorChanged = null; h.onHeightChanged = null; }
    }

    public static int toolbarVisibility(View tb, int req) {
        Host h = sHosts.get(tb);
        if (h == null) return req;
        return h.searchVisible ? View.VISIBLE : (req == View.VISIBLE ? View.INVISIBLE : req);
    }

    public static int controlsVisibility(View controls, int req) {
        return req != View.VISIBLE && isSearchVisible(controls.getContext()) ? View.VISIBLE : req;
    }

    public static boolean passesThroughControlsTouch(ViewGroup controls, @Nullable ViewGroup tbContainer) {
        Host h = hostFor(controls.getContext());
        if (h == null || h.searchVisible) return false;
        if (tbContainer != null && hasVisibleChild(tbContainer, null)) return false;
        return !hasVisibleChild(controls, tbContainer);
    }

    private static boolean hasVisibleChild(ViewGroup g, @Nullable View ignore) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c != null && c != ignore && c.getVisibility() == View.VISIBLE) return true;
        }
        return false;
    }

    public static boolean isSearchVisible(Context ctx) {
        Host h = hostFor(ctx);
        return h != null && h.searchVisible;
    }

    public static void setIncognito(View tb, boolean incognito) {
        Host h = sHosts.get(tb);
        if (h != null) h.incognito = incognito;
    }

    public static boolean isIncognito(Context ctx) {
        Host h = hostFor(ctx);
        return h != null && h.incognito;
    }

    public static void onLocationBarColor(ViewGroup tb, int color) {
        Host h = sHosts.get(tb);
        if (h == null || h.pillColor == color) return;
        h.pillColor = color;
        if (h.onColorChanged != null) h.onColorChanged.run();
    }

    public static void setSearchVisible(View tb, boolean visible) {
        Host h = sHosts.get(tb);
        if (h == null) return;
        h.searchVisible = visible;
        if (visible) {
            var p = tb.getParent();
            for (int d = 0; d < 2 && p instanceof View anc; d++) {
                if (anc.getVisibility() != View.VISIBLE) anc.setVisibility(View.VISIBLE);
                if (anc.getAlpha() < 1f) anc.setAlpha(1f);
                p = anc.getParent();
            }
        }
        tb.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
        if (visible) tb.setAlpha(1f);
        else if (h.onColorChanged != null) h.onColorChanged.run();
    }

    public static void setColorListener(View tb, @Nullable Runnable l) {
        Host h = sHosts.get(tb);
        if (h != null) h.onColorChanged = l;
    }

    public static int pillColor(View tb) {
        Host h = sHosts.get(tb);
        return h == null ? 0 : h.pillColor;
    }

    public static DockInsets dockInsets(View v) {
        WindowInsets in = v.getRootWindowInsets();
        if (in == null) return new DockInsets(0, 0, 0, 0);
        Insets bars = in.getInsets(WindowInsets.Type.systemBars());
        Insets cut = in.getInsets(WindowInsets.Type.displayCutout());
        return new DockInsets(
                navBarOverlapPx(v, in), gestureLiftFor(v, in),
                Math.max(bars.left, cut.left), Math.max(bars.right, cut.right));
    }

    public static int navBarOverlapPx(View v, WindowInsets in) {
        int nav = Math.max(
                in.getInsets(WindowInsets.Type.navigationBars()).bottom,
                in.getInsets(WindowInsets.Type.displayCutout()).bottom);
        if (nav <= 0) return 0;
        int rootH = v.getRootView().getHeight();
        if (rootH <= 0 || v.getHeight() <= 0) return nav;
        int[] loc = new int[2];
        v.getLocationInWindow(loc);
        int untranslatedBottom = loc[1] - Math.round(v.getTranslationY()) + v.getHeight();
        return Math.max(0, nav - Math.max(0, rootH - untranslatedBottom));
    }

    public static int gestureLiftFor(View v) {
        WindowInsets in = v.getRootWindowInsets();
        return in == null ? 0 : gestureLiftFor(v, in);
    }

    private static int gestureLiftFor(View v, WindowInsets in) {
        int g = in.getInsets(WindowInsets.Type.mandatorySystemGestures()).bottom;
        int nav = in.getInsets(WindowInsets.Type.navigationBars()).bottom;
        Insets sys = in.getInsets(WindowInsets.Type.systemGestures());
        float dp = v.getResources().getDisplayMetrics().density;
        if (!(g > nav || sys.left > 0 || sys.right > 0)) return Math.round(8f * dp);
        return Math.max(0, g - nav) + Math.round(GESTURE_MARGIN_DP * dp);
    }
}
