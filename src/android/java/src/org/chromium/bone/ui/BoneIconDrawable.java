// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

/** Compact vector {@link Drawable} registry driven by a tiny [-100..100] path-command DSL. */
@NullMarked
public final class BoneIconDrawable extends Drawable {
    /**
     * Commands (space-separated tokens, coords in hundredths of radius):
     * M x y (move), L x y (line), Q cx cy x y (quad), B c1x c1y c2x c2y x y (cubic),
     * Z (close & stroke), F (close & fill), S (stroke path),
     * R l t r b rad (roundRect, rad in coord units), C x y rad (stroke circle),
     * D x y rad (fill dot), A rad startDeg sweepDeg (arc).
     */
    public enum Glyph {
        COPY("R -22 -22 82 82 22 M -38 22 L -66 22 Q -82 22 -82 6 L -82 -66 Q -82 -82 -66 -82 L 6 -82 Q 22 -82 22 -66 L 22 -38 S"),
        SHARE("M 0 12 L 0 -82 S M -46 -36 L 0 -84 46 -36 S M -80 18 L -80 82 80 82 80 18 S"),
        PIN("M 18 -78 L 78 -18 58 2 44 -4 8 32 16 62 0 78 -36 42 -78 84 -42 36 -78 0 -62 -16 -32 -8 4 -44 -2 -58 Z"),
        PIN_FILLED("M 18 -78 L 78 -18 58 2 44 -4 8 32 16 62 0 78 -36 42 -78 84 -42 36 -78 0 -62 -16 -32 -8 4 -44 -2 -58 F"),
        PASTE("R -76 -58 76 84 20 R -36 -84 36 -42 16"),
        RELOAD("A 74 16 314 M 64 -80 L 64 -34 18 -34 S"),
        RESTORE("A 74 164 -314 M -64 -80 L -64 -34 -18 -34 S"),
        BACK_CHEVRON("M 30 -60 L -30 0 30 60 S"),
        CHEVRON_RIGHT("M -30 -60 L 30 0 -30 60 S"),
        CHEVRON_UP("M -56 26 L 0 -30 56 26 S"),
        CHEVRON_DOWN("M -56 -26 L 0 30 56 -26 S"),
        PLUS("M -76 0 L 76 0 S M 0 -76 L 0 76 S"),
        CLOSE("M -68 -68 L 68 68 S M 68 -68 L -68 68 S"),
        PRIVATE("M -88 -10 L 88 -10 S M -60 -10 L -42 -72 0 -58 42 -72 60 -10 S C -42 46 28 C 42 46 28 M -14 46 L 14 46 S"),
        QR("R -82 -82 -20 -20 14 R 20 -82 82 -20 14 R -82 20 -20 82 14 M 20 20 L 82 20 S M 20 82 L 54 82 S M 82 52 L 82 82 S"),
        FIND("C -16 -16 58 M 26 26 L 80 80 S"),
        HISTORY("C 0 0 80 M 0 -46 L 0 0 38 22 S"),
        DOWNLOADS("M 0 -82 L 0 26 S M -46 -18 L 0 30 46 -18 S M -80 34 L -80 82 80 82 80 34 S"),
        SETTINGS("M -82 -46 L 82 -46 S M -82 46 L 82 46 S D -30 -46 22 D 30 46 22"),
        SHIELD("M 0 -86 L 74 -54 70 10 Q 54 66 0 88 Q -54 66 -70 10 L -74 -54 Z M -32 0 L -8 24 34 -22 S"),
        MOON("M 8 -82 B -72 -74 -100 12 -42 68 B 4 102 64 74 74 22 B 16 42 -36 -8 8 -82 Z"),
        DESKTOP("R -86 -72 86 32 20 M 0 32 L 0 72 S M -44 72 L 44 72 S"),
        DOTS_VERTICAL("D 0 -62 19 D 0 0 19 D 0 62 19"),
        DOTS_HORIZONTAL("D -62 0 19 D 0 0 19 D 62 0 19"),
        CHECK("M -66 2 L -18 48 68 -44 S"),
        REFINE("M 56 56 L -56 -56 S M -56 16 L -56 -56 16 -56 S"),
        EDIT("M -74 74 L -62 24 36 -74 74 -36 -24 62 Z M 18 -56 L 56 -18 S"),
        GLOBE("C 0 0 78 M -78 0 L 78 0 S M 0 -78 Q 42 0 0 78 S M 0 -78 Q -42 0 0 78 S"),
        TAB_SWITCH("M -72 0 L 72 0 S M 24 -48 L 72 0 24 48 S");

