package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * The occurrence that stands for an event in the recorded time. While [eventId] is present the event owns the date and
 * the basis follows it. Every record of something that happened at that event shares this one basis, which is why an
 * event has at most one. When the event is gone the basis keeps its last date and stands on its own.
 */
@Entity(
    tableName = "temporal_event_bases",
    foreignKeys = [
        ForeignKey(entity = TemporalBasis::class, parentColumns = ["code"], childColumns = ["basisCode"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TimelineEvent::class, parentColumns = ["id"], childColumns = ["eventId"], onDelete = ForeignKey.SET_NULL),
        ForeignKey(entity = TrashSnapshot::class, parentColumns = ["id"], childColumns = ["deletionSnapshotId"], onDelete = ForeignKey.SET_NULL)
    ],
    indices = [Index("eventId", unique = true), Index("deletionSnapshotId")]
)
data class TemporalEventBasis(
    @PrimaryKey val basisCode: String,
    val eventId: Long?,
    val eventCode: String,
    val deletionSnapshotId: Long? = null
)
