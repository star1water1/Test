package com.novelcharacter.app.ui.character

import android.content.Context
import com.novelcharacter.app.R
import com.novelcharacter.app.util.TemporalFieldResolver.Reason
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value

internal fun Context.temporalValueLabel(value: Value): String = when (value) {
    is Value.Text -> value.raw.ifEmpty { getString(R.string.temporal_history_value_empty_text) }
    Value.Unknown -> getString(R.string.temporal_history_value_unknown)
    Value.Clear -> getString(R.string.temporal_history_value_clear)
    Value.NoRecord -> getString(R.string.temporal_history_value_no_record)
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
