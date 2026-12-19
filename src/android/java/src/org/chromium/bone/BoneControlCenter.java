// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.R;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.desktop_site.DesktopSiteUtils;
import org.chromium.chrome.browser.night_mode.WebContentsDarkModeController;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.settings.SettingsNavigationFactory;
import org.chromium.chrome.browser.share.ShareDelegate;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab.TabUtils;
import org.chromium.components.browser_ui.site_settings.WebsitePreferenceBridge;
import org.chromium.components.content_settings.ContentSetting;
import org.chromium.components.content_settings.ContentSettingsType;
import org.chromium.components.embedder_support.util.UrlUtilities;
import org.chromium.content_public.browser.WebContents;
import org.chromium.ui.base.Clipboard;
import org.chromium.url.GURL;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Bone's Control Center bottom sheet — rethought from scratch for calm hierarchy, uniform
 * proportions, zero duplicate actions, and one-motion swipe-down dismissal (no half-way detent).
 *
 * <p>Structure:
 * <ol>
 *   <li>Header: adaptive favicon, domain, page title, Copy Link &amp; Share icon buttons.
 *   <li>1x4 Quick Toggles: Shield, Darken, Desktop, Pin (equal proportions, restrained active
 *       tints).
 *   <li>Grouped Action List: Find in Page, Open in App (when applicable), History, Downloads,
 *       Settings — uniform 50dp rows with crisp leading icons and subtle chevrons.
 * </ol>
 */
@NullMarked
final class BoneControlCenter {
    interface Host {
        void onDockHandoff(boolean takenOver);

        void onPinsChanged();

        default void onTabs() {}

        default void onDomainTap() {}

        default void onNav() {}

        default void onPlus() {}

        default void onScanQr() {}

        default void onDismissed() {}
    }

    /** Embeddable sub-page (History, Downloads) that slides horizontally inside the same sheet. */
    interface SubPage {
        View view();

        ScrollView scrollView();

        void setBottomPadding(int px);

        default void hideKeyboard() {}

        void destroy();
    }

    private final ChromeActivity mActivity;
    private final @Nullable Tab mTab;
    private final @Nullable BoneDockView mSourceDock;
    private final int mSourceDockScreenY;
    private final boolean mHasSourceDockY;
    private final Host mHost;
    private final float mDp;
    private final boolean mDark;
    private final boolean mIncognito;

    // Theme palette.
    private final int mSheetBg;
    private final int mSheetRim;
    private final int mHandleColor;
    private final int mInk;
    private final int mMuted;
    private final int mSurface;
    private final int mDivider;
    private final int mRipple;

    private final FrameLayout mRoot;
    private final Dialog mDialog;
    private final View mScrim;
    private final DragSheet mSheet;
    private final GradientDrawable mSheetBgDrawable;
    private final FrameLayout mHandleHit;
    private final PageViewport mPageViewport;
    private final ScrollView mBodyScroll;
    private final LinearLayout mBody;
    private final BoneDockView mHomeDock;
    private final LinearLayout mHomeContent;
    private final LinearLayout mExtraWrap;
    private int mExtraHeightPx;
    private boolean mExpanded;
    private boolean mDockHandedOff;
    private int mSidePadL;
    private int mSidePadR;
    private @Nullable SubPage mActiveSubPage;
    private @Nullable ValueAnimator mSubPageAnim;
    private float mSubPageProgress;
    private boolean mSubPageClosing;
    private int mImeBottomPx;
    private @Nullable TextView mCopyPillLabel;
    private final Runnable mRestoreCopyLabel = this::restoreCopyPillLabel;
    private final int[] mScreenLoc = new int[2];

    private final BoneSpring mSheetY = new BoneSpring(0f, 0.5f);
    private final Runnable mSpringFrame = this::stepSheetSpring;
    private boolean mSpringQueued;
    private long mLastSpringNs;
    private boolean mDismissPending;
    private @Nullable Runnable mAfterDismiss;
    private boolean mDismissing;
    private int mNavBottomPx;

    private @Nullable QuickToggle mAdToggle;
    private @Nullable QuickToggle mDarkToggle;
    private @Nullable QuickToggle mDesktopToggle;
    private @Nullable QuickToggle mPinToggle;

    static @Nullable BoneControlCenter show(
            ChromeActivity activity,
            @Nullable Tab tab,
            @Nullable BoneDockView sourceDock,
            Host host) {
        if (activity.isFinishing() || activity.isDestroyed()) return null;
        BoneControlCenter sheet = new BoneControlCenter(activity, tab, sourceDock, host);
        sheet.present();
        return sheet;
    }

