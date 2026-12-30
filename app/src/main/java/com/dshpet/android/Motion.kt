package com.dshpet.android

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 一次横向走位：从 [fromX] 走到 [toX]（包围盒左上角 px）。 */
data class MovePlan(val fromX: Double, val toX: Double) {
    /** 1 = 向右，-1 = 向左。朝向只由实际位移决定。 */
    val dir: Int get() = if (toX >= fromX) 1 else -1
}

/** 走位与朝向的纯计算，不依赖 Android 框架。 */
object Motion {
    /** 素材原画朝左（dsh-pet petTransform：facing === 'right' 时 scaleX(-1)）。 */
    const val SPRITE_FACING = -1

    fun shouldMirror(facing: Int, noMirror: Boolean = false): Boolean =
        !noMirror && facing != SPRITE_FACING

    /**
     * 规划一次走位。前方空间不足 [minRoom] 时掉头；两边都走不动返回 null。
     * 起点在可走范围之外时只会往回走。
     */
    fun plan(x: Double, facing: Int, dist: Double, minX: Double, maxX: Double, minRoom: Double): MovePlan? {
        if (maxX <= minX || dist <= 0) return null
        fun room(dir: Int) = if (dir > 0) maxX - x else x - minX
        val need = min(minRoom, dist)
        val first = if (facing >= 0) 1 else -1
        val dir = when {
            room(first) >= need -> first
            room(-first) >= need -> -first
            room(-first) > room(first) -> -first
            else -> first
        }
        val r = room(dir)
        if (r < 4.0) return null
        return MovePlan(x, x + dir * min(dist, r))
    }

    /**
     * dsh-pet sampleTimedMove：开头 lead 停在起点，到 duration - tail 时到达，中间线性。
     * 首尾留白之和超过片长时按比例压缩，保证仍有一段位移。
     */
    fun progress(elapsedMs: Double, durationMs: Double, leadMs: Double, tailMs: Double): Double {
        val dur = max(durationMs, 1.0)
        var lead = max(leadMs, 0.0)
        var tail = max(tailMs, 0.0)
        val maxHold = dur * 0.8
        if (lead + tail > maxHold) {
            val k = maxHold / (lead + tail)
            lead *= k
            tail *= k
        }
        return ((elapsedMs - lead) / (dur - lead - tail)).coerceIn(0.0, 1.0)
    }

    /** 倾斜漂移的一步位移；已到边或会逆着倾斜方向时返回 0。 */
    fun driftStep(x: Double, step: Double, minX: Double, maxX: Double): Double {
        val d = if (step > 0) min(step, maxX - x) else max(step, minX - x)
        return if (d * step <= 0 || abs(d) < 1e-6) 0.0 else d
    }
}

/** 640×360 画布坐标下的矩形。 */
data class SpriteBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun mirrored(): SpriteBox = SpriteBox(SpriteBounds.CANVAS_W - right, top, SpriteBounds.CANVAS_W - left, bottom)
}

/** 一段动画按时间分段的可见范围。 */
class SpriteBounds(private val starts: IntArray, private val boxes: List<SpriteBox>) {
    fun at(elapsedMs: Long): SpriteBox {
        var i = 0
        while (i + 1 < starts.size && elapsedMs >= starts[i + 1]) i++
        return boxes[i]
    }

    companion object {
        const val CANVAS_W = 640
        const val CANVAS_H = 360
        const val FEET_Y = 330
        /** dsh-pet HIT_BOX，没有量过的动画用它。 */
        val HIT_BOX = SpriteBox(200, 50, 440, 335)
        val FALLBACK = SpriteBounds(intArrayOf(0), listOf(HIT_BOX))
    }
}

/** 悬浮窗在包围盒内的位置（px）。 */
data class WindowFit(val left: Int, val top: Int, val width: Int, val height: Int) {
    companion object {
        /** Q 弹回弹时纵向最多拉长约 5%，顶部留出这点余量。 */
        private const val SQUASH_HEADROOM = 0.05

        fun of(box: SpriteBox, mirror: Boolean, sizeW: Int, sizeH: Int, minSide: Int): WindowFit {
            val b = if (mirror) box.mirrored() else box
            val sx = sizeW.toDouble() / SpriteBounds.CANVAS_W
            val sy = sizeH.toDouble() / SpriteBounds.CANVAS_H
            val headroom = max(0, SpriteBounds.FEET_Y - b.top) * SQUASH_HEADROOM
            val (l, w) = axis(b.left * sx, b.right * sx, sizeW, minSide)
            val (t, h) = axis((b.top - headroom) * sy, b.bottom * sy, sizeH, minSide)
            return WindowFit(l, t, w, h)
        }

        private fun axis(a: Double, b: Double, total: Int, minSide: Int): Pair<Int, Int> {
            var lo = kotlin.math.floor(a).toInt().coerceIn(0, total)
            var hi = kotlin.math.ceil(b).toInt().coerceIn(0, total)
            val want = min(minSide, total)
            if (hi - lo < want) {
                lo = ((lo + hi - want) / 2).coerceIn(0, total - want)
                hi = lo + want
            }
            return Pair(lo, max(1, hi - lo))
        }
    }
}
