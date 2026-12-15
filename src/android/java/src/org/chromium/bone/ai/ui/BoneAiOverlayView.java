// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import org.chromium.bone.BoneBar;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

/**
 * Full-screen visual overlay rendered while Bone's AI agent has control:
 *
 * <ul>
 *   <li>Subtle luminous breathing border aura around the viewport (non-touch-intercepting).
 *   <li>Live animated tap ripples at exact action coordinates + subtle screenshot shutter flash.
 *   <li>Bottom floating frosted-glass control pill with plain-English status, expandable live
 *       {@code just-bash} CLI peek drawer, and a dedicated <b>Stop</b> button.
 *   <li>Floating <b>Resume AI</b> chip shown after the user takes over on a yield modal.
 *   <li>Compact status card when minimized into Android Picture-in-Picture mode.
 * </ul>
 */
@NullMarked
public final class BoneAiOverlayView extends FrameLayout {
    public interface Listener {
        void onStopClicked();

        void onResumeClicked();
    }

    private static final int PILL_BG = 0xFA141418;
    private static final int PILL_RIM = 0x30FFFFFF;
    private static final int DRAWER_BG = 0xFA111216;
    private static final int PRIMARY_BG = 0xFFF4F4F6;
    private static final int PRIMARY_TEXT = 0xFF141418;
    private static final int DOT_GOOD = 0xFF6EE7B7;
    private static final int DOT_WARN = 0xFFFBBF24;

    private final float mDp;
    private final Listener mListener;
    private final Paint mAuraPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mRipplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mFlashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mBounds = new RectF();
    private final int[] mLoc = new int[2];

    private final LinearLayout mPillStack;
    private final ScrollView mCliScroll;
    private final LinearLayout mCliContainer;
    private final TextView mStatusTitle;
    private final TextView mStatusSub;
    private final TextView mCliCount;
    private final TextView mResumeChip;
    private final LinearLayout mPipBanner;
    private final TextView mPipTitle;
    private final TextView mPipSub;

    private boolean mRunning;
    private boolean mCliExpanded;
    private boolean mInPip;
    private int mCmdCount;
    private float mAuraPhase;
    private float mTapX = -1f;
    private float mTapY = -1f;
    private float mTapProgress = 1f;
    private float mFlashAlpha;

    private @Nullable ValueAnimator mAuraAnim;
    private @Nullable ValueAnimator mTapAnim;
    private @Nullable ValueAnimator mFlashAnim;

    public BoneAiOverlayView(Context context, Listener listener) {
        super(context);
        mDp = context.getResources().getDisplayMetrics().density;
        mListener = listener;
        setWillNotDraw(false);
        setClipChildren(false);
        setClipToPadding(false);

        mAuraPaint.setStyle(Paint.Style.STROKE);
        mFlashPaint.setStyle(Paint.Style.FILL);

        // ---- Bottom floating stack: expandable CLI drawer + control pill ----
        mPillStack = new LinearLayout(context);
        mPillStack.setOrientation(LinearLayout.VERTICAL);
        mPillStack.setVisibility(View.GONE);

        // Expandable CLI drawer
        LinearLayout drawerCard = new LinearLayout(context);
        drawerCard.setOrientation(LinearLayout.VERTICAL);
        drawerCard.setPadding(dp(14), dp(11), dp(14), dp(11));
        GradientDrawable drawerBg = new GradientDrawable();
        drawerBg.setColor(DRAWER_BG);
        drawerBg.setCornerRadius(22 * mDp);
        drawerBg.setStroke(Math.max(1, dp(1)), PILL_RIM);
        drawerCard.setBackground(drawerBg);

        LinearLayout drawerHeader = new LinearLayout(context);
        drawerHeader.setOrientation(LinearLayout.HORIZONTAL);
        drawerHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView hdLeft = new TextView(context);
        hdLeft.setText("LIVE SANDBOX CLI · JUST-BASH");
        hdLeft.setTextColor(0xFF9B9BA6);
        hdLeft.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        hdLeft.setTypeface(Typeface.DEFAULT_BOLD);
        drawerHeader.addView(hdLeft, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        mCliCount = new TextView(context);
        mCliCount.setText("0 cmds");
        mCliCount.setTextColor(0xFF9B9BA6);
        mCliCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        mCliCount.setTypeface(Typeface.MONOSPACE);
        drawerHeader.addView(mCliCount);
        drawerCard.addView(drawerHeader);

        mCliScroll = new ScrollView(context);
        mCliContainer = new LinearLayout(context);
        mCliContainer.setOrientation(LinearLayout.VERTICAL);
        mCliContainer.setPadding(0, dp(6), 0, 0);
        mCliScroll.addView(mCliContainer);
        LinearLayout.LayoutParams scrollLp =
                new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(190));
        drawerCard.addView(mCliScroll, scrollLp);

        LinearLayout.LayoutParams drawerLp =
                new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        drawerLp.bottomMargin = dp(8);
        drawerCard.setVisibility(View.GONE);
        mPillStack.addView(drawerCard, drawerLp);

        // Floating control pill
        LinearLayout pill = new LinearLayout(context);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(16), dp(8), dp(8), dp(8));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(PILL_BG);
        pillBg.setCornerRadius(28 * mDp);
        pillBg.setStroke(Math.max(1, dp(1)), PILL_RIM);
        pill.setBackground(pillBg);
        pill.setElevation(12 * mDp);

