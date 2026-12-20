// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Insets;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.chromium.bone.ui.BoneIconDrawable.Glyph;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** Floating context menu anchored above or below a triggering view. */
@NullMarked
public final class BoneMenu {
    private record Item(Glyph glyph, String label, Runnable action, boolean destructive, boolean dividerBefore) {}

    private static final int EDGE_DP = 14;
    private static final int GAP_DP = 10;

    private final Context mContext;
    private final List<Item> mItems = new ArrayList<>();
    private @Nullable String mHeader;
    private boolean mForceDark, mIncognito;
    private @Nullable Dialog mDialog;
    private @Nullable LinearLayout mCard;
    private @Nullable View mScrim;
    private boolean mDismissing;

    public BoneMenu(Context ctx) { mContext = ctx; }

    public BoneMenu forceDark(boolean v) { mForceDark = v; return this; }
    public BoneMenu incognito(boolean v) { mIncognito = v; return this; }
    public BoneMenu header(@Nullable String h) { mHeader = h; return this; }

    public BoneMenu add(Glyph glyph, String label, Runnable action) {
        return add(glyph, label, action, false, false);
    }

    public BoneMenu add(Glyph glyph, String label, Runnable action, boolean destructive, boolean dividerBefore) {
        mItems.add(new Item(glyph, label, action, destructive, dividerBefore));
        return this;
    }

    public void show(View anchor) {
        if (mItems.isEmpty()) return;
        if (mContext instanceof Activity a && (a.isFinishing() || a.isDestroyed())) return;
        BoneTheme t = BoneTheme.of(mContext, mForceDark || BoneTheme.isNightMode(mContext), mIncognito);
        FrameLayout root = new FrameLayout(mContext);
        mScrim = new View(mContext);
        mScrim.setBackgroundColor(t.scrimMenu);
        mScrim.setAlpha(0f);
        mScrim.setOnClickListener(v -> dismissAnimated(null));
        root.addView(mScrim, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout card = BoneUiKit.col(mContext);
        mCard = card;
        card.setPadding(0, t.dp(6), 0, t.dp(6));
        card.setBackground(BoneUiKit.roundedRect(t.menuBg, t.surfaceBorder, t.hairlinePx(), t.dp(18)));
        card.setElevation(t.dp(18));
        card.setClipToOutline(true);
        card.setAlpha(0f);

        if (mHeader != null && !mHeader.isEmpty()) {
            TextView h = BoneUiKit.singleLine(mContext, mHeader, 12f, t.subInk, BoneTheme.TYPE_MEDIUM);
            h.setPaddingRelative(t.dp(16), t.dp(6), t.dp(16), t.dp(6));
            card.addView(h, BoneUiKit.lp(-1, -2));
            card.addView(BoneUiKit.divider(mContext, t, 0));
        }

        ScrollView scroll = new ScrollView(mContext);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout list = BoneUiKit.col(mContext);
        for (int i = 0; i < mItems.size(); i++) {
            Item it = mItems.get(i);
            if (it.dividerBefore && i > 0) list.addView(BoneUiKit.divider(mContext, t, 0));
            int ink = it.destructive ? t.destructive : t.ink;
            LinearLayout row = BoneUiKit.row(mContext, Gravity.CENTER_VERTICAL);
            row.setPaddingRelative(t.dp(16), t.dp(12), t.dp(16), t.dp(12));
            row.setClickable(true);
            row.setFocusable(true);
            row.setBackground(BoneUiKit.rippleRow(t.ripple));
            LinearLayout.LayoutParams iLp = BoneUiKit.lp(t.dp(20), t.dp(20));
            iLp.setMarginEnd(t.dp(12));
            row.addView(BoneUiKit.iconView(mContext, t, it.glyph, 18f, 1.85f, ink), iLp);
            row.addView(BoneUiKit.singleLine(mContext, it.label, 14.5f, ink, BoneTheme.TYPE_MEDIUM));
            row.setOnClickListener(v -> dismissAnimated(it.action));
            list.addView(row, BoneUiKit.lp(-1, -2));
        }
        scroll.addView(list, new FrameLayout.LayoutParams(-1, -2));
        card.addView(scroll, BoneUiKit.lp(-1, -2));

        View hostRoot = anchor.getRootView();
        int sw = hostRoot.getWidth() > 0 ? hostRoot.getWidth() : mContext.getResources().getDisplayMetrics().widthPixels;
        int sh = hostRoot.getHeight() > 0 ? hostRoot.getHeight() : mContext.getResources().getDisplayMetrics().heightPixels;
        WindowInsets in = anchor.getRootWindowInsets();
        Insets sys = in != null
                ? in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime())
                : Insets.NONE;
        int edge = t.dp(EDGE_DP), gap = t.dp(GAP_DP);
        int leftBound = sys.left + edge, rightBound = sw - sys.right - edge;
        int topBound = sys.top + edge, bottomBound = sh - sys.bottom - edge;
        int availW = Math.max(t.dp(180), rightBound - leftBound);
        int availH = Math.max(t.dp(120), bottomBound - topBound);

        int maxW = Math.min(t.dp(280), availW);
        card.measure(
                View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(availH, View.MeasureSpec.AT_MOST));
        int mw = Math.max(card.getMeasuredWidth(), Math.min(t.dp(216), maxW));
        int mh = Math.min(card.getMeasuredHeight(), availH);

        int[] loc = new int[2];
        anchor.getLocationInWindow(loc);
        int anchorCx = loc[0] + anchor.getWidth() / 2;
        int x = Math.max(leftBound, Math.min(anchorCx - mw / 2, rightBound - mw));
        boolean above = loc[1] - gap - mh >= topBound || loc[1] > (topBound + bottomBound) / 2;
        int y = above
                ? Math.max(topBound, loc[1] - gap - mh)
                : Math.min(bottomBound - mh, loc[1] + anchor.getHeight() + gap);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(mw, mh, Gravity.TOP | Gravity.LEFT);
        lp.leftMargin = x;
        lp.topMargin = y;
        root.addView(card, lp);
        card.setPivotX(Math.max(t.dp(20), Math.min(mw - t.dp(20), anchorCx - x)));
        card.setPivotY(above ? mh : 0f);
        card.setScaleX(0.92f);
        card.setScaleY(0.92f);

        mDialog = BoneUiKit.createDialog(
                mContext, root, t.dark, WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING,
                () -> dismissAnimated(null), null);
        mDialog.show();
        animate(true, null);
    }

    public void dismiss() {
        mDismissing = true;
        BoneUiKit.dismissQuietly(mDialog);
    }

    private void dismissAnimated(@Nullable Runnable after) {
        if (mDismissing) return;
        mDismissing = true;
        animate(false, () -> {
            BoneUiKit.dismissQuietly(mDialog);
            if (after != null) after.run();
        });
    }

    private void animate(boolean show, @Nullable Runnable onEnd) {
        long dur = show ? 130L : 95L;
        if (mScrim != null) mScrim.animate().alpha(show ? 1f : 0f).setDuration(dur).start();
        if (mCard != null) {
            mCard.animate()
                    .alpha(show ? 1f : 0f)
                    .scaleX(show ? 1f : 0.94f)
                    .scaleY(show ? 1f : 0.94f)
                    .setDuration(dur)
                    .setInterpolator(new DecelerateInterpolator(2f))
                    .withEndAction(onEnd)
                    .start();
        } else if (onEnd != null) {
            onEnd.run();
        }
    }
}
