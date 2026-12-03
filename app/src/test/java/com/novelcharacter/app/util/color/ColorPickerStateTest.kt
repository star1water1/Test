package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.ColorFieldConfig.Mode
import org.junit.Assert.*
import org.junit.Test

class ColorPickerStateTest {
    @Test
    fun assignsUnrecognizedSlotToEmptySlotWithoutChangingColorText() {
        val state = ColorPickerState("left: 파랑, old: #abc", ColorFieldConfig(Mode.SLOTS, listOf("left", "right")))
        assertEquals(listOf(1), state.availableSlotsFor(2))
        state.assignSlot(2, 0)
        assertTrue(state.drafts.isEmpty())
        state.assignSlot(2, 1)
        assertEquals("left: 파랑, right: #abc", state.apply().raw)
    }

    @Test
    fun appliesAllSlotDraftsAndKeepsImportedOrphan() {
        val state = ColorPickerState("left: 파랑, old: #0A0B0C", ColorFieldConfig(Mode.SLOTS, listOf("left", "right")))
        state.select(0, "#123456", ColorValue.parse("#123456"))
        state.name(0, "Winter")
        state.select(1, "무지개빛", ColorValue.parse("무지개빛"))
        val result = state.apply()
        val values = ColorValue.parseList(result.raw, Mode.SLOTS)
        assertEquals(mapOf("left" to "#123456", "right" to "무지개빛", "old" to "#0A0B0C"),
            values.associate { it.slot to it.raw })
        assertEquals(mapOf("#123456" to "Winter"), result.names)
    }

    @Test
    fun sameRgbDoesNotNormalizeStoredTextButProxyColorCanBeSelected() {
        val exact = ColorPickerState("rgb(1, 2, 3)", ColorFieldConfig())
        exact.select(0, "#010203", ColorValue.parse("#010203"))
        assertTrue(exact.drafts.isEmpty())
        assertEquals("rgb(1, 2, 3)", exact.apply().raw)
        val proxy = ColorPickerState("파랑", ColorFieldConfig())
        val blue = ColorValue.format((ColorValue.parse("파랑") as ColorValue.Approximate).rgb)
        proxy.select(0, blue, ColorValue.parse(blue))
        assertEquals(blue, proxy.apply().raw)
    }
    @Test
    fun typedSlotIdentitySurvivesEmptyValueAndPickerSnapshot() {
        val config = ColorFieldConfig(Mode.SLOTS, listOf("left", "right"))
        val state = ColorPickerState("left: #112233, left: #445566, right: blue", config)
        state.type(0, "")
        val restored = requireNotNull(ColorPickerState.restore(state.snapshot(), config))
        assertEquals("", restored.current(0))
        assertEquals("#445566", restored.current(2))
        restored.select(0, "#778899", ColorValue.parse("#778899"))
        assertEquals("left: #778899, left: #445566, right: blue", restored.apply().raw)
    }

    @Test
    fun rejectsDraftForDifferentSlotsOrInvalidTarget() {
        val state = ColorPickerState("left: #112233", ColorFieldConfig(Mode.SLOTS, listOf("left")))
        state.type(0, "")
        assertNull(ColorPickerState.restore(state.snapshot(), ColorFieldConfig(Mode.SLOTS, listOf("right"))))
        assertNull(ColorPickerState.restore("not-json", state.config))
        state.drafts[9] = ColorPickerState.Draft("#445566")
        assertNull(ColorPickerState.restore(state.snapshot(), state.config))
    }
}
