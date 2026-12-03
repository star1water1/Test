package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.ColorFieldConfig.Range
import com.novelcharacter.app.util.color.ColorHarmony.Relation
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class ColorRecommendationTest {
    private val red = 0xDE312A
    private val blue = 0x2956AC
    private val black = 0
    private val cyan = ColorSpace.toRgb(ColorSpace.toLch(red).copy(c = 0.09, h = ColorSpace.toLch(red).h + 180))

    @Test
    fun wheelGuidesPointToTheirNamedRelationAtCurrentBrightness() {
        for (base in listOf(0xB8322A, blue, 0x028D5D, 0xD5689B, 0xAB7F1E)) {
            val lch = ColorSpace.toLch(base)
            val bright = ColorHarmony.wheelGuides(base, 1f)
            assertEquals(7, bright.size)
            for (brightness in listOf(1f, 0.9f, 0.7f, 0.5f, 0.3f, 0.2f, 0.14f, 0.08f, 0f)) {
                val guides = ColorHarmony.wheelGuides(base, brightness)
                for (guide in guides) {
                    val sample = ColorSpace.toLch(ColorSpace.fromHsv(guide.hue, guide.saturation, brightness))
                    assertEquals(guide.relation, ColorHarmony.relationOf(lch, sample))
                }
            }
            assertTrue(ColorHarmony.wheelGuides(base, 0f).isEmpty())
        }
        assertTrue(ColorHarmony.wheelGuides(0x909090, 1f).isEmpty())
    }

    @Test
    fun intersectsRangeAndFamilyWithoutFallingBack() {
        val paleBlue = 0xD4E5EF
        val coolGray = 0xBBBBC6
        val source = sequenceOf(red, blue, cyan, black, paleBlue, coolGray)
        val hair = ColorFieldConfig.RandomConfig(true, Range.NATURAL_HAIR)
        assertEquals(ColorFamily.BLUE, ColorFamily.of(paleBlue))
        assertEquals(ColorFamily.BLUE, ColorFamily.of(coolGray))
        assertTrue(ColorRandom.candidates(source, emptySequence(), hair, ColorFamily.BLUE).isEmpty())
        assertEquals(listOf(black), ColorRandom.candidates(source, emptySequence(), hair, ColorFamily.NEUTRAL).map { it.rgb })
        val skin = hair.copy(range = Range.SKIN)
        assertTrue(ColorRandom.candidates(source, emptySequence(), skin, ColorFamily.BLUE).isEmpty())
        val custom = hair.copy(range = Range.CUSTOM, custom = ColorFieldConfig.Bounds(hFrom = 24.0, hTo = 90.0))
        assertTrue(ColorRandom.candidates(source, emptySequence(), custom, ColorFamily.BLUE).isEmpty())
        val all = hair.copy(range = Range.ALL)
        assertEquals(listOf(blue, paleBlue, coolGray),
            ColorRandom.candidates(source, emptySequence(), all, ColorFamily.BLUE).map { it.rgb })
        val library = hair.copy(range = Range.LIBRARY)
        assertEquals(listOf(blue), ColorRandom.candidates(source, sequenceOf(blue, blue), library).map { it.rgb })
    }

    @Test
    fun recomputesRelationFromActualColorsAndKeepsLockedNeutral() {
        val result = ColorPalette.recommend(listOf(
            ColorPalette.Slot("hair", true, black, emptyList()),
            ColorPalette.Slot("eye", false, null, listOf(candidate(red))),
            ColorPalette.Slot("coat", false, null, listOf(candidate(cyan))),
            ColorPalette.Slot("accent", false, null, emptyList())
        ), Relation.COMPLEMENT, false, Random(13)).options.single()
        assertEquals("eye", result.baseKey)
        assertEquals(ColorPalette.ResultStatus.OUTSIDE, result.choices[0].status)
        assertFalse(result.choices[0].replace)
        assertEquals(ColorPalette.ResultStatus.MATCH, result.choices[2].status)
        assertEquals(ColorPalette.ResultStatus.UNCHANGED, result.choices[3].status)
        assertEquals(Relation.COMPLEMENT, ColorHarmony.relationOf(ColorSpace.toLch(red), ColorSpace.toLch(cyan)))
    }

    @Test
    fun reportsUnavailableExplicitRelationAndAutoFallsBackToFreeColors() {
        val slots = listOf(
            ColorPalette.Slot("black", true, black, emptyList()),
            ColorPalette.Slot("red", false, null, listOf(candidate(red)))
        )
        val explicit = ColorPalette.recommend(slots, Relation.COMPLEMENT, false, Random(3))
        assertEquals(ColorPalette.EmptyReason.NO_PAIR, explicit.emptyReason)
        val auto = ColorPalette.recommend(slots, null, true, Random(3)).options.single()
        assertNull(auto.relation)
        assertEquals(red, auto.choices.last().rgb)
        assertTrue(auto.choices.last().replace)
    }

    @Test
    fun explicitPaletteKeepsLockedColorAndReturnsSeveralMatchingChoices() {
        val base = ColorSpace.toLch(red)
        val eyeColors = (0..7).map { index ->
            candidate(ColorSpace.toRgb(base.copy(l = 0.36 + index * 0.04, c = 0.10, h = base.h + 180)))
        }
        val options = ColorPalette.recommend(listOf(
            ColorPalette.Slot("hair", true, red, emptyList()),
            ColorPalette.Slot("eye", false, null, eyeColors)
        ), Relation.COMPLEMENT, automatic = false, random = Random(14)).options
        assertTrue(options.size in 3..5)
        assertEquals(options.size, options.map { it.choices.last().rgb }.distinct().size)
        assertTrue(options.all { it.choices.first().rgb == red && !it.choices.first().replace })
        assertTrue(options.all { it.choices.last().status == ColorPalette.ResultStatus.MATCH })
    }

    @Test
    fun paletteUndoPreservesAnUntouchedSlotAndRejectsAnEditedAffectedSlot() {
        val config = ColorFieldConfig(ColorFieldConfig.Mode.SLOTS, listOf("left", "right", "accent"))
        val edit = ColorPalette.Edit("left: #AABBCC, old: #001122", "left: #AABBCC, old: #001122, right: #2E5A9C", config)
        assertEquals("left: #334455, old: #001122, accent: 파랑", edit.restore(
            "left: #334455, old: #001122, right: #2E5A9C, accent: 파랑"
        ))
        assertNull(edit.restore("left: #AABBCC, old: #001122, right: #000000"))
    }

    @Test
    fun paletteAndWheelAgreeWhereHueRelationWindowsOverlap() {
        val base = ColorSpace.Lch(0.55, 0.12, 20.0)
        val other = base.copy(h = 179.0)
        assertEquals(Relation.COMPLEMENT, ColorHarmony.relationOf(base, other))
        assertFalse(ColorHarmony.matchesResult(Relation.SPLIT_COMPLEMENT, base, other))
    }

    @Test
    fun duplicateSlotsAllowExactUndoButRejectAmbiguousPartialUndo() {
        val config = ColorFieldConfig(ColorFieldConfig.Mode.SLOTS, listOf("left", "right"))
        val before = "left: #445566, right: blue"
        val applied = "left: #778899, left: #445566, right: blue"
        val edit = ColorPalette.Edit(before, applied, config)
        assertEquals(before, edit.restore(applied))
        assertNull(edit.restore("left: #778899, left: #445566, right: red"))
    }

    private fun candidate(rgb: Int): ColorRandom.Candidate {
        val lab = ColorSpace.toLab(rgb)
        return ColorRandom.Candidate(rgb, lab, lab.toLch())
    }
}
