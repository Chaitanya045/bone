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
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.chromium.base.CommandLine;
import org.chromium.base.ContextUtils;
import org.chromium.base.ThreadUtils;
import org.chromium.base.supplier.NonNullObservableSupplier;
import org.chromium.base.supplier.ObservableSuppliers;
import org.chromium.base.supplier.SettableNonNullObservableSupplier;
import org.chromium.bone.motion.BoneMotion;
import org.chromium.bone.switcher.BonePinStore;
import org.chromium.bone.switcher.DeckGeometry;
import org.chromium.bone.switcher.DeckGeometry.CardPose;
import org.chromium.bone.switcher.DeckGeometry.DockMotionResult;
import org.chromium.bone.switcher.DeckGeometry.DomainSlideResult;
import org.chromium.bone.switcher.DeckGeometry.FrameMetrics;
import org.chromium.bone.ui.BoneFormatters;
import org.chromium.bone.ui.BoneIconDrawable;
import org.chromium.bone.ui.BoneIconDrawable.Glyph;
import org.chromium.bone.ui.BoneMenu;
import org.chromium.bone.ui.BoneTheme;
import org.chromium.bone.ui.BoneUiKit;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.R;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.flags.ChromeSwitches;
import org.chromium.chrome.browser.browser_controls.BrowserControlsStateProvider;
import org.chromium.chrome.browser.browser_controls.BrowserControlsStateProvider.ControlsPosition;
import org.chromium.chrome.browser.compositor.layouts.Layout;
import org.chromium.chrome.browser.compositor.layouts.LayoutManagerHost;
import org.chromium.chrome.browser.compositor.layouts.LayoutManagerImpl;
import org.chromium.chrome.browser.compositor.layouts.LayoutRenderHost;
import org.chromium.chrome.browser.compositor.layouts.components.LayoutTab;
import org.chromium.chrome.browser.layouts.EventFilter;
import org.chromium.chrome.browser.layouts.LayoutType;
import org.chromium.chrome.browser.layouts.scene_layer.SceneLayer;
import org.chromium.chrome.browser.recent_tabs.RecentlyClosedBridge;
import org.chromium.chrome.browser.recent_tabs.RecentlyClosedEntry;
import org.chromium.chrome.browser.recent_tabs.RecentlyClosedTab;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.share.ShareDelegate;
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
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.IntSupplier;

/** Horizontal overlapping-stack tab switcher with 3-bucket bar ({@code Tabs | Private | Closed}). */
@NullMarked
public class BoneSwitcherLayout extends Layout {
    interface ProgressListener {
        void onProgress(float sw, @Nullable DomainSlideResult slide, @Nullable DockMotionResult dock);
    }

    static final int BACKGROUND = 0xFF0B0B0D;
    private static final float SWITCH_TRAVEL = 300f, DECK_DRAG_PITCH = 245f, CLOSE_LIFT = 145f;
    private static final float LONG_CLOSE_DEADZONE = 56f, LONG_CLOSE_TOP_FRAC = 0.56f;
    private static final int BUCKET_NORMAL = 0, BUCKET_PRIVATE = 1, BUCKET_CLOSED = 2;
    private static final int MODE_NONE = 0, MODE_TABS = 1, MODE_SW = 2, MODE_CLOSE = 3;

    private static final WeakHashMap<LayoutManagerImpl, ProgressListener> sProgressListeners = new WeakHashMap<>();
    private static final WeakHashMap<LayoutManagerImpl, WeakReference<BoneSwitcherLayout>> sByManager = new WeakHashMap<>();

    private final LayoutManagerHost mHost;
    private final LayoutManagerImpl mManager;
    private final CardFilter mFilter;
    private final SettableNonNullObservableSupplier<Boolean> mBackPress = ObservableSuppliers.createNonNull(false);
    private final NonNullObservableSupplier<Boolean> mUpstreamBackPress;
    private final SettableNonNullObservableSupplier<Boolean> mMergedBackPress = ObservableSuppliers.createNonNull(false);

    private @Nullable BoneSwitcherSceneLayer mSceneLayer;
    private @Nullable TabModelSelectorTabModelObserver mModelObserver;
    private @Nullable RecentlyClosedBridge mClosedBridge;
    private final List<RecentlyClosedTab> mClosedTabs = new ArrayList<>();

    private final BoneMotion.Spring mSw = new BoneMotion.Spring(0f, 0.001f);
    private final BoneMotion.Spring mPos = new BoneMotion.Spring(0f, 0.001f);
    private final BoneMotion.Spring mBucketPos = new BoneMotion.Spring(0f, 0.002f);
    private final BoneMotion.Spring mBarFollowX = new BoneMotion.Spring(0f, 0.5f);

    private int mBucket = BUCKET_NORMAL, mCardBucket = BUCKET_NORMAL;
    private final List<Card> mCards = new ArrayList<>();
    private boolean mBucketScrubbing, mNeedsSync, mClosingTab, mEmptyStateAsked, mInShow, mClosedDirty = true;
    private int mThumbnailSlots = 2, mLiveTabId = Tab.INVALID_TAB_ID, mOpenTabId = Tab.INVALID_TAB_ID;
    private @Nullable List<Integer> mSentVisibleIds;
    private int mSentPrimaryId = Tab.INVALID_TAB_ID;

    // Bar swipe state (from page into switcher).
    private int mBarMode = MODE_NONE;
    private boolean mPillDragging, mEntryPending, mBarFromPage, mBarCloseLocked, mBarLongCloseArmed, mDirectCloseReturnToPage;
    private @Nullable Card mBarLongCloseCard;
    private float mBarP0, mBarS0, mBarLastTx, mBarFlingVx = Float.NaN, mBarFlingVy = Float.NaN;
    private final BoneMotion.Vel mBarVelX = new BoneMotion.Vel(90L), mBarVelY = new BoneMotion.Vel(90L);
    private long mBarLastSampleMs, mLastUpdateNs;

    // Overlay views.
    private @Nullable ViewGroup mContainer;
    private @Nullable FrameLayout mOverlay;
    private float mOverlayWidth, mViewportTop;
    private final int[] mLoc = new int[2];
    private @Nullable TextView mEmptyHint, mFocusTitle, mFocusDomain, mSegNormal, mSegPrivate, mSegClosed;
    private @Nullable LinearLayout mFocusBox, mClosedList, mBottomStack;
    private @Nullable ScrollView mClosedScroll;
    private @Nullable SegmentPillView mSegPill;
    private @Nullable GradientDrawable mPlusBg;
    private @Nullable BoneIconDrawable mPlusIcon;
    private @Nullable BoneMenu mContextMenu;
    private final Runnable mPinsListener = () -> ThreadUtils.postOnUiThread(this::scheduleSync);
    private final Runnable mToastListener = () -> ThreadUtils.postOnUiThread(this::requestUpdate);

    private static final class Card {
        final int tabId;
        final boolean incognito;
        final BoneMotion.Spring shift = new BoneMotion.Spring(0f, 0.001f);
        final BoneMotion.Spring lift = new BoneMotion.Spring(0f, 0.3f);
        boolean closing;
        @Nullable LayoutTab layoutTab;

        Card(int id, boolean inc) { tabId = id; incognito = inc; }
    }

    static void setProgressListener(LayoutManagerImpl m, @Nullable ProgressListener l) {
        if (l == null) sProgressListeners.remove(m);
        else sProgressListeners.put(m, l);
    }

    private static @Nullable BoneSwitcherLayout activeLayout(LayoutManagerImpl m) {
        WeakReference<BoneSwitcherLayout> r = sByManager.get(m);
        BoneSwitcherLayout l = r != null ? r.get() : null;
        return l != null && l.isActive() ? l : null;
    }

    static void closeToCenteredCard(LayoutManagerImpl m) {
        BoneSwitcherLayout l = activeLayout(m);
        if (l == null) m.showLayout(LayoutType.BROWSING, true);
        else if (!l.isStartingToHide()) l.backToCurrentTab();
    }

    public static void exitImmediatelyForSearch(LayoutManagerImpl m) {
        BoneSwitcherLayout l = activeLayout(m);
        if (l != null) {
            l.mOpenTabId = Tab.INVALID_TAB_ID;
            l.mSw.set(0f);
            l.mPos.set(l.mPos.pos());
            l.mBarFollowX.set(0f);
            l.mPillDragging = false;
        }
        m.showLayout(LayoutType.BROWSING, false);
    }

    private void notifyProgress(float sw) {
        ProgressListener l = sProgressListeners.get(mManager);
        if (l == null) return;
        if (!isActive()) {
            l.onProgress(0f, null, null);
            return;
        }
        float c = BoneMotion.clamp01(sw);
        DomainSlideResult slide = (mBucket == BUCKET_CLOSED || mCards.isEmpty()) ? null
                : DeckGeometry.computeDomainSlide(tabIds(), mPos.pos(), mOpenTabId, mBarMode == MODE_NONE);
        DockMotionResult dock = null;
        if (c > 0.001f) {
            float fl = 0f; boolean fc = false;
            if (!mCards.isEmpty() && mBucket != BUCKET_CLOSED) {
                Card f = mCards.get(frontIndex());
                fl = f.lift.pos(); fc = f.closing;
            }
            dock = DeckGeometry.computeDockMotion(frame(), fl, fc, mBarFollowX.pos());
        }
        l.onProgress(c, slide, dock);
    }

    public static @Nullable BoneSwitcherLayout create(
            LayoutManagerHost host, LayoutManagerImpl manager, NonNullObservableSupplier<Boolean> upBack) {
        Context ctx = host.getContext();
        return DeviceFormFactor.isNonMultiDisplayContextOnTablet(ctx) ? null
                : new BoneSwitcherLayout(ctx, host, manager, host.getLayoutRenderHost(), upBack);
    }

