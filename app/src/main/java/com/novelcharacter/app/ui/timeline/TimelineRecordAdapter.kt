package com.novelcharacter.app.ui.timeline

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.FactionMembership
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.repository.TemporalRecordRepository.TimelineEntry
import com.novelcharacter.app.data.repository.TimelineFact
import com.novelcharacter.app.databinding.ItemTimelineTemporalRecordBinding
import com.novelcharacter.app.ui.character.temporalBoundaryLabel
import com.novelcharacter.app.ui.character.temporalDateLabel
import com.novelcharacter.app.ui.character.temporalSubjectLabel
import com.novelcharacter.app.ui.character.temporalValueLabel
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.factionSpanLabel
import com.novelcharacter.app.util.loadCharacterThumbnail
import kotlinx.coroutines.CoroutineScope

internal val TimelineFact.Point.label: Int get() = when (this) {
    TimelineFact.Point.BIRTH -> R.string.life_info_birth
    TimelineFact.Point.DEATH -> R.string.life_info_death
    TimelineFact.Point.RELATIONSHIP -> R.string.relationship_label
    TimelineFact.Point.JOIN -> R.string.timeline_fact_join
    TimelineFact.Point.LEAVE -> R.string.timeline_fact_leave
    TimelineFact.Point.MEMBER -> R.string.timeline_content_factions
}

