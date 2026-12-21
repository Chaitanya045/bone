// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.shell;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.chromium.bone.BoneBar;
import org.chromium.bone.motion.BoneMotion;
import org.chromium.bone.ui.BoneIconDrawable;
import org.chromium.bone.ui.BoneIconDrawable.Glyph;
import org.chromium.bone.ui.BoneTheme;
import org.chromium.bone.ui.BoneUiKit;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

/** 54dp bottom dock: frosted glass pill ({@code [ Tabs | • Domain | Nav | ••• ]}) + detached {@code +} circle. */
@NullMarked
public final class BoneDockView extends LinearLayout {
    public static final int LIGHT_GLASS = 0xF4F6F6FA;
    public static final int DARK_GLASS = 0xEE18181E;
    public static final int PRIVATE_GLASS = 0xF01E162C;
    private static final int LIGHT_ICON = 0xFFF5F5F8, DARK_ICON = 0xFF141418;

    public record TabPreview(String label, boolean hasPage, int security, boolean adShieldOn, boolean pinned) {}

    public interface Listener {
        void onNav();
        void onTabs();
        void onPlus();
        void onMenu(View anchor);
        void onDomainTap();
        default boolean onDomainLongPress(View anchor) { return false; }
        default boolean onPlusLongPress(View anchor) { return false; }
    }

    private final float mDp;
    private final LinearLayout mGlassPill;
    private final GradientDrawable mPillBg = new GradientDrawable();
    private final GradientDrawable mPlusBg = BoneUiKit.oval(0, 0, 0);
    private final GradientDrawable mTabsBoxBg = new GradientDrawable();
    private final Paint mLoadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final TextView mTabsLabel;
    private final ImageButton mNavBtn, mMenuBtn, mPlusBtn;
    private final FrameLayout mDomainSlot;
    private final DomainRow mCurRow, mIncRow;
    private final BoneIconDrawable mReloadIc, mStopIc, mFwdIc, mMenuIc, mPlusIc;

    private int mNavState = BoneBar.NAV_RELOAD, mTabCount;
    private int mBasePillColor = LIGHT_GLASS, mIconColor = DARK_ICON;
    private boolean mIncognito, mDarkPill;
    private TabPreview mCurrent = new TabPreview("", false, BoneChromeView.SECURITY_OK, true, false);
    private float mSwipeProgress, mLoadProgress, mLoadAlpha;
    private @Nullable TabPreview mSwipeIncoming;

