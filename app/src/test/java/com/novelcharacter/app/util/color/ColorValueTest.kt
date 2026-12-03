package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig.Mode
import org.junit.Assert.*
import org.junit.Test

class ColorValueTest {
    @Test
    fun readsSupportedExactFormsWithoutChangingOriginal() {
        for (raw in listOf("#B8322A", "#b8322a", " b8322a ", "rgb(184, 50, 42)")) {
            assertEquals(ColorValue.Exact(raw, 0xB8322A), ColorValue.parse(raw))
        }
        assertEquals(0xAABBCC, ColorValue.exactRgb("#AbC"))
        assertNull(ColorValue.exactRgb("rgb(256, 0, 0)"))
        assertNull(ColorValue.exactRgb("#AABBCCDD"))
        assertEquals("#00010A", ColorValue.format(0x10A))
    }

    @Test
    fun roundTripsListAndSlotTokensWithLiteralPunctuation() {
        val unnamed = listOf("rgb(255, 0, 0)", "빛: 무지개", ":)", "둘，셋", "＂전각＂", "\"인용\"", "파랑")
            .map { ColorValue.Token(null, it) }
        for (mode in listOf(Mode.LIST, Mode.SLOTS)) {
            assertEquals(unnamed, ColorValue.parseList(ColorValue.joinList(unnamed, mode), mode))
        }
        assertEquals(unnamed, ColorValue.parseList(ColorValue.joinList(unnamed, Mode.LIST), Mode.SLOTS))
        val slots = listOf(ColorValue.Token("왼눈", "rgb(255, 0, 0)"), ColorValue.Token("오른눈", "빛: 무지개"))
        assertEquals(slots, ColorValue.parseList(ColorValue.joinList(slots, Mode.SLOTS), Mode.SLOTS))
        assertEquals(listOf(ColorValue.Token(null, "빛: 무지개")), ColorValue.parseList(": 빛: 무지개", Mode.SLOTS))
        val single = "  빛: rgb(255, 0, 0)  "
        assertEquals(single, ColorValue.joinList(ColorValue.parseList(single, Mode.SINGLE), Mode.SINGLE))
    }

    @Test
    fun diagnosesUnquotedRgbAndRecognizesApproximateValues() {
        assertTrue(ColorValue.hasUnquotedRgb("rgb(255, 0, 0), 파랑", Mode.LIST))
        assertTrue(ColorValue.hasUnquotedRgb("왼눈: rgb(255, 0, 0), 오른눈: 파랑", Mode.SLOTS))
        assertFalse(ColorValue.hasUnquotedRgb("\"왼눈: rgb(255, 0, 0)\"", Mode.SLOTS))
        assertFalse(ColorValue.hasUnquotedRgb("\"rgb(1, 2, 3)\", rgb(잘못된 입력, 파랑", Mode.LIST))
        assertEquals(ColorFamily.BLUE, (ColorValue.parse("짙은 파랑") as ColorValue.Approximate).family)
        assertEquals(ColorFamily.RED, (ColorValue.parse("검붉은") as ColorValue.Approximate).family)
        assertTrue(ColorValue.parse("무지개빛") is ColorValue.Unreadable)
        assertEquals(ColorValue.Counts(1, 1, 1), ColorValue.count(listOf("#123456, 파랑, 무지개빛"), Mode.LIST))
    }

    @Test
    fun oklabRoundTripKeepsSrgbSamples() {
        for (rgb in listOf(0, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xB8322A, 0x010203)) {
            assertEquals(ColorValue.format(rgb), rgb, ColorSpace.toRgb(ColorSpace.toLch(rgb)))
        }
    }
}
