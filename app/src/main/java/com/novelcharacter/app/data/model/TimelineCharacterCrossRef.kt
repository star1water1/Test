package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "timeline_character_cross_ref",
    primaryKeys = ["eventId", "characterId"],
    foreignKeys = [
        ForeignKey(
            entity = TimelineEvent::class,
            parentColumns = ["id"],
            childColumns = ["eventId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = Character::class,
            parentColumns = ["id"],
            childColumns = ["characterId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("eventId"), Index("characterId")]
)
data class TimelineCharacterCrossRef(
    val eventId: Long,
    val characterId: Long,
    /** 탄생 사건의 태어난 인물·사망 사건의 사망한 인물인가. null의 뜻은 [EventParticipant]에 있다. */
    val isSubject: Boolean? = null
)
