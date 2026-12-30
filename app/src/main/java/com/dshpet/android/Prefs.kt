package com.dshpet.android

import android.content.Context

/** 极简本地偏好（尺寸 / 是否常驻），不依赖任何第三方库 */
object Prefs {
    private const val FILE = "dsh_pet"
    private const val KEY_SIZE = "size_dp"
    private const val KEY_RUNNING = "running"
    private const val KEY_KEEP_ALIVE = "keep_alive"
    private const val KEY_KEEP_ALIVE_ASKED = "keep_alive_asked"
    private const val KEY_SOUND = "sound_on"
    private const val KEY_PETS = "pet_count"
    private const val KEY_BUBBLE = "bubble_on"
    private const val KEY_EDGE_HIDE = "edge_hide"

    // ---- v1.9 新增 ----
    /** 陀螺仪倾斜：转手腕让她横向走开（对应上游 physics.tiltGravity） */
    private const val KEY_TILT = "tilt_on"
    /** 摇一摇：猛甩手机把她甩出去（对应上游 physics.shakeThrow） */
    private const val KEY_SHAKE = "shake_on"
    /** 振动反馈：撞墙/落地时真震一下（安卓真 haptic） */
    private const val KEY_HAPTIC = "haptic_on"
    private const val KEY_BATTERY = "battery_on"
    /** 天气（opt-in 联网：默认关，保持「默认零网络」的设计） */
    private const val KEY_WEATHER = "weather_on"
    /** 天气城市名（Open-Meteo 免 key，按名字地理编码） */
    private const val KEY_WEATHER_CITY = "weather_city"
    /** 好感度：投喂累计值（Lv = 好感度/100），跨重启保留 */
    private const val KEY_AFFINITY = "affinity"
    /** 上次投喂时间戳（冷却用，防连点刷好感） */
    private const val KEY_LAST_FEED_MS = "last_feed_ms"

    const val DEFAULT_SIZE_DP = 150
    const val MIN_SIZE_DP = 80
    const val MAX_SIZE_DP = 360
    const val MIN_PETS = 1
    const val MAX_PETS = 3

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun sizeDp(ctx: Context): Int = sp(ctx).getInt(KEY_SIZE, DEFAULT_SIZE_DP)

    fun setSizeDp(ctx: Context, dp: Int) {
        sp(ctx).edit().putInt(KEY_SIZE, dp.coerceIn(MIN_SIZE_DP, MAX_SIZE_DP)).apply()
    }

    fun running(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_RUNNING, false)

    fun setRunning(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean(KEY_RUNNING, v).apply()
    }

    /** 点击音效开关，默认开启 */
    fun soundOn(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_SOUND, true)

    fun setSoundOn(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean(KEY_SOUND, v).apply()
    }

    /** 桌宠只数：同时放 1~3 只，默认 1 */
    fun petCount(ctx: Context): Int = sp(ctx).getInt(KEY_PETS, 1).coerceIn(MIN_PETS, MAX_PETS)

    fun setPetCount(ctx: Context, n: Int) {
        sp(ctx).edit().putInt(KEY_PETS, n.coerceIn(MIN_PETS, MAX_PETS)).apply()
    }

    /** 碎碎念（头顶台词气泡），默认开启 */
    fun bubbleOn(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_BUBBLE, true)

    fun setBubbleOn(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean(KEY_BUBBLE, v).apply()
    }

    /** 贴边躲藏（松手吸附到屏幕边缘，闲置后只露半个身子），默认开启 */
    fun edgeHideOn(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_EDGE_HIDE, true)

    fun setEdgeHideOn(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean(KEY_EDGE_HIDE, v).apply()
    }

    /** 后台保活：从「最近任务」隐藏 + 被系统回收后自动回来（默认开启） */
    fun keepAlive(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_KEEP_ALIVE, true)

    fun setKeepAlive(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean(KEY_KEEP_ALIVE, v).apply()
    }

    /** 电池优化豁免是否已经自动问过一次（只问一次，不反复弹系统弹窗） */
    fun keepAliveAsked(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_KEEP_ALIVE_ASKED, false)

    fun setKeepAliveAsked(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean(KEY_KEEP_ALIVE_ASKED, v).apply()
    }

    // ---- v1.9 新增 ----

    /** 陀螺仪倾斜控制：转手腕让她横向走开。默认关（需要陀螺仪，且是较「侵入」的交互） */
    fun tiltOn(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_TILT, false)

    fun setTiltOn(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean(KEY_TILT, v).apply()
    }

    /** 摇一摇甩出：猛甩手机把她抛出去。默认关 */
    fun shakeOn(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_SHAKE, false)

    fun setShakeOn(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean(KEY_SHAKE, v).apply()
    }

    /** 振动反馈：撞墙/落地真震一下，默认关 */
    fun hapticOn(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_HAPTIC, false)

    /** 电池感知：充电 / 满电 / 低电量时冒一句，默认关 */
    fun batteryOn(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_BATTERY, false)

    fun setBatteryOn(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean(KEY_BATTERY, v).apply()
    }

    fun setHapticOn(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean(KEY_HAPTIC, v).apply()
    }

    /** 天气（opt-in 联网，默认关；关闭时完全零网络） */
    fun weatherOn(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_WEATHER, false)

    fun setWeatherOn(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean(KEY_WEATHER, v).apply()
    }

    /** 天气城市名（可空） */
    fun weatherCity(ctx: Context): String = sp(ctx).getString(KEY_WEATHER_CITY, "") ?: ""

    fun setWeatherCity(ctx: Context, v: String) {
        sp(ctx).edit().putString(KEY_WEATHER_CITY, v).apply()
    }

    /** 好感度原始值（每次投喂 +5），跨重启保留 */
    fun affinity(ctx: Context): Int = sp(ctx).getInt(KEY_AFFINITY, 0)

    fun addAffinity(ctx: Context, delta: Int) {
        sp(ctx).edit().putInt(KEY_AFFINITY, (affinity(ctx) + delta).coerceAtLeast(0)).apply()
    }

    /** 好感等级：0 起步，每 100 好感度一级，封顶 9 级（封顶后投喂不再加数值，只走「满级台词」） */
    fun affinityLevel(ctx: Context): Int = (affinity(ctx) / 100).coerceIn(0, 9)

    /** 投喂冷却（毫秒）：防止手滑连点把好感度刷满 */
    const val FEED_COOLDOWN_MS = 5_000L

    fun lastFeedMs(ctx: Context): Long = sp(ctx).getLong(KEY_LAST_FEED_MS, 0L)

    fun setLastFeedMs(ctx: Context, v: Long) {
        sp(ctx).edit().putLong(KEY_LAST_FEED_MS, v).apply()
    }
}
