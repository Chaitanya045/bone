// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.shell;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.chromium.bone.BoneBar;
import org.chromium.bone.BoneBrowser;
import org.chromium.bone.BoneDownloadsSheet;
import org.chromium.bone.BoneHistorySheet;
import org.chromium.bone.BoneSettings;
import org.chromium.bone.motion.BoneMotion;
import org.chromium.bone.switcher.BonePinStore;
import org.chromium.bone.ui.BoneIconDrawable;
import org.chromium.bone.ui.BoneIconDrawable.Glyph;
import org.chromium.bone.ui.BoneSheetHost;
import org.chromium.bone.ui.BoneTheme;
import org.chromium.bone.ui.BoneUiKit;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.R;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.desktop_site.DesktopSiteUtils;
import org.chromium.chrome.browser.night_mode.WebContentsDarkModeController;
import org.chromium.chrome.browser.profiles.Profile;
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
import java.util.List;

/** Control Center sheet: live dock handoff, 4 site toggles, expandable tray, & in-place History/Downloads. */
@NullMarked
public final class BoneControlCenter {
    public interface Host extends BoneDockView.Listener {
        void onDockHandoff(boolean takenOver);
        void onPinsChanged();
        void onScanQr();
        void onDismissed();
    }

    private record RowSpec(Glyph glyph, String label, boolean chevron, Runnable onClick) {}

    private final ChromeActivity mActivity;
    private final @Nullable Tab mTab;
    private final @Nullable BoneDockView mSourceDock;
    private final int mSourceDockScreenY;
    private final Host mHost;
    private final BoneTheme mTheme;

    private final BoneSheetHost mSheetHost;
    private final BoneSheetHost.PageStack mPageStack;
    private final ScrollView mBodyScroll;
    private final LinearLayout mBody, mHomeContent;
    private final BoneDockView mHomeDock;
    private final QuickToggle mAdToggle, mDarkToggle, mDesktopToggle, mPinToggle;
    private int mNavBottomPx, mImeBottomPx;

    public static @Nullable BoneControlCenter show(
            ChromeActivity ca, @Nullable Tab tab, @Nullable BoneDockView sourceDock, Host host) {
        if (ca.isFinishing() || ca.isDestroyed()) return null;
        BoneControlCenter cc = new BoneControlCenter(ca, tab, sourceDock, host);
        cc.mSheetHost.show();
        return cc;
    }

    public static @Nullable Profile resolveProfile(ChromeActivity ca, @Nullable Tab tab) {
        if (tab != null && !tab.isDestroyed()) return tab.getProfile();
        return ca.areTabModelsInitialized() ? ca.getTabModelSelector().getCurrentModel().getProfile() : null;
    }

    public static boolean isWebPage(@Nullable Tab tab) {
        return tab != null && !tab.isDestroyed() && !tab.isClosing() && !BoneBrowser.isEmptyState(tab)
                && !tab.isNativePage() && tab.getUrl().isValid() && !UrlUtilities.isNtpUrl(tab.getUrl());
    }

    public static boolean isAdShieldActive(@Nullable Tab tab) {
        if (!isWebPage(tab) || tab == null || tab.getProfile() == null) return true;
        return WebsitePreferenceBridge.getContentSetting(
                tab.getProfile(), ContentSettingsType.ADS, tab.getUrl(), tab.getUrl()) != ContentSetting.ALLOW;
    }

