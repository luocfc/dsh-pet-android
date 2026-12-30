package com.dshpet.android

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 一只宠物的配置（对应 config.jsonc 的 pets[]） */
data class PetSpec(
    val id: String,
    val name: String,
    /** 宠物包围盒宽度（dp，运行时乘 density 得到 px） */
    val size: Int,
    val corner: String,
    val marginX: Int,
    val marginY: Int,
)

/** moves.actions 里的一条：动画 slug + 距离范围（基准 462px 下的像素）+ 首尾静止秒数 */
data class MoveAction(
    val slug: String,
    val minDist: Double,
    val maxDist: Double,
    /** 动作开头多少秒内不位移（起脚），对齐桌面 leadSec */
    val leadSec: Double = 2.0,
    /** 动作结尾多少秒前就到位（收脚），对齐桌面 tailSec */
    val tailSec: Double = 2.0,
)

/** 随机动作分类（小动作/玩耍/吃什么/时节/文字） */
data class AnimCategory(
    val id: String,
    val weight: Int,
    val actions: List<String>,
    val noMirror: Boolean,
)

/**
 * 运行期配置：由 tools/gen-config.mjs 从 dsh-pet 的 assets/config.jsonc 生成，
 * 只保留手机端需要的部分（动画池、权重、物理），去掉碎碎念/对话/余额/通知。
 */
