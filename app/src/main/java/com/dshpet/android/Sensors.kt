package com.dshpet.android

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.view.WindowManager
import kotlin.math.sqrt

/**
 * 传感器：把手机姿态变成桌宠的两种操控（对应上游 dsh-pet 的两个物理开关）：
 *  - 倾斜控制（physics.tiltGravity）：加速度计重力分量 → 屏幕系重力向量。
 *  - 摇一摇（physics.shakeThrow）：高通分量 > 阈值 → 甩动方向/力度回调，Service 打初速走抛体物理。
 * 传感器事件落主线程，和帧循环同线程，@Volatile 兜底。无加速度计机型自动降级（available=false）。
 */
class Sensors(private val ctx: Context) : SensorEventListener {

    companion object {
        /** m/s² → px/s²：让 9.81m/s² ≈ 1400px/s²（与 Physics.gravity 默认值对齐） */
        const val GAIN = 143.0
        /** 低通滤波系数（0..1，越大越平滑、越跟手慢） */
        private const val LPF = 0.8f
        /** 高通分量（m/s²）超过此值算一次甩动 ≈ 1.2g */
        private const val SHAKE_THRESHOLD = 12.0
        /** 两连甩的最小间隔（毫秒） */
        private const val SHAKE_COOLDOWN_MS = 700L
        /** 甩动力度归一化参考（m/s²） */
        private const val SHAKE_REF = 15.0
    }

    /** 屏幕坐标系重力向量（px/s²）：sx 向右、sy 向下。默认 (0,0) = 尚未采样 */
    @Volatile var sx = 0.0
    @Volatile var sy = 0.0
    @Volatile var available = false

    /** 摇一摇回调：方向（归一化，屏幕系右/下为正）+ 力度 0..1 */
    var onShake: ((dirX: Double, dirY: Double, power: Double) -> Unit)? = null

    private val sm: SensorManager? =
        ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val sensor: Sensor? = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var lpX = 0f
    private var lpY = 0f
    private var lpZ = 0f
    private var lastShakeMs = 0L
    private var seeded = false

    /** 注册监听；没有加速度计返回 false */
    fun start(): Boolean {
        val s = sensor
        if (sm == null || s == null) {
            available = false
            return false
        }
        return try {
            sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
            available = true
            true
        } catch (t: Throwable) {
            Diag.record(ctx, "注册加速度计失败", t)
            available = false
            false
        }
    }

    fun stop() {
        try {
            sm?.unregisterListener(this)
        } catch (_: Throwable) {
        }
        available = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        if (!seeded) {
            // 首帧直接取值，否则从 0 起步会被误判成一次甩动
            lpX = x; lpY = y; lpZ = z
            seeded = true
        }
        // 低通拿重力分量
        lpX = LPF * lpX + (1 - LPF) * x
        lpY = LPF * lpY + (1 - LPF) * y
        lpZ = LPF * lpZ + (1 - LPF) * z
        // 屏幕系重力：手机竖直 → sy ≈ +9.81*GAIN 向下；右侧压低 → sx 增大（往右滑）
        val rot = rotation()
        val g = toScreen(-lpX * GAIN, lpY * GAIN, rot)
        sx = g.first
        sy = g.second

        // 高通拿甩动（全量 Double）
        val hx = (x - lpX).toDouble()
        val hy = (y - lpY).toDouble()
        val hz = (z - lpZ).toDouble()
        val mag = sqrt(hx * hx + hy * hy + hz * hz)
        if (mag < SHAKE_THRESHOLD) return
        val now = System.nanoTime() / 1_000_000L
        if (now - lastShakeMs < SHAKE_COOLDOWN_MS) return
        lastShakeMs = now
        val len = mag.coerceAtLeast(1e-6)
        // 屏幕系方向：x 右为正（取 +），y 下为正（设备 y 向上，取 -）
        val dir = toScreen(hx / len, -hy / len, rot)
        val power = (mag / SHAKE_REF).coerceIn(0.0, 1.0)
        onShake?.invoke(dir.first, dir.second, power)
    }

    @Suppress("DEPRECATION")
    private fun rotation(): Int = try {
        (ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation
            ?: Surface.ROTATION_0
    } catch (_: Throwable) {
        Surface.ROTATION_0
    }

    /** 自然方向（竖屏）下的屏幕向量 → 当前旋转后的屏幕向量 */
    private fun toScreen(x: Double, y: Double, rot: Int): Pair<Double, Double> = when (rot) {
        Surface.ROTATION_90 -> Pair(y, -x)
        Surface.ROTATION_180 -> Pair(-x, -y)
        Surface.ROTATION_270 -> Pair(-y, x)
        else -> Pair(x, y)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // 精度变化不影响用法
    }
}