    private BoneSwitcherLayout(
            Context ctx, LayoutManagerHost host, LayoutManagerImpl mgr, LayoutRenderHost rh,
            NonNullObservableSupplier<Boolean> upBack) {
        super(ctx, mgr, rh);
        mHost = host;
        mManager = mgr;
        sByManager.put(mgr, new WeakReference<>(this));
        mFilter = new CardFilter(ctx);
        mUpstreamBackPress = upBack;
        Runnable merge = () -> mMergedBackPress.set(Boolean.TRUE.equals(mUpstreamBackPress.get()) || mBackPress.get());
        mUpstreamBackPress.addSyncObserver(v -> merge.run());
        mBackPress.addSyncObserver(v -> merge.run());
    }

    public void init(TabModelSelector sel, TabContentManager content) {
        setTabModelSelector(sel);
        setTabContentManager(content);
        if (mSceneLayer == null) mSceneLayer = new BoneSwitcherSceneLayer(content);
        String slots = CommandLine.getInstance().getSwitchValue(ChromeSwitches.THUMBNAILS);
        mThumbnailSlots = slots != null ? Integer.parseInt(slots)
                : getContext().getResources().getInteger(R.integer.default_thumbnail_cache_size);
    }

    // -------------------------------------------------------------------------
    // Hooks from LayoutManagerChrome

    public boolean interceptShowLayout(@LayoutType int type, boolean animate) {
        if (type != LayoutType.HUB) return false;
        if (isActive()) {
            if (!mClosingTab && !isStartingToHide()) backToCurrentTab();
            return true;
        }
        if (!hasRealTabs()) { openEmptyStateOnce(); return true; }
        mManager.showLayout(LayoutType.BONE_SWITCHER, animate);
        return true;
    }

    public NonNullObservableSupplier<Boolean> getHandleBackPressChangedSupplier() { return mMergedBackPress; }

    public @BackPressResult int handleBackPress(IntSupplier upstream) {
        if (Boolean.TRUE.equals(mUpstreamBackPress.get()) || !mBackPress.get()) return upstream.getAsInt();
        backToCurrentTab();
        return BackPressResult.SUCCESS;
    }

    public static SwipeHandler wrapSwipeHandler(@Nullable BoneSwitcherLayout sw, SwipeHandler up) {
        if (sw == null) return up;
        return new SwipeHandler() {
            private boolean mOwned;
            private boolean owns(@ScrollDirection int dir, MotionEvent e) {
                return sw.isActive() ? !sw.isStartingToHide()
                        : dir == ScrollDirection.UP && sw.barAtBottom() && sw.hasRealTabs() && up.isSwipeEnabled(dir, e);
            }
            @Override public boolean isSwipeEnabled(@ScrollDirection int dir, MotionEvent e) {
                if (sw.isActive()) return !sw.isStartingToHide();
                return !(dir == ScrollDirection.UP && sw.barAtBottom() && !sw.hasRealTabs()) && up.isSwipeEnabled(dir, e);
            }
            @Override public void onSwipeStarted(@ScrollDirection int dir, MotionEvent e) {
                mOwned = owns(dir, e);
                if (mOwned) sw.barStart(dir, e); else up.onSwipeStarted(dir, e);
            }
            @Override public void onSwipeUpdated(MotionEvent e, float tx, float ty, float dx, float dy) {
                if (mOwned) sw.barMove(e, tx, ty); else up.onSwipeUpdated(e, tx, ty, dx, dy);
            }
            @Override public void onFling(@ScrollDirection int dir, MotionEvent e, float tx, float ty, float vx, float vy) {
                if (mOwned) { sw.mBarFlingVx = vx; sw.mBarFlingVy = vy; }
                else up.onFling(dir, e, tx, ty, vx, vy);
            }
            @Override public void onSwipeFinished() {
                if (mOwned) { mOwned = false; sw.barEnd(); } else up.onSwipeFinished();
            }
        };
    }

    private boolean barAtBottom() {
        return mHost.getBrowserControlsManager().getControlsPosition() == ControlsPosition.BOTTOM;
    }

    private int countReal(boolean inc) {
        return mTabModelSelector == null ? 0 : BoneBrowser.countRealTabs(mTabModelSelector.getModel(inc));
    }

    private boolean hasRealTabs() { return countReal(false) > 0 || countReal(true) > 0; }

    // -------------------------------------------------------------------------
    // Lifecycle

    @Override
    public void show(long time, boolean animate) {
        super.show(time, animate);
        boolean entry = mEntryPending;
        mEntryPending = mNeedsSync = mEmptyStateAsked = mBucketScrubbing = false;
        mOpenTabId = Tab.INVALID_TAB_ID;
        mSentVisibleIds = null;
        mLastUpdateNs = 0;
        mClosedDirty = true;
        mBarFollowX.set(0f);
        mBarLastTx = 0f;

        TabModelSelector sel = mTabModelSelector;
        if (sel != null) {
            BonePinStore.reconcileWithModels(sel);
            mBucket = sel.isIncognitoSelected() ? BUCKET_PRIVATE : BUCKET_NORMAL;
        } else {
            mBucket = BUCKET_NORMAL;
        }
        mCardBucket = mBucket;
        mBucketPos.set(mBucket);

        mInShow = true;
        try { syncCards(); } finally { mInShow = false; }

        if (mCards.isEmpty() && !hasRealTabs()) {
            mSw.set(0f);
            ThreadUtils.postOnUiThread(() -> {
                if (isActive() && !isStartingToHide() && mCards.isEmpty() && !hasRealTabs()) openEmptyStateOnce();
            });
            return;
        }

        mLiveTabId = sel != null ? sel.getCurrentTabId() : Tab.INVALID_TAB_ID;
        int cur = indexOfTab(mLiveTabId);
        mPos.set(cur >= 0 ? cur : Math.max(0, mCards.size() - 1));
        if (entry) mBarP0 = mPos.pos();
        for (Card c : mCards) { c.shift.set(0f); c.lift.set(0f); c.closing = false; c.layoutTab = null; }

        if (!entry) { if (animate) { mSw.set(0f); mSw.to(1f); } else mSw.set(1f); }

        Tab tab = sel != null ? sel.getCurrentTab() : null;
        if (tab != null && tab.isNativePage() && mTabContentManager != null) mTabContentManager.cacheTabThumbnail(tab, false);

        BonePinStore.addListener(mPinsListener);
        BoneToast.addVisibilityListener(mToastListener);
        if (sel != null && mModelObserver == null) {
            mModelObserver = new TabModelSelectorTabModelObserver(sel) {
                @Override public void didAddTab(Tab t, int type, int st, boolean s) { scheduleSync(); }
                @Override public void didMoveTab(Tab t, int n, int c) { scheduleSync(); }
                @Override public void tabClosureUndone(Tab t) { mClosedDirty = true; scheduleSync(); }
                @Override public void onTabClosePending(List<Tab> t, boolean a, int s) { mClosedDirty = true; scheduleSync(); }
                @Override public void onFinishingTabClosure(Tab t, @TabClosingSource int s) { mClosedDirty = true; scheduleSync(); }
                @Override public void tabRemoved(Tab t) { mClosedDirty = true; scheduleSync(); }
            };
        }
        mBackPress.set(true);
        requestUpdate();
    }

    private void ensureClosedBridge() {
        if (mClosedBridge != null || mTabModelSelector == null || !mTabModelSelector.isTabStateInitialized()) return;
        Profile p = mTabModelSelector.getModel(false).getProfile();
        if (p == null) return;
        mClosedBridge = new RecentlyClosedBridge(p, mTabModelSelector);
        mClosedBridge.setEntriesUpdatedRunnable(() -> { mClosedDirty = true; refreshClosedTabs(); requestUpdate(); });
    }

    private void refreshClosedTabs() {
        ensureClosedBridge();
        mClosedTabs.clear();
        if (mClosedBridge != null) {
            List<RecentlyClosedEntry> entries = mClosedBridge.getRecentlyClosedEntries(25);
            if (entries != null) {
                for (RecentlyClosedEntry e : entries) {
                    if (e instanceof RecentlyClosedTab rt && rt.getUrl().isValid()) mClosedTabs.add(rt);
                }
            }
        }
        mClosedDirty = false;
        rebuildClosedListUi();
    }

    @Override public void startHiding() {
        super.startHiding();
        mBackPress.set(false);
        mFilter.reset();
        mBarMode = MODE_NONE;
        mBarFromPage = mBucketScrubbing = false;
        if (mCards.isEmpty() || mBucket == BUCKET_CLOSED
                || (mSw.atRest() && mSw.pos() <= 0.005f && mPos.atRest() && mBarFollowX.atRest())) {
            mSw.set(0f);
            notifyProgress(0f);
            doneHiding();
            return;
        }
        mSw.to(0f);
        requestUpdate();
    }

    @Override public void doneHiding() { teardown(); super.doneHiding(); }
    @Override protected void setIsActive(boolean active) { super.setIsActive(active); if (!active) teardown(); }

    private void teardown() {
        notifyProgress(0f);
        for (Card c : new ArrayList<>(mCards)) if (c.closing) { mCards.remove(c); closeTab(c, isOnlyOpenTab(c.tabId)); }
        cleanUp();
    }

    private boolean isOnlyOpenTab(int id) {
        if (mTabModelSelector == null) return false;
        for (TabModel m : mTabModelSelector.getModels()) {
            for (int i = 0; i < m.getCount(); i++) {
                Tab t = m.getTabAt(i);
                if (t != null && !t.isClosing() && t.getId() != id) return false;
            }
        }
        return true;
    }

