package com.novelcharacter.app.data.model

import androidx.room.Embedded

/** A live character's original record with the date and labels that were read with it. */
data class TemporalTimelineRow(
    @Embedded val record: TemporalAttributeRecord,
    @Embedded(prefix = "basis_") val basis: TemporalBasis,
    @Embedded(prefix = "calendar_") val calendar: TemporalCalendar?,
    val characterName: String,
    val novelTitle: String?,
    val fieldName: String,
    /** The event this record happened at, when the event still exists. */
    val ownerEventId: Long?,
    val novelId: Long?
)
