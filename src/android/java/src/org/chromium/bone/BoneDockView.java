// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

/**
 * Bone's standalone five-button monochrome frosted liquid-glass bottom dock:
 * Reload/Stop/Forward · Tab Count · "+" (new-tab search) · QR Scan · Menu.
 *
 * <p>Drawn as a plain native Android ViewGroup inside {@link BoneChromeView} over full-bleed
 * edge-to-edge web content. Every icon uses uniform 1.85dp rounded-stroke vector geometry on a
 * clean 24dp optical grid, with zero loud accent colours clashing against websites.
 */
@NullMarked
final class BoneDockView extends LinearLayout {
    private static final float BUTTON_DP = 60f;
    private static final int GLASS_ALPHA = 0xCE;
    static final int LIGHT_GLASS = (GLASS_ALPHA << 24) | 0x00F6F6F9;
    static final int DARK_GLASS = (GLASS_ALPHA << 24) | 0x0016161A;
    private static final int SWITCHER_PILL = 0xE618181D;
    private static final int LIGHT_ICON = 0xFFF4F4F6;
    private static final int DARK_ICON = 0xFF18181B;

    interface Listener {
        void onNav();

        void onTabs();

        boolean onTabsLongPress(View anchor);

        void onPlus();

        boolean onPlusLongPress(View anchor);

        void onScan();

        void onMenu(View anchor);
    }

