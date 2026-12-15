// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.browser_controls.BrowserControlsStateProvider;
import org.chromium.chrome.browser.browser_controls.BrowserControlsStateProvider.ControlsPosition;
import org.chromium.chrome.browser.compositor.CompositorViewHolder;
import org.chromium.chrome.browser.fullscreen.FullscreenManager;
import org.chromium.chrome.browser.layouts.LayoutStateProvider;
import org.chromium.chrome.browser.layouts.LayoutType;
import org.chromium.components.browser_ui.widget.TouchEventObserver;
import org.chromium.components.browser_ui.widget.gesture.SwipeGestureListener;
import org.chromium.components.browser_ui.widget.gesture.SwipeGestureListener.SwipeHandler;
import org.chromium.ui.KeyboardVisibilityDelegate;

/**
 * Bone's unified bottom chrome overlay: owns both the five-button floating dock
 * ({@link BoneDockView}) and the floating domain pill above it, plus the single touch/gesture
 * arbiter for dock swipes, pill tap/long-press/swipe, and band-pass-through to web pages.
 *
 * <p>Sits directly above {@code ToolbarControlContainer} in the activity's coordinator layout
 * (below suggestions, find-in-page, snackbars, and sheets). Completely decoupled from
 * {@code ToolbarPhone} and compositor bitmap captures: pages slide smoothly underneath during
 * horizontal tab swipes, scroll moves the dock directly at 120Hz via {@code bottomControlOffset},
 * and switcher progress smoothly blends the dock dark.
 */
@NullMarked
final class BoneChromeView extends FrameLayout {
    static final int SECURITY_OK = 0;
    static final int SECURITY_WARNING = 1;
    static final int SECURITY_DANGEROUS = 2;

    private static final float PILL_HEIGHT_DP = 32f;
    private static final float PILL_MIN_W_DP = 120f;
    private static final float PILL_MAX_W_DP = 230f;
    private static final float PILL_GAP_DP = 6f;
    private static final float PILL_EDGE_DP = 8f;
    private static final float SIGN_DP = 13f;
    private static final float SIGN_GAP_DP = 5f;
    private static final float HIDE_DRAG_DISTANCE_DP = 72f;
    private static final float REVEAL_DRAG_DISTANCE_DP = 64f;
    private static final float HIDE_COMMIT_FRACTION = 0.35f;
    private static final float REVEAL_COMMIT_FRACTION = 0.30f;
    private static final float FLING_DP_PER_SEC = 500f;

    private static final int INK = 0xD816161B;
    private static final int HAIRLINE = 0x26FFFFFF;
    private static final int WARNING_SIGN = 0xFFFBBF24;
    private static final int DANGER_FILL = 0xF0B3261E;

    interface Host extends BoneDockView.Listener {
        String label();

        boolean hasPage();

        int security();

        void onPillTap();

        void onPillLongPress(View anchor);
    }

    private final Host mHost;
    private final View mToolbar;
    private final BrowserControlsStateProvider mBrowserControls;
    private final FullscreenManager mFullscreen;
    private final LayoutStateProvider mLayouts;
    private final float mDp;
    private final int mTouchSlop;
    private final BoneDockView mDock;
    private final @Nullable SwipeGestureListener mDockGestures;
    private final @Nullable SwipeGestureListener mPillGestures;
    private final @Nullable GestureDetector mPillTapFallback;
    private final @Nullable BandWatch mBand;
    private final @Nullable MultiFingerRevealWatch mRevealWatch;

    // Springs for smooth domain-pill collapse and show/hide.
    private final BoneSpring mCollapse = new BoneSpring(0, 0.001f);
    private final BoneSpring mPillShow = new BoneSpring(0, 0.001f);
    private final BoneSpring mSearchHide = new BoneSpring(0, 0.001f);
    private final Runnable mFrameRunnable = this::frame;

    private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSign = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mProgressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mSignPath = new Path();
    private final Path mPillClip = new Path();
    private final TextPaint mText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mPillRect = new RectF();
    private final RectF mTmpRect = new RectF();
    private final int[] mLoc = new int[2];

    private String mLabel = "";
    private int mSecurity = SECURITY_OK;
    private boolean mSearchActive;
    private boolean mAiActive;
    private float mSwitcherProgress;
    private float mScrollCollapse;
    private boolean mManuallyHidden;
    private float mHideDragProgress = -1f;
    private boolean mLoading;
    private float mLoadTarget;
    private float mLoadProgress;
    private float mLoadAlpha;
    private float mShimmerPhase;
    private int mLastBottomMargin = -1;
    private int mLastLeftMargin = -1;
    private int mLastRightMargin = -1;
    private boolean mFrameQueued;
    private long mLastFrameNanos;

    // Touch arbitration state.
    private static final int TOUCH_NONE = 0;
    private static final int TOUCH_DOCK_SWIPE = 1;
    private static final int TOUCH_PILL = 2;
    private static final int TOUCH_DOCK_PASSIVE = 3;
    private static final int TOUCH_HIDE_DRAG = 4;
    private static final int PILL_UNDECIDED = 0;
    private static final int PILL_FORWARD = 1;
    private static final int PILL_HIDE_DRAG = 2;
    private int mTouchMode = TOUCH_NONE;
    private int mPillSwipeMode = PILL_UNDECIDED;
    private @Nullable MotionEvent mDownCopy;
    private boolean mTrackingDockDown;
    private float mDragDownX;
    private float mDragDownY;
    private float mDragLastY;
    private long mDragLastTime;
    private float mDragVelocityY;
    private boolean mHideArmedHaptic;

    private BrowserControlsStateProvider.@Nullable Observer mControlsObserver;
    private LayoutStateProvider.@Nullable LayoutStateObserver mLayoutObserver;
    private FullscreenManager.@Nullable Observer mFullscreenObserver;
    private KeyboardVisibilityDelegate.@Nullable KeyboardVisibilityListener mKeyboardListener;

    private BoneChromeView(
            Context context,
            Host host,
            View toolbar,
            BrowserControlsStateProvider browserControls,
            FullscreenManager fullscreen,
            LayoutStateProvider layouts,
            @Nullable CompositorViewHolder page,
            @Nullable SwipeHandler swipeHandler) {
        super(context);
        mHost = host;
        mToolbar = toolbar;
        mBrowserControls = browserControls;
        mFullscreen = fullscreen;
        mLayouts = layouts;
        mDp = context.getResources().getDisplayMetrics().density;
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        setWillNotDraw(false);
        setClipChildren(false);
        setClipToPadding(false);

        mText.setTextSize(
                TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_SP, 14, context.getResources().getDisplayMetrics()));
        mText.setTextAlign(Paint.Align.CENTER);
        mFill.setShadowLayer(6 * mDp, 0, 2 * mDp, 0x33000000);
        mLine.setStyle(Paint.Style.STROKE);
        mLine.setStrokeWidth(Math.max(1f, mDp));

