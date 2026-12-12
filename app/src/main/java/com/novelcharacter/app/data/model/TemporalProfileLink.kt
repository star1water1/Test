package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * An item whose profile value follows its records at the novel's standard year. [applied] is the value last placed on
 * the profile (empty for none); a profile that says something else was edited by the author and is left alone.
 */
@Entity(
    tableName = "temporal_profile_links",
    primaryKeys = ["characterId", "subject"],
    foreignKeys = [
        ForeignKey(entity = Character::class, parentColumns = ["id"], childColumns = ["characterId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(
            entity = FieldDefinition::class, parentColumns = ["id"], childColumns = ["fieldDefinitionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("fieldDefinitionId")]
)
data class TemporalProfileLink(
    val characterId: Long,
    /** The field's row id, or `name` / `image`. SQLite treats missing field ids as distinct, so they cannot form the key. */
    val subject: String,
    val aspect: TemporalAspect,
    val fieldDefinitionId: Long?,
    val applied: String
)
