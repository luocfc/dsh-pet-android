package com.dshpet.android

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.ImageDecoder
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.MotionEvent
import android.view.View
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

/**
 * 一只桌宠的完整运行时：动画链 + 触摸交互 + 拖拽/甩抛物理 + 屏幕漫游 + 贴边躲藏。
 *
 * 与电脑版的对应关系（dsh-pet 源码）：
 *  - 物理与常量        → src/shared/physics.ts（见 Physics.kt，逐行移植，未改数值）
 *  - 命中框/比例        → src/shared/constants.ts（HIT_BOX 200..440 / 640）
 *  - 角落定位          → src/shared/motion.ts anchorPixel()
 *  - 动画链权重        → assets/config.jsonc animationWeights + categories
 * 手机端去掉了对话/余额/通知，因此没有任何网络与 LLM 调用（v1.6 起加了本地台词气泡，
 * 台词全部来自 assets/lines.json，不联网）。
 */
class Pet(
    private val context: Context,
    val cfg: PetConfig,
    val spec: PetSpec,
    private val onMove: (x: Int, y: Int, w: Int, h: Int) -> Unit,
) {
    companion object {
        private const val TAG = "DshPet"
        /** 拖出这个距离才算拖拽（dp） */
        private const val DRAG_SLOP_DP = 5.0
        /** 松手时离边缘多近就吸附过去（dp） */
        private const val SNAP_SLOP_DP = 30.0
        /** 吸附后闲置多久缩进去躲起来 */
        private const val HIDE_DELAY_MS = 12_000L
        /** 躲起来时藏到屏幕外的身体比例 */
        private const val HIDE_RATIO = 0.55
        /** 躲起来后至少留在屏幕内的宽度（dp），保证还点得到 */
        private const val HIDE_MIN_VISIBLE_DP = 28.0
        /** 躲藏位移的每帧平滑系数 */
        private const val HIDE_LERP = 0.18
        /** 悬浮窗（也就是触摸区）的最小边长（dp），宠物调得很小时也点得中 */
        private const val MIN_TOUCH_DP = 40.0
        /** 前方可走距离小于身宽的这个比例就掉头 */
        private const val MIN_ROOM_RATIO = 0.15
        /** 载入解压/解码动画用的后台线程 */
        private val io = Executors.newSingleThreadExecutor()

        // ---- v1.9 睡觉 / 投喂：按动画名查找（slug 随素材批次变化），缺失时自动降级 ----
        /** 入睡过渡（播一遍再进入睡眠循环） */
        const val SLEEP_YAWN_NAME = "哈欠连天"
        /** 睡眠循环（反复播，营造「睡着了」的感觉） */
        const val SLEEP_LOOP_NAME = "原地小憩沉眠"
        /** 被惊醒（被点一下 / 摇一摇时醒来） */
        const val SLEEP_WAKE_NAME = "打瞌睡被惊醒"
        /** 投喂兜底 */
        const val FEED_NAME = "吃白饭"

        // ---- v1.9 倾斜漂移手感（IDLE 时随手机倾斜横向滑动） ----
        /** 倾斜量(px/s²) → 目标速度(px/s) 的比例（小一点，走起来不慌） */
        private const val DRIFT_GAIN = 0.6
        /** 漂移速度上限（px/s）：再用力倾斜也不会飞 */
        private const val DRIFT_MAX_SPEED = 260.0
        /** 开始漂移的倾斜量（px/s²，约 1.2 m/s² ≈ 7°），避免拿着手机轻微晃就挪窝 */
        private const val DRIFT_START = 170.0
        /** 低于这个倾斜量就停下（滞回，防止在阈值附近来回切换） */
        private const val DRIFT_STOP = 110.0
        /** 停下多久后收起走路动画 */
        private const val DRIFT_HOLD_MS = 400L
        /** tools/build-assets.mjs 剪好的循环走路片段 */
        private const val WALK_LOOP_SLUG = "walk_loop"
        private const val WALK_LOOP_NAME = "螃蟹走路"
        /** 倾斜重力下抛体低速持续这么久就算停稳（斜着压在角落时原有的静止判定可能不成立） */
        private const val TILT_REST_MS = 500L
        private const val TILT_REST_SPEED = 120.0
    }

    private val density = context.resources.displayMetrics.density

    /** 宠物盒宽度（屏幕 px） */
    var sizePx: Int = 0
        private set
    var heightPx: Int = 0
        private set

    /** 包围盒左上角（屏幕 px，不含躲藏位移） */
    var x = 0.0
        private set
    var y = 0.0
        private set

    /**
     * 朝向：1 = 朝右，-1 = 朝左。
     * 素材默认朝左（与桌面 dsh-pet 一致）；朝右时水平镜像。默认朝左。
     */
    private var facing = -1
    private var forcedNoMirror = false      // 文字类动作不镜像

    private var current: AnimatedImageDrawable? = null
    private var currentSlug: String? = null
    private var loadToken = 0
    private var clipStartMs = 0L
    private var clipBounds = SpriteBounds.FALLBACK
    /** 用户点播/投喂/点击触发的动画，播完前不被倾斜漂移打断 */
    private var manualClip = false

    // 单元测试用：JVM 上解不了动画 WebP，跳过解码直接走时序
    internal var fakeClips = false
    internal val playingSlug: String? get() = currentSlug
    internal val isMirrored: Boolean get() = mirrored()

    private enum class Mode { IDLE, DRAG, THROW, MOVE, DRIFT }
    private var mode = Mode.IDLE

    /** 当前悬浮窗在包围盒内的位置 */
    private var fit = WindowFit(0, 0, 1, 1)

    // ---- 拖拽 ----
    private val trail = ArrayList<DragSample>(32)
    private var dragTargetX = 0.0
    private var dragTargetY = 0.0
    private var dragVX = 0.0
    private var dragVY = 0.0
    private var grabDX = 0.0
    private var grabDY = 0.0
    private var downRawX = 0.0
    private var downRawY = 0.0
    private var downAtMs = 0.0
    private var dragging = false

    // ---- 抛掷 ----
    private var body = Body(0.0, 0.0, 0.0, 0.0)

    // ---- 漫游（与桌面 sampleTimedMove 对齐：动画真正开始后，按 lead/tail 窗口平移）----
    /** 已规划或正在进行的走位；任何别的动画开播都会作废它 */
    private var movePlan: MovePlan? = null
    private var moveAnimDurationMs = 10_000.0
    private var moveLeadMs = 2_000.0
    private var moveTailMs = 2_000.0
    private var throwSlowSinceMs = 0L

    // ---- 倾斜漂移 ----
    private var drifting = false
    private var driftIdleSinceMs = 0L
    private var driftLastMs = 0L
    private val hasWalkLoop: Boolean by lazy {
        try {
            context.assets.open("webp/$WALK_LOOP_SLUG.webp").close()
            true
        } catch (_: Throwable) {
            false
        }
    }

    // ---- 贴边躲藏 ----
    /** 是否允许贴边躲藏（设置页可关） */
    var allowEdgeHide = true
    /** -1 = 贴在左边缘，+1 = 贴在右边缘，0 = 没贴边 */
    private var snapEdge = 0
    /** 躲藏位移目标（负数往左缩，正数往右缩） */
    private var hideTargetPx = 0.0
    /** 躲藏位移当前值（每帧平滑逼近目标） */
    private var hideNowPx = 0.0
    private var hidden = false
    private var lastInteractMs = 0L

    // ---- Q 弹 ----
    private var squashAtMs = 0L
    private var squashAmount = Physics.SQ_SQUASH
    private var squashActive = false

    private val canvasView = PetCanvas(context)

    /** 长按回调（Service 里挂上一个「动作菜单」） */
    var onLongPress: (() -> Unit)? = null
    /** 点一下（Service 用来统计连点 → 说一句「被戳烦了」） */
    var onTap: (() -> Unit)? = null
    /** 被甩出去 */
    var onThrown: (() -> Unit)? = null
    /** 拖拽/抛掷彻底停下来（含落到边缘吸附） */
    var onSettled: (() -> Unit)? = null
    /** 缩进去躲起来 / 探出来 */
    var onHiddenChange: ((Boolean) -> Unit)? = null

    // ---- v1.9：陀螺漂移 / 振动 / 睡觉 / 投喂 ----
    /** 陀螺仪倾斜开关（Service 按 Prefs 设置；开 = IDLE 时随手机倾斜横向漂移 + 抛体重力向量化） */
    var tiltOn = false
    /** 当前帧倾斜重力向量（屏幕系 px/s²：sx 向右、sy 向下，Service 每帧从 [Sensors] 写入；0 = 未采样） */
    @Volatile
    var tiltX = 0.0
    @Volatile
    var tiltY = 0.0
    /** 振动反馈开关（撞边轻震、落地重震；设置页开启） */
    var hapticOn = false
    /** 是否睡着（睡着时：不漫游 / 不随机动作 / 不贴边躲藏，只循环睡姿 + 周期梦话由 Service 驱动） */
    @Volatile
    var sleeping = false
    /** 睡/醒状态变化（Service 用它同步菜单文案） */
    var onSleepStateChange: ((Boolean) -> Unit)? = null
    /** 被点一下叫醒（Service 用来冒泡一句「醒来台词」） */
    var onWoken: (() -> Unit)? = null

    private var pressed = false
    private var longPressFired = false
    private val longPressRunnable = object : Runnable {
        override fun run() {
            if (pressed && !dragging) {
                longPressFired = true
                onLongPress?.invoke()
            }
        }
    }

    init {
        applyScale(spec.size)
        val (ax, ay) = anchorPixel()
        x = ax
        y = ay
    }

    val view: View get() = canvasView

    // ---------------------------------------------------------------- 尺寸/位置

    fun applyScale(sizeDp: Int) {
        sizePx = (sizeDp * density).toInt().coerceAtLeast(64)
        heightPx = (sizePx * 9 / 16).coerceAtLeast(36)
        refit()
        push()
    }

    private fun mirrored(): Boolean = Motion.shouldMirror(facing, forcedNoMirror)

    /**
     * 悬浮窗贴合当前这段动画看得见的范围。安卓的悬浮窗只能整窗接收或整窗放行触摸，
     * 所以把窗口本身缩到身体大小，窗外的触摸直接落到下层 App。
     */
    private fun refit() {
        val box = clipBounds.at(SystemClock.uptimeMillis() - clipStartMs)
        val next = WindowFit.of(box, mirrored(), sizePx, heightPx, (MIN_TOUCH_DP * density).toInt())
        if (next == fit) return
        fit = next
        push()
        canvasView.invalidate()
    }

    private fun sideAllow(): Double = sizePx * 200.0 / 640.0

    private fun bounds(): Bounds {
        val dm = context.resources.displayMetrics
        return Physics.bounds(
            dm.widthPixels.toDouble(),
            dm.heightPixels.toDouble(),
            sizePx.toDouble(),
            sideAllow(),
        )
    }

    /** motion.ts anchorPixel()：角落 + 边距 → 左上角 */
    private fun anchorPixel(): Pair<Double, Double> {
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels.toDouble()
        val h = dm.heightPixels.toDouble()
        val d = density.toDouble()
        val left = spec.marginX * d
        val top = spec.marginY * d
        val right = w - sizePx - spec.marginX * d
        val bottom = h - heightPx - spec.marginY * d
        return when (spec.corner) {
            "top-left" -> Pair(left, top)
            "bottom-left" -> Pair(left, bottom)
            "bottom-right" -> Pair(right, bottom)
            else -> Pair(right, top)   // top-right
        }
    }

    /** 实际提交给 WindowManager 的 x（含躲藏位移） */
    private fun windowX(): Double = x + hideNowPx

    /** 给台词气泡等外部定位用的包围盒左边缘（含躲藏位移） */
    val windowLeftPx: Int get() = windowX().toInt()

    /** 实际悬浮窗的位置与大小，供 Service 初次 addView 使用 */
    val overlayX: Int get() = windowX().toInt() + fit.left
    val overlayY: Int get() = y.toInt() + fit.top
    val overlayWidthPx: Int get() = fit.width
    val overlayHeightPx: Int get() = fit.height

    /** 回到配置的角落（右键菜单/设置里用） */
    fun resetPosition() {
        mode = Mode.IDLE
        snapEdge = 0
        wake()
        body = Body(x, y, 0.0, 0.0)
        val (ax, ay) = anchorPixel()
        x = ax
        y = ay
        push()
        playIdle()
    }

    /** 供 Service 摆放「第二只、第三只」：整体位移一段距离 */
    fun shiftBy(dx: Double, dy: Double) {
        x += dx
        y += dy
        clampToScreen()
        push()
    }

    /** 初始摆放用：位移之后把「整只」夹进屏幕，保证一定看得见（物理边界允许半只出屏） */
    fun shiftByVisible(dx: Double, dy: Double) {
        x += dx
        y += dy
        val dm = context.resources.displayMetrics
        x = x.coerceIn(0.0, (dm.widthPixels - sizePx).coerceAtLeast(0).toDouble())
        y = y.coerceIn(0.0, (dm.heightPixels - heightPx).coerceAtLeast(0).toDouble())
        push()
    }

    private fun push() {
        onMove(overlayX, overlayY, fit.width, fit.height)
    }

    /** 外部（Service）把窗口加上去之后调用一次，把当前位置同步给 WindowManager */
    fun refreshWindow() = push()

    private fun clampToScreen() {
        val b = bounds()
        x = x.coerceIn(b.minX, b.maxX)
        y = y.coerceIn(b.minY, b.maxY)
    }

    // ---------------------------------------------------------------- 贴边躲藏

    /** 让身体有 HIDE_RATIO 藏到屏幕外所需的位移 */
    private fun hideOffsetPx(edge: Int): Double {
        val bodyL = x + sizePx * SpriteBounds.HIT_BOX.left / 640.0
        val bodyR = x + sizePx * SpriteBounds.HIT_BOX.right / 640.0
        val bodyW = bodyR - bodyL
        val visible = max(bodyW * (1 - HIDE_RATIO), HIDE_MIN_VISIBLE_DP * density)
        val w = context.resources.displayMetrics.widthPixels.toDouble()
        return if (edge < 0) visible - bodyR else (w - visible) - bodyL
    }

    /** 任何一次交互都要「叫醒」她：探出来，并重置闲置计时 */
    private fun wake() {
        lastInteractMs = SystemClock.uptimeMillis()
        if (hidden) setHidden(false)
    }

    private fun setHidden(on: Boolean) {
        val want = if (on && snapEdge != 0) hideOffsetPx(snapEdge) else 0.0
        if (want == hideTargetPx) return
        hideTargetPx = want
        if (on != hidden) {
            hidden = on
            Log.i(TAG, "hide=$on offset=${want.toInt()}")
            onHiddenChange?.invoke(on)
        }
    }

    /**
     * 松手/落地后判断：贴着左右边缘就吸附过去（贴边时朝向屏幕内侧）。
     * 这是桌宠的常见行为——往边上一丢，她就自己靠过去，闲置一会儿还会缩起来。
     */
    private fun snapIfNearEdge() {
        lastInteractMs = SystemClock.uptimeMillis()
        if (!allowEdgeHide) {
            snapEdge = 0
            setHidden(false)
            return
        }
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels.toDouble()
        val slop = SNAP_SLOP_DP * density
        val leftGap = x
        val rightGap = w - (x + sizePx)
        val edge = when {
            leftGap <= slop -> -1
            rightGap <= slop -> 1
            else -> 0
        }
        if (edge == 0) {
            snapEdge = 0
            setHidden(false)
            return
        }
        snapEdge = edge
        x = if (edge < 0) 0.0 else w - sizePx
        facing = if (edge < 0) 1 else -1
        Log.i(TAG, "snap edge=$edge x=${x.toInt()}")
        refit()
        push()
        canvasView.invalidate()
    }

    // ---------------------------------------------------------------- 动画播放

    /** 当前是否在播（供链式调度判断） */
    private fun isPlaying(): Boolean {
        val d = current ?: return false
        return d.isRunning
    }

    /**
     * @param onStart 新动画换上画面的同一刻调用，朝向和位移都在这里生效，
     *   这样上一段动画不会提前翻面，位移也不会抢在动画前面。
     */
    private fun play(
        slug: String,
        onStart: (() -> Unit)? = null,
        manual: Boolean = false,
        loop: Boolean = false,
        onEnd: (() -> Unit)? = null,
    ) {
        movePlan = null
        drifting = false
        manualClip = manual
        if (mode == Mode.MOVE || mode == Mode.DRIFT) mode = Mode.IDLE
        if (slug.isEmpty()) {
            onEnd?.invoke()
            return
        }
        loadToken++
        val token = loadToken
        val begin = { dd: AnimatedImageDrawable? ->
            current?.stop()
            current = dd
            currentSlug = slug
            clipStartMs = SystemClock.uptimeMillis()
            clipBounds = if (slug == WALK_LOOP_SLUG) {
                cfg.spriteBounds[WALK_LOOP_NAME] ?: SpriteBounds.FALLBACK
            } else {
                cfg.boundsOf(slug)
            }
            forcedNoMirror = cfg.isNoMirror(slug)
            if (dd != null) {
                dd.repeatCount = if (loop) AnimatedImageDrawable.REPEAT_INFINITE else 1
                dd.callback = canvasView
                dd.start()
            }
            onStart?.invoke()
            refit()
            canvasView.invalidate()
            Log.i(TAG, "play $slug ${cfg.durationOf(slug)}ms")
            if (!loop) scheduleClipEnd(slug, token, onEnd)
        }
        if (fakeClips) { begin(null); return }
        io.execute {
            var d: AnimatedImageDrawable? = null
            try {
                val src = ImageDecoder.createSource(context.assets, "webp/$slug.webp")
                val decoded = ImageDecoder.decodeDrawable(src)
                if (decoded is AnimatedImageDrawable) d = decoded
            } catch (t: Throwable) {
                Log.w(TAG, "解码失败 $slug: ${t.message}")
            }
            canvasView.post {
                if (token != loadToken) return@post      // 已被更新的动画取代
                val dd = d ?: run { onEnd?.invoke(); return@post }
                begin(dd)
            }
        }
    }

    /**
     * 按「这段动画播一遍的时长」收尾，与 repeat 语义彻底解耦。
     *
     * 旧实现用轮询 `isRunning` 判断播完，但 `AnimatedImageDrawable.repeatCount = 1`
     * 在多数机型上表示「再重复一次」= 一共播两遍，于是用户看到每个动作都做两遍。
     * 改成毫秒级定时：到点强制 stop，再交给 onEnd 接下一段。
     */
    private fun scheduleClipEnd(slug: String, token: Int, onEnd: (() -> Unit)?) {
        val ms = cfg.durationOf(slug).coerceIn(500, 30_000).toLong()
        canvasView.postDelayed({
            if (token != loadToken) return@postDelayed
            Log.i(TAG, "end $slug token=$token cur=$loadToken")
            current?.stop()
            onEnd?.invoke()
        }, ms)
    }

    private fun pickByWeight(items: List<AnimCategory>): AnimCategory? {
        val total = items.sumOf { max(it.weight, 0) }
        if (total <= 0) return items.randomOrNull()
        var r = Random.nextInt(total)
        for (c in items) {
            if (c.weight <= 0) continue
            r -= c.weight
            if (r < 0) return c
        }
        return items.lastOrNull()
    }

    /**
     * 权重选下一段：idle/turn/move 各占配置权重，剩余 80% 全给「随机动作分类」。
     * 与 dsh-pet 客户端一致（默认 idle 10 / turn 5 / move 5，其余随机动作）。
     */
    private fun scheduleNext() {
        Log.i(TAG, "-> scheduleNext")
        if (sleeping) { startSleepLoop(); return }
        val wIdle = max(cfg.weightIdle, 0)
        val wTurn = max(cfg.weightTurn, 0)
        val wMove = max(cfg.weightMove, 0)
        val wRandom = 80
        val total = wIdle + wTurn + wMove + wRandom
        var r = Random.nextInt(total.coerceAtLeast(1))
        if (r < wIdle) { playIdle(); return }
        r -= wIdle
        if (r < wTurn) { playTurn(); return }
        r -= wTurn
        if (r < wMove) { playMove(); return }
        playRandomAction()
    }

    private fun playIdle() {
        Log.i(TAG, "-> playIdle")
        if (sleeping) { startSleepLoop(); return }
        if (cfg.idle.isEmpty()) { playRandomAction(); return }
        mode = Mode.IDLE
        play(cfg.idle.random()) { scheduleNext() }
    }

    private fun playTurn() {
        if (sleeping) { startSleepLoop(); return }
        if (cfg.turn.isEmpty()) { playIdle(); return }
        mode = Mode.IDLE
        // 与桌面一致：「东张西望」播完再换朝向
        play(cfg.turn.random()) {
            facing = -facing
            refit()
            scheduleNext()
        }
    }

    private fun playRandomAction() {
        Log.i(TAG, "-> playRandomAction")
        if (sleeping) { startSleepLoop(); return }
        val cat = pickByWeight(cfg.categories)
        if (cat == null || cat.actions.isEmpty()) { playIdle(); return }
        mode = Mode.IDLE
        play(cat.actions.random()) { scheduleNext() }
    }

    /** 漫游：朝当前朝向走一段（距离按 size/462 等比缩放），前方没地方就掉头 */
    private fun playMove(preferred: MoveAction? = null) {
        Log.i(TAG, "-> playMove")
        if (cfg.moves.isEmpty()) { playIdle(); return }
        // 缩在屏幕边上时不要乱走，否则会「半只身子悬在屏幕中间」
        if (hidden || hideTargetPx != 0.0 || pressed || dragging) { playIdle(); return }
        val act = preferred ?: cfg.moves.random()
        val scale = sizePx / PetConfig.PET_REF_WIDTH
        val dist = Random.nextDouble(act.minDist, max(act.maxDist, act.minDist + 1.0)) * scale
        val (minLeft, maxLeft) = roamRange()
        val plan = Motion.plan(x, facing, dist, minLeft, maxLeft, sizePx * MIN_ROOM_RATIO)
        if (plan == null) {
            Log.i(TAG, "move skip: no room x=$x range=[$minLeft..$maxLeft]")
            playIdle()
            return
        }
        Log.i(TAG, "move ${act.slug} dir=${plan.dir} x=${plan.fromX.toInt()} -> ${plan.toX.toInt()} lead=${act.leadSec}s tail=${act.tailSec}s")
        mode = Mode.IDLE
        play(
            act.slug,
            manual = preferred != null,
            onStart = {
                facing = plan.dir
                moveLeadMs = act.leadSec * 1000.0
                moveTailMs = act.tailSec * 1000.0
                moveAnimDurationMs = cfg.durationOf(act.slug).coerceIn(500, 30_000).toDouble()
                mode = Mode.MOVE
            },
        ) {
            val done = movePlan
            movePlan = null
            if (mode == Mode.MOVE && done != null) {
                x = done.toX
                push()
                mode = Mode.IDLE
            }
            scheduleNext()
        }
        movePlan = plan
    }

    /** 打断走位或漂移：停在原地，并换回待机，避免原地空跑或事后瞬移 */
    private fun interruptWalk() {
        if (movePlan == null && !drifting) return
        mode = Mode.IDLE
        playIdle()
    }

    /** 可走范围（左上角坐标区间）：整只留在屏幕内，不沿用拖拽/甩抛的 sideAllow */
    private fun roamRange(): Pair<Double, Double> {
        val dm = context.resources.displayMetrics
        val margin = cfg.moveMargin * density
        val minLeft = minOf(margin, (dm.widthPixels - sizePx) / 2.0).coerceAtLeast(0.0)
        val maxLeft = maxOf(minLeft, dm.widthPixels - sizePx - minLeft)
        return Pair(minLeft, maxLeft)
    }

    // ---------------------------------------------------------------- 倾斜漂移

    private fun driftStep(dt: Double, threshold: Double): Double {
        if (!tiltOn || sleeping || hidden || dragging || pressed || abs(tiltX) < threshold) return 0.0
        val speed = (tiltX * DRIFT_GAIN).coerceIn(-DRIFT_MAX_SPEED, DRIFT_MAX_SPEED)
        val (minL, maxL) = roamRange()
        return Motion.driftStep(x, speed * dt, minL, maxL)
    }

    /** 先换上走路动画，动画上屏后才开始位移 */
    private fun startDrift() {
        val loop = hasWalkLoop
        val slug = if (loop) WALK_LOOP_SLUG else {
            (cfg.moves.firstOrNull { cfg.nameOf(it.slug) == WALK_LOOP_NAME } ?: cfg.moves.firstOrNull())?.slug ?: return
        }
        play(
            slug,
            loop = loop,
            onStart = {
                mode = Mode.DRIFT
                driftLastMs = clipStartMs
                driftIdleSinceMs = 0L
                facing = if (tiltX > 0) 1 else -1
            },
        ) { playIdle() }
        drifting = true
    }

    private fun tickDrift(now: Long) {
        val dt = ((now - driftLastMs) / 1000.0).coerceIn(0.0, 0.05)
        driftLastMs = now
        val step = driftStep(dt, DRIFT_STOP)
        if (step != 0.0) {
            x += step
            facing = if (step > 0) 1 else -1
            lastInteractMs = now   // 挪过窝就不算「闲置」，避免贴边后立刻缩进去
            driftIdleSinceMs = 0L
            refit()
            push()
        } else if (dt > 0.0) {
            if (driftIdleSinceMs == 0L) driftIdleSinceMs = now
            if (now - driftIdleSinceMs > DRIFT_HOLD_MS) playIdle()
        }
    }

    // ---------------------------------------------------------------- v1.9 睡觉

    /** 让她睡下：先打个哈欠，再循环睡姿。睡着后不漫游、不随机动作、不贴边躲藏 */
    fun goSleep() {
        if (sleeping) return
        sleeping = true
        lastInteractMs = SystemClock.uptimeMillis()
        setHidden(false)
        dragging = false
        pressed = false
        mode = Mode.IDLE
        Log.i(TAG, "-> goSleep")
        val yawn = cfg.slugOf(SLEEP_YAWN_NAME)
        if (yawn != null) {
            play(yawn) { startSleepLoop() }
        } else {
            startSleepLoop()
        }
        onSleepStateChange?.invoke(true)
    }

    /** 睡眠循环：反复播「原地小憩沉眠」；被叫醒（sleeping=false）后自然回到随机链 */
    private fun startSleepLoop() {
        if (!sleeping) { scheduleNext(); return }
        mode = Mode.IDLE
        val slug = cfg.slugOf(SLEEP_LOOP_NAME) ?: cfg.idle.randomOrNull()
        if (slug == null) { scheduleNext(); return }
        play(slug) {
            if (sleeping) startSleepLoop() else scheduleNext()
        }
    }

    /** 叫醒她：播「打瞌睡被惊醒」一段，随后回正常随机链。重复调用无副作用 */
    fun wakeUp() {
        if (!sleeping) return
        sleeping = false
        Log.i(TAG, "-> wakeUp")
        onSleepStateChange?.invoke(false)
        mode = Mode.IDLE
        val wakeSlug = cfg.slugOf(SLEEP_WAKE_NAME)
        if (wakeSlug != null) {
            play(wakeSlug, manual = true) { scheduleNext() }
        } else {
            scheduleNext()
        }
    }

    // ---------------------------------------------------------------- v1.9 投喂

    /** 投喂小鱼干：点播「吃什么」里随机一段。返回播的动画名（供 Service 报喜），没有可用食物返回 null */
    fun feed(): String? {
        val slug = cfg.pickEat() ?: cfg.slugOf(FEED_NAME) ?: return null
        if (sleeping) {
            // 投喂会叫醒她——边吃边醒，比「拒收」可爱
            sleeping = false
            onSleepStateChange?.invoke(false)
        }
        lastInteractMs = SystemClock.uptimeMillis()
        mode = Mode.IDLE
        Log.i(TAG, "-> feed $slug")
        play(slug, manual = true) { scheduleNext() }
        return cfg.nameOf(slug)
    }

    // ---------------------------------------------------------------- v1.9 振动

    private var lastHapticMs = 0L

    /** 震一下（落地重 / 撞边轻）。部分 ROM 限制悬浮窗振动，失败静默 */
    private fun haptic(durationMs: Long) {
        if (!hapticOn) return
        val now = SystemClock.uptimeMillis()
        if (now - lastHapticMs < 250L) return
        lastHapticMs = now
        try {
            val v = if (Build.VERSION.SDK_INT >= 31) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            v?.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Throwable) {
            // 无振动马达 / 勿扰模式：忽略
        }
    }

    // ---------------------------------------------------------------- 触摸

    private fun nowMs(): Double = SystemClock.uptimeMillis().toDouble()

    private fun startThrow(vx: Double, vy: Double) {
        body = Body(x, y, vx, vy)
        mode = Mode.THROW
        throwSlowSinceMs = 0L
        playDragIfAny()
    }

    private fun playDragIfAny() {
        if (cfg.drag.isEmpty()) {
            // 没有拖拽动画时也要作废正在进行的走位
            movePlan = null
            drifting = false
            loadToken++
            return
        }
        play(cfg.drag.random())
    }

    private fun squash(amount: Double = Physics.SQ_SQUASH) {
        squashAmount = amount
        squashAtMs = SystemClock.uptimeMillis()
        squashActive = true
        canvasView.invalidate()
    }

    private fun onTap() {
        Log.i(TAG, "-> onTap")
        wake()
        // 点一下睡着的她：直接惊醒（而不是普通点击回应）
        if (sleeping) {
            wakeUp()
            onWoken?.invoke()
            onTap?.invoke()
            return
        }
        squash(Physics.SQ_SQUASH)
        onTap?.invoke()
        if (cfg.clicks.isEmpty()) { playIdle(); return }
        mode = Mode.IDLE
        play(cfg.clicks.random(), manual = true) { scheduleNext() }
    }

    // ---------------------------------------------------------------- 每帧

    fun tick(): Boolean {
        val now = SystemClock.uptimeMillis()
        var active = false

        when (mode) {
            Mode.DRAG -> {
                val dt = 1.0 / 60.0
                dragVX = Physics.springStep(dragVX, x, dragTargetX, dt)
                dragVY = Physics.springStep(dragVY, y, dragTargetY, dt)
                x += dragVX * dt
                y += dragVY * dt
                clampToScreen()
                push()
                active = true
            }
            Mode.THROW -> {
                val b = bounds()
                val vyBefore = body.vy
                // v1.9：开陀螺仪时重力向量随手机倾斜走（「倾斜控制重力」）；
                // 采样没就绪 / 屏幕平面重力分量太小（手机接近平放）时回落到固定向下，避免宠物凭空悬浮
                val useTilt = tiltOn && (abs(tiltX) + abs(tiltY)) > 300.0
                val gx = if (useTilt) tiltX else 0.0
                val gy = if (useTilt) tiltY else cfg.physics.gravity
                val params = if (useTilt) cfg.physics.copy(ceilingBounce = true) else cfg.physics
                val r = Physics.throwStep(Body(x, y, body.vx, body.vy), 1.0 / 60.0, b, params, gx, gy)
                x = r.body.x
                y = r.body.y
                body = r.body
                val onGround = abs(r.body.y - b.maxY) < 1.5
                if (r.bounced && onGround && abs(vyBefore) > Physics.SQ_SOFT_SPEED) {
                    squash(Physics.landingSquash(vyBefore))
                    haptic(35L)          // 落地：重震一下（和 Q 弹同一条件，不刷屏）
                } else if (r.bounced && !onGround && abs(body.vx) + abs(body.vy) > 120.0) {
                    haptic(14L)          // 撞墙/撞顶：轻震
                }
                push()
                var tiltRest = false
                if (useTilt) {
                    if (Math.hypot(body.vx, body.vy) > TILT_REST_SPEED) throwSlowSinceMs = 0L
                    else if (throwSlowSinceMs == 0L) throwSlowSinceMs = now
                    else tiltRest = now - throwSlowSinceMs > TILT_REST_MS
                }
                if (r.atRest || tiltRest) {
                    mode = Mode.IDLE
                    snapIfNearEdge()
                    playIdle()
                    onSettled?.invoke()
                } else {
                    active = true
                }
            }
            Mode.MOVE -> {
                val plan = movePlan
                if (plan != null) {
                    val p = Motion.progress((now - clipStartMs).toDouble(), moveAnimDurationMs, moveLeadMs, moveTailMs)
                    x = plan.fromX + (plan.toX - plan.fromX) * p
                    facing = plan.dir
                    push()
                    active = p < 1.0
                }
            }
            Mode.DRIFT -> {
                tickDrift(now)
                active = true
            }
            Mode.IDLE -> {
                // v1.9 陀螺漂移：转手腕压低一侧，她就往那侧慢慢走开
                if (tiltOn && !drifting && movePlan == null && !manualClip &&
                    driftStep(1.0 / 60.0, DRIFT_START) != 0.0
                ) {
                    startDrift()
                }
            }
        }

        refit()

        // 贴边躲藏：先按当前位置重新判定贴边状态。
        // 不能只信 snapEdge——松手贴边后又被拖走时它会过期，过期会导致在屏幕中间缩出去。
        if (!dragging) {
            val dm = context.resources.displayMetrics
            val slop = SNAP_SLOP_DP * density
            val near = when {
                x <= slop -> -1
                dm.widthPixels - (x + sizePx) <= slop -> 1
                else -> 0
            }
            if (near != snapEdge) {
                snapEdge = near
                if (near == 0 && hidden) setHidden(false)
            }
        }
        // 闲置够久 → 缩进去；位移每帧平滑逼近目标
        if (allowEdgeHide && !hidden && snapEdge != 0 && now - lastInteractMs > HIDE_DELAY_MS &&
            mode == Mode.IDLE && movePlan == null && !drifting && !sleeping
        ) {
            setHidden(true)
        }
        if (hideNowPx != hideTargetPx) {
            val diff = hideTargetPx - hideNowPx
            hideNowPx = if (abs(diff) < 1.0) hideTargetPx else hideNowPx + diff * HIDE_LERP
            push()
            active = true
        }

        if (squashActive) {
            val u = (now - squashAtMs).toDouble() / Physics.SQ_DURATION_MS
            if (u >= 1.0) {
                squashActive = false
            } else {
                active = true
            }
            canvasView.invalidate()
            active = true
        }

        // 动画链由 start() 启动、由每段动画的 onEnd 续接；
        // 这里绝不能兜底调用 scheduleNext()——解码是异步的，每帧重触发会不停取消上一段解码。
        return active
    }

    fun start() {
        val (ax, ay) = anchorPixel()
        x = ax
        y = ay
        lastInteractMs = SystemClock.uptimeMillis()
        push()
        playIdle()
    }

    fun release() {
        loadToken++
        current?.stop()
        current = null
    }

    /** 点播指定动画（长按动作菜单用），播完自动回到随机链。睡着时点播会先叫醒她 */
    fun playAction(slug: String) {
        wake()
        if (sleeping) {
            sleeping = false
            onSleepStateChange?.invoke(false)
        }
        mode = Mode.IDLE
        dragging = false
        pressed = false
        val move = cfg.moves.firstOrNull { it.slug == slug }
        if (move != null) playMove(move) else play(slug, manual = true) { scheduleNext() }
    }

    /** v1.9 摇一摇：Service 收到甩动信号后调这里，给宠物一个初速走抛体物理（撞边/落地全套复用） */
    fun shakeThrow(vx: Double, vy: Double) {
        if (pressed || dragging) return
        if (sleeping) {
            sleeping = false
            onSleepStateChange?.invoke(false)
        }
        wake()
        startThrow(vx, vy)
        onThrown?.invoke()
    }

    /** 左右翻转朝向。正在走的话先停下，保证朝向和行进方向始终一致 */
    fun flip() {
        interruptWalk()
        facing = if (facing == 1) -1 else 1
        refit()
        canvasView.invalidate()
    }

    // ---------------------------------------------------------------- 画布

    inner class PetCanvas(ctx: Context) : View(ctx), Drawable.Callback {
        init {
            setWillNotDraw(false)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val d = current ?: return
            // 视图只覆盖可见范围；把整张 16:9 画布偏回包围盒原点再画
            val w = sizePx.toFloat()
            val h = heightPx.toFloat()
            val feet = h * SpriteBounds.FEET_Y / SpriteBounds.CANVAS_H
            val mirror = mirrored()
            var sy = 1.0
            if (squashActive) {
                val u = ((SystemClock.uptimeMillis() - squashAtMs).toDouble() / Physics.SQ_DURATION_MS)
                    .coerceIn(0.0, 1.0)
                sy = Physics.squashScale(u, squashAmount)
            }
            canvas.save()
            canvas.translate(-fit.left.toFloat(), -fit.top.toFloat())
            canvas.translate(w / 2f, feet)       // 以脚底中点为锚点
            canvas.scale(if (mirror) -1f else 1f, sy.toFloat())
            canvas.translate(-w / 2f, -feet)
            d.setBounds(0, 0, sizePx, heightPx)
            d.draw(canvas)
            canvas.restore()
        }

        // Drawable.Callback：动画帧推进时重绘
        override fun invalidateDrawable(who: Drawable) = invalidate()
        override fun scheduleDrawable(who: Drawable, what: Runnable, whenMs: Long) {
            // whenMs 是绝对时间（uptimeMillis）
            postDelayed(what, (whenMs - SystemClock.uptimeMillis()).coerceAtLeast(0L))
        }

        override fun unscheduleDrawable(who: Drawable, what: Runnable) {
            removeCallbacks(what)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val rawX = event.rawX.toDouble()
            val rawY = event.rawY.toDouble()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    Log.i(TAG, "-> down raw=(${rawX.toInt()},${rawY.toInt()}) win=(${windowX().toInt()},${y.toInt()})")
                    wake()
                    downRawX = rawX
                    downRawY = rawY
                    downAtMs = nowMs()
                    grabDX = rawX - windowX()
                    grabDY = rawY - this@Pet.y
                    dragging = false
                    pressed = true
                    Sfx.press()
                    longPressFired = false
                    canvasView.removeCallbacks(longPressRunnable)
                    canvasView.postDelayed(longPressRunnable, 450L)
                    mode = Mode.IDLE
                    interruptWalk()
                    trail.clear()
                    trail.add(DragSample(downAtMs, rawX, rawY))
                    body = Body(this@Pet.x, this@Pet.y, 0.0, 0.0)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    trail.add(DragSample(nowMs(), rawX, rawY))
                    if (trail.size > 64) trail.removeAt(0)
                    val dist = Math.hypot(rawX - downRawX, rawY - downRawY)
                    if (!dragging && dist > DRAG_SLOP_DP * density) {
                        dragging = true
                        pressed = false   // 一旦拖动就不再算长按
                        canvasView.removeCallbacks(longPressRunnable)
                        playDragIfAny()
                    }
                    if (dragging) {
                        mode = Mode.DRAG
                        // 从「缩进去」的状态拖出来时要把当前躲藏位移算进去：
                        // 视觉位置 = x + hideNowPx，光动 x 会让她一边探出一边跑偏
                        dragTargetX = rawX - grabDX - hideNowPx
                        dragTargetY = rawY - grabDY
                        dragVX = 0.0
                        dragVY = 0.0
                        // 拖动中让动画跟着朝向走
                        if (dragTargetX > this@Pet.x + 2) facing = 1
                        else if (dragTargetX < this@Pet.x - 2) facing = -1
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    Log.i(TAG, "-> up drag=$dragging long=$longPressFired")
                    pressed = false
                    canvasView.removeCallbacks(longPressRunnable)
                    val now = nowMs()
                    if (longPressFired) {
                        // 长按已经弹出动作菜单，抬手不再触发点击回应
                        longPressFired = false
                        dragging = false
                        return true
                    }
                    // 拖拽结束时把残余的躲藏位移并进 x，避免松手后她自己往边上滑
                    if (dragging && hideNowPx != 0.0) {
                        this@Pet.x += hideNowPx
                        hideNowPx = 0.0
                        hideTargetPx = 0.0
                    }
                    if (!dragging) {
                        Sfx.release()
                        onTap()
                    } else {
                        val trimmed = Physics.trimTrail(trail, now)
                        val v = Physics.estimateReleaseVelocity(trimmed, now, cfg.physics)
                        if (v == null) {
                            mode = Mode.IDLE
                            snapIfNearEdge()
                            playIdle()
                            onSettled?.invoke()
                        } else {
                            startThrow(v.first, v.second)
                            onThrown?.invoke()
                        }
                    }
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    pressed = false
                    canvasView.removeCallbacks(longPressRunnable)
                    val wasDragging = dragging
                    dragging = false
                    longPressFired = false
                    mode = Mode.IDLE
                    if (wasDragging) playIdle()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}