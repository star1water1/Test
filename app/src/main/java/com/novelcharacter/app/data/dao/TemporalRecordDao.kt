package com.novelcharacter.app.data.dao

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalEventBasis
import com.novelcharacter.app.data.model.TemporalEventReference
import com.novelcharacter.app.data.model.TemporalNovelCalendar
import com.novelcharacter.app.data.model.TemporalNovelCalendarReference
import com.novelcharacter.app.data.model.TemporalOperation
import com.novelcharacter.app.data.model.TemporalOrderLink
import com.novelcharacter.app.data.model.TemporalProfileLink
import com.novelcharacter.app.data.model.TemporalTimelineRow
import com.novelcharacter.app.data.model.TemporalTrashReference
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

private const val TIMELINE_ROWS = """
    SELECT r.*, b.code AS basis_code, b.calendarCode AS basis_calendarCode,
           b.kind AS basis_kind, b.year AS basis_year, b.month AS basis_month, b.day AS basis_day,
           b.periodKey AS basis_periodKey, b.revision AS basis_revision,
           calendar.code AS calendar_code, calendar.name AS calendar_name,
           c.name AS characterName, n.title AS novelTitle, COALESCE(f.name, r.fieldKeyAtCreation) AS fieldName,
           owner.eventId AS ownerEventId, c.novelId AS novelId
    FROM temporal_attribute_records r
    JOIN characters c ON c.id = r.characterId
    JOIN temporal_bases b ON b.code = r.basisCode
    LEFT JOIN temporal_calendars calendar ON calendar.code = b.calendarCode
    LEFT JOIN novels n ON n.id = c.novelId
    LEFT JOIN field_definitions f ON f.id = r.fieldDefinitionId
    LEFT JOIN temporal_event_bases owner ON owner.basisCode = r.basisCode
    WHERE r.withdrawn = 0
"""
private const val TIMELINE_ROW_ORDER = """
    ORDER BY calendar.name, b.calendarCode, b.year IS NULL, b.year,
             (b.kind = 'PERIOD_END' AND b.month IS NULL), b.month,
             (b.kind = 'PERIOD_END' AND b.day IS NULL), b.day, b.kind = 'PERIOD_END', r.code
"""

private const val PROFILE_LINK = """
    LEFT JOIN temporal_profile_links link ON link.characterId = record.characterId
        AND link.aspect = record.aspect AND link.fieldDefinitionId IS record.fieldDefinitionId
"""
/** A record whose other half is already in the trash takes over what that snapshot remembered. */
private const val APPLIED_TO_PROFILE = """
    CASE WHEN record.characterId IS NULL OR (record.aspect = 'FIELD' AND record.fieldDefinitionId IS NULL) THEN (
        SELECT earlier.profileApplied FROM temporal_trash_references earlier
        WHERE earlier.recordCode = record.code AND earlier.profileApplied IS NOT NULL LIMIT 1
    ) ELSE link.applied END
"""

@Dao
abstract class TemporalRecordDao {
    data class AttachmentState(val code: String, val revision: Long, val characterId: Long?, val characterCode: String, val fieldDefinitionId: Long?)

    @Query("SELECT * FROM temporal_event_references WHERE recordCode = :recordCode")
    abstract suspend fun eventReference(recordCode: String): TemporalEventReference?

    @Query("SELECT * FROM temporal_event_references ORDER BY recordCode")
    abstract suspend fun allEventReferences(): List<TemporalEventReference>

    @Query("""
        SELECT EXISTS(SELECT 1 FROM temporal_event_references WHERE eventId IS NOT NULL) OR
            EXISTS(SELECT 1 FROM temporal_event_bases WHERE eventId IS NOT NULL)
    """)
    abstract suspend fun hasAttachedEvents(): Boolean

    @Query("SELECT * FROM temporal_event_references WHERE recordCode IN (:recordCodes)")
    abstract suspend fun eventReferences(recordCodes: List<String>): List<TemporalEventReference>

    data class EventReferenceDisplay(val recordCode: String, val eventId: Long?, val description: String?)

