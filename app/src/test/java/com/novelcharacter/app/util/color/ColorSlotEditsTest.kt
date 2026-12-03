package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.ColorFieldConfig.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ColorSlotEditsTest {
    @Test
    fun simultaneousRenameAndRemovalPreserveAllColors() {
        val edits = ColorSlotEdits(mapOf("left" to "right", "right" to "left"), setOf("old"))
        val result = edits.apply("\"left: rgb(0, 5, 255)\", right: 파랑, old: 빛: 무지개")
        assertEquals(2, result.renamedCount)
        assertEquals(1, result.detachedCount)
        assertEquals(listOf(
            ColorValue.Token("right", "rgb(0, 5, 255)"),
            ColorValue.Token("left", "파랑"),
            ColorValue.Token("old", "빛: 무지개")
        ), ColorValue.parseList(result.value, Mode.SLOTS))
    }

    @Test
    fun removalsKeepTheOriginalCellText() {
        val raw = "old:  #123456 , other: 파랑"
        val result = ColorSlotEdits(emptyMap(), setOf("old")).apply(raw)
        assertEquals(raw, result.value)
        assertEquals(1, result.detachedCount)
    }

    @Test
    fun reusedNamesWithDifferentIdentitiesDoNotInferARename() {
        fun config(name: String) = org.json.JSONObject().also {
            ColorFieldConfig(Mode.SLOTS, listOf(name)).writeTo(it)
        }.toString()
        val renamed = ColorSlotTemplateHistory.record(config("left"), config("side"),
            ColorSlotEdits(mapOf("left" to "side"), emptySet()))
        val replaced = ColorSlotTemplateHistory.record(renamed, config("left"),
            ColorSlotEdits(emptyMap(), setOf("side")))
        val latest = ColorSlotTemplateHistory.record(replaced, config("eye"),
            ColorSlotEdits(mapOf("left" to "eye"), emptySet()))
        assertNull(ColorSlotTemplateHistory.pending(latest, listOf("left"), listOf("eye")))
        assertEquals(config("eye"), ColorSlotTemplateHistory.withoutHistory(latest))
    }
}
