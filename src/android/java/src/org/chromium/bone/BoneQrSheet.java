// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.net.wifi.WifiNetworkSuggestion;
import android.provider.ContactsContract;
import android.provider.Settings;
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
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.chromium.base.Log;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tabmodel.TabModel;
import org.chromium.components.embedder_support.util.UrlUtilities;
import org.chromium.url.GURL;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;

/**
 * Bone's frosted liquid-glass bottom sheet for QR scan results.
 *
 * <p>Replaces the tiny transient snackbar with a spacious, thumb-reachable bottom card that handles
 * every real-world QR payload cleanly:
 *
 * <ul>
 *   <li>Web links: detects already-open current page (Reload / New tab), already-open in another
 *       tab (Switch to tab / New tab), same-site different path, empty-state tab, and plain HTTP
 *       security warnings, while showing the full readable domain and path/query.
 *   <li>Wi-Fi networks ({@code WIFI:...}): parses SSID/security/password without leaking credentials
 *       to Search, with tap-to-reveal password, sensitive clipboard copy, and Android's native
 *       {@code ACTION_WIFI_ADD_NETWORKS} flow.
 *   <li>Contacts ({@code BEGIN:VCARD} / {@code MECARD:}): opens Contacts insert prefilled or copies.
 *   <li>Actionable external URIs ({@code mailto:}, {@code tel:}, {@code sms:}, {@code geo:}, and
 *       installed browsable app links): confirms before handing off; dangerous/internal schemes
 *       ({@code javascript:}, {@code data:}, {@code file:}, {@code intent:}, etc.) are treated as
 *       non-executable plain text.
 *   <li>Plain text: readable preview with Search and Copy actions (never auto-sent to autocomplete).
 * </ul>
 */
@NullMarked
final class BoneQrSheet {
    private static final String TAG = "BoneQrSheet";

    // Monochrome frosted dark glass palette matching BoneChromeView / BoneToast.
    private static final int SCRIM_COLOR = 0x66000000;
    private static final int CARD_BG = 0xF0151519;
    private static final int CARD_RIM = 0x2CFFFFFF;
    private static final int CARD_SHEEN_TOP = 0x1EFFFFFF;
    private static final int HANDLE_COLOR = 0x3AFFFFFF;
    private static final int HEADLINE_COLOR = 0xFFF6F6F8;
    private static final int DETAIL_COLOR = 0xFFA6A6B0;
    private static final int PRIMARY_BG = 0xFFF4F4F6;
    private static final int PRIMARY_TEXT = 0xFF141418;
    private static final int PRIMARY_RIPPLE = 0x26000000;
    private static final int SECONDARY_BG = 0x18FFFFFF;
    private static final int SECONDARY_RIM = 0x1FFFFFFF;
    private static final int SECONDARY_TEXT = 0xFFF2F2F5;
    private static final int SECONDARY_RIPPLE = 0x28FFFFFF;
    private static final int ICON_BTN_BG = 0x14FFFFFF;
    private static final int ICON_COLOR = 0xFFD4D4DC;

    // Context badge tones.
    private static final int BADGE_NEUTRAL_BG = 0x18FFFFFF;
    private static final int BADGE_NEUTRAL_TEXT = 0xFFD4D4DC;
    private static final int BADGE_SAME_BG = 0x2634D399;
    private static final int BADGE_SAME_TEXT = 0xFF6EE7B7;
    private static final int BADGE_WARN_BG = 0x28FBBF24;
    private static final int BADGE_WARN_TEXT = 0xFFFBBF24;

    private static final Set<String> DISALLOWED_SCHEMES =
            Set.of(
                    "javascript",
                    "data",
                    "file",
                    "content",
                    "chrome",
                    "chrome-native",
                    "chrome-untrusted",
                    "about",
                    "blob",
                    "view-source",
                    "filesystem",
                    "intent",
                    "android-app");

    interface Host {
        void openInNewTab(String url);

        void openInCurrentTab(String url);

        void switchToTab(Tab tab);

        void openSearch(String query);

        void copyUrl(GURL url);

        void copyText(String label, String text, boolean sensitive);

        void rescan();
    }

    private final Activity mActivity;
    private final float mDp;
    private final Dialog mDialog;
    private final View mScrim;
    private final SheetCardView mCard;
    private @Nullable ValueAnimator mAnimator;
    private boolean mDismissing;

