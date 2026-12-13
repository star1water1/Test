package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterStateChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    private fun shownRow(change: CharacterStateChange) = StateChangeDisplay.value(
        change, alive = "생존", dead = "사망", unknown = "불명",
        date = { m, d -> if (d != null) "${m}월 ${d}일" else "${m}월" }, undatedNoDate = "날짜 미상"
    )

    private fun year(change: CharacterStateChange) =
        StateChangeDisplay.yearLabel(change, baseline = "기본", undated = "연도 미상")

    @Test
    fun `birthday without a birth year reads as a date not as year zero`() {
        // 실기기 모양(노트20 실데이터 42명): `0.12.7 · 탄생→0`
        val birthday = row(CharacterStateChange.KEY_BIRTH, 0, "0", month = 12, day = 7)
        assertTrue(StateChangeDisplay.isUndatedLife(birthday))
        assertEquals("연도 미상", year(birthday))
        assertEquals("12월 7일", shownRow(birthday))
        assertEquals("12월", shownRow(row(CharacterStateChange.KEY_BIRTH, 0, "0", month = 12)))
        assertEquals("날짜 미상", shownRow(row(CharacterStateChange.KEY_DEATH, 0, "0")))
    }

    @Test
    fun `dated rows keep the year and stored value`() {
        val born = row(CharacterStateChange.KEY_BIRTH, 1020, "1020", month = 12, day = 7)
        assertFalse(StateChangeDisplay.isUndatedLife(born))
        assertEquals("1020.12.7", year(born))
        assertEquals("1020", shownRow(born))
        assertEquals("-5", year(row(CharacterStateChange.KEY_DEATH, -5, "-5")))
        // 0년이 해 미상인 것은 탄생·사망 행뿐이다 — 다른 필드의 0년 행은 그대로 적는다.
        val other = row("status", 0, "knight", month = 3)
        assertFalse(StateChangeDisplay.isUndatedLife(other))
        assertEquals("0.3", year(other))
        assertEquals("knight", shownRow(other))
        // 생존 표식은 종전 그대로.
        assertEquals("기본", year(row(CharacterStateChange.KEY_ALIVE, 0, "dead")))
        assertEquals("사망", shownRow(row(CharacterStateChange.KEY_ALIVE, 0, "dead")))
    }

    @Test
    fun `timeline range uses the role of a zero year record`() {
        assertEquals(0, LegacyStateChangeTime.timelineYear(row("status", 0, "knight")))
        assertEquals(-42, LegacyStateChangeTime.timelineYear(row("status", -42, "squire")))
        val birthday = row(CharacterStateChange.KEY_BIRTH, 0, "0", 12, 7)
        val baseline = row(CharacterStateChange.KEY_ALIVE, 0, "alive")
        val setting = row(DeathWhileAliveLink.KEY, 42, "auto")
        val unknown = row("__unknown", 42, "raw")
        assertNull(LegacyStateChangeTime.timelineYear(birthday))
        assertNull(LegacyStateChangeTime.timelineYear(baseline))
        assertNull(LegacyStateChangeTime.timelineYear(row(StandardYearLink.KEY, 0, "off")))
        assertNull(LegacyStateChangeTime.timelineYear(setting))
        assertNull(LegacyStateChangeTime.timelineYear(unknown))
        assertEquals(LegacyStateChangeTime.DateKind.LEGACY_UNKNOWN_YEAR, LegacyStateChangeTime.dateKind(birthday))
        assertEquals(LegacyStateChangeTime.Role.BASELINE_ALIVE, LegacyStateChangeTime.role(baseline))
        assertEquals(LegacyStateChangeTime.Role.SETTING, LegacyStateChangeTime.role(setting))
        assertEquals(LegacyStateChangeTime.DateKind.UNRESOLVED, LegacyStateChangeTime.dateKind(unknown))
    }
}
