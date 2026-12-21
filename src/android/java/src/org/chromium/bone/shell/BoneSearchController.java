// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.shell;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsAnimationCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.chromium.bone.BoneBar;
import org.chromium.bone.BoneBrowser;
import org.chromium.bone.BoneSwitcherLayout;
import org.chromium.bone.BoneThumbnails;
import org.chromium.bone.ui.BoneFormatters;
import org.chromium.bone.ui.BoneIconDrawable;
import org.chromium.bone.ui.BoneIconDrawable.Glyph;
import org.chromium.bone.ui.BoneMenu;
import org.chromium.bone.ui.BoneTheme;
import org.chromium.bone.ui.BoneUiKit;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.compositor.layouts.LayoutManagerImpl;
import org.chromium.chrome.browser.layouts.LayoutStateProvider.LayoutStateObserver;
import org.chromium.chrome.browser.layouts.LayoutType;
import org.chromium.chrome.browser.omnibox.MatchClassificationStyle;
import org.chromium.chrome.browser.omnibox.OmniboxStub;
import org.chromium.chrome.browser.omnibox.UrlFocusChangeListener;
import org.chromium.chrome.browser.omnibox.suggestions.AutocompleteController;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.search_engines.TemplateUrlServiceFactory;
import org.chromium.chrome.browser.share.ShareDelegate;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab.TabLaunchType;
import org.chromium.chrome.browser.tabmodel.TabModel;
import org.chromium.chrome.browser.tabmodel.TabModelSelector;
import org.chromium.chrome.browser.tabmodel.TabModelUtils;
import org.chromium.chrome.browser.toolbar.ToolbarManager;
import org.chromium.components.favicon.LargeIconBridge;
import org.chromium.components.metrics.OmniboxEventProtosIntDef.PageClassification;
import org.chromium.components.omnibox.AutocompleteInput;
import org.chromium.components.omnibox.AutocompleteMatch;
import org.chromium.components.omnibox.AutocompleteResult;
import org.chromium.components.omnibox.AutocompleteStopReason;
import org.chromium.components.omnibox.OmniboxSuggestionType;
import org.chromium.components.search_engines.TemplateUrl;
import org.chromium.components.search_engines.TemplateUrlService;
import org.chromium.content_public.browser.LoadUrlParams;
import org.chromium.content_public.browser.WebContents;
import org.chromium.content_public.common.ResourceRequestBody;
import org.chromium.ui.base.Clipboard;
import org.chromium.ui.base.PageTransition;
import org.chromium.ui.base.WindowAndroid;
import org.chromium.ui.insets.InsetObserver;
import org.chromium.ui.mojom.WindowOpenDisposition;
import org.chromium.url.GURL;

import java.util.ArrayList;
import java.util.List;

/**
 * 100% Bone-owned Search Overlay backed directly by Chromium's {@link AutocompleteController}.
 * Owns its frosted glass search pill, reversed suggestion cards, 120Hz IME lockstep, and new-tab veil
 * with zero dependency on Chromium's {@code ToolbarPhone}, {@code StatusView}, or {@code OmniboxSuggestionsDropdown}.
 */
@NullMarked
public final class BoneSearchController implements AutocompleteController.OnSuggestionsReceivedListener {
    private static final int TYPE_CURRENT_PAGE = 0;
    private static final int TYPE_MATCH = 1;

    private final ChromeActivity mActivity;
    private final LayoutManagerImpl mLayouts;
    private final View mToolbar, mControls, mUrlBar;
    private final BoneChromeView mChromeView;
    private final InputMethodManager mImm;
    private final LruCache<String, Bitmap> mFaviconCache = new LruCache<>(64);

    private @Nullable FrameLayout mOverlay;
    private @Nullable View mScrim;
    private @Nullable LinearLayout mColumn;
    private @Nullable RecyclerView mList;
    private @Nullable LinearLayout mPill;
    private @Nullable ImageView mLeadIcon;
    private @Nullable EditText mInput;
    private @Nullable ImageView mClearBtn;
    private @Nullable SuggestionAdapter mAdapter;

    private BoneTheme mTheme;
    private boolean mOpen, mNewTab, mSawKeyboard, mKbHiddenByScroll, mHoldingNewTabVeil, mSuppressText, mBackRegistered;
    private boolean mShowCurrentPageCard, mAllowInlineAutocomplete;
    private long mOpenAtMs, mLastEditMs;
    private int mImeBottomPx;
    private String mLastQuery = "";
    private final Object mInlineMarker = new Object();
    private @Nullable ForegroundColorSpan mInlineFgSpan;
    private @Nullable BackgroundColorSpan mInlineBgSpan;
    private @Nullable Tab mCurrentPageTab;
    private @Nullable Profile mBoundProfile;
    private @Nullable AutocompleteController mAutocomplete;
    private @Nullable LargeIconBridge mIconBridge;
    private @Nullable AutocompleteResult mResult;
    private final List<AutocompleteMatch> mMatches = new ArrayList<>();

    private @Nullable LayoutStateObserver mPendingSearch;
    private @Nullable UrlFocusChangeListener mUpstreamFocusListener;
    private @Nullable OmniboxStub mOmnibox;
    private @Nullable InsetObserver mInsetObserver;
    private InsetObserver.@Nullable WindowInsetsAnimationListener mImeAnimListener;
    private InsetObserver.@Nullable WindowInsetObserver mInsetListener;
    private android.view.ViewTreeObserver.@Nullable OnWindowFocusChangeListener mFocusRetryListener;
    private android.view.ViewTreeObserver.@Nullable OnPreDrawListener mRevealPreDraw;

    private final OnBackInvokedCallback mBackCb = this::dismissSearch;
    private final Runnable mReleaseVeil = this::fadeOutNewTabVeil;
    private final Runnable mRetryShowKb = this::requestKeyboardNow;
    private final Runnable mDismissIfKbClosed = this::dismissIfKbClosed;

    private void dismissIfKbClosed() {
        if (mOpen && mSawKeyboard && !mKbHiddenByScroll && !kbShowing()
                && mChromeView.hasWindowFocus()
                && SystemClock.uptimeMillis() - mOpenAtMs > 300L) {
            dismissSearch();
        }
    }

    public BoneSearchController(
            ChromeActivity ca, LayoutManagerImpl layouts, View toolbar, View controls,
            View urlBar, BoneChromeView chromeView) {
        mActivity = ca;
        mLayouts = layouts;
        mToolbar = toolbar;
        mControls = controls;
        mUrlBar = urlBar;
        mChromeView = chromeView;
        mImm = (InputMethodManager) ca.getSystemService(Context.INPUT_METHOD_SERVICE);
        mTheme = BoneTheme.resolve(ca, false);
    }

