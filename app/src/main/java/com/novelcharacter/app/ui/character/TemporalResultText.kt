package com.novelcharacter.app.ui.character

import android.content.Context
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalOrderLink
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.repository.TemporalName
import com.novelcharacter.app.data.repository.TemporalRecordRepository.BoundaryReference
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryTimeBasis
import com.novelcharacter.app.data.repository.TemporalSubject
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Reason
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import java.io.File

internal fun Context.temporalSubjectLabel(aspect: TemporalAspect, fieldName: String?): String = when (aspect) {
    TemporalAspect.FIELD -> fieldName.orEmpty()
    TemporalAspect.NAME -> getString(R.string.character_name)
    TemporalAspect.IMAGE -> getString(R.string.temporal_subject_image)
}

internal fun Context.temporalSubjectLabel(subject: TemporalSubject): String =
    temporalSubjectLabel(subject.aspect, subject.definition?.name)

/** File names are random, so a short ending is enough to tell two images apart in text. */
internal fun Context.temporalImageLabel(path: String): String {
    val mark = File(path).nameWithoutExtension.takeLast(6)
    return getString(if (File(path).exists()) R.string.temporal_image_value else R.string.temporal_image_value_missing, mark)
}

internal fun Context.temporalValueLabel(value: Value, aspect: TemporalAspect): String = when (value) {
    is Value.Text -> when (aspect) {
        TemporalAspect.FIELD -> value.raw
        TemporalAspect.NAME -> TemporalName.parse(value.raw)?.displayName ?: value.raw
        TemporalAspect.IMAGE -> temporalImageLabel(value.raw)
    }.ifEmpty { getString(R.string.temporal_history_value_empty_text) }
    Value.Unknown -> getString(R.string.temporal_history_value_unknown)
    Value.Clear -> getString(R.string.temporal_history_value_clear)
    Value.NoRecord -> getString(R.string.temporal_history_value_no_record)
}

internal fun Context.temporalBoundaryLabel(basis: TemporalBasis, phase: Phase, calendarName: String?): String {
    val label = getString(R.string.temporal_history_with_calendar,
        calendarName ?: basis.calendarCode ?: getString(R.string.temporal_history_calendar_unknown),
        temporalDateLabel(basis.year, basis.month, basis.day))
    val resource = if (basis.kind == TemporalBasisKind.PERIOD_END) R.string.temporal_history_end else when (phase) {
        Phase.BEFORE -> R.string.temporal_history_before
        Phase.AT -> R.string.temporal_history_at
        Phase.AFTER -> R.string.temporal_history_after
    }
    return getString(resource, label)
}

internal fun Context.temporalDateLabel(year: Int?, month: Int?, day: Int?): String = when {
    year == null -> getString(R.string.temporal_history_date_unknown)
    month == null -> getString(R.string.year_label_format, year)
    day == null -> getString(R.string.temporal_history_year_month, year, month)
    else -> getString(R.string.temporal_history_year_month_day, year, month, day)
}

internal fun Context.temporalEventLabel(event: TimelineEvent): String {
    val date = temporalDateLabel(event.year, event.month, event.day)
    val coordinate = if (event.calendarType.isBlank()) date else getString(R.string.temporal_history_with_calendar, event.calendarType, date)
    return getString(R.string.temporal_reference_event_option, coordinate, event.description.take(120))
}

internal class TemporalEvidenceText(private val context: Context, items: List<HistoryTimeBasis>) {
    private val bases = items.associateBy { it.basis.code }
    private val calendars = items.mapNotNull { it.calendar }.distinctBy { it.code }.groupBy { it.name }
    private val occurrenceNumbers = items.map { it.basis }.filter { it.kind == TemporalBasisKind.OCCURRENCE }
        .groupBy { it.calendarCode to Triple(it.year, it.month, it.day) }.values.filter { it.size > 1 }
        .flatMap { group -> group.mapIndexed { index, basis -> basis.code to index + 1 } }.toMap()

    fun boundary(reference: BoundaryReference): String {
        val item = bases.getValue(reference.basisCode)
        val calendar = item.calendar?.let {
            if (calendars[it.name].orEmpty().size > 1) context.getString(R.string.temporal_history_calendar_duplicate, it.name, it.code)
            else it.name
        }
        val coordinate = context.temporalBoundaryLabel(item.basis, reference.phase, calendar)
        return occurrenceNumbers[item.basis.code]?.let { context.getString(R.string.temporal_evidence_same_time, coordinate, it) }
            ?: coordinate
    }

    fun order(link: TemporalOrderLink): String = context.getString(R.string.temporal_history_constraint,
        boundary(BoundaryReference(link.earlierBasisCode, link.earlierPhase)),
        boundary(BoundaryReference(link.laterBasisCode, link.laterPhase)))
}

internal fun Context.temporalResultLabel(result: Result, aspect: TemporalAspect): String = when (result) {
    is Result.Determined -> temporalValueLabel(result.value, aspect)
    is Result.OrderUnknown -> (listOf(getString(R.string.temporal_history_order_unknown)) +
        result.alternatives.map { temporalValueLabel(it.value, aspect) }).joinToString("\n")
    is Result.Conflict -> (listOf(getString(R.string.temporal_history_conflict)) +
        result.claims.values.flatten().map { temporalValueLabel(it.value, aspect) }.distinct() +
        result.possibleValues.map { getString(R.string.temporal_history_alternative, temporalValueLabel(it.value, aspect)) })
        .joinToString("\n")
    is Result.Unsupported -> temporalProblemLabel(result)
}

internal fun Context.temporalProblemLabel(problem: Result.Unsupported): String = getString(when (problem.reason) {
    Reason.UNRESOLVED_CONTEXT -> R.string.temporal_history_unresolved
    Reason.DIFFERENT_CALENDAR -> R.string.temporal_history_different_calendar
    Reason.CONTRADICTORY_ORDER -> R.string.temporal_history_contradiction
})
