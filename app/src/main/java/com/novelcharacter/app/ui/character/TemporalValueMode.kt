package com.novelcharacter.app.ui.character

import com.novelcharacter.app.R
import com.novelcharacter.app.util.TemporalFieldResolver.Value

internal enum class TemporalValueMode(val label: Int) {
    TEXT(R.string.temporal_change_enter_value),
    UNKNOWN(R.string.temporal_history_value_unknown),
    CLEAR(R.string.temporal_history_value_clear),
    SKIP(R.string.temporal_change_skip_before);

    fun value(raw: String): Value? = when (this) {
        TEXT -> Value.Text(raw)
        UNKNOWN -> Value.Unknown
        CLEAR -> Value.Clear
        SKIP -> null
    }

    companion object {
        fun from(value: Value): TemporalValueMode = when (value) {
            is Value.Text -> TEXT
            Value.Unknown -> UNKNOWN
            Value.Clear -> CLEAR
            Value.NoRecord -> SKIP
        }
    }
}