    public void attach() {
        BoneBar.setSearchVisible(mToolbar, false);
        // Prevent Chromium's hidden stock UrlBar from stealing stray focus / opening IME behind Bone.
        mUrlBar.setFocusable(false);
        mUrlBar.setFocusableInTouchMode(false);
        ToolbarManager tm = mActivity.getToolbarManager();
        mOmnibox = tm != null ? tm.getOmniboxStub() : null;
        if (mOmnibox != null) {
            // If Chromium or an external intent ever focuses the hidden stock omnibox,
            // immediately hand off to Bone's own search overlay.
            mUpstreamFocusListener = hasFocus -> {
                if (hasFocus && !mOpen) {
                    ToolbarManager t = mActivity.getToolbarManager();
                    if (t != null) t.endFuseboxInput();
                    mToolbar.post(() -> openSearch(false, null));
                }
            };
            mOmnibox.addUrlFocusChangeListener(mUpstreamFocusListener);
        }
    }

    public void destroy() {
        cancelPendingSearch();
        dismissImmediate(false);
        unregisterBack();
        detachAutocomplete();
        if (mIconBridge != null) { mIconBridge.destroy(); mIconBridge = null; }
        if (mOmnibox != null && mUpstreamFocusListener != null) {
            mOmnibox.removeUrlFocusChangeListener(mUpstreamFocusListener);
            mUpstreamFocusListener = null;
        }
        detachInsets();
        if (mOverlay != null && mOverlay.getParent() instanceof ViewGroup p) {
            p.removeView(mOverlay);
            mOverlay = null;
        }
    }

    public boolean isOpen() { return mOpen; }

    public void cancelPendingSearch() {
        if (mPendingSearch != null) { mLayouts.removeObserver(mPendingSearch); mPendingSearch = null; }
        if (!mOpen && !mHoldingNewTabVeil) hideOverlay();
    }

    public void openSearch(boolean newTab, @Nullable String initialText) {
        openSearch(newTab, initialText, false);
    }

    public void openSearch(boolean newTab, @Nullable String initialText, boolean continuousHandoff) {
        if (mActivity.isActivityFinishingOrDestroyed()) return;
        // Prevent double-open races (e.g. settleAddedTab firing while search is already open).
        if (mOpen && initialText == null) return;
        mOpenAtMs = SystemClock.uptimeMillis();
        mToolbar.removeCallbacks(mDismissIfKbClosed);
        mToolbar.removeCallbacks(mRetryShowKb);
        mToolbar.removeCallbacks(mReleaseVeil);
        mHoldingNewTabVeil = false;

        int active = mLayouts.getActiveLayoutType();
        if (active != LayoutType.BROWSING || mLayouts.isLayoutStartingToShow(LayoutType.BROWSING)) {
            // Hide dock immediately before exiting switcher so it never flashes over the scrim.
            mChromeView.setSearchActive(true);
            if (active == LayoutType.BONE_SWITCHER) {
                BoneSwitcherLayout.exitImmediatelyForSearch(mLayouts);
            } else {
                mLayouts.showLayout(LayoutType.BROWSING, false);
            }
            cancelPendingSearch();
            ensureOverlay();
            applyTheme(isIncognito());
            showScrimOnly();
            mPendingSearch = new LayoutStateObserver() {
                @Override public void onFinishedShowing(@LayoutType int type) {
                    if (type != LayoutType.BROWSING) return;
                    if (mPendingSearch != null) { mLayouts.removeObserver(mPendingSearch); mPendingSearch = null; }
                    beginSearchNow(newTab, initialText, false);
                }
            };
            mLayouts.addObserver(mPendingSearch);
            return;
        }
        cancelPendingSearch();
        beginSearchNow(newTab, initialText, continuousHandoff);
    }

