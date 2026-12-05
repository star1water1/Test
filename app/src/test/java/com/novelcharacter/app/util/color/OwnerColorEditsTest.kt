package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.CharacterColorOverride
import com.novelcharacter.app.data.model.ColorFieldConfig.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 설계 6-1-1 — 폼의 저장 전 짝 세 상태(그대로·새 색·되돌림). */
class OwnerColorEditsTest {
    private val red = CharacterColorOverride(characterId = 1, fieldDefinitionId = 30, wordKey = "gold", word = "gold", colorCode = "#FF0000")

    private fun colors(rows: List<com.novelcharacter.app.data.model.ColorOverrideRow>) =
        rows.associate { (it.slot + "/" + it.wordKey) to it.colorCode }

    @Test fun untouchedKeyFollowsTheStoredPair() {
        val edits = OwnerColorEdits()
        assertEquals(mapOf("/gold" to "#FF0000"), colors(edits.effective(30, listOf(red))))
        // 다른 화면에서 짝이 바뀌면 따라간다.
        assertEquals(mapOf("/gold" to "#00FF00"), colors(edits.effective(30, listOf(red.copy(colorCode = "#00FF00")))))
    }

    @Test fun newColorWinsOverTheStoredPair() {
        val edits = OwnerColorEdits().apply { set(30, "", "gold", "#0000ff") }
        assertEquals(mapOf("/gold" to "#0000FF"), colors(edits.effective(30, listOf(red))))
        assertEquals(mapOf("/gold" to "#0000FF"), colors(edits.effective(30, listOf(red.copy(colorCode = "#00FF00")))))
    }

    @Test fun revertHidesTheStoredPairEvenAfterItChanges() {
        val edits = OwnerColorEdits().apply { revert(30, "", "gold") }
        assertTrue(edits.effective(30, listOf(red)).isEmpty())
        assertTrue(edits.effective(30, listOf(red.copy(colorCode = "#00FF00"))).isEmpty())
        // 표에서 빼면 '그대로' — 저장된 짝이 다시 보인다.
        edits.clear(30, "", "gold")
        assertEquals(mapOf("/gold" to "#FF0000"), colors(edits.effective(30, listOf(red))))
    }

    @Test fun threeStatesSurviveEncodeDecode() {
        val edits = OwnerColorEdits().apply {
            set(30, "hair", "Gold", "#111111")
            revert(30, "", "silver")
            set(31, "", "#123456", "#222222")   // 색 코드 토큰에는 짝이 붙지 않는다
        }
        val back = OwnerColorEdits.decode(edits.encode())
        assertEquals(edits.all(), back.all())
        assertEquals(2, back.all().size)
        assertEquals(null, back.all().single { it.key.wordKey == "silver" }.color)
    }

    @Test fun brokenDraftIsEmpty() {
        assertTrue(OwnerColorEdits.decode("{oops").isEmpty)
        assertTrue(OwnerColorEdits.decode(null).isEmpty)
    }

    @Test fun slotKeyIsBlankOutsideSlotsMode() {
        assertEquals("", OwnerColorEdits.slotKey(Mode.LIST, "hair"))
        assertEquals("hair", OwnerColorEdits.slotKey(Mode.SLOTS, " hair "))
    }
}
