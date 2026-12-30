package com.dshpet.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {
    @Test fun spritesFaceLeftAndMirrorWhenGoingRight() {
        assertFalse(Motion.shouldMirror(-1))
        assertTrue(Motion.shouldMirror(1))
        assertFalse(Motion.shouldMirror(1, noMirror = true))
    }

    @Test fun walksForwardWhenThereIsRoom() {
        val p = Motion.plan(300.0, 1, 100.0, 0.0, 600.0, 50.0)!!
        assertEquals(400.0, p.toX, 1e-9)
        assertEquals(1, p.dir)
    }

    @Test fun turnsAroundAtEdges() {
        assertEquals(-1, Motion.plan(590.0, 1, 100.0, 0.0, 600.0, 50.0)!!.dir)
        assertEquals(1, Motion.plan(0.0, -1, 100.0, 0.0, 600.0, 50.0)!!.dir)
    }

    @Test fun directionAlwaysMatchesDisplacement() {
        for (x in -200..800 step 25) for (f in intArrayOf(-1, 1)) for (d in doubleArrayOf(20.0, 150.0, 900.0)) {
            val p = Motion.plan(x.toDouble(), f, d, 0.0, 600.0, 60.0)!!
            assertEquals(if (p.toX > p.fromX) 1 else -1, p.dir)
            if (x < 0) assertEquals(1, p.dir)
            if (x > 600) assertEquals(-1, p.dir)
            if (x in 0..600) assertTrue(p.toX in 0.0..600.0)
        }
    }

    @Test fun noPlanWithoutRoom() {
        assertNull(Motion.plan(10.0, 1, 100.0, 10.0, 10.0, 50.0))
    }

    @Test fun movesOnlyBetweenLeadAndTail() {
        // 原地左转奔跑：1.75s 起跑，约 5.24s 到位
        fun p(t: Double) = Motion.progress(t, 10041.0, 1750.0, 4800.0)
        assertEquals(0.0, p(0.0), 0.0)
        assertEquals(0.0, p(1750.0), 0.0)
        assertEquals(0.5, p(1750.0 + (10041.0 - 1750 - 4800) / 2), 1e-9)
        assertEquals(1.0, p(5241.0), 1e-9)
        assertEquals(1.0, p(9000.0), 0.0)
    }

    @Test fun oversizedHoldsStillMoveSmoothly() {
        val mid = Motion.progress(1000.0, 2000.0, 2000.0, 2000.0)
        assertEquals(0.5, mid, 1e-9)
    }

    @Test fun driftNeverGoesAgainstTilt() {
        assertEquals(0.0, Motion.driftStep(700.0, 5.0, 0.0, 600.0), 0.0)
        assertEquals(-5.0, Motion.driftStep(700.0, -5.0, 0.0, 600.0), 0.0)
        assertEquals(2.0, Motion.driftStep(598.0, 5.0, 0.0, 600.0), 0.0)
    }

    @Test fun windowFollowsSegmentsAndMirroring() {
        val b = SpriteBounds(intArrayOf(0, 4000), listOf(SpriteBox(200, 60, 440, 340), SpriteBox(120, 60, 480, 340)))
        assertEquals(200, b.at(3999).left)
        assertEquals(120, b.at(4000).left)
        val f = WindowFit.of(b.at(5000), false, 640, 360, 40)
        assertEquals(120, f.left); assertEquals(360, f.width)
        val m = WindowFit.of(b.at(5000), true, 640, 360, 40)
        assertEquals(160, m.left); assertEquals(360, m.width)
    }

    @Test fun windowKeepsMinimumTouchSize() {
        val f = WindowFit.of(SpriteBounds.HIT_BOX, false, 160, 90, 80)
        assertEquals(80, f.width)
        assertTrue(f.left >= 0 && f.left + f.width <= 160)
        assertTrue(f.top >= 0 && f.top + f.height <= 90)
    }
}
