// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import org.chromium.base.CommandLine;
import org.chromium.base.ContextUtils;
import org.chromium.base.ThreadUtils;
import org.chromium.base.supplier.NonNullObservableSupplier;
import org.chromium.base.supplier.ObservableSuppliers;
import org.chromium.base.supplier.SettableNonNullObservableSupplier;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.R;
import org.chromium.chrome.browser.browser_controls.BrowserControlsStateProvider;
import org.chromium.chrome.browser.browser_controls.BrowserControlsStateProvider.ControlsPosition;
import org.chromium.chrome.browser.compositor.layouts.Layout;
import org.chromium.chrome.browser.compositor.layouts.LayoutManagerHost;
import org.chromium.chrome.browser.compositor.layouts.LayoutManagerImpl;
import org.chromium.chrome.browser.compositor.layouts.LayoutRenderHost;
import org.chromium.chrome.browser.compositor.layouts.components.LayoutTab;
import org.chromium.chrome.browser.flags.ChromeSwitches;
import org.chromium.chrome.browser.incognito.IncognitoUtils;
import org.chromium.chrome.browser.layouts.EventFilter;
import org.chromium.chrome.browser.layouts.LayoutType;
import org.chromium.chrome.browser.layouts.scene_layer.SceneLayer;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.recent_tabs.RecentlyClosedBridge;
import org.chromium.chrome.browser.recent_tabs.RecentlyClosedEntry;
import org.chromium.chrome.browser.recent_tabs.RecentlyClosedTab;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab.TabLaunchType;
import org.chromium.chrome.browser.tab.TabSelectionType;
import org.chromium.chrome.browser.tab_ui.TabContentManager;
import org.chromium.chrome.browser.tabmodel.TabClosingSource;
import org.chromium.chrome.browser.tabmodel.TabClosureParams;
import org.chromium.chrome.browser.tabmodel.TabModel;
import org.chromium.chrome.browser.tabmodel.TabModelSelector;
import org.chromium.chrome.browser.tabmodel.TabModelSelectorTabModelObserver;
import org.chromium.chrome.browser.tabmodel.TabModelUtils;
import org.chromium.components.browser_ui.widget.gesture.BackPressHandler.BackPressResult;
import org.chromium.components.browser_ui.widget.gesture.SwipeGestureListener.ScrollDirection;
import org.chromium.components.browser_ui.widget.gesture.SwipeGestureListener.SwipeHandler;
import org.chromium.components.embedder_support.util.UrlUtilities;
import org.chromium.content_public.browser.LoadUrlParams;
import org.chromium.ui.base.Clipboard;
import org.chromium.ui.base.DeviceFormFactor;
import org.chromium.ui.base.PageTransition;
import org.chromium.ui.mojom.WindowOpenDisposition;
import org.chromium.ui.resources.ResourceManager;
import org.chromium.url.GURL;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * Bone v3's 3D Stacked Horizontal Cards tab switcher with Arc-desktop-style Pinned Dock and
 * 3-bucket switcher chrome ({@code Tabs | Private | Closed} + detached {@code +} with swipe-up
 * Scan QR).
 *
 * <p>Cards are rendered by the Chromium compositor ({@link BoneSwitcherSceneLayer}) with strictly
 * 2D horizontal foreshortening ({@code scaleX = scaleY * cos(ry)}), depth dimming, strict
 * back-to-front ordering, and a C1 peel-out arc ({@code 92u * sin(pi*|d|)^1.35}) so cards never
 * clip into each other while scrolling.
 */
@NullMarked
public class BoneSwitcherLayout extends Layout {
    static final int BACKGROUND = 0xFF0B0B0D;
    private static final float PROTO_WIDTH = 380f;
    private static final float SWITCH_TRAVEL = 300f;
    private static final float DECK_DRAG_PITCH = 245f;

    private static final int BUCKET_NORMAL = 0;
    private static final int BUCKET_PRIVATE = 1;
    private static final int BUCKET_CLOSED = 2;

    private static final int MODE_NONE = 0;
    private static final int MODE_TABS = 1;
    private static final int MODE_SW = 2;
    private static final int MODE_CLOSE = 3;
    private static final int MODE_BUCKET = 4;
    private static final float CLOSE_LIFT = 145f;
    private static final float LONG_CLOSE_DEADZONE = 40f;
    private static final float LONG_CLOSE_TOP_FRAC = 0.30f;

    private static final WeakHashMap<LayoutManagerImpl, Consumer<Float>> sProgressListeners =
            new WeakHashMap<>();
    private static final WeakHashMap<LayoutManagerImpl, WeakReference<BoneSwitcherLayout>>
            sByManager = new WeakHashMap<>();

    private final LayoutManagerHost mHost;
    private final LayoutManagerImpl mManager;
    private final CardFilter mFilter;
    private final SettableNonNullObservableSupplier<Boolean> mBackPress =
            ObservableSuppliers.createNonNull(false);
    private final NonNullObservableSupplier<Boolean> mUpstreamBackPress;
    private final SettableNonNullObservableSupplier<Boolean> mMergedBackPress =
            ObservableSuppliers.createNonNull(false);

    private @Nullable BoneSwitcherSceneLayer mSceneLayer;
    private @Nullable TabModelSelectorTabModelObserver mModelObserver;
    private @Nullable RecentlyClosedBridge mRecentlyClosedBridge;
    private final List<RecentlyClosedTab> mClosedTabs = new ArrayList<>();

    private final BoneSpring mSw = new BoneSpring(0, 0.001f);
    private final BoneSpring mPos = new BoneSpring(0, 0.001f);
    private final BoneSpring mBucketPos = new BoneSpring(0, 0.002f);
    private final BoneSpring mBarFollowX = new BoneSpring(0, 0.5f);
    private final BoneSpring mQrPop = new BoneSpring(0, 0.001f);

    private int mBucket = BUCKET_NORMAL;
    private int mCardBucket = BUCKET_NORMAL;
    private final List<Card> mCards = new ArrayList<>();
    private final List<Card> mPeerCards = new ArrayList<>();
    private int mPeerBucket = -1;
    private float mPeerPos;
    private float mSavedNormalPos = -1f;
    private float mSavedPrivatePos = -1f;
    private boolean mBucketScrubbing;
    private boolean mNeedsSync;
    private int mThumbnailSlots = 2;
    private int mLiveTabId = Tab.INVALID_TAB_ID;
    private int mOpenTabId = Tab.INVALID_TAB_ID;
    private boolean mClosingTab;
    private boolean mEmptyStateAsked;
    private boolean mInShow;

    private @Nullable List<Integer> mSentVisibleIds;
    private int mSentPrimaryId = Tab.INVALID_TAB_ID;

    // Bar swipe state (from page into switcher).
    private int mBarMode = MODE_NONE;
    private boolean mEntryPending;
    private boolean mBarFromPage;
    private boolean mBarCloseLocked;
    private boolean mBarLongCloseArmed;
    private @Nullable Card mBarLongCloseCard;
    private boolean mDirectCloseReturnToPage;
    private float mBarP0;
    private float mBarS0;
    private float mBarLastTx;
    private final float[] mBarSamples = new float[3 * 16];
    private int mBarSampleCount;
    private float mBarFlingVx = Float.NaN;
    private float mBarFlingVy = Float.NaN;

    // Overlay views over the compositor.
    private @Nullable ViewGroup mContainer;
    private @Nullable FrameLayout mOverlay;
    private float mOverlayWidth;
    private float mViewportTop;
    private final int[] mLocation = new int[2];
    private @Nullable TextView mHeader;
    private @Nullable FrameLayout mFocusDeck;
    private @Nullable FocusSlot mFocusSlotA;
    private @Nullable FocusSlot mFocusSlotB;
    private @Nullable TextView mEmptyNormalHint;
    private @Nullable TextView mEmptyPrivateHint;
    private @Nullable ScrollView mClosedScroll;
    private @Nullable LinearLayout mClosedList;
    private @Nullable LinearLayout mBottomStack;
    private @Nullable SegmentPillView mSegPill;
    private @Nullable TextView mSegNormal;
    private @Nullable TextView mSegPrivate;
    private @Nullable TextView mSegClosed;
    private @Nullable ImageButton mPlusBtn;
    private @Nullable GradientDrawable mPlusBg;
    private @Nullable SwitcherPlusIcon mPlusIcon;
    private @Nullable LinearLayout mQrBubble;
    private @Nullable GradientDrawable mQrBubbleBg;
    private @Nullable TextView mQrBubbleText;
    private @Nullable BoneMenu mContextMenu;
    private boolean mQrArmed;
    private boolean mClosedDirty = true;
    private int mLastSegNormal = -1;
    private int mLastSegPrivate = -1;
    private int mLastSegClosed = -1;
    private float mLastPaintedBucketPos = Float.NaN;
    private boolean mLastPaintedScrubbing;
    private long mLastUpdateNs;

    private final Runnable mPinsListener =
            () -> ThreadUtils.postOnUiThread(this::scheduleSync);

    private final Runnable mAccentListener =
            () ->
                    ThreadUtils.postOnUiThread(
                            () -> {
                                mLastPaintedBucketPos = Float.NaN;
                                mClosedDirty = true;
                                updateSegmentLabelsAndThumb();
                                requestUpdate();
                            });

    private final Runnable mToastListener =
            () -> ThreadUtils.postOnUiThread(this::requestUpdate);

    private static final class FocusSlot extends LinearLayout {
        final TextView title;
        final TextView domain;

