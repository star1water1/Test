package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.util.color.ColorHarmony.Relation
import com.novelcharacter.app.util.color.ColorRandom.Candidate
import kotlin.random.Random

object ColorPalette {
    data class Slot(
        val key: String,
        val locked: Boolean,
        val current: Int?,
        val pool: List<Candidate>
    )

    enum class ResultStatus { BASE, MATCH, LIMITED, OUTSIDE, UNCHANGED, FREE }
    enum class EmptyReason { ALL_LOCKED, NO_CANDIDATES, NO_PAIR, NO_CHANGES }

    data class Choice(val key: String, val rgb: Int?, val replace: Boolean, val status: ResultStatus)
    data class Option(val relation: Relation?, val baseKey: String?, val choices: List<Choice>)
    data class Recommendations(val options: List<Option>, val emptyReason: EmptyReason? = null)

    class Edit(private val before: String, private val applied: String, private val config: ColorFieldConfig) {
        private val previous = ColorValue.parseList(before, config.mode)
        private val next = ColorValue.parseList(applied, config.mode)

        /** Null means a changed color has since been edited, so the whole palette undo must expire. */
        fun restore(current: String): String? {
            if (current == applied) return before
            if (config.mode == ColorFieldConfig.Mode.SINGLE) return null
            val colors = ColorValue.parseList(current, config.mode).toMutableList()
            if (config.mode == ColorFieldConfig.Mode.SLOTS) {
                // Duplicate slot labels have no stable identity after unrelated edits.
                // A complete undo above is safe; a partial positional undo could duplicate or replace an orphan.
                if (listOf(previous, next, colors).any { tokens ->
                        val assigned = tokens.mapNotNull { it.slot }.filter { it in config.slots }
                        assigned.distinct().size != assigned.size
                    }) return null
                for (slot in config.slots) {
                    val old = previous.firstOrNull { it.slot == slot }
                    val expected = next.firstOrNull { it.slot == slot }
                    if (old == expected) continue
                    val index = colors.indexOfFirst { it.slot == slot }
                    if (colors.getOrNull(index) != expected) return null
                    if (old != null && index >= 0) colors[index] = old
                    else if (old != null) colors.add(old)
                    else if (index >= 0) colors.removeAt(index)
                }
            } else {
                for (index in next.indices.reversed()) {
                    val old = previous.getOrNull(index)
                    if (old == next[index]) continue
                    if (colors.getOrNull(index) != next[index]) return null
                    if (old == null) colors.removeAt(index) else colors[index] = old
                }
            }
            return ColorValue.joinList(colors, config.mode)
        }
    }

    fun recommend(
        slots: List<Slot>,
        relation: Relation?,
        automatic: Boolean,
        random: Random = Random.Default
    ): Recommendations {
        val open = slots.filter { !it.locked }
        if (open.isEmpty()) return Recommendations(emptyList(), EmptyReason.ALL_LOCKED)
        val eligible = open.filter { it.pool.isNotEmpty() }
        if (eligible.isEmpty()) return Recommendations(emptyList(), EmptyReason.NO_CANDIDATES)

        val lockedBase = slots.firstOrNull { it.locked && it.current?.let(::isChromatic) == true }
        val chromatic = eligible.associate { slot -> slot.key to slot.pool.filter { ColorHarmony.isChromatic(it.lch) } }
        val openBase = eligible.firstOrNull { chromatic.getValue(it.key).isNotEmpty() }
        val participantCount = chromatic.count { it.value.isNotEmpty() } +
            slots.count { it.locked && it.current?.let(::isChromatic) == true }
        val canMatch = participantCount >= 2 && openBase != null
        if (!automatic && relation != null && !canMatch) return Recommendations(emptyList(), EmptyReason.NO_PAIR)

        val options = LinkedHashMap<List<Int?>, Option>()
        val autoRelations = if (automatic && canMatch) Relation.entries.shuffled(random) else emptyList()
        repeat(12) { round ->
            val desired = when {
                relation != null && canMatch -> relation
                autoRelations.isNotEmpty() -> autoRelations[round % autoRelations.size]
                else -> null
            }
            val option = if (desired == null) {
                Option(null, null, slots.map { s ->
                    val rgb = if (!s.locked) s.pool.randomOrNull(random)?.rgb else null
                    Choice(s.key, rgb ?: s.current, rgb != null && rgb != s.current, if (rgb == null) ResultStatus.UNCHANGED else ResultStatus.FREE)
                })
            } else {
                val anchor = lockedBase ?: requireNotNull(openBase)
                val best = (0 until 8).asSequence().map {
                    val base = if (anchor.locked) requireNotNull(anchor.current) else chromatic.getValue(anchor.key).random(random).rgb
                    withAnchor(slots, desired, anchor, ColorSpace.toLch(base), base, chromatic, random, vary = round > 0)
                }
                var option: Option? = null
                var score = -1
                for (candidate in best) {
                    val matches = candidate.choices.count { it.status == ResultStatus.MATCH }
                    if (matches > score) {
                        option = candidate
                        score = matches
                    }
                    if (candidate.choices.none { it.status == ResultStatus.LIMITED }) break
                }
                requireNotNull(option)
            }
            if (option.choices.any { it.replace }) options.putIfAbsent(option.choices.map { c -> c.rgb }, option)
            if (options.size == 4) return Recommendations(options.values.toList())
        }
        return Recommendations(options.values.toList(), EmptyReason.NO_CHANGES.takeIf { options.isEmpty() })
    }

