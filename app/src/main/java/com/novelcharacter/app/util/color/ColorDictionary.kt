package com.novelcharacter.app.util.color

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

/**
 * 색 사전 — 묶음들의 이름·색 색인.
 *
 * [memory]가 있으면 [named]는 **한번 답한 말에 늘 같은 색으로 답한다**(설계 `docs/color_name_memory_design_2026-12.md`).
 * 색을 그리는 모든 자리가 이름을 이 한 곳에 묻기 때문에, 묶음이 바뀌어도(업데이트·들이기·지우기) 이미 본 말의
 * 색은 어느 화면에서나 같이 유지된다. 이름 말고 색으로 찾는 일([nearest]·[search]·[variants] 등)은 기억과 무관하다.
 */
class ColorDictionary(
    val packs: List<ColorPack>,
    private val memory: ColorNameMemoryBook? = null,
    /** 거짓이면 기억을 읽기만 하고 새로 기억하지 않는다 — 읽지 못한 사전이 빠진 동안(그 사이의 답은 임시다). */
    private val learn: Boolean = true
) {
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

    /**
     * 이름의 색 — 기억이 있으면 기억으로, 없으면 사전으로 답하고 그 답을 기억한다.
     *
     * [packs]로 좁혀 묻는 것(묶음 지우기의 영향 계산)은 기억을 **읽기만** 한다 — 좁힌 사전의 답은 사용자가 본
     * 색이 아니므로 기억하지 않는다. 기억한 말은 묶음을 좁혀도 같은 색이다: 그 묶음이 사라져도 색은 남는다.
     */
    fun named(name: String, packs: Set<String>? = null): Match? = lookup(name, packs, remember = packs == null)

    /**
     * [named]와 같은 답이되 **기억하지 않는다** — 사용자가 보지 않는 자리(가져오기의 형식 검사)가 묻을 때.
     * 그 자리에서 기억하면 되돌려진 가져오기의 말까지 남는다. 가져오기가 커밋되면 뒤이은 훑기가 저장된 말만
     * 기억한다. 편집 화면은 [named]를 쓴다 — 거기서 보인 색은 사용자가 본 색이라 기억하는 것이 원칙에 맞다.
     */
    fun peekNamed(name: String): Match? = lookup(name, null, remember = false)

    private fun lookup(name: String, packs: Set<String>?, remember: Boolean): Match? {
        val remembered = memory?.get(name)
        val live = liveNamed(name, packs)
        if (remembered != null) {
            // 같은 색이면 사전의 항목(묶음·뜻)을 그대로 준다 — 보이는 정보가 줄지 않게.
            return live?.takeIf { it.entry.rgb == remembered.rgb }
                ?: Match(REMEMBERED_PACK, ColorEntry(rgb = remembered.rgb, koreanName = remembered.word, source = remembered.source))
        }
        if (live != null && remember && learn) memory?.remember(name, live.entry.rgb, live.pack.name)
        return live
    }

    /** 기억을 거치지 않은 지금 사전의 답 — 다시 맞추기가 기억과 견줄 때 쓴다. */
    fun liveNamed(name: String, packs: Set<String>? = null): Match? =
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

    private fun nameKey(value: String): String = ColorNameMemoryBook.key(value)

    companion object {
        /** 기억한 색이 지금 사전에 없을 때 답에 붙는 자리 — 묶음 목록([packs])에는 들지 않는다. */
        val REMEMBERED_PACK = ColorPack("remembered", "기억한 색", "", emptyList())

        fun variantCell(rgb: Int): Int = ColorSpace.toLch(rgb).let { variantCell(it.l, it.c) }

        private fun variantCell(lightness: Double, chroma: Double): Int {
            val row = 4 - (lightness * 5).toInt().coerceIn(0, 4)
            val column = (chroma / 0.06).toInt().coerceIn(0, 4)
            return row * 5 + column
        }

        internal fun hueOffset(angle: Double, center: Double): Double = (angle - center + 180).mod(360.0) - 180
    }
}
