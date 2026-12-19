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
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.format.Formatter;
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
import android.widget.FrameLayout;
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
import org.chromium.chrome.browser.download.items.OfflineContentAggregatorFactory;
import org.chromium.chrome.browser.profiles.OtrProfileId;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.profiles.ProfileManager;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab.TabLaunchType;
import org.chromium.components.offline_items_collection.ContentId;
import org.chromium.components.offline_items_collection.LaunchLocation;
import org.chromium.components.offline_items_collection.OfflineContentProvider;
import org.chromium.components.offline_items_collection.OfflineItem;
import org.chromium.components.offline_items_collection.OfflineItemFilter;
import org.chromium.components.offline_items_collection.OfflineItemState;
import org.chromium.components.offline_items_collection.OpenParams;
import org.chromium.components.offline_items_collection.UpdateDelta;
import org.chromium.content_public.browser.LoadUrlParams;
import org.chromium.url.GURL;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Bone's native Downloads manager sheet.
 *
 * <p>Harmonizes completely with Bone's obsidian/alabaster design system (matching
 * {@link BoneControlCenter} and {@link BoneSettings}), surfaces live resumable download controls
 * (Pause, Resume, Retry, Cancel), and connects directly to Chromium's
 * {@link OfflineContentProvider} for real-time progress and resilient HTTP Range resumption.
 */
@NullMarked
public final class BoneDownloadsSheet {
    private static final int FILTER_ALL = 0;
    private static final int FILTER_ACTIVE = 1;
    private static final int FILTER_COMPLETED = 2;

    private static final long RENDER_COALESCE_MS = 160L;

    private static @Nullable BoneDownloadsSheet sCurrent;

    private final ChromeActivity mActivity;
    private final @Nullable Profile mProfile;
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
    private final LinearLayout mFilterRow;
    private final LinearLayout mContent;
    private final ScrollView mScroll;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Map<String, OfflineItem> mItems = new LinkedHashMap<>();
    private @Nullable OfflineContentProvider mProvider;
    private int mFilter = FILTER_ALL;
    private boolean mDismissing;
    private boolean mRenderPending;
    private long mLastRenderMs;
    private @Nullable BoneMenu mActiveMenu;
    private int mBottomInsetPx;

    private final Runnable mRenderRunnable =
            () -> {
                mRenderPending = false;
                mLastRenderMs = SystemClock.uptimeMillis();
                renderList();
            };

    private final OfflineContentProvider.Observer mObserver =
            new OfflineContentProvider.Observer() {
                @Override
                public void onItemsAdded(List<OfflineItem> items) {
                    boolean changed = false;
                    for (OfflineItem item : items) {
                        if (acceptItem(item)) {
                            mItems.put(keyFor(item), item);
                            changed = true;
                        }
                    }
                    if (changed) scheduleRender(true);
                }

                @Override
                public void onItemRemoved(ContentId id) {
                    if (mItems.remove(keyFor(id)) != null) {
                        scheduleRender(true);
                    }
                }

                @Override
                public void onItemUpdated(OfflineItem item, UpdateDelta updateDelta) {
                    String key = keyFor(item);
                    if (acceptItem(item)) {
                        OfflineItem prev = mItems.put(key, item);
                        boolean stateChanged = prev == null || prev.state != item.state;
                        scheduleRender(stateChanged);
                    } else if (mItems.remove(key) != null) {
                        scheduleRender(true);
                    }
                }
            };

    public static boolean tryShow(
            @Nullable Activity activity, @Nullable OtrProfileId otrProfileId) {
        if (!(activity instanceof ChromeActivity chromeActivity)
                || chromeActivity.isActivityFinishingOrDestroyed()) {
            return false;
        }
        Profile profile = null;
        try {
            Profile regular = ProfileManager.getLastUsedRegularProfile();
            if (OtrProfileId.isOffTheRecord(otrProfileId) && otrProfileId != null) {
                profile = regular.getOffTheRecordProfile(otrProfileId, false);
            } else {
                profile = regular;
            }
        } catch (Throwable ignored) {
        }
        show(chromeActivity, profile);
        return true;
    }

    static BoneControlCenter.SubPage createEmbedded(
            ChromeActivity activity,
            @Nullable Profile profile,
            Runnable onBack,
            Consumer<Runnable> dismissAndRun) {
        BoneDownloadsSheet panel =
                new BoneDownloadsSheet(activity, profile, true, onBack, dismissAndRun);
        panel.connectProvider();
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
                panel.mContent.setPadding(0, panel.dp(4), 0, px);
            }