    @Query("""
        SELECT reference.recordCode, reference.eventId, event.description
        FROM temporal_event_references reference LEFT JOIN timeline_events event ON event.id = reference.eventId
        WHERE reference.recordCode IN (:recordCodes)
    """)
    abstract suspend fun eventReferenceDisplays(recordCodes: List<String>): List<EventReferenceDisplay>

    @Upsert abstract suspend fun putEventReference(reference: TemporalEventReference)

    @Query("DELETE FROM temporal_event_references WHERE recordCode = :recordCode")
    abstract suspend fun removeEventReference(recordCode: String)

    @Query("UPDATE temporal_event_references SET deletionSnapshotId = :snapshotId WHERE eventId = :eventId")
    abstract suspend fun captureEventReferences(eventId: Long, snapshotId: Long)

    @Query("""
        UPDATE temporal_event_references SET eventId = :eventId, eventCode = :eventCode, deletionSnapshotId = NULL
        WHERE deletionSnapshotId = :snapshotId AND eventId IS NULL
    """)
    abstract suspend fun restoreEventReferences(snapshotId: Long, eventId: Long, eventCode: String): Int

    @Query("SELECT * FROM temporal_event_bases WHERE basisCode = :basisCode")
    abstract suspend fun eventBasis(basisCode: String): TemporalEventBasis?

    @Query("SELECT * FROM temporal_event_bases WHERE eventId = :eventId")
    abstract suspend fun eventBasisOf(eventId: Long): TemporalEventBasis?

    @Query("SELECT * FROM temporal_event_bases WHERE basisCode IN (:basisCodes)")
    abstract suspend fun eventBases(basisCodes: List<String>): List<TemporalEventBasis>

    @Query("SELECT * FROM temporal_event_bases ORDER BY basisCode")
    abstract suspend fun allEventBases(): List<TemporalEventBasis>

    @Upsert abstract suspend fun putEventBasis(link: TemporalEventBasis)

    @Query("DELETE FROM temporal_event_bases WHERE basisCode = :basisCode")
    abstract suspend fun removeEventBasis(basisCode: String)

    @Query("UPDATE temporal_event_bases SET deletionSnapshotId = :snapshotId WHERE eventId = :eventId")
    abstract suspend fun captureEventBasis(eventId: Long, snapshotId: Long)

    @Query("""
        UPDATE temporal_event_bases SET eventId = :eventId, eventCode = :eventCode, deletionSnapshotId = NULL
        WHERE deletionSnapshotId = :snapshotId AND eventId IS NULL
    """)
    abstract suspend fun restoreEventBasis(snapshotId: Long, eventId: Long, eventCode: String): Int

    data class TimeOwner(val basisCode: String, val eventId: Long?, val description: String?)

    @Query("""
        SELECT link.basisCode, link.eventId, event.description
        FROM temporal_event_bases link LEFT JOIN timeline_events event ON event.id = link.eventId
        WHERE link.basisCode IN (:basisCodes)
    """)
    abstract suspend fun timeOwners(basisCodes: List<String>): List<TimeOwner>

    @Query("SELECT * FROM temporal_calendars ORDER BY code")
    abstract suspend fun allCalendars(): List<TemporalCalendar>

    @Query("SELECT * FROM temporal_bases ORDER BY code")
    abstract suspend fun allBases(): List<TemporalBasis>

    @Query("SELECT * FROM temporal_order_links ORDER BY code")
    abstract suspend fun allOrderLinks(): List<TemporalOrderLink>

    @Query("SELECT * FROM temporal_attribute_records ORDER BY code")
    abstract suspend fun allRecords(): List<TemporalAttributeRecord>

    @Query("SELECT * FROM temporal_attribute_records WHERE aspect = 'NAME' AND withdrawn = 0 AND characterId IS NOT NULL ORDER BY code")
    abstract suspend fun activeNameRecords(): List<TemporalAttributeRecord>

    @Query("SELECT * FROM temporal_calendars WHERE code = :code")
    abstract suspend fun calendar(code: String): TemporalCalendar?

    @Query("SELECT * FROM temporal_calendars WHERE code IN (:codes)")
    abstract suspend fun calendars(codes: List<String>): List<TemporalCalendar>

    @Insert abstract suspend fun insertCalendar(calendar: TemporalCalendar)