    private BoneQrSheet(
            Activity activity,
            String badgeText,
            int badgeBg,
            int badgeTextColor,
            @Nullable String headline,
            boolean headlineElideStart,
            @Nullable String detail,
            boolean detailScrollable,
            @Nullable String maskedSecret,
            String primaryLabel,
            Runnable onPrimary,
            @Nullable String secondaryLeftLabel,
            @Nullable Runnable onSecondaryLeft,
            @Nullable String secondaryRightLabel,
            @Nullable Runnable onSecondaryRight,
            Runnable onRescan) {
        mActivity = activity;
        mDp = activity.getResources().getDisplayMetrics().density;

        FrameLayout root = new FrameLayout(activity);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        mScrim = new View(activity);
        mScrim.setBackgroundColor(SCRIM_COLOR);
        mScrim.setAlpha(0f);
        mScrim.setOnClickListener(v -> animateDismiss(null));
        root.addView(mScrim, new FrameLayout.LayoutParams(-1, -1));

        mCard = new SheetCardView(activity);
        mCard.setOrientation(LinearLayout.VERTICAL);
        mCard.setClickable(true);
        applyCardSurface(mCard, mDp);

        int padH = dp(18);
        mCard.setPadding(padH, dp(10), padH, dp(18));

        // Subtle drag handle.
        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(dp(2));
        handleBg.setColor(HANDLE_COLOR);
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(36), dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(12);
        mCard.addView(handle, handleLp);

        // Header row: context/type badge on the left, Rescan + Close buttons on the right.
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView badge = new TextView(activity);
        badge.setText(badgeText);
        badge.setTextColor(badgeTextColor);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        badge.setSingleLine(true);
        badge.setEllipsize(TextUtils.TruncateAt.END);
        GradientDrawable badgeDrawable = new GradientDrawable();
        badgeDrawable.setCornerRadius(999f * mDp);
        badgeDrawable.setColor(badgeBg);
        badge.setBackground(badgeDrawable);
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(-2, -2);
        header.addView(badge, badgeLp);

        View headerSpacer = new View(activity);
        header.addView(headerSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        ImageButton rescanBtn =
                makeHeaderIconButton(
                        activity,
                        new HeaderIcon(mDp, HeaderIcon.RESCAN),
                        "Scan another QR code",
                        () -> animateDismiss(onRescan));
        LinearLayout.LayoutParams rescanLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        rescanLp.setMarginEnd(dp(8));
        header.addView(rescanBtn, rescanLp);

        ImageButton closeBtn =
                makeHeaderIconButton(
                        activity,
                        new HeaderIcon(mDp, HeaderIcon.CLOSE),
                        "Close",
                        () -> animateDismiss(null));
        header.addView(closeBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(-1, -2);
        headerLp.bottomMargin = dp(12);
        mCard.addView(header, headerLp);

        // Headline (domain, SSID, contact name, email/phone, app name).
        if (headline != null && !headline.isEmpty()) {
            TextView titleView = new TextView(activity);
            titleView.setText(headline);
            titleView.setTextColor(HEADLINE_COLOR);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f);
            titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            titleView.setMaxLines(2);
            titleView.setEllipsize(
                    headlineElideStart ? TextUtils.TruncateAt.START : TextUtils.TruncateAt.END);
            titleView.setLineSpacing(dp(2), 1f);
            LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(-1, -2);
            titleLp.bottomMargin = (detail != null || maskedSecret != null) ? dp(4) : dp(16);
            mCard.addView(titleView, titleLp);
        }

        // Detail / path / body text.
        if (detail != null && !detail.isEmpty()) {
            TextView detailView = new TextView(activity);
            detailView.setText(detail);
            detailView.setTextColor(headline == null ? HEADLINE_COLOR : DETAIL_COLOR);
            detailView.setTextSize(TypedValue.COMPLEX_UNIT_SP, headline == null ? 15f : 13.5f);
            detailView.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            detailView.setLineSpacing(dp(3), 1f);
            if (detailScrollable) {
                MaxHeightScrollView scroller = new MaxHeightScrollView(activity, dp(168));
                scroller.setVerticalScrollBarEnabled(true);
                scroller.setOverScrollMode(View.OVER_SCROLL_NEVER);
                scroller.addView(detailView, new FrameLayout.LayoutParams(-1, -2));
                LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, -2);
                scrollLp.bottomMargin = maskedSecret != null ? dp(10) : dp(16);
                mCard.addView(scroller, scrollLp);
                mCard.setScrollableChild(scroller);
            } else {
                detailView.setMaxLines(3);
                detailView.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(-1, -2);
                detailLp.bottomMargin = maskedSecret != null ? dp(10) : dp(16);
                mCard.addView(detailView, detailLp);
            }
        }

        // Optional tap-to-reveal secret row (e.g. Wi-Fi password).
        if (maskedSecret != null && !maskedSecret.isEmpty()) {
            TextView secretView = new TextView(activity);
            final boolean[] revealed = {false};
            Runnable syncSecret =
                    () -> {
                        if (revealed[0]) {
                            secretView.setText("Password: " + maskedSecret);
                            secretView.setTypeface(Typeface.MONOSPACE);
                        } else {
                            secretView.setText("Password: ••••••••  ·  Tap to show");
                            secretView.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                        }
                    };
            syncSecret.run();
            secretView.setTextColor(DETAIL_COLOR);
            secretView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            secretView.setPadding(dp(12), dp(9), dp(12), dp(9));
            GradientDrawable secretBg = new GradientDrawable();
            secretBg.setCornerRadius(dp(12));
            secretBg.setColor(0x12FFFFFF);
            secretView.setBackground(secretBg);
            secretView.setOnClickListener(
                    v -> {
                        revealed[0] = !revealed[0];
                        syncSecret.run();
                    });
            LinearLayout.LayoutParams secretLp = new LinearLayout.LayoutParams(-1, -2);
            secretLp.bottomMargin = dp(16);
            mCard.addView(secretView, secretLp);
        }

        // Primary action button (full-width, thumb-friendly 48dp capsule).
        TextView primaryBtn =
                makeActionButton(
                        activity,
                        primaryLabel,
                        /* primary= */ true,
                        () -> animateDismiss(onPrimary));
        LinearLayout.LayoutParams primaryLp = new LinearLayout.LayoutParams(-1, dp(48));
        boolean hasSecondary =
                (secondaryLeftLabel != null && onSecondaryLeft != null)
                        || (secondaryRightLabel != null && onSecondaryRight != null);
        if (hasSecondary) primaryLp.bottomMargin = dp(10);
        mCard.addView(primaryBtn, primaryLp);

        // Secondary action row (1 full-width or 2 equal-width 44dp capsules).
        if (hasSecondary) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            if (secondaryLeftLabel != null && onSecondaryLeft != null) {
                Runnable leftAction = onSecondaryLeft;
                TextView leftBtn =
                        makeActionButton(
                                activity,
                                secondaryLeftLabel,
                                /* primary= */ false,
                                () -> animateDismiss(leftAction));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
                if (secondaryRightLabel != null && onSecondaryRight != null) {
                    lp.setMarginEnd(dp(10));
                }
                row.addView(leftBtn, lp);
            }
            if (secondaryRightLabel != null && onSecondaryRight != null) {
                Runnable rightAction = onSecondaryRight;
                TextView rightBtn =
                        makeActionButton(
                                activity,
                                secondaryRightLabel,
                                /* primary= */ false,
                                () -> animateDismiss(rightAction));
                row.addView(rightBtn, new LinearLayout.LayoutParams(0, dp(44), 1f));
            }
            mCard.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }

        FrameLayout.LayoutParams cardLp =
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cardLp.leftMargin = dp(12);
        cardLp.rightMargin = dp(12);
        cardLp.bottomMargin = dp(12);
        root.addView(mCard, cardLp);

        // Keep the floating card clear of navigation bars, display cutouts, and wide tablets.
        root.setOnApplyWindowInsetsListener(
                (v, insets) -> {
                    var nav = insets.getInsets(WindowInsets.Type.navigationBars());
                    var cutout = insets.getInsets(WindowInsets.Type.displayCutout());
                    int sideL = Math.max(nav.left, cutout.left) + dp(12);
                    int sideR = Math.max(nav.right, cutout.right) + dp(12);
                    int bottom = Math.max(nav.bottom, cutout.bottom) + dp(12);
                    int maxW = dp(420);
                    int screenW = activity.getResources().getDisplayMetrics().widthPixels;
                    int availW = Math.max(0, screenW - sideL - sideR);
                    int targetW =
                            availW > maxW ? maxW : ViewGroup.LayoutParams.MATCH_PARENT;
                    FrameLayout.LayoutParams lp =
                            (FrameLayout.LayoutParams) mCard.getLayoutParams();
                    if (lp.width != targetW
                            || lp.leftMargin != sideL
                            || lp.rightMargin != sideR
                            || lp.bottomMargin != bottom) {
                        lp.width = targetW;
                        lp.leftMargin = sideL;
                        lp.rightMargin = sideR;
                        lp.bottomMargin = bottom;
                        mCard.setLayoutParams(lp);
                    }
                    return insets;
                });

        mDialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);
        mDialog.setContentView(root);
        mDialog.setCancelable(true);
        mDialog.setCanceledOnTouchOutside(true);
        mDialog.setOnCancelListener(d -> mDismissing = true);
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
        }
    }

    /**
     * Classifies {@code rawText} and shows the appropriate QR result sheet, or returns {@code null}
     * if the payload is blank or the activity is going away.
     */
    static @Nullable BoneQrSheet show(
            Activity activity,
            String rawText,
            @Nullable Tab currentTab,
            @Nullable TabModel currentModel,
            boolean isCurrentEmptyState,
            Host host) {
        if (activity.isFinishing() || activity.isDestroyed()) return null;
        String trimmed = rawText.trim();
        if (trimmed.isEmpty()) return null;

        BoneQrSheet sheet =
                buildForPayload(
                        activity, trimmed, currentTab, currentModel, isCurrentEmptyState, host);
        sheet.present();
        return sheet;
    }

    void dismiss() {
        mDismissing = true;
        if (mAnimator != null) {
            mAnimator.cancel();
            mAnimator = null;
        }
        dismissDialogSafely();
    }

    private void present() {
        try {
            mDialog.show();
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot show QR result sheet", e);
            return;
        }
        mCard.setAlpha(0f);
        mCard.post(
                () -> {
                    if (mDismissing || !mDialog.isShowing()) return;
                    float startY = Math.max(mCard.getHeight() + dp(32), dp(220));
                    mCard.setTranslationY(startY);
                    mCard.setAlpha(1f);
                    animateTo(0f, 1f, 240, null);
                });
    }

    private void animateDismiss(@Nullable Runnable after) {
        if (mDismissing) return;
        mDismissing = true;
        float offY = Math.max(mCard.getHeight() + dp(40), dp(240));
        animateTo(
                offY,
                0f,
                180,
                () -> {
                    dismissDialogSafely();
                    if (after != null && !mActivity.isFinishing() && !mActivity.isDestroyed()) {
                        after.run();
                    }
                });
    }

    private void animateTo(
            float targetY, float targetScrim, long durationMs, @Nullable Runnable onEnd) {
        if (mAnimator != null) mAnimator.cancel();
        float fromY = mCard.getTranslationY();
        float fromScrim = mScrim.getAlpha();
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(durationMs);
        anim.setInterpolator(new DecelerateInterpolator(2.1f));
        anim.addUpdateListener(
                a -> {
                    float t = (float) a.getAnimatedValue();
                    mCard.setTranslationY(fromY + (targetY - fromY) * t);
                    mScrim.setAlpha(fromScrim + (targetScrim - fromScrim) * t);
                });
        anim.addListener(
                new AnimatorListenerAdapter() {
                    private boolean mCanceled;

                    @Override
                    public void onAnimationCancel(Animator animation) {
                        mCanceled = true;
                    }

                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (mAnimator == anim) mAnimator = null;
                        if (!mCanceled && onEnd != null) onEnd.run();
                    }
                });
        mAnimator = anim;
        anim.start();
    }

    private void dismissDialogSafely() {
        if (!mDialog.isShowing()) return;
        try {
            mDialog.dismiss();
        } catch (IllegalArgumentException ignored) {
            // Activity window already detached.
        }
    }

    // ---------------------------------------------------------------------------------------
    // Payload classification and sheet factory.

    private static BoneQrSheet buildForPayload(
            Activity activity,
            String trimmed,
            @Nullable Tab currentTab,
            @Nullable TabModel currentModel,
            boolean isCurrentEmptyState,
            Host host) {
        // 1. Web URL (http://, https://, or unambiguous bare www.<host>).
        GURL webUrl = parseWebUrl(trimmed);
        if (webUrl != null) {
            return buildWebUrlSheet(
                    activity, webUrl, currentTab, currentModel, isCurrentEmptyState, host);
        }

        // 2. Wi-Fi QR code (WIFI:T:...;S:...;P:...;;).
        WifiPayload wifi = parseWifi(trimmed);
        if (wifi != null) {
            return buildWifiSheet(activity, wifi, host);
        }

        // 3. Contact QR code (vCard / MeCard).
        ContactPayload contact = parseContact(trimmed);
        if (contact != null) {
            return buildContactSheet(activity, contact, trimmed, host);
        }

        // 4. Safe actionable external URIs (mailto, tel, sms, geo, or installed browsable app).
        BoneQrSheet external = tryBuildExternalUriSheet(activity, trimmed, host);
        if (external != null) {
            return external;
        }

        // 5. Plain text (including blocked/unhandled schemes treated safely as non-executable).
        return new BoneQrSheet(
                activity,
                "Text",
                BADGE_NEUTRAL_BG,
                BADGE_NEUTRAL_TEXT,
                /* headline= */ null,
                /* headlineElideStart= */ false,
                trimmed,
                /* detailScrollable= */ true,
                /* maskedSecret= */ null,
                "Search",
                () -> host.openSearch(trimmed),
                "Copy text",
                () -> host.copyText("QR text", trimmed, false),
                /* secondaryRightLabel= */ null,
                /* onSecondaryRight= */ null,
                host::rescan);
    }

    private static BoneQrSheet buildWebUrlSheet(
            Activity activity,
            GURL scannedUrl,
            @Nullable Tab currentTab,
            @Nullable TabModel currentModel,
            boolean isCurrentEmptyState,
            Host host) {
        String spec = scannedUrl.getSpec();
        String displayHost = stripWww(scannedUrl.getHost());
        if (displayHost.isEmpty()) displayHost = spec;
        boolean insecure = "http".equalsIgnoreCase(scannedUrl.getScheme());
        String detail = buildUrlDetail(scannedUrl, insecure);

        boolean hasLiveCurrent =
                currentTab != null
                        && !isCurrentEmptyState
                        && !currentTab.isNativePage()
                        && UrlUtilities.isHttpOrHttps(currentTab.getUrl());

        // Case 1b: Exact same page as the currently visible tab.
        if (hasLiveCurrent && samePage(currentTab.getUrl(), scannedUrl)) {
            return new BoneQrSheet(
                    activity,
                    insecure ? "Already on this page · HTTP" : "Already on this page",
                    insecure ? BADGE_WARN_BG : BADGE_SAME_BG,
                    insecure ? BADGE_WARN_TEXT : BADGE_SAME_TEXT,
                    displayHost,
                    /* headlineElideStart= */ true,
                    detail,
                    /* detailScrollable= */ false,
                    /* maskedSecret= */ null,
                    "Reload page",
                    () -> host.openInCurrentTab(spec),
                    "Open in new tab",
                    () -> host.openInNewTab(spec),
                    "Copy link",
                    () -> host.copyUrl(scannedUrl),
                    host::rescan);
        }

        // Case 1c: Exact same page is already open in another tab in the same TabModel.
        Tab existingTab = findMatchingTab(currentModel, currentTab, scannedUrl);
        if (existingTab != null) {
            return new BoneQrSheet(
                    activity,
                    insecure ? "Open in another tab · HTTP" : "Open in another tab",
                    insecure ? BADGE_WARN_BG : BADGE_SAME_BG,
                    insecure ? BADGE_WARN_TEXT : BADGE_SAME_TEXT,
                    displayHost,
                    /* headlineElideStart= */ true,
                    detail,
                    /* detailScrollable= */ false,
                    /* maskedSecret= */ null,
                    "Switch to tab",
                    () -> host.switchToTab(existingTab),
                    "Open in new tab",
                    () -> host.openInNewTab(spec),
                    "Copy link",
                    () -> host.copyUrl(scannedUrl),
                    host::rescan);
        }

        // Case 1a: Current tab is empty state (or none) -> open directly without an extra tab.
        if (currentTab == null || isCurrentEmptyState) {
            return new BoneQrSheet(
                    activity,
                    insecure ? "Not secure · HTTP" : "Link",
                    insecure ? BADGE_WARN_BG : BADGE_NEUTRAL_BG,
                    insecure ? BADGE_WARN_TEXT : BADGE_NEUTRAL_TEXT,
                    displayHost,
                    /* headlineElideStart= */ true,
                    detail,
                    /* detailScrollable= */ false,
                    /* maskedSecret= */ null,
                    "Open",
                    () -> host.openInNewTab(spec),
                    "Copy link",
                    () -> host.copyUrl(scannedUrl),
                    /* secondaryRightLabel= */ null,
                    /* onSecondaryRight= */ null,
                    host::rescan);
        }

        // Case 1d: Different page — either same site (different path/query) or another site.
        boolean sameSite = hasLiveCurrent && sameHost(currentTab.getUrl(), scannedUrl);
        if (sameSite && detail == null) detail = "/";
        String badge;
        int badgeBg;
        int badgeText;
        if (insecure) {
            badge = sameSite ? "Same site · HTTP" : "Not secure · HTTP";
            badgeBg = BADGE_WARN_BG;
            badgeText = BADGE_WARN_TEXT;
        } else if (sameSite) {
            badge = "Same site";
            badgeBg = BADGE_SAME_BG;
            badgeText = BADGE_SAME_TEXT;
        } else {
            badge = "Link";
            badgeBg = BADGE_NEUTRAL_BG;
            badgeText = BADGE_NEUTRAL_TEXT;
        }

        return new BoneQrSheet(
                activity,
                badge,
                badgeBg,
                badgeText,
                displayHost,
                /* headlineElideStart= */ true,
                detail,
                /* detailScrollable= */ false,
                /* maskedSecret= */ null,
                "Open in new tab",
                () -> host.openInNewTab(spec),
                "Open here",
                () -> host.openInCurrentTab(spec),
                "Copy link",
                () -> host.copyUrl(scannedUrl),
                host::rescan);
    }

    private static BoneQrSheet buildWifiSheet(
            Activity activity, WifiPayload wifi, Host host) {
        StringBuilder badge = new StringBuilder("Wi-Fi");
        if (!wifi.securityLabel.isEmpty()) badge.append(" · ").append(wifi.securityLabel);
        if (wifi.hidden) badge.append(" · Hidden");

        boolean hasPassword = !wifi.password.isEmpty();
        String detail = hasPassword ? null : "Open network · No password";
        return new BoneQrSheet(
                activity,
                badge.toString(),
                BADGE_NEUTRAL_BG,
                BADGE_NEUTRAL_TEXT,
                wifi.ssid,
                /* headlineElideStart= */ false,
                detail,
                /* detailScrollable= */ false,
                hasPassword ? wifi.password : null,
                "Add network",
                () -> launchWifiAdd(activity, wifi, host),
                hasPassword ? "Copy password" : "Copy name",
                () ->
                        host.copyText(
                                hasPassword ? "Wi-Fi password" : "Wi-Fi network",
                                hasPassword ? wifi.password : wifi.ssid,
                                hasPassword),
                /* secondaryRightLabel= */ null,
                /* onSecondaryRight= */ null,
                host::rescan);
    }

    private static void launchWifiAdd(Activity activity, WifiPayload wifi, Host host) {
        try {
            if (!"WEP".equals(wifi.type)) {
                WifiNetworkSuggestion.Builder builder =
                        new WifiNetworkSuggestion.Builder().setSsid(wifi.ssid);
                if (wifi.hidden) builder.setIsHiddenSsid(true);
                if (!wifi.password.isEmpty()) {
                    if ("SAE".equals(wifi.type) || "WPA3".equals(wifi.type)) {
                        builder.setWpa3Passphrase(wifi.password);
                    } else {
                        builder.setWpa2Passphrase(wifi.password);
                    }
                }
                ArrayList<WifiNetworkSuggestion> list = new ArrayList<>(1);
                list.add(builder.build());
                Intent intent = new Intent(Settings.ACTION_WIFI_ADD_NETWORKS);
                intent.putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, list);
                activity.startActivity(intent);
                return;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "ACTION_WIFI_ADD_NETWORKS unavailable or invalid config", e);
        }
        // Fallback (e.g. legacy WEP or passphrase rejected by suggestion builder): copy password
        // and open system Wi-Fi settings.
        if (!wifi.password.isEmpty()) {
            host.copyText("Wi-Fi password", wifi.password, true);
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "Cannot open Wi-Fi settings", e);
        }
    }

    private static BoneQrSheet buildContactSheet(
            Activity activity, ContactPayload contact, String raw, Host host) {
        String headline = !contact.name.isEmpty() ? contact.name : contact.org;
        if (headline.isEmpty()) {
            headline = !contact.phone.isEmpty() ? contact.phone : contact.email;
        }
        StringBuilder details = new StringBuilder();
        if (!contact.org.isEmpty() && !contact.org.equals(headline)) {
            appendLine(details, contact.org);
        }
        if (!contact.phone.isEmpty() && !contact.phone.equals(headline)) {
            appendLine(details, contact.phone);
        }
        if (!contact.email.isEmpty() && !contact.email.equals(headline)) {
            appendLine(details, contact.email);
        }
        String copyBody = details.length() > 0 ? headline + "\n" + details : raw;
        return new BoneQrSheet(
                activity,
                "Contact",
                BADGE_NEUTRAL_BG,
                BADGE_NEUTRAL_TEXT,
                headline,
                /* headlineElideStart= */ false,
                details.length() > 0 ? details.toString() : null,
                /* detailScrollable= */ false,
                /* maskedSecret= */ null,
                "Add contact",
                () -> launchAddContact(activity, contact),
                "Copy",
                () -> host.copyText("Contact", copyBody, false),
                /* secondaryRightLabel= */ null,
                /* onSecondaryRight= */ null,
                host::rescan);
    }

    private static void launchAddContact(Activity activity, ContactPayload contact) {
        Intent intent = new Intent(ContactsContract.Intents.Insert.ACTION);
        intent.setType(ContactsContract.RawContacts.CONTENT_TYPE);
        if (!contact.name.isEmpty()) {
            intent.putExtra(ContactsContract.Intents.Insert.NAME, contact.name);
        }
        if (!contact.phone.isEmpty()) {
            intent.putExtra(ContactsContract.Intents.Insert.PHONE, contact.phone);
        }
        if (!contact.email.isEmpty()) {
            intent.putExtra(ContactsContract.Intents.Insert.EMAIL, contact.email);
        }
        if (!contact.org.isEmpty()) {
            intent.putExtra(ContactsContract.Intents.Insert.COMPANY, contact.org);
        }
        startActivitySafely(activity, intent);
    }

    private static @Nullable BoneQrSheet tryBuildExternalUriSheet(
            Activity activity, String trimmed, Host host) {
        if (containsWhitespace(trimmed)) return null;
        int colon = trimmed.indexOf(':');
        if (colon <= 0) return null;
        String scheme = trimmed.substring(0, colon).toLowerCase(Locale.ROOT);
        if (!isValidScheme(scheme) || DISALLOWED_SCHEMES.contains(scheme)) return null;

        if ("mailto".equals(scheme)) {
            Uri uri = Uri.parse(trimmed);
            String ssp = uri.getSchemeSpecificPart();
            int q = ssp != null ? ssp.indexOf('?') : -1;
            String addr = ssp == null ? "" : (q >= 0 ? ssp.substring(0, q) : ssp).trim();
            if (addr.isEmpty()) return null;
            String subject = queryParam(trimmed, "subject");
            Intent intent = new Intent(Intent.ACTION_SENDTO, uri);
            return new BoneQrSheet(
                    activity,
                    "Email",
                    BADGE_NEUTRAL_BG,
                    BADGE_NEUTRAL_TEXT,
                    addr,
                    /* headlineElideStart= */ false,
                    subject != null && !subject.isEmpty() ? "Subject: " + subject : null,
                    /* detailScrollable= */ false,
                    /* maskedSecret= */ null,
                    "Compose email",
                    () -> startActivitySafely(activity, intent),
                    "Copy email",
                    () -> host.copyText("Email", addr, false),
                    /* secondaryRightLabel= */ null,
                    /* onSecondaryRight= */ null,
                    host::rescan);
        }

        if ("tel".equals(scheme)) {
            String number = Uri.decode(trimmed.substring(colon + 1)).trim();
            if (number.isEmpty()) return null;
            Intent intent = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number)));
            return new BoneQrSheet(
                    activity,
                    "Phone",
                    BADGE_NEUTRAL_BG,
                    BADGE_NEUTRAL_TEXT,
                    number,
                    /* headlineElideStart= */ false,
                    /* detail= */ null,
                    /* detailScrollable= */ false,
                    /* maskedSecret= */ null,
                    "Dial number",
                    () -> startActivitySafely(activity, intent),
                    "Copy number",
                    () -> host.copyText("Phone number", number, false),
                    /* secondaryRightLabel= */ null,
                    /* onSecondaryRight= */ null,
                    host::rescan);
        }

        if ("sms".equals(scheme) || "smsto".equals(scheme)) {
            String rest = trimmed.substring(colon + 1);
            String recipient;
            String body = "";
            if ("smsto".equals(scheme)) {
                int sep = rest.indexOf(':');
                recipient = (sep >= 0 ? rest.substring(0, sep) : rest).trim();
                body = sep >= 0 ? rest.substring(sep + 1).trim() : "";
            } else {
                int q = rest.indexOf('?');
                recipient = (q >= 0 ? rest.substring(0, q) : rest).trim();
                String param = queryParam(trimmed, "body");
                if (param != null) body = param;
            }
            if (recipient.isEmpty()) return null;
            String smsBody = body;
            String copyTarget = smsBody.isEmpty() ? recipient : smsBody;
            Intent intent = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + recipient));
            if (!smsBody.isEmpty()) intent.putExtra("sms_body", smsBody);
            return new BoneQrSheet(
                    activity,
                    "Message",
                    BADGE_NEUTRAL_BG,
                    BADGE_NEUTRAL_TEXT,
                    recipient,
                    /* headlineElideStart= */ false,
                    smsBody.isEmpty() ? null : smsBody,
                    /* detailScrollable= */ false,
                    /* maskedSecret= */ null,
                    "Send message",
                    () -> startActivitySafely(activity, intent),
                    "Copy",
                    () -> host.copyText("Message", copyTarget, false),
                    /* secondaryRightLabel= */ null,
                    /* onSecondaryRight= */ null,
                    host::rescan);
        }

        if ("geo".equals(scheme)) {
            String coords = Uri.decode(trimmed.substring(colon + 1)).trim();
            if (coords.isEmpty()) return null;
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(trimmed));
            return new BoneQrSheet(
                    activity,
                    "Location",
                    BADGE_NEUTRAL_BG,
                    BADGE_NEUTRAL_TEXT,
                    coords,
                    /* headlineElideStart= */ false,
                    /* detail= */ null,
                    /* detailScrollable= */ false,
                    /* maskedSecret= */ null,
                    "Open in Maps",
                    () -> startActivitySafely(activity, intent),
                    "Copy",
                    () -> host.copyText("Location", coords, false),
                    /* secondaryRightLabel= */ null,
                    /* onSecondaryRight= */ null,
                    host::rescan);
        }

        // Generic browsable app URI (upi://, otpauth://, whatsapp://, tg://, etc.).
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(trimmed));
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PackageManager pm = activity.getPackageManager();
        ResolveInfo resolved = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
        if (resolved == null
                || resolved.activityInfo == null
                || activity.getPackageName().equals(resolved.activityInfo.packageName)) {
            return null;
        }
        CharSequence rawLabel = resolved.loadLabel(pm);
        String appName = rawLabel != null ? rawLabel.toString().trim() : "";
        String buttonLabel = appName.isEmpty() ? "Open app" : "Open in " + appName;
        String headline = appName.isEmpty() ? scheme + "://" : appName;
        return new BoneQrSheet(
                activity,
                "App link",
                BADGE_NEUTRAL_BG,
                BADGE_NEUTRAL_TEXT,
                headline,
                /* headlineElideStart= */ false,
                trimmed,
                /* detailScrollable= */ false,
                /* maskedSecret= */ null,
                buttonLabel,
                () -> startActivitySafely(activity, intent),
                "Copy",
                () -> host.copyText("Link", trimmed, false),
                /* secondaryRightLabel= */ null,
                /* onSecondaryRight= */ null,
                host::rescan);
    }

    private static void startActivitySafely(Activity activity, Intent intent) {
        try {
            activity.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "No activity to handle QR intent", e);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Parsers and URL matching helpers.

    private static @Nullable GURL parseWebUrl(String trimmed) {
        if (containsWhitespace(trimmed)) return null;
        GURL direct = new GURL(trimmed);
        if (direct.isValid() && UrlUtilities.isHttpOrHttps(direct) && !direct.getHost().isEmpty()) {
            return direct;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("www.") && trimmed.indexOf('.', 4) > 4) {
            GURL upgraded = new GURL("https://" + trimmed);
            if (upgraded.isValid()
                    && UrlUtilities.isHttpOrHttps(upgraded)
                    && !upgraded.getHost().isEmpty()) {
                return upgraded;
            }
        }
        return null;
    }

    private static @Nullable String buildUrlDetail(GURL url, boolean insecure) {
        String path = url.getPath();
        String query = url.getQuery();
        String ref = url.getRef();
        StringBuilder sb = new StringBuilder();
        if (insecure) {
            sb.append("http://").append(url.getHost());
            if (!url.getPort().isEmpty()) sb.append(':').append(url.getPort());
        } else if (!url.getPort().isEmpty()) {
            sb.append(':').append(url.getPort());
        }
        boolean hasPath = path.length() > 1;
        boolean hasQuery = !query.isEmpty();
        boolean hasRef = !ref.isEmpty();
        if (hasPath) {
            sb.append(path);
        } else if (hasQuery || hasRef) {
            sb.append('/');
        }
        if (hasQuery) sb.append('?').append(query);
        if (hasRef) sb.append('#').append(ref);
        return sb.length() > 0 ? sb.toString() : null;
    }

    private static String stripWww(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.startsWith("www.") && host.length() > 4 ? host.substring(4) : host;
    }

    private static boolean sameHost(GURL a, GURL b) {
        return stripWww(a.getHost()).equalsIgnoreCase(stripWww(b.getHost()))
                && a.getPort().equals(b.getPort());
    }

    private static boolean samePage(GURL a, GURL b) {
        if (a.equals(b)) return true;
        if (!sameHost(a, b)) return false;
        return normalizePath(a.getPath()).equals(normalizePath(b.getPath()))
                && a.getQuery().equals(b.getQuery())
                && a.getRef().equals(b.getRef());
    }

    private static String normalizePath(String path) {
        if (path.isEmpty()) return "/";
        if (path.length() > 1 && path.endsWith("/")) return path.substring(0, path.length() - 1);
        return path;
    }

    private static @Nullable Tab findMatchingTab(
            @Nullable TabModel model, @Nullable Tab currentTab, GURL target) {
        if (model == null) return null;
        int count = model.getCount();
        for (int i = 0; i < count; i++) {
            Tab tab = model.getTabAt(i);
            if (tab == null || tab == currentTab || tab.isClosing() || tab.isNativePage()) {
                continue;
            }
            GURL tabUrl = tab.getUrl();
            if (UrlUtilities.isHttpOrHttps(tabUrl) && samePage(tabUrl, target)) {
                return tab;
            }
        }
        return null;
    }

    private static boolean containsWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) return true;
        }
        return false;
    }

    private static boolean isValidScheme(String scheme) {
        if (scheme.isEmpty() || !Character.isLetter(scheme.charAt(0))) return false;
        for (int i = 1; i < scheme.length(); i++) {
            char c = scheme.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '+' && c != '-' && c != '.') return false;
        }
        return true;
    }

    private static void appendLine(StringBuilder sb, String line) {
        if (sb.length() > 0) sb.append('\n');
        sb.append(line);
    }

    /** Extracts a query parameter from opaque URIs (mailto:, sms:) where Uri.getQueryParameter throws. */
    private static @Nullable String queryParam(String raw, String key) {
        int q = raw.indexOf('?');
        if (q < 0 || q + 1 >= raw.length()) return null;
        String query = raw.substring(q + 1);
        int hash = query.indexOf('#');
        if (hash >= 0) query = query.substring(0, hash);
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            if (pair.substring(0, eq).equalsIgnoreCase(key)) {
                return Uri.decode(pair.substring(eq + 1));
            }
        }
        return null;
    }

    private static final class WifiPayload {
        final String ssid;
        final String password;
        final String type;
        final String securityLabel;
        final boolean hidden;

        WifiPayload(
                String ssid, String password, String type, String securityLabel, boolean hidden) {
            this.ssid = ssid;
            this.password = password;
            this.type = type;
            this.securityLabel = securityLabel;
            this.hidden = hidden;
        }
    }

    private static @Nullable WifiPayload parseWifi(String text) {
        if (text.length() < 6 || !text.regionMatches(true, 0, "WIFI:", 0, 5)) return null;
        String ssid = "";
        String password = "";
        String type = "";
        boolean hidden = false;
        for (String token : splitEscaped(text.substring(5), ';')) {
            if (token.length() < 2 || token.charAt(1) != ':') continue;
            char key = Character.toUpperCase(token.charAt(0));
            String val = unescapeWifi(token.substring(2));
            switch (key) {
                case 'S' -> ssid = val;
                case 'P' -> password = val;
                case 'T' -> type = val.toUpperCase(Locale.ROOT);
                case 'H' -> hidden = "true".equalsIgnoreCase(val);
                default -> {}
            }
        }
        if (ssid.isEmpty()) return null;
        String label;
        if (type.isEmpty() || "NOPASS".equals(type)) {
            label = password.isEmpty() ? "Open" : "WPA/WPA2";
        } else if ("SAE".equals(type) || "WPA3".equals(type)) {
            label = "WPA3";
        } else if ("WEP".equals(type)) {
            label = "WEP";
        } else {
            label = "WPA/WPA2";
        }
        return new WifiPayload(ssid, password, type, label, hidden);
    }

    private static ArrayList<String> splitEscaped(String s, char sep) {
        ArrayList<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean escaped = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (escaped) {
                cur.append('\\').append(c);
                escaped = false;
            } else if (c == '\\') {
                escaped = true;
            } else if (c == sep) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (escaped) cur.append('\\');
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private static String unescapeWifi(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                out.append(s.charAt(++i));
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static final class ContactPayload {
        final String name;
        final String phone;
        final String email;
        final String org;

        ContactPayload(String name, String phone, String email, String org) {
            this.name = name;
            this.phone = phone;
            this.email = email;
            this.org = org;
        }
    }

    private static @Nullable ContactPayload parseContact(String text) {
        if (text.regionMatches(true, 0, "MECARD:", 0, 7)) {
            String name = "";
            String phone = "";
            String email = "";
            String org = "";
            for (String token : splitEscaped(text.substring(7), ';')) {
                int idx = token.indexOf(':');
                if (idx <= 0) continue;
                String key = token.substring(0, idx).toUpperCase(Locale.ROOT);
                String val = unescapeWifi(token.substring(idx + 1)).trim();
                switch (key) {
                    case "N" -> {
                        int comma = val.indexOf(',');
                        name =
                                comma >= 0
                                        ? (val.substring(comma + 1).trim()
                                                        + " "
                                                        + val.substring(0, comma).trim())
                                                .trim()
                                        : val;
                    }
                    case "TEL" -> {
                        if (phone.isEmpty()) phone = val;
                    }
                    case "EMAIL" -> {
                        if (email.isEmpty()) email = val;
                    }
                    case "ORG" -> {
                        if (org.isEmpty()) org = val;
                    }
                    default -> {}
                }
            }
            if (name.isEmpty() && phone.isEmpty() && email.isEmpty()) return null;
            return new ContactPayload(name, phone, email, org);
        }

        if (text.regionMatches(true, 0, "BEGIN:VCARD", 0, 11)) {
            String fn = "";
            String n = "";
            String phone = "";
            String email = "";
            String org = "";
            for (String rawLine : text.split("\\r?\\n")) {
                int idx = rawLine.indexOf(':');
                if (idx <= 0) continue;
                String prop = rawLine.substring(0, idx).toUpperCase(Locale.ROOT);
                int semi = prop.indexOf(';');
                if (semi >= 0) prop = prop.substring(0, semi);
                String val = rawLine.substring(idx + 1).trim();
                switch (prop) {
                    case "FN" -> {
                        if (fn.isEmpty()) fn = val;
                    }
                    case "N" -> {
                        if (n.isEmpty()) {
                            String[] parts = val.split(";");
                            String last = parts.length > 0 ? parts[0].trim() : "";
                            String first = parts.length > 1 ? parts[1].trim() : "";
                            n = (first + " " + last).trim();
                        }
                    }
                    case "TEL" -> {
                        if (phone.isEmpty()) phone = val;
                    }
                    case "EMAIL" -> {
                        if (email.isEmpty()) email = val;
                    }
                    case "ORG" -> {
                        if (org.isEmpty()) org = val.replace(';', ' ').trim();
                    }
                    default -> {}
                }
            }
            String name = !fn.isEmpty() ? fn : n;
            if (name.isEmpty() && phone.isEmpty() && email.isEmpty()) return null;
            return new ContactPayload(name, phone, email, org);
        }
        return null;
    }

    // ---------------------------------------------------------------------------------------
    // View helpers: frosted glass surface, pill buttons, vector header icons, drag-to-dismiss.

    private int dp(float v) {
        return Math.round(v * mDp);
    }

    private static void applyCardSurface(View card, float dp) {
        float radius = 26f * dp;
        GradientDrawable base = new GradientDrawable();
        base.setShape(GradientDrawable.RECTANGLE);
        base.setCornerRadius(radius);
        base.setColor(CARD_BG);
        base.setStroke(Math.max(1, Math.round(1f * dp)), CARD_RIM);

        GradientDrawable sheen =
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {CARD_SHEEN_TOP, Color.TRANSPARENT});
        sheen.setShape(GradientDrawable.RECTANGLE);
        sheen.setCornerRadius(radius);

        card.setBackground(new LayerDrawable(new GradientDrawable[] {base, sheen}));
        card.setElevation(16f * dp);
        card.setClipToOutline(true);
        card.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
                    }
                });
    }

    private TextView makeActionButton(
            Context context, String label, boolean primary, Runnable onClick) {
        TextView btn = new TextView(context);
        btn.setText(label);
        btn.setTextColor(primary ? PRIMARY_TEXT : SECONDARY_TEXT);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, primary ? 15f : 14f);
        btn.setTypeface(
                Typeface.create("sans-serif-medium", primary ? Typeface.BOLD : Typeface.NORMAL));
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setPadding(dp(14), 0, dp(14), 0);

        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.RECTANGLE);
        shape.setCornerRadius(999f * mDp);
        shape.setColor(primary ? PRIMARY_BG : SECONDARY_BG);
        if (!primary) shape.setStroke(Math.max(1, Math.round(0.85f * mDp)), SECONDARY_RIM);

        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.RECTANGLE);
        mask.setCornerRadius(999f * mDp);
        mask.setColor(Color.WHITE);

        btn.setBackground(
                new RippleDrawable(
                        ColorStateList.valueOf(primary ? PRIMARY_RIPPLE : SECONDARY_RIPPLE),
                        shape,
                        mask));
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private ImageButton makeHeaderIconButton(
            Context context, Drawable icon, String description, Runnable onClick) {
        ImageButton btn = new ImageButton(context);
        btn.setImageDrawable(icon);
        btn.setScaleType(ImageView.ScaleType.CENTER);
        btn.setContentDescription(description);
        btn.setTooltipText(description);
        btn.setPadding(0, 0, 0, 0);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(ICON_BTN_BG);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.WHITE);
        btn.setBackground(
                new RippleDrawable(ColorStateList.valueOf(SECONDARY_RIPPLE), bg, mask));
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    /** ScrollView capped to a maximum height so long QR text never pushes the sheet off-screen. */
    private static final class MaxHeightScrollView extends ScrollView {
        private final int mMaxHeight;

        MaxHeightScrollView(Context context, int maxHeight) {
            super(context);
            mMaxHeight = maxHeight;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int capped = MeasureSpec.makeMeasureSpec(mMaxHeight, MeasureSpec.AT_MOST);
            super.onMeasure(widthMeasureSpec, capped);
        }
    }

    /**
     * Bottom-sheet container supporting interruptible 1:1 vertical drag-to-dismiss while letting
     * buttons click and inner scrollable text scroll normally.
     */
    private final class SheetCardView extends LinearLayout {
        private final int mTouchSlop;
        private @Nullable ScrollView mScrollable;
        private @Nullable VelocityTracker mVelocity;
        private boolean mDragging;
        private boolean mArmedHaptic;
        private float mDownY;
        private float mStartTranslationY;

        SheetCardView(Context context) {
            super(context);
            mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        void setScrollableChild(ScrollView scrollable) {
            mScrollable = scrollable;
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (mDismissing) return true;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    if (mAnimator != null) {
                        mAnimator.cancel();
                        mAnimator = null;
                    }
                    mDragging = false;
                    mArmedHaptic = false;
                    mDownY = ev.getRawY();
                    mStartTranslationY = getTranslationY();
                    resetVelocity(ev);
                }
                case MotionEvent.ACTION_MOVE -> {
                    float dy = ev.getRawY() - mDownY;
                    if (Math.abs(dy) > mTouchSlop) {
                        // Let an inner ScrollView handle scrolling unless it's at the top pulling
                        // down.
                        if (mScrollable != null
                                && isInside(mScrollable, ev)
                                && (dy < 0 || mScrollable.canScrollVertically(-1))) {
                            return false;
                        }
                        mDragging = true;
                        return true;
                    }
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> recycleVelocity();
                default -> {}
            }
            return false;
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (mDismissing) return true;
            if (mVelocity != null) mVelocity.addMovement(ev);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    if (mAnimator != null) {
                        mAnimator.cancel();
                        mAnimator = null;
                    }
                    mDownY = ev.getRawY();
                    mStartTranslationY = getTranslationY();
                    resetVelocity(ev);
                    return true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    float dy = ev.getRawY() - mDownY;
                    if (!mDragging && Math.abs(dy) > mTouchSlop) mDragging = true;
                    if (mDragging) {
                        float raw = mStartTranslationY + dy;
                        float tx = raw >= 0f ? raw : raw * 0.16f;
                        setTranslationY(tx);
                        float h = Math.max(1f, getHeight());
                        mScrim.setAlpha(Math.max(0f, Math.min(1f, 1f - tx / h)));
                        boolean armed = tx > h * 0.28f;
                        if (armed != mArmedHaptic) {
                            mArmedHaptic = armed;
                            if (armed) BoneHaptics.armed(this);
                            else BoneHaptics.disarmed(this);
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    float vy = 0f;
                    if (mVelocity != null) {
                        mVelocity.computeCurrentVelocity(1000);
                        vy = mVelocity.getYVelocity();
                    }
                    recycleVelocity();
                    if (mDragging) {
                        mDragging = false;
                        float h = Math.max(1f, getHeight());
                        boolean dismiss =
                                ev.getActionMasked() == MotionEvent.ACTION_UP
                                        && (getTranslationY() > h * 0.28f || vy > 600f * mDp);
                        if (dismiss) {
                            if (!mArmedHaptic) BoneHaptics.tick(this);
                            animateDismiss(null);
                        } else {
                            animateTo(0f, 1f, 220, null);
                        }
                        mArmedHaptic = false;
                    }
                    return true;
                }
                default -> {}
            }
            return super.onTouchEvent(ev);
        }

        private void resetVelocity(MotionEvent ev) {
            recycleVelocity();
            mVelocity = VelocityTracker.obtain();
            mVelocity.addMovement(ev);
        }

        private void recycleVelocity() {
            if (mVelocity != null) {
                mVelocity.recycle();
                mVelocity = null;
            }
        }

        private boolean isInside(View child, MotionEvent ev) {
            int[] loc = new int[2];
            child.getLocationOnScreen(loc);
            float x = ev.getRawX();
            float y = ev.getRawY();
            return x >= loc[0]
                    && x <= loc[0] + child.getWidth()
                    && y >= loc[1]
                    && y <= loc[1] + child.getHeight();
        }
    }

    /** Crisp 1.8dp rounded-stroke vector icons for Rescan and Close in the sheet header. */
    private static final class HeaderIcon extends Drawable {
        static final int RESCAN = 0;
        static final int CLOSE = 1;

        private final float mDp;
        private final int mType;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();

        HeaderIcon(float dp, int type) {
            mDp = dp;
            mType = type;
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setStrokeWidth(1.8f * dp);
            mPaint.setColor(ICON_COLOR);
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round(18f * mDp);
        }

        @Override
        public int getIntrinsicHeight() {
            return Math.round(18f * mDp);
        }

        @Override
        public void draw(Canvas c) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            if (mType == CLOSE) {
                float a = 4.6f * mDp;
                c.drawLine(cx - a, cy - a, cx + a, cy + a, mPaint);
                c.drawLine(cx + a, cy - a, cx - a, cy + a, mPaint);
                return;
            }
            // Lucide scan corners + subtle beam, matching BoneDockView.
            float o = 6.2f * mDp;
            float leg = 3.0f * mDp;
            float cr = 2.0f * mDp;
            drawCorner(c, cx - o, cy - o, 1, 1, leg, cr);
            drawCorner(c, cx + o, cy - o, -1, 1, leg, cr);
            drawCorner(c, cx - o, cy + o, 1, -1, leg, cr);
            drawCorner(c, cx + o, cy + o, -1, -1, leg, cr);
            c.drawLine(cx - 3.6f * mDp, cy, cx + 3.6f * mDp, cy, mPaint);
        }

        private void drawCorner(
                Canvas c, float x, float y, int dx, int dy, float leg, float r) {
            mPath.rewind();
            mPath.moveTo(x, y + dy * (r + leg));
            mPath.lineTo(x, y + dy * r);
            mPath.quadTo(x, y, x + dx * r, y);
            mPath.lineTo(x + dx * (r + leg), y);
            c.drawPath(mPath, mPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            mPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter filter) {}

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
