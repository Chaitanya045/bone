// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.chromium.base.ContextUtils;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Bone's unified floating popover menu. Replaces both raw stock {@code AlertDialog} menus in the
 * Switcher and Chromium's half-iconed {@code BasicListMenu} popups on the browsing dock.
 *
 * <p>Always opens cleanly ABOVE its anchor (never covering the bottom dock), with uniform 1.8dp
 * vector icons, concise single-line labels, theme-aware monochrome surfaces, and zero fake gloss.
 */
@NullMarked
final class BoneMenu {
    static final int ICON_NONE = 0;
    static final int ICON_COPY = 1;
    static final int ICON_SHARE = 2;
    static final int ICON_PIN = 3;
    static final int ICON_PASTE = 4;
    static final int ICON_RELOAD = 5;
    static final int ICON_BACK = 6;
    static final int ICON_FORWARD = 7;
    static final int ICON_PLUS = 8;
    static final int ICON_PRIVATE = 9;
    static final int ICON_QR = 10;
    static final int ICON_CLOSE = 11;
    static final int ICON_DUPLICATE = 12;
    static final int ICON_RESTORE = 13;
    static final int ICON_FIND = 14;
    static final int ICON_HISTORY = 15;
    static final int ICON_DOWNLOADS = 16;
    static final int ICON_SETTINGS = 17;

    static final class Item {
        final String label;
        final int icon;
        final boolean destructive;
        final boolean enabled;
        final @Nullable Runnable action;

        Item(
                String label,
                int icon,
                boolean destructive,
                boolean enabled,
                @Nullable Runnable action) {
            this.label = label;
            this.icon = icon;
            this.destructive = destructive;
            this.enabled = enabled;
            this.action = action;
        }
    }

    static final class Builder {
        private final Context mContext;
        private @Nullable String mHeader;
        private @Nullable Runnable mHeaderAction;
        private boolean mForceDark;
        private final List<Item> mItems = new ArrayList<>();

        Builder(Context context) {
            mContext = context;
        }

        Builder header(@Nullable String text, @Nullable Runnable action) {
            mHeader = text;
            mHeaderAction = action;
            return this;
        }

        Builder forceDark(boolean forceDark) {
            mForceDark = forceDark;
            return this;
        }

        Builder add(String label, int icon, Runnable action) {
            mItems.add(new Item(label, icon, false, true, action));
            return this;
        }

        Builder add(String label, int icon, boolean enabled, Runnable action) {
            mItems.add(new Item(label, icon, false, enabled, action));
            return this;
        }

        Builder addDestructive(String label, int icon, boolean enabled, Runnable action) {
            mItems.add(new Item(label, icon, true, enabled, action));
            return this;
        }

        boolean isEmpty() {
            return mItems.isEmpty();
        }

        @Nullable BoneMenu show(@Nullable View anchor) {
            if (mItems.isEmpty()) return null;
            Activity activity = ContextUtils.activityFromContext(mContext);
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
            BoneMenu menu = new BoneMenu(activity, mHeader, mHeaderAction, mItems, mForceDark, anchor);
            menu.present();
            return menu;
        }

        @Nullable BoneMenu showAboveRect(@Nullable Rect anchorRect) {
            if (mItems.isEmpty()) return null;
            Activity activity = ContextUtils.activityFromContext(mContext);
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
            BoneMenu menu =
                    new BoneMenu(activity, mHeader, mHeaderAction, mItems, mForceDark, anchorRect);
            menu.present();
            return menu;
        }
    }

    private final Activity mActivity;
    private final Dialog mDialog;
    private final LinearLayout mCard;
    private final View mScrim;
    private final float mDp;
    private boolean mDismissing;

    private BoneMenu(
            Activity activity,
            @Nullable String header,
            @Nullable Runnable headerAction,
            List<Item> items,
            boolean forceDark,
            @Nullable View anchor) {
        this(activity, header, headerAction, items, forceDark, screenRectOf(anchor));
    }

