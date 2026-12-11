package com.novelcharacter.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalNovelCalendar
import com.novelcharacter.app.data.model.TemporalNovelCalendarReference
import com.novelcharacter.app.data.model.TemporalOrderLink
import com.novelcharacter.app.data.model.TemporalTrashReference
import androidx.room.Upsert

@Dao
abstract class TemporalRecordDao {
    data class AttachmentState(val code: String, val revision: Long, val characterId: Long?, val characterCode: String, val fieldDefinitionId: Long?)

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

    @Query("SELECT * FROM temporal_calendars WHERE code IN (:codes)")
    abstract suspend fun calendars(codes: List<String>): List<TemporalCalendar>

    @Insert abstract suspend fun insertCalendar(calendar: TemporalCalendar)

    @Query("SELECT * FROM temporal_novel_calendars WHERE novelId = :novelId")
    abstract suspend fun novelCalendar(novelId: Long): TemporalNovelCalendar?

    @Query("""
        SELECT novels.code AS novelCode, temporal_novel_calendars.calendarCode, temporal_novel_calendars.revision
        FROM temporal_novel_calendars INNER JOIN novels ON novels.id = temporal_novel_calendars.novelId
        ORDER BY novels.code
    """)
    abstract suspend fun novelCalendarReferences(): List<TemporalNovelCalendarReference>

    @Query("""
        SELECT novels.code AS novelCode, temporal_novel_calendars.calendarCode, temporal_novel_calendars.revision
        FROM temporal_novel_calendars INNER JOIN novels ON novels.id = temporal_novel_calendars.novelId
        WHERE novelId IN (:novelIds)
        ORDER BY novels.code
    """)
    abstract suspend fun novelCalendarReferencesFor(novelIds: List<Long>): List<TemporalNovelCalendarReference>

    @Query("""
        SELECT EXISTS(
            SELECT 1 FROM novels WHERE universeId = :universeId AND (
                EXISTS(SELECT 1 FROM temporal_novel_calendars WHERE novelId = novels.id) OR
                EXISTS(
                    SELECT 1 FROM characters INNER JOIN temporal_attribute_records ON characterId = characters.id
                    WHERE characters.novelId = novels.id
                )
            )
        )
    """)
    abstract suspend fun hasWorldTime(universeId: Long): Boolean

    @Upsert abstract suspend fun putNovelCalendar(binding: TemporalNovelCalendar)

    @Query("""
        SELECT temporal_attribute_records.* FROM temporal_attribute_records
        INNER JOIN characters ON characters.id = temporal_attribute_records.characterId
        WHERE characters.novelId = :novelId AND temporal_attribute_records.withdrawn = 0
        ORDER BY temporal_attribute_records.code
    """)
    abstract suspend fun activeRecordsForNovel(novelId: Long): List<TemporalAttributeRecord>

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

    @Query("SELECT * FROM temporal_order_links WHERE earlierBasisCode IN (:codes)")
    abstract suspend fun retainedLinksFrom(codes: List<String>): List<TemporalOrderLink>

    @Query("SELECT * FROM temporal_order_links WHERE laterBasisCode IN (:codes)")
    abstract suspend fun retainedLinksTo(codes: List<String>): List<TemporalOrderLink>

    @Query("SELECT code FROM temporal_order_links WHERE code IN (:codes)")
    abstract suspend fun existingOrderCodes(codes: List<String>): List<String>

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

    @Query("SELECT * FROM temporal_attribute_records WHERE characterId = :characterId ORDER BY code")
    abstract suspend fun characterRecords(characterId: Long): List<TemporalAttributeRecord>

    @Query("SELECT * FROM temporal_attribute_records WHERE characterId IN (:characterIds) ORDER BY code")
    abstract suspend fun recordsForCharacters(characterIds: List<Long>): List<TemporalAttributeRecord>

    @Query("SELECT code FROM temporal_attribute_records WHERE code IN (:codes)")
    abstract suspend fun existingRecordCodes(codes: List<String>): List<String>

    @Query("SELECT code, revision, characterId, characterCode, fieldDefinitionId FROM temporal_attribute_records WHERE code IN (:codes)")
    abstract suspend fun attachmentStates(codes: List<String>): List<AttachmentState>

    @Query("SELECT * FROM temporal_trash_references WHERE snapshotId = :snapshotId")
    abstract suspend fun trashReferences(snapshotId: Long): List<TemporalTrashReference>

    @Query("""
        INSERT INTO temporal_trash_references (snapshotId, recordCode, revision, oldFieldId)
        SELECT :snapshotId, code, revision, NULL FROM temporal_attribute_records WHERE characterId = :characterId
    """)
    abstract suspend fun snapshotCharacterReferences(snapshotId: Long, characterId: Long)

    @Query("""
        INSERT INTO temporal_trash_references (snapshotId, recordCode, revision, oldFieldId)
        SELECT :snapshotId, code, revision, fieldDefinitionId FROM temporal_attribute_records WHERE fieldDefinitionId = :fieldId
    """)
    abstract suspend fun snapshotFieldReferences(snapshotId: Long, fieldId: Long)

    @Query("""
        INSERT INTO temporal_trash_references (snapshotId, recordCode, revision, oldFieldId)
        SELECT :snapshotId, record.code, record.revision, field.id
        FROM temporal_attribute_records AS record JOIN field_definitions AS field ON record.fieldDefinitionId = field.id
        WHERE field.universeId = :universeId
    """)
    abstract suspend fun snapshotUniverseFieldReferences(snapshotId: Long, universeId: Long)

    @Query("""
        UPDATE temporal_attribute_records SET characterId = :characterId
        WHERE code = :code AND revision = :revision AND characterId IS NULL
    """)
    abstract suspend fun attachCharacter(code: String, revision: Long, characterId: Long): Int

    @Query("""
        UPDATE temporal_attribute_records SET fieldDefinitionId = :fieldId
        WHERE code = :code AND revision = :revision AND fieldDefinitionId IS NULL
    """)
    abstract suspend fun attachField(code: String, revision: Long, fieldId: Long): Int

    @Query("SELECT * FROM temporal_attribute_records WHERE basisCode IN (:basisCodes)")
    abstract suspend fun recordsOn(basisCodes: List<String>): List<TemporalAttributeRecord>

    data class BasisUsage(val basisCode: String, val recordCount: Int)

    @Query("SELECT basisCode, COUNT(*) AS recordCount FROM temporal_attribute_records WHERE basisCode IN (:basisCodes) GROUP BY basisCode")
    abstract suspend fun basisUsage(basisCodes: List<String>): List<BasisUsage>

    @Insert abstract suspend fun insertRecord(record: TemporalAttributeRecord)
    @Update abstract suspend fun updateRecord(record: TemporalAttributeRecord)

    @Query("DELETE FROM temporal_attribute_records") abstract suspend fun deleteAllRecords()
    @Query("DELETE FROM temporal_order_links") abstract suspend fun deleteAllOrderLinks()
    @Query("DELETE FROM temporal_bases") abstract suspend fun deleteAllBases()
    @Query("DELETE FROM temporal_novel_calendars") abstract suspend fun deleteAllNovelCalendars()
    @Query("DELETE FROM temporal_calendars") abstract suspend fun deleteAllCalendars()
}
