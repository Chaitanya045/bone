// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Color;
import android.view.View;
import android.widget.TextView;

import org.chromium.base.Callback;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.R;
import org.chromium.chrome.browser.ActivityTabProvider;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.compositor.layouts.LayoutManagerImpl;
import org.chromium.chrome.browser.incognito.IncognitoUtils;
import org.chromium.chrome.browser.layouts.LayoutStateProvider.LayoutStateObserver;
import org.chromium.chrome.browser.layouts.LayoutType;
import org.chromium.chrome.browser.lifecycle.DestroyObserver;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.settings.SettingsNavigationFactory;
import org.chromium.chrome.browser.share.ShareDelegate;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab.TabCreationState;
import org.chromium.chrome.browser.tab.TabLaunchType;
import org.chromium.chrome.browser.tab.TabSelectionType;
import org.chromium.chrome.browser.tabmodel.TabClosureParams;
import org.chromium.chrome.browser.tabmodel.TabModel;
import org.chromium.chrome.browser.tabmodel.TabModelObserver;
import org.chromium.chrome.browser.tabmodel.TabModelSelector;
import org.chromium.chrome.browser.tabmodel.TabModelUtils;
import org.chromium.chrome.browser.toolbar.ControlContainer;
import org.chromium.chrome.browser.ui.RootUiCoordinator;
import org.chromium.chrome.browser.ui.messages.snackbar.Snackbar;
import org.chromium.chrome.browser.ui.messages.snackbar.SnackbarManager.SnackbarController;
import org.chromium.chrome.browser.ui.system.StatusBarColorController;
import org.chromium.components.browser_ui.site_settings.WebsitePreferenceBridge;
import org.chromium.components.browser_ui.widget.gesture.SwipeGestureListener.SwipeHandler;
import org.chromium.components.browser_ui.widget.scrim.ScrimManager;
import org.chromium.components.content_settings.ContentSetting;
import org.chromium.components.content_settings.ContentSettingsType;
import org.chromium.components.embedder_support.util.UrlUtilities;
import org.chromium.components.security_state.ConnectionSecurityLevel;
import org.chromium.components.security_state.SecurityStateModel;
import org.chromium.content_public.browser.GestureListenerManager;
import org.chromium.content_public.browser.GestureStateListener;
import org.chromium.content_public.browser.LoadUrlParams;
import org.chromium.content_public.browser.NavigationController;
import org.chromium.content_public.browser.NavigationEntry;
import org.chromium.content_public.browser.NavigationHandle;
import org.chromium.content_public.browser.WebContents;
import org.chromium.ui.base.Clipboard;
import org.chromium.ui.base.PageTransition;
import org.chromium.url.GURL;

