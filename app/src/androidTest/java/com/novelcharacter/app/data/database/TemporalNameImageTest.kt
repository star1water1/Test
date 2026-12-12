package com.novelcharacter.app.data.database

import android.os.SystemClock
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.repository.CharacterRepository
import com.novelcharacter.app.data.repository.TemporalBackupSnapshot
import com.novelcharacter.app.data.repository.TemporalName
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ChangeDraft
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ChangeField
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TemporalSubject
import com.novelcharacter.app.data.repository.TrashRepository
import com.novelcharacter.app.excel.DomImportWorkbook
import com.novelcharacter.app.excel.TemporalBackupSheet
import com.novelcharacter.app.util.ImageOwnershipGuard
import com.novelcharacter.app.util.ImagePathMatch
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.TemporalImageRecords
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TemporalNameImageTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase
    private val queries = ThreadPoolExecutor(4, 4, 1, TimeUnit.SECONDS, LinkedBlockingQueue())
    private lateinit var repo: TemporalRecordRepository
    private var flame = 0L
    private var form = 0L
    private val transition = Time.NewOccurrence("ignition", "local", null, Phase.AFTER)

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).setQueryExecutor(queries).build()
        repo = TemporalRecordRepository(db)
        flame = db.characterDao().insert(Character(name = "Flame", firstName = "Flame", code = "flame",
            imagePaths = """["/files/char_flame.png"]"""))
        form = db.fieldDefinitionDao().insert(FieldDefinition(universeId = null, key = "form", name = "Form", type = "TEXT"))
        repo.registerCalendar(TemporalCalendar("local", "Calendar"))
        Unit
    }

    /** 지켜보기를 그친 LiveData의 조회가 아직 돌고 있을 수 있다. 그 사이에 닫으면 다음 시험이 실패한 것으로 적힌다. */
    @After fun close() {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var quiet = 0
        while (quiet < 3 && SystemClock.uptimeMillis() < deadline) {
            quiet = if (queries.activeCount == 0 && queries.queue.isEmpty()) quiet + 1 else 0
            Thread.sleep(20)
        }
        db.close()
        queries.shutdown()
    }

    @Test fun oneAuthoredChangeCarriesNameAndImageAndLeavesTheProfileAlone() = runBlocking {
        val profile = db.characterDao().getCharacterById(flame)
        val scope = checkNotNull(repo.changeContext(flame)).scope
        val operation = UUID.randomUUID()
        val before = TemporalName("Flame", "", "Flame").encode()
        val after = TemporalName("Ignis").encode()
        val plan = repo.planChange(ChangeDraft(operation, scope, "local", false, null, listOf(
            ChangeField(TemporalSubject.NAME, after = Value.Text(after), before = Value.Text(before)),
            ChangeField(TemporalSubject.IMAGE, after = Value.Text("/files/char_ignis.png"))
        )))
        val saved = repo.createChange(plan)
        assertEquals(3, saved.size)
        assertEquals(saved, repo.createChange(plan))
        assertEquals(profile, db.characterDao().getCharacterById(flame))
        assertTrue(saved.all { it.fieldDefinitionId == null })

        val comparison = checkNotNull(repo.compare(flame, Time.Occurrence("$operation", Phase.BEFORE),
            Time.Occurrence("$operation", Phase.AFTER)))
        assertEquals(Value.Text(before), comparison.name.left.value())
        assertEquals(Value.Text(after), comparison.name.right.value())
        assertTrue(comparison.name.differs)
        // Nothing recorded the earlier image, so the profile's current one must not stand in for it.
        assertEquals(Value.NoRecord, comparison.image.left.value())
        assertEquals(Value.Text("/files/char_ignis.png"), comparison.image.right.value())
        assertTrue(comparison.fields.isEmpty())
        assertEquals(listOf(Phase.BEFORE, Phase.AFTER),
            comparison.recordedPoints.map { (it.time as Time.Occurrence).phase })
    }

    @Test fun aComparisonListsRecordedFieldsAndDistinguishesUnknownOrderFromAValue() = runBlocking {
        repo.create("form-start", Target(flame, form), Kind.CHANGE, Content(Time.PeriodEnd("local", Date(1)), Value.Text("Fire")))
        repo.create("name", Target(flame, TemporalSubject.NAME), Kind.CHANGE,
            Content(transition, Value.Text(TemporalName("Ignis").encode())))
        val first = Time.PeriodEnd("local", Date(1))
        val second = Time.PeriodEnd("local", Date(2))
        val comparison = checkNotNull(repo.compare(flame, first, second))
        assertEquals("Form", comparison.fields.single().subject.field.name)
        assertFalse(comparison.fields.single().differs)
        // The change has no date, so it may lie on either side of both dates.
        assertTrue(comparison.name.left is Result.OrderUnknown)
        assertFalse(comparison.name.differs)
        assertNull(repo.compare(flame, first, Time.Occurrence("missing", Phase.AFTER)))
        assertNull(repo.compare(flame, first, Time.PeriodEnd("missing", Date(1))))
        repo.withdraw("form-start", 0)
        assertTrue(checkNotNull(repo.compare(flame, first, second)).fields.isEmpty())
    }

    @Test fun blankNamesAndImagesAreNotValues() = runBlocking {
        for ((subject, raw) in listOf(TemporalSubject.NAME to "", TemporalSubject.NAME to "Ignis", TemporalSubject.IMAGE to " ")) {
            assertNotNull(runCatching {
                repo.create("blank", Target(flame, subject), Kind.CHANGE, Content(transition, Value.Text(raw)))
            }.exceptionOrNull())
            assertNull(db.temporalRecordDao().record("blank"))
        }
        // "No value" is still an explicit statement.
        repo.create("nameless", Target(flame, TemporalSubject.NAME), Kind.CHANGE, Content(transition, Value.Clear))
        assertNotNull(db.temporalRecordDao().record("nameless"))
    }

    @Test fun recordedNamesFindTheSameCharacterOnceUntilTheyAreWithdrawn() = runBlocking {
        val characters = CharacterRepository(db, db.characterDao(), db.characterFieldValueDao(), db.characterStateChangeDao(),
            db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao())
        repo.create("first", Target(flame, TemporalSubject.NAME), Kind.CHANGE,
            Content(transition, Value.Text(TemporalName("Ignis \"100%\"", "Ig", "nis").encode())))
        repo.create("second", Target(flame, TemporalSubject.NAME), Kind.OBSERVATION,
            Content(Time.PeriodEnd("local", Date(4)), Value.Text(TemporalName("Ignis the Second").encode())))
        for (query in listOf("ignis", "\"100%\"", "Second")) {
            assertEquals(query, listOf(flame), read(characters.searchCharacters(query)).map { it.id })
        }
        for (query in listOf(",", "[", "100_", "\",\"")) {
            assertTrue(query, read(characters.searchCharacters(query)).isEmpty())
        }
        assertEquals(2, read(characters.searchRecordedNames("ignis")).size)
        repo.withdraw("first", 0)
        repo.withdraw("second", 0)
        assertTrue(read(characters.searchCharacters("Ignis")).isEmpty())
    }

    @Test fun recordedImagesStayProtectedAndFollowTheirFiles() = runBlocking {
        val old = "/files/char_past.png"
        val record = repo.create("past", Target(flame, TemporalSubject.IMAGE), Kind.CHANGE, Content(transition, Value.Text(old)))
        assertTrue(ImagePathMatch.canonical(old) in ImageOwnershipGuard.collectProtectedPaths(db, null))
        assertEquals(listOf("/files/char_flame.png", old), repo.imageChoices(flame))

        assertEquals(1, TemporalImageRecords.followRenames(db, mapOf(old to "/files/img_past.webp", "/files/other.png" to "/files/x.png")))
        assertEquals(record.copy(rawText = "/files/img_past.webp"), db.temporalRecordDao().record("past"))
        assertFalse(ImagePathMatch.canonical(old) in ImageOwnershipGuard.collectProtectedPaths(db, null))

        // A withdrawn record can be restored, so its image is still needed.
        repo.withdraw("past", 0)
        assertTrue(ImagePathMatch.canonical("/files/img_past.webp") in ImageOwnershipGuard.collectProtectedPaths(db, null))

        val characters = CharacterRepository(db, db.characterDao(), db.characterFieldValueDao(), db.characterStateChangeDao(),
            db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao())
        characters.deleteCharacter(checkNotNull(db.characterDao().getCharacterById(flame)))
        assertTrue(ImagePathMatch.canonical("/files/img_past.webp") in ImageOwnershipGuard.collectProtectedPaths(db, null))
        val operation = db.trashSnapshotDao().getOperationsOldestFirst().single().opKey
        assertTrue(TrashRepository(db).restoreOperation(operation).failed.isEmpty())
        val restored = checkNotNull(db.temporalRecordDao().record("past"))
        assertEquals(db.characterDao().getCharacterByCode("flame")?.id, restored.characterId)
        assertEquals("/files/img_past.webp", restored.rawText)
    }

    @Test fun backupKeepsTheAspectAndAcceptsAnImageThatMoved() = runBlocking {
        repo.create("name", Target(flame, TemporalSubject.NAME), Kind.CHANGE,
            Content(transition, Value.Text(TemporalName("Ignis").encode())))
        repo.create("image", Target(flame, TemporalSubject.IMAGE), Kind.CHANGE,
            Content(Time.Occurrence("ignition", Phase.AFTER), Value.Text("/files/char_ignis.png")))
        val snapshot = repo.backupSnapshot()
        val read: TemporalBackupSnapshot = XSSFWorkbook().use { workbook ->
            TemporalBackupSheet.write(workbook, snapshot)
            assertEquals("TemporalBackup/4", workbook.getSheet(TemporalBackupSheet.NAME).getRow(0).getCell(0).stringCellValue)
            checkNotNull(TemporalBackupSheet.read(DomImportWorkbook(workbook)))
        }
        assertEquals(snapshot, read)

        val destination = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            destination.characterDao().insert(Character(name = "Flame", code = "flame"))
            val restored = TemporalRecordRepository(destination)
            restored.restoreBackup(read.withImagePaths(mapOf("/files/char_ignis.png" to "/files/char_new.png")))
            assertEquals("/files/char_new.png", destination.temporalRecordDao().record("image")?.rawText)
            assertEquals(TemporalAspect.NAME, destination.temporalRecordDao().record("name")?.aspect)
            // Restoring again places the same image under another file name. The evidence is still the same.
            restored.restoreBackup(read.withImagePaths(mapOf("/files/char_ignis.png" to "/files/char_newer.png")))
            assertEquals(2, destination.temporalRecordDao().imageRecords().size +
                destination.temporalRecordDao().characterRecords(1).count { it.aspect == TemporalAspect.NAME })
        } finally {
            destination.close()
        }
    }

    private fun Result.value() = (this as Result.Determined).value

    private fun <T> read(source: LiveData<T>): T {
        var value: T? = null
        val arrived = CountDownLatch(1)
        val observer = Observer<T> {
            value = it
            arrived.countDown()
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync { source.observeForever(observer) }
        try {
            assertTrue(arrived.await(5, TimeUnit.SECONDS))
        } finally {
            instrumentation.runOnMainSync { source.removeObserver(observer) }
        }
        return checkNotNull(value)
    }
}
