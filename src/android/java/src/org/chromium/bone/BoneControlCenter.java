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
import android.net.Uri;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.R;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.desktop_site.DesktopSiteUtils;
import org.chromium.chrome.browser.download.DownloadOpenSource;
import org.chromium.chrome.browser.download.DownloadUtils;
import org.chromium.chrome.browser.history.HistoryManagerUtils;
import org.chromium.chrome.browser.night_mode.WebContentsDarkModeController;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.settings.SettingsNavigationFactory;
import org.chromium.chrome.browser.share.ShareDelegate;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab.TabFavicon;
import org.chromium.chrome.browser.tab.TabUtils;
import org.chromium.chrome.browser.ui.messages.snackbar.Snackbar;
import org.chromium.chrome.browser.ui.messages.snackbar.SnackbarManager.SnackbarController;
import org.chromium.components.browser_ui.site_settings.WebsitePreferenceBridge;
import org.chromium.components.content_settings.ContentSetting;
import org.chromium.components.content_settings.ContentSettingsType;
import org.chromium.components.embedder_support.util.UrlUtilities;
import org.chromium.content_public.browser.WebContents;
import org.chromium.ui.base.Clipboard;
import org.chromium.url.GURL;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Bone v3's frosted liquid-glass bottom Control Center card (replaces Chrome's legacy kebab menu
 * on phones).
 *
 * <p>Locked v3 feature set:
 * <ul>
 *   <li>Header: page favicon, domain, title, Copy URL, Share.
 *   <li>2x2 quick toggles: Ad Shield (Active / Paused — never a blocked counter), Darken Sites,
 *       Desktop Site, Pin Tab (Arc-style persistent pin).
 *   <li>Action rows: Find in Page, Open in App (shown only when an installed app handles the URL),
 *       Scan QR Code.
 *   <li>Footer: History, Downloads, Settings.
 * </ul>
 */
@NullMarked
final class BoneControlCenter {
    private static final int SCRIM_COLOR = 0x7A000000;
    private static final int CARD_BG = 0xF514151B;
    private static final int CARD_RIM = 0x2AFFFFFF;
    private static final int CARD_SHEEN_TOP = 0x1EFFFFFF;
    private static final int HANDLE_COLOR = 0x3DFFFFFF;
    private static final int INK = 0xFFF5F5F8;
    private static final int MUTED = 0x99F5F5F8;
    private static final int TILE_OFF_BG = 0x16FFFFFF;
    private static final int TILE_ON_BG = 0xFFF4F4F6;
    private static final int TILE_ON_INK = 0xFF141418;
    private static final int TILE_ON_MUTED = 0xA8141418;
    private static final int RIPPLE_DARK = 0x26FFFFFF;
    private static final int RIPPLE_LIGHT = 0x22000000;

    interface Host {
        void onScanQr();

        void onPinsChanged();

        default void onDismissed() {}
    }

    private final ChromeActivity mActivity;
    private final @Nullable Tab mTab;
    private final Host mHost;
    private final float mDp;
    private final Dialog mDialog;
    private final FrameLayout mRoot;
    private final View mScrim;
    private final DragDismissCard mCard;
    private final ScrollView mBodyScroll;
    private final LinearLayout mBody;
    private final TextView mInlineToast;
    private final Runnable mHideInlineToast;
    private final BoneSpring mSheetY = new BoneSpring(0f, 0.5f);
    private final Runnable mSpringFrame = this::stepSheetSpring;
    private boolean mSpringQueued;
    private long mLastSpringNs;
    private boolean mDismissPending;
    private @Nullable Runnable mAfterDismiss;
    private boolean mDismissing;
    private int mNavBottomPx;

    // Live toggle state holders so tapping updates immediately without closing the card.
    private @Nullable ToggleTile mAdTile;
    private @Nullable ToggleTile mDarkTile;
    private @Nullable ToggleTile mDesktopTile;
    private @Nullable ToggleTile mPinTile;

    static @Nullable BoneControlCenter show(
            ChromeActivity activity, @Nullable Tab tab, Host host) {
        if (activity.isFinishing() || activity.isDestroyed()) return null;
        BoneControlCenter sheet = new BoneControlCenter(activity, tab, host);
        sheet.present();
        return sheet;
    }