    private void openEmptyStateOnce() {
        TabModelSelector sel = mTabModelSelector;
        if (mEmptyStateAsked || sel == null || !sel.isTabStateInitialized()) return;
        mEmptyStateAsked = true;
        TabModel reg = sel.getModel(false);
        for (int i = 0; i < reg.getCount(); i++) {
            Tab t = reg.getTabAt(i);
            if (t != null && !t.isClosing() && BoneBrowser.isEmptyState(t)) {
                TabModelUtils.selectTabById(sel, t.getId(), TabSelectionType.FROM_USER);
                if (isActive()) mManager.showLayout(LayoutType.BROWSING, false);
                BoneBrowser.openSearchFrom(sel, false);
                return;
            }
        }
        BoneBrowser.openEmptyState(sel);
        if (isActive()) mManager.showLayout(LayoutType.BROWSING, false);
    }

    private void cleanUp() {
        mOpenTabId = Tab.INVALID_TAB_ID;
        mEntryPending = mBarFromPage = mBarCloseLocked = mBarLongCloseArmed = mDirectCloseReturnToPage = mBucketScrubbing = false;
        mBarLongCloseCard = null;
        mBackPress.set(false);
        mBarMode = MODE_NONE;
        mBarFollowX.set(0f);
        mBarLastTx = 0f;
        if (mContextMenu != null) { mContextMenu.dismiss(); mContextMenu = null; }
        mFilter.reset();
        BonePinStore.removeListener(mPinsListener);
        BoneToast.removeVisibilityListener(mToastListener);
        if (mClosedBridge != null) { mClosedBridge.destroy(); mClosedBridge = null; }
        mClosedTabs.clear();
        if (mModelObserver != null) { mModelObserver.destroy(); mModelObserver = null; }
        hideViews();
        mLayoutTabs = null;
    }

    @Override public void attachViews(ViewGroup c) { mContainer = c; }
    @Override public void detachViews() { hideViews(); }
    @Override public @ViewportMode int getViewportMode() { return ViewportMode.ALWAYS_FULLSCREEN; }
    @Override public boolean forceShowBrowserControlsAndroidView() { return true; }
    @Override protected @Nullable EventFilter getEventFilter() { return mFilter; }
    @Override protected @Nullable SceneLayer getSceneLayer() { return mSceneLayer; }
    @Override public int getLayoutType() { return LayoutType.BONE_SWITCHER; }

    private void hideViews() {
        mContainer = null;
        if (mOverlay != null && mOverlay.getParent() instanceof ViewGroup p) p.removeView(mOverlay);
    }

    @Override public boolean onBackPressed() {
        if (!isActive() || isStartingToHide()) return false;
        backToCurrentTab();
        return true;
    }

    @Override public boolean isRunningAnimations() {
        if (mBarMode != MODE_NONE || mPillDragging || mFilter.mMode != MODE_NONE || mBucketScrubbing) return true;
        if (!mSw.atRest() || !mPos.atRest() || !mBucketPos.atRest() || !mBarFollowX.atRest()) return true;
        for (Card c : mCards) if (!c.shift.atRest() || !c.lift.atRest()) return true;
        return false;
    }

    @Override public void destroy() {
        sByManager.remove(mManager);
        cleanUp();
        if (mSceneLayer != null) { mSceneLayer.destroy(); mSceneLayer = null; }
        super.destroy();
    }

    // -------------------------------------------------------------------------
    // Buckets & Cards

    private void scheduleSync() { mNeedsSync = true; requestUpdate(); }

    private void selectBucket(int b) {
        mBucketPos.to(b);
        switchBucketLive(b);
        requestUpdate();
    }

    private void switchBucketLive(int b) {
        if (b == mBucket) return;
        for (Card c : new ArrayList<>(mCards)) if (c.closing) { mCards.remove(c); closeTab(c, isOnlyOpenTab(c.tabId)); }
        mBucket = b;
        mOpenTabId = Tab.INVALID_TAB_ID;
        if (hapticView() != null) BoneUiKit.hapticTick(hapticView());

        if (b == BUCKET_NORMAL || b == BUCKET_PRIVATE) {
            if (b != mCardBucket) {
                mCardBucket = b;
                syncCards();
                mPos.set(Math.max(0, mCards.size() - 1));
            }
        } else {
            if (mTabModelSelector != null && mTabModelSelector.isTabStateInitialized()) {
                mTabModelSelector.getModel(false).commitAllTabClosures();
            }
            refreshClosedTabs();
        }
        updateSegmentLabelsAndThumb();
        requestUpdate();
    }

