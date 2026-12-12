package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.repository.CharacterRepository
import com.novelcharacter.app.data.repository.TemporalName
import com.novelcharacter.app.data.repository.TemporalProfileReflector
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ProfileGap
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ProfileReading
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TemporalSubject
import com.novelcharacter.app.data.repository.TrashRepository
import com.novelcharacter.app.data.repository.UniverseRepository
import com.novelcharacter.app.excel.DomImportWorkbook
import com.novelcharacter.app.excel.TemporalBackupSheet
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TemporalProfileTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase
    private lateinit var repo: TemporalRecordRepository
    private var work = 0L
    private var flame = 0L
    private var form = 0L
    private val field get() = Target(flame, form)

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        repo = TemporalRecordRepository(db)
        work = db.novelDao().insert(Novel(title = "Work", code = "work", standardYear = 10))
        flame = db.characterDao().insert(Character(name = "Flame", code = "flame", novelId = work,
            imagePaths = """["/files/a.png","/files/b.png"]"""))
        form = db.fieldDefinitionDao().insert(FieldDefinition(universeId = null, key = "form", name = "Form", type = "TEXT"))
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = flame, fieldDefinitionId = form, value = "Ember"))
        repo.applyNovelCalendar(repo.planNovelCalendar(work, CalendarSelection.Create(TemporalCalendar("local", "Calendar"))))
        record("young", field, 1, "Spark")
        record("grown", field, 20, "Blaze")
        Unit
    }

    @After fun close() = db.close()

    @Test fun onlyAFollowingItemMovesWithTheStandardYearAndItsRecords() = runBlocking {
        assertTrue(repo.reflectProfiles().isEmpty())
        assertEquals("Ember", value())
        val before = read(field)
        assertFalse(before.follows || before.matches || before.held)
        assertEquals("Spark", before.recorded)

        repo.followRecords(before)
        assertEquals("Spark", value())
        assertTrue(repo.reflectProfiles().isEmpty())

        standardYear(20)
        assertEquals(setOf(flame), repo.reflectProfiles())
        assertEquals("Blaze", value())
        // Withdrawing a record leaves what the remaining ones say, not a copy of the withdrawn value.
        repo.withdraw("grown", 0)
        repo.reflectProfiles()
        assertEquals("Spark", value())
        assertEquals(2, repo.history(flame).single().entries.size)

        repo.stopFollowing(field, read(field).subject)
        repo.restore("grown", 1)
        assertTrue(repo.reflectProfiles().isEmpty())
        assertEquals("Spark", value())
    }

    @Test fun aValueTypedByTheAuthorWaitsUntilItAgreesWithTheRecordsOrIsReplaced() = runBlocking {
        repo.followRecords(read(field))
        assertEquals(0, repo.countHeldProfiles(listOf(field.characterId), field.fieldId))
        type("Torch")
        assertEquals(1, repo.countHeldProfiles(listOf(field.characterId, 999_999), field.fieldId))
        assertEquals(0, repo.countHeldProfiles(listOf(field.characterId), field.fieldId + 1))
        standardYear(20)
        assertTrue(repo.reflectProfiles().isEmpty())
        assertEquals("Torch", value())
        assertTrue(read(field).held)

        // Recording the typed value as true in that year settles it, and later changes are followed again.
        repo.withdraw("grown", 0)
        record("torch", field, 20, "Torch", Kind.OBSERVATION)
        assertTrue(repo.reflectProfiles().isEmpty())
        assertFalse(read(field).held)
        standardYear(5)
        repo.reflectProfiles()
        assertEquals("Spark", value())

        type("Candle")
        val held = read(field)
        assertTrue(held.held)
        type("Lamp")
        assertTrue(runCatching { repo.followRecords(held) }.exceptionOrNull() is TemporalRecordRepository.ConcurrentEdit)
        repo.followRecords(read(field))
        assertEquals("Spark", value())
    }

    @Test fun anUndecidedYearKeepsTheLastValueAndAnExplicitClearEmptiesIt() = runBlocking {
        repo.followRecords(read(field))
        // Without a date it may lie on either side of the standard year.
        repo.create("rival", field, Kind.CHANGE, Content(Time.NewOccurrence("drift", "local", null, Phase.AFTER), Value.Text("Ash")))
        assertTrue(repo.reflectProfiles().isEmpty())
        assertEquals(ProfileGap.UNDETERMINED, read(field).gap)
        assertEquals("Spark", value())
        repo.withdraw("rival", 0)

        standardYear(null)
        assertTrue(repo.reflectProfiles().isEmpty())
        assertEquals(ProfileGap.NO_WORK_YEAR, read(field).gap)
        assertEquals("Spark", value())

        standardYear(30)
        repo.create("gone", field, Kind.CHANGE, Content(Time.PeriodEnd("local", Date(25)), Value.Clear))
        repo.reflectProfiles()
        assertNull(db.characterFieldValueDao().getValue(flame, form))
        assertTrue(read(field).matches)
    }

    @Test fun nameAndImageKeepTheRulesOfTheProfile() = runBlocking {
        val name = Target(flame, TemporalSubject.NAME)
        val image = Target(flame, TemporalSubject.IMAGE)
        // A record may give only the family and given names. A profile always has a main name.
        record("name", name, 2, TemporalName("", "Ig", "Nis").encode())
        record("image", image, 2, "/files/b.png")
        record("lost", image, 15, "/files/missing.png")
        repo.followRecords(read(name))
        repo.followRecords(read(image))
        val changed = character()
        assertEquals(listOf("Ig Nis", "Ig", "Nis"), listOf(changed.name, changed.lastName, changed.firstName))
        assertEquals("/files/b.png", changed.representativeImagePath)
        assertTrue(repo.reflectProfiles().isEmpty())
        assertFalse(read(name).held)

        standardYear(15)
        assertTrue(repo.reflectProfiles().isEmpty())
        assertEquals(ProfileGap.IMAGE_MISSING, read(image).gap)
        assertEquals("/files/b.png", character().representativeImagePath)
    }

    @Test fun theAppFollowsEveryKindOfCommittedChange() = runBlocking {
        repo.followRecords(read(field))
        val reflecting = launch { TemporalProfileReflector(db).run() }
        try {
            standardYear(20)
            awaitValue("Blaze")
            val other = db.novelDao().insert(Novel(title = "Earlier", code = "earlier", standardYear = 3))
            repo.applyNovelCalendar(repo.planNovelCalendar(other, CalendarSelection.Existing("local")))
            db.characterDao().updateNovelIdForIds(listOf(flame), other)
            awaitValue("Spark")
        } finally {
            reflecting.cancel()
        }
    }

    @Test fun followingSurvivesBackupAndTrash() = runBlocking {
        repo.followRecords(read(field))
        val snapshot = repo.backupSnapshot()
        val stored = XSSFWorkbook().use { workbook ->
            TemporalBackupSheet.write(workbook, snapshot)
            assertEquals("TemporalBackup/5", workbook.getSheet(TemporalBackupSheet.NAME).getRow(0).getCell(0).stringCellValue)
            checkNotNull(TemporalBackupSheet.read(DomImportWorkbook(workbook)))
        }
        assertEquals(snapshot, stored)
        // The same history can be restored over a setting that changed since.
        repo.stopFollowing(field, read(field).subject)
        repo.restoreBackup(stored)
        assertEquals("Spark", read(field).applied)

        // Either of the two deleted halves may come back first.
        for (characterFirst in listOf(true, false)) {
            val known = db.trashSnapshotDao().getOperationsOldestFirst().map { it.opKey }.toSet()
            characters().deleteCharacter(character())
            val characterTrash = db.trashSnapshotDao().getOperationsOldestFirst().map { it.opKey }.single { it !in known }
            val trash = TrashRepository(db)
            UniverseRepository(db, db.universeDao(), db.fieldDefinitionDao(), db.novelDao())
                .deleteField(checkNotNull(db.fieldDefinitionDao().getFieldById(form)), trash)
            val fieldTrash = db.trashSnapshotDao().getOperationsOldestFirst().map { it.opKey }.single { it !in known && it != characterTrash }
            assertTrue(db.temporalRecordDao().profileLinks().isEmpty())
            val order = listOf(characterTrash, fieldTrash)
            for (operation in if (characterFirst) order else order.reversed()) {
                assertTrue(trash.restoreOperation(operation).failed.isEmpty())
            }
            flame = checkNotNull(db.characterDao().getCharacterByCode("flame")).id
            form = checkNotNull(db.fieldDefinitionDao().getGlobalFieldByKey("form")).id
            assertEquals("character first: $characterFirst", "Spark", read(field).applied)
        }
    }

    private suspend fun record(code: String, target: Target, year: Int, value: String, kind: Kind = Kind.CHANGE) {
        repo.create(code, target, kind, Content(Time.PeriodEnd("local", Date(year)), Value.Text(value)))
    }

    private suspend fun read(target: Target): ProfileReading = checkNotNull(repo.readProfile(target))
    private suspend fun value() = db.characterFieldValueDao().getValue(flame, form)?.value
    private suspend fun character() = checkNotNull(db.characterDao().getCharacterById(flame))

    private suspend fun type(value: String) {
        db.characterFieldValueDao().update(checkNotNull(db.characterFieldValueDao().getValue(flame, form)).copy(value = value))
    }

    private suspend fun standardYear(year: Int?) {
        db.novelDao().update(checkNotNull(db.novelDao().getNovelById(work)).copy(standardYear = year))
    }

    private suspend fun awaitValue(expected: String) = withTimeout(10_000) {
        while (value() != expected) delay(50)
    }

    private fun characters() = CharacterRepository(db, db.characterDao(), db.characterFieldValueDao(), db.characterStateChangeDao(),
        db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao())
}
