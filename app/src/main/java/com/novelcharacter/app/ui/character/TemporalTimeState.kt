package com.novelcharacter.app.ui.character

import android.content.Context
import android.os.Bundle
import androidx.core.os.bundleOf
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Phase

private const val CALENDAR = "calendar"
private const val BASIS = "basis"
private const val PHASE = "phase"
private const val YEAR = "year"
private const val MONTH = "month"
private const val DAY = "day"

/** An existing boundary in saved state, arguments and results. */
internal fun Time.toBundle(): Bundle = when (this) {
    is Time.PeriodEnd -> bundleOf(CALENDAR to calendar, YEAR to date.year, MONTH to date.month, DAY to date.day)
    is Time.Occurrence -> bundleOf(BASIS to code, PHASE to phase.name)
    is Time.NewOccurrence -> error("An unsaved boundary cannot be reopened")
}

internal fun Bundle.readTemporalTime(): Time? {
    getString(BASIS)?.let { return Time.Occurrence(it, Phase.valueOf(getString(PHASE) ?: Phase.AT.name)) }
    val calendar = getString(CALENDAR) ?: return null
    val month = getInt(MONTH).takeIf { it > 0 }
    val day = getInt(DAY).takeIf { it > 0 }
    return Time.PeriodEnd(calendar, Date(getInt(YEAR), month, day))
}

/** Calendars may share a name, so the code is added only when the name alone is ambiguous. */
internal fun Context.temporalCalendarLabel(calendar: TemporalCalendar, among: List<TemporalCalendar>): String =
    if (among.count { it.name == calendar.name } > 1) {
        getString(R.string.temporal_history_calendar_duplicate, calendar.name, calendar.code)
    } else calendar.name