import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * Wires Bone's v2 bottom chrome ({@link BoneChromeView} / {@link BoneDockView}), 120Hz search
 * controller ({@link BoneSearchController}), proactive thumbnail cache ({@link BoneThumbnails}),
 * and empty-state lifecycle to one {@link ChromeActivity}.
 *
 * <p>Attached once from {@code ChromeActivity.initializeCompositorContent()}. Tablets never
 * register a {@code ToolbarPhone} in {@link BoneBar}, so {@link #attach} returns early there.
 */
@NullMarked
public final class BoneBrowser {
    private static final String EMPTY_STATE_URL = "chrome-native://newtab/";
    private static final long SETTLED_CAPTURE_DELAY_MS = 350;

    private static final WeakHashMap<Activity, BoneBrowser> sBrowsers = new WeakHashMap<>();

    private final ChromeActivity mActivity;
    private final LayoutManagerImpl mLayouts;
    private final View mToolbar;
    private final ActivityTabProvider mTabProvider;
    private final RootUiCoordinator mRoot;
    private final List<Runnable> mOnDestroy = new ArrayList<>();

    private @Nullable BoneChromeView mChromeView;
    private @Nullable BoneSearchController mSearch;
    private @Nullable BoneQrSheet mQrSheet;
    private @Nullable BoneControlCenter mControlCenter;
    private @Nullable BoneMenu mActiveMenu;
    private @Nullable GestureListenerManager mScrollManager;
    private boolean mSwitcherStatusDark;
    private int mLastPreviewTabId = Tab.INVALID_TAB_ID;
    private int mLastSlideIncomingId = Tab.INVALID_TAB_ID;
    private BoneDockView.@Nullable TabPreview mLastSlidePreview;
    private final Runnable mPinsListener = this::onPinsChanged;
    private final Runnable mAccentListener = this::onAccentChanged;

    private void onAccentChanged() {
        mToolbar.post(
                () -> {
                    if (mActivity.isActivityFinishingOrDestroyed()) return;
                    if (mChromeView != null) mChromeView.refreshAccent();
                });
    }

    private void onPinsChanged() {
        mToolbar.post(
                () -> {
                    if (mActivity.isActivityFinishingOrDestroyed()) return;
                    updateChrome();
                    updateTabCount();
                });
    }

    private final GestureStateListener mScrollListener =
            new GestureStateListener() {
                @Override
                public void onScrollStarted(
                        int scrollOffsetY, int scrollExtentY, boolean isDirectionUp) {
                    if (mChromeView == null) return;
                    if (!isDirectionUp && scrollOffsetY > 0) {
                        mChromeView.setScrollCollapsed(true);
                    } else if (isDirectionUp) {
                        mChromeView.setScrollCollapsed(false);
                    }
                }

                @Override
                public void onVerticalScrollDirectionChanged(
                        boolean directionUp, float currentScrollRatio) {
                    if (mChromeView == null) return;
                    mChromeView.setScrollCollapsed(!directionUp && currentScrollRatio > 0.01f);
                }

                @Override
                public void onScrollEnded(int scrollOffsetY, int scrollExtentY) {
                    if (mChromeView != null && scrollOffsetY <= 24) {
                        mChromeView.setScrollCollapsed(false);
                    }
                }

                @Override
                public void onFlingEndGesture(int scrollOffsetY, int scrollExtentY) {
                    if (mChromeView != null && scrollOffsetY <= 24) {
                        mChromeView.setScrollCollapsed(false);
                    }
                }

                @Override
                public void onDestroyed() {
                    mScrollManager = null;
                }
            };

    private final Runnable mSettledCapture = this::runSettledCapture;

    private void runSettledCapture() {
        if (mActivity.isActivityFinishingOrDestroyed()) return;
        if (mSearch != null && mSearch.isOpen()) return;
        if (mLayouts.getActiveLayoutType() != LayoutType.BROWSING) return;
        Tab tab = currentTab();
        BoneThumbnails.capture(mActivity.getTabContentManager(), tab);
        if (mActivity.areTabModelsInitialized()) {
            BoneThumbnails.prewarmNeighbors(
                    mActivity.getTabContentManager(), mActivity.getTabModelSelector(), tab);
        }
    }

    private BoneBrowser(
            ChromeActivity activity,
            LayoutManagerImpl layouts,
            View toolbar,
            RootUiCoordinator root) {
        mActivity = activity;
        mLayouts = layouts;
        mToolbar = toolbar;
        mRoot = root;
        mTabProvider = activity.getActivityTabProvider();
    }

    public static void attach(
            ChromeActivity activity,
            LayoutManagerImpl layoutManager,
            View urlBar,
            @Nullable ControlContainer controlContainer,
            @Nullable SwipeHandler swipeHandler,
            RootUiCoordinator root) {
        if (controlContainer == null || !BoneBar.isInstalledIn(activity)) return;
        View controls = controlContainer.getView();
        View toolbar = controls.findViewById(R.id.toolbar);
        if (toolbar == null) return;
        BoneBrowser browser = new BoneBrowser(activity, layoutManager, toolbar, root);
        sBrowsers.put(activity, browser);
        browser.init(controls, urlBar, swipeHandler);
    }

    private void init(View controls, View urlBar, @Nullable SwipeHandler swipeHandler) {
        mActivity
                .getLifecycleDispatcher()
                .register(
                        new DestroyObserver() {
                            @Override
                            public void onDestroy() {
                                mToolbar.removeCallbacks(mSettledCapture);
                                detachScrollListener();
                                if (mQrSheet != null) {
                                    mQrSheet.dismiss();
                                    mQrSheet = null;
                                }
                                if (mControlCenter != null) {
                                    mControlCenter.dismiss();
                                    mControlCenter = null;
                                }
                                BonePinStore.removeListener(mPinsListener);
                                BoneAccent.removeListener(mAccentListener);
                                dismissActiveMenu();
                                BoneBar.setColorListener(mToolbar, null);
                                BoneBar.unregisterToolbar(mToolbar);
                                BoneSwitcherLayout.setProgressListener(mLayouts, null);
                                if (mSearch != null) mSearch.destroy();
                                for (Runnable undo : mOnDestroy) undo.run();
                                mOnDestroy.clear();
                                sBrowsers.remove(mActivity);
                            }
                        });

        // Hide upstream's toolbar hairline and stock progress bar permanently on Bone phones
        // (BoneDockView renders its own integrated loading line inside the floating pill).
        View hairline = controls.findViewById(R.id.toolbar_hairline);
        if (hairline != null) hairline.setVisibility(View.GONE);
        View stockProgress = mActivity.findViewById(R.id.toolbar_progress_bar);
        if (stockProgress != null) {
            stockProgress.setAlpha(0f);
            stockProgress.setScaleY(0f);
            stockProgress.setVisibility(View.GONE);
            if (stockProgress.getParent() instanceof View progressParent) {
                progressParent.setAlpha(0f);
                progressParent.setScaleY(0f);
            }
        }

        TextView urlText = urlBar instanceof TextView tv ? tv : null;
        mChromeView =
                BoneChromeView.attach(
                        new BoneChromeView.Host() {
                            @Override
                            public String label() {
                                Tab tab = displayTab();
                                if (tab == null) return "";
                                String direct = labelForTab(tab);
                                if (!direct.isEmpty() || isEmptyState(tab)) {
                                    return direct;
                                }
                                if (tab == mTabProvider.get()
                                        && mLayouts.getActiveLayoutType() == LayoutType.BROWSING
                                        && urlText != null) {
                                    return urlText.getText().toString();
                                }
                                return "";
                            }

                            @Override
                            public boolean hasPage() {
                                return displayTab() != null;
                            }

                            @Override
                            public int security() {
                                return pillSecurity(displayTab());
                            }

                            @Override
                            public boolean isAdShieldActive() {
                                return isSiteAdShieldActive(displayTab());
                            }

                            @Override
                            public boolean isCurrentTabPinned() {
                                return BonePinStore.isTabPinned(displayTab());
                            }

                            @Override
                            public BoneDockView.@Nullable TabPreview adjacentTab(int indexDelta) {
                                if (!mActivity.areTabModelsInitialized()) return null;
                                TabModel model =
                                        mActivity.getTabModelSelector().getCurrentModel();
                                if (model == null) return null;
                                int from = model.index();
                                if (from == TabModel.INVALID_TAB_INDEX) return null;
                                int to = from + indexDelta;
                                if (to < 0 || to >= model.getCount()) return null;
                                return tabPreviewFor(model.getTabAt(to));
                            }

                            @Override
                            public void onDomainTap() {
                                openSearch(/* newTab= */ false, null);
                            }

                            @Override
                            public boolean onDomainLongPress(View anchor) {
                                if (mChromeView != null) showAddressMenu(mChromeView);
                                return true;
                            }

                            @Override
                            public void onNav() {
                                navigate();
                            }

                            @Override
                            public boolean onNavLongPress(View anchor) {
                                return showNavMenu(anchor);
                            }

                            @Override
                            public void onTabs() {
                                toggleSwitcher();
                            }

                            @Override
                            public boolean onTabsLongPress(View anchor) {
                                return showTabsMenu(anchor);
                            }

                            @Override
                            public void onPlus() {
                                openSearch(/* newTab= */ true, null);
                            }

                            @Override
                            public boolean onPlusLongPress(View anchor) {
                                return showPlusMenu(anchor);
                            }

                            @Override
                            public void onScan() {
                                openQrScanner();
                            }

                            @Override
                            public void onMenu(View anchor) {
                                openControlCenter();
                            }

                            @Override
                            public boolean onMenuLongPress(View anchor) {
                                return showQuickMenu(anchor);
                            }
                        },
                        mToolbar,
                        controls,
                        mActivity.getBrowserControlsManager(),
                        mActivity.getFullscreenManager(),
                        mLayouts,
                        mActivity.getCompositorViewHolderSupplier().get(),
                        swipeHandler);
        if (mChromeView == null) return;

        mSearch =
                new BoneSearchController(
                        mActivity, mLayouts, mToolbar, controls, urlBar, mChromeView);
        mSearch.attach();

        BoneBar.setColorListener(mToolbar, this::syncDockTheme);
        syncDockTheme();
        BonePinStore.addListener(mPinsListener);
        BoneAccent.addListener(mAccentListener);

        BoneSwitcherLayout.setProgressListener(mLayouts, this::onSwitcherProgress);

        if (urlText != null) {
            android.text.TextWatcher watcher =
                    new android.text.TextWatcher() {
                        @Override
                        public void beforeTextChanged(
                                CharSequence s, int start, int count, int after) {}

                        @Override
                        public void onTextChanged(
                                CharSequence s, int start, int before, int count) {}

                        @Override
                        public void afterTextChanged(android.text.Editable s) {
                            updateChrome();
                        }
                    };
            urlText.addTextChangedListener(watcher);
            mOnDestroy.add(() -> urlText.removeTextChangedListener(watcher));
        }

        ActivityTabProvider.ActivityTabTabObserver tabObserver =
                new ActivityTabProvider.ActivityTabTabObserver(
                        mTabProvider, /* shouldTrigger= */ true) {
                    @Override
                    protected void onObservingDifferentTab(@Nullable Tab tab) {
                        dismissControlCenter();
                        attachScrollListener(tab);
                        if (mChromeView != null) {
                            if (tab != null
                                    && mLayouts.getActiveLayoutType() != LayoutType.TOOLBAR_SWIPE) {
                                mChromeView.clearTabSwipe();
                            }
                            mChromeView.clearManualHide();
                            mChromeView.resetScrollCollapse();
                        }
                        syncLoadProgress(tab);
                        updateNav();
                        updateChrome();
                        syncDockTheme();
                        scheduleSettledCapture();
                    }

                    @Override
                    public void onContentChanged(Tab tab) {
                        attachScrollListener(tab);
                        if (mChromeView != null) mChromeView.resetScrollCollapse();
                        syncLoadProgress(tab);
                        syncDockTheme();
                    }

                    @Override
                    public void onPageLoadStarted(Tab tab, GURL url) {
                        if (mChromeView != null) {
                            mChromeView.resetScrollCollapse();
                            mChromeView.setLoadProgress(
                                    true, Math.max(0.08f, safeLoadProgress(tab)));
                        }
                        updateNav();
                        updateChrome();
                    }

                    @Override
                    public void onLoadStarted(Tab tab, boolean toDifferentDocument) {
                        if (mChromeView != null && toDifferentDocument) {
                            mChromeView.resetScrollCollapse();
                            mChromeView.setLoadProgress(
                                    true, Math.max(0.08f, safeLoadProgress(tab)));
                        }
                        updateNav();
                        updateChrome();
                    }

                    @Override
                    public void onLoadProgressChanged(Tab tab, float progress) {
                        if (mChromeView != null) {
                            mChromeView.setLoadProgress(tab.isLoading(), progress);
                        }
                    }

                    @Override
                    public void onLoadStopped(Tab tab, boolean toDifferentDocument) {
                        if (mChromeView != null) {
                            mChromeView.setLoadProgress(false, 1f);
                        }
                        updateNav();
                        updateChrome();
                        scheduleSettledCapture();
                    }

                    @Override
                    public void onUrlUpdated(Tab tab) {
                        updateNav();
                        updateChrome();
                    }

                    @Override
                    public void onNavigationEntriesDeleted(Tab tab) {
                        updateNav();
                    }

                    @Override
                    public void onSSLStateUpdated(Tab tab) {
                        updateChrome();
                    }

                    @Override
                    public void onTitleUpdated(Tab tab) {
                        if (tab.isNativePage()) updateChrome();
                    }

                    @Override
                    public void onDidFinishNavigationInPrimaryMainFrame(
                            Tab tab, NavigationHandle navigation) {
                        if (navigation.hasCommitted()) {
                            dropEmptyStateEntry(tab);
                            if (mChromeView != null) mChromeView.resetScrollCollapse();
                        }
                        attachScrollListener(tab);
                        syncLoadProgress(tab);
                        updateNav();
                        updateChrome();
                        syncDockTheme();
                        updateTabCount();
                        scheduleSettledCapture();
                    }
                };
        mOnDestroy.add(tabObserver::destroy);

        LayoutStateObserver layoutObserver =
                new LayoutStateObserver() {
                    @Override
                    public void onStartedShowing(@LayoutType int layoutType) {
                        if (layoutType != LayoutType.BROWSING) {
                            dismissControlCenter();
                            if (mSearch != null) mSearch.cancelPendingSearch();
                        }
                        if (layoutType == LayoutType.TOOLBAR_SWIPE) {
                            BoneThumbnails.capture(mActivity.getTabContentManager(), currentTab());
                            if (mChromeView != null) mChromeView.resetScrollCollapse();
                        }
                        updateNav();
                    }

                    @Override
                    public void onStartedHiding(@LayoutType int layoutType) {
                        if (layoutType == LayoutType.BONE_SWITCHER) {
                            setSwitcherStatusBar(false);
                        }
                    }

                    @Override
                    public void onFinishedShowing(@LayoutType int layoutType) {
                        if (layoutType == LayoutType.BROWSING) {
                            onSwitcherProgress(0f);
                            scheduleSettledCapture();
                        } else if (layoutType == LayoutType.BONE_SWITCHER) {
                            setSwitcherStatusBar(true);
                        }
                        updateNav();
                    }
                };
        mLayouts.addObserver(layoutObserver);
        mOnDestroy.add(() -> mLayouts.removeObserver(layoutObserver));

        TabModelSelector selector = mActivity.getTabModelSelector();
        Callback<Integer> countChanged = ignored -> mToolbar.post(this::updateTabCount);
        for (TabModel model : selector.getModels()) {
            model.getTabCountSupplier().addSyncObserverAndPostIfNonNull(countChanged);
            mOnDestroy.add(() -> model.getTabCountSupplier().removeObserver(countChanged));

            TabModelObserver modelObserver =
                    new TabModelObserver() {
                        @Override
                        public void didAddTab(
                                Tab tab,
                                @TabLaunchType int type,
                                @TabCreationState int creationState,
                                boolean markedForSelection) {
                            if (type == TabLaunchType.FROM_RESTORE) return;
                            Tab previous = model.getTabAt(model.index());
                            mToolbar.post(
                                    () ->
                                            TabModelUtils.runOnTabStateInitialized(
                                                    selector,
                                                    unused ->
                                                            settleAddedTab(
                                                                    model, tab, type, previous)));
                        }

                        @Override
                        public void tabClosureUndone(Tab tab) {
                            mToolbar.post(
                                    () -> {
                                        if (mActivity.isActivityFinishingOrDestroyed()) return;
                                        closeEmptyStates(model, tab);
                                        updateTabCount();
                                    });
                        }

                        @Override
                        public void tabRemoved(Tab tab) {
                            BonePinStore.onTabRemoved(tab.getId());
                            mToolbar.post(BoneBrowser.this::updateTabCount);
                        }
                    };
            model.addObserver(modelObserver);
            mOnDestroy.add(() -> model.removeObserver(modelObserver));
        }

        updateTabCount();
        updateNav();
        TabModelUtils.runOnTabStateInitialized(
                selector, unused -> mToolbar.post(() -> settleStartup(selector)));
    }

    private void updateChrome() {
        if (mChromeView != null) mChromeView.update();
    }

    private void attachScrollListener(@Nullable Tab tab) {
        WebContents contents = tab != null ? tab.getWebContents() : null;
        GestureListenerManager next =
                contents != null ? GestureListenerManager.fromWebContents(contents) : null;
        if (next == mScrollManager) return;
        detachScrollListener();
        if (next != null) {
            next.addListener(mScrollListener);
            mScrollManager = next;
        }
    }

    private void detachScrollListener() {
        if (mScrollManager != null) {
            mScrollManager.removeListener(mScrollListener);
            mScrollManager = null;
        }
    }

    private void syncDockTheme() {
        if (mChromeView == null) return;
        Tab tab = displayTab();
        boolean incognito = tab != null && tab.isIncognitoBranded();
        boolean nightMode =
                (mActivity.getResources().getConfiguration().uiMode
                                & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
        if (incognito) {
            mChromeView.setThemeColors(BoneDockView.PRIVATE_GLASS, true);
            return;
        }
        int upstream =
                tab == mTabProvider.get()
                                && mLayouts.getActiveLayoutType() == LayoutType.BROWSING
                        ? BoneBar.pillColor(mToolbar)
                        : Color.TRANSPARENT;
        // Only adopt upstream's colour when it is substantially opaque (e.g. a real page
        // theme-color); translucent tints like 0x1F000000 on empty states fall back to clean
        // light/dark frosted glass so icon contrast is always crisp.
        if (Color.alpha(upstream) >= 220 && (tab == null || !isEmptyState(tab))) {
            mChromeView.setThemeColors(upstream, false);
        } else {
            mChromeView.setThemeColors(
                    nightMode ? BoneDockView.DARK_GLASS : BoneDockView.LIGHT_GLASS, false);
        }
    }

    private BoneDockView.@Nullable TabPreview tabPreviewFor(@Nullable Tab tab) {
        if (tab == null || tab.isDestroyed() || tab.isClosing()) return null;
        String lbl = labelForTab(tab);
        int sec = lbl.isEmpty() ? BoneChromeView.SECURITY_OK : pillSecurity(tab);
        return new BoneDockView.TabPreview(
                lbl,
                true,
                sec,
                isSiteAdShieldActive(tab),
                BonePinStore.isTabPinned(tab));
    }

    private void onSwitcherProgress(float sw) {
        BoneSwitcherLayout.DomainSlide slide = BoneSwitcherLayout.domainSlide(mLayouts);
        int previewId = slide != null ? slide.baseTabId : Tab.INVALID_TAB_ID;
        if (previewId != mLastPreviewTabId) {
            mLastPreviewTabId = previewId;
            syncDockTheme();
            updateChrome();
        }
        if (mChromeView != null) {
            if (slide != null) {
                BoneDockView.TabPreview incoming = null;
                if (slide.incomingTabId != Tab.INVALID_TAB_ID
                        && mActivity.areTabModelsInitialized()) {
                    if (slide.incomingTabId != mLastSlideIncomingId || mLastSlidePreview == null) {
                        mLastSlideIncomingId = slide.incomingTabId;
                        mLastSlidePreview =
                                tabPreviewFor(
                                        mActivity
                                                .getTabModelSelector()
                                                .getTabById(slide.incomingTabId));
                    }
                    incoming = mLastSlidePreview;
                } else {
                    mLastSlideIncomingId = Tab.INVALID_TAB_ID;
                    mLastSlidePreview = null;
                }
                mChromeView.setSwitcherDomainSlide(slide.progress, incoming);
            } else {
                mLastSlideIncomingId = Tab.INVALID_TAB_ID;
                mLastSlidePreview = null;
                mChromeView.clearSwitcherDomainSlide();
            }
            BoneSwitcherLayout.DockMotion motion =
                    sw > 0.001f ? BoneSwitcherLayout.dockMotion(mLayouts) : null;
            if (motion != null) {
                mChromeView.setSwitcherMotion(
                        motion.sw, motion.cardBottomDeltaY, motion.cardScale, motion.followX);
            } else {
                mChromeView.setSwitcherMotion(0f, 0f, 1f, 0f);
            }
        }
        setSwitcherStatusBar(sw > 0.35f);
    }

    /**
     * Resolves the tab whose metadata should be displayed in the bottom browsing dock: while the
     * switcher is active or dragging a card into fullscreen, tracks the focused switcher card so
     * the incoming tab's URL and theme appear on frame 0 instead of flashing the old tab's URL.
     */
    private @Nullable Tab displayTab() {
        int previewId = BoneSwitcherLayout.previewTabId(mLayouts);
        if (previewId != Tab.INVALID_TAB_ID && mActivity.areTabModelsInitialized()) {
            Tab preview = mActivity.getTabModelSelector().getTabById(previewId);
            if (preview != null && !preview.isDestroyed() && !preview.isClosing()) {
                return preview;
            }
        }
        return currentTab();
    }

    private void setSwitcherStatusBar(boolean dark) {
        if (dark == mSwitcherStatusDark) return;
        mSwitcherStatusDark = dark;
        StatusBarColorController statusBar = mRoot.getStatusBarColorController();
        if (dark) {
            statusBar.onScrimColorChanged(BoneSwitcherLayout.BACKGROUND);
        } else {
            ScrimManager scrims = mRoot.getScrimManagerSupplier().get();
            Integer scrim = scrims != null ? scrims.getStatusBarColorSupplier().get() : null;
            statusBar.onScrimColorChanged(scrim != null ? scrim : Color.TRANSPARENT);
        }
    }

    private void scheduleSettledCapture() {
        mToolbar.removeCallbacks(mSettledCapture);
        mToolbar.postDelayed(mSettledCapture, SETTLED_CAPTURE_DELAY_MS);
    }

    private void updateTabCount() {
        if (mChromeView == null
                || mActivity.isActivityFinishingOrDestroyed()
                || !mActivity.areTabModelsInitialized()) {
            return;
        }
        int total = 0;
        for (TabModel model : mActivity.getTabModelSelector().getModels()) {
            for (int i = 0; i < model.getCount(); i++) {
                Tab tab = model.getTabAt(i);
                if (tab != null && !tab.isClosing() && !isEmptyState(tab)) total++;
            }
        }
        mChromeView.setTabCount(total);
    }

    private void syncLoadProgress(@Nullable Tab tab) {
        if (mChromeView == null) return;
        GURL pending = pendingOrVisibleUrl(tab);
        if (tab != null
                && !tab.isDestroyed()
                && tab.isLoading()
                && pending != null
                && !UrlUtilities.isNtpUrl(pending)) {
            mChromeView.setLoadProgress(true, Math.max(0.08f, safeLoadProgress(tab)));
        } else {
            mChromeView.setLoadProgress(false, 0f);
        }
    }

    /** Guards against TabImpl.getProgress() NPE when mWebContents is null during relaunch. */
    private static float safeLoadProgress(@Nullable Tab tab) {
        if (tab == null || tab.isDestroyed() || tab.getWebContents() == null) return 0f;
        return tab.getProgress();
    }

    private static @Nullable GURL pendingOrVisibleUrl(@Nullable Tab tab) {
        if (tab == null) return null;
        WebContents contents = tab.getWebContents();
        if (contents != null) {
            NavigationEntry pending = contents.getNavigationController().getPendingEntry();
            if (pending != null && pending.getUrl().isValid() && !pending.getUrl().isEmpty()) {
                return pending.getUrl();
            }
            GURL visible = contents.getVisibleUrl();
            if (visible != null && visible.isValid() && !visible.isEmpty()) {
                return visible;
            }
        }
        return tab.getUrl();
    }

    private static String displayHost(@Nullable GURL url) {
        if (url == null || !url.isValid() || url.isEmpty() || UrlUtilities.isNtpUrl(url)) {
            return "";
        }
        String host = url.getHost();
        if (host.startsWith("www.")) host = host.substring(4);
        return host;
    }

    private void updateNav() {
        if (mChromeView == null) return;
        Tab tab = currentTab();
        int layout = mLayouts.getActiveLayoutType();
        boolean onPage = layout == LayoutType.BROWSING || layout == LayoutType.TOOLBAR_SWIPE;
        GURL pending = pendingOrVisibleUrl(tab);
        if (tab == null || !onPage) {
            mChromeView.setNavState(BoneBar.NAV_RELOAD, /* enabled= */ false);
        } else if (tab.isLoading() && pending != null && !UrlUtilities.isNtpUrl(pending)) {
            mChromeView.setNavState(BoneBar.NAV_STOP, true);
        } else if (tab.isNativePage() || isEmptyState(tab)) {
            mChromeView.setNavState(BoneBar.NAV_RELOAD, /* enabled= */ false);
        } else if (tab.canGoForward()) {
            mChromeView.setNavState(BoneBar.NAV_FORWARD, true);
        } else {
            mChromeView.setNavState(BoneBar.NAV_RELOAD, true);
        }
    }

    private void navigate() {
        Tab tab = mTabProvider.get();
        if (tab == null) return;
        if (tab.isLoading()) {
            tab.stopLoading();
            updateNav();
            return;
        }
        if (isEmptyState(tab)) return;
        if (tab.canGoForward()) {
            tab.goForward();
        } else {
            tab.reload();
        }
        updateNav();
    }

    private boolean hasRealTabs() {
        if (!mActivity.areTabModelsInitialized()) return false;
        for (TabModel model : mActivity.getTabModelSelector().getModels()) {
            for (int i = 0; i < model.getCount(); i++) {
                Tab tab = model.getTabAt(i);
                if (tab != null && !tab.isClosing() && !isEmptyState(tab)) return true;
            }
        }
        return false;
    }

    private void toggleSwitcher() {
        if (mLayouts.getActiveLayoutType() == LayoutType.BONE_SWITCHER) {
            BoneSwitcherLayout.closeToCenteredCard(mLayouts);
        } else if (!hasRealTabs()) {
            openSearch(/* newTab= */ true, null);
        } else {
            BoneThumbnails.capture(mActivity.getTabContentManager(), currentTab());
            mLayouts.showLayout(LayoutType.BONE_SWITCHER, /* animate= */ true);
        }
    }

    private static String labelForTab(@Nullable Tab tab) {
        if (tab == null) return "";
        if (tab.isLoading()) {
            String pending = displayHost(pendingOrVisibleUrl(tab));
            if (!pending.isEmpty()) return pending;
        }
        if (isEmptyState(tab)) return "";
        if (tab.isNativePage() && !tab.getTitle().isEmpty()) {
            return tab.getTitle();
        }
        return displayHost(tab.getUrl());
    }

    private boolean isCurrentSiteAdShieldActive() {
        return isSiteAdShieldActive(currentTab());
    }

    private boolean isSiteAdShieldActive(@Nullable Tab tab) {
        if (tab == null || tab.isDestroyed() || tab.isClosing() || isEmptyState(tab) || tab.isNativePage()) {
            return true;
        }
        Profile profile = tab.getProfile();
        GURL url = tab.getUrl();
        if (profile == null || url == null || !url.isValid() || UrlUtilities.isNtpUrl(url)) {
            return true;
        }
        @ContentSetting
        int setting =
                WebsitePreferenceBridge.getContentSetting(
                        profile, ContentSettingsType.ADS, url, url);
        return setting != ContentSetting.ALLOW;
    }

    private void openQrScanner() {
        BoneQrScanner.show(
                mActivity,
                mActivity.getWindowAndroid(),
                BoneBrowser.this::openScanned);
    }

    private void dismissActiveMenu() {
        if (mActiveMenu != null) {
            mActiveMenu.dismiss();
            mActiveMenu = null;
        }
    }

    private void dismissControlCenter() {
        if (mControlCenter != null) {
            BoneControlCenter cc = mControlCenter;
            mControlCenter = null;
            cc.dismiss();
        }
        if (mChromeView != null) mChromeView.setControlCenterOpen(false);
    }

    private void openControlCenter() {
        if (mActivity.isActivityFinishingOrDestroyed()) return;
        dismissActiveMenu();
        dismissControlCenter();
        BoneDockView sourceDock = mChromeView != null ? mChromeView.dock() : null;
        mControlCenter =
                BoneControlCenter.show(
                        mActivity,
                        currentTab(),
                        sourceDock,
                        new BoneControlCenter.Host() {
                            @Override
                            public void onDockHandoff(boolean takenOver) {
                                if (mChromeView != null) {
                                    mChromeView.setControlCenterOpen(takenOver);
                                }
                            }

                            @Override
                            public void onPinsChanged() {
                                updateChrome();
                                updateTabCount();
                            }

                            @Override
                            public void onTabs() {
                                toggleSwitcher();
                            }

                            @Override
                            public void onDomainTap() {
                                openSearch(/* newTab= */ false, null);
                            }

                            @Override
                            public void onNav() {
                                navigate();
                            }

                            @Override
                            public void onPlus() {
                                openSearch(/* newTab= */ true, null);
                            }

                            @Override
                            public void onScanQr() {
                                openQrScanner();
                            }

                            @Override
                            public void onDismissed() {
                                mControlCenter = null;
                                if (mChromeView != null) mChromeView.setControlCenterOpen(false);
                            }
                        });
        if (mControlCenter == null && mChromeView != null) {
            mChromeView.setControlCenterOpen(false);
        }
    }

    private void openSearch(boolean newTab, @Nullable String text) {
        if (mSearch != null) mSearch.openSearch(newTab, text);
    }

    private @Nullable Tab currentTab() {
        if (!mActivity.areTabModelsInitialized()) return null;
        return mActivity.getTabModelSelector().getCurrentTab();
    }

    // ---------------------------------------------------------------------------------------
    // Static entry points from upstream hooks.

    public static void openSearchFrom(TabModelSelector selector) {
        for (BoneBrowser browser : sBrowsers.values()) {
            if (browser.mActivity.areTabModelsInitialized()
                    && browser.mActivity.getTabModelSelector() == selector) {
                browser.openSearch(/* newTab= */ true, null);
                return;
            }
        }
    }

    public static void openSearchFrom(TabModelSelector selector, boolean incognito) {
        if (selector.isTabStateInitialized()) {
            if (incognito) {
                Profile regular = selector.getModel(/* incognito= */ false).getProfile();
                if (regular == null || !IncognitoUtils.isIncognitoModeEnabled(regular)) {
                    return;
                }
                if (selector.getModel(/* incognito= */ true).getCount() == 0) {
                    // Create the first Private tab directly via TabCreator instead of
                    // R.id.new_incognito_tab_menu_id (which asserts non-null profile on an empty
                    // incognito model), then focus Search on it.
                    selector.selectModel(/* incognito= */ true);
                    selector.getTabCreatorManager()
                            .getTabCreator(/* incognito= */ true)
                            .launchUrl(EMPTY_STATE_URL, TabLaunchType.FROM_CHROME_UI);
                    openSearchFrom(selector);
                    return;
                }
                if (!selector.getCurrentModel().isIncognito()) {
                    selector.selectModel(/* incognito= */ true);
                }
            } else if (selector.getCurrentModel().isIncognito()) {
                selector.selectModel(/* incognito= */ false);
            }
        }
        openSearchFrom(selector);
    }

    public static void openScanFrom(TabModelSelector selector) {
        for (BoneBrowser browser : sBrowsers.values()) {
            if (browser.mActivity.areTabModelsInitialized()
                    && browser.mActivity.getTabModelSelector() == selector) {
                browser.openQrScanner();
                return;
            }
        }
    }

    public static void shareTabFrom(TabModelSelector selector, Tab tab) {
        for (BoneBrowser browser : sBrowsers.values()) {
            if (browser.mActivity.areTabModelsInitialized()
                    && browser.mActivity.getTabModelSelector() == selector
                    && !browser.mActivity.isActivityFinishingOrDestroyed()) {
                ShareDelegate share = browser.mActivity.getShareDelegateSupplier().get();
                if (share != null && !tab.isDestroyed()) {
                    share.share(
                            tab,
                            /* shareDirectly= */ false,
                            ShareDelegate.ShareOrigin.TOP_TOOLBAR);
                }
                return;
            }
        }
    }

    public static void showSnackbarFrom(
            TabModelSelector selector,
            String message,
            @Nullable String actionText,
            @Nullable Runnable onAction) {
        for (BoneBrowser browser : sBrowsers.values()) {
            if (browser.mActivity.areTabModelsInitialized()
                    && browser.mActivity.getTabModelSelector() == selector
                    && !browser.mActivity.isActivityFinishingOrDestroyed()) {
                Snackbar sb =
                        Snackbar.make(
                                        message,
                                        new SnackbarController() {
                                            @Override
                                            public void onAction(@Nullable Object actionData) {
                                                if (onAction != null) onAction.run();
                                            }
                                        },
                                        Snackbar.TYPE_ACTION,
                                        Snackbar.UMA_UNKNOWN)
                                .setDuration(actionText != null ? 3_500 : 2_000);
                if (actionText != null) sb.setAction(actionText, null);
                browser.mActivity.getSnackbarManager().showSnackbar(sb);
                return;
            }
        }
    }

    public static boolean searchInsteadOfNtp(Activity activity, boolean incognito) {
        BoneBrowser browser = sBrowsers.get(activity);
        if (browser == null || !browser.mActivity.areTabModelsInitialized()) return false;
        TabModelSelector selector = browser.mActivity.getTabModelSelector();
        if (!selector.isTabStateInitialized()) return false;
        TabModel model = selector.getModel(incognito);
        if (model.getCount() == 0) {
            if (incognito) browser.searchOnNextTab(model);
            return false;
        }
        if (selector.getCurrentModel().isIncognito() != incognito) selector.selectModel(incognito);
        if (selector.getCurrentTab() == null) return false;
        browser.openSearch(/* newTab= */ true, null);
        return true;
    }

    private void searchOnNextTab(TabModel model) {
        TabModelObserver observer =
                new TabModelObserver() {
                    @Override
                    public void didAddTab(
                            Tab tab,
                            @TabLaunchType int type,
                            @TabCreationState int creationState,
                            boolean markedForSelection) {
                        model.removeObserver(this);
                        mToolbar.post(
                                () -> {
                                    if (mActivity.isActivityFinishingOrDestroyed()) return;
                                    if (currentTab() == tab && isEmptyState(tab)) {
                                        openSearch(/* newTab= */ true, null);
                                    }
                                });
                    }
                };
        model.addObserver(observer);
        mOnDestroy.add(() -> model.removeObserver(observer));
    }

    // ---------------------------------------------------------------------------------------
    // QR scanner result, address long-press menu, and tab-count long-press menu.

    private void openScanned(String text) {
        if (mActivity.isActivityFinishingOrDestroyed()) return;
        if (mQrSheet != null) {
            mQrSheet.dismiss();
            mQrSheet = null;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            Snackbar empty =
                    Snackbar.make(
                                    "Empty QR code",
                                    new SnackbarController() {},
                                    Snackbar.TYPE_NOTIFICATION,
                                    Snackbar.UMA_UNKNOWN)
                            .setDuration(2_500);
            mActivity.getSnackbarManager().showSnackbar(empty);
            return;
        }
        Tab current = currentTab();
        TabModel model =
                mActivity.areTabModelsInitialized()
                        ? mActivity.getTabModelSelector().getCurrentModel()
                        : null;
        boolean emptyState = current != null && isEmptyState(current);
        mQrSheet =
                BoneQrSheet.show(
                        mActivity,
                        trimmed,
                        current,
                        model,
                        emptyState,
                        new BoneQrSheet.Host() {
                            @Override
                            public void openInNewTab(String url) {
                                openScannedLink(url);
                            }

                            @Override
                            public void openInCurrentTab(String url) {
                                openScannedInCurrentTab(url);
                            }

                            @Override
                            public void switchToTab(Tab tab) {
                                switchToScannedTab(tab);
                            }

                            @Override
                            public void openSearch(String query) {
                                mToolbar.post(() -> BoneBrowser.this.openSearch(true, query));
                            }

                            @Override
                            public void copyUrl(GURL url) {
                                Clipboard.getInstance().copyUrlToClipboard(url);
                            }

                            @Override
                            public void copyText(String label, String value, boolean sensitive) {
                                if (sensitive) {
                                    Clipboard.getInstance().setPassword(value);
                                } else {
                                    Clipboard.getInstance()
                                            .setText(label, value, /* notifyOnSuccess= */ false);
                                }
                            }

                            @Override
                            public void rescan() {
                                mToolbar.post(
                                        () ->
                                                BoneQrScanner.show(
                                                        mActivity,
                                                        mActivity.getWindowAndroid(),
                                                        BoneBrowser.this::openScanned));
                            }
                        });
    }

    private void leaveSwitcherIfShowing() {
        if (mLayouts.getActiveLayoutType() == LayoutType.BONE_SWITCHER) {
            mLayouts.showLayout(LayoutType.BROWSING, /* animate= */ true);
        }
    }

    private void openScannedLink(String link) {
        Tab tab = currentTab();
        if (tab == null) {
            if (!mActivity.areTabModelsInitialized()) return;
            leaveSwitcherIfShowing();
            mActivity.getTabModelSelector()
                    .openNewTab(
                            new LoadUrlParams(link, PageTransition.LINK),
                            TabLaunchType.FROM_CHROME_UI,
                            null,
                            mActivity.getTabModelSelector().isIncognitoSelected());
            return;
        }
        leaveSwitcherIfShowing();
        LoadUrlParams params = new LoadUrlParams(link, PageTransition.LINK);
        if (isEmptyState(tab)) {
            tab.loadUrl(params);
        } else {
            BoneThumbnails.capture(mActivity.getTabContentManager(), tab);
            mActivity.getTabModelSelector()
                    .openNewTab(params, TabLaunchType.FROM_CHROME_UI, tab, tab.isIncognitoBranded());
        }
    }

    private void openScannedInCurrentTab(String link) {
        Tab tab = currentTab();
        if (tab == null) {
            openScannedLink(link);
            return;
        }
        leaveSwitcherIfShowing();
        if (!isEmptyState(tab) && link.equals(tab.getUrl().getSpec())) {
            tab.reload();
        } else {
            tab.loadUrl(new LoadUrlParams(link, PageTransition.LINK));
        }
    }

    private void switchToScannedTab(Tab tab) {
        if (!mActivity.areTabModelsInitialized() || tab.isClosing() || tab.isDestroyed()) return;
        TabModelUtils.selectTabById(
                mActivity.getTabModelSelector(), tab.getId(), TabSelectionType.FROM_USER);
        leaveSwitcherIfShowing();
    }

    private static int pillSecurity(@Nullable Tab tab) {
        if (tab == null || tab.isNativePage()) return BoneChromeView.SECURITY_OK;
        WebContents contents = tab.getWebContents();
        if (contents == null) return BoneChromeView.SECURITY_OK;
        int level = SecurityStateModel.getSecurityLevelForWebContents(contents);
        if (level == ConnectionSecurityLevel.DANGEROUS) return BoneChromeView.SECURITY_DANGEROUS;
        if (level == ConnectionSecurityLevel.WARNING) return BoneChromeView.SECURITY_WARNING;
        return BoneChromeView.SECURITY_OK;
    }

    private void showAddressMenu(View chrome) {
        if (mActivity.isActivityFinishingOrDestroyed()) return;
        if (mChromeView != null) mChromeView.onDockLongPressTriggered();
        Tab tab = currentTab();
        if (tab == null || tab.isDestroyed() || isEmptyState(tab) || !(chrome instanceof BoneChromeView view)) {
            return;
        }
        GURL url = tab.getUrl();
        BoneMenu.Builder menu =
                new BoneMenu.Builder(mActivity)
                        .forceDark(tab.isIncognitoBranded())
                        .header(
                                displayHost(url),
                                () -> mToolbar.post(() -> openSearch(/* newTab= */ false, null)));
        menu.add(
                "Copy Link",
                BoneMenu.ICON_COPY,
                () -> {
                    Clipboard.getInstance().copyUrlToClipboard(url);
                    showSnackbarFrom(
                            mActivity.getTabModelSelector(), "Link copied", null, null);
                });
        menu.add(
                "Share",
                BoneMenu.ICON_SHARE,
                () -> {
                    ShareDelegate share = mActivity.getShareDelegateSupplier().get();
                    Tab current = currentTab();
                    if (share != null && current != null && !current.isDestroyed()) {
                        share.share(
                                current,
                                /* shareDirectly= */ false,
                                ShareDelegate.ShareOrigin.TOP_TOOLBAR);
                    }
                });
        if (!tab.isIncognitoBranded() && !tab.isNativePage()) {
            boolean pinned = BonePinStore.isTabPinned(tab);
            menu.add(
                    pinned ? "Unpin Tab" : "Pin Tab",
                    BoneMenu.ICON_PIN,
                    () -> {
                        if (tab.isDestroyed()) return;
                        if (pinned) {
                            BonePinStore.Pin existing = BonePinStore.findByTabId(tab.getId());
                            if (existing != null) BonePinStore.unpin(existing);
                        } else {
                            BonePinStore.pinTab(tab);
                        }
                        updateChrome();
                    });
        }
        // Check canPaste() without reading the clipboard until the user actually taps Paste
        // (avoids triggering Android 15's "Bone pasted from your clipboard" toast on long-press).
        if (Clipboard.getInstance().canPaste()) {
            menu.add(
                    "Paste & Go",
                    BoneMenu.ICON_PASTE,
                    () -> {
                        String clip = Clipboard.getInstance().getCoercedText();
                        if (clip != null && !clip.trim().isEmpty()) {
                            String query = clip.trim();
                            mToolbar.post(() -> openSearch(false, query));
                        }
                    });
        }
        BoneHaptics.armed(chrome);
        dismissActiveMenu();
        mActiveMenu = menu.showAboveRect(view.pillRectOnScreen());
    }

    private boolean showNavMenu(View anchor) {
        if (mActivity.isActivityFinishingOrDestroyed()) return false;
        if (mChromeView != null) mChromeView.onDockLongPressTriggered();
        Tab tab = currentTab();
        if (tab == null || tab.isDestroyed() || isEmptyState(tab)) return false;
        BoneMenu.Builder menu =
                new BoneMenu.Builder(mActivity).forceDark(tab.isIncognitoBranded());
        WebContents wc = tab.getWebContents();
        if (wc != null && !wc.isDestroyed()) {
            NavigationController nav = wc.getNavigationController();
            var history = nav.getNavigationHistory();
            if (history != null) {
                int cur = history.getCurrentEntryIndex();
                int count = history.getEntryCount();
                List<Integer> indices = new ArrayList<>();
                for (int i = Math.min(count - 1, cur + 2); i > cur; i--) indices.add(i);
                for (int i = cur - 1; i >= Math.max(0, cur - 4); i--) indices.add(i);
                for (int targetIdx : indices) {
                    NavigationEntry entry = history.getEntryAtIndex(targetIdx);
                    if (entry == null) continue;
                    String title = entry.getTitle();
                    if (title == null || title.isEmpty()) title = displayHost(entry.getUrl());
                    if (title.isEmpty()) continue;
                    menu.add(
                            title,
                            targetIdx < cur ? BoneMenu.ICON_BACK : BoneMenu.ICON_FORWARD,
                            () -> {
                                if (tab.isDestroyed()) return;
                                WebContents liveWc = tab.getWebContents();
                                if (liveWc == null || liveWc.isDestroyed()) return;
                                NavigationController liveNav = liveWc.getNavigationController();
                                var fresh = liveNav.getNavigationHistory();
                                if (fresh != null
                                        && targetIdx >= 0
                                        && targetIdx < fresh.getEntryCount()) {
                                    liveNav.goToNavigationIndex(targetIdx);
                                }
                            });
                }
            }
        }
        menu.add(
                "Hard Reload",
                BoneMenu.ICON_RELOAD,
                () -> {
                    if (!tab.isDestroyed()) tab.reloadIgnoringCache();
                });
        if (tab.getUrl().isValid()) {
            GURL copyUrl = tab.getUrl();
            menu.add(
                    "Copy Link",
                    BoneMenu.ICON_COPY,
                    () -> {
                        Clipboard.getInstance().copyUrlToClipboard(copyUrl);
                        showSnackbarFrom(
                                mActivity.getTabModelSelector(), "Link copied", null, null);
                    });
        }
        return showBoneMenu(anchor, menu);
    }

    private boolean showQuickMenu(View anchor) {
        if (mActivity.isActivityFinishingOrDestroyed()) return false;
        if (mChromeView != null) mChromeView.onDockLongPressTriggered();
        Tab tab = currentTab();
        Tab liveTab = tab != null && !tab.isDestroyed() ? tab : null;
        Profile profile =
                liveTab != null
                        ? liveTab.getProfile()
                        : (mActivity.areTabModelsInitialized()
                                ? mActivity.getTabModelSelector().getCurrentModel().getProfile()
                                : null);
        BoneMenu.Builder menu =
                new BoneMenu.Builder(mActivity)
                        .forceDark(liveTab != null && liveTab.isIncognitoBranded());
        if (liveTab != null && !isEmptyState(liveTab) && !liveTab.isNativePage()) {
            menu.add(
                    "Find in Page",
                    BoneMenu.ICON_FIND,
                    () -> mActivity.onOptionsItemSelected(R.id.find_in_page_id, null));
        }
        menu.add(
                "History",
                BoneMenu.ICON_HISTORY,
                () -> BoneHistorySheet.show(mActivity, profile));
        menu.add(
                "Downloads",
                BoneMenu.ICON_DOWNLOADS,
                () -> BoneDownloadsSheet.show(mActivity, profile));
        menu.add(
                "Settings",
                BoneMenu.ICON_SETTINGS,
                () ->
                        SettingsNavigationFactory.createSettingsNavigation()
                                .startSettings(mActivity));
        return showBoneMenu(anchor, menu);
    }

    private boolean showPlusMenu(View anchor) {
        if (mActivity.isActivityFinishingOrDestroyed() || !mActivity.areTabModelsInitialized()) {
            return false;
        }
        if (mChromeView != null) mChromeView.onDockLongPressTriggered();
        TabModelSelector selector = mActivity.getTabModelSelector();
        Profile profile = selector.getModel(false).getProfile();
        boolean incognitoEnabled =
                profile != null && IncognitoUtils.isIncognitoModeEnabled(profile);
        BoneMenu.Builder menu =
                new BoneMenu.Builder(mActivity).forceDark(selector.isIncognitoSelected());
        menu.add(
                "New Tab",
                BoneMenu.ICON_PLUS,
                () -> openSearchFrom(selector, /* incognito= */ false));
        if (incognitoEnabled) {
            menu.add(
                    "New Private Tab",
                    BoneMenu.ICON_PRIVATE,
                    () -> openSearchFrom(selector, /* incognito= */ true));
        }
        menu.add("Scan QR Code", BoneMenu.ICON_QR, this::openQrScanner);
        return showBoneMenu(anchor, menu);
    }

    private boolean showTabsMenu(View anchor) {
        if (mActivity.isActivityFinishingOrDestroyed() || !mActivity.areTabModelsInitialized()) {
            return false;
        }
        if (mChromeView != null) mChromeView.onDockLongPressTriggered();
        TabModelSelector selector = mActivity.getTabModelSelector();
        Profile profile = selector.getModel(false).getProfile();
        boolean incognitoEnabled =
                profile != null && IncognitoUtils.isIncognitoModeEnabled(profile);
        Tab current = selector.getCurrentTab();
        boolean canCloseCurrent =
                current != null
                        && !current.isDestroyed()
                        && !isEmptyState(current)
                        && !BonePinStore.isTabPinned(current);
        BoneMenu.Builder menu =
                new BoneMenu.Builder(mActivity).forceDark(selector.isIncognitoSelected());
        menu.addDestructive(
                "Close Tab",
                BoneMenu.ICON_CLOSE,
                canCloseCurrent,
                () -> mActivity.onOptionsItemSelected(R.id.close_tab, null));
        menu.add(
                "New Private Tab",
                BoneMenu.ICON_PRIVATE,
                incognitoEnabled,
                () -> openSearchFrom(selector, /* incognito= */ true));
        return showBoneMenu(anchor, menu);
    }

    private boolean showBoneMenu(View anchor, BoneMenu.Builder menu) {
        if (mActivity.isActivityFinishingOrDestroyed() || menu.isEmpty()) return false;
        BoneHaptics.armed(anchor);
        dismissActiveMenu();
        mActiveMenu = menu.show(anchor);
        return mActiveMenu != null;
    }

    // ---------------------------------------------------------------------------------------
    // Empty state lifecycle.

    public static void openEmptyState(TabModelSelector selector) {
        selector.getTabCreatorManager()
                .getTabCreator(false)
                .launchUrl(EMPTY_STATE_URL, TabLaunchType.FROM_CHROME_UI);
    }

    public static boolean isEmptyState(Tab tab) {
        return !tab.isFrozen()
                && UrlUtilities.isNtpUrl(tab.getUrl())
                && !tab.canGoBack()
                && !tab.canGoForward();
    }

    private static void dropEmptyStateEntry(Tab tab) {
        WebContents contents = tab.getWebContents();
        if (contents == null) return;
        NavigationController controller = contents.getNavigationController();
        int current = controller.getLastCommittedEntryIndex();
        if (current < 1) return;
        NavigationEntry first = controller.getEntryAtIndex(0);
        if (first == null || !UrlUtilities.isNtpUrl(first.getUrl())) return;
        controller.removeEntryAtIndex(0);
    }

    private void settleAddedTab(
            TabModel model, Tab tab, @TabLaunchType int type, @Nullable Tab previous) {
        if (mActivity.isActivityFinishingOrDestroyed() || tab.isClosing() || tab.isDestroyed()) {
            return;
        }
        if (!isEmptyState(tab)) {
            closeEmptyStates(model, tab);
            updateTabCount();
            return;
        }
        boolean others = false;
        for (int i = 0; i < model.getCount(); i++) {
            Tab other = model.getTabAt(i);
            if (other != null && other != tab && !other.isClosing()) others = true;
        }
        if (others) {
            Tab next =
                    previous != null && previous != tab && !previous.isClosing() ? previous : null;
            model.getTabRemover()
                    .closeTabs(
                            TabClosureParams.closeTab(tab)
                                    .allowUndo(false)
                                    .recommendedNextTab(next)
                                    .build(),
                            /* allowDialog= */ false);
            openSearch(/* newTab= */ true, null);
        } else if ((type == TabLaunchType.FROM_LAUNCHER_SHORTCUT
                        || type == TabLaunchType.FROM_CHROME_UI)
                && currentTab() == tab
                && mLayouts.getActiveLayoutType() != LayoutType.BONE_SWITCHER) {
            openSearch(/* newTab= */ true, null);
        }
        updateTabCount();
    }

    private void settleStartup(TabModelSelector selector) {
        if (mActivity.isActivityFinishingOrDestroyed()) return;
        BonePinStore.reconcileWithModels(selector);
        BonePinStore.pruneInactiveTabs(mActivity, selector);
        TabModel model = selector.getModel(/* incognito= */ false);
        Tab current = currentTab();
        boolean showingEmpty = current != null && !current.isIncognito() && isEmptyState(current);
        Tab real = null;
        for (int i = 0; i < model.getCount() && real == null; i++) {
            Tab tab = model.getTabAt(i);
            if (tab != null && !tab.isClosing() && !isEmptyState(tab)) real = tab;
        }
        if (real == null) {
            // Cold start with zero real tabs: go straight into search (120Hz IME lockstep).
            if (showingEmpty && (mSearch == null || !mSearch.isOpen())) {
                openSearch(/* newTab= */ true, null);
            }
            updateTabCount();
            return;
        }
        closeEmptyStates(model, real);
        if (showingEmpty) openSearch(/* newTab= */ true, null);
        updateTabCount();
    }

    private static void closeEmptyStates(TabModel model, Tab restored) {
        List<Tab> empty = new ArrayList<>();
        for (int i = 0; i < model.getCount(); i++) {
            Tab tab = model.getTabAt(i);
            if (tab != null && tab != restored && isEmptyState(tab)) empty.add(tab);
        }
        if (empty.isEmpty()) return;
        model.getTabRemover()
                .closeTabs(
                        TabClosureParams.closeTabs(empty).allowUndo(false).build(),
                        /* allowDialog= */ false);
    }
}
