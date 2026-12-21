// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.shell;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.chromium.bone.BoneBrowser;
import org.chromium.bone.BoneDownloadsSheet;
import org.chromium.bone.BoneHistorySheet;
import org.chromium.bone.BoneSettings;
import org.chromium.bone.motion.BoneMotion;
import org.chromium.bone.switcher.BonePinStore;
import org.chromium.bone.ui.BoneIconDrawable;
import org.chromium.bone.ui.BoneIconDrawable.Glyph;
import org.chromium.bone.ui.BoneMenu;
import org.chromium.bone.ui.BoneSheetHost;
import org.chromium.bone.ui.BoneTheme;
import org.chromium.bone.ui.BoneUiKit;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.desktop_site.DesktopSiteUtils;
import org.chromium.chrome.browser.night_mode.WebContentsDarkModeController;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.share.ShareDelegate;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab.TabUtils;
import org.chromium.chrome.browser.tabmodel.TabModel;
import org.chromium.chrome.browser.tabmodel.TabModelSelector;
import org.chromium.components.browser_ui.site_settings.WebsitePreferenceBridge;
import org.chromium.components.content_settings.ContentSetting;
import org.chromium.components.content_settings.ContentSettingsType;
import org.chromium.components.embedder_support.util.UrlUtilities;
import org.chromium.content_public.browser.WebContents;
import org.chromium.ui.base.Clipboard;
import org.chromium.url.GURL;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Control Center sheet (Option 2 Floating Dock Cap): mounts directly in the Activity overlay below
 * the single real {@link BoneDockView}, supports 2-detent swipe-up expand, per-site + global Darken,
 * and multi-level in-card History / Downloads / Settings / Permissions / Clear Data pages.
 */
@NullMarked
public final class BoneControlCenter {
    public interface Host {
        void onPinsChanged();
        void onFindInPage();
        void onNewPrivate();
        void onScanQr();
        void onDismissed();
    }

    private record RowSpec(Glyph glyph, String label, boolean chevron, Runnable onClick) {}

    private final ChromeActivity mActivity;
    private final @Nullable Tab mTab;
    private final BoneChromeView mChromeView;
    private final Host mHost;
    private final BoneTheme mTheme;

    private final BoneSheetHost mSheetHost;
    private final BoneSheetHost.PageStack mPageStack;
    private final ScrollView mBodyScroll;
    private final LinearLayout mBody;
    private final QuickToggle mAdToggle, mDarkToggle, mDesktopToggle, mPinToggle;
    private @Nullable BoneMenu mActiveMenu;
    private int mNavBottomPx, mImeBottomPx, mRestHomeH;
    private float mMaxExpandPx;
    private boolean mDockCapActive;

    private final boolean mShowFloatingDockCap;