        mDock = new BoneDockView(context, host);
        int side = Math.round(8 * mDp);
        FrameLayout.LayoutParams dockLp =
                new FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        Math.round(BoneBar.PILL_DP * mDp),
                        Gravity.BOTTOM);
        dockLp.setMarginStart(side);
        dockLp.setMarginEnd(side);
        addView(mDock, dockLp);

        if (swipeHandler != null) {
            mDockGestures =
                    new SwipeGestureListener(context, swipeHandler) {
                        @Override
                        public boolean onDown(MotionEvent e) {
                            return true;
                        }
                    };
            mPillGestures =
                    new SwipeGestureListener(context, swipeHandler) {
                        @Override
                        public boolean onDown(MotionEvent e) {
                            return true;
                        }

                        @Override
                        public boolean onSingleTapUp(MotionEvent e) {
                            mHost.onPillTap();
                            return true;
                        }

                        @Override
                        public void onLongPress(MotionEvent e) {
                            if (!mSearchActive) {
                                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                                mHost.onPillLongPress(BoneChromeView.this);
                            }
                        }
                    };
            mPillTapFallback = null;
        } else {
            mDockGestures = null;
            mPillGestures = null;
            mPillTapFallback =
                    new GestureDetector(
                            context,
                            new GestureDetector.SimpleOnGestureListener() {
                                @Override
                                public boolean onDown(MotionEvent e) {
                                    return true;
                                }

                                @Override
                                public boolean onSingleTapUp(MotionEvent e) {
                                    mHost.onPillTap();
                                    return true;
                                }

                                @Override
                                public void onLongPress(MotionEvent e) {
                                    if (!mSearchActive) {
                                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                                        mHost.onPillLongPress(BoneChromeView.this);
                                    }
                                }
                            });
        }
        mBand =
                page != null && swipeHandler != null
                        ? new BandWatch(context, page, swipeHandler)
                        : null;
        mRevealWatch = page != null ? new MultiFingerRevealWatch(context, page) : null;
    }

    static @Nullable BoneChromeView attach(
            Host host,
            View toolbar,
            View controls,
            BrowserControlsStateProvider browserControls,
            FullscreenManager fullscreen,
            LayoutStateProvider layouts,
            @Nullable CompositorViewHolder page,
            @Nullable SwipeHandler swipeHandler) {
        if (!(controls.getParent() instanceof ViewGroup parent)) return null;
        BoneChromeView view =
                new BoneChromeView(
                        toolbar.getContext(),
                        host,
                        toolbar,
                        browserControls,
                        fullscreen,
                        layouts,
                        page,
                        swipeHandler);
        parent.addView(
                view,
                parent.indexOfChild(controls) + 1,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        view.observe();
        return view;
    }

    private void observe() {
        mControlsObserver =
                new BrowserControlsStateProvider.Observer() {
                    @Override
                    public void onControlsOffsetChanged(
                            int topOffset,
                            int topControlsMinHeightOffset,
                            boolean topControlsMinHeightChanged,
                            int bottomOffset,
                            int bottomControlsMinHeightOffset,
                            boolean bottomControlsMinHeightChanged,
                            boolean requestNewFrame,
                            boolean isVisibilityForced) {
                        update();
                    }

                    @Override
                    public void onBottomControlsHeightChanged(
                            int bottomControlsHeight, int bottomControlsMinHeight) {
                        update();
                    }

                    @Override
                    public void onControlsPositionChanged(@ControlsPosition int controlsPosition) {
                        update();
                    }
                };
        mBrowserControls.addObserver(mControlsObserver);

        mLayoutObserver =
                new LayoutStateProvider.LayoutStateObserver() {
                    @Override
                    public void onStartedShowing(@LayoutType int layoutType) {
                        update();
                    }

                    @Override
                    public void onFinishedShowing(@LayoutType int layoutType) {
                        update();
                    }
                };
        mLayouts.addObserver(mLayoutObserver);

        mFullscreenObserver =
                new FullscreenManager.Observer() {
                    @Override
                    public void onEnterFullscreen(
                            org.chromium.chrome.browser.tab.Tab tab,
                            org.chromium.chrome.browser.fullscreen.FullscreenOptions options) {
                        update();
                    }

                    @Override
                    public void onExitFullscreen(org.chromium.chrome.browser.tab.Tab tab) {
                        update();
                    }
                };
        mFullscreen.addObserver(mFullscreenObserver);

        mKeyboardListener =
                new KeyboardVisibilityDelegate.KeyboardVisibilityListener() {
                    @Override
                    public void keyboardObscuringChanged(boolean isObscuring) {
                        update();
                    }
                };
        KeyboardVisibilityDelegate.getInstance().addKeyboardVisibilityListener(mKeyboardListener);

        addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    updateDockMargins();
                    update();
                });
        update();
    }

    BoneDockView dock() {
        return mDock;
    }

    void setNavState(int state, boolean enabled) {
        mDock.setNavState(state, enabled);
    }

    void setTabCount(int count) {
        mDock.setTabCount(count);
    }

    void setThemeColors(int pillColor) {
        mDock.setThemeColors(pillColor);
    }

    void setAiEnabled(boolean enabled) {
        mDock.setAiEnabled(enabled);
    }

    void setAiActive(boolean active) {
        if (mAiActive == active) return;
        mAiActive = active;
        update();
    }

    /** Updates the live loading progress bar integrated into the floating URL pill. */
    void setLoadProgress(boolean loading, float progress) {
        float clamped = Math.max(0f, Math.min(1f, progress));
        if (loading) {
            if (!mLoading) {
                mLoading = true;
                mLoadProgress = Math.max(0.08f, clamped);
                mLoadTarget = Math.max(0.10f, clamped);
                mShimmerPhase = 0f;
            } else {
                mLoadTarget = Math.max(mLoadTarget, Math.max(0.10f, clamped));
            }
            scheduleFrame();
        } else {
            if (mLoading) {
                mLoading = false;
                mLoadTarget = clamped >= 0.9f ? 1f : mLoadTarget;
                scheduleFrame();
            } else if (clamped == 0f) {
                mLoadTarget = 0f;
                mLoadProgress = 0f;
                mLoadAlpha = 0f;
                invalidate();
            }
        }
    }

    /**
     * Smoothly tucks or reveals the floating translucent dock on full-bleed page scroll (driven by
     * Chromium's zero-IPC GestureStateListener direction/offset callbacks).
     */
    void setScrollCollapsed(boolean collapsed) {
        float target = collapsed ? 1f : 0f;
        if (mSearchActive
                || mSwitcherProgress > 0.01f
                || mLayouts.getActiveLayoutType() == LayoutType.BONE_SWITCHER) {
            return;
        }
        if (mScrollCollapse != target) {
            mScrollCollapse = target;
            update();
        }
    }

    /** Restores the floating dock to resting position (e.g. on tab switch or new page load). */
    void resetScrollCollapse() {
        if (mScrollCollapse != 0f) {
            mScrollCollapse = 0f;
            update();
        }
    }

    /** Clears manual bar-hide mode (e.g. when switching tabs or opening search). */
    void clearManualHide() {
        if (mManuallyHidden || mHideDragProgress >= 0f) {
            mManuallyHidden = false;
            mHideDragProgress = -1f;
            mScrollCollapse = 0f;
            update();
        }
    }

    /** Manually hides or reveals the bottom bar + URL pill. */
    void setManuallyHidden(boolean hidden) {
        mHideDragProgress = -1f;
        if (hidden) {
            mManuallyHidden = true;
        } else {
            mManuallyHidden = false;
            mScrollCollapse = 0f;
        }
        update();
    }

    /** Called frame-by-frame by BoneSwitcherLayout as the user drags into/out of the switcher. */
    void setSwitcherProgress(float sw) {
        float clamped = Math.max(0f, Math.min(1f, sw));
        if (Math.abs(clamped - mSwitcherProgress) < 0.002f) return;
        mSwitcherProgress = clamped;
        mDock.setSwitcherBlend(clamped);
        update();
    }

    /** Called by BoneSearchController when search opens or closes. */
    void setSearchActive(boolean active) {
        if (mSearchActive == active) return;
        mSearchActive = active;
        if (active) {
            // Hide dock and pill immediately so the real focused search box is completely
            // unobstructed at frame 0 as it rises in 120Hz lockstep with the keyboard.
            mManuallyHidden = false;
            mHideDragProgress = -1f;
            mSearchHide.set(1f);
            cancelActiveGestures();
            if (mBand != null) mBand.cancel();
            if (mRevealWatch != null) mRevealWatch.cancelAndDetach();
        } else {
            mSearchHide.to(0f);
        }
        update();
    }

    /** Drives dock/pill hide directly in lockstep with 120Hz IME animation (0 = shown, 1 = hidden). */
    void setSearchProgressImmediate(float progress) {
        float p = Math.max(0f, Math.min(1f, progress));
        mSearchHide.set(p);
        applyDockState();
        invalidate();
    }

    void update() {
        updateDockMargins();
        if (!mSearchActive) {
            String label = mHost.label();
            int security = label.isEmpty() ? SECURITY_OK : mHost.security();
            if (!label.equals(mLabel) || security != mSecurity) {
                mLabel = label;
                mSecurity = security;
                invalidate();
            }
        }
        mCollapse.to(collapsedFraction());
        mPillShow.to(shouldShowPill() ? 1f : 0f);
        applyDockState();
        syncRevealWatch();
        scheduleFrame();
    }

    private boolean shouldWatchMultiFingerReveal() {
        if (!mManuallyHidden || mSearchActive || mFullscreen.getPersistentFullscreenMode()) {
            return false;
        }
        if (mSwitcherProgress > 0.01f
                || mLayouts.getActiveLayoutType() != LayoutType.BROWSING) {
            return false;
        }
        return true;
    }

    private void syncRevealWatch() {
        if (mRevealWatch == null) return;
        if (shouldWatchMultiFingerReveal() || mRevealWatch.isClaimed()) {
            mRevealWatch.attach();
        } else {
            mRevealWatch.detach();
        }
    }

    private void updateDockMargins() {
        int lift = BoneBar.gestureLiftFor(this);
        int navOverlap = navBarOverlapPx();
        int bottom = navOverlap + lift;

        int side = Math.round(8 * mDp);
        int leftInset = 0;
        int rightInset = 0;
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(this);
        if (insets != null) {
            var nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            var cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout());
            leftInset = Math.max(nav.left, cutout.left);
            rightInset = Math.max(nav.right, cutout.right);
        }
        int left = side + leftInset;
        int right = side + rightInset;

        if (bottom == mLastBottomMargin && left == mLastLeftMargin && right == mLastRightMargin) {
            return;
        }
        mLastBottomMargin = bottom;
        mLastLeftMargin = left;
        mLastRightMargin = right;
        if (mDock.getLayoutParams() instanceof FrameLayout.LayoutParams lp) {
            lp.bottomMargin = bottom;
            lp.leftMargin = left;
            lp.rightMargin = right;
            if (isInLayout()) {
                post(() -> mDock.setLayoutParams(lp));
            } else {
                mDock.setLayoutParams(lp);
            }
        }
    }

    /** How many px of this view's bottom overlap Android's navigation bar (0 if parent is inset). */
    private int navBarOverlapPx() {
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(this);
        if (insets == null) return 0;
        int nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
        getLocationInWindow(mLoc);
        int windowBottom = getRootView().getHeight();
        int ownBottom = mLoc[1] + getHeight();
        return Math.max(0, nav - Math.max(0, windowBottom - ownBottom));
    }

    /** Total bottom inset for the collapsed domain pill when the dock has scrolled away. */
    private float collapsedPillBottomInset() {
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(this);
        if (insets == null) return 0;
        int nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
        int gestures = insets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures()).bottom;
        var sys = insets.getInsets(WindowInsetsCompat.Type.systemGestures());
        boolean gestureNav = gestures > nav || sys.left > 0 || sys.right > 0;
        float held =
                gestureNav
                        ? Math.max(nav, gestures) + (BoneBar.GESTURE_MARGIN_DP - PILL_EDGE_DP) * mDp
                        : nav;
        getLocationInWindow(mLoc);
        int windowBottom = getRootView().getHeight();
        float ownBottom = mLoc[1] + getHeight();
        return Math.max(0f, held - Math.max(0f, windowBottom - ownBottom));
    }

    private float collapsedFraction() {
        if (mSwitcherProgress > 0.01f
                || mLayouts.getActiveLayoutType() == LayoutType.BONE_SWITCHER) {
            return 0f;
        }
        if (mHideDragProgress >= 0f) {
            return mHideDragProgress;
        }
        if (mManuallyHidden) {
            return 1f;
        }
        int height = mBrowserControls.getBottomControlsHeight();
        int range = height - mBrowserControls.getBottomControlsMinHeight();
        float controlsFrac = 0f;
        if (range > 0) {
            float offset = mBrowserControls.getBottomControlOffset();
            controlsFrac = Math.max(0f, Math.min(1f, offset / range));
        }
        return Math.max(mScrollCollapse, controlsFrac);
    }

    private boolean isWebKeyboardOpen() {
        return !mSearchActive && KeyboardVisibilityDelegate.getInstance().isKeyboardObscuring(this);
    }

    private boolean shouldShowDock() {
        if (mAiActive) return false;
        if (mBrowserControls.getControlsPosition() != ControlsPosition.BOTTOM) return false;
        if (mFullscreen.getPersistentFullscreenMode()) return false;
        if (isWebKeyboardOpen()) return false;
        return true;
    }

    private boolean shouldShowPill() {
        if (mAiActive) return false;
        if (mSearchActive) return false;
        if (mSwitcherProgress > 0.05f) return false;
        if (mBrowserControls.getControlsPosition() != ControlsPosition.BOTTOM) return false;
        int layout = mLayouts.getActiveLayoutType();
        if (layout != LayoutType.BROWSING && layout != LayoutType.TOOLBAR_SWIPE) return false;
        if (mFullscreen.getPersistentFullscreenMode()) return false;
        if (!mHost.hasPage()) return false;
        return !isWebKeyboardOpen();
    }

    private void applyDockState() {
        boolean show = shouldShowDock();
        float hide = Math.max(0f, Math.min(1f, mSearchHide.x));
        float collapse = Math.max(0f, Math.min(1f, mCollapse.x));
        float alpha = show ? Math.max(0f, 1f - 2.0f * hide) * Math.max(0f, 1f - 1.35f * collapse) : 0f;
        mDock.setAlpha(alpha);
        mDock.setVisibility(alpha > 0.01f ? View.VISIBLE : View.INVISIBLE);

        boolean inSwitcher =
                mSwitcherProgress > 0.01f
                        || mLayouts.getActiveLayoutType() == LayoutType.BONE_SWITCHER;
        float dockTravel = Math.round(BoneBar.PILL_DP * mDp) + Math.max(0, mLastBottomMargin) + 16 * mDp;
        float scrollOffset = inSwitcher ? 0f : collapse * dockTravel;
        mDock.setTranslationY(scrollOffset + 12 * mDp * hide);

        // Keep BoneToast's safe bottom clearance in sync with the live dock + domain pill height.
        int navOverlap = navBarOverlapPx();
        int clearance;
        if (!show || hide > 0.5f) {
            clearance = navOverlap;
        } else if (collapse > 0.5f && !inSwitcher) {
            clearance = navOverlap + BoneBar.gestureLiftFor(this);
        } else {
            int dockH = Math.round(BoneBar.PILL_DP * mDp);
            int pillH = shouldShowPill() ? Math.round((PILL_HEIGHT_DP + PILL_GAP_DP) * mDp) : 0;
            clearance = Math.max(navOverlap, mLastBottomMargin) + dockH + pillH;
        }
        BoneBar.setToastClearance(mToolbar, clearance);
    }

    private void scheduleFrame() {
        if (mFrameQueued) return;
        mFrameQueued = true;
        mLastFrameNanos = 0;
        postOnAnimation(mFrameRunnable);
    }

    private void frame() {
        mFrameQueued = false;
        long now = System.nanoTime();
        float dt =
                mLastFrameNanos == 0 ? 1 / 60f : Math.min(0.034f, (now - mLastFrameNanos) / 1e9f);
        mLastFrameNanos = now;
        for (int i = 0; i < 3; i++) {
            mCollapse.step(dt / 3);
            mPillShow.step(dt / 3);
            mSearchHide.step(dt / 3);
        }
        // Smoothly advance the URL-pill loading bar & shimmer while a page is connecting/loading.
        boolean progressAnimating = false;
        if (mLoading) {
            mLoadAlpha = Math.min(1f, mLoadAlpha + dt * 7f);
            float ease = Math.min(1f, dt * 8f);
            mLoadProgress += (mLoadTarget - mLoadProgress) * ease;
            mShimmerPhase = (mShimmerPhase + dt * 1.15f) % 1f;
            progressAnimating = true;
        } else if (mLoadAlpha > 0.005f) {
            mLoadProgress += (mLoadTarget - mLoadProgress) * Math.min(1f, dt * 14f);
            mLoadAlpha = Math.max(0f, mLoadAlpha - dt * 4.2f);
            if (mLoadAlpha <= 0.005f) {
                mLoadAlpha = 0f;
                mLoadProgress = 0f;
                mLoadTarget = 0f;
            } else {
                progressAnimating = true;
            }
        }
        applyDockState();
        invalidate();
        if (progressAnimating
                || !mCollapse.atRest()
                || !mPillShow.atRest()
                || !mSearchHide.atRest()) {
            mFrameQueued = true;
            mLastFrameNanos = now;
            postOnAnimation(mFrameRunnable);
        }
    }

    private float restingDockTop() {
        if (mDock.getHeight() > 0) return mDock.getTop();
        return getHeight()
                - Math.max(0, mLastBottomMargin)
                - Math.round(BoneBar.PILL_DP * mDp);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        drawUrlPill(canvas);
    }

    private void drawUrlPill(Canvas canvas) {
        float hide = Math.max(0f, Math.min(1f, mSearchHide.x));
        float collapse = Math.max(0f, Math.min(1f, mCollapse.x));
        // Hide the URL pill smoothly together with the floating dock when scrolling down so
        // full-bleed reading is 100% unobstructed.
        float show =
                Math.max(0f, Math.min(1f, mPillShow.x))
                        * Math.max(0f, 1f - 2.4f * hide)
                        * Math.max(0f, 1f - 1.6f * collapse);
        if (show <= 0.01f) {
            mPillRect.setEmpty();
            return;
        }
        float h = PILL_HEIGHT_DP * mDp;
        String label = mLabel.isEmpty() ? "Search" : mLabel;
        float sign = mSecurity == SECURITY_OK ? 0 : SIGN_DP * mDp + SIGN_GAP_DP * mDp;
        float w = mText.measureText(label) + sign + 2 * 16 * mDp;
        w = Math.max(PILL_MIN_W_DP * mDp, Math.min(PILL_MAX_W_DP * mDp, w));

        float up = restingDockTop() - PILL_GAP_DP * mDp;
        float dockTravel =
                Math.round(BoneBar.PILL_DP * mDp) + Math.max(0, mLastBottomMargin) + 16 * mDp;
        float bottom = up + collapse * dockTravel;

        float cx = getWidth() / 2f;
        float scale = 0.9f + 0.1f * show;
        float rw = w * scale;
        float rh = h * scale;
        float left = cx - rw / 2f;
        float right = cx + rw / 2f;
        float bot = bottom - (h - rh) / 2f;
        float top = bot - rh;
        mPillRect.set(left, top, right, bot);

        float radius = rh / 2f;
        int ink = mSecurity == SECURITY_DANGEROUS ? DANGER_FILL : INK;
        mFill.setColor(ink);
        mFill.setAlpha(Math.round(((ink >>> 24) & 0xFF) * show));
        canvas.drawRoundRect(mPillRect, radius, radius, mFill);

        // Integrated translucent loading fill + crisp bottom progress track inside the URL pill.
        float loadVis = mLoadAlpha * show;
        if (loadVis > 0.01f) {
            canvas.save();
            mPillClip.rewind();
            mPillClip.addRoundRect(mPillRect, radius, radius, Path.Direction.CW);
            canvas.clipPath(mPillClip);

            float fillW = Math.max(rh * 0.45f, rw * Math.max(0f, Math.min(1f, mLoadProgress)));
            mProgressPaint.setStyle(Paint.Style.FILL);
            mProgressPaint.setColor(0xFFFFFFFF);
            mProgressPaint.setAlpha(Math.round(44 * loadVis));
            canvas.drawRect(left, top, left + fillW, bot, mProgressPaint);

            // Indeterminate shimmer pulse while waiting on initial connection/DNS (e.g. offline).
            if (mLoading && mLoadProgress < 0.35f) {
                float bandW = rw * 0.38f;
                float bandLeft = left - bandW + (rw + bandW) * mShimmerPhase;
                mProgressPaint.setAlpha(Math.round(52 * loadVis));
                canvas.drawRect(bandLeft, top, bandLeft + bandW, bot, mProgressPaint);
            }

            float barH = Math.max(2f, 2.5f * mDp);
            mProgressPaint.setAlpha(Math.round(230 * loadVis));
            canvas.drawRect(left, bot - barH, left + fillW, bot, mProgressPaint);
            canvas.restore();
        }

        mLine.setColor(HAIRLINE);
        mLine.setAlpha(Math.round(((HAIRLINE >>> 24) & 0xFF) * show));
        float in = mLine.getStrokeWidth() / 2f;
        mTmpRect.set(left + in, top + in, right - in, bot - in);
        canvas.drawRoundRect(mTmpRect, radius - in, radius - in, mLine);

        mText.setColor(0xFFFFFFFF);
        mText.setAlpha(Math.round(255 * show * (mLabel.isEmpty() ? 0.6f : 1f)));
        boolean isHost = label.indexOf(' ') < 0 && label.indexOf('/') < 0;
        CharSequence shown =
                TextUtils.ellipsize(
                        label,
                        mText,
                        mPillRect.width() - 2 * 12 * mDp - sign,
                        isHost ? TextUtils.TruncateAt.START : TextUtils.TruncateAt.END);
        Paint.FontMetrics fm = mText.getFontMetrics();
        float baseline = mPillRect.centerY() - (fm.ascent + fm.descent) / 2f;
        float textWidth = mText.measureText(shown, 0, shown.length());
        float textCenter = mPillRect.centerX() + sign / 2f;
        canvas.drawText(shown, 0, shown.length(), textCenter, baseline, mText);
        if (sign > 0) {
            float size = SIGN_DP * mDp * scale;
            float signLeft = textCenter - textWidth / 2f - SIGN_GAP_DP * mDp - size;
            drawWarningSign(canvas, signLeft, mPillRect.centerY(), size, show, ink);
        }
    }

    private void drawWarningSign(
            Canvas canvas, float left, float centerY, float size, float a, int ink) {
        float h = size * 0.88f;
        float top = centerY - h / 2f;
        mSignPath.rewind();
        mSignPath.moveTo(left + size / 2f, top);
        mSignPath.lineTo(left + size, top + h);
        mSignPath.lineTo(left, top + h);
        mSignPath.close();
        int color = mSecurity == SECURITY_DANGEROUS ? 0xFFFFFFFF : WARNING_SIGN;
        mSign.setColor(color);
        mSign.setAlpha(Math.round(255 * a));
        canvas.drawPath(mSignPath, mSign);
        mSign.setColor(ink | 0xFF000000);
        mSign.setAlpha(Math.round(255 * a));
        float bar = Math.max(1f, size * 0.12f);
        float cx = left + size / 2f;
        canvas.drawRect(cx - bar / 2f, top + h * 0.36f, cx + bar / 2f, top + h * 0.70f, mSign);
        canvas.drawRect(
                cx - bar / 2f, top + h * 0.78f, cx + bar / 2f, top + h * 0.78f + bar, mSign);
    }

    Rect pillRectOnScreen() {
        getLocationOnScreen(mLoc);
        return new Rect(
                Math.round(mPillRect.left) + mLoc[0],
                Math.round(mPillRect.top) + mLoc[1],
                Math.round(mPillRect.right) + mLoc[0],
                Math.round(mPillRect.bottom) + mLoc[1]);
    }

    // ---------------------------------------------------------------------------------------
    // Unified touch / gesture routing.

    private boolean isInDockZone(float y) {
        if (mDock.getVisibility() != View.VISIBLE || mDock.getAlpha() < 0.5f) return false;
        float dockVisualTop = mDock.getTop() + mDock.getTranslationY() - BoneBar.ROW_TOP_DP * mDp;
        return y >= dockVisualTop;
    }

    private boolean isOnPill(float x, float y) {
        if (mPillRect.isEmpty() || mPillShow.x < 0.5f) return false;
        float slop = 6 * mDp;
        return x >= mPillRect.left - slop
                && x <= mPillRect.right + slop
                && y >= mPillRect.top - slop
                && y <= mPillRect.bottom + slop;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (mSearchActive || mSearchHide.x > 0.2f) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelTracking();
            float x = event.getX();
            float y = event.getY();
            if (isOnPill(x, y)) {
                mTouchMode = TOUCH_PILL;
                mPillSwipeMode = PILL_UNDECIDED;
                beginDragMetrics(x, y, event.getEventTime());
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            if (isInDockZone(y)) {
                mTrackingDockDown = true;
                mDownCopy = MotionEvent.obtain(event);
                beginDragMetrics(x, y, event.getEventTime());
                return false; // Let dock buttons receive ACTION_DOWN until drag exceeds slop.
            }
            // Band beside the pill (between pill top and dock top): let taps reach the web page,
            // and arm BandWatch to take over only if the finger starts a sideways or upward swipe.
            if (mBand != null
                    && !mPillRect.isEmpty()
                    && mCollapse.x < 0.05f
                    && y >= mPillRect.top - 6 * mDp
                    && y < restingDockTop()) {
                mBand.arm(event);
            }
            return false;
        }
        if (action == MotionEvent.ACTION_MOVE && mTrackingDockDown && mDownCopy != null) {
            updateDragVelocity(event.getY(), event.getEventTime());
            float dx = event.getX() - mDownCopy.getX();
            float dy = event.getY() - mDownCopy.getY();
            if (dx * dx + dy * dy > mTouchSlop * mTouchSlop) {
                mTrackingDockDown = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                if (canManualHideNow() && dy > 0 && dy >= Math.abs(dx) * 1.15f) {
                    mTouchMode = TOUCH_HIDE_DRAG;
                    mHideArmedHaptic = false;
                    updateHideDrag(event.getY());
                    return true;
                }
                mTouchMode = TOUCH_DOCK_SWIPE;
                if (mDockGestures != null) {
                    mDockGestures.onTouchEvent(mDownCopy);
                }
                return true;
            }
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            cancelTracking();
        }
        return false;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (mSearchActive || mSearchHide.x > 0.2f) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            // Reached when ACTION_DOWN landed in dock side margins or gesture lift strip (missed
            // mDock itself) or directly on the pill (intercepted above).
            if (mTouchMode == TOUCH_PILL) {
                if (mPillGestures != null) {
                    mPillGestures.onTouchEvent(event);
                } else if (mPillTapFallback != null) {
                    mPillTapFallback.onTouchEvent(event);
                }
                return true;
            }
            if (isInDockZone(event.getY())) {
                mTouchMode = TOUCH_DOCK_PASSIVE;
                if (mDownCopy != null) mDownCopy.recycle();
                mDownCopy = MotionEvent.obtain(event);
                beginDragMetrics(event.getX(), event.getY(), event.getEventTime());
                if (mDockGestures != null) mDockGestures.onTouchEvent(event);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            return false;
        }
        if (mTouchMode == TOUCH_PILL) {
            if (action == MotionEvent.ACTION_MOVE) {
                updateDragVelocity(event.getY(), event.getEventTime());
                if (mPillSwipeMode == PILL_UNDECIDED) {
                    float dx = event.getX() - mDragDownX;
                    float dy = event.getY() - mDragDownY;
                    if (dx * dx + dy * dy > mTouchSlop * mTouchSlop) {
                        if (canManualHideNow() && dy > 0 && dy >= Math.abs(dx) * 1.15f) {
                            mPillSwipeMode = PILL_HIDE_DRAG;
                            mHideArmedHaptic = false;
                            cancelPillGestureListener();
                        } else {
                            mPillSwipeMode = PILL_FORWARD;
                        }
                    }
                }
                if (mPillSwipeMode == PILL_HIDE_DRAG) {
                    updateHideDrag(event.getY());
                    return true;
                }
            }
            if (mPillSwipeMode == PILL_HIDE_DRAG) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    finishHideDrag(action == MotionEvent.ACTION_UP);
                    cancelTracking();
                }
                return true;
            }
            if (mPillGestures != null) {
                mPillGestures.onTouchEvent(event);
            } else if (mPillTapFallback != null) {
                mPillTapFallback.onTouchEvent(event);
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                cancelTracking();
            }
            return true;
        }
        if (mTouchMode == TOUCH_HIDE_DRAG) {
            if (action == MotionEvent.ACTION_MOVE) {
                updateDragVelocity(event.getY(), event.getEventTime());
                updateHideDrag(event.getY());
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                finishHideDrag(action == MotionEvent.ACTION_UP);
                cancelTracking();
            }
            return true;
        }
        if (mTouchMode == TOUCH_DOCK_SWIPE || mTouchMode == TOUCH_DOCK_PASSIVE) {
            if (mTouchMode == TOUCH_DOCK_PASSIVE && action == MotionEvent.ACTION_MOVE) {
                updateDragVelocity(event.getY(), event.getEventTime());
                float dx = event.getX() - mDragDownX;
                float dy = event.getY() - mDragDownY;
                if (canManualHideNow()
                        && dx * dx + dy * dy > mTouchSlop * mTouchSlop
                        && dy > 0
                        && dy >= Math.abs(dx) * 1.15f) {
                    cancelDockGestureListener();
                    mTouchMode = TOUCH_HIDE_DRAG;
                    mHideArmedHaptic = false;
                    updateHideDrag(event.getY());
                    return true;
                }
            }
            if (mDockGestures != null) mDockGestures.onTouchEvent(event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                cancelTracking();
            }
            return true;
        }
        return false;
    }

    private boolean canManualHideNow() {
        return !mSearchActive
                && mSwitcherProgress <= 0.01f
                && mLayouts.getActiveLayoutType() == LayoutType.BROWSING;
    }

    private void beginDragMetrics(float x, float y, long eventTime) {
        mDragDownX = x;
        mDragDownY = y;
        mDragLastY = y;
        mDragLastTime = eventTime;
        mDragVelocityY = 0f;
        mHideArmedHaptic = false;
    }

    private void updateDragVelocity(float y, long eventTime) {
        long dt = eventTime - mDragLastTime;
        if (dt > 0) {
            float instant = (y - mDragLastY) * 1000f / dt;
            mDragVelocityY = mDragVelocityY == 0f ? instant : mDragVelocityY * 0.45f + instant * 0.55f;
            mDragLastY = y;
            mDragLastTime = eventTime;
        }
    }

    private void updateHideDrag(float y) {
        float progress = Math.max(0f, Math.min(1f, (y - mDragDownY) / (HIDE_DRAG_DISTANCE_DP * mDp)));
        mHideDragProgress = progress;
        boolean armed = progress >= HIDE_COMMIT_FRACTION;
        if (armed != mHideArmedHaptic) {
            mHideArmedHaptic = armed;
            if (armed) BoneHaptics.armed(this);
            else BoneHaptics.disarmed(this);
        }
        mCollapse.set(progress);
        applyDockState();
        invalidate();
    }

    private void finishHideDrag(boolean allowCommit) {
        float progress = Math.max(0f, mHideDragProgress);
        boolean commit =
                allowCommit
                        && (progress >= HIDE_COMMIT_FRACTION
                                || mDragVelocityY >= FLING_DP_PER_SEC * mDp);
        if (commit && !mHideArmedHaptic) {
            BoneHaptics.tick(this);
        }
        mHideArmedHaptic = false;
        mHideDragProgress = -1f;
        if (commit) {
            setManuallyHidden(true);
        } else {
            update();
        }
    }

    private void cancelPillGestureListener() {
        long now = SystemClock.uptimeMillis();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
        if (mPillGestures != null) mPillGestures.onTouchEvent(cancel);
        else if (mPillTapFallback != null) mPillTapFallback.onTouchEvent(cancel);
        cancel.recycle();
    }

    private void cancelDockGestureListener() {
        if (mDockGestures == null) return;
        long now = SystemClock.uptimeMillis();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
        mDockGestures.onTouchEvent(cancel);
        cancel.recycle();
    }

    private void onMultiFingerRevealDrag(float dragUp) {
        float clamped = Math.max(0f, Math.min(1f, dragUp));
        mHideDragProgress = 1f - clamped;
        mCollapse.set(mHideDragProgress);
        applyDockState();
        invalidate();
    }

    private void onMultiFingerRevealEnd(boolean commit) {
        mHideDragProgress = -1f;
        if (commit) {
            setManuallyHidden(false);
        } else {
            update();
        }
    }

    private void cancelActiveGestures() {
        int mode = mTouchMode;
        int pillMode = mPillSwipeMode;
        cancelTracking();
        if (mHideDragProgress >= 0f) {
            mHideDragProgress = -1f;
            update();
        }
        if (mode == TOUCH_NONE || mode == TOUCH_HIDE_DRAG) return;
        if (mode == TOUCH_PILL && pillMode == PILL_HIDE_DRAG) return;
        long now = SystemClock.uptimeMillis();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
        if (mode == TOUCH_PILL) {
            if (mPillGestures != null) mPillGestures.onTouchEvent(cancel);
            else if (mPillTapFallback != null) mPillTapFallback.onTouchEvent(cancel);
        } else if (mDockGestures != null) {
            mDockGestures.onTouchEvent(cancel);
        }
        cancel.recycle();
    }

    private void cancelTracking() {
        mTouchMode = TOUCH_NONE;
        mPillSwipeMode = PILL_UNDECIDED;
        mTrackingDockDown = false;
        mHideArmedHaptic = false;
        if (mDownCopy != null) {
            mDownCopy.recycle();
            mDownCopy = null;
        }
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        update();
        return super.onApplyWindowInsets(insets);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(mFrameRunnable);
        mFrameQueued = false;
        cancelActiveGestures();
        if (mControlsObserver != null) {
            mBrowserControls.removeObserver(mControlsObserver);
            mControlsObserver = null;
        }
        if (mLayoutObserver != null) {
            mLayouts.removeObserver(mLayoutObserver);
            mLayoutObserver = null;
        }
        if (mFullscreenObserver != null) {
            mFullscreen.removeObserver(mFullscreenObserver);
            mFullscreenObserver = null;
        }
        if (mKeyboardListener != null) {
            KeyboardVisibilityDelegate.getInstance()
                    .removeKeyboardVisibilityListener(mKeyboardListener);
            mKeyboardListener = null;
        }
        if (mBand != null) mBand.cancel();
        if (mRevealWatch != null) mRevealWatch.cancelAndDetach();
    }

    /**
     * Watches touches that start beside the domain pill (in the band between pill top and dock
     * top): taps and downward scrolls stay with the web page; only sideways or upward swipes are
     * taken over for tab switching or the card switcher.
     */
    private static final class BandWatch implements TouchEventObserver {
        private final CompositorViewHolder mPage;
        private final SwipeGestureListener mGestures;
        private final int mSlop;
        private boolean mArmed;
        private boolean mClaimed;
        private @Nullable MotionEvent mDown;
        private float mDownX;
        private float mDownY;

        BandWatch(Context context, CompositorViewHolder page, SwipeHandler handler) {
            mPage = page;
            mSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            mGestures =
                    new SwipeGestureListener(context, handler) {
                        @Override
                        public boolean onDown(MotionEvent e) {
                            return true;
                        }
                    };
        }

        void arm(MotionEvent down) {
            cancel();
            mArmed = true;
            mDownX = down.getRawX();
            mDownY = down.getRawY();
            mDown = MotionEvent.obtain(down);
            mPage.addTouchEventObserver(this);
        }

        void cancel() {
            if (!mArmed && !mClaimed) return;
            boolean wasClaimed = mClaimed;
            mArmed = false;
            mClaimed = false;
            mPage.removeTouchEventObserver(this);
            if (mDown != null) {
                mDown.recycle();
                mDown = null;
            }
            if (wasClaimed) {
                long now = SystemClock.uptimeMillis();
                MotionEvent cancel =
                        MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
                mGestures.onTouchEvent(cancel);
                cancel.recycle();
            }
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            if (!mArmed) return false;
            if (mDown == null || e.getDownTime() != mDown.getDownTime()) {
                cancel();
                return false;
            }
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_MOVE) {
                float dx = e.getRawX() - mDownX;
                float dy = e.getRawY() - mDownY;
                if (dx * dx + dy * dy <= mSlop * mSlop) return false;
                if (dy > Math.abs(dx)) {
                    cancel();
                    return false;
                }
                mArmed = false;
                mClaimed = true;
                if (mDown != null) {
                    mGestures.onTouchEvent(mDown);
                    mDown.recycle();
                    mDown = null;
                }
                mGestures.onTouchEvent(e);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                cancel();
            }
            return false;
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent e) {
            if (!mClaimed) return false;
            mGestures.onTouchEvent(e);
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                cancel();
            }
            return true;
        }
    }

    /**
     * Attached to {@link CompositorViewHolder} only while the bar is hidden (manually or via
     * scroll). Watches for a parallel 2-finger (or 3+-finger) upward swipe anywhere on the page
     * and smoothly drags the floating dock + URL pill back into view. Rejects 2-finger pinch-zoom
     * by requiring fingers to move upward together with minimal spread change, avoiding both web
     * zoom collisions and OEM global 3-finger gestures.
     */
    private final class MultiFingerRevealWatch implements TouchEventObserver {
        private final CompositorViewHolder mPage;
        private final int mSlop;
        private boolean mAttached;
        private boolean mTracking;
        private boolean mClaimed;
        private boolean mResolved;
        private boolean mSendingCancel;
        private boolean mArmedHaptic;
        private int mTrackedCount;
        private float mStartAvgX;
        private float mStartAvgY;
        private float mStartSpread;
        private float mStartY0;
        private float mStartY1;
        private float mLastAvgY;
        private long mLastTime;
        private float mVelocityY;
        private float mLastDrag;

        MultiFingerRevealWatch(Context context, CompositorViewHolder page) {
            mPage = page;
            mSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        boolean isClaimed() {
            return mClaimed;
        }

        void attach() {
            if (mAttached) return;
            mAttached = true;
            mPage.addTouchEventObserver(this);
        }

        void detach() {
            if (!mAttached) return;
            mAttached = false;
            reset();
            mPage.removeTouchEventObserver(this);
        }

        void cancelAndDetach() {
            if (mClaimed && !mResolved) {
                mResolved = true;
                onMultiFingerRevealEnd(false);
            }
            detach();
        }

        private void reset() {
            mTracking = false;
            mClaimed = false;
            mResolved = false;
            mArmedHaptic = false;
            mTrackedCount = 0;
            mVelocityY = 0f;
            mLastDrag = 0f;
        }

        private void anchor(MotionEvent e) {
            mTracking = true;
            mTrackedCount = e.getPointerCount();
            mStartAvgX = avgX(e);
            mStartAvgY = avgY(e);
            mStartSpread = spread(e);
            mStartY0 = e.getY(0);
            mStartY1 = e.getY(1);
            mLastAvgY = mStartAvgY;
            mLastTime = e.getEventTime();
            mVelocityY = 0f;
            mLastDrag = 0f;
        }

        @Override
        public boolean mayInterceptTouchSequenceInWebContents() {
            // Required on Android 15+ (InputVizard) so multi-finger pointer events stay routed
            // through CompositorViewHolder while the bar is hidden.
            return true;
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            return mClaimed;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            return mClaimed;
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent e) {
            if (mSendingCancel) return false;
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                reset();
                return false;
            }
            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                if (mClaimed) return true;
                if (e.getPointerCount() >= 2 && shouldWatchMultiFingerReveal()) {
                    anchor(e);
                }
                return false;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                if (mClaimed) {
                    if (!mResolved && e.getPointerCount() >= 2) {
                        updateRevealMove(e);
                    }
                    return true;
                }
                if (mTracking && e.getPointerCount() >= 2) {
                    if (e.getPointerCount() != mTrackedCount) {
                        anchor(e);
                        return false;
                    }
                    float curX = avgX(e);
                    float curY = avgY(e);
                    updateRevealVelocity(curY, e.getEventTime());
                    float dx = curX - mStartAvgX;
                    float dy = curY - mStartAvgY;
                    if (Math.abs(dx) > mSlop * 2f || dy > mSlop * 2f) {
                        mTracking = false;
                        return false;
                    }
                    if (e.getPointerCount() == 2) {
                        float dSpread = Math.abs(spread(e) - mStartSpread);
                        if (dSpread > mSlop * 1.4f && dSpread > Math.abs(dy) * 0.45f) {
                            // Fingers are pinching or spreading: let web pinch-zoom handle it.
                            mTracking = false;
                            return false;
                        }
                        boolean bothUp =
                                (e.getY(0) - mStartY0) < -mSlop * 0.45f
                                        && (e.getY(1) - mStartY1) < -mSlop * 0.45f;
                        if (-dy > mSlop
                                && -dy >= Math.abs(dx) * 0.9f
                                && bothUp
                                && dSpread <= Math.abs(dy) * 0.45f) {
                            claim(e);
                            return true;
                        }
                    } else if (-dy > mSlop && -dy >= Math.abs(dx) * 0.9f) {
                        claim(e);
                        return true;
                    }
                }
                return false;
            }
            if (action == MotionEvent.ACTION_POINTER_UP) {
                if (mClaimed) {
                    if (!mResolved && (e.getPointerCount() - 1) < 2) {
                        resolveReveal(/* allowCommit= */ true);
                    }
                    return true;
                }
                if (mTracking && (e.getPointerCount() - 1) < 2) {
                    mTracking = false;
                }
                return false;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (mClaimed) {
                    if (!mResolved) {
                        resolveReveal(action == MotionEvent.ACTION_UP);
                    }
                    reset();
                    syncRevealWatch();
                    return true;
                }
                reset();
                return false;
            }
            return mClaimed;
        }

        private void claim(MotionEvent e) {
            mClaimed = true;
            mResolved = false;
            mArmedHaptic = false;
            sendCancelToPage(e);
            updateRevealMove(e);
        }

        private void updateRevealVelocity(float curY, long eventTime) {
            long dt = eventTime - mLastTime;
            if (dt > 0) {
                float instant = (curY - mLastAvgY) * 1000f / dt;
                mVelocityY = mVelocityY == 0f ? instant : mVelocityY * 0.45f + instant * 0.55f;
                mLastAvgY = curY;
                mLastTime = eventTime;
            }
        }

        private void updateRevealMove(MotionEvent e) {
            float curY = avgY(e);
            updateRevealVelocity(curY, e.getEventTime());
            float dragUp =
                    Math.max(0f, Math.min(1f, (mStartAvgY - curY) / (REVEAL_DRAG_DISTANCE_DP * mDp)));
            mLastDrag = dragUp;
            boolean armed = dragUp >= REVEAL_COMMIT_FRACTION;
            if (armed != mArmedHaptic) {
                mArmedHaptic = armed;
                if (armed) BoneHaptics.armed(BoneChromeView.this);
                else BoneHaptics.disarmed(BoneChromeView.this);
            }
            onMultiFingerRevealDrag(dragUp);
        }

        private void resolveReveal(boolean allowCommit) {
            mResolved = true;
            boolean commit =
                    allowCommit
                            && (mLastDrag >= REVEAL_COMMIT_FRACTION
                                    || mVelocityY <= -FLING_DP_PER_SEC * mDp);
            if (commit && !mArmedHaptic) {
                BoneHaptics.tick(BoneChromeView.this);
            }
            mArmedHaptic = false;
            onMultiFingerRevealEnd(commit);
        }

        private void sendCancelToPage(MotionEvent source) {
            MotionEvent cancel = MotionEvent.obtain(source);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            mSendingCancel = true;
            try {
                mPage.dispatchTouchEvent(cancel);
            } finally {
                mSendingCancel = false;
                cancel.recycle();
            }
        }

        private float spread(MotionEvent e) {
            float dx = e.getX(1) - e.getX(0);
            float dy = e.getY(1) - e.getY(0);
            return (float) Math.hypot(dx, dy);
        }

        private float avgX(MotionEvent e) {
            int n = e.getPointerCount();
            float sum = 0f;
            for (int i = 0; i < n; i++) sum += e.getX(i);
            return sum / n;
        }

        private float avgY(MotionEvent e) {
            int n = e.getPointerCount();
            float sum = 0f;
            for (int i = 0; i < n; i++) sum += e.getY(i);
            return sum / n;
        }
    }
}
