package com.novelcharacter.app.excel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TimelineCharacterCrossRef
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.LifeDateAnswers
import com.novelcharacter.app.data.repository.LifeDateChoice
import com.novelcharacter.app.data.repository.LifeDateQuestion
import com.novelcharacter.app.data.repository.LifeDateUnresolved
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EventSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import kotlinx.coroutines.runBlocking
import org.apache.poi.ss.usermodel.Row
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EventSubjectExcelTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase

    @Before fun setUp() = runBlocking { db = seeded() }
    @After fun close() = db.close()

    private fun empty() = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()

    private suspend fun seeded() = empty().also { db ->
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book"))
        db.characterDao().insert(Character(id = 1, name = "Victim", novelId = 10, code = "victim"))
        db.characterDao().insert(Character(id = 2, name = "Witness", novelId = 10, code = "witness"))
        db.timelineDao().insert(TimelineEvent(id = 5, year = 1300, month = 5, day = 3, description = "Fall",
            eventType = TimelineEvent.TYPE_DEATH, universeId = 1, code = "fall"))
        db.timelineDao().insertCrossRef(TimelineCharacterCrossRef(5, 1, true))
        db.timelineDao().insertCrossRef(TimelineCharacterCrossRef(5, 2, null))
        db.characterStateChangeDao().insert(CharacterStateChange(characterId = 1, year = 1300, month = 5, day = 3,
            fieldKey = "__death", newValue = "1300", code = "death-record"))
    }

    private suspend fun exported(edit: (Sheet) -> Unit = {}): XSSFWorkbook = XSSFWorkbook().also {
        ExcelExporter(context, db).populateWorkbook(it)
        edit(it.getSheet("사건 연표"))
    }

    private fun Sheet.header() = (0..lastRowNum).mapNotNull(::getRow).first { row -> row.any { it.toString() == EventSubjectColumn.HEADER } }
    private fun Sheet.column(name: String) = header().first { it.toString() == name }.columnIndex
    private fun Sheet.fall(): Row = (header().rowNum + 1..lastRowNum).mapNotNull(::getRow).first { row -> row.any { it.toString() == "Fall" } }
    private fun Sheet.put(name: String, value: String) {
        val column = column(name)
        (fall().getCell(column) ?: fall().createCell(column)).setCellValue(value)
    }

    private suspend fun import(target: AppDatabase, book: XSSFWorkbook, strategy: ImportStrategy = ImportStrategy.MERGE,
        answers: LifeDateAnswers = LifeDateAnswers()): ImportResult {
        val file = java.io.File.createTempFile("event-subjects", ".xlsx", context.cacheDir)
        try {
            file.outputStream().use { book.write(it) }
            return StreamingImportWorkbook(file).use { ExcelImportService(target, context).importAll(it, strategy = strategy, lifeDates = answers) }
        } finally { file.delete() }
    }

    private suspend fun subjects(target: AppDatabase = db): Map<String, Boolean?> {
        val names = target.characterDao().getAllCharactersList().associate { it.id to it.name }
        return target.timelineDao().getAllCrossRefs().associate { names.getValue(it.characterId) to it.isSubject }
    }

    private suspend fun deathYears(target: AppDatabase = db): Map<String, Int> {
        val names = target.characterDao().getAllCharactersList().associate { it.id to it.name }
        return target.characterStateChangeDao().getAllChangesList().filter { it.fieldKey == "__death" }
            .associate { names.getValue(it.characterId) to it.year }
    }

    @Test fun aFullFileCarriesEveryDecisionToAnotherDevice() = runBlocking {
        val book = exported()
        assertEquals("Victim, Witness(미확인)", book.getSheet("사건 연표").let { it.fall().getCell(it.column(EventSubjectColumn.HEADER)).toString() })
        val other = empty()
        try {
            import(other, book)
            assertEquals(mapOf("Victim" to true, "Witness" to null), subjects(other))
            assertEquals(mapOf("Victim" to 1300), deathYears(other))
        } finally { other.close() }
    }

    @Test fun theColumnMovesOnlyTheNamedSubject() = runBlocking {
        val result = import(db, exported { it.put("연도", "1310"); it.put(EventSubjectColumn.HEADER, "Victim") })
        assertTrue(result.errors.toString(), result.errors.isEmpty())
        assertEquals(mapOf("Victim" to true, "Witness" to false), subjects())
        // 이력 시트의 옛 날짜는 고친 것이 아니므로 당사자는 묻지 않고 사건을 따른다.
        assertEquals(1310 to mapOf("Victim" to 1310), fallYear() to deathYears())
    }

    @Test fun aYearFieldTheFileLeftAloneFollowsTheEventToo() = runBlocking {
        db.fieldDefinitionDao().insert(FieldDefinition(id = 21, universeId = 1, key = "died", name = "Died", type = "NUMBER",
            config = """{"semanticRole":"death_year"}"""))
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = 1, fieldDefinitionId = 21, value = "1300"))
        import(db, exported { it.put("연도", "1310") })
        assertEquals(1310 to mapOf("Victim" to 1310), fallYear() to deathYears())
        assertEquals("1310", db.characterFieldValueDao().getValue(1, 21)?.value)
    }

    @Test fun aFileWithoutTheColumnKeepsWhatWasDecided() = runBlocking {
        db.timelineDao().replaceEventParticipants(5, listOf(TimelineCharacterCrossRef(5, 1, true), TimelineCharacterCrossRef(5, 2, false)))
        import(db, exported { sheet -> sheet.header().getCell(sheet.column(EventSubjectColumn.HEADER)).setCellValue("메모") })
        assertEquals(mapOf("Victim" to true, "Witness" to false), subjects())
        assertEquals(mapOf("Victim" to 1300), deathYears())
    }

    @Test fun anOldFileDecidesByDatesAndReportsTheRest() = runBlocking {
        val book = exported { sheet -> sheet.header().getCell(sheet.column(EventSubjectColumn.HEADER)).setCellValue("메모") }
        val other = empty()
        try {
            val result = import(other, book)
            assertEquals(mapOf("Victim" to true, "Witness" to null), subjects(other))
            assertEquals(mapOf("Victim" to 1300), deathYears(other))
            assertTrue(result.warnings.toString(), result.warnings.any { "누가 태어나거나 사망했는지" in it })
        } finally { other.close() }
    }

    @Test fun anUnknownNameIsReportedAndChangesNoDecision() = runBlocking {
        val result = import(db, exported { it.put(EventSubjectColumn.HEADER, "Stranger") })
        assertTrue(result.warnings.toString(), result.warnings.any { "Stranger" in it })
        assertEquals(mapOf("Victim" to true, "Witness" to null), subjects())
    }

    /** Something recorded at the event and stated to come before 1310, so the event cannot move past that. */
    private suspend fun keepFallBefore1310() {
        db.fieldDefinitionDao().insert(FieldDefinition(id = 20, universeId = 1, key = "rank", name = "Rank", type = "TEXT"))
        val records = TemporalRecordRepository(db)
        records.applyNovelCalendar(records.planNovelCalendar(10, CalendarSelection.Create(TemporalCalendar("clock", "Clock"))))
        for ((code, year) in listOf("at" to 1300, "later" to 1310)) records.create(code, Target(2, 20), Kind.CHANGE,
            Content(Time.NewOccurrence("basis-$code", "clock", Date(year), Phase.AFTER), Value.Text(code)))
        val links = TemporalEventReferenceRepository(db)
        val source = links.choices(2, "at", checkNotNull(db.temporalRecordDao().record("at")).revision).source
        val selected = EventSelection(5, "fall", true)
        links.change(source, selected, links.preview(source, selected))
        val basis = checkNotNull(db.temporalRecordDao().record("at")).basisCode
        records.createOrder("order", Time.Occurrence(basis, Phase.AFTER), Time.Occurrence("basis-later", Phase.BEFORE))
    }

    private fun XSSFWorkbook.drop(sheet: String) = removeSheetAt(getSheetIndex(sheet))
    private suspend fun fallYear() = checkNotNull(db.timelineDao().getEventById(5)).year

    @Test fun aRefusedMoveLeavesTheSubjectsDateToo() = runBlocking {
        keepFallBefore1310()
        val result = import(db, exported { it.put("연도", "1320"); it.put(EventSubjectColumn.HEADER, "Victim, Witness") }.also { it.drop("캐릭터 상태변화") })
        assertTrue(result.errors.toString(), result.errors.isEmpty())
        assertEquals(1300, fallYear())
        // The one who already died here stays, and the one named just now dies on the date the event kept.
        assertEquals(mapOf("Victim" to 1300, "Witness" to 1300), deathYears())
        assertEquals(1, result.warnings.count { "원래 날짜를 유지했습니다" in it })
    }

    @Test fun anAcceptedMoveStillTakesTheSubjectAlong() = runBlocking {
        keepFallBefore1310()
        import(db, exported { it.put("연도", "1305") }.also { it.drop("캐릭터 상태변화") })
        assertEquals(1305, fallYear())
        assertEquals(mapOf("Victim" to 1305), deathYears())
    }

    /** The event stays at 1300 because of a stated order, while the file also writes 1320 as the record's own year. */
    @Test fun aDateTheFileStatesItselfWaitsForAnAnswer() = runBlocking {
        keepFallBefore1310()
        val book = exported { it.put("연도", "1320") }
        book.deathRecordSays("1320")
        val question = asked { import(db, book) }.questions.single()
        assertEquals(1300 to mapOf("Victim" to 1300), fallYear() to deathYears())
        assertEquals(listOf("Victim") to LifeDateQuestion.Blocked.ORDER, question.people.map { it.name } to question.moveBlocked)

        import(db, book, answers = LifeDateAnswers(mapOf(question.key to LifeDateChoice.RELEASE)))
        assertEquals(1300 to mapOf("Victim" to 1320), fallYear() to deathYears())
        assertEquals(false, subjects()["Victim"])
    }

    private suspend fun asked(write: suspend () -> Unit): LifeDateUnresolved =
        try { write(); null } catch (e: LifeDateUnresolved) { e } ?: throw AssertionError("imported without asking")

    private fun XSSFWorkbook.deathRecordSays(year: String) {
        val sheet = getSheet("캐릭터 상태변화")
        val rows = (0..sheet.lastRowNum).mapNotNull(sheet::getRow)
        val header = rows.first { row -> row.any { it.toString() == "필드키" } }
        val death = rows.first { row -> row.any { it.toString() == "__death" } }
        for (name in listOf("연도", "새 값")) death.getCell(header.first { it.toString() == name }.columnIndex).setCellValue(year)
    }

    @Test fun anUnansweredFileChangesNothingAtAll() = runBlocking {
        val book = exported().also { it.deathRecordSays("1310") }
        book.getSheet("사건 연표").let { it.put("사건 설명", "Great Fall") }
        val ask = asked { import(db, book) }
        assertEquals("Fall" to 1300, checkNotNull(db.timelineDao().getEventById(5)).let { it.description to it.year })
        assertEquals(mapOf("Victim" to 1300), deathYears())

        import(db, book, answers = LifeDateAnswers(ask.questions.associate { it.key to LifeDateChoice.MOVE_EVENT }))
        assertEquals("Great Fall" to 1310, checkNotNull(db.timelineDao().getEventById(5)).let { it.description to it.year })
        assertEquals(mapOf("Victim" to 1310), deathYears())
    }

    @Test fun keepingLeavesTheFileDateOut() = runBlocking {
        val book = exported().also { it.deathRecordSays("1310") }
        val ask = asked { import(db, book) }
        val result = import(db, book, answers = LifeDateAnswers(ask.questions.associate { it.key to LifeDateChoice.KEEP_DATE }))
        assertEquals(1300 to mapOf("Victim" to 1300), fallYear() to deathYears())
        assertTrue(result.warnings.toString(), result.warnings.none { "Victim" in it && "1310" in it })
    }

    @Test fun anEmptyAppTakesTheFileAndReportsTheDifference() = runBlocking {
        val book = exported().also { it.deathRecordSays("1310") }
        val other = empty()
        try {
            val result = import(other, book)
            assertEquals(mapOf("Victim" to 1310), deathYears(other))
            assertTrue(result.warnings.toString(), result.warnings.any { "Victim" in it && "1300" in it && "1310" in it })
        } finally { other.close() }
    }

    /** 나이 칸과 출생연도 칸이 다 있는 세계관. 파일은 안 고친 짝의 옛 값도 함께 싣고 온다. */
    private suspend fun born() {
        db.novelDao().update(checkNotNull(db.novelDao().getNovelById(10)).copy(standardYear = 1283))
        for ((id, role, value) in listOf(Triple(31L, "birth_year", "1144"), Triple(32L, "age", "139"))) {
            db.fieldDefinitionDao().insert(FieldDefinition(id = id, universeId = 1, key = role, name = role, type = "NUMBER",
                config = """{"semanticRole":"$role"}"""))
            db.characterFieldValueDao().insert(CharacterFieldValue(characterId = 2, fieldDefinitionId = id, value = value))
        }
        db.characterStateChangeDao().insert(CharacterStateChange(characterId = 2, year = 1144, fieldKey = "__birth", newValue = "1144", code = "birth-record"))
        db.timelineDao().insert(TimelineEvent(id = 6, year = 1144, description = "Born", eventType = TimelineEvent.TYPE_BIRTH, universeId = 1, code = "born"))
        db.timelineDao().insertCrossRef(TimelineCharacterCrossRef(6, 2, true))
    }

    private fun XSSFWorkbook.cell(sheet: String, row: String, column: String, value: String) {
        val rows = getSheet(sheet).let { s -> (0..s.lastRowNum).mapNotNull(s::getRow) }
        val header = rows.first { r -> r.any { it.toString() == column } }
        rows.first { r -> r.any { it.toString() == row } }.getCell(header.first { it.toString() == column }.columnIndex).setCellValue(value)
    }

    /** 출생연도 칸, 나이 칸, 출생 이력, 탄생 사건의 해. */
    private suspend fun life() = listOf(
        db.characterFieldValueDao().getValue(2, 31)?.value, db.characterFieldValueDao().getValue(2, 32)?.value,
        db.characterStateChangeDao().getChangesByField(2, "__birth").single().year.toString(), checkNotNull(db.timelineDao().getEventById(6)).year.toString())

    private suspend fun settled(choice: LifeDateChoice, edit: XSSFWorkbook.() -> Unit): List<String?> {
        born()
        val book = exported().apply(edit)
        val ask = asked { import(db, book) }
        assertEquals(listOf("1144", "139", "1144", "1144"), life())
        import(db, book, answers = LifeDateAnswers(ask.questions.associate { it.key to choice }))
        return life()
    }

    @Test fun anUntouchedFileWithAgesChangesNothing() = runBlocking {
        born()
        import(db, exported())
        assertEquals(listOf("1144", "139", "1144", "1144"), life())
    }

    @Test fun anEditedBirthYearLeadsTheAgeLeftInTheFile() = runBlocking {
        assertEquals(listOf("1150", "133", "1150", "1150"), settled(LifeDateChoice.MOVE_EVENT) { cell("World", "Witness", "birth_year", "1150") })
    }

    @Test fun anEditedAgeLeadsTheBirthYearLeftInTheFile() = runBlocking {
        assertEquals(listOf("1153", "130", "1153", "1153"), settled(LifeDateChoice.MOVE_EVENT) { cell("World", "Witness", "age", "130") })
    }

    @Test fun anEditedStandardYearIsAskedAboutLikeInTheApp() = runBlocking {
        assertEquals(listOf("1145", "139", "1145", "1145"), settled(LifeDateChoice.MOVE_EVENT) { cell("작품", "Book", "표준연도", "1284") })
    }

    @Test fun keepingTheBirthYearUnderANewStandardYearCorrectsTheAge() = runBlocking {
        assertEquals(listOf("1144", "140", "1144", "1144"), settled(LifeDateChoice.KEEP_DATE) { cell("작품", "Book", "표준연도", "1284") })
        assertEquals("none", db.characterStateChangeDao().getChangesByField(2, "__std_year_link").single().newValue)
    }

    /** 어느 쪽이 맞는지 파일이 말하지 않으므로 둘 다 적힌 대로 두고, 정합성 검사가 어긋남을 보여준다. */
    @Test fun anAgeAndABirthYearThatDisagreeAreBothKept() = runBlocking {
        assertEquals(listOf("1150", "100", "1150", "1144"), settled(LifeDateChoice.RELEASE) {
            cell("World", "Witness", "birth_year", "1150")
            cell("World", "Witness", "age", "100")
        })
    }
}
