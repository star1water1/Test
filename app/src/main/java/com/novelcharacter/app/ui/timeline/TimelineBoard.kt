package com.novelcharacter.app.ui.timeline

import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.repository.TemporalRecordRepository.TimelineEntry
import com.novelcharacter.app.data.repository.TimelineFact
import com.novelcharacter.app.util.TemporalFieldResolver.Phase

/** 연표에 사건과 함께 놓는 원본의 한 자리. */
internal sealed interface TimelineMark {
    /** 자리의 식별자. 한 원본이 두 자리에 놓이면 서로 다르다. */
    val key: String
    /** 원본의 식별자 — 개수는 이것으로 센다. */
    val origin: String
    /** 이 원본이 일어난 사건. */
    val ownerEventId: Long?
    val year: Int?

    /** 이름·이미지·필드의 시점 기록. 자기 달력을 쓴다. */
    data class Record(val entry: TimelineEntry) : TimelineMark {
        override val key get() = entry.source.record.code
        override val origin get() = key
        override val ownerEventId get() = entry.ownerEventId
        override val year get() = entry.source.basis.year
    }

    /** 생애·관계·소속. 언제나 사건과 같은 연도를 쓴다. */
    data class Fact(val fact: TimelineFact) : TimelineMark {
        override val key get() = "${fact.origin}:${fact.point}"
        override val origin get() = fact.origin
        override val ownerEventId get() = fact.ownerEventId
        override val year get() = fact.year
    }
}

/**
 * 연표의 `전체` — 사건과 시점 기록, 생애·관계·소속을 함께 놓는 자리(설계 4.4).
 *
 * 사건 때 일어난 기록은 그 사건 아래에 묶는다. 나머지는 사건과 같은 시간축일 때만 연도 사이에 놓는다.
 * 다른 시간축의 날짜와 날짜 미정은 사건과 앞뒤를 견줄 수 없으므로 아래에 따로 모은다.
 */
internal object TimelineBoard {
    /** 한 묶음에서 처음부터 펼쳐 두는 기록 수. */
    const val PREVIEW = 3

    /** @param axis 사건의 연도를 읽는 시간축. 하나로 정할 수 없으면 null이고, 시점 기록은 모두 아래에 모인다. */
    data class Records(val entries: List<TimelineMark>, val axis: String?)

    /** @param calendar null이면 사건과 같은 시간축(날짜 미정)이거나 시간축을 정하지 않은 기록이다. */
    data class Section(val key: String, val calendar: TemporalCalendar?, val undated: Boolean, val entries: List<TimelineMark>)

    data class Placed(
        val underEvents: Map<Long, List<TimelineMark>>, val onAxis: List<TimelineMark>, val sections: List<Section>
    ) {
        val entries: List<TimelineMark> get() = underEvents.values.flatten() + onAxis + sections.flatMap { it.entries }
    }

    /** 작품을 골랐으면 그 작품의 시간축, 아니면 기록이 모두 한 시간축을 쓸 때 그것. */
    fun axis(workCalendar: String?, entries: List<TimelineMark>): String? =
        workCalendar ?: entries.mapNotNullTo(hashSetOf()) { (it as? TimelineMark.Record)?.entry?.source?.basis?.calendarCode }.singleOrNull()

    private fun Records.sharesAxis(mark: TimelineMark): Boolean = when (mark) {
        is TimelineMark.Fact -> true
        is TimelineMark.Record -> axis != null && mark.entry.source.basis.calendarCode == axis
    }

    /** 사건과 함께 연도를 오가며 볼 기록 — 조건에 맞는 사건 아래에 묶이지 않는 것만. */
    fun datedOnAxis(records: Records, eventIds: Set<Long>): List<TimelineMark> = records.entries.filter {
        it.ownerEventId !in eventIds && it.year != null && records.sharesAxis(it)
    }

    /**
     * @param shown 지금 구간에 그려지는 사건 @param matching 구간과 상관없이 조건에 맞는 사건.
     *   구간 밖 사건의 기록은 그 사건과 함께 구간 밖에 있다.
     */
    fun place(records: Records, shown: Set<Long>, matching: Set<Long>, window: IntRange): Placed {
        val (owned, rest) = records.entries.partition { it.ownerEventId in shown || it.ownerEventId in matching }
        val (onAxis, apart) = rest.partition { it.year != null && records.sharesAxis(it) }
        val (undated, elsewhere) = apart.partition { records.sharesAxis(it) }
        return Placed(
            underEvents = owned.filter { it.ownerEventId in shown }.groupBy { checkNotNull(it.ownerEventId) }
                .mapValues { (_, entries) -> entries.sortedBy { (it as? TimelineMark.Record)?.entry?.source?.record?.phase ?: Phase.AT } },
            onAxis = inOrder(onAxis.filter { checkNotNull(it.year) in window }),
            sections = listOfNotNull(undated.takeIf { it.isNotEmpty() }?.let { Section("undated", null, undated = true, it) }) +
                elsewhere.groupBy { (it as? TimelineMark.Record)?.entry?.source?.calendar }.map { (calendar, entries) ->
                    Section("calendar:${calendar?.code}", calendar, undated = false, entries)
                }
        )
    }

    /** 날짜가 있는 자리를 시간순으로 놓는다. 같은 날짜면 준 차례를 지킨다. */
    fun inOrder(dated: List<TimelineMark>): List<TimelineMark> = dated.sortedBy(::key)

    /** 이미 표시 차례로 놓인 사건 사이에 기록을 끼운다. 같은 날짜면 시간순으로 사건이 먼저다. */
    fun <T> merge(
        events: List<TimelineEvent>, onAxis: List<TimelineMark>, descending: Boolean, event: (TimelineEvent) -> T, record: (TimelineMark) -> T
    ): List<T> = buildList {
        val waiting = ArrayDeque(if (descending) onAxis.asReversed() else onAxis)
        for (next in events) {
            val date = Key(next.year, next.month ?: 0, next.day ?: 0)
            while (waiting.isNotEmpty()) {
                val order = key(waiting.first()).compareTo(date)
                if (if (descending) order < 0 else order >= 0) break
                add(record(waiting.removeFirst()))
            }
            add(event(next))
        }
        waiting.forEach { add(record(it)) }
    }

    private data class Key(val year: Int, val month: Int, val day: Int) : Comparable<Key> {
        override fun compareTo(other: Key) = compareValuesBy(this, other, Key::year, Key::month, Key::day)
    }

    /** `1300년까지의 확인`은 그해의 모든 일 뒤에 온다. 달을 모르는 일은 사건과 같이 그해의 앞에 온다. */
    private fun key(mark: TimelineMark): Key = when (mark) {
        is TimelineMark.Record -> key(mark.entry.source.basis)
        is TimelineMark.Fact -> Key(checkNotNull(mark.fact.year), mark.fact.month ?: 0, mark.fact.day ?: 0)
    }

    private fun key(basis: TemporalBasis): Key {
        val unknown = if (basis.kind == TemporalBasisKind.PERIOD_END) Int.MAX_VALUE else 0
        return Key(checkNotNull(basis.year), basis.month ?: unknown, basis.day ?: unknown)
    }
}
