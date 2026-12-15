// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewGroup.LayoutParams;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.chromium.bone.ai.core.SurfaceDriver;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

/**
 * Edge-to-edge frosted dark-glass modal sheet shown when the AI agent yields control ({@code ask})
 * or finishes ({@code done}), matching {@code BoneQrSheet}'s surface, insets, and animations.
 */
@NullMarked
public final class BoneAiModalSheet {
    public interface Host {
        void onChoiceSelected(String choice);

        void onLetMeHandleIt();

        void onFollowUp();

        void onCopy(String text);

        void onDismissEndSession();
    }

    private static final int SCRIM_COLOR = 0x66000000;
    private static final int PRIMARY_BG = 0xFFF4F4F6;
    private static final int PRIMARY_TEXT = 0xFF141418;
    private static final int PRIMARY_RIPPLE = 0x26000000;
    private static final int SECONDARY_BG = 0x18FFFFFF;
    private static final int SECONDARY_RIM = 0x22FFFFFF;
    private static final int SECONDARY_RIPPLE = 0x28FFFFFF;

    private final Activity mActivity;
    private final float mDp;
    private final Dialog mDialog;
    private final View mScrim;
    private final LinearLayout mCard;
    private boolean mDismissing;
    private @Nullable ValueAnimator mAnimator;

    private BoneAiModalSheet(Activity activity, SurfaceDriver.ModalRequest modal, Host host) {
        mActivity = activity;
        mDp = activity.getResources().getDisplayMetrics().density;
        boolean isAsk = modal.kind == SurfaceDriver.ModalRequest.KIND_ASK;

        FrameLayout root = new FrameLayout(activity);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        mScrim = new View(activity);
        mScrim.setBackgroundColor(SCRIM_COLOR);
        mScrim.setAlpha(0f);
        mScrim.setOnClickListener(v -> animateDismiss(null));
        root.addView(mScrim, new FrameLayout.LayoutParams(-1, -1));

        mCard = new LinearLayout(activity);
        mCard.setOrientation(LinearLayout.VERTICAL);
        mCard.setClickable(true);
        BoneAiComposerSheet.applyFrostedSurface(mCard, mDp);
        mCard.setPadding(px(18), px(10), px(18), px(18));

        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(0x3AFFFFFF);
        handleBg.setCornerRadius(2 * mDp);
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(px(36), px(4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = px(12);
        mCard.addView(handle, hLp);

        // Status badge
        TextView badge = new TextView(activity);
        badge.setText(isAsk ? "Control yielded · Needs you" : "Task complete");
        badge.setTextColor(isAsk ? 0xFFFBBF24 : 0xFF6EE7B7);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        badge.setPadding(px(10), px(5), px(10), px(5));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(isAsk ? 0x28FBBF24 : 0x2434D399);
        badgeBg.setCornerRadius(99 * mDp);
        badge.setBackground(badgeBg);
        LinearLayout.LayoutParams bLp =
                new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        bLp.bottomMargin = px(10);
        mCard.addView(badge, bLp);

        TextView title = new TextView(activity);
        title.setText(modal.title);
        title.setTextColor(0xFFF6F6F8);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        mCard.addView(title);

        if (!modal.body.isEmpty()) {
            ScrollView bodyScroll = new ScrollView(activity);
            bodyScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            TextView body = new TextView(activity);
            body.setText(formatSimpleMarkdown(modal.body));
            body.setTextColor(0xFFC4C4CE);
            body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            body.setLineSpacing(px(2), 1.25f);
            body.setPadding(0, px(8), 0, px(12));
            bodyScroll.addView(body);
            LinearLayout.LayoutParams sLp =
                    new LinearLayout.LayoutParams(
                            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            bodyScroll.addOnLayoutChangeListener(
                    (v, l, t, r, b, ol, ot, or, ob) -> {
                        int maxH = px(250);
                        if (v.getHeight() > maxH) {
                            ViewGroup.LayoutParams lp = v.getLayoutParams();
                            lp.height = maxH;
                            v.setLayoutParams(lp);
                        }
                    });
            mCard.addView(bodyScroll, sLp);
        }

        if (isAsk && !modal.choices.isEmpty()) {
            for (String choice : modal.choices) {
                TextView ch = makeSecondaryButton(activity, choice);
                ch.setOnClickListener(v -> animateDismiss(() -> host.onChoiceSelected(choice)));
                LinearLayout.LayoutParams cLp =
                        new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(42));
                cLp.bottomMargin = px(8);
                mCard.addView(ch, cLp);
            }
        }

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, px(6), 0, 0);

        if (isAsk) {
            TextView endBtn = makeSecondaryButton(activity, "End");
            endBtn.setOnClickListener(v -> animateDismiss(host::onDismissEndSession));
            LinearLayout.LayoutParams dLp =
                    new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, px(44));
            dLp.setMarginEnd(px(8));
            actions.addView(endBtn, dLp);

            TextView handleBtn = makePrimaryButton(activity, "Let me handle it");
            handleBtn.setOnClickListener(v -> animateDismiss(host::onLetMeHandleIt));
            actions.addView(handleBtn, new LinearLayout.LayoutParams(0, px(44), 1f));
        } else {
            TextView copyBtn = makeSecondaryButton(activity, "Copy");
            copyBtn.setOnClickListener(
                    v ->
                            host.onCopy(
                                    modal.body.isEmpty()
                                            ? modal.title
                                            : modal.title + "\n\n" + modal.body));
            LinearLayout.LayoutParams cLp =
                    new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, px(44));
            cLp.setMarginEnd(px(8));
            actions.addView(copyBtn, cLp);

            TextView followBtn = makeSecondaryButton(activity, "Follow up");
            followBtn.setOnClickListener(v -> animateDismiss(host::onFollowUp));
            LinearLayout.LayoutParams fLp =
                    new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, px(44));
            fLp.setMarginEnd(px(8));
            actions.addView(followBtn, fLp);

