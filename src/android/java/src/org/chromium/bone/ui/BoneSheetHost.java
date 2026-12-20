// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Insets;
import android.graphics.Outline;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import org.chromium.bone.BoneBar;
import org.chromium.bone.motion.BoneMotion;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.util.function.Function;

/**
 * Unified spring-driven modal sheet host (bottom-docked, dock-anchored expandable, or floating)
 * with an embedded height-locked {@link PageStack} for zero-overlap side-by-side sub-pages.
 */
@NullMarked
public final class BoneSheetHost {
    /** Page mountable standalone in {@link BoneSheetHost} or pushed in {@link PageStack}. */
    public interface Page {
        View view();
        default @Nullable ScrollView scrollView() { return null; }
        default void setBottomPadding(int bottomPx) {}
        default void setHorizontalPadding(int leftPx, int rightPx) {}
        default void hideKeyboard() {}
        default void destroy() {}
    }

    /** Lifecycle & pose hooks supplied by the sheet's owner. */
    public interface Delegate {
        default @Nullable ScrollView activeScrollView() { return null; }
        default int sourceDockScreenY() { return -1; }
        default int dockTopInSheetPx() { return 0; }
        default boolean isDockAnchored() { return false; }
        default boolean allowExpandDrag() { return true; }
        default float maxExpandPx() { return 0f; }
        default void onPoseChanged(BoneMotion.SheetPose pose, float sheetY, float maxExpandPx) {}
        default void onInsetsChanged(int sideL, int sideR, int navB, int imeB) {}
        default void onDockHandoff(boolean handedOff) {}
        default boolean onBackPressed() { return false; }
        default void onBeforeDismiss() {}
        default void onDismissed() {}
    }

    /** Zero-overlap full-width side-by-side sub-page viewport locked to Home's exact height. */
    public static final class PageStack extends FrameLayout {
        private static final PathInterpolator EASE = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
        private final View mHome;
        private final Runnable mOnChange;
        private @Nullable Page mSub;
        private boolean mPopping;
        private int mPadL, mPadR, mPadB;

        public PageStack(Context ctx, View home, Runnable onChange) {
            super(ctx);
            mHome = home;
            mOnChange = onChange;
            setClipChildren(true);
            setClipToPadding(true);
            addView(home, new FrameLayout.LayoutParams(-1, -2));
        }

        public boolean hasSubPage() { return mSub != null; }
        public boolean isAtHome() { return mSub == null; }
        public @Nullable ScrollView activeScrollView(@Nullable ScrollView homeScroll) {
            return mSub != null && !mPopping ? mSub.scrollView() : homeScroll;
        }

        public void setPaddingMetrics(int sideL, int sideR, int bottomPx) {
            mPadL = sideL; mPadR = sideR; mPadB = bottomPx;
            if (mSub != null) { mSub.setHorizontalPadding(sideL, sideR); mSub.setBottomPadding(bottomPx); }
        }

        public void setActiveBottomPadding(int bottomPx) {
            if (bottomPx == mPadB) return;
            mPadB = bottomPx;
            if (mSub != null) mSub.setBottomPadding(bottomPx);
        }

        public void hideActiveKeyboard() { if (mSub != null) mSub.hideKeyboard(); }

        public void push(Page page) {
            destroy();
            mSub = page;
            View v = page.view();
            page.setHorizontalPadding(mPadL, mPadR);
            page.setBottomPadding(mPadB);
            addView(v, new FrameLayout.LayoutParams(-1, -1));
            float w = widthOrScreen();
            v.setTranslationX(w);
            mHome.setVisibility(View.VISIBLE);
            mHome.setTranslationX(0f);
            mOnChange.run();
            v.post(() -> {
                if (mSub != page || mPopping) return;
                float sw = widthOrScreen();
                v.setTranslationX(sw);
                mHome.animate().translationX(-sw).setDuration(230L).setInterpolator(EASE).start();
                v.animate().translationX(0f).setDuration(230L).setInterpolator(EASE)
                        .withEndAction(() -> {
                            if (mSub == page && !mPopping) mHome.setVisibility(View.INVISIBLE);
                        }).start();
            });
        }

