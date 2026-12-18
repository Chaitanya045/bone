// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab.TabFavicon;
import org.chromium.chrome.browser.tabmodel.TabModelSelector;
import org.chromium.chrome.browser.ui.favicon.FaviconHelper;
import org.chromium.url.GURL;

import java.util.List;

/**
 * Bone v3's Arc-desktop-style side-scrollable Pinned Tabs dock.
 *
 * <p>Used in two places:
 * <ul>
 *   <li><b>Switcher bottom dock ({@code compact = false})</b>: {@code PINS  <live> LIVE · <total>}
 *       header + horizontally scrollable 56x56dp glass tiles. Not pull-up-able. Tapping opens or
 *       wakes the pin; flicking up on a live tile closes &amp; resets the tab while keeping the
 *       pin intact; long-pressing offers Reset URL / Close Tab (Keep Pin) / Unpin.
 *   <li><b>Empty-Search quick strip ({@code compact = true})</b>: compact horizontally scrollable
 *       tile row directly above the search pill when Search opens with an empty query.
 * </ul>
 */
@NullMarked
final class BonePinDockView extends LinearLayout {
    private static final int SURFACE_BG = 0xCC16161C;
    private static final int SURFACE_RIM = 0x24FFFFFF;
    private static final int TILE_LIVE_BG = 0x24FFFFFF;
    private static final int TILE_LIVE_RIM = 0x36FFFFFF;
    private static final int TILE_SLEEP_BG = 0x10FFFFFF;
    private static final int TILE_SLEEP_RIM = 0x18FFFFFF;
    private static final int INK = 0xFFF5F5F8;
    private static final int MUTED = 0x99F5F5F8;

    interface Listener {
        void onPinTap(BonePinStore.Pin pin);

        void onPinCloseKeepPin(BonePinStore.Pin pin);

        void onPinResetUrl(BonePinStore.Pin pin);

        void onPinUnpin(BonePinStore.Pin pin);
    }

    private final boolean mCompact;
    private final float mDp;
    private final int mTouchSlop;
    private final Listener mListener;
    private final @Nullable TextView mHeaderTitle;
    private final @Nullable TextView mHeaderMeta;
    private final HorizontalScrollView mScroller;
    private final LinearLayout mRow;

    private @Nullable FaviconHelper mFaviconHelper;
    private @Nullable TabModelSelector mSelector;
    private @Nullable AlertDialog mMenuDialog;
    private int mRenderGeneration;

    BonePinDockView(Context context, boolean compact, Listener listener) {
        super(context);
        mCompact = compact;
        mDp = context.getResources().getDisplayMetrics().density;
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        mListener = listener;

        setOrientation(VERTICAL);
        setClickable(true);
        setClipChildren(false);
        setClipToPadding(false);

        if (!compact) {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(22));
            bg.setColor(SURFACE_BG);
            bg.setStroke(Math.max(1, dp(0.85f)), SURFACE_RIM);
            setBackground(bg);
            setPadding(dp(12), dp(9), dp(12), dp(10));

            LinearLayout header = new LinearLayout(context);
            header.setOrientation(HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(dp(2), 0, dp(2), dp(7));

            mHeaderTitle = new TextView(context);
            mHeaderTitle.setText("PINS");
            mHeaderTitle.setTextColor(MUTED);
            mHeaderTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            mHeaderTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            mHeaderTitle.setLetterSpacing(0.10f);
            header.addView(mHeaderTitle, new LinearLayout.LayoutParams(0, -2, 1f));

            mHeaderMeta = new TextView(context);
            mHeaderMeta.setTextColor(MUTED);
            mHeaderMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            mHeaderMeta.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            header.addView(mHeaderMeta, new LinearLayout.LayoutParams(-2, -2));

            addView(header, new LinearLayout.LayoutParams(-1, -2));
        } else {
            mHeaderTitle = null;
            mHeaderMeta = null;
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(18));
            bg.setColor(0xE816161D);
            bg.setStroke(Math.max(1, dp(0.85f)), 0x24FFFFFF);
            setBackground(bg);
            setElevation(8f * mDp);
            setPadding(dp(10), dp(7), dp(10), dp(6));
        }

        mScroller = new HorizontalScrollView(context);
        mScroller.setHorizontalScrollBarEnabled(false);
        mScroller.setOverScrollMode(OVER_SCROLL_ALWAYS);
        mScroller.setClipChildren(false);
        mScroller.setClipToPadding(false);

