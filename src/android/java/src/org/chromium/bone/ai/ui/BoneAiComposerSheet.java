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
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewGroup.LayoutParams;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsAnimation;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.util.List;

/**
 * Bone's frosted dark-glass bottom composer sheet shown when tapping the dock AI button.
 *
 * <p>Uses full edge-to-edge {@code setDecorFitsSystemWindows(false)} and Android 15's 120Hz
 * {@link WindowInsetsAnimation.Callback} so the sheet glides frame-by-frame directly above the
 * soft keyboard and always clears the gesture navigation bar, with interactive swipe-down to
 * dismiss matching {@code BoneQrSheet}.
 */
@NullMarked
public final class BoneAiComposerSheet {
    public interface Host {
        void onSubmit(String prompt, boolean newSession);

        void onOpenSettings();

        void onOpenMemory();
    }

    private static final int SCRIM_COLOR = 0x72000000;
    private static final int CARD_BG = 0xFA141418;
    private static final int CARD_RIM = 0x30FFFFFF;
    private static final int CARD_SHEEN_TOP = 0x1EFFFFFF;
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
    private final @Nullable EditText mInput;

    private int mNavBottomPx;
    private int mImeBottomPx;
    private boolean mImeAnimating;
    private float mDragOffsetY;
    private float mEntranceOffsetY;
    private boolean mDismissing;
    private @Nullable ValueAnimator mAnimator;

    private BoneAiComposerSheet(
            Activity activity,
            String contextLabel,
            String modelLabel,
            boolean hasApiKey,
            boolean hasPausedSession,
            Host host) {
        mActivity = activity;
        mDp = activity.getResources().getDisplayMetrics().density;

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
        applyFrostedSurface(mCard, mDp);
        mCard.setPadding(px(18), px(10), px(18), px(18));

        // Subtle drag handle
        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(0x3AFFFFFF);
        handleBg.setCornerRadius(2 * mDp);
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(px(36), px(4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = px(12);
        mCard.addView(handle, hLp);

        // Meta row: context badge + model pill
        LinearLayout meta = new LinearLayout(activity);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);

        TextView ctxBadge = makeChip(activity, contextLabel, 0x18FFFFFF, 0x00000000, 0xFFD4D4DC);
        meta.addView(ctxBadge);

        View spacer = new View(activity);
        meta.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView modelPill = makeChip(activity, modelLabel, 0x00000000, 0x26FFFFFF, 0xFFA6A6B0);
        modelPill.setTypeface(Typeface.MONOSPACE);
        modelPill.setOnClickListener(v -> animateDismiss(host::onOpenSettings));
        meta.addView(modelPill);
        LinearLayout.LayoutParams metaLp =
                new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        metaLp.bottomMargin = px(12);
        mCard.addView(meta, metaLp);

        if (!hasApiKey) {
            mInput = null;
            TextView warn = new TextView(activity);
            warn.setText(
                    "Add an OpenCode Go or OpenRouter API key in Settings → AI Agent to start.");
            warn.setTextColor(0xFFD4D4DC);
            warn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            warn.setLineSpacing(px(2), 1f);
            warn.setPadding(0, px(4), 0, px(16));
            mCard.addView(warn);

            TextView setupBtn = makePrimaryButton(activity, "Open AI Settings");
            setupBtn.setOnClickListener(v -> animateDismiss(host::onOpenSettings));
            mCard.addView(
                    setupBtn, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(46)));
        } else {
            EditText input = new EditText(activity);
            mInput = input;
            input.setHint(
                    hasPausedSession
                            ? "Tell Bone what to do next…"
                            : "Tell Bone what to do on this page…");
            input.setHintTextColor(0xFF7E7E8A);
            input.setTextColor(0xFFF6F6F8);
            input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            input.setGravity(Gravity.TOP | Gravity.START);
            input.setMinLines(2);
            input.setMaxLines(5);
            input.setInputType(
                    InputType.TYPE_CLASS_TEXT
                            | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                            | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            input.setImeOptions(EditorInfo.IME_ACTION_SEND);
            input.setPadding(px(14), px(11), px(14), px(11));
            GradientDrawable inBg = new GradientDrawable();
            inBg.setColor(0x12FFFFFF);
            inBg.setCornerRadius(16 * mDp);
            inBg.setStroke(Math.max(1, px(1)), 0x26FFFFFF);
            input.setBackground(inBg);

            Runnable submitPrimary =
                    () -> {
                        String txt = input.getText().toString().trim();
                        if (txt.isEmpty()) return;
                        animateDismiss(() -> host.onSubmit(txt, /* newSession= */ !hasPausedSession));
                    };
            input.setOnEditorActionListener(
                    (tv, actionId, event) -> {
                        if (actionId == EditorInfo.IME_ACTION_SEND
                                || (event != null
                                        && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                                        && event.getAction() == KeyEvent.ACTION_DOWN
                                        && !event.isShiftPressed())) {
                            submitPrimary.run();
                            return true;
                        }
                        return false;
                    });
            LinearLayout.LayoutParams inLp =
                    new LinearLayout.LayoutParams(
                            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            inLp.bottomMargin = px(12);
            mCard.addView(input, inLp);

            LinearLayout actions = new LinearLayout(activity);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.CENTER_VERTICAL);

            TextView memBtn = makeSecondaryButton(activity, "Memory");
            memBtn.setOnClickListener(v -> animateDismiss(host::onOpenMemory));
            LinearLayout.LayoutParams memLp =
                    new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, px(44));
            memLp.setMarginEnd(px(8));
            actions.addView(memBtn, memLp);

            if (hasPausedSession) {
                TextView freshBtn = makeSecondaryButton(activity, "New");
                freshBtn.setOnClickListener(
                        v -> {
                            String txt = input.getText().toString().trim();
                            if (txt.isEmpty()) return;
                            animateDismiss(() -> host.onSubmit(txt, /* newSession= */ true));
                        });
                LinearLayout.LayoutParams fLp =
                        new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, px(44));
                fLp.setMarginEnd(px(8));
                actions.addView(freshBtn, fLp);
            }

            TextView runBtn =
                    makePrimaryButton(activity, hasPausedSession ? "Continue" : "Run agent");
            runBtn.setOnClickListener(v -> submitPrimary.run());
            actions.addView(runBtn, new LinearLayout.LayoutParams(0, px(44), 1f));
            mCard.addView(actions);
        }

