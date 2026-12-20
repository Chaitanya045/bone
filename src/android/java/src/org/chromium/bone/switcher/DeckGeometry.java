// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.switcher;

import static org.chromium.bone.motion.BoneMotion.clamp;
import static org.chromium.bone.motion.BoneMotion.clamp01;
import static org.chromium.bone.motion.BoneMotion.lerp;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** Pure-Java geometry, hit-testing, dock-lift, domain-slide, and thumbnail planner for Recent Tabs. */
@NullMarked
public final class DeckGeometry {
    public static final float PROTO_WIDTH = 390f;
    public static final int INVALID_TAB_ID = -1;

    public record FrameMetrics(
            float width, float height, float pageTop, float pageHeight, float s, float s1,
            float targetScale, float baseScale, float radius, float originX, float bandCenterY, float unit) {}

    public record CardPose(
            int index, float d, float absD, float x, float y,
            float scaleX, float scaleY, float alpha, float dimAlpha) {}

    public record DomainSlideResult(int baseTabId, int incomingTabId, float progress) {}

    public record DockMotionResult(float sw, float cardBottomDeltaY, float cardScale, float followX) {}

    private DeckGeometry() {}

    public static float computeUnit(float w, float h) {
        float shortSide = Math.min(w, h);
        return Math.max(1f, shortSide > 0f ? shortSide : w) / PROTO_WIDTH;
    }

    public static FrameMetrics computeFrame(
            float w, float h, float contentOffsetPx, float bottomControlsH, float bottomChromeH, float rawSw) {
        float unit = computeUnit(w, h);
        float pageTop = Math.max(0f, contentOffsetPx);
        float pageH = Math.max(1f, h - pageTop - bottomControlsH);
        float s = clamp(rawSw, -0.06f, 1.1f);
        float s1 = clamp01(s);
        float topChrome = pageTop + 52f * unit;
        float availH = Math.max(96f * unit, h - topChrome - bottomChromeH - 44f * unit);
        float targetScale = clamp(availH / Math.max(1f, pageH), w > h ? 0.30f : 0.48f, 0.72f);
        return new FrameMetrics(
                w, h, pageTop, pageH, s, s1, targetScale, 1f - (1f - targetScale) * s,
                28f * s1 * unit, w * 0.5f, topChrome + availH * 0.5f, unit);
    }

    public static @Nullable CardPose computeCardPose(
            FrameMetrics f, int index, float cardShift, float cardLift, float deckPos, float bucketOffsetX) {
        float d = (index + cardShift) - deckPos;
        if (d < -5.2f || d > 2.6f) return null;
        float stackX, depthScale, dimAlpha;
        if (d >= 0f) {
            stackX = d * (f.width * f.targetScale + 16f * f.unit);
            depthScale = 1f;
            dimAlpha = 0f;
        } else {
            float ld = -d;
            stackX = -(float) (154f * (1.0 - Math.exp(-ld * 0.76)) + 15f * ld) * f.unit;
            depthScale = (float) Math.pow(0.945, ld);
            dimAlpha = clamp(ld * 0.14f, 0f, 0.48f) * f.s1;
        }
        float cx = lerp(d * (f.width + 14f * f.unit), stackX, f.s1);
        float sc = lerp(1f, depthScale, f.s1) * f.baseScale;
        float x = f.originX + cx - f.width * sc * 0.5f + bucketOffsetX;
        float y = lerp(f.pageTop, f.bandCenterY - f.pageHeight * sc * 0.5f, f.s1) + cardLift * f.unit;
        float alpha = (cardLift < 0f ? Math.max(0f, 1f + cardLift / 520f) : 1f)
                * (d < -3.4f ? Math.max(0f, 1f - (-d - 3.4f) / 1.8f) : 1f);
        return alpha <= 0.01f ? null : new CardPose(index, d, Math.abs(d), x, y, sc, sc, alpha, dimAlpha);
    }

    public static int hitTestCard(
            FrameMetrics f, int count, float[] shifts, float[] lifts,
            float deckPos, float bucketOffsetX, float tx, float ty, int fallback) {
        for (int i = count - 1; i >= 0; i--) {
            CardPose p = computeCardPose(f, i, shifts[i], lifts[i], deckPos, bucketOffsetX);
            if (p != null && tx >= p.x && tx <= p.x + f.width * p.scaleX && ty >= p.y && ty <= p.y + f.pageHeight * p.scaleY) {
                return p.index;
            }
        }
        return count <= 0 ? -1 : fallback;
    }

    public static @Nullable DomainSlideResult computeDomainSlide(
            int[] tabIds, float pos, int openTabId, boolean settlingNoBarDrag) {
        int n = tabIds.length;
        if (n == 0) return null;
        if (openTabId != INVALID_TAB_ID && settlingNoBarDrag) {
            int oi = -1;
            for (int i = 0; i < n; i++) if (tabIds[i] == openTabId) { oi = i; break; }
            if (oi < 0 || Math.abs(pos - oi) < 0.015f || (oi == 0 && pos <= 0f) || (oi == n - 1 && pos >= n - 1)) {
                return new DomainSlideResult(openTabId, INVALID_TAB_ID, 0f);
            }
        }
        if (pos < 0f) return new DomainSlideResult(tabIds[0], INVALID_TAB_ID, clamp01(-pos));
        if (pos > n - 1) return new DomainSlideResult(tabIds[n - 1], INVALID_TAB_ID, -clamp01(pos - (n - 1)));
        int anchor = Math.max(0, Math.min(n - 1, Math.round(pos)));
        float diff = pos - anchor;
        if (Math.abs(diff) < 0.002f) return new DomainSlideResult(tabIds[anchor], INVALID_TAB_ID, 0f);
        int nb = diff > 0f ? anchor + 1 : anchor - 1;
        return new DomainSlideResult(tabIds[anchor], nb >= 0 && nb < n ? tabIds[nb] : INVALID_TAB_ID, -diff);
    }

    public static DockMotionResult computeDockMotion(
            FrameMetrics f, float frontLiftUnits, boolean frontClosing, float followX) {
        float sc = 1f - (1f - f.targetScale) * f.s1;
        float ch = f.pageHeight * sc;
        float cb = lerp(f.pageTop, f.bandCenterY - 0.5f * ch, f.s1) + ch;
        return new DockMotionResult(f.s1, (cb - (f.pageTop + f.pageHeight)) + (frontClosing ? 0f : frontLiftUnits * f.unit), sc, followX);
    }

    public static List<Integer> planThumbnails(int[] tabIds, List<CardPose> poses, float deckPos, int maxSlots) {
        LinkedHashSet<Integer> wanted = new LinkedHashSet<>();
        if (!poses.isEmpty()) {
            List<CardPose> sorted = new ArrayList<>(poses);
            sorted.sort((a, b) -> Float.compare(a.absD, b.absD));
            for (CardPose p : sorted) wanted.add(tabIds[p.index]);
        }
        if (tabIds.length > 0) {
            int front = Math.max(0, Math.min(tabIds.length - 1, Math.round(deckPos)));
            for (int d = 1; d <= 2; d++) {
                if (front - d >= 0) wanted.add(tabIds[front - d]);
                if (front + d < tabIds.length) wanted.add(tabIds[front + d]);
            }
        }
        List<Integer> list = new ArrayList<>(wanted);
        return list.size() > maxSlots ? new ArrayList<>(list.subList(0, maxSlots)) : list;
    }
}
