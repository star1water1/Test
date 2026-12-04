package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterStateChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StateChangeDisplayTest {

    private fun row(key: String, year: Int, value: String, month: Int? = null, day: Int? = null) =
        CharacterStateChange(characterId = 1, year = year, month = month, day = day, fieldKey = key, newValue = value)

    private fun shown(key: String, value: String) =
        StateChangeDisplay.value(key, value, alive = "생존", dead = "사망", unknown = "불명")

    @Test
    fun `alive markers are translated`() {
        assertEquals("생존", shown(CharacterStateChange.KEY_ALIVE, CharacterStateChange.ALIVE_MARKER_ALIVE))
        assertEquals("사망", shown(CharacterStateChange.KEY_ALIVE, CharacterStateChange.ALIVE_MARKER_DEAD))
        assertEquals("불명", shown(CharacterStateChange.KEY_ALIVE, CharacterStateChange.ALIVE_MARKER_UNKNOWN))
    }

    @Test
    fun `user written alive value and other keys stay as written`() {
        assertEquals("사망", shown(CharacterStateChange.KEY_ALIVE, "사망"))
        assertEquals("dead", shown("status", "dead"))
        assertEquals("1050", shown(CharacterStateChange.KEY_DEATH, "1050"))
    }

    @Test
    fun `only the yearless alive row is the baseline`() {
        assertTrue(StateChangeDisplay.isAliveBaseline(row(CharacterStateChange.KEY_ALIVE, 0, "dead")))
        assertFalse(StateChangeDisplay.isAliveBaseline(row(CharacterStateChange.KEY_ALIVE, 1371, "dead")))
        assertFalse(StateChangeDisplay.isAliveBaseline(row(CharacterStateChange.KEY_ALIVE, 0, "dead", month = 3)))
        assertFalse(StateChangeDisplay.isAliveBaseline(row(CharacterStateChange.KEY_BIRTH, 0, "0")))
    }
}
