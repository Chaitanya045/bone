// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.TypedArray;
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
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

/**
 * Bone v3's Unified 54dp Floating Glass Dock:
 * {@code [ Tabs | • Domain | Reload/Fwd | ••• ]} + detached 54dp Vermilion {@code +} circle
 * (Violet in Private mode).
 *
 * <p>Replaces v2's two-tier stacked URL-pill-above-dock layout, reclaiming ~46dp of vertical
 * viewport while keeping every daily control inside one thumb arc. Swiping up on {@code +}
 * triggers the zero-delay Scan QR bubble in {@link BoneChromeView}.
 */
@NullMarked
final class BoneDockView extends LinearLayout {
    static final int GLASS_ALPHA = 0xD8;
    static final int LIGHT_GLASS = (GLASS_ALPHA << 24) | 0x00F8F8FC;
    static final int DARK_GLASS = (GLASS_ALPHA << 24) | 0x0018181E;
    static final int PRIVATE_GLASS = (0xE0 << 24) | 0x001E162C;

    static final int ACCENT_BONE = 0xFFE8612D;
    static final int ACCENT_PRIVATE = 0xFF8B5CF6;

    private static final int LIGHT_ICON = 0xFFF5F5F8;
    private static final int DARK_ICON = 0xFF141418;
    private static final int SHIELD_ON_DOT = 0xFF22C55E;
    private static final int SHIELD_OFF_DOT = 0xFFF59E0B;
    private static final int WARNING_COLOR = 0xFFFBBF24;
    private static final int DANGER_COLOR = 0xFFEF4444;

    /** Lightweight snapshot of an adjacent tab's domain capsule for 1:1 horizontal swipe slides. */
    static final class TabPreview {
        final String label;
        final boolean hasPage;
        final int security;
        final boolean adShieldOn;
        final boolean pinned;

        TabPreview(
                String label,
                boolean hasPage,
                int security,
                boolean adShieldOn,
                boolean pinned) {
            this.label = label;
            this.hasPage = hasPage;
            this.security = security;
            this.adShieldOn = adShieldOn;
            this.pinned = pinned;
        }
    }

    interface Listener {
        void onNav();

        boolean onNavLongPress(View anchor);

        void onTabs();

        boolean onTabsLongPress(View anchor);

        void onPlus();

        boolean onPlusLongPress(View anchor);

        void onScan();

        void onMenu(View anchor);

        boolean onMenuLongPress(View anchor);

        void onDomainTap();

        boolean onDomainLongPress(View anchor);
    }

