// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.chromium.bone.ui.BoneFormatters;
import org.chromium.bone.ui.BoneIconDrawable.Glyph;
import org.chromium.bone.ui.BoneMenu;
import org.chromium.bone.ui.BoneSheetHost;
import org.chromium.bone.ui.BoneTheme;
import org.chromium.bone.ui.BoneUiKit;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.history.BrowsingHistoryBridge;
import org.chromium.chrome.browser.history.HistoryItem;
import org.chromium.chrome.browser.history.HistoryProvider;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.profiles.ProfileManager;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab.TabLaunchType;
import org.chromium.components.favicon.LargeIconBridge;
import org.chromium.content_public.browser.LoadUrlParams;
import org.chromium.ui.base.Clipboard;
import org.chromium.url.GURL;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Native History manager page (mounted inside Control Center or standalone via {@link #tryShow}). */
@NullMarked
public final class BoneHistorySheet implements BoneSheetHost.Page {
    private static @Nullable BoneSheetHost sStandaloneHost;

    private final ChromeActivity mActivity;
    private final BoneTheme mTheme;
    private final Consumer<Runnable> mDismissAndRun;
    private final LinearLayout mRoot, mContent;
    private final TextView mSubtitle;
    private final EditText mSearchInput;
    private final View mSearchClear;
    private final ScrollView mScroll;
    private final BrowsingHistoryBridge mBridge;
    private final LargeIconBridge mIconBridge;
    private final List<HistoryItem> mItems = new ArrayList<>();
    private final Runnable mRunQuery = this::queryNow;

    private String mQuery = "";
    private boolean mHasMore, mLoading = true, mLoadingMore, mDestroyed;
    private @Nullable BoneMenu mActiveMenu;

    private final HistoryProvider.BrowsingHistoryObserver mObserver = new HistoryProvider.BrowsingHistoryObserver() {
        @Override public void onQueryHistoryComplete(List<HistoryItem> items, boolean more) {
            if (mDestroyed) return;
            if (!mLoadingMore) mItems.clear();
            mLoading = mLoadingMore = false;
            mHasMore = more;
            if (items != null) mItems.addAll(items);
            renderList();
        }
        @Override public void onHistoryDeleted() {
            if (mDestroyed) return;
            mItems.clear();
            mLoading = true;
            mLoadingMore = false;
            mBridge.queryHistory(mQuery);
        }
        @Override public void hasOtherFormsOfBrowsingData(boolean v) {}
        @Override public void onQueryAppsComplete(List<String> v) {}
    };

    public static boolean tryShow(@Nullable Activity activity, @Nullable Profile profile) {
        if (!(activity instanceof ChromeActivity ca) || ca.isFinishing() || ca.isDestroyed()) return false;
        Profile orig = resolveProfile(ca, profile);
        if (orig == null) return false;
        if (sStandaloneHost != null) sStandaloneHost.dismissImmediate();
        BoneTheme t = BoneTheme.resolve(ca, isIncognito(ca, profile));
        BoneSheetHost[] ref = new BoneSheetHost[1];
        ref[0] = BoneSheetHost.showStandalonePage(
                ca, t, host -> new BoneHistorySheet(ca, orig, t, false, () -> host.dismissAnimated(null), host::dismissAnimated),
                () -> { if (sStandaloneHost == ref[0]) sStandaloneHost = null; });
        sStandaloneHost = ref[0];
        return true;
    }

    public static BoneSheetHost.@Nullable Page createPage(
            ChromeActivity ca, @Nullable Profile profile, Runnable onBack, Consumer<Runnable> dismissAndRun) {
        Profile orig = resolveProfile(ca, profile);
        if (orig == null) return null;
        return new BoneHistorySheet(ca, orig, BoneTheme.resolve(ca, isIncognito(ca, profile)), true, onBack, dismissAndRun);
    }

    private BoneHistorySheet(
            ChromeActivity ca, Profile orig, BoneTheme t, boolean showBack,
            Runnable onAction, Consumer<Runnable> dismissAndRun) {
        mActivity = ca;
        mTheme = t;
        mDismissAndRun = dismissAndRun;
        mBridge = new BrowsingHistoryBridge(orig);
        mBridge.setObserver(mObserver);
        mIconBridge = new LargeIconBridge(orig);

        mRoot = BoneUiKit.col(ca);
        TextView[] subRef = new TextView[1];
        mRoot.addView(BoneUiKit.sheetHeader(ca, t, "History", subRef, showBack, onAction), BoneUiKit.lp(-1, -2));
        mSubtitle = subRef[0];

        LinearLayout bar = BoneUiKit.row(ca, Gravity.CENTER_VERTICAL);
        bar.setPadding(t.dp(12), 0, t.dp(6), 0);
        bar.setBackground(BoneUiKit.roundedRect(t.surfaceBg, t.surfaceBorder, t.hairlinePx(), t.dp(14)));
        LinearLayout.LayoutParams icLp = BoneUiKit.lp(t.dp(16), t.dp(16));
        icLp.setMarginEnd(t.dp(8));
        bar.addView(BoneUiKit.iconView(ca, t, Glyph.FIND, 16f, 1.85f, t.subInk), icLp);

        mSearchInput = new EditText(ca);
        mSearchInput.setHint("Search history");
        mSearchInput.setHintTextColor(t.subInk);
        mSearchInput.setTextColor(t.ink);
        mSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        mSearchInput.setTypeface(BoneTheme.TYPE_REGULAR);
        mSearchInput.setBackground(null);
        mSearchInput.setSingleLine(true);
        mSearchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        mSearchInput.setOnEditorActionListener((v, act, ev) -> { hideKeyboard(); return true; });
        bar.addView(mSearchInput, BoneUiKit.lpWeight(0, t.dp(40), 1f));

        mSearchClear = BoneUiKit.iconButton(ca, t, Glyph.CLOSE, 32, 13f, 1.9f, 0, t.subInk, "Clear", () -> mSearchInput.setText(""));
        mSearchClear.setVisibility(View.GONE);
        bar.addView(mSearchClear);
        mSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s.toString().trim();
                mSearchClear.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                if (q.equals(mQuery)) return;
                mQuery = q;
                mRoot.removeCallbacks(mRunQuery);
                mRoot.postDelayed(mRunQuery, 180L);
            }
        });
        LinearLayout.LayoutParams barLp = BoneUiKit.lp(-1, t.dp(42));
        barLp.bottomMargin = t.dp(10);
        mRoot.addView(bar, barLp);

        mScroll = new ScrollView(ca);
        mScroll.setFillViewport(true);
        mScroll.setVerticalScrollBarEnabled(false);
        mContent = BoneUiKit.col(ca);
        mScroll.addView(mContent, new ScrollView.LayoutParams(-1, -2));
        mRoot.addView(mScroll, BoneUiKit.lpWeight(-1, 0, 1f));

        mBridge.queryHistory("");
    }

    @Override public View view() { return mRoot; }
    @Override public ScrollView scrollView() { return mScroll; }
    @Override public void setHorizontalPadding(int l, int r) { mRoot.setPadding(l, 0, r, 0); }
    @Override public void setBottomPadding(int b) { mContent.setPadding(0, mTheme.dp(2), 0, b); }

    @Override
    public void hideKeyboard() {
        mSearchInput.clearFocus();
        InputMethodManager imm = (InputMethodManager) mActivity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(mSearchInput.getWindowToken(), 0);
    }

    @Override
    public void destroy() {
        mDestroyed = true;
        mRoot.removeCallbacks(mRunQuery);
        if (mActiveMenu != null) { mActiveMenu.dismiss(); mActiveMenu = null; }
        mBridge.destroy();
        mIconBridge.destroy();
    }

    private void queryNow() {
        if (mDestroyed) return;
        mLoading = true;
        mLoadingMore = false;
        mBridge.queryHistory(mQuery);
    }

    private void renderList() {
        if (mDestroyed) return;
        int n = mItems.size();
        mSubtitle.setText(mLoading ? "Loading…"
                : (n == 0 ? (mQuery.isEmpty() ? "No visits yet" : "No matches")
                        : (n + (mHasMore ? "+" : "") + (n == 1 ? " visit" : " visits"))));
        mContent.removeAllViews();
        if (n == 0) {
            if (!mLoading) {
                mContent.addView(BoneUiKit.emptyState(
                        mActivity, mTheme, Glyph.HISTORY,
                        mQuery.isEmpty() ? "No history yet" : "No matching visits",
                        mQuery.isEmpty() ? "Pages you visit appear here." : "Try a different search."));
            }
            return;
        }
        BoneUiKit.renderDateGroups(mActivity, mTheme, mContent, mItems, HistoryItem::getTimestamp, this::buildRow);
        if (mHasMore) {
            TextView more = BoneUiKit.singleLine(mActivity, "Load older visits", 13.5f, mTheme.ink, BoneTheme.TYPE_MEDIUM);
            more.setGravity(Gravity.CENTER);
            more.setBackground(BoneUiKit.ripple(mTheme.surfaceBg, mTheme.surfaceBorder, mTheme.hairlinePx(), mTheme.dp(14), mTheme.ripple));
            more.setClickable(true);
            more.setOnClickListener(v -> {
                if (mLoadingMore) return;
                mLoadingMore = true;
                mBridge.queryHistoryContinuation();
            });
            LinearLayout.LayoutParams lp = BoneUiKit.lp(-1, mTheme.dp(42));
            lp.topMargin = mTheme.dp(12);
            mContent.addView(more, lp);
        }
    }

    private View buildRow(HistoryItem item) {
        GURL url = item.getUrl();
        String host = BoneFormatters.cleanHost(url.getSpec());
        String title = item.getTitle() != null && !item.getTitle().isEmpty() ? item.getTitle() : host;
        String time = item.getTimestamp() > 0L ? DateFormat.getTimeFormat(mActivity).format(item.getTimestamp()) : "";
        String meta = host.isEmpty() ? time : (time.isEmpty() ? host : host + " · " + time);

        FrameLayout badge = new FrameLayout(mActivity);
        badge.setBackground(BoneUiKit.roundedRect(mTheme.surfaceBg, mTheme.surfaceBorder, mTheme.hairlinePx(), mTheme.dp(10)));
        String letter = host.isEmpty() ? "•" : host.substring(0, 1).toUpperCase(Locale.US);
        TextView mono = BoneUiKit.singleLine(mActivity, letter, 14f, mTheme.ink, BoneTheme.TYPE_MEDIUM_BOLD);
        mono.setGravity(Gravity.CENTER);
        badge.addView(mono, new FrameLayout.LayoutParams(-1, -1));
        ImageView fav = new ImageView(mActivity);
        fav.setScaleType(ImageView.ScaleType.FIT_CENTER);
        fav.setVisibility(View.GONE);
        badge.addView(fav, new FrameLayout.LayoutParams(mTheme.dp(20), mTheme.dp(20), Gravity.CENTER));
        mIconBridge.getLargeIconForUrl(url, mTheme.dp(24), (bmp, fallback, isFallback, type) -> {
            if (!mDestroyed && bmp != null) {
                fav.setImageBitmap(bmp);
                BoneUiKit.fixMonochromeIconContrast(fav, mTheme.dark);
                fav.setVisibility(View.VISIBLE);
                mono.setVisibility(View.GONE);
            }
        });

        return BoneUiKit.listRow(mActivity, mTheme, badge, title, meta, () -> openUrl(url, false, false), anchor -> {
            if (mActiveMenu != null) mActiveMenu.dismiss();
            BoneMenu m = new BoneMenu(mActivity).incognito(mTheme.incognito).header(host.isEmpty() ? title : host)
                    .add(Glyph.PLUS, "Open in new tab", () -> openUrl(url, true, false))
                    .add(Glyph.PRIVATE, "Open in private tab", () -> openUrl(url, true, true))
                    .add(Glyph.COPY, "Copy link", () -> {
                        Clipboard.getInstance().copyUrlToClipboard(url);
                        BoneBrowser.showSnackbarFrom(mActivity, "Link copied");
                    })
                    .add(Glyph.CLOSE, "Remove", () -> {
                        mBridge.markItemForRemoval(item);
                        mBridge.removeItems();
                    }, true, true);
            mActiveMenu = m;
            m.show(anchor);
        });
    }

    private void openUrl(GURL url, boolean newTab, boolean priv) {
        mDismissAndRun.accept(() -> {
            if (mActivity.isFinishing() || mActivity.isDestroyed()) return;
            if (newTab || priv) {
                mActivity.getTabCreator(priv).createNewTab(new LoadUrlParams(url), TabLaunchType.FROM_CHROME_UI, null);
                if (mActivity.getTabModelSelector() != null) mActivity.getTabModelSelector().selectModel(priv);
                return;
            }
            Tab cur = mActivity.getActivityTab();
            if (cur != null && !cur.isDestroyed()) cur.loadUrl(new LoadUrlParams(url));
            else mActivity.getTabCreator(false).createNewTab(new LoadUrlParams(url), TabLaunchType.FROM_CHROME_UI, null);
        });
    }

    private static @Nullable Profile resolveProfile(ChromeActivity ca, @Nullable Profile p) {
        if (p != null) return p.getOriginalProfile();
        Tab tab = ca.getActivityTab();
        if (tab != null && tab.getProfile() != null) return tab.getProfile().getOriginalProfile();
        try { return ProfileManager.getLastUsedRegularProfile(); } catch (Throwable e) { return null; }
    }

    private static boolean isIncognito(ChromeActivity ca, @Nullable Profile p) {
        return p != null ? p.isOffTheRecord()
                : (ca.getTabModelSelector() != null && ca.getTabModelSelector().isIncognitoSelected());
    }
}
