// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.shell;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;

import org.chromium.bone.BoneBar;
import org.chromium.bone.motion.BoneMotion;
import org.chromium.bone.ui.BoneUiKit;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.browser_controls.BrowserControlsStateProvider;
import org.chromium.chrome.browser.browser_controls.BrowserControlsStateProvider.ControlsPosition;
import org.chromium.chrome.browser.fullscreen.FullscreenManager;
import org.chromium.chrome.browser.fullscreen.FullscreenOptions;
import org.chromium.chrome.browser.layouts.LayoutStateProvider;
import org.chromium.chrome.browser.layouts.LayoutType;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.components.browser_ui.widget.gesture.SwipeGestureListener;
import org.chromium.components.browser_ui.widget.gesture.SwipeGestureListener.ScrollDirection;
import org.chromium.components.browser_ui.widget.gesture.SwipeGestureListener.SwipeHandler;
import org.chromium.ui.KeyboardVisibilityDelegate;
import org.chromium.ui.base.LocalizationUtils;
import org.chromium.ui.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Floating bottom chrome overlay: owns {@link BoneDockView}, scroll collapse, & dock swipe routing. */
@NullMarked
public final class BoneChromeView extends FrameLayout {
    public static final int SECURITY_OK = 0;
    public static final int SECURITY_WARNING = 1;
    public static final int SECURITY_DANGEROUS = 2;

    public interface Host extends BoneDockView.Listener {
        BoneDockView.TabPreview currentPreview();
        BoneDockView.@Nullable TabPreview adjacentTab(int indexDelta);
    }

    private final Host mHost;
    private final BrowserControlsStateProvider mBrowserControls;
    private final FullscreenManager mFullscreen;
    private final LayoutStateProvider mLayouts;
    private final float mDp;
    private final int mTouchSlop;
    private final BoneDockView mDock;
    private final View mRevealEdge;
    private final @Nullable SwipeGestureListener mDockGestures;
    private final List<Runnable> mCleanups = new ArrayList<>();
    private final BoneMotion.Spring mCollapse = new BoneMotion.Spring(0f, 0.004f);
    private final BoneMotion.Spring mSwipeAnim = new BoneMotion.Spring(0f, 0.004f);
    private final BoneUiKit.SpringDriver mDriver;

    private boolean mSearchActive, mControlCenterOpen, mLoading, mManualHidden;
    private float mSw, mSwCardBottomDeltaY, mSwFollowX, mSwCardScale = 1f, mScrollCollapse;
    private float mLoadTarget, mLoadProgress, mLoadAlpha;
    private int mLastBotM = -1, mLastLeftM = -1, mLastRightM = -1;

    private boolean mSwipeActive, mSwipeAnimating, mSwipeFromLeft;
    private float mSwipeOffsetPx, mSwipeStartX, mSwipeStartY;
    private long mSwipeAnimStartMs;
    private boolean mTrackingDock, mClaimedSwipe, mHidingDock;
    private final BoneMotion.Vel mHideVel = new BoneMotion.Vel(85L);
    private @Nullable MotionEvent mDownCopy;
    private BoneDockView.@Nullable TabPreview mSwipeIncoming;

    private BoneChromeView(
            Context ctx, Host host, BrowserControlsStateProvider bc, FullscreenManager fs,
            LayoutStateProvider layouts, @Nullable SwipeHandler swipeHandler) {
        super(ctx);
        mHost = host;
        mBrowserControls = bc;
        mFullscreen = fs;
        mLayouts = layouts;
        mDp = ctx.getResources().getDisplayMetrics().density;
        mTouchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        setClipChildren(false);
        setClipToPadding(false);

        int side = Math.round(12 * mDp);
        mDock = new BoneDockView(ctx, host);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, Math.round(BoneBar.PILL_DP * mDp), Gravity.BOTTOM);
        lp.setMargins(side, 0, side, 0);
        addView(mDock, lp);