    private fun withAnchor(
        slots: List<Slot>,
        relation: Relation,
        anchor: Slot,
        base: ColorSpace.Lch,
        baseRgb: Int,
        chromatic: Map<String, List<Candidate>>,
        random: Random,
        vary: Boolean
    ): Option {
        val targets = ColorHarmony.targets(relation, base).map { it.toLab() }
        val choices = slots.map { slot ->
            if (slot.key == anchor.key) return@map Choice(slot.key, baseRgb, !slot.locked && baseRgb != slot.current, ResultStatus.BASE)
            if (slot.locked) {
                val status = when {
                    slot.current == null -> ResultStatus.UNCHANGED
                    !isChromatic(slot.current) -> ResultStatus.OUTSIDE
                    ColorHarmony.matchesResult(relation, base, ColorSpace.toLch(slot.current)) -> ResultStatus.MATCH
                    else -> ResultStatus.LIMITED
                }
                return@map Choice(slot.key, slot.current, false, status)
            }
            if (slot.pool.isEmpty()) return@map Choice(slot.key, slot.current, false, ResultStatus.UNCHANGED)
            val colors = chromatic.getValue(slot.key)
            if (colors.isEmpty()) {
                val rgb = slot.pool.random(random).rgb
                return@map Choice(slot.key, rgb, rgb != slot.current, ResultStatus.OUTSIDE)
            }
            val target = targets.randomOrNull(random) ?: base.toLab()
            val matching = colors.asSequence().filter { ColorHarmony.matchesResult(relation, base, it.lch) }
            val fit = nearbyCandidate(matching, target, vary, random)
            val nearest = fit ?: requireNotNull(nearbyCandidate(colors.asSequence(), target, vary, random))
            Choice(slot.key, nearest.rgb, nearest.rgb != slot.current, if (fit != null) ResultStatus.MATCH else ResultStatus.LIMITED)
        }
        return Option(relation, anchor.key, choices)
    }

    private fun nearbyCandidate(colors: Sequence<Candidate>, target: ColorSpace.Lab, vary: Boolean, random: Random): Candidate? {
        if (!vary) return colors.minByOrNull { it.lab.distanceSquared(target) }
        val nearby = ArrayList<Pair<Double, Candidate>>(5)
        for (color in colors) {
            val distance = color.lab.distanceSquared(target)
            if (nearby.size == 5 && distance >= nearby.last().first) continue
            val index = nearby.indexOfFirst { it.first > distance }.takeIf { it >= 0 } ?: nearby.size
            nearby.add(index, distance to color)
            if (nearby.size > 5) nearby.removeAt(nearby.lastIndex)
        }
        return nearby.randomOrNull(random)?.second
    }

    private fun isChromatic(rgb: Int): Boolean = ColorHarmony.isChromatic(ColorSpace.toLch(rgb))
}
