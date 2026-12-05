package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig
import kotlin.math.roundToInt

object ColorAnalytics {
    const val FILTER_FAMILY = "color_family"
    const val FILTER_NEAR = "color_near"

    fun isColorFilter(mode: String): Boolean = mode == FILTER_FAMILY || mode == FILTER_NEAR

    fun filter(mode: String, parameters: List<String>): ((ColorValue) -> Boolean)? = when (mode) {
        FILTER_FAMILY -> {
            val families = ColorFamily.entries.filterTo(HashSet()) { it.name in parameters }
            val matches: (ColorValue) -> Boolean = { value ->
                val family = when (value) {
                    is ColorValue.Exact -> ColorFamily.of(value.rgb)
                    is ColorValue.Approximate -> value.family
                    is ColorValue.Unreadable -> null
                }
                family != null && family in families
            }
            matches.takeIf { families.isNotEmpty() }
        }
        FILTER_NEAR -> {
            val rgb = parameters.firstOrNull()?.let { ColorValue.exactRgb(it) }
            val radius = parameters.getOrNull(1)?.toDoubleOrNull()
            if (rgb == null || radius == null || radius !in 0.0..0.5) null else {
                val base = ColorSpace.toLab(rgb)
                val predicate: (ColorValue) -> Boolean = { value ->
                    value is ColorValue.Exact && base.distanceSquared(ColorSpace.toLab(value.rgb)) <= radius * radius
                }
                predicate
            }
        }
        else -> null
    }
    data class Source(
        val mode: ColorFieldConfig.Mode,
        val values: Map<String, Int>,
        val labels: Map<String, Int> = emptyMap(),
        /**
         * 짝이 있는 주인의 값 하나씩 — (값 글자, 그 주인의 [ColorResolution]). [values]에서는 빠져 있어야 한다
         * (설계 color_owner_override 5장: 접힌 표에서 빼어 따로 센다).
         */
        val owned: List<Pair<String, ColorResolution>> = emptyList()
    )

    data class Point(val rgb: Int, val hue: Double, val lightness: Double, val count: Int)

    data class Distribution(
        val families: Map<ColorFamily, Int>,
        val lightness: List<Int>,
        val chroma: List<Int>,
        val points: List<Point>,
        val approximate: Int,
        val unreadable: Int
    ) {
        val withoutDistinctHue: Int get() = lightness.sum() - points.sumOf { it.count }
    }

    data class Result(val overall: Distribution, val slots: Map<String, Distribution>)

    private data class Sample(val coordinates: ColorSpace.Lch, val family: ColorFamily)

    private class Counter {
        private val families = linkedMapOf<ColorFamily, Int>()
        private val lightness = IntArray(5)
        private val chroma = IntArray(5)
        private val exact = LinkedHashMap<Int, Point>()
        private var approximates = 0
        private var unknown = 0

        fun add(color: ColorValue, n: Int, sample: Sample?) {
            if (sample == null) {
                unknown += n
                return
            }
            val family = if (color is ColorValue.Approximate) color.family else sample.family
            families[family] = (families[family] ?: 0) + n
            if (color is ColorValue.Approximate) {
                approximates += n
                return
            }
            val coordinates = sample.coordinates
            lightness[(coordinates.l * 5).toInt().coerceIn(0, 4)] += n
            chroma[(coordinates.c / 0.06).toInt().coerceIn(0, 4)] += n
            if (color is ColorValue.Exact && ColorHarmony.isChromatic(coordinates)) {
                val seen = exact[color.rgb]
                exact[color.rgb] = Point(color.rgb, coordinates.h, coordinates.l, n + (seen?.count ?: 0))
            }
        }

        fun result() = Distribution(families.toMap(), lightness.toList(), chroma.toList(),
            exact.values.toList(), approximates, unknown)
    }

    fun analyze(sources: List<Source>, dictionary: ColorDictionary? = null): Result {
        val overall = Counter()
        val slots = LinkedHashMap<String, Counter>()
        val samples = HashMap<Int, Sample>()
        fun add(token: ColorValue.Token, color: ColorValue, n: Int) {
            val rgb = when (color) {
                is ColorValue.Exact -> color.rgb
                is ColorValue.Approximate -> color.rgb
                is ColorValue.Unreadable -> null
            }
            val sample = rgb?.let {
                samples.getOrPut(it) {
                    val lch = ColorSpace.toLch(it)
                    Sample(lch, ColorFamily.of(lch))
                }
            }
            overall.add(color, n, sample)
            token.slot?.let { slots.getOrPut(it) { Counter() }.add(color, n, sample) }
        }
        for (source in sources) {
            val parsed = HashMap<String, ColorValue>()
            for ((raw, n) in source.values) {
                if (n < 1) continue
                for (token in ColorValue.parseList(raw, source.mode)) {
                    val color = parsed.getOrPut(token.raw) {
                        ColorValue.parse(token.raw) { label ->
                            source.labels[ColorNames.key(label)] ?: dictionary?.named(label)?.entry?.rgb
                        }
                    }
                    add(token, color, n)
                }
            }
            for ((raw, resolution) in source.owned) {
                for (token in ColorValue.parseList(raw, source.mode)) add(token, resolution.resolve(token), 1)
            }
        }
        return Result(overall.result(), slots.mapValues { it.value.result() })
    }

    /** Fixed-width key for the existing list sort cache and null-last comparator. */
    fun orderKey(value: ColorValue): String? {
        val (rgb, family) = when (value) {
            is ColorValue.Exact -> value.rgb to ColorFamily.of(value.rgb)
            is ColorValue.Approximate -> value.rgb to value.family
            is ColorValue.Unreadable -> return null
        }
        val color = ColorSpace.toLch(rgb)
        val hue = if (family == ColorFamily.NEUTRAL) 0 else (color.h * 100).roundToInt()
        val lightness = (color.l * 10000).roundToInt().coerceIn(0, 10_000)
        return family.ordinal.toString().padStart(2, '0') +
            hue.toString().padStart(5, '0') + lightness.toString().padStart(5, '0')
    }
}
