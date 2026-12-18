// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.chromium.build.annotations.NullMarked;

import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Bone's custom floating liquid-glass toast/snackbar treatment, hooked cleanly into Chromium's
 * {@code SnackbarView}.
 *
 * <p>Replaces Chrome's boxy bottom-edge rectangle with a compact monochrome frosted-glass pill
 * anchored safely above Bone's floating dock and domain pill (never covering the dock and never
 * crowding the top status bar).
 */
@NullMarked
public final class BoneToast {
    private static final int GLASS_BG = 0xF218181F;
    private static final int GLASS_RIM = 0x22FFFFFF;
    private static final int ACTION_FILL = 0x1FFFFFFF;
    private static final int TEXT_COLOR = 0xFFF4F4F6;
    private static final int ACTION_TEXT_COLOR = 0xFFFFFFFF;
    private static final WeakHashMap<ViewGroup, Boolean> sWired = new WeakHashMap<>();
    private static final WeakHashMap<ViewGroup, Boolean> sAttached = new WeakHashMap<>();
    private static final CopyOnWriteArrayList<Runnable> sVisibilityListeners =
            new CopyOnWriteArrayList<>();

    private BoneToast() {}

    public static boolean isAnyShowing() {
        for (ViewGroup v : sAttached.keySet()) {
            if (v != null && v.isAttachedToWindow() && v.getVisibility() == View.VISIBLE) {
                return true;
            }
        }
        return false;
    }

    public static void addVisibilityListener(Runnable listener) {
        sVisibilityListeners.addIfAbsent(listener);
    }

    public static void removeVisibilityListener(Runnable listener) {
        sVisibilityListeners.remove(listener);
    }

    private static void notifyVisibilityChanged() {
        for (Runnable listener : sVisibilityListeners) listener.run();
    }