        mRow = new LinearLayout(context);
        mRow.setOrientation(HORIZONTAL);
        mRow.setGravity(Gravity.CENTER_VERTICAL);
        mRow.setClipChildren(false);
        mRow.setClipToPadding(false);
        mScroller.addView(mRow, new FrameLayout.LayoutParams(-2, -2));
        addView(mScroller, new LinearLayout.LayoutParams(-1, -2));
    }

    void bind(@Nullable TabModelSelector selector) {
        mSelector = selector;
        List<BonePinStore.Pin> pins = BonePinStore.getPins();
        if (pins.isEmpty()) {
            setVisibility(View.GONE);
            mRow.removeAllViews();
            return;
        }
        setVisibility(View.VISIBLE);
        int live = 0;
        for (BonePinStore.Pin p : pins) {
            if (p.isLive()) live++;
        }
        if (mHeaderMeta != null) {
            mHeaderMeta.setText(live + " LIVE · " + pins.size());
        }

        mRenderGeneration++;
        int gen = mRenderGeneration;
        mRow.removeAllViews();

        Profile profile = null;
        if (selector != null && selector.isTabStateInitialized()) {
            profile = selector.getModel(/* incognito= */ false).getProfile();
        }

        int tileSize = dp(mCompact ? 46 : 56);
        int gap = dp(mCompact ? 8 : 9);
        for (int i = 0; i < pins.size(); i++) {
            BonePinStore.Pin pin = pins.get(i);
            View tile = buildTile(pin, profile, tileSize, gen);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i < pins.size() - 1) lp.setMarginEnd(gap);
            mRow.addView(tile, lp);
        }
    }

    private View buildTile(
            BonePinStore.Pin pin, @Nullable Profile profile, int tileSize, int gen) {
        Context context = getContext();
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setClipChildren(false);

        FrameLayout box = new FrameLayout(context);
        boolean live = pin.isLive();
        GradientDrawable boxBg = new GradientDrawable();
        float radius = dp(mCompact ? 14 : 16);
        boxBg.setCornerRadius(radius);
        boxBg.setColor(live ? TILE_LIVE_BG : TILE_SLEEP_BG);
        boxBg.setStroke(Math.max(1, dp(0.9f)), live ? TILE_LIVE_RIM : TILE_SLEEP_RIM);
        box.setBackground(boxBg);
        box.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
                    }
                });
        box.setAlpha(live ? 1f : 0.62f);

        // Monogram badge (replaced seamlessly when real favicon bitmap arrives).
        int badgeSize = dp(mCompact ? 26 : 30);
        FrameLayout iconSlot = new FrameLayout(context);
        GradientDrawable monoBg = new GradientDrawable();
        monoBg.setCornerRadius(dp(8));
        monoBg.setColor(pin.accentColor);
        TextView mono = new TextView(context);
        mono.setText(pin.monogram());
        mono.setTextColor(Color.WHITE);
        mono.setTextSize(TypedValue.COMPLEX_UNIT_SP, mCompact ? 12.5f : 13.5f);
        mono.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        mono.setGravity(Gravity.CENTER);
        mono.setBackground(monoBg);
        iconSlot.addView(mono, new FrameLayout.LayoutParams(badgeSize, badgeSize, Gravity.CENTER));
        box.addView(iconSlot, new FrameLayout.LayoutParams(badgeSize, badgeSize, Gravity.CENTER));

        // Attempt live tab favicon first, then cached local favicon.
        Bitmap liveFav = null;
        if (live && mSelector != null && mSelector.isTabStateInitialized()) {
            Tab tab = mSelector.getTabById(pin.liveTabId);
            if (tab != null && !tab.isDestroyed()) {
                liveFav = TabFavicon.getBitmap(tab);
            }
        }
        if (liveFav != null) {
            applyFaviconBitmap(iconSlot, liveFav, badgeSize);
        } else if (profile != null) {
            loadFaviconAsync(profile, pin.url, iconSlot, badgeSize, gen);
        }

        // Vermilion live dot in top-right corner when the pin has an active tab.
        if (live) {
            View dot = new View(context);
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(BoneAccent.highlight(context, true, false));
            dotBg.setStroke(dp(1.2f), 0xEE121216);
            dot.setBackground(dotBg);
            FrameLayout.LayoutParams dotLp =
                    new FrameLayout.LayoutParams(dp(8), dp(8), Gravity.TOP | Gravity.END);
            dotLp.topMargin = dp(4);
            dotLp.rightMargin = dp(4);
            box.addView(dot, dotLp);
        }

        column.addView(box, new LinearLayout.LayoutParams(tileSize, tileSize));

        TextView label = new TextView(context);
        label.setText(pin.shortLabel());
        label.setTextColor(live ? INK : MUTED);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, mCompact ? 10f : 10.5f);
        label.setTypeface(
                Typeface.create(
                        "sans-serif-medium", live ? Typeface.BOLD : Typeface.NORMAL));
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lblLp = new LinearLayout.LayoutParams(tileSize + dp(4), -2);
        lblLp.topMargin = dp(3);
        column.addView(label, lblLp);

        attachTileGestures(column, box, pin);
        return column;
    }

    private void applyFaviconBitmap(FrameLayout iconSlot, Bitmap bmp, int sizePx) {
        iconSlot.removeAllViews();
        ImageView iv = new ImageView(getContext());
        iv.setImageDrawable(new BitmapDrawable(getResources(), bmp));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iconSlot.addView(iv, new FrameLayout.LayoutParams(sizePx, sizePx, Gravity.CENTER));
    }

    private void loadFaviconAsync(
            Profile profile, String url, FrameLayout iconSlot, int sizePx, int gen) {
        if (mFaviconHelper == null) mFaviconHelper = new FaviconHelper();
        GURL gurl = new GURL(url);
        if (!gurl.isValid()) return;
        mFaviconHelper.getLocalFaviconImageForURL(
                profile,
                gurl,
                sizePx,
                /* fallbackToHost= */ true,
                (bitmap, iconUrl) -> {
                    if (gen != mRenderGeneration || bitmap == null || !isAttachedToWindow()) return;
                    applyFaviconBitmap(iconSlot, bitmap, sizePx);
                });
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachTileGestures(View column, View box, BonePinStore.Pin pin) {
        column.setOnClickListener(v -> mListener.onPinTap(pin));
        if (!mCompact) {
            column.setOnLongClickListener(
                    v -> {
                        BoneHaptics.armed(this);
                        showPinMenu(pin);
                        return true;
                    });
        }

        // In switcher dock: allow upward flick on a live tile to close & reset while keeping pin.
        if (mCompact || !pin.isLive()) return;
        final float armPx = dp(32);
        column.setOnTouchListener(
                new OnTouchListener() {
                    private float mDownX;
                    private float mDownY;
                    private boolean mDraggingUp;
                    private boolean mArmed;

                    @Override
                    public boolean onTouch(View v, MotionEvent e) {
                        int action = e.getActionMasked();
                        if (action == MotionEvent.ACTION_DOWN) {
                            mDownX = e.getRawX();
                            mDownY = e.getRawY();
                            mDraggingUp = false;
                            mArmed = false;
                            return false;
                        }
                        if (action == MotionEvent.ACTION_MOVE) {
                            float dx = e.getRawX() - mDownX;
                            float dy = e.getRawY() - mDownY;
                            if (!mDraggingUp) {
                                if (-dy > mTouchSlop && -dy > Math.abs(dx) * 1.2f) {
                                    mDraggingUp = true;
                                    v.cancelLongPress();
                                    v.setPressed(false);
                                    if (v.getParent() != null) {
                                        v.getParent().requestDisallowInterceptTouchEvent(true);
                                    }
                                    if (getParent() != null) {
                                        getParent().requestDisallowInterceptTouchEvent(true);
                                    }
                                    mScroller.requestDisallowInterceptTouchEvent(true);
                                } else {
                                    return false;
                                }
                            }
                            float lift = Math.min(0f, dy);
                            box.setTranslationY(Math.max(-dp(44), lift * 0.65f));
                            box.setAlpha(Math.max(0.35f, 1f + lift / dp(90)));
                            boolean nowArmed = -lift >= armPx;
                            if (nowArmed != mArmed) {
                                mArmed = nowArmed;
                                if (nowArmed) BoneHaptics.armed(BonePinDockView.this);
                                else BoneHaptics.disarmed(BonePinDockView.this);
                            }
                            return true;
                        }
                        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                            if (mDraggingUp) {
                                boolean commit = action == MotionEvent.ACTION_UP && mArmed;
                                mDraggingUp = false;
                                mArmed = false;
                                box.animate()
                                        .translationY(0f)
                                        .alpha(1f)
                                        .setDuration(140)
                                        .start();
                                if (commit) {
                                    mListener.onPinCloseKeepPin(pin);
                                }
                                return true;
                            }
                        }
                        return false;
                    }
                });
    }

    private void showPinMenu(BonePinStore.Pin pin) {
        Context context = getContext();
        final String[] items =
                pin.isLive()
                        ? new String[] {
                            "Reset to Pinned URL", "Close Tab (Keep Pin)", "Unpin Site"
                        }
                        : new String[] {"Open Pinned Site", "Unpin Site"};
        if (mMenuDialog != null && mMenuDialog.isShowing()) {
            mMenuDialog.dismiss();
        }
        mMenuDialog =
                new AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(pin.shortLabel() + " · " + pin.domain)
                        .setItems(
                                items,
                                (dialog, which) -> {
                                    if (pin.isLive()) {
                                        if (which == 0) mListener.onPinResetUrl(pin);
                                        else if (which == 1) mListener.onPinCloseKeepPin(pin);
                                        else if (which == 2) mListener.onPinUnpin(pin);
                                    } else {
                                        if (which == 0) mListener.onPinTap(pin);
                                        else if (which == 1) mListener.onPinUnpin(pin);
                                    }
                                })
                        .show();
    }

    void destroy() {
        if (mMenuDialog != null) {
            if (mMenuDialog.isShowing()) mMenuDialog.dismiss();
            mMenuDialog = null;
        }
        if (mFaviconHelper != null) {
            mFaviconHelper.destroy();
            mFaviconHelper = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        destroy();
    }

    private int dp(float v) {
        return Math.round(v * mDp);
    }
}
