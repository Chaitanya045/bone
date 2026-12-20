// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ui;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import org.chromium.bone.ui.BoneIconDrawable.Glyph;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.util.List;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/** Shared Android UI primitives: surfaces, haptics, Choreographer spring driver, dialogs, & widgets. */
@NullMarked
public final class BoneUiKit {
    private BoneUiKit() {}

    // -------------------------------------------------------------------------
    // Outlines, surfaces & ripples
    // -------------------------------------------------------------------------

    public static final ViewOutlineProvider OVAL_OUTLINE =
            new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline o) { o.setOval(0, 0, v.getWidth(), v.getHeight()); }
            };

    public static final ViewOutlineProvider PILL_OUTLINE =
            new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline o) {
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), v.getHeight() * 0.5f);
                }
            };

    public static GradientDrawable roundedRect(int fill, int stroke, int strokeW, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        if (strokeW > 0 && stroke != 0) d.setStroke(strokeW, stroke);
        return d;
    }

    public static GradientDrawable oval(int fill, int stroke, int strokeW) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fill);
        if (strokeW > 0 && stroke != 0) d.setStroke(strokeW, stroke);
        return d;
    }

    public static Drawable ripple(int fill, int stroke, int strokeW, float radiusPx, int rippleColor) {
        GradientDrawable bg = roundedRect(fill, stroke, strokeW, radiusPx);
        GradientDrawable mask = roundedRect(Color.WHITE, 0, 0, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), bg, mask);
    }

    public static Drawable rippleRow(int rippleColor) {
        return new RippleDrawable(
                ColorStateList.valueOf(rippleColor), new ColorDrawable(Color.TRANSPARENT), new ColorDrawable(Color.WHITE));
    }

    public static void applyRoundedCard(View view, BoneTheme t, float radiusDp) {
        float r = radiusDp * t.dp;
        view.setBackground(roundedRect(t.cardBg, t.surfaceBorder, t.hairlinePx(), r));
        view.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r); }
                });
        view.setClipToOutline(true);
    }

    // -------------------------------------------------------------------------
    // Haptics
    // -------------------------------------------------------------------------

    public static void hapticTick(View v) { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); }
    public static void hapticArmed(View v) { v.performHapticFeedback(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE); }
    public static void hapticDisarmed(View v) { v.performHapticFeedback(HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE); }

    public static boolean setHapticArmed(View v, boolean armed, boolean wasArmed) {
        if (armed != wasArmed) { if (armed) hapticArmed(v); else hapticDisarmed(v); }
        return armed;
    }

    // -------------------------------------------------------------------------
    // Choreographer spring driver
    // -------------------------------------------------------------------------

    public static final class SpringDriver {
        public interface Step { boolean advance(float dtSec); }

        private final View mView;
        private final Step mStep;
        private final Choreographer.FrameCallback mCb = this::onFrame;
        private boolean mRunning;
        private long mLastMs;

        public SpringDriver(View view, Step step) { mView = view; mStep = step; }

        public void start() {
            if (mRunning || !mView.isAttachedToWindow()) return;
            mRunning = true;
            mLastMs = SystemClock.uptimeMillis();
            Choreographer.getInstance().postFrameCallback(mCb);
        }

        public void stop() {
            if (!mRunning) return;
            mRunning = false;
            Choreographer.getInstance().removeFrameCallback(mCb);
        }

        private void onFrame(long frameTimeNanos) {
            if (!mRunning || !mView.isAttachedToWindow()) { mRunning = false; return; }
            long now = SystemClock.uptimeMillis();
            float dt = (now - mLastMs) / 1000f;
            mLastMs = now;
            if (mStep.advance(dt) && mRunning) Choreographer.getInstance().postFrameCallback(mCb);
            else mRunning = false;
        }
    }

    // -------------------------------------------------------------------------
    // Edge-to-edge translucent Dialog
    // -------------------------------------------------------------------------

    public static Dialog createDialog(
            Context ctx, View content, boolean dark, int softInputMode,
            Runnable onBack, @Nullable Runnable onDismiss) {
        Dialog dialog = new Dialog(ctx, android.R.style.Theme_Translucent_NoTitleBar);
        dialog.setContentView(content);
        dialog.setCancelable(false);
        dialog.setCanceledOnTouchOutside(false);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(-1, -1);
            w.setDimAmount(0f);
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDecorFitsSystemWindows(false);
            w.setSoftInputMode(softInputMode);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 35
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
            WindowInsetsController ic = w.getInsetsController();
            if (ic != null) {
                int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ic.setSystemBarsAppearance(dark ? 0 : light, light);
            }
        }
        OnBackInvokedCallback backCb = onBack::run;
        dialog.setOnShowListener(d -> dialog.getOnBackInvokedDispatcher()
                .registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCb));
        dialog.setOnDismissListener(d -> {
            try { dialog.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCb); }
            catch (RuntimeException ignored) {}
            if (onDismiss != null) onDismiss.run();
        });
        return dialog;
    }

    public static void dismissQuietly(@Nullable Dialog d) {
        if (d != null && d.isShowing()) {
            try { d.dismiss(); } catch (RuntimeException ignored) {}
        }
    }

    // -------------------------------------------------------------------------
    // Layout & widget builders
    // -------------------------------------------------------------------------

    public static LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }
    public static LinearLayout.LayoutParams lpWeight(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static LinearLayout row(Context ctx, int gravity) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(gravity);
        return l;
    }

    public static LinearLayout col(Context ctx) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static TextView text(Context ctx, @Nullable CharSequence s, float sp, int color, Typeface tf) {
        TextView tv = new TextView(ctx);
        if (s != null) tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(tf);
        return tv;
    }

    public static TextView singleLine(Context ctx, @Nullable CharSequence s, float sp, int color, Typeface tf) {
        TextView tv = text(ctx, s, sp, color, tf);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        return tv;
    }

    public static ImageView iconView(
            Context ctx, BoneTheme t, Glyph glyph, float sizeDp, float strokeDp, int color) {
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setImageDrawable(new BoneIconDrawable(t.dp, glyph, sizeDp, strokeDp).setColor(color));
        return iv;
    }

    public static ImageView iconButton(
            Context ctx, BoneTheme t, Glyph glyph, int btnDp, float iconDp, float strokeDp,
            int fill, int ink, String desc, Runnable onClick) {
        ImageView btn = iconView(ctx, t, glyph, iconDp, strokeDp, ink);
        btn.setContentDescription(desc);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setBackground(new RippleDrawable(
                ColorStateList.valueOf(t.ripple),
                fill != 0 ? oval(fill, 0, 0) : new ColorDrawable(Color.TRANSPARENT),
                oval(Color.WHITE, 0, 0)));
        btn.setOutlineProvider(OVAL_OUTLINE);
        btn.setClipToOutline(true);
        btn.setOnClickListener(v -> onClick.run());
        int px = t.dp(btnDp);
        btn.setLayoutParams(lp(px, px));
        return btn;
    }

    public static LinearLayout groupedCard(Context ctx, BoneTheme t) {
        LinearLayout card = col(ctx);
        applyRoundedCard(card, t, BoneTheme.CARD_RADIUS_DP);
        return card;
    }

    public static View divider(Context ctx, BoneTheme t, int startMarginPx) {
        View d = new View(ctx);
        d.setBackgroundColor(t.hairline);
        LinearLayout.LayoutParams p = lp(-1, t.hairlinePx());
        p.setMarginStart(startMarginPx);
        d.setLayoutParams(p);
        return d;
    }

    public static LinearLayout sheetHeader(
            Context ctx, BoneTheme t, String title, TextView[] subtitleOut,
            boolean showBack, Runnable onAction) {
        LinearLayout hdr = row(ctx, Gravity.CENTER_VERTICAL);
        hdr.setPadding(0, t.dp(4), 0, t.dp(10));
        if (showBack) {
            ImageView back = iconButton(ctx, t, Glyph.BACK_CHEVRON, 36, 18f, 2f, t.surfaceBg, t.ink, "Back", onAction);
            ((LinearLayout.LayoutParams) back.getLayoutParams()).setMarginEnd(t.dp(10));
            hdr.addView(back);
        }
        LinearLayout col = col(ctx);
        col.addView(singleLine(ctx, title, 20f, t.ink, BoneTheme.TYPE_MEDIUM_BOLD));
        TextView sub = singleLine(ctx, "", 12.5f, t.subInk, BoneTheme.TYPE_REGULAR);
        subtitleOut[0] = sub;
        col.addView(sub);
        hdr.addView(col, lpWeight(0, -2, 1f));
        if (!showBack) {
            hdr.addView(iconButton(ctx, t, Glyph.CLOSE, 34, 15f, 1.85f, t.surfaceBg, t.subInk, "Close", onAction));
        }
        return hdr;
    }

    public static LinearLayout emptyState(Context ctx, BoneTheme t, Glyph glyph, String title, String body) {
        LinearLayout box = col(ctx);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(t.dp(24), t.dp(44), t.dp(24), t.dp(32));
        ImageView ic = iconView(ctx, t, glyph, 26f, 1.8f, t.subInk);
        ic.setBackground(oval(t.surfaceBg, t.surfaceBorder, t.hairlinePx()));
        box.addView(ic, lp(t.dp(56), t.dp(56)));
        TextView tv = text(ctx, title, 15.5f, t.ink, BoneTheme.TYPE_MEDIUM);
        tv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tLp = lp(-2, -2);
        tLp.topMargin = t.dp(14);
        box.addView(tv, tLp);
        TextView b = text(ctx, body, 13f, t.subInk, BoneTheme.TYPE_REGULAR);
        b.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams bLp = lp(-2, -2);
        bLp.topMargin = t.dp(5);
        box.addView(b, bLp);
        return box;
    }

    /** Shared 2-line badge + title/meta + overflow-menu row used by History & Downloads. */
    public static LinearLayout listRow(
            Context ctx, BoneTheme t, View badge, CharSequence title, CharSequence meta,
            Runnable onClick, View.OnClickListener onMore) {
        LinearLayout r = row(ctx, Gravity.CENTER_VERTICAL);
        r.setPadding(t.dp(12), t.dp(10), t.dp(6), t.dp(10));
        r.setClickable(true);
        r.setFocusable(true);
        r.setBackground(rippleRow(t.ripple));
        r.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams bLp = lp(t.dp(36), t.dp(36));
        bLp.setMarginEnd(t.dp(12));
        r.addView(badge, bLp);

        LinearLayout tc = col(ctx);
        tc.addView(singleLine(ctx, title, 14f, t.ink, BoneTheme.TYPE_MEDIUM));
        TextView mv = singleLine(ctx, meta, 12f, t.subInk, BoneTheme.TYPE_REGULAR);
        LinearLayout.LayoutParams mLp = lp(-1, -2);
        mLp.topMargin = t.dp(2);
        tc.addView(mv, mLp);
        r.addView(tc, lpWeight(0, -2, 1f));

        ImageView more = iconButton(ctx, t, Glyph.DOTS_VERTICAL, 36, 16f, 1.8f, 0, t.subInk, "More", () -> {});
        more.setOnClickListener(onMore);
        r.addView(more);
        return r;
    }

    /** Renders date-bucketed grouped cards into {@code out} (shared by History & Downloads). */
    public static <T> void renderDateGroups(
            Context ctx, BoneTheme t, LinearLayout out, List<T> items,
            ToLongFunction<T> timeFn, Function<T, View> rowFn) {
        long now = System.currentTimeMillis();
        String lastBucket = null;
        LinearLayout card = null;
        for (T item : items) {
            String bucket = BoneFormatters.dateBucket(timeFn.applyAsLong(item), now);
            if (!bucket.equals(lastBucket)) {
                lastBucket = bucket;
                TextView hdr = text(ctx, bucket.toUpperCase(java.util.Locale.US), 11f, t.subInk, BoneTheme.TYPE_MEDIUM_BOLD);
                hdr.setLetterSpacing(0.06f);
                LinearLayout.LayoutParams hLp = lp(-1, -2);
                hLp.topMargin = out.getChildCount() > 0 ? t.dp(14) : t.dp(4);
                hLp.bottomMargin = t.dp(6);
                hLp.setMarginStart(t.dp(4));
                out.addView(hdr, hLp);
                card = groupedCard(ctx, t);
                out.addView(card, lp(-1, -2));
            }
            if (card != null) {
                if (card.getChildCount() > 0) card.addView(divider(ctx, t, t.dp(60)));
                card.addView(rowFn.apply(item), lp(-1, -2));
            }
        }
    }

    /** Tints monochrome dark-on-dark or light-on-light bitmap favicons so they stay legible. */
    public static void fixMonochromeIconContrast(ImageView iv, boolean darkBg) {
        Drawable d = iv.getDrawable();
        if (!(d instanceof BitmapDrawable bd)) { iv.clearColorFilter(); return; }
        Bitmap bm = bd.getBitmap();
        if (bm == null || bm.isRecycled() || bm.getConfig() == Bitmap.Config.HARDWARE
                || bm.getWidth() < 4 || bm.getHeight() < 4) { iv.clearColorFilter(); return; }
        int w = bm.getWidth(), h = bm.getHeight(), sx = Math.max(1, w / 16), sy = Math.max(1, h / 16);
        int opaque = 0, colorful = 0, minL = 255, maxL = 0;
        long lumaSum = 0;
        for (int y = 0; y < h; y += sy) {
            for (int x = 0; x < w; x += sx) {
                int c = bm.getPixel(x, y);
                if (((c >>> 24) & 0xFF) < 80) continue;
                opaque++;
                int r = (c >>> 16) & 0xFF, g = (c >>> 8) & 0xFF, b = c & 0xFF;
                if (Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) > 36) colorful++;
                int l = (r * 299 + g * 587 + b * 114) / 1000;
                if (l < minL) minL = l;
                if (l > maxL) maxL = l;
                lumaSum += l;
            }
        }
        if (opaque < 6 || colorful * 10 > opaque * 2 || maxL - minL > 100) { iv.clearColorFilter(); return; }
        int avg = (int) (lumaSum / opaque);
        if (darkBg && avg < 85) iv.setColorFilter(0xFFF0F0F5, PorterDuff.Mode.SRC_IN);
        else if (!darkBg && avg > 185) iv.setColorFilter(0xFF1A1A22, PorterDuff.Mode.SRC_IN);
        else iv.clearColorFilter();
    }
}
