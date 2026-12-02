package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.ColorFieldConfig.Bounds
import com.novelcharacter.app.data.model.ColorFieldConfig.Range
import kotlin.random.Random

object ColorRandom {
    data class Candidate(val rgb: Int, val lab: ColorSpace.Lab, val lch: ColorSpace.Lch) {
        val family get() = ColorFamily.of(lch)
    }

    private val naturalRanges = mapOf(
        Range.NATURAL_HAIR to listOf(
            Bounds(0.00, 0.33, 0.0, 0.085, 20.0, 105.0),
            Bounds(0.25, 0.71, 0.025, 0.16, 32.0, 102.0),
            Bounds(0.57, 0.94, 0.035, 0.14, 57.0, 108.0)
        ),
        Range.NATURAL_EYE to listOf(
            Bounds(0.21, 0.75, 0.021, 0.16, 32.0, 109.0),
            Bounds(0.34, 0.77, 0.014, 0.12, 109.0, 172.0),
            Bounds(0.35, 0.85, 0.014, 0.14, 200.0, 276.0)
        ),
        Range.SKIN to listOf(Bounds(0.24, 0.99, 0.009, 0.17, 24.0, 90.0))
    )
    private val neutralRanges = mapOf(
        Range.NATURAL_HAIR to Bounds(0.00, 0.98, 0.0, 0.026),
        Range.NATURAL_EYE to Bounds(0.37, 0.83, 0.0, 0.027)
    )

    fun defaultRange(fieldName: String): Range = when {
        "머리" in fieldName || "헤어" in fieldName -> Range.NATURAL_HAIR
        "눈" in fieldName -> Range.NATURAL_EYE
        "피부" in fieldName -> Range.SKIN
        else -> Range.ALL
    }

    fun candidates(
        dictionary: Sequence<Int>,
        library: Sequence<Int>,
        config: ColorFieldConfig.RandomConfig,
        family: ColorFamily? = null
    ): List<Candidate> {
        val colors = if (config.range == Range.LIBRARY) library else dictionary
        val boxes = if (config.range == Range.CUSTOM) listOf(config.custom) else naturalRanges[config.range]
        val neutralBox = neutralRanges[config.range]
        return colors.distinct().map { rgb ->
            val lab = ColorSpace.toLab(rgb)
            Candidate(rgb, lab, lab.toLch())
        }.filter { candidate ->
            val candidateFamily = candidate.family
            (family == null || family == candidateFamily) &&
                (boxes == null || boxes.any { contains(it, candidate.lch) } ||
                    (neutralBox != null && candidateFamily == ColorFamily.NEUTRAL && contains(neutralBox, candidate.lch)))
        }.toList()
    }

    fun draw(pool: List<Candidate>, random: Random = Random.Default, count: Int = 5): List<Candidate> {
        val selected = ArrayList<Candidate>()
        val minDistanceSquared = 0.035 * 0.035
        if (count < 1) return emptyList()
        for (candidate in pool.shuffled(random)) {
            if (selected.all { it.lab.distanceSquared(candidate.lab) >= minDistanceSquared }) {
                selected.add(candidate)
                if (selected.size == count) break
            }
        }
        return selected
    }

    private fun contains(bounds: Bounds, color: ColorSpace.Lch): Boolean {
        if (color.l !in bounds.lMin..bounds.lMax || color.c !in bounds.cMin..bounds.cMax) return false
        return if (bounds.hFrom <= bounds.hTo) color.h in bounds.hFrom..bounds.hTo
        else color.h >= bounds.hFrom || color.h <= bounds.hTo
    }
}