    @Query("SELECT * FROM temporal_novel_calendars WHERE novelId = :novelId")
    abstract suspend fun novelCalendar(novelId: Long): TemporalNovelCalendar?

    @Query("SELECT * FROM temporal_novel_calendars")
    abstract suspend fun allNovelCalendars(): List<TemporalNovelCalendar>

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
        WHERE characterId = :characterId AND withdrawn = 0 AND aspect = :aspect
          AND (:aspect <> 'FIELD' OR fieldDefinitionId = :fieldId)
        ORDER BY code
    """)
    abstract suspend fun activeRecords(characterId: Long, aspect: TemporalAspect, fieldId: Long): List<TemporalAttributeRecord>

    @Query("SELECT * FROM temporal_attribute_records WHERE characterId = :characterId ORDER BY code")
    abstract suspend fun characterRecords(characterId: Long): List<TemporalAttributeRecord>

    @Query("SELECT * FROM temporal_attribute_records WHERE characterId IN (:characterIds) ORDER BY code")
    abstract suspend fun recordsForCharacters(characterIds: List<Long>): List<TemporalAttributeRecord>

    /** The records of one field that stand with a character, withdrawn ones included. Records in the trash keep their text. */
    @Query("""
        SELECT * FROM temporal_attribute_records
        WHERE fieldDefinitionId = :fieldId AND aspect = 'FIELD' AND characterId IS NOT NULL ORDER BY code
    """)
    abstract suspend fun fieldRecords(fieldId: Long): List<TemporalAttributeRecord>

    data class RecordedName(val characterId: Long, val rawText: String)

    /** The recorded names behind a character found by [CharacterDao.searchCharacters]. */
    @Query("""
        SELECT DISTINCT characterId, rawText FROM temporal_attribute_records
        WHERE aspect = 'NAME' AND withdrawn = 0 AND characterId IS NOT NULL
          AND rawText LIKE '%' || :recordedQuery || '%' ESCAPE '\'
        ORDER BY characterId, rawText
    """)
    abstract fun searchNames(recordedQuery: String?): LiveData<List<RecordedName>>

    data class ImageUse(val path: String, val recordCount: Int)

    /** Images that a retained record, withdrawn ones included, still shows for a living character. */
    @Query("""
        SELECT rawText AS path, COUNT(*) AS recordCount FROM temporal_attribute_records
        WHERE aspect = 'IMAGE' AND rawText IS NOT NULL AND characterId IS NOT NULL
        GROUP BY rawText
    """)
    abstract suspend fun liveImageUses(): List<ImageUse>

    data class TrashedImage(val snapshotId: Long, val path: String)

    /** Images that a deleted character's records need again when the character returns from the trash. */
    @Query("""
        SELECT reference.snapshotId, record.rawText AS path FROM temporal_attribute_records record
        JOIN temporal_trash_references reference ON reference.recordCode = record.code
        WHERE record.aspect = 'IMAGE' AND record.rawText IS NOT NULL AND record.characterId IS NULL
    """)
    abstract suspend fun trashedImages(): List<TrashedImage>

    @Query("SELECT * FROM temporal_attribute_records WHERE aspect = 'IMAGE' AND rawText IS NOT NULL ORDER BY code")
    abstract suspend fun imageRecords(): List<TemporalAttributeRecord>

    /** A moved file is the same evidence, so the record keeps its revision. */
    @Query("UPDATE temporal_attribute_records SET rawText = :path WHERE code = :code AND aspect = 'IMAGE'")
    abstract suspend fun moveImage(code: String, path: String)

    data class EventReferenceCount(val eventId: Long, val recordCount: Int)

    /** Counts the same live records that [recordsReferencing] lists. */
    @Query("""
        SELECT link.eventId, COUNT(*) AS recordCount FROM (
            SELECT eventId, recordCode FROM temporal_event_references
            UNION
            SELECT owner.eventId, owned.code AS recordCode FROM temporal_event_bases owner
            JOIN temporal_attribute_records owned ON owned.basisCode = owner.basisCode
        ) link
        JOIN temporal_attribute_records record ON record.code = link.recordCode
        WHERE link.eventId IS NOT NULL AND record.withdrawn = 0 AND record.characterId IS NOT NULL
        GROUP BY link.eventId
    """)
    abstract fun observeEventReferenceCounts(): Flow<List<EventReferenceCount>>

    @Query(TIMELINE_ROWS +
        " AND (r.code IN (SELECT recordCode FROM temporal_event_references WHERE eventId = :eventId) " +
        "OR r.basisCode IN (SELECT basisCode FROM temporal_event_bases WHERE eventId = :eventId)) " + TIMELINE_ROW_ORDER)
    abstract suspend fun recordsReferencing(eventId: Long): List<TemporalTimelineRow>

    @Query(TIMELINE_ROWS + """
          AND (:novelId IS NULL OR c.novelId = :novelId)
          AND (:characterId IS NULL OR r.characterId = :characterId)
          AND (:kind IS NULL OR r.kind = :kind)
          AND (:calendarCode IS NULL OR b.calendarCode = :calendarCode)
          AND ((:includeUndated AND b.year IS NULL) OR b.year BETWEEN :startYear AND :endYear)
    """ + TIMELINE_ROW_ORDER)
    abstract fun observeTimelineRows(
        novelId: Long?, characterId: Long?, kind: String?, startYear: Int, endYear: Int,
        calendarCode: String?, includeUndated: Boolean
    ): Flow<List<TemporalTimelineRow>>

    @Query("SELECT code FROM temporal_attribute_records WHERE code IN (:codes)")
    abstract suspend fun existingRecordCodes(codes: List<String>): List<String>

    @Query("SELECT code, revision, characterId, characterCode, fieldDefinitionId FROM temporal_attribute_records WHERE code IN (:codes)")
    abstract suspend fun attachmentStates(codes: List<String>): List<AttachmentState>

    @Query("SELECT * FROM temporal_trash_references WHERE snapshotId = :snapshotId")
    abstract suspend fun trashReferences(snapshotId: Long): List<TemporalTrashReference>

    @Query("""
        INSERT INTO temporal_trash_references (snapshotId, recordCode, revision, oldFieldId, profileApplied)
        SELECT :snapshotId, record.code, record.revision, NULL, $APPLIED_TO_PROFILE
        FROM temporal_attribute_records record $PROFILE_LINK WHERE record.characterId = :characterId
    """)
    abstract suspend fun snapshotCharacterReferences(snapshotId: Long, characterId: Long)

    @Query("""
        INSERT INTO temporal_trash_references (snapshotId, recordCode, revision, oldFieldId, profileApplied)
        SELECT :snapshotId, record.code, record.revision, record.fieldDefinitionId, $APPLIED_TO_PROFILE
        FROM temporal_attribute_records record $PROFILE_LINK WHERE record.fieldDefinitionId = :fieldId
    """)
    abstract suspend fun snapshotFieldReferences(snapshotId: Long, fieldId: Long)

    @Query("""
        INSERT INTO temporal_trash_references (snapshotId, recordCode, revision, oldFieldId, profileApplied)
        SELECT :snapshotId, record.code, record.revision, field.id, $APPLIED_TO_PROFILE
        FROM temporal_attribute_records record JOIN field_definitions field ON record.fieldDefinitionId = field.id
        $PROFILE_LINK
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

