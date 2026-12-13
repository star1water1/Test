package com.novelcharacter.app.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase

/** What a record is about. A name or representative image belongs to the character itself, not to a field. */
enum class TemporalAspect(val reservedKey: String?) { FIELD(null), NAME("__name"), IMAGE("__image") }

enum class TemporalValueKind { TEXT, UNKNOWN, CLEAR }

@Entity(
    tableName = "temporal_attribute_records",
    foreignKeys = [
        ForeignKey(
            entity = Character::class, parentColumns = ["id"], childColumns = ["characterId"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = FieldDefinition::class, parentColumns = ["id"], childColumns = ["fieldDefinitionId"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(entity = TemporalBasis::class, parentColumns = ["code"], childColumns = ["basisCode"])
    ],
    indices = [Index(value = ["characterId", "fieldDefinitionId", "withdrawn"]), Index("fieldDefinitionId"), Index("basisCode")]
)
data class TemporalAttributeRecord(
    @PrimaryKey val code: String,
    val characterId: Long?,
    val characterCode: String,
    val fieldDefinitionId: Long?,
    val fieldKeyAtCreation: String,
    val fieldUniverseCode: String?,
    val basisCode: String,
    val phase: Phase,
    val kind: Kind,
    val valueKind: TemporalValueKind,
    val rawText: String?,
    val note: String,
    val revision: Long = 0,
    val withdrawn: Boolean = false,
    @ColumnInfo(defaultValue = "FIELD") val aspect: TemporalAspect = TemporalAspect.FIELD
)
