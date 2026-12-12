// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.content.Context;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.chromium.base.CommandLine;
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
import org.chromium.chrome.browser.fullscreen.FullscreenManager;
import org.chromium.chrome.browser.layouts.EventFilter;
import org.chromium.chrome.browser.layouts.LayoutType;
import org.chromium.chrome.browser.layouts.scene_layer.SceneLayer;
import org.chromium.chrome.browser.tab.Tab;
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
import org.chromium.ui.base.DeviceFormFactor;
import org.chromium.ui.resources.ResourceManager;
import org.chromium.url.GURL;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * Bone's tab switcher: the tabs as a row of large cards, like the iPhone app switcher. Replaces
 * Chrome's Hub on phones (LayoutManagerChrome sends every request for {@link LayoutType#HUB} here)
 * and follows design/prototype/gestures.html, "Cards" variant, number for number.
 *
 * <p>The cards are drawn by the compositor (BoneSwitcherSceneLayer): the current tab live, the
 * others from their cached thumbnails. Titles are plain Android views over it.
 *
 * <p>Gestures, all spring-driven from the release velocity and catchable mid-flight:
 *
 * <ul>
 *   <li>Bar up (bar or collapsed pill): the page shrinks into its card under the finger; let go
 *       short of halfway (velocity counts) and it grows back.
 *   <li>Sideways, on the cards or the bar: scroll with snap and momentum.
 *   <li>Card up: closes that tab (undo through upstream's snackbar). Card down, or tap: opens it.
 *   <li>Bar down, back, or the tab-count button: leaves.
 * </ul>
 *
 * <p>Units: like the prototype, lengths are in "prototype px" (a 380-wide phone), converted with
 * {@code u = short side of the screen / 380}; progress {@code sw} is 0 for the page and 1 for the switcher.
 */
@NullMarked
public class BoneSwitcherLayout extends Layout {
    // design/prototype/gestures.html: background #0b0b0d.
    static final int BACKGROUND = 0xFF0B0B0D;
    private static final float PROTO_WIDTH = 380f;
    // Finger travel (prototype px) for the whole page-to-switcher transition.
    private static final float SWITCH_TRAVEL = 300f;

    private final LayoutManagerHost mHost;
    private final LayoutManagerImpl mManager;
    private final CardFilter mFilter;
    private static final WeakHashMap<LayoutManagerImpl, Consumer<Float>> sProgressListeners =
            new WeakHashMap<>();
    private static final WeakHashMap<LayoutManagerImpl, WeakReference<BoneSwitcherLayout>>
            sByManager = new WeakHashMap<>();

    static void setProgressListener(
            LayoutManagerImpl manager, @Nullable Consumer<Float> listener) {
        if (listener == null) {
            sProgressListeners.remove(manager);
        } else {
            sProgressListeners.put(manager, listener);
        }
    }

    /**
     * Exits the switcher by smoothly zooming into the centred card (selecting its model/tab so
     * regular/incognito switches never strand the user on an empty model or hard-cut).
     */
    static void closeToCenteredCard(LayoutManagerImpl manager) {
        WeakReference<BoneSwitcherLayout> ref = sByManager.get(manager);
        BoneSwitcherLayout layout = ref != null ? ref.get() : null;
        if (layout == null || !layout.isActive()) {
            manager.showLayout(LayoutType.BROWSING, /* animate= */ true);
            return;
        }
        if (layout.isStartingToHide()) return;
        if (layout.mCards.isEmpty()) {
            layout.openEmptyStateOnce();
            return;
        }
        layout.openCard(Math.round(layout.mPos.t), 0);
    }

    /**
     * Exits the switcher immediately without zooming the previous tab card back to full screen
     * (used by "+" new-tab search so the previous tab never flashes behind the search box).
     */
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
    private final SettableNonNullObservableSupplier<Boolean> mBackPress =
            ObservableSuppliers.createNonNull(false);
    private final NonNullObservableSupplier<Boolean> mUpstreamBackPress;
    private final SettableNonNullObservableSupplier<Boolean> mMergedBackPress =
            ObservableSuppliers.createNonNull(false);

    private @Nullable BoneSwitcherSceneLayer mSceneLayer;
    private @Nullable TabModelSelectorTabModelObserver mModelObserver;

    // 0: page, 1: switcher. pos: the card index at the centre (fractional while moving).
    private final BoneSpring mSw = new BoneSpring(0, 0.001f);
    private final BoneSpring mPos = new BoneSpring(0, 0.001f);

    private final List<Card> mCards = new ArrayList<>();
    private boolean mNeedsSync;
    /** How many ids TabContentManager keeps thumbnails for (it ignores the rest of the list). */
    private int mThumbnailSlots = 2;

    /**
     * The one tab whose card shows its live page: the tab current when the switcher showed. A tab
     * that becomes current while it shows (its neighbour was closed, or it is being opened) keeps
     * its thumbnail: LayoutManagerImpl turns on the live flag of every current tab each frame, and
     * a tab that has to load first would show a blank page for a second.
     */
    private int mLiveTabId = Tab.INVALID_TAB_ID;

    /**
     * The tab the switcher is growing back into, once openCard() picked it. Kept by id so a card
     * closing at the same time (the row shifts under it) does not move the target to a neighbour.
     */
    private int mOpenTabId = Tab.INVALID_TAB_ID;

    /**
     * Set while the switcher closes a tab itself. Upstream answers a model left without a current
     * tab with a request for the Hub, which would otherwise read as the tab-count button.
     */
    private boolean mClosingTab;

    /**
     * Set once this showing has asked for the empty state, so a model that reports itself empty
     * twice (pending close, then finishing it) opens it once.
     */
    private boolean mEmptyStateAsked;
    private boolean mInShow;

    // The last visible ids handed to TabContentManager. Native rebuilds its read queue on every
    // call naming a tab it holds no thumbnail for (the live tab never has one), so an unchanged
    // list is not sent again.
    private @Nullable List<Integer> mSentVisibleIds;
    private int mSentPrimaryId = Tab.INVALID_TAB_ID;

    // The bar gesture, when the switcher owns it.
    private static final int MODE_NONE = 0;
    private static final int MODE_TABS = 1;
    private static final int MODE_SW = 2;
    private static final int MODE_CLOSE = 3;
    /** How far (prototype units) a card is pushed up before letting go closes it. */
    private static final float CLOSE_LIFT = 150;
    /** Extra upward travel past SWITCH_TRAVEL before a bar swipe starts lifting to close directly. */
    private static final float LONG_CLOSE_DEADZONE = 40f;
    /** Finger must physically reach the top 30% of the screen to arm direct bar-swipe close. */
    private static final float LONG_CLOSE_TOP_FRAC = 0.30f;
    private int mBarMode = MODE_NONE;
    // An upward bar swipe asked for the switcher; show() must keep the progress it drives.
    private boolean mEntryPending;
    private boolean mBarFromPage;
    private boolean mBarLongCloseArmed;
    private @Nullable Card mBarLongCloseCard;
    private boolean mDirectCloseReturnToPage;
    private float mBarP0;
    private float mBarS0;
    private final float[] mBarSamples = new float[3 * 16]; // t(ms), rawX, rawY
    private int mBarSampleCount;
    private float mBarFlingVx = Float.NaN;
    private float mBarFlingVy = Float.NaN;

    // Views over the compositor.
    private @Nullable ViewGroup mContainer;
    private @Nullable FrameLayout mOverlay;
    private float mOverlayWidth;
    // How far below the titles' container the compositor's scene starts (the container is the
    // layout's content container, which can begin above the compositor view).
    private float mViewportTop;
    private final int[] mLocation = new int[2];
    private final List<Label> mLabels = new ArrayList<>();
    private @Nullable TextView mHeader;
    private long mLastUpdateNs;

    private static final class Card {
        final int tabId;
        final boolean incognito;
        final BoneSpring lift = new BoneSpring(0, 0.3f);
        final BoneSpring shift = new BoneSpring(0, 0.3f);
        boolean closing;
        // Created once per showing: re-creating it each frame resets it and makes the host
        // render again, so the compositor would never idle.
        @Nullable LayoutTab layoutTab;

        Card(int tabId, boolean incognito) {
            this.tabId = tabId;
            this.incognito = incognito;
        }
    }

    private static final class Label {
        final LinearLayout root;
        final TextView title;
        final TextView domain;

        Label(LinearLayout root, TextView title, TextView domain) {
            this.root = root;
            this.title = title;
            this.domain = domain;
        }
    }

    /**
     * Returns the switcher for this layout manager, or null where Bone keeps Chrome's Hub
     * (tablets).
     */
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

    /** Called from LayoutManagerChrome.init(), once the tab model and thumbnails exist. */
    public void init(TabModelSelector selector, TabContentManager content) {
        setTabModelSelector(selector);
        setTabContentManager(content);
        if (mSceneLayer == null) mSceneLayer = new BoneSwitcherSceneLayer(content);
        // Read the way TabContentManager reads it.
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

    /**
     * Takes requests for the Hub. From the page it shows the switcher; while the switcher shows,
     * a second request (the tab-count button) opens the centred card, as in the prototype.
     * Returns whether the request was taken.
     */
    public boolean interceptShowLayout(@LayoutType int layoutType, boolean animate) {
        if (layoutType != LayoutType.HUB) return false;
        if (isActive()) {
            // A request while the switcher closes a tab, or with no cards left, is upstream
            // reacting to a model left empty (LayoutManagerChrome.tabClosed), not the button.
            if (mClosingTab || mCards.isEmpty()) {
                return true;
            }
            if (!isStartingToHide()) openCard(Math.round(mPos.t), 0);
            return true;
        }
        if (!hasRealTabs()) {
            openSearchWithoutSwitcher();
            return true;
        }
        mManager.showLayout(LayoutType.BONE_SWITCHER, animate);
        return true;
    }

    /** Back press state for LayoutManagerChrome: upstream's scene overlays, or the switcher. */
    public NonNullObservableSupplier<Boolean> getHandleBackPressChangedSupplier() {
        return mMergedBackPress;
    }

    /** Back press for LayoutManagerChrome; {@code upstream} handles it when the switcher is off. */
    public @BackPressResult int handleBackPress(IntSupplier upstream) {
        if (Boolean.TRUE.equals(mUpstreamBackPress.get())) return upstream.getAsInt();
        if (!mBackPress.get()) return upstream.getAsInt();
        backToCurrentTab();
        return BackPressResult.SUCCESS;
    }

    private void updateMergedBackPress() {
        mMergedBackPress.set(Boolean.TRUE.equals(mUpstreamBackPress.get()) || mBackPress.get());
    }

    /**
     * Wraps the bar's swipe handler (LayoutManagerChrome.ToolbarSwipeHandler, also used by the
     * collapsed pill): an upward swipe from the page and every swipe while the switcher shows
     * come here; the rest goes to upstream unchanged.
     */
    public static SwipeHandler wrapSwipeHandler(
            @Nullable BoneSwitcherLayout switcher, SwipeHandler upstream) {
        if (switcher == null) return upstream;
        return new SwipeHandler() {
            private boolean mOwned;

            private boolean owns(@ScrollDirection int direction, MotionEvent e) {
                if (switcher.isActive()) return !switcher.isStartingToHide();
                return direction == ScrollDirection.UP
                        && switcher.barAtBottom()
                        && switcher.hasRealTabs()
                        && upstream.isSwipeEnabled(direction, e);
            }

            @Override
            public boolean isSwipeEnabled(@ScrollDirection int direction, MotionEvent e) {
                if (switcher.isActive()) return !switcher.isStartingToHide();
                if (direction == ScrollDirection.UP
                        && switcher.barAtBottom()
                        && !switcher.hasRealTabs()) {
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

    /** Opens search directly when 0 real tabs exist without ever entering BONE_SWITCHER. */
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
    // Layout.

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
        mInShow = true;
        try {
            syncCards();
        } finally {
            mInShow = false;
        }
        TabModelSelector selector = mTabModelSelector;
        if (mCards.isEmpty()) {
            // Never call mManager.showLayout() synchronously inside show(): LayoutManagerImpl
            // calls setContentOverlayVisibility(false) and onStartedShowing(BONE_SWITCHER) AFTER
            // show() returns, which would clobber BROWSING's overlay visibility and detach
            // BoneEmptyTabPage (leaving a blank white compositor surface).
            mSw.set(0);
            ThreadUtils.postOnUiThread(
                    () -> {
                        if (isActive() && !isStartingToHide() && mCards.isEmpty()) {
                            openEmptyStateOnce();
                        }
                    });
            return;
        }
        mLiveTabId = selector != null ? selector.getCurrentTabId() : Tab.INVALID_TAB_ID;
        int current = indexOfTab(mLiveTabId);
        mPos.set(Math.max(0, current));
        for (Card card : mCards) {
            card.lift.set(0);
            card.shift.set(0);
            card.closing = false;
            card.layoutTab = null;
        }
        if (entry) {
            // The bar's upward swipe already drives mSw (and may have been released already).
        } else if (animate) {
            mSw.set(0);
            mSw.to(1);
        } else {
            mSw.set(1);
        }

        Tab tab = selector != null ? selector.getCurrentTab() : null;
        if (tab != null && tab.isNativePage() && mTabContentManager != null) {
            // Native pages have no live layer; the card needs a fresh thumbnail.
            mTabContentManager.cacheTabThumbnail(tab, /* deferUntilNextFrame= */ false);
        }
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
                            scheduleSync();
                        }

                        @Override
                        public void onTabClosePending(
                                List<Tab> tabs, boolean isAllTabs, int closingSource) {
                            scheduleSync();
                        }

                        @Override
                        public void onFinishingTabClosure(
                                Tab tab, @TabClosingSource int closingSource) {
                            scheduleSync();
                        }

                        @Override
                        public void tabRemoved(Tab tab) {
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

    @Override
    public void startHiding() {
        super.startHiding();
        mBackPress.set(false);
        if (mCards.isEmpty()) {
            // No card left to grow back into the page: finish immediately without a 300ms
            // empty-screen spring stall before showing the empty state.
            mSw.set(0);
            notifyProgress(0f);
            doneHiding();
            return;
        }
        // Hidden by someone else (new tab from the menu, ...): grow back into the page first.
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
        // Replaced without hiding (the new tab animation does that).
        if (!active) {
            notifyProgress(0f);
            closeFlyingCards();
            cleanUp();
        }
    }

    /**
     * A card still flying off when the switcher goes (replaced by another layout): its tab still
     * closes, and when it was the last tab the empty state takes its place, as when it flies off
     * in the switcher. (Hidden the usual way, the switcher waits for the card to land first.)
     */
    private void closeFlyingCards() {
        for (Card card : new ArrayList<>(mCards)) {
            if (card.closing) {
                mCards.remove(card);
                closeTab(card, /* emptyState= */ isOnlyOpenTab(card.tabId));
            }
        }
    }

    /** Whether {@code tabId} is the one tab left open in either model. */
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

    /**
     * The switcher has no card left because the last tab went from outside it (the tab button's
     * Close tab, a page closing itself): the empty state, with search over it, replaces the
     * switcher, as when its own last card flies off. Without it the switcher sat on "0 tabs" and
     * every way out led back to it.
     */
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
        mFilter.reset();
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

    /** Adds the title views once the viewport size is known (and again if it changed). */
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
        }
        if (mOverlay.getParent() != container) {
            if (mOverlay.getParent() instanceof ViewGroup parent) parent.removeView(mOverlay);
            container.addView(mOverlay);
        }
    }

    @Override
    public @ViewportMode int getViewportMode() {
        // The scene covers the whole window; the bar is the real Android view on top.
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
        if (mBarMode != MODE_NONE || mFilter.mMode != MODE_NONE) return true;
        if (!mSw.atRest() || !mPos.atRest()) return true;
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
    // Model.

    private void scheduleSync() {
        mNeedsSync = true;
        requestUpdate();
    }

    /** Rebuilds the card list: regular tabs, then incognito tabs, flat (groups ignored). */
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
        for (int m = 0; m < 2; m++) {
            boolean incognito = m == 1;
            TabModel model = selector.getModel(incognito);
            for (int i = 0; i < model.getCount(); i++) {
                Tab tab = model.getTabAt(i);
                if (tab == null || tab.isClosing() || BoneBrowser.isEmptyState(tab)) continue;
                Card card = old.get(tab.getId());
                mCards.add(card != null ? card : new Card(tab.getId(), incognito));
            }
        }
        if (mCards.isEmpty() && isActive() && !mClosingTab && !mInShow) openEmptyStateOnce();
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

    /** Grows card {@code index} back into the page, with velocity {@code sv} (progress/s). */
    private void openCard(int index, float sv) {
        if (mCards.isEmpty()) {
            mSw.to(0, sv);
            requestUpdate();
            return;
        }
        index = openableNear(Math.max(0, Math.min(mCards.size() - 1, index)));
        mPos.to(index);
        mSw.to(0, sv);
        mOpenTabId = mCards.get(index).tabId;
        // Select now rather than at the end, so its live page has the animation to load.
        Tab tab = tabAt(index);
        if (tab != null && mTabModelSelector != null && tab.getId() != mTabModelSelector.getCurrentTabId()) {
            TabModelUtils.selectTabById(mTabModelSelector, tab.getId(), TabSelectionType.FROM_USER);
        }
        requestUpdate();
    }

    /** The card nearest {@code index} that is not flying off (a tap can land on one). */
    private int openableNear(int index) {
        for (int d = 0; d < mCards.size(); d++) {
            for (int j : new int[] {index - d, index + d}) {
                if (j >= 0 && j < mCards.size() && !mCards.get(j).closing) return j;
            }
        }
        return index;
    }

    /** Back: return to the tab the switcher was opened from. */
    private void backToCurrentTab() {
        int current =
                mTabModelSelector != null ? indexOfTab(mTabModelSelector.getCurrentTabId()) : -1;
        openCard(current >= 0 ? current : Math.round(mPos.t), 0);
    }

    /** The page has grown back: hand over to the browsing layout. */
    private void finishToPage() {
        for (Card card : new ArrayList<>(mCards)) {
            if (card.closing) removeCard(card);
        }
        if (mCards.isEmpty()) {
            // removeCard opened the empty state, or the tabs went from outside (once only).
            openEmptyStateOnce();
            return;
        }
        int open = indexOfTab(mOpenTabId);
        Tab tab = tabAt(open >= 0 ? open : Math.round(mPos.x));
        if (tab != null && mTabModelSelector != null && tab.getId() != mTabModelSelector.getCurrentTabId()) {
            TabModelUtils.selectTabById(mTabModelSelector, tab.getId(), TabSelectionType.FROM_USER);
        }
        mManager.showLayout(LayoutType.BROWSING, false);
    }

    /** A card flew off the top: close its tab through upstream's normal path. */
    private void removeCard(Card card) {
        int i = mCards.indexOf(card);
        if (i < 0) return;
        int c = Math.round(mPos.x);
        mCards.remove(i);
        if (mCards.isEmpty()) {
            // Nothing left: the empty state, "No open tabs", with the search box open over it
            // (BoneBrowser). The new tab's animation takes over from here.
            closeTab(card, /* emptyState= */ true);
            return;
        }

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
        int target = open >= 0 ? open : Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.x)));
        mPos.to(target);
        boolean returnToPage = mDirectCloseReturnToPage;
        mDirectCloseReturnToPage = false;
        closeTab(card, /* emptyState= */ false);
        if (returnToPage && isActive() && !isStartingToHide() && !mCards.isEmpty()) {
            openCard(target, 0);
        }
    }

    /** Closes the card's tab with Undo; {@code emptyState} when it was the last card. */
    private void closeTab(Card card, boolean emptyState) {
        TabModelSelector selector = mTabModelSelector;
        Tab tab = selector != null ? selector.getTabById(card.tabId) : null;
        if (selector == null || tab == null) return;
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
            // Transition cleanly straight into the empty state without upstream's
            // NewTabAnimationLayout flash or an empty-switcher spring stall.
            mManager.showLayout(LayoutType.BROWSING, /* animate= */ false);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Geometry.

    private float widthPx() {
        return getWidth() * mDpToPx;
    }

    /**
     * One prototype px. From the short side, so landscape keeps the portrait sizes: from the
     * width, landscape's offsets and text grew 2.2x and pushed the cards' tops and the header off
     * screen (seen).
     */
    private float unit() {
        float shortSide = Math.min(getWidth(), getHeight()) * mDpToPx;
        return Math.max(1f, shortSide > 0 ? shortSide : widthPx()) / PROTO_WIDTH;
    }

    private float pitch(float s) {
        return widthPx() * (1 - 0.42f * s) + (14 + 8 * s) * unit();
    }

    private float clampedSw() {
        return Math.max(-0.06f, Math.min(1.1f, mSw.x));
    }

    /** The card under screen x (px), as the prototype's cardAt. */
    private int cardAt(float x) {
        return Math.round(mPos.x + (x - widthPx() / 2) / pitch(clampedSw()));
    }

    // ---------------------------------------------------------------------------------------
    // Bar input (through the wrapped swipe handler).

    private void barStart(@ScrollDirection int direction, MotionEvent e) {
        mBarSampleCount = 0;
        mBarFlingVx = Float.NaN;
        mBarFlingVy = Float.NaN;
        addBarSample(e);
        boolean horizontal =
                direction == ScrollDirection.LEFT || direction == ScrollDirection.RIGHT;
        if (!isActive()) {
            if (!hasRealTabs()) return;
            // From the page: the page follows the finger into its card.
            mBarMode = MODE_SW;
            mBarFromPage = true;
            mBarLongCloseArmed = false;
            mBarLongCloseCard = null;
            mDirectCloseReturnToPage = false;
            mEntryPending = true;
            mSw.set(0);
            mBarS0 = 0;
            mManager.showLayout(LayoutType.BONE_SWITCHER, false);
            return;
        }
        mBarFromPage = false;
        mBarLongCloseArmed = false;
        mBarLongCloseCard = null;
        if (horizontal) {
            mBarMode = MODE_TABS;
            mOpenTabId = Tab.INVALID_TAB_ID;
            mBarP0 = mPos.x;
            mPos.set(mPos.x);
        } else {
            // Vertical while the row still moves: it settles on its nearest card, and the
            // finger drives the switch as from rest.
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
            if (mBarFromPage && !mCards.isEmpty()) {
                Card card = mBarLongCloseCard;
                if (card == null || !mCards.contains(card)) {
                    int idx = Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.x)));
                    card = mCards.get(idx);
                    mBarLongCloseCard = card;
                }
                float excess = travel - (SWITCH_TRAVEL + LONG_CLOSE_DEADZONE);
                if (excess > 0f) {
                    float lift = -excess * 0.9f;
                    card.lift.set(lift);
                    float screenH = getHeight() * mDpToPx;
                    boolean inTopZone = screenH > 0f && e.getRawY() <= screenH * LONG_CLOSE_TOP_FRAC;
                    boolean armed = -lift >= CLOSE_LIFT && inTopZone;
                    if (armed != mBarLongCloseArmed) {
                        mBarLongCloseArmed = armed;
                        if (armed) BoneHaptics.armed(hapticView());
                        else BoneHaptics.disarmed(hapticView());
                    }
                } else {
                    if (card.lift.x != 0f || card.lift.t != 0f) card.lift.set(0f);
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
        boolean longCloseArmed = mBarLongCloseArmed;
        Card longCloseCard = mBarLongCloseCard;
        mBarMode = MODE_NONE;
        mBarFromPage = false;
        mBarLongCloseArmed = false;
        mBarLongCloseCard = null;
        if (mode == MODE_TABS) {
            releaseTabs(vx, mBarP0);
        } else if (mode == MODE_SW) {
            if (longCloseArmed && longCloseCard != null && mCards.contains(longCloseCard)) {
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

    /** Velocity over the last 90 ms of the bar drag (prototype vel()), px/s. */
    private float[] barVelocity() {
        if (mBarSampleCount < 2) return new float[] {0, 0};
        int last = 3 * (mBarSampleCount - 1);
        float tb = mBarSamples[last];
        // A finger that stopped before lifting has no velocity.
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
    // Shared gesture maths (prototype move()/up()).

    private void dragTabs(float p0, float dxPx) {
        float hi = mCards.size() - 1;
        float p = p0 - dxPx / pitch(clampedSw());
        if (p < 0) {
            p *= 0.3f;
        } else if (p > hi) {
            p = hi + (p - hi) * 0.3f;
        }
        mPos.set(p);
    }

    /** Lets the row go; {@code from} is the position the drag started at. */
    private void releaseTabs(float vxPx, float from) {
        float pv = clamp(-vxPx / pitch(clampedSw()), -8, 8);
        int n = mCards.size();
        if (n == 0) return;
        int target = Math.max(0, Math.min(n - 1, Math.round(mPos.x + pv * 0.22f)));
        mPos.to(target, pv);
        if (target != Math.round(from)) BoneHaptics.tick(hapticView());
    }

    private @Nullable View hapticView() {
        return mHost instanceof View view ? view : null;
    }

    private void releaseSw(float vyPx) {
        float sv = clamp(-vyPx / unit() / SWITCH_TRAVEL, -8, 8);
        boolean open = mSw.x + sv * 0.18f > 0.5f;
        if (open) {
            mOpenTabId = Tab.INVALID_TAB_ID;
            mSw.to(1, sv);
        } else {
            openCard(cardAt(widthPx() / 2), sv);
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // ---------------------------------------------------------------------------------------
    // Frame.

    @Override
    protected void updateLayout(long time, long dt) {
        super.updateLayout(time, dt);
        if (mNeedsSync) {
            mNeedsSync = false;
            syncCards();
        }
        // Real elapsed time: dt from the layout manager can be stale after an idle period.
        long now = System.nanoTime();
        float step = mLastUpdateNs == 0 ? 1f / 60 : (now - mLastUpdateNs) / 1e9f;
        mLastUpdateNs = now;
        step = clamp(step, 0, 0.034f);
        for (int i = 0; i < 3; i++) {
            float h = step / 3;
            mSw.step(h);
            mPos.step(h);
            for (Card card : mCards) {
                card.lift.step(h);
                card.shift.step(h);
            }
        }

        float viewUnits = (getHeight() * mDpToPx) / unit();
        for (Card card : new ArrayList<>(mCards)) {
            if (card.closing && card.lift.x < -viewUnits * 0.72f) removeCard(card);
        }
        if (!isActive()) return;

        boolean fingerDown = mBarMode != MODE_NONE || mFilter.mMode != MODE_NONE;
        if (!fingerDown && mSw.atRest() && mSw.t <= 0 && !isStartingToHide()) {
            finishToPage();
        }
        updateViews();
        notifyProgress(mSw.x);
        // While hiding, one more frame after the springs settle: the layout manager judges
        // "animations done" before this step runs, so without it doneHiding() never comes and
        // the switcher stays the active layout (seen when "+" or a menu item closes it).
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
        int front = Math.max(0, Math.min(mCards.size() - 1, Math.round(mPos.x)));
        // Index order, the centred card last so it is on top.
        List<Integer> order = new ArrayList<>();
        List<float[]> geometry = new ArrayList<>();
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < mCards.size(); i++) {
                if ((pass == 0) == (i == front)) continue;
                float[] g = cardGeometry(f, i, mCards.get(i));
                if (g == null) continue;
                order.add(i);
                geometry.add(g);
            }
        }
        // TabContentManager only hands out thumbnails for ids it was told are visible (DCHECK), and
        // keeps only the first mThumbnailSlots of them: the drawn cards nearest the centre first,
        // then the neighbours to load next. A drawn card past the cut shows only its colour. Sent
        // when it changes (see mSentVisibleIds); show() resends, as other layouts replace it.
        for (int i : order) {
            Card card = mCards.get(i);
            if (card.layoutTab == null) card.layoutTab = createLayoutTab(card.tabId);
        }
        List<Integer> drawn = new ArrayList<>(order);
        float pos = mPos.x;
        drawn.sort((a, b) -> Float.compare(Math.abs(a - pos), Math.abs(b - pos)));
        List<Integer> wanted = new ArrayList<>();
        for (int i : drawn) wanted.add(mCards.get(i).tabId);
        for (int d = 1; d <= 2; d++) {
            for (int j : new int[] {front - d, front + d}) {
                if (j >= 0 && j < mCards.size() && !wanted.contains(mCards.get(j).tabId)) {
                    wanted.add(mCards.get(j).tabId);
                }
            }
        }
        if (wanted.size() > mThumbnailSlots) wanted = wanted.subList(0, mThumbnailSlots);
        // The primary id is never loaded (it is assumed live), so name only the card that draws
        // live (see mLiveTabId).
        int primary = Tab.INVALID_TAB_ID;
        for (Card card : mCards) {
            if (drawsLive(card)) primary = card.tabId;
        }
        if (primary != mSentPrimaryId || !wanted.equals(mSentVisibleIds)) {
            mSentVisibleIds = new ArrayList<>(wanted);
            mSentPrimaryId = primary;
            updateCacheVisibleIdsAndPrimary(new ArrayList<>(wanted), primary);
        }

        scene.beginFrame(BACKGROUND);
        List<LayoutTab> layoutTabs = new ArrayList<>();
        for (int k = 0; k < order.size(); k++) {
            Card card = mCards.get(order.get(k));
            float[] g = geometry.get(k);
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
                    g[0],
                    g[1],
                    f.width,
                    f.pageHeight,
                    f.scale,
                    f.radius,
                    g[2]);
        }
        scene.endFrame();
        mLayoutTabs = layoutTabs.toArray(new LayoutTab[0]);
    }

    private boolean drawsLive(Card card) {
        LayoutTab layoutTab = card.layoutTab;
        return card.tabId == mLiveTabId
                && layoutTab != null
                && layoutTab.get(LayoutTab.CAN_USE_LIVE_TEXTURE);
    }

    /** What every card shares in this frame, in px. */
    private static final class Frame {
        float width;
        float pageTop;
        float pageHeight;
        float s;
        float scale;
        float pitch;
        float radius;
        float originX;
        float originY;
        float unit;
    }

    private Frame frame() {
        Frame f = new Frame();
        BrowserControlsStateProvider controls = mHost.getBrowserControlsManager();
        float height = getHeight() * mDpToPx;
        f.width = widthPx();
        f.unit = unit();
        f.pageTop = Math.max(0, controls.getContentOffset());
        float bar = controls.getControlsPosition() == ControlsPosition.BOTTOM
                ? controls.getBottomControlsHeight()
                : 0;
        f.pageHeight = Math.max(1, height - f.pageTop - bar);
        f.s = clampedSw();
        float s1 = clamp(f.s, 0, 1);
        f.scale = 1 - 0.42f * f.s;
        f.pitch = pitch(f.s);
        f.radius = 30 * s1 * f.unit;
        // The prototype scales about 50% / 44% of the view below the status bar.
        f.originX = f.width / 2;
        f.originY = 0.44f * (height - f.pageTop);
        return f;
    }

    /** {x, y, alpha} of a card's top left corner on screen, or null when off screen. */
    private float @Nullable [] cardGeometry(Frame f, int i, Card card) {
        float x = (i + card.shift.x - mPos.x) * f.pitch;
        if (Math.abs(x) >= f.width * 1.25f) return null;
        float y = (-36 * f.s + card.lift.x) * f.unit;
        float alpha = card.lift.x < 0 ? Math.max(0, 1 + card.lift.x / 520) : 1;
        if (alpha <= 0) return null;
        return new float[] {
            x + f.originX * (1 - f.scale), f.pageTop + y + f.originY * (1 - f.scale), alpha
        };
    }

    // ---------------------------------------------------------------------------------------
    // Titles and header (Android views over the compositor).

    private static final float LABEL_SCALE = 0.58f; // Text is laid out at the switcher's scale.
    // Cards drawn at once: up to five across at the switcher's scale, one more mid-shift.
    private static final int LABELS = 6;

    private FrameLayout createOverlay(Context context) {
        FrameLayout overlay = new FrameLayout(context);
        overlay.setLayoutParams(
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay.setClickable(false);
        overlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        float u = unit();
        TextView header = new TextView(context);
        header.setTextColor(Color.WHITE);
        header.setTextSize(TypedValue.COMPLEX_UNIT_PX, 14 * u);
        header.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        header.setGravity(Gravity.CENTER);
        header.setLetterSpacing(0.02f);
        int padH = Math.round(14 * u);
        int padV = Math.round(5 * u);
        header.setPadding(padH, padV, padH, padV);
        FrameLayout.LayoutParams headerLp =
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.TOP;
        overlay.addView(header, headerLp);
        mHeader = header;
        mLabels.clear();
        for (int i = 0; i < LABELS; i++) {
            LinearLayout root = new LinearLayout(context);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView title = new TextView(context);
            title.setTextColor(Color.WHITE);
            title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 25 * u * LABEL_SCALE);
            title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView domain = new TextView(context);
            domain.setTextColor(Color.argb(140, 255, 255, 255));
            domain.setTextSize(TypedValue.COMPLEX_UNIT_PX, 25 * 0.76f * u * LABEL_SCALE);
            domain.setSingleLine(true);
            domain.setEllipsize(TextUtils.TruncateAt.END);
            domain.setGravity(Gravity.CENTER_HORIZONTAL);
            domain.setPadding(0, Math.round(25 * 0.76f * 0.2f * u * LABEL_SCALE), 0, 0);
            root.addView(title);
            root.addView(domain);
            int width = Math.round((widthPx() + 80 * u) * LABEL_SCALE);
            overlay.addView(
                    root,
                    new FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.setPivotX(width / 2f);
            root.setPivotY(0);
            mLabels.add(new Label(root, title, domain));
        }
        return overlay;
    }

    private void updateViews() {
        ensureOverlay();
        FrameLayout overlay = mOverlay;
        TextView header = mHeader;
        if (overlay == null || header == null || overlay.getParent() == null) return;
        Frame f = frame();
        mViewportTop = 0;
        if (mHost instanceof View compositor && mContainer != null) {
            compositor.getLocationInWindow(mLocation);
            int compositorTop = mLocation[1];
            mContainer.getLocationInWindow(mLocation);
            mViewportTop = compositorTop - mLocation[1];
        }
        float labelAlpha = clamp(f.s * 1.5f - 0.4f, 0, 1);

        int n = mCards.size();
        if (n == 0) {
            header.setAlpha(0f);
        } else {
            String count = n == 1 ? "1 tab" : n + " tabs";
            if (!count.contentEquals(header.getText())) header.setText(count);
            float headerFade = 1f;
            if (n == 1 && mCards.get(0).lift.x < 0) {
                headerFade = Math.max(0f, 1f + mCards.get(0).lift.x / 520f);
            }
            header.setAlpha(clamp(f.s * 1.6f - 0.5f, 0, 1) * headerFade);
        }
        header.setTranslationY(mViewportTop + f.pageTop + 22 * f.unit);

        int used = 0;
        if (labelAlpha > 0) {
            for (int i = 0; i < mCards.size() && used < mLabels.size(); i++) {
                Card card = mCards.get(i);
                float[] g = cardGeometry(f, i, card);
                if (g == null) continue;
                // Off-screen cards are skipped, so the labels go to the ones in view.
                if (g[0] + f.width * f.scale < 0 || g[0] > f.width) continue;
                Label label = mLabels.get(used++);
                bindLabel(label, card);
                float labelScale = f.scale / LABEL_SCALE;
                float centreX = g[0] + f.width * f.scale / 2;
                float top = g[1] + f.pageHeight * f.scale + 22 * f.unit * f.scale;
                label.root.setScaleX(labelScale);
                label.root.setScaleY(labelScale);
                label.root.setTranslationX(centreX - label.root.getLayoutParams().width / 2f);
                label.root.setTranslationY(mViewportTop + top);
                label.root.setAlpha(labelAlpha * g[2]);
                label.root.setVisibility(View.VISIBLE);
            }
        }
        for (int i = used; i < mLabels.size(); i++) mLabels.get(i).root.setVisibility(View.GONE);
    }

    private void bindLabel(Label label, Card card) {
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
        if (card.incognito) domain = domain.isEmpty() ? "Incognito" : "Incognito · " + domain;
        if (!title.contentEquals(label.title.getText())) label.title.setText(title);
        if (!domain.contentEquals(label.domain.getText())) label.domain.setText(domain);
        label.domain.setVisibility(domain.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // ---------------------------------------------------------------------------------------
    // Card input (touches on the compositor while the switcher shows).

    private final class CardFilter extends EventFilter {
        int mMode = MODE_NONE;
        private boolean mDown;
        private boolean mDecided;
        /** The finger stopped a running scroll; the gesture is not decided yet. */
        private boolean mCaught;
        private float mX0;
        private float mY0;
        private float mBx;
        private float mBy;
        private float mP0;
        private float mS0;
        private float mL0;
        private @Nullable Card mCard;
        /** The card is past the close line (for the haptic tick when that changes). */
        private boolean mPastClose;
        /** The one finger that drives the gesture; a second finger is ignored. */
        private int mPointerId = MotionEvent.INVALID_POINTER_ID;
        private @Nullable VelocityTracker mTracker;
        private final float mSlop;

        CardFilter(Context context) {
            super(context, /* autoOffset= */ false);
            mSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        void reset() {
            mMode = MODE_NONE;
            mDown = false;
            mCaught = false;
            mCard = null;
            mPastClose = false;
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
            if (!isActive() || isStartingToHide()) {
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
                // The driving finger lifting ends the gesture, even with another still down.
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
            // Catch a running scroll where the finger lands. Unlike the prototype (which makes
            // this a sideways drag), the gesture is still decided by direction, so pushing a card
            // up while the row is still settling closes it instead of being swallowed.
            if (!mPos.atRest()) {
                mCaught = true;
                mPos.set(mPos.x);
            }
            requestUpdate();
        }

        private void decide(float dx, float dy) {
            mDecided = true;
            boolean horizontal = Math.abs(dx) > Math.abs(dy);
            if (horizontal) {
                mMode = MODE_TABS;
                mP0 = mPos.x;
                mPos.set(mPos.x);
            } else if (dy < 0 && (mSw.atRest() || (mSw.t >= 0.5f && mSw.x >= 0.35f))) {
                // Allow closing on the very first upward swipe once the switcher is committed to
                // opening, without waiting ~700ms for mSw's spring tail to settle to eps == 0.001.
                if (!mSw.atRest()) mSw.to(1f);
                int i = cardAt(mX0);
                if (mCaught) mPos.to(Math.round(mPos.x));
                if (i >= 0 && i < mCards.size() && !mCards.get(i).closing) {
                    mMode = MODE_CLOSE;
                    mCard = mCards.get(i);
                    mL0 = mCard.lift.x;
                }
            } else {
                // Down on a card (or catching the page on its way in or out): drive the switch.
                if (dy > 0) {
                    int i = cardAt(mX0);
                    if (i >= 0 && i < mCards.size()) mPos.to(i);
                }
                mMode = MODE_SW;
                mS0 = mSw.x;
                mSw.set(mSw.x);
            }
        }

        private void move(float x, float y) {
            if (!mDecided) {
                float dx = x - mX0;
                float dy = y - mY0;
                if (Math.hypot(dx, dy) < mSlop) return;
                decide(dx, dy);
                mBx = x;
                mBy = y;
            }
            float u = unit();
            switch (mMode) {
                case MODE_TABS:
                    dragTabs(mP0, x - mBx);
                    break;
                case MODE_SW:
                    mSw.set(clamp(mS0 - (y - mBy) / u / SWITCH_TRAVEL, -0.06f, 1.08f));
                    break;
                case MODE_CLOSE:
                    if (mCard != null) {
                        float l = mL0 + (y - mBy) / u;
                        if (l > 0) l *= 0.25f;
                        mCard.lift.set(l);
                        boolean past = l < -CLOSE_LIFT;
                        if (past != mPastClose) {
                            mPastClose = past;
                            if (past) {
                                BoneHaptics.armed(hapticView());
                            } else {
                                BoneHaptics.disarmed(hapticView());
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
            reset();
            float u = unit();
            if (!mDecided) {
                if (caught) {
                    // A tap on a moving row only stops it.
                    mPos.to(Math.round(mPos.x));
                } else if (!cancelled) {
                    // Tap: open the card under the finger.
                    openCard(cardAt(x), 0);
                }
                return;
            }
            switch (mode) {
                case MODE_TABS:
                    releaseTabs(vx, mP0);
                    break;
                case MODE_SW:
                    releaseSw(vy);
                    break;
                case MODE_CLOSE:
                    if (card != null) {
                        float vyU = vy / u;
                        if (!cancelled && (card.lift.x < -CLOSE_LIFT || vyU < -700)) {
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
}
