package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.TimelineEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LifeEventDatesTest {
    private fun recorded(year: Int, month: Int? = null, day: Int? = null) =
        CharacterStateChange(characterId = 1, year = year, month = month, day = day, fieldKey = "__birth", newValue = "$year")
    private fun event(year: Int, month: Int? = null, day: Int? = null) =
        TimelineEvent(year = year, month = month, day = day, description = "", eventType = TimelineEvent.TYPE_BIRTH)
    private fun moved(from: CharacterStateChange, to: TimelineEvent) =
        LifeEventDates.moved(from, to).let { listOf(it.year, it.month, it.day, it.newValue) }

    @Test fun `모르는 월일과 연도 0은 어긋남이 아니다`() {
        assertTrue(LifeEventDates.agrees(recorded(1300, 5, 3), event(1300)))
        assertTrue(LifeEventDates.agrees(recorded(0, 5, 3), event(1300, 5)))
        assertFalse(LifeEventDates.agrees(recorded(1301), event(1300)))
        assertFalse(LifeEventDates.agrees(recorded(1300, 5), event(1300, 6)))
        assertFalse(LifeEventDates.agrees(recorded(1300, 5, 3), event(1300, 5, 4)))
    }

    @Test fun `사건이 말하지 않는 월일은 남기고 월이 바뀌면 옛 일은 버린다`() {
        assertEquals(listOf(1310, 5, 3, "1310"), moved(recorded(1300, 5, 3), event(1310)))
        assertEquals(listOf(1310, 6, null, "1310"), moved(recorded(1300, 5, 3), event(1310, 6)))
        assertEquals(listOf(1310, 5, 9, "1310"), moved(recorded(1300, 5, 3), event(1310, 5, 9)))
    }
}