    private void beginSearchNow(boolean newTab, @Nullable String initialText, boolean continuousHandoff) {
        if (mActivity.isActivityFinishingOrDestroyed() || !mActivity.areTabModelsInitialized()) {
            mChromeView.setSearchActive(false);
            hideOverlay();
            return;
        }
        TabModelSelector sel = mActivity.getTabModelSelector();
        sel.getModel(false).commitAllTabClosures();
        boolean inc = sel.isIncognitoSelected();
        Tab tab = sel.getCurrentTab();
        if (tab == null) {
            if (inc && sel.getModel(true).getCount() == 0) {
                sel.getTabCreatorManager().getTabCreator(true)
                        .launchUrl(BoneBrowser.EMPTY_STATE_URL, TabLaunchType.FROM_CHROME_UI);
                tab = sel.getCurrentTab();
            } else if (!inc) {
                BoneBrowser.openEmptyState(sel);
                tab = sel.getCurrentTab();
            }
            if (tab == null) {
                mChromeView.setSearchActive(false);
                hideOverlay();
                return;
            }
        }
        inc = tab.isIncognitoBranded();
        boolean inNewTab = newTab && !BoneBrowser.isEmptyState(tab);
        if (inNewTab) {
            Tab cap = tab;
            mToolbar.post(() -> BoneThumbnails.capture(mActivity.getTabContentManager(), cap));
        }

        ensureOverlay();
        mOpen = true;
        mNewTab = inNewTab;
        mSawKeyboard = kbShowing();
        mKbHiddenByScroll = false;
        mOpenAtMs = SystemClock.uptimeMillis();
        mLastEditMs = mOpenAtMs;
        mCurrentPageTab = (!inNewTab && BoneControlCenter.isWebPage(tab)) ? tab : null;
        mShowCurrentPageCard = mCurrentPageTab != null && TextUtils.isEmpty(initialText);
        mAllowInlineAutocomplete = false;

        applyTheme(inc);
        bindProfile(tab.getProfile());
        mChromeView.setSearchActive(true);
        BoneBar.setSearchVisible(mToolbar, false);
        registerBack();

        if (mInput != null) {
            mInput.setHint(searchHint(tab.getProfile()));
            mSuppressText = true;
            String startText = initialText != null ? initialText : "";
            mInput.setText(startText);
            mInput.setSelection(startText.length());
            mSuppressText = false;
            updateClearVisibility(startText);
        }

        mMatches.clear();
        mResult = null;
        if (mAdapter != null) mAdapter.notifyDataSetChanged();

        if (mOverlay != null && mScrim != null && mColumn != null) {
            clearRevealPreDraw();
            mOverlay.setVisibility(View.VISIBLE);
            mScrim.animate().cancel();
            mScrim.setClickable(true);
            mScrim.setBackgroundColor(inc ? 0xDC120B20 : 0xCC0A0A10);
            mScrim.setAlpha(continuousHandoff ? 0.85f : 0f);
            mScrim.animate().alpha(1f).setDuration(continuousHandoff ? 110L : 140L).start();

            // Hold mColumn INVISIBLE until its first measured pre-draw so exact insets & gapBelowOverlay
            // are applied BEFORE any pixel paints — eliminates the 1-frame misaligned flash on dock '+'.
            mColumn.animate().cancel();
            mColumn.setVisibility(View.INVISIBLE);
            mColumn.setAlpha(0f);
            updateColumnPadding(currentImeBottomPx());
            final FrameLayout ov = mOverlay;
            final LinearLayout col = mColumn;
            mRevealPreDraw = new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    if (!mOpen || mOverlay != ov) {
                        clearRevealPreDraw();
                        return true;
                    }
                    if (ov.getHeight() <= 0) return true;
                    if (updateColumnPadding(currentImeBottomPx())) {
                        // Padding just updated to exact measured coordinates; defer 1 layout pass before painting.
                        return false;
                    }
                    clearRevealPreDraw();
                    col.setVisibility(View.VISIBLE);
                    col.setAlpha(1f);
                    return true;
                }
            };
            ov.getViewTreeObserver().addOnPreDrawListener(mRevealPreDraw);
        }

        runAutocomplete(initialText != null ? initialText : "");
        requestKeyboardNow();
        // Retry briefly for closing dialogs (Control Center) and cold-start Activity focus settle.
        mToolbar.postDelayed(mRetryShowKb, 60L);
        mToolbar.postDelayed(mRetryShowKb, 280L);
    }

    public void dismissSearch() {
        dismissImmediate(false);
    }

    private void dismissImmediate(boolean holdVeil) {
        cancelPendingSearch();
        mToolbar.removeCallbacks(mDismissIfKbClosed);
        mToolbar.removeCallbacks(mRetryShowKb);
        clearWindowFocusRetry();
        if (!mOpen && !holdVeil) {
            mChromeView.setSearchActive(false);
            if (!mHoldingNewTabVeil) hideOverlay();
            return;
        }
        mOpen = false;
        mSawKeyboard = false;
        mKbHiddenByScroll = false;
        mNewTab = false;
        mCurrentPageTab = null;
        mShowCurrentPageCard = false;
        unregisterBack();
        if (mAutocomplete != null) {
            mAutocomplete.stop(AutocompleteStopReason.CLOBBERED);
            mAutocomplete.resetSession();
        }
        if (mInput != null) {
            hideKeyboard();
            mInput.clearFocus();
        }
        mChromeView.setSearchActive(false);
        if (mColumn != null) mColumn.setVisibility(View.GONE);

        if (holdVeil && mOverlay != null && mScrim != null) {
            mHoldingNewTabVeil = true;
            mOverlay.setVisibility(View.VISIBLE);
            mScrim.animate().cancel();
            mScrim.setClickable(false);
            mScrim.setBackgroundColor(mTheme.canvasBg);
            mScrim.setAlpha(1f);
            mToolbar.removeCallbacks(mReleaseVeil);
            mToolbar.postDelayed(mReleaseVeil, 360L);
        } else {
            hideOverlay();
        }
    }

    public void onNewTabPainted() {
        if (!mHoldingNewTabVeil) return;
        mToolbar.removeCallbacks(mReleaseVeil);
        mToolbar.post(mReleaseVeil);
    }

    private void fadeOutNewTabVeil() {
        if (!mHoldingNewTabVeil) return;
        mHoldingNewTabVeil = false;
        View scrim = mScrim;
        if (scrim == null) { hideOverlay(); return; }
        scrim.animate().cancel();
        scrim.animate().alpha(0f).setDuration(110L).withEndAction(() -> {
            if (!mOpen && !mHoldingNewTabVeil) hideOverlay();
        }).start();
    }

    private void showScrimOnly() {
        if (mOverlay == null || mScrim == null || mColumn == null) return;
        mOverlay.setVisibility(View.VISIBLE);
        mColumn.setVisibility(View.GONE);
        mScrim.animate().cancel();
        mScrim.setClickable(true);
        mScrim.setBackgroundColor(mTheme.incognito ? 0xDC120B20 : 0xCC0A0A10);
        mScrim.setAlpha(1f);
    }

    private void hideOverlay() {
        clearRevealPreDraw();
        mHoldingNewTabVeil = false;
        mToolbar.removeCallbacks(mReleaseVeil);
        if (mScrim != null) { mScrim.animate().cancel(); mScrim.setAlpha(0f); }
        if (mColumn != null) mColumn.setVisibility(View.GONE);
        if (mOverlay != null) mOverlay.setVisibility(View.GONE);
    }

    private void clearRevealPreDraw() {
        if (mRevealPreDraw != null && mOverlay != null) {
            mOverlay.getViewTreeObserver().removeOnPreDrawListener(mRevealPreDraw);
        }
        mRevealPreDraw = null;
    }

    // -------------------------------------------------------------------------
    // View construction (100% Bone-owned)
    // -------------------------------------------------------------------------

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void ensureOverlay() {
        if (mOverlay != null) return;
        View content = mActivity.findViewById(android.R.id.content);
        ViewGroup parent = content instanceof ViewGroup p
                ? p
                : (mControls.getParent() instanceof ViewGroup p2 ? p2 : null);
        if (parent == null) return;

        FrameLayout overlay = new FrameLayout(mActivity);
        overlay.setVisibility(View.GONE);
        overlay.setClipChildren(false);
        overlay.setClipToPadding(false);
        overlay.setElevation(mTheme.dp(14));

        View scrim = new View(mActivity);
        scrim.setOnClickListener(v -> dismissSearch());
        overlay.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout column = BoneUiKit.col(mActivity);
        column.setGravity(Gravity.BOTTOM);
        column.setClipChildren(false);
        column.setClipToPadding(false);
        overlay.addView(column, new FrameLayout.LayoutParams(-1, -1));

        // Reversed suggestion list with top-only fade (item 0 right above search pill stays razor sharp).
        RecyclerView list = new RecyclerView(mActivity) {
            @Override protected float getBottomFadingEdgeStrength() { return 0f; }
        };
        LinearLayoutManager lm = new LinearLayoutManager(mActivity, LinearLayoutManager.VERTICAL, true);
        lm.setStackFromEnd(false);
        list.setLayoutManager(lm);
        list.setItemAnimator(null);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list.setClipToPadding(false);
        list.setVerticalFadingEdgeEnabled(true);
        list.setFadingEdgeLength(mTheme.dp(24));
        list.setPadding(0, mTheme.dp(12), 0, mTheme.dp(8));
        list.addItemDecoration(new RecyclerView.ItemDecoration() {
            @Override public void getItemOffsets(Rect out, View v, RecyclerView p, RecyclerView.State s) {
                int vGap = mTheme.dp(3);
                out.set(0, vGap, 0, vGap);
            }
        });
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrollStateChanged(RecyclerView rv, int state) {
                if (state == RecyclerView.SCROLL_STATE_DRAGGING
                        && (rv.canScrollVertically(-1) || rv.canScrollVertically(1))) {
                    if (kbShowing()) {
                        mKbHiddenByScroll = true;
                        hideKeyboard();
                    }
                }
            }
        });
        // Tap blank area above suggestion cards to dismiss search cleanly.
        float slop = ViewConfiguration.get(mActivity).getScaledTouchSlop();
        list.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy; boolean arm;
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (!mOpen) return false;
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        dx = e.getX(); dy = e.getY();
                        arm = isAboveItems(list, dy);
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        if (arm && Math.hypot(e.getX() - dx, e.getY() - dy) > slop) arm = false;
                    }
                    case MotionEvent.ACTION_UP -> {
                        boolean ok = arm && isAboveItems(list, e.getY());
                        arm = false;
                        if (ok) { dismissSearch(); return true; }
                    }
                    case MotionEvent.ACTION_CANCEL -> arm = false;
                }
                return false;
            }
        });

        SuggestionAdapter adapter = new SuggestionAdapter();
        list.setAdapter(adapter);
        column.addView(list, BoneUiKit.lpWeight(-1, 0, 1f));

        // 54dp frosted glass search pill — exact visual sibling of BoneDockView.
        LinearLayout pill = BoneUiKit.row(mActivity, Gravity.CENTER_VERTICAL);
        pill.setClickable(true);
        pill.setElevation(mTheme.dp(BoneTheme.PILL_ELEVATION_DP));
        pill.setOutlineProvider(BoneUiKit.PILL_OUTLINE);
        pill.setClipToOutline(true);

        // 52dp leading icon box -> 20dp icon centered at +16dp..+36dp inside pill (exact rail match with cards!).
        ImageView lead = new ImageView(mActivity);
        lead.setScaleType(ImageView.ScaleType.CENTER);
        pill.addView(lead, BoneUiKit.lp(mTheme.dp(52), -1));

        EditText input = new EditText(mActivity);
        input.setBackground(null);
        input.setPaddingRelative(0, 0, mTheme.dp(4), 0);
        input.setSingleLine(true);
        input.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        input.setTypeface(BoneTheme.TYPE_MEDIUM);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {
                if (mSuppressText || !mOpen) return;
                int inlineStart = s instanceof Spanned sp ? sp.getSpanStart(mInlineMarker) : -1;
                int userEnd = inlineStart >= 0 ? inlineStart : s.length();
                mAllowInlineAutocomplete = (a > c) && (st + c >= userEnd);
            }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (mSuppressText || !mOpen) return;
                stripInlineCompletion(s);
                String q = s.toString();
                mLastEditMs = SystemClock.uptimeMillis();
                mShowCurrentPageCard = mCurrentPageTab != null && q.isEmpty();
                updateClearVisibility(q);
                runAutocomplete(q);
            }
        });
        input.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_DEL && event.getAction() == KeyEvent.ACTION_DOWN
                    && mInput != null && hasInlineCompletion(mInput.getText())) {
                mAllowInlineAutocomplete = false;
                Editable ed = mInput.getText();
                stripInlineCompletion(ed);
                String q = ed.toString();
                updateClearVisibility(q);
                runAutocomplete(q);
                return true;
            }
            return false;
        });
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                submitCurrentInput();
                return true;
            }
            return false;
        });
        input.setOnClickListener(v -> {
            if (mOpen && mInput != null && hasInlineCompletion(mInput.getText())) {
                Editable ed = mInput.getText();
                int st = ed.getSpanStart(mInlineMarker);
                if (st >= 0 && mInput.getSelectionStart() > st) {
                    // User tapped inside the autocompleted suffix -> accept it as editable text.
                    mAllowInlineAutocomplete = false;
                    clearInlineSpansOnly(ed);
                    String q = ed.toString();
                    updateClearVisibility(q);
                    runAutocomplete(q);
                }
            }
            if (mOpen && !kbShowing()) {
                mKbHiddenByScroll = false;
                requestKeyboardNow();
            }
        });
        pill.addView(input, BoneUiKit.lpWeight(0, -1, 1f));

        ImageView clear = new ImageView(mActivity);
        clear.setScaleType(ImageView.ScaleType.CENTER);
        clear.setContentDescription("Clear");
        clear.setClickable(true);
        clear.setFocusable(true);
        clear.setVisibility(View.GONE);
        clear.setOnClickListener(v -> {
            BoneUiKit.hapticTick(v);
            mKbHiddenByScroll = false;
            input.setText("");
            input.requestFocus();
            requestKeyboardNow();
        });
        pill.addView(clear, BoneUiKit.lp(mTheme.dp(48), -1));

        LinearLayout.LayoutParams pillLp = BoneUiKit.lp(-1, mTheme.dp(BoneBar.PILL_DP));
        column.addView(pill, pillLp);

        parent.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        mOverlay = overlay;
        mScrim = scrim;
        mColumn = column;
        mList = list;
        mPill = pill;
        mLeadIcon = lead;
        mInput = input;
        mClearBtn = clear;
        mAdapter = adapter;
        attachInsets();
    }

    private void attachInsets() {
        if (mInsetObserver != null) return;
        WindowAndroid wa = mActivity.getWindowAndroid();
        InsetObserver io = wa != null ? wa.getInsetObserver() : null;
        if (io == null) return;
        mInsetObserver = io;
        mImeAnimListener = new InsetObserver.WindowInsetsAnimationListener() {
            @Override public void onPrepare(WindowInsetsAnimationCompat anim) {}
            @Override public void onStart(WindowInsetsAnimationCompat anim, WindowInsetsAnimationCompat.BoundsCompat b) {}
            @Override public void onProgress(WindowInsetsCompat insets, List<WindowInsetsAnimationCompat> running) {
                if (!mOpen) return;
                boolean hasIme = false;
                for (WindowInsetsAnimationCompat a : running) {
                    if ((a.getTypeMask() & WindowInsetsCompat.Type.ime()) != 0) { hasIme = true; break; }
                }
                if (!hasIme) return;
                int ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
                mImeBottomPx = ime;
                if (ime > dockBotPx()) mSawKeyboard = true;
                updateColumnPadding(ime);
            }
            @Override public void onEnd(WindowInsetsAnimationCompat anim) {
                if ((anim.getTypeMask() & WindowInsetsCompat.Type.ime()) == 0 || !mOpen) return;
                int ime = currentImeBottomPx();
                mImeBottomPx = ime;
                if (ime > dockBotPx()) {
                    mSawKeyboard = true;
                    mKbHiddenByScroll = false;
                }
                updateColumnPadding(ime);
                if (mSawKeyboard && !kbShowing() && !mKbHiddenByScroll) {
                    mToolbar.removeCallbacks(mDismissIfKbClosed);
                    mToolbar.postDelayed(mDismissIfKbClosed, 80L);
                }
            }
        };
        mInsetListener = new InsetObserver.WindowInsetObserver() {
            @Override public void onKeyboardInsetChanged(int inset) {
                if (!mOpen) return;
                int ime = currentImeBottomPx();
                if (ime <= 0 && inset > 0) {
                    WindowInsets in = mOverlay != null ? mOverlay.getRootWindowInsets() : null;
                    int nav = in != null ? in.getInsets(WindowInsets.Type.navigationBars()).bottom : 0;
                    ime = inset + nav;
                }
                mImeBottomPx = ime;
                if (ime > dockBotPx()) {
                    mSawKeyboard = true;
                    mKbHiddenByScroll = false;
                }
                updateColumnPadding(ime);
            }
            @Override public void onInsetChanged() {
                if (mOpen) updateColumnPadding(currentImeBottomPx());
            }
        };
        io.addWindowInsetsAnimationListener(mImeAnimListener);
        io.addObserver(mInsetListener);
    }

    private void detachInsets() {
        if (mInsetObserver != null) {
            if (mImeAnimListener != null) mInsetObserver.removeWindowInsetsAnimationListener(mImeAnimListener);
            if (mInsetListener != null) mInsetObserver.removeObserver(mInsetListener);
        }
        mInsetObserver = null;
        mImeAnimListener = null;
        mInsetListener = null;
    }

    private void applyTheme(boolean inc) {
        mTheme = BoneTheme.resolve(mActivity, inc);
        if (mPill != null) {
            mPill.setBackground(BoneUiKit.roundedRect(mTheme.cardBg, mTheme.dockRim, mTheme.hairlinePx(), 100f * mTheme.dp));
        }
        if (mLeadIcon != null) {
            mLeadIcon.setImageDrawable(new BoneIconDrawable(mTheme.dp, Glyph.FIND, 20f, 1.9f).setColor(mTheme.subInk));
        }
        if (mInput != null) {
            mInput.setTextColor(mTheme.ink);
            mInput.setHintTextColor(mTheme.subInk);
        }
        if (mClearBtn != null) {
            mClearBtn.setImageDrawable(new BoneIconDrawable(mTheme.dp, Glyph.CLOSE, 17f, 1.9f).setColor(mTheme.subInk));
            mClearBtn.setBackground(BoneUiKit.ripple(Color.TRANSPARENT, 0, 0, 999f * mTheme.dp, mTheme.ripple));
        }
    }

    private boolean updateColumnPadding(int imeBottomScreenPx) {
        if (mColumn == null || mOverlay == null) return false;
        WindowInsets in = mOverlay.getRootWindowInsets();
        if (in == null) in = mChromeView.getRootWindowInsets();
        Insets sys = in != null ? in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()) : Insets.NONE;
        int sideBase = mTheme.dp(12);
        int sideL = sideBase + sys.left;
        int sideR = sideBase + sys.right;
        int[] loc = new int[2];
        mOverlay.getLocationInWindow(loc);
        int top = Math.max(0, sys.top - loc[1]);
        View root = mOverlay.getRootView();
        int gapBelowOverlay = (root != null && root.getHeight() > 0 && mOverlay.getHeight() > 0)
                ? Math.max(0, root.getHeight() - (loc[1] + mOverlay.getHeight())) : 0;
        int imeOverlap = Math.max(0, imeBottomScreenPx - gapBelowOverlay);
        int restBot = Math.max(mTheme.dp(10), dockBotPx() - gapBelowOverlay);
        int bot = imeBottomScreenPx > 0 ? Math.max(mTheme.dp(10), imeOverlap + mTheme.dp(10)) : restBot;
        if (mColumn.getPaddingLeft() != sideL || mColumn.getPaddingTop() != top
                || mColumn.getPaddingRight() != sideR || mColumn.getPaddingBottom() != bot) {
            mColumn.setPadding(sideL, top, sideR, bot);
            return true;
        }
        return false;
    }

    private void updateClearVisibility(String q) {
        if (mClearBtn != null) mClearBtn.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // -------------------------------------------------------------------------
    // AutocompleteController integration
    // -------------------------------------------------------------------------

    private void bindProfile(@Nullable Profile profile) {
        if (profile == null) return;
        if (profile == mBoundProfile && mAutocomplete != null) return;
        detachAutocomplete();
        mBoundProfile = profile;
        mAutocomplete = AutocompleteController.getForProfile(profile);
        if (mAutocomplete != null) mAutocomplete.addOnSuggestionsReceivedListener(this);
        if (mIconBridge != null) { mIconBridge.destroy(); mIconBridge = null; }
        mIconBridge = new LargeIconBridge(profile.getOriginalProfile());
    }

    private void detachAutocomplete() {
        if (mAutocomplete != null) {
            mAutocomplete.removeOnSuggestionsReceivedListener(this);
            mAutocomplete = null;
        }
        mBoundProfile = null;
    }

    private void runAutocomplete(String query) {
        mLastQuery = query;
        if (mAutocomplete == null) return;
        Tab tab = mActivity.areTabModelsInitialized() ? mActivity.getTabModelSelector().getCurrentTab() : null;
        WebContents wc = tab != null && !tab.isDestroyed() ? tab.getWebContents() : null;
        GURL pageUrl = tab != null && !tab.isDestroyed() && BoneControlCenter.isWebPage(tab)
                ? tab.getUrl() : GURL.emptyGURL();
        String pageTitle = tab != null && !tab.isDestroyed() && tab.getTitle() != null ? tab.getTitle() : "";
        @PageClassification int pageClass = pageUrl.isEmpty()
                ? PageClassification.INSTANT_NTP_WITH_OMNIBOX_AS_STARTING_FOCUS
                : PageClassification.OTHER;

        AutocompleteInput input = new AutocompleteInput();
        input.setPageUrl(pageUrl).setPageTitle(pageTitle).setPageClassification(pageClass).setUserText(query);
        if (query.isEmpty()) {
            mAutocomplete.startZeroSuggest(wc, input);
        } else {
            int cursor = mInput != null ? Math.min(mInput.getSelectionEnd(), query.length()) : query.length();
            mAutocomplete.start(wc, input, Math.max(0, cursor), !mAllowInlineAutocomplete);
        }
    }

    @Override
    public void onSuggestionsReceived(AutocompleteResult result, boolean isFinal) {
        if (!mOpen) return;
        mResult = result;
        mMatches.clear();
        List<AutocompleteMatch> raw = result.getSuggestionsList();
        GURL currentUrl = (mShowCurrentPageCard && mCurrentPageTab != null && !mCurrentPageTab.isDestroyed())
                ? mCurrentPageTab.getUrl() : null;
        for (int i = 0; i < raw.size(); i++) {
            AutocompleteMatch m = raw.get(i);
            // Skip Chromium's internal tile carousel / header pseudo-matches if any appear.
            if (m.getType() == OmniboxSuggestionType.TILE_NAVSUGGEST
                    || m.getType() == OmniboxSuggestionType.TILE_MOST_VISITED_SITE
                    || m.getType() == OmniboxSuggestionType.TILE_REPEATABLE_QUERY) continue;
            if (TextUtils.isEmpty(m.getDisplayText()) && TextUtils.isEmpty(m.getDescription())) continue;
            // Don't duplicate the current-page card when zero-suggest returns the active page itself.
            if (currentUrl != null && !currentUrl.isEmpty() && currentUrl.equals(m.getUrl())) continue;
            mMatches.add(m);
        }
        applyInlineAutocomplete(result);
        if (mAdapter != null) mAdapter.notifyDataSetChanged();
    }

    private boolean hasInlineCompletion(@Nullable Editable ed) {
        return ed != null && ed.getSpanStart(mInlineMarker) >= 0;
    }

    private void clearInlineSpansOnly(Editable ed) {
        ed.removeSpan(mInlineMarker);
        if (mInlineFgSpan != null) ed.removeSpan(mInlineFgSpan);
        if (mInlineBgSpan != null) ed.removeSpan(mInlineBgSpan);
    }

    private void stripInlineCompletion(Editable ed) {
        int st = ed.getSpanStart(mInlineMarker);
        int en = ed.getSpanEnd(mInlineMarker);
        clearInlineSpansOnly(ed);
        if (st >= 0 && en > st && en <= ed.length()) {
            boolean prev = mSuppressText;
            mSuppressText = true;
            ed.delete(st, en);
            mSuppressText = prev;
        }
    }

    private String pureUserText() {
        if (mInput == null) return "";
        Editable ed = mInput.getText();
        int st = ed.getSpanStart(mInlineMarker);
        return st >= 0 ? ed.subSequence(0, st).toString() : ed.toString();
    }

    private void applyInlineAutocomplete(AutocompleteResult result) {
        if (mInput == null || !mOpen) return;
        Editable ed = mInput.getText();
        String userText = pureUserText();
        if (!mAllowInlineAutocomplete || userText.isEmpty() || !userText.equals(mLastQuery)) {
            if (hasInlineCompletion(ed)) stripInlineCompletion(ed);
            return;
        }
        int selStart = mInput.getSelectionStart();
        int selEnd = mInput.getSelectionEnd();
        if (selStart != selEnd || selStart != userText.length()) return;

        AutocompleteMatch def = result.getDefaultMatch();
        String auto = def != null ? def.getInlineAutocompletion() : "";
        if (TextUtils.isEmpty(auto)) {
            if (hasInlineCompletion(ed)) stripInlineCompletion(ed);
            return;
        }
        int curSt = ed.getSpanStart(mInlineMarker);
        int curEn = ed.getSpanEnd(mInlineMarker);
        if (curSt == userText.length() && curEn == ed.length()
                && TextUtils.equals(ed.subSequence(curSt, curEn), auto)) {
            return;
        }
        boolean prev = mSuppressText;
        mSuppressText = true;
        stripInlineCompletion(ed);
        int st = ed.length();
        ed.append(auto);
        int en = ed.length();
        mInlineFgSpan = new ForegroundColorSpan(mTheme.subInk);
        mInlineBgSpan = new BackgroundColorSpan(mTheme.dark ? 0x2EFFFFFF : 0x1A000000);
        ed.setSpan(mInlineMarker, st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ed.setSpan(mInlineFgSpan, st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ed.setSpan(mInlineBgSpan, st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        mInput.setSelection(st);
        mSuppressText = prev;
    }

    private void submitCurrentInput() {
        String raw = pureUserText().trim();
        if (raw.isEmpty()) { dismissSearch(); return; }
        AutocompleteMatch match = null;
        int idx = 0;
        if (!mMatches.isEmpty() && raw.equals(mLastQuery.trim())) {
            match = mMatches.get(0);
        } else if (mAutocomplete != null) {
            match = mAutocomplete.classify(raw);
        }
        if (match != null) {
            openMatch(match, idx);
            return;
        }
        // Fallback through default search engine if classify returned null.
        String fallbackUrl = null;
        if (mBoundProfile != null) {
            TemplateUrlService tus = TemplateUrlServiceFactory.getForProfile(mBoundProfile);
            if (tus != null) fallbackUrl = tus.getUrlForSearchQuery(raw);
        }
        if (fallbackUrl != null && !fallbackUrl.isEmpty()) {
            navigateTo(new LoadUrlParams(fallbackUrl, PageTransition.GENERATED));
        } else {
            dismissSearch();
        }
    }

    private void openMatch(AutocompleteMatch match, int index) {
        if (!mActivity.areTabModelsInitialized()) { dismissSearch(); return; }
        TabModelSelector sel = mActivity.getTabModelSelector();

        // Switch-to-tab match -> jump straight to the existing tab.
        if (match.hasTabMatch()) {
            TabModel model = sel.getCurrentModel();
            int targetIdx = -1;
            int tabId = match.getAndroidTabId();
            if (tabId != Tab.INVALID_TAB_ID) targetIdx = TabModelUtils.getTabIndexById(model, tabId);
            if (targetIdx < 0 && match.getUrl() != null && match.getUrl().isValid()) {
                for (int i = 0; i < model.getCount(); i++) {
                    Tab t = model.getTabAt(i);
                    if (t != null && match.getUrl().equals(t.getUrl())) { targetIdx = i; break; }
                }
            }
            if (targetIdx >= 0) {
                dismissImmediate(false);
                TabModelUtils.setIndex(model, targetIdx);
                return;
            }
        }

        // Notify Chromium's AutocompleteController so ranking / history / shortcuts learn from this selection.
        Tab cur = sel.getCurrentTab();
        if (mAutocomplete != null && mResult != null) {
            GURL curUrl = cur != null && !cur.isDestroyed() ? cur.getUrl() : GURL.emptyGURL();
            int disp = mNewTab ? WindowOpenDisposition.NEW_FOREGROUND_TAB : WindowOpenDisposition.CURRENT_TAB;
            mAutocomplete.onSuggestionSelected(
                    cur != null ? cur.getWebContents() : null, match, index, disp, curUrl,
                    curUrl.isEmpty() ? PageClassification.INSTANT_NTP_WITH_OMNIBOX_AS_STARTING_FOCUS : PageClassification.OTHER,
                    Math.max(0L, SystemClock.uptimeMillis() - mLastEditMs), 0, null);
        }

        LoadUrlParams lp = new LoadUrlParams(match.getUrl(), match.getTransition());
        byte[] post = match.getPostData();
        if (post != null && post.length > 0) {
            lp.setPostData(ResourceRequestBody.createFromBytes(post));
            if (!match.getExtraHeaders().isEmpty()) {
                StringBuilder hdr = new StringBuilder();
                for (var e : match.getExtraHeaders().entrySet()) {
                    if (hdr.length() > 0) hdr.append("\r\n");
                    hdr.append(e.getKey()).append(": ").append(e.getValue());
                }
                lp.setVerbatimHeaders(hdr.toString());
            }
        }
        navigateTo(lp);
    }

    private void navigateTo(LoadUrlParams lp) {
        if (!mActivity.areTabModelsInitialized()) { dismissSearch(); return; }
        TabModelSelector sel = mActivity.getTabModelSelector();
        Tab cur = sel.getCurrentTab();
        boolean newTab = mNewTab || cur == null || cur.isDestroyed();
        boolean inc = sel.isIncognitoSelected();
        dismissImmediate(newTab);
        if (newTab) {
            sel.openNewTab(lp, TabLaunchType.FROM_CHROME_UI, cur, inc);
        } else {
            cur.loadUrl(lp);
        }
    }

    // -------------------------------------------------------------------------
    // Suggestion RecyclerView Adapter (100% Bone-owned cards, 0dp rail match)
    // -------------------------------------------------------------------------

    private final class SuggestionAdapter extends RecyclerView.Adapter<SuggestionVH> {
        @Override public int getItemCount() {
            return (mShowCurrentPageCard ? 1 : 0) + mMatches.size();
        }

        @Override public int getItemViewType(int position) {
            return (mShowCurrentPageCard && position == 0) ? TYPE_CURRENT_PAGE : TYPE_MATCH;
        }

        @Override public SuggestionVH onCreateViewHolder(ViewGroup parent, int viewType) {
            LinearLayout card = BoneUiKit.row(mActivity, Gravity.CENTER_VERTICAL);
            card.setMinimumHeight(mTheme.dp(56));
            card.setClickable(true);
            card.setFocusable(true);
            card.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));

            // 52dp leading icon box -> exact same 52dp rail as mPill!
            FrameLayout iconBox = new FrameLayout(mActivity);
            ImageView icon = new ImageView(mActivity);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iconBox.addView(icon, new FrameLayout.LayoutParams(mTheme.dp(20), mTheme.dp(20), Gravity.CENTER));
            card.addView(iconBox, BoneUiKit.lp(mTheme.dp(52), mTheme.dp(52)));

            LinearLayout textCol = BoneUiKit.col(mActivity);
            textCol.setPadding(0, mTheme.dp(10), mTheme.dp(8), mTheme.dp(10));
            TextView title = BoneUiKit.singleLine(mActivity, "", 14.5f, mTheme.ink, BoneTheme.TYPE_MEDIUM);
            TextView sub = BoneUiKit.singleLine(mActivity, "", 12.5f, mTheme.subInk, BoneTheme.TYPE_REGULAR);
            LinearLayout.LayoutParams subLp = BoneUiKit.lp(-1, -2);
            subLp.topMargin = mTheme.dp(1);
            textCol.addView(title);
            textCol.addView(sub, subLp);
            card.addView(textCol, BoneUiKit.lpWeight(0, -2, 1f));

            LinearLayout actions = BoneUiKit.row(mActivity, Gravity.CENTER_VERTICAL);
            actions.setPaddingRelative(0, 0, mTheme.dp(6), 0);
            card.addView(actions, BoneUiKit.lp(-2, -1));

            return new SuggestionVH(card, icon, title, sub, actions);
        }

        @Override public void onBindViewHolder(SuggestionVH h, int position) {
            BoneTheme t = mTheme;
            h.card.setBackground(BoneUiKit.ripple(t.cardBg, t.surfaceBorder, t.hairlinePx(),
                    t.dp(BoneTheme.CONTROL_RADIUS_DP), t.ripple));
            h.title.setTextColor(t.ink);
            h.sub.setTextColor(t.subInk);
            h.actions.removeAllViews();
            h.card.setOnLongClickListener(null);

            if (getItemViewType(position) == TYPE_CURRENT_PAGE && mCurrentPageTab != null) {
                Tab tab = mCurrentPageTab;
                String url = tab.getUrl().getSpec();
                String host = BoneFormatters.cleanHost(url);
                String pageTitle = !TextUtils.isEmpty(tab.getTitle()) ? tab.getTitle() : host;
                h.title.setText(pageTitle);
                h.sub.setText(host);
                h.sub.setVisibility(TextUtils.isEmpty(host) ? View.GONE : View.VISIBLE);
                bindFavicon(h.icon, tab.getUrl(), Glyph.GLOBE);

                h.actions.addView(actionBtn(Glyph.SHARE, "Share", () -> {
                    dismissSearch();
                    ShareDelegate sd = mActivity.getShareDelegateSupplier().get();
                    if (sd != null && !tab.isDestroyed()) sd.share(tab, false, ShareDelegate.ShareOrigin.OVERFLOW_MENU);
                }));
                h.actions.addView(actionBtn(Glyph.COPY, "Copy link", () -> {
                    Clipboard.getInstance().copyUrlToClipboard(tab.getUrl());
                    dismissSearch();
                    BoneBrowser.showSnackbarFrom(mActivity, "Link copied");
                }));
                h.actions.addView(actionBtn(Glyph.EDIT, "Edit URL", () -> {
                    if (mInput == null) return;
                    mSuppressText = true;
                    mInput.setText(url);
                    mInput.selectAll();
                    mSuppressText = false;
                    mShowCurrentPageCard = false;
                    updateClearVisibility(url);
                    runAutocomplete(url);
                    requestKeyboardNow();
                }));
                h.card.setOnClickListener(v -> {
                    if (mInput == null) return;
                    mSuppressText = true;
                    mInput.setText(url);
                    mInput.selectAll();
                    mSuppressText = false;
                    mShowCurrentPageCard = false;
                    updateClearVisibility(url);
                    runAutocomplete(url);
                });
                return;
            }

            int matchIdx = position - (mShowCurrentPageCard ? 1 : 0);
            if (matchIdx < 0 || matchIdx >= mMatches.size()) return;
            AutocompleteMatch match = mMatches.get(matchIdx);
            boolean isDefaultEnter = !mLastQuery.isEmpty() && matchIdx == 0 && match.allowedToBeDefaultMatch();
            if (isDefaultEnter) {
                int defBg = t.incognito ? 0xFF2D2144 : (t.dark ? 0xFF262634 : 0xFFF3F5FA);
                int defRim = t.incognito ? 0x66A78BFA : (t.dark ? 0x48FFFFFF : 0x33000000);
                h.card.setBackground(BoneUiKit.ripple(defBg, defRim, Math.max(1, t.dp(1.2f)),
                        t.dp(BoneTheme.CONTROL_RADIUS_DP), t.ripple));
            }

            boolean swap = match.shouldSwapContentsAndDescription();
            CharSequence primary = swap
                    ? formatClassified(match.getDescription(), match.getDescriptionClassifications())
                    : formatClassified(match.getDisplayText(), match.getDisplayTextClassifications());
            CharSequence secondary = swap
                    ? formatClassified(match.getDisplayText(), match.getDisplayTextClassifications())
                    : formatClassified(match.getDescription(), match.getDescriptionClassifications());
            if (TextUtils.isEmpty(primary)) { primary = secondary; secondary = ""; }

            h.title.setText(primary);
            if (!TextUtils.isEmpty(secondary)) {
                h.sub.setText(secondary);
                h.sub.setVisibility(View.VISIBLE);
            } else {
                h.sub.setVisibility(View.GONE);
            }

            if (match.isSearchSuggestion()) {
                h.icon.setTag(null);
                h.icon.clearColorFilter();
                h.icon.setImageDrawable(new BoneIconDrawable(t.dp, Glyph.FIND, 19f, 1.85f).setColor(t.subInk));
            } else {
                bindFavicon(h.icon, match.getUrl(), Glyph.GLOBE);
            }

            if (match.hasTabMatch()) {
                h.actions.addView(actionBtn(Glyph.TAB_SWITCH, "Switch to tab", () -> openMatch(match, matchIdx)));
            } else if (match.isSearchSuggestion() && !match.isWhatYouTyped()) {
                h.actions.addView(actionBtn(Glyph.REFINE, "Refine query", () -> {
                    if (mInput == null) return;
                    mAllowInlineAutocomplete = false;
                    String fill = match.getFillIntoEdit();
                    if (!fill.endsWith(" ")) fill = fill + " ";
                    mInput.setText(fill);
                    mInput.setSelection(fill.length());
                    mKbHiddenByScroll = false;
                    requestKeyboardNow();
                }));
            } else if (isDefaultEnter) {
                h.actions.addView(BoneUiKit.iconView(mActivity, t, Glyph.CHEVRON_RIGHT, 15f, 1.9f, t.subInk),
                        BoneUiKit.lp(t.dp(34), t.dp(40)));
            }

            h.card.setOnClickListener(v -> openMatch(match, matchIdx));
            if (match.isDeletable()) {
                h.card.setOnLongClickListener(v -> {
                    BoneUiKit.hapticTick(v);
                    new BoneMenu(mActivity).incognito(mTheme.incognito)
                            .header(match.getDisplayText())
                            .add(Glyph.CLOSE, "Remove suggestion", () -> {
                                if (mAutocomplete != null) mAutocomplete.deleteMatch(match);
                            }, true, false)
                            .show(v);
                    return true;
                });
            }
        }

        private ImageView actionBtn(Glyph g, String desc, Runnable onClick) {
            return BoneUiKit.iconButton(mActivity, mTheme, g, 40, 18f, 1.85f, 0, mTheme.subInk, desc, onClick);
        }
    }

    private static final class SuggestionVH extends RecyclerView.ViewHolder {
        final LinearLayout card, actions;
        final ImageView icon;
        final TextView title, sub;

        SuggestionVH(LinearLayout card, ImageView icon, TextView title, TextView sub, LinearLayout actions) {
            super(card);
            this.card = card;
            this.icon = icon;
            this.title = title;
            this.sub = sub;
            this.actions = actions;
        }
    }

    private void bindFavicon(ImageView iv, @Nullable GURL url, Glyph fallback) {
        BoneTheme t = mTheme;
        String key = url != null && url.isValid() ? url.getHost() : "";
        iv.setTag(key);
        if (!key.isEmpty()) {
            Bitmap cached = mFaviconCache.get(key);
            if (cached != null && !cached.isRecycled()) {
                iv.setImageDrawable(new BitmapDrawable(mActivity.getResources(), cached));
                BoneUiKit.fixMonochromeIconContrast(iv, t.dark);
                return;
            }
        }
        iv.clearColorFilter();
        iv.setImageDrawable(new BoneIconDrawable(t.dp, fallback, 19f, 1.85f).setColor(t.subInk));
        if (mIconBridge != null && url != null && url.isValid() && !key.isEmpty()) {
            mIconBridge.getLargeIconForUrl(url, t.dp(24), (bm, fbColor, isDefault, type) -> {
                if (bm == null || bm.isRecycled()) return;
                mFaviconCache.put(key, bm);
                if (mOpen && key.equals(iv.getTag())) {
                    iv.setImageDrawable(new BitmapDrawable(mActivity.getResources(), bm));
                    BoneUiKit.fixMonochromeIconContrast(iv, mTheme.dark);
                }
            });
        }
    }

    private static CharSequence formatClassified(
            @Nullable String text, @Nullable List<AutocompleteMatch.MatchClassification> cls) {
        if (TextUtils.isEmpty(text)) return "";
        if (cls == null || cls.isEmpty()) return text;
        SpannableStringBuilder sb = new SpannableStringBuilder(text);
        int len = text.length();
        for (int i = 0; i < cls.size(); i++) {
            int start = Math.min(len, Math.max(0, cls.get(i).offset));
            int end = (i + 1 < cls.size()) ? Math.min(len, Math.max(start, cls.get(i + 1).offset)) : len;
            if (start < end && (cls.get(i).style & MatchClassificationStyle.MATCH) != 0) {
                sb.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return sb;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private String searchHint(@Nullable Profile profile) {
        if (profile != null) {
            TemplateUrlService tus = TemplateUrlServiceFactory.getForProfile(profile);
            TemplateUrl def = tus != null ? tus.getDefaultSearchEngineTemplateUrl() : null;
            if (def != null && !TextUtils.isEmpty(def.getShortName())) {
                return "Search " + def.getShortName() + " or type URL";
            }
        }
        return "Search or type URL";
    }

    private void requestKeyboardNow() {
        if (!mOpen || mInput == null || mKbHiddenByScroll) return;
        mInput.requestFocus();
        if (mOverlay != null && !mOverlay.hasWindowFocus()) {
            if (mFocusRetryListener == null) {
                mFocusRetryListener = hasFocus -> {
                    if (hasFocus) {
                        clearWindowFocusRetry();
                        if (mOpen) mToolbar.post(this::requestKeyboardNow);
                    }
                };
                mOverlay.getViewTreeObserver().addOnWindowFocusChangeListener(mFocusRetryListener);
            }
            return;
        }
        clearWindowFocusRetry();
        if (kbShowing()) return;
        android.view.WindowInsetsController ic = mInput.getWindowInsetsController();
        if (ic != null) ic.show(WindowInsets.Type.ime());
        if (mImm != null) mImm.showSoftInput(mInput, InputMethodManager.SHOW_IMPLICIT);
    }

    private void clearWindowFocusRetry() {
        if (mFocusRetryListener != null && mOverlay != null) {
            mOverlay.getViewTreeObserver().removeOnWindowFocusChangeListener(mFocusRetryListener);
        }
        mFocusRetryListener = null;
    }

    private void hideKeyboard() {
        if (mInput != null && mImm != null) mImm.hideSoftInputFromWindow(mInput.getWindowToken(), 0);
    }

    private boolean kbShowing() {
        WindowInsets in = mChromeView.getRootWindowInsets();
        return in != null && in.isVisible(WindowInsets.Type.ime());
    }

    private int currentImeBottomPx() {
        WindowInsets in = mChromeView.getRootWindowInsets();
        return in != null ? in.getInsets(WindowInsets.Type.ime()).bottom : mImeBottomPx;
    }

    private int dockBotPx() {
        return BoneBar.dockInsets(mChromeView).navBottom() + mTheme.dp(4);
    }

    private boolean isIncognito() {
        return mActivity.areTabModelsInitialized() && mActivity.getTabModelSelector().isIncognitoSelected();
    }

    private void registerBack() {
        if (mBackRegistered) return;
        try {
            mActivity.getOnBackInvokedDispatcher()
                    .registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, mBackCb);
            mBackRegistered = true;
        } catch (RuntimeException ignored) {}
    }

    private void unregisterBack() {
        if (!mBackRegistered) return;
        mBackRegistered = false;
        try { mActivity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(mBackCb); }
        catch (RuntimeException ignored) {}
    }

    private static boolean isAboveItems(RecyclerView list, float y) {
        int minTop = Integer.MAX_VALUE;
        for (int i = 0; i < list.getChildCount(); i++) minTop = Math.min(minTop, list.getChildAt(i).getTop());
        return minTop == Integer.MAX_VALUE || y < minTop;
    }
}
