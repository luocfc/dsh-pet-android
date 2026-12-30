package com.dshpet.android

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class AppTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun newFeaturesDefaultOff() {
        assertFalse(Prefs.tiltOn(ctx))
        assertFalse(Prefs.shakeOn(ctx))
        assertFalse(Prefs.hapticOn(ctx))
        assertFalse(Prefs.weatherOn(ctx))
        assertFalse(Prefs.batteryOn(ctx))
    }

    @Test fun configResolvesNamesTimingAndBounds() {
        val cfg = PetConfig.load(ctx)
        for (n in listOf(Pet.SLEEP_YAWN_NAME, Pet.SLEEP_LOOP_NAME, Pet.SLEEP_WAKE_NAME, Pet.FEED_NAME)) {
            assertEquals(n, cfg.nameOf(cfg.slugOf(n)!!))
        }
        val run = cfg.moves.first { cfg.nameOf(it.slug) == "原地左转奔跑" }
        assertEquals(1.75, run.leadSec, 0.0)
        assertEquals(4.8, run.tailSec, 0.0)
        assertEquals(320.0, run.maxDist, 0.0)
        for (n in cfg.names.values) assertTrue("缺少可见范围: $n", n in cfg.spriteBounds)

        // 旧工具生成的配置没有单项 leadSec/tailSec
        val root = JSONObject(ctx.assets.open("pet-config.json").bufferedReader().readText())
        val acts = root.getJSONObject("animations").getJSONObject("moves").getJSONArray("actions")
        for (i in 0 until acts.length()) acts.getJSONObject(i).apply { remove("leadSec"); remove("tailSec") }
        val old = PetConfig.parse(root.toString()).moves.first { it.slug == run.slug }
        assertEquals(4.8, old.tailSec, 0.0)
    }

    @Test fun settingsScreenAndServiceStart() {
        val act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        act.findViewById<View>(R.id.btnTilt).performClick()
        act.findViewById<View>(R.id.btnBattery).performClick()
        assertTrue(Prefs.tiltOn(ctx))
        assertTrue(Prefs.batteryOn(ctx))
        ShadowSettings.setCanDrawOverlays(true)
        val svc = Robolectric.buildService(PetService::class.java).create().startCommand(0, 0)
        advance(2000)
        val log = java.io.File(ctx.getExternalFilesDir(null), "diag.txt").readText()
        assertTrue(log, log.contains("成功 1 只"))
        assertFalse(log, log.contains("异常") || log.contains("失败"))
        svc.destroy()
    }

    private class Rig(ctx: Context, keepCategories: Boolean = false) {
        val cfg = PetConfig.load(ctx).let {
            // 关掉随机漫游和随机动作，测试只由显式点播驱动
            PetConfig(it.pets, it.names, it.durations, it.idle, it.turn, it.drag, it.clicks, it.moves,
                it.moveMinDist, it.moveMaxDist, it.moveMargin, if (keepCategories) it.categories else emptyList(), 10, 0, 0, it.physics, it.spriteBounds)
        }
        var win = intArrayOf(0, 0, 0, 0)
        val pet = Pet(ctx, cfg, cfg.pets[0]) { x, y, w, h -> win = intArrayOf(x, y, w, h) }
        init {
            pet.fakeClips = true
            Robolectric.buildActivity(android.app.Activity::class.java).setup().get().setContentView(pet.view)
            pet.allowEdgeHide = false
            pet.applyScale(150)
            pet.start()
        }
        val walk = cfg.moves.first { cfg.nameOf(it.slug) == "螃蟹走路" }
    }

    private fun run(rig: Rig, ms: Long, each: () -> Unit = {}) {
        var t = 0L
        while (t < ms) { advance(16); rig.pet.tick(); each(); t += 16 }
    }

    private fun touch(rig: Rig, action: Int, dx: Float = 0f, dy: Float = 0f) {
        val now = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(now, now, action, 600f + dx, 600f + dy, 0)
        rig.pet.view.dispatchTouchEvent(e)
        e.recycle()
    }

    @Test fun windowIsTightAroundPet() {
        val rig = Rig(ctx)
        val area = rig.win[2].toDouble() * rig.win[3] / (rig.pet.sizePx.toDouble() * rig.pet.heightPx)
        assertTrue("area=$area", area < 0.45)
        assertTrue(rig.win[0] > rig.pet.x + rig.pet.sizePx * 0.2)
    }

    @Test fun walkIsSyncedAndFacesTravel() {
        val rig = Rig(ctx)
        val x0 = rig.pet.x
        rig.pet.playAction(rig.walk.slug)
        assertEquals(rig.walk.slug, rig.pet.playingSlug)
        run(rig, 1800)
        assertEquals(x0, rig.pet.x, 0.0)
        var last = x0
        var moved = 0
        run(rig, 6000) {
            val d = rig.pet.x - last
            if (d != 0.0) {
                moved++
                assertEquals(d > 0, rig.pet.isMirrored)
            }
            last = rig.pet.x
        }
        assertTrue(moved > 100)
        assertTrue(last < x0)
    }

    @Test fun walkRightIsMirrored() {
        val rig = Rig(ctx)
        rig.pet.shiftBy(-5000.0, 0.0)
        val x0 = rig.pet.x
        rig.pet.playAction(rig.walk.slug)   // 朝左但左边没路，应掉头向右
        run(rig, 4000)
        assertTrue(rig.pet.x > x0)
        assertTrue(rig.pet.isMirrored)
    }

    @Test fun interruptingWalkStopsInPlace() {
        val rig = Rig(ctx)
        rig.pet.playAction(rig.walk.slug)
        run(rig, 4000)
        val x1 = rig.pet.x
        var menu = false
        rig.pet.onLongPress = { menu = true }
        touch(rig, MotionEvent.ACTION_DOWN)
        assertEquals(rig.cfg.idle[0], rig.pet.playingSlug)
        run(rig, 600)
        assertTrue(menu)
        touch(rig, MotionEvent.ACTION_UP)
        run(rig, 7000)
        assertEquals(x1, rig.pet.x, 0.0)
    }

    @Test fun tapDragAndFlingStillWork() {
        val rig = Rig(ctx)
        var tapped = false
        var thrown = false
        rig.pet.onTap = { tapped = true }
        rig.pet.onThrown = { thrown = true }
        touch(rig, MotionEvent.ACTION_DOWN); touch(rig, MotionEvent.ACTION_UP)
        assertTrue(tapped)
        assertTrue(rig.pet.playingSlug in rig.cfg.clicks)

        val y0 = rig.pet.y
        touch(rig, MotionEvent.ACTION_DOWN)
        for (i in 1..10) { run(rig, 16); touch(rig, MotionEvent.ACTION_MOVE, dy = i * 30f) }
        run(rig, 400)
        assertTrue(rig.pet.y > y0 + 100)
        touch(rig, MotionEvent.ACTION_UP, dy = 300f)
        assertFalse(thrown)

        touch(rig, MotionEvent.ACTION_DOWN)
        for (i in 1..6) { run(rig, 16); touch(rig, MotionEvent.ACTION_MOVE, dx = -i * 60f) }
        touch(rig, MotionEvent.ACTION_UP, dx = -360f)
        assertTrue(thrown)
    }

    @Test fun edgeHideStillWorks() {
        val rig = Rig(ctx)
        rig.pet.allowEdgeHide = true
        var hidden = false
        rig.pet.onHiddenChange = { hidden = it }
        run(rig, 13000)
        assertTrue(hidden)
        run(rig, 1500)
        // 身体藏掉一半左右，触摸区仍有一部分留在屏幕内
        val shown = ctx.resources.displayMetrics.widthPixels - rig.win[0]
        assertTrue("shown=$shown of ${rig.win[2]}", shown > 60 && shown < rig.win[2] * 0.75)
        touch(rig, MotionEvent.ACTION_DOWN); touch(rig, MotionEvent.ACTION_UP)
        assertFalse(hidden)
    }

    @Test fun tiltDriftPlaysWalkAnimation() {
        val rig = Rig(ctx)
        rig.pet.tiltOn = true
        val x0 = rig.pet.x
        rig.pet.tiltX = 60.0
        run(rig, 500)
        assertEquals(x0, rig.pet.x, 0.0)
        rig.pet.tiltX = -400.0
        run(rig, 500)
        assertTrue(rig.pet.x < x0)
        assertTrue(rig.pet.playingSlug == "walk_loop" || rig.pet.playingSlug == rig.walk.slug)
        assertFalse(rig.pet.isMirrored)
        rig.pet.tiltX = 0.0
        run(rig, 800)
        assertEquals(rig.cfg.idle[0], rig.pet.playingSlug)
    }

    @Test fun sleepAndFeed() {
        val rig = Rig(ctx, keepCategories = true)
        rig.pet.goSleep()
        assertEquals(Pet.SLEEP_YAWN_NAME, rig.cfg.nameOf(rig.pet.playingSlug!!))
        run(rig, 10500)
        assertEquals(Pet.SLEEP_LOOP_NAME, rig.cfg.nameOf(rig.pet.playingSlug!!))
        assertNotNull(rig.pet.feed())
        assertFalse(rig.pet.sleeping)
    }
}
