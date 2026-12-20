// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.motion;

import org.chromium.build.annotations.NullMarked;

/** Pure-Java motion primitives: spring physics, sliding-window velocity, curves, and sheet math. */
@NullMarked
public final class BoneMotion {
    public static final float SPRING_K = 230f;
    public static final float SPRING_Z = 0.9f;
    private static final float SPRING_D = (float) (2.0 * SPRING_Z * Math.sqrt(SPRING_K));
    private static final float MAX_DT_SEC = 0.05f;
    private static final int SUBSTEPS = 3;

    public static final int RELEASE_REST = 0;
    public static final int RELEASE_EXPAND = 1;
    public static final int RELEASE_DISMISS = 2;

    private BoneMotion() {}

    public static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public static float clamp01(float v) {
        return v < 0f ? 0f : Math.min(v, 1f);
    }

    public static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    public static float smoothstep(float e0, float e1, float x) {
        if (e1 == e0) return x < e0 ? 0f : 1f;
        float t = clamp01((x - e0) / (e1 - e0));
        return t * t * (3f - 2f * t);
    }

    public static float easeOutQuad(float t) {
        float c = clamp01(t);
        return 1f - (1f - c) * (1f - c);
    }

    public static int argbLerp(int a, int b, float t) {
        float u = clamp01(t);
        int al = Math.round(((a >>> 24) & 0xFF) + (((b >>> 24) & 0xFF) - ((a >>> 24) & 0xFF)) * u);
        int r = Math.round(((a >>> 16) & 0xFF) + (((b >>> 16) & 0xFF) - ((a >>> 16) & 0xFF)) * u);
        int g = Math.round(((a >>> 8) & 0xFF) + (((b >>> 8) & 0xFF) - ((a >>> 8) & 0xFF)) * u);
        int bl = Math.round((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * u);
        return (al << 24) | (r << 16) | (g << 8) | bl;
    }

    /** 1D damped harmonic spring (K=230, Z=0.9) with 3x substep stability and tail snap. */
    public static final class Spring {
        private final float mPosEps, mVelEps;
        private float mPos, mVel, mTarget;

        public Spring(float initial, float posEps) {
            this(initial, posEps, posEps * 4f);
        }

        public Spring(float initial, float posEps, float velEps) {
            mPos = mTarget = initial;
            mPosEps = posEps;
            mVelEps = velEps;
        }

        public float pos() { return mPos; }
        public float vel() { return mVel; }
        public float target() { return mTarget; }

        public boolean atRest() {
            return Math.abs(mTarget - mPos) < mPosEps && Math.abs(mVel) < mVelEps;
        }

        public void set(float v) { mPos = mTarget = v; mVel = 0f; }
        public void to(float target) { mTarget = target; }
        public void to(float target, float vel) { mTarget = target; mVel = vel; }
        public void shift(float delta) { mPos += delta; mTarget += delta; }

        public void advance(float dtSec) {
            float dt = Math.min(Math.max(dtSec, 0f), MAX_DT_SEC);
            if (dt == 0f) return;
            float h = dt / SUBSTEPS;
            for (int i = 0; i < SUBSTEPS; i++) {
                float a = -SPRING_K * (mPos - mTarget) - SPRING_D * mVel;
                mVel += a * h;
                mPos += mVel * h;
            }
            if (atRest()) {
                mPos = mTarget;
                mVel = 0f;
            }
        }
    }

    /** Frame-rate independent sliding-window pointer velocity estimator (units/sec). */
    public static final class Vel {
        private static final int CAP = 12;
        private final long mWindowMs;
        private final float[] mV = new float[CAP];
        private final long[] mT = new long[CAP];
        private int mHead, mCount;

        public Vel(long windowMs) {
            mWindowMs = windowMs;
        }

        public void reset() { mHead = mCount = 0; }

        public void add(float value, long timeMs) {
            mV[mHead] = value;
            mT[mHead] = timeMs;
            mHead = (mHead + 1) % CAP;
            if (mCount < CAP) mCount++;
        }

        public float velocity() {
            if (mCount < 2) return 0f;
            int latest = (mHead - 1 + CAP) % CAP;
            long tEnd = mT[latest];
            float vEnd = mV[latest];
            int oldest = latest;
            for (int i = 1; i < mCount; i++) {
                int idx = (latest - i + CAP) % CAP;
                if (tEnd - mT[idx] > mWindowMs) break;
                oldest = idx;
            }
            long dt = tEnd - mT[oldest];
            return dt >= 8L ? (vEnd - mV[oldest]) * 1000f / dt : 0f;
        }
    }

    /** Visual pose for a 1-stage or 2-stage dock-anchored modal sheet. */
    public record SheetPose(
            float translationY, float scrimAlpha, float cardAlpha, float contentAlpha,
            float expandProgress) {}

    public static SheetPose computeSheetPose(
            float sheetY, float maxExpandPx, float closedY, float restHeightPx,
            boolean dockAnchored, boolean dismissPending) {
        float y = sheetY;
        if (y < -maxExpandPx) y = -maxExpandPx;
        else if (!dismissPending && y > closedY) y = closedY + (y - closedY) * 0.12f;

        float expand = maxExpandPx > 0f ? clamp01(-y / maxExpandPx) : 0f;
        float progress = clamp01(1f - Math.max(0f, y) / Math.max(1f, dockAnchored ? closedY : restHeightPx));
        float cardAlpha = dockAnchored ? smoothstep(0.02f, 0.24f, progress) : 1f;
        float contentAlpha = dockAnchored ? smoothstep(0.20f, 0.45f, progress) : 1f;
        return new SheetPose(y + maxExpandPx, progress, cardAlpha, contentAlpha, expand);
    }

    public static int resolveSheetRelease(
            float sheetY, float velY, float maxExpandPx, float dismissDistPx, float dp) {
        return resolveSheetRelease(sheetY, velY, maxExpandPx, dismissDistPx, false, dp);
    }

    public static int resolveSheetRelease(
            float sheetY, float velY, float maxExpandPx, float dismissDistPx,
            boolean expanded, float dp) {
        float projected = sheetY + velY * 0.14f;
        if (expanded && maxExpandPx > 0f) {
            if (projected > dismissDistPx * 0.85f || velY > 750f * dp) return RELEASE_DISMISS;
            if (projected > -maxExpandPx * 0.65f || velY > 300f * dp) return RELEASE_REST;
            return RELEASE_EXPAND;
        }
        if (projected > dismissDistPx || velY > 450f * dp) return RELEASE_DISMISS;
        if (maxExpandPx > 0f && (projected < -maxExpandPx * 0.35f || velY < -500f * dp)) {
            return RELEASE_EXPAND;
        }
        return RELEASE_REST;
    }

    public static boolean isSheetDismissComplete(
            float sheetY, float closedY, boolean atRest, boolean dockAnchored, float dp) {
        return atRest || sheetY >= closedY - (dockAnchored ? 1.5f : 12f) * dp;
    }
}