    public static @Nullable BoneControlCenter show(
            ChromeActivity ca, @Nullable Tab tab, BoneChromeView chromeView, boolean showFloatingDockCap, Host host) {
        if (ca.isFinishing() || ca.isDestroyed()) return null;
        BoneControlCenter cc = new BoneControlCenter(ca, tab, chromeView, showFloatingDockCap, host);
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

    public static boolean isDarkenActiveForTab(@Nullable Profile profile, @Nullable Tab tab) {
        if (profile == null) return false;
        Profile base = profile.getOriginalProfile();
        if (isWebPage(tab) && tab != null) {
            return WebContentsDarkModeController.isEnabledForUrl(base, tab.getUrl());
        }
        return WebContentsDarkModeController.isGlobalUserSettingsEnabled(base);
    }

    public static void notifyAllTabsDarkenChanged(ChromeActivity ca) {
        if (!ca.areTabModelsInitialized()) return;
        TabModelSelector sel = ca.getTabModelSelector();
        for (TabModel model : sel.getModels()) {
            for (int i = 0; i < model.getCount(); i++) {
                Tab t = model.getTabAt(i);
                WebContents wc = t != null && !t.isDestroyed() ? t.getWebContents() : null;
                if (wc != null) wc.notifyRendererPreferenceUpdate();
            }
        }
    }

    @SuppressLint("SetTextI18n")
    private BoneControlCenter(
            ChromeActivity ca, @Nullable Tab tab, BoneChromeView chromeView,
            boolean showFloatingDockCap, Host host) {
        mActivity = ca;
        mTab = tab;
        mChromeView = chromeView;
        mShowFloatingDockCap = showFloatingDockCap;
        mHost = host;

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
        mBody.setPadding(mTheme.dp(16), mTheme.dp(6), mTheme.dp(16), mTheme.dp(20));
        mBodyScroll.addView(mBody, new FrameLayout.LayoutParams(-1, -2));

        // 1. 1x4 Quick Toggles: Shield | Darken (per-site + long-press menu) | Desktop | Pin.
        mAdToggle = new QuickToggle(ca, Glyph.SHIELD, "Shield", hasWeb, true, () -> { toggleAdShield(); afterToggle(true); }, null);
        mDarkToggle = new QuickToggle(
                ca, Glyph.MOON, "Darken", profile != null, false,
                () -> { toggleDarkenForSite(); afterToggle(false); },
                this::showDarkenMenu);
        mDesktopToggle = new QuickToggle(ca, Glyph.DESKTOP, "Desktop", hasWeb, false, () -> { toggleDesktop(); afterToggle(false); }, null);
        mPinToggle = new QuickToggle(ca, Glyph.PIN, "Pin", hasWeb && !mTheme.incognito, false, () -> { BonePinStore.togglePin(mTab); afterToggle(true); }, null);

        LinearLayout tRow = BoneUiKit.row(ca, Gravity.CENTER_VERTICAL);
        QuickToggle[] ts = {mAdToggle, mDarkToggle, mDesktopToggle, mPinToggle};
        for (int i = 0; i < ts.length; i++) {
            LinearLayout.LayoutParams lp = BoneUiKit.lpWeight(0, mTheme.dp(74), 1f);
            if (i < ts.length - 1) lp.setMarginEnd(mTheme.dp(8));
            tRow.addView(ts[i], lp);
        }
        LinearLayout.LayoutParams trLp = BoneUiKit.lp(-1, -2);
        trLp.bottomMargin = mTheme.dp(10);
        mBody.addView(tRow, trLp);

        // 2. Copy Link | Share.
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
            mBody.addView(qa, qaLp);
        }

        // 3. Primary list.
        List<RowSpec> rows = new ArrayList<>();
        if (hasWeb) rows.add(new RowSpec(Glyph.FIND, "Find in Page", false, () -> {
            dismissForHandoff();
            mHost.onFindInPage();
        }));
        rows.add(new RowSpec(Glyph.HISTORY, "History", true, this::openHistory));
        rows.add(new RowSpec(Glyph.DOWNLOADS, "Downloads", true, this::openDownloads));
        rows.add(new RowSpec(Glyph.SETTINGS, "Settings", true, this::openSettings));
        LinearLayout listCard = buildList(ca, rows);
        LinearLayout.LayoutParams lLp = BoneUiKit.lp(-1, -2);
        lLp.bottomMargin = mTheme.dp(10);
        mBody.addView(listCard, lLp);

        // 4. Compact utility pills: New Private | Scan QR.
        LinearLayout util = BoneUiKit.row(ca, Gravity.CENTER_VERTICAL);
        LinearLayout privPill = actionPill(ca, Glyph.PRIVATE, "New Private", null, () -> {
            dismissForHandoff();
            mHost.onNewPrivate();
        });
        LinearLayout.LayoutParams pLp = BoneUiKit.lpWeight(0, mTheme.dp(44), 1f);
        pLp.setMarginEnd(mTheme.dp(8));
        util.addView(privPill, pLp);
        util.addView(actionPill(ca, Glyph.QR, "Scan QR", null, () -> dismissAnimated(mHost::onScanQr)),
                BoneUiKit.lpWeight(0, mTheme.dp(44), 1f));
        mBody.addView(util, BoneUiKit.lp(-1, -2));

        mPageStack = new BoneSheetHost.PageStack(ca, mBodyScroll, this::onStackChanged);
        ViewGroup overlayParent = mShowFloatingDockCap
                ? (chromeView.getParent() instanceof ViewGroup p ? p : null)
                : (ca.findViewById(android.R.id.content) instanceof ViewGroup p ? p : null);
        View insertBefore = mShowFloatingDockCap && overlayParent != null ? chromeView : null;
        mSheetHost = new BoneSheetHost(
                ca, mTheme, false, true, overlayParent, insertBefore, buildDelegate());
        mSheetHost.sheetContainer().addView(mPageStack, BoneUiKit.lp(-1, -2));

        // Compute natural rest height + expanded height (~88% of viewport) so dragging UP expands smoothly!
        mBody.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            int nat = b - t;
            if (nat > 0 && nat != mRestHomeH) {
                mRestHomeH = nat;
                updateExpandMetrics();
            }
        });
        updateExpandMetrics();
        syncToggles();
    }

    private void updateExpandMetrics() {
        int screenH = mActivity.getResources().getDisplayMetrics().heightPixels;
        int handleH = mTheme.dp(20);
        int expandedPageH = Math.max(mTheme.dp(420), Math.round(screenH * 0.88f) - handleH);
        int restPageH = mRestHomeH > 0
                ? Math.min(Math.max(mRestHomeH, mTheme.dp(340)), Math.round(screenH * 0.58f))
                : Math.min(mTheme.dp(408), Math.round(screenH * 0.55f));
        mMaxExpandPx = Math.max(0f, expandedPageH - restPageH);
        mPageStack.setForcedHeightPx(expandedPageH);
        mSheetHost.refreshPose();
    }

    public void dismiss() {
        closeActiveMenu();
        mPageStack.destroy();
        mSheetHost.dismissImmediate();
    }

    public void dismissAnimated(@Nullable Runnable after) {
        closeActiveMenu();
        mSheetHost.dismissAnimated(after == null ? null : () -> {
            if (!mActivity.isActivityFinishingOrDestroyed()) after.run();
        });
    }

    public void dismissForHandoff() {
        closeActiveMenu();
        mSheetHost.dismissForHandoff();
    }

    private void closeActiveMenu() {
        if (mActiveMenu != null) { mActiveMenu.dismiss(); mActiveMenu = null; }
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
                mActivity, resolveProfile(mActivity, mTab), mPageStack::pop, mPageStack::push, this::dismissAnimated));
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
            @Override public boolean allowExpandDrag() { return true; }
            @Override public float maxExpandPx() { return mMaxExpandPx; }
            @Override public void onPoseChanged(
                    BoneMotion.SheetPose pose, float sheetY, float maxE, float sheetTopInRootPx) {
                if (mShowFloatingDockCap) {
                    if (!mDockCapActive) {
                        mDockCapActive = true;
                        mChromeView.setControlCenterOpen(true);
                    }
                    // Option 2 Floating Dock Cap: single real dock floats 10dp above sheet top on Home,
                    // glides cleanly back to home Y on swipe-down, and fades out softly on 90% expand or sub-pages.
                    float dockAlpha = mPageStack.isAtHome()
                            ? (1f - BoneMotion.smoothstep(0.42f, 0.88f, pose.expandProgress()))
                            : (1f - BoneMotion.smoothstep(0.08f, 0.35f, pose.scrimAlpha()));
                    mChromeView.setControlCenterPose(sheetTopInRootPx, dockAlpha, pose.scrimAlpha());
                }
                mPageStack.setActiveBottomPadding(subBottomPad());
            }
            @Override public void onInsetsChanged(int sideL, int sideR, int navB, int imeB) {
                mNavBottomPx = navB;
                mImeBottomPx = imeB;
                mBody.setPadding(sideL, mTheme.dp(6), sideR, mTheme.dp(20) + navB);
                mPageStack.setPaddingMetrics(sideL, sideR, subBottomPad());
                updateExpandMetrics();
            }
            @Override public boolean onBackPressed() { return mPageStack.pop(); }
            @Override public void onBeforeDismiss() { closeActiveMenu(); mPageStack.hideActiveKeyboard(); }
            @Override public void onDismissed() {
                closeActiveMenu();
                if (mDockCapActive) {
                    mDockCapActive = false;
                    mChromeView.setControlCenterOpen(false);
                }
                mPageStack.destroy();
                mHost.onDismissed();
            }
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

    /** Tap toggles per-site Darken override (or global default if not on a web page). */
    private void toggleDarkenForSite() {
        Profile p = resolveProfile(mActivity, mTab);
        if (p == null) return;
        Profile base = p.getOriginalProfile();
        boolean globalOn = WebContentsDarkModeController.isGlobalUserSettingsEnabled(base);
        if (isWebPage(mTab) && mTab != null) {
            GURL u = mTab.getUrl();
            boolean cur = WebContentsDarkModeController.isEnabledForUrl(base, u);
            boolean next = !cur;
            // If matching global default, clear per-site override cleanly; otherwise set explicit ALLOW/BLOCK.
            @ContentSetting int val = (next == globalOn)
                    ? ContentSetting.DEFAULT
                    : (next ? ContentSetting.ALLOW : ContentSetting.BLOCK);
            WebsitePreferenceBridge.setContentSettingDefaultScope(
                    base, ContentSettingsType.AUTO_DARK_WEB_CONTENT, u, u, val);
            WebContents wc = mTab.getWebContents();
            if (wc != null) wc.notifyRendererPreferenceUpdate();
        } else {
            WebContentsDarkModeController.setGlobalUserSettings(base, !globalOn);
            notifyAllTabsDarkenChanged(mActivity);
        }
    }

    /** Long-press on Darken quick button: explicit per-site override + global default controls. */
    private void showDarkenMenu(View anchor) {
        Profile p = resolveProfile(mActivity, mTab);
        if (p == null) return;
        Profile base = p.getOriginalProfile();
        boolean globalOn = WebContentsDarkModeController.isGlobalUserSettingsEnabled(base);
        boolean hasWeb = isWebPage(mTab) && mTab != null;
        GURL u = hasWeb && mTab != null ? mTab.getUrl() : GURL.emptyGURL();

        closeActiveMenu();
        BoneMenu menu = new BoneMenu(mActivity).incognito(mTheme.incognito).header("Darken websites");
        if (hasWeb && mTab != null) {
            boolean siteOn = WebContentsDarkModeController.isEnabledForUrl(base, u);
            menu.add(siteOn ? Glyph.CHECK : Glyph.MOON, "Darken this site", () -> {
                WebsitePreferenceBridge.setContentSettingDefaultScope(
                        base, ContentSettingsType.AUTO_DARK_WEB_CONTENT, u, u,
                        globalOn ? ContentSetting.DEFAULT : ContentSetting.ALLOW);
                WebContents wc = mTab.getWebContents();
                if (wc != null) wc.notifyRendererPreferenceUpdate();
                syncToggles();
            });
            menu.add(!siteOn ? Glyph.CHECK : Glyph.MOON, "Keep this site light", () -> {
                WebsitePreferenceBridge.setContentSettingDefaultScope(
                        base, ContentSettingsType.AUTO_DARK_WEB_CONTENT, u, u,
                        !globalOn ? ContentSetting.DEFAULT : ContentSetting.BLOCK);
                WebContents wc = mTab.getWebContents();
                if (wc != null) wc.notifyRendererPreferenceUpdate();
                syncToggles();
            });
            menu.add(Glyph.RESTORE, "Use global default (" + (globalOn ? "On" : "Off") + ")", () -> {
                WebsitePreferenceBridge.setContentSettingDefaultScope(
                        base, ContentSettingsType.AUTO_DARK_WEB_CONTENT, u, u, ContentSetting.DEFAULT);
                WebContents wc = mTab.getWebContents();
                if (wc != null) wc.notifyRendererPreferenceUpdate();
                syncToggles();
            });
        }
        menu.add(globalOn ? Glyph.CHECK : Glyph.SETTINGS,
                globalOn ? "Turn off global Darken" : "Darken all sites by default", () -> {
                    WebContentsDarkModeController.setGlobalUserSettings(base, !globalOn);
                    notifyAllTabsDarkenChanged(mActivity);
                    syncToggles();
                });
        mActiveMenu = menu;
        menu.show(anchor);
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
        if (notifyDock) mHost.onPinsChanged();
    }

    private void syncToggles() {
        Profile p = resolveProfile(mActivity, mTab);
        boolean hasWeb = isWebPage(mTab);
        mAdToggle.setActive(hasWeb && isAdShieldActive(mTab));
        mDarkToggle.setActive(isDarkenActiveForTab(p, mTab));
        mDesktopToggle.setActive(hasWeb && mTab != null && TabUtils.isUsingDesktopUserAgent(mTab.getWebContents()));
        boolean pinned = hasWeb && mTab != null && BonePinStore.isTabPinned(mTab);
        mPinToggle.setActive(pinned);
        mPinToggle.setLabel(pinned ? "Pinned" : "Pin");
    }

    private final class QuickToggle extends LinearLayout {
        private final boolean mEmerald;
        private final BoneIconDrawable mIcon;
        private final TextView mLabel;

        QuickToggle(
                Context ctx, Glyph g, String label, boolean enabled, boolean emerald,
                Runnable onClick, @Nullable Consumer<View> onLongPress) {
            super(ctx);
            mEmerald = emerald;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setPadding(mTheme.dp(6), mTheme.dp(10), mTheme.dp(6), mTheme.dp(10));
            setEnabled(enabled);
            setAlpha(enabled ? 1f : 0.36f);
            setClickable(enabled);
            if (enabled) {
                setOnClickListener(v -> { BoneUiKit.hapticTick(v); onClick.run(); });
                if (onLongPress != null) {
                    setOnLongClickListener(v -> { BoneUiKit.hapticTick(v); onLongPress.accept(v); return true; });
                }
            }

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
