// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.Outline;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.chromium.bone.ui.BoneTheme;
import org.chromium.bone.ui.BoneUiKit;
import org.chromium.build.annotations.NullMarked;

import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Floating frosted-glass snackbar pill anchored above Bone's floating dock or keyboard. */
@NullMarked
public final class BoneToast {
    private static final float RADIUS_DP = 22f;
    private static final WeakHashMap<ViewGroup, Boolean> sWired = new WeakHashMap<>();
    private static final WeakHashMap<ViewGroup, Boolean> sAttached = new WeakHashMap<>();
    private static final CopyOnWriteArrayList<Runnable> sListeners = new CopyOnWriteArrayList<>();

    private BoneToast() {}

    public static boolean isAnyShowing() {
        for (ViewGroup v : sAttached.keySet()) {
            if (v != null && v.isAttachedToWindow() && v.getVisibility() == View.VISIBLE) return true;
        }
        return false;
    }

    public static void addVisibilityListener(Runnable l) { sListeners.addIfAbsent(l); }
    public static void removeVisibilityListener(Runnable l) { sListeners.remove(l); }
    private static void notifyListeners() { for (Runnable l : sListeners) l.run(); }

    private static void track(ViewGroup container) {
        if (sWired.containsKey(container)) {
            if (container.isAttachedToWindow()) { sAttached.put(container, Boolean.TRUE); notifyListeners(); }
            return;
        }
        sWired.put(container, Boolean.TRUE);
        if (container.isAttachedToWindow()) { sAttached.put(container, Boolean.TRUE); notifyListeners(); }
        container.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { sAttached.put(container, Boolean.TRUE); notifyListeners(); }
            @Override public void onViewDetachedFromWindow(View v) { sAttached.remove(container); notifyListeners(); }
        });
    }

    public static void style(ViewGroup container, ViewGroup card, TextView msg, TextView action) {
        Context ctx = container.getContext();
        if (!BoneBar.isInstalledIn(ctx)) return;
        track(container);
        BoneTheme t = BoneTheme.resolve(ctx, BoneBar.isIncognito(ctx));
        float dp = t.dp;
        boolean hasAct = action.getVisibility() == View.VISIBLE && !TextUtils.isEmpty(action.getText());
        if (!hasAct && action.getVisibility() == View.VISIBLE) action.setVisibility(View.GONE);

        float rad = RADIUS_DP * dp;
        card.setBackground(BoneUiKit.roundedRect(t.toastBg, t.toastRim, t.hairlinePx(), rad));
        card.setMinimumHeight(t.dp(44));
        card.setElevation(t.dp(12));
        card.setTranslationZ(0f);
        if (card instanceof LinearLayout ll) ll.setGravity(Gravity.CENTER_VERTICAL);
        card.setClipToOutline(true);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Math.min(rad, v.getHeight() * 0.5f));
            }
        });
        if (container != card) {
            container.setElevation(t.dp(12));
            container.setTranslationZ(0f);
            container.setBackground(null);
            container.setPadding(0, 0, 0, 0);
        }

        // Fresh LayoutParams on every child eliminates inherited XML relative margins
        // (e.g. floating_snackbar.xml's 24dp marginStart on message and -12dp marginEnd on profile icon).
        for (int i = 0; i < card.getChildCount(); i++) {
            View c = card.getChildAt(i);
            if (c instanceof ImageView) {
                LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(t.dp(24), t.dp(24));
                ip.gravity = Gravity.CENTER_VERTICAL;
                ip.setMargins(0, 0, 0, 0);
                ip.setMarginStart(0);
                ip.setMarginEnd(t.dp(10));
                c.setLayoutParams(ip);
            }
        }

        int padS = t.dp(16);
        int padE = hasAct ? t.dp(8) : padS;
        int padV = t.dp(8);
        card.setPaddingRelative(padS, padV, padE, padV);

        msg.setTextColor(0xFFF5F5F8);
        msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        msg.setTypeface(BoneTheme.TYPE_MEDIUM);
        msg.setLetterSpacing(0f);
        msg.setLineSpacing(0f, 1f);
        msg.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        msg.setMaxLines(Math.min(Math.max(msg.getMaxLines(), 2), 3));
        msg.setEllipsize(TextUtils.TruncateAt.END);
        msg.setPaddingRelative(0, 0, 0, 0);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-2, -2);
        mp.gravity = Gravity.CENTER_VERTICAL;
        mp.setMargins(0, 0, 0, 0);
        mp.setMarginStart(0);
        mp.setMarginEnd(0);
        msg.setLayoutParams(mp);

        if (hasAct) {
            action.setBackground(BoneUiKit.ripple(t.toastActionBg, 0, 0, 999f * dp, 0x33FFFFFF));
            action.setTextColor(0xFFFFFFFF);
            action.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            action.setTypeface(BoneTheme.TYPE_MEDIUM_BOLD);
            action.setLetterSpacing(0f);
            action.setAllCaps(false);
            action.setSingleLine(true);
            action.setEllipsize(TextUtils.TruncateAt.END);
            action.setGravity(Gravity.CENTER);
            int ah = t.dp(14), av = t.dp(5), mh = t.dp(30);
            action.setPaddingRelative(ah, av, ah, av);
            action.setMinWidth(0);
            action.setMinimumWidth(0);
            action.setMinHeight(mh);
            action.setMinimumHeight(mh);
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-2, -2);
            ap.gravity = Gravity.CENTER_VERTICAL;
            ap.setMargins(0, 0, 0, 0);
            ap.setMarginStart(t.dp(10));
            ap.setMarginEnd(0);
            action.setLayoutParams(ap);
        }

        int availW = ctx.getResources().getDisplayMetrics().widthPixels;
        applyMaxMessageWidth(card, availW, t.dp(20), t.dp(20), dp);
    }

    /** Short lift + fade-in so the toast never slides across the dock or switcher footer. */
    public static boolean animateShow(ViewGroup container) {
        if (!BoneBar.isInstalledIn(container.getContext())) return false;
        float dp = container.getResources().getDisplayMetrics().density;
        container.setAlpha(0f);
        container.setTranslationY(14f * dp);
        container.setScaleX(0.97f);
        container.setScaleY(0.97f);
        container.animate()
                .alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(180L)
                .setInterpolator(new DecelerateInterpolator(2f))
                .start();
        return true;
    }

    /** Short drop + fade-out animator for dismiss when not swiped horizontally. */
    public static boolean playDismissAnimator(ViewGroup container, AnimatorSet set) {
        if (!BoneBar.isInstalledIn(container.getContext())) return false;
        float dp = container.getResources().getDisplayMetrics().density;
        set.playTogether(
                ObjectAnimator.ofFloat(container, View.TRANSLATION_Y, 12f * dp),
                ObjectAnimator.ofFloat(container, View.ALPHA, 0f));
        return true;
    }

    public static boolean position(ViewGroup parent, ViewGroup container, FrameLayout.LayoutParams lp) {
        return position(parent, container, lp, false);
    }

    public static boolean position(ViewGroup parent, ViewGroup container, FrameLayout.LayoutParams lp, boolean fullscreen) {
        Context ctx = container.getContext();
        if (!BoneBar.isInstalledIn(ctx)) return false;
        float dp = ctx.getResources().getDisplayMetrics().density;
        WindowInsets in = container.getRootWindowInsets();
        if (in == null) in = parent.getRootWindowInsets();
        int ime = in != null ? in.getInsets(WindowInsets.Type.ime()).bottom : 0;
        BoneBar.DockInsets di = BoneBar.dockInsets(parent);

        int[] loc = new int[2];
        parent.getLocationInWindow(loc);
        int winH = parent.getRootView().getHeight();
        int lifted = winH > 0 ? Math.max(0, winH - (loc[1] + parent.getHeight())) : 0;

        int clearance;
        if (ime > di.navBottom()) {
            clearance = ime + Math.round((BoneBar.isSearchVisible(ctx) ? BoneBar.PILL_DP + 14f : 12f) * dp);
        } else if (fullscreen) {
            clearance = di.navBottom() + Math.round(14f * dp);
        } else {
            clearance = di.totalBottom() + Math.round((BoneBar.PILL_DP + 14f) * dp);
        }
        int botM = Math.max(Math.round(12f * dp), clearance - lifted);
        if (winH > 0) botM = Math.min(botM, Math.max(Math.round(12f * dp), winH - lifted - Math.round(160f * dp)));

        parent.setClipChildren(false);
        parent.setClipToPadding(false);
        int sideBase = Math.round(20f * dp);
        int sideL = sideBase + di.sideLeft();
        int sideR = sideBase + di.sideRight();
        int availW = parent.getWidth() > 0 ? parent.getWidth() : ctx.getResources().getDisplayMetrics().widthPixels;
        ViewGroup card = container.getChildCount() > 0 && container.getChildAt(0) instanceof ViewGroup vg ? vg : container;
        applyMaxMessageWidth(card, availW, sideL, sideR, dp);

        int grav = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
        if (lp.width != -2 || lp.gravity != grav || lp.topMargin != 0 || lp.bottomMargin != botM
                || lp.leftMargin != sideL || lp.rightMargin != sideR
                || lp.getMarginStart() != sideL || lp.getMarginEnd() != sideR) {
            lp.width = -2;
            lp.gravity = grav;
            lp.setMargins(sideL, 0, sideR, botM);
            lp.setMarginStart(sideL);
            lp.setMarginEnd(sideR);
            container.setLayoutParams(lp);
        }
        return true;
    }

    private static void applyMaxMessageWidth(ViewGroup card, int availW, int sideL, int sideR, float dp) {
        if (availW <= 0) return;
        int maxPillW = Math.min(Math.round(380f * dp), Math.max(0, availW - sideL - sideR));
        int chromeW = card.getPaddingStart() + card.getPaddingEnd();
        TextView msg = null;
        for (int i = 0; i < card.getChildCount(); i++) {
            View c = card.getChildAt(i);
            if (c.getVisibility() == View.GONE) continue;
            if (c instanceof TextView tv && !(c instanceof Button)) { msg = tv; continue; }
            int unspec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            c.measure(unspec, unspec);
            chromeW += c.getMeasuredWidth();
            if (c.getLayoutParams() instanceof ViewGroup.MarginLayoutParams mlp) {
                chromeW += mlp.getMarginStart() + mlp.getMarginEnd();
            }
        }
        if (msg != null) {
            int msgMargins = msg.getLayoutParams() instanceof ViewGroup.MarginLayoutParams mlp
                    ? mlp.getMarginStart() + mlp.getMarginEnd() : 0;
            int want = Math.max(Math.round(88f * dp), maxPillW - chromeW - msgMargins);
            if (msg.getMaxWidth() != want) msg.setMaxWidth(want);
        }
    }
}