    public BoneDockView(Context ctx, Listener l) {
        super(ctx);
        mDp = ctx.getResources().getDisplayMetrics().density;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setClipChildren(false);
        setClipToPadding(false);

        int hPx = Math.round(BoneBar.PILL_DP * mDp);
        mGlassPill = new LinearLayout(ctx) {
            @Override public boolean shouldDelayChildPressedState() { return true; }
            @Override protected void dispatchDraw(Canvas c) {
                super.dispatchDraw(c);
                if (mLoadAlpha > 0.01f && mLoadProgress > 0.005f) {
                    mLoadPaint.setColor(mDarkPill ? 0xFFF4F4F8 : 0xFF1A1A22);
                    mLoadPaint.setAlpha(Math.round(mLoadAlpha * (mDarkPill ? 210f : 185f)));
                    float h = 2f * mDp;
                    float padX = 18f * mDp;
                    float avail = Math.max(0f, getWidth() - 2f * padX);
                    c.drawRoundRect(padX, getHeight() - h - mDp, padX + avail * mLoadProgress, getHeight() - mDp, h * 0.5f, h * 0.5f, mLoadPaint);
                }
            }
        };
        mGlassPill.setOrientation(HORIZONTAL);
        mGlassPill.setGravity(Gravity.CENTER_VERTICAL);
        mGlassPill.setClickable(true);
        mGlassPill.setPadding(Math.round(4 * mDp), 0, Math.round(4 * mDp), 0);
        mPillBg.setCornerRadius(100f * mDp);
        mGlassPill.setBackground(mPillBg);
        mGlassPill.setElevation(8f * mDp);
        mGlassPill.setOutlineProvider(BoneUiKit.PILL_OUTLINE);
        mGlassPill.setClipToOutline(true);

        mReloadIc = new BoneIconDrawable(mDp, Glyph.RELOAD, 22f, 1.85f);
        mStopIc = new BoneIconDrawable(mDp, Glyph.CLOSE, 20f, 1.85f);
        mFwdIc = new BoneIconDrawable(mDp, Glyph.CHEVRON_RIGHT, 20f, 2f);
        mMenuIc = new BoneIconDrawable(mDp, Glyph.DOTS_HORIZONTAL, 22f, 1.85f);
        mPlusIc = new BoneIconDrawable(mDp, Glyph.PLUS, 22f, 2.1f);

        int btnW = Math.round(42 * mDp);

        FrameLayout tabsBtn = new FrameLayout(ctx);
        tabsBtn.setBackground(null);
        tabsBtn.setClickable(true);
        tabsBtn.setContentDescription("Tabs");
        tabsBtn.setOnClickListener(v -> l.onTabs());
        mTabsLabel = new TextView(ctx);
        mTabsLabel.setGravity(Gravity.CENTER);
        mTabsLabel.setTypeface(BoneTheme.TYPE_MEDIUM_BOLD);
        mTabsLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        mTabsLabel.setIncludeFontPadding(false);
        mTabsBoxBg.setCornerRadius(4.5f * mDp);
        mTabsLabel.setBackground(mTabsBoxBg);
        int box = Math.round(20 * mDp);
        tabsBtn.addView(mTabsLabel, new FrameLayout.LayoutParams(box, box, Gravity.CENTER));
        tabsBtn.setLayoutParams(BoneUiKit.lp(btnW, -1));

        mNavBtn = iconBtn(ctx, mReloadIc, "Reload", btnW, null);
        mNavBtn.setOnClickListener(v -> l.onNav());
        mMenuBtn = iconBtn(ctx, mMenuIc, "Control Center", btnW, null);
        mMenuBtn.setOnClickListener(l::onMenu);

        mDomainSlot = new FrameLayout(ctx);
        mDomainSlot.setClipChildren(true);
        mDomainSlot.setPadding(Math.round(4 * mDp), 0, Math.round(4 * mDp), 0);
        mDomainSlot.setClickable(true);
        mDomainSlot.setContentDescription("Search or enter address");
        mDomainSlot.setBackground(null);
        mDomainSlot.setOnClickListener(v -> l.onDomainTap());
        mDomainSlot.setOnLongClickListener(v -> l.onDomainLongPress(mGlassPill));

        mCurRow = new DomainRow(ctx);
        mIncRow = new DomainRow(ctx);
        mIncRow.setVisibility(View.GONE);
        mDomainSlot.addView(mCurRow, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        mDomainSlot.addView(mIncRow, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        mDomainSlot.addOnLayoutChangeListener((v, a, b, c, d, e, f, g, h) -> {
            if (mSwipeProgress != 0f || mSwipeIncoming != null) applySwipeTransforms();
        });

        mGlassPill.addView(tabsBtn);
        mGlassPill.addView(mDomainSlot, BoneUiKit.lpWeight(0, -1, 1f));
        mGlassPill.addView(mNavBtn);
        mGlassPill.addView(mMenuBtn);

        LayoutParams glassLp = BoneUiKit.lpWeight(0, hPx, 1f);
        glassLp.setMarginEnd(Math.round(8 * mDp));
        addView(mGlassPill, glassLp);

        mPlusBtn = iconBtn(ctx, mPlusIc, "New tab", hPx, mPlusBg);
        mPlusBtn.setElevation(8f * mDp);
        mPlusBtn.setOutlineProvider(BoneUiKit.OVAL_OUTLINE);
        mPlusBtn.setOnClickListener(v -> l.onPlus());
        mPlusBtn.setOnLongClickListener(l::onPlusLongPress);
        addView(mPlusBtn, BoneUiKit.lp(hPx, hPx));

        setTabCount(0);
        applyColors();
        mCurRow.bind(mCurrent);
    }

    private ImageButton iconBtn(Context ctx, Drawable ic, String desc, int w, @Nullable Drawable bg) {
        ImageButton b = new ImageButton(ctx);
        b.setImageDrawable(ic);
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setContentDescription(desc);
        b.setPadding(0, 0, 0, 0);
        b.setBackground(bg);
        b.setLayoutParams(BoneUiKit.lp(w, -1));
        return b;
    }

    @Override public boolean shouldDelayChildPressedState() { return true; }

    public void clearPressedRipples() {
        mGlassPill.setPressed(false);
        for (int i = 0; i < mGlassPill.getChildCount(); i++) {
            View c = mGlassPill.getChildAt(i);
            c.setPressed(false);
            c.jumpDrawablesToCurrentState();
        }
        mPlusBtn.setPressed(false);
        mPlusBtn.jumpDrawablesToCurrentState();
    }

    public boolean isIncognito() { return mIncognito; }

    public void setNavState(int state, boolean enabled) {
        if (mNavState != state) {
            mNavState = state;
            mNavBtn.setImageDrawable(state == BoneBar.NAV_FORWARD ? mFwdIc
                    : (state == BoneBar.NAV_STOP ? mStopIc : mReloadIc));
            mNavBtn.setContentDescription(state == BoneBar.NAV_FORWARD ? "Forward"
                    : (state == BoneBar.NAV_STOP ? "Stop" : "Reload"));
        }
        mNavBtn.setEnabled(enabled);
        mNavBtn.setImageAlpha(enabled ? 255 : 72);
    }

    public void setTabCount(int count) {
        mTabCount = Math.max(0, count);
        mTabsLabel.setText(mTabCount <= 0 ? "" : (mTabCount > 99 ? ":D" : Integer.toString(mTabCount)));
    }

    public void setDomainState(TabPreview next) {
        if (mCurrent.equals(next)) return;
        mCurrent = next;
        mCurRow.bind(next);
    }

    public void setLoadProgress(float progress, float alpha) {
        if (Math.abs(progress - mLoadProgress) < 0.002f && Math.abs(alpha - mLoadAlpha) < 0.002f) return;
        mLoadProgress = progress;
        mLoadAlpha = alpha;
        mGlassPill.invalidate();
    }

    public void copyStateFrom(BoneDockView other) {
        setThemeColors(other.mBasePillColor, other.mIncognito);
        setTabCount(other.mTabCount);
        setNavState(other.mNavState, other.mNavBtn.isEnabled());
        setDomainState(other.mCurrent);
        setLoadProgress(other.mLoadProgress, other.mLoadAlpha);
    }

    public void setThemeColors(int pillColor, boolean incognito) {
        int glass = incognito ? PRIVATE_GLASS
                : (((pillColor >>> 24) == 0xFF) ? (0xF0000000 | (pillColor & 0x00FFFFFF)) : pillColor);
        int icon = BoneTheme.isDarkColor(glass) ? LIGHT_ICON : DARK_ICON;
        if (mBasePillColor == glass && mIconColor == icon && mIncognito == incognito) return;
        mBasePillColor = glass;
        mIconColor = icon;
        mIncognito = incognito;
        applyColors();
    }

    public Rect glassPillRectOnScreen() {
        int[] loc = new int[2];
        mGlassPill.getLocationOnScreen(loc);
        return new Rect(loc[0], loc[1], loc[0] + mGlassPill.getWidth(), loc[1] + mGlassPill.getHeight());
    }

    public void setSwipePreview(float progress, @Nullable TabPreview incoming) {
        float c = BoneMotion.clamp(progress, -1f, 1f);
        boolean changed = !java.util.Objects.equals(mSwipeIncoming, incoming);
        if (Math.abs(c - mSwipeProgress) < 0.001f && !changed) return;
        mSwipeProgress = c;
        mSwipeIncoming = incoming;
        if (changed && incoming != null) {
            mIncRow.bind(incoming);
            mIncRow.setTextColor(mIconColor);
        }
        applySwipeTransforms();
    }

    private void applySwipeTransforms() {
        float w = Math.max(0f, mDomainSlot.getWidth() - mDomainSlot.getPaddingLeft() - mDomainSlot.getPaddingRight());
        float span = Math.max(1f, w * 0.92f);
        float p = mSwipeProgress, mag = Math.abs(p);
        if (mSwipeIncoming != null && mag > 0.001f) {
            mCurRow.setTranslationX(p * span);
            mCurRow.setAlpha(1f - BoneMotion.smoothstep(0.18f, 0.85f, mag));
            mIncRow.setVisibility(View.VISIBLE);
            mIncRow.setTranslationX((p - Math.signum(p)) * span);
            mIncRow.setAlpha(BoneMotion.smoothstep(0.15f, 0.82f, mag));
        } else {
            mCurRow.setTranslationX(p * span * 0.22f);
            mCurRow.setAlpha(1f);
            mIncRow.setVisibility(View.GONE);
            mIncRow.setTranslationX(0f);
            mIncRow.setAlpha(0f);
        }
    }

    public void refreshAccent() { applyColors(); }

    private void applyColors() {
        mDarkPill = BoneTheme.isDarkColor(mBasePillColor);
        int stroke = mIncognito ? 0x2EA78BFA : (mDarkPill ? 0x1FFFFFFF : 0x1A000000);
        mPillBg.setColor(mBasePillColor);
        mPillBg.setStroke(Math.max(1, Math.round(0.75f * mDp)), stroke);
        mTabsBoxBg.setStroke(Math.max(1, Math.round(1.65f * mDp)), mIconColor);
        mTabsLabel.setTextColor(mIconColor);
        for (BoneIconDrawable ic : new BoneIconDrawable[] {mReloadIc, mStopIc, mFwdIc, mMenuIc}) {
            ic.setColor(mIconColor);
        }
        mCurRow.setTextColor(mIconColor);
        mIncRow.setTextColor(mIconColor);

        Context ctx = getContext();
        mPlusBg.setColor(BoneTheme.buttonFill(ctx, mDarkPill, mIncognito));
        mPlusBg.setStroke(Math.max(1, Math.round(0.75f * mDp)), BoneTheme.buttonStroke(ctx, mDarkPill, mIncognito));
        int plusInk = BoneTheme.iconOnButton(ctx, mDarkPill, mIncognito);
        mPlusIc.setColor(plusInk);
        invalidate();
    }

    private final class DomainRow extends LinearLayout {
        private final View mDot;
        private final GradientDrawable mDotBg = BoneUiKit.oval(0, 0, 0);
        private final ImageView mPin;
        private final TextView mText;
        private final BoneIconDrawable mPinIcon;

        DomainRow(Context ctx) {
            super(ctx);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER);
            mDot = new View(ctx);
            mDot.setBackground(mDotBg);
            int d = Math.round(6 * mDp);
            LayoutParams dLp = BoneUiKit.lp(d, d);
            dLp.setMarginEnd(Math.round(6 * mDp));
            addView(mDot, dLp);

            mPinIcon = new BoneIconDrawable(mDp, Glyph.PIN, 13f, 1.55f);
            mPin = new ImageView(ctx);
            mPin.setImageDrawable(mPinIcon);
            mPin.setScaleType(ImageView.ScaleType.CENTER);
            mPin.setAlpha(0.76f);
            int p = Math.round(14 * mDp);
            LayoutParams pLp = BoneUiKit.lp(p, p);
            pLp.setMarginEnd(Math.round(5 * mDp));
            addView(mPin, pLp);

            mText = BoneUiKit.singleLine(ctx, "", 14f, mIconColor, BoneTheme.TYPE_MEDIUM);
            addView(mText, BoneUiKit.lp(-2, -2));
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int avail = MeasureSpec.getSize(widthMeasureSpec) - getPaddingLeft() - getPaddingRight();
            if (avail > 0) {
                int used = 0;
                if (mDot.getVisibility() != View.GONE) used += Math.round(12 * mDp);
                if (mPin.getVisibility() != View.GONE) used += Math.round(16 * mDp);
                int maxT = Math.max(Math.round(32 * mDp), avail - used);
                if (mText.getMaxWidth() != maxT) mText.setMaxWidth(maxT);
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }

        void setTextColor(int color) {
            mText.setTextColor(color);
            mPinIcon.setColor(color);
        }

        void bind(TabPreview p) {
            mText.setText(p.label().isEmpty() ? "Search" : p.label());
            mText.setAlpha(p.hasPage() ? 0.94f : 0.62f);
            mPin.setVisibility(p.pinned() ? View.VISIBLE : View.GONE);
            // Quiet address bar: only show status dot for actual security warnings or dangerous pages.
            boolean warn = p.hasPage() && p.security() != BoneChromeView.SECURITY_OK;
            mDot.setVisibility(warn ? View.VISIBLE : View.GONE);
            if (warn) {
                BoneTheme th = BoneTheme.of(getContext(), mDarkPill, mIncognito);
                mDotBg.setColor(p.security() == BoneChromeView.SECURITY_DANGEROUS ? th.destructive : th.warning);
            }
        }
    }
}
