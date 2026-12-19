// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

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
import org.chromium.components.browser_ui.widget.gesture.SwipeGestureListener.ScrollDirection;
import org.chromium.components.browser_ui.widget.gesture.SwipeGestureListener.SwipeHandler;
import org.chromium.ui.KeyboardVisibilityDelegate;
import org.chromium.ui.base.LocalizationUtils;

/**
 * Bone v3's unified bottom chrome overlay: owns the single 54dp floating glass dock
 * ({@link BoneDockView}), the zero-delay swipe-up-on-{@code +} Scan QR action bubble, and the
 * touch/gesture arbiter for horizontal tab swipes, upward switcher entry, downward manual bar hide,
 * and 2-finger swipe-up reveal.
 */
@NullMarked
final class BoneChromeView extends FrameLayout {
    static final int SECURITY_OK = 0;
    static final int SECURITY_WARNING = 1;
    static final int SECURITY_DANGEROUS = 2;

    private static final float HIDE_DRAG_DISTANCE_DP = 72f;
    private static final float REVEAL_DRAG_DISTANCE_DP = 64f;
    private static final float HIDE_COMMIT_FRACTION = 0.35f;
    private static final float REVEAL_COMMIT_FRACTION = 0.30f;
    private static final float FLING_DP_PER_SEC = 500f;
    private static final float QR_POP_ARM_DP = 44f;

    interface Host extends BoneDockView.Listener {
        String label();

        boolean hasPage();

        int security();

        boolean isAdShieldActive();

        boolean isCurrentTabPinned();

        BoneDockView.@Nullable TabPreview adjacentTab(int indexDelta);
    }

    private final Host mHost;
    private final View mToolbar;
    private final BrowserControlsStateProvider mBrowserControls;
    private final FullscreenManager mFullscreen;
    private final LayoutStateProvider mLayouts;
    private final float mDp;
    private final int mTouchSlop;
    private final BoneDockView mDock;
    private final LinearLayout mQrBubble;
    private final GradientDrawable mQrBubbleBg = new GradientDrawable();
    private final QrBubbleIcon mQrBubbleIcon;
    private final TextView mQrBubbleLabel;
    private final @Nullable SwipeGestureListener mDockGestures;
    private final @Nullable MultiFingerRevealWatch mRevealWatch;

    private final BoneSpring mCollapse = new BoneSpring(0, 0.001f);
    private final BoneSpring mSearchHide = new BoneSpring(0, 0.001f);
    private final BoneSpring mQrPop = new BoneSpring(0, 0.001f);
    private final Runnable mFrameRunnable = this::frame;
    private final int[] mLoc = new int[2];

    private boolean mSearchActive;
    private boolean mControlCenterOpen;
    private float mSwitcherProgress;
    private float mSwitcherCardBottomDeltaY;
    private float mSwitcherCardScale = 1f;
    private float mSwitcherFollowX;
    private float mScrollCollapse;
    private boolean mManuallyHidden;
    private float mHideDragProgress = -1f;
    private boolean mLoading;
    private float mLoadTarget;
    private float mLoadProgress;
    private float mLoadAlpha;
    private int mLastBottomMargin = -1;
    private int mLastLeftMargin = -1;
    private int mLastRightMargin = -1;
    private boolean mFrameQueued;
    private long mLastFrameNanos;

    // Touch arbitration state.
    private static final int TOUCH_NONE = 0;
    private static final int TOUCH_DOCK_SWIPE = 1;
    private static final int TOUCH_DOCK_PASSIVE = 2;
    private static final int TOUCH_HIDE_DRAG = 3;
    private static final int TOUCH_PLUS_QR = 4;
    private int mTouchMode = TOUCH_NONE;
    private @Nullable MotionEvent mDownCopy;
    private boolean mTrackingDockDown;
    private boolean mTrackingPlusDown;
    private float mDragDownX;
    private float mDragDownY;
    private float mDragLastY;
    private long mDragLastTime;
    private float mDragVelocityY;
    private boolean mHideArmedHaptic;
    private boolean mQrArmed;

    // 1:1 horizontal dock swipe domain slide state (synchronized with ToolbarSwipeLayout).
    private boolean mTabSwipeActive;
    private boolean mTabSwipeAnimating;
    private boolean mTabSwipeCommitted;
    private @ScrollDirection int mTabSwipeDirection = ScrollDirection.UNKNOWN;
    private float mTabSwipeOffsetPx;
    private float mTabSwipeAnimStart;
    private float mTabSwipeAnimEnd;
    private long mTabSwipeAnimStartMs;
    private long mTabSwipeAnimDurationMs = 1L;
    private BoneDockView.@Nullable TabPreview mTabSwipeIncoming;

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

