package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.TvBoxApplication
import org.json.JSONObject

/**
 * 口味信号簿：把「实际怎么看的」记成分数，喂给片库排序和 AI 推荐。
 *
 * 跟 AiTasteStore 那种用户手写的自述不同，这里是行为累出来的：
 * - 同一类型看了一半以上 → 加分
 * - 点开几分钟就退 → 减分
 * - 用户按「不感兴趣」→ 立刻重扣一次
 *
 * 按「类型」（typeName，比如「国产剧」「悬疑片」「动漫」）记账，不按片子记：
 * 单部片子看没看无所谓，类型偏好才是能跨片复用的东西。
 * 分数限幅在 -10 ~ +10，避免某一类被一次误操作永久打死。纯本地，随时可清。
 */
object TasteSignalStore {

    private const val PREF = "taste_signal"
    private const val KEY = "scores"
    private const val MIN_SCORE = -10.0
    private const val MAX_SCORE = 10.0

    @Volatile
    private var mem: MutableMap<String, Double>? = null

    private fun prefs(): android.content.SharedPreferences? = runCatching {
        TvBoxApplication.instance.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    }.getOrNull()

    @Synchronized
    private fun load(): MutableMap<String, Double> {
        mem?.let { return it }
        val p = prefs() ?: return mutableMapOf<String, Double>().also { mem = it }
        val map = runCatching {
            val raw = p.getString(KEY, null) ?: return@runCatching mutableMapOf<String, Double>()
            val obj = JSONObject(raw)
            val out = mutableMapOf<String, Double>()
            obj.keys().forEach { k ->
                val v = obj.optDouble(k, 0.0)
                if (v != 0.0) out[k] = v
            }
            out
        }.getOrDefault(mutableMapOf())
        mem = map
        return map
    }

    @Synchronized
    private fun persist(map: Map<String, Double>) {
        val p = prefs() ?: return
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        runCatching { p.edit().putString(KEY, obj.toString()).apply() }
    }

    /** 当前各类型的分数，给排序/推荐用。 */
    fun scores(): Map<String, Double> = load().toMap()

    fun scoreOf(typeName: String): Double = load()[typeName.trim()] ?: 0.0

    /**
     * 加减分。同类型的分数会累积，但夹在 ±10 之间。
     * 空类型直接忽略：拿不到类型就记账，只会污染数据。
     */
    fun bump(typeName: String, delta: Double) {
        val key = typeName.trim()
        if (key.isEmpty() || delta == 0.0) return
        val map = load()
        val next = ((map[key] ?: 0.0) + delta).coerceIn(MIN_SCORE, MAX_SCORE)
        if (next == 0.0) map.remove(key) else map[key] = next
        persist(map)
    }

    fun clear() {
        val map = load()
        map.clear()
        persist(map)
    }

    /** 给设置页显示用：分数最高的几个类型。 */
    fun topLiked(limit: Int = 5): List<Pair<String, Double>> =
        load().entries.filter { it.value > 0 }.sortedByDescending { it.value }.take(limit).map { it.key to it.value }

    fun topDisliked(limit: Int = 5): List<Pair<String, Double>> =
        load().entries.filter { it.value < 0 }.sortedBy { it.value }.take(limit).map { it.key to it.value }
}
