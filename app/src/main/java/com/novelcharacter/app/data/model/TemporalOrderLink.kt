package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.novelcharacter.app.util.TemporalFieldResolver.Phase

@Entity(
    tableName = "temporal_order_links",
    foreignKeys = [
        ForeignKey(entity = TemporalBasis::class, parentColumns = ["code"], childColumns = ["earlierBasisCode"]),
        ForeignKey(entity = TemporalBasis::class, parentColumns = ["code"], childColumns = ["laterBasisCode"])
    ],
    indices = [Index("earlierBasisCode"), Index("laterBasisCode")]
)
data class TemporalOrderLink(
    @PrimaryKey val code: String,
    val earlierBasisCode: String,
    val earlierPhase: Phase,
    val laterBasisCode: String,
    val laterPhase: Phase,
    val revision: Long = 0,
    val withdrawn: Boolean = false
)
