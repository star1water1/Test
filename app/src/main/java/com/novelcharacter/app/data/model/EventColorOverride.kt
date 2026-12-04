package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** [ColorOverrideRow]의 사건 표 — 설계 3-1. */
@Entity(
    tableName = "event_color_overrides",
    foreignKeys = [
        ForeignKey(
            entity = TimelineEvent::class,
            parentColumns = ["id"],
            childColumns = ["eventId"],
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
        Index(value = ["eventId", "fieldDefinitionId", "slot", "wordKey"], unique = true)
    ]
)
data class EventColorOverride(
    @PrimaryKey(autoGenerate = true)
    override val id: Long = 0,
    val eventId: Long,
    override val fieldDefinitionId: Long,
    override val slot: String = "",
    override val wordKey: String,
    override val word: String,
    override val colorCode: String,
    override val updatedAt: Long = System.currentTimeMillis()
) : ColorOverrideRow {
    override val ownerId: Long get() = eventId
}