        FocusSlot(Context context, float u) {
            super(context);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            title = new TextView(context);
            title.setTextColor(0xFFF5F5F8);
            title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 14.5f * u);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setGravity(Gravity.CENTER_HORIZONTAL);
            domain = new TextView(context);
            domain.setTextColor(0x99F5F5F8);
            domain.setTextSize(TypedValue.COMPLEX_UNIT_PX, 11.5f * u);
            domain.setSingleLine(true);
            domain.setEllipsize(TextUtils.TruncateAt.END);
            domain.setGravity(Gravity.CENTER_HORIZONTAL);
            addView(title);
            addView(domain);
        }
    }

    private static final class Card {
        final int tabId;
        final boolean incognito;
        final BoneSpring lift = new BoneSpring(0, 0.3f);
        final BoneSpring shift = new BoneSpring(0, 0.3f);
        boolean closing;
        @Nullable LayoutTab layoutTab;

        Card(int tabId, boolean incognito) {
            this.tabId = tabId;
            this.incognito = incognito;
        }
    }

    /** Pose for a single card in px for the current frame. */
    private static final class CardPose {
        final int index;
        final float d;
        final float ad;
        final float x;
        final float y;
        final float scaleX;
        final float scaleY;
        final float alpha;
        final float dimAlpha;

        CardPose(
                int index,
                float d,
                float ad,
                float x,
                float y,
                float scaleX,
                float scaleY,
                float alpha,
                float dimAlpha) {
            this.index = index;
            this.d = d;
            this.ad = ad;
            this.x = x;
            this.y = y;
            this.scaleX = scaleX;
            this.scaleY = scaleY;
            this.alpha = alpha;
            this.dimAlpha = dimAlpha;
        }
    }

    static void setProgressListener(
            LayoutManagerImpl manager, @Nullable Consumer<Float> listener) {
        if (listener == null) {
            sProgressListeners.remove(manager);
        } else {
            sProgressListeners.put(manager, listener);
        }
    }

    /**
     * Continuous horizontal domain-slide snapshot while the switcher is active (especially during a
     * slightly-up + sideways 2D swipe on the bottom bar), letting {@link BoneDockView} slide the
     * domain pill 1:1 with the finger across tab boundaries instead of snapping at the midpoint.
     */
    static final class DomainSlide {
        final int baseTabId;
        final int incomingTabId;
        final float progress;

        DomainSlide(int baseTabId, int incomingTabId, float progress) {
            this.baseTabId = baseTabId;
            this.incomingTabId = incomingTabId;
            this.progress = progress;
        }
    }

    static @Nullable DomainSlide domainSlide(LayoutManagerImpl manager) {
        WeakReference<BoneSwitcherLayout> ref = sByManager.get(manager);
        BoneSwitcherLayout layout = ref != null ? ref.get() : null;
        if (layout == null
                || !layout.isActive()
                || layout.mBucket == BUCKET_CLOSED
                || layout.mCards.isEmpty()) {
            return null;
        }
        int n = layout.mCards.size();
        float pos = layout.mPos.x;
        if (layout.mOpenTabId != Tab.INVALID_TAB_ID && layout.mBarMode == MODE_NONE) {
            int openIdx = layout.indexOfTab(layout.mOpenTabId);
            if (openIdx < 0
                    || Math.abs(pos - openIdx) < 0.015f
                    || (openIdx == 0 && pos <= 0f)
                    || (openIdx == n - 1 && pos >= n - 1)) {
                return new DomainSlide(layout.mOpenTabId, Tab.INVALID_TAB_ID, 0f);
            }
        }
        if (pos < 0f) {
            return new DomainSlide(
                    layout.mCards.get(0).tabId,
                    Tab.INVALID_TAB_ID,
                    clamp(-pos, 0f, 1f));
        }
        if (pos > n - 1) {
            return new DomainSlide(
                    layout.mCards.get(n - 1).tabId,
                    Tab.INVALID_TAB_ID,
                    -clamp(pos - (n - 1), 0f, 1f));
        }
        int anchor = Math.max(0, Math.min(n - 1, Math.round(pos)));
        float diff = pos - anchor;
        if (Math.abs(diff) < 0.002f) {
            return new DomainSlide(layout.mCards.get(anchor).tabId, Tab.INVALID_TAB_ID, 0f);
        }
        int neighbor = diff > 0f ? anchor + 1 : anchor - 1;
        int incomingId =
                (neighbor >= 0 && neighbor < n)
                        ? layout.mCards.get(neighbor).tabId
                        : Tab.INVALID_TAB_ID;
        return new DomainSlide(layout.mCards.get(anchor).tabId, incomingId, -diff);
    }

    /**
     * Live geometry snapshot of the lifting tab card so {@link BoneChromeView} rides the browsing
     * dock smoothly upward with the finger/card while {@code mBottomStack} rises from below.
     */
    static final class DockMotion {
        final float sw;
        final float cardBottomDeltaY;
        final float cardScale;
        final float followX;

        DockMotion(float sw, float cardBottomDeltaY, float cardScale, float followX) {
            this.sw = sw;
            this.cardBottomDeltaY = cardBottomDeltaY;
            this.cardScale = cardScale;
            this.followX = followX;
        }
    }

    static @Nullable DockMotion dockMotion(LayoutManagerImpl manager) {
        WeakReference<BoneSwitcherLayout> ref = sByManager.get(manager);
        BoneSwitcherLayout layout = ref != null ? ref.get() : null;
        if (layout == null || !layout.isActive()) return null;
        Frame f = layout.frame();
        float s1 = clamp(f.s, 0f, 1f);
        float cardScale = 1f - (1f - f.targetScale) * s1;
        float cardH = f.pageHeight * cardScale;
        float cardTop = lerp(f.pageTop, f.bandCenterY - 0.5f * cardH, s1);
        float cardBottom = cardTop + cardH;
        float restBottom = f.pageTop + f.pageHeight;
        float liftPx = 0f;
        if (!layout.mCards.isEmpty() && layout.mBucket != BUCKET_CLOSED) {
            int idx =
                    Math.max(
                            0,
                            Math.min(layout.mCards.size() - 1, Math.round(layout.mPos.x)));
            Card front = layout.mCards.get(idx);
            if (!front.closing) {
                liftPx = front.lift.x * f.unit;
            }
        }
        float deltaY = (cardBottom - restBottom) + liftPx;
        return new DockMotion(s1, deltaY, cardScale, layout.mBarFollowX.x);
    }

    /**
     * Returns the tab ID of the card currently focused (or opening) in the switcher so the bottom
     * browsing dock displays the incoming tab's URL, pin state, and theme immediately as a card is
     * dragged down into fullscreen — never flashing the previous tab's URL first.
     */
    static int previewTabId(LayoutManagerImpl manager) {
        DomainSlide slide = domainSlide(manager);
        if (slide != null) return slide.baseTabId;
        return Tab.INVALID_TAB_ID;
    }

    static void closeToCenteredCard(LayoutManagerImpl manager) {
        WeakReference<BoneSwitcherLayout> ref = sByManager.get(manager);
        BoneSwitcherLayout layout = ref != null ? ref.get() : null;
        if (layout == null || !layout.isActive()) {
            manager.showLayout(LayoutType.BROWSING, /* animate= */ true);
            return;
        }
        if (layout.isStartingToHide()) return;
        layout.backToCurrentTab();
    }

    static void exitImmediatelyForSearch(LayoutManagerImpl manager) {
        WeakReference<BoneSwitcherLayout> ref = sByManager.get(manager);
        BoneSwitcherLayout layout = ref != null ? ref.get() : null;
        if (layout != null && layout.isActive()) {
            layout.mOpenTabId = Tab.INVALID_TAB_ID;
            layout.mSw.set(0f);
        }
        manager.showLayout(LayoutType.BROWSING, /* animate= */ false);
    }

    private void notifyProgress(float sw) {
        Consumer<Float> listener = sProgressListeners.get(mManager);
        if (listener != null) listener.accept(clamp(sw, 0f, 1f));
    }

    public static @Nullable BoneSwitcherLayout create(
            LayoutManagerHost host,
            LayoutManagerImpl manager,
            NonNullObservableSupplier<Boolean> upstreamBackPress) {
        Context context = host.getContext();
        if (DeviceFormFactor.isNonMultiDisplayContextOnTablet(context)) return null;
        return new BoneSwitcherLayout(
                context, host, manager, host.getLayoutRenderHost(), upstreamBackPress);
    }

    private BoneSwitcherLayout(
            Context context,
            LayoutManagerHost host,
            LayoutManagerImpl manager,
            LayoutRenderHost renderHost,
            NonNullObservableSupplier<Boolean> upstreamBackPress) {
        super(context, manager, renderHost);
        mHost = host;
        mManager = manager;
        sByManager.put(manager, new WeakReference<>(this));
        mFilter = new CardFilter(context);
        mUpstreamBackPress = upstreamBackPress;
        mUpstreamBackPress.addSyncObserver(v -> updateMergedBackPress());
        mBackPress.addSyncObserver(v -> updateMergedBackPress());
    }

    public void init(TabModelSelector selector, TabContentManager content) {
        setTabModelSelector(selector);
        setTabContentManager(content);
        if (mSceneLayer == null) mSceneLayer = new BoneSwitcherSceneLayer(content);
        String slots = CommandLine.getInstance().getSwitchValue(ChromeSwitches.THUMBNAILS);
        mThumbnailSlots =
                slots != null
                        ? Integer.parseInt(slots)
                        : getContext()
                                .getResources()
                                .getInteger(R.integer.default_thumbnail_cache_size);
    }

    // ---------------------------------------------------------------------------------------
    // Hooks from LayoutManagerChrome.

    public boolean interceptShowLayout(@LayoutType int layoutType, boolean animate) {
        if (layoutType != LayoutType.HUB) return false;
        if (isActive()) {
            if (mClosingTab) return true;
            if (!isStartingToHide()) backToCurrentTab();
            return true;
        }
        if (!canEnterSwitcher()) {
            openSearchWithoutSwitcher();
            return true;
        }
        mManager.showLayout(LayoutType.BONE_SWITCHER, animate);
        return true;
    }

    public NonNullObservableSupplier<Boolean> getHandleBackPressChangedSupplier() {
        return mMergedBackPress;
    }

    public @BackPressResult int handleBackPress(IntSupplier upstream) {
        if (Boolean.TRUE.equals(mUpstreamBackPress.get())) return upstream.getAsInt();
        if (!mBackPress.get()) return upstream.getAsInt();
        backToCurrentTab();
        return BackPressResult.SUCCESS;
    }

    private void updateMergedBackPress() {
        mMergedBackPress.set(Boolean.TRUE.equals(mUpstreamBackPress.get()) || mBackPress.get());
    }

    public static SwipeHandler wrapSwipeHandler(
            @Nullable BoneSwitcherLayout switcher, SwipeHandler upstream) {
        if (switcher == null) return upstream;
        return new SwipeHandler() {
            private boolean mOwned;

            private boolean owns(@ScrollDirection int direction, MotionEvent e) {
                if (switcher.isActive()) return !switcher.isStartingToHide();
                return direction == ScrollDirection.UP
                        && switcher.barAtBottom()
                        && switcher.canEnterSwitcher()
                        && upstream.isSwipeEnabled(direction, e);
            }

            @Override
            public boolean isSwipeEnabled(@ScrollDirection int direction, MotionEvent e) {
                if (switcher.isActive()) return !switcher.isStartingToHide();
                if (direction == ScrollDirection.UP
                        && switcher.barAtBottom()
                        && !switcher.canEnterSwitcher()) {
                    return false;
                }
                return upstream.isSwipeEnabled(direction, e);
            }

            @Override
            public void onSwipeStarted(@ScrollDirection int direction, MotionEvent e) {
                mOwned = owns(direction, e);
                if (mOwned) {
                    switcher.barStart(direction, e);
                } else {
                    upstream.onSwipeStarted(direction, e);
                }
            }

            @Override
            public void onSwipeUpdated(MotionEvent e, float tx, float ty, float dx, float dy) {
                if (mOwned) {
                    switcher.barMove(e, tx, ty);
                } else {
                    upstream.onSwipeUpdated(e, tx, ty, dx, dy);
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
                if (mOwned) {
                    switcher.barFling(vx, vy);
                } else {
                    upstream.onFling(direction, e, tx, ty, vx, vy);
                }
            }

            @Override
            public void onSwipeFinished() {
                if (mOwned) {
                    mOwned = false;
                    switcher.barEnd();
                } else {
                    upstream.onSwipeFinished();
                }
            }
        };
    }

    private boolean barAtBottom() {
        return mHost.getBrowserControlsManager().getControlsPosition() == ControlsPosition.BOTTOM;
    }

    private boolean canEnterSwitcher() {
        return hasRealTabs();
    }

    private boolean hasRealTabs() {
        TabModelSelector selector = mTabModelSelector;
        if (selector == null) return false;
        for (int m = 0; m < 2; m++) {
            TabModel model = selector.getModel(m == 1);
            for (int i = 0; i < model.getCount(); i++) {
                Tab tab = model.getTabAt(i);
                if (tab != null && !tab.isClosing() && !BoneBrowser.isEmptyState(tab)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void openSearchWithoutSwitcher() {
        TabModelSelector selector = mTabModelSelector;
        if (selector == null || !selector.isTabStateInitialized()) return;
        TabModel regular = selector.getModel(/* incognito= */ false);
        for (int i = 0; i < regular.getCount(); i++) {
            Tab tab = regular.getTabAt(i);
            if (tab != null && !tab.isClosing() && BoneBrowser.isEmptyState(tab)) {
                TabModelUtils.selectTabById(selector, tab.getId(), TabSelectionType.FROM_USER);
                BoneBrowser.openSearchFrom(selector);
                return;
            }
        }
        BoneBrowser.openEmptyState(selector);
    }

    // ---------------------------------------------------------------------------------------
    // Layout lifecycle.

    @Override
    public void show(long time, boolean animate) {
        super.show(time, animate);
        boolean entry = mEntryPending;
        mEntryPending = false;
        mOpenTabId = Tab.INVALID_TAB_ID;
        mSentVisibleIds = null;
        mLastUpdateNs = 0;
        mNeedsSync = false;
        mEmptyStateAsked = false;
        mClosedDirty = true;
        mQrArmed = false;
        mQrPop.set(0f);
        mBarFollowX.set(0f);
        mBarLastTx = 0f;

        TabModelSelector selector = mTabModelSelector;
        if (selector != null) {
            BonePinStore.reconcileWithModels(selector);
            mBucket = selector.isIncognitoSelected() ? BUCKET_PRIVATE : BUCKET_NORMAL;
        } else {
            mBucket = BUCKET_NORMAL;
        }
        mCardBucket = mBucket;
        mBucketPos.set(mBucket);
        mPeerCards.clear();
        mPeerBucket = -1;
        mSavedNormalPos = -1f;
        mSavedPrivatePos = -1f;
        mBucketScrubbing = false;
        mLastPaintedBucketPos = Float.NaN;

        mInShow = true;
        try {
            syncCards();
        } finally {
            mInShow = false;
        }

        if (mCards.isEmpty() && !canEnterSwitcher()) {
            mSw.set(0);
            ThreadUtils.postOnUiThread(
                    () -> {
                        if (isActive() && !isStartingToHide() && mCards.isEmpty() && !canEnterSwitcher()) {
                            openEmptyStateOnce();
                        }
                    });
            return;
        }

        mLiveTabId = selector != null ? selector.getCurrentTabId() : Tab.INVALID_TAB_ID;
        int current = indexOfTab(mLiveTabId);
        mPos.set(current >= 0 ? current : Math.max(0, mCards.size() - 1));
        if (entry) {
            mBarP0 = mPos.x;
        }
        for (Card card : mCards) {
            card.lift.set(0);
            card.shift.set(0);
            card.closing = false;
            card.layoutTab = null;
        }

        if (entry) {
            // Upward bar swipe already drives mSw.
        } else if (animate) {
            mSw.set(0);
            mSw.to(1);
        } else {
            mSw.set(1);
        }

        Tab tab = selector != null ? selector.getCurrentTab() : null;
        if (tab != null && tab.isNativePage() && mTabContentManager != null) {
            mTabContentManager.cacheTabThumbnail(tab, /* deferUntilNextFrame= */ false);
        }

        attachRecentlyClosedBridge();
        BonePinStore.addListener(mPinsListener);
        BoneAccent.addListener(mAccentListener);
        BoneToast.addVisibilityListener(mToastListener);

        if (selector != null && mModelObserver == null) {
            mModelObserver =
                    new TabModelSelectorTabModelObserver(selector) {
                        @Override
                        public void didAddTab(
                                Tab tab, int type, int creationState, boolean markedForSelection) {
                            scheduleSync();
                        }

                        @Override
                        public void tabClosureUndone(Tab tab) {
                            mClosedDirty = true;
                            scheduleSync();
                        }

                        @Override
                        public void onTabClosePending(
                                List<Tab> tabs, boolean isAllTabs, int closingSource) {
                            mClosedDirty = true;
                            scheduleSync();
                        }

                        @Override
                        public void onFinishingTabClosure(
                                Tab tab, @TabClosingSource int closingSource) {
                            mClosedDirty = true;
                            scheduleSync();
                        }

                        @Override
                        public void tabRemoved(Tab tab) {
                            mClosedDirty = true;
                            scheduleSync();
                        }

                        @Override
                        public void didMoveTab(Tab tab, int newIndex, int curIndex) {
                            scheduleSync();
                        }
                    };
        }
        mBackPress.set(true);
        requestUpdate();
    }

    private void attachRecentlyClosedBridge() {
        if (mRecentlyClosedBridge != null) return;
        TabModelSelector selector = mTabModelSelector;
        if (selector == null || !selector.isTabStateInitialized()) return;
        Profile profile = selector.getModel(/* incognito= */ false).getProfile();
        if (profile == null) return;
        mRecentlyClosedBridge = new RecentlyClosedBridge(profile, selector);
        mRecentlyClosedBridge.setEntriesUpdatedRunnable(
                () -> {
                    mClosedDirty = true;
                    refreshClosedTabs();
                    requestUpdate();
                });
        refreshClosedTabs();
    }

    private void detachRecentlyClosedBridge() {
        if (mRecentlyClosedBridge != null) {
            mRecentlyClosedBridge.destroy();
            mRecentlyClosedBridge = null;
        }
        mClosedTabs.clear();
    }

    private void refreshClosedTabs() {
        mClosedTabs.clear();
        if (mRecentlyClosedBridge == null) return;
        List<RecentlyClosedEntry> entries = mRecentlyClosedBridge.getRecentlyClosedEntries(25);
        if (entries != null) {
            for (RecentlyClosedEntry entry : entries) {
                if (entry instanceof RecentlyClosedTab rt && rt.getUrl().isValid()) {
                    mClosedTabs.add(rt);
                }
            }
        }
        mClosedDirty = false;
        rebuildClosedListUi();
    }

    @Override
    public void startHiding() {
        super.startHiding();
        mBackPress.set(false);
        mFilter.reset();
        mBarMode = MODE_NONE;
        mBarFromPage = false;
        mBucketScrubbing = false;
        if (mCards.isEmpty()
                || mBucket == BUCKET_CLOSED
                || (mSw.atRest() && mSw.x <= 0.005f && mPos.atRest() && mBarFollowX.atRest())) {
            mSw.set(0);
            notifyProgress(0f);
            doneHiding();
            return;
        }
        mSw.to(0);
        requestUpdate();
    }

    @Override
    public void doneHiding() {
        notifyProgress(0f);
        closeFlyingCards();
        cleanUp();
        super.doneHiding();
    }

    @Override
    protected void setIsActive(boolean active) {
        super.setIsActive(active);
        if (!active) {
            notifyProgress(0f);
            closeFlyingCards();
            cleanUp();
        }
    }

    private void closeFlyingCards() {
        for (Card card : new ArrayList<>(mCards)) {
            if (card.closing) {
                mCards.remove(card);
                closeTab(card, /* emptyState= */ isOnlyOpenTab(card.tabId));
            }
        }
        for (Card card : new ArrayList<>(mPeerCards)) {
            if (card.closing) {
                mPeerCards.remove(card);
                closeTab(card, /* emptyState= */ isOnlyOpenTab(card.tabId));
            }
        }
    }

    private boolean isOnlyOpenTab(int tabId) {
        TabModelSelector selector = mTabModelSelector;
        if (selector == null) return false;
        for (TabModel model : selector.getModels()) {
            for (int i = 0; i < model.getCount(); i++) {
                Tab tab = model.getTabAt(i);
                if (tab != null && !tab.isClosing() && tab.getId() != tabId) return false;
            }
        }
        return true;
    }

    private void openEmptyStateOnce() {
        TabModelSelector selector = mTabModelSelector;
        if (mEmptyStateAsked || selector == null || !selector.isTabStateInitialized()) return;
        mEmptyStateAsked = true;
        TabModel regular = selector.getModel(/* incognito= */ false);
        for (int i = 0; i < regular.getCount(); i++) {
            Tab tab = regular.getTabAt(i);
            if (tab != null && !tab.isClosing() && BoneBrowser.isEmptyState(tab)) {
                TabModelUtils.selectTabById(selector, tab.getId(), TabSelectionType.FROM_USER);
                mManager.showLayout(LayoutType.BROWSING, /* animate= */ false);
                BoneBrowser.openSearchFrom(selector);
                return;
            }
        }
        BoneBrowser.openEmptyState(selector);
        mManager.showLayout(LayoutType.BROWSING, /* animate= */ false);
    }

    private void cleanUp() {
        mOpenTabId = Tab.INVALID_TAB_ID;
        mEntryPending = false;
        mBarFromPage = false;
        mBarLongCloseArmed = false;
        mBarLongCloseCard = null;
        mDirectCloseReturnToPage = false;
        mBackPress.set(false);
        mBarMode = MODE_NONE;
        mBucketScrubbing = false;
        mBarFollowX.set(0f);
        mBarLastTx = 0f;
        mPeerCards.clear();
        mPeerBucket = -1;
        mQrArmed = false;
        mQrPop.set(0f);
        dismissContextMenu();
        mFilter.reset();
        BonePinStore.removeListener(mPinsListener);
        BoneAccent.removeListener(mAccentListener);
        BoneToast.removeVisibilityListener(mToastListener);
        detachRecentlyClosedBridge();
        if (mModelObserver != null) {
            mModelObserver.destroy();
            mModelObserver = null;
        }
        hideViews();
        mLayoutTabs = null;
    }

    @Override
    public void attachViews(ViewGroup container) {
        mContainer = container;
    }

    @Override
    public void detachViews() {
        hideViews();
    }

    private void hideViews() {
        mContainer = null;
        if (mOverlay == null) return;
        if (mOverlay.getParent() instanceof ViewGroup parent) parent.removeView(mOverlay);
    }

    private void ensureOverlay() {
        ViewGroup container = mContainer;
        if (container == null || widthPx() <= 0) return;
        if (mOverlay != null && mOverlayWidth != widthPx()) {
            if (mOverlay.getParent() instanceof ViewGroup parent) parent.removeView(mOverlay);
            mOverlay = null;
        }
        if (mOverlay == null) {
            mOverlay = createOverlay(container.getContext());
            mOverlayWidth = widthPx();
            mClosedDirty = true;
        }
        if (mOverlay.getParent() != container) {
            if (mOverlay.getParent() instanceof ViewGroup parent) parent.removeView(mOverlay);
            container.addView(mOverlay);
        }
    }

    @Override
    public @ViewportMode int getViewportMode() {
        return ViewportMode.ALWAYS_FULLSCREEN;
    }

    @Override
    public boolean forceShowBrowserControlsAndroidView() {
        return true;
    }

    @Override
    public boolean onBackPressed() {
        if (!isActive() || isStartingToHide()) return false;
        backToCurrentTab();
        return true;
    }

    @Override
    public boolean isRunningAnimations() {
        if (mBarMode != MODE_NONE || mFilter.mMode != MODE_NONE || mBucketScrubbing) return true;
        if (!mSw.atRest()
                || !mPos.atRest()
                || !mBucketPos.atRest()
                || !mBarFollowX.atRest()
                || !mQrPop.atRest()) {
            return true;
        }
        for (Card card : mCards) {
            if (!card.lift.atRest() || !card.shift.atRest()) return true;
        }
        return false;
    }

    @Override
    protected @Nullable EventFilter getEventFilter() {
        return mFilter;
    }

    @Override
    protected @Nullable SceneLayer getSceneLayer() {
        return mSceneLayer;
    }

    @Override
    public int getLayoutType() {
        return LayoutType.BONE_SWITCHER;
    }

    @Override
    public void destroy() {
        sByManager.remove(mManager);
        cleanUp();
        if (mSceneLayer != null) {
            mSceneLayer.destroy();
            mSceneLayer = null;
        }
        super.destroy();
    }

    // ---------------------------------------------------------------------------------------
    // Bucket & Card Model.

    private void scheduleSync() {
        mNeedsSync = true;
        requestUpdate();
    }

    private void selectBucket(int bucket) {
        mBucketPos.to(bucket);
        switchBucketLive(bucket);
        requestUpdate();
    }

    private void switchBucketLive(int bucket) {
        if (bucket == mBucket) return;
        int prevBucket = mBucket;
        // Finish any in-flight swipe-to-close cards before moving mCards to mPeerCards so switching
        // buckets never aborts a close or resurrects the tab.
        closeFlyingCards();
        mDirectCloseReturnToPage = false;
        if (mCardBucket == BUCKET_NORMAL) {
            mSavedNormalPos = mPos.x;
        } else if (mCardBucket == BUCKET_PRIVATE) {
            mSavedPrivatePos = mPos.x;
        }
        mBucket = bucket;
        mOpenTabId = Tab.INVALID_TAB_ID;
        BoneHaptics.tick(hapticView());

        if (bucket == BUCKET_NORMAL || bucket == BUCKET_PRIVATE) {
            if (bucket != mCardBucket) {
                mPeerCards.clear();
                mPeerCards.addAll(mCards);
                mPeerBucket = mCardBucket;
                mPeerPos = mPos.x;
                mCardBucket = bucket;
                syncCards();
                if (!mCards.isEmpty()) {
                    float saved = bucket == BUCKET_NORMAL ? mSavedNormalPos : mSavedPrivatePos;
                    int idx =
                            saved >= 0f
                                    ? Math.max(0, Math.min(mCards.size() - 1, Math.round(saved)))
                                    : Math.max(0, mCards.size() - 1);
                    mPos.set(idx);
                } else {
                    mPos.set(0);
                }
            } else if (prevBucket == BUCKET_CLOSED && bucket == BUCKET_NORMAL) {
                // Jumping Closed -> Tabs passes through Private; preload Private peer cards.
                refreshPeerCards(BUCKET_PRIVATE);
            }
        } else if (bucket == BUCKET_CLOSED) {
            if (mCardBucket == BUCKET_NORMAL) {
                // Jumping Tabs -> Closed passes through Private; preload Private peer cards.
                refreshPeerCards(BUCKET_PRIVATE);
            }
            TabModelSelector selector = mTabModelSelector;
            if (selector != null && selector.isTabStateInitialized()) {
                selector.getModel(/* incognito= */ false).commitAllTabClosures();
            }
            refreshClosedTabs();
        }
        updateSegmentLabelsAndThumb();
        requestUpdate();
    }

    private void refreshPeerCards(int peerBucket) {
        mPeerCards.clear();
        mPeerBucket = peerBucket;
        TabModelSelector selector = mTabModelSelector;
        if (selector == null || (peerBucket != BUCKET_NORMAL && peerBucket != BUCKET_PRIVATE)) {
            mPeerBucket = -1;
            return;
        }
        boolean incognito = peerBucket == BUCKET_PRIVATE;
        TabModel model = selector.getModel(incognito);
        for (int i = 0; i < model.getCount(); i++) {
            Tab tab = model.getTabAt(i);
            if (tab == null || tab.isClosing() || BoneBrowser.isEmptyState(tab)) continue;
            mPeerCards.add(new Card(tab.getId(), incognito));
        }
        float saved = incognito ? mSavedPrivatePos : mSavedNormalPos;
        if (mPeerCards.isEmpty()) {
            mPeerPos = 0f;
        } else if (saved >= 0f) {
            mPeerPos = clamp(saved, 0f, mPeerCards.size() - 1);
        } else {
            mPeerPos = Math.max(0, mPeerCards.size() - 1);
        }
    }

    private void syncCards() {
        TabModelSelector selector = mTabModelSelector;
        if (selector == null) return;
        int anchorIndex = Math.round(mPos.x);
        int anchorId =
                anchorIndex >= 0 && anchorIndex < mCards.size()
                        ? mCards.get(anchorIndex).tabId
                        : Tab.INVALID_TAB_ID;
        Map<Integer, Card> old = new HashMap<>();
        for (Card card : mCards) old.put(card.tabId, card);
        mCards.clear();

        if (mCardBucket == BUCKET_NORMAL) {
            TabModel regular = selector.getModel(/* incognito= */ false);
            for (int i = 0; i < regular.getCount(); i++) {
                Tab tab = regular.getTabAt(i);
                if (tab == null || tab.isClosing() || BoneBrowser.isEmptyState(tab)) continue;
                // Keep all open regular tabs (including live pinned tabs) in the deck so swiping
                // up from any tab preserves 1:1 spatial continuity into the front card.
                Card card = old.get(tab.getId());
                mCards.add(card != null ? card : new Card(tab.getId(), false));
            }
        } else if (mCardBucket == BUCKET_PRIVATE) {
            TabModel incog = selector.getModel(/* incognito= */ true);
            for (int i = 0; i < incog.getCount(); i++) {
                Tab tab = incog.getTabAt(i);
                if (tab == null || tab.isClosing() || BoneBrowser.isEmptyState(tab)) continue;
                Card card = old.get(tab.getId());
                mCards.add(card != null ? card : new Card(tab.getId(), true));
            }
        }

        if (mBucket == BUCKET_NORMAL
                && mCardBucket == BUCKET_NORMAL
                && mCards.isEmpty()
                && !canEnterSwitcher()
                && isActive()
                && !mClosingTab
                && !mInShow) {
            openEmptyStateOnce();
        }

        int newAnchor = indexOfTab(anchorId);
        if (newAnchor >= 0 && newAnchor != anchorIndex) {
            float delta = newAnchor - anchorIndex;
            mPos.x += delta;
            mPos.t += delta;
        }
        if (!mCards.isEmpty()) {
            float hi = mCards.size() - 1;
            int open = indexOfTab(mOpenTabId);
            if (open >= 0) {
                if (mPos.t != open) mPos.to(open);
            } else if (mPos.t > hi || mPos.t < 0) {
                mPos.to(Math.max(0, Math.min(hi, Math.round(mPos.t))));
            }
        }
    }

    private int countRegularTabs() {
        TabModelSelector selector = mTabModelSelector;
        if (selector == null) return 0;
        TabModel regular = selector.getModel(/* incognito= */ false);
        int c = 0;
        for (int i = 0; i < regular.getCount(); i++) {
            Tab tab = regular.getTabAt(i);
            if (tab != null && !tab.isClosing() && !BoneBrowser.isEmptyState(tab)) {
                c++;
            }
        }
        return c;
    }

    private int frontIndex() {
        if (mCards.isEmpty()) return -1;
        return Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.x)));
    }

    private int countPrivateTabs() {
        TabModelSelector selector = mTabModelSelector;
        if (selector == null) return 0;
        TabModel incog = selector.getModel(/* incognito= */ true);
        int c = 0;
        for (int i = 0; i < incog.getCount(); i++) {
            Tab tab = incog.getTabAt(i);
            if (tab != null && !tab.isClosing() && !BoneBrowser.isEmptyState(tab)) c++;
        }
        return c;
    }

    private int indexOfTab(int tabId) {
        for (int i = 0; i < mCards.size(); i++) {
            if (mCards.get(i).tabId == tabId) return i;
        }
        return -1;
    }

    private @Nullable Tab tabAt(int index) {
        if (mTabModelSelector == null || index < 0 || index >= mCards.size()) return null;
        return mTabModelSelector.getTabById(mCards.get(index).tabId);
    }

    // ---------------------------------------------------------------------------------------
    // Actions.

    private void openCard(int index, float sv) {
        if (mCards.isEmpty() || mBucket == BUCKET_CLOSED) {
            backToCurrentTab();
            return;
        }
        index = openableNear(Math.max(0, Math.min(mCards.size() - 1, index)));
        if ((index == 0 && mPos.v < 0f) || (index == mCards.size() - 1 && mPos.v > 0f)) {
            mPos.to(index, 0f);
        } else {
            mPos.to(index);
        }
        if (mSw.x <= 0.005f && sv <= 0f) {
            mSw.set(0f);
        } else {
            mSw.to(0, sv);
        }
        mOpenTabId = mCards.get(index).tabId;
        requestUpdate();
    }

    private int openableNear(int index) {
        for (int d = 0; d < mCards.size(); d++) {
            for (int j : new int[] {index - d, index + d}) {
                if (j >= 0 && j < mCards.size() && !mCards.get(j).closing) return j;
            }
        }
        return index;
    }

    private void backToCurrentTab() {
        TabModelSelector selector = mTabModelSelector;
        if (selector != null) {
            Tab cur = selector.getCurrentTab();
            if (cur != null && !cur.isClosing() && !BoneBrowser.isEmptyState(cur)) {
                int idx = indexOfTab(cur.getId());
                if (idx >= 0 && mBucket != BUCKET_CLOSED) {
                    openCard(idx, 0);
                    return;
                }
                // Current tab is a pinned tab or in another bucket: return straight to BROWSING.
                mSw.set(0f);
                mManager.showLayout(LayoutType.BROWSING, /* animate= */ false);
                return;
            }
        }
        if (!mCards.isEmpty() && mBucket != BUCKET_CLOSED) {
            openCard(Math.round(mPos.t), 0);
        } else {
            openEmptyStateOnce();
        }
    }

    private void finishToPage() {
        for (Card card : new ArrayList<>(mCards)) {
            if (card.closing) removeCard(card);
        }
        if (mCards.isEmpty()) {
            TabModelSelector selector = mTabModelSelector;
            Tab cur = selector != null ? selector.getCurrentTab() : null;
            if (cur != null && !cur.isClosing() && !BoneBrowser.isEmptyState(cur)) {
                mManager.showLayout(LayoutType.BROWSING, false);
            } else {
                openEmptyStateOnce();
            }
            return;
        }
        int open = indexOfTab(mOpenTabId);
        Tab tab = tabAt(open >= 0 ? open : Math.round(mPos.x));
        if (tab != null
                && mTabModelSelector != null
                && tab.getId() != mTabModelSelector.getCurrentTabId()) {
            TabModelUtils.selectTabById(mTabModelSelector, tab.getId(), TabSelectionType.FROM_USER);
        }
        mManager.showLayout(LayoutType.BROWSING, false);
    }

    private void removeCard(Card card) {
        int i = mCards.indexOf(card);
        if (i < 0) return;
        int c = Math.round(mPos.x);
        mCards.remove(i);
        boolean keepSwitcherOpen =
                mBucket != BUCKET_NORMAL || !isOnlyOpenTab(card.tabId);
        if (mCards.isEmpty() && !keepSwitcherOpen) {
            closeTab(card, /* emptyState= */ true);
            return;
        }
        if (!mCards.isEmpty()) {
            if (i < c) {
                mPos.set(mPos.x - 1);
                for (int j = 0; j < i; j++) {
                    mCards.get(j).shift.set(-1);
                    mCards.get(j).shift.to(0);
                }
            } else {
                for (int j = i; j < mCards.size(); j++) {
                    mCards.get(j).shift.set(1);
                    mCards.get(j).shift.to(0);
                }
            }
            int open = indexOfTab(mOpenTabId);
            int target =
                    open >= 0 ? open : Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.x)));
            mPos.to(target);
        } else {
            mPos.set(0);
        }
        boolean returnToPage = mDirectCloseReturnToPage;
        mDirectCloseReturnToPage = false;
        closeTab(card, /* emptyState= */ isOnlyOpenTab(card.tabId) && !keepSwitcherOpen);
        mClosedDirty = true;
        if (returnToPage && isActive() && !isStartingToHide() && !mCards.isEmpty()) {
            openCard(Math.round(mPos.t), 0);
        }
    }

    private boolean isCardPinned(Card card) {
        return !card.incognito && BonePinStore.isPinnedTabId(card.tabId);
    }

    private void closeTab(Card card, boolean emptyState) {
        TabModelSelector selector = mTabModelSelector;
        Tab tab = selector != null ? selector.getTabById(card.tabId) : null;
        if (selector == null || tab == null) return;
        if (isCardPinned(card)) return;

        boolean allowUndo = true;
        if (emptyState) {
            allowUndo =
                    !(UrlUtilities.isNtpUrl(tab.getUrl()) && !tab.canGoBack() && !tab.canGoForward());
            mEmptyStateAsked = true;
            BoneBrowser.openEmptyState(selector);
        }
        mClosingTab = true;
        try {
            selector.getModel(card.incognito)
                    .getTabRemover()
                    .closeTabs(
                            TabClosureParams.closeTab(tab).allowUndo(allowUndo).build(),
                            /* allowDialog= */ false);
        } finally {
            mClosingTab = false;
        }
        if (emptyState && isActive() && !isStartingToHide()) {
            mManager.showLayout(LayoutType.BROWSING, /* animate= */ false);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Geometry — Non-Clipping 3D Stacked Horizontal Cards.

    private float widthPx() {
        return getWidth() * mDpToPx;
    }

    private float unit() {
        float shortSide = Math.min(getWidth(), getHeight()) * mDpToPx;
        return Math.max(1f, shortSide > 0 ? shortSide : widthPx()) / PROTO_WIDTH;
    }

    private float dragPitch() {
        return DECK_DRAG_PITCH * unit();
    }

    private float clampedSw() {
        return Math.max(-0.06f, Math.min(1.1f, mSw.x));
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private int navBarOverlapPx(View view) {
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(view);
        if (insets == null) return 0;
        int nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
        view.getLocationInWindow(mLocation);
        int windowBottom = view.getRootView().getHeight();
        int ownBottom = mLocation[1] + view.getHeight();
        return Math.max(0, nav - Math.max(0, windowBottom - ownBottom));
    }

    private float bottomChromeHeightPx() {
        float dp = mDpToPx;
        int lift = mOverlay != null ? BoneBar.gestureLiftFor(mOverlay) : Math.round(16 * dp);
        int nav = mOverlay != null ? navBarOverlapPx(mOverlay) : 0;
        float barH = BoneBar.PILL_DP * dp + nav + lift;
        return barH + 14f * dp;
    }

    private static final class Frame {
        float width;
        float height;
        float pageTop;
        float pageHeight;
        float s;
        float s1;
        float targetScale;
        float baseScale;
        float radius;
        float originX;
        float bandCenterY;
        float anchorX;
        float unit;
    }

    private Frame frame() {
        Frame f = new Frame();
        BrowserControlsStateProvider controls = mHost.getBrowserControlsManager();
        f.height = getHeight() * mDpToPx;
        f.width = widthPx();
        f.unit = unit();
        f.pageTop = Math.max(0, controls.getContentOffset());
        float bar =
                controls.getControlsPosition() == ControlsPosition.BOTTOM
                        ? controls.getBottomControlsHeight()
                        : 0;
        f.pageHeight = Math.max(1, f.height - f.pageTop - bar);
        f.s = clampedSw();
        f.s1 = clamp(f.s, 0f, 1f);

        float bottomChrome = bottomChromeHeightPx();
        float topChrome = f.pageTop + 52f * f.unit;
        float availH = Math.max(96f * f.unit, f.height - topChrome - bottomChrome - 44f * f.unit);
        float minScale = f.width > f.height ? 0.30f : 0.48f;
        f.targetScale = clamp(availH / Math.max(1f, f.pageHeight), minScale, 0.72f);
        f.baseScale = 1f - (1f - f.targetScale) * f.s;
        f.radius = 28f * f.s1 * f.unit;
        f.originX = f.width * 0.5f;
        f.bandCenterY = topChrome + availH * 0.5f;
        f.anchorX = 0f;
        return f;
    }

    private @Nullable CardPose cardPose(Frame f, int i, Card card) {
        return cardPose(
                f,
                i,
                card,
                mPos.x,
                mCards.size(),
                (mCardBucket - mBucketPos.x) * f.width + mBarFollowX.x);
    }

    /**
     * iOS Recent Apps horizontal overlapping stack: monotonic z-order (0 back -> N-1 front),
     * flat crisp rounded cards, older cards shingled cleanly to the left behind the focused card,
     * newer cards spaced cleanly to the right. Cards never pop from behind to the front or swap
     * z-order mid-scroll.
     */
    private @Nullable CardPose cardPose(
            Frame f, int i, Card card, float deckPos, int deckSize, float bucketOffsetX) {
        float d = (i + card.shift.x) - deckPos;
        float ad = Math.abs(d);
        if (d < -5.2f || d > 2.6f) return null;

        float stackX;
        float depthScale;
        float dimAlpha;
        if (d >= 0f) {
            // Newer cards to the right: clean side-by-side separation sliding in from right edge.
            float rightPitch = f.width * f.targetScale * 0.88f + 16f * f.unit;
            stackX = d * rightPitch;
            depthScale = 1f;
            dimAlpha = 0f;
        } else {
            // Older cards to the left: shingled iOS Recent Apps stack behind the focused card.
            float leftD = -d;
            stackX = -(float) (154f * (1.0 - Math.exp(-leftD * 0.76)) + 15f * leftD) * f.unit;
            depthScale = (float) Math.pow(0.945, leftD);
            dimAlpha = clamp(leftD * 0.14f, 0f, 0.48f) * f.s1;
        }

        float flatX = d * (f.width + 14f * f.unit);
        float cx = lerp(flatX, stackX, f.s1);

        float scale = lerp(1f, depthScale, f.s1) * f.baseScale;
        float cardW = f.width * scale;
        float cardH = f.pageHeight * scale;
        float x = f.originX + cx - cardW * 0.5f + bucketOffsetX;

        float y0 = f.pageTop;
        float y1 = f.bandCenterY - cardH * 0.5f;
        float y = lerp(y0, y1, f.s1) + card.lift.x * f.unit;

        float liftAlpha = card.lift.x < 0 ? Math.max(0f, 1f + card.lift.x / 520f) : 1f;
        float depthAlpha = d < -3.4f ? Math.max(0f, 1f - (-d - 3.4f) / 1.8f) : 1f;
        float alpha = liftAlpha * depthAlpha;
        if (alpha <= 0.01f) return null;

        return new CardPose(i, d, ad, x, y, scale, scale, alpha, dimAlpha);
    }

    /** Front-to-back hit-testing matching monotonic stack z-order (newest/rightmost on top). */
    private int cardAt(float x, float y) {
        if (mCards.isEmpty()) return -1;
        Frame f = frame();
        for (int i = mCards.size() - 1; i >= 0; i--) {
            CardPose p = cardPose(f, i, mCards.get(i));
            if (p == null) continue;
            float w = f.width * p.scaleX;
            float h = f.pageHeight * p.scaleY;
            if (x >= p.x && x <= p.x + w && y >= p.y && y <= p.y + h) {
                return p.index;
            }
        }
        return frontIndex();
    }

    // ---------------------------------------------------------------------------------------
    // Bar input (through wrapped swipe handler).

    private void barStart(@ScrollDirection int direction, MotionEvent e) {
        mBarSampleCount = 0;
        mBarFlingVx = Float.NaN;
        mBarFlingVy = Float.NaN;
        addBarSample(e);
        boolean horizontal =
                direction == ScrollDirection.LEFT || direction == ScrollDirection.RIGHT;
        if (!isActive()) {
            if (!canEnterSwitcher()) return;
            mBarMode = MODE_SW;
            mBarFromPage = true;
            mBarCloseLocked = false;
            mBarLongCloseArmed = false;
            mBarLongCloseCard = null;
            mDirectCloseReturnToPage = false;
            mEntryPending = true;
            mSw.set(0);
            mBarS0 = 0;
            mBarLastTx = 0f;
            mBarFollowX.set(0f);
            mManager.showLayout(LayoutType.BONE_SWITCHER, false);
            mBarP0 = mPos.x;
            return;
        }
        mBarFromPage = false;
        mBarCloseLocked = false;
        mBarLongCloseArmed = false;
        mBarLongCloseCard = null;
        if (horizontal && mBucket != BUCKET_CLOSED) {
            mBarMode = MODE_TABS;
            mOpenTabId = Tab.INVALID_TAB_ID;
            mBarP0 = mPos.x;
            mPos.set(mPos.x);
        } else {
            if (!mPos.atRest()) mPos.to(Math.round(mPos.x));
            mBarMode = MODE_SW;
            mBarS0 = mSw.x;
            mSw.set(mSw.x);
        }
        requestUpdate();
    }

    private void barMove(MotionEvent e, float tx, float ty) {
        addBarSample(e);
        if (mBarMode == MODE_TABS) {
            dragTabs(mBarP0, tx);
        } else if (mBarMode == MODE_SW) {
            float u = unit();
            float travel = -ty / u;
            mSw.set(clamp(mBarS0 + travel / SWITCH_TRAVEL, -0.06f, 1.04f));
            if (mBarFromPage) {
                mBarLastTx = tx;
                float excess = travel - (SWITCH_TRAVEL + LONG_CLOSE_DEADZONE);

                // Resolve the originating card if it is still open and unpinned.
                Card liveCard = null;
                boolean canCloseLive = false;
                if (!mCards.isEmpty() && indexOfTab(mLiveTabId) >= 0) {
                    liveCard = mBarLongCloseCard;
                    if (liveCard == null || !mCards.contains(liveCard)) {
                        liveCard = mCards.get(indexOfTab(mLiveTabId));
                        mBarLongCloseCard = liveCard;
                    }
                    canCloseLive = !isCardPinned(liveCard);
                }

                // Latch vertical close rail once the finger lifts past the switcher into the close
                // corridor without having already scrubbed sideways to another tab. Once latched,
                // horizontal thumb drift NEVER snaps or teleports the card back down; the user
                // disarms naturally by pulling straight back down below the close threshold.
                if (!mBarCloseLocked
                        && canCloseLive
                        && excess > 0f
                        && Math.abs(tx) < 56f * mDpToPx
                        && Math.abs(mPos.x - mBarP0) < 0.35f) {
                    mBarCloseLocked = true;
                    mPos.to(Math.round(mBarP0));
                } else if (mBarCloseLocked && excess <= -0.10f) {
                    mBarCloseLocked = false;
                    if (liveCard != null && (liveCard.lift.x != 0f || liveCard.lift.t != 0f)) {
                        liveCard.lift.to(0f);
                    }
                    if (mBarLongCloseArmed) {
                        mBarLongCloseArmed = false;
                        BoneHaptics.disarmed(hapticView());
                    }
                }

                if (mBarCloseLocked && canCloseLive && liveCard != null) {
                    // Keep the closing card centered on a calm vertical rail with only gentle
                    // damped lateral follow so thumb drift never causes horizontal jumps.
                    mPos.to(Math.round(mBarP0));
                    mBarFollowX.set(clamp(tx * 0.08f, -24f * mDpToPx, 24f * mDpToPx));
                    float lift = Math.min(0f, -excess * 0.9f);
                    liveCard.lift.set(lift);
                    float screenH = getHeight() * mDpToPx;
                    boolean inTopZone =
                            screenH > 0f && e.getRawY() <= screenH * LONG_CLOSE_TOP_FRAC;
                    boolean armed = -lift >= CLOSE_LIFT && inTopZone;
                    if (armed != mBarLongCloseArmed) {
                        mBarLongCloseArmed = armed;
                        if (armed) BoneHaptics.armed(hapticView());
                        else BoneHaptics.disarmed(hapticView());
                    }
                } else {
                    // Normal switcher lift + fluid up-then-sideways scrub. Use a light 6dp
                    // horizontal deadzone while near the bottom bar so slight-up + sideways tab
                    // switching tracks the finger immediately, widening to 16dp higher up so
                    // straight-up close lifts never wobble sideways.
                    float deadzone = (mSw.x < 0.35f ? 6f : 16f) * mDpToPx;
                    float effTx =
                            Math.abs(tx) <= deadzone
                                    ? 0f
                                    : (tx > 0f ? tx - deadzone : tx + deadzone);
                    if (!mCards.isEmpty()) {
                        dragTabs(mBarP0, effTx);
                    }
                    float followScale = 0.18f * (1f - 0.55f * clamp(mSw.x, 0f, 1f));
                    mBarFollowX.set(clamp(effTx * followScale, -84f * mDpToPx, 84f * mDpToPx));
                    if (liveCard != null && (liveCard.lift.x != 0f || liveCard.lift.t != 0f)) {
                        liveCard.lift.to(0f);
                    }
                    if (mBarLongCloseArmed) {
                        mBarLongCloseArmed = false;
                        BoneHaptics.disarmed(hapticView());
                    }
                }
            }
        }
        requestUpdate();
    }

    private void barFling(float vx, float vy) {
        mBarFlingVx = vx;
        mBarFlingVy = vy;
    }

    private void barEnd() {
        float vx;
        float vy;
        if (!Float.isNaN(mBarFlingVx)) {
            vx = mBarFlingVx;
            vy = mBarFlingVy;
        } else {
            float[] v = barVelocity();
            vx = v[0];
            vy = v[1];
        }
        int mode = mBarMode;
        boolean wasFromPage = mBarFromPage;
        boolean wasCloseLocked = mBarCloseLocked;
        float lastTx = mBarLastTx;
        boolean longCloseArmed = mBarLongCloseArmed;
        Card longCloseCard = mBarLongCloseCard;
        mBarMode = MODE_NONE;
        mBarFromPage = false;
        mBarCloseLocked = false;
        mBarLastTx = 0f;
        mBarLongCloseArmed = false;
        mBarLongCloseCard = null;
        mBarFollowX.to(0f, clamp(vx * 0.18f, -1200f, 1200f));
        if (mode == MODE_TABS) {
            releaseTabs(vx, mBarP0);
        } else if (mode == MODE_SW) {
            if (longCloseArmed
                    && longCloseCard != null
                    && !isCardPinned(longCloseCard)
                    && mCards.contains(longCloseCard)) {
                mSw.to(1f);
                mDirectCloseReturnToPage = true;
                longCloseCard.closing = true;
                float viewUnits = (getHeight() * mDpToPx) / unit();
                float lv = clamp(vy / unit(), -2200f, -600f);
                longCloseCard.lift.to(-viewUnits * 0.95f, lv);
            } else {
                if (longCloseCard != null && !longCloseCard.closing) {
                    longCloseCard.lift.to(0f);
                }
                if (wasFromPage && !wasCloseLocked && !mCards.isEmpty()) {
                    int n = mCards.size();
                    int startIdx = Math.max(0, Math.min(n - 1, Math.round(mBarP0)));
                    float pv = clamp(-vx / dragPitch(), -8f, 8f);
                    int targetIdx = Math.max(0, Math.min(n - 1, Math.round(mPos.x + pv * 0.22f)));
                    boolean switchedSideways =
                            targetIdx != startIdx
                                    && (Math.abs(lastTx) > 48f * mDpToPx
                                            || Math.abs(vx) > 380f * mDpToPx);
                    if (switchedSideways && mSw.x < 0.88f && vy > -780f * mDpToPx) {
                        // Fluid iOS up-then-sideways arc: commit straight into adjacent tab!
                        BoneHaptics.tick(hapticView());
                        float sv = clamp(-vy / unit() / SWITCH_TRAVEL, -8f, 8f);
                        openCard(targetIdx, sv);
                        requestUpdate();
                        return;
                    }
                    mPos.to(targetIdx, pv);
                }
                releaseSw(vy);
            }
        }
        requestUpdate();
    }

    private void addBarSample(MotionEvent e) {
        if (mBarSampleCount == 16) {
            System.arraycopy(mBarSamples, 3, mBarSamples, 0, 3 * 15);
            mBarSampleCount = 15;
        }
        int k = 3 * mBarSampleCount++;
        mBarSamples[k] = e.getEventTime();
        mBarSamples[k + 1] = e.getRawX();
        mBarSamples[k + 2] = e.getRawY();
    }

    private float[] barVelocity() {
        if (mBarSampleCount < 2) return new float[] {0, 0};
        int last = 3 * (mBarSampleCount - 1);
        float tb = mBarSamples[last];
        if (SystemClock.uptimeMillis() - tb > 80) return new float[] {0, 0};
        int first = 0;
        for (int i = 0; i < mBarSampleCount; i++) {
            if (tb - mBarSamples[3 * i] <= 90) {
                first = 3 * i;
                break;
            }
        }
        float dt = (tb - mBarSamples[first]) / 1000f;
        if (dt < 0.008f) return new float[] {0, 0};
        return new float[] {
            (mBarSamples[last + 1] - mBarSamples[first + 1]) / dt,
            (mBarSamples[last + 2] - mBarSamples[first + 2]) / dt
        };
    }

    // ---------------------------------------------------------------------------------------
    // Shared gesture maths.

    private void dragTabs(float p0, float dxPx) {
        if (mCards.isEmpty()) return;
        float hi = mCards.size() - 1;
        float p = p0 - dxPx / dragPitch();
        if (p < 0) {
            p *= 0.3f;
        } else if (p > hi) {
            p = hi + (p - hi) * 0.3f;
        }
        mPos.set(p);
    }

    private void releaseTabs(float vxPx, float from) {
        int n = mCards.size();
        if (n == 0) return;
        float pv = clamp(-vxPx / dragPitch(), -8f, 8f);
        int target = Math.max(0, Math.min(n - 1, Math.round(mPos.x + pv * 0.22f)));
        mPos.to(target, pv);
        if (target != Math.round(from)) BoneHaptics.tick(hapticView());
    }

    private @Nullable View hapticView() {
        return mHost instanceof View view ? view : null;
    }

    private void releaseSw(float vyPx) {
        float sv = clamp(-vyPx / unit() / SWITCH_TRAVEL, -8f, 8f);
        boolean open = mSw.x + sv * 0.18f > 0.5f;
        if (open) {
            mOpenTabId = Tab.INVALID_TAB_ID;
            mSw.to(1, sv);
        } else if (!mCards.isEmpty() && mBucket != BUCKET_CLOSED) {
            int target = Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.t)));
            openCard(target, sv);
        } else {
            backToCurrentTab();
        }
    }

    // ---------------------------------------------------------------------------------------
    // Frame update & Compositor rendering.

    @Override
    protected void updateLayout(long time, long dt) {
        super.updateLayout(time, dt);
        if (mNeedsSync) {
            mNeedsSync = false;
            syncCards();
        }
        long now = System.nanoTime();
        float step = mLastUpdateNs == 0 ? 1f / 60 : (now - mLastUpdateNs) / 1e9f;
        mLastUpdateNs = now;
        step = clamp(step, 0, 0.034f);
        for (int i = 0; i < 3; i++) {
            float h = step / 3;
            mSw.step(h);
            mPos.step(h);
            mBucketPos.step(h);
            mBarFollowX.step(h);
            mQrPop.step(h);
            for (Card card : mCards) {
                card.lift.step(h);
                card.shift.step(h);
            }
        }
        if (mBucketPos.atRest() && !mBucketScrubbing && !mPeerCards.isEmpty()) {
            mPeerCards.clear();
            mPeerBucket = -1;
        }

        float viewUnits = (getHeight() * mDpToPx) / unit();
        for (Card card : new ArrayList<>(mCards)) {
            if (card.closing && card.lift.x < -viewUnits * 0.72f) removeCard(card);
        }
        if (!isActive()) return;

        boolean fingerDown = mBarMode != MODE_NONE || mFilter.mMode != MODE_NONE;
        boolean swSettled = mSw.atRest() || (mSw.x <= 0.005f && mSw.v <= 0f);
        boolean posSettled =
                mPos.atRest()
                        || (Math.abs(mPos.x - mPos.t) <= 0.008f && Math.abs(mPos.v) <= 0.15f);
        boolean followSettled =
                mBarFollowX.atRest()
                        || (Math.abs(mBarFollowX.x) <= 1.5f && Math.abs(mBarFollowX.v) <= 20f);
        if (!fingerDown && mSw.t <= 0 && swSettled) {
            mSw.set(0f);
            if (posSettled && followSettled) {
                mPos.set(mPos.t);
                mBarFollowX.set(0f);
                mQrPop.set(0f);
                if (!isStartingToHide()) {
                    finishToPage();
                }
            }
        }
        updateViews();
        notifyProgress(mSw.x);
        if (isRunningAnimations() || isStartingToHide()) requestUpdate();
    }

    @Override
    protected void updateSceneLayer(
            RectF viewport,
            RectF contentViewport,
            TabContentManager tabContentManager,
            ResourceManager resourceManager,
            BrowserControlsStateProvider browserControls) {
        super.updateSceneLayer(
                viewport, contentViewport, tabContentManager, resourceManager, browserControls);
        BoneSwitcherSceneLayer scene = mSceneLayer;
        if (scene == null) return;
        if (mOverlay != null && mOverlayWidth != widthPx()) {
            requestUpdate();
        }

        Frame f = frame();
        float bp = mBucketPos.x;
        boolean drawActive = !mCards.isEmpty() && Math.abs(mCardBucket - bp) < 1.08f;
        boolean drawPeer =
                mPeerBucket >= 0
                        && mPeerBucket != mCardBucket
                        && !mPeerCards.isEmpty()
                        && Math.abs(mPeerBucket - bp) < 1.08f;

        if (!drawActive && !drawPeer) {
            scene.beginFrame(BACKGROUND);
            scene.endFrame();
            mLayoutTabs = new LayoutTab[0];
            return;
        }

        List<CardPose> activePoses = new ArrayList<>();
        if (drawActive) {
            float activeOffsetX = (mCardBucket - bp) * f.width + mBarFollowX.x;
            // Monotonic z-order: index 0 (oldest/left) drawn first, index N-1 (newest/right) on top.
            for (int i = 0; i < mCards.size(); i++) {
                CardPose p = cardPose(f, i, mCards.get(i), mPos.x, mCards.size(), activeOffsetX);
                if (p != null) activePoses.add(p);
            }
        }

        List<CardPose> peerPoses = new ArrayList<>();
        if (drawPeer) {
            float peerOffsetX = (mPeerBucket - bp) * f.width;
            for (int i = 0; i < mPeerCards.size(); i++) {
                CardPose p =
                        cardPose(f, i, mPeerCards.get(i), mPeerPos, mPeerCards.size(), peerOffsetX);
                if (p != null) peerPoses.add(p);
            }
        }

        for (CardPose p : activePoses) {
            Card card = mCards.get(p.index);
            if (card.layoutTab == null) card.layoutTab = createLayoutTab(card.tabId);
        }
        for (CardPose p : peerPoses) {
            Card card = mPeerCards.get(p.index);
            if (card.layoutTab == null) card.layoutTab = createLayoutTab(card.tabId);
        }

        // Priority thumbnail cache ordering: closest to center in active deck first, then peer deck.
        List<CardPose> byFocus = new ArrayList<>(activePoses);
        byFocus.sort((a, b) -> Float.compare(a.ad, b.ad));
        List<Integer> wanted = new ArrayList<>();
        for (CardPose p : byFocus) wanted.add(mCards.get(p.index).tabId);
        if (!peerPoses.isEmpty()) {
            List<CardPose> peerFocus = new ArrayList<>(peerPoses);
            peerFocus.sort((a, b) -> Float.compare(a.ad, b.ad));
            for (CardPose p : peerFocus) {
                int id = mPeerCards.get(p.index).tabId;
                if (!wanted.contains(id)) wanted.add(id);
            }
        }
        if (drawActive) {
            int front = Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.x)));
            for (int d = 1; d <= 2; d++) {
                for (int j : new int[] {front - d, front + d}) {
                    if (j >= 0 && j < mCards.size() && !wanted.contains(mCards.get(j).tabId)) {
                        wanted.add(mCards.get(j).tabId);
                    }
                }
            }
        }
        if (wanted.size() > mThumbnailSlots) wanted = wanted.subList(0, mThumbnailSlots);

        int primary = Tab.INVALID_TAB_ID;
        for (Card card : mCards) {
            if (drawsLive(card)) primary = card.tabId;
        }
        if (primary == Tab.INVALID_TAB_ID) {
            for (Card card : mPeerCards) {
                if (drawsLive(card)) primary = card.tabId;
            }
        }
        if (primary != mSentPrimaryId || !wanted.equals(mSentVisibleIds)) {
            mSentVisibleIds = new ArrayList<>(wanted);
            mSentPrimaryId = primary;
            updateCacheVisibleIdsAndPrimary(new ArrayList<>(wanted), primary);
        }

        scene.beginFrame(BACKGROUND);
        List<LayoutTab> layoutTabs = new ArrayList<>();
        // Draw the further-from-center bucket first, then the closer bucket on top.
        boolean peerFirst = Math.abs(mPeerBucket - bp) >= Math.abs(mCardBucket - bp);
        if (peerFirst) {
            emitDeckCards(scene, f, mPeerCards, peerPoses, wanted, layoutTabs);
            emitDeckCards(scene, f, mCards, activePoses, wanted, layoutTabs);
        } else {
            emitDeckCards(scene, f, mCards, activePoses, wanted, layoutTabs);
            emitDeckCards(scene, f, mPeerCards, peerPoses, wanted, layoutTabs);
        }
        scene.endFrame();
        mLayoutTabs = layoutTabs.toArray(new LayoutTab[0]);
    }

    private void emitDeckCards(
            BoneSwitcherSceneLayer scene,
            Frame f,
            List<Card> deck,
            List<CardPose> poses,
            List<Integer> wanted,
            List<LayoutTab> layoutTabs) {
        for (CardPose p : poses) {
            Card card = deck.get(p.index);
            LayoutTab layoutTab = card.layoutTab;
            if (layoutTab == null) {
                layoutTab = createLayoutTab(card.tabId);
                card.layoutTab = layoutTab;
            }
            layoutTabs.add(layoutTab);
            int color = layoutTab.get(LayoutTab.BACKGROUND_COLOR);
            if (Color.alpha(color) == 0) color = Color.WHITE;
            scene.putCard(
                    card.tabId,
                    drawsLive(card),
                    wanted.contains(card.tabId),
                    color,
                    p.x,
                    p.y,
                    f.width,
                    f.pageHeight,
                    p.scaleX,
                    p.scaleY,
                    f.radius,
                    p.alpha,
                    p.dimAlpha);
        }
    }

    private boolean drawsLive(Card card) {
        LayoutTab layoutTab = card.layoutTab;
        return card.tabId == mLiveTabId
                && layoutTab != null
                && layoutTab.get(LayoutTab.CAN_USE_LIVE_TEXTURE);
    }

    // ---------------------------------------------------------------------------------------
    // Overlay UI: Header, Focused Card Title, Closed List, Arc Pinned Dock, 54dp Switcher Bar.

    @SuppressLint("ClickableViewAccessibility")
    private FrameLayout createOverlay(Context context) {
        float dp = mDpToPx;
        float u = unit();

        FrameLayout overlay = new FrameLayout(context);
        overlay.setLayoutParams(
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay.setClickable(false);
        overlay.setClipChildren(false);
        overlay.setClipToPadding(false);

        // Top subtle counter / bucket title.
        TextView header = new TextView(context);
        header.setTextColor(0xDDF5F5F8);
        header.setTextSize(TypedValue.COMPLEX_UNIT_PX, 13.5f * u);
        header.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        header.setGravity(Gravity.CENTER);
        header.setLetterSpacing(0.03f);
        FrameLayout.LayoutParams headerLp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        overlay.addView(header, headerLp);
        mHeader = header;

        // 1:1 sliding focused-card title + domain deck directly beneath the cards.
        FrameLayout focusDeck = new FrameLayout(context);
        focusDeck.setClipChildren(true);
        focusDeck.setClipToPadding(true);
        int lblW = Math.round(widthPx() * 0.74f);
        FocusSlot slotA = new FocusSlot(context, u);
        FocusSlot slotB = new FocusSlot(context, u);
        slotB.setVisibility(View.GONE);
        focusDeck.addView(
                slotA,
                new FrameLayout.LayoutParams(
                        lblW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));
        focusDeck.addView(
                slotB,
                new FrameLayout.LayoutParams(
                        lblW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));
        overlay.addView(
                focusDeck,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mFocusDeck = focusDeck;
        mFocusSlotA = slotA;
        mFocusSlotB = slotB;

        // Calm empty-bucket hints (one per card bucket so both slide horizontally together).
        TextView emptyNormalHint = makeEmptyHint(context, "No open tabs\nTap + to search", dp);
        TextView emptyPrivateHint =
                makeEmptyHint(context, "No private tabs\nTap + to start a private search", dp);
        FrameLayout.LayoutParams emptyLp1 =
                new FrameLayout.LayoutParams(Math.round(280 * dp), -2, Gravity.CENTER);
        emptyLp1.bottomMargin = Math.round(64 * dp);
        FrameLayout.LayoutParams emptyLp2 =
                new FrameLayout.LayoutParams(Math.round(280 * dp), -2, Gravity.CENTER);
        emptyLp2.bottomMargin = Math.round(64 * dp);
        overlay.addView(emptyNormalHint, emptyLp1);
        overlay.addView(emptyPrivateHint, emptyLp2);
        mEmptyNormalHint = emptyNormalHint;
        mEmptyPrivateHint = emptyPrivateHint;

        // Recently Closed bottom-up frosted list (visible only in BUCKET_CLOSED).
        ScrollView closedScroll = new ScrollView(context);
        closedScroll.setVerticalScrollBarEnabled(false);
        closedScroll.setVisibility(View.GONE);
        LinearLayout closedList = new LinearLayout(context);
        closedList.setOrientation(LinearLayout.VERTICAL);
        closedList.setPadding(Math.round(14 * dp), Math.round(12 * dp), Math.round(14 * dp), Math.round(12 * dp));
        closedScroll.addView(closedList, new FrameLayout.LayoutParams(-1, -2));
        FrameLayout.LayoutParams closedLp =
                new FrameLayout.LayoutParams(-1, -1, Gravity.BOTTOM);
        closedLp.topMargin = Math.round(78 * dp);
        closedLp.bottomMargin = Math.round(92 * dp);
        overlay.addView(closedScroll, closedLp);
        mClosedScroll = closedScroll;
        mClosedList = closedList;

        // 54dp Switcher Bottom Bar: [ Tabs | Private | Closed ] + detached 54dp "+" circle.
        LinearLayout bottomStack = new LinearLayout(context);
        bottomStack.setOrientation(LinearLayout.VERTICAL);
        bottomStack.setClipChildren(false);
        bottomStack.setClipToPadding(false);

        LinearLayout barRow = new LinearLayout(context);
        barRow.setOrientation(LinearLayout.HORIZONTAL);
        barRow.setGravity(Gravity.CENTER_VERTICAL);
        barRow.setClipChildren(false);

        SegmentPillView segPill = new SegmentPillView(context, dp);
        segPill.setClickable(true);
        segPill.setOrientation(LinearLayout.HORIZONTAL);
        segPill.setGravity(Gravity.CENTER_VERTICAL);
        int pillH = Math.round(BoneBar.PILL_DP * dp);
        float pillRadius = pillH * 0.5f;
        int pad = Math.round(4 * dp);
        segPill.setPadding(pad, pad, pad, pad);

        GradientDrawable segBase = new GradientDrawable();
        segBase.setCornerRadius(pillRadius);
        segBase.setColor(0xEE18181F);
        segBase.setStroke(Math.max(1, Math.round(0.75f * dp)), 0x1EFFFFFF);
        segPill.setBackground(segBase);
        segPill.setElevation(8f * dp);
        segPill.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), pillRadius);
                    }
                });

        mSegNormal =
                makeSegmentTab(
                        context,
                        "Tabs",
                        () -> selectBucket(BUCKET_NORMAL),
                        () -> showBucketLongPressMenu(BUCKET_NORMAL));
        mSegPrivate =
                makeSegmentTab(
                        context,
                        "Private",
                        () -> selectBucket(BUCKET_PRIVATE),
                        () -> showBucketLongPressMenu(BUCKET_PRIVATE));
        mSegClosed =
                makeSegmentTab(
                        context,
                        "Closed",
                        () -> selectBucket(BUCKET_CLOSED),
                        () -> showBucketLongPressMenu(BUCKET_CLOSED));
        segPill.addView(mSegNormal, new LinearLayout.LayoutParams(0, -1, 1f));
        segPill.addView(mSegPrivate, new LinearLayout.LayoutParams(0, -1, 1f));
        segPill.addView(mSegClosed, new LinearLayout.LayoutParams(0, -1, 1f));
        mSegPill = segPill;

        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(0, pillH, 1f);
        segLp.setMarginEnd(Math.round(8 * dp));
        barRow.addView(segPill, segLp);

        // Detached 54dp clean "+" circle (exact same size & position as browsing "+").
        ImageButton plus = new ImageButton(context);
        GradientDrawable plusBg = new GradientDrawable();
        plusBg.setShape(GradientDrawable.OVAL);
        GradientDrawable plusMask = new GradientDrawable();
        plusMask.setShape(GradientDrawable.OVAL);
        plusMask.setColor(Color.WHITE);
        plus.setBackground(
                new RippleDrawable(ColorStateList.valueOf(0x38FFFFFF), plusBg, plusMask));
        SwitcherPlusIcon plusIcon = new SwitcherPlusIcon(dp);
        plus.setImageDrawable(plusIcon);
        plus.setScaleType(ImageView.ScaleType.CENTER);
        plus.setElevation(8f * dp);
        plus.setContentDescription("New tab or swipe up to scan QR");
        plus.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setOval(0, 0, view.getWidth(), view.getHeight());
                    }
                });
        attachSwitcherPlusGestures(plus, dp);
        mPlusBtn = plus;
        mPlusBg = plusBg;
        mPlusIcon = plusIcon;
        barRow.addView(plus, new LinearLayout.LayoutParams(pillH, pillH));

        bottomStack.addView(barRow, new LinearLayout.LayoutParams(-1, -2));

        int side = Math.round(12 * dp);
        FrameLayout.LayoutParams stackLp =
                new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        stackLp.leftMargin = side;
        stackLp.rightMargin = side;
        stackLp.bottomMargin = Math.round(16 * dp);
        overlay.addView(bottomStack, stackLp);
        mBottomStack = bottomStack;

        // Zero-delay Scan QR bubble above switcher "+".
        LinearLayout qrBubble = new LinearLayout(context);
        qrBubble.setOrientation(LinearLayout.HORIZONTAL);
        qrBubble.setGravity(Gravity.CENTER_VERTICAL);
        qrBubble.setPadding(
                Math.round(15 * dp), Math.round(10 * dp), Math.round(16 * dp), Math.round(10 * dp));
        GradientDrawable qrBg = new GradientDrawable();
        qrBg.setCornerRadius(Math.round(23 * dp));
        qrBg.setColor(0xF01C1C23);
        qrBg.setStroke(Math.max(1, Math.round(0.85f * dp)), 0x2AFFFFFF);
        qrBubble.setBackground(qrBg);
        qrBubble.setElevation(14f * dp);
        qrBubble.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(
                                0, 0, view.getWidth(), view.getHeight(), view.getHeight() * 0.5f);
                    }
                });
        TextView qrTv = new TextView(context);
        qrTv.setText("Scan QR");
        qrTv.setTextColor(0xFFF5F5F8);
        qrTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        qrTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        qrBubble.addView(qrTv);
        qrBubble.setVisibility(View.INVISIBLE);
        qrBubble.setAlpha(0f);
        FrameLayout.LayoutParams qrLp =
                new FrameLayout.LayoutParams(-2, Math.round(44 * dp), Gravity.BOTTOM | Gravity.END);
        qrLp.setMarginEnd(side);
        qrLp.bottomMargin = Math.round(86 * dp);
        overlay.addView(qrBubble, qrLp);
        mQrBubble = qrBubble;
        mQrBubbleBg = qrBg;
        mQrBubbleText = qrTv;

        mLastSegNormal = -1;
        mLastSegPrivate = -1;
        mLastSegClosed = -1;
        mLastPaintedBucketPos = Float.NaN;
        updateSegmentLabelsAndThumb();
        return overlay;
    }

    private static TextView makeEmptyHint(Context context, String text, float dp) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(0x88F5F5F8);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setGravity(Gravity.CENTER);
        tv.setLineSpacing(Math.round(4 * dp), 1f);
        tv.setVisibility(View.GONE);
        return tv;
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachSwitcherPlusGestures(ImageButton plus, float dp) {
        final int slop = ViewConfiguration.get(plus.getContext()).getScaledTouchSlop();
        final float armPx = 44f * dp;
        plus.setOnClickListener(
                v -> {
                    if (mTabModelSelector != null) {
                        BoneBrowser.openSearchFrom(
                                mTabModelSelector, mBucket == BUCKET_PRIVATE);
                    }
                });
        final boolean[] longPressed = new boolean[1];
        plus.setOnLongClickListener(
                v -> {
                    longPressed[0] = true;
                    BoneHaptics.armed(hapticView());
                    showPlusLongPressMenu();
                    return true;
                });
        plus.setOnTouchListener(
                new View.OnTouchListener() {
                    private float mDownX;
                    private float mDownY;
                    private boolean mQrDragging;

                    @Override
                    public boolean onTouch(View v, MotionEvent e) {
                        int action = e.getActionMasked();
                        if (action == MotionEvent.ACTION_DOWN) {
                            longPressed[0] = false;
                            mDownX = e.getRawX();
                            mDownY = e.getRawY();
                            mQrDragging = false;
                            mQrArmed = false;
                            return false;
                        }
                        if (longPressed[0]) {
                            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                                longPressed[0] = false;
                            }
                            return false;
                        }
                        if (action == MotionEvent.ACTION_MOVE) {
                            float dx = e.getRawX() - mDownX;
                            float dy = e.getRawY() - mDownY;
                            if (!mQrDragging && -dy > slop && -dy >= Math.abs(dx) * 0.85f) {
                                mQrDragging = true;
                                v.setPressed(false);
                                v.cancelLongPress();
                                mQrPop.set(0.2f);
                                BoneHaptics.tick(hapticView());
                            }
                            if (mQrDragging) {
                                float up = Math.max(0f, -dy);
                                mQrPop.set(Math.min(1.08f, up / armPx));
                                boolean armed = up >= armPx;
                                if (armed != mQrArmed) {
                                    mQrArmed = armed;
                                    if (armed) BoneHaptics.armed(hapticView());
                                    else BoneHaptics.disarmed(hapticView());
                                }
                                requestUpdate();
                                return true;
                            }
                            return false;
                        }
                        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                            if (mQrDragging) {
                                boolean launch = action == MotionEvent.ACTION_UP && mQrArmed;
                                mQrDragging = false;
                                mQrArmed = false;
                                mQrPop.to(0f);
                                requestUpdate();
                                if (launch && mTabModelSelector != null) {
                                    BoneHaptics.tick(hapticView());
                                    BoneBrowser.openScanFrom(mTabModelSelector);
                                }
                                return true;
                            }
                            return false;
                        }
                        return false;
                    }
                });
    }

    private TextView makeSegmentTab(
            Context context, String text, Runnable onTap, Runnable onLongPress) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setSingleLine(true);
        tv.setClickable(true);
        tv.setOnClickListener(v -> onTap.run());
        tv.setOnLongClickListener(
                v -> {
                    BoneHaptics.armed(hapticView());
                    onLongPress.run();
                    return true;
                });
        return tv;
    }

    private void updateSegmentLabelsAndThumb() {
        int normalCount = countRegularTabs();
        int privateCount = countPrivateTabs();
        int closedCount = mClosedTabs.size();
        if (normalCount != mLastSegNormal) {
            mLastSegNormal = normalCount;
            if (mSegNormal != null) {
                mSegNormal.setText(normalCount > 0 ? "Tabs " + normalCount : "Tabs");
            }
        }
        if (privateCount != mLastSegPrivate) {
            mLastSegPrivate = privateCount;
            if (mSegPrivate != null) {
                mSegPrivate.setText(privateCount > 0 ? "Private " + privateCount : "Private");
            }
        }
        if (closedCount != mLastSegClosed) {
            mLastSegClosed = closedCount;
            if (mSegClosed != null) {
                mSegClosed.setText(closedCount > 0 ? "Closed " + closedCount : "Closed");
            }
        }

        float bp = mBucketPos.x;
        if (!Float.isNaN(mLastPaintedBucketPos)
                && Math.abs(bp - mLastPaintedBucketPos) < 0.0005f
                && mBucketScrubbing == mLastPaintedScrubbing) {
            return;
        }
        mLastPaintedBucketPos = bp;
        mLastPaintedScrubbing = mBucketScrubbing;

        float normalMix = clamp(1f - Math.abs(bp - BUCKET_NORMAL), 0f, 1f);
        float privateMix = clamp(1f - Math.abs(bp - BUCKET_PRIVATE), 0f, 1f);
        float closedMix = clamp(1f - Math.abs(bp - BUCKET_CLOSED), 0f, 1f);

        if (mSegNormal != null) {
            mSegNormal.setTextColor(argbLerp(0xAAF5F5F8, 0xFF141418, normalMix));
        }
        if (mSegPrivate != null) {
            mSegPrivate.setTextColor(argbLerp(0xAAF5F5F8, Color.WHITE, privateMix));
        }
        if (mSegClosed != null) {
            mSegClosed.setTextColor(argbLerp(0xAAF5F5F8, 0xFF141418, closedMix));
        }
        if (mPlusBg != null) {
            Context ctx = getContext();
            int baseFill = BoneAccent.buttonFill(ctx, true, false);
            int privFill = BoneAccent.buttonFill(ctx, true, true);
            int baseStroke = BoneAccent.buttonStroke(ctx, true, false);
            int privStroke = BoneAccent.buttonStroke(ctx, true, true);
            int baseInk = BoneAccent.iconOnButton(ctx, true, false);
            int privInk = BoneAccent.iconOnButton(ctx, true, true);
            mPlusBg.setColor(argbLerp(baseFill, privFill, privateMix));
            mPlusBg.setStroke(
                    Math.max(1, Math.round(0.75f * mDpToPx)),
                    argbLerp(baseStroke, privStroke, privateMix));
            if (mPlusIcon != null) {
                mPlusIcon.setColor(argbLerp(baseInk, privInk, privateMix));
            }
            if (mPlusBtn != null) mPlusBtn.invalidate();
        }
        if (mSegPill != null) {
            mSegPill.invalidate();
        }
    }

    private static int argbLerp(int a, int b, float t) {
        float c = clamp(t, 0f, 1f);
        int aa = Math.round(((a >>> 24) & 0xFF) + (((b >>> 24) & 0xFF) - ((a >>> 24) & 0xFF)) * c);
        int ar = Math.round(((a >>> 16) & 0xFF) + (((b >>> 16) & 0xFF) - ((a >>> 16) & 0xFF)) * c);
        int ag = Math.round(((a >>> 8) & 0xFF) + (((b >>> 8) & 0xFF) - ((a >>> 8) & 0xFF)) * c);
        int ab = Math.round((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * c);
        return (aa << 24) | (ar << 16) | (ag << 8) | ab;
    }

    private void dismissContextMenu() {
        if (mContextMenu != null) {
            mContextMenu.dismiss();
            mContextMenu = null;
        }
    }

    private boolean isIncognitoAllowed(@Nullable TabModelSelector selector) {
        if (selector == null || !selector.isTabStateInitialized()) return false;
        Profile regular = selector.getModel(/* incognito= */ false).getProfile();
        return regular != null && IncognitoUtils.isIncognitoModeEnabled(regular);
    }

    private boolean canShowDialog(Context ctx) {
        Activity activity = ContextUtils.activityFromContext(ctx);
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    private void showCardLongPressMenu(int cardIndex) {
        TabModelSelector selector = mTabModelSelector;
        if (selector == null || cardIndex < 0 || cardIndex >= mCards.size()) return;
        Card card = mCards.get(cardIndex);
        Tab tab = selector.getTabById(card.tabId);
        if (tab == null || tab.isDestroyed()) return;
        Context ctx = mOverlay != null ? mOverlay.getContext() : getContext();
        if (!canShowDialog(ctx)) return;
        boolean pinned = isCardPinned(card);
        boolean canPin = !card.incognito && !BoneBrowser.isEmptyState(tab) && !tab.isNativePage();
        String title = !TextUtils.isEmpty(tab.getTitle()) ? tab.getTitle() : tab.getUrl().getHost();

        BoneMenu.Builder menu = new BoneMenu.Builder(ctx).forceDark(true).header(title, null);
        if (canPin) {
            menu.add(
                    pinned ? "Unpin Tab" : "Pin Tab",
                    BoneMenu.ICON_PIN,
                    () -> {
                        if (tab.isDestroyed()) return;
                        if (pinned) {
                            BonePinStore.Pin existing = BonePinStore.findByTabId(tab.getId());
                            if (existing != null) BonePinStore.unpin(existing);
                            BoneBrowser.showSnackbarFrom(selector, "Unpinned tab", null, null);
                        } else {
                            BonePinStore.pinTab(tab);
                            BoneBrowser.showSnackbarFrom(
                                    selector, "Pinned · Protected from swipe-close", null, null);
                        }
                        scheduleSync();
                    });
        }
        if (tab.getUrl().isValid() && !UrlUtilities.isNtpUrl(tab.getUrl())) {
            menu.add(
                    "Copy Link",
                    BoneMenu.ICON_COPY,
                    () -> {
                        if (tab.isDestroyed()) return;
                        Clipboard.getInstance().copyUrlToClipboard(tab.getUrl());
                        BoneBrowser.showSnackbarFrom(selector, "Link copied", null, null);
                    });
            menu.add(
                    "Share",
                    BoneMenu.ICON_SHARE,
                    () -> {
                        if (!tab.isDestroyed()) BoneBrowser.shareTabFrom(selector, tab);
                    });
            menu.add(
                    "Duplicate Tab",
                    BoneMenu.ICON_DUPLICATE,
                    () -> {
                        if (tab.isDestroyed()) return;
                        selector.openNewTab(
                                new LoadUrlParams(tab.getUrl().getSpec(), PageTransition.TYPED),
                                TabLaunchType.FROM_CHROME_UI,
                                tab,
                                card.incognito);
                        scheduleSync();
                    });
        }
        if (!pinned) {
            menu.addDestructive(
                    "Close Tab",
                    BoneMenu.ICON_CLOSE,
                    true,
                    () -> {
                        card.closing = true;
                        float viewUnits = (getHeight() * mDpToPx) / unit();
                        card.lift.to(-viewUnits, -1200f);
                        requestUpdate();
                    });
        }
        int closableOthers = 0;
        for (Card other : mCards) {
            if (other != card && !isCardPinned(other)) closableOthers++;
        }
        if (closableOthers > 0) {
            menu.addDestructive(
                    "Close Other Tabs",
                    BoneMenu.ICON_CLOSE,
                    true,
                    () -> {
                        List<Tab> toClose = new ArrayList<>();
                        for (Card other : mCards) {
                            if (other == card || isCardPinned(other)) continue;
                            Tab t = selector.getTabById(other.tabId);
                            if (t != null && !t.isClosing()) toClose.add(t);
                        }
                        if (!toClose.isEmpty()) {
                            selector.getModel(card.incognito)
                                    .getTabRemover()
                                    .closeTabs(
                                            TabClosureParams.closeTabs(toClose)
                                                    .allowUndo(!card.incognito)
                                                    .build(),
                                            /* allowDialog= */ false);
                            scheduleSync();
                        }
                    });
        }
        if (menu.isEmpty()) return;
        dismissContextMenu();
        mContextMenu = menu.show(null);
    }

    private void showBucketLongPressMenu(int bucket) {
        TabModelSelector selector = mTabModelSelector;
        if (selector == null) return;
        Context ctx = mOverlay != null ? mOverlay.getContext() : getContext();
        if (!canShowDialog(ctx)) return;
        View anchor =
                bucket == BUCKET_NORMAL
                        ? mSegNormal
                        : bucket == BUCKET_PRIVATE ? mSegPrivate : mSegClosed;
        BoneMenu.Builder menu = new BoneMenu.Builder(ctx).forceDark(true);
        if (bucket == BUCKET_NORMAL) {
            menu.header("Tabs", null);
            menu.add("New Tab", BoneMenu.ICON_PLUS, () -> BoneBrowser.openSearchFrom(selector, false));
            boolean hasUnpinned = false;
            if (selector.isTabStateInitialized()) {
                TabModel regular = selector.getModel(false);
                for (int i = 0; i < regular.getCount(); i++) {
                    Tab t = regular.getTabAt(i);
                    if (t != null
                            && !t.isClosing()
                            && !BoneBrowser.isEmptyState(t)
                            && !BonePinStore.isTabPinned(t)) {
                        hasUnpinned = true;
                        break;
                    }
                }
            }
            if (hasUnpinned) {
                menu.addDestructive(
                        "Close Unpinned Tabs",
                        BoneMenu.ICON_CLOSE,
                        true,
                        () -> {
                            TabModel regular = selector.getModel(false);
                            List<Tab> toClose = new ArrayList<>();
                            for (int i = 0; i < regular.getCount(); i++) {
                                Tab t = regular.getTabAt(i);
                                if (t != null
                                        && !t.isClosing()
                                        && !BoneBrowser.isEmptyState(t)
                                        && !BonePinStore.isTabPinned(t)) {
                                    toClose.add(t);
                                }
                            }
                            if (!toClose.isEmpty()) {
                                regular.getTabRemover()
                                        .closeTabs(
                                                TabClosureParams.closeTabs(toClose)
                                                        .allowUndo(true)
                                                        .build(),
                                                /* allowDialog= */ false);
                                scheduleSync();
                            }
                        });
            }
        } else if (bucket == BUCKET_PRIVATE) {
            menu.header("Private", null);
            if (isIncognitoAllowed(selector)) {
                menu.add(
                        "New Private Tab",
                        BoneMenu.ICON_PRIVATE,
                        () -> BoneBrowser.openSearchFrom(selector, true));
            }
            if (countPrivateTabs() > 0) {
                menu.addDestructive(
                        "Close All Private",
                        BoneMenu.ICON_CLOSE,
                        true,
                        () -> {
                            TabModel incog = selector.getModel(true);
                            incog.getTabRemover()
                                    .closeTabs(
                                            TabClosureParams.closeAllTabs()
                                                    .allowUndo(false)
                                                    .build(),
                                            /* allowDialog= */ false);
                            scheduleSync();
                        });
            }
        } else {
            menu.header("Recently Closed", null);
            if (!mClosedTabs.isEmpty() && mRecentlyClosedBridge != null) {
                RecentlyClosedTab firstClosed = mClosedTabs.get(0);
                menu.add(
                        "Restore Last Closed",
                        BoneMenu.ICON_RESTORE,
                        () -> restoreClosedEntry(firstClosed));
                menu.addDestructive(
                        "Clear History",
                        BoneMenu.ICON_CLOSE,
                        true,
                        () -> {
                            if (mRecentlyClosedBridge != null) {
                                mRecentlyClosedBridge.clearRecentlyClosedEntries();
                                mClosedDirty = true;
                                refreshClosedTabs();
                                updateSegmentLabelsAndThumb();
                            }
                        });
            }
        }
        if (menu.isEmpty()) return;
        dismissContextMenu();
        mContextMenu = menu.show(anchor);
    }

    private void showPlusLongPressMenu() {
        TabModelSelector selector = mTabModelSelector;
        if (selector == null) return;
        Context ctx = mOverlay != null ? mOverlay.getContext() : getContext();
        if (!canShowDialog(ctx)) return;
        BoneMenu.Builder menu = new BoneMenu.Builder(ctx).forceDark(true);
        menu.add("New Tab", BoneMenu.ICON_PLUS, () -> BoneBrowser.openSearchFrom(selector, false));
        if (isIncognitoAllowed(selector)) {
            menu.add(
                    "New Private Tab",
                    BoneMenu.ICON_PRIVATE,
                    () -> BoneBrowser.openSearchFrom(selector, true));
        }
        menu.add("Scan QR Code", BoneMenu.ICON_QR, () -> BoneBrowser.openScanFrom(selector));
        dismissContextMenu();
        mContextMenu = menu.show(mPlusBtn);
    }

    private void restoreClosedEntry(RecentlyClosedTab entry) {
        TabModelSelector selector = mTabModelSelector;
        if (selector == null || mRecentlyClosedBridge == null) return;
        selector.selectModel(/* incognito= */ false);
        TabModel regular = selector.getModel(/* incognito= */ false);
        BoneHaptics.tick(hapticView());
        mRecentlyClosedBridge.openRecentlyClosedTab(
                regular, entry, WindowOpenDisposition.NEW_FOREGROUND_TAB);
        mSw.set(0f);
        mManager.showLayout(LayoutType.BROWSING, /* animate= */ false);
    }

    private void showClosedRowLongPressMenu(RecentlyClosedTab entry) {
        TabModelSelector selector = mTabModelSelector;
        if (selector == null) return;
        Context ctx = mOverlay != null ? mOverlay.getContext() : getContext();
        if (!canShowDialog(ctx)) return;
        String title =
                !TextUtils.isEmpty(entry.getTitle()) ? entry.getTitle() : entry.getUrl().getHost();
        BoneMenu.Builder menu = new BoneMenu.Builder(ctx).forceDark(true).header(title, null);
        menu.add("Restore Tab", BoneMenu.ICON_RESTORE, () -> restoreClosedEntry(entry));
        if (isIncognitoAllowed(selector)) {
            menu.add(
                    "Open in Private",
                    BoneMenu.ICON_PRIVATE,
                    () -> {
                        selector.openNewTab(
                                new LoadUrlParams(entry.getUrl().getSpec(), PageTransition.LINK),
                                TabLaunchType.FROM_CHROME_UI,
                                null,
                                /* incognito= */ true);
                        mSw.set(0f);
                        mManager.showLayout(LayoutType.BROWSING, false);
                    });
        }
        menu.add(
                "Copy Link",
                BoneMenu.ICON_COPY,
                () -> {
                    Clipboard.getInstance().copyUrlToClipboard(entry.getUrl());
                    BoneBrowser.showSnackbarFrom(selector, "Link copied", null, null);
                });
        dismissContextMenu();
        mContextMenu = menu.show(null);
    }

    private void rebuildClosedListUi() {
        LinearLayout list = mClosedList;
        if (list == null) return;
        list.removeAllViews();
        Context context = list.getContext();
        float dp = mDpToPx;
        if (mClosedTabs.isEmpty()) {
            TextView none = new TextView(context);
            none.setText("No recently closed tabs");
            none.setTextColor(0x88F5F5F8);
            none.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            none.setGravity(Gravity.CENTER);
            none.setPadding(0, Math.round(90 * dp), 0, 0);
            list.addView(none, new LinearLayout.LayoutParams(-1, -2));
            return;
        }
        for (RecentlyClosedTab entry : mClosedTabs) {
            list.addView(buildClosedRow(context, entry, dp));
        }
    }

    private View buildClosedRow(Context context, RecentlyClosedTab entry, float dp) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(
                Math.round(14 * dp), Math.round(12 * dp), Math.round(14 * dp), Math.round(12 * dp));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(18f * dp);
        bg.setColor(0x16FFFFFF);
        bg.setStroke(Math.max(1, Math.round(0.75f * dp)), 0x1EFFFFFF);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(18f * dp);
        mask.setColor(Color.WHITE);
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x28FFFFFF), bg, mask));
        row.setClickable(true);
        row.setOnClickListener(v -> restoreClosedEntry(entry));
        row.setOnLongClickListener(
                v -> {
                    BoneHaptics.armed(hapticView());
                    showClosedRowLongPressMenu(entry);
                    return true;
                });

        String host = entry.getUrl().getHost();
        if (host.startsWith("www.")) host = host.substring(4);
        String title = !TextUtils.isEmpty(entry.getTitle()) ? entry.getTitle() : host;

        TextView badge = new TextView(context);
        badge.setText(host.isEmpty() ? "•" : host.substring(0, 1).toUpperCase(Locale.US));
        badge.setTextColor(Color.WHITE);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        badge.setGravity(Gravity.CENTER);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(10f * dp);
        badgeBg.setColor(0xFF3F3F48);
        badge.setBackground(badgeBg);
        LinearLayout.LayoutParams bLp =
                new LinearLayout.LayoutParams(Math.round(34 * dp), Math.round(34 * dp));
        bLp.setMarginEnd(Math.round(11 * dp));
        row.addView(badge, bLp);

        LinearLayout info = new LinearLayout(context);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView tvTitle = new TextView(context);
        tvTitle.setText(title);
        tvTitle.setTextColor(0xFFF5F5F8);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.8f);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        TextView tvSub = new TextView(context);
        tvSub.setText(host + " · " + relativeAge(entry.getTimestamp()));
        tvSub.setTextColor(0x8CF5F5F8);
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvSub.setSingleLine(true);
        tvSub.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(tvTitle);
        info.addView(tvSub);
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView restore = new TextView(context);
        restore.setText("Restore");
        restore.setTextColor(BoneAccent.highlight(context, true, false));
        restore.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        restore.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        row.addView(restore, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.bottomMargin = Math.round(8 * dp);
        row.setLayoutParams(rowLp);
        return row;
    }

    private static String relativeAge(long timestampMs) {
        if (timestampMs <= 0) return "Recently";
        long diff = Math.max(0L, System.currentTimeMillis() - timestampMs);
        long mins = diff / 60_000L;
        if (mins < 1) return "Just now";
        if (mins < 60) return mins + "m ago";
        long hrs = mins / 60;
        if (hrs < 24) return hrs + "h ago";
        return (hrs / 24) + "d ago";
    }

    private void updateViews() {
        ensureOverlay();
        FrameLayout overlay = mOverlay;
        if (overlay == null || overlay.getParent() == null) return;
        Frame f = frame();

        mViewportTop = 0;
        if (mHost instanceof View compositor && mContainer != null) {
            compositor.getLocationInWindow(mLocation);
            int compositorTop = mLocation[1];
            mContainer.getLocationInWindow(mLocation);
            mViewportTop = compositorTop - mLocation[1];
        }

        float dp = mDpToPx;
        // Clean non-overlapping handoff with BoneChromeView.mDock (dock fades in below sw = 0.44).
        float uiAlpha = clamp((f.s - 0.44f) / 0.34f, 0f, 1f);

        // Update bottom stack insets dynamically (exact same position as BoneChromeView.mDock).
        if (mBottomStack != null
                && mBottomStack.getLayoutParams() instanceof FrameLayout.LayoutParams stackLp) {
            int lift = BoneBar.gestureLiftFor(overlay);
            int nav = navBarOverlapPx(overlay);
            int sideL = Math.round(12 * dp);
            int sideR = Math.round(12 * dp);
            WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(overlay);
            if (insets != null) {
                var navIn = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
                var cutIn = insets.getInsets(WindowInsetsCompat.Type.displayCutout());
                sideL += Math.max(navIn.left, cutIn.left);
                sideR += Math.max(navIn.right, cutIn.right);
            }
            int bottom = nav + lift;
            if (stackLp.bottomMargin != bottom
                    || stackLp.leftMargin != sideL
                    || stackLp.rightMargin != sideR) {
                stackLp.bottomMargin = bottom;
                stackLp.leftMargin = sideL;
                stackLp.rightMargin = sideR;
                mBottomStack.setLayoutParams(stackLp);
            }
            float barT = clamp((f.s - 0.28f) / 0.57f, 0f, 1f);
            float barEase = 1f - (1f - barT) * (1f - barT);
            float barAlpha = clamp(barT * 1.35f, 0f, 1f);
            float barRisePx = bottom + Math.round((BoneBar.PILL_DP + 12f) * dp);
            mBottomStack.setAlpha(barAlpha);
            mBottomStack.setTranslationY((1f - barEase) * barRisePx);
            mBottomStack.setVisibility(barAlpha > 0.01f ? View.VISIBLE : View.INVISIBLE);

            if (mQrBubble != null
                    && mQrBubble.getLayoutParams() instanceof FrameLayout.LayoutParams qlp) {
                int qrBottom = bottom + Math.round((BoneBar.PILL_DP + 14f) * dp);
                if (qlp.bottomMargin != qrBottom || qlp.rightMargin != sideR) {
                    qlp.bottomMargin = qrBottom;
                    qlp.rightMargin = sideR;
                    mQrBubble.setLayoutParams(qlp);
                }
            }
            if (mClosedScroll != null
                    && mClosedScroll.getLayoutParams() instanceof FrameLayout.LayoutParams clp) {
                int closedBottom = bottom + Math.round((BoneBar.PILL_DP + 14f) * dp);
                int closedTop = Math.round(mViewportTop + f.pageTop + 52f * f.unit);
                if (clp.bottomMargin != closedBottom
                        || clp.topMargin != closedTop
                        || clp.leftMargin != sideL - Math.round(12 * dp)
                        || clp.rightMargin != sideR - Math.round(12 * dp)) {
                    clp.bottomMargin = closedBottom;
                    clp.topMargin = closedTop;
                    clp.leftMargin = sideL - Math.round(12 * dp);
                    clp.rightMargin = sideR - Math.round(12 * dp);
                    mClosedScroll.setLayoutParams(clp);
                }
            }
        }

        // Update Scan QR bubble in switcher.
        if (mQrBubble != null && mQrBubbleBg != null) {
            float qp = clamp(mQrPop.x, 0f, 1.15f);
            if (qp > 0.02f) {
                float t = Math.min(1f, qp);
                mQrBubble.setVisibility(View.VISIBLE);
                mQrBubble.setAlpha(Math.min(1f, t * 1.6f));
                mQrBubble.setTranslationY((1f - t) * 24f * dp - (mQrArmed ? 6f * dp : 0f));
                float sc = 0.78f + (mQrArmed ? 0.28f : 0.22f) * t;
                mQrBubble.setScaleX(sc);
                mQrBubble.setScaleY(sc);
                Context ctx = overlay.getContext();
                boolean privQr = mBucket == BUCKET_PRIVATE;
                mQrBubbleBg.setColor(
                        mQrArmed ? BoneAccent.armedBubbleFill(ctx, privQr) : 0xEB1A1A22);
                mQrBubbleBg.setStroke(
                        Math.max(1, Math.round(0.85f * dp)),
                        mQrArmed ? BoneAccent.armedBubbleStroke(ctx, privQr) : 0x2AFFFFFF);
                if (mQrBubbleText != null) {
                    mQrBubbleText.setTextColor(
                            mQrArmed ? BoneAccent.armedBubbleInk(ctx, privQr) : 0xFFF5F5F8);
                }
                mQrBubble.invalidate();
            } else {
                mQrBubble.setVisibility(View.INVISIBLE);
                mQrBubble.setAlpha(0f);
            }
        }

        float bp = mBucketPos.x;

        // Closed bucket list slides in smoothly from right as bp -> 2.
        if (mClosedScroll != null) {
            if (bp > 0.95f) {
                if (mClosedDirty) refreshClosedTabs();
                mClosedScroll.setVisibility(View.VISIBLE);
                mClosedScroll.setTranslationX((BUCKET_CLOSED - bp) * f.width);
                mClosedScroll.setAlpha(uiAlpha);
            } else {
                mClosedScroll.setVisibility(View.GONE);
                mClosedScroll.setTranslationX(0f);
            }
        }

        updateSegmentLabelsAndThumb();

        // Top header text.
        if (mHeader != null) {
            String headerText;
            if (mBucket == BUCKET_CLOSED) {
                headerText = "Recently Closed";
            } else if (mBucket == BUCKET_PRIVATE) {
                int n = countPrivateTabs();
                headerText = n == 0 ? "Private" : (n == 1 ? "1 private tab" : n + " private tabs");
            } else {
                int n = countRegularTabs();
                headerText = n == 0 ? "Tabs" : (n == 1 ? "1 tab" : n + " tabs");
            }
            if (!headerText.contentEquals(mHeader.getText())) mHeader.setText(headerText);
            mHeader.setAlpha(uiAlpha);
            mHeader.setTranslationY(mViewportTop + f.pageTop + 18f * f.unit);
        }

        // Empty-bucket hints slide horizontally with their respective buckets.
        if (mEmptyNormalHint != null) {
            if (countRegularTabs() == 0 && bp < 1.05f) {
                mEmptyNormalHint.setVisibility(View.VISIBLE);
                mEmptyNormalHint.setTranslationX((BUCKET_NORMAL - bp) * f.width);
                mEmptyNormalHint.setAlpha(uiAlpha);
            } else {
                mEmptyNormalHint.setVisibility(View.GONE);
            }
        }
        if (mEmptyPrivateHint != null) {
            if (countPrivateTabs() == 0 && bp > -0.05f && bp < 2.05f) {
                mEmptyPrivateHint.setVisibility(View.VISIBLE);
                mEmptyPrivateHint.setTranslationX((BUCKET_PRIVATE - bp) * f.width);
                mEmptyPrivateHint.setAlpha(uiAlpha);
            } else {
                mEmptyPrivateHint.setVisibility(View.GONE);
            }
        }

        // 1:1 sliding title & domain deck beneath the cards (glides pixel-for-pixel with mPos.x,
        // and cleanly yields while a BoneToast is visible so two strings never collide).
        if (mFocusDeck != null && mFocusSlotA != null && mFocusSlotB != null) {
            float bucketDelta = Math.abs(mCardBucket - bp);
            if (mCards.isEmpty()
                    || bucketDelta >= 0.95f
                    || uiAlpha <= 0.02f
                    || BoneToast.isAnyShowing()) {
                mFocusDeck.setVisibility(View.GONE);
            } else {
                int n = mCards.size();
                int idx0 = Math.max(0, Math.min(n - 1, (int) Math.floor(mPos.x)));
                int idx1 = Math.min(n - 1, idx0 + 1);
                float frac = mPos.x - idx0;
                float bucketFade = clamp(1f - bucketDelta * 0.9f, 0f, 1f);
                float bucketOffsetX = (mCardBucket - bp) * f.width + mBarFollowX.x;
                float labelPitch = f.width * 0.72f;
                float baseCardBottom =
                        lerp(f.pageTop, f.bandCenterY - f.pageHeight * f.baseScale * 0.5f, f.s1)
                                + f.pageHeight * f.baseScale;
                mFocusDeck.setTranslationY(mViewportTop + baseCardBottom + 13f * f.unit);
                mFocusDeck.setVisibility(View.VISIBLE);

                Card cardA = mCards.get(idx0);
                bindFocusSlot(mFocusSlotA, cardA);
                float liftFadeA =
                        cardA.lift.x < 0 ? clamp(1f + cardA.lift.x / 220f, 0f, 1f) : 1f;
                float alphaA =
                        uiAlpha
                                * bucketFade
                                * liftFadeA
                                * clamp(1f - Math.abs(frac) * 1.15f, 0f, 1f);
                mFocusSlotA.setTranslationX(-frac * labelPitch + bucketOffsetX);
                mFocusSlotA.setTranslationY(cardA.lift.x * f.unit * 0.22f);
                mFocusSlotA.setAlpha(alphaA);
                mFocusSlotA.setVisibility(alphaA > 0.01f ? View.VISIBLE : View.INVISIBLE);

                if (idx1 != idx0 && frac > 0.001f) {
                    Card cardB = mCards.get(idx1);
                    bindFocusSlot(mFocusSlotB, cardB);
                    float liftFadeB =
                            cardB.lift.x < 0 ? clamp(1f + cardB.lift.x / 220f, 0f, 1f) : 1f;
                    float alphaB =
                            uiAlpha * bucketFade * liftFadeB * clamp(frac * 1.15f, 0f, 1f);
                    mFocusSlotB.setTranslationX((1f - frac) * labelPitch + bucketOffsetX);
                    mFocusSlotB.setTranslationY(cardB.lift.x * f.unit * 0.22f);
                    mFocusSlotB.setAlpha(alphaB);
                    mFocusSlotB.setVisibility(alphaB > 0.01f ? View.VISIBLE : View.INVISIBLE);
                } else {
                    mFocusSlotB.setVisibility(View.GONE);
                }
            }
        }
    }

    private void bindFocusSlot(FocusSlot slot, Card card) {
        Tab tab = mTabModelSelector != null ? mTabModelSelector.getTabById(card.tabId) : null;
        String title = "";
        String domain = "";
        if (tab != null) {
            GURL url = tab.getUrl();
            title = tab.getTitle();
            if (!UrlUtilities.isNtpUrl(url)) {
                domain = url.getHost();
                if (domain.startsWith("www.")) domain = domain.substring(4);
            }
            if (TextUtils.isEmpty(title)) title = domain;
        }
        if (card.incognito) {
            domain = domain.isEmpty() ? "Private" : "Private · " + domain;
        } else if (BonePinStore.isPinnedTabId(card.tabId)) {
            domain = domain.isEmpty() ? "Pinned" : "Pinned · " + domain;
        }
        if (!title.contentEquals(slot.title.getText())) slot.title.setText(title);
        if (!domain.contentEquals(slot.domain.getText())) slot.domain.setText(domain);
        slot.domain.setVisibility(domain.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // ---------------------------------------------------------------------------------------
    // Card input (touches on compositor while switcher shows).

    private final class CardFilter extends EventFilter {
        int mMode = MODE_NONE;
        private boolean mDown;
        private boolean mDecided;
        private boolean mCaught;
        private boolean mCaughtSw;
        private float mX0;
        private float mY0;
        private float mBx;
        private float mBy;
        private float mP0;
        private float mS0;
        private float mL0;
        private float mB0;
        private @Nullable Card mCard;
        private boolean mPastClose;
        private boolean mPinnedBlockNotified;
        private boolean mLongPressFired;
        private int mPointerId = MotionEvent.INVALID_POINTER_ID;
        private @Nullable VelocityTracker mTracker;
        private final float mSlop;
        private final Runnable mLongPressRunnable =
                () -> {
                    if (!mDown || mDecided || !isActive() || mBucket == BUCKET_CLOSED) return;
                    int hit = cardAt(mX0, mY0);
                    if (hit >= 0 && hit < mCards.size()) {
                        mLongPressFired = true;
                        mDecided = true;
                        BoneHaptics.armed(hapticView());
                        showCardLongPressMenu(hit);
                    }
                };

        CardFilter(Context context) {
            super(context, /* autoOffset= */ false);
            mSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        private void cancelLongPress() {
            ThreadUtils.getUiThreadHandler().removeCallbacks(mLongPressRunnable);
        }

        void reset() {
            cancelLongPress();
            if (mMode == MODE_BUCKET) {
                mBucketScrubbing = false;
                mBucketPos.to(mBucket);
            }
            mMode = MODE_NONE;
            mDown = false;
            mCaught = false;
            mCaughtSw = false;
            mCard = null;
            mPastClose = false;
            mPinnedBlockNotified = false;
            mLongPressFired = false;
            mPointerId = MotionEvent.INVALID_POINTER_ID;
            if (mTracker != null) {
                mTracker.recycle();
                mTracker = null;
            }
        }

        @Override
        protected boolean onInterceptTouchEventInternal(MotionEvent e, boolean keyboard) {
            return true;
        }

        @Override
        protected boolean onInterceptHoverEventInternal(MotionEvent e) {
            return true;
        }

        @Override
        protected boolean onHoverEventInternal(MotionEvent e) {
            return true;
        }

        @Override
        protected boolean onTouchEventInternal(MotionEvent e) {
            if (!isActive() || (mBucket == BUCKET_CLOSED && mMode != MODE_BUCKET)) {
                reset();
                return true;
            }
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                down(e);
                return true;
            }
            if (!mDown) return true;
            int index = e.findPointerIndex(mPointerId);
            if (index < 0) return true;
            if (mTracker != null) mTracker.addMovement(e);
            boolean ownUp =
                    action == MotionEvent.ACTION_UP
                            || (action == MotionEvent.ACTION_POINTER_UP
                                    && e.getActionIndex() == index);
            if (action == MotionEvent.ACTION_MOVE) {
                move(e.getX(index), e.getY(index));
            } else if (ownUp || action == MotionEvent.ACTION_CANCEL) {
                up(e.getX(index), e.getY(index), action == MotionEvent.ACTION_CANCEL);
            }
            requestUpdate();
            return true;
        }

        private void down(MotionEvent e) {
            reset();
            mDown = true;
            mDecided = false;
            mPointerId = e.getPointerId(0);
            mX0 = e.getX();
            mY0 = e.getY();
            mTracker = VelocityTracker.obtain();
            mTracker.addMovement(e);
            if (!mPos.atRest()) {
                mCaught = true;
                mPos.set(mPos.x);
            }
            if (!mSw.atRest() && mSw.t < 0.5f) {
                // Only catch a closing zoom (1 -> 0) on touchdown; let an opening entrance (0 -> 1)
                // finish smoothly into the switcher so touching cards mid-entrance never freezes
                // the switcher half-open.
                mCaughtSw = true;
                mSw.set(mSw.x);
            }
            if (!mCards.isEmpty()) {
                ThreadUtils.getUiThreadHandler()
                        .postDelayed(mLongPressRunnable, ViewConfiguration.getLongPressTimeout());
            }
            requestUpdate();
        }

        private void decide(float dx, float dy) {
            mDecided = true;
            boolean horizontal = Math.abs(dx) >= Math.abs(dy) * 0.9f;
            if (horizontal && !mCards.isEmpty()) {
                mMode = MODE_TABS;
                mOpenTabId = Tab.INVALID_TAB_ID;
                mP0 = mPos.x;
                mPos.set(mPos.x);
                if (mCaughtSw || mSw.x < 0.99f) mSw.to(1f);
            } else if (horizontal && mCards.isEmpty()) {
                // Horizontal swipe on an empty bucket slides smoothly between buckets.
                mMode = MODE_BUCKET;
                mBucketScrubbing = true;
                mB0 = mBucketPos.x;
                mBucketPos.set(mBucketPos.x);
                if (mCaughtSw || mSw.x < 0.99f) mSw.to(1f);
            } else if (dy < 0 && !mCards.isEmpty()) {
                // Always lift/close the focused FRONT card — never grab a background card or drop
                // the gesture into MODE_NONE.
                if (mCaughtSw || mSw.x < 0.99f) mSw.to(1f);
                int front = openableNear(frontIndex());
                if (front >= 0 && front < mCards.size() && !mCards.get(front).closing) {
                    mPos.to(front);
                    mMode = MODE_CLOSE;
                    mCard = mCards.get(front);
                    mL0 = mCard.lift.x;
                } else {
                    mMode = MODE_SW;
                    mS0 = mSw.x;
                    mSw.set(mSw.x);
                }
            } else {
                // Dragging DOWN anywhere always zooms the focused FRONT card cleanly back into
                // fullscreen — never changes mPos to a peeking background card mid-drag.
                int front = frontIndex();
                if (front >= 0) mPos.to(front);
                mMode = MODE_SW;
                mS0 = mSw.x;
                mSw.set(mSw.x);
            }
        }

        private void move(float x, float y) {
            if (mLongPressFired) return;
            if (!mDecided) {
                float dx = x - mX0;
                float dy = y - mY0;
                if (Math.hypot(dx, dy) < mSlop * 0.7f) return;
                cancelLongPress();
                decide(dx, dy);
                // Anchor directly to touchdown so movement is 1:1 with zero post-slop jump.
                mBx = mX0;
                mBy = mY0;
            }
            float u = unit();
            switch (mMode) {
                case MODE_TABS:
                    dragTabs(mP0, x - mBx);
                    break;
                case MODE_BUCKET: {
                    float w = Math.max(1f, widthPx());
                    float raw = mB0 - (x - mBx) / w;
                    if (raw < 0f) raw *= 0.25f;
                    else if (raw > 2f) raw = 2f + (raw - 2f) * 0.25f;
                    mBucketPos.set(raw);
                    int nearest =
                            Math.max(BUCKET_NORMAL, Math.min(BUCKET_CLOSED, Math.round(raw)));
                    if (nearest != mBucket) switchBucketLive(nearest);
                    else updateSegmentLabelsAndThumb();
                    break;
                }
                case MODE_SW:
                    mSw.set(clamp(mS0 - (y - mBy) / u / SWITCH_TRAVEL, -0.04f, 1.06f));
                    break;
                case MODE_CLOSE:
                    if (mCard != null) {
                        float l = mL0 + (y - mBy) / u;
                        if (isCardPinned(mCard)) {
                            // Pinned tabs stay in the stack and cannot be swiped closed.
                            float clamped = clamp(l * 0.22f, -38f, 18f);
                            mCard.lift.set(clamped);
                            if (l < -CLOSE_LIFT && !mPinnedBlockNotified) {
                                mPinnedBlockNotified = true;
                                BoneHaptics.disarmed(hapticView());
                                if (mTabModelSelector != null) {
                                    BoneBrowser.showSnackbarFrom(
                                            mTabModelSelector,
                                            "Pinned tab · Long-press to unpin",
                                            null,
                                            null);
                                }
                            }
                        } else {
                            if (l > 0) l *= 0.25f;
                            mCard.lift.set(l);
                            boolean past = l < -CLOSE_LIFT;
                            if (past != mPastClose) {
                                mPastClose = past;
                                if (past) BoneHaptics.armed(hapticView());
                                else BoneHaptics.disarmed(hapticView());
                            }
                        }
                    }
                    break;
                default:
                    break;
            }
        }

        private void up(float x, float y, boolean cancelled) {
            float vx = 0;
            float vy = 0;
            if (mTracker != null) {
                mTracker.computeCurrentVelocity(1000);
                vx = mTracker.getXVelocity(mPointerId);
                vy = mTracker.getYVelocity(mPointerId);
            }
            int mode = mMode;
            Card card = mCard;
            boolean caught = mCaught;
            boolean caughtSw = mCaughtSw;
            boolean longPressed = mLongPressFired;
            reset();
            if (longPressed) {
                if (!mCards.isEmpty()
                        && (caught || Math.abs(mPos.x - Math.round(mPos.x)) > 0.001f)) {
                    mPos.to(Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.x))));
                }
                if (caughtSw || (mSw.t > 0.01f && mSw.t < 0.99f)) {
                    mSw.to(mSw.x > 0.5f ? 1f : 0f);
                }
                return;
            }
            float u = unit();
            if (!mDecided) {
                if (caught || caughtSw || cancelled) {
                    if (!mCards.isEmpty()
                            && (caught || Math.abs(mPos.x - Math.round(mPos.x)) > 0.001f)) {
                        mPos.to(Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.x))));
                    }
                    if (caughtSw || (mSw.t > 0.01f && mSw.t < 0.99f)) {
                        mSw.to(mSw.x > 0.5f ? 1f : 0f);
                    }
                } else if (!mCards.isEmpty()) {
                    int front = frontIndex();
                    int hit = cardAt(x, y);
                    if (hit == front) {
                        // Tapping the focused front card opens it immediately.
                        openCard(front, 0);
                    } else if (hit >= 0) {
                        // Tapping a peeking background card brings it cleanly to the front first.
                        mPos.to(hit);
                        BoneHaptics.tick(hapticView());
                    }
                }
                return;
            }
            switch (mode) {
                case MODE_TABS:
                    releaseTabs(vx, mP0);
                    break;
                case MODE_BUCKET: {
                    mBucketScrubbing = false;
                    float w = Math.max(1f, widthPx());
                    float vBuckets = clamp(-vx / w, -10f, 10f);
                    int target =
                            cancelled
                                    ? mBucket
                                    : Math.max(
                                            BUCKET_NORMAL,
                                            Math.min(
                                                    BUCKET_CLOSED,
                                                    Math.round(
                                                            mBucketPos.x
                                                                    + clamp(
                                                                            vBuckets * 0.18f,
                                                                            -1.1f,
                                                                            1.1f))));
                    switchBucketLive(target);
                    mBucketPos.to(target, cancelled ? 0f : vBuckets);
                    updateSegmentLabelsAndThumb();
                    break;
                }
                case MODE_SW:
                    releaseSw(vy);
                    break;
                case MODE_CLOSE:
                    if (card != null) {
                        float vyU = vy / u;
                        if (!cancelled
                                && !isCardPinned(card)
                                && (card.lift.x < -CLOSE_LIFT || vyU < -700)) {
                            card.closing = true;
                            float viewUnits = (getHeight() * mDpToPx) / u;
                            card.lift.to(-viewUnits, Math.min(vyU, -900));
                        } else {
                            card.lift.to(0, vyU);
                        }
                    }
                    break;
                default:
                    break;
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Sliding-thumb segmented pill with 1:1 horizontal finger scrubbing across Tabs | Private | Closed.

    @SuppressLint("ClickableViewAccessibility")
    private final class SegmentPillView extends LinearLayout {
        private final float mBarSlop;
        private final float mDp;
        private final Paint mThumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mThumbRect = new RectF();
        private float mDownX;
        private float mDownY;
        private int mDragMode = MODE_NONE;
        private float mStartBucketPos;
        private float mStartSw;
        private @Nullable VelocityTracker mTracker;

        SegmentPillView(Context context, float dp) {
            super(context);
            mDp = dp;
            mBarSlop = ViewConfiguration.get(context).getScaledTouchSlop() * 0.65f;
            mThumbPaint.setStyle(Paint.Style.FILL);
            setWillNotDraw(false);
        }

        private float segmentWidth() {
            float innerW = getWidth() - getPaddingLeft() - getPaddingRight();
            return Math.max(1f, innerW / 3f);
        }

        private void resetDrag() {
            if (mDragMode == MODE_BUCKET) {
                mBucketPos.to(mBucket);
            }
            if (mDragMode != MODE_NONE) {
                mBarMode = MODE_NONE;
            }
            mDragMode = MODE_NONE;
            mBucketScrubbing = false;
            if (mTracker != null) {
                mTracker.recycle();
                mTracker = null;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float padL = getPaddingLeft();
            float padT = getPaddingTop();
            float padB = getPaddingBottom();
            float segW = segmentWidth();
            float h = getHeight() - padT - padB;
            if (segW <= 1f || h <= 1f) return;

            float bp = clamp(mBucketPos.x, -0.06f, 2.06f);
            float inset = mBucketScrubbing ? 1.5f * mDp : 0f;
            float left = padL + bp * segW + inset;
            float right = padL + (bp + 1f) * segW - inset;
            float top = padT + inset;
            float bottom = getHeight() - padB - inset;
            float radius = (bottom - top) * 0.5f;

            float privMix = clamp(1f - Math.abs(mBucketPos.x - BUCKET_PRIVATE), 0f, 1f);
            mThumbPaint.setColor(argbLerp(0xFFF4F4F7, 0xFF8B5CF6, privMix));
            mThumbRect.set(left, top, right, bottom);
            canvas.drawRoundRect(mThumbRect, radius, radius, mThumbPaint);
        }

        private void startHorizontalScrub(MotionEvent e) {
            mDragMode = MODE_BUCKET;
            mBarMode = MODE_BUCKET;
            mBucketScrubbing = true;
            mStartBucketPos = mBucketPos.x;
            mBucketPos.set(mBucketPos.x);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            if (mTracker == null) mTracker = VelocityTracker.obtain();
            mTracker.addMovement(e);
            updateScrub(e.getRawX() - mDownX);
            requestUpdate();
        }

        private void startVerticalZoom(MotionEvent e) {
            mDragMode = MODE_SW;
            mBarMode = MODE_SW;
            int f = frontIndex();
            if (f >= 0) mPos.to(f);
            mStartSw = mSw.x;
            mSw.set(mSw.x);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            if (mTracker == null) mTracker = VelocityTracker.obtain();
            mTracker.addMovement(e);
            requestUpdate();
        }

        private void updateScrub(float dx) {
            float segW = segmentWidth();
            float raw = mStartBucketPos + dx / segW;
            if (raw < 0f) {
                raw *= 0.25f;
            } else if (raw > 2f) {
                raw = 2f + (raw - 2f) * 0.25f;
            }
            mBucketPos.set(raw);
            int nearest = Math.max(BUCKET_NORMAL, Math.min(BUCKET_CLOSED, Math.round(raw)));
            if (nearest != mBucket) {
                switchBucketLive(nearest);
            } else {
                updateSegmentLabelsAndThumb();
            }
            invalidate();
            requestUpdate();
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                resetDrag();
                mDownX = e.getRawX();
                mDownY = e.getRawY();
                return false;
            }
            if (a == MotionEvent.ACTION_MOVE && mDragMode == MODE_NONE) {
                float dx = e.getRawX() - mDownX;
                float dy = e.getRawY() - mDownY;
                if (Math.hypot(dx, dy) > mBarSlop) {
                    if (Math.abs(dx) >= Math.abs(dy) * 0.85f) {
                        startHorizontalScrub(e);
                        return true;
                    } else if (dy > 0) {
                        startVerticalZoom(e);
                        return true;
                    }
                }
            }
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                resetDrag();
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                resetDrag();
                mDownX = e.getRawX();
                mDownY = e.getRawY();
                return true;
            }
            if (mTracker != null) mTracker.addMovement(e);
            if (a == MotionEvent.ACTION_MOVE) {
                float dx = e.getRawX() - mDownX;
                float dy = e.getRawY() - mDownY;
                if (mDragMode == MODE_NONE && Math.hypot(dx, dy) > mBarSlop) {
                    if (Math.abs(dx) >= Math.abs(dy) * 0.85f) {
                        startHorizontalScrub(e);
                        return true;
                    } else if (dy > 0) {
                        startVerticalZoom(e);
                        return true;
                    }
                }
                if (mDragMode == MODE_BUCKET) {
                    updateScrub(dx);
                    return true;
                } else if (mDragMode == MODE_SW) {
                    mSw.set(clamp(mStartSw - dy / unit() / SWITCH_TRAVEL, -0.04f, 1.04f));
                    requestUpdate();
                    return true;
                }
                return true;
            }
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                float vx = 0f;
                float vy = 0f;
                if (mTracker != null) {
                    mTracker.computeCurrentVelocity(1000);
                    vx = mTracker.getXVelocity();
                    vy = mTracker.getYVelocity();
                }
                int mode = mDragMode;
                mBarMode = MODE_NONE;
                resetDrag();
                if (mode == MODE_BUCKET) {
                    float segW = segmentWidth();
                    float vBuckets = clamp(vx / segW, -12f, 12f);
                    int target =
                            a == MotionEvent.ACTION_CANCEL
                                    ? mBucket
                                    : Math.max(
                                            BUCKET_NORMAL,
                                            Math.min(
                                                    BUCKET_CLOSED,
                                                    Math.round(
                                                            mBucketPos.x
                                                                    + clamp(
                                                                            vBuckets * 0.14f,
                                                                            -1.1f,
                                                                            1.1f))));
                    switchBucketLive(target);
                    mBucketPos.to(target, a == MotionEvent.ACTION_CANCEL ? 0f : vBuckets);
                    updateSegmentLabelsAndThumb();
                    invalidate();
                    requestUpdate();
                    return true;
                } else if (mode == MODE_SW) {
                    releaseSw(a == MotionEvent.ACTION_CANCEL ? 0f : vy);
                    requestUpdate();
                    return true;
                } else if (a == MotionEvent.ACTION_UP) {
                    // Direct tap on pill padding selects the nearest segment.
                    int tapped =
                            Math.max(
                                    BUCKET_NORMAL,
                                    Math.min(
                                            BUCKET_CLOSED,
                                            (int) ((e.getX() - getPaddingLeft()) / segmentWidth())));
                    selectBucket(tapped);
                    return true;
                }
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            resetDrag();
        }
    }

    // ---------------------------------------------------------------------------------------
    // Crisp vector "+" glyph for switcher detached action circle.

    private static final class SwitcherPlusIcon extends Drawable {
        private final float mDp;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SwitcherPlusIcon(float dp) {
            mDp = dp;
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeWidth(2.3f * dp);
            mPaint.setColor(Color.WHITE);
        }

        void setColor(int color) {
            if (mPaint.getColor() == color) return;
            mPaint.setColor(color);
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            float r = 7.5f * mDp;
            canvas.drawLine(cx - r, cy, cx + r, cy, mPaint);
            canvas.drawLine(cx, cy - r, cx, cy + r, mPaint);
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round(22 * mDp);
        }

        @Override
        public int getIntrinsicHeight() {
            return Math.round(22 * mDp);
        }

        @Override
        public void setAlpha(int alpha) {
            mPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            mPaint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