class PetConfig(
    val pets: List<PetSpec>,
    val names: Map<String, String>,
    /** 动画 slug → 时长（毫秒）。手机端靠它在"播完一遍"时切下一段。 */
    val durations: Map<String, Int>,
    val idle: List<String>,
    val turn: List<String>,
    val drag: List<String>,
    val clicks: List<String>,
    val moves: List<MoveAction>,
    val moveMinDist: Double,
    val moveMaxDist: Double,
    val moveMargin: Double,
    val categories: List<AnimCategory>,
    val weightIdle: Int,
    val weightTurn: Int,
    val weightMove: Int,
    val physics: PhysicsParams,
    /** 动画名 → 可见范围（assets/sprite-bounds.json） */
    val spriteBounds: Map<String, SpriteBounds> = emptyMap(),
) {
    private val slugByName: Map<String, String> = names.entries.associate { it.value to it.key }

    /** 按动画名找 slug。slug 随素材批次变化，代码里点名某段动画一律用名字。 */
    fun slugOf(name: String): String? = slugByName[name]?.takeIf { hasSlug(it) }

    fun boundsOf(slug: String): SpriteBounds = spriteBounds[nameOf(slug)] ?: SpriteBounds.FALLBACK

    fun isNoMirror(slug: String): Boolean = categories.any { it.noMirror && slug in it.actions }

    /** slug → 可读动画名（长按菜单里显示） */
    fun nameOf(slug: String): String = names[slug] ?: slug

    /** slug → 该段动画播一遍的毫秒数（配置缺失时给个保守默认） */
    fun durationOf(slug: String): Int = durations[slug] ?: 9000

    /** 该 slug 是否在任何动画池里（睡觉 / 投喂 / 点播动画用来防「播一段不存在的」） */
    fun hasSlug(slug: String): Boolean {
        if (slug.isEmpty()) return false
        if (slug in idle || slug in turn || slug in drag || slug in clicks) return true
        for (m in moves) if (m.slug == slug) return true
        for (c in categories) if (slug in c.actions) return true
        return false
    }

    /** 「吃什么」分类里随机挑一段（投喂用）；没有就回 null */
    fun pickEat(): String? {
        // 1) 分类 id 里带「吃」（上游就叫「吃什么」）
        val byId = categories.firstOrNull { it.id.contains("吃") }?.actions
        if (byId != null && byId.isNotEmpty()) return byId.random()
        // 2) 兜底：动画名里带「吃」的分类（例如「吃白饭」），按名字找
        for (c in categories) {
            val eatActions = c.actions.filter { nameOf(it).contains("吃") }
            if (eatActions.isNotEmpty()) return eatActions.random()
        }
        return null
    }

    companion object {
        /** dsh-pet 的移动距离是「基准宠物宽 462px」下的绝对像素，运行时按 size/462 等比缩放 */
        const val PET_REF_WIDTH = 462.0

        /** 旧版 gen-config 丢掉了单项 leadSec/tailSec，这里按动画名补回上游的值 */
        private val KNOWN_TIMING = mapOf("原地左转奔跑" to Pair(1.75, 4.8))

        fun load(ctx: Context): PetConfig {
            val text = ctx.assets.open("pet-config.json").bufferedReader().use { it.readText() }
            val bounds = try {
                parseBounds(ctx.assets.open("sprite-bounds.json").bufferedReader().use { it.readText() })
            } catch (t: Throwable) {
                Diag.record(ctx, "sprite-bounds.json 读取失败", t)
                emptyMap()
            }
            return parse(text, bounds)
        }

        fun parseBounds(text: String): Map<String, SpriteBounds> {
            val root = JSONObject(text)
            val out = HashMap<String, SpriteBounds>()
            for (name in root.keys()) {
                val arr = root.optJSONArray(name) ?: continue
                val starts = ArrayList<Int>()
                val boxes = ArrayList<SpriteBox>()
                for (i in 0 until arr.length()) {
                    val e = arr.optJSONArray(i) ?: continue
                    if (e.length() < 5) continue
                    starts.add(e.getInt(0))
                    boxes.add(SpriteBox(e.getInt(1), e.getInt(2), e.getInt(3), e.getInt(4)))
                }
                if (boxes.isNotEmpty()) out[name] = SpriteBounds(starts.toIntArray(), boxes)
            }
            return out
        }

        fun parse(text: String, bounds: Map<String, SpriteBounds> = emptyMap()): PetConfig {
            val root = JSONObject(text)

            val pets = ArrayList<PetSpec>()
            val petsArr = root.optJSONArray("pets") ?: JSONArray()
            for (i in 0 until petsArr.length()) {
                val p = petsArr.getJSONObject(i)
                val pos = p.optJSONObject("position") ?: JSONObject()
                pets.add(
                    PetSpec(
                        id = p.optString("id", "main$i"),
                        name = p.optString("name", "宠物"),
                        size = p.optInt("size", 462),
                        corner = pos.optString("corner", "top-right"),
                        marginX = pos.optInt("marginX", 24),
                        marginY = pos.optInt("marginY", 100),
                    )
                )
            }

            val anims = root.getJSONObject("animations")
            val names = HashMap<String, String>()
            root.optJSONObject("names")?.let { n ->
                for (k in n.keys()) names[k] = n.optString(k, k)
            }
            val durations = HashMap<String, Int>()
            root.optJSONObject("durations")?.let { d ->
                for (k in d.keys()) durations[k] = d.optInt(k, 0)
            }
            val idle = anims.stringList("idle")
            val turn = anims.stringList("turn")
            val drag = anims.stringList("drag")
            val clicks = anims.stringList("clicks")

            var moveMin = 60.0
            var moveMax = 240.0
            var moveMargin = 20.0
            var moveLead = 2.0
            var moveTail = 2.0
            val moves = ArrayList<MoveAction>()
            anims.optJSONObject("moves")?.let { mv ->
                mv.optJSONObject("default")?.let { d ->
                    moveMin = d.optDouble("minDist", moveMin)
                    moveMax = d.optDouble("maxDist", moveMax)
                    moveMargin = d.optDouble("margin", moveMargin)
                    moveLead = d.optDouble("leadSec", moveLead)
                    moveTail = d.optDouble("tailSec", moveTail)
                }
                mv.optJSONArray("actions")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val a = arr.getJSONObject(i)
                        val params = a.optJSONObject("params")
                        // pet-config 里单项字段可能在顶层，也可能在 params 里（对齐桌面 moveParamsFor）
                        fun num(key: String, fallback: Double): Double =
                            when {
                                a.has(key) -> a.optDouble(key, fallback)
                                params != null && params.has(key) -> params.optDouble(key, fallback)
                                else -> fallback
                            }
                        val known = KNOWN_TIMING[names[a.optString("name", "")]]
                        moves.add(
                            MoveAction(
                                slug = a.optString("name", ""),
                                minDist = num("minDist", moveMin),
                                maxDist = num("maxDist", moveMax),
                                leadSec = num("leadSec", known?.first ?: moveLead),
                                tailSec = num("tailSec", known?.second ?: moveTail),
                            )
                        )
                    }
                }
            }

            val cats = ArrayList<AnimCategory>()
            anims.optJSONArray("categories")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val c = arr.getJSONObject(i)
                    cats.add(
                        AnimCategory(
                            id = c.optString("id", "cat$i"),
                            weight = c.optInt("weight", 0),
                            actions = c.stringList("actions"),
                            noMirror = c.optBoolean("noMirror", false),
                        )
                    )
                }
            }

            val w = root.optJSONObject("animationWeights") ?: JSONObject()
            val ph = root.optJSONObject("physics") ?: JSONObject()

            val cfg = PetConfig(
                pets = pets,
                names = names,
                durations = durations,
                idle = idle,
                turn = turn,
                drag = drag,
                clicks = clicks,
                moves = moves,
                moveMinDist = moveMin,
                moveMaxDist = moveMax,
                moveMargin = moveMargin,
                categories = cats,
                weightIdle = w.optInt("idle", 10),
                weightTurn = w.optInt("turn", 5),
                weightMove = w.optInt("move", 5),
                physics = PhysicsParams(
                    gravity = ph.optDouble("gravity", 1400.0),
                    restitution = ph.optDouble("restitution", 0.78),
                    groundFriction = ph.optDouble("groundFriction", 2.5),
                    ceilingBounce = ph.optBoolean("ceilingBounce", true),
                    throwPower = ph.optDouble("throwPower", 1.0),
                ),
                spriteBounds = bounds,
            )
            if (cfg.pets.isEmpty()) throw IllegalStateException("pet-config.json 里没有任何宠物")
            if (cfg.idle.isEmpty() && cfg.categories.all { it.actions.isEmpty() }) {
                throw IllegalStateException("pet-config.json 里没有可用动画")
            }
            return cfg
        }

        private fun JSONObject.stringList(key: String): List<String> {
            val arr = optJSONArray(key) ?: return emptyList()
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val v = arr.optString(i, "")
                if (v.isNotEmpty()) out.add(v)
            }
            return out
        }
    }
}
