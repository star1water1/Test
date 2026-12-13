package com.novelcharacter.app.ui.timeline

import com.novelcharacter.app.data.model.FactionMembership
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalValueKind
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.repository.EventDetails
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryEntry
import com.novelcharacter.app.data.repository.TemporalRecordRepository.TimelineEntry
import com.novelcharacter.app.data.repository.TimelineFact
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
    ): TimelineMark = TimelineMark.Record(TimelineEntry(
        HistoryEntry(
            TemporalAttributeRecord(code, 1, "hero", null, "hair", null, "basis-$code", phase, Kind.CHANGE, TemporalValueKind.TEXT, "금발", ""),
            TemporalBasis("basis-$code", calendar?.code, if (periodEnd) TemporalBasisKind.PERIOD_END else TemporalBasisKind.OCCURRENCE,
                year, month, null, if (periodEnd) "$year//" else null), calendar
        ), "주인공", "작품", "머리색", owner
    ))

    private fun fact(kind: TimelineFact.Kind, point: TimelineFact.Point, year: Int?, id: Long = 1, owner: Long? = null): TimelineMark =
        TimelineMark.Fact(TimelineFact(kind, point, id, 1, "작품 · 주인공", year, ownerEventId = owner))

    private fun place(vararg entries: TimelineMark, shown: Set<Long> = setOf(1, 2), matching: Set<Long> = shown, axis: String? = "empire") =
        TimelineBoard.place(TimelineBoard.Records(entries.toList(), axis), shown, matching, 1295..1305)

    private fun List<TimelineMark>.codes() = map { it.key }

    private fun row(events: List<TimelineEvent>, onAxis: List<TimelineMark>, descending: Boolean = false) =
        TimelineBoard.merge(events, onAxis, descending, { it.description }, { it.key })

    @Test fun `사건 때 일어난 기록은 직전부터 차례로 그 사건 아래에 묶인다`() {
        val placed = place(entry("after", 1300, 5, owner = 1), entry("before", 1300, 5, owner = 1, phase = Phase.BEFORE))
        assertEquals(listOf("before", "after"), placed.underEvents.getValue(1).codes())
        assertEquals(emptyList<TimelineMark>(), placed.onAxis)
    }

    @Test fun `사건이 조건에 맞지 않으면 기록은 제 날짜에 따로 선다`() {
        val owned = entry("owned", 1300, 5, owner = 1)
        assertEquals(listOf("owned"), place(owned, shown = setOf(2)).onAxis.codes())
        // 사건이 구간 밖에 있을 뿐이면 기록도 함께 구간 밖이다.
        assertEquals(emptyList<TimelineMark>(), place(owned, shown = setOf(2), matching = setOf(1, 2)).entries)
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
        assertEquals(emptyList<TimelineMark>(), placed.onAxis)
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

    @Test fun `생애와 관계와 소속은 시간축을 정하지 못해도 사건 사이에 놓인다`() {
        val marks = arrayOf(
            fact(TimelineFact.Kind.LIFE, TimelineFact.Point.BIRTH, 1300, owner = 1),
            fact(TimelineFact.Kind.FACTION, TimelineFact.Point.JOIN, 1296), fact(TimelineFact.Kind.FACTION, TimelineFact.Point.LEAVE, 1304),
            fact(TimelineFact.Kind.FACTION, TimelineFact.Point.MEMBER, null, id = 2), entry("there", 1301, calendar = kingdom))
        val placed = place(*marks, axis = null)
        assertEquals(listOf("LIFE:1:BIRTH"), placed.underEvents.getValue(1).codes())
        assertEquals(listOf("FACTION:1:JOIN", "사건1", "사건2", "FACTION:1:LEAVE"), row(listOf(fire, war), placed.onAxis))
        assertEquals(listOf(listOf("FACTION:2:MEMBER"), listOf("there")), placed.sections.map { it.entries.codes() })
        // 시간축은 시점 기록만으로 정하고, 가입과 탈퇴는 한 소속으로 센다.
        assertEquals("kingdom", TimelineBoard.axis(null, marks.toList()))
        assertEquals(4, placed.entries.distinctBy { it.origin }.size)
    }

    @Test fun `소속은 가입과 탈퇴가 범위 밖이어도 그 사이가 걸치면 든다`() {
        fun within(join: Int?, leave: Int?, departed: Boolean = leave != null, undecided: Boolean = false) = TimelineFact(
            TimelineFact.Kind.FACTION, TimelineFact.Point.JOIN, 1, 1, "주인공", join,
            membership = FactionMembership(factionId = 1, characterId = 1, joinYear = join, leaveYear = leave,
                leaveType = if (departed) FactionMembership.LEAVE_DEPARTED else null)).within(1300..1310, undecided)
        assertEquals(listOf(true, true, true, true), listOf(within(1250, 1400), within(1250, null), within(1305, null), within(1250, 1300)))
        assertEquals(listOf(false, false), listOf(within(1311, null, undecided = true), within(null, 1299, undecided = true)))
        // 한쪽 끝을 모르면 걸치는지 정할 수 없다.
        for (undecided in listOf(false, true)) {
            assertEquals(List(3) { undecided }, listOf(within(null, null, undecided = undecided), within(null, 1400, undecided = undecided),
                within(1250, null, departed = true, undecided = undecided)))
        }
    }

    @Test fun `사건 상세는 일어난 기록과 참고를 가르고 범위 밖의 것은 따로 둔다`() {
        fun record(code: String, person: Long, owner: Long?, phase: Phase = Phase.AFTER) = (entry(code, 1300, owner = owner, phase = phase)
            as TimelineMark.Record).entry.let { it.copy(source = it.source.copy(record = it.source.record.copy(characterId = person)), novelId = 7) }
        fun relation(id: Long, owner: Long?) = TimelineFact(TimelineFact.Kind.RELATIONSHIP, TimelineFact.Point.RELATIONSHIP, id, 1, "둘", 1300,
            ownerEventId = owner, citedEventId = 1)
        val details = EventDetails(fire, emptyList(), emptyList(), emptyList(), "basis",
            listOf(record("after", 1, 1), record("before", 1, 1, Phase.BEFORE), record("other", 2, 1), record("cited", 1, null), record("elsewhere", 2, 2)),
            listOf(relation(1, 1), relation(2, null)), setOf("RELATIONSHIP:1"))
        fun split(scope: EventDetails.Scope) = EventDetailSections.of(details, scope).let { listOf(it.occurring, it.citing) }
            .flatMap { listOf(it.shown.codes(), it.others.codes()) }
        assertEquals(listOf(listOf("before", "RELATIONSHIP:1:RELATIONSHIP", "after"), listOf("other"),
            listOf("cited"), listOf("elsewhere", "RELATIONSHIP:2:RELATIONSHIP")), split(EventDetails.Scope(characterId = 1)))
        assertEquals(emptyList<String>(), split(EventDetails.Scope(novelId = 8, characterId = 1)).filterIndexed { index, _ -> index == 2 }.flatten())
    }

    @Test fun `이동에서는 사건 아래에 묶인 기록을 두 번 세지 않는다`() {
        val records = TimelineBoard.Records(listOf(entry("owned", 1300, owner = 1), entry("alone", 1400), entry("undated", null),
            entry("there", 1301, calendar = kingdom)), "empire")
        assertEquals(listOf("alone"), TimelineBoard.datedOnAxis(records, setOf(1L)).codes())
    }
}