    private final float mDp;
    private final GradientDrawable mPillBase = new GradientDrawable();
    private final GradientDrawable mPillSheen =
            new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] {0x38FFFFFF, Color.TRANSPARENT});
    private final ImageButton mNavButton;
    private final ImageButton mTabsButton;
    private final ImageButton mPlusButton;
    private final ImageButton mScanButton;
    private final ImageButton mMenuButton;

    private final DockIcon mNavIcon;
    private final TabsIcon mTabsIcon;
    private final DockIcon mPlusIcon;
    private final DockIcon mScanIcon;
    private final DockIcon mMenuIcon;

    private int mBasePillColor = LIGHT_GLASS;
    private int mBaseIconColor = DARK_ICON;
    private float mSwitcherBlend;
    private int mCurrentIconColor = DARK_ICON;
    private boolean mCurrentDarkPill;

    BoneDockView(Context context, Listener listener) {
        super(context);
        mDp = context.getResources().getDisplayMetrics().density;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setClickable(true);

        mPillBase.setCornerRadius(100 * mDp);
        mPillSheen.setCornerRadius(100 * mDp);
        setBackground(new LayerDrawable(new GradientDrawable[] {mPillBase, mPillSheen}));
        setElevation(10f * mDp);
        setOutlineProvider(
                new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        int h = view.getHeight();
                        outline.setRoundRect(0, 0, view.getWidth(), h, h / 2f);
                    }
                });

        mNavIcon = new DockIcon(mDp, DockIcon.NAV);
        mTabsIcon = new TabsIcon(mDp);
        mPlusIcon = new DockIcon(mDp, DockIcon.PLUS);
        mScanIcon = new DockIcon(mDp, DockIcon.SCAN);
        mMenuIcon = new DockIcon(mDp, DockIcon.MENU);

        mNavButton = makeButton(context, mNavIcon, "Reload");
        mTabsButton = makeButton(context, mTabsIcon, "Tabs");
        mPlusButton = makeButton(context, mPlusIcon, "Search in a new tab");
        mScanButton = makeButton(context, mScanIcon, "Scan QR code");
        mMenuButton = makeButton(context, mMenuIcon, "More options");

        mNavButton.setOnClickListener(v -> listener.onNav());
        mTabsButton.setOnClickListener(v -> listener.onTabs());
        mTabsButton.setOnLongClickListener(v -> listener.onTabsLongPress(v));
        mPlusButton.setOnClickListener(v -> listener.onPlus());
        mPlusButton.setOnLongClickListener(v -> listener.onPlusLongPress(v));
        mScanButton.setOnClickListener(v -> listener.onScan());
        mMenuButton.setOnClickListener(v -> listener.onMenu(v));

        addSpacer(context, 0.5f);
        addView(mNavButton);
        addSpacer(context, 1f);
        addView(mTabsButton);
        addSpacer(context, 1f);
        addView(mPlusButton);
        addSpacer(context, 1f);
        addView(mScanButton);
        addSpacer(context, 1f);
        addView(mMenuButton);
        addSpacer(context, 0.5f);

        applyColors();
    }

    private void addSpacer(Context context, float weight) {
        View spacer = new View(context);
        spacer.setLayoutParams(new LayoutParams(0, 1, weight));
        spacer.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(spacer);
    }

    private ImageButton makeButton(Context context, Drawable icon, String description) {
        ImageButton button = new ImageButton(context);
        button.setImageDrawable(icon);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setContentDescription(description);
        button.setTooltipText(description);
        button.setPadding(0, 0, 0, 0);
        TypedArray ta =
                context.obtainStyledAttributes(
                        new int[] {android.R.attr.selectableItemBackgroundBorderless});
        button.setBackground(ta.getDrawable(0));
        ta.recycle();
        button.setLayoutParams(
                new LayoutParams(Math.round(BUTTON_DP * mDp), LayoutParams.MATCH_PARENT));
        return button;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int available = MeasureSpec.getSize(widthMeasureSpec);
        if (available > 0) {
            int maxButton = Math.round(BUTTON_DP * mDp);
            int buttonW = Math.min(maxButton, available / 5);
            updateButtonWidth(mNavButton, buttonW);
            updateButtonWidth(mTabsButton, buttonW);
            updateButtonWidth(mPlusButton, buttonW);
            updateButtonWidth(mScanButton, buttonW);
            updateButtonWidth(mMenuButton, buttonW);
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    private static void updateButtonWidth(View button, int width) {
        ViewGroup.LayoutParams lp = button.getLayoutParams();
        if (lp != null && lp.width != width) lp.width = width;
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

    void setAiEnabled(boolean enabled) {
        int mode = enabled ? DockIcon.AI : DockIcon.SCAN;
        if (mScanIcon.setType(mode)) {
            String label = enabled ? "AI Agent" : "Scan QR code";
            mScanButton.setContentDescription(label);
            mScanButton.setTooltipText(label);
            mScanButton.invalidate();
        }
    }

    /**
     * Sets the monochrome frosted glass surface; icon contrast is always derived from the resolved
     * surface itself so light-on-light or dark-on-dark icons can never occur.
     */
    void setThemeColors(int pillColor) {
        int glass = (GLASS_ALPHA << 24) | (pillColor & 0x00FFFFFF);
        int iconColor = isDark(glass) ? LIGHT_ICON : DARK_ICON;
        if (mBasePillColor == glass && mBaseIconColor == iconColor) return;
        mBasePillColor = glass;
        mBaseIconColor = iconColor;
        applyColors();
    }

    /** Smoothly blends dock styling toward the dark card switcher (0 = page, 1 = switcher). */
    void setSwitcherBlend(float sw) {
        float clamped = Math.max(0f, Math.min(1f, sw));
        if (Math.abs(clamped - mSwitcherBlend) < 0.002f) return;
        mSwitcherBlend = clamped;
        applyColors();
    }

    View menuAnchor() {
        return mMenuButton;
    }

    View tabsAnchor() {
        return mTabsButton;
    }

    /** Creates a clean 24dp monochrome QR-scan icon for the + long-press menu. */
    static Drawable makeScanMenuIcon(Context context) {
        float dp = context.getResources().getDisplayMetrics().density;
        DockIcon icon = new DockIcon(dp, DockIcon.SCAN);
        boolean dark =
                (context.getResources().getConfiguration().uiMode
                                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                        == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        icon.setColor(dark ? LIGHT_ICON : DARK_ICON, dark);
        return icon;
    }

    private void applyColors() {
        int pill = lerpColor(mBasePillColor, SWITCHER_PILL, mSwitcherBlend);
        int icon = lerpColor(mBaseIconColor, LIGHT_ICON, mSwitcherBlend);
        boolean darkPill = isDark(pill);

        mPillBase.setColor(pill);
        mPillBase.setStroke(
                Math.max(1, Math.round(1f * mDp)),
                darkPill ? 0x2CFFFFFF : 0x20000000);
        mPillSheen.setColors(
                new int[] {darkPill ? 0x1CFFFFFF : 0x48FFFFFF, Color.TRANSPARENT});

        if (icon != mCurrentIconColor || darkPill != mCurrentDarkPill) {
            mCurrentIconColor = icon;
            mCurrentDarkPill = darkPill;
            mNavIcon.setColor(icon, darkPill);
            mTabsIcon.setColor(icon);
            mPlusIcon.setColor(icon, darkPill);
            mScanIcon.setColor(icon, darkPill);
            mMenuIcon.setColor(icon, darkPill);
            mNavButton.invalidate();
            mTabsButton.invalidate();
            mPlusButton.invalidate();
            mScanButton.invalidate();
            mMenuButton.invalidate();
        }
        invalidate();
    }

    static boolean isDark(int color) {
        double lum =
                0.2126 * Color.red(color) + 0.7152 * Color.green(color) + 0.0722 * Color.blue(color);
        return lum < 128.0;
    }

    static int lerpColor(int a, int b, float t) {
        int aa = (a >>> 24) & 0xFF, ba = (b >>> 24) & 0xFF;
        int ar = (a >>> 16) & 0xFF, br = (b >>> 16) & 0xFF;
        int ag = (a >>> 8) & 0xFF, bg = (b >>> 8) & 0xFF;
        int ab = a & 0xFF, bb = b & 0xFF;
        return ((Math.round(aa + (ba - aa) * t) & 0xFF) << 24)
                | ((Math.round(ar + (br - ar) * t) & 0xFF) << 16)
                | ((Math.round(ag + (bg - ag) * t) & 0xFF) << 8)
                | (Math.round(ab + (bb - ab) * t) & 0xFF);
    }

    // ---------------------------------------------------------------------------------------
    // Minimalist rounded-stroke vector drawables (uniform 1.85dp optical grid).

    private static final class DockIcon extends Drawable {
        static final int NAV = 0;
        static final int PLUS = 1;
        static final int SCAN = 2;
        static final int MENU = 3;
        static final int AI = 4;

        private final float mDp;
        private int mType;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();
        private final Path mPath = new Path();
        private int mColor = DARK_ICON;
        private boolean mDarkPill;
        private int mAlpha = 255;
        private int mNavState = BoneBar.NAV_RELOAD;

        DockIcon(float dp, int type) {
            mDp = dp;
            mType = type;
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setColor(int color, boolean darkPill) {
            mColor = color;
            mDarkPill = darkPill;
            invalidateSelf();
        }

        boolean setNavState(int state) {
            if (mNavState == state) return false;
            mNavState = state;
            invalidateSelf();
            return true;
        }

        boolean setType(int type) {
            if (mType == type) return false;
            mType = type;
            invalidateSelf();
            return true;
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round((mType == PLUS ? 46 : 24) * mDp);
        }

        @Override
        public int getIntrinsicHeight() {
            return Math.round((mType == PLUS ? 38 : 24) * mDp);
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
            float stroke = 1.85f * d;

            if (mType == PLUS) {
                // Subtle monochrome frosted capsule anchoring the centre "+" without bright colour.
                float hw = 23f * d;
                float hh = 19f * d;
                mRect.set(cx - hw, cy - hh, cx + hw, cy + hh);
                mPaint.setStyle(Paint.Style.FILL);
                mPaint.setColor(withAlpha(mDarkPill ? 0x1EFFFFFF : 0x12000000));
                c.drawRoundRect(mRect, hh, hh, mPaint);

                mPaint.setStyle(Paint.Style.STROKE);
                mPaint.setStrokeWidth(Math.max(1f, 0.85f * d));
                mPaint.setColor(withAlpha(mDarkPill ? 0x28FFFFFF : 0x16000000));
                c.drawRoundRect(mRect, hh, hh, mPaint);

                mPaint.setStrokeWidth(2.0f * d);
                mPaint.setColor(withAlpha(mColor));
                float arm = 6.5f * d;
                c.drawLine(cx - arm, cy, cx + arm, cy, mPaint);
                c.drawLine(cx, cy - arm, cx, cy + arm, mPaint);
                return;
            }

            mPaint.setColor(withAlpha(mColor));
            mPaint.setStrokeWidth(stroke);

            if (mType == NAV) {
                mPaint.setStyle(Paint.Style.STROKE);
                if (mNavState == BoneBar.NAV_STOP) {
                    float a = 5.8f * d;
                    c.drawLine(cx - a, cy - a, cx + a, cy + a, mPaint);
                    c.drawLine(cx + a, cy - a, cx - a, cy + a, mPaint);
                } else if (mNavState == BoneBar.NAV_FORWARD) {
                    // Clean Lucide-style right arrow.
                    float half = 6.8f * d;
                    float head = 4.8f * d;
                    c.drawLine(cx - half, cy, cx + half, cy, mPaint);
                    mPath.rewind();
                    mPath.moveTo(cx + half - head, cy - head);
                    mPath.lineTo(cx + half, cy);
                    mPath.lineTo(cx + half - head, cy + head);
                    c.drawPath(mPath, mPaint);
                } else {
                    // Clean Lucide rotate-cw: 315-degree clockwise arc from +15 deg to -30 deg
                    // (2 o'clock) with crisp axis-aligned UP/LEFT arrowhead barbs.
                    float r = 7.4f * d;
                    mRect.set(cx - r, cy - r, cx + r, cy + r);
                    c.drawArc(mRect, 15f, 315f, false, mPaint);
                    double rad = Math.toRadians(-30.0);
                    float tx = cx + (float) (r * Math.cos(rad));
                    float ty = cy + (float) (r * Math.sin(rad));
                    float barb = 3.9f * d;
                    mPath.rewind();
                    mPath.moveTo(tx, ty - barb);
                    mPath.lineTo(tx, ty);
                    mPath.lineTo(tx - barb, ty);
                    c.drawPath(mPath, mPaint);
                }
            } else if (mType == SCAN) {
                // Sleek Lucide scan-line: 4 crisp rounded corner brackets + subtle centre beam.
                mPaint.setStyle(Paint.Style.STROKE);
                float o = 7.5f * d;
                float leg = 3.8f * d;
                float cr = 2.6f * d;
                drawCorner(c, cx - o, cy - o, 1, 1, leg, cr);
                drawCorner(c, cx + o, cy - o, -1, 1, leg, cr);
                drawCorner(c, cx - o, cy + o, 1, -1, leg, cr);
                drawCorner(c, cx + o, cy + o, -1, -1, leg, cr);

                // Subtle horizontal scan beam across middle.
                mPaint.setStrokeWidth(1.5f * d);
                int beamAlpha = Math.round(((mColor >>> 24) & 0xFF) * mAlpha * 0.55f / 255f);
                mPaint.setColor((beamAlpha << 24) | (mColor & 0x00FFFFFF));
                c.drawLine(cx - 4.8f * d, cy, cx + 4.8f * d, cy, mPaint);
            } else if (mType == AI) {
                // Minimalist monochrome 4-point sparkle + subtle orbital dot matching Bone's 1.85dp grid.
                mPaint.setStyle(Paint.Style.STROKE);
                float r = 8.4f * d;
                float k = 2.5f * d;
                mPath.rewind();
                mPath.moveTo(cx, cy - r);
                mPath.lineTo(cx + k, cy - k);
                mPath.lineTo(cx + r, cy);
                mPath.lineTo(cx + k, cy + k);
                mPath.lineTo(cx, cy + r);
                mPath.lineTo(cx - k, cy + k);
                mPath.lineTo(cx - r, cy);
                mPath.lineTo(cx - k, cy - k);
                mPath.close();
                c.drawPath(mPath, mPaint);

                mPaint.setStyle(Paint.Style.FILL);
                c.drawCircle(cx + 6.8f * d, cy - 6.8f * d, 1.35f * d, mPaint);
            } else if (mType == MENU) {
                // Crisp 3-dot vertical ellipsis.
                mPaint.setStyle(Paint.Style.FILL);
                float r = 1.6f * d;
                float step = 5.4f * d;
                c.drawCircle(cx, cy - step, r, mPaint);
                c.drawCircle(cx, cy, r, mPaint);
                c.drawCircle(cx, cy + step, r, mPaint);
            }
        }

        private void drawCorner(
                Canvas c, float x, float y, int dx, int dy, float leg, float r) {
            mPath.rewind();
            mPath.moveTo(x, y + dy * (r + leg));
            mPath.lineTo(x, y + dy * r);
            mPath.quadTo(x, y, x + dx * r, y);
            mPath.lineTo(x + dx * (r + leg), y);
            c.drawPath(mPath, mPaint);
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

    /** Crisp rounded squircle tab-count icon with optically centred medium-bold numeral. */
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