    private BoneControlCenter(
            ChromeActivity activity,
            @Nullable Tab tab,
            @Nullable BoneDockView sourceDock,
            Host host) {
        mActivity = activity;
        mTab = tab;
        mSourceDock = sourceDock;
        if (sourceDock != null && sourceDock.getHeight() > 0 && sourceDock.isAttachedToWindow()) {
            sourceDock.getLocationOnScreen(mScreenLoc);
            mSourceDockScreenY = mScreenLoc[1];
            mHasSourceDockY = true;
        } else {
            mSourceDockScreenY = 0;
            mHasSourceDockY = false;
        }
        mHost = host;
        mDp = activity.getResources().getDisplayMetrics().density;
        mIncognito = tab != null && !tab.isDestroyed() && tab.isIncognitoBranded();
        boolean night =
                (activity.getResources().getConfiguration().uiMode
                                & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
        mDark = night || mIncognito;

        if (mIncognito) {
            mSheetBg = 0xFF1A1426;
            mSheetRim = 0x33A78BFA;
            mHandleColor = 0x3DF4F4F8;
            mInk = 0xFFF5F5F8;
            mMuted = 0x94F5F5F8;
            mSurface = 0x16FFFFFF;
            mDivider = 0x16FFFFFF;
            mRipple = 0x24FFFFFF;
        } else if (mDark) {
            mSheetBg = 0xFF15151A;
            mSheetRim = 0x1FFFFFFF;
            mHandleColor = 0x38FFFFFF;
            mInk = 0xFFF4F4F7;
            mMuted = 0x8CF4F4F7;
            mSurface = 0x13FFFFFF;
            mDivider = 0x12FFFFFF;
            mRipple = 0x22FFFFFF;
        } else {
            mSheetBg = 0xFFF5F5F8;
            mSheetRim = 0x14000000;
            mHandleColor = 0x2E000000;
            mInk = 0xFF141418;
            mMuted = 0x80141418;
            mSurface = 0xFFFFFFFF;
            mDivider = 0x12000000;
            mRipple = 0x16000000;
        }

        boolean hasWebPage =
                tab != null
                        && !tab.isDestroyed()
                        && !tab.isClosing()
                        && !BoneBrowser.isEmptyState(tab)
                        && !tab.isNativePage()
                        && tab.getUrl().isValid()
                        && !UrlUtilities.isNtpUrl(tab.getUrl());
        Profile profile = resolveProfile(activity, tab);

        mRoot = new FrameLayout(activity);
        mRoot.setClipChildren(false);
        mRoot.setClipToPadding(false);

        mScrim = new View(activity);
        mScrim.setBackgroundColor(mDark ? 0x7A000000 : 0x52000000);
        mScrim.setAlpha(0f);
        mScrim.setOnClickListener(v -> animateDismiss(null));
        mRoot.addView(mScrim, new FrameLayout.LayoutParams(-1, -1));

        mSheet = new DragSheet(activity);
        mSheet.setOrientation(LinearLayout.VERTICAL);
        mSheet.setClickable(true);
        mSheetBgDrawable = applySheetSurface(mSheet);
        mSheet.setPadding(0, 0, 0, 0);

        // Subtle interactive drag handle (tap toggles expanded drawer, drag up/down tracks 1:1).
        mHandleHit = new FrameLayout(activity);
        mHandleHit.setContentDescription("Expand or collapse menu");
        mHandleHit.setOnClickListener(
                v -> {
                    BoneHaptics.tick(v);
                    toggleExpanded();
                });
        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(dp(2));
        handleBg.setColor(mHandleColor);
        handle.setBackground(handleBg);
        mHandleHit.addView(handle, new FrameLayout.LayoutParams(dp(36), dp(4), Gravity.CENTER));
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(96), dp(18));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        mSheet.addView(mHandleHit, handleLp);

        mPageViewport = new PageViewport(activity);
        mPageViewport.setClipChildren(true);
        mPageViewport.setClipToPadding(true);

        mBodyScroll = new ScrollView(activity);
        mBodyScroll.setVerticalScrollBarEnabled(false);
        mBodyScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        mBodyScroll.setClipChildren(false);
        mBodyScroll.setClipToPadding(false);
        mBody = new LinearLayout(activity);
        mBody.setOrientation(LinearLayout.VERTICAL);
        mBody.setClipChildren(false);
        mBody.setClipToPadding(false);
        mBody.setPadding(0, dp(6), 0, dp(18));
        mBodyScroll.addView(mBody, new FrameLayout.LayoutParams(-1, -2));
        mPageViewport.addView(mBodyScroll, new FrameLayout.LayoutParams(-1, -2));
        mSheet.addView(mPageViewport, new LinearLayout.LayoutParams(-1, -2));

        // 1. Live bottom bar riding directly on top of the Control Center Home page (pixel-matched
        // to the browsing dock; slides cleanly off-left with Home when opening History/Downloads).
        mHomeDock =
                new BoneDockView(
                        activity,
                        new BoneDockView.Listener() {
                            @Override
                            public void onTabs() {
                                if (mDismissing || mActiveSubPage != null) return;
                                animateDismiss(mHost::onTabs);
                            }

                            @Override
                            public boolean onTabsLongPress(View anchor) {
                                return false;
                            }

                            @Override
                            public void onDomainTap() {
                                if (mDismissing || mActiveSubPage != null) return;
                                animateDismiss(mHost::onDomainTap);
                            }

                            @Override
                            public boolean onDomainLongPress(View anchor) {
                                if (mDismissing || mActiveSubPage != null || !hasWebPage) {
                                    return false;
                                }
                                BoneHaptics.tick(anchor);
                                Clipboard.getInstance().copyUrlToClipboard(tab.getUrl());
                                flashCopyPill();
                                return true;
                            }

                            @Override
                            public void onNav() {
                                if (mDismissing || mActiveSubPage != null) return;
                                animateDismiss(mHost::onNav);
                            }

                            @Override
                            public boolean onNavLongPress(View anchor) {
                                return false;
                            }

                            @Override
                            public void onMenu(View anchor) {
                                if (mDismissing || mActiveSubPage != null) return;
                                animateDismiss(null);
                            }

                            @Override
                            public boolean onMenuLongPress(View anchor) {
                                return false;
                            }

                            @Override
                            public void onPlus() {
                                if (mDismissing || mActiveSubPage != null) return;
                                animateDismiss(mHost::onPlus);
                            }

                            @Override
                            public boolean onPlusLongPress(View anchor) {
                                return false;
                            }

                            @Override
                            public void onScan() {}
                        });
        if (mSourceDock != null) {
            mHomeDock.copyStateFrom(mSourceDock);
        }
        LinearLayout.LayoutParams dockLp =
                new LinearLayout.LayoutParams(-1, dp(BoneBar.PILL_DP));
        dockLp.leftMargin = dp(12);
        dockLp.rightMargin = dp(12);
        dockLp.bottomMargin = dp(14);
        mBody.addView(mHomeDock, dockLp);

        mHomeContent = new LinearLayout(activity);
        mHomeContent.setOrientation(LinearLayout.VERTICAL);
        mHomeContent.setPadding(dp(16), 0, dp(16), 0);
        mBody.addView(mHomeContent, new LinearLayout.LayoutParams(-1, -2));

        // 2. Uniform 1x4 Quick Toggles Row: Shield | Darken | Desktop | Pin.
        LinearLayout toggleRow = new LinearLayout(activity);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);
        mAdToggle =
                new QuickToggle(
                        activity,
                        SheetIcon.SHIELD,
                        "Shield",
                        hasWebPage && profile != null,
                        true,
                        this::toggleAdShield);
        mDarkToggle =
                new QuickToggle(
                        activity,
                        SheetIcon.MOON,
                        "Darken",
                        profile != null,
                        false,
                        this::toggleDarkenSites);
        mDesktopToggle =
                new QuickToggle(
                        activity,
                        SheetIcon.DESKTOP,
                        "Desktop",
                        hasWebPage && tab != null && tab.getWebContents() != null,
                        false,
                        this::toggleDesktopSite);
        boolean canPin = hasWebPage && tab != null && !tab.isIncognitoBranded();
        mPinToggle =
                new QuickToggle(
                        activity, SheetIcon.PIN, "Pin", canPin, false, this::togglePinTab);

