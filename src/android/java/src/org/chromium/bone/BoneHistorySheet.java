// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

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
import org.chromium.url.GURL;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Bone's native History manager sheet.
 *
 * <p>Replaces Chromium's stock Material 3 {@code HistoryActivity} with Bone's obsidian/alabaster
 * edge-to-edge sheet design (matching {@link BoneControlCenter}, {@link BoneDownloadsSheet}, and
 * {@link BoneSettings}), backed directly by {@link BrowsingHistoryBridge} and
 * {@link LargeIconBridge}.
 */
@NullMarked
public final class BoneHistorySheet {
    private static final long SEARCH_DEBOUNCE_MS = 180L;

    private static @Nullable BoneHistorySheet sCurrent;

    private final ChromeActivity mActivity;
    private final Profile mProfile;
    private final boolean mDark;
    private final boolean mIncognito;
    private final float mDp;

    private final int mBgColor;
    private final int mCardColor;
    private final int mInk;
    private final int mSubInk;
    private final int mHairline;
    private final int mChipIdle;
    private final int mRipple;

    private final boolean mEmbedded;
    private final @Nullable Runnable mEmbeddedOnBack;
    private final @Nullable Consumer<Runnable> mEmbeddedDismissAndRun;
    private final @Nullable Dialog mDialog;
    private final @Nullable View mScrim;
    private final LinearLayout mSheet;
    private final TextView mSubtitle;
    private final EditText mSearchInput;
    private final View mSearchClear;
    private final LinearLayout mContent;
    private final ScrollView mScroll;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final BrowsingHistoryBridge mBridge;
    private final LargeIconBridge mIconBridge;
    private final List<HistoryItem> mItems = new ArrayList<>();
    private final Map<String, Bitmap> mFaviconCache = new HashMap<>();

    private String mQuery = "";
    private boolean mHasMore;
    private boolean mLoading = true;
    private boolean mLoadingMore;
    private boolean mDismissing;
    private int mBottomInsetPx;
    private @Nullable BoneMenu mActiveMenu;

    private final Runnable mDebouncedQuery = this::runDebouncedQuery;

    private void runDebouncedQuery() {
        mItems.clear();
        mLoading = true;
        mLoadingMore = false;
        mHasMore = false;
        renderList();
        mBridge.queryHistory(mQuery);
    }

    private final HistoryProvider.BrowsingHistoryObserver mObserver =
            new HistoryProvider.BrowsingHistoryObserver() {
                @Override
                public void onQueryHistoryComplete(
                        List<HistoryItem> items, boolean hasMorePotentialMatches) {
                    if (mDismissing) return;
                    if (!mLoadingMore) {
                        mItems.clear();
                    }
                    mLoading = false;
                    mLoadingMore = false;
                    mHasMore = hasMorePotentialMatches;
                    if (items != null) {
                        mItems.addAll(items);
                    }
                    renderList();
                }

                @Override
                public void onHistoryDeleted() {
                    if (mDismissing) return;
                    mItems.clear();
                    mLoading = true;
                    mLoadingMore = false;
                    mBridge.queryHistory(mQuery);
                }

                @Override
                public void hasOtherFormsOfBrowsingData(boolean hasOtherForms) {}

                @Override
                public void onQueryAppsComplete(List<String> items) {}
            };

    /**
     * Hook called from Chromium's {@code HistoryManagerUtils.showHistoryManager} so every entry
     * point opens Bone's native History sheet instead of stock Material 3 {@code HistoryActivity}.
     */
    public static boolean tryShow(@Nullable Activity activity, @Nullable Profile profile) {
        if (!(activity instanceof ChromeActivity chromeActivity)) return false;
        if (chromeActivity.isFinishing() || chromeActivity.isDestroyed()) return false;
        show(chromeActivity, profile);
        return true;
    }

    static BoneControlCenter.@Nullable SubPage createEmbedded(
            ChromeActivity activity,
            @Nullable Profile profile,
            Runnable onBack,
            Consumer<Runnable> dismissAndRun) {
        if (activity.isFinishing() || activity.isDestroyed()) return null;
        Profile resolved = resolveOriginalProfile(activity, profile);
        if (resolved == null) return null;
        BoneHistorySheet panel =
                new BoneHistorySheet(activity, resolved, profile, true, onBack, dismissAndRun);
        return new BoneControlCenter.SubPage() {
            @Override
            public View view() {
                return panel.mSheet;
            }

            @Override
            public ScrollView scrollView() {
                return panel.mScroll;
            }

            @Override
            public void setBottomPadding(int px) {
                panel.mContent.setPadding(panel.dp(4), panel.dp(2), panel.dp(4), px);
            }

            @Override
            public void hideKeyboard() {
                panel.hideKeyboard();
            }

            @Override
            public void destroy() {
                panel.mDismissing = true;
                panel.hideKeyboard();
                if (panel.mActiveMenu != null) {
                    panel.mActiveMenu.dismiss();
                    panel.mActiveMenu = null;
                }
                panel.cleanup();
            }
        };
    }