    /** Needs both the character and the item back in place, so the later of two restores makes the link. */
    @Query("""
        INSERT OR IGNORE INTO temporal_profile_links (characterId, subject, aspect, fieldDefinitionId, applied)
        SELECT characterId, CASE aspect WHEN 'FIELD' THEN CAST(fieldDefinitionId AS TEXT) ELSE LOWER(aspect) END,
            aspect, fieldDefinitionId, :applied
        FROM temporal_attribute_records
        WHERE code = :code AND characterId IS NOT NULL AND (aspect != 'FIELD' OR fieldDefinitionId IS NOT NULL)
    """)
    abstract suspend fun restoreProfileLink(code: String, applied: String)

    @Query("SELECT * FROM temporal_profile_links ORDER BY characterId, subject")
    abstract suspend fun profileLinks(): List<TemporalProfileLink>

    @Query("SELECT * FROM temporal_profile_links WHERE characterId IN (:characterIds)")
    abstract suspend fun profileLinksFor(characterIds: List<Long>): List<TemporalProfileLink>

    @Query("SELECT * FROM temporal_profile_links WHERE fieldDefinitionId = :fieldId ORDER BY characterId")
    abstract suspend fun profileLinksOf(fieldId: Long): List<TemporalProfileLink>

    @Upsert abstract suspend fun putProfileLink(link: TemporalProfileLink)

