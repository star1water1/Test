package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/** A date coordinate system. Two calendars can share a name without being comparable. */
@Entity(tableName = "temporal_calendars")
data class TemporalCalendar(@PrimaryKey val code: String, val name: String)