    private BoneMenu(
            Activity activity,
            @Nullable String header,
            @Nullable Runnable headerAction,
            List<Item> items,
            boolean forceDark,
            @Nullable Rect anchorRect) {
        mActivity = activity;
        mDp = activity.getResources().getDisplayMetrics().density;
        boolean night =
                forceDark
                        || (activity.getResources().getConfiguration().uiMode
                                        & Configuration.UI_MODE_NIGHT_MASK)
                                == Configuration.UI_MODE_NIGHT_YES;

        int bgColor = night ? 0xFA1B1B22 : 0xFAFFFFFF;
        int borderColor = night ? 0x22FFFFFF : 0x16000000;
        int ink = night ? 0xFFF4F4F7 : 0xFF141418;
        int muted = night ? 0x8AF4F4F7 : 0x7A141418;
        int destructiveColor = night ? 0xFFF87171 : 0xFFDC2626;
        int dividerColor = night ? 0x14FFFFFF : 0x12000000;
        int rippleColor = night ? 0x22FFFFFF : 0x16000000;

        FrameLayout root = new FrameLayout(activity);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        mScrim = new View(activity);
        mScrim.setBackgroundColor(night ? 0x42000000 : 0x28000000);
        mScrim.setAlpha(0f);
        mScrim.setOnClickListener(v -> dismissAnimated(null));
        root.addView(mScrim, new FrameLayout.LayoutParams(-1, -1));

        mCard = new LinearLayout(activity);
        mCard.setOrientation(LinearLayout.VERTICAL);
        mCard.setClickable(true);
        mCard.setPadding(0, dp(6), 0, dp(6));

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(dp(20));
        cardBg.setColor(bgColor);
        cardBg.setStroke(Math.max(1, Math.round(0.75f * mDp)), borderColor);
        mCard.setBackground(cardBg);
        mCard.setElevation(18f * mDp);
        mCard.setClipToOutline(true);
        mCard.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(20));
                    }
                });

        if (!TextUtils.isEmpty(header)) {
            TextView hdr = new TextView(activity);
            hdr.setText(header);
            hdr.setTextColor(muted);
            hdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            hdr.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            hdr.setSingleLine(true);
            hdr.setEllipsize(TextUtils.TruncateAt.END);
            hdr.setPadding(dp(16), dp(8), dp(16), dp(8));
            if (headerAction != null) {
                hdr.setBackground(makeRowRipple(rippleColor));
                hdr.setClickable(true);
                hdr.setOnClickListener(v -> dismissAnimated(headerAction));
            }
            mCard.addView(hdr, new LinearLayout.LayoutParams(-1, -2));

            View div = new View(activity);
            div.setBackgroundColor(dividerColor);
            LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f)));
            divLp.bottomMargin = dp(2);
            mCard.addView(div, divLp);
        }

        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), 0, dp(18), 0);
            row.setAlpha(item.enabled ? 1f : 0.38f);
            if (item.enabled && item.action != null) {
                row.setBackground(makeRowRipple(rippleColor));
                row.setClickable(true);
                row.setOnClickListener(
                        v -> {
                            BoneHaptics.tick(v);
                            dismissAnimated(item.action);
                        });
            }

            int rowInk = item.destructive ? destructiveColor : ink;
            if (item.icon != ICON_NONE) {
                ImageView iv = new ImageView(activity);
                MenuIcon drawable = new MenuIcon(mDp, item.icon);
                drawable.setColor(rowInk);
                iv.setImageDrawable(drawable);
                LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(19), dp(19));
                icLp.setMarginEnd(dp(13));
                row.addView(iv, icLp);
            }

            TextView tv = new TextView(activity);
            tv.setText(item.label);
            tv.setTextColor(rowInk);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));

            mCard.addView(row, new LinearLayout.LayoutParams(-1, dp(46)));
        }

        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int screenH = activity.getResources().getDisplayMetrics().heightPixels;
        int menuW = Math.min(dp(256), Math.max(dp(208), screenW - dp(32)));
        FrameLayout.LayoutParams cardLp =
                new FrameLayout.LayoutParams(menuW, ViewGroup.LayoutParams.WRAP_CONTENT);

        int margin = dp(12);
        if (anchorRect != null && anchorRect.width() > 0 && anchorRect.height() > 0) {
            int center = anchorRect.centerX();
            int left;
            if (center > screenW * 0.62f) {
                left = anchorRect.right - menuW;
            } else if (center < screenW * 0.38f) {
                left = anchorRect.left;
            } else {
                left = center - menuW / 2;
            }
            left = Math.max(margin, Math.min(screenW - menuW - margin, left));
            cardLp.leftMargin = left;
            if (anchorRect.top < screenH * 0.45f) {
                // Anchor sits in the upper half of the screen: open cleanly below it so the
                // menu never clips under the status bar.
                cardLp.gravity = Gravity.TOP | Gravity.START;
                cardLp.topMargin = Math.max(dp(48), anchorRect.bottom + dp(8));
            } else {
                cardLp.gravity = Gravity.BOTTOM | Gravity.START;
                int bottomFromScreen = Math.max(dp(24), screenH - anchorRect.top + dp(10));
                cardLp.bottomMargin =
                        Math.min(bottomFromScreen, Math.max(dp(24), screenH - dp(140)));
            }
        } else {
            cardLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            cardLp.bottomMargin = dp(112);
        }
        root.addView(mCard, cardLp);

        mDialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);
        mDialog.setContentView(root);
        mDialog.setCancelable(true);
        mDialog.setCanceledOnTouchOutside(true);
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
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            window.setAttributes(attrs);
        }
    }

    private static @Nullable Rect screenRectOf(@Nullable View anchor) {
        if (anchor == null || anchor.getWidth() <= 0 || anchor.getHeight() <= 0) return null;
        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        return new Rect(loc[0], loc[1], loc[0] + anchor.getWidth(), loc[1] + anchor.getHeight());
    }

    private void present() {
        mDialog.show();
        mCard.setAlpha(0f);
        mCard.setScaleX(0.92f);
        mCard.setScaleY(0.92f);
        mCard.setTranslationY(dp(10));
        mCard.post(
                () -> {
                    if (mDismissing) return;
                    mCard.setPivotX(mCard.getWidth() * 0.5f);
                    mCard.setPivotY(mCard.getHeight());
                    mScrim.animate().alpha(1f).setDuration(130).start();
                    mCard.animate()
                            .alpha(1f)
                            .scaleX(1f)
                            .scaleY(1f)
                            .translationY(0f)
                            .setDuration(150)
                            .setInterpolator(new DecelerateInterpolator(2f))
                            .start();
                });
    }

    void dismiss() {
        mDismissing = true;
        if (mDialog.isShowing()) mDialog.dismiss();
    }

    private void dismissAnimated(@Nullable Runnable after) {
        if (mDismissing) return;
        mDismissing = true;
        mScrim.animate().alpha(0f).setDuration(100).start();
        mCard.animate()
                .alpha(0f)
                .scaleX(0.94f)
                .scaleY(0.94f)
                .translationY(dp(8))
                .setDuration(105)
                .withEndAction(
                        () -> {
                            if (mDialog.isShowing()) mDialog.dismiss();
                            if (after != null && !mActivity.isFinishing() && !mActivity.isDestroyed()) {
                                after.run();
                            }
                        })
                .start();
    }

    private static Drawable makeRowRipple(int rippleColor) {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), null, mask);
    }

    private int dp(float v) {
        return Math.round(v * mDp);
    }

    // ---------------------------------------------------------------------------------------
    // Uniform 1.75dp vector icons for every BoneMenu row.

    private static final class MenuIcon extends Drawable {
        private final float mDp;
        private final int mType;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final RectF mRect = new RectF();
        private int mColor = Color.WHITE;

        MenuIcon(float dp, int type) {
            mDp = dp;
            mType = type;
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setStrokeWidth(1.75f * dp);
        }

        void setColor(int color) {
            mColor = color;
            invalidateSelf();
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round(19 * mDp);
        }

        @Override
        public int getIntrinsicHeight() {
            return Math.round(19 * mDp);
        }

        @Override
        public void draw(Canvas c) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            float d = mDp;
            mPaint.setColor(mColor);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(1.75f * d);
            mPath.rewind();

            switch (mType) {
                case ICON_COPY:
                    mRect.set(cx - 2.0f * d, cy - 2.0f * d, cx + 6.4f * d, cy + 6.4f * d);
                    c.drawRoundRect(mRect, 1.6f * d, 1.6f * d, mPaint);
                    mPath.moveTo(cx - 4.2f * d, cy + 2.2f * d);
                    mPath.lineTo(cx - 6.0f * d, cy + 2.2f * d);
                    mPath.lineTo(cx - 6.0f * d, cy - 6.0f * d);
                    mPath.lineTo(cx + 2.2f * d, cy - 6.0f * d);
                    mPath.lineTo(cx + 2.2f * d, cy - 4.2f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case ICON_SHARE:
                    c.drawLine(cx, cy - 6.8f * d, cx, cy + 2.0f * d, mPaint);
                    mPath.moveTo(cx - 3.4f * d, cy - 3.6f * d);
                    mPath.lineTo(cx, cy - 7.0f * d);
                    mPath.lineTo(cx + 3.4f * d, cy - 3.6f * d);
                    c.drawPath(mPath, mPaint);
                    mPath.rewind();
                    mPath.moveTo(cx - 6.0f * d, cy + 1.0f * d);
                    mPath.lineTo(cx - 6.0f * d, cy + 6.4f * d);
                    mPath.lineTo(cx + 6.0f * d, cy + 6.4f * d);
                    mPath.lineTo(cx + 6.0f * d, cy + 1.0f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case ICON_PIN:
                    c.drawLine(cx, cy + 2.2f * d, cx, cy + 7.5f * d, mPaint);
                    mPath.moveTo(cx - 3.8f * d, cy - 7.0f * d);
                    mPath.lineTo(cx + 3.8f * d, cy - 7.0f * d);
                    mPath.lineTo(cx + 2.7f * d, cy - 1.4f * d);
                    mPath.lineTo(cx + 5.2f * d, cy + 2.2f * d);
                    mPath.lineTo(cx - 5.2f * d, cy + 2.2f * d);
                    mPath.lineTo(cx - 2.7f * d, cy - 1.4f * d);
                    mPath.close();
                    c.drawPath(mPath, mPaint);
                    break;
                case ICON_PASTE:
                    mRect.set(cx - 5.6f * d, cy - 4.8f * d, cx + 5.6f * d, cy + 6.8f * d);
                    c.drawRoundRect(mRect, 1.8f * d, 1.8f * d, mPaint);
                    mRect.set(cx - 2.8f * d, cy - 7.0f * d, cx + 2.8f * d, cy - 3.6f * d);
                    c.drawRoundRect(mRect, 1.2f * d, 1.2f * d, mPaint);
                    break;
                case ICON_RELOAD: {
                    float r = 6.2f * d;
                    mRect.set(cx - r, cy - r, cx + r, cy + r);
                    c.drawArc(mRect, 15f, 315f, false, mPaint);
                    double rad = Math.toRadians(-30.0);
                    float tx = cx + (float) (r * Math.cos(rad));
                    float ty = cy + (float) (r * Math.sin(rad));
                    float b = 3.2f * d;
                    mPath.moveTo(tx, ty - b);
                    mPath.lineTo(tx, ty);
                    mPath.lineTo(tx - b, ty);
                    c.drawPath(mPath, mPaint);
                    break;
                }
                case ICON_BACK:
                    c.drawLine(cx - 6.0f * d, cy, cx + 6.0f * d, cy, mPaint);
                    mPath.moveTo(cx - 1.5f * d, cy - 4.5f * d);
                    mPath.lineTo(cx - 6.0f * d, cy);
                    mPath.lineTo(cx - 1.5f * d, cy + 4.5f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case ICON_FORWARD:
                    c.drawLine(cx - 6.0f * d, cy, cx + 6.0f * d, cy, mPaint);
                    mPath.moveTo(cx + 1.5f * d, cy - 4.5f * d);
                    mPath.lineTo(cx + 6.0f * d, cy);
                    mPath.lineTo(cx + 1.5f * d, cy + 4.5f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                case ICON_PLUS:
                    c.drawLine(cx - 6.2f * d, cy, cx + 6.2f * d, cy, mPaint);
                    c.drawLine(cx, cy - 6.2f * d, cx, cy + 6.2f * d, mPaint);
                    break;
                case ICON_PRIVATE:
                    // Minimal incognito glasses + hat silhouette.
                    c.drawLine(cx - 7.0f * d, cy - 0.5f * d, cx + 7.0f * d, cy - 0.5f * d, mPaint);
                    mPath.moveTo(cx - 4.5f * d, cy - 0.5f * d);
                    mPath.lineTo(cx - 3.0f * d, cy - 5.8f * d);
                    mPath.lineTo(cx + 3.0f * d, cy - 5.8f * d);
                    mPath.lineTo(cx + 4.5f * d, cy - 0.5f * d);
                    c.drawPath(mPath, mPaint);
                    c.drawCircle(cx - 3.4f * d, cy + 3.8f * d, 2.4f * d, mPaint);
                    c.drawCircle(cx + 3.4f * d, cy + 3.8f * d, 2.4f * d, mPaint);
                    c.drawLine(cx - 1.0f * d, cy + 3.8f * d, cx + 1.0f * d, cy + 3.8f * d, mPaint);
                    break;
                case ICON_QR: {
                    float s = 4.8f * d;
                    mRect.set(cx - 6.8f * d, cy - 6.8f * d, cx - 6.8f * d + s, cy - 6.8f * d + s);
                    c.drawRoundRect(mRect, 1.1f * d, 1.1f * d, mPaint);
                    mRect.set(cx + 6.8f * d - s, cy - 6.8f * d, cx + 6.8f * d, cy - 6.8f * d + s);
                    c.drawRoundRect(mRect, 1.1f * d, 1.1f * d, mPaint);
                    mRect.set(cx - 6.8f * d, cy + 6.8f * d - s, cx - 6.8f * d + s, cy + 6.8f * d);
                    c.drawRoundRect(mRect, 1.1f * d, 1.1f * d, mPaint);
                    c.drawLine(cx + 2.0f * d, cy + 2.0f * d, cx + 6.4f * d, cy + 2.0f * d, mPaint);
                    c.drawLine(cx + 2.0f * d, cy + 2.0f * d, cx + 2.0f * d, cy + 6.4f * d, mPaint);
                    break;
                }
                case ICON_CLOSE:
                    c.drawLine(cx - 5.2f * d, cy - 5.2f * d, cx + 5.2f * d, cy + 5.2f * d, mPaint);
                    c.drawLine(cx + 5.2f * d, cy - 5.2f * d, cx - 5.2f * d, cy + 5.2f * d, mPaint);
                    break;
                case ICON_DUPLICATE:
                    mRect.set(cx - 2.2f * d, cy - 2.2f * d, cx + 6.4f * d, cy + 6.4f * d);
                    c.drawRoundRect(mRect, 1.8f * d, 1.8f * d, mPaint);
                    mPath.moveTo(cx - 4.0f * d, cy + 2.2f * d);
                    mPath.lineTo(cx - 6.2f * d, cy + 2.2f * d);
                    mPath.lineTo(cx - 6.2f * d, cy - 6.2f * d);
                    mPath.lineTo(cx + 2.2f * d, cy - 6.2f * d);
                    mPath.lineTo(cx + 2.2f * d, cy - 4.0f * d);
                    c.drawPath(mPath, mPaint);
                    c.drawLine(cx + 0.4f * d, cy + 2.1f * d, cx + 3.8f * d, cy + 2.1f * d, mPaint);
                    c.drawLine(cx + 2.1f * d, cy + 0.4f * d, cx + 2.1f * d, cy + 3.8f * d, mPaint);
                    break;
                case ICON_RESTORE: {
                    float r = 6.2f * d;
                    mRect.set(cx - r, cy - r, cx + r, cy + r);
                    c.drawArc(mRect, 195f, 300f, false, mPaint);
                    mPath.moveTo(cx - 6.6f * d, cy - 4.8f * d);
                    mPath.lineTo(cx - 6.0f * d, cy - 1.2f * d);
                    mPath.lineTo(cx - 2.6f * d, cy - 2.0f * d);
                    c.drawPath(mPath, mPaint);
                    break;
                }
                case ICON_FIND:
                    c.drawCircle(cx - 1.4f * d, cy - 1.4f * d, 5.2f * d, mPaint);
                    c.drawLine(cx + 2.4f * d, cy + 2.4f * d, cx + 6.8f * d, cy + 6.8f * d, mPaint);
                    break;
                case ICON_HISTORY:
                    c.drawCircle(cx, cy, 6.4f * d, mPaint);
                    c.drawLine(cx, cy - 3.6f * d, cx, cy + 0.2f * d, mPaint);
                    c.drawLine(cx, cy + 0.2f * d, cx + 2.8f * d, cy + 2.0f * d, mPaint);
                    break;
                case ICON_DOWNLOADS:
                    c.drawLine(cx, cy - 6.4f * d, cx, cy + 2.4f * d, mPaint);
                    mPath.moveTo(cx - 3.6f * d, cy - 1.0f * d);
                    mPath.lineTo(cx, cy + 2.8f * d);
                    mPath.lineTo(cx + 3.6f * d, cy - 1.0f * d);
                    c.drawPath(mPath, mPaint);
                    c.drawLine(cx - 5.6f * d, cy + 6.2f * d, cx + 5.6f * d, cy + 6.2f * d, mPaint);
                    break;
                case ICON_SETTINGS:
                    c.drawLine(cx - 6.6f * d, cy - 3.4f * d, cx - 3.6f * d, cy - 3.4f * d, mPaint);
                    c.drawCircle(cx - 1.3f * d, cy - 3.4f * d, 2.2f * d, mPaint);
                    c.drawLine(cx + 1.0f * d, cy - 3.4f * d, cx + 6.6f * d, cy - 3.4f * d, mPaint);
                    c.drawLine(cx - 6.6f * d, cy + 3.4f * d, cx + 0.5f * d, cy + 3.4f * d, mPaint);
                    c.drawCircle(cx + 2.8f * d, cy + 3.4f * d, 2.2f * d, mPaint);
                    c.drawLine(cx + 5.1f * d, cy + 3.4f * d, cx + 6.6f * d, cy + 3.4f * d, mPaint);
                    break;
            }
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {}

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
