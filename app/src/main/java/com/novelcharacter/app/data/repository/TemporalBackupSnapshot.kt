package com.novelcharacter.app.data.repository

import com.novelcharacter.app.data.dao.TemporalRecordDao.NovelCalendarReference
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalOrderLink

/** Local row IDs are stripped before this snapshot leaves the database. */
internal data class TemporalBackupSnapshot(
    val calendars: List<TemporalCalendar>,
    val bases: List<TemporalBasis>,
    val order: List<TemporalOrderLink>,
    val records: List<Record>,
    val novelCalendars: List<NovelCalendarReference>? = null
) {
    data class FieldReference(val universeCode: String?, val key: String)

    data class Record(
        val fact: TemporalAttributeRecord,
        val hasCharacterReference: Boolean,
        val fieldReference: FieldReference?
    ) {
        init {
            require(fact.characterId == null && fact.fieldDefinitionId == null)
        }
    }

    val isEmpty: Boolean
        get() = calendars.isEmpty() && bases.isEmpty() && order.isEmpty() && records.isEmpty() && novelCalendars.isNullOrEmpty()
}
