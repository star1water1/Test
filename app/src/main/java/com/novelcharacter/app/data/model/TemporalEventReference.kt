package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Editorial context for a recorded fact. It has no authority over time or legacy effects. */
@Entity(
    tableName = "temporal_event_references",
    foreignKeys = [
        ForeignKey(entity = TemporalAttributeRecord::class, parentColumns = ["code"], childColumns = ["recordCode"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TimelineEvent::class, parentColumns = ["id"], childColumns = ["eventId"], onDelete = ForeignKey.SET_NULL),
        ForeignKey(entity = TrashSnapshot::class, parentColumns = ["id"], childColumns = ["deletionSnapshotId"], onDelete = ForeignKey.SET_NULL)
    ],
    indices = [Index("eventId"), Index("deletionSnapshotId")]
)
data class TemporalEventReference(
    @PrimaryKey val recordCode: String,
    val eventId: Long?,
    val eventCode: String,
    val deletionSnapshotId: Long? = null
)
