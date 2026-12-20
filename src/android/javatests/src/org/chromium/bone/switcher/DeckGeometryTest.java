// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.switcher;

import static org.chromium.bone.TestRunner.assertEquals;
import static org.chromium.bone.TestRunner.assertFloatEquals;
import static org.chromium.bone.TestRunner.assertTrue;

import org.chromium.bone.TestRunner.Test;

import java.util.ArrayList;
import java.util.List;

public final class DeckGeometryTest {
    private static DeckGeometry.FrameMetrics phoneFrame(float sw) {
        return DeckGeometry.computeFrame(1080f, 2400f, 63f, 0f, 240f, sw);
    }

    @Test
    public void cardShingleOrdersLeftAndRightCleanly() {
        DeckGeometry.FrameMetrics f = phoneFrame(1f);
        DeckGeometry.CardPose older = DeckGeometry.computeCardPose(f, 0, 0f, 0f, 1f, 0f);
        DeckGeometry.CardPose focused = DeckGeometry.computeCardPose(f, 1, 0f, 0f, 1f, 0f);
        DeckGeometry.CardPose newer = DeckGeometry.computeCardPose(f, 2, 0f, 0f, 1f, 0f);

        assertTrue(older != null && focused != null && newer != null, "all 3 cards visible");
        assertTrue(older.x() < focused.x() && focused.x() < newer.x(), "strict left-to-right ordering");
        assertTrue(older.scaleX() < focused.scaleX(), "older card scaled down");
        assertFloatEquals(focused.scaleX(), newer.scaleX(), 0.0001f, "newer card full scale");
        assertTrue(older.dimAlpha() > 0f, "older card subtly dimmed");
        assertFloatEquals(0f, focused.dimAlpha(), 0.0001f, "focused card undimmed");
        assertEquals(null, DeckGeometry.computeCardPose(f, 0, 0f, 0f, 6.0f, 0f), "culled far left");
        assertEquals(null, DeckGeometry.computeCardPose(f, 10, 0f, 0f, 6.0f, 0f), "culled far right");
    }

    @Test
    public void hitTestRespectsMonotonicFrontToBackZOrder() {
        DeckGeometry.FrameMetrics f = phoneFrame(1f);
        float[] shifts = {0f, 0f}, lifts = {0f, 0f};
        DeckGeometry.CardPose back = DeckGeometry.computeCardPose(f, 0, 0f, 0f, 1f, 0f);
        DeckGeometry.CardPose front = DeckGeometry.computeCardPose(f, 1, 0f, 0f, 1f, 0f);
        assertTrue(back != null && front != null, "cards visible");
        float midY = front.y() + f.pageHeight() * front.scaleY() * 0.5f;
        assertEquals(1, DeckGeometry.hitTestCard(f, 2, shifts, lifts, 1f, 0f, front.x() + 20f, midY, 1), "hits front");
        assertEquals(0, DeckGeometry.hitTestCard(f, 2, shifts, lifts, 1f, 0f, back.x() + 15f, midY, 1), "hits back strip");
    }

    @Test
    public void domainSlideTransitionsSymmetricallyAndLocksOpenTab() {
        int[] tabs = {10, 20, 30};
        DeckGeometry.DomainSlideResult before = DeckGeometry.computeDomainSlide(tabs, 0.4f, -1, false);
        assertTrue(before != null, "before");
        assertEquals(10, before.baseTabId(), "base before 0.5");
        assertEquals(20, before.incomingTabId(), "incoming before 0.5");
        assertFloatEquals(-0.4f, before.progress(), 0.0001f, "progress before 0.5");

        DeckGeometry.DomainSlideResult after = DeckGeometry.computeDomainSlide(tabs, 0.6f, -1, false);
        assertTrue(after != null, "after");
        assertEquals(20, after.baseTabId(), "base after 0.5");
        assertEquals(10, after.incomingTabId(), "incoming after 0.5");
        assertFloatEquals(0.4f, after.progress(), 0.0001f, "progress after 0.5");

        DeckGeometry.DomainSlideResult locked = DeckGeometry.computeDomainSlide(tabs, -0.04f, 10, true);
        assertTrue(locked != null, "locked");
        assertEquals(10, locked.baseTabId(), "locked to openTabId");
        assertFloatEquals(0f, locked.progress(), 0.0001f, "zero slide once locked");
    }

    @Test
    public void dockMotionTracksLiftingCardBottom() {
        DeckGeometry.FrameMetrics restF = phoneFrame(0f);
        DeckGeometry.DockMotionResult rest = DeckGeometry.computeDockMotion(restF, 0f, false, 0f);
        assertFloatEquals(0f, rest.cardBottomDeltaY(), 0.5f, "zero delta at sw=0");
        assertFloatEquals(1f, rest.cardScale(), 0.0001f, "scale 1 at sw=0");

        DeckGeometry.FrameMetrics lifted = phoneFrame(0.5f);
        DeckGeometry.DockMotionResult mid = DeckGeometry.computeDockMotion(lifted, -20f, false, 30f);
        assertTrue(mid.cardBottomDeltaY() < -100f, "card bottom rises");
        assertFloatEquals(30f, mid.followX(), 0.01f, "preserves horizontal follow");
    }

    @Test
    public void thumbnailPlannerPrioritizesFocusAndCapsSlots() {
        DeckGeometry.FrameMetrics f = phoneFrame(1f);
        int[] ids = {1, 2, 3, 4, 5, 6};
        List<DeckGeometry.CardPose> poses = new ArrayList<>();
        for (int i = 0; i < ids.length; i++) {
            DeckGeometry.CardPose p = DeckGeometry.computeCardPose(f, i, 0f, 0f, 3f, 0f);
            if (p != null) poses.add(p);
        }
        List<Integer> plan = DeckGeometry.planThumbnails(ids, poses, 3f, 4);
        assertEquals(4, plan.size(), "capped to maxSlots");
        assertEquals(4, plan.get(0).intValue(), "focused card highest priority");
    }
}
