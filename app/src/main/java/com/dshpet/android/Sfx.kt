package com.dshpet.android

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool

/**
 * 点击音效：参考 dsh-whale-widget 的「拍一下」反馈——按下播 `Ya1`，抬手播 `Ya2`。
 * 两个片段都是短 mp3（3–6 KB），SoundPool 预载，播放零延迟、不阻塞主线程。
 *
 * 注：`R.raw.tap_press` / `R.raw.tap_release` 来自上游 dsh-whale 素材（不随本仓库分发，
 * 与鲸鱼立绘同理，被 gitignore）。本地带素材构建时存在；CI/裸仓库构建时缺失，
 * 本类检测不到资源就静默禁用（enabled=false），绝不影响交互与桌宠本体。
 */
object Sfx {

    private var pool: SoundPool? = null
    private var pressId = 0
    private var releaseId = 0
    private var ready = false

    /** 总开关：资源缺失或初始化失败时为 false，press/release 直接静默 */
    @Volatile
    var enabled: Boolean = true

    fun init(ctx: Context) {
        if (pool != null) return
        // 先探测资源是否存在（裸仓库/CI 构建缺失 raw 时不崩）
        val hasRes = try {
            ctx.resources.getIdentifier("tap_press", "raw", ctx.packageName) != 0
        } catch (_: Throwable) {
            true
        }
        if (!hasRes) {
            enabled = false
            return
        }
        try {
            val p = SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .build()
            p.setOnLoadCompleteListener { _, _, status ->
                if (status == 0) ready = true
            }
            val pressRes = ctx.resources.getIdentifier("tap_press", "raw", ctx.packageName)
            val releaseRes = ctx.resources.getIdentifier("tap_release", "raw", ctx.packageName)
            pressId = p.load(ctx, pressRes, 1)
            releaseId = p.load(ctx, releaseRes, 1)
            pool = p
        } catch (t: Throwable) {
            Diag.record(ctx, "音效初始化失败: ${t.message}")
            enabled = false
        }
    }

    /** 按下 */
    fun press() = play(pressId)

    /** 抬手 */
    fun release() = play(releaseId)

    private fun play(id: Int) {
        if (!enabled) return
        val p = pool ?: return
        if (!ready || id == 0) return
        try {
            p.play(id, 0.85f, 0.85f, 1, 0, 1.0f)
        } catch (_: Throwable) {
            // 音效失败绝不影响交互
        }
    }
}
