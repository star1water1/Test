package com.novelcharacter.app.ui.timeline

import com.novelcharacter.app.data.repository.EventDetails
import com.novelcharacter.app.util.TemporalFieldResolver.Phase

/**
 * 사건 상세의 두 구역 — 이 사건에서 일어난 것과 이 사건을 참고만 하는 것(설계 4.4·7.7).
 *
 * 구역마다 보고 있던 범위의 기록과 다른 인물의 기록을 나눈다. 다른 인물의 것은 펼쳐야 보이고, 수에도 섞지 않는다(7.8).
 */
internal data class EventDetailSections(val occurring: Section, val citing: Section) {
    data class Section(val shown: List<TimelineMark>, val others: List<TimelineMark>) {
        val isEmpty get() = shown.isEmpty() && others.isEmpty()
    }

    companion object {
        fun of(details: EventDetails, scope: EventDetails.Scope): EventDetailSections {
            val marks = details.records.map(TimelineMark::Record) + details.facts.map(TimelineMark::Fact)
            val (occurring, citing) = marks.partition { it.ownerEventId == details.event.id }
            fun section(marks: List<TimelineMark>): Section {
                val (shown, others) = marks.partition {
                    when (it) {
                        is TimelineMark.Record -> scope.holds(it.entry)
                        is TimelineMark.Fact -> it.origin in details.inScope
                    }
                }
                return Section(shown, others)
            }
            return EventDetailSections(
                section(occurring.sortedBy { (it as? TimelineMark.Record)?.entry?.source?.record?.phase ?: Phase.AT }), section(citing))
        }
    }
}