            TextView closeBtn = makePrimaryButton(activity, "Done");
            closeBtn.setOnClickListener(v -> animateDismiss(host::onDismissEndSession));
            actions.addView(closeBtn, new LinearLayout.LayoutParams(0, px(44), 1f));
        }
        mCard.addView(actions);

        FrameLayout.LayoutParams cardLp =
                new FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cardLp.leftMargin = px(12);
        cardLp.rightMargin = px(12);
        cardLp.bottomMargin = px(12);
        root.addView(mCard, cardLp);

        root.setOnApplyWindowInsetsListener(
                (v, insets) -> {
                    var nav = insets.getInsets(WindowInsets.Type.navigationBars());
                    var cutout = insets.getInsets(WindowInsets.Type.displayCutout());
                    int sideL = Math.max(nav.left, cutout.left) + px(12);
                    int sideR = Math.max(nav.right, cutout.right) + px(12);
                    int bottom = Math.max(nav.bottom, cutout.bottom) + px(12);
                    int maxW = px(440);
                    int screenW = activity.getResources().getDisplayMetrics().widthPixels;
                    int availW = Math.max(0, screenW - sideL - sideR);
                    int targetW = availW > maxW ? maxW : LayoutParams.MATCH_PARENT;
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
        mDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        mDialog.setContentView(
                root, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        mDialog.setCancelable(true);
        mDialog.setCanceledOnTouchOutside(true);
        mDialog.setOnCancelListener(d -> mDismissing = true);

        Window w = mDialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
            w.setDecorFitsSystemWindows(false);
            w.setNavigationBarContrastEnforced(false);
            WindowManager.LayoutParams attrs = w.getAttributes();
            attrs.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            w.setAttributes(attrs);
        }
    }

    public static @Nullable BoneAiModalSheet show(
            Activity activity, SurfaceDriver.ModalRequest modal, Host host) {
        if (activity.isFinishing() || activity.isDestroyed()) return null;
        BoneAiModalSheet sheet = new BoneAiModalSheet(activity, modal, host);
        sheet.present();
        return sheet;
    }

    private void present() {
        try {
            mDialog.show();
        } catch (RuntimeException ignored) {
            return;
        }
        mCard.setAlpha(0f);
        mCard.post(
                () -> {
                    if (mDismissing || !mDialog.isShowing()) return;
                    mCard.setTranslationY(Math.max(mCard.getHeight() + px(28), px(200)));
                    mCard.setAlpha(1f);
                    animateTo(0f, 1f, 230, null);
                });
    }

    private void animateDismiss(@Nullable Runnable after) {
        if (mDismissing) return;
        mDismissing = true;
        float offY = Math.max(mCard.getHeight() + px(36), px(220));
        animateTo(
                offY,
                0f,
                170,
                () -> {
                    dismiss();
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

    public void dismiss() {
        mDismissing = true;
        if (mAnimator != null) {
            mAnimator.cancel();
            mAnimator = null;
        }
        if (mDialog.isShowing()) {
            try {
                mDialog.dismiss();
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private TextView makePrimaryButton(Activity a, String label) {
        TextView tv = new TextView(a);
        tv.setText(label);
        tv.setTextColor(PRIMARY_TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(PRIMARY_BG);
        bg.setCornerRadius(14 * mDp);
        tv.setBackground(new RippleDrawable(ColorStateList.valueOf(PRIMARY_RIPPLE), bg, null));
        return tv;
    }

    private TextView makeSecondaryButton(Activity a, String label) {
        TextView tv = new TextView(a);
        tv.setText(label);
        tv.setTextColor(0xFFF2F2F5);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(px(14), 0, px(14), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(SECONDARY_BG);
        bg.setCornerRadius(14 * mDp);
        bg.setStroke(Math.max(1, px(1)), SECONDARY_RIM);
        tv.setBackground(new RippleDrawable(ColorStateList.valueOf(SECONDARY_RIPPLE), bg, null));
        return tv;
    }

    private static CharSequence formatSimpleMarkdown(String raw) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        int i = 0;
        int n = raw.length();
        while (i < n) {
            if (i + 1 < n && raw.charAt(i) == '*' && raw.charAt(i + 1) == '*') {
                int end = raw.indexOf("**", i + 2);
                if (end > i + 2) {
                    int start = sb.length();
                    sb.append(raw, i + 2, end);
                    sb.setSpan(
                            new StyleSpan(Typeface.BOLD),
                            start,
                            sb.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(
                            new ForegroundColorSpan(0xFFF4F4F6),
                            start,
                            sb.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 2;
                    continue;
                }
            }
            if (raw.charAt(i) == '`') {
                int end = raw.indexOf('`', i + 1);
                if (end > i + 1) {
                    int start = sb.length();
                    sb.append(raw, i + 1, end);
                    sb.setSpan(
                            new TypefaceSpan("monospace"),
                            start,
                            sb.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(
                            new ForegroundColorSpan(0xFFE5E7EB),
                            start,
                            sb.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 1;
                    continue;
                }
            }
            sb.append(raw.charAt(i++));
        }
        return sb;
    }

    private int px(float v) {
        return Math.round(v * mDp);
    }
}