        final String[] tokens;
        Glyph(String dsl) { tokens = dsl.split(" "); }
    }

    private final Glyph mGlyph;
    private final int mSizePx;
    private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mPath = new Path();
    private final RectF mRect = new RectF();
    private int mAlpha = 255;

    public BoneIconDrawable(float dp, Glyph glyph, float sizeDp, float strokeDp) {
        mGlyph = glyph;
        mSizePx = Math.round(sizeDp * dp);
        mStroke.setStyle(Paint.Style.STROKE);
        mStroke.setStrokeWidth(strokeDp * dp);
        mStroke.setStrokeCap(Paint.Cap.ROUND);
        mStroke.setStrokeJoin(Paint.Join.ROUND);
        mFill.setStyle(Paint.Style.FILL);
    }

    public BoneIconDrawable setColor(int color) {
        mStroke.setColor(color);
        mFill.setColor(color);
        if (mAlpha != 255) {
            int eff = (mStroke.getAlpha() * mAlpha) / 255;
            mStroke.setAlpha(eff);
            mFill.setAlpha(eff);
        }
        invalidateSelf();
        return this;
    }

    @Override public int getIntrinsicWidth() { return mSizePx; }
    @Override public int getIntrinsicHeight() { return mSizePx; }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        float s = Math.min(b.width(), b.height());
        if (s <= 0f) return;
        float cx = b.exactCenterX(), cy = b.exactCenterY(), r = s * 0.36f / 100f;
        String[] t = mGlyph.tokens;
        int i = 0;
        while (i < t.length) {
            switch (t[i++]) {
                case "M":
                    mPath.reset();
                    mPath.moveTo(cx + r * f(t[i++]), cy + r * f(t[i++]));
                    break;
                case "L":
                    while (i + 1 < t.length && isNum(t[i])) {
                        mPath.lineTo(cx + r * f(t[i++]), cy + r * f(t[i++]));
                    }
                    break;
                case "Q":
                    mPath.quadTo(
                            cx + r * f(t[i++]), cy + r * f(t[i++]),
                            cx + r * f(t[i++]), cy + r * f(t[i++]));
                    break;
                case "B":
                    mPath.cubicTo(
                            cx + r * f(t[i++]), cy + r * f(t[i++]),
                            cx + r * f(t[i++]), cy + r * f(t[i++]),
                            cx + r * f(t[i++]), cy + r * f(t[i++]));
                    break;
                case "S": c.drawPath(mPath, mStroke); break;
                case "Z": mPath.close(); c.drawPath(mPath, mStroke); break;
                case "F": mPath.close(); c.drawPath(mPath, mFill); break;
                case "R": {
                    mRect.set(
                            cx + r * f(t[i++]), cy + r * f(t[i++]),
                            cx + r * f(t[i++]), cy + r * f(t[i++]));
                    float rad = r * f(t[i++]);
                    c.drawRoundRect(mRect, rad, rad, mStroke);
                    break;
                }
                case "C":
                    c.drawCircle(cx + r * f(t[i++]), cy + r * f(t[i++]), r * f(t[i++]), mStroke);
                    break;
                case "D": {
                    float x = cx + r * f(t[i++]), y = cy + r * f(t[i++]);
                    c.drawCircle(x, y, Math.max(1f, r * f(t[i++])), mFill);
                    break;
                }
                case "A": {
                    float rad = r * f(t[i++]);
                    mRect.set(cx - rad, cy - rad, cx + rad, cy + rad);
                    c.drawArc(mRect, f(t[i++]), f(t[i++]), false, mStroke);
                    break;
                }
            }
        }
    }

    private static float f(String s) { return Float.parseFloat(s); }
    private static boolean isNum(String s) { char c = s.charAt(0); return c == '-' || (c >= '0' && c <= '9'); }

    @Override
    public void setAlpha(int a) {
        mAlpha = Math.max(0, Math.min(255, a));
        mStroke.setAlpha(mAlpha);
        mFill.setAlpha(mAlpha);
        invalidateSelf();
    }

    @Override public void setColorFilter(@Nullable ColorFilter cf) {
        mStroke.setColorFilter(cf); mFill.setColorFilter(cf); invalidateSelf();
    }
    @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