    private final float mDp;
    private final GlassPillLayout mGlassPill;
    private final GradientDrawable mPillBase = new GradientDrawable();
    private final GradientDrawable mPillSheen =
            new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] {0x40FFFFFF, Color.TRANSPARENT});
    private final GradientDrawable mPlusBg = new GradientDrawable();
    private final GradientDrawable mPlusSheen =
            new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] {0x28FFFFFF, Color.TRANSPARENT});

    private final ImageButton mTabsButton;
    private final FrameLayout mDomainSlot;
    private final DomainRow mCurrentRow;
    private final DomainRow mIncomingRow;
    private final ImageButton mNavButton;
    private final ImageButton mMenuButton;
    private final ImageButton mPlusButton;
    private final RippleDrawable mPlusRipple;
    private final RippleDrawable mTabsRipple;
    private final RippleDrawable mDomainRipple;
    private final RippleDrawable mNavRipple;
    private final RippleDrawable mMenuRipple;

    private final TabsIcon mTabsIcon;
    private final DockIcon mNavIcon;
    private final DockIcon mMenuIcon;
    private final DockIcon mPlusIcon;

    private int mBasePillColor = LIGHT_GLASS;
    private int mBaseIconColor = DARK_ICON;
    private boolean mIncognito;
    private boolean mAdShieldOn = true;
    private boolean mPinned;
    private boolean mHasPage;
    private int mSecurity = BoneChromeView.SECURITY_OK;
    private String mDomain = "";
    private int mCurrentIconColor = DARK_ICON;
    private boolean mCurrentDarkPill;

    // 1:1 horizontal tab-swipe slide state inside mDomainSlot.
    private float mSwipeProgress;
    private @Nullable TabPreview mSwipeIncoming;

    // Integrated loading progress line drawn along the bottom of mGlassPill.
    private float mLoadProgress;
    private float mLoadAlpha;

    BoneDockView(Context context, Listener listener) {
        super(context);
        mDp = context.getResources().getDisplayMetrics().density;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setClipChildren(false);
        setClipToPadding(false);

        int heightPx = Math.round(BoneBar.PILL_DP * mDp);
        int gapPx = Math.round(8 * mDp);

        // Main frosted glass pill: [ Tabs | • Domain | Reload/Fwd | ••• ].
        mGlassPill = new GlassPillLayout(context);
        mGlassPill.setOrientation(HORIZONTAL);
        mGlassPill.setGravity(Gravity.CENTER_VERTICAL);
        mGlassPill.setClickable(true);
        mGlassPill.setPadding(Math.round(4 * mDp), 0, Math.round(4 * mDp), 0);

        mPillBase.setCornerRadius(100 * mDp);
        mPillSheen.setCornerRadius(100 * mDp);
        mGlassPill.setBackground(new LayerDrawable(new GradientDrawable[] {mPillBase, mPillSheen}));
        mGlassPill.setElevation(10f * mDp);
        mGlassPill.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        int h = view.getHeight();
                        outline.setRoundRect(0, 0, view.getWidth(), h, h / 2f);
                    }
                });

        mTabsIcon = new TabsIcon(mDp);
        mNavIcon = new DockIcon(mDp, DockIcon.NAV);
        mMenuIcon = new DockIcon(mDp, DockIcon.MENU);
        mPlusIcon = new DockIcon(mDp, DockIcon.PLUS);

        int btnW = Math.round(42 * mDp);
        mTabsButton = makeIconButton(context, mTabsIcon, "Tabs", btnW);
        mNavButton = makeIconButton(context, mNavIcon, "Reload", btnW);
        mMenuButton = makeIconButton(context, mMenuIcon, "Control Center", btnW);

        mTabsButton.setOnClickListener(v -> listener.onTabs());
        mTabsButton.setOnLongClickListener(v -> listener.onTabsLongPress(v));
        mNavButton.setOnClickListener(v -> listener.onNav());
        mNavButton.setOnLongClickListener(v -> listener.onNavLongPress(v));
        mMenuButton.setOnClickListener(v -> listener.onMenu(v));
        mMenuButton.setOnLongClickListener(v -> listener.onMenuLongPress(v));

        mTabsRipple = makePillRipple(true);
        mTabsButton.setBackground(mTabsRipple);
        mNavRipple = makePillRipple(true);
        mNavButton.setBackground(mNavRipple);
        mMenuRipple = makePillRipple(true);
        mMenuButton.setBackground(mMenuRipple);

        // Clipped center domain capsule slot hosting outgoing & incoming sliding rows.
        mDomainSlot = new FrameLayout(context);
        mDomainSlot.setClipChildren(true);
        mDomainSlot.setClipToPadding(true);
        mDomainSlot.setPadding(Math.round(4 * mDp), 0, Math.round(4 * mDp), 0);
        mDomainSlot.setClickable(true);
        mDomainSlot.setContentDescription("Search or enter address");
        mDomainRipple = makePillRipple(false);
        mDomainSlot.setBackground(mDomainRipple);
        mDomainSlot.setOnClickListener(v -> listener.onDomainTap());
        mDomainSlot.setOnLongClickListener(v -> listener.onDomainLongPress(mGlassPill));

        mCurrentRow = new DomainRow(context, mDp);
        mIncomingRow = new DomainRow(context, mDp);
        mIncomingRow.setVisibility(View.GONE);
        mDomainSlot.addView(
                mCurrentRow,
                new FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));
        mDomainSlot.addView(
                mIncomingRow,
                new FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));
        mDomainSlot.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (mSwipeProgress != 0f || mSwipeIncoming != null) {
                        applySwipeTransforms();
                    }
                });

        mGlassPill.addView(mTabsButton);
        mGlassPill.addView(mDomainSlot, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        mGlassPill.addView(mNavButton);
        mGlassPill.addView(mMenuButton);

        LayoutParams glassLp = new LayoutParams(0, heightPx, 1f);
        glassLp.setMarginEnd(gapPx);
        addView(mGlassPill, glassLp);

        // Detached 54dp frosted Glass / custom-accent "+" circle button
        // (tap = New Tab Search, swipe up = Scan QR, long-press = quick new-tab menu).
        mPlusButton = new ImageButton(context);
        mPlusButton.setImageDrawable(mPlusIcon);
        mPlusButton.setScaleType(ImageView.ScaleType.CENTER);
        mPlusButton.setContentDescription("New tab · Swipe up to scan QR");
        mPlusButton.setTooltipText("New tab · Swipe up to scan QR");
        mPlusButton.setPadding(0, 0, 0, 0);
        mPlusBg.setShape(GradientDrawable.OVAL);
        mPlusSheen.setShape(GradientDrawable.OVAL);
        LayerDrawable plusLayers = new LayerDrawable(new GradientDrawable[] {mPlusBg, mPlusSheen});
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.WHITE);
        mPlusRipple = new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), plusLayers, mask);
        mPlusButton.setBackground(mPlusRipple);
        mPlusButton.setElevation(10f * mDp);
        mPlusButton.setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setOval(0, 0, view.getWidth(), view.getHeight());
                    }
                });
        mPlusButton.setOnClickListener(v -> listener.onPlus());
        mPlusButton.setOnLongClickListener(v -> listener.onPlusLongPress(v));

        addView(mPlusButton, new LayoutParams(heightPx, heightPx));

        applyColors();
        syncDomainUi();
    }

    private ImageButton makeIconButton(
            Context context, Drawable icon, String description, int widthPx) {
        ImageButton button = new ImageButton(context);
        button.setImageDrawable(icon);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setContentDescription(description);
        button.setTooltipText(description);
        button.setPadding(0, 0, 0, 0);
        button.setLayoutParams(new LayoutParams(widthPx, LayoutParams.MATCH_PARENT));
        return button;
    }

    private RippleDrawable makePillRipple(boolean circular) {
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(circular ? GradientDrawable.OVAL : GradientDrawable.RECTANGLE);
        if (!circular) mask.setCornerRadius(100f * mDp);
        mask.setColor(Color.WHITE);
        return new RippleDrawable(ColorStateList.valueOf(0x28FFFFFF), null, mask);
    }

    boolean isIncognito() {
        return mIncognito;
    }

    void setNavState(int state, boolean enabled) {
        if (mNavIcon.setNavState(state)) {
            String label =
                    state == BoneBar.NAV_FORWARD
                            ? "Forward"
                            : state == BoneBar.NAV_STOP ? "Stop" : "Reload";
            mNavButton.setContentDescription(label);
            mNavButton.setTooltipText(label);
            mNavButton.invalidate();
        }
        mNavButton.setEnabled(enabled);
        mNavButton.setImageAlpha(enabled ? 255 : 72);
    }

    void setTabCount(int count) {
        if (mTabsIcon.setCount(count)) {
            mTabsButton.setContentDescription(
                    count == 1 ? "1 open tab" : count + " open tabs");
            mTabsButton.invalidate();
        }
    }

    void setDomainState(
            String label, boolean hasPage, int security, boolean adShieldOn, boolean pinned) {
        if (label.equals(mDomain)
                && hasPage == mHasPage
                && security == mSecurity
                && adShieldOn == mAdShieldOn
                && pinned == mPinned) {
            return;
        }
        mDomain = label;
        mHasPage = hasPage;
        mSecurity = security;
        mAdShieldOn = adShieldOn;
        mPinned = pinned;
        syncDomainUi();
    }

    void setLoadProgress(float progress, float alpha) {
        if (Math.abs(progress - mLoadProgress) < 0.002f && Math.abs(alpha - mLoadAlpha) < 0.002f) {
            return;
        }
        mLoadProgress = progress;
        mLoadAlpha = alpha;
        mGlassPill.invalidate();
    }

    void setThemeColors(int pillColor, boolean incognito) {
        int glass = incognito ? PRIVATE_GLASS : ((GLASS_ALPHA << 24) | (pillColor & 0x00FFFFFF));
        int iconColor = isDark(glass) ? LIGHT_ICON : DARK_ICON;
        if (mBasePillColor == glass && mBaseIconColor == iconColor && mIncognito == incognito) {
            return;
        }
        mBasePillColor = glass;
        mBaseIconColor = iconColor;
        mIncognito = incognito;
        applyColors();
    }

    /** Returns true if (x, y) in this view's parent coordinates lands on the detached "+" circle. */
    boolean isPointOnPlusInParent(float parentX, float parentY) {
        if (getVisibility() != View.VISIBLE || getAlpha() < 0.3f) return false;
        float lx = parentX - getLeft() - getTranslationX();
        float ly = parentY - getTop() - getTranslationY();
        float slop = 6 * mDp;
        return lx >= mPlusButton.getLeft() - slop
                && lx <= mPlusButton.getRight() + slop
                && ly >= mPlusButton.getTop() - slop
                && ly <= mPlusButton.getBottom() + slop;
    }

    Rect glassPillRectOnScreen() {
        int[] loc = new int[2];
        mGlassPill.getLocationOnScreen(loc);
        return new Rect(
                loc[0], loc[1], loc[0] + mGlassPill.getWidth(), loc[1] + mGlassPill.getHeight());
    }

    View menuAnchor() {
        return mMenuButton;
    }

    View tabsAnchor() {
        return mTabsButton;
    }

    void setSwipePreview(float progress, @Nullable TabPreview incoming) {
        float clamped = Math.max(-1f, Math.min(1f, progress));
        boolean incomingChanged = mSwipeIncoming != incoming;
        if (Math.abs(clamped - mSwipeProgress) < 0.001f && !incomingChanged) {
            return;
        }
        mSwipeProgress = clamped;
        mSwipeIncoming = incoming;
        if (incomingChanged && incoming != null) {
            mIncomingRow.bind(
                    incoming.label,
                    incoming.hasPage,
                    incoming.security,
                    incoming.adShieldOn,
                    incoming.pinned);
            mIncomingRow.setTextColor(mCurrentIconColor);
        }
        applySwipeTransforms();
    }

    private void applySwipeTransforms() {
        float slotW = mDomainSlot.getWidth();
        if (slotW <= 0f) slotW = Math.max(1f, 160f * mDp);
        float p = mSwipeProgress;
        if (Math.abs(p) < 0.001f && mSwipeIncoming == null) {
            mCurrentRow.setTranslationX(0f);
            mCurrentRow.setAlpha(1f);
            mIncomingRow.setVisibility(View.GONE);
            mIncomingRow.setTranslationX(0f);
            mIncomingRow.setAlpha(0f);
            return;
        }
        if (mSwipeIncoming == null) {
            // Rubber-band edge feedback at first/last tab, matching ToolbarSwipeLayout's edge pull.
            float ap = Math.min(1f, Math.abs(p));
            float decel = 1f - (1f - ap) * (1f - ap);
            mCurrentRow.setTranslationX(Math.signum(p) * decel * slotW * 0.24f);
            mCurrentRow.setAlpha(1f);
            mIncomingRow.setVisibility(View.GONE);
            return;
        }
        float ap = Math.abs(p);
        float sign = p >= 0f ? 1f : -1f;
        mCurrentRow.setTranslationX(p * slotW);
        mCurrentRow.setAlpha(Math.max(0f, Math.min(1f, 1f - ap * 1.15f)));
        mIncomingRow.setVisibility(View.VISIBLE);
        mIncomingRow.setTranslationX((p - sign) * slotW);
        mIncomingRow.setAlpha(Math.max(0f, Math.min(1f, ap * 1.35f - 0.1f)));
    }

    private void syncDomainUi() {
        mCurrentRow.bind(mDomain, mHasPage, mSecurity, mAdShieldOn, mPinned);
    }

    void refreshAccent() {
        applyColors();
    }

    private void applyColors() {
        Context context = getContext();
        int pill = mBasePillColor;
        int icon = mBaseIconColor;
        boolean darkPill = isDark(pill);

        mPillBase.setColor(pill);
        mPillBase.setStroke(
                Math.max(1, Math.round(0.85f * mDp)),
                mIncognito ? 0x48A78BFA : (darkPill ? 0x24FFFFFF : 0x28000000));
        mPillSheen.setColors(
                new int[] {darkPill ? 0x20FFFFFF : 0x52FFFFFF, Color.TRANSPARENT});

        int plusFill = BoneAccent.buttonFill(context, darkPill, mIncognito);
        int plusStroke = BoneAccent.buttonStroke(context, darkPill, mIncognito);
        int plusSheenTop = BoneAccent.buttonSheenTop(context, darkPill, mIncognito);
        int plusInk = BoneAccent.iconOnButton(context, darkPill, mIncognito);
        mPlusBg.setColor(plusFill);
        mPlusBg.setStroke(Math.max(1, Math.round(0.85f * mDp)), plusStroke);
        mPlusSheen.setColors(new int[] {plusSheenTop, Color.TRANSPARENT});
        mPlusIcon.setColor(plusInk);
        boolean lightGlassPlus = !darkPill && !mIncognito && BoneAccent.isGlass(context);
        mPlusRipple.setColor(ColorStateList.valueOf(lightGlassPlus ? 0x22000000 : 0x33FFFFFF));
        mPlusButton.invalidate();

        ColorStateList pillRippleColor =
                ColorStateList.valueOf(darkPill ? 0x2AFFFFFF : 0x1E000000);
        mTabsRipple.setColor(pillRippleColor);
        mDomainRipple.setColor(pillRippleColor);
        mNavRipple.setColor(pillRippleColor);
        mMenuRipple.setColor(pillRippleColor);

        int pinAccent = BoneAccent.highlight(context, darkPill, mIncognito);
        mCurrentRow.setPinColor(pinAccent);
        mIncomingRow.setPinColor(pinAccent);

        if (icon != mCurrentIconColor || darkPill != mCurrentDarkPill) {
            mCurrentIconColor = icon;
            mCurrentDarkPill = darkPill;
            mTabsIcon.setColor(icon);
            mNavIcon.setColor(icon);
            mMenuIcon.setColor(icon);
            mCurrentRow.setTextColor(icon);
            mIncomingRow.setTextColor(icon);
            mTabsButton.invalidate();
            mNavButton.invalidate();
            mMenuButton.invalidate();
        }
        mGlassPill.invalidate();
        invalidate();
    }

    static boolean isDark(int color) {
        double lum =
                0.2126 * Color.red(color) + 0.7152 * Color.green(color) + 0.0722 * Color.blue(color);
        return lum < 128.0;
    }

    // ---------------------------------------------------------------------------------------
    // Single domain capsule row (shield dot + pin badge + domain label).

    private static final class DomainRow extends LinearLayout {
        private final View mShieldDot;
        private final GradientDrawable mDotBg = new GradientDrawable();
        private final ImageView mPinBadge;
        private final PinGlyph mPinGlyph;
        private final TextView mDomainText;

        DomainRow(Context context, float dp) {
            super(context);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER);

            mDotBg.setShape(GradientDrawable.OVAL);
            mShieldDot = new View(context);
            mShieldDot.setBackground(mDotBg);
            int dotSize = Math.round(6 * dp);
            LayoutParams dotLp = new LayoutParams(dotSize, dotSize);
            dotLp.setMarginEnd(Math.round(6 * dp));
            addView(mShieldDot, dotLp);

            mPinGlyph = new PinGlyph(dp);
            mPinBadge = new ImageView(context);
            mPinBadge.setImageDrawable(mPinGlyph);
            mPinBadge.setVisibility(View.GONE);
            int pinSize = Math.round(12 * dp);
            LayoutParams pinLp = new LayoutParams(pinSize, pinSize);
            pinLp.setMarginEnd(Math.round(5 * dp));
            addView(mPinBadge, pinLp);

            mDomainText = new TextView(context);
            mDomainText.setTextColor(DARK_ICON);
            mDomainText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            mDomainText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            mDomainText.setSingleLine(true);
            mDomainText.setEllipsize(TextUtils.TruncateAt.START);
            mDomainText.setGravity(Gravity.CENTER);
            addView(
                    mDomainText,
                    new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        }

        void setTextColor(int color) {
            mDomainText.setTextColor(color);
        }

        void setPinColor(int color) {
            mPinGlyph.setColor(color);
            mPinBadge.invalidate();
        }

        void bind(String label, boolean hasPage, int security, boolean adShieldOn, boolean pinned) {
            boolean showEmpty = !hasPage || label.isEmpty();
            mDomainText.setText(showEmpty ? "Search" : label);
            mDomainText.setAlpha(showEmpty ? 0.56f : 1f);
            boolean isHost = !showEmpty && label.indexOf(' ') < 0 && label.indexOf('/') < 0;
            mDomainText.setEllipsize(
                    isHost ? TextUtils.TruncateAt.START : TextUtils.TruncateAt.END);

            if (showEmpty) {
                mShieldDot.setVisibility(View.GONE);
                mPinBadge.setVisibility(View.GONE);
            } else {
                mShieldDot.setVisibility(View.VISIBLE);
                int dotColor =
                        security == BoneChromeView.SECURITY_DANGEROUS
                                ? DANGER_COLOR
                                : security == BoneChromeView.SECURITY_WARNING
                                        ? WARNING_COLOR
                                        : (adShieldOn ? SHIELD_ON_DOT : SHIELD_OFF_DOT);
                mDotBg.setColor(dotColor);
                mPinBadge.setVisibility(pinned ? View.VISIBLE : View.GONE);
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Glass pill container that draws the integrated bottom loading bar.

    private final class GlassPillLayout extends LinearLayout {
        private final Paint mProgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mClipPath = new Path();
        private final RectF mBounds = new RectF();

        GlassPillLayout(Context context) {
            super(context);
            setWillNotDraw(false);
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            if (mLoadAlpha <= 0.01f) return;
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;

            canvas.save();
            mBounds.set(0, 0, w, h);
            mClipPath.rewind();
            mClipPath.addRoundRect(mBounds, h / 2f, h / 2f, Path.Direction.CW);
            canvas.clipPath(mClipPath);

            float pad = 16 * mDp;
            float trackW = Math.max(0f, w - 2 * pad);
            float fillW = trackW * Math.max(0.06f, Math.min(1f, mLoadProgress));
            float barH = Math.max(2f, 2.2f * mDp);
            mProgPaint.setStyle(Paint.Style.FILL);
            int progColor = BoneAccent.highlight(getContext(), mCurrentDarkPill, mIncognito);
            mProgPaint.setColor(progColor);
            mProgPaint.setAlpha(Math.round(((progColor >>> 24) & 0xFF) * mLoadAlpha));
            canvas.drawRoundRect(
                    pad, h - barH - 1.5f * mDp, pad + fillW, h - 1.5f * mDp, barH / 2f, barH / 2f,
                    mProgPaint);
            canvas.restore();
        }
    }

    // ---------------------------------------------------------------------------------------
    // Uniform 1.85dp vector drawables.

    private static final class PinGlyph extends Drawable {
        private final float mDp;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();

        PinGlyph(float dp) {
            mDp = dp;
            mPaint.setColor(0xE6F4F4F8);
            mPaint.setStyle(Paint.Style.FILL);
        }

        void setColor(int color) {
            mPaint.setColor(color);
            invalidateSelf();
        }

        @Override
        public void draw(Canvas c) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            float d = mDp;
            mPath.rewind();
            mPath.moveTo(cx - 2.6f * d, cy - 4.6f * d);
            mPath.lineTo(cx + 2.6f * d, cy - 4.6f * d);
            mPath.lineTo(cx + 1.8f * d, cy - 1.0f * d);
            mPath.lineTo(cx + 3.8f * d, cy + 1.5f * d);
            mPath.lineTo(cx + 0.8f * d, cy + 1.5f * d);
            mPath.lineTo(cx, cy + 5.2f * d);
            mPath.lineTo(cx - 0.8f * d, cy + 1.5f * d);
            mPath.lineTo(cx - 3.8f * d, cy + 1.5f * d);
            mPath.lineTo(cx - 1.8f * d, cy - 1.0f * d);
            mPath.close();
            c.drawPath(mPath, mPaint);
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(@Nullable ColorFilter filter) {}

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class DockIcon extends Drawable {
        static final int NAV = 0;
        static final int PLUS = 1;
        static final int MENU = 2;

        private final float mDp;
        private final int mType;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();
        private final Path mPath = new Path();
        private int mColor = DARK_ICON;
        private int mAlpha = 255;
        private int mNavState = BoneBar.NAV_RELOAD;

        DockIcon(float dp, int type) {
            mDp = dp;
            mType = type;
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setColor(int color) {
            mColor = color;
            invalidateSelf();
        }

        boolean setNavState(int state) {
            if (mNavState == state) return false;
            mNavState = state;
            invalidateSelf();
            return true;
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round(24 * mDp);
        }

        @Override
        public int getIntrinsicHeight() {
            return Math.round(24 * mDp);
        }

        private int withAlpha(int color) {
            int base = (color >>> 24) & 0xFF;
            int out = (base * mAlpha) / 255;
            return (out << 24) | (color & 0x00FFFFFF);
        }

        @Override
        public void draw(Canvas c) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            float d = mDp;
            mPaint.setColor(withAlpha(mColor));

            if (mType == PLUS) {
                mPaint.setStyle(Paint.Style.STROKE);
                mPaint.setStrokeWidth(2.1f * d);
                float arm = 7.4f * d;
                c.drawLine(cx - arm, cy, cx + arm, cy, mPaint);
                c.drawLine(cx, cy - arm, cx, cy + arm, mPaint);
                return;
            }

            if (mType == MENU) {
                // Crisp horizontal 3-dot ellipsis matching v3 unified glass dock.
                mPaint.setStyle(Paint.Style.FILL);
                float r = 1.75f * d;
                float step = 5.6f * d;
                c.drawCircle(cx - step, cy, r, mPaint);
                c.drawCircle(cx, cy, r, mPaint);
                c.drawCircle(cx + step, cy, r, mPaint);
                return;
            }

            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(1.85f * d);
            if (mNavState == BoneBar.NAV_STOP) {
                float a = 5.6f * d;
                c.drawLine(cx - a, cy - a, cx + a, cy + a, mPaint);
                c.drawLine(cx + a, cy - a, cx - a, cy + a, mPaint);
            } else if (mNavState == BoneBar.NAV_FORWARD) {
                float half = 6.5f * d;
                float head = 4.6f * d;
                c.drawLine(cx - half, cy, cx + half, cy, mPaint);
                mPath.rewind();
                mPath.moveTo(cx + half - head, cy - head);
                mPath.lineTo(cx + half, cy);
                mPath.lineTo(cx + half - head, cy + head);
                c.drawPath(mPath, mPaint);
            } else {
                float r = 7.0f * d;
                mRect.set(cx - r, cy - r, cx + r, cy + r);
                c.drawArc(mRect, 15f, 315f, false, mPaint);
                double rad = Math.toRadians(-30.0);
                float tx = cx + (float) (r * Math.cos(rad));
                float ty = cy + (float) (r * Math.sin(rad));
                float barb = 3.7f * d;
                mPath.rewind();
                mPath.moveTo(tx, ty - barb);
                mPath.lineTo(tx, ty);
                mPath.lineTo(tx - barb, ty);
                c.drawPath(mPath, mPaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            mAlpha = alpha;
            invalidateSelf();
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter filter) {}

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Crisp rounded squircle tab-count icon. */
    private static final class TabsIcon extends Drawable {
        private final float mDp;
        private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();
        private int mColor = DARK_ICON;
        private int mAlpha = 255;
        private int mCount;

        TabsIcon(float dp) {
            mDp = dp;
            mStroke.setStyle(Paint.Style.STROKE);
            mStroke.setStrokeWidth(1.85f * dp);
            mText.setTextAlign(Paint.Align.CENTER);
            mText.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        }

        void setColor(int color) {
            mColor = color;
            invalidateSelf();
        }

        boolean setCount(int count) {
            if (mCount == count) return false;
            mCount = count;
            invalidateSelf();
            return true;
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round(24 * mDp);
        }

        @Override
        public int getIntrinsicHeight() {
            return Math.round(24 * mDp);
        }

        @Override
        public void draw(Canvas c) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            float half = 7.8f * mDp;
            int outAlpha = (((mColor >>> 24) & 0xFF) * mAlpha) / 255;
            int color = (outAlpha << 24) | (mColor & 0x00FFFFFF);

            mStroke.setColor(color);
            mRect.set(cx - half, cy - half, cx + half, cy + half);
            c.drawRoundRect(mRect, 4.6f * mDp, 4.6f * mDp, mStroke);

            if (mCount <= 0) return;
            String label = mCount > 99 ? "99+" : Integer.toString(mCount);
            mText.setColor(color);
            mText.setTextSize((label.length() >= 3 ? 7.5f : label.length() == 2 ? 9.5f : 11.2f) * mDp);
            Paint.FontMetrics fm = mText.getFontMetrics();
            float baseline = cy - (fm.ascent + fm.descent) / 2f;
            c.drawText(label, cx, baseline, mText);
        }

        @Override
        public void setAlpha(int alpha) {
            mAlpha = alpha;
            invalidateSelf();
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter filter) {}

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