    @Query("DELETE FROM temporal_profile_links WHERE characterId = :characterId AND subject = :subject")
    abstract suspend fun removeProfileLink(characterId: Long, subject: String)

    @Query("SELECT * FROM temporal_attribute_records WHERE basisCode IN (:basisCodes)")
    abstract suspend fun recordsOn(basisCodes: List<String>): List<TemporalAttributeRecord>

    data class BasisUsage(val basisCode: String, val recordCount: Int)

    @Query("SELECT basisCode, COUNT(*) AS recordCount FROM temporal_attribute_records WHERE basisCode IN (:basisCodes) GROUP BY basisCode")
    abstract suspend fun basisUsage(basisCodes: List<String>): List<BasisUsage>

    @Query("DELETE FROM temporal_attribute_records WHERE code = :code")
    abstract suspend fun deleteRecord(code: String)

    @Query("DELETE FROM temporal_order_links WHERE code = :code")
    abstract suspend fun deleteOrder(code: String)

    @Query("DELETE FROM temporal_bases WHERE code = :code")
    abstract suspend fun deleteBasis(code: String)

    @Insert abstract suspend fun insertOperation(operation: TemporalOperation): Long
    @Update abstract suspend fun updateOperation(operation: TemporalOperation)

    @Query("SELECT * FROM temporal_operations WHERE id = :id")
    abstract suspend fun operation(id: Long): TemporalOperation?

    @Query("SELECT * FROM temporal_operations WHERE characterId = :characterId ORDER BY id DESC")
    abstract fun observeOperations(characterId: Long): Flow<List<TemporalOperation>>

    @Query("SELECT * FROM temporal_operations ORDER BY id")
    abstract suspend fun allOperations(): List<TemporalOperation>

    @Query("SELECT * FROM temporal_operations WHERE changes LIKE :pattern ORDER BY id")
    abstract suspend fun operationsLike(pattern: String): List<TemporalOperation>

    @Query("""
        DELETE FROM temporal_operations WHERE characterId = :characterId AND id NOT IN (
            SELECT id FROM temporal_operations WHERE characterId = :characterId ORDER BY id DESC LIMIT :kept
        )
    """)
    abstract suspend fun dropOldOperations(characterId: Long, kept: Int)

    @Insert abstract suspend fun insertRecord(record: TemporalAttributeRecord)
    @Update abstract suspend fun updateRecord(record: TemporalAttributeRecord)

    // A chosen restore writes whole rows over the ones it replaces. Updating in place keeps what refers to them.
    @Upsert abstract suspend fun putCalendar(calendar: TemporalCalendar)
    @Upsert abstract suspend fun putBasis(basis: TemporalBasis)
    @Upsert abstract suspend fun putOrder(link: TemporalOrderLink)
    @Upsert abstract suspend fun putRecord(record: TemporalAttributeRecord)

    @Query("DELETE FROM temporal_calendars WHERE code = :code")
    abstract suspend fun deleteCalendar(code: String)

    @Query("SELECT DISTINCT recordCode FROM temporal_trash_references")
    abstract suspend fun trashedRecordCodes(): List<String>

    @Query("DELETE FROM temporal_profile_links") abstract suspend fun deleteAllProfileLinks()

    @Query("DELETE FROM temporal_attribute_records") abstract suspend fun deleteAllRecords()
    @Query("DELETE FROM temporal_order_links") abstract suspend fun deleteAllOrderLinks()
    @Query("DELETE FROM temporal_bases") abstract suspend fun deleteAllBases()
    @Query("DELETE FROM temporal_novel_calendars") abstract suspend fun deleteAllNovelCalendars()
    @Query("DELETE FROM temporal_calendars") abstract suspend fun deleteAllCalendars()
}
