package com.novelcharacter.app.ui.character

import android.content.Context
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalOrderLink
import com.novelcharacter.app.data.repository.TemporalRecordRepository.BoundaryReference
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryTimeBasis
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Reason
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value

internal fun Context.temporalValueLabel(value: Value): String = when (value) {
    is Value.Text -> value.raw.ifEmpty { getString(R.string.temporal_history_value_empty_text) }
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

internal fun Context.temporalResultLabel(result: Result): String = when (result) {
    is Result.Determined -> temporalValueLabel(result.value)
    is Result.OrderUnknown -> (listOf(getString(R.string.temporal_history_order_unknown)) +
        result.alternatives.map { temporalValueLabel(it.value) }).joinToString("\n")
    is Result.Conflict -> (listOf(getString(R.string.temporal_history_conflict)) +
        result.claims.values.flatten().map { temporalValueLabel(it.value) }.distinct() +
        result.possibleValues.map { getString(R.string.temporal_history_alternative, temporalValueLabel(it.value)) })
        .joinToString("\n")
    is Result.Unsupported -> getString(when (result.reason) {
        Reason.UNRESOLVED_CONTEXT -> R.string.temporal_history_unresolved
        Reason.DIFFERENT_CALENDAR -> R.string.temporal_history_different_calendar
        Reason.CONTRADICTORY_ORDER -> R.string.temporal_history_contradiction
    })
}