    /** Applies Bone's clean dark capsule styling to a Chromium SnackbarView. */
    public static void style(
            ViewGroup container, ViewGroup card, TextView message, TextView action) {
        Context context = container.getContext();
        if (!BoneBar.isInstalledIn(context)) return;
        float dp = context.getResources().getDisplayMetrics().density;
        boolean hasAction = action.getVisibility() == View.VISIBLE;

        GradientDrawable base = new GradientDrawable();
        base.setShape(GradientDrawable.RECTANGLE);
        base.setCornerRadius(22f * dp);
        base.setColor(GLASS_BG);
        base.setStroke(Math.max(1, Math.round(0.75f * dp)), GLASS_RIM);

        card.setBackground(base);
        card.setMinimumHeight(Math.round(44f * dp));
        card.setElevation(12f * dp);
        card.setTranslationZ(0f);
        container.setElevation(12f * dp);
        container.setTranslationZ(0f);
        card.setClipToOutline(true);
        card.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        int h = view.getHeight();
                        outline.setRoundRect(
                                0, 0, view.getWidth(), h, Math.min(h / 2f, 22f * dp));
                    }
                });

        int padStart = Math.round(18f * dp);
        int padEnd = hasAction ? Math.round(8f * dp) : padStart;
        int padV = Math.round(8f * dp);
        card.setPaddingRelative(padStart, padV, padEnd, padV);

        message.setTextColor(TEXT_COLOR);
        message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        message.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        message.setMaxLines(2);
        message.setEllipsize(TextUtils.TruncateAt.END);
        message.setPaddingRelative(0, 0, hasAction ? Math.round(10f * dp) : 0, 0);
        // floating_snackbar.xml gives snackbar_message width=0dp, weight=1, and large margins;
        // inside a wrap_content LinearLayout a 0dp weighted child collapses to zero width.
        if (message.getLayoutParams() instanceof LinearLayout.LayoutParams msgLp) {
            msgLp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
            msgLp.weight = 0f;
            msgLp.gravity = Gravity.CENTER_VERTICAL;
            msgLp.topMargin = 0;
            msgLp.bottomMargin = 0;
            msgLp.setMarginStart(0);
            msgLp.setMarginEnd(0);
            message.setLayoutParams(msgLp);
        }

        if (hasAction) {
            GradientDrawable pill = new GradientDrawable();
            pill.setShape(GradientDrawable.RECTANGLE);
            pill.setCornerRadius(999f * dp);
            pill.setColor(ACTION_FILL);
            action.setBackground(pill);
            action.setTextColor(ACTION_TEXT_COLOR);
            action.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            action.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            action.setAllCaps(false);
            int aH = Math.round(14f * dp);
            int aV = Math.round(6f * dp);
            action.setPaddingRelative(aH, aV, aH, aV);
            action.setMinWidth(0);
            action.setMinimumWidth(0);
            action.setMinHeight(Math.round(32f * dp));
            action.setMinimumHeight(Math.round(32f * dp));
            if (action.getLayoutParams() instanceof LinearLayout.LayoutParams actLp) {
                actLp.gravity = Gravity.CENTER_VERTICAL;
                actLp.topMargin = 0;
                actLp.bottomMargin = 0;
                actLp.setMarginStart(0);
                actLp.setMarginEnd(0);
                action.setLayoutParams(actLp);
            }
        }

        // In Chromium 160 floating_snackbar.xml, container == card; only strip an outer wrapper.
        if (container != card) {
            container.setBackground(null);
            container.setPadding(0, 0, 0, 0);
        }

        int screenW = context.getResources().getDisplayMetrics().widthPixels;
        applyMaxMessageWidth(card, screenW, dp);
        wireLiveReposition(container);
    }

    private static void wireLiveReposition(ViewGroup container) {
        if (sWired.put(container, Boolean.TRUE) != null) return;
        Runnable reposition =
                () -> {
                    if (!container.isAttachedToWindow()) return;
                    if (container.getParent() instanceof ViewGroup parent
                            && container.getLayoutParams() instanceof FrameLayout.LayoutParams lp) {
                        position(parent, container, lp);
                    }
                };
        container.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {
                        sAttached.put(container, Boolean.TRUE);
                        BoneBar.addToastClearanceListener(reposition);
                        notifyVisibilityChanged();
                        v.post(reposition);
                    }

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        sAttached.remove(container);
                        BoneBar.removeToastClearanceListener(reposition);
                        notifyVisibilityChanged();
                    }
                });
        if (container.isAttachedToWindow()) {
            sAttached.put(container, Boolean.TRUE);
            BoneBar.addToastClearanceListener(reposition);
            notifyVisibilityChanged();
        }
        container.setOnApplyWindowInsetsListener(
                (v, insets) -> {
                    v.post(reposition);
                    return v.onApplyWindowInsets(insets);
                });
    }

    /**
     * Positions the floating toast pill safely above Bone's floating dock + URL pill (or above the
     * search bar when the keyboard is open), centered horizontally at compact wrap-content width.
     */
    public static boolean position(
            ViewGroup parent, ViewGroup container, FrameLayout.LayoutParams lp) {
        Context context = container.getContext();
        if (!BoneBar.isInstalledIn(context)) return false;
        float dp = context.getResources().getDisplayMetrics().density;

        int imeBottom = 0;
        int navBottom = 0;
        WindowInsets insets = container.getRootWindowInsets();
        if (insets != null) {
            imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom;
            navBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
        }

        int[] loc = new int[2];
        parent.getLocationInWindow(loc);
        int parentBottom = loc[1] + parent.getHeight();
        int windowBottom = container.getRootView().getHeight();
        int alreadyLifted = windowBottom > 0 ? Math.max(0, windowBottom - parentBottom) : 0;

        int bottomMargin;
        if (imeBottom > navBottom) {
            // Keyboard open: position deliberately above the search pill ONLY when Bone Search is
            // visible, and directly above the keyboard top when typing into a web page form.
            int imeOverlap = Math.max(0, imeBottom - alreadyLifted);
            int aboveIme =
                    BoneBar.isSearchVisible(context)
                            ? Math.round((BoneBar.PILL_DP + 14f) * dp)
                            : Math.round(12f * dp);
            bottomMargin = imeOverlap + aboveIme;
        } else {
            // Browsing, hidden dock, or switcher: hover 12dp above the active bottom chrome.
            int clearanceFromWindow = BoneBar.toastClearance(context);
            if (clearanceFromWindow <= 0) {
                clearanceFromWindow = navBottom + BoneBar.gestureLiftFor(container);
            }
            bottomMargin = Math.max(0, clearanceFromWindow - alreadyLifted) + Math.round(12f * dp);
        }

        // Prevent wrap_content BottomContainer from clipping the toast's elevation shadow.
        parent.setClipChildren(false);
        parent.setClipToPadding(false);

        // Never allow a toast to climb into the upper half / off-screen on compact viewports.
        // Clamp against the full window height minus alreadyLifted (NOT parent.getHeight(),
        // because BottomContainer is wrap_content and grows to fit lp.bottomMargin).
        int windowH =
                windowBottom > 0
                        ? windowBottom
                        : context.getResources().getDisplayMetrics().heightPixels;
        if (windowH > 0) {
            int maxBottom =
                    Math.max(Math.round(12f * dp), windowH - alreadyLifted - Math.round(160f * dp));
            bottomMargin = Math.min(bottomMargin, maxBottom);
        }

        int sideMargin = Math.round(20f * dp);
        int targetGravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
        int targetWidth = FrameLayout.LayoutParams.WRAP_CONTENT;

        int availW =
                parent.getWidth() > 0
                        ? parent.getWidth()
                        : context.getResources().getDisplayMetrics().widthPixels;
        applyMaxMessageWidth(container, availW, dp);

        boolean changed =
                lp.width != targetWidth
                        || lp.gravity != targetGravity
                        || lp.bottomMargin != bottomMargin
                        || lp.getMarginStart() != sideMargin
                        || lp.getMarginEnd() != sideMargin
                        || lp.leftMargin != sideMargin
                        || lp.rightMargin != sideMargin;
        if (changed) {
            lp.width = targetWidth;
            lp.gravity = targetGravity;
            lp.bottomMargin = bottomMargin;
            lp.leftMargin = sideMargin;
            lp.rightMargin = sideMargin;
            lp.setMarginStart(sideMargin);
            lp.setMarginEnd(sideMargin);
            container.setLayoutParams(lp);
        }
        return true;
    }

    /** Caps the message TextView width so long messages never push the action button off-screen. */
    private static void applyMaxMessageWidth(ViewGroup container, int availW, float dp) {
        if (availW <= 0) return;
        int sideMargin = Math.round(20f * dp);
        int maxPillW = Math.min(Math.round(420f * dp), Math.max(0, availW - 2 * sideMargin));
        int chromeW = container.getPaddingStart() + container.getPaddingEnd();
        TextView message = null;
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            if (child.getVisibility() == View.GONE) continue;
            if (child instanceof TextView tv && !(child instanceof Button)) {
                message = tv;
                continue;
            }
            child.measure(
                    View.MeasureSpec.makeMeasureSpec(maxPillW, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            chromeW += child.getMeasuredWidth();
            if (child.getLayoutParams() instanceof ViewGroup.MarginLayoutParams mlp) {
                chromeW += mlp.getMarginStart() + mlp.getMarginEnd();
            }
        }
        if (message != null) {
            message.setMaxWidth(Math.max(Math.round(96f * dp), maxPillW - chromeW));
        }
    }
}