    private BoneControlCenter(ChromeActivity activity, @Nullable Tab tab, Host host) {
        mActivity = activity;
        mTab = tab;
        mHost = host;
        mDp = activity.getResources().getDisplayMetrics().density;

        boolean hasWebPage =
                tab != null
                        && !tab.isDestroyed()
                        && !tab.isClosing()
                        && !BoneBrowser.isEmptyState(tab)
                        && !tab.isNativePage()
                        && tab.getUrl().isValid()
                        && !UrlUtilities.isNtpUrl(tab.getUrl());
        Profile profile = resolveProfile(activity, tab);

        FrameLayout root = new FrameLayout(activity);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        mScrim = new View(activity);
        mScrim.setBackgroundColor(SCRIM_COLOR);
        mScrim.setAlpha(0f);
        mScrim.setOnClickListener(v -> animateDismiss(null));
        root.addView(mScrim, new FrameLayout.LayoutParams(-1, -1));

        mCard = new DragDismissCard(activity);
        mCard.setOrientation(LinearLayout.VERTICAL);
        mCard.setClickable(true);
        applyCardSurface(mCard, mDp);
        mCard.setPadding(dp(16), dp(10), dp(16), dp(20));

        // Grab handle (stays outside scroll so it is always draggable).
        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(dp(2));
        handleBg.setColor(HANDLE_COLOR);
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(36), dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(10);
        mCard.addView(handle, handleLp);

        mBodyScroll = new ScrollView(activity);
        mBodyScroll.setVerticalScrollBarEnabled(false);
        mBodyScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        mBody = new LinearLayout(activity);
        mBody.setOrientation(LinearLayout.VERTICAL);
        mBodyScroll.addView(mBody, new FrameLayout.LayoutParams(-1, -2));
        mCard.addView(mBodyScroll, new LinearLayout.LayoutParams(-1, -2));

        // Header: favicon + domain + title + Copy + Share.
        mBody.addView(buildHeader(activity, tab, hasWebPage), new LinearLayout.LayoutParams(-1, -2));

        // Hairline divider.
        View divider = new View(activity);
        divider.setBackgroundColor(0x18FFFFFF);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        divLp.topMargin = dp(10);
        divLp.bottomMargin = dp(12);
        mBody.addView(divider, divLp);

        // 2x2 Quick-Toggle Grid.
        LinearLayout row1 = new LinearLayout(activity);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        mAdTile =
                new ToggleTile(
                        activity,
                        TileIcon.SHIELD,
                        "Ad Shield",
                        hasWebPage && profile != null,
                        this::toggleAdShield);
        mDarkTile =
                new ToggleTile(
                        activity,
                        TileIcon.MOON,
                        "Darken Sites",
                        profile != null,
                        this::toggleDarkenSites);
        LinearLayout.LayoutParams halfL = new LinearLayout.LayoutParams(0, dp(62), 1f);
        halfL.setMarginEnd(dp(8));
        row1.addView(mAdTile.root, halfL);
        row1.addView(mDarkTile.root, new LinearLayout.LayoutParams(0, dp(62), 1f));
        LinearLayout.LayoutParams row1Lp = new LinearLayout.LayoutParams(-1, -2);
        row1Lp.bottomMargin = dp(8);
        mBody.addView(row1, row1Lp);

        LinearLayout row2 = new LinearLayout(activity);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        mDesktopTile =
                new ToggleTile(
                        activity,
                        TileIcon.DESKTOP,
                        "Desktop Site",
                        hasWebPage && tab != null && tab.getWebContents() != null,
                        this::toggleDesktopSite);
        boolean canPin = hasWebPage && tab != null && !tab.isIncognitoBranded();
        mPinTile =
                new ToggleTile(
                        activity, TileIcon.PIN, "Pin Tab", canPin, this::togglePinTab);
        LinearLayout.LayoutParams halfL2 = new LinearLayout.LayoutParams(0, dp(62), 1f);
        halfL2.setMarginEnd(dp(8));
        row2.addView(mDesktopTile.root, halfL2);
        row2.addView(mPinTile.root, new LinearLayout.LayoutParams(0, dp(62), 1f));
        LinearLayout.LayoutParams row2Lp = new LinearLayout.LayoutParams(-1, -2);
        row2Lp.bottomMargin = dp(10);
        mBody.addView(row2, row2Lp);

        syncToggles();

        // Compact action rows.
        if (hasWebPage && tab != null && tab.getWebContents() != null) {
            addActionRow(
                    activity,
                    TileIcon.FIND,
                    "Find in Page",
                    null,
                    () -> mActivity.onOptionsItemSelected(R.id.find_in_page_id, null));
        }

        // Open in App — ONLY shown when a non-browser installed app handles the URL (never inline).
        AppHandler appHandler =
                hasWebPage && tab != null ? resolveInstalledApp(activity, tab.getUrl()) : null;
        if (appHandler != null) {
            addActionRow(
                    activity,
                    TileIcon.OPEN_APP,
                    "Open in " + appHandler.appName,
                    "Installed",
                    appHandler.launch);
        }

        addActionRow(activity, TileIcon.QR, "Scan QR Code", "Camera", mHost::onScanQr);

        // Footer: History · Downloads · Settings.
        View footDiv = new View(activity);
        footDiv.setBackgroundColor(0x16FFFFFF);
        LinearLayout.LayoutParams footDivLp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        footDivLp.topMargin = dp(4);
        footDivLp.bottomMargin = dp(10);
        mBody.addView(footDiv, footDivLp);

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.addView(
                makeFooterButton(
                        activity,
                        "History",
                        () -> {
                            Profile p = resolveProfile(mActivity, mTab);
                            if (p != null) {
                                HistoryManagerUtils.showHistoryManager(
                                        mActivity.getWindowAndroid(), mTab, p);
                            } else {
                                mActivity.onOptionsItemSelected(R.id.open_history_menu_id, null);
                            }
                        }),
                footerLp(true));
        footer.addView(
                makeFooterButton(
                        activity,
                        "Downloads",
                        () -> {
                            Profile p = resolveProfile(mActivity, mTab);
                            DownloadUtils.showDownloadManager(
                                    mActivity,
                                    mTab,
                                    p != null ? p.getOtrProfileId() : null,
                                    DownloadOpenSource.MENU);
                        }),
                footerLp(true));
        footer.addView(
                makeFooterButton(
                        activity,
                        "Settings",
                        () ->
                                SettingsNavigationFactory.createSettingsNavigation()
                                        .startSettings(mActivity)),
                footerLp(false));
        mBody.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout.LayoutParams cardLp =
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cardLp.leftMargin = 0;
        cardLp.rightMargin = 0;
        cardLp.bottomMargin = 0;
        mRoot = root;
        root.addView(mCard, cardLp);

        // Inline frosted toast pill shown inside the Dialog window so toggles that keep the sheet
        // open (e.g. Pin Tab) show feedback above the sheet instead of behind it.
        mInlineToast = new TextView(activity);
        mInlineToast.setTextColor(0xFFF4F4F6);
        mInlineToast.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mInlineToast.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        mInlineToast.setSingleLine(true);
        mInlineToast.setEllipsize(TextUtils.TruncateAt.END);
        mInlineToast.setPadding(dp(18), dp(10), dp(18), dp(10));
        GradientDrawable toastBg = new GradientDrawable();
        toastBg.setCornerRadius(dp(22));
        toastBg.setColor(0xEB16161B);
        toastBg.setStroke(Math.max(1, dp(1)), 0x2EFFFFFF);
        mInlineToast.setBackground(toastBg);
        mInlineToast.setElevation(dp(14));
        mInlineToast.setVisibility(View.GONE);
        mInlineToast.setAlpha(0f);
        FrameLayout.LayoutParams toastLp =
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        toastLp.topMargin = dp(56);
        root.addView(mInlineToast, toastLp);
        mHideInlineToast =
                () ->
                        mInlineToast
                                .animate()
                                .alpha(0f)
                                .setDuration(160)
                                .withEndAction(() -> mInlineToast.setVisibility(View.GONE))
                                .start();

        root.setOnApplyWindowInsetsListener(
                (v, insets) -> {
                    var nav = insets.getInsets(WindowInsets.Type.navigationBars());
                    var status = insets.getInsets(WindowInsets.Type.statusBars());
                    var cutout = insets.getInsets(WindowInsets.Type.displayCutout());
                    int sideL = Math.max(nav.left, cutout.left);
                    int sideR = Math.max(nav.right, cutout.right);
                    int top = Math.max(status.top, cutout.top) + dp(24);
                    mNavBottomPx = Math.max(nav.bottom, cutout.bottom);
                    // Edge-to-edge full width on phones; capped cleanly only on wide tablets/landscape.
                    int screenW = activity.getResources().getDisplayMetrics().widthPixels;
                    int targetW =
                            screenW > dp(560) ? dp(480) : ViewGroup.LayoutParams.MATCH_PARENT;
                    FrameLayout.LayoutParams lp =
                            (FrameLayout.LayoutParams) mCard.getLayoutParams();
                    if (lp.width != targetW || lp.topMargin != top) {
                        lp.width = targetW;
                        lp.leftMargin = 0;
                        lp.rightMargin = 0;
                        lp.topMargin = top;
                        lp.bottomMargin = 0;
                        mCard.setLayoutParams(lp);
                    }
                    // Only apply side cutout padding when the sheet spans edge-to-edge; a centered
                    // 480dp landscape card already sits clear of side cutouts.
                    int padL = targetW == ViewGroup.LayoutParams.MATCH_PARENT ? dp(16) + sideL : dp(16);
                    int padR = targetW == ViewGroup.LayoutParams.MATCH_PARENT ? dp(16) + sideR : dp(16);
                    mCard.setPadding(padL, dp(10), padR, dp(18) + mNavBottomPx);
                    if (mInlineToast.getLayoutParams() instanceof FrameLayout.LayoutParams tlp) {
                        tlp.topMargin = Math.max(status.top, cutout.top) + dp(14);
                        mInlineToast.setLayoutParams(tlp);
                    }
                    return insets;
                });

        mDialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);
        mDialog.setContentView(root);
        mDialog.setCancelable(true);
        mDialog.setCanceledOnTouchOutside(true);
        mDialog.setOnCancelListener(d -> mDismissing = true);
        mDialog.setOnDismissListener(
                d -> {
                    stopSheetSpring();
                    mInlineToast.removeCallbacks(mHideInlineToast);
                    mHost.onDismissed();
                });
        Window window = mDialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setDecorFitsSystemWindows(false);
            window.setNavigationBarContrastEnforced(false);
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            window.setAttributes(attrs);
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                // Dark scrim & sheet sit behind both system bars: keep both status icons and nav
                // pill light even when the system is in Light mode.
                controller.setSystemBarsAppearance(
                        0,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        }
    }

    private LinearLayout buildHeader(Context context, @Nullable Tab tab, boolean hasWebPage) {
        LinearLayout head = new LinearLayout(context);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        // 36dp rounded favicon / monogram badge.
        FrameLayout favBox = new FrameLayout(context);
        GradientDrawable favBg = new GradientDrawable();
        favBg.setCornerRadius(dp(11));
        Bitmap favBmp = hasWebPage && tab != null ? TabFavicon.getBitmap(tab) : null;
        String domain = hasWebPage && tab != null ? displayHost(tab.getUrl()) : "bone";
        String title =
                hasWebPage && tab != null && !TextUtils.isEmpty(tab.getTitle())
                        ? tab.getTitle()
                        : (hasWebPage ? domain : "No open tab");
        if (favBmp != null) {
            // Pick light backing only when the favicon's visible pixels are dark (black logos on
            // transparent), and dark backing when the favicon itself is light/white (e.g. GitHub's
            // dark-mode white octocat).
            favBg.setColor(isDarkFavicon(favBmp) ? 0xEEF5F5F8 : 0x26FFFFFF);
            favBox.setBackground(favBg);
            ImageView iv = new ImageView(context);
            iv.setImageDrawable(new BitmapDrawable(context.getResources(), favBmp));
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER);
            favBox.addView(iv, ivLp);
        } else {
            boolean incog = tab != null && tab.isIncognitoBranded();
            favBg.setColor(
                    hasWebPage ? BoneAccent.buttonFill(context, true, incog) : 0xFF3F3F46);
            favBg.setStroke(Math.max(1, dp(0.8f)), 0x2EFFFFFF);
            favBox.setBackground(favBg);
            TextView mono = new TextView(context);
            mono.setText(domain.isEmpty() ? "B" : domain.substring(0, 1).toUpperCase());
            mono.setTextColor(Color.WHITE);
            mono.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            mono.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            mono.setGravity(Gravity.CENTER);
            favBox.addView(mono, new FrameLayout.LayoutParams(-1, -1));
        }
        LinearLayout.LayoutParams favLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        favLp.setMarginEnd(dp(10));
        head.addView(favBox, favLp);

        LinearLayout info = new LinearLayout(context);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView domView = new TextView(context);
        domView.setText(domain);
        domView.setTextColor(INK);
        domView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        domView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        domView.setSingleLine(true);
        domView.setEllipsize(TextUtils.TruncateAt.END);
        TextView titleView = new TextView(context);
        titleView.setText(title);
        titleView.setTextColor(MUTED);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(domView);
        info.addView(titleView);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(0, -2, 1f);
        infoLp.setMarginEnd(dp(8));
        head.addView(info, infoLp);

        if (hasWebPage && tab != null) {
            ImageButton copyBtn =
                    makeCircleIconButton(
                            context,
                            new TileIcon(mDp, TileIcon.COPY),
                            "Copy link",
                            () -> {
                                Clipboard.getInstance().copyUrlToClipboard(tab.getUrl());
                                BoneHaptics.tick(mCard);
                                showQuickToast("Copied " + domain);
                            });
            LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(dp(38), dp(38));
            copyLp.setMarginEnd(dp(8));
            head.addView(copyBtn, copyLp);

            ImageButton shareBtn =
                    makeCircleIconButton(
                            context,
                            new TileIcon(mDp, TileIcon.SHARE),
                            "Share",
                            () -> {
                                ShareDelegate share = mActivity.getShareDelegateSupplier().get();
                                if (share != null) {
                                    share.share(
                                            tab,
                                            /* shareDirectly= */ false,
                                            ShareDelegate.ShareOrigin.OVERFLOW_MENU);
                                }
                            });
            head.addView(shareBtn, new LinearLayout.LayoutParams(dp(38), dp(38)));
        }
        return head;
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

        if (mAdTile != null) {
            boolean adActive = true;
            if (hasWebPage && profile != null && mTab != null) {
                @ContentSetting
                int setting =
                        WebsitePreferenceBridge.getContentSetting(
                                profile, ContentSettingsType.ADS, mTab.getUrl(), mTab.getUrl());
                adActive = setting != ContentSetting.ALLOW;
            }
            mAdTile.setState(adActive, adActive ? "Active" : "Paused");
        }
        if (mDarkTile != null) {
            Profile baseProfile = profile != null ? profile.getOriginalProfile() : null;
            boolean darkOn =
                    baseProfile != null
                            && WebContentsDarkModeController.isGlobalUserSettingsEnabled(
                                    baseProfile);
            mDarkTile.setState(darkOn, darkOn ? "Active" : "Off");
        }
        if (mDesktopTile != null) {
            boolean desktopOn =
                    hasWebPage
                            && mTab != null
                            && TabUtils.isUsingDesktopUserAgent(mTab.getWebContents());
            mDesktopTile.setState(desktopOn, desktopOn ? "Desktop" : "Mobile");
        }
        if (mPinTile != null) {
            boolean pinned = hasWebPage && BonePinStore.isTabPinned(mTab);
            mPinTile.setLabel(pinned ? "Pinned" : "Pin Tab");
            mPinTile.setState(pinned, pinned ? "Tap to unpin" : "Protect from close");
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
        BoneHaptics.tick(mCard);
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
        BoneHaptics.tick(mCard);
        syncToggles();
    }

    private void toggleDesktopSite() {
        Profile profile = resolveProfile(mActivity, mTab);
        if (profile == null || mTab == null || mTab.getWebContents() == null) return;
        boolean next = !mTab.getWebContents().getNavigationController().getUseDesktopUserAgent();
        DesktopSiteUtils.setRequestDesktopSiteContentSettingsForUrl(profile, mTab.getUrl(), next);
        TabUtils.switchUserAgent(mTab, next);
        BoneHaptics.tick(mCard);
        syncToggles();
    }

    private void togglePinTab() {
        if (mTab == null || mTab.isDestroyed() || mTab.isIncognitoBranded()) return;
        BonePinStore.Pin existing = BonePinStore.findByTabId(mTab.getId());
        if (existing != null) {
            BonePinStore.unpin(existing);
            showQuickToast("Unpinned " + existing.shortLabel());
        } else {
            BonePinStore.Pin created = BonePinStore.pinTab(mTab);
            if (created != null) showQuickToast("Pinned " + created.shortLabel());
        }
        BoneHaptics.tick(mCard);
        syncToggles();
        mHost.onPinsChanged();
    }

    private void addActionRow(
            Context context,
            int iconType,
            String label,
            @Nullable String subtitle,
            Runnable action) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), 0, dp(14), 0);
        row.setBackground(makeRippleRounded(TILE_OFF_BG, RIPPLE_DARK, dp(14)));
        row.setClickable(true);
        row.setOnClickListener(v -> animateDismiss(action));

        ImageView icon = new ImageView(context);
        TileIcon drawable = new TileIcon(mDp, iconType);
        drawable.setColor(INK);
        icon.setImageDrawable(drawable);
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(20), dp(20));
        icLp.setMarginEnd(dp(11));
        row.addView(icon, icLp);

        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextColor(INK);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.8f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));

        if (!TextUtils.isEmpty(subtitle)) {
            TextView sub = new TextView(context);
            sub.setText(subtitle);
            sub.setTextColor(MUTED);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            row.addView(sub, new LinearLayout.LayoutParams(-2, -2));
        }

        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, dp(45));
        rowLp.bottomMargin = dp(6);
        mBody.addView(row, rowLp);
    }

    private static final class AppHandler {
        final String appName;
        final Runnable launch;

        AppHandler(String appName, Runnable launch) {
            this.appName = appName;
            this.launch = launch;
        }
    }

    /**
     * Resolves an installed non-browser Android app that handles {@code url} (e.g. YouTube,
     * Reddit, Spotify, Maps). Returns null if only web browsers handle it.
     */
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

    private LinearLayout.LayoutParams footerLp(boolean marginEnd) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        if (marginEnd) lp.setMarginEnd(dp(6));
        return lp;
    }

    private TextView makeFooterButton(Context context, String label, Runnable action) {
        TextView btn = new TextView(context);
        btn.setText(label);
        btn.setTextColor(INK);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(makeRippleRounded(TILE_OFF_BG, RIPPLE_DARK, dp(12)));
        btn.setClickable(true);
        btn.setOnClickListener(v -> animateDismiss(action));
        return btn;
    }

    private ImageButton makeCircleIconButton(
            Context context, TileIcon icon, String description, Runnable action) {
        icon.setColor(INK);
        ImageButton btn = new ImageButton(context);
        btn.setImageDrawable(icon);
        btn.setScaleType(ImageView.ScaleType.CENTER);
        btn.setContentDescription(description);
        btn.setBackground(makeRippleRounded(TILE_OFF_BG, RIPPLE_DARK, dp(19)));
        btn.setOnClickListener(v -> animateDismiss(action));
        return btn;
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

    private void showQuickToast(String msg) {
        if (mActivity.isActivityFinishingOrDestroyed()) return;
        if (mDialog.isShowing() && !mDismissing) {
            mInlineToast.removeCallbacks(mHideInlineToast);
            mInlineToast.animate().cancel();
            mInlineToast.setText(msg);
            mInlineToast.setVisibility(View.VISIBLE);
            mInlineToast.setAlpha(0f);
            mInlineToast.setTranslationY(-dp(8));
            mInlineToast.animate().alpha(1f).translationY(0f).setDuration(140).start();
            mInlineToast.postDelayed(mHideInlineToast, 1_900);
            return;
        }
        Snackbar sb =
                Snackbar.make(
                                msg,
                                new SnackbarController() {},
                                Snackbar.TYPE_NOTIFICATION,
                                Snackbar.UMA_UNKNOWN)
                        .setDuration(2_000);
        mActivity.getSnackbarManager().showSnackbar(sb);
    }

    private static @Nullable Profile resolveProfile(ChromeActivity activity, @Nullable Tab tab) {
        if (tab != null && !tab.isDestroyed()) return tab.getProfile();
        if (activity.areTabModelsInitialized()) {
            return activity.getTabModelSelector().getCurrentModel().getProfile();
        }
        return null;
    }

    private static boolean isDarkFavicon(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) return false;
        int stepX = Math.max(1, w / 8);
        int stepY = Math.max(1, h / 8);
        double lumSum = 0;
        int count = 0;
        for (int y = 0; y < h; y += stepY) {
            for (int x = 0; x < w; x += stepX) {
                int c = bmp.getPixel(x, y);
                if (Color.alpha(c) < 64) continue;
                lumSum +=
                        0.2126 * Color.red(c)
                                + 0.7152 * Color.green(c)
                                + 0.0722 * Color.blue(c);
                count++;
            }
        }
        return count > 0 && (lumSum / count) < 120.0;
    }

    private static String displayHost(GURL url) {
        String host = url.getHost();
        if (host.startsWith("www.")) host = host.substring(4);
        return host.isEmpty() ? url.getSpec() : host;
    }

    private void present() {
        mDialog.show();
        mCard.setAlpha(0f);
        mCard.setTranslationY(dp(44));
        mCard.post(
                () -> {
                    if (mDismissing) return;
                    float startY = Math.max(mCard.getHeight(), dp(320));
                    mCard.setAlpha(1f);
                    mSheetY.set(startY);
                    mSheetY.to(0f);
                    applySheetPose();
                    scheduleSheetSpring();
                });
    }

    void dismiss() {
        stopSheetSpring();
        mDismissing = true;
        if (mDialog.isShowing()) mDialog.dismiss();
    }

    private void animateDismiss(@Nullable Runnable after) {
        if (mDismissing) return;
        mDismissing = true;
        mDismissPending = true;
        mAfterDismiss = after;
        float endY = Math.max(mCard.getHeight() + dp(32), dp(340));
        mSheetY.to(endY, Math.max(mSheetY.v, dp(900)));
        scheduleSheetSpring();
    }

    private void animateDismissWithVelocity(float vyPx) {
        if (mDismissing) return;
        mDismissing = true;
        mDismissPending = true;
        mAfterDismiss = null;
        float endY = Math.max(mCard.getHeight() + dp(32), dp(340));
        mSheetY.to(endY, Math.max(vyPx, dp(900)));
        scheduleSheetSpring();
    }

    private void scheduleSheetSpring() {
        if (mSpringQueued) return;
        mSpringQueued = true;
        mLastSpringNs = 0L;
        mCard.postOnAnimation(mSpringFrame);
    }

    private void stopSheetSpring() {
        mSpringQueued = false;
        mCard.removeCallbacks(mSpringFrame);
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
            float endY = Math.max(mCard.getHeight() + dp(24), dp(300));
            if (mSheetY.x >= endY * 0.92f || mSheetY.atRest()) {
                mDismissPending = false;
                Runnable after = mAfterDismiss;
                mAfterDismiss = null;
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
            mCard.postOnAnimation(mSpringFrame);
        }
    }

    private void applySheetPose() {
        float y = mSheetY.x;
        // Gentle elastic overscroll resistance when pulled above resting top.
        float visualY = y < 0f ? y * 0.18f : y;
        mCard.setTranslationY(visualY);
        float h = Math.max(mCard.getHeight(), dp(300));
        float scrimAlpha = Math.max(0f, Math.min(1f, 1f - Math.max(0f, visualY) / h));
        mScrim.setAlpha(scrimAlpha);
    }

    private static void applyCardSurface(View card, float dp) {
        float r = 28f * dp;
        float[] topOnly = new float[] {r, r, r, r, 0f, 0f, 0f, 0f};
        GradientDrawable base = new GradientDrawable();
        base.setCornerRadii(topOnly);
        base.setColor(CARD_BG);
        base.setStroke(Math.max(1, Math.round(0.85f * dp)), CARD_RIM);

        GradientDrawable sheen =
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {CARD_SHEEN_TOP, Color.TRANSPARENT});
        sheen.setCornerRadii(topOnly);

        card.setBackground(new LayerDrawable(new GradientDrawable[] {base, sheen}));
        card.setElevation(22f * dp);
        card.setClipToOutline(true);
        card.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        // Extend bottom by +r so only top-left & top-right corners round cleanly.
                        outline.setRoundRect(
                                0, 0, view.getWidth(), view.getHeight() + Math.round(r), r);
                    }
                });
    }

    private int dp(float v) {
        return Math.round(v * mDp);
    }

    // ---------------------------------------------------------------------------------------
    // Toggle tile helper.

    private final class ToggleTile {
        final LinearLayout root;
        final TileIcon icon;
        final TextView title;
        final TextView sub;
        final boolean enabled;

        ToggleTile(
                Context context,
                int iconType,
                String label,
                boolean enabled,
                Runnable onTap) {
            this.enabled = enabled;
            root = new LinearLayout(context);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setPadding(dp(13), dp(10), dp(12), dp(10));
            root.setClickable(enabled);
            root.setAlpha(enabled ? 1f : 0.42f);
            if (enabled) root.setOnClickListener(v -> onTap.run());

            icon = new TileIcon(mDp, iconType);
            ImageView iv = new ImageView(context);
            iv.setImageDrawable(icon);
            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(22), dp(22));
            icLp.setMarginEnd(dp(10));
            root.addView(iv, icLp);

            LinearLayout col = new LinearLayout(context);
            col.setOrientation(LinearLayout.VERTICAL);
            title = new TextView(context);
            title.setText(label);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            sub = new TextView(context);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(title);
            col.addView(sub);
            root.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        }

        void setLabel(String text) {
            title.setText(text);
        }

        void setState(boolean on, String subText) {
            sub.setText(subText);
            boolean active = on && enabled;
            int activeBg = BoneAccent.armedBubbleFill(root.getContext());
            int activeInk = BoneAccent.armedBubbleInk(root.getContext());
            boolean lightActive = activeInk != Color.WHITE;
            int activeMuted = lightActive ? TILE_ON_MUTED : 0xCCFFFFFF;
            root.setBackground(
                    makeRippleRounded(
                            active ? activeBg : TILE_OFF_BG,
                            active ? (lightActive ? RIPPLE_LIGHT : RIPPLE_DARK) : RIPPLE_DARK,
                            dp(18)));
            int fg = active ? activeInk : INK;
            int fgMuted = active ? activeMuted : MUTED;
            title.setTextColor(fg);
            sub.setTextColor(fgMuted);
            icon.setColor(fg);
            root.invalidate();
        }
    }

    // ---------------------------------------------------------------------------------------
    // Edge-to-edge interactive bottom sheet container (1:1 interruptible drag + peek detent).

    private final class DragDismissCard extends LinearLayout {
        private final float mSlop;
        private boolean mDragging;
        private float mDownX;
        private float mDownY;
        private float mStartSheetY;
        private @Nullable VelocityTracker mVelocity;

        DragDismissCard(Context context) {
            super(context);
            mSlop = ViewConfiguration.get(context).getScaledTouchSlop() * 0.7f;
        }

        private float peekDetentY() {
            return Math.max(dp(140), getHeight() * 0.44f);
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
            // Never interrupt an action-triggered dismiss (Settings, Find in Page, Scan QR).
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
                boolean canScrollUp = mBodyScroll != null && mBodyScroll.canScrollVertically(-1);
                boolean inPeek = mSheetY.x > dp(24);
                boolean vertical = Math.abs(dy) > mSlop && Math.abs(dy) > Math.abs(dx) * 1.1f;
                if (vertical
                        && (inPeek
                                || (dy > 0 && !canScrollUp)
                                || (dy < 0
                                        && !canScrollUp
                                        && mBodyScroll != null
                                        && !mBodyScroll.canScrollVertically(1)))) {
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
                float dy = e.getRawY() - mDownY;
                float y = mSheetY.x;
                float h = Math.max(getHeight(), dp(300));
                float peekY = peekDetentY();
                // Tapping the grab handle / sheet header while resting at peek detent expands it.
                if (action == MotionEvent.ACTION_UP
                        && mStartSheetY > dp(24)
                        && Math.abs(dy) < mSlop
                        && Math.abs(vy) < 120f * mDp) {
                    mSheetY.to(0f);
                    BoneHaptics.tick(this);
                    scheduleSheetSpring();
                    return true;
                }
                float projected = y + vy * 0.14f;
                if (action == MotionEvent.ACTION_UP
                        && (projected > h * 0.62f || vy > 850f * mDp)) {
                    animateDismissWithVelocity(vy);
                } else if (action == MotionEvent.ACTION_UP
                        && projected > peekY * 0.55f
                        && projected <= h * 0.62f
                        && vy > -450f * mDp) {
                    // Rest naturally at the half/peek detent so partial drags pause cleanly.
                    mSheetY.to(peekY, vy);
                    BoneHaptics.tick(this);
                    scheduleSheetSpring();
                } else {
                    mSheetY.to(0f, vy);
                    scheduleSheetSpring();
                }
                return true;
            }
            return true;
        }
    }

    // ---------------------------------------------------------------------------------------
    // Crisp uniform 1.85dp rounded-stroke vector icons.

    private static final class TileIcon extends Drawable {
        static final int SHIELD = 0;
        static final int MOON = 1;
        static final int DESKTOP = 2;
        static final int PIN = 3;
        static final int FIND = 4;
        static final int OPEN_APP = 5;
        static final int QR = 6;
        static final int COPY = 7;
        static final int SHARE = 8;

        private final float mDp;
        private final int mType;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final RectF mRect = new RectF();
        private int mColor = INK;

        TileIcon(float dp, int type) {
            mDp = dp;
            mType = type;
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setStrokeWidth(1.85f * dp);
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
                    mPath.moveTo(cx, cy - 8.2f * d);
                    mPath.lineTo(cx + 6.8f * d, cy - 4.8f * d);
                    mPath.lineTo(cx + 6.8f * d, cy + 0.5f * d);
                    mPath.quadTo(cx + 6.5f * d, cy + 6.0f * d, cx, cy + 8.4f * d);
                    mPath.quadTo(cx - 6.5f * d, cy + 6.0f * d, cx - 6.8f * d, cy + 0.5f * d);
                    mPath.lineTo(cx - 6.8f * d, cy - 4.8f * d);
                    mPath.close();
                    c.drawPath(mPath, mPaint);
                    mPath.rewind();
                    mPath.moveTo(cx - 2.8f * d, cy + 0.2f * d);
                    mPath.lineTo(cx - 0.6f * d, cy + 2.4f * d);
                    mPath.lineTo(cx + 3.4f * d, cy - 2.0f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case MOON:
                    mRect.set(cx - 7f * d, cy - 7f * d, cx + 7f * d, cy + 7f * d);
                    c.drawArc(mRect, 45f, 225f, false, mPaint);
                    mPath.moveTo(cx - 0.2f * d, cy - 7f * d);
                    mPath.quadTo(cx - 1.5f * d, cy + 1.5f * d, cx + 5.0f * d, cy + 5.0f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case DESKTOP:
                    mRect.set(cx - 8f * d, cy - 6.5f * d, cx + 8f * d, cy + 3.5f * d);
                    c.drawRoundRect(mRect, 2.2f * d, 2.2f * d, mPaint);
                    c.drawLine(cx, cy + 3.5f * d, cx, cy + 7.2f * d, mPaint);
                    c.drawLine(cx - 3.6f * d, cy + 7.2f * d, cx + 3.6f * d, cy + 7.2f * d, mPaint);
                    break;
                case PIN:
                    c.drawLine(cx, cy + 2.5f * d, cx, cy + 8.2f * d, mPaint);
                    mPath.moveTo(cx - 4.2f * d, cy - 7.5f * d);
                    mPath.lineTo(cx + 4.2f * d, cy - 7.5f * d);
                    mPath.lineTo(cx + 3.0f * d, cy - 1.5f * d);
                    mPath.lineTo(cx + 5.8f * d, cy + 2.5f * d);
                    mPath.lineTo(cx - 5.8f * d, cy + 2.5f * d);
                    mPath.lineTo(cx - 3.0f * d, cy - 1.5f * d);
                    mPath.close();
                    c.drawPath(mPath, mPaint);
                    break;
                case FIND:
                    c.drawCircle(cx - 1.4f * d, cy - 1.4f * d, 5.8f * d, mPaint);
                    c.drawLine(cx + 2.8f * d, cy + 2.8f * d, cx + 7.4f * d, cy + 7.4f * d, mPaint);
                    break;
                case OPEN_APP:
                    mPath.moveTo(cx + 2.5f * d, cy - 6.8f * d);
                    mPath.lineTo(cx + 6.8f * d, cy - 6.8f * d);
                    mPath.lineTo(cx + 6.8f * d, cy - 2.5f * d);
                    c.drawPath(mPath, mPaint);
                    c.drawLine(cx - 1.0f * d, cy + 1.0f * d, cx + 6.5f * d, cy - 6.5f * d, mPaint);
                    mPath.rewind();
                    mPath.moveTo(cx - 1.5f * d, cy - 6.2f * d);
                    mPath.lineTo(cx - 6.4f * d, cy - 6.2f * d);
                    mPath.lineTo(cx - 6.4f * d, cy + 6.4f * d);
                    mPath.lineTo(cx + 6.2f * d, cy + 6.4f * d);
                    mPath.lineTo(cx + 6.2f * d, cy + 1.5f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case QR:
                    float s = 5.4f * d;
                    mRect.set(cx - 7.4f * d, cy - 7.4f * d, cx - 7.4f * d + s, cy - 7.4f * d + s);
                    c.drawRoundRect(mRect, 1.2f * d, 1.2f * d, mPaint);
                    mRect.set(cx + 7.4f * d - s, cy - 7.4f * d, cx + 7.4f * d, cy - 7.4f * d + s);
                    c.drawRoundRect(mRect, 1.2f * d, 1.2f * d, mPaint);
                    mRect.set(cx - 7.4f * d, cy + 7.4f * d - s, cx - 7.4f * d + s, cy + 7.4f * d);
                    c.drawRoundRect(mRect, 1.2f * d, 1.2f * d, mPaint);
                    c.drawLine(cx + 2.2f * d, cy + 2.2f * d, cx + 6.8f * d, cy + 2.2f * d, mPaint);
                    c.drawLine(cx + 2.2f * d, cy + 2.2f * d, cx + 2.2f * d, cy + 6.8f * d, mPaint);
                    c.drawLine(cx + 6.8f * d, cy + 5.2f * d, cx + 6.8f * d, cy + 6.8f * d, mPaint);
                    break;
                case COPY:
                    mRect.set(cx - 2.2f * d, cy - 2.2f * d, cx + 6.8f * d, cy + 6.8f * d);
                    c.drawRoundRect(mRect, 1.8f * d, 1.8f * d, mPaint);
                    mPath.moveTo(cx - 4.6f * d, cy + 2.4f * d);
                    mPath.lineTo(cx - 6.4f * d, cy + 2.4f * d);
                    mPath.lineTo(cx - 6.4f * d, cy - 6.4f * d);
                    mPath.lineTo(cx + 2.4f * d, cy - 6.4f * d);
                    mPath.lineTo(cx + 2.4f * d, cy - 4.6f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case SHARE:
                    c.drawLine(cx, cy - 7.2f * d, cx, cy + 2.2f * d, mPaint);
                    mPath.moveTo(cx - 3.6f * d, cy - 3.8f * d);
                    mPath.lineTo(cx, cy - 7.4f * d);
                    mPath.lineTo(cx + 3.6f * d, cy - 3.8f * d);
                    c.drawPath(mPath, mPaint);
                    mPath.rewind();
                    mPath.moveTo(cx - 6.4f * d, cy + 1.0f * d);
                    mPath.lineTo(cx - 6.4f * d, cy + 6.8f * d);
                    mPath.lineTo(cx + 6.4f * d, cy + 6.8f * d);
                    mPath.lineTo(cx + 6.4f * d, cy + 1.0f * d);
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
