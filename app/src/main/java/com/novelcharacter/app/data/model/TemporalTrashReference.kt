package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** A restorable attachment recorded with the trash snapshot, independent of the fact itself. */
@Entity(
    tableName = "temporal_trash_references",
    primaryKeys = ["snapshotId", "recordCode"],
    indices = [Index("recordCode")],
    foreignKeys = [
        ForeignKey(entity = TrashSnapshot::class, parentColumns = ["id"], childColumns = ["snapshotId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TemporalAttributeRecord::class, parentColumns = ["code"], childColumns = ["recordCode"], onDelete = ForeignKey.CASCADE)
    ]
)
data class TemporalTrashReference(
    val snapshotId: Long,
    val recordCode: String,
    val revision: Long,
    val oldFieldId: Long?,
    /** What the profile last received from this item when it followed its records; null when it did not. */
    val profileApplied: String? = null
)
