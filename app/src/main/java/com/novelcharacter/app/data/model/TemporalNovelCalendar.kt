package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "temporal_novel_calendars",
    indices = [Index("calendarCode")],
    foreignKeys = [
        ForeignKey(entity = Novel::class, parentColumns = ["id"], childColumns = ["novelId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TemporalCalendar::class, parentColumns = ["code"], childColumns = ["calendarCode"])
    ]
)
data class TemporalNovelCalendar(
    @PrimaryKey val novelId: Long,
    val calendarCode: String?,
    val revision: Long = 0
)