internal class TimelineRecordAdapter(private val scope: CoroutineScope, private val open: (TimelineMark) -> Unit) :
    ListAdapter<TimelineRecordAdapter.Row, TimelineRecordAdapter.Holder>(Diff()) {
    sealed interface Row {
        data class CalendarHeading(val calendar: TemporalCalendar?, val displayName: String?) : Row
        data class Record(val entry: TimelineEntry, val calendarName: String?) : Row
        data class Fact(val fact: TimelineFact) : Row
    }

    fun show(marks: List<TimelineMark>, descending: Boolean) {
        val entries = marks.mapNotNull { (it as? TimelineMark.Record)?.entry }
        val (datedFacts, undatedFacts) = marks.filterIsInstance<TimelineMark.Fact>().partition { it.year != null }
        val facts = TimelineBoard.inOrder(datedFacts).let { if (descending) it.asReversed() else it } + undatedFacts
        val groups = entries.groupBy { it.source.calendar }
        val nameCounts = groups.keys.filterNotNull().groupingBy { it.name }.eachCount()
        submitList(buildList {
            for (mark in facts) add(Row.Fact((mark as TimelineMark.Fact).fact))
            for ((calendar, allRows) in groups) {
                val code = calendar?.code?.takeIf { nameCounts.getOrDefault(calendar.name, 0) > 1 }
                val name = listOfNotNull(calendar?.name, code).joinToString(" · ").ifEmpty { null }
                add(Row.CalendarHeading(calendar, name))
                val (dated, undated) = allRows.partition { it.source.basis.year != null }
                val ordered = if (descending) dated.asReversed() else dated
                for (entry in ordered + undated) add(Row.Record(entry, name))
            }
        })
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = Holder(
        ItemTimelineTemporalRecordBinding.inflate(LayoutInflater.from(parent.context), parent, false), scope, open
    )

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    class Holder(
        private val view: ItemTimelineTemporalRecordBinding, private val scope: CoroutineScope,
        private val open: (TimelineMark) -> Unit
    ) :
        RecyclerView.ViewHolder(view.root) {
        private var shownImage: String? = null

        fun bind(row: Row, nested: Boolean = false) {
            val context = view.root.context
            indent(nested)
            if (row is Row.Fact) return bindFact(row.fact)
            val record = row as? Row.Record
            ViewCompat.setAccessibilityHeading(view.recordDate, record == null)
            view.recordTitle.isVisible = record != null
            view.recordValue.isVisible = record != null
            val source = record?.entry?.source
            val image = (source?.value as? Value.Text)?.raw?.takeIf { source.record.aspect == TemporalAspect.IMAGE }
            shownImage = image
            view.recordImage.isVisible = image != null
            if (image != null) view.recordImage.loadCharacterThumbnail(image, scope) { shownImage == image }
            when (row) {
                is Row.CalendarHeading -> bindHeading(row.displayName ?: context.getString(R.string.temporal_history_calendar_unknown))
                is Row.Record -> {
                    val entry = row.entry
                    val source = entry.source
                    val kind = context.getString(if (source.record.kind == Kind.CHANGE) R.string.temporal_history_change
                        else R.string.temporal_history_observation)
                    view.recordDate.text = context.temporalBoundaryLabel(source.basis, source.record.phase, row.calendarName)
                    val subject = listOfNotNull(entry.novelTitle, entry.characterName).joinToString(" · ")
                    view.recordTitle.text = context.getString(R.string.timeline_temporal_title, subject,
                        context.temporalSubjectLabel(source.record.aspect, entry.fieldName), kind)
                    val value = context.temporalValueLabel(source.value, source.record.aspect)
                    view.recordValue.text = if (source.record.note.isBlank()) value else
                        context.getString(R.string.temporal_history_entry_note, value, source.record.note)
                    view.root.setOnClickListener { open(TimelineMark.Record(entry)) }
                    view.root.isFocusable = true
                }
                is Row.Fact -> Unit
            }
        }

        private fun bindFact(fact: TimelineFact) {
            val context = view.root.context
            shownImage = null
            ViewCompat.setAccessibilityHeading(view.recordDate, false)
            view.recordImage.isVisible = false
            view.recordTitle.isVisible = true
            view.recordDate.text = context.temporalDateLabel(fact.year, fact.month, fact.day)
            val kind = context.getString(fact.point.label)
            view.recordTitle.text = if (fact.kind == TimelineFact.Kind.FACTION)
                context.getString(R.string.timeline_temporal_title, fact.subject, fact.name, kind)
                else context.getString(R.string.timeline_fact_title, fact.subject, kind)
            val value = fact.membership?.let { membership ->
                listOfNotNull(
                    context.factionSpanLabel(membership.joinYear, membership.leaveYear) ?: context.getString(R.string.faction_span_unknown),
                    when (membership.leaveType) {
                        FactionMembership.LEAVE_DEPARTED -> context.getString(R.string.faction_member_state_departed)
                        FactionMembership.LEAVE_REMOVED -> context.getString(R.string.timeline_fact_removed)
                        else -> null
                    }
                ).joinToString(" · ")
            } ?: fact.intensity?.let { context.getString(R.string.timeline_fact_relationship, fact.name, it) }.orEmpty()
            view.recordValue.text = when {
                fact.note.isBlank() -> value
                value.isEmpty() -> fact.note
                else -> context.getString(R.string.temporal_history_entry_note, value, fact.note)
            }
            view.recordValue.isVisible = view.recordValue.text.isNotEmpty()
            view.root.setOnClickListener { open(TimelineMark.Fact(fact)) }
            view.root.isFocusable = true
        }

        fun bindHeading(text: String) {
            showOnly(text, nested = false)
            ViewCompat.setAccessibilityHeading(view.recordDate, true)
            view.root.setOnClickListener(null)
            view.root.isClickable = false
            view.root.isFocusable = false
        }

        fun bindMore(text: String, nested: Boolean, onClick: () -> Unit) {
            showOnly(text, nested)
            ViewCompat.setAccessibilityHeading(view.recordDate, false)
            view.root.setOnClickListener { onClick() }
            view.root.isFocusable = true
        }

        private fun showOnly(text: String, nested: Boolean) {
            shownImage = null
            indent(nested)
            view.recordDate.text = text
            view.recordTitle.isVisible = false
            view.recordValue.isVisible = false
            view.recordImage.isVisible = false
        }

        private fun indent(nested: Boolean) {
            val start = view.root.resources.getDimensionPixelSize(
                if (nested) R.dimen.timeline_nested_record_start else R.dimen.timeline_record_start)
            view.root.setPaddingRelative(start, view.root.paddingTop, view.root.paddingEnd, view.root.paddingBottom)
        }
    }

    private class Diff : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean = when {
            oldItem is Row.CalendarHeading && newItem is Row.CalendarHeading -> oldItem.calendar?.code == newItem.calendar?.code
            oldItem is Row.Record && newItem is Row.Record -> oldItem.entry.source.record.code == newItem.entry.source.record.code
            oldItem is Row.Fact && newItem is Row.Fact -> TimelineMark.Fact(oldItem.fact).key == TimelineMark.Fact(newItem.fact).key
            else -> false
        }

        override fun areContentsTheSame(oldItem: Row, newItem: Row): Boolean = oldItem == newItem
    }
}