        setClipChildren(false);
        setClipToPadding(false);

        mDock = new BoneDockView(context, host);
        int side = Math.round(12 * mDp);
        FrameLayout.LayoutParams dockLp =
                new FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        Math.round(BoneBar.PILL_DP * mDp),
                        Gravity.BOTTOM);
        dockLp.setMarginStart(side);
        dockLp.setMarginEnd(side);
        addView(mDock, dockLp);

        // Zero-delay swipe-up-on-"+" Scan QR bubble.
        mQrBubble = new LinearLayout(context);
        mQrBubble.setOrientation(LinearLayout.HORIZONTAL);
        mQrBubble.setGravity(Gravity.CENTER_VERTICAL);
        mQrBubble.setPadding(
                Math.round(15 * mDp), Math.round(11 * mDp), Math.round(16 * mDp), Math.round(11 * mDp));
        mQrBubbleBg.setCornerRadius(Math.round(24 * mDp));
        mQrBubbleBg.setColor(0xF01C1C23);
        mQrBubbleBg.setStroke(Math.max(1, Math.round(0.85f * mDp)), 0x2AFFFFFF);
        mQrBubble.setBackground(mQrBubbleBg);
        mQrBubble.setElevation(14f * mDp);
        mQrBubble.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        int h = view.getHeight();
                        outline.setRoundRect(0, 0, view.getWidth(), h, h / 2f);
                    }
                });
        mQrBubbleIcon = new QrBubbleIcon(mDp);
        ImageView qrIv = new ImageView(context);
        qrIv.setImageDrawable(mQrBubbleIcon);
        LinearLayout.LayoutParams qrIvLp =
                new LinearLayout.LayoutParams(Math.round(18 * mDp), Math.round(18 * mDp));
        qrIvLp.setMarginEnd(Math.round(8 * mDp));
        mQrBubble.addView(qrIv, qrIvLp);

        mQrBubbleLabel = new TextView(context);
        mQrBubbleLabel.setText("Scan QR");
        mQrBubbleLabel.setTextColor(0xFFF5F5F8);
        mQrBubbleLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mQrBubbleLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        mQrBubble.addView(mQrBubbleLabel);
        mQrBubble.setVisibility(View.INVISIBLE);
        mQrBubble.setAlpha(0f);

        FrameLayout.LayoutParams qrLp =
                new FrameLayout.LayoutParams(
                        LayoutParams.WRAP_CONTENT,
                        Math.round(46 * mDp),
                        Gravity.BOTTOM | Gravity.END);
        qrLp.setMarginEnd(side);
        qrLp.bottomMargin = Math.round(78 * mDp);
        addView(mQrBubble, qrLp);

        if (swipeHandler != null) {
            mDockGestures =
                    new SwipeGestureListener(context, wrapDockSwipeHandler(swipeHandler)) {
                        @Override
                        public boolean onDown(MotionEvent e) {
                            return true;
                        }
                    };
        } else {
            mDockGestures = null;
        }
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
                        if (layoutType == LayoutType.BONE_SWITCHER
                                || (layoutType == LayoutType.BROWSING && mTabSwipeAnimating)) {
                            clearTabSwipe();
                        }
                        update();
                    }

                    @Override
                    public void onFinishedShowing(@LayoutType int layoutType) {
                        if (layoutType == LayoutType.BROWSING && mTabSwipeAnimating) {
                            clearTabSwipe();
                        }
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

    void clearTabSwipe() {
        if (!mTabSwipeActive && !mTabSwipeAnimating && mTabSwipeIncoming == null) return;
        mTabSwipeActive = false;
        mTabSwipeAnimating = false;
        mTabSwipeCommitted = false;
        mTabSwipeDirection = ScrollDirection.UNKNOWN;
        mTabSwipeOffsetPx = 0f;
        mTabSwipeIncoming = null;
        mDock.setSwipePreview(0f, null);
    }

    private SwipeHandler wrapDockSwipeHandler(SwipeHandler upstream) {
        return new SwipeHandler() {
            @Override
            public boolean isSwipeEnabled(@ScrollDirection int direction, MotionEvent triggerEvent) {
                return upstream.isSwipeEnabled(direction, triggerEvent);
            }

            @Override
            public void onSwipeStarted(@ScrollDirection int direction, MotionEvent e) {
                if (direction == ScrollDirection.UP) {
                    clearTabSwipe();
                } else if (mTabSwipeAnimating) {
                    clearTabSwipe();
                }
                boolean startTabSwipe =
                        (direction == ScrollDirection.LEFT || direction == ScrollDirection.RIGHT)
                                && (mLayouts.getActiveLayoutType() == LayoutType.BROWSING
                                        || mLayouts.getActiveLayoutType()
                                                == LayoutType.TOOLBAR_SWIPE)
                                && mSwitcherProgress <= 0.01f;
                upstream.onSwipeStarted(direction, e);
                if (startTabSwipe) {
                    boolean dragFromLeftEdge = direction == ScrollDirection.RIGHT;
                    int delta = (LocalizationUtils.isLayoutRtl() ^ dragFromLeftEdge) ? -1 : 1;
                    mTabSwipeActive = true;
                    mTabSwipeAnimating = false;
                    mTabSwipeCommitted = false;
                    mTabSwipeDirection = direction;
                    mTabSwipeOffsetPx = 0f;
                    mTabSwipeIncoming = mHost.adjacentTab(delta);
                    mDock.setSwipePreview(0f, mTabSwipeIncoming);
                }
            }

            @Override
            public void onSwipeUpdated(MotionEvent e, float tx, float ty, float dx, float dy) {
                upstream.onSwipeUpdated(e, tx, ty, dx, dy);
                if (mTabSwipeActive && !mTabSwipeAnimating) {
                    updateTabSwipeOffset(tx);
                }
            }

            @Override
            public void onFling(
                    @ScrollDirection int direction,
                    MotionEvent e,
                    float tx,
                    float ty,
                    float vx,
                    float vy) {
                upstream.onFling(direction, e, tx, ty, vx, vy);
                if (mTabSwipeActive && !mTabSwipeAnimating) {
                    float w = Math.max(1f, getWidth());
                    float kickRange = w * 0.5f;
                    float kickX = Math.max(-kickRange, Math.min(kickRange, vx / 30f));
                    updateTabSwipeOffset(tx + kickX);
                }
            }

            @Override
            public void onSwipeFinished() {
                upstream.onSwipeFinished();
                if (mTabSwipeActive && !mTabSwipeAnimating) {
                    finishTabSwipe();
                }
            }
        };
    }

    private void updateTabSwipeOffset(float tx) {
        float w = Math.max(1f, getWidth());
        boolean dragFromLeftEdge = mTabSwipeDirection == ScrollDirection.RIGHT;
        float offsetStart = dragFromLeftEdge ? 0f : w;
        mTabSwipeOffsetPx = Math.max(0f, Math.min(w, offsetStart + tx)) - offsetStart;
        mDock.setSwipePreview(mTabSwipeOffsetPx / w, mTabSwipeIncoming);
    }

    private void finishTabSwipe() {
        float w = Math.max(1f, getWidth());
        float commitDist = Math.min(90f * mDp, w / 3f);
        float start = mTabSwipeOffsetPx / w;
        float end = 0f;
        boolean committed = false;
        if (mTabSwipeOffsetPx > commitDist && mTabSwipeIncoming != null) {
            end = 1f;
            committed = true;
        } else if (mTabSwipeOffsetPx < -commitDist && mTabSwipeIncoming != null) {
            end = -1f;
            committed = true;
        }
        mTabSwipeAnimating = true;
        mTabSwipeCommitted = committed;
        mTabSwipeAnimStart = start;
        mTabSwipeAnimEnd = end;
        mTabSwipeAnimStartMs = SystemClock.uptimeMillis();
        mTabSwipeAnimDurationMs = Math.max(1L, (long) (500f * Math.abs(end - start)));
        scheduleFrame();
    }

    void refreshAccent() {
        mDock.refreshAccent();
        applyDockState();
    }

    void setNavState(int state, boolean enabled) {
        mDock.setNavState(state, enabled);
    }

    void setTabCount(int count) {
        mDock.setTabCount(count);
    }

    void setThemeColors(int pillColor, boolean incognito) {
        mDock.setThemeColors(pillColor, incognito);
    }

    void setLoadProgress(boolean loading, float progress) {
        float clamped = Math.max(0f, Math.min(1f, progress));
        if (loading) {
            if (!mLoading) {
                mLoading = true;
                mLoadProgress = Math.max(0.08f, clamped);
                mLoadTarget = Math.max(0.10f, clamped);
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
                mDock.setLoadProgress(0f, 0f);
            }
        }
    }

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

    void resetScrollCollapse() {
        if (mScrollCollapse != 0f) {
            mScrollCollapse = 0f;
            update();
        }
    }

    void clearManualHide() {
        boolean changed = mManuallyHidden || mHideDragProgress >= 0f || mScrollCollapse != 0f;
        if (changed) {
            mManuallyHidden = false;
            mHideDragProgress = -1f;
            mScrollCollapse = 0f;
            update();
        }
    }

    /** Cancels any pending dock/plus drag tracking (e.g. when a long-press menu opens). */
    void onDockLongPressTriggered() {
        cancelTracking();
    }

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

    void setSwitcherMotion(float sw, float cardBottomDeltaY, float cardScale, float followX) {
        float clamped = Math.max(0f, Math.min(1f, sw));
        boolean changed =
                Math.abs(clamped - mSwitcherProgress) >= 0.002f
                        || Math.abs(cardBottomDeltaY - mSwitcherCardBottomDeltaY) >= 0.5f
                        || Math.abs(cardScale - mSwitcherCardScale) >= 0.001f
                        || Math.abs(followX - mSwitcherFollowX) >= 0.5f;
        if (!changed) return;
        boolean crossedThreshold =
                (mSwitcherProgress <= 0.01f) != (clamped <= 0.01f) || clamped == 0f;
        mSwitcherProgress = clamped;
        mSwitcherCardBottomDeltaY = cardBottomDeltaY;
        mSwitcherCardScale = cardScale;
        mSwitcherFollowX = followX;
        if (crossedThreshold) {
            update();
        } else {
            applyDockState();
        }
    }

    /**
     * Drives the browsing dock's 1:1 domain slide during a 2D swipe-up + sideways gesture in
     * {@link BoneSwitcherLayout} so the URL moves continuously with the finger rather than
     * snapping at the midpoint.
     */
    void setSwitcherDomainSlide(float progress, BoneDockView.@Nullable TabPreview incoming) {
        if (mTabSwipeActive || mTabSwipeAnimating) return;
        mDock.setSwipePreview(progress, incoming);
    }

    void clearSwitcherDomainSlide() {
        if (mTabSwipeActive || mTabSwipeAnimating) return;
        mDock.setSwipePreview(0f, null);
    }

    void setControlCenterOpen(boolean open) {
        if (mControlCenterOpen == open) return;
        mControlCenterOpen = open;
        if (open) cancelTracking();
        applyDockState();
    }

    void setSearchActive(boolean active) {
        if (mSearchActive == active) return;
        mSearchActive = active;
        if (active) {
            mManuallyHidden = false;
            mHideDragProgress = -1f;
            mSearchHide.set(1f);
            cancelActiveGestures();
            if (mRevealWatch != null) mRevealWatch.cancelAndDetach();
        } else {
            mSearchHide.to(0f);
        }
        update();
    }

    void setSearchProgressImmediate(float progress) {
        float p = Math.max(0f, Math.min(1f, progress));
        mSearchHide.set(p);
        applyDockState();
    }

    Rect pillRectOnScreen() {
        return mDock.glassPillRectOnScreen();
    }

    void update() {
        updateDockMargins();
        if (!mSearchActive) {
            String label = mHost.label();
            int security = label.isEmpty() ? SECURITY_OK : mHost.security();
            mDock.setDomainState(
                    label,
                    mHost.hasPage(),
                    security,
                    mHost.isAdShieldActive(),
                    mHost.isCurrentTabPinned());
        }
        mCollapse.to(collapsedFraction());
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

        int side = Math.round(12 * mDp);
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
            if (isInLayout()) post(() -> mDock.setLayoutParams(lp));
            else mDock.setLayoutParams(lp);
        }
        if (mQrBubble.getLayoutParams() instanceof FrameLayout.LayoutParams qlp) {
            qlp.bottomMargin = bottom + Math.round((BoneBar.PILL_DP + 14f) * mDp);
            qlp.setMarginEnd(LocalizationUtils.isLayoutRtl() ? left : right);
            if (isInLayout()) post(() -> mQrBubble.setLayoutParams(qlp));
            else mQrBubble.setLayoutParams(qlp);
        }
    }

    private int navBarOverlapPx() {
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(this);
        if (insets == null) return 0;
        int nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
        getLocationInWindow(mLoc);
        int windowBottom = getRootView().getHeight();
        int ownBottom = mLoc[1] + getHeight();
        return Math.max(0, nav - Math.max(0, windowBottom - ownBottom));
    }

    private float collapsedFraction() {
        if (mSwitcherProgress > 0.01f
                || mLayouts.getActiveLayoutType() == LayoutType.BONE_SWITCHER) {
            return 0f;
        }
        if (mHideDragProgress >= 0f) return mHideDragProgress;
        if (mManuallyHidden) return 1f;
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
        if (mControlCenterOpen) return false;
        if (mBrowserControls.getControlsPosition() != ControlsPosition.BOTTOM) return false;
        if (mFullscreen.getPersistentFullscreenMode()) return false;
        if (isWebKeyboardOpen()) return false;
        return true;
    }

    private void applyDockState() {
        boolean show = shouldShowDock();
        float hide = Math.max(0f, Math.min(1f, mSearchHide.x));
        float collapse = Math.max(0f, Math.min(1f, mCollapse.x));
        float sw = mSwitcherProgress;
        // Browsing dock rides UP with the lifting card, staying 100% crisp through the slight-up +
        // sideways tab-swipe band (sw <= 0.22), then smoothly dissolving (0.22 -> 0.58) as the
        // switcher's own bottom bar rises from below the bottom edge.
        float swU = Math.max(0f, Math.min(1f, (sw - 0.22f) / 0.36f));
        float swFade = 1f - swU * swU * (3f - 2f * swU);
        float alpha =
                show
                        ? Math.max(0f, 1f - 1.25f * hide)
                                * Math.max(0f, 1f - 1.35f * collapse)
                                * swFade
                        : 0f;
        mDock.setAlpha(alpha);
        mDock.setVisibility(alpha > 0.01f ? View.VISIBLE : View.INVISIBLE);

        int navOverlap = navBarOverlapPx();
        int dockBottomMargin =
                mLastBottomMargin >= 0
                        ? mLastBottomMargin
                        : (navOverlap + BoneBar.gestureLiftFor(this));
        float dockTravel =
                Math.round(BoneBar.PILL_DP * mDp) + Math.max(0, mLastBottomMargin) + 16 * mDp;
        if (sw > 0.001f) {
            float sc = Math.max(0.5f, Math.min(1f, mSwitcherCardScale));
            if (mDock.getWidth() > 0 && mDock.getHeight() > 0) {
                mDock.setPivotX(mDock.getWidth() * 0.5f);
                mDock.setPivotY(mDock.getHeight());
            }
            mDock.setScaleX(sc);
            mDock.setScaleY(sc);
            float followWeight = Math.min(1f, sw / 0.12f);
            mDock.setTranslationX(mSwitcherFollowX * followWeight);
            float swLiftY = mSwitcherCardBottomDeltaY + dockBottomMargin * (1f - sc);
            mDock.setTranslationY(collapse * dockTravel + 12 * mDp * hide + swLiftY);
        } else {
            mDock.setScaleX(1f);
            mDock.setScaleY(1f);
            mDock.setTranslationX(0f);
            mDock.setTranslationY(collapse * dockTravel + 12 * mDp * hide);
        }

        // Swipe-up-on-"+" Scan QR bubble.
        float qp = Math.max(0f, Math.min(1.15f, mQrPop.x));
        if (qp > 0.02f) {
            float t = Math.min(1f, qp);
            mQrBubble.setVisibility(View.VISIBLE);
            mQrBubble.setAlpha(Math.min(1f, t * 1.6f));
            float ty = (1f - t) * 26 * mDp - (mQrArmed ? 6 * mDp : 0f);
            float sc = 0.76f + (mQrArmed ? 0.31f : 0.24f) * t;
            mQrBubble.setTranslationY(ty);
            mQrBubble.setScaleX(sc);
            mQrBubble.setScaleY(sc);
            boolean incognito = mDock.isIncognito();
            int armedBg = BoneAccent.armedBubbleFill(getContext(), incognito);
            int armedInk = BoneAccent.armedBubbleInk(getContext(), incognito);
            int armedStroke = BoneAccent.armedBubbleStroke(getContext(), incognito);
            mQrBubbleBg.setColor(mQrArmed ? armedBg : 0xEB1A1A22);
            mQrBubbleBg.setStroke(
                    Math.max(1, Math.round(0.85f * mDp)), mQrArmed ? armedStroke : 0x2EFFFFFF);
            mQrBubbleLabel.setTextColor(mQrArmed ? armedInk : 0xFFF5F5F8);
            mQrBubbleIcon.setColor(mQrArmed ? armedInk : 0xFFF5F5F8);
            mQrBubble.invalidate();
        } else {
            mQrBubble.setVisibility(View.INVISIBLE);
            mQrBubble.setAlpha(0f);
        }

        // Keep BoneToast deliberately positioned right above whichever bottom chrome is active,
        // measured from the window bottom so BoneToast can convert cleanly to any snackbar parent.
        int windowBottom = getRootView().getHeight();
        getLocationInWindow(mLoc);
        int ownBottomInWindow = mLoc[1] + getHeight();
        int parentLift = windowBottom > 0 ? Math.max(0, windowBottom - ownBottomInWindow) : 0;
        int dockBottomFromWindow = parentLift + dockBottomMargin;
        int barClearance = dockBottomFromWindow + Math.round(BoneBar.PILL_DP * mDp);
        if (mDock.getHeight() > 0 && sw <= 0.002f && Math.abs(mDock.getTranslationY()) < 1f) {
            mDock.getLocationInWindow(mLoc);
            if (mLoc[1] > 0 && windowBottom > mLoc[1]) {
                barClearance = Math.max(barClearance, windowBottom - mLoc[1]);
            }
        }
        boolean inSwitcher =
                mSwitcherProgress > 0.25f
                        || mLayouts.getActiveLayoutType() == LayoutType.BONE_SWITCHER;
        int clearance;
        if (inSwitcher) {
            // Switcher bottom bar matches the browsing dock's 54dp height and resting Y.
            clearance = barClearance;
        } else if (!show || hide > 0.5f) {
            clearance = parentLift + navOverlap;
        } else if (collapse > 0.5f) {
            clearance = parentLift + navOverlap + BoneBar.gestureLiftFor(this);
        } else {
            clearance = barClearance;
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
            mSearchHide.step(dt / 3);
            mQrPop.step(dt / 3);
        }
        boolean progressAnimating = false;
        if (mLoading) {
            mLoadAlpha = Math.min(1f, mLoadAlpha + dt * 7f);
            mLoadProgress += (mLoadTarget - mLoadProgress) * Math.min(1f, dt * 8f);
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
        boolean tabSwipeAnimating = false;
        if (mTabSwipeAnimating) {
            long elapsed = SystemClock.uptimeMillis() - mTabSwipeAnimStartMs;
            float t = Math.max(0f, Math.min(1f, (float) elapsed / mTabSwipeAnimDurationMs));
            float eased = 1f - (1f - t) * (1f - t);
            float progress = mTabSwipeAnimStart + (mTabSwipeAnimEnd - mTabSwipeAnimStart) * eased;
            mDock.setSwipePreview(progress, mTabSwipeIncoming);
            if (t >= 1f) {
                if (!mTabSwipeCommitted || elapsed > mTabSwipeAnimDurationMs + 500L) {
                    clearTabSwipe();
                } else {
                    tabSwipeAnimating = true;
                }
            } else {
                tabSwipeAnimating = true;
            }
        }
        mDock.setLoadProgress(mLoadProgress, mLoadAlpha);
        applyDockState();
        if (progressAnimating
                || tabSwipeAnimating
                || !mCollapse.atRest()
                || !mSearchHide.atRest()
                || !mQrPop.atRest()) {
            mFrameQueued = true;
            mLastFrameNanos = now;
            postOnAnimation(mFrameRunnable);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Unified touch / gesture routing.

    private boolean isInDockZone(float y) {
        if (mDock.getVisibility() != View.VISIBLE || mDock.getAlpha() < 0.4f) return false;
        float dockVisualTop =
                mDock.getTop() + Math.max(0f, mDock.getTranslationY()) - BoneBar.ROW_TOP_DP * mDp;
        return y >= dockVisualTop;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                && mTouchMode == TOUCH_NONE
                && (mSearchActive || mSearchHide.x > 0.2f || mSwitcherProgress > 0.15f)) {
            return false;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (mSearchActive || mSearchHide.x > 0.2f || mSwitcherProgress > 0.15f) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelTracking();
            float x = event.getX();
            float y = event.getY();
            if (mDock.isPointOnPlusInParent(x, y)) {
                mTrackingPlusDown = true;
                mDownCopy = MotionEvent.obtain(event);
                beginDragMetrics(x, y, event.getEventTime());
                return false; // Let "+" click normally unless dragged upward.
            }
            if (isInDockZone(y)) {
                mTrackingDockDown = true;
                mDownCopy = MotionEvent.obtain(event);
                beginDragMetrics(x, y, event.getEventTime());
                return false;
            }
            return false;
        }
        if (action == MotionEvent.ACTION_MOVE && (mTrackingPlusDown || mTrackingDockDown) && mDownCopy != null) {
            updateDragVelocity(event.getY(), event.getEventTime());
            float dx = event.getX() - mDownCopy.getX();
            float dy = event.getY() - mDownCopy.getY();
            float claimSlop = mTouchSlop * 0.65f;
            if (dx * dx + dy * dy > claimSlop * claimSlop) {
                boolean wasPlus = mTrackingPlusDown;
                mTrackingPlusDown = false;
                mTrackingDockDown = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                // Zero-delay swipe up on "+" -> Scan QR action bubble!
                if (wasPlus && dy < 0 && -dy >= Math.abs(dx) * 0.9f) {
                    clearTabSwipe();
                    mTouchMode = TOUCH_PLUS_QR;
                    mQrArmed = false;
                    mQrPop.set(0.18f);
                    BoneHaptics.tick(this);
                    updateQrDrag(event.getX(), event.getY());
                    return true;
                }
                if (canManualHideNow() && dy > 0 && dy >= Math.abs(dx) * 1.15f) {
                    clearTabSwipe();
                    mTouchMode = TOUCH_HIDE_DRAG;
                    mHideArmedHaptic = false;
                    updateHideDrag(event.getY());
                    return true;
                }
                mTouchMode = TOUCH_DOCK_SWIPE;
                if (mDockGestures != null) {
                    mDockGestures.onTouchEvent(mDownCopy);
                    mDockGestures.onTouchEvent(event);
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
        if (mSearchActive
                || mSearchHide.x > 0.2f
                || (mSwitcherProgress > 0.15f && mTouchMode == TOUCH_NONE)) {
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (mTrackingPlusDown) {
                mTouchMode = TOUCH_DOCK_PASSIVE;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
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
        if (mTouchMode == TOUCH_DOCK_PASSIVE && mTrackingPlusDown) {
            if (action == MotionEvent.ACTION_MOVE) {
                updateDragVelocity(event.getY(), event.getEventTime());
                float dx = event.getX() - mDragDownX;
                float dy = event.getY() - mDragDownY;
                if (dx * dx + dy * dy > mTouchSlop * mTouchSlop) {
                    mTrackingPlusDown = false;
                    if (dy < 0 && -dy >= Math.abs(dx) * 0.9f) {
                        clearTabSwipe();
                        mTouchMode = TOUCH_PLUS_QR;
                        mQrArmed = false;
                        mQrPop.set(0.18f);
                        BoneHaptics.tick(this);
                        updateQrDrag(event.getX(), event.getY());
                        return true;
                    }
                    if (canManualHideNow() && dy > 0 && dy >= Math.abs(dx) * 1.15f) {
                        clearTabSwipe();
                        mTouchMode = TOUCH_HIDE_DRAG;
                        mHideArmedHaptic = false;
                        updateHideDrag(event.getY());
                        return true;
                    }
                    mTouchMode = TOUCH_DOCK_SWIPE;
                    if (mDownCopy != null && mDockGestures != null) {
                        mDockGestures.onTouchEvent(mDownCopy);
                        mDockGestures.onTouchEvent(event);
                    }
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                cancelTracking();
                return true;
            }
        }
        if (mTouchMode == TOUCH_PLUS_QR) {
            if (action == MotionEvent.ACTION_MOVE) {
                updateDragVelocity(event.getY(), event.getEventTime());
                updateQrDrag(event.getX(), event.getY());
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                boolean recentFlick =
                        event.getEventTime() - mDragLastTime <= 80
                                && mDragVelocityY < -360f * mDp
                                && isInQrHorizontalZone(event.getX());
                boolean launch =
                        action == MotionEvent.ACTION_UP
                                && (mQrArmed || (mQrPop.x > 0.65f && recentFlick));
                mQrArmed = false;
                mQrPop.to(0f);
                scheduleFrame();
                cancelTracking();
                if (launch) {
                    BoneHaptics.tick(this);
                    mHost.onScan();
                }
            }
            return true;
        }
        if (mTouchMode == TOUCH_HIDE_DRAG) {
            if (action == MotionEvent.ACTION_MOVE) {
                updateDragVelocity(event.getY(), event.getEventTime());
                updateHideDrag(event.getY());
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                finishHideDrag(action == MotionEvent.ACTION_UP, event.getEventTime());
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

    private boolean isInQrHorizontalZone(float x) {
        return LocalizationUtils.isLayoutRtl()
                ? x <= 190f * mDp
                : x >= getWidth() - 190f * mDp;
    }

    private void updateQrDrag(float x, float y) {
        float upPx = mDragDownY - y;
        float progress = Math.max(0f, Math.min(1.15f, 0.18f + upPx / (58f * mDp)));
        mQrPop.set(progress);
        boolean armed = upPx >= QR_POP_ARM_DP * mDp && isInQrHorizontalZone(x);
        if (armed != mQrArmed) {
            mQrArmed = armed;
            if (armed) BoneHaptics.armed(this);
            else BoneHaptics.disarmed(this);
        }
        applyDockState();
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
            mDragVelocityY =
                    mDragVelocityY == 0f ? instant : mDragVelocityY * 0.45f + instant * 0.55f;
            mDragLastY = y;
            mDragLastTime = eventTime;
        }
    }

    private void updateHideDrag(float y) {
        float progress =
                Math.max(0f, Math.min(1f, (y - mDragDownY) / (HIDE_DRAG_DISTANCE_DP * mDp)));
        mHideDragProgress = progress;
        boolean armed = progress >= HIDE_COMMIT_FRACTION;
        if (armed != mHideArmedHaptic) {
            mHideArmedHaptic = armed;
            if (armed) BoneHaptics.armed(this);
            else BoneHaptics.disarmed(this);
        }
        mCollapse.set(progress);
        applyDockState();
    }

    private void finishHideDrag(boolean allowCommit, long eventTime) {
        float progress = Math.max(0f, mHideDragProgress);
        boolean recentFlick =
                eventTime - mDragLastTime <= 80 && mDragVelocityY >= FLING_DP_PER_SEC * mDp;
        boolean commit = allowCommit && (progress >= HIDE_COMMIT_FRACTION || recentFlick);
        if (commit && !mHideArmedHaptic) BoneHaptics.tick(this);
        mHideArmedHaptic = false;
        mHideDragProgress = -1f;
        if (commit) setManuallyHidden(true);
        else update();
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
    }

    private void onMultiFingerRevealEnd(boolean commit) {
        mHideDragProgress = -1f;
        if (commit) setManuallyHidden(false);
        else update();
    }

    private void cancelActiveGestures() {
        int mode = mTouchMode;
        cancelTracking();
        clearTabSwipe();
        mQrArmed = false;
        mQrPop.set(0f);
        if (mHideDragProgress >= 0f) {
            mHideDragProgress = -1f;
            update();
        }
        if (mode == TOUCH_DOCK_SWIPE || mode == TOUCH_DOCK_PASSIVE) {
            cancelDockGestureListener();
        }
    }

    private void cancelTracking() {
        mTouchMode = TOUCH_NONE;
        mTrackingDockDown = false;
        mTrackingPlusDown = false;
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
        if (mRevealWatch != null) mRevealWatch.cancelAndDetach();
    }

    // ---------------------------------------------------------------------------------------
    // QR bubble icon.

    private static final class QrBubbleIcon extends Drawable {
        private final float mDp;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();

        QrBubbleIcon(float dp) {
            mDp = dp;
            mPaint.setColor(0xFFF5F5F8);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setStrokeWidth(1.85f * dp);
        }

        void setColor(int color) {
            if (mPaint.getColor() == color) return;
            mPaint.setColor(color);
            invalidateSelf();
        }

        @Override
        public void draw(Canvas c) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            float d = mDp;
            float s = 5.0f * d;
            mRect.set(cx - 6.8f * d, cy - 6.8f * d, cx - 6.8f * d + s, cy - 6.8f * d + s);
            c.drawRoundRect(mRect, 1.2f * d, 1.2f * d, mPaint);
            mRect.set(cx + 6.8f * d - s, cy - 6.8f * d, cx + 6.8f * d, cy - 6.8f * d + s);
            c.drawRoundRect(mRect, 1.2f * d, 1.2f * d, mPaint);
            mRect.set(cx - 6.8f * d, cy + 6.8f * d - s, cx - 6.8f * d + s, cy + 6.8f * d);
            c.drawRoundRect(mRect, 1.2f * d, 1.2f * d, mPaint);
            c.drawLine(cx + 2.0f * d, cy + 2.0f * d, cx + 6.2f * d, cy + 2.0f * d, mPaint);
            c.drawLine(cx + 2.0f * d, cy + 2.0f * d, cx + 2.0f * d, cy + 6.2f * d, mPaint);
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(@Nullable ColorFilter filter) {}

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    // ---------------------------------------------------------------------------------------
    // Multi-finger upward swipe reveal while bar is manually hidden (InputVizard compatible).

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
                if (e.getPointerCount() >= 2 && shouldWatchMultiFingerReveal()) anchor(e);
                return false;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                if (mClaimed) {
                    if (!mResolved && e.getPointerCount() >= 2) updateRevealMove(e);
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
                    if (!mResolved && (e.getPointerCount() - 1) < 2) resolveReveal(true);
                    return true;
                }
                if (mTracking && (e.getPointerCount() - 1) < 2) mTracking = false;
                return false;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (mClaimed) {
                    if (!mResolved) resolveReveal(action == MotionEvent.ACTION_UP);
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
            boolean recentFlick =
                    SystemClock.uptimeMillis() - mLastTime <= 100
                            && mVelocityY <= -FLING_DP_PER_SEC * mDp;
            boolean commit =
                    allowCommit && (mLastDrag >= REVEAL_COMMIT_FRACTION || recentFlick);
            if (commit && !mArmedHaptic) BoneHaptics.tick(BoneChromeView.this);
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
            return (float) Math.hypot(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0));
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