        View dot = new View(context);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(DOT_GOOD);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.setMarginEnd(dp(11));
        pill.addView(dot, dotLp);

        LinearLayout textCol = new LinearLayout(context);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setOnClickListener(
                v -> {
                    mCliExpanded = !mCliExpanded;
                    drawerCard.setVisibility(mCliExpanded ? View.VISIBLE : View.GONE);
                    if (mCliExpanded) {
                        mCliScroll.post(() -> mCliScroll.fullScroll(View.FOCUS_DOWN));
                    }
                });

        mStatusTitle = new TextView(context);
        mStatusTitle.setTextColor(0xFFF4F4F6);
        mStatusTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mStatusTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        mStatusTitle.setSingleLine(true);
        mStatusTitle.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(mStatusTitle);

        mStatusSub = new TextView(context);
        mStatusSub.setTextColor(0xFF9B9BA6);
        mStatusSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        mStatusSub.setTypeface(Typeface.MONOSPACE);
        mStatusSub.setSingleLine(true);
        mStatusSub.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(mStatusSub);
        pill.addView(textCol, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView stopBtn = new TextView(context);
        stopBtn.setText("Stop");
        stopBtn.setTextColor(PRIMARY_TEXT);
        stopBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        stopBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        stopBtn.setGravity(Gravity.CENTER);
        stopBtn.setPadding(dp(16), dp(9), dp(16), dp(9));
        GradientDrawable stopBg = new GradientDrawable();
        stopBg.setColor(PRIMARY_BG);
        stopBg.setCornerRadius(20 * mDp);
        stopBtn.setBackground(stopBg);
        stopBtn.setOnClickListener(v -> mListener.onStopClicked());
        LinearLayout.LayoutParams stopLp =
                new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        stopLp.setMarginStart(dp(10));
        pill.addView(stopBtn, stopLp);

        mPillStack.addView(
                pill, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(56)));

        FrameLayout.LayoutParams stackLp =
                new FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        stackLp.leftMargin = dp(12);
        stackLp.rightMargin = dp(12);
        stackLp.bottomMargin = dp(20);
        addView(mPillStack, stackLp);

        // ---- Floating Resume AI chip (when user took over after ask modal) ----
        mResumeChip = new TextView(context);
        mResumeChip.setText("● Resume AI");
        mResumeChip.setTextColor(0xFFF4F4F6);
        mResumeChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mResumeChip.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        mResumeChip.setPadding(dp(16), dp(10), dp(16), dp(10));
        GradientDrawable resBg = new GradientDrawable();
        resBg.setColor(PILL_BG);
        resBg.setCornerRadius(20 * mDp);
        resBg.setStroke(Math.max(1, dp(1)), 0x44FBBF24);
        mResumeChip.setBackground(resBg);
        mResumeChip.setElevation(10 * mDp);
        mResumeChip.setVisibility(View.GONE);
        mResumeChip.setOnClickListener(v -> mListener.onResumeClicked());
        FrameLayout.LayoutParams resLp =
                new FrameLayout.LayoutParams(
                        LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        resLp.bottomMargin = dp(124);
        addView(mResumeChip, resLp);

        // ---- Compact PiP status overlay (shown only while minimized into PiP) ----
        mPipBanner = new LinearLayout(context);
        mPipBanner.setOrientation(LinearLayout.VERTICAL);
        mPipBanner.setGravity(Gravity.CENTER);
        mPipBanner.setPadding(dp(12), dp(10), dp(12), dp(10));
        mPipBanner.setBackgroundColor(0xD8121216);
        mPipBanner.setVisibility(View.GONE);

        mPipTitle = new TextView(context);
        mPipTitle.setTextColor(0xFFF4F4F6);
        mPipTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mPipTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        mPipTitle.setGravity(Gravity.CENTER);
        mPipTitle.setMaxLines(2);
        mPipTitle.setEllipsize(TextUtils.TruncateAt.END);
        mPipBanner.addView(mPipTitle);

        mPipSub = new TextView(context);
        mPipSub.setTextColor(DOT_GOOD);
        mPipSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        mPipSub.setGravity(Gravity.CENTER);
        mPipSub.setPadding(0, dp(4), 0, 0);
        mPipBanner.addView(mPipSub);
        addView(
                mPipBanner,
                new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateBottomInsets());
    }

