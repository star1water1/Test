package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterStateChange

/** Interprets existing rows for time navigation without rewriting their stored values. */
object LegacyStateChangeTime {
    enum class Role {
        ATTRIBUTE_CHANGE, BIRTH, DEATH, BASELINE_ALIVE, DATED_ALIVE, SETTING, UNRECOGNIZED
    }

    enum class DateKind { DATED, LEGACY_UNKNOWN_YEAR, NOT_A_DATE, UNRESOLVED }

    fun role(row: CharacterStateChange): Role = when (row.fieldKey) {
        CharacterStateChange.KEY_BIRTH -> Role.BIRTH
        CharacterStateChange.KEY_DEATH -> Role.DEATH
        CharacterStateChange.KEY_ALIVE -> if (row.year == 0 && row.month == null && row.day == null) {
            Role.BASELINE_ALIVE
        } else Role.DATED_ALIVE
        else -> when {
            StateChangeFieldNames.isInternalFlag(row.fieldKey) -> Role.SETTING
            row.fieldKey.isBlank() || row.fieldKey.startsWith("__") -> Role.UNRECOGNIZED
            else -> Role.ATTRIBUTE_CHANGE
        }
    }

    fun dateKind(row: CharacterStateChange): DateKind = when (role(row)) {
        Role.BIRTH, Role.DEATH -> if (row.year == 0) DateKind.LEGACY_UNKNOWN_YEAR else DateKind.DATED
        Role.ATTRIBUTE_CHANGE, Role.DATED_ALIVE -> DateKind.DATED
        Role.BASELINE_ALIVE, Role.SETTING -> DateKind.NOT_A_DATE
        Role.UNRECOGNIZED -> DateKind.UNRESOLVED
    }

    fun timelineYear(row: CharacterStateChange): Int? =
        row.year.takeIf { dateKind(row) == DateKind.DATED }
}