    @SuppressLint("SetTextI18n")
    private BoneControlCenter(ChromeActivity ca, @Nullable Tab tab, @Nullable BoneDockView srcDock, Host host) {
        mActivity = ca;
        mTab = tab;
        mSourceDock = srcDock;
        mHost = host;

        int srcY = -1;
        if (srcDock != null && srcDock.getHeight() > 0 && srcDock.isAttachedToWindow()) {
            int[] loc = new int[2];
            srcDock.getLocationOnScreen(loc);
            srcY = loc[1];
        }
        mSourceDockScreenY = srcY;

        boolean inc = tab != null && !tab.isDestroyed() && tab.isIncognitoBranded();
        mTheme = BoneTheme.resolve(ca, inc);
        boolean hasWeb = isWebPage(tab);
        Profile profile = resolveProfile(ca, tab);

        mBodyScroll = new ScrollView(ca);
        mBodyScroll.setVerticalScrollBarEnabled(false);
        mBodyScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        mBodyScroll.setClipChildren(false);
        mBodyScroll.setClipToPadding(false);

        mBody = BoneUiKit.col(ca);
        mBody.setClipChildren(false);
        mBody.setClipToPadding(false);
        mBody.setPadding(0, mTheme.dp(6), 0, mTheme.dp(18));
        mBodyScroll.addView(mBody, new FrameLayout.LayoutParams(-1, -2));

        // 1. Live bottom dock riding on top of Home.
        mHomeDock = new BoneDockView(ca, new BoneDockView.Listener() {
            @Override public void onTabs() { runIfHome(mHost::onTabs); }
            @Override public void onDomainTap() { runIfHome(mHost::onDomainTap); }
            @Override public void onNav() { runIfHome(mHost::onNav); }
            @Override public void onMenu(View a) { runIfHome(null); }
            @Override public void onPlus() { runIfHome(mHost::onPlus); }
        });
        if (mSourceDock != null) mHomeDock.copyStateFrom(mSourceDock);
        LinearLayout.LayoutParams dLp = BoneUiKit.lp(-1, mTheme.dp(BoneBar.PILL_DP));
        dLp.setMargins(mTheme.dp(12), 0, mTheme.dp(12), mTheme.dp(14));
        mBody.addView(mHomeDock, dLp);

        mHomeContent = BoneUiKit.col(ca);
        mHomeContent.setPadding(mTheme.dp(16), 0, mTheme.dp(16), 0);
        mBody.addView(mHomeContent, BoneUiKit.lp(-1, -2));

        // 2. 1x4 Quick Toggles: Shield | Darken | Desktop | Pin.
        mAdToggle = new QuickToggle(ca, Glyph.SHIELD, "Shield", hasWeb, true, () -> { toggleAdShield(); afterToggle(true); });
        mDarkToggle = new QuickToggle(ca, Glyph.MOON, "Darken", profile != null, false, () -> { toggleDarken(); afterToggle(false); });
        mDesktopToggle = new QuickToggle(ca, Glyph.DESKTOP, "Desktop", hasWeb, false, () -> { toggleDesktop(); afterToggle(false); });
        mPinToggle = new QuickToggle(ca, Glyph.PIN, "Pin", hasWeb && !mTheme.incognito, false, () -> { BonePinStore.togglePin(mTab); afterToggle(true); });

        LinearLayout tRow = BoneUiKit.row(ca, Gravity.CENTER_VERTICAL);
        QuickToggle[] ts = {mAdToggle, mDarkToggle, mDesktopToggle, mPinToggle};
        for (int i = 0; i < ts.length; i++) {
            LinearLayout.LayoutParams lp = BoneUiKit.lpWeight(0, mTheme.dp(74), 1f);
            if (i < ts.length - 1) lp.setMarginEnd(mTheme.dp(8));
            tRow.addView(ts[i], lp);
        }
        LinearLayout.LayoutParams trLp = BoneUiKit.lp(-1, -2);
        trLp.bottomMargin = mTheme.dp(10);
        mHomeContent.addView(tRow, trLp);

        // 3. Copy Link | Share.
        if (hasWeb && tab != null) {
            LinearLayout qa = BoneUiKit.row(ca, Gravity.CENTER_VERTICAL);
            TextView[] copyLbl = new TextView[1];
            LinearLayout copyPill = actionPill(ca, Glyph.COPY, "Copy Link", copyLbl, () -> {
                Clipboard.getInstance().copyUrlToClipboard(tab.getUrl());
                if (copyLbl[0] != null) {
                    copyLbl[0].setText("Copied");
                    copyLbl[0].setTextColor(mTheme.emerald);
                    copyLbl[0].postDelayed(() -> {
                        copyLbl[0].setText("Copy Link");
                        copyLbl[0].setTextColor(mTheme.ink);
                    }, 1100L);
                }
            });
            LinearLayout.LayoutParams cLp = BoneUiKit.lpWeight(0, mTheme.dp(44), 1f);
            cLp.setMarginEnd(mTheme.dp(8));
            qa.addView(copyPill, cLp);
            qa.addView(actionPill(ca, Glyph.SHARE, "Share", null, () -> dismissAnimated(() -> {
                ShareDelegate sd = mActivity.getShareDelegateSupplier().get();
                if (sd != null && !tab.isDestroyed()) sd.share(tab, false, ShareDelegate.ShareOrigin.OVERFLOW_MENU);
            })), BoneUiKit.lpWeight(0, mTheme.dp(44), 1f));
            LinearLayout.LayoutParams qaLp = BoneUiKit.lp(-1, -2);
            qaLp.bottomMargin = mTheme.dp(12);
            mHomeContent.addView(qa, qaLp);
        }

        // 4. Primary list.
        List<RowSpec> rows = new ArrayList<>();
        if (hasWeb) rows.add(new RowSpec(Glyph.FIND, "Find in Page", false,
                () -> dismissAnimated(() -> mActivity.onOptionsItemSelected(R.id.find_in_page_id, null))));
        rows.add(new RowSpec(Glyph.HISTORY, "History", true, this::openHistory));
        rows.add(new RowSpec(Glyph.DOWNLOADS, "Downloads", true, this::openDownloads));
        rows.add(new RowSpec(Glyph.SETTINGS, "Settings", true, this::openSettings));
        LinearLayout listCard = buildList(ca, rows);
        LinearLayout.LayoutParams lLp = BoneUiKit.lp(-1, -2);
        lLp.bottomMargin = mTheme.dp(10);
        mHomeContent.addView(listCard, lLp);

        // 5. Compact utility pills: New Private | Scan QR (always visible — no hidden overscroll tray).
        LinearLayout util = BoneUiKit.row(ca, Gravity.CENTER_VERTICAL);
        LinearLayout privPill = actionPill(ca, Glyph.PRIVATE, "New Private", null,
                () -> dismissAnimated(() -> mActivity.onOptionsItemSelected(R.id.new_incognito_tab_menu_id, null)));
        LinearLayout.LayoutParams pLp = BoneUiKit.lpWeight(0, mTheme.dp(44), 1f);
        pLp.setMarginEnd(mTheme.dp(8));
        util.addView(privPill, pLp);
        util.addView(actionPill(ca, Glyph.QR, "Scan QR", null, () -> dismissAnimated(mHost::onScanQr)),
                BoneUiKit.lpWeight(0, mTheme.dp(44), 1f));
        mHomeContent.addView(util, BoneUiKit.lp(-1, -2));

        mPageStack = new BoneSheetHost.PageStack(ca, mBodyScroll, this::onStackChanged);
        mSheetHost = new BoneSheetHost(ca, mTheme, true, false, true, buildDelegate());
        mSheetHost.sheetContainer().addView(mPageStack, BoneUiKit.lp(-1, -2));

        mBody.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            if (b - t != ob - ot) mSheetHost.refreshPose();
        });
        syncToggles();
    }

    public void dismiss() {
        mPageStack.destroy();
        mSheetHost.dismissImmediate();
    }

    private void dismissAnimated(@Nullable Runnable after) {
        mSheetHost.dismissAnimated(after == null ? null : () -> {
            if (!mActivity.isActivityFinishingOrDestroyed()) after.run();
        });
    }

    private void openHistory() {
        BoneSheetHost.Page p = BoneHistorySheet.createPage(
                mActivity, resolveProfile(mActivity, mTab), mPageStack::pop, this::dismissAnimated);
        if (p != null) mPageStack.push(p);
    }

    private void openDownloads() {
        mPageStack.push(BoneDownloadsSheet.createPage(mActivity, resolveProfile(mActivity, mTab), mPageStack::pop));
    }

    private void openSettings() {
        mPageStack.push(BoneSettings.createPage(
                mActivity, resolveProfile(mActivity, mTab), mPageStack::pop, this::dismissAnimated));
    }

    private void runIfHome(@Nullable Runnable after) {
        if (!mSheetHost.isDismissing() && !mPageStack.hasSubPage()) dismissAnimated(after);
    }

    private void onStackChanged() {
        mPageStack.setActiveBottomPadding(subBottomPad());
        mSheetHost.refreshPose();
    }

    private int subBottomPad() {
        int base = mImeBottomPx > 0 ? mTheme.dp(16) : (mTheme.dp(24) + mNavBottomPx);
        return base + Math.round(Math.max(0f, mSheetHost.sheetContainer().getTranslationY()));
    }

    private BoneSheetHost.Delegate buildDelegate() {
        return new BoneSheetHost.Delegate() {
            @Override public @Nullable ScrollView activeScrollView() { return mPageStack.activeScrollView(mBodyScroll); }
            @Override public int sourceDockScreenY() { return mSourceDockScreenY; }
            @Override public int dockTopInSheetPx() {
                return mPageStack.getTop() + mBodyScroll.getTop() + mBody.getPaddingTop() - mBodyScroll.getScrollY();
            }
            @Override public boolean isDockAnchored() { return mPageStack.isAtHome(); }
            @Override public boolean allowExpandDrag() { return false; }
            @Override public float maxExpandPx() { return 0f; }
            @Override public void onPoseChanged(BoneMotion.SheetPose p, float sheetY, float maxE) {
                mHomeContent.setAlpha(p.contentAlpha());
                mPageStack.setActiveBottomPadding(subBottomPad());
            }
            @Override public void onInsetsChanged(int sideL, int sideR, int navB, int imeB) {
                mNavBottomPx = navB;
                mImeBottomPx = imeB;
                LinearLayout.LayoutParams dlp = (LinearLayout.LayoutParams) mHomeDock.getLayoutParams();
                int dl = mTheme.dp(12) + Math.max(0, sideL - mTheme.dp(16));
                int dr = mTheme.dp(12) + Math.max(0, sideR - mTheme.dp(16));
                if (dlp.leftMargin != dl || dlp.rightMargin != dr) {
                    dlp.setMargins(dl, 0, dr, mTheme.dp(14));
                    mHomeDock.setLayoutParams(dlp);
                }
                mHomeContent.setPadding(sideL, 0, sideR, 0);
                mBody.setPadding(0, mTheme.dp(6), 0, mTheme.dp(18) + navB);
                mPageStack.setPaddingMetrics(sideL, sideR, subBottomPad());
            }
            @Override public void onDockHandoff(boolean handedOff) {
                if (handedOff && mSourceDock != null) mHomeDock.copyStateFrom(mSourceDock);
                mHost.onDockHandoff(handedOff);
            }
            @Override public boolean onBackPressed() { return mPageStack.pop(); }
            @Override public void onBeforeDismiss() { mPageStack.hideActiveKeyboard(); }
            @Override public void onDismissed() { mPageStack.destroy(); mHost.onDismissed(); }
        };
    }

    private LinearLayout actionPill(Context ctx, Glyph g, String label, TextView @Nullable [] outLabel, Runnable onClick) {
        LinearLayout p = BoneUiKit.row(ctx, Gravity.CENTER);
        p.setPaddingRelative(mTheme.dp(10), 0, mTheme.dp(10), 0);
        p.setBackground(BoneUiKit.ripple(mTheme.surfaceBg, mTheme.surfaceBorder, mTheme.hairlinePx(), mTheme.dp(14), mTheme.ripple));
        p.setClickable(true);
        p.setOnClickListener(v -> { BoneUiKit.hapticTick(v); onClick.run(); });
        LinearLayout.LayoutParams iLp = BoneUiKit.lp(mTheme.dp(18), mTheme.dp(18));
        iLp.setMarginEnd(mTheme.dp(8));
        p.addView(BoneUiKit.iconView(ctx, mTheme, g, 17f, 1.85f, mTheme.ink), iLp);
        TextView tv = BoneUiKit.singleLine(ctx, label, 13.5f, mTheme.ink, BoneTheme.TYPE_MEDIUM);
        if (outLabel != null) outLabel[0] = tv;
        p.addView(tv);
        return p;
    }

    private LinearLayout buildList(Context ctx, List<RowSpec> specs) {
        LinearLayout card = BoneUiKit.groupedCard(ctx, mTheme);
        for (int i = 0; i < specs.size(); i++) {
            if (i > 0) card.addView(BoneUiKit.divider(ctx, mTheme, mTheme.dp(50)));
            RowSpec s = specs.get(i);
            LinearLayout r = BoneUiKit.row(ctx, Gravity.CENTER_VERTICAL);
            r.setPaddingRelative(mTheme.dp(16), 0, mTheme.dp(14), 0);
            r.setBackground(BoneUiKit.rippleRow(mTheme.ripple));
            r.setClickable(true);
            r.setOnClickListener(v -> { BoneUiKit.hapticTick(v); s.onClick().run(); });
            LinearLayout.LayoutParams iLp = BoneUiKit.lp(mTheme.dp(20), mTheme.dp(20));
            iLp.setMarginEnd(mTheme.dp(14));
            r.addView(BoneUiKit.iconView(ctx, mTheme, s.glyph(), 19f, 1.85f, mTheme.ink), iLp);
            r.addView(BoneUiKit.singleLine(ctx, s.label(), 15f, mTheme.ink, BoneTheme.TYPE_MEDIUM), BoneUiKit.lpWeight(0, -2, 1f));
            if (s.chevron()) r.addView(BoneUiKit.iconView(ctx, mTheme, Glyph.CHEVRON_RIGHT, 14f, 1.8f, mTheme.subInk),
                    BoneUiKit.lp(mTheme.dp(16), mTheme.dp(16)));
            card.addView(r, BoneUiKit.lp(-1, mTheme.dp(50)));
        }
        return card;
    }

    private void toggleAdShield() {
        Profile p = resolveProfile(mActivity, mTab);
        if (p == null || mTab == null || mTab.isDestroyed()) return;
        GURL u = mTab.getUrl();
        int cur = WebsitePreferenceBridge.getContentSetting(p, ContentSettingsType.ADS, u, u);
        WebsitePreferenceBridge.setContentSettingDefaultScope(
                p, ContentSettingsType.ADS, u, u, cur != ContentSetting.ALLOW ? ContentSetting.ALLOW : ContentSetting.BLOCK);
        mTab.reload();
    }

    private void toggleDarken() {
        Profile p = resolveProfile(mActivity, mTab);
        if (p == null) return;
        Profile base = p.getOriginalProfile();
        WebContentsDarkModeController.setGlobalUserSettings(base, !WebContentsDarkModeController.isGlobalUserSettingsEnabled(base));
        WebContents wc = mTab != null && !mTab.isDestroyed() ? mTab.getWebContents() : null;
        if (wc != null) wc.notifyRendererPreferenceUpdate();
    }

    private void toggleDesktop() {
        Profile p = resolveProfile(mActivity, mTab);
        if (p == null || mTab == null || mTab.getWebContents() == null) return;
        boolean next = !mTab.getWebContents().getNavigationController().getUseDesktopUserAgent();
        DesktopSiteUtils.setRequestDesktopSiteContentSettingsForUrl(p, mTab.getUrl(), next);
        TabUtils.switchUserAgent(mTab, next);
    }

    private void afterToggle(boolean notifyDock) {
        syncToggles();
        if (notifyDock) {
            mHost.onPinsChanged();
            if (mSourceDock != null) mHomeDock.copyStateFrom(mSourceDock);
        }
    }

    private void syncToggles() {
        Profile p = resolveProfile(mActivity, mTab);
        Profile base = p != null ? p.getOriginalProfile() : null;
        boolean hasWeb = isWebPage(mTab);
        mAdToggle.setActive(hasWeb && isAdShieldActive(mTab));
        mDarkToggle.setActive(base != null && WebContentsDarkModeController.isGlobalUserSettingsEnabled(base));
        mDesktopToggle.setActive(hasWeb && mTab != null && TabUtils.isUsingDesktopUserAgent(mTab.getWebContents()));
        boolean pinned = hasWeb && mTab != null && BonePinStore.isTabPinned(mTab);
        mPinToggle.setActive(pinned);
        mPinToggle.setLabel(pinned ? "Pinned" : "Pin");
    }

    private final class QuickToggle extends LinearLayout {
        private final boolean mEmerald;
        private final BoneIconDrawable mIcon;
        private final TextView mLabel;

        QuickToggle(Context ctx, Glyph g, String label, boolean enabled, boolean emerald, Runnable onClick) {
            super(ctx);
            mEmerald = emerald;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setPadding(mTheme.dp(6), mTheme.dp(10), mTheme.dp(6), mTheme.dp(10));
            setEnabled(enabled);
            setAlpha(enabled ? 1f : 0.36f);
            setClickable(enabled);
            if (enabled) setOnClickListener(v -> { BoneUiKit.hapticTick(v); onClick.run(); });

            mIcon = new BoneIconDrawable(mTheme.dp, g, 22f, 1.85f);
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(mIcon);
            iv.setScaleType(ImageView.ScaleType.CENTER);
            LayoutParams iLp = BoneUiKit.lp(mTheme.dp(24), mTheme.dp(24));
            iLp.bottomMargin = mTheme.dp(6);
            addView(iv, iLp);
            mLabel = BoneUiKit.singleLine(ctx, label, 11.5f, mTheme.subInk, BoneTheme.TYPE_MEDIUM);
            mLabel.setGravity(Gravity.CENTER_HORIZONTAL);
            addView(mLabel, BoneUiKit.lp(-1, -2));
        }

        void setLabel(String text) { mLabel.setText(text); }

        void setActive(boolean active) {
            int fill = active ? (mEmerald ? mTheme.emeraldFill : BoneTheme.activeTileFill(mActivity, mTheme.dark, mTheme.incognito)) : mTheme.surfaceBg;
            int stroke = active ? (mEmerald ? mTheme.emeraldStroke : BoneTheme.activeTileStroke(mActivity, mTheme.dark, mTheme.incognito)) : mTheme.surfaceBorder;
            int ink = active ? (mEmerald ? mTheme.emerald : BoneTheme.accentHighlight(mActivity, mTheme.dark, mTheme.incognito)) : mTheme.subInk;
            setBackground(BoneUiKit.ripple(fill, stroke, mTheme.hairlinePx(), mTheme.dp(16), mTheme.ripple));
            mIcon.setColor(active ? ink : mTheme.ink);
            mLabel.setTextColor(ink);
        }
    }
}