            @Override
            public void destroy() {
                panel.mDismissing = true;
                panel.cleanup();
            }
        };
    }

    static void show(ChromeActivity activity, @Nullable Profile profile) {
        if (activity.isActivityFinishingOrDestroyed()) return;
        if (sCurrent != null) {
            sCurrent.dismissImmediate();
        }
        BoneDownloadsSheet sheet = new BoneDownloadsSheet(activity, profile, false, null, null);
        sCurrent = sheet;
        sheet.present();
    }

    private BoneDownloadsSheet(
            ChromeActivity activity,
            @Nullable Profile profile,
            boolean embedded,
            @Nullable Runnable onBack,
            @Nullable Consumer<Runnable> dismissAndRun) {
        mActivity = activity;
        mProfile = profile;
        mEmbedded = embedded;
        mEmbeddedOnBack = onBack;
        mEmbeddedDismissAndRun = dismissAndRun;
        mIncognito = profile != null && profile.isOffTheRecord();
        mDark =
                mIncognito
                        || (activity.getResources().getConfiguration().uiMode
                                        & Configuration.UI_MODE_NIGHT_MASK)
                                == Configuration.UI_MODE_NIGHT_YES;
        mDp = activity.getResources().getDisplayMetrics().density;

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

        FrameLayout root = null;
        if (!embedded) {
            mDialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);
            Window win = mDialog.getWindow();
            if (win != null) {
                win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                win.setLayout(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT);
                win.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                win.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
                win.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
                win.setStatusBarColor(Color.TRANSPARENT);
                win.setNavigationBarColor(Color.TRANSPARENT);
                WindowCompat.setDecorFitsSystemWindows(win, false);
                WindowInsetsControllerCompat ic =
                        WindowCompat.getInsetsController(win, win.getDecorView());
                ic.setAppearanceLightStatusBars(!mDark);
                ic.setAppearanceLightNavigationBars(!mDark);
            }

            root = new FrameLayout(activity);
            root.setLayoutParams(new ViewGroup.LayoutParams(-1, -1));

            mScrim = new View(activity);
            mScrim.setBackgroundColor(mDark ? 0xB8000000 : 0x6E000000);
            mScrim.setAlpha(0f);
            mScrim.setOnClickListener(v -> dismissAnimated());
            root.addView(mScrim, new FrameLayout.LayoutParams(-1, -1));
        } else {
            mDialog = null;
            mScrim = null;
        }

        mSheet = new LinearLayout(activity);
        mSheet.setOrientation(LinearLayout.VERTICAL);
        if (!embedded) {
            GradientDrawable sheetBg = new GradientDrawable();
            float topR = 26f * mDp;
            sheetBg.setCornerRadii(new float[] {topR, topR, topR, topR, 0f, 0f, 0f, 0f});
            sheetBg.setColor(mBgColor);
            sheetBg.setStroke(Math.max(1, dp(1)), mHairline);
            mSheet.setBackground(sheetBg);
            mSheet.setClickable(true);
        } else {
            mSheet.setBackgroundColor(Color.TRANSPARENT);
        }

        // Top drag handle (standalone only) + header.
        LinearLayout headerWrap = new LinearLayout(activity);
        headerWrap.setOrientation(LinearLayout.VERTICAL);
        headerWrap.setPadding(
                embedded ? dp(2) : dp(20),
                embedded ? dp(2) : dp(10),
                embedded ? dp(2) : dp(16),
                dp(10));
        if (!embedded) {
            installDragToDismiss(headerWrap);

            View handle = new View(activity);
            GradientDrawable handleBg = new GradientDrawable();
            handleBg.setCornerRadius(100f * mDp);
            handleBg.setColor(mDark ? 0x38FFFFFF : 0x26000000);
            handle.setBackground(handleBg);
            LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(38), dp(4));
            handleLp.gravity = Gravity.CENTER_HORIZONTAL;
            handleLp.bottomMargin = dp(12);
            headerWrap.addView(handle, handleLp);
        }

        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        if (embedded) {
            FrameLayout backBtn = new FrameLayout(activity);
            GradientDrawable backBg = new GradientDrawable();
            backBg.setShape(GradientDrawable.OVAL);
            backBg.setColor(mChipIdle);
            backBtn.setBackground(
                    new RippleDrawable(ColorStateList.valueOf(mRipple), backBg, null));
            backBtn.setContentDescription("Back");
            backBtn.setOnClickListener(
                    v -> {
                        BoneHaptics.tick(v);
                        if (mEmbeddedOnBack != null) mEmbeddedOnBack.run();
                    });
            backBtn.addView(
                    new BackIconView(activity, mInk),
                    new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(36), dp(36));
            bLp.setMarginEnd(dp(12));
            titleRow.addView(backBtn, bLp);
        }

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(activity);
        title.setText(mIncognito ? "Private Downloads" : "Downloads");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, embedded ? 19f : 22f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        title.setTextColor(mInk);
        titleCol.addView(title);

        mSubtitle = new TextView(activity);
        mSubtitle.setText("Resumable downloads");
        mSubtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mSubtitle.setTextColor(mSubInk);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-2, -2);
        subLp.topMargin = dp(1);
        titleCol.addView(mSubtitle, subLp);

        titleRow.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        if (!embedded) {
            FrameLayout closeBtn = new FrameLayout(activity);
            GradientDrawable closeBg = new GradientDrawable();
            closeBg.setShape(GradientDrawable.OVAL);
            closeBg.setColor(mChipIdle);
            closeBtn.setBackground(
                    new RippleDrawable(ColorStateList.valueOf(mRipple), closeBg, null));
            closeBtn.setContentDescription("Close Downloads");
            closeBtn.setOnClickListener(v -> dismissAnimated());
            CloseIconView closeIcon = new CloseIconView(activity, mInk);
            FrameLayout.LayoutParams ciLp =
                    new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER);
            closeBtn.addView(closeIcon, ciLp);
            titleRow.addView(closeBtn, new LinearLayout.LayoutParams(dp(34), dp(34)));
        }

        headerWrap.addView(titleRow, new LinearLayout.LayoutParams(-1, -2));

        // Filter pills row.
        mFilterRow = new LinearLayout(activity);
        mFilterRow.setOrientation(LinearLayout.HORIZONTAL);
        mFilterRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams filterLp = new LinearLayout.LayoutParams(-1, -2);
        filterLp.topMargin = dp(12);
        headerWrap.addView(mFilterRow, filterLp);

        mSheet.addView(headerWrap, new LinearLayout.LayoutParams(-1, -2));

        // Scrollable downloads list.
        mScroll = new ScrollView(activity);
        mScroll.setFillViewport(true);
        mScroll.setVerticalScrollBarEnabled(false);

        mContent = new LinearLayout(activity);
        mContent.setOrientation(LinearLayout.VERTICAL);
        mContent.setPadding(embedded ? 0 : dp(16), dp(4), embedded ? 0 : dp(16), dp(28));
        mScroll.addView(mContent, new FrameLayout.LayoutParams(-1, -2));

        mSheet.addView(mScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        if (!embedded && root != null && mDialog != null) {
            FrameLayout.LayoutParams sheetLp =
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT);
            sheetLp.topMargin = dp(44);
            root.addView(mSheet, sheetLp);

            ViewCompat.setOnApplyWindowInsetsListener(
                    root,
                    (v, insets) -> {
                        int top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top;
                        int bottom =
                                insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
                        FrameLayout.LayoutParams lp =
                                (FrameLayout.LayoutParams) mSheet.getLayoutParams();
                        int wantTop = top + dp(12);
                        if (lp.topMargin != wantTop) {
                            lp.topMargin = wantTop;
                            mSheet.setLayoutParams(lp);
                        }
                        mBottomInsetPx = bottom;
                        mContent.setPadding(dp(16), dp(4), dp(16), dp(28) + bottom);
                        return insets;
                    });

            mDialog.setContentView(root);
            mDialog.setCancelable(true);
            mDialog.setOnCancelListener(d -> dismissAnimated());
            mDialog.setOnDismissListener(d -> cleanup());
        }

        rebuildFilterChips(0);
        renderLoadingState();
    }

    private void present() {
        if (mDialog == null || mScrim == null) return;
        connectProvider();
        mDialog.show();
        mSheet.post(
                () -> {
                    float h = Math.max(mSheet.getHeight(), dp(520));
                    mSheet.setTranslationY(h * 0.25f);
                    mSheet.setAlpha(0f);
                    mScrim.animate().alpha(1f).setDuration(200).start();
                    mSheet.animate()
                            .translationY(0f)
                            .alpha(1f)
                            .setDuration(240)
                            .setInterpolator(new PathInterpolator(0.2f, 0.9f, 0.2f, 1f))
                            .start();
                });
    }

    private void connectProvider() {
        try {
            mProvider = OfflineContentAggregatorFactory.get();
            mProvider.addObserver(mObserver);
            mProvider.getAllItems(
                    items -> {
                        if (mDismissing
                                || (!mEmbedded && (mDialog == null || !mDialog.isShowing()))) {
                            return;
                        }
                        mItems.clear();
                        if (items != null) {
                            for (OfflineItem item : items) {
                                if (acceptItem(item)) {
                                    mItems.put(keyFor(item), item);
                                }
                            }
                        }
                        renderList();
                    });
        } catch (Throwable ignored) {
            renderList();
        }
    }

    private void cleanup() {
        mHandler.removeCallbacks(mRenderRunnable);
        if (mActiveMenu != null) {
            mActiveMenu.dismiss();
            mActiveMenu = null;
        }
        if (mProvider != null) {
            try {
                mProvider.removeObserver(mObserver);
            } catch (Throwable ignored) {
            }
            mProvider = null;
        }
        if (sCurrent == this) sCurrent = null;
    }

    private void dismissAnimated() {
        if (mEmbedded) {
            if (mEmbeddedOnBack != null) mEmbeddedOnBack.run();
            return;
        }
        if (mDismissing) return;
        mDismissing = true;
        float h = Math.max(mSheet.getHeight(), dp(480));
        if (mScrim != null) mScrim.animate().alpha(0f).setDuration(170).start();
        mSheet.animate()
                .translationY(h * 0.28f)
                .alpha(0f)
                .setDuration(190)
                .setInterpolator(new DecelerateInterpolator())
                .setListener(
                        new AnimatorListenerAdapter() {
                            @Override
                            public void onAnimationEnd(Animator animation) {
                                dismissImmediate();
                            }
                        })
                .start();
    }

    private void dismissImmediate() {
        mDismissing = true;
        cleanup();
        if (mDialog != null && mDialog.isShowing()) {
            try {
                mDialog.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    private void installDragToDismiss(View dragArea) {
        float slop = ViewConfiguration.get(mActivity).getScaledTouchSlop();
        dragArea.setOnTouchListener(
                new View.OnTouchListener() {
                    private float mDownY;
                    private boolean mDragging;
                    private @Nullable VelocityTracker mVt;

                    @Override
                    public boolean onTouch(View v, MotionEvent e) {
                        switch (e.getActionMasked()) {
                            case MotionEvent.ACTION_DOWN -> {
                                mDownY = e.getRawY();
                                mDragging = false;
                                if (mVt != null) mVt.recycle();
                                mVt = VelocityTracker.obtain();
                                mVt.addMovement(e);
                                return true;
                            }
                            case MotionEvent.ACTION_MOVE -> {
                                if (mVt != null) mVt.addMovement(e);
                                float dy = e.getRawY() - mDownY;
                                if (!mDragging && dy > slop) mDragging = true;
                                if (mDragging) {
                                    float clamped = Math.max(0f, dy);
                                    mSheet.setTranslationY(clamped);
                                    float frac = Math.min(1f, clamped / Math.max(1f, mSheet.getHeight() * 0.6f));
                                    if (mScrim != null) mScrim.setAlpha(1f - frac * 0.8f);
                                }
                                return true;
                            }
                            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                float vy = 0f;
                                if (mVt != null) {
                                    mVt.addMovement(e);
                                    mVt.computeCurrentVelocity(1000);
                                    vy = mVt.getYVelocity();
                                    mVt.recycle();
                                    mVt = null;
                                }
                                if (mDragging) {
                                    float dy = mSheet.getTranslationY();
                                    if (dy > dp(110) || vy > 900f) {
                                        dismissAnimated();
                                    } else {
                                        mSheet.animate()
                                                .translationY(0f)
                                                .setDuration(180)
                                                .setInterpolator(new DecelerateInterpolator())
                                                .start();
                                        if (mScrim != null) {
                                            mScrim.animate().alpha(1f).setDuration(180).start();
                                        }
                                    }
                                    mDragging = false;
                                    return true;
                                }
                            }
                        }
                        return false;
                    }
                });
    }

    private boolean acceptItem(@Nullable OfflineItem item) {
        if (item == null || item.id == null) return false;
        if (item.isTransient || item.isSuggested || item.externallyRemoved) return false;
        // Show regular items in normal mode; show incognito + regular in Private mode.
        if (item.isOffTheRecord && !mIncognito) return false;
        // Keep genuine downloads (skip offline page suggestions/bookmarks without files).
        String ns = item.id.namespace != null ? item.id.namespace : "";
        boolean isDownloadNs = ns.startsWith("LEGACY_DOWNLOAD") || ns.contains("DOWNLOAD");
        return isDownloadNs || !TextUtils.isEmpty(item.filePath);
    }

    private static String keyFor(OfflineItem item) {
        return keyFor(item.id);
    }

    private static String keyFor(@Nullable ContentId id) {
        if (id == null) return "";
        return (id.namespace != null ? id.namespace : "") + ":" + (id.id != null ? id.id : "");
    }

    private void scheduleRender(boolean immediate) {
        if (mDismissing) return;
        long elapsed = SystemClock.uptimeMillis() - mLastRenderMs;
        if (immediate || elapsed >= RENDER_COALESCE_MS) {
            mHandler.removeCallbacks(mRenderRunnable);
            mRenderPending = false;
            mLastRenderMs = SystemClock.uptimeMillis();
            renderList();
        } else if (!mRenderPending) {
            mRenderPending = true;
            mHandler.postDelayed(mRenderRunnable, RENDER_COALESCE_MS - elapsed);
        }
    }

    private void rebuildFilterChips(int activeCount) {
        mFilterRow.removeAllViews();
        String activeLabel = activeCount > 0 ? ("Active · " + activeCount) : "Active";
        addFilterChip("All", FILTER_ALL);
        addFilterChip(activeLabel, FILTER_ACTIVE);
        addFilterChip("Completed", FILTER_COMPLETED);
    }

    private void addFilterChip(String label, int filter) {
        boolean selected = mFilter == filter;
        TextView chip = new TextView(mActivity);
        chip.setText(label);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        chip.setTypeface(
                Typeface.create(
                        selected ? "sans-serif-medium" : "sans-serif",
                        selected ? Typeface.BOLD : Typeface.NORMAL));
        boolean glassAccent = !mIncognito && BoneAccent.isGlass(mActivity);
        int selectedBg =
                glassAccent
                        ? (mDark ? 0xFFF2F2F7 : 0xFF181820)
                        : BoneAccent.buttonFill(mActivity, mDark, mIncognito);
        int selectedFg =
                glassAccent
                        ? (mDark ? 0xFF14141A : 0xFFFFFFFF)
                        : BoneAccent.iconOnButton(mActivity, mDark, mIncognito);
        chip.setTextColor(selected ? selectedFg : mInk);
        chip.setPadding(dp(14), dp(7), dp(14), dp(7));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(100f * mDp);
        bg.setColor(selected ? selectedBg : mChipIdle);
        chip.setBackground(new RippleDrawable(ColorStateList.valueOf(mRipple), bg, null));
        chip.setOnClickListener(
                v -> {
                    if (mFilter == filter) return;
                    mFilter = filter;
                    BoneHaptics.tick(v);
                    renderList();
                });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = dp(8);
        mFilterRow.addView(chip, lp);
    }

    private void renderLoadingState() {
        mContent.removeAllViews();
        TextView tv = new TextView(mActivity);
        tv.setText("Loading downloads…");
        tv.setTextColor(mSubInk);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dp(48), 0, dp(48));
        mContent.addView(tv, new LinearLayout.LayoutParams(-1, -2));
    }

    private void renderList() {
        if (mDismissing) return;
        List<OfflineItem> active = new ArrayList<>();
        List<OfflineItem> completed = new ArrayList<>();
        long totalCompletedBytes = 0L;

        for (OfflineItem item : mItems.values()) {
            if (item.state == OfflineItemState.COMPLETE) {
                completed.add(item);
                if (item.totalSizeBytes > 0) totalCompletedBytes += item.totalSizeBytes;
            } else {
                active.add(item);
            }
        }

        Collections.sort(active, (a, b) -> Long.compare(b.creationTimeMs, a.creationTimeMs));
        Collections.sort(
                completed,
                (a, b) ->
                        Long.compare(
                                b.completionTimeMs > 0 ? b.completionTimeMs : b.creationTimeMs,
                                a.completionTimeMs > 0 ? a.completionTimeMs : a.creationTimeMs));

        rebuildFilterChips(active.size());

        // Update header subtitle with live summary.
        if (active.isEmpty() && completed.isEmpty()) {
            mSubtitle.setText("Interrupted downloads resume automatically");
        } else {
            StringBuilder sb = new StringBuilder();
            if (!active.isEmpty()) {
                sb.append(active.size()).append(" active");
            }
            if (!completed.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(completed.size())
                        .append(completed.size() == 1 ? " file" : " files");
                if (totalCompletedBytes > 0) {
                    sb.append(" (")
                            .append(Formatter.formatShortFileSize(mActivity, totalCompletedBytes))
                            .append(")");
                }
            }
            mSubtitle.setText(sb.toString());
        }

        mContent.removeAllViews();

        boolean showActive = (mFilter == FILTER_ALL || mFilter == FILTER_ACTIVE) && !active.isEmpty();
        boolean showCompleted =
                (mFilter == FILTER_ALL || mFilter == FILTER_COMPLETED) && !completed.isEmpty();

        if (!showActive && !showCompleted) {
            mContent.addView(buildEmptyState(), new LinearLayout.LayoutParams(-1, -2));
            return;
        }

        if (showActive) {
            addSectionHeader(active.size() == 1 ? "ACTIVE DOWNLOAD" : "ACTIVE DOWNLOADS");
            for (OfflineItem item : active) {
                LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
                cardLp.bottomMargin = dp(10);
                mContent.addView(buildActiveCard(item), cardLp);
            }
        }

        if (showCompleted) {
            Map<String, List<OfflineItem>> groups = groupByDate(completed);
            for (Map.Entry<String, List<OfflineItem>> entry : groups.entrySet()) {
                addSectionHeader(entry.getKey());
                LinearLayout card = buildCompletedGroupCard(entry.getValue());
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.bottomMargin = dp(12);
                mContent.addView(card, lp);
            }
        }
    }

    private void addSectionHeader(String label) {
        TextView tv = new TextView(mActivity);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setLetterSpacing(0.08f);
        tv.setTextColor(mSubInk);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.leftMargin = dp(6);
        lp.topMargin = dp(8);
        lp.bottomMargin = dp(8);
        mContent.addView(tv, lp);
    }

    private View buildActiveCard(OfflineItem item) {
        LinearLayout card = new LinearLayout(mActivity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setBackground(makeCardBackground(18f));

        // Top row: file badge + title/status.
        LinearLayout top = new LinearLayout(mActivity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        top.addView(
                makeFileBadge(item, true),
                new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout info = new LinearLayout(mActivity);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(0, -2, 1f);
        infoLp.leftMargin = dp(12);

        TextView name = new TextView(mActivity);
        name.setText(displayName(item));
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        name.setTextColor(mInk);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        info.addView(name);

        TextView status = new TextView(mActivity);
        status.setText(activeStatusLine(item));
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        status.setTextColor(statusColor(item));
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
        stLp.topMargin = dp(3);
        info.addView(status, stLp);

        top.addView(info, infoLp);
        card.addView(top, new LinearLayout.LayoutParams(-1, -2));

        // Progress bar.
        if (item.state != OfflineItemState.CANCELLED) {
            DownloadProgressBar bar = new DownloadProgressBar(mActivity);
            float frac = progressFraction(item);
            boolean activeFlow = item.state == OfflineItemState.IN_PROGRESS;
            int barAccent =
                    (item.state == OfflineItemState.FAILED || item.state == OfflineItemState.INTERRUPTED)
                            ? 0xFFE56B6F
                            : BoneAccent.highlight(mActivity, mDark, mIncognito);
            bar.configure(
                    frac,
                    activeFlow && frac < 0f,
                    mDark ? 0x1EFFFFFF : 0x14000000,
                    barAccent);
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(-1, dp(6));
            barLp.topMargin = dp(12);
            card.addView(bar, barLp);
        }

        // Action row: Pause / Resume / Retry + Cancel / Remove.
        LinearLayout actions = new LinearLayout(mActivity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(12);

        if (item.state == OfflineItemState.IN_PROGRESS) {
            actions.addView(
                    makeActionPill(
                            "Pause",
                            false,
                            false,
                            () -> {
                                if (mProvider != null && item.id != null) {
                                    mProvider.pauseDownload(item.id);
                                }
                            }),
                    new LinearLayout.LayoutParams(0, dp(38), 1f));
            addSpacer(actions, dp(8));
            actions.addView(
                    makeActionPill(
                            "Cancel",
                            false,
                            true,
                            () -> {
                                if (mProvider != null && item.id != null) {
                                    mProvider.cancelDownload(item.id);
                                }
                            }),
                    new LinearLayout.LayoutParams(-2, dp(38)));
        } else if (item.state == OfflineItemState.PAUSED
                || item.state == OfflineItemState.PENDING
                || (item.state == OfflineItemState.INTERRUPTED && item.isResumable)) {
            actions.addView(
                    makeActionPill(
                            "Resume",
                            true,
                            false,
                            () -> resumeOrRetry(item)),
                    new LinearLayout.LayoutParams(0, dp(38), 1f));
            addSpacer(actions, dp(8));
            actions.addView(
                    makeActionPill(
                            "Cancel",
                            false,
                            true,
                            () -> {
                                if (mProvider != null && item.id != null) {
                                    mProvider.cancelDownload(item.id);
                                }
                            }),
                    new LinearLayout.LayoutParams(-2, dp(38)));
        } else {
            // FAILED, CANCELLED, or non-resumable INTERRUPTED: offer Retry + Remove.
            actions.addView(
                    makeActionPill(
                            "Retry Download",
                            true,
                            false,
                            () -> resumeOrRetry(item)),
                    new LinearLayout.LayoutParams(0, dp(38), 1f));
            addSpacer(actions, dp(8));
            actions.addView(
                    makeActionPill(
                            "Remove",
                            false,
                            true,
                            () -> {
                                if (mProvider != null && item.id != null) {
                                    mProvider.removeItem(item.id);
                                }
                            }),
                    new LinearLayout.LayoutParams(-2, dp(38)));
        }

        card.addView(actions, actLp);
        return card;
    }

    private void resumeOrRetry(OfflineItem item) {
        if (mProvider != null && item.id != null && item.isResumable) {
            mProvider.resumeDownload(item.id);
            showNotice("Resuming " + displayName(item));
            return;
        }
        String url = downloadUrl(item);
        if (!TextUtils.isEmpty(url)) {
            redownloadUrl(url, displayName(item));
            if (mProvider != null
                    && item.id != null
                    && (item.state == OfflineItemState.FAILED
                            || item.state == OfflineItemState.CANCELLED)) {
                mProvider.removeItem(item.id);
            }
        } else {
            showNotice("Cannot resume — source URL unavailable");
        }
    }

    private void showNotice(String message) {
        if (mActivity.areTabModelsInitialized()) {
            BoneBrowser.showSnackbarFrom(mActivity.getTabModelSelector(), message, null, null);
        }
    }

    private void redownloadUrl(String url, String label) {
        if (!mActivity.areTabModelsInitialized()) return;
        Tab tab = mActivity.getTabModelSelector().getCurrentTab();
        if (tab != null && !tab.isDestroyed()) {
            tab.loadUrl(new LoadUrlParams(url));
        } else {
            mActivity
                    .getTabCreator(mIncognito)
                    .createNewTab(new LoadUrlParams(url), TabLaunchType.FROM_CHROME_UI, null);
        }
        showNotice("Restarting " + label);
    }

    private LinearLayout buildCompletedGroupCard(List<OfflineItem> items) {
        LinearLayout card = new LinearLayout(mActivity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeCardBackground(18f));
        card.setClipToOutline(true);

        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                View div = new View(mActivity);
                div.setBackgroundColor(mHairline);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1) / 2));
                dlp.leftMargin = dp(68);
                dlp.rightMargin = dp(16);
                card.addView(div, dlp);
            }
            card.addView(buildCompletedRow(items.get(i)), new LinearLayout.LayoutParams(-1, -2));
        }
        return card;
    }

    private View buildCompletedRow(OfflineItem item) {
        LinearLayout row = new LinearLayout(mActivity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(12), dp(8), dp(12));
        row.setBackground(
                new RippleDrawable(
                        ColorStateList.valueOf(mRipple),
                        new ColorDrawable(Color.TRANSPARENT),
                        new ColorDrawable(Color.WHITE)));
        row.setOnClickListener(
                v -> {
                    BoneHaptics.tick(v);
                    openItem(item);
                });
        row.setOnLongClickListener(
                v -> {
                    BoneHaptics.tick(v);
                    showItemMenu(v, item);
                    return true;
                });

        row.addView(makeFileBadge(item, false), new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout info = new LinearLayout(mActivity);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(0, -2, 1f);
        infoLp.leftMargin = dp(12);
        infoLp.rightMargin = dp(4);

        TextView name = new TextView(mActivity);
        name.setText(displayName(item));
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        name.setTextColor(mInk);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        info.addView(name);

        TextView meta = new TextView(mActivity);
        meta.setText(completedMetaLine(item));
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        meta.setTextColor(mSubInk);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
        mLp.topMargin = dp(2);
        info.addView(meta, mLp);

        row.addView(info, infoLp);

        // Trailing more button -> BoneMenu.
        FrameLayout moreBtn = new FrameLayout(mActivity);
        moreBtn.setBackground(
                new RippleDrawable(ColorStateList.valueOf(mRipple), null, null));
        moreBtn.setContentDescription("More options");
        moreBtn.setOnClickListener(
                v -> {
                    BoneHaptics.tick(v);
                    showItemMenu(v, item);
                });
        MoreDotsView dots = new MoreDotsView(mActivity, mSubInk);
        moreBtn.addView(dots, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        row.addView(moreBtn, new LinearLayout.LayoutParams(dp(38), dp(38)));

        return row;
    }

    private void openItem(OfflineItem item) {
        if (mProvider == null || item.id == null) return;
        OpenParams params = new OpenParams(LaunchLocation.DOWNLOAD_HOME);
        params.openInIncognito = mIncognito;
        mProvider.openItem(params, item.id);
    }

    private void showItemMenu(View anchor, OfflineItem item) {
        if (mActiveMenu != null) {
            mActiveMenu.dismiss();
            mActiveMenu = null;
        }
        String url = downloadUrl(item);
        BoneMenu.Builder menu = new BoneMenu.Builder(mActivity).forceDark(mDark);
        menu.header(displayName(item), null);
        menu.add("Open", BoneMenu.ICON_DOWNLOADS, () -> openItem(item));
        menu.add("Share", BoneMenu.ICON_SHARE, () -> shareItem(item));
        if (!TextUtils.isEmpty(url)) {
            menu.add(
                    "Copy download link",
                    BoneMenu.ICON_COPY,
                    () -> {
                        ClipboardManager cm =
                                (ClipboardManager)
                                        mActivity.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("Download URL", url));
                            showNotice("Download link copied");
                        }
                    });
            menu.add(
                    "Download again",
                    BoneMenu.ICON_RELOAD,
                    () -> redownloadUrl(url, displayName(item)));
        }
        menu.addDestructive(
                "Delete",
                BoneMenu.ICON_CLOSE,
                true,
                () -> {
                    if (mProvider != null && item.id != null) {
                        mProvider.removeItem(item.id);
                    }
                });
        mActiveMenu = menu.show(anchor);
    }

    private void shareItem(OfflineItem item) {
        if (mProvider == null || item.id == null) return;
        mProvider.getShareInfoForItem(
                item.id,
                (id, shareInfo) -> {
                    Uri uri = shareInfo != null ? shareInfo.uri : null;
                    if (uri == null) {
                        String url = downloadUrl(item);
                        if (!TextUtils.isEmpty(url)) {
                            Intent textIntent = new Intent(Intent.ACTION_SEND);
                            textIntent.setType("text/plain");
                            textIntent.putExtra(Intent.EXTRA_TEXT, url);
                            mActivity.startActivity(Intent.createChooser(textIntent, "Share"));
                        }
                        return;
                    }
                    Intent intent = new Intent(Intent.ACTION_SEND);
                    intent.setType(
                            !TextUtils.isEmpty(item.mimeType) ? item.mimeType : "*/*");
                    intent.putExtra(Intent.EXTRA_STREAM, uri);
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    mActivity.startActivity(Intent.createChooser(intent, displayName(item)));
                });
    }

    private View buildEmptyState() {
        LinearLayout box = new LinearLayout(mActivity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(28), dp(64), dp(28), dp(48));

        FrameLayout badge = new FrameLayout(mActivity);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(mDark ? 0x16FFFFFF : 0x0C000000);
        badge.setBackground(circle);
        badge.addView(
                new EmptyDownloadIcon(
                        mActivity, BoneAccent.highlight(mActivity, mDark, mIncognito)),
                new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER));
        box.addView(badge, new LinearLayout.LayoutParams(dp(64), dp(64)));

        TextView headline = new TextView(mActivity);
        String title =
                switch (mFilter) {
                    case FILTER_ACTIVE -> "No active downloads";
                    case FILTER_COMPLETED -> "No completed files yet";
                    default -> "No downloads yet";
                };
        headline.setText(title);
        headline.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        headline.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        headline.setTextColor(mInk);
        headline.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(-2, -2);
        hLp.topMargin = dp(18);
        box.addView(headline, hLp);

        TextView body = new TextView(mActivity);
        body.setText(
                "Files you download appear here. Paused or interrupted downloads resume right where they left off.");
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        body.setTextColor(mSubInk);
        body.setGravity(Gravity.CENTER);
        body.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-1, -2);
        bLp.topMargin = dp(8);
        box.addView(body, bLp);

        return box;
    }

    private View makeActionPill(
            String label, boolean primary, boolean destructive, Runnable onClick) {
        TextView btn = new TextView(mActivity);
        btn.setText(label);
        btn.setGravity(Gravity.CENTER);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        btn.setPadding(dp(16), 0, dp(16), 0);

        int bgColor;
        int fgColor;
        if (primary) {
            if (!mIncognito && BoneAccent.isGlass(mActivity)) {
                bgColor = mDark ? 0xFFF2F2F7 : 0xFF181820;
                fgColor = mDark ? 0xFF14141A : 0xFFFFFFFF;
            } else {
                bgColor = BoneAccent.buttonFill(mActivity, mDark, mIncognito);
                fgColor = BoneAccent.iconOnButton(mActivity, mDark, mIncognito);
            }
        } else if (destructive) {
            bgColor = mDark ? 0x1EE56B6F : 0x16D93B43;
            fgColor = mDark ? 0xFFFF8A8E : 0xFFC62828;
        } else {
            bgColor = mChipIdle;
            fgColor = mInk;
        }

        btn.setTextColor(fgColor);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(100f * mDp);
        bg.setColor(bgColor);
        btn.setBackground(new RippleDrawable(ColorStateList.valueOf(mRipple), bg, null));
        btn.setOnClickListener(
                v -> {
                    BoneHaptics.tick(v);
                    onClick.run();
                });
        return btn;
    }

    private View makeFileBadge(OfflineItem item, boolean accentTint) {
        String tag = fileTag(item);
        int bgColor;
        int fgColor;
        if (accentTint) {
            int acc = BoneAccent.highlight(mActivity, mDark, mIncognito);
            bgColor = (acc & 0x00FFFFFF) | (mDark ? 0x26000000 : 0x1C000000);
            fgColor = acc;
        } else {
            bgColor = mChipIdle;
            fgColor = mInk;
        }
        TextView tv = new TextView(mActivity);
        tv.setText(tag);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, tag.length() >= 4 ? 9.5f : 11f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setTextColor(fgColor);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(12f * mDp);
        bg.setColor(bgColor);
        tv.setBackground(bg);
        return tv;
    }

    private GradientDrawable makeCardBackground(float radiusDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(radiusDp * mDp);
        bg.setColor(mCardColor);
        bg.setStroke(Math.max(1, dp(1)), mHairline);
        return bg;
    }

    private String activeStatusLine(OfflineItem item) {
        String bytes = bytesLabel(item);
        return switch (item.state) {
            case OfflineItemState.IN_PROGRESS -> {
                int pct = progressPercent(item);
                StringBuilder sb = new StringBuilder();
                sb.append(bytes);
                if (pct >= 0) sb.append(" · ").append(pct).append("%");
                if (item.timeRemainingMs > 0 && item.timeRemainingMs < 86_400_000L) {
                    sb.append(" · ").append(formatRemaining(item.timeRemainingMs));
                }
                yield sb.toString();
            }
            case OfflineItemState.PAUSED ->
                    bytes.isEmpty() ? "Paused" : (bytes + " · Paused");
            case OfflineItemState.PENDING ->
                    bytes.isEmpty()
                            ? "Waiting for network to auto-resume"
                            : (bytes + " · Waiting for network");
            case OfflineItemState.INTERRUPTED ->
                    bytes.isEmpty()
                            ? "Interrupted · Tap Resume"
                            : (bytes + " · Interrupted");
            case OfflineItemState.FAILED ->
                    bytes.isEmpty() ? "Download failed · Tap Retry" : (bytes + " · Failed");
            case OfflineItemState.CANCELLED -> "Cancelled";
            default -> bytes;
        };
    }

    private int statusColor(OfflineItem item) {
        return switch (item.state) {
            case OfflineItemState.IN_PROGRESS ->
                    BoneAccent.highlight(mActivity, mDark, mIncognito);
            case OfflineItemState.FAILED, OfflineItemState.INTERRUPTED ->
                    mDark ? 0xFFFF8A8E : 0xFFC62828;
            default -> mSubInk;
        };
    }

    private String completedMetaLine(OfflineItem item) {
        StringBuilder sb = new StringBuilder();
        if (item.totalSizeBytes > 0) {
            sb.append(Formatter.formatShortFileSize(mActivity, item.totalSizeBytes));
        }
        String host = hostOf(item);
        if (!host.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(host);
        }
        long ts = item.completionTimeMs > 0 ? item.completionTimeMs : item.creationTimeMs;
        if (ts > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(DateFormat.getTimeFormat(mActivity).format(ts));
        }
        return sb.toString();
    }

    private String bytesLabel(OfflineItem item) {
        long rec = Math.max(0L, item.receivedBytes);
        long tot = item.totalSizeBytes;
        if (tot > 0) {
            return Formatter.formatShortFileSize(mActivity, rec)
                    + " / "
                    + Formatter.formatShortFileSize(mActivity, tot);
        }
        return rec > 0 ? Formatter.formatShortFileSize(mActivity, rec) : "";
    }

    private static float progressFraction(OfflineItem item) {
        if (item.progress != null && !item.progress.isIndeterminate() && item.progress.max != null) {
            long max = item.progress.max;
            if (max > 0) {
                return Math.max(0f, Math.min(1f, item.progress.value / (float) max));
            }
        }
        if (item.totalSizeBytes > 0 && item.receivedBytes >= 0) {
            return Math.max(0f, Math.min(1f, item.receivedBytes / (float) item.totalSizeBytes));
        }
        return -1f;
    }

    private static int progressPercent(OfflineItem item) {
        float frac = progressFraction(item);
        return frac < 0f ? -1 : Math.round(frac * 100f);
    }

    private static String formatRemaining(long ms) {
        long sec = Math.max(1L, ms / 1000L);
        if (sec < 60L) return sec + "s left";
        long min = sec / 60L;
        if (min < 60L) return min + "m left";
        return (min / 60L) + "h " + (min % 60L) + "m left";
    }

    private static String displayName(OfflineItem item) {
        if (!TextUtils.isEmpty(item.title)) return item.title;
        if (!TextUtils.isEmpty(item.filePath)) {
            int slash = item.filePath.lastIndexOf('/');
            if (slash >= 0 && slash + 1 < item.filePath.length()) {
                return item.filePath.substring(slash + 1);
            }
        }
        String host = hostOf(item);
        return host.isEmpty() ? "Download" : host;
    }

    private static String downloadUrl(OfflineItem item) {
        if (item.originalUrl != null && item.originalUrl.isValid()) {
            return item.originalUrl.getSpec();
        }
        if (item.url != null && item.url.isValid()) {
            return item.url.getSpec();
        }
        return "";
    }

    private static String hostOf(OfflineItem item) {
        GURL u = item.originalUrl != null && item.originalUrl.isValid() ? item.originalUrl : item.url;
        if (u == null || !u.isValid()) return "";
        String host = u.getHost();
        if (host == null) return "";
        return host.startsWith("www.") ? host.substring(4) : host;
    }

    private static String fileTag(OfflineItem item) {
        String name = displayName(item);
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot + 1 < name.length() && name.length() - dot <= 5) {
            return name.substring(dot + 1).toUpperCase(Locale.ROOT);
        }
        return switch (item.filter) {
            case OfflineItemFilter.VIDEO -> "VID";
            case OfflineItemFilter.AUDIO -> "AUD";
            case OfflineItemFilter.IMAGE -> "IMG";
            case OfflineItemFilter.DOCUMENT -> "DOC";
            case OfflineItemFilter.PAGE -> "WEB";
            default -> "FILE";
        };
    }

    private static Map<String, List<OfflineItem>> groupByDate(List<OfflineItem> items) {
        Map<String, List<OfflineItem>> map = new LinkedHashMap<>();
        Calendar now = Calendar.getInstance();
        int todayY = now.get(Calendar.YEAR);
        int todayD = now.get(Calendar.DAY_OF_YEAR);
        now.add(Calendar.DAY_OF_YEAR, -1);
        int yestY = now.get(Calendar.YEAR);
        int yestD = now.get(Calendar.DAY_OF_YEAR);

        Calendar cal = Calendar.getInstance();
        for (OfflineItem item : items) {
            long ts = item.completionTimeMs > 0 ? item.completionTimeMs : item.creationTimeMs;
            String bucket = "EARLIER";
            if (ts > 0) {
                cal.setTimeInMillis(ts);
                int y = cal.get(Calendar.YEAR);
                int d = cal.get(Calendar.DAY_OF_YEAR);
                if (y == todayY && d == todayD) bucket = "TODAY";
                else if (y == yestY && d == yestD) bucket = "YESTERDAY";
            }
            List<OfflineItem> list = map.get(bucket);
            if (list == null) {
                list = new ArrayList<>();
                map.put(bucket, list);
            }
            list.add(item);
        }
        return map;
    }

    private void addSpacer(LinearLayout parent, int widthPx) {
        parent.addView(new View(mActivity), new LinearLayout.LayoutParams(widthPx, 1));
    }

    private int dp(int v) {
        return Math.round(v * mDp);
    }

    /** Clean rounded progress bar supporting determinate and smooth indeterminate motion. */
    private static final class DownloadProgressBar extends View {
        private final Paint mTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();
        private float mFraction = -1f;
        private boolean mIndeterminate;
        private float mPhase;
        private @Nullable ValueAnimator mPulse;

        DownloadProgressBar(Context context) {
            super(context);
        }

        void configure(float fraction, boolean indeterminate, int trackColor, int fillColor) {
            mFraction = fraction;
            mIndeterminate = indeterminate;
            mTrackPaint.setColor(trackColor);
            mFillPaint.setColor(fillColor);
            if (indeterminate) {
                if (mPulse == null) {
                    mPulse = ValueAnimator.ofFloat(0f, 1f);
                    mPulse.setDuration(1200);
                    mPulse.setRepeatCount(ValueAnimator.INFINITE);
                    mPulse.addUpdateListener(
                            a -> {
                                mPhase = (float) a.getAnimatedValue();
                                invalidate();
                            });
                    mPulse.start();
                }
            } else if (mPulse != null) {
                mPulse.cancel();
                mPulse = null;
            }
            invalidate();
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (mPulse != null) {
                mPulse.cancel();
                mPulse = null;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float r = h * 0.5f;
            mRect.set(0f, 0f, w, h);
            canvas.drawRoundRect(mRect, r, r, mTrackPaint);

            if (mIndeterminate) {
                float segW = w * 0.34f;
                float start = -segW + (w + segW) * mPhase;
                mRect.set(Math.max(0f, start), 0f, Math.min(w, start + segW), h);
                if (mRect.width() > 1f) {
                    canvas.drawRoundRect(mRect, r, r, mFillPaint);
                }
            } else if (mFraction > 0f) {
                float fillW = Math.max(h, w * mFraction);
                mRect.set(0f, 0f, Math.min(w, fillW), h);
                canvas.drawRoundRect(mRect, r, r, mFillPaint);
            }
        }
    }

    /** Crisp 2px-stroke close 'X' icon. */
    private static final class BackIconView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        BackIconView(Context context, int color) {
            super(context);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setStrokeWidth(1.9f * context.getResources().getDisplayMetrics().density);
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

    private static final class CloseIconView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        CloseIconView(Context context, int color) {
            super(context);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeWidth(1.8f * context.getResources().getDisplayMetrics().density);
            mPaint.setColor(color);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float pad = getWidth() * 0.24f;
            canvas.drawLine(pad, pad, getWidth() - pad, getHeight() - pad, mPaint);
            canvas.drawLine(getWidth() - pad, pad, pad, getHeight() - pad, mPaint);
        }
    }

    /** Crisp vertical 3-dots icon for completed download rows. */
    private static final class MoreDotsView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        MoreDotsView(Context context, int color) {
            super(context);
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(color);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float r = getWidth() * 0.09f;
            float gap = getHeight() * 0.26f;
            canvas.drawCircle(cx, cy - gap, r, mPaint);
            canvas.drawCircle(cx, cy, r, mPaint);
            canvas.drawCircle(cx, cy + gap, r, mPaint);
        }
    }

    /** Crisp downward arrow + tray icon for the empty state. */
    private static final class EmptyDownloadIcon extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();

        EmptyDownloadIcon(Context context, int color) {
            super(context);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setStrokeWidth(2.1f * context.getResources().getDisplayMetrics().density);
            mPaint.setColor(color);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float cx = w * 0.5f;
            // Shaft + chevron.
            canvas.drawLine(cx, h * 0.16f, cx, h * 0.64f, mPaint);
            mPath.reset();
            mPath.moveTo(w * 0.28f, h * 0.44f);
            mPath.lineTo(cx, h * 0.66f);
            mPath.lineTo(w * 0.72f, h * 0.44f);
            canvas.drawPath(mPath, mPaint);
            // Tray.
            mPath.reset();
            mPath.moveTo(w * 0.18f, h * 0.70f);
            mPath.lineTo(w * 0.18f, h * 0.84f);
            mPath.lineTo(w * 0.82f, h * 0.84f);
            mPath.lineTo(w * 0.82f, h * 0.70f);
            canvas.drawPath(mPath, mPaint);
        }
    }
}
