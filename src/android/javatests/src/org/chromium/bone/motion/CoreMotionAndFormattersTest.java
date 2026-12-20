// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.motion;

import static org.chromium.bone.TestRunner.assertEquals;
import static org.chromium.bone.TestRunner.assertFalse;
import static org.chromium.bone.TestRunner.assertFloatEquals;
import static org.chromium.bone.TestRunner.assertTrue;

import org.chromium.bone.TestRunner.Test;
import org.chromium.bone.ui.BoneFormatters;

import java.time.ZoneId;
import java.time.ZonedDateTime;

public final class CoreMotionAndFormattersTest {
    @Test
    public void springConvergesAndClampsLargeDt() {
        BoneMotion.Spring s = new BoneMotion.Spring(0f, 0.001f);
        s.to(1f);
        assertFalse(s.atRest(), "spring active");
        s.advance(2.0f);
        assertTrue(s.pos() > 0f && s.pos() < 1.5f, "clamped hitch stable");
        for (int i = 0; i < 120; i++) s.advance(1f / 60f);
        assertTrue(s.atRest(), "settled within 2s");
        assertFloatEquals(1f, s.pos(), 0.0001f, "settled position");
    }

    @Test
    public void springPreservesVelocityOnInterrupt() {
        BoneMotion.Spring s = new BoneMotion.Spring(0f, 0.001f);
        s.to(100f);
        for (int i = 0; i < 6; i++) s.advance(1f / 60f);
        float velBefore = s.vel();
        assertTrue(velBefore > 0f, "moving positive");
        s.to(0f);
        assertFloatEquals(velBefore, s.vel(), 0.0001f, "retains velocity");
    }

    @Test
    public void velocityTrackerMeasuresConstantMotion() {
        BoneMotion.Vel v = new BoneMotion.Vel(90L);
        for (int t = 0; t <= 120; t += 15) v.add(t * 2.0f, t);
        assertFloatEquals(2000f, v.velocity(), 1f, "windowed velocity");
    }

    @Test
    public void sheetPoseAndSingleMotionDismiss() {
        BoneMotion.SheetPose closed = BoneMotion.computeSheetPose(800f, 200f, 800f, 900f, true, false);
        assertFloatEquals(0f, closed.scrimAlpha(), 0.001f, "closed scrim");
        assertFloatEquals(0f, closed.cardAlpha(), 0.001f, "card hidden at dock");
        assertFloatEquals(0f, closed.contentAlpha(), 0.001f, "content hidden at dock");

        BoneMotion.SheetPose early = BoneMotion.computeSheetPose(680f, 200f, 800f, 900f, true, false);
        assertTrue(early.cardAlpha() > 0f, "card blooming at 15%");
        assertFloatEquals(0f, early.contentAlpha(), 0.001f, "content hidden below 20%");

        BoneMotion.SheetPose rest = BoneMotion.computeSheetPose(0f, 200f, 800f, 900f, true, false);
        assertFloatEquals(1f, rest.cardAlpha(), 0.001f, "card full at rest");
        assertFloatEquals(1f, rest.contentAlpha(), 0.001f, "content full at rest");
        assertFloatEquals(0f, rest.expandProgress(), 0.001f, "unexpanded at rest");

        assertEquals(BoneMotion.RELEASE_DISMISS,
                BoneMotion.resolveSheetRelease(-120f, 4000f, 200f, 250f, true, 2.625f), "single-motion dismiss");
        assertEquals(BoneMotion.RELEASE_REST,
                BoneMotion.resolveSheetRelease(-110f, 400f, 200f, 250f, true, 2.625f), "gentle drag from expanded collapses");
    }

    @Test
    public void cleanHostStripsWwwAndScheme() {
        assertEquals("en.wikipedia.org", BoneFormatters.cleanHost("https://en.wikipedia.org/wiki/A"), "wiki");
        assertEquals("github.com", BoneFormatters.cleanHost("https://www.github.com/tnfssc/bone"), "www strip");
        assertEquals("example.com", BoneFormatters.cleanHost("WWW.example.com:8443/path?q=1"), "case www");
        assertEquals("", BoneFormatters.cleanHost("   "), "blank");
    }

    @Test
    public void dateBucketHandlesNewYearBoundary() {
        ZoneId z = ZoneId.systemDefault();
        long now = ZonedDateTime.of(2027, 1, 1, 10, 0, 0, 0, z).toInstant().toEpochMilli();
        long dec31 = ZonedDateTime.of(2026, 12, 31, 22, 0, 0, 0, z).toInstant().toEpochMilli();
        long dec28 = ZonedDateTime.of(2026, 12, 28, 12, 0, 0, 0, z).toInstant().toEpochMilli();
        long dec20 = ZonedDateTime.of(2026, 12, 20, 12, 0, 0, 0, z).toInstant().toEpochMilli();
        assertEquals("Today", BoneFormatters.dateBucket(now, now), "same day");
        assertEquals("Yesterday", BoneFormatters.dateBucket(dec31, now), "Dec 31 -> Yesterday");
        assertEquals("This week", BoneFormatters.dateBucket(dec28, now), "within 7 days");
        assertEquals("Earlier", BoneFormatters.dateBucket(dec20, now), "older than 7 days");
    }

    @Test
    public void curvesLerpAndSmoothstep() {
        assertFloatEquals(0f, BoneMotion.smoothstep(0.2f, 0.5f, 0.1f), 0.0001f, "below edge0");
        assertFloatEquals(0.5f, BoneMotion.smoothstep(0.2f, 0.6f, 0.4f), 0.0001f, "midpoint");
        assertFloatEquals(1f, BoneMotion.smoothstep(0.2f, 0.5f, 0.8f), 0.0001f, "above edge1");
        assertEquals(0x80808080, BoneMotion.argbLerp(0x00000000, 0xFFFFFFFF, 0.5f), "argb mid");
    }
}
