package com.novelcharacter.app.util.color

import kotlin.math.abs

object ColorHarmony {
    enum class Relation(val label: String, internal val offset: Double, internal val tolerance: Double) {
        COMPLEMENT("보색", 180.0, 22.0),
        ANALOGOUS("유사색", 20.0, 12.0),
        TRIAD("삼각", 120.0, 14.0),
        SPLIT_COMPLEMENT("분할 보색", 150.0, 10.0),
        TONE_ON_TONE("톤온톤", 0.0, 15.0),
        TONE_IN_TONE("톤인톤", 90.0, 50.0)
    }

    data class WheelGuide(val hue: Float, val saturation: Float, val relation: Relation)

    private val wheelRelations = listOf(Relation.COMPLEMENT, Relation.SPLIT_COMPLEMENT, Relation.TRIAD, Relation.ANALOGOUS)

    fun isChromatic(color: ColorSpace.Lch): Boolean = color.c >= 0.04

    fun hueDistance(a: Double, b: Double): Double {
        val delta = ColorSpace.normalizeHue(a - b)
        return minOf(delta, 360 - delta)
    }

    fun relationOf(base: ColorSpace.Lch, other: ColorSpace.Lch): Relation? =
        wheelRelations.firstOrNull { matches(it, base, other) }

    fun matches(relation: Relation, base: ColorSpace.Lch, other: ColorSpace.Lch): Boolean {
        if (!isChromatic(base) || !isChromatic(other)) return false
        val angle = hueDistance(base.h, other.h)
        return when (relation) {
            Relation.ANALOGOUS -> angle <= relation.offset + relation.tolerance
            Relation.TONE_ON_TONE -> angle <= relation.tolerance && abs(base.l - other.l) >= 0.12
            Relation.TONE_IN_TONE -> angle >= 40 && abs(base.l - other.l) <= 0.08 && abs(base.c - other.c) <= 0.05
            else -> abs(angle - relation.offset) <= relation.tolerance
        }
    }

    fun matchesResult(relation: Relation, base: ColorSpace.Lch, other: ColorSpace.Lch): Boolean = when (relation) {
        Relation.TONE_ON_TONE, Relation.TONE_IN_TONE -> matches(relation, base, other)
        else -> relationOf(base, other) == relation
    }

    fun targets(relation: Relation, base: ColorSpace.Lch): List<ColorSpace.Lch> = when (relation) {
        Relation.TONE_ON_TONE -> listOf(-0.19, 0.19).mapNotNull { offset ->
            (base.l + offset).takeIf { it in 0.02..0.98 }?.let { base.copy(l = it) }
        }
        else -> listOf(relation.offset, -relation.offset).map {
            base.copy(h = ColorSpace.normalizeHue(base.h + it))
        }.distinct()
    }

    fun wheelGuides(reference: Int, value: Float): List<WheelGuide> {
        val base = ColorSpace.toLch(reference)
        if (!isChromatic(base) || value <= 0f) return emptyList()
        val channels = listOf(reference shr 16 and 255, reference shr 8 and 255, reference and 255)
        val high = channels.max()
        val saturation = (high - channels.min()).toFloat() / high
        val bands = listOf(saturation, 1f).distinct().map { sat ->
            (0 until 360).mapNotNull { hue ->
                val sample = ColorSpace.toLch(ColorSpace.fromHsv(hue.toFloat(), sat, value))
                val relation = relationOf(base, sample) ?: return@mapNotNull null
                WheelGuide(hue.toFloat(), sat, relation) to sample.h
            }
        }
        return wheelRelations.flatMap { relation ->
            targets(relation, base).mapNotNull { target ->
                bands.firstNotNullOfOrNull { samples ->
                    samples.asSequence().filter { it.first.relation == relation }
                        .minByOrNull { hueDistance(target.h, it.second) }
                        ?.takeIf { hueDistance(target.h, it.second) <= relation.tolerance }
                        ?.first
                }
            }
        }.distinct()
    }
}
