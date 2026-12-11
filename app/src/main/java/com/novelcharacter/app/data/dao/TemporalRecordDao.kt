package com.novelcharacter.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalOrderLink

@Dao
abstract class TemporalRecordDao {
    @Query("SELECT * FROM temporal_calendars ORDER BY code")
    abstract suspend fun allCalendars(): List<TemporalCalendar>

    @Query("SELECT * FROM temporal_bases ORDER BY code")
    abstract suspend fun allBases(): List<TemporalBasis>

    @Query("SELECT * FROM temporal_order_links ORDER BY code")
    abstract suspend fun allOrderLinks(): List<TemporalOrderLink>

    @Query("SELECT * FROM temporal_attribute_records ORDER BY code")
    abstract suspend fun allRecords(): List<TemporalAttributeRecord>

    @Query("SELECT * FROM temporal_calendars WHERE code = :code")
    abstract suspend fun calendar(code: String): TemporalCalendar?

    @Insert abstract suspend fun insertCalendar(calendar: TemporalCalendar)

    @Query("SELECT * FROM temporal_bases WHERE code = :code")
    abstract suspend fun basis(code: String): TemporalBasis?

    @Query("SELECT * FROM temporal_bases WHERE calendarCode = :calendarCode AND periodKey = :periodKey")
    abstract suspend fun periodEnd(calendarCode: String, periodKey: String): TemporalBasis?

    @Query("SELECT * FROM temporal_bases WHERE code IN (:codes)")
    abstract suspend fun bases(codes: List<String>): List<TemporalBasis>

    @Insert abstract suspend fun insertBasis(basis: TemporalBasis)
    @Update abstract suspend fun updateBasis(basis: TemporalBasis)

    @Query("SELECT * FROM temporal_order_links WHERE code = :code")
    abstract suspend fun orderLink(code: String): TemporalOrderLink?

    @Query("SELECT * FROM temporal_order_links WHERE withdrawn = 0 AND earlierBasisCode IN (:codes)")
    abstract suspend fun linksFrom(codes: List<String>): List<TemporalOrderLink>

    @Query("SELECT * FROM temporal_order_links WHERE withdrawn = 0 AND laterBasisCode IN (:codes)")
    abstract suspend fun linksTo(codes: List<String>): List<TemporalOrderLink>

    @Insert abstract suspend fun insertOrder(link: TemporalOrderLink)
    @Update abstract suspend fun updateOrder(link: TemporalOrderLink)

    @Query("SELECT * FROM temporal_attribute_records WHERE code = :code")
    abstract suspend fun record(code: String): TemporalAttributeRecord?

    @Query("""
        SELECT * FROM temporal_attribute_records
        WHERE characterId = :characterId AND fieldDefinitionId = :fieldId AND withdrawn = 0
        ORDER BY code
    """)
    abstract suspend fun activeRecords(characterId: Long, fieldId: Long): List<TemporalAttributeRecord>

    @Query("SELECT * FROM temporal_attribute_records WHERE characterId = :characterId")
    abstract suspend fun recordsForCharacter(characterId: Long): List<TemporalAttributeRecord>

    @Query("SELECT * FROM temporal_attribute_records WHERE code IN (:codes)")
    abstract suspend fun recordsByCode(codes: List<String>): List<TemporalAttributeRecord>

    @Query("SELECT * FROM temporal_attribute_records WHERE basisCode IN (:basisCodes)")
    abstract suspend fun recordsOn(basisCodes: List<String>): List<TemporalAttributeRecord>

    @Insert abstract suspend fun insertRecord(record: TemporalAttributeRecord)
    @Update abstract suspend fun updateRecord(record: TemporalAttributeRecord)

    @Query("DELETE FROM temporal_attribute_records") abstract suspend fun deleteAllRecords()
    @Query("DELETE FROM temporal_order_links") abstract suspend fun deleteAllOrderLinks()
    @Query("DELETE FROM temporal_bases") abstract suspend fun deleteAllBases()
    @Query("DELETE FROM temporal_calendars") abstract suspend fun deleteAllCalendars()
}
