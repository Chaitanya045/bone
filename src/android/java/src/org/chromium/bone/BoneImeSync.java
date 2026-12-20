// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.view.View;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.util.WeakHashMap;

/** Bridges 120Hz WindowInsetsAnimation IME progress into ToolbarPositionController. */
@NullMarked
public final class BoneImeSync {
    private static final class State {
        @Nullable Runnable updater;
        int overrideHeight = -1;
    }

    private static final WeakHashMap<View, State> sStates = new WeakHashMap<>();

    private BoneImeSync() {}

    public static void bindOffsetUpdater(View controls, Runnable updater) {
        sStates.computeIfAbsent(controls, k -> new State()).updater = updater;
    }

    public static int keyboardLift(View controls, int rootImeBottom) {
        State st = sStates.get(controls);
        int ime = st != null && st.overrideHeight >= 0 ? st.overrideHeight : rootImeBottom;
        if (ime <= 0) return 0;
        View root = controls.getRootView();
        View parent = controls.getParent() instanceof View p ? p : controls;
        int[] loc = new int[2];
        parent.getLocationInWindow(loc);
        int bottom = controls.getHeight() > 0 ? loc[1] + controls.getBottom() : loc[1] + parent.getHeight();
        int winH = root != null ? root.getHeight() : 0;
        return Math.max(0, ime - (winH > 0 ? Math.max(0, winH - bottom) : 0));
    }

    public static void setOverrideHeight(View controls, int heightPx) {
        State st = sStates.computeIfAbsent(controls, k -> new State());
        int clamped = Math.max(0, heightPx);
        if (st.overrideHeight == clamped) return;
        st.overrideHeight = clamped;
        if (st.updater != null) st.updater.run();
    }

    public static void clearOverride(View controls) {
        State st = sStates.get(controls);
        if (st == null) return;
        st.overrideHeight = -1;
        if (st.updater != null) st.updater.run();
    }

    public static void refresh(View controls) {
        State st = sStates.get(controls);
        if (st != null && st.updater != null) st.updater.run();
    }

    public static void unbind(View controls) { sStates.remove(controls); }
}
