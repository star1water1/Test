package com.novelcharacter.app.ui.timeline

import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalValueKind
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryEntry
import com.novelcharacter.app.data.repository.TemporalRecordRepository.TimelineEntry
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 연표 `전체`에서 사건과 시점 기록이 놓이는 자리(설계 4.4). */
class TimelineBoardTest {
    private val empire = TemporalCalendar("empire", "제국력")
    private val kingdom = TemporalCalendar("kingdom", "왕국력")
    private val fire = event(1, 1300, 5)
    private val war = event(2, 1302, null)

    private fun event(id: Long, year: Int, month: Int?) = TimelineEvent(id = id, year = year, month = month, description = "사건$id")

    private fun entry(
        code: String, year: Int?, month: Int? = null, calendar: TemporalCalendar? = empire, owner: Long? = null,
        phase: Phase = Phase.AFTER, periodEnd: Boolean = false
    ) = TimelineEntry(
        HistoryEntry(
            TemporalAttributeRecord(code, 1, "hero", null, "hair", null, "basis-$code", phase, Kind.CHANGE, TemporalValueKind.TEXT, "금발", ""),
            TemporalBasis("basis-$code", calendar?.code, if (periodEnd) TemporalBasisKind.PERIOD_END else TemporalBasisKind.OCCURRENCE,
                year, month, null, if (periodEnd) "$year//" else null), calendar
        ), "주인공", "작품", "머리색", owner
    )

    private fun place(vararg entries: TimelineEntry, shown: Set<Long> = setOf(1, 2), matching: Set<Long> = shown, axis: String? = "empire") =
        TimelineBoard.place(TimelineBoard.Records(entries.toList(), axis), shown, matching, 1295..1305)

    private fun List<TimelineEntry>.codes() = map { it.source.record.code }

    private fun row(events: List<TimelineEvent>, onAxis: List<TimelineEntry>, descending: Boolean = false) =
        TimelineBoard.merge(events, onAxis, descending, { it.description }, { it.source.record.code })

    @Test fun `사건 때 일어난 기록은 직전부터 차례로 그 사건 아래에 묶인다`() {
        val placed = place(entry("after", 1300, 5, owner = 1), entry("before", 1300, 5, owner = 1, phase = Phase.BEFORE))
        assertEquals(listOf("before", "after"), placed.underEvents.getValue(1).codes())
        assertEquals(emptyList<TimelineEntry>(), placed.onAxis)
    }

    @Test fun `사건이 조건에 맞지 않으면 기록은 제 날짜에 따로 선다`() {
        val owned = entry("owned", 1300, 5, owner = 1)
        assertEquals(listOf("owned"), place(owned, shown = setOf(2)).onAxis.codes())
        // 사건이 구간 밖에 있을 뿐이면 기록도 함께 구간 밖이다.
        assertEquals(emptyList<TimelineEntry>(), place(owned, shown = setOf(2), matching = setOf(1, 2)).entries)
    }

    @Test fun `다른 시간축과 날짜 미정은 사건 사이에 놓지 않는다`() {
        val placed = place(entry("here", 1301), entry("there", 1301, calendar = kingdom), entry("undated", null),
            entry("undecided", null, calendar = null), entry("far", 1400))
        assertEquals(listOf("here"), placed.onAxis.codes())
        assertEquals(listOf("undated", "calendar:kingdom", "calendar:null"), placed.sections.map { it.key })
        assertEquals(listOf(listOf("undated"), listOf("there"), listOf("undecided")), placed.sections.map { it.entries.codes() })
    }

    @Test fun `시간축을 하나로 정할 수 없으면 기록은 모두 아래에 모인다`() {
        val entries = listOf(entry("here", 1301), entry("there", 1301, calendar = kingdom))
        assertNull(TimelineBoard.axis(null, entries))
        assertEquals("empire", TimelineBoard.axis(null, entries.take(1)))
        assertEquals("kingdom", TimelineBoard.axis("kingdom", entries.take(1)))
        val placed = place(*entries.toTypedArray(), axis = null)
        assertEquals(emptyList<TimelineEntry>(), placed.onAxis)
        assertEquals(2, placed.sections.size)
    }

    @Test fun `같은 날짜면 사건이 먼저이고 기간 끝은 그해의 마지막이다`() {
        val placed = place(entry("year-end", 1300, periodEnd = true), entry("same", 1300, 5), entry("early", 1300), entry("later", 1303))
        assertEquals(listOf("early", "same", "year-end", "later"), placed.onAxis.codes())
        val ascending = listOf("early", "사건1", "same", "year-end", "사건2", "later")
        assertEquals(ascending, row(listOf(fire, war), placed.onAxis))
        assertEquals(ascending.reversed(), row(listOf(war, fire), placed.onAxis, descending = true))
        assertEquals(placed.onAxis.codes(), row(emptyList(), placed.onAxis))
    }

    @Test fun `이동에서는 사건 아래에 묶인 기록을 두 번 세지 않는다`() {
        val records = TimelineBoard.Records(listOf(entry("owned", 1300, owner = 1), entry("alone", 1400), entry("undated", null),
            entry("there", 1301, calendar = kingdom)), "empire")
        assertEquals(listOf("alone"), TimelineBoard.datedOnAxis(records, setOf(1L)).codes())
    }
}
