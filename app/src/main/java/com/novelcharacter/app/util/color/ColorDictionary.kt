package com.novelcharacter.app.util.color

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

data class ColorEntry(
    val rgb: Int,
    val koreanName: String,
    val originalName: String = "",
    val meaning: String = "",
    val association: String = "",
    val hexBasis: String = "",
    val source: String = ""
) {
    val name get() = koreanName.ifBlank { originalName }
}

data class ColorPack(
    val id: String,
    val name: String,
    val attribution: String,
    val entries: List<ColorEntry>
)

class ColorDictionary(val packs: List<ColorPack>) {
    data class Match(val pack: ColorPack, val entry: ColorEntry)

    private val indexed = packs.flatMap { pack -> pack.entries.map { Match(pack, it) } }
    private val coords = FloatArray(3 * indexed.size)
    private val families = Array(ColorFamily.entries.size) { ArrayList<Int>() }
    private val names = HashMap<String, MutableList<Match>>()

    init {
        indexed.forEachIndexed { index, match ->
            val lab = ColorSpace.toLab(match.entry.rgb)
            coords[index * 3] = lab.l.toFloat()
            coords[index * 3 + 1] = lab.a.toFloat()
            coords[index * 3 + 2] = lab.b.toFloat()
            families[ColorFamily.of(lab.toLch()).ordinal].add(index)
            for (name in listOf(match.entry.koreanName, match.entry.originalName).map(::nameKey).distinct()) {
                if (name.isNotEmpty()) names.getOrPut(name) { ArrayList() }.add(match)
            }
        }
    }

    fun named(name: String, packs: Set<String>? = null): Match? =
        names[nameKey(name)]?.firstOrNull { packs == null || it.pack.id in packs }

    fun search(query: String, packs: Set<String>? = null, limit: Int = 60): List<Match> {
        val key = nameKey(query)
        if (key.isEmpty()) return emptyList()
        val exact = names[key].orEmpty().asSequence()
        val partial = indexed.asSequence().filter {
            nameKey(it.entry.koreanName).contains(key) || nameKey(it.entry.originalName).contains(key)
        }
        return (exact + partial).filter { packs == null || it.pack.id in packs }.distinct().take(limit).toList()
    }

    fun inFamily(family: ColorFamily, packs: Set<String>? = null): Sequence<Match> =
        families[family.ordinal].asSequence().map { indexed[it] }.filter { packs == null || it.pack.id in packs }

    fun colors(packs: Set<String>? = null): Sequence<Int> =
        indexed.asSequence().filter { packs == null || it.pack.id in packs }.map { it.entry.rgb }

    fun entry(rgb: Int, packs: Set<String>? = null): Match? = nearest(rgb, packs)?.takeIf { it.entry.rgb == rgb }

    fun nearest(rgb: Int, packs: Set<String>? = null): Match? {
        val (l, a, b) = ColorSpace.toLab(rgb)
        var best = -1
        var distance = Double.POSITIVE_INFINITY
        for (index in indexed.indices) {
            if (packs != null && indexed[index].pack.id !in packs) continue
            val offset = index * 3
            val dl = l - coords[offset]
            val da = a - coords[offset + 1]
            val db = b - coords[offset + 2]
            val next = dl * dl + da * da + db * db
            if (next < distance) {
                best = index
                distance = next
            }
        }
        return indexed.getOrNull(best)
    }

    fun nearby(rgb: Int, packs: Set<String>? = null, count: Int = 4): List<Match> {
        val lab = ColorSpace.toLab(rgb)
        val candidates = indexed.indices.asSequence()
            .filter { packs == null || indexed[it].pack.id in packs }
            .distinctBy { indexed[it].entry.rgb }
        val closest = java.util.PriorityQueue<Pair<Double, Int>>(
            compareByDescending<Pair<Double, Int>> { it.first }.thenByDescending { it.second }
        )
        if (count <= 0) return emptyList()
        for (i in candidates) {
            val offset = 3 * i
            val dl = lab.l - coords[offset]
            val da = lab.a - coords[offset + 1]
            val db = lab.b - coords[offset + 2]
            val distance = dl * dl + da * da + db * db
            if (closest.size < count || distance < (closest.peek()?.first ?: Double.POSITIVE_INFINITY)) {
                if (closest.size == count) closest.poll()
                closest.add(distance to i)
            }
        }
        return closest.sortedWith(compareBy<Pair<Double, Int>> { it.first }.thenBy { it.second })
            .map { indexed[it.second] }
    }

    /** Row-major cells, from light to dark and muted to vivid. Empty cells keep their position. */
    fun variants(family: ColorFamily, packs: Set<String>? = null, hue: Double? = null): List<Match?> {
        val best = arrayOfNulls<Match>(25)
        val errors = DoubleArray(25) { Double.POSITIVE_INFINITY }
        for (index in families[family.ordinal]) {
            val match = indexed[index]
            if (packs != null && match.pack.id !in packs) continue
            val offset = index * 3
            val lightness = coords[offset].toDouble()
            val a = coords[offset + 1].toDouble()
            val b = coords[offset + 2].toDouble()
            val chroma = hypot(a, b)
            val cell = variantCell(lightness, chroma)
            val row = cell / 5
            val col = cell % 5
            val hueError = if (hue == null) 0.0 else abs(hueOffset(Math.toDegrees(atan2(b, a)), hue)) / 360.0
            val error = hypot(lightness - (4.5 - row) / 5, chroma - (col + 0.5) * 0.06) + hueError
            if (error < errors[cell]) {
                best[cell] = match
                errors[cell] = error
            }
        }
        return best.asList()
    }

    fun familyHueRange(family: ColorFamily, packs: Set<String>? = null): ClosedFloatingPointRange<Double>? {
        if (family == ColorFamily.NEUTRAL) return null
        val center = ColorSpace.toLch(family.representative).h
        var min = Double.POSITIVE_INFINITY
        var max = Double.NEGATIVE_INFINITY
        for (index in families[family.ordinal]) {
            if (packs != null && indexed[index].pack.id !in packs) continue
            val offset = index * 3
            val angle = Math.toDegrees(atan2(coords[offset + 2].toDouble(), coords[offset + 1].toDouble()))
            val hue = center + hueOffset(angle, center)
            min = minOf(min, hue)
            max = maxOf(max, hue)
        }
        return if (max - min >= 1.0) min..max else null
    }

    private fun nameKey(value: String): String = value.trim().lowercase(Locale.ROOT)

    companion object {
        fun variantCell(rgb: Int): Int = ColorSpace.toLch(rgb).let { variantCell(it.l, it.c) }

        private fun variantCell(lightness: Double, chroma: Double): Int {
            val row = 4 - (lightness * 5).toInt().coerceIn(0, 4)
            val column = (chroma / 0.06).toInt().coerceIn(0, 4)
            return row * 5 + column
        }

        internal fun hueOffset(angle: Double, center: Double): Double = (angle - center + 180).mod(360.0) - 180
    }
}