        FrameLayout.LayoutParams cardLp =
                new FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cardLp.leftMargin = px(12);
        cardLp.rightMargin = px(12);
        cardLp.bottomMargin = px(12);
        root.addView(mCard, cardLp);

        attachSwipeToDismiss(mCard);

        // Edge-to-edge inset listener + 120Hz IME animation lockstep (Android 15+).
        root.setOnApplyWindowInsetsListener(
                (v, insets) -> {
                    var nav = insets.getInsets(WindowInsets.Type.navigationBars());
                    var cutout = insets.getInsets(WindowInsets.Type.displayCutout());
                    var ime = insets.getInsets(WindowInsets.Type.ime());
                    mNavBottomPx = Math.max(nav.bottom, cutout.bottom);
                    if (!mImeAnimating) {
                        mImeBottomPx = ime.bottom;
                    }
                    int sideL = Math.max(nav.left, cutout.left) + px(12);
                    int sideR = Math.max(nav.right, cutout.right) + px(12);
                    int maxW = px(440);
                    int screenW = activity.getResources().getDisplayMetrics().widthPixels;
                    int availW = Math.max(0, screenW - sideL - sideR);
                    int targetW = availW > maxW ? maxW : LayoutParams.MATCH_PARENT;
                    FrameLayout.LayoutParams lp =
                            (FrameLayout.LayoutParams) mCard.getLayoutParams();
                    int baseBottom = mNavBottomPx + px(12);
                    if (lp.width != targetW
                            || lp.leftMargin != sideL
                            || lp.rightMargin != sideR
                            || lp.bottomMargin != baseBottom) {
                        lp.width = targetW;
                        lp.leftMargin = sideL;
                        lp.rightMargin = sideR;
                        lp.bottomMargin = baseBottom;
                        mCard.setLayoutParams(lp);
                    }
                    applyCardTranslation();
                    return insets;
                });

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            root.setWindowInsetsAnimationCallback(
                    new WindowInsetsAnimation.Callback(
                            WindowInsetsAnimation.Callback.DISPATCH_MODE_STOP) {
                        @Override
                        public void onPrepare(WindowInsetsAnimation animation) {
                            if ((animation.getTypeMask() & WindowInsets.Type.ime()) != 0) {
                                mImeAnimating = true;
                            }
                        }

                        @Override
                        public WindowInsets onProgress(
                                WindowInsets insets,
                                List<WindowInsetsAnimation> runningAnimations) {
                            int imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom;
                            mImeBottomPx = imeBottom;
                            applyCardTranslation();
                            return insets;
                        }

                        @Override
                        public void onEnd(WindowInsetsAnimation animation) {
                            if ((animation.getTypeMask() & WindowInsets.Type.ime()) != 0) {
                                mImeAnimating = false;
                                WindowInsets latest = root.getRootWindowInsets();
                                if (latest != null) {
                                    mImeBottomPx = latest.getInsets(WindowInsets.Type.ime()).bottom;
                                    applyCardTranslation();
                                }
                            }
                        }
                    });
        }

        mDialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);
        mDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        mDialog.setContentView(root, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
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
            w.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                            | (hasApiKey
                                    ? WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                                    : WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN));
        }
    }

    private void applyCardTranslation() {
        // Card rests at bottomMargin = mNavBottomPx + 12dp. When IME is taller than nav bar,
        // translate upward by the exact delta in GPU lockstep with zero per-frame relayout.
        float imeLift = Math.max(0f, mImeBottomPx - mNavBottomPx);
        mCard.setTranslationY(-imeLift + mEntranceOffsetY + mDragOffsetY);
    }

    private void attachSwipeToDismiss(View card) {
        final float touchSlop = ViewConfiguration.get(mActivity).getScaledTouchSlop();
        final float[] downY = {0f};
        final boolean[] dragging = {false};
        final VelocityTracker[] vt = {null};
        card.setOnTouchListener(
                (v, ev) -> {
                    int action = ev.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) {
                        downY[0] = ev.getRawY();
                        dragging[0] = false;
                        if (vt[0] != null) vt[0].recycle();
                        vt[0] = VelocityTracker.obtain();
                        vt[0].addMovement(ev);
                        return false;
                    }
                    if (vt[0] != null) vt[0].addMovement(ev);
                    if (action == MotionEvent.ACTION_MOVE) {
                        float dy = ev.getRawY() - downY[0];
                        if (!dragging[0] && dy > touchSlop) {
                            dragging[0] = true;
                        }
                        if (dragging[0]) {
                            mDragOffsetY = Math.max(0f, dy);
                            applyCardTranslation();
                            return true;
                        }
                    } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        boolean wasDragging = dragging[0];
                        dragging[0] = false;
                        float vy = 0f;
                        if (vt[0] != null) {
                            vt[0].computeCurrentVelocity(1000);
                            vy = vt[0].getYVelocity();
                            vt[0].recycle();
                            vt[0] = null;
                        }
                        if (wasDragging) {
                            if (mDragOffsetY > px(80) || vy > 700 * mDp) {
                                animateDismiss(null);
                            } else {
                                ValueAnimator snap = ValueAnimator.ofFloat(mDragOffsetY, 0f);
                                snap.setDuration(180);
                                snap.setInterpolator(new DecelerateInterpolator(2f));
                                snap.addUpdateListener(
                                        a -> {
                                            mDragOffsetY = (float) a.getAnimatedValue();
                                            applyCardTranslation();
                                        });
                                snap.start();
                            }
                            return true;
                        }
                    }
                    return false;
                });
    }

    public static @Nullable BoneAiComposerSheet show(
            Activity activity,
            String contextLabel,
            String modelLabel,
            boolean hasApiKey,
            boolean hasPausedSession,
            Host host) {
        if (activity.isFinishing() || activity.isDestroyed()) return null;
        BoneAiComposerSheet sheet =
                new BoneAiComposerSheet(
                        activity, contextLabel, modelLabel, hasApiKey, hasPausedSession, host);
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
                    mEntranceOffsetY = Math.max(mCard.getHeight() + px(28), px(180));
                    applyCardTranslation();
                    mCard.setAlpha(1f);
                    animateEntrance(0f, 1f, 220, null);
                    if (mInput != null) {
                        mInput.requestFocus();
                        Window w = mDialog.getWindow();
                        WindowInsetsController ic =
                                w != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                                        ? w.getInsetsController()
                                        : null;
                        if (ic != null) {
                            ic.show(WindowInsets.Type.ime());
                        } else {
                            InputMethodManager imm =
                                    mActivity.getSystemService(InputMethodManager.class);
                            if (imm != null) {
                                imm.showSoftInput(mInput, InputMethodManager.SHOW_IMPLICIT);
                            }
                        }
                    }
                });
    }

    private void animateDismiss(@Nullable Runnable after) {
        if (mDismissing) return;
        mDismissing = true;
        if (mInput != null) {
            InputMethodManager imm = mActivity.getSystemService(InputMethodManager.class);
            if (imm != null) imm.hideSoftInputFromWindow(mInput.getWindowToken(), 0);
        }
        float offY = Math.max(mCard.getHeight() + px(36), px(220));
        animateEntrance(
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

    private void animateEntrance(
            float targetOffset, float targetScrim, long durationMs, @Nullable Runnable onEnd) {
        if (mAnimator != null) mAnimator.cancel();
        float fromOffset = mEntranceOffsetY;
        float fromScrim = mScrim.getAlpha();
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(durationMs);
        anim.setInterpolator(new DecelerateInterpolator(2.1f));
        anim.addUpdateListener(
                a -> {
                    float t = (float) a.getAnimatedValue();
                    mEntranceOffsetY = fromOffset + (targetOffset - fromOffset) * t;
                    mScrim.setAlpha(fromScrim + (targetScrim - fromScrim) * t);
                    applyCardTranslation();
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

    static void applyFrostedSurface(View card, float dp) {
        GradientDrawable base = new GradientDrawable();
        base.setCornerRadius(28 * dp);
        base.setColor(CARD_BG);
        base.setStroke(Math.max(1, Math.round(1f * dp)), CARD_RIM);

        GradientDrawable sheen =
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {CARD_SHEEN_TOP, Color.TRANSPARENT});
        sheen.setCornerRadius(28 * dp);

        card.setBackground(new LayerDrawable(new Drawable[] {base, sheen}));
        card.setElevation(18 * dp);
    }

    private TextView makeChip(Activity a, String text, int fill, int stroke, int textColor) {
        TextView tv = new TextView(a);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setPadding(px(10), px(5), px(10), px(5));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fill);
        bg.setCornerRadius(99 * mDp);
        if (stroke != 0) bg.setStroke(Math.max(1, px(1)), stroke);
        tv.setBackground(bg);
        return tv;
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

    private int px(float v) {
        return Math.round(v * mDp);
    }
}
