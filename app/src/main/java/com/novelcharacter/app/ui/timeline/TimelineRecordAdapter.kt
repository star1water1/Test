package com.novelcharacter.app.ui.timeline

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.repository.TemporalRecordRepository.TimelineEntry
import com.novelcharacter.app.databinding.ItemTimelineTemporalRecordBinding
import com.novelcharacter.app.ui.character.temporalBoundaryLabel
import com.novelcharacter.app.ui.character.temporalSubjectLabel
import com.novelcharacter.app.ui.character.temporalValueLabel
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.loadCharacterThumbnail
import kotlinx.coroutines.CoroutineScope

internal class TimelineRecordAdapter(private val scope: CoroutineScope, private val open: (TimelineEntry) -> Unit) :
    ListAdapter<TimelineRecordAdapter.Row, TimelineRecordAdapter.Holder>(Diff()) {
    sealed interface Row {
        data class CalendarHeading(val calendar: TemporalCalendar?, val displayName: String?) : Row
        data class Record(val entry: TimelineEntry, val calendarName: String?) : Row
    }

    fun show(entries: List<TimelineEntry>, descending: Boolean) {
        val groups = entries.groupBy { it.source.calendar }
        val nameCounts = groups.keys.filterNotNull().groupingBy { it.name }.eachCount()
        submitList(buildList {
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
        private val open: (TimelineEntry) -> Unit
    ) :
        RecyclerView.ViewHolder(view.root) {
        private var shownImage: String? = null

        fun bind(row: Row, nested: Boolean = false) {
            val context = view.root.context
            indent(nested)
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
                    view.root.setOnClickListener { open(entry) }
                    view.root.isFocusable = true
                }
            }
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
            else -> false
        }

        override fun areContentsTheSame(oldItem: Row, newItem: Row): Boolean = oldItem == newItem
    }
}
