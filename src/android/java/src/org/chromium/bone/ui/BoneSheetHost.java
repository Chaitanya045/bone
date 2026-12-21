// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Insets;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import org.chromium.bone.motion.BoneMotion;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Unified spring-driven modal sheet host (in-Activity overlay or Dialog, 1-stage or 2-stage
 * upward-expandable) with a multi-level {@link PageStack} for zero-overlap in-card sub-pages.
 */
@NullMarked
public final class BoneSheetHost {
    /** Page mountable standalone in {@link BoneSheetHost} or pushed onto {@link PageStack}. */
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
        default boolean allowExpandDrag() { return true; }
        default float maxExpandPx() { return 0f; }
        default void onPoseChanged(BoneMotion.SheetPose pose, float sheetY, float maxExpandPx, float sheetTopInRootPx) {}
        default void onInsetsChanged(int sideL, int sideR, int navB, int imeB) {}
        default boolean onBackPressed() { return false; }
        default void onBeforeDismiss() {}
        default void onDismissed() {}
    }

    /** Multi-level zero-overlap side-by-side sub-page viewport with fixed expandable height support. */
    public static final class PageStack extends FrameLayout {
        private static final PathInterpolator EASE = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
        private final View mHome;
        private final Runnable mOnChange;
        private final List<Page> mStack = new ArrayList<>();
        private boolean mTransitioning;
        private int mPadL, mPadR, mPadB, mForcedHeightPx;

        public PageStack(Context ctx, View home, Runnable onChange) {
            super(ctx);
            mHome = home;
            mOnChange = onChange;
            setClipChildren(true);
            setClipToPadding(true);
            addView(home, new FrameLayout.LayoutParams(-1, -1));
        }

        public boolean hasSubPage() { return !mStack.isEmpty(); }
        public boolean isAtHome() { return mStack.isEmpty(); }
        public int depth() { return mStack.size(); }

        public void setForcedHeightPx(int heightPx) {
            int clamped = Math.max(0, heightPx);
            if (mForcedHeightPx == clamped) return;
            mForcedHeightPx = clamped;
            requestLayout();
        }

        public @Nullable ScrollView activeScrollView(@Nullable ScrollView homeScroll) {
            if (!mStack.isEmpty()) return mStack.get(mStack.size() - 1).scrollView();
            return homeScroll;
        }

        public void setPaddingMetrics(int sideL, int sideR, int bottomPx) {
            mPadL = sideL;
            mPadR = sideR;
            mPadB = bottomPx;
            for (Page p : mStack) {
                p.setHorizontalPadding(sideL, sideR);
                p.setBottomPadding(bottomPx);
            }
        }

        public void setActiveBottomPadding(int bottomPx) {
            if (bottomPx == mPadB) return;
            mPadB = bottomPx;
            for (Page p : mStack) p.setBottomPadding(bottomPx);
        }

        public void hideActiveKeyboard() {
            if (!mStack.isEmpty()) mStack.get(mStack.size() - 1).hideKeyboard();
        }

        public void push(Page page) {
            View prev = mStack.isEmpty() ? mHome : mStack.get(mStack.size() - 1).view();
            if (!mStack.isEmpty()) mStack.get(mStack.size() - 1).hideKeyboard();
            mStack.add(page);
            View next = page.view();
            page.setHorizontalPadding(mPadL, mPadR);
            page.setBottomPadding(mPadB);
            addView(next, new FrameLayout.LayoutParams(-1, -1));
            float w = widthOrScreen();
            next.setTranslationX(w);
            prev.setVisibility(View.VISIBLE);
            prev.animate().cancel();
            prev.setTranslationX(0f);
            mTransitioning = true;
            mOnChange.run();
            next.post(() -> {
                if (mStack.isEmpty() || mStack.get(mStack.size() - 1) != page) return;
                float sw = widthOrScreen();
                next.setTranslationX(sw);
                prev.animate().translationX(-sw).setDuration(230L).setInterpolator(EASE).start();
                next.animate().translationX(0f).setDuration(230L).setInterpolator(EASE)
                        .withEndAction(() -> {
                            mTransitioning = false;
                            if (!mStack.isEmpty() && mStack.get(mStack.size() - 1) == page) {
                                prev.setVisibility(View.INVISIBLE);
                            }
                        }).start();
            });
        }

        public boolean pop() {
            if (mStack.isEmpty()) return false;
            if (mTransitioning) return true;
            mTransitioning = true;
            Page out = mStack.remove(mStack.size() - 1);
            out.hideKeyboard();
            View incoming = mStack.isEmpty() ? mHome : mStack.get(mStack.size() - 1).view();
            float w = widthOrScreen();
            incoming.setVisibility(View.VISIBLE);
            incoming.animate().cancel();
            out.view().animate().cancel();
            incoming.setTranslationX(-w);
            if (incoming == mHome && mHome instanceof ScrollView sv) sv.scrollTo(0, 0);
            mOnChange.run();
            incoming.animate().translationX(0f).setDuration(210L).setInterpolator(EASE).start();
            out.view().animate().translationX(w).setDuration(210L).setInterpolator(EASE)
                    .withEndAction(() -> {
                        removeView(out.view());
                        out.destroy();
                        mTransitioning = false;
                        incoming.setTranslationX(0f);
                        incoming.setVisibility(View.VISIBLE);
                        mOnChange.run();
                    }).start();
            return true;
        }

        public void destroy() {
            mHome.animate().cancel();
            for (int i = mStack.size() - 1; i >= 0; i--) {
                Page p = mStack.get(i);
                p.view().animate().cancel();
                removeView(p.view());
                p.destroy();
            }
            mStack.clear();
            mTransitioning = false;
        }

        private float widthOrScreen() {
            return getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            if (getChildCount() == 0) { super.onMeasure(wSpec, hSpec); return; }
            View home = getChildAt(0);
            int w;
            int h;
            if (mForcedHeightPx > 0) {
                w = MeasureSpec.getMode(wSpec) == MeasureSpec.EXACTLY
                        ? MeasureSpec.getSize(wSpec)
                        : getResources().getDisplayMetrics().widthPixels;
                int maxH = MeasureSpec.getMode(hSpec) == MeasureSpec.UNSPECIFIED
                        ? mForcedHeightPx : Math.min(mForcedHeightPx, MeasureSpec.getSize(hSpec));
                h = maxH;
                int ew = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
                int eh = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY);
                for (int i = 0; i < getChildCount(); i++) getChildAt(i).measure(ew, eh);
            } else {
                measureChildWithMargins(home, wSpec, 0, hSpec, 0);
                w = MeasureSpec.getMode(wSpec) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(wSpec) : home.getMeasuredWidth();
                h = home.getMeasuredHeight();
                int hm = MeasureSpec.getMode(hSpec);
                if (hm == MeasureSpec.AT_MOST) h = Math.min(h, MeasureSpec.getSize(hSpec));
                else if (hm == MeasureSpec.EXACTLY) h = MeasureSpec.getSize(hSpec);
                int ew = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
                int eh = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY);
                for (int i = 1; i < getChildCount(); i++) getChildAt(i).measure(ew, eh);
            }
            setMeasuredDimension(w, h);
        }
    }

    public static BoneSheetHost showStandalonePage(
            Context ctx, BoneTheme t, Function<BoneSheetHost, Page> factory, @Nullable Runnable onDismissed) {
        Page[] holder = new Page[1];
        BoneSheetHost host = new BoneSheetHost(ctx, t, false, true, null, null, new Delegate() {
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
        BoneSheetHost host = new BoneSheetHost(ctx, t, false, true, null, null, new Delegate() {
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
    private final boolean mFloating;
    private final Delegate mDelegate;
    private final FrameLayout mRoot;
    private final View mScrim;
    private final DragSheetLayout mSheet;
    private final GradientDrawable mSheetBg;
    private final @Nullable FrameLayout mHandleHit;
    private final @Nullable ViewGroup mOverlayParent;
    private final @Nullable View mInsertBeforeView;
    private final @Nullable Dialog mDialog;
    private final BoneMotion.Spring mSheetY = new BoneMotion.Spring(0f, 0.5f);
    private final BoneUiKit.SpringDriver mSpringDriver;
    private @Nullable OnBackInvokedCallback mOverlayBackCb;

    private int mNavBottomPx, mImeBottomPx;
    private boolean mExpanded, mDismissing, mDismissPending, mPresented, mOverlayAttached, mDismissNotified;
    private @Nullable Runnable mAfterDismiss;

    /** Dialog-hosted constructor (used by QR & simple modal sheets). */
    public BoneSheetHost(
            Context ctx, BoneTheme t, boolean floating, boolean showHandle, Delegate delegate) {
        this(ctx, t, floating, showHandle, null, null, delegate);
    }

    /**
     * Full constructor. When {@code overlayParent} is non-null, mounts directly inside that
     * Activity ViewGroup (right before {@code insertBeforeView} if provided) instead of opening
     * a separate Dialog window — enabling Option 2's single-real-dock cap and zero-flash Search handoff.
     */
    public BoneSheetHost(
            Context ctx, BoneTheme t, boolean floating, boolean showHandle,
            @Nullable ViewGroup overlayParent, @Nullable View insertBeforeView, Delegate delegate) {
        mContext = ctx;
        mTheme = t;
        mFloating = floating;
        mOverlayParent = overlayParent;
        mInsertBeforeView = insertBeforeView;
        mDelegate = delegate;

        mRoot = new FrameLayout(ctx);
        mRoot.setClipChildren(false);
        mRoot.setClipToPadding(false);
        if (overlayParent != null) {
            mRoot.setElevation(t.dp(insertBeforeView == null ? 14f : 10f));
        }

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
        // Push left/right/bottom stroke outside bounds on full-width sheets so ONLY the top edge has a rim.
        mSheet.setBackground(floating ? mSheetBg : new InsetDrawable(mSheetBg, -st, 0, -st, -st));
        mSheet.setElevation(t.dp(floating
                ? 16f
                : (overlayParent != null
                        ? (insertBeforeView == null ? 15f : 11f)
                        : BoneTheme.SHEET_ELEVATION_DP)));
        mSheet.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight() + (floating ? 0 : Math.round(r)), r);
            }
        });
        mSheet.setClipToOutline(true);

        if (showHandle) {
            mHandleHit = new FrameLayout(ctx);
            View pill = new View(ctx);
            pill.setBackground(BoneUiKit.roundedRect(t.handle, 0, 0, t.dp(2)));
            mHandleHit.addView(pill, new FrameLayout.LayoutParams(t.dp(36), t.dp(4), Gravity.CENTER));
            mHandleHit.setOnClickListener(v -> {
                if (mDelegate.allowExpandDrag() && mDelegate.maxExpandPx() > 0f) setExpanded(!mExpanded);
                else dismissAnimated(null);
            });
            LinearLayout.LayoutParams hLp = BoneUiKit.lp(t.dp(96), t.dp(20));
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

        if (overlayParent == null) {
            mDialog = BoneUiKit.createDialog(
                    ctx, mRoot, t.dark, WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING,
                    () -> { if (!mDelegate.onBackPressed()) dismissAnimated(null); },
                    () -> {
                        mSpringDriver.stop();
                        notifyDismissedOnce();
                    });
        } else {
            mDialog = null;
        }
    }

    public LinearLayout sheetContainer() { return mSheet; }
    public FrameLayout rootView() { return mRoot; }
    public boolean isDismissing() { return mDismissing; }
    public boolean isExpanded() { return mExpanded; }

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
        if (mOverlayParent != null) {
            int idx = mInsertBeforeView != null ? mOverlayParent.indexOfChild(mInsertBeforeView) : -1;
            ViewGroup.LayoutParams rlp = new ViewGroup.LayoutParams(-1, -1);
            if (idx >= 0) mOverlayParent.addView(mRoot, idx, rlp);
            else mOverlayParent.addView(mRoot, rlp);
            mOverlayAttached = true;
            registerOverlayBack();
        } else if (mDialog != null) {
            mDialog.show();
        }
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
                applyPose();
                mSheet.setVisibility(View.VISIBLE);
                mSpringDriver.start();
                return true;
            }
        });
    }

    public void dismissAnimated(@Nullable Runnable after) {
        float v = Math.max(mSheetY.vel(), mTheme.dp(900));
        startDismiss(after, v);
    }

    /**
     * Dissolves the sheet cleanly in place (no close-down-to-bottom bounce) when handing off directly
     * to another full-screen overlay like Search or Find in Page.
     */
    public void dismissForHandoff() {
        if (mDismissing) return;
        mDelegate.onBeforeDismiss();
        mSpringDriver.stop();
        mDismissing = true;
        mDismissPending = false;
        mAfterDismiss = null;
        unregisterOverlayBack();
        if (mOverlayParent != null && mOverlayAttached) {
            mRoot.setClickable(false);
            mScrim.setClickable(false);
            mSheet.setClickable(false);
            mRoot.animate().cancel();
            mSheet.animate().cancel();
            mSheet.animate().alpha(0f).translationYBy(mTheme.dp(18)).setDuration(130L).start();
            mRoot.animate().alpha(0f).setDuration(130L).withEndAction(this::detachOverlay).start();
            notifyDismissedOnce();
        } else {
            BoneUiKit.dismissQuietly(mDialog);
            notifyDismissedOnce();
        }
    }

    public void dismissImmediate() {
        mSpringDriver.stop();
        mDismissing = true;
        mDismissPending = false;
        mAfterDismiss = null;
        unregisterOverlayBack();
        if (mOverlayParent != null) {
            detachOverlay();
            notifyDismissedOnce();
        } else {
            BoneUiKit.dismissQuietly(mDialog);
        }
    }

    private void detachOverlay() {
        if (!mOverlayAttached) return;
        mOverlayAttached = false;
        mRoot.animate().cancel();
        mSheet.animate().cancel();
        if (mRoot.getParent() instanceof ViewGroup p) p.removeView(mRoot);
    }

    private void notifyDismissedOnce() {
        if (mDismissNotified) return;
        mDismissNotified = true;
        mDelegate.onDismissed();
    }

    private void registerOverlayBack() {
        if (mOverlayBackCb != null || !(mContext instanceof Activity a)) return;
        mOverlayBackCb = () -> { if (!mDelegate.onBackPressed()) dismissAnimated(null); };
        try {
            a.getOnBackInvokedDispatcher()
                    .registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, mOverlayBackCb);
        } catch (RuntimeException ignored) {}
    }

    private void unregisterOverlayBack() {
        if (mOverlayBackCb == null || !(mContext instanceof Activity a)) return;
        OnBackInvokedCallback cb = mOverlayBackCb;
        mOverlayBackCb = null;
        try { a.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(cb); }
        catch (RuntimeException ignored) {}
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
                : (sw > mTheme.dp(560) && mOverlayParent == null ? mTheme.dp(460) : -1);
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
        BoneMotion.SheetPose pose = BoneMotion.computeSheetPose(
                mSheetY.pos(), maxExpand, closedY(), restH, false, mDismissPending);
        mSheet.setTranslationY(pose.translationY());
        mScrim.setAlpha(pose.scrimAlpha());
        float sheetTopInRoot = mSheet.getTop() + pose.translationY();
        mDelegate.onPoseChanged(pose, mSheetY.pos(), maxExpand, sheetTopInRoot);
    }

    private boolean stepSpring(float dt) {
        mSheetY.advance(dt);
        applyPose();
        if (mDismissPending) {
            float endY = closedY();
            if (BoneMotion.isSheetDismissComplete(mSheetY.pos(), endY, mSheetY.atRest(), false, mTheme.dp)) {
                mDismissPending = false;
                Runnable after = mAfterDismiss;
                mAfterDismiss = null;
                unregisterOverlayBack();
                if (mOverlayParent != null) {
                    detachOverlay();
                    notifyDismissedOnce();
                } else {
                    BoneUiKit.dismissQuietly(mDialog);
                }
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
                                    || (dy < 0f && maxE > 0f && mSheetY.pos() > -maxE + 1f))) {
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
                        float maxE = mDelegate.allowExpandDrag() ? mDelegate.maxExpandPx() : 0f;
                        float raw = mStartY + dy;
                        float clamped = raw < -maxE ? (-maxE + (raw + maxE) * 0.16f) : raw;
                        mSheetY.set(clamped);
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
                            startDismiss(null, Math.max(vy, mTheme.dp(900)));
                        } else if (!mDelegate.allowExpandDrag()) {
                            mSheetY.to(0f, vy);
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
