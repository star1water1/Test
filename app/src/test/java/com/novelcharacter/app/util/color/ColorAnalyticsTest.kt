package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig.Mode
import org.junit.Assert.*
import org.junit.Test

class ColorAnalyticsTest {
    @Test
    fun weightsEveryTokenAndKeepsSlotDistributionsSeparate() {
        val colors = ColorAnalytics.analyze(listOf(
            ColorAnalytics.Source(Mode.SLOTS, mapOf("left: #2E5A9C, right: 파랑" to 3, "right: 무지개빛" to 2)),
            ColorAnalytics.Source(Mode.SINGLE, mapOf("Sea" to 4), mapOf("sea" to 0x2E5A9C))
        ))
        assertEquals(10, colors.overall.families.values.sum())
        assertEquals(3, colors.overall.points.single().count)
        assertEquals(7, colors.overall.approximate)
        assertEquals(2, colors.overall.unreadable)
        assertEquals(3, colors.slots.getValue("left").lightness.sum())
        assertEquals(0, colors.slots.getValue("right").lightness.sum())
        assertEquals(2, colors.slots.getValue("right").unreadable)
    }

    @Test
    fun exactColorsWithoutDistinctHueStillContributeToBothHistograms() {
        val result = ColorAnalytics.analyze(listOf(
            ColorAnalytics.Source(Mode.SLOTS, mapOf("left: #000000, right: #2E5A9C" to 7))
        ))
        assertEquals(14, result.overall.lightness.sum())
        assertEquals(14, result.overall.chroma.sum())
        assertEquals(7, result.overall.withoutDistinctHue)
        assertEquals(7, result.slots.getValue("left").withoutDistinctHue)
        assertEquals(0, result.slots.getValue("right").withoutDistinctHue)
    }

    @Test
    fun familyAcceptsApproximationAndNearRequiresAnExactColor() {
        val near = requireNotNull(ColorAnalytics.filter(ColorAnalytics.FILTER_NEAR, listOf("#2E5A9C", "0.05")))
        assertTrue(near(ColorValue.parse("2e5a9c")))
        assertFalse(near(ColorValue.parse("파랑")))
        assertFalse(near(ColorValue.parse("#FF0000")))
        val family = requireNotNull(ColorAnalytics.filter(ColorAnalytics.FILTER_FAMILY, listOf("BLUE")))
        assertTrue(family(ColorValue.parse("짙은 파랑")))
        assertFalse(family(ColorValue.parse("빨강")))
        assertNull(ColorAnalytics.orderKey(ColorValue.parse("무지개빛")))
    }
}
