package com.novelcharacter.app.share

import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.repository.TemporalBackupSnapshot
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.util.SqlInChunks

internal object WorldPackageTemporalTransfer {
    data class ImportedIdentity(val id: Long, val code: String)

    suspend fun restore(
        db: AppDatabase,
        packageTime: WorldPackageTemporal,
        oldUniverseCode: String,
        universeCode: String,
        characters: Map<String, ImportedIdentity>,
        novels: Map<String, ImportedIdentity>,
        events: Map<String, ImportedIdentity>,
        fieldIds: Map<String, Long>,
        imagePaths: Map<String, String>
    ): Int {
        val source = packageTime.snapshot.withImagePaths(imagePaths)
        val dao = db.temporalRecordDao()
        val calendarRegistry = WorldPackageCodes.Registry(
            SqlInChunks.flat(source.calendars.map { it.code }, query = dao::calendars).map { it.code }
        )
        val basisRegistry = WorldPackageCodes.Registry(
            SqlInChunks.flat(source.bases.map { it.code }, query = dao::bases).map { it.code }
        )
        val orderRegistry = WorldPackageCodes.Registry(
            SqlInChunks.flat(source.order.map { it.code }, query = dao::existingOrderCodes)
        )
        val recordRegistry = WorldPackageCodes.Registry(
            SqlInChunks.flat(source.records.map { it.fact.code }, query = dao::existingRecordCodes)
        )
        // A copy owns its time graph. Sharing a colliding calendar would also share its canonical period ends.
        val calendars = source.calendars.associate { it.code to calendarRegistry.claim(it.code) }
        val bases = source.bases.associate { it.code to basisRegistry.claim(it.code) }
        val records = source.records.associate { it.fact.code to recordRegistry.claim(it.fact.code) }
        val remapped = source.copy(
            calendars = source.calendars.map { it.copy(code = calendars.getValue(it.code)) },
            bases = source.bases.map { basis ->
                basis.copy(code = bases.getValue(basis.code), calendarCode = basis.calendarCode?.let(calendars::getValue))
            },
            order = source.order.map { link ->
                link.copy(code = orderRegistry.claim(link.code),
                    earlierBasisCode = bases.getValue(link.earlierBasisCode), laterBasisCode = bases.getValue(link.laterBasisCode))
            },
            records = source.records.map { row ->
                val fact = row.fact
                row.copy(
                    fact = fact.copy(
                        code = records.getValue(fact.code),
                        characterCode = characters.getValue(fact.characterCode).code,
                        fieldUniverseCode = if (fact.fieldUniverseCode == oldUniverseCode) universeCode else fact.fieldUniverseCode,
                        basisCode = bases.getValue(fact.basisCode)
                    ),
                    fieldReference = row.fieldReference?.copy(universeCode = universeCode)
                )
            },
            novelCalendars = source.novelCalendars?.map { binding ->
                binding.copy(novelCode = novels.getValue(binding.novelCode).code,
                    calendarCode = binding.calendarCode?.let(calendars::getValue))
            },
            eventReferences = source.eventReferences?.map { reference ->
                reference.copy(recordCode = records.getValue(reference.recordCode),
                    eventCode = if (reference.attached) events.getValue(reference.eventCode).code else reference.eventCode)
            },
            eventBases = source.eventBases?.map { link ->
                link.copy(basisCode = bases.getValue(link.basisCode),
                    eventCode = if (link.attached) events.getValue(link.eventCode).code else link.eventCode)
            },
            profileLinks = source.profileLinks?.map { link ->
                link.copy(characterCode = characters.getValue(link.characterCode).code,
                    fieldReference = link.fieldReference?.copy(universeCode = universeCode))
            }
        )
        TemporalRecordRepository(db).restoreWorldSnapshot(remapped, TemporalRecordRepository.SnapshotTargets(
            characters.values.associate { it.code to it.id },
            fieldIds.mapKeys { TemporalBackupSnapshot.FieldReference(universeCode, it.key) },
            novels.values.associate { it.code to it.id },
            events.values.associate { it.code to it.id }
        ))
        return listOf(calendarRegistry, basisRegistry, orderRegistry, recordRegistry).sumOf { it.reissuedCount }
    }
}
