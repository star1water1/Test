package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** [ColorOverrideRow]의 캐릭터 표 — 설계 3-1. */
@Entity(
    tableName = "character_color_overrides",
    foreignKeys = [
        ForeignKey(
            entity = Character::class,
            parentColumns = ["id"],
            childColumns = ["characterId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = FieldDefinition::class,
            parentColumns = ["id"],
            childColumns = ["fieldDefinitionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index("fieldDefinitionId"),
        Index(value = ["characterId", "fieldDefinitionId", "slot", "wordKey"], unique = true)
    ]
)
data class CharacterColorOverride(
    @PrimaryKey(autoGenerate = true)
    override val id: Long = 0,
    val characterId: Long,
    override val fieldDefinitionId: Long,
    override val slot: String = "",
    override val wordKey: String,
    override val word: String,
    override val colorCode: String,
    override val updatedAt: Long = System.currentTimeMillis()
) : ColorOverrideRow {
    override val ownerId: Long get() = characterId
}