        mRevealEdge = new View(ctx);
        mRevealEdge.setVisibility(View.GONE);
        mRevealEdge.setOnClickListener(v -> { mManualHidden = false; mScrollCollapse = 0f; update(); });
        mRevealEdge.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_MOVE && e.getY() < -mTouchSlop * 0.5f) {
                mManualHidden = false; mScrollCollapse = 0f; update();
                return true;
            }
            return false;
        });
        addView(mRevealEdge, new FrameLayout.LayoutParams(-1, Math.round(24 * mDp), Gravity.BOTTOM));

        mDriver = new BoneUiKit.SpringDriver(this, this::onFrame);
        mDockGestures = swipeHandler == null ? null : new SwipeGestureListener(ctx, wrapSwipe(swipeHandler)) {
            @Override public boolean onDown(MotionEvent e) { return true; }
        };
    }

    public static @Nullable BoneChromeView attach(
            Host host, View controls, BrowserControlsStateProvider bc, FullscreenManager fs,
            LayoutStateProvider layouts, @Nullable SwipeHandler swipeHandler) {
        if (!(controls.getParent() instanceof ViewGroup parent)) return null;
        BoneChromeView v = new BoneChromeView(controls.getContext(), host, bc, fs, layouts, swipeHandler);
        parent.addView(v, parent.indexOfChild(controls) + 1, new ViewGroup.LayoutParams(-1, -1));
        v.observe();
        return v;
    }

    private void observe() {
        BrowserControlsStateProvider.Observer bcObs = new BrowserControlsStateProvider.Observer() {
            @Override public void onControlsOffsetChanged(int t, int tm, boolean tmc, int b, int bm, boolean bmc, boolean rf, boolean vf) { update(); }
            @Override public void onBottomControlsHeightChanged(int h, int mh) { update(); }
            @Override public void onControlsPositionChanged(@ControlsPosition int p) { update(); }
        };
        mBrowserControls.addObserver(bcObs);
        mCleanups.add(() -> mBrowserControls.removeObserver(bcObs));

        LayoutStateProvider.LayoutStateObserver lo = new LayoutStateProvider.LayoutStateObserver() {
            @Override public void onStartedShowing(@LayoutType int type) {
                if (type == LayoutType.BONE_SWITCHER || (type == LayoutType.BROWSING && mSwipeAnimating)) clearTabSwipe();
                update();
            }
            @Override public void onFinishedShowing(@LayoutType int type) {
                if (type == LayoutType.BROWSING && mSwipeAnimating) clearTabSwipe();
                update();
            }
        };
        mLayouts.addObserver(lo);
        mCleanups.add(() -> mLayouts.removeObserver(lo));

        FullscreenManager.Observer fo = new FullscreenManager.Observer() {
            @Override public void onEnterFullscreen(Tab tab, FullscreenOptions opt) { update(); }
            @Override public void onExitFullscreen(Tab tab) { update(); }
        };
        mFullscreen.addObserver(fo);
        mCleanups.add(() -> mFullscreen.removeObserver(fo));

        KeyboardVisibilityDelegate.KeyboardVisibilityListener ko = new KeyboardVisibilityDelegate.KeyboardVisibilityListener() {
            @Override public void keyboardObscuringChanged(boolean obscuring) { update(); }
        };
        KeyboardVisibilityDelegate.getInstance().addKeyboardVisibilityListener(ko);
        mCleanups.add(() -> KeyboardVisibilityDelegate.getInstance().removeKeyboardVisibilityListener(ko));

        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { updateDockMargins(); update(); });
        update();
    }

    public BoneDockView dock() { return mDock; }

    public void clearTabSwipe() {
        if (!mSwipeActive && !mSwipeAnimating && mSwipeIncoming == null) return;
        mSwipeActive = mSwipeAnimating = false;
        mSwipeOffsetPx = 0f;
        mSwipeIncoming = null;
        mDock.setSwipePreview(0f, null);
    }

    private SwipeHandler wrapSwipe(SwipeHandler up) {
        return new SwipeHandler() {
            @Override public boolean isSwipeEnabled(@ScrollDirection int dir, MotionEvent ev) { return up.isSwipeEnabled(dir, ev); }
            @Override public void onSwipeStarted(@ScrollDirection int dir, MotionEvent e) {
                if (dir == ScrollDirection.UP || mSwipeAnimating) clearTabSwipe();
                int active = mLayouts.getActiveLayoutType();
                boolean horz = (dir == ScrollDirection.LEFT || dir == ScrollDirection.RIGHT)
                        && (active == LayoutType.BROWSING || active == LayoutType.TOOLBAR_SWIPE) && mSw <= 0.01f;
                up.onSwipeStarted(dir, e);
                if (horz) {
                    mSwipeActive = true;
                    mSwipeAnimating = false;
                    mSwipeFromLeft = dir == ScrollDirection.RIGHT;
                    mSwipeOffsetPx = 0f;
                    int delta = (LocalizationUtils.isLayoutRtl() ^ mSwipeFromLeft) ? -1 : 1;
                    mSwipeIncoming = mHost.adjacentTab(delta);
                    mDock.setSwipePreview(0f, mSwipeIncoming);
                }
            }
            @Override public void onSwipeUpdated(MotionEvent e, float tx, float ty, float dx, float dy) {
                up.onSwipeUpdated(e, tx, ty, dx, dy);
                if (mSwipeActive && !mSwipeAnimating) {
                    int w = Math.max(1, getWidth());
                    mSwipeOffsetPx = mSwipeFromLeft ? BoneMotion.clamp(tx, 0f, w) : BoneMotion.clamp(tx, -w, 0f);
                    mDock.setSwipePreview(mSwipeOffsetPx / w, mSwipeIncoming);
                }
            }
            @Override public void onFling(@ScrollDirection int dir, MotionEvent e, float tx, float ty, float vx, float vy) {
                up.onFling(dir, e, tx, ty, vx, vy);
                if (mSwipeActive && !mSwipeAnimating) {
                    int w = Math.max(1, getWidth());
                    float raw = tx + BoneMotion.clamp(vx / 30f, -w * 0.5f, w * 0.5f);
                    mSwipeOffsetPx = mSwipeFromLeft ? BoneMotion.clamp(raw, 0f, w) : BoneMotion.clamp(raw, -w, 0f);
                    mDock.setSwipePreview(mSwipeOffsetPx / w, mSwipeIncoming);
                }
            }
            @Override public void onSwipeFinished() {
                up.onSwipeFinished();
                if (mSwipeActive && !mSwipeAnimating) {
                    float w = Math.max(1f, getWidth());
                    boolean commit = mSwipeIncoming != null && Math.abs(mSwipeOffsetPx) > Math.min(90f * mDp, w / 3f);
                    mSwipeAnim.set(mSwipeOffsetPx / w);
                    mSwipeAnim.to(commit ? (mSwipeFromLeft ? 1f : -1f) : 0f);
                    mSwipeAnimating = true;
                    mSwipeAnimStartMs = SystemClock.uptimeMillis();
                    mDriver.start();
                }
            }
        };
    }

    public void setLoadProgress(boolean loading, float progress) {
        float c = BoneMotion.clamp01(progress);
        if (loading) {
            if (!mLoading) { mLoading = true; mLoadProgress = Math.max(0.08f, c); mLoadTarget = Math.max(0.10f, c); }
            else mLoadTarget = Math.max(mLoadTarget, Math.max(0.10f, c));
            mDriver.start();
        } else if (c == 0f) {
            mLoading = false;
            mLoadTarget = mLoadProgress = mLoadAlpha = 0f;
            mDock.setLoadProgress(0f, 0f);
        } else if (mLoading) {
            mLoading = false;
            if (c >= 0.9f) mLoadTarget = 1f;
            mDriver.start();
        }
    }

    public void setScrollCollapsed(boolean collapsed) {
        float target = collapsed ? 1f : 0f;
        if (mSearchActive || mSw > 0.01f || mLayouts.getActiveLayoutType() == LayoutType.BONE_SWITCHER) return;
        if (!collapsed && mManualHidden) mManualHidden = false;
        if (mScrollCollapse == target && !mManualHidden) return;
        mScrollCollapse = target;
        update();
    }

    public void resetScrollCollapse() {
        if (mScrollCollapse != 0f || mManualHidden) { mScrollCollapse = 0f; mManualHidden = false; update(); }
    }

    public void setSwitcherMotion(float sw, float cardBottomDeltaY, float cardScale, float followX) {
        float c = BoneMotion.clamp01(sw);
        if (Math.abs(c - mSw) < 0.002f && Math.abs(cardBottomDeltaY - mSwCardBottomDeltaY) < 0.5f
                && Math.abs(cardScale - mSwCardScale) < 0.001f && Math.abs(followX - mSwFollowX) < 0.5f) return;
        boolean crossed = (mSw <= 0.01f) != (c <= 0.01f) || c == 0f;
        mSw = c;
        mSwCardBottomDeltaY = cardBottomDeltaY;
        mSwCardScale = cardScale;
        mSwFollowX = followX;
        if (crossed) update();
        else applyDockState();
    }

    public void setSwitcherDomainSlide(float progress, BoneDockView.@Nullable TabPreview incoming) {
        if (!mSwipeActive && !mSwipeAnimating) mDock.setSwipePreview(progress, incoming);
    }

    public void clearSwitcherDomainSlide() {
        if (!mSwipeActive && !mSwipeAnimating) mDock.setSwipePreview(0f, null);
    }

    public void setControlCenterOpen(boolean open) {
        if (mControlCenterOpen == open) return;
        mControlCenterOpen = open;
        if (open) cancelTracking();
        applyDockState();
    }

    public void setSearchActive(boolean active) {
        if (mSearchActive == active) return;
        mSearchActive = active;
        if (active) cancelTracking();
        update();
    }

    public void update() {
        updateDockMargins();
        if (!mSearchActive) mDock.setDomainState(mHost.currentPreview());
        float bc = mBrowserControls.getBottomControlsHeight() > 0
                ? BoneMotion.clamp01((float) mBrowserControls.getBottomControlOffset() / mBrowserControls.getBottomControlsHeight()) : 0f;
        if (!mHidingDock) {
            mCollapse.to(mSearchActive || mSw > 0.01f ? 0f : (mManualHidden ? 1f : Math.max(bc, mScrollCollapse)));
        }
        applyDockState();
        mDriver.start();
    }

    private void updateDockMargins() {
        BoneBar.DockInsets di = BoneBar.dockInsets(this);
        int side = Math.round(12 * mDp);
        int b = di.totalBottom(), l = side + di.sideLeft(), r = side + di.sideRight();
        if (b == mLastBotM && l == mLastLeftM && r == mLastRightM) return;
        mLastBotM = b; mLastLeftM = l; mLastRightM = r;
        Toast.setGlobalExtraYOffset(b + Math.round((BoneBar.PILL_DP + 14f) * mDp));
        if (mDock.getLayoutParams() instanceof FrameLayout.LayoutParams lp) {
            lp.leftMargin = l; lp.rightMargin = r; lp.bottomMargin = b;
            if (isInLayout()) post(() -> mDock.setLayoutParams(lp));
            else mDock.setLayoutParams(lp);
        }
        if (mRevealEdge.getLayoutParams() instanceof FrameLayout.LayoutParams rlp) {
            rlp.bottomMargin = Math.max(0, b - Math.round(12 * mDp));
            if (isInLayout()) post(() -> mRevealEdge.setLayoutParams(rlp));
            else mRevealEdge.setLayoutParams(rlp);
        }
    }

    private void applyDockState() {
        int active = mLayouts.getActiveLayoutType();
        WindowInsets in = getRootWindowInsets();
        boolean kbShowing = in != null && in.isVisible(WindowInsets.Type.ime());
        boolean hidden = mSearchActive || mControlCenterOpen || mFullscreen.getPersistentFullscreenMode()
                || mBrowserControls.getControlsPosition() == ControlsPosition.TOP
                || (active != LayoutType.BROWSING && active != LayoutType.TOOLBAR_SWIPE
                        && !(active == LayoutType.BONE_SWITCHER && mSw < 0.99f))
                || (mSw <= 0.01f && kbShowing);
        if (hidden) {
            mDock.setVisibility(View.INVISIBLE);
            mDock.setAlpha(0f);
            mRevealEdge.setVisibility(View.GONE);
            return;
        }
        float c = mCollapse.pos();
        mRevealEdge.setVisibility(mManualHidden && active == LayoutType.BROWSING && c > 0.8f ? View.VISIBLE : View.GONE);
        float liftY = mSwCardBottomDeltaY;
        float swAlpha = 1f - BoneMotion.smoothstep(0.42f, 0.78f, mSw);
        float alpha = (1f - c) * swAlpha;
        float tx = mSwFollowX * (1f - BoneMotion.smoothstep(0.45f, 0.85f, mSw));
        float ty = c * (Math.max(mDock.getHeight(), Math.round(BoneBar.PILL_DP * mDp)) + Math.max(0, mLastBotM) + Math.round(24 * mDp))
                + liftY;
        float scale = (1f - 0.04f * c) * mSwCardScale;
        mDock.setVisibility(alpha > 0.01f ? View.VISIBLE : View.INVISIBLE);
        mDock.setAlpha(alpha);
        mDock.setTranslationX(tx);
        mDock.setTranslationY(ty);
        mDock.setScaleX(scale);
        mDock.setScaleY(scale);
        mDock.setPivotX(mDock.getWidth() * 0.5f);
        mDock.setPivotY(mDock.getHeight());
    }

    private boolean onFrame(float dt) {
        boolean more = false;
        if (!mCollapse.atRest()) { mCollapse.advance(dt); more = true; }
        if (mSwipeAnimating) {
            mSwipeAnim.advance(dt);
            if (mSwipeAnim.atRest() || SystemClock.uptimeMillis() - mSwipeAnimStartMs > 500L) clearTabSwipe();
            else { mDock.setSwipePreview(mSwipeAnim.pos(), mSwipeIncoming); more = true; }
        }
        if (mLoading || mLoadAlpha > 0.005f) {
            if (mLoading) {
                mLoadProgress += (mLoadTarget - mLoadProgress) * Math.min(1f, dt * 10f);
                mLoadAlpha = Math.min(1f, mLoadAlpha + dt * 6f);
            } else {
                mLoadProgress += (1f - mLoadProgress) * Math.min(1f, dt * 14f);
                mLoadAlpha = Math.max(0f, mLoadAlpha - dt * 4.5f);
                if (mLoadAlpha <= 0.005f) mLoadProgress = mLoadTarget = mLoadAlpha = 0f;
            }
            mDock.setLoadProgress(mLoadProgress, mLoadAlpha);
            more |= mLoading || mLoadAlpha > 0.005f;
        }
        applyDockState();
        return more || !mCollapse.atRest();
    }

    @Override public boolean shouldDelayChildPressedState() { return true; }

    private float hideSpanPx() {
        return Math.max(mDock.getHeight(), Math.round(BoneBar.PILL_DP * mDp)) + Math.max(0, mLastBotM) + Math.round(24 * mDp);
    }

    private boolean isTouchOnDock(MotionEvent ev) {
        if (mDock.getVisibility() != View.VISIBLE || mDock.getAlpha() < 0.3f) return false;
        float pad = 10f * mDp;
        return ev.getX() >= mDock.getLeft() - pad && ev.getX() <= mDock.getRight() + pad
                && ev.getY() >= mDock.getTop() - pad && ev.getY() <= mDock.getBottom() + pad;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (mDockGestures == null || mSearchActive || mControlCenterOpen || mSw > 0.15f) return false;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                cancelTracking();
                if (!isTouchOnDock(ev)) return false;
                mTrackingDock = true;
                mSwipeStartX = ev.getX();
                mSwipeStartY = ev.getY();
                mHideVel.reset();
                mHideVel.add(ev.getRawY(), ev.getEventTime());
                mDownCopy = MotionEvent.obtain(ev);
                return false;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (!mTrackingDock) return false;
                mHideVel.add(ev.getRawY(), ev.getEventTime());
                float dx = ev.getX() - mSwipeStartX, dy = ev.getY() - mSwipeStartY;
                float claimSlop = mTouchSlop * 0.7f;
                if (Math.hypot(dx, dy) > claimSlop) {
                    if (dy > 0f && dy >= Math.abs(dx) * 1.15f && mLayouts.getActiveLayoutType() == LayoutType.BROWSING) {
                        mHidingDock = true;
                        mDock.clearPressedRipples();
                        clearTabSwipe();
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                        mCollapse.set(BoneMotion.clamp01(dy / Math.max(1f, hideSpanPx())));
                        applyDockState();
                        return true;
                    }
                    if (Math.abs(dx) > Math.abs(dy) * 0.7f || dy < 0f) {
                        mClaimedSwipe = true;
                        mDock.clearPressedRipples();
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                        if (mDownCopy != null) { mDockGestures.onTouchEvent(mDownCopy); mDownCopy.recycle(); mDownCopy = null; }
                        mDockGestures.onTouchEvent(ev);
                        return true;
                    }
                }
                return false;
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { cancelTracking(); return false; }
        }
        return false;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (mHidingDock) {
            int act = ev.getActionMasked();
            mHideVel.add(ev.getRawY(), ev.getEventTime());
            if (act == MotionEvent.ACTION_MOVE) {
                mCollapse.set(BoneMotion.clamp01((ev.getY() - mSwipeStartY) / Math.max(1f, hideSpanPx())));
                applyDockState();
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                float vy = mHideVel.velocity();
                boolean hide = act == MotionEvent.ACTION_UP && (mCollapse.pos() > 0.36f || vy > 450f * mDp);
                mManualHidden = hide;
                if (!hide) mScrollCollapse = 0f;
                mCollapse.to(hide ? 1f : 0f, vy / Math.max(1f, hideSpanPx()));
                mDriver.start();
                cancelTracking();
            }
            return true;
        }
        if (!mClaimedSwipe || mDockGestures == null) return super.onTouchEvent(ev);
        mDockGestures.onTouchEvent(ev);
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) cancelTracking();
        return true;
    }

    private void cancelTracking() {
        mTrackingDock = mClaimedSwipe = mHidingDock = false;
        if (mDownCopy != null) { mDownCopy.recycle(); mDownCopy = null; }
    }

    @Override public WindowInsets onApplyWindowInsets(WindowInsets in) {
        WindowInsets res = super.onApplyWindowInsets(in);
        updateDockMargins();
        applyDockState();
        return res;
    }

    public void destroy() {
        mDriver.stop();
        cancelTracking();
        for (Runnable r : mCleanups) r.run();
        mCleanups.clear();
        if (getParent() instanceof ViewGroup p) p.removeView(this);
    }
}
