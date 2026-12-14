package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.FieldValueEntry
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.NovelFieldValue
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalOperationKind
import com.novelcharacter.app.data.repository.CharacterRepository
import com.novelcharacter.app.data.repository.FieldValueLibraryRepository
import com.novelcharacter.app.data.repository.FieldValueLibraryRepository.RecalculatedProfile
import com.novelcharacter.app.data.repository.FieldValueLibraryRepository.RenameResult
import com.novelcharacter.app.data.repository.FieldValuePlace
import com.novelcharacter.app.data.repository.TemporalJournal
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ProfileReading
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TrashRepository
import com.novelcharacter.app.data.repository.UniverseRepository
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.color.ColorDictionary
import com.novelcharacter.app.util.color.ColorEntry
import com.novelcharacter.app.util.color.ColorPack
import com.novelcharacter.app.util.color.ColorSlotEdits
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 값 목록 정리가 값이 저장된 **모든** 자리에 닿는가 — 시점 기록·이력·현재 값과, 값을 베껴 둔 자리까지
 * (설계 temporal_workflow 9.2.1 · T104~T108).
 */
@RunWith(AndroidJUnit4::class)
class FieldValueCleanupTest {
    private lateinit var db: AppDatabase
    private lateinit var records: TemporalRecordRepository
    private lateinit var library: FieldValueLibraryRepository
    private var work = 0L
    private var flame = 0L
    private var rank = 0L

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, AppDatabase::class.java).build()
        records = TemporalRecordRepository(db)
        library = FieldValueLibraryRepository(db)
        work = db.novelDao().insert(Novel(title = "Work", code = "work", standardYear = 1400))
        flame = db.characterDao().insert(Character(name = "Flame", code = "flame", novelId = work))
        rank = db.fieldDefinitionDao().insert(FieldDefinition(universeId = null, key = "rank", name = "Rank", type = "SELECT",
            config = """{"options":["Squire","Knight","Mage"]}"""))
        records.applyNovelCalendar(records.planNovelCalendar(work, CalendarSelection.Create(TemporalCalendar("local", "Calendar"))))
        Unit
    }

    @After fun close() = db.close()

    @Test fun renamingReachesEveryPlaceAndKeepsTheProfileFollowing() = runBlocking {
        val squire = record("squire", 1200, "Squire")
        record("knight", 1300, "Knight")
        record("seen", 1350, "Knight", Kind.OBSERVATION)
        record("old", 1310, "Knight")
        records.withdraw("old", 0)
        records.create("unknown", target(), Kind.CHANGE, Content(Time.PeriodEnd("local", Date(1500)), Value.Unknown))
        history("Knight")
        follow()
        assertEquals("Knight", profile())

        val entry = entry("Knight")
        val preview = library.previewPropagation(field(), setOf("Knight"), "Paladin")
        assertEquals(mapOf(FieldValuePlace.CHARACTER to 1, FieldValuePlace.HISTORY to 1, FieldValuePlace.RECORD to 3), preview.counts)
        val before = row("knight")
        val done = library.renameValue(field(), entry, "Paladin", keepOldAsAlias = true, reviewed = preview) as RenameResult.Renamed
        assertEquals(preview.counts, done.report.counts)

        assertEquals("Paladin", profile())
        assertEquals(listOf("Paladin"), db.characterStateChangeDao().getChangesByCharacterList(flame).map { it.newValue })
        // 같은 사실의 정정이다 — 코드·종류·시점은 그대로이고, 같은 값이 된 두 기록도 합치지 않는다.
        assertEquals(before.copy(rawText = "Paladin", revision = before.revision + 1), row("knight"))
        assertEquals("Paladin", row("seen").rawText)
        assertEquals(squire, row("squire"))
        assertNull(row("unknown").rawText)
        // 철회해 둔 기록은 철회된 채 새 표기를 따른다 — 다시 살려도 없어진 말이 돌아오지 않는다.
        assertTrue(row("old").withdrawn)
        assertEquals("Paladin", row("old").rawText)

        val reading = reading()
        assertTrue(reading.follows && reading.matches)
        assertFalse(reading.held)
        standardYear(1250)
        records.reflectProfiles()
        assertEquals("Squire", profile())
    }

    @Test fun mergingReplacesAliasesInRecordsToo() = runBlocking {
        record("knight", 1300, "Cavalier")
        val knight = entry("Knight", aliases = listOf("Cavalier"))
        val mage = entry("Mage")
        val preview = library.previewPropagation(field(), setOf("Knight", "Cavalier"), "Mage")
        library.mergeValues(field(), mage.id, listOf(knight.id), reviewed = preview)
        assertEquals("Mage", row("knight").rawText)
        assertEquals(1, library.usageDrilldown(field(), db.fieldValueEntryDao().getByField(rank).single()).recordCount)
    }

    @Test fun deletingWithdrawsTheFactAndTheProfileTakesWhatRemains() = runBlocking {
        record("a", 1200, "Squire")
        record("b", 1300, "Knight")
        follow()
        val entry = entry("Knight")
        val preview = library.previewPropagation(field(), setOf("Knight"), null)
        assertEquals(listOf(RecalculatedProfile("Flame", "Knight", "Squire")), preview.recalculatedProfiles)

        library.deleteEntry(field(), entry, alsoClearData = true, reviewed = preview)
        // 원문은 남고 더는 말하지 않는다. '비움' 기록을 대신 만들지 않는다.
        assertEquals("Knight" to true, row("b").let { it.rawText to it.withdrawn })
        assertEquals(2, db.temporalRecordDao().characterRecords(flame).size)
        records.reflectProfiles()
        assertEquals("Squire", profile())

        val trash = TrashRepository(db)
        val undo = backups().single()
        assertFalse(checkNotNull(trash.previewRestore(undo)).losses.any)
        assertEquals(1, checkNotNull(trash.restoreSnapshot(undo, consentedRevert = true)).revertedTemporalRecords)
        assertEquals("Knight" to false, row("b").let { it.rawText to it.withdrawn })
        assertTrue(records.reflectProfiles().isEmpty())
        assertEquals("Knight", profile())
        assertEquals("Knight", reading().applied)

        // 되돌리기의 되돌리기도 기록까지 왕복한다.
        assertEquals(1, checkNotNull(trash.restoreSnapshot(backups().single(), consentedRevert = true)).revertedTemporalRecords)
        records.reflectProfiles()
        assertTrue(row("b").withdrawn)
        assertEquals("Squire", profile())
    }

    @Test fun deletingOneOfSeveralValuesKeepsTheRest() = runBlocking {
        db.fieldDefinitionDao().update(field().copy(type = FieldType.MULTI_TEXT.name, config = "{}"))
        record("both", 1300, "Knight, Mage")
        follow()
        val preview = library.previewPropagation(field(), setOf("Knight"), null)
        assertTrue(preview.recalculatedProfiles.isEmpty())
        library.deleteEntry(field(), entry("Knight"), alsoClearData = true, reviewed = preview)
        assertEquals("Mage" to false, row("both").let { it.rawText to it.withdrawn })
        assertEquals("Mage", profile())
        assertFalse(reading().held)
    }

    @Test fun undoingADeletionLeavesLaterEditsAndValuesTypedByTheAuthor() = runBlocking {
        record("a", 1200, "Squire")
        record("b", 1300, "Knight")
        record("c", 1310, "Knight, Mage")
        follow()
        records.withdraw("c", 0)
        records.reflectProfiles()
        // 기록은 Knight인데 사용자가 직접 Squire라고 적어 두었다.
        type("Squire")
        assertTrue(reading().held)
        library.deleteEntry(field(), entry("Knight"), alsoClearData = true)
        records.reflectProfiles()
        assertFalse(reading().held)

        val trash = TrashRepository(db)
        trash.restoreSnapshot(backups().single(), consentedRevert = true)
        // 연결까지 되돌리지 않으면 여기서 사용자가 적은 값이 Knight로 덮인다.
        assertTrue(reading().held)
        assertTrue(records.reflectProfiles().isEmpty())
        assertEquals("Squire", profile())

        // 두 번째: 정리 뒤에 그 기록을 다시 고쳤으면 덮지 않고 알린다.
        trash.emptyTrash()
        library.deleteEntry(field(), entry("Knight"), alsoClearData = true)
        val revised = records.restore("b", row("b").revision)
        records.correct("b", revised.revision, Content(Time.PeriodEnd("local", Date(1300)), Value.Text("Mage")))
        val undo = backups().single()
        assertEquals(1, checkNotNull(trash.previewRestore(undo)).losses.temporalRecordEdits)
        trash.restoreSnapshot(undo, consentedRevert = true)
        assertEquals("Mage" to false, row("b").let { it.rawText to it.withdrawn })
    }

    @Test fun aValueFoundOnlyInARecordIsStillBackedUpAndShown() = runBlocking {
        record("b", 1300, "Knight")
        val entry = entry("Knight")
        val usage = library.usageDrilldown(field(), entry)
        assertEquals(listOf("Flame") to 1, usage.characters.map { it.name } to usage.recordCount)
        // 사용 횟수는 지금 쓰이는 값만 센다(B-60) — 기록은 사용처에는 보이되 횟수에는 들지 않는다.
        library.recountUsageOrThrow(rank)
        library.harvestAllOrThrow()
        assertEquals(listOf("Knight" to 0), db.fieldValueEntryDao().getByField(rank).map { it.value to it.usageCount })
        val impact = UniverseRepository(db, db.universeDao(), db.fieldDefinitionDao(), db.novelDao()).getFieldDeleteImpact(field())
        assertEquals(0 to 1, impact.values to impact.records)

        assertEquals(1, library.deleteEntry(field(), entry, alsoClearData = true).snapshottedCharacters)
        assertEquals(1, backups().size)
    }

    @Test fun nothingHappensWhenTheReviewedValuesChanged() = runBlocking {
        record("b", 1300, "Knight")
        val entry = entry("Knight")
        val preview = library.previewPropagation(field(), setOf("Knight"), null)
        record("later", 1320, "Knight")
        assertTrue(runCatching { library.deleteEntry(field(), entry, alsoClearData = true, reviewed = preview) }
            .exceptionOrNull() is FieldValueLibraryRepository.StalePropagation)
        assertFalse(row("b").withdrawn)
        assertEquals(1, db.fieldValueEntryDao().getByField(rank).size)
        assertTrue(backups().isEmpty())
    }

    @Test fun nothingHappensWhenTheProfileWouldTurnOutDifferently() = runBlocking {
        record("a", 1200, "Squire")
        record("b", 1300, "Knight")
        follow()
        val entry = entry("Knight")
        val preview = library.previewPropagation(field(), setOf("Knight"), null)
        // 지울 값과 무관한 기록이라 바뀌는 대상은 그대로지만, 프로필은 안내한 Squire가 아니라 Mage가 된다.
        record("c", 1250, "Mage")
        assertTrue(runCatching { library.deleteEntry(field(), entry, alsoClearData = true, reviewed = preview) }
            .exceptionOrNull() is FieldValueLibraryRepository.StalePropagation)
        assertFalse(row("b").withdrawn)
        val again = library.previewPropagation(field(), setOf("Knight"), null)
        assertEquals("Mage", again.recalculatedProfiles.single().after)
        library.deleteEntry(field(), entry, alsoClearData = true, reviewed = again)
        records.reflectProfiles()
        assertEquals("Mage", profile())
    }

    @Test fun undoingAnEarlierEditDoesNotBringARetiredTermBack() = runBlocking {
        val journal = TemporalJournal(db)
        record("b", 1300, "Knight")
        val corrected = checkNotNull(journal.record(flame, TemporalOperationKind.CORRECTION) {
            records.applyRecordEdit(records.planRecordEdit(checkNotNull(records.editSource("b")), RecordEdit.CorrectValue(Value.Text("Mage"), "")))
        }.operation)
        library.renameValue(field(), entry("Knight"), "Paladin", keepOldAsAlias = true)
        assertEquals("Mage", row("b").rawText)
        assertEquals(TemporalJournal.Outcome.Done, journal.turn(corrected, undo = true))
        assertEquals("Paladin", row("b").rawText)
        // 되돌린 뒤의 표기도 다음 정리를 따라간다.
        library.renameValue(field(), entry("Mage"), "Wizard", keepOldAsAlias = true)
        assertEquals(TemporalJournal.Outcome.Done, journal.turn(corrected, undo = false))
        assertEquals("Wizard", row("b").rawText)
    }

    @Test fun onlyTheChosenFieldIsTouchedAndTrashedCharactersKeepTheirRecords() = runBlocking {
        val namesake = db.fieldDefinitionDao().insert(FieldDefinition(universeId = null, key = "title", name = "Title", type = "SELECT"))
        records.create("title", Target(flame, namesake), Kind.CHANGE, Content(Time.PeriodEnd("local", Date(1300)), Value.Text("Knight")))
        val ash = db.characterDao().insert(Character(name = "Ash", code = "ash", novelId = work))
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = ash, fieldDefinitionId = rank, value = "Knight"))
        records.create("ash", Target(ash, rank), Kind.CHANGE, Content(Time.PeriodEnd("local", Date(1300)), Value.Text("Knight")))
        characters().deleteCharacter(checkNotNull(db.characterDao().getCharacterById(ash)))

        library.renameValue(field(), entry("Knight"), "Paladin", keepOldAsAlias = true)
        assertEquals("Knight", row("title").rawText)
        // 지워진 캐릭터의 값은 백업에 옛 표기로 있다. 기록만 앞서 가면 복원한 뒤 서로 다른 말을 한다.
        assertEquals("Knight" to 0L, row("ash").let { it.rawText to it.revision })
        val restored = checkNotNull(TrashRepository(db).restoreSnapshot(backups().single()))
        assertFalse(restored.losses.any)
        val back = checkNotNull(db.characterDao().getCharacterByCode("ash")).id
        assertEquals(back, row("ash").characterId)
    }

    @Test fun slotNamesAndFrozenColorsReachRecordsAndComeBack() = runBlocking {
        fun config(vararg slots: String) = org.json.JSONObject().also { ColorFieldConfig(ColorFieldConfig.Mode.SLOTS, slots.toList()).writeTo(it) }.toString()
        val eye = FieldDefinition(id = 70, universeId = null, key = "eye", name = "Eye", type = FieldType.COLOR.name, config = config("left", "right"))
        db.fieldDefinitionDao().insert(eye)
        val target = Target(flame, eye.id)
        val gold = "Harbor Gold"
        records.create("eye", target, Kind.CHANGE, Content(Time.PeriodEnd("local", Date(1300)), Value.Text("left: $gold")))
        records.followRecords(checkNotNull(records.readProfile(target)))
        val journal = TemporalJournal(db)
        val made = checkNotNull(journal.record(flame, TemporalOperationKind.CORRECTION) {
            records.applyRecordEdit(records.planRecordEdit(checkNotNull(records.editSource("eye")), RecordEdit.CorrectValue(Value.Text("left: $gold, right: red"), "")))
        }.operation)
        records.reflectProfiles()

        val edits = ColorSlotEdits(mapOf("left" to "main"), emptySet())
        val preview = library.previewColorSlotEdit(eye, edits)
        assertEquals(2, preview.renamed)
        val updated = eye.copy(config = config("main", "right"))
        db.withTransaction {
            val rewrites = checkNotNull(library.planColorSlotRewrites(eye, updated, preview))
            TrashRepository(db).snapshotFieldDefinitions(null, listOf(eye), "Eye", mapOf(eye.id to rewrites.map { it.reversed() }),
                colorSlotRenames = mapOf(eye.id to edits.reversedNames()))
            assertTrue(library.propagateColorSlotEdit(eye, updated, preview))
            db.fieldDefinitionDao().update(updated)
        }
        suspend fun reading() = checkNotNull(records.readProfile(target))
        assertEquals("main: $gold, right: red", row("eye").rawText)
        assertEquals(listOf("main: $gold, right: red", "main: $gold, right: red"), reading().let { listOf(it.profile, it.applied) })
        assertFalse(reading().held)

        assertFalse(checkNotNull(TrashRepository(db).restoreSnapshot(backups().single(), consentedRevert = true)).losses.any)
        assertEquals("left: $gold, right: red", row("eye").rawText)
        assertEquals(listOf("left: $gold, right: red", "left: $gold, right: red"), reading().let { listOf(it.profile, it.applied) })
        assertEquals(TemporalJournal.Outcome.Done, journal.turn(made, undo = true))
        assertEquals("left: $gold", row("eye").rawText)
        records.reflectProfiles()

        val pack = ColorPack("harbor", "Harbor", "", listOf(ColorEntry(0x2E5A9C, gold)))
        val dictionary = ColorDictionary(listOf(pack))
        val impact = library.colorPackImpact(dictionary, pack.id)
        assertEquals(2 to 1, impact.tokenCount to impact.characterCount)
        assertTrue(library.preserveColorNamesBeforePackRemoval(dictionary, pack.id, impact))
        assertEquals("left: #2E5A9C", row("eye").rawText)
        assertFalse(reading().held)
        // 되돌리기가 보관한 값도 색 코드로 남아, 지운 사전의 이름을 다시 들이지 않는다.
        assertEquals(TemporalJournal.Outcome.Done, journal.turn(made, undo = false))
        assertEquals("left: #2E5A9C, right: red", row("eye").rawText)
    }

    @Test fun novelValuesKeepTheirExistingRules() = runBlocking {
        val mood = db.fieldDefinitionDao().insert(FieldDefinition(universeId = null, key = "mood", name = "Mood", type = "TEXT",
            entityType = FieldDefinition.ENTITY_NOVEL))
        db.novelFieldValueDao().insertAll(listOf(NovelFieldValue(novelId = work, fieldDefinitionId = mood, value = "Calm")))
        val definition = checkNotNull(db.fieldDefinitionDao().getFieldById(mood))
        val entry = FieldValueEntry(fieldDefinitionId = mood, value = "Calm").let { it.copy(id = db.fieldValueEntryDao().insert(it)) }
        val done = library.deleteEntry(definition, entry, alsoClearData = true)
        assertEquals(mapOf(FieldValuePlace.NOVEL to 1), done.counts)
        assertTrue(db.novelFieldValueDao().getValuesByFieldDef(mood).isEmpty())
        assertNotEquals(null, done.signature)
    }

    private fun target() = Target(flame, rank)
    private suspend fun field() = checkNotNull(db.fieldDefinitionDao().getFieldById(rank))
    private suspend fun row(code: String) = checkNotNull(db.temporalRecordDao().record(code))
    private suspend fun reading(): ProfileReading = checkNotNull(records.readProfile(target()))
    private suspend fun profile() = db.characterFieldValueDao().getValue(flame, rank)?.value

    private suspend fun record(code: String, year: Int, value: String, kind: Kind = Kind.CHANGE) =
        records.create(code, target(), kind, Content(Time.PeriodEnd("local", Date(year)), Value.Text(value)))

    private suspend fun history(value: String) = db.characterStateChangeDao()
        .insertAll(listOf(CharacterStateChange(characterId = flame, year = 1300, fieldKey = "rank", newValue = value, code = "history")))

    private suspend fun follow() = records.followRecords(reading())

    private suspend fun type(value: String) =
        db.characterFieldValueDao().update(checkNotNull(db.characterFieldValueDao().getValue(flame, rank)).copy(value = value))

    private suspend fun entry(value: String, aliases: List<String> = emptyList()): FieldValueEntry {
        db.fieldValueEntryDao().getByField(rank).firstOrNull { it.value == value }?.let { return it }
        return FieldValueEntry(fieldDefinitionId = rank, value = value, aliasesJson = FieldValueEntry.aliasesToJson(aliases))
            .let { it.copy(id = db.fieldValueEntryDao().insert(it)) }
    }

    private suspend fun standardYear(year: Int) =
        db.novelDao().update(checkNotNull(db.novelDao().getNovelById(work)).copy(standardYear = year))

    private suspend fun backups(): List<Long> = db.trashSnapshotDao().getOperationsOldestFirst()
        .flatMap { db.trashSnapshotDao().getByOperation(it.opKey, -1) }.map { it.id }

    private fun characters() = CharacterRepository(db, db.characterDao(), db.characterFieldValueDao(), db.characterStateChangeDao(),
        db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao())
}
