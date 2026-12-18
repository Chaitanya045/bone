// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;

import org.chromium.base.ContextUtils;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Minimal host contract between Chromium's toolbar module ({@code ToolbarPhone},
 * {@code ToolbarPositionController}, {@code ToolbarControlContainer},
 * {@code TopToolbarOverlayCoordinator}) and Bone's standalone floating bottom chrome
 * ({@code BoneChromeView} / {@code BoneDockView}).
 *
 * <p>On phones, Bone draws its own five-button translucent floating dock and domain pill directly
 * over full-bleed edge-to-edge web content ({@code mBottomToolbarLayer.getHeight() == 0}).
 * {@code ToolbarPhone} stays {@link View#INVISIBLE} at rest with its natural upstream height
 * (no compositor texture capture, no hairline, no layout jumps), then becomes {@link View#VISIBLE}
 * when search opens to ride the keyboard at 120Hz via {@link BoneImeSync}.
 *
 * <p>Tablets never inflate {@code ToolbarPhone} (they use {@code ToolbarTablet}), so
 * {@link #isInstalledIn}, {@link #floatingBottomBar}, and {@link #suppressesCompositorToolbar}
 * return false there and leave tablets untouched.
 */
@NullMarked
public final class BoneBar {
    private BoneBar() {}

    /** Floating dock geometry in dp (shared with BoneDockView and BoneChromeView). */
    public static final float PILL_DP = 54;
    public static final float ROW_TOP_DP = 4;
    public static final float GESTURE_MARGIN_DP = 16;

    /** What reload/forward shows. */
    public static final int NAV_RELOAD = 0;
    public static final int NAV_STOP = 1;
    public static final int NAV_FORWARD = 2;

    private static final class Host {
        // Weak reference so sHosts (WeakHashMap<View, Host>) never pins an Activity via a
        // value -> key cycle across dark/light theme recreation.
        final WeakReference<ViewGroup> toolbar;
        @Nullable Runnable onColorChanged;
        int pillColor;
        int toastClearancePx;
        boolean searchVisible;

        Host(ViewGroup toolbar) {
            this.toolbar = new WeakReference<>(toolbar);
        }
    }

    private static final WeakHashMap<View, Host> sHosts = new WeakHashMap<>();
    private static final CopyOnWriteArrayList<Runnable> sToastClearanceListeners =
            new CopyOnWriteArrayList<>();

    private static @Nullable Host hostFor(Context context) {
        if (sHosts.isEmpty()) return null;
        Activity activity = ContextUtils.activityFromContext(context);
        if (activity == null) return null;
        for (var entry : sHosts.entrySet()) {
            View toolbar = entry.getKey();
            if (toolbar != null
                    && ContextUtils.activityFromContext(toolbar.getContext()) == activity) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** Whether Bone's dock owns the phone toolbar in {@code context}'s activity. */
    public static boolean isInstalledIn(Context context) {
        return hostFor(context) != null;
    }

    /**
     * Whether Bone renders a floating translucent dock over full-bleed edge-to-edge web content
     * (so {@code ToolbarPositionController}'s bottom layer reserves 0 px of solid page margin).
     */
    public static boolean floatingBottomBar(Context context) {
        return isInstalledIn(context);
    }

    /**
     * Suppresses Chromium's compositor toolbar scene layer and software bitmap captures whenever
     * Bone owns the phone dock: BoneChromeView renders the dock directly as a live Android view.
     */
    public static boolean suppressesCompositorToolbar(Context context) {
        return isInstalledIn(context);
    }

    /** Bar stays anchored at the bottom on the empty state and while searching. */
    public static boolean keepsBarAtBottom() {
        return true;
    }

    /** Account circle stays hidden (sign-in is off by default). */
    public static boolean showsAccountButton() {
        return false;
    }

    /** Tab group bottom strip is disabled (Bone's switcher shows tabs flat). */
    public static boolean showsTabGroupStrip() {
        return false;
    }

    // ---------------------------------------------------------------------------------------
    // Hooks from ToolbarPhone.

    /**
     * Called once from {@code ToolbarPhone.onFinishInflate()}. Registers this phone toolbar so
     * Bone controls its resting invisibility and forwards upstream theme colours.
     */
    public static void registerToolbar(ViewGroup toolbar) {
        if (sHosts.containsKey(toolbar)) return;
        sHosts.put(toolbar, new Host(toolbar));
        toolbar.setVisibility(View.INVISIBLE);
    }

    /** Releases the toolbar entry on activity destroy so nothing retains the view hierarchy. */
    public static void unregisterToolbar(View toolbar) {
        Host host = sHosts.remove(toolbar);
        if (host != null) host.onColorChanged = null;
    }

    /**
     * Maps upstream's visibility requests on {@code ToolbarPhone}: while search is closed,
     * {@code ToolbarPhone} stays {@link View#INVISIBLE} so it never draws over or behind
     * {@code BoneChromeView} and never exposes unfocused {@code url_bar} pixels. While search is
     * active, refuses any upstream race trying to hide {@code ToolbarPhone}.
     */
    public static int toolbarVisibility(View toolbar, int requested) {
        Host host = sHosts.get(toolbar);
        if (host == null) return requested;
        if (host.searchVisible) return View.VISIBLE;
        if (requested == View.VISIBLE) return View.INVISIBLE;
        return requested;
    }

    /**
     * Prevents {@code BrowserControlsManager} (e.g. after scrolling a page down) or toolbar
     * transitions from keeping {@code ToolbarControlContainer} invisible while search is open.
     */
    public static int controlsVisibility(View controls, int requested) {
        if (requested != View.VISIBLE && isSearchVisibleIn(controls.getContext())) {
            return View.VISIBLE;
        }
        return requested;
    }

    /**
     * Whether {@code ToolbarControlContainer} should pass touches through to views behind it
     * because Bone owns the phone toolbar and no upstream control child is currently visible.
     */
    public static boolean passesThroughControlsTouch(
            ViewGroup controls, @Nullable ViewGroup toolbarContainer) {
        Host host = hostFor(controls.getContext());
        if (host == null || host.searchVisible) return false;
        if (toolbarContainer != null) {
            for (int i = 0; i < toolbarContainer.getChildCount(); i++) {
                View child = toolbarContainer.getChildAt(i);
                if (child != null && child.getVisibility() == View.VISIBLE) return false;
            }
        }
        for (int i = 0; i < controls.getChildCount(); i++) {
            View child = controls.getChildAt(i);
            if (child != null
                    && child != toolbarContainer
                    && child.getVisibility() == View.VISIBLE) {
                return false;
            }
        }
        return true;
    }

    /** Whether Bone's search bar is currently visible above the soft keyboard in {@code context}. */
    public static boolean isSearchVisible(Context context) {
        Host host = hostFor(context);
        return host != null && host.searchVisible;
    }

    private static boolean isSearchVisibleIn(Context context) {
        return isSearchVisible(context);
    }

    /** Upstream's address-field colour, forwarded to BoneChromeView for theme/incognito sync. */
    public static void onLocationBarColor(ViewGroup toolbar, int color) {
        Host host = sHosts.get(toolbar);
        if (host == null) return;
        if (host.pillColor == color) return;
        host.pillColor = color;
        if (host.onColorChanged != null) host.onColorChanged.run();
    }

    // ---------------------------------------------------------------------------------------
    // Called from BoneChromeView / BoneSearchController / BoneBrowser.

    /** Shows or hides upstream's ToolbarPhone (visible ONLY while search is active). */
    public static void setSearchVisible(View toolbar, boolean visible) {
        Host host = sHosts.get(toolbar);
        if (host == null) return;
        boolean searchChanged = host.searchVisible != visible;
        host.searchVisible = visible;
        if (visible) {
            // Ensure ToolbarControlContainer and toolbar_container ancestors are visible even if
            // BrowserControlsManager hid them while the page was scrolled.
            var parent = toolbar.getParent();
            for (int depth = 0; depth < 2 && parent instanceof View ancestor; depth++) {
                if (ancestor.getVisibility() != View.VISIBLE) {
                    ancestor.setVisibility(View.VISIBLE);
                }
                if (ancestor.getAlpha() < 1f) ancestor.setAlpha(1f);
                parent = ancestor.getParent();
            }
        }
        toolbar.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
        if (visible) toolbar.setAlpha(1f);
        if (!visible && host.onColorChanged != null) host.onColorChanged.run();
        if (searchChanged) notifyToastClearanceListeners();
    }

    public static void setColorListener(View toolbar, @Nullable Runnable listener) {
        Host host = sHosts.get(toolbar);
        if (host != null) host.onColorChanged = listener;
    }

    /** Last colour reported by upstream's ToolbarPhone (0 if none reported yet). */
    public static int pillColor(View toolbar) {
        Host host = sHosts.get(toolbar);
        return host == null ? 0 : host.pillColor;
    }

    /** Reports BoneChromeView's live bottom clearance so BoneToast never overlaps the dock/pill. */
    public static void setToastClearance(View toolbar, int clearancePx) {
        Host host = sHosts.get(toolbar);
        if (host == null) return;
        int next = Math.max(0, clearancePx);
        if (host.toastClearancePx != next) {
            host.toastClearancePx = next;
            notifyToastClearanceListeners();
        }
    }

    public static void addToastClearanceListener(Runnable listener) {
        sToastClearanceListeners.addIfAbsent(listener);
    }

    public static void removeToastClearanceListener(Runnable listener) {
        sToastClearanceListeners.remove(listener);
    }

    private static void notifyToastClearanceListeners() {
        for (Runnable listener : sToastClearanceListeners) listener.run();
    }

    /** Returns the live bottom clearance (px) for BoneToast in {@code context}'s activity. */
    public static int toastClearance(Context context) {
        Host host = hostFor(context);
        return host == null ? 0 : host.toastClearancePx;
    }

    /**
     * Gesture-nav lift (in px) below the floating dock pill so swipes starting on the dock never
     * collide with Android 15+'s home/app-switch gesture strip. Zero with 3-button navigation.
     */
    public static int gestureLiftFor(View view) {
        WindowInsets insets = view.getRootWindowInsets();
        if (insets == null) return 0;
        int gestures = insets.getInsets(WindowInsets.Type.mandatorySystemGestures()).bottom;
        int nav = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
        var sys = insets.getInsets(WindowInsets.Type.systemGestures());
        boolean gestureNav = gestures > nav || sys.left > 0 || sys.right > 0;
        if (!gestureNav) return 0;
        float density = view.getResources().getDisplayMetrics().density;
        return Math.max(0, gestures - nav) + Math.round(GESTURE_MARGIN_DP * density);
    }
}