    private void syncCards() {
        if (mTabModelSelector == null) return;
        int anchorIdx = Math.round(mPos.pos());
        int anchorId = anchorIdx >= 0 && anchorIdx < mCards.size() ? mCards.get(anchorIdx).tabId : Tab.INVALID_TAB_ID;
        Map<Integer, Card> old = new HashMap<>();
        for (Card c : mCards) old.put(c.tabId, c);
        mCards.clear();

        if (mCardBucket == BUCKET_NORMAL || mCardBucket == BUCKET_PRIVATE) {
            boolean inc = mCardBucket == BUCKET_PRIVATE;
            TabModel m = mTabModelSelector.getModel(inc);
            for (int i = 0; i < m.getCount(); i++) {
                Tab t = m.getTabAt(i);
                if (t == null || t.isClosing() || BoneBrowser.isEmptyState(t)) continue;
                Card ex = old.get(t.getId());
                mCards.add(ex != null ? ex : new Card(t.getId(), inc));
            }
        }
        if (mBucket == BUCKET_NORMAL && mCardBucket == BUCKET_NORMAL && mCards.isEmpty()
                && !hasRealTabs() && isActive() && !mClosingTab && !mInShow) {
            openEmptyStateOnce();
        }
        int newAnchor = indexOfTab(anchorId);
        if (newAnchor >= 0 && newAnchor != anchorIdx) mPos.shift(newAnchor - anchorIdx);
        if (!mCards.isEmpty()) {
            int open = indexOfTab(mOpenTabId);
            if (open >= 0) mPos.to(open);
            else if (mPos.target() > mCards.size() - 1 || mPos.target() < 0) {
                mPos.to(Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.target()))));
            }
        }
    }

    private int frontIndex() {
        return mCards.isEmpty() ? -1 : Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.pos())));
    }

    private int indexOfTab(int id) {
        for (int i = 0; i < mCards.size(); i++) if (mCards.get(i).tabId == id) return i;
        return -1;
    }

    private int[] tabIds() {
        int[] ids = new int[mCards.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = mCards.get(i).tabId;
        return ids;
    }

    private boolean isCardPinned(Card c) { return !c.incognito && BonePinStore.isPinnedTabId(c.tabId); }

    // -------------------------------------------------------------------------
    // Actions

    private void openCard(int idx, float sv) {
        if (mCards.isEmpty() || mBucket == BUCKET_CLOSED) { backToCurrentTab(); return; }
        idx = openableNear(Math.max(0, Math.min(mCards.size() - 1, idx)));
        if ((idx == 0 && mPos.vel() < 0f) || (idx == mCards.size() - 1 && mPos.vel() > 0f)) mPos.to(idx, 0f);
        else mPos.to(idx);
        if (mSw.pos() <= 0.005f && sv <= 0f) mSw.set(0f); else mSw.to(0f, sv);
        mOpenTabId = mCards.get(idx).tabId;
        requestUpdate();
    }

    private int openableNear(int idx) {
        for (int d = 0; d < mCards.size(); d++) {
            for (int j : new int[] {idx - d, idx + d}) {
                if (j >= 0 && j < mCards.size() && !mCards.get(j).closing) return j;
            }
        }
        return idx;
    }

    private void backToCurrentTab() {
        Tab cur = mTabModelSelector != null ? mTabModelSelector.getCurrentTab() : null;
        if (cur != null && !cur.isClosing() && !BoneBrowser.isEmptyState(cur)) {
            int idx = indexOfTab(cur.getId());
            if (idx >= 0 && mBucket != BUCKET_CLOSED) { openCard(idx, 0f); return; }
            mSw.set(0f);
            mManager.showLayout(LayoutType.BROWSING, false);
            return;
        }
        if (!mCards.isEmpty() && mBucket != BUCKET_CLOSED) openCard(Math.round(mPos.target()), 0f);
        else openEmptyStateOnce();
    }

    private void finishToPage() {
        for (Card c : new ArrayList<>(mCards)) if (c.closing) removeCard(c);
        if (mCards.isEmpty()) {
            Tab cur = mTabModelSelector != null ? mTabModelSelector.getCurrentTab() : null;
            if (cur != null && !cur.isClosing() && !BoneBrowser.isEmptyState(cur)) mManager.showLayout(LayoutType.BROWSING, false);
            else openEmptyStateOnce();
            return;
        }
        int open = indexOfTab(mOpenTabId);
        int idx = open >= 0 ? open : Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.pos())));
        Tab tab = mTabModelSelector != null ? mTabModelSelector.getTabById(mCards.get(idx).tabId) : null;
        if (tab != null && mTabModelSelector != null && tab.getId() != mTabModelSelector.getCurrentTabId()) {
            TabModelUtils.selectTabById(mTabModelSelector, tab.getId(), TabSelectionType.FROM_USER);
        }
        mManager.showLayout(LayoutType.BROWSING, false);
    }

    private void removeCard(Card card) {
        int i = mCards.indexOf(card);
        if (i < 0) return;
        int c = Math.round(mPos.pos());
        mCards.remove(i);
        boolean keepOpen = mBucket != BUCKET_NORMAL || !isOnlyOpenTab(card.tabId);
        if (mCards.isEmpty() && !keepOpen) { closeTab(card, true); return; }
        if (!mCards.isEmpty()) {
            if (i < c) {
                mPos.shift(-1f);
                for (int j = 0; j < i; j++) {
                    mCards.get(j).shift.shift(-1f);
                    mCards.get(j).shift.to(0f);
                }
            } else {
                for (int j = i; j < mCards.size(); j++) {
                    mCards.get(j).shift.shift(1f);
                    mCards.get(j).shift.to(0f);
                }
            }
            int open = indexOfTab(mOpenTabId);
            mPos.to(open >= 0 ? open : Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.pos()))));
        } else {
            mPos.set(0f);
        }
        boolean returnToPage = mDirectCloseReturnToPage;
        mDirectCloseReturnToPage = false;
        closeTab(card, isOnlyOpenTab(card.tabId) && !keepOpen);
        mClosedDirty = true;
        if (returnToPage && isActive() && !isStartingToHide() && !mCards.isEmpty()) {
            openCard(Math.round(mPos.target()), 0f);
        }
    }

    private void closeTab(Card card, boolean emptyState) {
        TabModelSelector sel = mTabModelSelector;
        Tab tab = sel != null ? sel.getTabById(card.tabId) : null;
        if (sel == null || tab == null || isCardPinned(card)) return;
        boolean allowUndo = !emptyState || !BoneBrowser.isEmptyState(tab);
        if (emptyState) { mEmptyStateAsked = true; BoneBrowser.openEmptyState(sel); }
        mClosingTab = true;
        try {
            sel.getModel(card.incognito).getTabRemover()
                    .closeTabs(TabClosureParams.closeTab(tab).allowUndo(allowUndo).build(), false);
        } finally {
            mClosingTab = false;
        }
        if (emptyState && isActive() && !isStartingToHide()) mManager.showLayout(LayoutType.BROWSING, false);
    }

    // -------------------------------------------------------------------------
    // Geometry & bar swipe

    private float widthPx() { return getWidth() * mDpToPx; }
    private float unit() { return DeckGeometry.computeUnit(widthPx(), getHeight() * mDpToPx); }
    private float dragPitch() { return DECK_DRAG_PITCH * unit(); }

    private FrameMetrics frame() {
        BrowserControlsStateProvider ctrl = mHost.getBrowserControlsManager();
        float bar = ctrl.getControlsPosition() == ControlsPosition.BOTTOM ? ctrl.getBottomControlsHeight() : 0f;
        int bot = mOverlay != null ? BoneBar.dockInsets(mOverlay).totalBottom() : Math.round(16 * mDpToPx);
        return DeckGeometry.computeFrame(widthPx(), getHeight() * mDpToPx, ctrl.getContentOffset(), bar,
                BoneBar.PILL_DP * mDpToPx + bot + 14f * mDpToPx, mSw.pos());
    }

    private int cardAt(float x, float y) {
        int n = mCards.size();
        if (n == 0) return -1;
        FrameMetrics f = frame();
        float[] shifts = new float[n], lifts = new float[n];
        for (int i = 0; i < n; i++) { shifts[i] = mCards.get(i).shift.pos(); lifts[i] = mCards.get(i).lift.pos(); }
        return DeckGeometry.hitTestCard(f, n, shifts, lifts, mPos.pos(),
                (mCardBucket - mBucketPos.pos()) * f.width() + mBarFollowX.pos(), x, y, frontIndex());
    }

    private void barStart(@ScrollDirection int dir, MotionEvent e) {
        mBarVelX.reset(); mBarVelY.reset();
        mBarFlingVx = mBarFlingVy = Float.NaN;
        addBarSample(e);
        if (!isActive()) {
            if (!hasRealTabs()) return;
            if (mTabModelSelector != null) {
                BoneThumbnails.capture(mTabContentManager, mTabModelSelector.getCurrentTab());
            }
            mBarMode = MODE_SW;
            mBarFromPage = mEntryPending = true;
            mBarCloseLocked = mBarLongCloseArmed = mDirectCloseReturnToPage = false;
            mBarLongCloseCard = null;
            mSw.set(0f); mBarS0 = mBarLastTx = 0f; mBarFollowX.set(0f);
            mManager.showLayout(LayoutType.BONE_SWITCHER, false);
            mBarP0 = mPos.pos();
            return;
        }
        mBarFromPage = mBarCloseLocked = mBarLongCloseArmed = false;
        mBarLongCloseCard = null;
        if ((dir == ScrollDirection.LEFT || dir == ScrollDirection.RIGHT) && mBucket != BUCKET_CLOSED) {
            mBarMode = MODE_TABS; mOpenTabId = Tab.INVALID_TAB_ID;
            mBarP0 = mPos.pos(); mPos.set(mBarP0);
        } else {
            if (!mPos.atRest()) mPos.to(Math.round(mPos.pos()));
            mBarMode = MODE_SW; mBarS0 = mSw.pos(); mSw.set(mBarS0);
        }
        requestUpdate();
    }

    private void barMove(MotionEvent e, float tx, float ty) {
        addBarSample(e);
        if (mBarMode == MODE_TABS) {
            dragTabs(mBarP0, tx);
        } else if (mBarMode == MODE_SW) {
            float travel = -ty / unit();
            mSw.set(BoneMotion.clamp(mBarS0 + travel / SWITCH_TRAVEL, -0.06f, 1.04f));
            if (mBarFromPage) {
                mBarLastTx = tx;
                float excess = travel - (SWITCH_TRAVEL + LONG_CLOSE_DEADZONE);
                Card live = null;
                boolean canClose = false;
                int liveIdx = indexOfTab(mLiveTabId);
                if (!mCards.isEmpty() && liveIdx >= 0) {
                    live = mBarLongCloseCard != null && mCards.contains(mBarLongCloseCard)
                            ? mBarLongCloseCard : (mBarLongCloseCard = mCards.get(liveIdx));
                    canClose = !isCardPinned(live);
                }
                if (!mBarCloseLocked && canClose && excess > 0f
                        && Math.abs(tx) < 56f * mDpToPx && Math.abs(mPos.pos() - mBarP0) < 0.35f) {
                    mBarCloseLocked = true;
                    mPos.to(Math.round(mBarP0));
                } else if (mBarCloseLocked && excess <= -0.10f) {
                    mBarCloseLocked = false;
                    if (live != null && (live.lift.pos() != 0f || live.lift.target() != 0f)) live.lift.to(0f);
                    if (mBarLongCloseArmed) {
                        mBarLongCloseArmed = false;
                        if (hapticView() != null) BoneUiKit.hapticDisarmed(hapticView());
                    }
                }
                if (mBarCloseLocked && canClose && live != null) {
                    mPos.to(Math.round(mBarP0));
                    mBarFollowX.set(BoneMotion.clamp(tx * 0.08f, -24f * mDpToPx, 24f * mDpToPx));
                    float lift = Math.min(0f, -excess * 0.9f);
                    live.lift.set(lift);
                    float sh = getHeight() * mDpToPx;
                    boolean armed = -lift >= CLOSE_LIFT && sh > 0f && e.getRawY() <= sh * LONG_CLOSE_TOP_FRAC;
                    if (hapticView() != null) mBarLongCloseArmed = BoneUiKit.setHapticArmed(hapticView(), armed, mBarLongCloseArmed);
                    else mBarLongCloseArmed = armed;
                } else {
                    float dz = (mSw.pos() < 0.35f ? 6f : 16f) * mDpToPx;
                    float effTx = Math.abs(tx) <= dz ? 0f : (tx > 0f ? tx - dz : tx + dz);
                    if (!mCards.isEmpty()) dragTabs(mBarP0, effTx);
                    float follow = 0.18f * (1f - 0.55f * BoneMotion.clamp01(mSw.pos()));
                    mBarFollowX.set(BoneMotion.clamp(effTx * follow, -84f * mDpToPx, 84f * mDpToPx));
                    if (live != null && (live.lift.pos() != 0f || live.lift.target() != 0f)) live.lift.to(0f);
                    if (mBarLongCloseArmed) {
                        mBarLongCloseArmed = false;
                        if (hapticView() != null) BoneUiKit.hapticDisarmed(hapticView());
                    }
                }
            }
        }
        requestUpdate();
    }

    private void barEnd() {
        boolean fresh = mBarLastSampleMs != 0L && SystemClock.uptimeMillis() - mBarLastSampleMs <= 80L;
        float vx = !Float.isNaN(mBarFlingVx) ? mBarFlingVx : (fresh ? mBarVelX.velocity() : 0f);
        float vy = !Float.isNaN(mBarFlingVy) ? mBarFlingVy : (fresh ? mBarVelY.velocity() : 0f);
        int mode = mBarMode;
        boolean fromPage = mBarFromPage, closeLocked = mBarCloseLocked, longCloseArmed = mBarLongCloseArmed;
        Card longCloseCard = mBarLongCloseCard;
        float lastTx = mBarLastTx;
        mBarMode = MODE_NONE; mBarFromPage = mBarCloseLocked = mBarLongCloseArmed = false;
        mBarLongCloseCard = null; mBarLastTx = 0f;
        mBarFollowX.to(0f, BoneMotion.clamp(vx * 0.18f, -1200f, 1200f));

        if (mode == MODE_TABS) {
            releaseTabs(vx, mBarP0);
        } else if (mode == MODE_SW) {
            if (longCloseArmed && longCloseCard != null && !isCardPinned(longCloseCard) && mCards.contains(longCloseCard)) {
                mSw.to(1f);
                mDirectCloseReturnToPage = true;
                longCloseCard.closing = true;
                longCloseCard.lift.to(-((getHeight() * mDpToPx) / unit()) * 0.95f, BoneMotion.clamp(vy / unit(), -2200f, -600f));
                requestUpdate();
                return;
            }
            if (longCloseCard != null && !longCloseCard.closing) longCloseCard.lift.to(0f);
            if (fromPage && !closeLocked && !mCards.isEmpty()) {
                int n = mCards.size(), startIdx = Math.max(0, Math.min(n - 1, Math.round(mBarP0)));
                float pv = BoneMotion.clamp(-vx / dragPitch(), -8f, 8f);
                int target = Math.max(0, Math.min(n - 1, Math.round(mPos.pos() + pv * 0.22f)));
                boolean switched = target != startIdx && (Math.abs(lastTx) > 48f * mDpToPx || Math.abs(vx) > 380f * mDpToPx);
                if (switched && mSw.pos() < 0.88f && vy > -780f * mDpToPx) {
                    if (hapticView() != null) BoneUiKit.hapticTick(hapticView());
                    openCard(target, BoneMotion.clamp(-vy / unit() / SWITCH_TRAVEL, -8f, 8f));
                    requestUpdate();
                    return;
                }
                mPos.to(target, pv);
            }
            releaseSw(vy);
        }
        requestUpdate();
    }

    private void addBarSample(MotionEvent e) {
        mBarLastSampleMs = e.getEventTime();
        mBarVelX.add(e.getRawX(), mBarLastSampleMs);
        mBarVelY.add(e.getRawY(), mBarLastSampleMs);
    }

    private void dragTabs(float p0, float dxPx) {
        if (mCards.isEmpty()) return;
        float hi = mCards.size() - 1, p = p0 - dxPx / dragPitch();
        mPos.set(p < 0f ? p * 0.3f : (p > hi ? hi + (p - hi) * 0.3f : p));
    }

    private void releaseTabs(float vxPx, float from) {
        int n = mCards.size();
        if (n == 0) return;
        float pv = BoneMotion.clamp(-vxPx / dragPitch(), -8f, 8f);
        int target = Math.max(0, Math.min(n - 1, Math.round(mPos.pos() + pv * 0.22f)));
        mPos.to(target, pv);
        if (target != Math.round(from) && hapticView() != null) BoneUiKit.hapticTick(hapticView());
    }

    private void releaseSw(float vyPx) {
        float sv = BoneMotion.clamp(-vyPx / unit() / SWITCH_TRAVEL, -8f, 8f);
        if (mSw.pos() + sv * 0.18f > 0.5f) { mOpenTabId = Tab.INVALID_TAB_ID; mSw.to(1f, sv); }
        else if (!mCards.isEmpty() && mBucket != BUCKET_CLOSED) {
            openCard(Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.target()))), sv);
        } else {
            backToCurrentTab();
        }
    }

    private @Nullable View hapticView() { return mHost instanceof View v ? v : null; }

    // -------------------------------------------------------------------------
    // Frame update & Compositor

    @Override
    protected void updateLayout(long time, long dt) {
        super.updateLayout(time, dt);
        if (mNeedsSync) { mNeedsSync = false; syncCards(); }
        long now = System.nanoTime();
        float step = mLastUpdateNs == 0 ? 1f / 60f : (now - mLastUpdateNs) / 1e9f;
        mLastUpdateNs = now;

        mSw.advance(step);
        mPos.advance(step);
        mBucketPos.advance(step);
        mBarFollowX.advance(step);
        for (Card c : mCards) { c.shift.advance(step); c.lift.advance(step); }

        float viewUnits = (getHeight() * mDpToPx) / unit();
        for (Card c : new ArrayList<>(mCards)) if (c.closing && c.lift.pos() < -viewUnits * 0.72f) removeCard(c);
        if (!isActive()) return;

        boolean down = mBarMode != MODE_NONE || mPillDragging || mFilter.mMode != MODE_NONE;
        if (!down && mSw.target() <= 0f && (mSw.atRest() || (mSw.pos() <= 0.015f && mSw.vel() <= 0f))) {
            mSw.set(0f);
            if (Math.abs(mPos.pos() - mPos.target()) <= 0.008f && Math.abs(mPos.vel()) <= 0.15f
                    && Math.abs(mBarFollowX.pos()) <= 1.5f && Math.abs(mBarFollowX.vel()) <= 20f) {
                mPos.set(mPos.target());
                mBarFollowX.set(0f);
                if (!isStartingToHide()) { finishToPage(); if (!isActive()) return; }
            }
        }
        updateViews();
        notifyProgress(mSw.pos());
        if (isRunningAnimations() || isStartingToHide()) requestUpdate();
    }

    @Override
    protected void updateSceneLayer(
            RectF vp, RectF contentVp, TabContentManager tcm, ResourceManager rm, BrowserControlsStateProvider bc) {
        super.updateSceneLayer(vp, contentVp, tcm, rm, bc);
        BoneSwitcherSceneLayer scene = mSceneLayer;
        if (scene == null) return;
        if (mOverlay != null && mOverlayWidth != widthPx()) requestUpdate();

        FrameMetrics f = frame();
        float bp = mBucketPos.pos();
        if (mCards.isEmpty() || Math.abs(mCardBucket - bp) >= 1.08f) {
            scene.beginFrame(BACKGROUND);
            scene.endFrame();
            mLayoutTabs = new LayoutTab[0];
            return;
        }
        float offsetX = (mCardBucket - bp) * f.width() + mBarFollowX.pos();
        List<CardPose> poses = new ArrayList<>();
        for (int i = 0; i < mCards.size(); i++) {
            Card c = mCards.get(i);
            CardPose p = DeckGeometry.computeCardPose(f, i, c.shift.pos(), c.lift.pos(), mPos.pos(), offsetX);
            if (p != null) {
                if (c.layoutTab == null) c.layoutTab = createLayoutTab(c.tabId);
                poses.add(p);
            }
        }
        List<Integer> wanted = DeckGeometry.planThumbnails(tabIds(), poses, mPos.pos(), mThumbnailSlots);
        int primary = Tab.INVALID_TAB_ID;
        for (Card c : mCards) if (drawsLive(c)) { primary = c.tabId; break; }
        if (primary != mSentPrimaryId || !wanted.equals(mSentVisibleIds)) {
            mSentVisibleIds = new ArrayList<>(wanted);
            mSentPrimaryId = primary;
            updateCacheVisibleIdsAndPrimary(new ArrayList<>(wanted), primary);
        }

        scene.beginFrame(BACKGROUND);
        List<LayoutTab> lts = new ArrayList<>(poses.size());
        for (CardPose p : poses) {
            Card card = mCards.get(p.index());
            LayoutTab lt = card.layoutTab != null ? card.layoutTab : (card.layoutTab = createLayoutTab(card.tabId));
            lts.add(lt);
            int bg = lt.get(LayoutTab.BACKGROUND_COLOR);
            boolean live = drawsLive(card);
            scene.putCard(card.tabId, live, live || wanted.contains(card.tabId),
                    Color.alpha(bg) == 0 ? Color.WHITE : bg,
                    p.x(), p.y(), f.width(), f.pageHeight(), p.scaleX(), p.scaleY(), f.radius(), p.alpha(), p.dimAlpha());
        }
        scene.endFrame();
        mLayoutTabs = lts.toArray(new LayoutTab[0]);
    }

    private boolean drawsLive(Card c) {
        return c.tabId == mLiveTabId && c.layoutTab != null && c.layoutTab.get(LayoutTab.CAN_USE_LIVE_TEXTURE);
    }

    // -------------------------------------------------------------------------
    // Overlay UI

    private void ensureOverlay() {
        if (mContainer == null || widthPx() <= 0) return;
        if (mOverlay != null && mOverlayWidth != widthPx()) {
            if (mOverlay.getParent() instanceof ViewGroup p) p.removeView(mOverlay);
            mOverlay = null;
        }
        if (mOverlay == null) { mOverlay = createOverlay(mContainer.getContext()); mOverlayWidth = widthPx(); mClosedDirty = true; }
        if (mOverlay.getParent() != mContainer) {
            if (mOverlay.getParent() instanceof ViewGroup p) p.removeView(mOverlay);
            mContainer.addView(mOverlay);
        }
    }

    private FrameLayout createOverlay(Context ctx) {
        float dp = mDpToPx, u = unit();
        FrameLayout ov = new FrameLayout(ctx);
        ov.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        ov.setClipChildren(false);
        ov.setClipToPadding(false);

        mFocusBox = BoneUiKit.col(ctx);
        mFocusBox.setGravity(Gravity.CENTER_HORIZONTAL);
        mFocusTitle = BoneUiKit.singleLine(ctx, "", 14.5f, 0xFFF5F5F8, BoneTheme.TYPE_MEDIUM_BOLD);
        mFocusTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, 14.5f * u);
        mFocusTitle.setGravity(Gravity.CENTER_HORIZONTAL);
        mFocusDomain = BoneUiKit.singleLine(ctx, "", 11.5f, 0x99F5F5F8, BoneTheme.TYPE_REGULAR);
        mFocusDomain.setTextSize(TypedValue.COMPLEX_UNIT_PX, 11.5f * u);
        mFocusDomain.setGravity(Gravity.CENTER_HORIZONTAL);
        mFocusBox.addView(mFocusTitle);
        mFocusBox.addView(mFocusDomain);
        ov.addView(mFocusBox, new FrameLayout.LayoutParams(Math.round(widthPx() * 0.76f), -2, Gravity.CENTER_HORIZONTAL));

        mEmptyHint = BoneUiKit.text(ctx, "", 14f, 0x88F5F5F8, BoneTheme.TYPE_REGULAR);
        mEmptyHint.setGravity(Gravity.CENTER);
        mEmptyHint.setVisibility(View.GONE);
        FrameLayout.LayoutParams eLp = new FrameLayout.LayoutParams(Math.round(280 * dp), -2, Gravity.CENTER);
        eLp.bottomMargin = Math.round(64 * dp);
        ov.addView(mEmptyHint, eLp);

        mClosedScroll = new ScrollView(ctx);
        mClosedScroll.setVerticalScrollBarEnabled(false);
        mClosedScroll.setVisibility(View.GONE);
        mClosedList = BoneUiKit.col(ctx);
        mClosedList.setPadding(Math.round(14 * dp), Math.round(12 * dp), Math.round(14 * dp), Math.round(12 * dp));
        mClosedScroll.addView(mClosedList, new FrameLayout.LayoutParams(-1, -2));
        ov.addView(mClosedScroll, new FrameLayout.LayoutParams(-1, -1, Gravity.BOTTOM));

        mBottomStack = BoneUiKit.col(ctx);
        mBottomStack.setClipChildren(false);
        LinearLayout barRow = BoneUiKit.row(ctx, Gravity.CENTER_VERTICAL);
        barRow.setClipChildren(false);

        int pillH = Math.round(BoneBar.PILL_DP * dp), pad = Math.round(4 * dp);
        mSegPill = new SegmentPillView(ctx, dp);
        mSegPill.setClickable(true);
        mSegPill.setOrientation(LinearLayout.HORIZONTAL);
        mSegPill.setGravity(Gravity.CENTER_VERTICAL);
        mSegPill.setPadding(pad, pad, pad, pad);
        mSegPill.setBackground(BoneUiKit.roundedRect(0xEE18181F, 0x1EFFFFFF, Math.max(1, Math.round(0.75f * dp)), pillH * 0.5f));
        mSegPill.setElevation(8f * dp);
        mSegPill.setOutlineProvider(BoneUiKit.PILL_OUTLINE);
        mSegPill.setClipToOutline(true);

        mSegNormal = segLabel(ctx, "Tabs");
        mSegPrivate = segLabel(ctx, "Private");
        mSegClosed = segLabel(ctx, "Closed");
        for (TextView tv : new TextView[] {mSegNormal, mSegPrivate, mSegClosed}) mSegPill.addView(tv, BoneUiKit.lpWeight(0, -1, 1f));
        LinearLayout.LayoutParams segLp = BoneUiKit.lpWeight(0, pillH, 1f);
        segLp.setMarginEnd(Math.round(8 * dp));
        barRow.addView(mSegPill, segLp);

        mPlusBg = BoneUiKit.oval(0, 0, 0);
        mPlusIcon = new BoneIconDrawable(dp, Glyph.PLUS, 22f, 2.1f).setColor(Color.WHITE);
        ImageButton plus = new ImageButton(ctx);
        plus.setBackground(new RippleDrawable(ColorStateList.valueOf(0x38FFFFFF), mPlusBg, BoneUiKit.oval(Color.WHITE, 0, 0)));
        plus.setImageDrawable(mPlusIcon);
        plus.setScaleType(ImageView.ScaleType.CENTER);
        plus.setElevation(8f * dp);
        plus.setOutlineProvider(BoneUiKit.OVAL_OUTLINE);
        plus.setContentDescription("New tab");
        plus.setOnClickListener(v -> { if (mTabModelSelector != null) BoneBrowser.openSearchFrom(mTabModelSelector, mBucket == BUCKET_PRIVATE); });
        barRow.addView(plus, BoneUiKit.lp(pillH, pillH));

        mBottomStack.addView(barRow, BoneUiKit.lp(-1, -2));
        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        int side = Math.round(12 * dp);
        sLp.setMargins(side, 0, side, Math.round(16 * dp));
        ov.addView(mBottomStack, sLp);

        updateSegmentLabelsAndThumb();
        return ov;
    }

    private static TextView segLabel(Context ctx, String text) {
        TextView tv = BoneUiKit.singleLine(ctx, text, 12.5f, 0xAAF5F5F8, BoneTheme.TYPE_MEDIUM_BOLD);
        tv.setGravity(Gravity.CENTER);
        return tv;
    }

    private void updateSegmentLabelsAndThumb() {
        int nn = countReal(false), np = countReal(true), nc = mClosedTabs.size();
        String sN = nn > 0 ? "Tabs " + nn : "Tabs";
        String sP = np > 0 ? "Private " + np : "Private";
        String sC = nc > 0 ? "Closed " + nc : "Closed";
        if (mSegNormal != null && !sN.equals(mSegNormal.getText().toString())) mSegNormal.setText(sN);
        if (mSegPrivate != null && !sP.equals(mSegPrivate.getText().toString())) mSegPrivate.setText(sP);
        if (mSegClosed != null && !sC.equals(mSegClosed.getText().toString())) mSegClosed.setText(sC);
        float bp = mBucketPos.pos();
        float nMix = BoneMotion.clamp01(1f - Math.abs(bp - BUCKET_NORMAL));
        float pMix = BoneMotion.clamp01(1f - Math.abs(bp - BUCKET_PRIVATE));
        float cMix = BoneMotion.clamp01(1f - Math.abs(bp - BUCKET_CLOSED));
        if (mSegNormal != null) mSegNormal.setTextColor(BoneMotion.argbLerp(0xAAF5F5F8, 0xFF141418, nMix));
        if (mSegPrivate != null) mSegPrivate.setTextColor(BoneMotion.argbLerp(0xAAF5F5F8, Color.WHITE, pMix));
        if (mSegClosed != null) mSegClosed.setTextColor(BoneMotion.argbLerp(0xAAF5F5F8, 0xFF141418, cMix));
        if (mPlusBg != null) {
            Context ctx = getContext();
            mPlusBg.setColor(BoneMotion.argbLerp(BoneTheme.buttonFill(ctx, true, false), BoneTheme.buttonFill(ctx, true, true), pMix));
            mPlusBg.setStroke(Math.max(1, Math.round(0.75f * mDpToPx)),
                    BoneMotion.argbLerp(BoneTheme.buttonStroke(ctx, true, false), BoneTheme.buttonStroke(ctx, true, true), pMix));
            if (mPlusIcon != null) mPlusIcon.setColor(Color.WHITE);
        }
        if (mSegPill != null) mSegPill.invalidate();
    }

    private void showCardLongPressMenu(int cardIdx) {
        TabModelSelector sel = mTabModelSelector;
        Context ctx = mOverlay != null ? mOverlay.getContext() : getContext();
        Activity a = ContextUtils.activityFromContext(ctx);
        if (sel == null || a == null || a.isFinishing() || a.isDestroyed() || cardIdx < 0 || cardIdx >= mCards.size()) return;
        Card card = mCards.get(cardIdx);
        Tab tab = sel.getTabById(card.tabId);
        if (tab == null || tab.isDestroyed()) return;
        boolean pinned = isCardPinned(card);
        String title = !TextUtils.isEmpty(tab.getTitle()) ? tab.getTitle() : tab.getUrl().getHost();

        BoneMenu menu = new BoneMenu(ctx).forceDark(true).incognito(card.incognito).header(title);
        if (!card.incognito && !BoneBrowser.isEmptyState(tab) && (!tab.isNativePage() || pinned)) {
            menu.add(Glyph.PIN, pinned ? "Unpin Tab" : "Pin Tab", () -> {
                if (tab.isDestroyed()) return;
                boolean now = BonePinStore.togglePin(tab);
                BoneBrowser.showSnackbarFrom(sel, now ? "Pinned · Protected from swipe-close" : "Unpinned tab");
                scheduleSync();
            });
        }
        if (tab.getUrl().isValid() && !UrlUtilities.isNtpUrl(tab.getUrl())) {
            menu.add(Glyph.COPY, "Copy Link", () -> {
                if (tab.isDestroyed()) return;
                Clipboard.getInstance().copyUrlToClipboard(tab.getUrl());
                BoneBrowser.showSnackbarFrom(sel, "Link copied");
            });
            if (a instanceof ChromeActivity ca) {
                menu.add(Glyph.SHARE, "Share", () -> {
                    if (tab.isDestroyed()) return;
                    ShareDelegate sd = ca.getShareDelegateSupplier().get();
                    if (sd != null) sd.share(tab, false, ShareDelegate.ShareOrigin.OVERFLOW_MENU);
                });
            }
            menu.add(Glyph.PLUS, "Duplicate Tab", () -> {
                if (tab.isDestroyed()) return;
                sel.openNewTab(new LoadUrlParams(tab.getUrl().getSpec(), PageTransition.LINK),
                        TabLaunchType.FROM_CHROME_UI, tab, card.incognito);
                scheduleSync();
            });
        }
        if (!pinned) {
            menu.add(Glyph.CLOSE, "Close Tab", () -> {
                card.closing = true;
                card.lift.to(-((getHeight() * mDpToPx) / unit()), -1200f);
                requestUpdate();
            }, true, true);
        }
        List<Tab> others = new ArrayList<>();
        for (Card o : mCards) {
            if (o == card || isCardPinned(o)) continue;
            Tab t = sel.getTabById(o.tabId);
            if (t != null && !t.isClosing()) others.add(t);
        }
        if (!others.isEmpty()) {
            menu.add(Glyph.CLOSE, "Close Other Tabs", () -> {
                sel.getModel(card.incognito).getTabRemover()
                        .closeTabs(TabClosureParams.closeTabs(others).allowUndo(!card.incognito).build(), false);
                scheduleSync();
            }, true, pinned);
        }
        if (mContextMenu != null) mContextMenu.dismiss();
        mContextMenu = menu;
        View anchor = mBottomStack != null ? mBottomStack : mOverlay;
        if (anchor != null) menu.show(anchor);
    }

    private void rebuildClosedListUi() {
        LinearLayout list = mClosedList;
        if (list == null) return;
        list.removeAllViews();
        Context ctx = list.getContext();
        float dp = mDpToPx;
        if (mClosedTabs.isEmpty()) {
            TextView none = BoneUiKit.text(ctx, "No recently closed tabs", 14f, 0x88F5F5F8, BoneTheme.TYPE_REGULAR);
            none.setGravity(Gravity.CENTER);
            none.setPadding(0, Math.round(90 * dp), 0, 0);
            list.addView(none, BoneUiKit.lp(-1, -2));
            return;
        }
        TextView hdr = BoneUiKit.text(ctx, "Recently Closed", 13.5f, 0xCCF5F5F8, BoneTheme.TYPE_MEDIUM_BOLD);
        hdr.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams hLp = BoneUiKit.lp(-1, -2);
        hLp.bottomMargin = Math.round(12 * dp);
        list.addView(hdr, hLp);

        long now = System.currentTimeMillis();
        for (RecentlyClosedTab entry : mClosedTabs) {
            LinearLayout row = BoneUiKit.row(ctx, Gravity.CENTER_VERTICAL);
            row.setPadding(Math.round(12 * dp), Math.round(11 * dp), Math.round(14 * dp), Math.round(11 * dp));
            row.setBackground(BoneUiKit.ripple(0x16FFFFFF, 0x1EFFFFFF, Math.max(1, Math.round(0.75f * dp)), Math.round(16 * dp), 0x28FFFFFF));
            row.setClickable(true);
            row.setOnClickListener(v -> {
                TabModelSelector sel = mTabModelSelector;
                if (sel == null || mClosedBridge == null) return;
                sel.selectModel(false);
                BoneUiKit.hapticTick(v);
                mClosedBridge.openRecentlyClosedTab(sel.getModel(false), entry, WindowOpenDisposition.NEW_FOREGROUND_TAB);
                mSw.set(0f);
                mManager.showLayout(LayoutType.BROWSING, false);
            });
            String host = BoneFormatters.stripWww(entry.getUrl().getHost());
            String title = !TextUtils.isEmpty(entry.getTitle()) ? entry.getTitle() : host;
            String mono = host.isEmpty() ? "•" : host.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
            TextView badge = BoneUiKit.singleLine(ctx, mono, 13f, 0xEEF5F5F8, BoneTheme.TYPE_MEDIUM_BOLD);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(BoneUiKit.roundedRect(0x22FFFFFF, 0x1EFFFFFF, Math.max(1, Math.round(0.75f * dp)), Math.round(10 * dp)));
            LinearLayout.LayoutParams bLp = BoneUiKit.lp(Math.round(34 * dp), Math.round(34 * dp));
            bLp.setMarginEnd(Math.round(12 * dp));
            row.addView(badge, bLp);

            LinearLayout col = BoneUiKit.col(ctx);
            col.addView(BoneUiKit.singleLine(ctx, title, 14f, 0xFFF5F5F8, BoneTheme.TYPE_MEDIUM_BOLD));
            long tMs = entry.getTimestamp();
            String rel = tMs <= 0L ? "" : (now - tMs < 60_000L ? "Just now"
                    : DateUtils.getRelativeTimeSpanString(tMs, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString());
            String sub = rel.isEmpty() ? host : (host.isEmpty() ? rel : host + " · " + rel);
            col.addView(BoneUiKit.singleLine(ctx, sub, 12f, 0x8CF5F5F8, BoneTheme.TYPE_REGULAR));
            row.addView(col, BoneUiKit.lpWeight(0, -2, 1f));

            TextView restore = BoneUiKit.singleLine(ctx, "Restore", 12.5f, 0xDDF5F5F8, BoneTheme.TYPE_MEDIUM);
            LinearLayout.LayoutParams rLp = BoneUiKit.lp(-2, -2);
            rLp.setMarginStart(Math.round(10 * dp));
            row.addView(restore, rLp);

            LinearLayout.LayoutParams lp = BoneUiKit.lp(-1, -2);
            lp.bottomMargin = Math.round(8 * dp);
            list.addView(row, lp);
        }
    }

    private void updateViews() {
        ensureOverlay();
        FrameLayout ov = mOverlay;
        if (ov == null || ov.getParent() == null) return;
        FrameMetrics f = frame();
        mViewportTop = 0f;
        if (mHost instanceof View comp && mContainer != null) {
            comp.getLocationInWindow(mLoc);
            int top = mLoc[1];
            mContainer.getLocationInWindow(mLoc);
            mViewportTop = top - mLoc[1];
        }
        float dp = mDpToPx;
        float uiAlpha = BoneMotion.clamp01((f.s() - 0.44f) / 0.34f);
        BoneBar.DockInsets di = BoneBar.dockInsets(ov);
        int side = Math.round(12 * dp), bot = di.totalBottom();
        int aboveBar = bot + Math.round((BoneBar.PILL_DP + 14f) * dp);

        if (mBottomStack != null && mBottomStack.getLayoutParams() instanceof FrameLayout.LayoutParams lp) {
            int l = side + di.sideLeft(), r = side + di.sideRight();
            if (lp.leftMargin != l || lp.rightMargin != r || lp.bottomMargin != bot) {
                lp.setMargins(l, 0, r, bot);
                mBottomStack.setLayoutParams(lp);
            }
            float barT = BoneMotion.clamp01((f.s() - 0.28f) / 0.57f);
            float barEase = BoneMotion.easeOutQuad(barT);
            float barA = BoneMotion.clamp01(barT * 1.35f);
            mBottomStack.setAlpha(barA);
            mBottomStack.setTranslationY((1f - barEase) * (bot + Math.round((BoneBar.PILL_DP + 12f) * dp)));
            mBottomStack.setVisibility(barA > 0.01f ? View.VISIBLE : View.INVISIBLE);
        }

        float bp = mBucketPos.pos();
        if (mClosedScroll != null) {
            if (bp > 0.95f) {
                if (mClosedDirty) refreshClosedTabs();
                if (mClosedScroll.getLayoutParams() instanceof FrameLayout.LayoutParams clp) {
                    int topM = Math.round(mViewportTop + f.pageTop() + 36f * f.unit());
                    if (clp.topMargin != topM || clp.bottomMargin != aboveBar
                            || clp.leftMargin != di.sideLeft() || clp.rightMargin != di.sideRight()) {
                        clp.setMargins(di.sideLeft(), topM, di.sideRight(), aboveBar);
                        mClosedScroll.setLayoutParams(clp);
                    }
                }
                mClosedScroll.setVisibility(View.VISIBLE);
                mClosedScroll.setTranslationX((BUCKET_CLOSED - bp) * f.width());
                mClosedScroll.setAlpha(uiAlpha);
            } else {
                mClosedScroll.setVisibility(View.GONE);
            }
        }

        updateSegmentLabelsAndThumb();

        if (mEmptyHint != null) {
            boolean showEmpty = mBucket != BUCKET_CLOSED && mCards.isEmpty() && uiAlpha > 0.02f;
            if (showEmpty) {
                mEmptyHint.setText(mBucket == BUCKET_PRIVATE ? "No private tabs\nTap + to start a private search"
                        : "No open tabs\nTap + to search");
                mEmptyHint.setTranslationX((mCardBucket - bp) * f.width());
                mEmptyHint.setAlpha(uiAlpha);
                mEmptyHint.setVisibility(View.VISIBLE);
            } else {
                mEmptyHint.setVisibility(View.GONE);
            }
        }

        if (mFocusBox != null && mFocusTitle != null && mFocusDomain != null) {
            float bDelta = Math.abs(mCardBucket - bp);
            if (mCards.isEmpty() || bDelta >= 0.95f || uiAlpha <= 0.02f || BoneToast.isAnyShowing()) {
                mFocusBox.setVisibility(View.GONE);
            } else {
                Card front = mCards.get(frontIndex());
                Tab tab = mTabModelSelector != null ? mTabModelSelector.getTabById(front.tabId) : null;
                String title = "", dom = "";
                if (tab != null) {
                    GURL u = tab.getUrl();
                    title = tab.getTitle();
                    if (!UrlUtilities.isNtpUrl(u)) dom = BoneFormatters.stripWww(u.getHost());
                    if (TextUtils.isEmpty(title)) title = dom;
                }
                if (front.incognito) dom = dom.isEmpty() ? "Private" : "Private · " + dom;
                else if (BonePinStore.isPinnedTabId(front.tabId)) dom = dom.isEmpty() ? "Pinned" : "Pinned · " + dom;
                if (!title.equals(mFocusTitle.getText().toString())) mFocusTitle.setText(title);
                if (!dom.equals(mFocusDomain.getText().toString())) mFocusDomain.setText(dom);
                mFocusDomain.setVisibility(dom.isEmpty() ? View.GONE : View.VISIBLE);

                float lift = front.lift.pos();
                float cardBot = BoneMotion.lerp(f.pageTop(), f.bandCenterY() - f.pageHeight() * f.baseScale() * 0.5f, f.s1())
                        + f.pageHeight() * f.baseScale();
                float a = uiAlpha * BoneMotion.clamp01(1f - bDelta * 0.9f)
                        * (lift < 0f ? BoneMotion.clamp01(1f + lift / 220f) : 1f);
                mFocusBox.setTranslationX((mCardBucket - bp) * f.width() + mBarFollowX.pos());
                mFocusBox.setTranslationY(mViewportTop + cardBot + 13f * f.unit() + lift * f.unit() * 0.22f);
                mFocusBox.setAlpha(a);
                mFocusBox.setVisibility(a > 0.01f ? View.VISIBLE : View.INVISIBLE);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Card touch filter

    private final class CardFilter extends EventFilter {
        int mMode = MODE_NONE;
        private boolean mDown, mDecided, mPastClose, mLongPressed;
        private float mX0, mY0, mP0, mS0, mL0;
        private @Nullable Card mCard;
        private int mPointerId = MotionEvent.INVALID_POINTER_ID;
        private final BoneMotion.Vel mVelX = new BoneMotion.Vel(85L), mVelY = new BoneMotion.Vel(85L);
        private final float mSlop;
        private final Runnable mLpRun = () -> {
            if (!mDown || mDecided || !isActive() || mBucket == BUCKET_CLOSED) return;
            int hit = cardAt(mX0, mY0);
            if (hit >= 0 && hit < mCards.size()) {
                mLongPressed = mDecided = true;
                if (hapticView() != null) BoneUiKit.hapticArmed(hapticView());
                showCardLongPressMenu(hit);
            }
        };

        CardFilter(Context ctx) { super(ctx, false); mSlop = ViewConfiguration.get(ctx).getScaledTouchSlop(); }

        void reset() {
            ThreadUtils.getUiThreadHandler().removeCallbacks(mLpRun);
            mMode = MODE_NONE; mDown = mDecided = mPastClose = mLongPressed = false;
            mCard = null; mPointerId = MotionEvent.INVALID_POINTER_ID;
        }

        @Override protected boolean onInterceptTouchEventInternal(MotionEvent e, boolean kb) { return true; }
        @Override protected boolean onInterceptHoverEventInternal(MotionEvent e) { return true; }
        @Override protected boolean onHoverEventInternal(MotionEvent e) { return true; }

        @Override
        protected boolean onTouchEventInternal(MotionEvent e) {
            if (!isActive() || mBucket == BUCKET_CLOSED) { reset(); return true; }
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                reset();
                mDown = true; mPointerId = e.getPointerId(0); mX0 = e.getX(); mY0 = e.getY();
                mVelX.reset(); mVelY.reset();
                mVelX.add(mX0, e.getEventTime()); mVelY.add(mY0, e.getEventTime());
                if (!mPos.atRest()) mPos.set(mPos.pos());
                if (!mCards.isEmpty()) ThreadUtils.getUiThreadHandler().postDelayed(mLpRun, ViewConfiguration.getLongPressTimeout());
                requestUpdate();
                return true;
            }
            if (!mDown) return true;
            int idx = e.findPointerIndex(mPointerId);
            if (idx < 0) return true;
            float x = e.getX(idx), y = e.getY(idx);
            mVelX.add(x, e.getEventTime()); mVelY.add(y, e.getEventTime());
            boolean ownUp = a == MotionEvent.ACTION_UP || (a == MotionEvent.ACTION_POINTER_UP && e.getActionIndex() == idx);
            if (a == MotionEvent.ACTION_MOVE) onMove(x, y);
            else if (ownUp || a == MotionEvent.ACTION_CANCEL) onUp(x, y, a == MotionEvent.ACTION_CANCEL);
            requestUpdate();
            return true;
        }

        private void onMove(float x, float y) {
            if (mLongPressed) return;
            if (!mDecided) {
                float dx = x - mX0, dy = y - mY0;
                if (Math.hypot(dx, dy) < mSlop * 0.7f) return;
                ThreadUtils.getUiThreadHandler().removeCallbacks(mLpRun);
                mDecided = true;
                if (Math.abs(dx) >= Math.abs(dy) * 0.9f && !mCards.isEmpty()) {
                    mMode = MODE_TABS; mOpenTabId = Tab.INVALID_TAB_ID;
                    mP0 = mPos.pos(); mPos.set(mP0);
                    if (mSw.pos() < 0.99f) mSw.to(1f);
                } else if (dy < 0f && !mCards.isEmpty()) {
                    if (mSw.pos() < 0.99f) mSw.to(1f);
                    int front = openableNear(frontIndex());
                    if (front >= 0 && front < mCards.size() && !mCards.get(front).closing) {
                        mPos.to(front); mMode = MODE_CLOSE; mCard = mCards.get(front); mL0 = mCard.lift.pos();
                    } else { mMode = MODE_SW; mS0 = mSw.pos(); mSw.set(mS0); }
                } else {
                    int f = frontIndex(); if (f >= 0) mPos.to(f);
                    mMode = MODE_SW; mS0 = mSw.pos(); mSw.set(mS0);
                }
            }
            float u = unit();
            switch (mMode) {
                case MODE_TABS -> dragTabs(mP0, x - mX0);
                case MODE_SW -> mSw.set(BoneMotion.clamp(mS0 - (y - mY0) / u / SWITCH_TRAVEL, -0.04f, 1.06f));
                case MODE_CLOSE -> {
                    if (mCard == null) break;
                    float l = mL0 + (y - mY0) / u;
                    if (isCardPinned(mCard)) {
                        mCard.lift.set(BoneMotion.clamp(l * 0.22f, -38f, 18f));
                    } else {
                        mCard.lift.set(l > 0f ? l * 0.25f : l);
                        if (hapticView() != null) mPastClose = BoneUiKit.setHapticArmed(hapticView(), l < -CLOSE_LIFT, mPastClose);
                    }
                }
            }
        }

        private void onUp(float x, float y, boolean cancelled) {
            float vx = mVelX.velocity(), vy = mVelY.velocity();
            int mode = mMode; Card card = mCard; boolean decided = mDecided, lp = mLongPressed;
            reset();
            if (lp) return;
            if (!decided) {
                if (!cancelled && !mCards.isEmpty()) {
                    int front = frontIndex(), hit = cardAt(x, y);
                    if (hit == front) openCard(front, 0f);
                    else if (hit >= 0) { mPos.to(hit); if (hapticView() != null) BoneUiKit.hapticTick(hapticView()); }
                } else if (!mCards.isEmpty()) {
                    mPos.to(Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.pos()))));
                }
                return;
            }
            float u = unit();
            switch (mode) {
                case MODE_TABS -> releaseTabs(vx, mP0);
                case MODE_SW -> releaseSw(vy);
                case MODE_CLOSE -> {
                    if (card == null) break;
                    float vyU = vy / u;
                    if (!cancelled && !isCardPinned(card) && (card.lift.pos() < -CLOSE_LIFT || vyU < -700f)) {
                        card.closing = true;
                        card.lift.to(-((getHeight() * mDpToPx) / u), Math.min(vyU, -900f));
                    } else {
                        card.lift.to(0f, vyU);
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Sliding-thumb 3-bucket segmented pill (tap or 1:1 horizontal scrub)

    @SuppressLint("ClickableViewAccessibility")
    private final class SegmentPillView extends LinearLayout {
        private final float mSlop, mDp;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();
        private final BoneMotion.Vel mVel = new BoneMotion.Vel(85L);
        private float mDownX, mDownY, mStartBp;
        private boolean mDragging, mSwipedUpForCard;

        SegmentPillView(Context ctx, float dp) {
            super(ctx);
            mDp = dp;
            mSlop = ViewConfiguration.get(ctx).getScaledTouchSlop() * 0.65f;
            mPaint.setStyle(Paint.Style.FILL);
            setWillNotDraw(false);
        }

        private float segW() { return Math.max(1f, (getWidth() - getPaddingLeft() - getPaddingRight()) / 3f); }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            float pl = getPaddingLeft(), pt = getPaddingTop(), pb = getPaddingBottom(), sw = segW();
            if (sw <= 1f || getHeight() - pt - pb <= 1f) return;
            float bp = BoneMotion.clamp(mBucketPos.pos(), -0.06f, 2.06f);
            float visBp = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? (2f - bp) : bp;
            float inset = mBucketScrubbing ? 1.5f * mDp : 0f;
            float top = pt + inset, bot = getHeight() - pb - inset;
            float pMix = BoneMotion.clamp01(1f - Math.abs(mBucketPos.pos() - BUCKET_PRIVATE));
            mPaint.setColor(BoneMotion.argbLerp(0xFFF4F4F7, 0xFF8B5CF6, pMix));
            mRect.set(pl + visBp * sw + inset, top, pl + (visBp + 1f) * sw - inset, bot);
            c.drawRoundRect(mRect, (bot - top) * 0.5f, (bot - top) * 0.5f, mPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                mDragging = false;
                mSwipedUpForCard = false;
                mDownX = e.getRawX();
                mDownY = e.getRawY();
                mVel.reset(); mVel.add(mDownX, e.getEventTime());
                return true;
            }
            mVel.add(e.getRawX(), e.getEventTime());
            if (a == MotionEvent.ACTION_MOVE) {
                if (mSwipedUpForCard) return true;
                float dx = e.getRawX() - mDownX;
                float dy = e.getRawY() - mDownY;
                // Second swipe-up from Recent Tabs bottom bar opens the Control Center / Settings card.
                if (!mDragging && dy < -Math.max(mSlop * 2f, 24f * mDp) && Math.abs(dy) > Math.abs(dx) * 1.25f) {
                    mSwipedUpForCard = true;
                    BoneUiKit.hapticTick(this);
                    BoneBrowser.openControlCenterFrom(mTabModelSelector);
                    return true;
                }
                if (!mDragging && Math.abs(dx) > mSlop) {
                    mDragging = mPillDragging = mBucketScrubbing = true;
                    mStartBp = mBucketPos.pos();
                    mBucketPos.set(mStartBp);
                }
                if (mDragging) {
                    float raw = mStartBp + dx / segW();
                    raw = raw < 0f ? raw * 0.25f : (raw > 2f ? 2f + (raw - 2f) * 0.25f : raw);
                    mBucketPos.set(raw);
                    int nearest = Math.max(BUCKET_NORMAL, Math.min(BUCKET_CLOSED, Math.round(raw)));
                    if (nearest != mBucket) switchBucketLive(nearest);
                    else updateSegmentLabelsAndThumb();
                    invalidate();
                    requestUpdate();
                }
                return true;
            }
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                boolean wasDrag = mDragging;
                boolean wasUp = mSwipedUpForCard;
                mDragging = mPillDragging = mBucketScrubbing = mSwipedUpForCard = false;
                if (wasUp) return true;
                if (wasDrag) {
                    float vb = BoneMotion.clamp(mVel.velocity() / segW(), -12f, 12f);
                    int target = a == MotionEvent.ACTION_CANCEL ? mBucket
                            : Math.max(BUCKET_NORMAL, Math.min(BUCKET_CLOSED,
                                    Math.round(mBucketPos.pos() + BoneMotion.clamp(vb * 0.14f, -1.1f, 1.1f))));
                    switchBucketLive(target);
                    mBucketPos.to(target, a == MotionEvent.ACTION_CANCEL ? 0f : vb);
                    updateSegmentLabelsAndThumb();
                    invalidate();
                    requestUpdate();
                } else if (a == MotionEvent.ACTION_UP) {
                    selectBucket(Math.max(BUCKET_NORMAL, Math.min(BUCKET_CLOSED, (int) ((e.getX() - getPaddingLeft()) / segW()))));
                }
                return true;
            }
            return super.onTouchEvent(e);
        }
    }
}
