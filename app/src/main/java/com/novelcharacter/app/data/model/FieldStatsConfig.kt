package com.novelcharacter.app.data.model

import org.json.JSONArray
import org.json.JSONObject
import com.novelcharacter.app.util.stringOr

/**
 * 필드별 통계 분석 설정.
 * FieldDefinition.config JSON의 "stats" 객체에 저장됨.
 */
data class FieldStatsConfig(
    val enabled: Boolean = true,
    val analyses: List<AnalysisEntry> = listOf(AnalysisEntry()),
    val binning: BinningConfig? = null,
    val valueLabels: Map<String, String> = emptyMap(),
    /** 값 → 카테고리 매핑. 예: "청염" → "불", "흑염" → "불", "빙결" → "얼음" */
    val valueCategories: Map<String, String> = emptyMap(),
    /** 통계 그룹핑 기준: "value"(기본값별), "category"(카테고리별), "both"(둘 다) */
    val statsGroupBy: String = "value"
) {
    data class AnalysisEntry(
        val type: StatsType = StatsType.DISTRIBUTION,
        val chart: ChartType = ChartType.PIE,
        val limit: Int = 10,
        /** 파트별 분석 시 파트 라벨 (런타임 전용, JSON 저장 안 됨) */
        val label: String = ""
    )

    data class BinningConfig(
        val mode: String = "auto",
        val ranges: List<String> = emptyList()
    ) {
        fun parseRanges(): List<BinRange> {
            return ranges.mapNotNull { rangeStr ->
                val parts = rangeStr.split(":")
                if (parts.size != 2) return@mapNotNull null
                val rangePart = parts[0].trim()
                val label = parts[1].trim()
                when {
                    rangePart.startsWith("~") -> {
                        val max = rangePart.removePrefix("~").trim().toFloatOrNull() ?: return@mapNotNull null
                        BinRange(null, max, label)
                    }
                    rangePart.endsWith("~") -> {
                        val min = rangePart.removeSuffix("~").trim().toFloatOrNull() ?: return@mapNotNull null
                        BinRange(min, null, label)
                    }
                    rangePart.contains("~") -> {
                        val (minStr, maxStr) = rangePart.split("~", limit = 2)
                        val min = minStr.trim().toFloatOrNull() ?: return@mapNotNull null
                        val max = maxStr.trim().toFloatOrNull() ?: return@mapNotNull null
                        BinRange(min, max, label)
                    }
                    else -> null
                }
            }
        }
    }

    data class BinRange(val min: Float?, val max: Float?, val label: String) {
        /** 값이 이 구간에 속하는지 판별. 하한 포함, 상한 미포함 (마지막 구간은 상한도 포함). */
        fun contains(value: Float): Boolean {
            val aboveMin = min == null || value >= min
            val belowMax = max == null || value < max
            return aboveMin && belowMax
        }

        /** 마지막 구간용: 상한도 포함 */
        fun containsInclusive(value: Float): Boolean {
            val aboveMin = min == null || value >= min
            val belowMax = max == null || value <= max
            return aboveMin && belowMax
        }
    }

    enum class StatsType(val key: String, val label: String) {
        DISTRIBUTION("distribution", "값 분포 (비율)"),
        NUMERIC("numeric", "수치 요약 (최소/최대/평균)"),
        RANKING("ranking", "값 순위 (TOP N)");

        companion object {
            fun fromKey(key: String?): StatsType =
                entries.find { it.key == key } ?: DISTRIBUTION

            fun labels(): List<String> = entries.map { it.label }

            /**
             * 이 타입에 열어 줄 분석 방법 (B-55 — 종전에는 타입 이름 문자열을 견줬다).
             *
             * **[NUMERIC]이 열리는가가 이 표의 전부다** — 값이 수로 읽히지 않는 타입에서
             * 최소/최대/평균은 뜻이 없다. `null`(모르는 타입)은 [DISTRIBUTION]·[RANKING]만
             * 주는데, 그 둘은 값을 **글자 그대로** 세므로 어떤 값이 와도 거짓을 말하지 않는다.
             */
            fun forFieldType(fieldType: FieldType?): List<StatsType> = when (fieldType) {
                FieldType.NUMBER, FieldType.CALCULATED, FieldType.BODY_SIZE ->
                    listOf(DISTRIBUTION, NUMERIC, RANKING)
                FieldType.TEXT, FieldType.SELECT, FieldType.MULTI_TEXT, FieldType.GRADE, FieldType.COLOR ->
                    listOf(DISTRIBUTION, RANKING)
                null -> listOf(DISTRIBUTION, RANKING)
            }
        }
    }

    enum class ChartType(val key: String, val label: String) {
        PIE("pie", "원형 차트"),
        BAR("bar", "막대 차트"),
        HORIZONTAL_BAR("horizontal_bar", "가로 막대"),
        DONUT("donut", "도넛 차트");

        companion object {
            fun fromKey(key: String?): ChartType =
                entries.find { it.key == key } ?: PIE

            fun labels(): List<String> = entries.map { it.label }
        }
    }

    /** 저장값 → 표시 라벨 변환 */
    fun applyLabel(rawValue: String): String = valueLabels[rawValue] ?: rawValue

    /** 저장값 → 카테고리 변환. 매핑 없으면 원래 값 반환 */
    fun applyCategory(rawValue: String): String = valueCategories[rawValue] ?: rawValue

    /** statsGroupBy 설정에 따라 분석용 키 목록 반환 */
    fun resolveStatsKeys(rawValue: String): List<String> {
        val label = applyLabel(rawValue)
        val category = valueCategories[rawValue]
        return when (statsGroupBy) {
            "category" -> listOf(category ?: label)
            "both" -> if (category != null) listOf(label, category) else listOf(label)
            else -> listOf(label)  // "value" (default)
        }
    }

    /** 숫자값 → 구간 라벨 변환 */
    fun applyBinning(numericValue: Float): String? {
        val config = binning ?: return null
        if (config.mode == "auto") return null
        val ranges = config.parseRanges()
        if (ranges.isEmpty()) return null
        // 마지막 구간은 상한 포함 (경계값 이중 집계 방지)
        val lastRange = ranges.last()
        for (range in ranges) {
            val matches = if (range === lastRange) range.containsInclusive(numericValue) else range.contains(numericValue)
            if (matches) return range.label
        }
        return null
    }

    companion object {
        private const val KEY_STATS = "stats"

        fun fromConfig(configJson: String): FieldStatsConfig {
            return try {
                val root = JSONObject(configJson)
                val stats = root.optJSONObject(KEY_STATS) ?: return FieldStatsConfig()

                val enabled = stats.optBoolean("enabled", true)

                val analyses = mutableListOf<AnalysisEntry>()
                val analysesArr = stats.optJSONArray("analyses")
                if (analysesArr != null) {
                    for (i in 0 until analysesArr.length()) {
                        val obj = analysesArr.getJSONObject(i)
                        analyses.add(
                            AnalysisEntry(
                                type = StatsType.fromKey(obj.stringOr("type")),
                                chart = ChartType.fromKey(obj.stringOr("chart")),
                                limit = obj.optInt("limit", 10)
                            )
                        )
                    }
                }
                if (analyses.isEmpty()) analyses.add(AnalysisEntry())

                val binningObj = stats.optJSONObject("binning")
                val binning = if (binningObj != null) {
                    val ranges = mutableListOf<String>()
                    val rangesArr = binningObj.optJSONArray("ranges")
                    if (rangesArr != null) {
                        for (i in 0 until rangesArr.length()) {
                            ranges.add(rangesArr.getString(i))
                        }
                    }
                    BinningConfig(
                        mode = binningObj.stringOr("mode", "auto"),
                        ranges = ranges
                    )
                } else null

                val valueLabels = mutableMapOf<String, String>()
                val labelsObj = stats.optJSONObject("valueLabels")
                if (labelsObj != null) {
                    val keys = labelsObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        valueLabels[k] = labelsObj.getString(k)
                    }
                }

                val valueCategories = mutableMapOf<String, String>()
                val categoriesObj = stats.optJSONObject("valueCategories")
                if (categoriesObj != null) {
                    val keys = categoriesObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        valueCategories[k] = categoriesObj.getString(k)
                    }
                }

                val statsGroupBy = stats.stringOr("statsGroupBy", "value")

                FieldStatsConfig(enabled, analyses, binning, valueLabels, valueCategories, statsGroupBy)
            } catch (_: Exception) {
                FieldStatsConfig()
            }
        }

        fun applyToConfig(existingConfig: String, statsConfig: FieldStatsConfig): String {
            val root = try {
                JSONObject(existingConfig)
            } catch (_: Exception) {
                JSONObject()
            }

            val stats = JSONObject().apply {
                put("enabled", statsConfig.enabled)

                val analysesArr = JSONArray()
                for (entry in statsConfig.analyses) {
                    analysesArr.put(JSONObject().apply {
                        put("type", entry.type.key)
                        put("chart", entry.chart.key)
                        put("limit", entry.limit)
                    })
                }
                put("analyses", analysesArr)

                if (statsConfig.binning != null) {
                    put("binning", JSONObject().apply {
                        put("mode", statsConfig.binning.mode)
                        val rangesArr = JSONArray()
                        statsConfig.binning.ranges.forEach { rangesArr.put(it) }
                        put("ranges", rangesArr)
                    })
                }

                if (statsConfig.valueLabels.isNotEmpty()) {
                    put("valueLabels", JSONObject().apply {
                        statsConfig.valueLabels.forEach { (k, v) -> put(k, v) }
                    })
                }

                if (statsConfig.valueCategories.isNotEmpty()) {
                    put("valueCategories", JSONObject().apply {
                        statsConfig.valueCategories.forEach { (k, v) -> put(k, v) }
                    })
                }

                if (statsConfig.statsGroupBy != "value") {
                    put("statsGroupBy", statsConfig.statsGroupBy)
                }
            }

            root.put(KEY_STATS, stats)
            return root.toString()
        }
    }
}