    static void show(ChromeActivity activity, @Nullable Profile profile) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        Profile resolved = resolveOriginalProfile(activity, profile);
        if (resolved == null) return;
        if (sCurrent != null) {
            sCurrent.dismissImmediate();
        }
        BoneHistorySheet sheet =
                new BoneHistorySheet(activity, resolved, profile, false, null, null);
        sCurrent = sheet;
        sheet.present();
    }

    private static @Nullable Profile resolveOriginalProfile(
            ChromeActivity activity, @Nullable Profile profile) {
        if (profile != null) return profile.getOriginalProfile();
        if (activity.areTabModelsInitialized()) {
            Tab tab = activity.getTabModelSelector().getCurrentTab();
            if (tab != null && !tab.isDestroyed() && tab.getProfile() != null) {
                return tab.getProfile().getOriginalProfile();
            }
            Profile modelProfile = activity.getTabModelSelector().getCurrentModel().getProfile();
            if (modelProfile != null) return modelProfile.getOriginalProfile();
        }
        return ProfileManager.isInitialized() ? ProfileManager.getLastUsedRegularProfile() : null;
    }

    private BoneHistorySheet(
            ChromeActivity activity,
            Profile originalProfile,
            @Nullable Profile activeProfile,
            boolean embedded,
            @Nullable Runnable onBack,
            @Nullable Consumer<Runnable> dismissAndRun) {
        mActivity = activity;
        mProfile = originalProfile;
        mEmbedded = embedded;
        mEmbeddedOnBack = onBack;
        mEmbeddedDismissAndRun = dismissAndRun;
        mDp = activity.getResources().getDisplayMetrics().density;
        mIncognito =
                (activeProfile != null && activeProfile.isOffTheRecord())
                        || (activity.areTabModelsInitialized()
                                && activity.getTabModelSelector().isIncognitoSelected());
        boolean night =
                (activity.getResources().getConfiguration().uiMode
                                & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
        mDark = night || mIncognito;

        if (mIncognito) {
            mBgColor = 0xFF1A1426;
            mCardColor = 0x16FFFFFF;
            mInk = 0xFFF5F5F8;
            mSubInk = 0x94F5F5F8;
            mHairline = 0x1EFFFFFF;
            mChipIdle = 0x1EFFFFFF;
            mRipple = 0x24FFFFFF;
        } else if (mDark) {
            mBgColor = 0xFF15151A;
            mCardColor = 0x13FFFFFF;
            mInk = 0xFFF4F4F7;
            mSubInk = 0x8CF4F4F7;
            mHairline = 0x16FFFFFF;
            mChipIdle = 0x16FFFFFF;
            mRipple = 0x22FFFFFF;
        } else {
            mBgColor = 0xFFF5F5F8;
            mCardColor = 0xFFFFFFFF;
            mInk = 0xFF141418;
            mSubInk = 0x80141418;
            mHairline = 0x12000000;
            mChipIdle = 0x0E000000;
            mRipple = 0x16000000;
        }

        mBridge = new BrowsingHistoryBridge(originalProfile);
        mBridge.setObserver(mObserver);
        mIconBridge = new LargeIconBridge(originalProfile);

        FrameLayout root = null;
        if (!embedded) {
            mDialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);
            Window win = mDialog.getWindow();
            if (win != null) {
                WindowCompat.setDecorFitsSystemWindows(win, false);
                win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                win.setLayout(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT);
                win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
                win.setDimAmount(0f);
                WindowInsetsControllerCompat ic =
                        WindowCompat.getInsetsController(win, win.getDecorView());
                if (ic != null) {
                    ic.setAppearanceLightStatusBars(!mDark);
                    ic.setAppearanceLightNavigationBars(!mDark);
                }
            }
            mDialog.setCanceledOnTouchOutside(true);
            mDialog.setOnCancelListener(d -> animateDismiss());
            mDialog.setOnDismissListener(
                    d -> {
                        cleanup();
                        if (sCurrent == this) sCurrent = null;
                    });

            root = new FrameLayout(activity);
            root.setLayoutParams(new ViewGroup.LayoutParams(-1, -1));

            mScrim = new View(activity);
            mScrim.setBackgroundColor(mDark ? 0xA8000000 : 0x7A000000);
            mScrim.setAlpha(0f);
            mScrim.setOnClickListener(v -> animateDismiss());
            root.addView(mScrim, new FrameLayout.LayoutParams(-1, -1));

            mSheet = new DragSheet(activity);
            mSheet.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable sheetBg = new GradientDrawable();
            float r = dp(28);
            sheetBg.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
            sheetBg.setColor(mBgColor);
            sheetBg.setStroke(Math.max(1, dp(0.75f)), mHairline);
            mSheet.setBackground(sheetBg);
            mSheet.setElevation(dp(20));

            // Drag handle.
            View handle = new View(activity);
            GradientDrawable handleBg = new GradientDrawable();
            handleBg.setCornerRadius(dp(2));
            handleBg.setColor(mDark ? 0x38FFFFFF : 0x26000000);
            handle.setBackground(handleBg);
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(38), dp(4));
            hLp.gravity = Gravity.CENTER_HORIZONTAL;
            hLp.topMargin = dp(10);
            hLp.bottomMargin = dp(12);
            mSheet.addView(handle, hLp);
        } else {
            mDialog = null;
            mScrim = null;
            mSheet = new LinearLayout(activity);
            mSheet.setOrientation(LinearLayout.VERTICAL);
            mSheet.setBackgroundColor(Color.TRANSPARENT);
        }

        // Header row: Back button (when embedded) + Title + subtitle + Close (when standalone).
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(embedded ? dp(2) : dp(20), dp(2), embedded ? dp(2) : dp(16), dp(10));

        if (embedded) {
            FrameLayout backBtn = new FrameLayout(activity);
            backBtn.setContentDescription("Back");
            backBtn.setBackground(makeRoundedRipple(mChipIdle, mRipple, dp(18)));
            backBtn.setOnClickListener(
                    v -> {
                        BoneHaptics.tick(v);
                        if (mEmbeddedOnBack != null) mEmbeddedOnBack.run();
                    });
            backBtn.addView(
                    new BackIcon(activity, mInk),
                    new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(36), dp(36));
            bLp.setMarginEnd(dp(12));
            header.addView(backBtn, bLp);
        }

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(activity);
        title.setText("History");
        title.setTextColor(mInk);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, embedded ? 19f : 22f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleCol.addView(title);

        mSubtitle = new TextView(activity);
        mSubtitle.setText("Loading…");
        mSubtitle.setTextColor(mSubInk);
        mSubtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-2, -2);
        subLp.topMargin = dp(1);
        titleCol.addView(mSubtitle, subLp);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        if (!embedded) {
            FrameLayout closeBtn = new FrameLayout(activity);
            closeBtn.setContentDescription("Close History");
            closeBtn.setBackground(makeRoundedRipple(mChipIdle, mRipple, dp(18)));
            closeBtn.setOnClickListener(
                    v -> {
                        BoneHaptics.tick(v);
                        animateDismiss();
                    });
            CloseIcon closeIcon = new CloseIcon(activity, mInk);
            closeBtn.addView(
                    closeIcon, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
            header.addView(closeBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));
        }
        mSheet.addView(header, new LinearLayout.LayoutParams(-1, -2));

        // Search box row.
        LinearLayout searchBox = new LinearLayout(activity);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(dp(14), 0, dp(10), 0);
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setCornerRadius(dp(16));
        searchBg.setColor(mCardColor);
        searchBg.setStroke(Math.max(1, dp(0.75f)), mHairline);
        searchBox.setBackground(searchBg);

        SearchIcon searchIcon = new SearchIcon(activity, mSubInk);
        LinearLayout.LayoutParams siLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        siLp.setMarginEnd(dp(10));
        searchBox.addView(searchIcon, siLp);

        mSearchInput = new EditText(activity);
        mSearchInput.setHint("Search history");
        mSearchInput.setHintTextColor(mSubInk);
        mSearchInput.setTextColor(mInk);
        mSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        mSearchInput.setBackground(null);
        mSearchInput.setSingleLine(true);
        mSearchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        mSearchInput.setPadding(0, dp(10), 0, dp(10));
        mSearchInput.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable s) {
                        String next = s == null ? "" : s.toString().trim();
                        mSearchClear.setVisibility(next.isEmpty() ? View.GONE : View.VISIBLE);
                        if (next.equals(mQuery)) return;
                        mQuery = next;
                        mHandler.removeCallbacks(mDebouncedQuery);
                        mHandler.postDelayed(mDebouncedQuery, SEARCH_DEBOUNCE_MS);
                    }
                });
        mSearchInput.setOnEditorActionListener(
                (v, actionId, event) -> {
                    if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                        hideKeyboard();
                        mHandler.removeCallbacks(mDebouncedQuery);
                        mDebouncedQuery.run();
                        return true;
                    }
                    return false;
                });
        searchBox.addView(mSearchInput, new LinearLayout.LayoutParams(0, -2, 1f));

        FrameLayout clearSearchBtn = new FrameLayout(activity);
        clearSearchBtn.setContentDescription("Clear search");
        clearSearchBtn.setBackground(makeRoundedRipple(Color.TRANSPARENT, mRipple, dp(14)));
        clearSearchBtn.setVisibility(View.GONE);
        clearSearchBtn.setOnClickListener(
                v -> {
                    mSearchInput.setText("");
                    mSearchInput.requestFocus();
                });
        clearSearchBtn.addView(
                new CloseIcon(activity, mSubInk),
                new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER));
        mSearchClear = clearSearchBtn;
        searchBox.addView(clearSearchBtn, new LinearLayout.LayoutParams(dp(30), dp(30)));

        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(-1, dp(42));
        sbLp.setMargins(embedded ? 0 : dp(16), dp(2), embedded ? 0 : dp(16), dp(10));
        mSheet.addView(searchBox, sbLp);

        // Scrollable date-grouped history list.
        mScroll = new ScrollView(activity);
        mScroll.setVerticalScrollBarEnabled(false);
        mScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        mContent = new LinearLayout(activity);
        mContent.setOrientation(LinearLayout.VERTICAL);
        mContent.setPadding(embedded ? 0 : dp(16), dp(2), embedded ? 0 : dp(16), dp(28));
        mScroll.addView(mContent, new FrameLayout.LayoutParams(-1, -2));
        mScroll.setOnScrollChangeListener(
                (v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
                    if (!mHasMore || mLoadingMore || mLoading) return;
                    int diff = mContent.getHeight() - (scrollY + mScroll.getHeight());
                    if (diff < dp(240)) {
                        requestMore();
                    }
                });
        mSheet.addView(mScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        if (!embedded && root != null && mDialog != null) {
            int screenH = activity.getResources().getDisplayMetrics().heightPixels;
            int sheetH = Math.round(screenH * 0.90f);
            FrameLayout.LayoutParams sLp =
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, sheetH, Gravity.BOTTOM);
            root.addView(mSheet, sLp);

            final FrameLayout dialogRoot = root;
            ViewCompat.setOnApplyWindowInsetsListener(
                    dialogRoot,
                    (v, insets) -> {
                        var nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
                        var ime = insets.getInsets(WindowInsetsCompat.Type.ime());
                        var top = insets.getInsets(WindowInsetsCompat.Type.statusBars());
                        mBottomInsetPx = Math.max(nav.bottom, ime.bottom);
                        mContent.setPadding(dp(16), dp(2), dp(16), dp(28) + mBottomInsetPx);
                        int maxH = dialogRoot.getHeight() - top.top - dp(14);
                        if (maxH > dp(320)) {
                            FrameLayout.LayoutParams lp =
                                    (FrameLayout.LayoutParams) mSheet.getLayoutParams();
                            if (lp.height != maxH) {
                                lp.height = maxH;
                                mSheet.setLayoutParams(lp);
                            }
                        }
                        return insets;
                    });

            mDialog.setContentView(dialogRoot);
        }
        renderList();
        mBridge.queryHistory("");
    }

    private void present() {
        if (mDialog == null || mScrim == null) return;
        mDialog.show();
        mSheet.post(
                () -> {
                    float h = Math.max(mSheet.getHeight(), dp(420));
                    mSheet.setTranslationY(h);
                    mSheet.animate()
                            .translationY(0f)
                            .setDuration(260)
                            .setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f))
                            .start();
                    mScrim.animate()
                            .alpha(1f)
                            .setDuration(220)
                            .setInterpolator(new DecelerateInterpolator())
                            .start();
                });
    }

    private void animateDismiss() {
        animateDismissWithVelocity(0f, null);
    }

    private void dismissAndRun(Runnable action) {
        if (mEmbedded) {
            hideKeyboard();
            if (mEmbeddedDismissAndRun != null) mEmbeddedDismissAndRun.accept(action);
            return;
        }
        animateDismissWithVelocity(0f, action);
    }

    private void animateDismissWithVelocity(float velocityPxPerSec, @Nullable Runnable after) {
        if (mEmbedded) {
            if (mEmbeddedDismissAndRun != null && after != null) {
                mEmbeddedDismissAndRun.accept(after);
            } else if (mEmbeddedOnBack != null) {
                mEmbeddedOnBack.run();
            }
            return;
        }
        if (mDismissing) return;
        mDismissing = true;
        hideKeyboard();
        if (mActiveMenu != null) {
            mActiveMenu.dismiss();
            mActiveMenu = null;
        }
        float startY = mSheet.getTranslationY();
        float endY = Math.max(mSheet.getHeight(), dp(420));
        long dur = velocityPxPerSec > dp(1200) ? 150 : 210;
        ValueAnimator anim = ValueAnimator.ofFloat(startY, endY);
        anim.setDuration(dur);
        anim.setInterpolator(new PathInterpolator(0.4f, 0f, 1f, 1f));
        anim.addUpdateListener(
                a -> {
                    float y = (float) a.getAnimatedValue();
                    mSheet.setTranslationY(y);
                    if (mScrim != null) mScrim.setAlpha(Math.max(0f, 1f - y / Math.max(1f, endY)));
                });
        anim.addListener(
                new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (mDialog != null && mDialog.isShowing()) mDialog.dismiss();
                        if (after != null && !mActivity.isActivityFinishingOrDestroyed()) {
                            after.run();
                        }
                    }
                });
        anim.start();
    }

    private void dismissImmediate() {
        mDismissing = true;
        if (mActiveMenu != null) {
            mActiveMenu.dismiss();
            mActiveMenu = null;
        }
        if (mDialog != null && mDialog.isShowing()) mDialog.dismiss();
    }

    private void cleanup() {
        mHandler.removeCallbacks(mDebouncedQuery);
        mBridge.destroy();
        mIconBridge.destroy();
    }

    private void hideKeyboard() {
        InputMethodManager imm =
                (InputMethodManager) mActivity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && mSearchInput.getWindowToken() != null) {
            imm.hideSoftInputFromWindow(mSearchInput.getWindowToken(), 0);
        }
        mSearchInput.clearFocus();
    }

    private void requestMore() {
        if (mLoadingMore || !mHasMore) return;
        mLoadingMore = true;
        mBridge.queryHistoryContinuation();
    }

    // ---------------------------------------------------------------------------------------
    // Rendering.

    private void renderList() {
        mContent.removeAllViews();

        if (mLoading && mItems.isEmpty()) {
            mSubtitle.setText(mQuery.isEmpty() ? "Loading…" : "Searching…");
            addEmptyState("Loading history…", "Fetching your recent visits.");
            return;
        }

        if (mItems.isEmpty()) {
            mSubtitle.setText(mQuery.isEmpty() ? "No history" : "No matches");
            if (mQuery.isEmpty()) {
                addEmptyState("No history yet", "Pages you visit in Bone will appear here.");
            } else {
                addEmptyState(
                        "No matches for \"" + mQuery + "\"",
                        "Try a site name, page title, or keyword.");
            }
            return;
        }

        String countText =
                mItems.size() + (mHasMore ? "+" : "") + (mItems.size() == 1 ? " visit" : " visits");
        mSubtitle.setText(mQuery.isEmpty() ? countText : countText + " · \"" + mQuery + "\"");

        Map<String, List<HistoryItem>> grouped = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        for (HistoryItem item : mItems) {
            String bucket = dateBucket(item.getTimestamp(), now);
            grouped.computeIfAbsent(bucket, k -> new ArrayList<>()).add(item);
        }

        boolean first = true;
        for (Map.Entry<String, List<HistoryItem>> entry : grouped.entrySet()) {
            addSectionLabel(entry.getKey(), !first);
            first = false;
            mContent.addView(
                    buildGroupCard(entry.getValue()), new LinearLayout.LayoutParams(-1, -2));
        }

        if (mHasMore) {
            TextView more = new TextView(mActivity);
            more.setText(mLoadingMore ? "Loading more…" : "Load older visits");
            more.setTextColor(BoneAccent.highlight(mActivity, mDark, mIncognito));
            more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            more.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            more.setGravity(Gravity.CENTER);
            more.setPadding(dp(16), dp(12), dp(16), dp(12));
            more.setBackground(makeRoundedRipple(mCardColor, mRipple, dp(16)));
            more.setOnClickListener(
                    v -> {
                        BoneHaptics.tick(v);
                        requestMore();
                    });
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
            mLp.topMargin = dp(14);
            mContent.addView(more, mLp);
        }
    }

    private void addSectionLabel(String text, boolean extraTopMargin) {
        TextView label = new TextView(mActivity);
        label.setText(text.toUpperCase(Locale.ROOT));
        label.setTextColor(mSubInk);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        label.setLetterSpacing(0.08f);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(extraTopMargin ? 18 : 4);
        lp.bottomMargin = dp(8);
        lp.setMarginStart(dp(4));
        mContent.addView(label, lp);
    }

    private void addEmptyState(String headline, String body) {
        LinearLayout box = new LinearLayout(mActivity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(24), dp(52), dp(24), dp(48));

        TextView h = new TextView(mActivity);
        h.setText(headline);
        h.setTextColor(mInk);
        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        h.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        h.setGravity(Gravity.CENTER);
        box.addView(h);

        TextView b = new TextView(mActivity);
        b.setText(body);
        b.setTextColor(mSubInk);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        b.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-2, -2);
        bLp.topMargin = dp(6);
        box.addView(b, bLp);

        mContent.addView(box, new LinearLayout.LayoutParams(-1, -2));
    }

    private LinearLayout buildGroupCard(List<HistoryItem> items) {
        LinearLayout group = new LinearLayout(mActivity);
        group.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(20));
        bg.setColor(mCardColor);
        bg.setStroke(Math.max(1, dp(0.75f)), mHairline);
        group.setBackground(bg);

        for (int i = 0; i < items.size(); i++) {
            group.addView(buildHistoryRow(items.get(i)));
            if (i < items.size() - 1) {
                View div = new View(mActivity);
                div.setBackgroundColor(mHairline);
                LinearLayout.LayoutParams dLp =
                        new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f)));
                dLp.setMarginStart(dp(64));
                dLp.setMarginEnd(dp(16));
                group.addView(div, dLp);
            }
        }
        return group;
    }

    private View buildHistoryRow(HistoryItem item) {
        LinearLayout row = new LinearLayout(mActivity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(11), dp(8), dp(11));
        row.setBackground(makeRoundedRipple(Color.TRANSPARENT, mRipple, dp(16)));
        row.setClickable(true);
        row.setOnClickListener(
                v -> {
                    BoneHaptics.tick(v);
                    openUrl(item.getUrl().getSpec(), false, mIncognito);
                });
        row.setOnLongClickListener(
                v -> {
                    BoneHaptics.tick(v);
                    showItemMenu(v, item);
                    return true;
                });

        // Leading 36dp rounded site icon / monogram.
        FrameLayout iconBox = buildSiteBadge(item);
        LinearLayout.LayoutParams ibLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        ibLp.setMarginEnd(dp(12));
        row.addView(iconBox, ibLp);

        LinearLayout meta = new LinearLayout(mActivity);
        meta.setOrientation(LinearLayout.VERTICAL);

        String displayTitle = item.getTitle();
        String host = cleanHost(item.getUrl(), item.getDomain());
        if (TextUtils.isEmpty(displayTitle)) displayTitle = host;

        TextView titleView = new TextView(mActivity);
        titleView.setText(displayTitle);
        titleView.setTextColor(mInk);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setMaxLines(1);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(titleView);

        TextView subView = new TextView(mActivity);
        String timeStr = formatTime(item.getTimestamp());
        subView.setText(host + (timeStr.isEmpty() ? "" : " · " + timeStr));
        subView.setTextColor(mSubInk);
        subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        subView.setMaxLines(1);
        subView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(-1, -2);
        svLp.topMargin = dp(2);
        meta.addView(subView, svLp);

        row.addView(meta, new LinearLayout.LayoutParams(0, -2, 1f));

        FrameLayout moreBtn = new FrameLayout(mActivity);
        moreBtn.setContentDescription("More options");
        moreBtn.setBackground(makeRoundedRipple(Color.TRANSPARENT, mRipple, dp(18)));
        moreBtn.setOnClickListener(
                v -> {
                    BoneHaptics.tick(v);
                    showItemMenu(v, item);
                });
        moreBtn.addView(
                new DotsIcon(mActivity, mSubInk),
                new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
        row.addView(moreBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        return row;
    }

    private FrameLayout buildSiteBadge(HistoryItem item) {
        FrameLayout box = new FrameLayout(mActivity);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(mChipIdle);
        box.setBackground(bg);

        String host = cleanHost(item.getUrl(), item.getDomain());
        String letter = host.isEmpty() ? "•" : host.substring(0, 1).toUpperCase(Locale.ROOT);
        TextView mono = new TextView(mActivity);
        mono.setText(letter);
        mono.setTextColor(mSubInk);
        mono.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        mono.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        mono.setGravity(Gravity.CENTER);
        box.addView(mono, new FrameLayout.LayoutParams(-1, -1));

        ImageView fav = new ImageView(mActivity);
        fav.setScaleType(ImageView.ScaleType.FIT_CENTER);
        fav.setVisibility(View.GONE);
        box.addView(fav, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));

        String spec = item.getUrl().getSpec();
        Bitmap cached = mFaviconCache.get(spec);
        if (cached != null && !cached.isRecycled()) {
            applyFavicon(fav, mono, cached);
        } else {
            mIconBridge.getLargeIconForUrl(
                    item.getUrl(),
                    dp(24),
                    (icon, fallbackColor, isFallbackColorDefault, iconType) -> {
                        if (mDismissing || icon == null || icon.isRecycled()) return;
                        mFaviconCache.put(spec, icon);
                        applyFavicon(fav, mono, icon);
                    });
        }
        return box;
    }

    private void applyFavicon(ImageView fav, TextView mono, Bitmap bmp) {
        fav.setImageBitmap(bmp);
        fav.setVisibility(View.VISIBLE);
        mono.setVisibility(View.GONE);
        // Keep uniformly white/black monochrome icons readable on both obsidian and alabaster
        // badges without clobbering two-tone icons like Wikipedia's black-on-white [W].
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int stepX = Math.max(1, w / 6);
        int stepY = Math.max(1, h / 6);
        int opaque = 0;
        int chromatic = 0;
        float lumaSum = 0f;
        float minLuma = 1f;
        float maxLuma = 0f;
        for (int y = stepY / 2; y < h; y += stepY) {
            for (int x = stepX / 2; x < w; x += stepX) {
                int c = bmp.getPixel(x, y);
                if (Color.alpha(c) < 80) continue;
                opaque++;
                int r = Color.red(c);
                int g = Color.green(c);
                int b = Color.blue(c);
                if (Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) > 28) chromatic++;
                float luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f;
                lumaSum += luma;
                if (luma < minLuma) minLuma = luma;
                if (luma > maxLuma) maxLuma = luma;
            }
        }
        if (opaque > 0 && chromatic * 5 <= opaque) {
            float avg = lumaSum / opaque;
            if (!mDark && avg > 0.80f && minLuma > 0.60f) {
                fav.setColorFilter(new PorterDuffColorFilter(0xFF18181F, PorterDuff.Mode.SRC_IN));
                return;
            } else if (mDark && avg < 0.20f && maxLuma < 0.40f) {
                fav.setColorFilter(new PorterDuffColorFilter(0xFFF2F2F7, PorterDuff.Mode.SRC_IN));
                return;
            }
        }
        fav.clearColorFilter();
    }

    private void showItemMenu(View anchor, HistoryItem item) {
        if (mActiveMenu != null) {
            mActiveMenu.dismiss();
            mActiveMenu = null;
        }
        String spec = item.getUrl().getSpec();
        String host = cleanHost(item.getUrl(), item.getDomain());
        String displayTitle = TextUtils.isEmpty(item.getTitle()) ? host : item.getTitle();
        BoneMenu.Builder menu = new BoneMenu.Builder(mActivity).forceDark(mDark);
        menu.header(displayTitle, null);
        menu.add("Open in New Tab", BoneMenu.ICON_PLUS, () -> openUrl(spec, true, false));
        menu.add("Open in Private Tab", BoneMenu.ICON_PRIVATE, () -> openUrl(spec, true, true));
        menu.add(
                "Copy Link",
                BoneMenu.ICON_COPY,
                () -> {
                    ClipboardManager cm =
                            (ClipboardManager)
                                    mActivity.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("URL", spec));
                    }
                    showNotice("Link copied");
                });
        menu.addDestructive(
                "Remove from History",
                BoneMenu.ICON_CLOSE,
                true,
                () -> {
                    mBridge.markItemForRemoval(item);
                    mBridge.removeItems();
                    mItems.remove(item);
                    renderList();
                    showNotice("Removed from history");
                });
        mActiveMenu = menu.show(anchor);
    }

    private void showNotice(String message) {
        if (mActivity.areTabModelsInitialized()) {
            BoneBrowser.showSnackbarFrom(mActivity.getTabModelSelector(), message, null, null);
        }
    }

    private void openUrl(String url, boolean newTab, boolean incognito) {
        if (TextUtils.isEmpty(url)) return;
        dismissAndRun(
                () -> {
                    if (!mActivity.areTabModelsInitialized()) return;
                    if (newTab) {
                        mActivity
                                .getTabCreator(incognito)
                                .launchUrl(url, TabLaunchType.FROM_CHROME_UI);
                        if (incognito != mActivity.getTabModelSelector().isIncognitoSelected()) {
                            mActivity.getTabModelSelector().selectModel(incognito);
                        }
                    } else {
                        Tab tab = mActivity.getTabModelSelector().getCurrentTab();
                        if (tab != null && !tab.isDestroyed()) {
                            tab.loadUrl(new LoadUrlParams(url));
                        } else {
                            mActivity
                                    .getTabCreator(incognito)
                                    .launchUrl(url, TabLaunchType.FROM_CHROME_UI);
                        }
                    }
                });
    }

    // ---------------------------------------------------------------------------------------
    // Helpers.

    private static String cleanHost(GURL url, @Nullable String domain) {
        String h = !TextUtils.isEmpty(domain) ? domain : url.getHost();
        if (h == null) h = "";
        if (h.startsWith("www.")) h = h.substring(4);
        return h.isEmpty() ? url.getSpec() : h;
    }

    private String formatTime(long timestampMs) {
        if (timestampMs <= 0) return "";
        return DateFormat.getTimeFormat(mActivity).format(timestampMs);
    }

    private static String dateBucket(long tsMs, long nowMs) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(nowMs);
        int nowY = cal.get(Calendar.YEAR);
        int nowD = cal.get(Calendar.DAY_OF_YEAR);

        cal.setTimeInMillis(tsMs);
        int y = cal.get(Calendar.YEAR);
        int d = cal.get(Calendar.DAY_OF_YEAR);

        if (y == nowY && d == nowD) return "Today";
        if (y == nowY && d == nowD - 1) return "Yesterday";
        if (nowMs - tsMs < 7L * 24L * 3600L * 1000L) return "This Week";
        return "Earlier";
    }

    private RippleDrawable makeRoundedRipple(int fill, int ripple, int radiusPx) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(radiusPx);
        bg.setColor(fill);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(radiusPx);
        mask.setColor(Color.WHITE);
        return new RippleDrawable(ColorStateList.valueOf(ripple), bg, mask);
    }

    private int dp(float v) {
        return Math.round(v * mDp);
    }

    // ---------------------------------------------------------------------------------------
    // Drag-to-dismiss sheet container.

    private final class DragSheet extends LinearLayout {
        private final int mTouchSlop;
        private boolean mDragging;
        private float mDownY;
        private float mDownX;
        private float mStartTxY;
        private @Nullable VelocityTracker mVelocity;

        DragSheet(Context context) {
            super(context);
            mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    mDownX = ev.getRawX();
                    mDownY = ev.getRawY();
                    mStartTxY = getTranslationY();
                    mDragging = false;
                }
                case MotionEvent.ACTION_MOVE -> {
                    float dy = ev.getRawY() - mDownY;
                    float dx = Math.abs(ev.getRawX() - mDownX);
                    boolean scrollAtTop = mScroll.getScrollY() <= 0;
                    if (dy > mTouchSlop && dy > dx * 1.2f && scrollAtTop) {
                        mDragging = true;
                        hideKeyboard();
                        mDownY = ev.getRawY();
                        mStartTxY = getTranslationY();
                        if (mVelocity != null) mVelocity.recycle();
                        mVelocity = VelocityTracker.obtain();
                        mVelocity.addMovement(ev);
                        return true;
                    }
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mDragging = false;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (mVelocity != null) mVelocity.addMovement(ev);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_MOVE -> {
                    if (!mDragging) return true;
                    float dy = ev.getRawY() - mDownY;
                    float tx = Math.max(0f, mStartTxY + dy);
                    setTranslationY(tx);
                    float h = Math.max(getHeight(), dp(420));
                    if (mScrim != null) mScrim.setAlpha(Math.max(0f, 1f - tx / h));
                    return true;
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    float vy = 0f;
                    if (mVelocity != null) {
                        mVelocity.computeCurrentVelocity(1000);
                        vy = mVelocity.getYVelocity();
                        mVelocity.recycle();
                        mVelocity = null;
                    }
                    mDragging = false;
                    float tx = getTranslationY();
                    float h = Math.max(getHeight(), dp(420));
                    if (tx > h * 0.24f || vy > dp(900)) {
                        animateDismissWithVelocity(vy, null);
                    } else {
                        animate()
                                .translationY(0f)
                                .setDuration(200)
                                .setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f))
                                .start();
                        if (mScrim != null) mScrim.animate().alpha(1f).setDuration(180).start();
                    }
                    return true;
                }
            }
            return super.onTouchEvent(ev);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Minimal crisp vector icons.

    private static final class BackIcon extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        BackIcon(Context context, int color) {
            super(context);
            float dp = context.getResources().getDisplayMetrics().density;
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setStrokeWidth(1.9f * dp);
            mPaint.setColor(color);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float cy = h * 0.5f;
            canvas.drawLine(w * 0.62f, h * 0.22f, w * 0.34f, cy, mPaint);
            canvas.drawLine(w * 0.34f, cy, w * 0.62f, h * 0.78f, mPaint);
        }
    }

    private static final class CloseIcon extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        CloseIcon(Context context, int color) {
            super(context);
            float dp = context.getResources().getDisplayMetrics().density;
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeWidth(1.8f * dp);
            mPaint.setColor(color);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float p = getWidth() * 0.22f;
            canvas.drawLine(p, p, getWidth() - p, getHeight() - p, mPaint);
            canvas.drawLine(getWidth() - p, p, p, getHeight() - p, mPaint);
        }
    }

    private static final class SearchIcon extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SearchIcon(Context context, int color) {
            super(context);
            float dp = context.getResources().getDisplayMetrics().density;
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeWidth(1.7f * dp);
            mPaint.setColor(color);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float r = w * 0.28f;
            float cx = w * 0.44f;
            float cy = h * 0.44f;
            canvas.drawCircle(cx, cy, r, mPaint);
            canvas.drawLine(cx + r * 0.72f, cy + r * 0.72f, w * 0.86f, h * 0.86f, mPaint);
        }
    }

    private static final class DotsIcon extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DotsIcon(Context context, int color) {
            super(context);
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(color);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float r = Math.max(1.5f, getWidth() * 0.085f);
            float cy = getHeight() * 0.5f;
            float step = getHeight() * 0.26f;
            canvas.drawCircle(cx, cy - step, r, mPaint);
            canvas.drawCircle(cx, cy, r, mPaint);
            canvas.drawCircle(cx, cy + step, r, mPaint);
        }
    }
}