        public boolean pop() {
            if (mPopping) return true;
            Page out = mSub;
            if (out == null) return false;
            mPopping = true;
            out.hideKeyboard();
            float w = widthOrScreen();
            mHome.setVisibility(View.VISIBLE);
            if (mHome instanceof ScrollView sv) sv.scrollTo(0, 0);
            mHome.animate().cancel();
            out.view().animate().cancel();
            mHome.animate().translationX(0f).setDuration(210L).setInterpolator(EASE).start();
            out.view().animate().translationX(w).setDuration(210L).setInterpolator(EASE)
                    .withEndAction(() -> {
                        if (mSub == out) { removeView(out.view()); out.destroy(); mSub = null; }
                        mPopping = false;
                        mHome.setTranslationX(0f);
                        mHome.setVisibility(View.VISIBLE);
                        mOnChange.run();
                    }).start();
            return true;
        }

        public void destroy() {
            mHome.animate().cancel();
            if (mSub != null) {
                mSub.view().animate().cancel();
                removeView(mSub.view());
                mSub.destroy();
                mSub = null;
            }
            mPopping = false;
        }

        private float widthOrScreen() {
            return getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            if (getChildCount() == 0) { super.onMeasure(wSpec, hSpec); return; }
            View home = getChildAt(0);
            measureChildWithMargins(home, wSpec, 0, hSpec, 0);
            int w = MeasureSpec.getMode(wSpec) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(wSpec) : home.getMeasuredWidth();
            int h = home.getMeasuredHeight();
            int hm = MeasureSpec.getMode(hSpec);
            if (hm == MeasureSpec.AT_MOST) h = Math.min(h, MeasureSpec.getSize(hSpec));
            else if (hm == MeasureSpec.EXACTLY) h = MeasureSpec.getSize(hSpec);
            int ew = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
            int eh = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY);
            for (int i = 1; i < getChildCount(); i++) getChildAt(i).measure(ew, eh);
            setMeasuredDimension(w, h);
        }
    }

    public static BoneSheetHost showStandalonePage(
            Context ctx, BoneTheme t, Function<BoneSheetHost, Page> factory, @Nullable Runnable onDismissed) {
        Page[] holder = new Page[1];
        BoneSheetHost host = new BoneSheetHost(ctx, t, false, false, true, new Delegate() {
            @Override public @Nullable ScrollView activeScrollView() { return holder[0] != null ? holder[0].scrollView() : null; }
            @Override public void onInsetsChanged(int sideL, int sideR, int navB, int imeB) {
                if (holder[0] == null) return;
                holder[0].setHorizontalPadding(sideL, sideR);
                holder[0].setBottomPadding((imeB > 0 ? 0 : navB) + t.dp(20));
                int sh = ctx.getResources().getDisplayMetrics().heightPixels;
                int avail = Math.max(t.dp(240), sh - imeB - t.dp(72));
                int wantH = Math.min(Math.round(sh * 0.84f), avail);
                View v = holder[0].view();
                if (v.getLayoutParams() instanceof LinearLayout.LayoutParams lp && lp.height != wantH) {
                    lp.height = wantH;
                    v.setLayoutParams(lp);
                }
            }
            @Override public void onBeforeDismiss() { if (holder[0] != null) holder[0].hideKeyboard(); }
            @Override public void onDismissed() {
                if (holder[0] != null) holder[0].destroy();
                if (onDismissed != null) onDismissed.run();
            }
        });
        holder[0] = factory.apply(host);
        int maxH = Math.round(ctx.getResources().getDisplayMetrics().heightPixels * 0.84f);
        host.sheetContainer().addView(holder[0].view(), BoneUiKit.lp(-1, maxH));
        host.show();
        return host;
    }

    public static BoneSheetHost showSimpleSheet(Context ctx, BoneTheme t, View content) {
        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.addView(content, new FrameLayout.LayoutParams(-1, -2));
        BoneSheetHost host = new BoneSheetHost(ctx, t, false, false, true, new Delegate() {
            @Override public @Nullable ScrollView activeScrollView() { return sv; }
            @Override public void onInsetsChanged(int sideL, int sideR, int navB, int imeB) {
                content.setPadding(sideL, t.dp(4), sideR, Math.max(navB, imeB) + t.dp(20));
            }
        });
        host.sheetContainer().addView(sv, BoneUiKit.lp(-1, -2));
        host.show();
        return host;
    }

    private final Context mContext;
    private final BoneTheme mTheme;
    private final boolean mDockAnchoredMode;
    private final boolean mFloating;
    private final Delegate mDelegate;
    private final FrameLayout mRoot;
    private final View mScrim;
    private final DragSheetLayout mSheet;
    private final GradientDrawable mSheetBg;
    private final @Nullable FrameLayout mHandleHit;
    private final Dialog mDialog;
    private final BoneMotion.Spring mSheetY = new BoneMotion.Spring(0f, 0.5f);
    private final BoneUiKit.SpringDriver mSpringDriver;
    private final int[] mLoc = new int[2];
    private final RectF mMorphRect = new RectF();
    private float mMorphRadius;
    private boolean mMorphActive;

    private int mNavBottomPx, mImeBottomPx;
    private boolean mExpanded, mDismissing, mDismissPending, mDockHandedOff, mPresented;
    private @Nullable Runnable mAfterDismiss;

    public BoneSheetHost(
            Context ctx, BoneTheme t, boolean dockAnchoredMode, boolean floating,
            boolean showHandle, Delegate delegate) {
        mContext = ctx;
        mTheme = t;
        mDockAnchoredMode = dockAnchoredMode;
        mFloating = floating;
        mDelegate = delegate;

        mRoot = new FrameLayout(ctx);
        mRoot.setClipChildren(false);
        mRoot.setClipToPadding(false);

        mScrim = new View(ctx);
        mScrim.setBackgroundColor(t.scrim);
        mScrim.setAlpha(0f);
        mScrim.setOnClickListener(v -> dismissAnimated(null));
        mRoot.addView(mScrim, new FrameLayout.LayoutParams(-1, -1));

        mSheet = new DragSheetLayout(ctx);
        mSheet.setOrientation(LinearLayout.VERTICAL);
        mSheet.setClickable(true);
        float r = (floating ? 26f : BoneTheme.SHEET_TOP_RADIUS_DP) * t.dp;
        int st = t.hairlinePx();
        mSheetBg = new GradientDrawable();
        mSheetBg.setColor(t.sheetBg);
        mSheetBg.setCornerRadii(floating
                ? new float[] {r, r, r, r, r, r, r, r}
                : new float[] {r, r, r, r, 0, 0, 0, 0});
        mSheetBg.setStroke(st, t.sheetRim);
        // For docked full-width sheets, push left/right/bottom stroke outside bounds so ONLY the top edge
        // has a rim — zero light leaking along left, right, or bottom screen edges.
        mSheet.setBackground(floating ? mSheetBg : new InsetDrawable(mSheetBg, -st, 0, -st, -st));
        mSheet.setElevation(t.dp(floating ? 16f : BoneTheme.SHEET_ELEVATION_DP));
        mSheet.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                if (mMorphActive && mMorphRect.width() > 1f && mMorphRect.height() > 1f) {
                    o.setRoundRect(
                            Math.round(mMorphRect.left), Math.round(mMorphRect.top),
                            Math.round(mMorphRect.right), Math.round(mMorphRect.bottom),
                            mMorphRadius);
                } else {
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight() + (floating ? 0 : Math.round(r)), r);
                }
            }
        });
        mSheet.setClipToOutline(true);

        if (showHandle) {
            mHandleHit = new FrameLayout(ctx);
            View pill = new View(ctx);
            pill.setBackground(BoneUiKit.roundedRect(t.handle, 0, 0, t.dp(2)));
            mHandleHit.addView(pill, new FrameLayout.LayoutParams(t.dp(36), t.dp(4), Gravity.CENTER));
            mHandleHit.setOnClickListener(v -> {
                if (dockAnchoredMode && mDelegate.allowExpandDrag()) setExpanded(!mExpanded);
                else dismissAnimated(null);
            });
            LinearLayout.LayoutParams hLp = BoneUiKit.lp(t.dp(96), t.dp(18));
            hLp.gravity = Gravity.CENTER_HORIZONTAL;
            mSheet.addView(mHandleHit, hLp);
        } else {
            mHandleHit = null;
        }

        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        if (floating) { int m = t.dp(12); sLp.setMargins(m, 0, m, m); }
        mSheet.setVisibility(View.INVISIBLE);
        mRoot.addView(mSheet, sLp);

        mSpringDriver = new BoneUiKit.SpringDriver(mSheet, this::stepSpring);
        mSheet.addOnLayoutChangeListener((v, l, top, ri, b, ol, ot, or2, ob) -> {
            if (b - top != ob - ot && !mDismissing && mPresented) applyPose();
        });
        mRoot.setOnApplyWindowInsetsListener((v, in) -> { applyWindowInsets(in); return in; });

        mDialog = BoneUiKit.createDialog(
                ctx, mRoot, t.dark, WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING,
                () -> { if (!mDelegate.onBackPressed()) dismissAnimated(null); },
                () -> {
                    mSpringDriver.stop();
                    if (mDockHandedOff) { mDockHandedOff = false; mDelegate.onDockHandoff(false); }
                    mDelegate.onDismissed();
                });
    }

    public LinearLayout sheetContainer() { return mSheet; }
    public boolean isDismissing() { return mDismissing; }

    public void setExpanded(boolean expanded) {
        float maxExpand = mDelegate.maxExpandPx();
        if (mDismissing || maxExpand <= 0f) return;
        mExpanded = expanded;
        mSheetY.to(mExpanded ? -maxExpand : 0f);
        mSpringDriver.start();
    }

    public void refreshPose() { if (mPresented) applyPose(); }

    public void show() {
        if (mContext instanceof Activity a && a.getWindow() != null) {
            WindowInsets hostInsets = a.getWindow().getDecorView().getRootWindowInsets();
            if (hostInsets != null) applyWindowInsets(hostInsets);
        }
        mDialog.show();
        mRoot.requestApplyInsets();
        mSheet.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (mDismissing) {
                    mSheet.getViewTreeObserver().removeOnPreDrawListener(this);
                    dismissImmediate();
                    return true;
                }
                if (mSheet.getHeight() <= 0) return true;
                mSheet.getViewTreeObserver().removeOnPreDrawListener(this);
                if (mPresented) return true;
                mPresented = true;
                mSheetY.set(closedY());
                mSheetY.to(0f);
                if (mDockAnchoredMode) { mDockHandedOff = true; mDelegate.onDockHandoff(true); }
                applyPose();
                mSheet.setVisibility(View.VISIBLE);
                mSpringDriver.start();
                return true;
            }
        });
    }

    public void dismissAnimated(@Nullable Runnable after) {
        boolean anchored = mDockAnchoredMode && mDelegate.isDockAnchored();
        float v = anchored
                ? (after != null ? mTheme.dp(1200) : Math.max(mSheetY.vel(), 0f))
                : Math.max(mSheetY.vel(), mTheme.dp(900));
        startDismiss(after, v);
    }

    public void dismissImmediate() {
        mSpringDriver.stop();
        mDismissing = true;
        mDismissPending = false;
        mAfterDismiss = null;
        if (mDockHandedOff) { mDockHandedOff = false; mDelegate.onDockHandoff(false); }
        BoneUiKit.dismissQuietly(mDialog);
    }

    private void startDismiss(@Nullable Runnable after, float velPx) {
        if (mDismissing) return;
        mDelegate.onBeforeDismiss();
        if (!mPresented) {
            dismissImmediate();
            if (after != null) after.run();
            return;
        }
        mDismissing = true;
        mDismissPending = true;
        mAfterDismiss = after;
        mSheetY.to(closedY(), velPx);
        mSpringDriver.start();
    }

    private float closedY() {
        float maxExpand = mDelegate.maxExpandPx();
        if (mDockAnchoredMode && mDelegate.isDockAnchored()) {
            int srcY = mDelegate.sourceDockScreenY();
            float dockTop;
            if (srcY >= 0 && mRoot.getHeight() > 0) {
                mRoot.getLocationOnScreen(mLoc);
                dockTop = srcY - mLoc[1];
            } else {
                dockTop = mRoot.getHeight() - (mNavBottomPx + BoneBar.gestureLiftFor(mRoot)) - mTheme.dp(BoneBar.PILL_DP);
            }
            return Math.max(mTheme.dp(80), dockTop - mSheet.getTop() - mDelegate.dockTopInSheetPx() - maxExpand);
        }
        return Math.max(mSheet.getHeight() - maxExpand, mTheme.dp(280)) + mTheme.dp(24);
    }

    private void applyWindowInsets(WindowInsets insets) {
        Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
        Insets cut = insets.getInsets(WindowInsets.Type.displayCutout());
        mNavBottomPx = Math.max(sys.bottom, cut.bottom);
        mImeBottomPx = insets.getInsets(WindowInsets.Type.ime()).bottom;
        int top = Math.max(sys.top, cut.top) + mTheme.dp(16);
        int sideL = Math.max(sys.left, cut.left);
        int sideR = Math.max(sys.right, cut.right);
        int sw = mContext.getResources().getDisplayMetrics().widthPixels;

        int targetW = mFloating
                ? (sw - sideL - sideR - mTheme.dp(24) > mTheme.dp(420) ? mTheme.dp(420) : -1)
                : (sw > mTheme.dp(560) && !mDockAnchoredMode ? mTheme.dp(460) : -1);
        int sideML = mFloating && targetW == -1 ? mTheme.dp(12) + sideL : 0;
        int sideMR = mFloating && targetW == -1 ? mTheme.dp(12) + sideR : 0;
        int botM = mFloating ? Math.max(mNavBottomPx, mImeBottomPx) + mTheme.dp(12) : mImeBottomPx;

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mSheet.getLayoutParams();
        if (lp.width != targetW || lp.topMargin != top || lp.bottomMargin != botM
                || lp.leftMargin != sideML || lp.rightMargin != sideMR) {
            lp.width = targetW;
            lp.setMargins(sideML, top, sideMR, botM);
            mSheet.setLayoutParams(lp);
        }
        boolean fullW = targetW == -1;
        mDelegate.onInsetsChanged(
                mTheme.dp(16) + (fullW ? sideL : 0), mTheme.dp(16) + (fullW ? sideR : 0), mNavBottomPx, mImeBottomPx);
        if (mPresented) {
            float maxE = mDelegate.maxExpandPx();
            if (mSheetY.pos() < -maxE) { mSheetY.set(-maxE); mExpanded = maxE > 0f; }
            applyPose();
        }
    }

    private void applyPose() {
        float maxExpand = mDelegate.maxExpandPx();
        float restH = Math.max(mSheet.getHeight() - maxExpand, mTheme.dp(280));
        boolean anchored = mDockAnchoredMode && mDelegate.isDockAnchored();
        BoneMotion.SheetPose pose = BoneMotion.computeSheetPose(
                mSheetY.pos(), maxExpand, closedY(), restH, anchored, mDismissPending);
        mSheet.setTranslationY(pose.translationY());
        mScrim.setAlpha(pose.scrimAlpha());

        if (anchored && mSheet.getWidth() > 0 && mSheet.getHeight() > 0 && pose.scrimAlpha() < 0.995f) {
            // Physically contract the solid card frame smoothly into the dock pill's bounds instead of
            // ghost-fading a full-size rectangle into nothingness.
            float morph = BoneMotion.smoothstep(0.05f, 0.96f, pose.scrimAlpha());
            float openR = BoneTheme.SHEET_TOP_RADIUS_DP * mTheme.dp;
            float pillR = (BoneBar.PILL_DP * 0.5f) * mTheme.dp;
            float w = mSheet.getWidth();
            float h = mSheet.getHeight();
            float dockPadX = mTheme.dp(10);
            float dockT = Math.max(0f, mDelegate.dockTopInSheetPx() - mTheme.dp(2));
            float dockB = Math.min(h, dockT + mTheme.dp(BoneBar.PILL_DP + 4));

            mMorphRect.set(
                    BoneMotion.lerp(dockPadX, 0f, morph),
                    BoneMotion.lerp(dockT, 0f, morph),
                    BoneMotion.lerp(w - dockPadX, w, morph),
                    BoneMotion.lerp(dockB, h + openR, morph));
            mMorphRadius = BoneMotion.lerp(pillR, openR, morph);
            mMorphActive = true;
            mSheet.invalidateOutline();

            // Keep sheet background SOLID until it has nearly finished tucking behind the dock pill.
            float tailFade = BoneMotion.smoothstep(0.01f, 0.16f, pose.scrimAlpha());
            mSheetBg.setAlpha(Math.round(255f * tailFade));
            mSheet.setElevation(BoneTheme.SHEET_ELEVATION_DP * mTheme.dp * tailFade);
            if (mHandleHit != null) mHandleHit.setAlpha(BoneMotion.smoothstep(0.55f, 0.92f, pose.scrimAlpha()));
        } else {
            if (mMorphActive) {
                mMorphActive = false;
                mSheet.invalidateOutline();
            }
            mSheetBg.setAlpha(255);
            mSheet.setElevation((mFloating ? 16f : BoneTheme.SHEET_ELEVATION_DP) * mTheme.dp);
            if (mHandleHit != null) mHandleHit.setAlpha(1f);
        }
        mDelegate.onPoseChanged(pose, mSheetY.pos(), maxExpand);
    }

    private boolean stepSpring(float dt) {
        mSheetY.advance(dt);
        applyPose();
        if (mDismissPending) {
            float endY = closedY();
            boolean anchored = mDockAnchoredMode && mDelegate.isDockAnchored();
            if (BoneMotion.isSheetDismissComplete(mSheetY.pos(), endY, mSheetY.atRest(), anchored, mTheme.dp)) {
                mDismissPending = false;
                Runnable after = mAfterDismiss;
                mAfterDismiss = null;
                if (anchored) { mSheetY.set(endY); applyPose(); }
                if (mDockHandedOff) { mDockHandedOff = false; mDelegate.onDockHandoff(false); }
                BoneUiKit.dismissQuietly(mDialog);
                if (after != null) after.run();
                return false;
            }
        }
        return !mSheetY.atRest();
    }

    private final class DragSheetLayout extends LinearLayout {
        private final int mSlop;
        private final BoneMotion.Vel mVel = new BoneMotion.Vel(85L);
        private float mDownX, mDownY, mStartY;
        private boolean mDragging;

        DragSheetLayout(Context ctx) {
            super(ctx);
            mSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        }

        private boolean canScroll(int dir) {
            ScrollView sv = mDelegate.activeScrollView();
            return sv != null && sv.canScrollVertically(dir);
        }

        private void begin(MotionEvent ev) {
            mDragging = false;
            mDownX = ev.getRawX();
            mDownY = ev.getRawY();
            mStartY = mSheetY.pos();
            mVel.reset();
            mVel.add(mDownY, ev.getEventTime());
        }

        private void startDrag(MotionEvent ev) {
            mDragging = true;
            mSpringDriver.stop();
            mDownY = ev.getRawY();
            mStartY = mSheetY.pos();
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (mDismissing) return true;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> begin(ev);
                case MotionEvent.ACTION_MOVE -> {
                    float dx = ev.getRawX() - mDownX, dy = ev.getRawY() - mDownY;
                    mVel.add(ev.getRawY(), ev.getEventTime());
                    float maxE = mDelegate.allowExpandDrag() ? mDelegate.maxExpandPx() : 0f;
                    if (Math.abs(dy) > mSlop && Math.abs(dy) > Math.abs(dx) * 1.15f
                            && ((dy > 0f && !canScroll(-1))
                                    || (dy < 0f && maxE > 0f && mSheetY.pos() > -maxE)
                                    || (dy < 0f && !canScroll(1) && mDelegate.allowExpandDrag()))) {
                        startDrag(ev);
                        return true;
                    }
                }
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (mDismissing) return true;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> { begin(ev); return true; }
                case MotionEvent.ACTION_MOVE -> {
                    float dy = ev.getRawY() - mDownY;
                    if (!mDragging && Math.abs(dy) > mSlop) { startDrag(ev); dy = 0f; }
                    if (mDragging) {
                        mVel.add(ev.getRawY(), ev.getEventTime());
                        float minY = mDelegate.allowExpandDrag() ? -mDelegate.maxExpandPx() : 0f;
                        mSheetY.set(Math.max(minY, mStartY + dy));
                        applyPose();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (mDragging) {
                        mDragging = false;
                        float vy = mVel.velocity();
                        float maxE = mDelegate.maxExpandPx();
                        if (ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                            mSheetY.to(mExpanded ? -maxE : 0f, 0f);
                            mSpringDriver.start();
                            return true;
                        }
                        float dist = Math.max(mTheme.dp(100), (mSheet.getHeight() - maxE) * 0.24f);
                        int act = BoneMotion.resolveSheetRelease(
                                mSheetY.pos(), vy, mDelegate.allowExpandDrag() ? maxE : 0f, dist,
                                mDelegate.allowExpandDrag() && mExpanded, mTheme.dp);
                        if (act == BoneMotion.RELEASE_DISMISS) {
                            boolean anchored = mDockAnchoredMode && mDelegate.isDockAnchored();
                            startDismiss(null, anchored
                                    ? Math.max(0f, Math.min(vy, mTheme.dp(1600)))
                                    : Math.max(vy, mTheme.dp(900)));
                        } else if (!mDelegate.allowExpandDrag()) {
                            mSheetY.to(mExpanded ? -maxE : 0f, vy);
                            mSpringDriver.start();
                        } else {
                            mExpanded = act == BoneMotion.RELEASE_EXPAND;
                            mSheetY.to(mExpanded ? -maxE : 0f, vy);
                            mSpringDriver.start();
                        }
                    }
                    return true;
                }
            }
            return super.onTouchEvent(ev);
        }
    }
}