        QuickToggle[] toggles = new QuickToggle[] {mAdToggle, mDarkToggle, mDesktopToggle, mPinToggle};
        for (int i = 0; i < toggles.length; i++) {
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, dp(70), 1f);
            if (i < toggles.length - 1) tlp.setMarginEnd(dp(8));
            toggleRow.addView(toggles[i].root, tlp);
        }
        LinearLayout.LayoutParams toggleRowLp = new LinearLayout.LayoutParams(-1, -2);
        toggleRowLp.bottomMargin = dp(12);
        mHomeContent.addView(toggleRow, toggleRowLp);

        // 2b. Compact 2-up Copy Link | Share row (replaces the old duplicate domain header).
        if (hasWebPage && tab != null) {
            LinearLayout quickActions = buildQuickActionRow(activity, tab);
            LinearLayout.LayoutParams qaLp = new LinearLayout.LayoutParams(-1, -2);
            qaLp.bottomMargin = dp(12);
            mHomeContent.addView(quickActions, qaLp);
        }

        syncToggles();

        // 3. Single Grouped List Card: uniform 50dp rows, zero duplicates.
        List<RowSpec> rows = new ArrayList<>();
        if (hasWebPage && tab != null && tab.getWebContents() != null) {
            rows.add(
                    new RowSpec(
                            SheetIcon.FIND,
                            "Find in Page",
                            false,
                            () -> mActivity.onOptionsItemSelected(R.id.find_in_page_id, null)));
        }
        AppHandler appHandler =
                hasWebPage && tab != null ? resolveInstalledApp(activity, tab.getUrl()) : null;
        if (appHandler != null) {
            rows.add(
                    new RowSpec(
                            SheetIcon.OPEN_APP,
                            "Open in " + appHandler.appName,
                            true,
                            appHandler.launch));
        }
        rows.add(
                new RowSpec(
                        SheetIcon.HISTORY,
                        "History",
                        true,
                        false,
                        this::openHistorySubPage));
        rows.add(
                new RowSpec(
                        SheetIcon.DOWNLOADS,
                        "Downloads",
                        true,
                        false,
                        this::openDownloadsSubPage));
        rows.add(
                new RowSpec(
                        SheetIcon.SETTINGS,
                        "Settings",
                        true,
                        () ->
                                SettingsNavigationFactory.createSettingsNavigation()
                                        .startSettings(mActivity)));

        mHomeContent.addView(
                buildGroupedList(activity, rows), new LinearLayout.LayoutParams(-1, -2));

        // 4. Pull-up Expanded Drawer: additional tools revealed 1:1 when dragging upward.
        List<RowSpec> extraRows = new ArrayList<>();
        extraRows.add(
                new RowSpec(
                        SheetIcon.PRIVATE,
                        "New Private Tab",
                        false,
                        () ->
                                mActivity.onOptionsItemSelected(
                                        R.id.new_incognito_tab_menu_id, null)));
        extraRows.add(new RowSpec(SheetIcon.QR, "Scan QR Code", false, mHost::onScanQr));
        if (hasWebPage && tab != null && !tab.isDestroyed()) {
            extraRows.add(
                    new RowSpec(
                            SheetIcon.RELOAD,
                            "Reload Page",
                            false,
                            () -> {
                                if (!tab.isDestroyed()) tab.reload();
                            }));
        }

        mExtraWrap = new LinearLayout(activity);
        mExtraWrap.setOrientation(LinearLayout.VERTICAL);
        mExtraWrap.setPadding(0, dp(12), 0, 0);
        mExtraWrap.setAlpha(0f);
        mExtraWrap.addView(
                buildGroupedList(activity, extraRows), new LinearLayout.LayoutParams(-1, -2));
        mHomeContent.addView(mExtraWrap, new LinearLayout.LayoutParams(-1, -2));
        View.OnLayoutChangeListener relayoutPose =
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    int eh = mExtraWrap.getHeight();
                    if (eh > 0) mExtraHeightPx = eh;
                    if (mDockHandedOff) applySheetPose();
                };
        mExtraWrap.addOnLayoutChangeListener(relayoutPose);
        mBody.addOnLayoutChangeListener(relayoutPose);
        mSheet.addOnLayoutChangeListener(relayoutPose);

        FrameLayout.LayoutParams cardLp =
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        mRoot.addView(mSheet, cardLp);

        mSidePadL = dp(16);
        mSidePadR = dp(16);
        mRoot.setOnApplyWindowInsetsListener(
                (v, insets) -> {
                    var nav = insets.getInsets(WindowInsets.Type.navigationBars());
                    var ime = insets.getInsets(WindowInsets.Type.ime());
                    var status = insets.getInsets(WindowInsets.Type.statusBars());
                    var cutout = insets.getInsets(WindowInsets.Type.displayCutout());
                    int sideL = Math.max(nav.left, cutout.left);
                    int sideR = Math.max(nav.right, cutout.right);
                    int top = Math.max(status.top, cutout.top) + dp(24);
                    mNavBottomPx = Math.max(nav.bottom, cutout.bottom);
                    mImeBottomPx = ime.bottom;
                    int screenW = activity.getResources().getDisplayMetrics().widthPixels;
                    int targetW =
                            screenW > dp(560) ? dp(460) : ViewGroup.LayoutParams.MATCH_PARENT;
                    FrameLayout.LayoutParams lp =
                            (FrameLayout.LayoutParams) mSheet.getLayoutParams();
                    int bottomMargin = Math.max(0, mImeBottomPx - mNavBottomPx);
                    if (lp.width != targetW
                            || lp.topMargin != top
                            || lp.bottomMargin != bottomMargin) {
                        lp.width = targetW;
                        lp.leftMargin = 0;
                        lp.rightMargin = 0;
                        lp.topMargin = top;
                        lp.bottomMargin = bottomMargin;
                        mSheet.setLayoutParams(lp);
                    }
                    boolean fullW = targetW == ViewGroup.LayoutParams.MATCH_PARENT;
                    mSidePadL = fullW ? dp(16) + sideL : dp(16);
                    mSidePadR = fullW ? dp(16) + sideR : dp(16);
                    int dockSideL = fullW ? dp(12) + sideL : dp(12);
                    int dockSideR = fullW ? dp(12) + sideR : dp(12);
                    LinearLayout.LayoutParams hdlp =
                            (LinearLayout.LayoutParams) mHomeDock.getLayoutParams();
                    if (hdlp.leftMargin != dockSideL || hdlp.rightMargin != dockSideR) {
                        hdlp.leftMargin = dockSideL;
                        hdlp.rightMargin = dockSideR;
                        mHomeDock.setLayoutParams(hdlp);
                    }
                    mHomeContent.setPadding(mSidePadL, 0, mSidePadR, 0);
                    mBody.setPadding(0, dp(6), 0, dp(18) + mNavBottomPx);
                    if (mActiveSubPage != null) {
                        mActiveSubPage.view().setPadding(mSidePadL, dp(4), mSidePadR, 0);
                    }
                    if (mDockHandedOff) applySheetPose();
                    return insets;
                });

        mDialog =
                new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar) {
                    @Override
                    public void onBackPressed() {
                        if (mActiveSubPage != null && !mSubPageClosing) {
                            popSubPage();
                        } else {
                            animateDismiss(null);
                        }
                    }
                };
        mDialog.setContentView(mRoot);
        mDialog.setCancelable(true);
        mDialog.setCanceledOnTouchOutside(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            mDialog.getOnBackInvokedDispatcher()
                    .registerOnBackInvokedCallback(
                            OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                            () -> {
                                if (mActiveSubPage != null && !mSubPageClosing) {
                                    popSubPage();
                                } else {
                                    animateDismiss(null);
                                }
                            });
        }
        mDialog.setOnCancelListener(d -> mDismissing = true);
        mDialog.setOnDismissListener(
                d -> {
                    stopSheetSpring();
                    cancelSubPageAnim();
                    mSheet.removeCallbacks(mRestoreCopyLabel);
                    if (mActiveSubPage != null) {
                        mActiveSubPage.destroy();
                        mActiveSubPage = null;
                    }
                    if (mDockHandedOff) {
                        mDockHandedOff = false;
                        mHost.onDockHandoff(false);
                    }
                    mHost.onDismissed();
                });
        Window window = mDialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            window.setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setDecorFitsSystemWindows(false);
            window.setNavigationBarContrastEnforced(false);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            window.setAttributes(attrs);
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int lightNav =
                        mDark ? 0 : WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(
                        lightNav,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        }
    }

    private LinearLayout buildQuickActionRow(Context context, Tab tab) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout copyPill =
                makeQuickActionPill(
                        context,
                        SheetIcon.COPY,
                        "Copy Link",
                        () -> {
                            Clipboard.getInstance().copyUrlToClipboard(tab.getUrl());
                            BoneHaptics.tick(mSheet);
                            flashCopyPill();
                        },
                        /* isCopy= */ true);
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        copyLp.setMarginEnd(dp(8));
        row.addView(copyPill, copyLp);

        LinearLayout sharePill =
                makeQuickActionPill(
                        context,
                        SheetIcon.SHARE,
                        "Share",
                        () ->
                                animateDismiss(
                                        () -> {
                                            ShareDelegate share =
                                                    mActivity.getShareDelegateSupplier().get();
                                            if (share != null) {
                                                share.share(
                                                        tab,
                                                        /* shareDirectly= */ false,
                                                        ShareDelegate.ShareOrigin.OVERFLOW_MENU);
                                            }
                                        }),
                        /* isCopy= */ false);
        row.addView(sharePill, new LinearLayout.LayoutParams(0, dp(44), 1f));
        return row;
    }

    private LinearLayout makeQuickActionPill(
            Context context, int iconType, String label, Runnable action, boolean isCopy) {
        LinearLayout pill = new LinearLayout(context);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(12), 0, dp(12), 0);
        pill.setBackground(makeRippleRounded(mSurface, mRipple, dp(16)));
        pill.setClickable(true);
        pill.setOnClickListener(
                v -> {
                    BoneHaptics.tick(v);
                    action.run();
                });

        ImageView iv = new ImageView(context);
        SheetIcon ic = new SheetIcon(mDp, iconType);
        ic.setColor(mInk);
        iv.setImageDrawable(ic);
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        icLp.setMarginEnd(dp(8));
        pill.addView(iv, icLp);

        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextColor(mInk);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        if (isCopy) mCopyPillLabel = tv;
        pill.addView(tv, new LinearLayout.LayoutParams(-2, -2));
        return pill;
    }

    private void flashCopyPill() {
        if (mCopyPillLabel == null) return;
        mSheet.removeCallbacks(mRestoreCopyLabel);
        mCopyPillLabel.setText("Copied");
        mCopyPillLabel.setTextColor(BoneAccent.highlight(mActivity, mDark, mIncognito));
        mSheet.postDelayed(mRestoreCopyLabel, 1_500);
    }

    private void restoreCopyPillLabel() {
        if (mCopyPillLabel == null) return;
        mCopyPillLabel.setText("Copy Link");
        mCopyPillLabel.setTextColor(mInk);
    }

    private static final class RowSpec {
        final int icon;
        final String label;
        final boolean chevron;
        final boolean dismissOnTap;
        final Runnable action;

        RowSpec(int icon, String label, boolean chevron, Runnable action) {
            this(icon, label, chevron, true, action);
        }

        RowSpec(int icon, String label, boolean chevron, boolean dismissOnTap, Runnable action) {
            this.icon = icon;
            this.label = label;
            this.chevron = chevron;
            this.dismissOnTap = dismissOnTap;
            this.action = action;
        }
    }

    private LinearLayout buildGroupedList(Context context, List<RowSpec> rows) {
        LinearLayout group = new LinearLayout(context);
        group.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable groupBg = new GradientDrawable();
        groupBg.setCornerRadius(dp(20));
        groupBg.setColor(mSurface);
        group.setBackground(groupBg);
        group.setClipToOutline(true);
        group.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(20));
                    }
                });

        for (int i = 0; i < rows.size(); i++) {
            RowSpec spec = rows.get(i);
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), 0, dp(16), 0);
            GradientDrawable mask = new GradientDrawable();
            mask.setColor(Color.WHITE);
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(mRipple), null, mask));
            row.setClickable(true);
            row.setOnClickListener(
                    v -> {
                        BoneHaptics.tick(v);
                        if (spec.dismissOnTap) {
                            animateDismiss(spec.action);
                        } else {
                            spec.action.run();
                        }
                    });

            ImageView iv = new ImageView(context);
            SheetIcon ic = new SheetIcon(mDp, spec.icon);
            ic.setColor(mInk);
            iv.setImageDrawable(ic);
            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(20), dp(20));
            icLp.setMarginEnd(dp(14));
            row.addView(iv, icLp);

            TextView tv = new TextView(context);
            tv.setText(spec.label);
            tv.setTextColor(mInk);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));

            if (spec.chevron) {
                ImageView chev = new ImageView(context);
                SheetIcon ch = new SheetIcon(mDp, SheetIcon.CHEVRON);
                ch.setColor(mMuted);
                chev.setImageDrawable(ch);
                row.addView(chev, new LinearLayout.LayoutParams(dp(16), dp(16)));
            }

            group.addView(row, new LinearLayout.LayoutParams(-1, dp(50)));

            if (i < rows.size() - 1) {
                View div = new View(context);
                div.setBackgroundColor(mDivider);
                LinearLayout.LayoutParams divLp =
                        new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f)));
                divLp.setMarginStart(dp(50));
                group.addView(div, divLp);
            }
        }
        return group;
    }

    private void syncToggles() {
        Profile profile = resolveProfile(mActivity, mTab);
        boolean hasWebPage =
                mTab != null
                        && !mTab.isDestroyed()
                        && !mTab.isClosing()
                        && !BoneBrowser.isEmptyState(mTab)
                        && !mTab.isNativePage()
                        && mTab.getUrl().isValid();

        if (mAdToggle != null) {
            boolean adActive = true;
            if (hasWebPage && profile != null && mTab != null) {
                @ContentSetting
                int setting =
                        WebsitePreferenceBridge.getContentSetting(
                                profile, ContentSettingsType.ADS, mTab.getUrl(), mTab.getUrl());
                adActive = setting != ContentSetting.ALLOW;
            }
            mAdToggle.setLabel(adActive ? "Shield" : "Paused");
            mAdToggle.setActive(adActive);
        }
        if (mDarkToggle != null) {
            Profile baseProfile = profile != null ? profile.getOriginalProfile() : null;
            boolean darkOn =
                    baseProfile != null
                            && WebContentsDarkModeController.isGlobalUserSettingsEnabled(
                                    baseProfile);
            mDarkToggle.setActive(darkOn);
        }
        if (mDesktopToggle != null) {
            boolean desktopOn =
                    hasWebPage
                            && mTab != null
                            && TabUtils.isUsingDesktopUserAgent(mTab.getWebContents());
            mDesktopToggle.setActive(desktopOn);
        }
        if (mPinToggle != null) {
            boolean pinned = hasWebPage && BonePinStore.isTabPinned(mTab);
            mPinToggle.setLabel(pinned ? "Pinned" : "Pin");
            mPinToggle.setActive(pinned);
        }
        if (mSourceDock != null) {
            mHomeDock.copyStateFrom(mSourceDock);
        }
    }

    private void toggleAdShield() {
        Profile profile = resolveProfile(mActivity, mTab);
        if (profile == null || mTab == null || mTab.isDestroyed()) return;
        GURL url = mTab.getUrl();
        @ContentSetting
        int cur =
                WebsitePreferenceBridge.getContentSetting(
                        profile, ContentSettingsType.ADS, url, url);
        boolean currentlyActive = cur != ContentSetting.ALLOW;
        @ContentSetting
        int next = currentlyActive ? ContentSetting.ALLOW : ContentSetting.BLOCK;
        WebsitePreferenceBridge.setContentSettingDefaultScope(
                profile, ContentSettingsType.ADS, url, url, next);
        mTab.reload();
        BoneHaptics.tick(mSheet);
        mHost.onPinsChanged();
        syncToggles();
    }

    private void toggleDarkenSites() {
        Profile profile = resolveProfile(mActivity, mTab);
        if (profile == null) return;
        Profile baseProfile = profile.getOriginalProfile();
        boolean cur = WebContentsDarkModeController.isGlobalUserSettingsEnabled(baseProfile);
        WebContentsDarkModeController.setGlobalUserSettings(baseProfile, !cur);
        WebContents wc = mTab != null && !mTab.isDestroyed() ? mTab.getWebContents() : null;
        if (wc != null) wc.notifyRendererPreferenceUpdate();
        BoneHaptics.tick(mSheet);
        syncToggles();
    }

    private void toggleDesktopSite() {
        Profile profile = resolveProfile(mActivity, mTab);
        if (profile == null || mTab == null || mTab.getWebContents() == null) return;
        boolean next = !mTab.getWebContents().getNavigationController().getUseDesktopUserAgent();
        DesktopSiteUtils.setRequestDesktopSiteContentSettingsForUrl(profile, mTab.getUrl(), next);
        TabUtils.switchUserAgent(mTab, next);
        BoneHaptics.tick(mSheet);
        syncToggles();
    }

    private void togglePinTab() {
        if (mTab == null || mTab.isDestroyed() || mTab.isIncognitoBranded()) return;
        BonePinStore.Pin existing = BonePinStore.findByTabId(mTab.getId());
        if (existing != null) {
            BonePinStore.unpin(existing);
        } else {
            BonePinStore.pinTab(mTab);
        }
        BoneHaptics.tick(mSheet);
        mHost.onPinsChanged();
        syncToggles();
    }

    private static final class AppHandler {
        final String appName;
        final Runnable launch;

        AppHandler(String appName, Runnable launch) {
            this.appName = appName;
            this.launch = launch;
        }
    }

    private static @Nullable AppHandler resolveInstalledApp(ChromeActivity activity, GURL url) {
        String spec = url.getSpec();
        if (!spec.startsWith("http://") && !spec.startsWith("https://")) return null;
        PackageManager pm = activity.getPackageManager();
        Intent genericHttp = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/"));
        genericHttp.addCategory(Intent.CATEGORY_BROWSABLE);
        List<ResolveInfo> browsers =
                pm.queryIntentActivities(genericHttp, PackageManager.MATCH_ALL);
        Set<String> browserPkgs = new HashSet<>();
        browserPkgs.add(activity.getPackageName());
        for (ResolveInfo ri : browsers) {
            if (ri.activityInfo != null) browserPkgs.add(ri.activityInfo.packageName);
        }

        Intent viewIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(spec));
        viewIntent.addCategory(Intent.CATEGORY_BROWSABLE);
        List<ResolveInfo> handlers =
                pm.queryIntentActivities(viewIntent, PackageManager.MATCH_DEFAULT_ONLY);
        for (ResolveInfo ri : handlers) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (browserPkgs.contains(pkg)) continue;
            CharSequence label = ri.loadLabel(pm);
            String appName = !TextUtils.isEmpty(label) ? label.toString() : "App";
            Intent launchIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(spec));
            launchIntent.addCategory(Intent.CATEGORY_BROWSABLE);
            launchIntent.setPackage(pkg);
            launchIntent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER);
            return new AppHandler(
                    appName,
                    () -> {
                        try {
                            activity.startActivity(launchIntent);
                        } catch (ActivityNotFoundException ignored) {
                        }
                    });
        }
        return null;
    }

    private Drawable makeRippleRounded(int fill, int ripple, int radiusPx) {
        GradientDrawable content = new GradientDrawable();
        content.setCornerRadius(radiusPx);
        content.setColor(fill);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(radiusPx);
        mask.setColor(Color.WHITE);
        return new RippleDrawable(ColorStateList.valueOf(ripple), content, mask);
    }

    private Drawable makeRippleRoundedBordered(int fill, int stroke, int ripple, int radiusPx) {
        GradientDrawable content = new GradientDrawable();
        content.setCornerRadius(radiusPx);
        content.setColor(fill);
        if (stroke != Color.TRANSPARENT) {
            content.setStroke(Math.max(1, dp(0.9f)), stroke);
        }
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(radiusPx);
        mask.setColor(Color.WHITE);
        return new RippleDrawable(ColorStateList.valueOf(ripple), content, mask);
    }

    private static @Nullable Profile resolveProfile(ChromeActivity activity, @Nullable Tab tab) {
        if (tab != null && !tab.isDestroyed()) return tab.getProfile();
        if (activity.areTabModelsInitialized()) {
            return activity.getTabModelSelector().getCurrentModel().getProfile();
        }
        return null;
    }

    private float effectiveMaxExpand() {
        int bodyH = mBody.getHeight();
        int viewH = mPageViewport.getHeight();
        int scrollOverflow = Math.max(0, bodyH - viewH);
        return Math.max(0f, mExtraHeightPx - scrollOverflow);
    }

    private float dockClosedY() {
        float maxExpand = effectiveMaxExpand();
        float dockTopInRoot;
        if (mHasSourceDockY && mRoot.getHeight() > 0) {
            mRoot.getLocationOnScreen(mScreenLoc);
            dockTopInRoot = mSourceDockScreenY - mScreenLoc[1];
        } else {
            int lift = BoneBar.gestureLiftFor(mRoot);
            dockTopInRoot = mRoot.getHeight() - (mNavBottomPx + lift) - dp(BoneBar.PILL_DP);
        }
        float dockTopInSheet =
                mPageViewport.getTop() + mBodyScroll.getTop() + mBody.getPaddingTop();
        return Math.max(dp(80), dockTopInRoot - mSheet.getTop() - dockTopInSheet - maxExpand);
    }

    private boolean isDockAnchored() {
        return mActiveSubPage == null && mSubPageProgress < 0.01f;
    }

    private float dismissTargetY() {
        if (isDockAnchored()) return dockClosedY();
        float maxExpand = effectiveMaxExpand();
        return Math.max(mSheet.getHeight() - maxExpand, dp(300)) + dp(24);
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = Math.max(0f, Math.min(1f, (x - edge0) / Math.max(0.0001f, edge1 - edge0)));
        return t * t * (3f - 2f * t);
    }

    private void present() {
        mSheet.setVisibility(View.INVISIBLE);
        mDialog.show();
        mSheet.getViewTreeObserver()
                .addOnPreDrawListener(
                        new ViewTreeObserver.OnPreDrawListener() {
                            @Override
                            public boolean onPreDraw() {
                                if (mSheet.getHeight() <= 0) return true;
                                mSheet.getViewTreeObserver().removeOnPreDrawListener(this);
                                if (mDismissing) return true;
                                int eh = mExtraWrap.getHeight();
                                if (eh > 0) mExtraHeightPx = eh;
                                if (mSourceDock != null) {
                                    mHomeDock.copyStateFrom(mSourceDock);
                                }
                                float startY = dockClosedY();
                                mSheetY.set(startY);
                                mSheetY.to(0f);
                                mDockHandedOff = true;
                                applySheetPose();
                                mSheet.setVisibility(View.VISIBLE);
                                mHost.onDockHandoff(true);
                                scheduleSheetSpring();
                                return true;
                            }
                        });
    }

    private void toggleExpanded() {
        float maxExpand = effectiveMaxExpand();
        if (mDismissing || maxExpand <= 0f) return;
        mExpanded = !mExpanded;
        mSheetY.to(mExpanded ? -maxExpand : 0f);
        scheduleSheetSpring();
    }

    void dismiss() {
        stopSheetSpring();
        cancelSubPageAnim();
        mDismissing = true;
        if (mDockHandedOff) {
            mDockHandedOff = false;
            mHost.onDockHandoff(false);
        }
        if (mDialog.isShowing()) mDialog.dismiss();
    }

    private void animateDismiss(@Nullable Runnable after) {
        if (mDismissing) return;
        if (mActiveSubPage != null) mActiveSubPage.hideKeyboard();
        mDismissing = true;
        mDismissPending = true;
        mAfterDismiss = after;
        float endY = dismissTargetY();
        float initV =
                isDockAnchored()
                        ? (after != null ? dp(1200) : Math.max(mSheetY.v, 0f))
                        : Math.max(mSheetY.v, dp(900));
        mSheetY.to(endY, initV);
        scheduleSheetSpring();
    }

    private void animateDismissWithVelocity(float vyPx) {
        if (mDismissing) return;
        if (mActiveSubPage != null) mActiveSubPage.hideKeyboard();
        mDismissing = true;
        mDismissPending = true;
        mAfterDismiss = null;
        float endY = dismissTargetY();
        float clampedV =
                isDockAnchored()
                        ? Math.max(0f, Math.min(vyPx, dp(1600)))
                        : Math.max(vyPx, dp(900));
        mSheetY.to(endY, clampedV);
        scheduleSheetSpring();
    }

    private void scheduleSheetSpring() {
        if (mSpringQueued) return;
        mSpringQueued = true;
        mLastSpringNs = 0L;
        mSheet.postOnAnimation(mSpringFrame);
    }

    private void stopSheetSpring() {
        mSpringQueued = false;
        mSheet.removeCallbacks(mSpringFrame);
    }

    private void stepSheetSpring() {
        mSpringQueued = false;
        long now = System.nanoTime();
        float dt =
                mLastSpringNs == 0L
                        ? 1f / 60f
                        : Math.min(0.034f, (now - mLastSpringNs) / 1e9f);
        mLastSpringNs = now;
        for (int i = 0; i < 3; i++) {
            mSheetY.step(dt / 3f);
        }
        applySheetPose();
        if (mDismissPending) {
            float endY = dismissTargetY();
            boolean done =
                    isDockAnchored()
                            ? (mSheetY.x >= endY - dp(1.5f) || mSheetY.atRest())
                            : (mSheetY.x >= endY * 0.92f || mSheetY.atRest());
            if (done) {
                mDismissPending = false;
                Runnable after = mAfterDismiss;
                mAfterDismiss = null;
                if (isDockAnchored()) {
                    mSheetY.set(endY);
                    applySheetPose();
                }
                if (mDockHandedOff) {
                    mDockHandedOff = false;
                    mHost.onDockHandoff(false);
                }
                if (mDialog.isShowing()) mDialog.dismiss();
                if (after != null && !mActivity.isActivityFinishingOrDestroyed()) {
                    after.run();
                }
                return;
            }
        }
        if (!mSheetY.atRest()) {
            mSpringQueued = true;
            mLastSpringNs = now;
            mSheet.postOnAnimation(mSpringFrame);
        }
    }

    private void openHistorySubPage() {
        SubPage page =
                BoneHistorySheet.createEmbedded(
                        mActivity,
                        resolveProfile(mActivity, mTab),
                        this::popSubPage,
                        this::animateDismiss);
        if (page != null) pushSubPage(page);
    }

    private void openDownloadsSubPage() {
        SubPage page =
                BoneDownloadsSheet.createEmbedded(
                        mActivity,
                        resolveProfile(mActivity, mTab),
                        this::popSubPage,
                        this::animateDismiss);
        pushSubPage(page);
    }

    private void cancelSubPageAnim() {
        if (mSubPageAnim != null) {
            mSubPageAnim.cancel();
            mSubPageAnim = null;
        }
    }

    private void applySubPageSlide(float progress) {
        mSubPageProgress = Math.max(0f, Math.min(1f, progress));
        float w = Math.max(mPageViewport.getWidth(), dp(320));
        mBodyScroll.setTranslationX(-mSubPageProgress * w);
        mBodyScroll.setAlpha(1f);
        if (mActiveSubPage != null) {
            View subView = mActiveSubPage.view();
            subView.setTranslationX((1f - mSubPageProgress) * w);
            subView.setAlpha(1f);
        }
    }

    private void pushSubPage(SubPage page) {
        if (mDismissing) return;
        cancelSubPageAnim();
        if (mActiveSubPage != null) {
            mPageViewport.removeView(mActiveSubPage.view());
            mActiveSubPage.destroy();
            mActiveSubPage = null;
        }
        mActiveSubPage = page;
        mSubPageClosing = false;

        View subView = page.view();
        subView.setPadding(mSidePadL, dp(4), mSidePadR, 0);
        mPageViewport.addView(
                subView,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        updateSubPageBottomPadding();

        mBodyScroll.setVisibility(View.VISIBLE);
        applySubPageSlide(0f);
        applySheetPose();

        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(250);
        anim.setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
        anim.addUpdateListener(a -> applySubPageSlide((float) a.getAnimatedValue()));
        anim.addListener(
                new AnimatorListenerAdapter() {
                    private boolean mCancelled;

                    @Override
                    public void onAnimationCancel(Animator animation) {
                        mCancelled = true;
                    }

                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (mSubPageAnim == animation) mSubPageAnim = null;
                        if (!mCancelled && mActiveSubPage == page && !mSubPageClosing) {
                            applySubPageSlide(1f);
                            mBodyScroll.setVisibility(View.INVISIBLE);
                            applySheetPose();
                        }
                    }
                });
        mSubPageAnim = anim;
        anim.start();
    }

    private void popSubPage() {
        SubPage outgoing = mActiveSubPage;
        if (outgoing == null || mSubPageClosing) return;
        mSubPageClosing = true;
        outgoing.hideKeyboard();
        cancelSubPageAnim();

        mBodyScroll.setVisibility(View.VISIBLE);
        mBodyScroll.scrollTo(0, 0);
        float startP = mSubPageProgress;
        ValueAnimator anim = ValueAnimator.ofFloat(startP, 0f);
        anim.setDuration(Math.max(120L, Math.round(220f * startP)));
        anim.setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
        anim.addUpdateListener(a -> applySubPageSlide((float) a.getAnimatedValue()));
        anim.addListener(
                new AnimatorListenerAdapter() {
                    private boolean mCancelled;

                    @Override
                    public void onAnimationCancel(Animator animation) {
                        mCancelled = true;
                    }

                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (mSubPageAnim == animation) mSubPageAnim = null;
                        if (!mCancelled && mActiveSubPage == outgoing) {
                            mPageViewport.removeView(outgoing.view());
                            outgoing.destroy();
                            mActiveSubPage = null;
                            mSubPageClosing = false;
                            applySubPageSlide(0f);
                            mBodyScroll.scrollTo(0, 0);
                            applySheetPose();
                        }
                    }
                });
        mSubPageAnim = anim;
        anim.start();
    }

    private void updateSubPageBottomPadding() {
        if (mActiveSubPage == null) return;
        int hiddenBottom = Math.max(0, Math.round(mSheet.getTranslationY()));
        mActiveSubPage.setBottomPadding(dp(20) + mNavBottomPx + hiddenBottom);
    }

    private void applySheetPose() {
        float y = mSheetY.x;
        float maxExpand = effectiveMaxExpand();
        boolean dockAnchored = isDockAnchored();
        float closedY = dockClosedY();
        float visualOffset;
        if (maxExpand > 0f && y < -maxExpand) {
            // Subtle elastic rubber-band past full upward expansion.
            visualOffset = -maxExpand + (y + maxExpand) * 0.14f;
        } else if (maxExpand <= 0f && y < 0f) {
            visualOffset = y * 0.12f;
        } else if (dockAnchored && !mDismissPending && y > closedY) {
            // Rubber-band gently if user drags past the browsing dock's resting bottom spot.
            visualOffset = closedY + (y - closedY) * 0.12f;
        } else {
            visualOffset = y;
        }
        mSheet.setTranslationY(maxExpand + visualOffset);
        updateSubPageBottomPadding();

        float expandProgress =
                maxExpand > 0f ? Math.max(0f, Math.min(1f, -visualOffset / maxExpand)) : 0f;
        mExtraWrap.setAlpha(expandProgress);
        mExtraWrap.setClickable(expandProgress > 0.25f);

        float restH = Math.max(mSheet.getHeight() - maxExpand, dp(280));
        float denom = dockAnchored ? closedY : restH;
        float openP = Math.max(0f, Math.min(1f, 1f - Math.max(0f, visualOffset) / Math.max(1f, denom)));
        mScrim.setAlpha(openP);

        if (dockAnchored) {
            float cardP = smoothstep(0.08f, 0.40f, openP);
            float contentP = smoothstep(0.20f, 0.52f, openP);
            mSheetBgDrawable.setAlpha(Math.round(255f * cardP));
            mSheet.setElevation(20f * mDp * cardP);
            mHandleHit.setAlpha(cardP);
            mHomeContent.setAlpha(contentP);
            mHomeDock.setAlpha(1f);
        } else {
            mSheetBgDrawable.setAlpha(255);
            mSheet.setElevation(20f * mDp);
            mHandleHit.setAlpha(1f);
            mHomeContent.setAlpha(1f);
            mHomeDock.setAlpha(1f);
        }
    }

    private GradientDrawable applySheetSurface(View sheet) {
        float r = 28f * mDp;
        float[] topOnly = new float[] {r, r, r, r, 0f, 0f, 0f, 0f};
        GradientDrawable base = new GradientDrawable();
        base.setCornerRadii(topOnly);
        base.setColor(mSheetBg);
        base.setStroke(Math.max(1, Math.round(0.75f * mDp)), mSheetRim);
        sheet.setBackground(base);
        sheet.setElevation(20f * mDp);
        sheet.setClipToOutline(true);
        sheet.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(
                                0, 0, view.getWidth(), view.getHeight() + Math.round(r), r);
                    }
                });
        return base;
    }

    /**
     * Viewport that measures Home (child 0) naturally and constrains any pushed sub-page (History,
     * Downloads) to Home's exact measured height so sheet size never jumps on push/pop or IME.
     */
    private static final class PageViewport extends FrameLayout {
        PageViewport(Context context) {
            super(context);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (getChildCount() == 0) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
                return;
            }
            View home = getChildAt(0);
            measureChildWithMargins(home, widthMeasureSpec, 0, heightMeasureSpec, 0);
            int w = home.getMeasuredWidth();
            int h = home.getMeasuredHeight();
            int exactW = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
            int exactH = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY);
            for (int i = 1; i < getChildCount(); i++) {
                View sub = getChildAt(i);
                if (sub.getVisibility() != GONE) {
                    sub.measure(exactW, exactH);
                }
            }
            setMeasuredDimension(
                    resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec));
        }
    }

    private int dp(float v) {
        return Math.round(v * mDp);
    }

    // ---------------------------------------------------------------------------------------
    // Uniform 1x4 quick toggle pill (centered icon + clean label, restrained active state).

    private final class QuickToggle {
        final LinearLayout root;
        final SheetIcon icon;
        final TextView label;
        final boolean enabled;
        final boolean emeraldWhenActive;

        QuickToggle(
                Context context,
                int iconType,
                String text,
                boolean enabled,
                boolean emeraldWhenActive,
                Runnable onTap) {
            this.enabled = enabled;
            this.emeraldWhenActive = emeraldWhenActive;

            root = new LinearLayout(context);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER);
            root.setPadding(dp(6), dp(10), dp(6), dp(10));
            root.setClickable(enabled);
            root.setAlpha(enabled ? 1f : 0.38f);
            if (enabled) root.setOnClickListener(v -> onTap.run());

            icon = new SheetIcon(mDp, iconType);
            ImageView iv = new ImageView(context);
            iv.setImageDrawable(icon);
            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(22), dp(22));
            icLp.bottomMargin = dp(6);
            root.addView(iv, icLp);

            label = new TextView(context);
            label.setText(text);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setGravity(Gravity.CENTER);
            root.addView(label);
        }

        void setLabel(String text) {
            label.setText(text);
        }

        void setActive(boolean on) {
            boolean active = on && enabled;
            int fill;
            int stroke = Color.TRANSPARENT;
            int fg;
            if (!active) {
                fill = mSurface;
                fg = mMuted;
            } else if (emeraldWhenActive) {
                fill = mDark ? 0x2422C55E : 0x1E16A34A;
                stroke = mDark ? 0x4834D399 : 0x3A16A34A;
                fg = mDark ? 0xFF4ADE80 : 0xFF15803D;
            } else {
                Context ctx = root.getContext();
                if (!mIncognito && BoneAccent.isGlass(ctx)) {
                    fill = mDark ? 0x28FFFFFF : 0x1A141418;
                    stroke = mDark ? 0x3DFFFFFF : 0x28141418;
                    fg = mInk;
                } else {
                    int accent = BoneAccent.highlight(ctx, mDark, mIncognito);
                    fill = (0x24 << 24) | (accent & 0x00FFFFFF);
                    stroke = (0x4D << 24) | (accent & 0x00FFFFFF);
                    fg = accent;
                }
            }
            root.setBackground(makeRippleRoundedBordered(fill, stroke, mRipple, dp(18)));
            icon.setColor(fg);
            label.setTextColor(active ? fg : mInk);
            root.invalidate();
        }
    }

    // ---------------------------------------------------------------------------------------
    // Single-motion interactive drag-to-dismiss sheet (NO half-way peek detent).

    private final class DragSheet extends LinearLayout {
        private final float mSlop;
        private boolean mDragging;
        private float mDownX;
        private float mDownY;
        private float mStartSheetY;
        private @Nullable VelocityTracker mVelocity;

        DragSheet(Context context) {
            super(context);
            mSlop = ViewConfiguration.get(context).getScaledTouchSlop() * 0.65f;
        }

        private void beginDrag(MotionEvent e) {
            mDragging = true;
            stopSheetSpring();
            mDismissing = false;
            mDismissPending = false;
            mAfterDismiss = null;
            mStartSheetY = mSheetY.x;
            mSheetY.set(mSheetY.x);
            if (mVelocity != null) mVelocity.recycle();
            mVelocity = VelocityTracker.obtain();
            mVelocity.addMovement(e);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            if (mDismissPending && mAfterDismiss != null) return true;
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                mDragging = false;
                mDownX = e.getRawX();
                mDownY = e.getRawY();
                return false;
            }
            if (action == MotionEvent.ACTION_MOVE && !mDragging) {
                float dx = e.getRawX() - mDownX;
                float dy = e.getRawY() - mDownY;
                ScrollView activeScroll =
                        mActiveSubPage != null ? mActiveSubPage.scrollView() : mBodyScroll;
                boolean canScrollUp = activeScroll != null && activeScroll.canScrollVertically(-1);
                boolean canScrollDown = activeScroll != null && activeScroll.canScrollVertically(1);
                boolean vertical = Math.abs(dy) > mSlop && Math.abs(dy) > Math.abs(dx) * 1.1f;
                if (vertical
                        && ((dy > 0 && !canScrollUp)
                                || (dy < 0
                                        && ((!mExpanded && mExtraHeightPx > 0)
                                                || (!canScrollUp && !canScrollDown))))) {
                    if (mActiveSubPage != null) mActiveSubPage.hideKeyboard();
                    beginDrag(e);
                    return true;
                }
            }
            return false;
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            stopSheetSpring();
            if (mVelocity != null) {
                mVelocity.recycle();
                mVelocity = null;
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (mDismissPending && mAfterDismiss != null) return true;
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                mDownX = e.getRawX();
                mDownY = e.getRawY();
                beginDrag(e);
                return true;
            }
            if (!mDragging) return super.onTouchEvent(e);
            if (mVelocity != null) mVelocity.addMovement(e);
            if (action == MotionEvent.ACTION_MOVE) {
                float dy = e.getRawY() - mDownY;
                mSheetY.set(mStartSheetY + dy);
                applySheetPose();
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                float vy = 0f;
                if (mVelocity != null) {
                    mVelocity.computeCurrentVelocity(1000);
                    vy = mVelocity.getYVelocity();
                    mVelocity.recycle();
                    mVelocity = null;
                }
                mDragging = false;
                float y = mSheetY.x;
                float maxExpand = effectiveMaxExpand();
                float restH = Math.max(getHeight() - maxExpand, dp(260));
                float projected = y + vy * 0.14f;
                if (action == MotionEvent.ACTION_UP) {
                    if (mExpanded) {
                        // From expanded: strong downward flick or dragging past rest dismisses in
                        // ONE continuous motion (no awkward halfway stop); short downward drag
                        // collapses back to rest.
                        if (projected > restH * 0.20f || vy > 750f * mDp) {
                            mExpanded = false;
                            animateDismissWithVelocity(vy);
                        } else if (projected > -maxExpand * 0.55f || vy > 320f * mDp) {
                            mExpanded = false;
                            mSheetY.to(0f, vy);
                            scheduleSheetSpring();
                        } else {
                            mSheetY.to(-maxExpand, vy);
                            scheduleSheetSpring();
                        }
                    } else {
                        // From rest: pull down past 24% or downward flick dismisses completely;
                        // pull up past 35% of extra height or upward flick expands smoothly.
                        if (projected > restH * 0.24f || vy > 450f * mDp) {
                            animateDismissWithVelocity(vy);
                        } else if (maxExpand > 0f
                                && (projected < -maxExpand * 0.35f || vy < -500f * mDp)) {
                            mExpanded = true;
                            mSheetY.to(-maxExpand, vy);
                            scheduleSheetSpring();
                        } else {
                            mSheetY.to(0f, vy);
                            scheduleSheetSpring();
                        }
                    }
                } else {
                    mSheetY.to(mExpanded ? -maxExpand : 0f, vy);
                    scheduleSheetSpring();
                }
                return true;
            }
            return true;
        }
    }

    // ---------------------------------------------------------------------------------------
    // Crisp uniform 1.8dp rounded-stroke vector icons.

    private static final class SheetIcon extends Drawable {
        static final int SHIELD = 0;
        static final int MOON = 1;
        static final int DESKTOP = 2;
        static final int PIN = 3;
        static final int FIND = 4;
        static final int OPEN_APP = 5;
        static final int COPY = 6;
        static final int SHARE = 7;
        static final int HISTORY = 8;
        static final int DOWNLOADS = 9;
        static final int SETTINGS = 10;
        static final int CHEVRON = 11;
        static final int PRIVATE = 12;
        static final int QR = 13;
        static final int RELOAD = 14;
        static final int TRASH = 15;

        private final float mDp;
        private final int mType;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final RectF mRect = new RectF();
        private int mColor = Color.WHITE;

        SheetIcon(float dp, int type) {
            mDp = dp;
            mType = type;
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setStrokeWidth(1.8f * dp);
        }

        void setColor(int color) {
            mColor = color;
            invalidateSelf();
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round(20 * mDp);
        }

        @Override
        public int getIntrinsicHeight() {
            return Math.round(20 * mDp);
        }

        @Override
        public void draw(Canvas c) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            float d = mDp;
            mPaint.setColor(mColor);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(1.8f * d);
            mPath.rewind();

            switch (mType) {
                case SHIELD:
                    mPath.moveTo(cx, cy - 8.0f * d);
                    mPath.lineTo(cx + 6.6f * d, cy - 4.7f * d);
                    mPath.lineTo(cx + 6.6f * d, cy + 0.4f * d);
                    mPath.quadTo(cx + 6.3f * d, cy + 5.8f * d, cx, cy + 8.2f * d);
                    mPath.quadTo(cx - 6.3f * d, cy + 5.8f * d, cx - 6.6f * d, cy + 0.4f * d);
                    mPath.lineTo(cx - 6.6f * d, cy - 4.7f * d);
                    mPath.close();
                    c.drawPath(mPath, mPaint);
                    mPath.rewind();
                    mPath.moveTo(cx - 2.6f * d, cy + 0.2f * d);
                    mPath.lineTo(cx - 0.5f * d, cy + 2.3f * d);
                    mPath.lineTo(cx + 3.2f * d, cy - 1.9f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case MOON:
                    mRect.set(cx - 6.8f * d, cy - 6.8f * d, cx + 6.8f * d, cy + 6.8f * d);
                    c.drawArc(mRect, 45f, 225f, false, mPaint);
                    mPath.moveTo(cx - 0.2f * d, cy - 6.8f * d);
                    mPath.quadTo(cx - 1.5f * d, cy + 1.5f * d, cx + 4.8f * d, cy + 4.8f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case DESKTOP:
                    mRect.set(cx - 7.8f * d, cy - 6.2f * d, cx + 7.8f * d, cy + 3.4f * d);
                    c.drawRoundRect(mRect, 2.2f * d, 2.2f * d, mPaint);
                    c.drawLine(cx, cy + 3.4f * d, cx, cy + 7.0f * d, mPaint);
                    c.drawLine(cx - 3.5f * d, cy + 7.0f * d, cx + 3.5f * d, cy + 7.0f * d, mPaint);
                    break;
                case PIN:
                    c.drawLine(cx, cy + 2.4f * d, cx, cy + 8.0f * d, mPaint);
                    mPath.moveTo(cx - 4.0f * d, cy - 7.2f * d);
                    mPath.lineTo(cx + 4.0f * d, cy - 7.2f * d);
                    mPath.lineTo(cx + 2.9f * d, cy - 1.4f * d);
                    mPath.lineTo(cx + 5.5f * d, cy + 2.4f * d);
                    mPath.lineTo(cx - 5.5f * d, cy + 2.4f * d);
                    mPath.lineTo(cx - 2.9f * d, cy - 1.4f * d);
                    mPath.close();
                    c.drawPath(mPath, mPaint);
                    break;
                case FIND:
                    c.drawCircle(cx - 1.4f * d, cy - 1.4f * d, 5.5f * d, mPaint);
                    c.drawLine(cx + 2.6f * d, cy + 2.6f * d, cx + 7.0f * d, cy + 7.0f * d, mPaint);
                    break;
                case OPEN_APP:
                    mPath.moveTo(cx + 2.4f * d, cy - 6.6f * d);
                    mPath.lineTo(cx + 6.6f * d, cy - 6.6f * d);
                    mPath.lineTo(cx + 6.6f * d, cy - 2.4f * d);
                    c.drawPath(mPath, mPaint);
                    c.drawLine(cx - 1.0f * d, cy + 1.0f * d, cx + 6.3f * d, cy - 6.3f * d, mPaint);
                    mPath.rewind();
                    mPath.moveTo(cx - 1.5f * d, cy - 6.0f * d);
                    mPath.lineTo(cx - 6.2f * d, cy - 6.0f * d);
                    mPath.lineTo(cx - 6.2f * d, cy + 6.2f * d);
                    mPath.lineTo(cx + 6.0f * d, cy + 6.2f * d);
                    mPath.lineTo(cx + 6.0f * d, cy + 1.5f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case COPY:
                    mRect.set(cx - 2.0f * d, cy - 2.0f * d, cx + 6.4f * d, cy + 6.4f * d);
                    c.drawRoundRect(mRect, 1.8f * d, 1.8f * d, mPaint);
                    mPath.moveTo(cx - 4.4f * d, cy + 2.2f * d);
                    mPath.lineTo(cx - 6.2f * d, cy + 2.2f * d);
                    mPath.lineTo(cx - 6.2f * d, cy - 6.2f * d);
                    mPath.lineTo(cx + 2.2f * d, cy - 6.2f * d);
                    mPath.lineTo(cx + 2.2f * d, cy - 4.4f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case SHARE:
                    c.drawLine(cx, cy - 7.0f * d, cx, cy + 2.0f * d, mPaint);
                    mPath.moveTo(cx - 3.4f * d, cy - 3.6f * d);
                    mPath.lineTo(cx, cy - 7.2f * d);
                    mPath.lineTo(cx + 3.4f * d, cy - 3.6f * d);
                    c.drawPath(mPath, mPaint);
                    mPath.rewind();
                    mPath.moveTo(cx - 6.2f * d, cy + 1.0f * d);
                    mPath.lineTo(cx - 6.2f * d, cy + 6.6f * d);
                    mPath.lineTo(cx + 6.2f * d, cy + 6.6f * d);
                    mPath.lineTo(cx + 6.2f * d, cy + 1.0f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case HISTORY:
                    c.drawCircle(cx, cy, 6.6f * d, mPaint);
                    c.drawLine(cx, cy - 3.6f * d, cx, cy + 0.2f * d, mPaint);
                    c.drawLine(cx, cy + 0.2f * d, cx + 2.8f * d, cy + 2.0f * d, mPaint);
                    break;
                case DOWNLOADS:
                    c.drawLine(cx, cy - 6.6f * d, cx, cy + 2.4f * d, mPaint);
                    mPath.moveTo(cx - 3.6f * d, cy - 1.0f * d);
                    mPath.lineTo(cx, cy + 2.8f * d);
                    mPath.lineTo(cx + 3.6f * d, cy - 1.0f * d);
                    c.drawPath(mPath, mPaint);
                    c.drawLine(cx - 5.8f * d, cy + 6.4f * d, cx + 5.8f * d, cy + 6.4f * d, mPaint);
                    break;
                case SETTINGS:
                    // Crisp horizontal settings sliders icon (unmistakable & modern).
                    c.drawLine(cx - 7.0f * d, cy - 3.6f * d, cx - 3.8f * d, cy - 3.6f * d, mPaint);
                    c.drawCircle(cx - 1.4f * d, cy - 3.6f * d, 2.3f * d, mPaint);
                    c.drawLine(cx + 1.0f * d, cy - 3.6f * d, cx + 7.0f * d, cy - 3.6f * d, mPaint);
                    c.drawLine(cx - 7.0f * d, cy + 3.6f * d, cx + 0.6f * d, cy + 3.6f * d, mPaint);
                    c.drawCircle(cx + 3.0f * d, cy + 3.6f * d, 2.3f * d, mPaint);
                    c.drawLine(cx + 5.4f * d, cy + 3.6f * d, cx + 7.0f * d, cy + 3.6f * d, mPaint);
                    break;
                case CHEVRON:
                    mPaint.setStrokeWidth(1.6f * d);
                    mPath.moveTo(cx - 2.2f * d, cy - 4.4f * d);
                    mPath.lineTo(cx + 2.4f * d, cy);
                    mPath.lineTo(cx - 2.2f * d, cy + 4.4f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case PRIVATE:
                    c.drawLine(cx - 7.5f * d, cy - 0.6f * d, cx + 7.5f * d, cy - 0.6f * d, mPaint);
                    mPath.moveTo(cx - 5.2f * d, cy - 0.6f * d);
                    mPath.lineTo(cx - 3.6f * d, cy - 6.2f * d);
                    mPath.lineTo(cx, cy - 5.0f * d);
                    mPath.lineTo(cx + 3.6f * d, cy - 6.2f * d);
                    mPath.lineTo(cx + 5.2f * d, cy - 0.6f * d);
                    c.drawPath(mPath, mPaint);
                    c.drawCircle(cx - 3.4f * d, cy + 4.2f * d, 2.6f * d, mPaint);
                    c.drawCircle(cx + 3.4f * d, cy + 4.2f * d, 2.6f * d, mPaint);
                    c.drawLine(cx - 0.8f * d, cy + 4.2f * d, cx + 0.8f * d, cy + 4.2f * d, mPaint);
                    break;
                case QR:
                    mRect.set(cx - 6.8f * d, cy - 6.8f * d, cx - 1.4f * d, cy - 1.4f * d);
                    c.drawRoundRect(mRect, 1.2f * d, 1.2f * d, mPaint);
                    mRect.set(cx + 1.4f * d, cy - 6.8f * d, cx + 6.8f * d, cy - 1.4f * d);
                    c.drawRoundRect(mRect, 1.2f * d, 1.2f * d, mPaint);
                    mRect.set(cx - 6.8f * d, cy + 1.4f * d, cx - 1.4f * d, cy + 6.8f * d);
                    c.drawRoundRect(mRect, 1.2f * d, 1.2f * d, mPaint);
                    c.drawLine(cx + 2.0f * d, cy + 2.0f * d, cx + 6.6f * d, cy + 2.0f * d, mPaint);
                    c.drawLine(cx + 2.0f * d, cy + 6.4f * d, cx + 4.4f * d, cy + 6.4f * d, mPaint);
                    c.drawLine(cx + 6.4f * d, cy + 4.4f * d, cx + 6.4f * d, cy + 6.6f * d, mPaint);
                    break;
                case RELOAD:
                    mRect.set(cx - 6.2f * d, cy - 6.2f * d, cx + 6.2f * d, cy + 6.2f * d);
                    c.drawArc(mRect, -50f, 290f, false, mPaint);
                    mPath.moveTo(cx + 1.4f * d, cy - 7.6f * d);
                    mPath.lineTo(cx + 5.6f * d, cy - 4.4f * d);
                    mPath.lineTo(cx + 2.2f * d, cy - 1.2f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case TRASH:
                    c.drawLine(cx - 6.6f * d, cy - 4.4f * d, cx + 6.6f * d, cy - 4.4f * d, mPaint);
                    mPath.moveTo(cx - 2.6f * d, cy - 4.4f * d);
                    mPath.lineTo(cx - 2.0f * d, cy - 7.0f * d);
                    mPath.lineTo(cx + 2.0f * d, cy - 7.0f * d);
                    mPath.lineTo(cx + 2.6f * d, cy - 4.4f * d);
                    c.drawPath(mPath, mPaint);
                    mPath.rewind();
                    mPath.moveTo(cx - 5.2f * d, cy - 4.4f * d);
                    mPath.lineTo(cx - 4.4f * d, cy + 6.6f * d);
                    mPath.lineTo(cx + 4.4f * d, cy + 6.6f * d);
                    mPath.lineTo(cx + 5.2f * d, cy - 4.4f * d);
                    c.drawPath(mPath, mPaint);
                    break;
            }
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
}