    public static @Nullable BoneAiOverlayView attachAbove(
            View anchorSibling, Listener listener) {
        if (!(anchorSibling.getParent() instanceof ViewGroup parent)) return null;
        BoneAiOverlayView view = new BoneAiOverlayView(anchorSibling.getContext(), listener);
        parent.addView(
                view,
                parent.indexOfChild(anchorSibling) + 1,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return view;
    }

    public void setRunning(boolean running) {
        if (mRunning == running) return;
        mRunning = running;
        if (running) {
            mResumeChip.setVisibility(View.GONE);
            mPillStack.setVisibility(mInPip ? View.GONE : View.VISIBLE);
            mPipBanner.setVisibility(mInPip ? View.VISIBLE : View.GONE);
            startAuraAnim();
        } else {
            mPillStack.setVisibility(View.GONE);
            mPipBanner.setVisibility(View.GONE);
            stopAuraAnim();
        }
        updateBottomInsets();
        invalidate();
    }

    public void setInPipMode(boolean inPip) {
        mInPip = inPip;
        if (mRunning) {
            mPillStack.setVisibility(inPip ? View.GONE : View.VISIBLE);
            mPipBanner.setVisibility(inPip ? View.VISIBLE : View.GONE);
        } else {
            mPipBanner.setVisibility(View.GONE);
        }
        invalidate();
    }

    public void setShowResumeChip(boolean show) {
        mResumeChip.setVisibility(show && !mRunning && !mInPip ? View.VISIBLE : View.GONE);
        updateBottomInsets();
    }

    public void setStatus(String title, String subtext) {
        mStatusTitle.setText(title);
        mStatusSub.setText(subtext.isEmpty() ? "Tap to inspect CLI" : subtext);
        mPipTitle.setText(title);
        mPipSub.setText("Bone AI · Running");
    }

    public void setPipNotice(String headline, boolean needsUser) {
        if (!mInPip) return;
        mPipTitle.setText(headline);
        mPipSub.setText(needsUser ? "Needs your input — tap to open" : "Done — tap to view");
        mPipSub.setTextColor(needsUser ? DOT_WARN : DOT_GOOD);
        mPipBanner.setVisibility(View.VISIBLE);
    }

    public void resetCliLog() {
        mCliContainer.removeAllViews();
        mCmdCount = 0;
        mCliCount.setText("0 cmds");
        mCliExpanded = false;
        if (mPillStack.getChildCount() > 0) {
            mPillStack.getChildAt(0).setVisibility(View.GONE);
        }
    }

    public void appendCliLog(String command, String outputPreview, int exitCode) {
        mCmdCount++;
        mCliCount.setText(mCmdCount + (mCmdCount == 1 ? " cmd" : " cmds"));

        TextView line = new TextView(getContext());
        line.setTypeface(Typeface.MONOSPACE);
        line.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        line.setTextColor(exitCode == 0 ? 0xFFF4F4F6 : 0xFFFCA5A5);
        line.setText("$ " + command);
        line.setPadding(0, dp(4), 0, 0);
        mCliContainer.addView(line);

        if (!outputPreview.isEmpty()) {
            TextView out = new TextView(getContext());
            out.setTypeface(Typeface.MONOSPACE);
            out.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            out.setTextColor(0xFF9B9BA6);
            out.setText("  " + outputPreview);
            out.setMaxLines(2);
            out.setEllipsize(TextUtils.TruncateAt.END);
            mCliContainer.addView(out);
        }
        if (mCliExpanded) {
            mCliScroll.post(() -> mCliScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    public void showTapRipple(float screenX, float screenY) {
        getLocationOnScreen(mLoc);
        mTapX = screenX - mLoc[0];
        mTapY = screenY - mLoc[1];
        if (mTapAnim != null) mTapAnim.cancel();
        mTapAnim = ValueAnimator.ofFloat(0f, 1f);
        mTapAnim.setDuration(520);
        mTapAnim.setInterpolator(new DecelerateInterpolator());
        mTapAnim.addUpdateListener(
                a -> {
                    mTapProgress = (float) a.getAnimatedValue();
                    invalidate();
                });
        mTapAnim.start();
    }

    public void showScreenshotFlash() {
        if (mFlashAnim != null) mFlashAnim.cancel();
        mFlashAnim = ValueAnimator.ofFloat(0.28f, 0f);
        mFlashAnim.setDuration(220);
        mFlashAnim.addUpdateListener(
                a -> {
                    mFlashAlpha = (float) a.getAnimatedValue();
                    invalidate();
                });
        mFlashAnim.start();
    }

    public void destroy() {
        stopAuraAnim();
        if (mTapAnim != null) mTapAnim.cancel();
        if (mFlashAnim != null) mFlashAnim.cancel();
        if (getParent() instanceof ViewGroup parent) {
            parent.removeView(this);
        }
    }

    private void startAuraAnim() {
        if (mAuraAnim != null && mAuraAnim.isRunning()) return;
        mAuraAnim = ValueAnimator.ofFloat(0f, 1f);
        mAuraAnim.setDuration(1800);
        mAuraAnim.setRepeatMode(ValueAnimator.REVERSE);
        mAuraAnim.setRepeatCount(ValueAnimator.INFINITE);
        mAuraAnim.addUpdateListener(
                a -> {
                    mAuraPhase = (float) a.getAnimatedValue();
                    invalidate();
                });
        mAuraAnim.start();
    }

    private void stopAuraAnim() {
        if (mAuraAnim != null) {
            mAuraAnim.cancel();
            mAuraAnim = null;
        }
    }

    private void updateBottomInsets() {
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(this);
        int nav = insets != null ? insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom : 0;
        int lift = BoneBar.gestureLiftFor(this);
        int bottom = nav + lift + dp(6);
        if (mPillStack.getLayoutParams() instanceof FrameLayout.LayoutParams lp
                && lp.bottomMargin != bottom) {
            lp.bottomMargin = bottom;
            mPillStack.setLayoutParams(lp);
        }
        int resumeBottom = bottom + dp(104);
        if (mResumeChip.getLayoutParams() instanceof FrameLayout.LayoutParams rlp
                && rlp.bottomMargin != resumeBottom) {
            rlp.bottomMargin = resumeBottom;
            mResumeChip.setLayoutParams(rlp);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (mRunning && !mInPip) {
            float w = getWidth();
            float h = getHeight();
            float corner = 24 * mDp;
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
                    && getRootWindowInsets() != null) {
                var rc = getRootWindowInsets().getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT);
                if (rc != null && rc.getRadius() > 0) corner = rc.getRadius();
            }
            // Refined soft monochrome frosted halo hugging the physical display corners.
            mAuraPaint.setStrokeWidth(7 * mDp);
            int glowAlpha = Math.round(24 + 22 * mAuraPhase);
            mAuraPaint.setColor((glowAlpha << 24) | 0x00F4F4F6);
            mBounds.set(3.5f * mDp, 3.5f * mDp, w - 3.5f * mDp, h - 3.5f * mDp);
            canvas.drawRoundRect(mBounds, corner, corner, mAuraPaint);

            mAuraPaint.setStrokeWidth(1.8f * mDp);
            int rimAlpha = Math.round(135 + 75 * mAuraPhase);
            mAuraPaint.setColor((rimAlpha << 24) | 0x00FFFFFF);
            mBounds.set(1f * mDp, 1f * mDp, w - 1f * mDp, h - 1f * mDp);
            canvas.drawRoundRect(mBounds, corner, corner, mAuraPaint);
        }

        if (mTapProgress < 1f && mTapX >= 0f && mTapY >= 0f) {
            float inv = 1f - mTapProgress;
            float outerR = (14f + 28f * mTapProgress) * mDp;
            mRipplePaint.setStyle(Paint.Style.STROKE);
            mRipplePaint.setStrokeWidth(2.2f * mDp);
            mRipplePaint.setColor((Math.round(210 * inv) << 24) | 0x0018181B);
            canvas.drawCircle(mTapX, mTapY, outerR, mRipplePaint);

            float innerR = (10f + 8f * mTapProgress) * mDp;
            mRipplePaint.setStyle(Paint.Style.FILL);
            mRipplePaint.setColor((Math.round(110 * inv) << 24) | 0x00FFFFFF);
            canvas.drawCircle(mTapX, mTapY, innerR, mRipplePaint);
        }

        if (mFlashAlpha > 0.005f) {
            mFlashPaint.setColor(Color.argb(Math.round(255 * mFlashAlpha), 255, 255, 255));
            canvas.drawRect(0, 0, getWidth(), getHeight(), mFlashPaint);
        }
    }

    private int dp(float v) {
        return Math.round(v * mDp);
    }
}
