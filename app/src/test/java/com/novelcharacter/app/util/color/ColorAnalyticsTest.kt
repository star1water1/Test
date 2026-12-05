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
    fun ownerColorIsCountedSeparatelyFromTheFoldedTable() {
        // 금발 셋 중 한 명은 자기 색(파랑)을 붙였다 — 접힌 표에는 둘만 남고 그 한 명은 파랑으로 센다.
        val pair = com.novelcharacter.app.data.model.CharacterColorOverride(
            characterId = 1, fieldDefinitionId = 30, wordKey = "금발", word = "금발", colorCode = "#2E5A9C"
        )
        val named: (String) -> Int? = { if (it == "금발") 0xF4E3A1 else null }
        val result = ColorAnalytics.analyze(listOf(
            ColorAnalytics.Source(
                Mode.SINGLE, mapOf("금발" to 2), mapOf("금발" to 0xF4E3A1),
                owned = listOf("금발" to ColorResolution.of(Mode.SINGLE, listOf(pair), named))
            )
        ))
        assertEquals(3, result.overall.families.values.sum())
        assertEquals(1, result.overall.families[ColorFamily.of(0x2E5A9C)])
        // 사용자가 고른 색은 정확이다(설계 6-2) — 색 계열만이 아니라 산점도(와 명도·채도 분포)에도 든다.
        assertEquals(listOf(0x2E5A9C), result.overall.points.map { it.rgb })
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
