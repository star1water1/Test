package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class TemporalBasisKind { OCCURRENCE, PERIOD_END }

@Entity(
    tableName = "temporal_bases",
    foreignKeys = [ForeignKey(entity = TemporalCalendar::class, parentColumns = ["code"], childColumns = ["calendarCode"])],
    indices = [Index(value = ["calendarCode", "periodKey"], unique = true)]
)
data class TemporalBasis(
    @PrimaryKey val code: String,
    val calendarCode: String?,
    val kind: TemporalBasisKind,
    val year: Int?,
    val month: Int?,
    val day: Int?,
    // Non-null only at period ends to enforce uniqueness even when month or day is absent.
    val periodKey: String?,
    val revision: Long = 0
)
