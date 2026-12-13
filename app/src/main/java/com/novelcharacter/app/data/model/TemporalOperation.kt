package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class TemporalOperationKind { CHANGE, OBSERVATION, CORRECTION, WITHDRAWAL, RESTORATION, DATE, SEPARATION, ORDER, EVENT }

/**
 * One thing the author did to the recorded time, with every row it touched before and after, so that it can be taken
 * back as a whole. Taking it back turns [changes] around and flips [undone]; the same entry then puts it on again.
 *
 * [changes] holds rows of the temporal tables as JSON. A migration that adds a column to those tables must empty this
 * one, because the stored rows would come back without it.
 */
@Entity(
    tableName = "temporal_operations",
    foreignKeys = [
        ForeignKey(entity = Character::class, parentColumns = ["id"], childColumns = ["characterId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("characterId")]
)
data class TemporalOperation(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** The character whose records the author was working on. */
    val characterId: Long,
    val kind: TemporalOperationKind,
    val changes: String,
    val undone: Boolean = false,
    val appliedAt: Long = System.currentTimeMillis()
)
