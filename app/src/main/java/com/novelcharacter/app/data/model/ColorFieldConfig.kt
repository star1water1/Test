package com.novelcharacter.app.data.model

import com.novelcharacter.app.util.stringOrNull
import org.json.JSONArray
import org.json.JSONObject

data class ColorFieldConfig(
    val mode: Mode = Mode.SINGLE,
    val slots: List<String> = emptyList(),
    val snapDefault: Boolean = false,
    /** 필드 설정에서 [snapDefault]를 마지막으로 바꾼 시각(ms). 창의 맞추기 기억과 어느 쪽이 나중인지 가린다(설계 3-C). */
    val snapDefaultChangedAt: Long = 0L,
    val packs: List<String>? = null,
    val random: RandomConfig = RandomConfig()
) {
    enum class Mode(val key: String) { SINGLE("single"), LIST("list"), SLOTS("slots") }

    enum class Range(val key: String) {
        NATURAL_HAIR("natural_hair"), NATURAL_EYE("natural_eye"), SKIN("skin"),
        ALL("all"), LIBRARY("library"), CUSTOM("custom")
    }

    data class Bounds(
        val lMin: Double = 0.0,
        val lMax: Double = 1.0,
        val cMin: Double = 0.0,
        val cMax: Double = 0.4,
        val hFrom: Double = 0.0,
        val hTo: Double = 360.0
    )

    data class RandomConfig(
        val enabled: Boolean = false,
        val range: Range = Range.ALL,
        val custom: Bounds = Bounds()
    )

    fun writeTo(config: JSONObject) {
        val color = config.optJSONObject(KEY) ?: JSONObject()
        color.put("mode", mode.key)
        color.put("slots", JSONArray(slots))
        color.put("snapDefault", snapDefault)
        if (snapDefaultChangedAt > 0L) color.put("snapDefaultChangedAt", snapDefaultChangedAt) else color.remove("snapDefaultChangedAt")
        if (packs == null) color.remove("packs") else color.put("packs", JSONArray(packs))
        val randomJson = color.optJSONObject("random") ?: JSONObject()
        randomJson.put("enabled", random.enabled)
        randomJson.put("range", random.range.key)
        val bounds = random.custom
        val custom = randomJson.optJSONObject("custom") ?: JSONObject()
        custom.put("lMin", bounds.lMin).put("lMax", bounds.lMax)
            .put("cMin", bounds.cMin).put("cMax", bounds.cMax)
            .put("hFrom", bounds.hFrom).put("hTo", bounds.hTo)
        randomJson.put("custom", custom)
        color.put("random", randomJson)
        config.put(KEY, color)
    }

    companion object {
        const val KEY = "color"

        private val cache = ConfigParseCache { raw -> parse(runCatching { JSONObject(raw) }.getOrNull()) }

        fun fromConfig(raw: String): ColorFieldConfig = cache.get(raw)

        fun isValidSlot(name: String): Boolean = name.isNotBlank() && ':' !in name && ',' !in name

        private fun parse(config: JSONObject?): ColorFieldConfig {
            val color = config?.optJSONObject(KEY) ?: return ColorFieldConfig()
            val random = color.optJSONObject("random")
            val custom = random?.optJSONObject("custom")
            return ColorFieldConfig(
                mode = Mode.entries.firstOrNull { it.key == color.stringOrNull("mode") } ?: Mode.SINGLE,
                slots = color.optJSONArray("slots").strings().filter(::isValidSlot),
                snapDefault = color.optBoolean("snapDefault"),
                snapDefaultChangedAt = color.optLong("snapDefaultChangedAt").coerceAtLeast(0L),
                packs = color.optJSONArray("packs")?.strings(),
                random = RandomConfig(
                    enabled = random?.optBoolean("enabled") == true,
                    range = Range.entries.firstOrNull { it.key == random?.stringOrNull("range") } ?: Range.ALL,
                    custom = Bounds(
                        lMin = custom.number("lMin", 0.0),
                        lMax = custom.number("lMax", 1.0),
                        cMin = custom.number("cMin", 0.0),
                        cMax = custom.number("cMax", 0.4),
                        hFrom = custom.number("hFrom", 0.0),
                        hTo = custom.number("hTo", 360.0)
                    )
                )
            )
        }

        private fun JSONArray?.strings(): List<String> =
            (0 until (this?.length() ?: 0)).mapNotNull { (this?.opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty) }.distinct()

        private fun JSONObject?.number(key: String, fallback: Double): Double =
            this?.optDouble(key, fallback)?.takeIf(Double::isFinite) ?: fallback
    }
}
