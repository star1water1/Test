package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.EventParticipant
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.CharacterFormSaver
import com.novelcharacter.app.data.repository.CharacterRepository
import com.novelcharacter.app.data.repository.LifeDateAnswers
import com.novelcharacter.app.data.repository.LifeDateChoice
import com.novelcharacter.app.data.repository.LifeDateGuard
import com.novelcharacter.app.data.repository.LifeDateQuestion
import com.novelcharacter.app.data.repository.LifeDateUnresolved
import com.novelcharacter.app.data.repository.NovelRepository
import com.novelcharacter.app.data.repository.StandardYearChange
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EventSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TimelineEventWriter
import com.novelcharacter.app.data.repository.UniverseRepository
import com.novelcharacter.app.util.SemanticFieldSyncHelper
import com.novelcharacter.app.util.StandardYearLink
import com.novelcharacter.app.util.StandardYearSyncHelper
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 나이·표준연도·출생연도 변경이 당사자인 탄생 사건과 어긋날 때(설계 5.4.1 · T55~T57). */
@RunWith(AndroidJUnit4::class)
class LifeDateOwnershipTest {
    private lateinit var db: AppDatabase
    private lateinit var characters: CharacterRepository
    private lateinit var universes: UniverseRepository
    private lateinit var novels: NovelRepository
    private lateinit var events: TimelineEventWriter
    private lateinit var years: StandardYearChange
    private var hero = 0L
    private var event = 0L

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, AppDatabase::class.java).build()
        characters = CharacterRepository(db, db.characterDao(), db.characterFieldValueDao(),
            db.characterStateChangeDao(), db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao())
        universes = UniverseRepository(db, db.universeDao(), db.fieldDefinitionDao(), db.novelDao())
        novels = NovelRepository(db, db.novelDao())
        events = TimelineEventWriter(db, characters, universes, novels)
        years = StandardYearChange(db, characters, universes, novels)
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book", standardYear = 1283))
        for ((id, role) in mapOf(BIRTH to "birth_year", AGE to "age", DEATH to "death_year")) db.fieldDefinitionDao().insert(
            FieldDefinition(id = id, universeId = 1, key = role, name = role, type = "NUMBER", config = """{"semanticRole":"$role"}"""))
        db.fieldDefinitionDao().insert(FieldDefinition(id = RANK, universeId = 1, key = "rank", name = "rank", type = "TEXT"))
        hero = person("Hero")
        event = born("Born", hero)
    }

    @After fun close() = db.close()

    private suspend fun person(name: String, novel: Long? = 10) =
        db.characterDao().insert(Character(name = name, novelId = novel, code = name.lowercase()))

    private suspend fun born(name: String, vararg who: Long, year: Int = 1144, type: String = TimelineEvent.TYPE_BIRTH) =
        events.save(TimelineEventWriter.Draft(
            TimelineEvent(year = year, description = name, eventType = type, universeId = 1, code = name.lowercase()),
            who.map { EventParticipant(it, true) }, listOf(10))).eventId

    private suspend fun recorded(id: Long = hero, key: String = "__birth") =
        db.characterStateChangeDao().getChangesByField(id, key).singleOrNull()?.year
    private suspend fun eventYear(id: Long = event) = checkNotNull(db.timelineDao().getEventById(id)).year
    private suspend fun value(field: Long, id: Long = hero) =
        db.characterFieldValueDao().getValuesByCharacterList(id).firstOrNull { it.fieldDefinitionId == field }?.value
    private suspend fun standardYear() = checkNotNull(novels.getNovelById(10)).standardYear
    private suspend fun subject(id: Long = hero, of: Long = event) =
        events.participants(of).first { it.characterId == id }.isSubject
    private suspend fun unlink(id: Long) = StandardYearSyncHelper(characters, universes).setLinked(id, false)
    private suspend fun linked(id: Long = hero) = !StandardYearLink.isUnlinkedIn(characters.getChangesByCharacterList(id))

    private suspend fun changeYear(to: Int, answers: LifeDateAnswers = LifeDateAnswers()) =
        years.save(checkNotNull(novels.getNovelById(10)).copy(standardYear = to), answers) {}

    private suspend fun asked(write: suspend () -> Unit): LifeDateUnresolved =
        try { write(); null } catch (e: LifeDateUnresolved) { e } ?: throw AssertionError("saved without asking")
    private fun LifeDateUnresolved.all(choice: LifeDateChoice) = LifeDateAnswers(questions.associate { it.key to choice })

    private suspend fun saveForm(
        birth: String? = null, age: String? = null, answers: LifeDateAnswers = LifeDateAnswers(),
        yearChange: CharacterFormSaver.YearChange? = null
    ) = CharacterFormSaver(db, characters, universes, novels).save(checkNotNull(characters.getCharacterById(hero)),
        listOf(CharacterFieldValue(characterId = hero, fieldDefinitionId = BIRTH, value = birth ?: value(BIRTH).orEmpty()),
            CharacterFieldValue(characterId = hero, fieldDefinitionId = AGE, value = age ?: value(AGE).orEmpty())),
        emptyList(), setOf(BIRTH, AGE), updating = true, crossUniverseId = null, leavingUniverse = false,
        answers = answers, yearChange = yearChange)

    /** [who]의 값 하나를 탄생 사건 때의 일로 적는다. */
    private suspend fun recordAtTheBirth(who: Long, code: String = "at"): TemporalRecordRepository {
        val records = TemporalRecordRepository(db)
        records.applyNovelCalendar(records.planNovelCalendar(10, CalendarSelection.Create(TemporalCalendar("clock", "Clock"))))
        records.create(code, Target(who, RANK), Kind.CHANGE,
            Content(Time.NewOccurrence("basis-$code", "clock", Date(1144), Phase.AFTER), Value.Text(code)))
        val links = TemporalEventReferenceRepository(db)
        val source = links.choices(who, code, checkNotNull(db.temporalRecordDao().record(code)).revision).source
        val selected = EventSelection(event, "born", true)
        links.change(source, selected, links.preview(source, selected))
        return records
    }

    private suspend fun recordYear(code: String = "at") =
        db.temporalRecordDao().basis(checkNotNull(db.temporalRecordDao().record(code)).basisCode)?.year

    // ───────── T55 ─────────

    @Test fun anUnansweredStandardYearChangeSavesNothing() = runBlocking {
        val before = value(AGE) to value(BIRTH)
        val question = asked { changeYear(1284) }.questions.single()
        assertEquals(1283, standardYear())
        assertEquals(1144 to 1144, recorded() to eventYear())
        assertEquals(before, value(AGE) to value(BIRTH))
        assertEquals("139" to "1144", before)
        assertEquals(listOf("Hero"), question.people.map { it.name })
        assertEquals(1144 to 1145, question.people.single().let { it.before?.year to it.after.year })
        assertEquals(1145, question.events.single().to.year)
        assertEquals(140, question.people.single().keptAge)
    }

    @Test fun movingTheEventCarriesEverythingThatFollowsIt() = runBlocking {
        val witness = person("Witness")
        val twin = person("Twin")
        // 표준연도를 따르지 않는 쌍둥이는 스스로 움직이지 않고 사건을 따라간다.
        unlink(twin)
        twins(twin)
        recordAtTheBirth(witness)

        val ask = asked { changeYear(1284) }
        val question = ask.questions.single()
        assertEquals(listOf("Twin"), question.followers)
        assertEquals(1 to listOf("Witness"), question.records to question.recordPeople)

        changeYear(1284, ask.all(LifeDateChoice.MOVE_EVENT))
        assertEquals(1284, standardYear())
        assertEquals(listOf(1145, 1145, 1145), listOf(eventYear(), recorded(), recorded(twin)))
        assertEquals("1145" to "139", value(BIRTH) to value(AGE))
        assertEquals(1145, recordYear())
        assertTrue(linked())
    }

    private suspend fun twins(twin: Long) {
        val row = checkNotNull(db.timelineDao().getEventById(event))
        events.save(TimelineEventWriter.Draft(row, listOf(EventParticipant(hero, true), EventParticipant(twin, true)), listOf(10)))
    }

    // ───────── T56 ─────────

    @Test fun releasingKeepsTheEventAndTheOthersOnIt() = runBlocking {
        val witness = person("Witness")
        val twin = person("Twin")
        unlink(twin)
        twins(twin)
        recordAtTheBirth(witness)

        changeYear(1284, asked { changeYear(1284) }.all(LifeDateChoice.RELEASE))
        assertEquals("139" to "1145", value(AGE) to value(BIRTH))
        assertEquals(1144, eventYear())
        assertEquals(false, subject())
        assertEquals(true, subject(twin))
        assertEquals(1144, recorded(twin))
        assertEquals(1144, recordYear())

        // 이제 이 사건은 이 인물의 날짜를 정하지 않으므로 다음 변경은 묻지 않는다.
        changeYear(1285)
        assertEquals(1146 to 1144, recorded() to eventYear())
    }

    // ───────── T57 ─────────

    @Test fun keepingTheBirthYearRecalculatesTheAgeAndStopsFollowing() = runBlocking {
        val other = person("Other")
        born("OtherBorn", other, year = 1200)
        val ask = asked { changeYear(1284) }
        assertEquals(2, ask.questions.size)
        val answers = LifeDateAnswers(ask.questions.associate {
            it.key to if (it.people.single().characterId == hero) LifeDateChoice.KEEP_DATE else LifeDateChoice.MOVE_EVENT
        })
        assertTrue(ask.questions.all { it.people.single().unlinks })
        changeYear(1284, answers)
        assertEquals(1284, standardYear())
        assertEquals("140" to "1144", value(AGE) to value(BIRTH))
        assertEquals(1144 to 1144, recorded() to eventYear())
        assertFalse(linked())
        assertTrue(linked(other))
        assertEquals("83" to 1201, value(AGE, other) to recorded(other))
    }

    @Test fun theWorldRuleKeepsEveryBirthAndTellsHowManyOthersItTouches() = runBlocking {
        db.novelDao().insert(Novel(id = 11, title = "Sequel", universeId = 1, code = "sequel", standardYear = 1300))
        val other = person("Other", 11)
        saveBirthOf(other, 1250)
        val offer = checkNotNull(asked { changeYear(1284) }.ruleOffer)
        assertEquals(Triple("World", 1, 1), Triple(offer.scope, offer.cast, offer.others))

        changeYear(1284, LifeDateAnswers(keepBirthRule = true))
        assertEquals("140" to "1144", value(AGE) to value(BIRTH))
        assertEquals(1144, eventYear())
        assertTrue(linked())
        assertEquals(StandardYearLink.RULE_BIRTH_ANCHOR, StandardYearLink.ruleOf(checkNotNull(db.fieldDefinitionDao().getFieldById(AGE)).config))
        // 규칙이 바뀌었으니 다음 변경은 묻지 않고 나이만 다시 셈한다.
        changeYear(1290)
        assertEquals("146" to 1144, value(AGE) to recorded())
    }

    private suspend fun saveBirthOf(id: Long, year: Int) {
        characters.insertStateChange(CharacterStateChange(characterId = id, year = year, fieldKey = "__birth", newValue = "$year", code = "b$id"))
    }

    @Test fun aFailureAfterTheAnswerUndoesEverything() = runBlocking {
        val answers = asked { changeYear(1284) }.all(LifeDateChoice.MOVE_EVENT)
        val failure = runCatching {
            db.withTransaction { changeYear(1284, answers); error("disk full") }
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(listOf(1283, 1144, 1144), listOf(standardYear(), recorded(), eventYear()))
    }

    // ───────── 다른 입구 ─────────

    @Test fun anAgeTypedInTheFormAsksTheSameQuestion() = runBlocking {
        val ask = asked { saveForm(age = "138", birth = "1145") }
        assertNull(ask.ruleOffer)
        assertFalse(ask.questions.single().people.single().unlinks)
        assertEquals("139" to 1144, value(AGE) to recorded())

        saveForm(age = "138", birth = "1145", answers = ask.all(LifeDateChoice.MOVE_EVENT))
        assertEquals(listOf(1145, 1145), listOf(recorded(), eventYear()))
        assertEquals("138" to "1145", value(AGE) to value(BIRTH))
    }

    @Test fun keepingInTheFormPutsTheAgeBack() = runBlocking {
        val answers = asked { saveForm(birth = "1150", age = "133") }.all(LifeDateChoice.KEEP_DATE)
        saveForm(birth = "1150", age = "133", answers = answers)
        assertEquals(listOf(1144, 1144), listOf(recorded(), eventYear()))
        assertEquals("139" to "1144", value(AGE) to value(BIRTH))
        assertTrue(linked())
    }

    @Test fun theFormCanMoveTheStandardYearInTheSameSave() = runBlocking {
        val other = person("Other")
        born("OtherBorn", other, year = 1200)
        val change = CharacterFormSaver.YearChange(10, 1284)
        val ask = asked { saveForm(age = "140", birth = "1144", yearChange = change) }
        // 폼의 주인은 출생연도를 지켰다. 어긋나는 사람은 나이를 지키는 다른 출연자뿐이다.
        assertEquals(listOf("Other"), ask.questions.single().people.map { it.name })
        assertEquals(1283 to "139", standardYear() to value(AGE))
        saveForm(age = "140", birth = "1144", yearChange = change, answers = ask.all(LifeDateChoice.RELEASE))
        assertEquals(listOf(1284, 1144, 1201), listOf(standardYear(), recorded(), recorded(other)))
        assertEquals("140", value(AGE))
    }

    /** 일괄 편집과 AI 적용은 칸 하나만 고친다. 짝의 옛 값이 방금 적은 값을 되덮지 않는다. */
    @Test fun oneEditedCellLeadsItsPartner() = runBlocking {
        val guard = LifeDateGuard(db, characters, universes, novels)
        suspend fun write(field: Long, text: String, answers: LifeDateAnswers) = guard.run(listOf(hero), answers) {
            characters.batchSetFieldValue(listOf(hero), field, text)
            SemanticFieldSyncHelper(characters, universes, novels).syncFieldToStateChange(
                hero, universes.getFieldsForCharacterScope(1), characters.getValuesByCharacterList(hero), editedFieldId = field)
        }
        suspend fun edit(field: Long, text: String) =
            write(field, text, asked { write(field, text, LifeDateAnswers()) }.all(LifeDateChoice.MOVE_EVENT))
        edit(BIRTH, "1150")
        assertEquals(listOf("1150", "133", 1150, 1150), listOf(value(BIRTH), value(AGE), recorded(), eventYear()))
        edit(AGE, "100")
        assertEquals(listOf("1183", "100", 1183, 1183), listOf(value(BIRTH), value(AGE), recorded(), eventYear()))
    }

    @Test fun aStateChangeAndADeathAreJudgedTheSameWay() = runBlocking {
        val grave = born("Died", hero, year = 1200, type = TimelineEvent.TYPE_DEATH)
        val guard = LifeDateGuard(db, characters, universes, novels)
        suspend fun die(answers: LifeDateAnswers) = guard.run(listOf(hero), answers) {
            val row = db.characterStateChangeDao().getChangesByField(hero, "__death").single().copy(year = 1210, newValue = "1210")
            characters.updateStateChange(row)
            SemanticFieldSyncHelper(characters, universes, novels)
                .syncStateChangeToField(hero, universes.getFieldsForCharacterScope(1), row)
        }
        val ask = asked { die(LifeDateAnswers()) }
        assertFalse(ask.questions.single().birth)
        assertEquals(1200, recorded(key = "__death"))
        die(ask.all(LifeDateChoice.MOVE_EVENT))
        assertEquals(listOf(1210, 1210), listOf(recorded(key = "__death"), eventYear(grave)))
        assertEquals("1210", value(DEATH))
        assertEquals(1144, eventYear())
    }

    @Test fun twoPeopleCannotPullOneEventToTwoDates() = runBlocking {
        val twin = person("Twin")
        twins(twin)
        // 쌍둥이의 나이를 하나 다르게 적어 두면 표준연도 변경이 두 사람을 서로 다른 해로 보낸다.
        db.characterFieldValueDao().upsert(checkNotNull(db.characterFieldValueDao().getValuesByCharacterList(twin)
            .first { it.fieldDefinitionId == AGE }).copy(value = "130"))
        val ask = asked { changeYear(1284) }
        val question = ask.questions.single()
        assertEquals(LifeDateQuestion.Blocked.DIFFERENT_DATES, question.moveBlocked)
        assertEquals(setOf("Hero", "Twin"), question.people.map { it.name }.toSet())
        asked { changeYear(1284, ask.all(LifeDateChoice.MOVE_EVENT)) }
        assertEquals(1283, standardYear())
        changeYear(1284, ask.all(LifeDateChoice.KEEP_DATE))
        assertEquals(listOf(1144, 1144, 1144), listOf(recorded(), recorded(twin), eventYear()))
    }

    @Test fun aMoveThatBreaksAStatedOrderIsNotOffered() = runBlocking {
        val witness = person("Witness")
        val records = recordAtTheBirth(witness)
        records.create("later", Target(witness, RANK), Kind.CHANGE,
            Content(Time.NewOccurrence("basis-later", "clock", Date(1146), Phase.AFTER), Value.Text("later")))
        val basis = checkNotNull(db.temporalRecordDao().record("at")).basisCode
        records.createOrder("order", Time.Occurrence(basis, Phase.AFTER), Time.Occurrence("basis-later", Phase.BEFORE))
        assertNull(asked { changeYear(1284) }.questions.single().moveBlocked)
        val ask = asked { changeYear(1290) }
        assertEquals(LifeDateQuestion.Blocked.ORDER, ask.questions.single().moveBlocked)
        changeYear(1290, ask.all(LifeDateChoice.RELEASE))
        assertEquals(1144 to 1151, eventYear() to recorded())
    }

    @Test fun datesThatAlreadyDifferedAreNotAskedAbout() = runBlocking {
        val row = db.characterStateChangeDao().getChangesByField(hero, "__birth").single()
        characters.updateStateChange(row.copy(year = 1140, newValue = "1140"))
        changeYear(1284)
        assertEquals(1284 to 1144, standardYear() to eventYear())
    }

    /** 쌍둥이에게는 원래 날짜가 다른 탄생 사건이 하나 더 있다. 날짜를 정하지 않던 그 사건은 끌려가지 않는다. */
    @Test fun aFollowersEventThatAlreadyDifferedStaysWhereItIs() = runBlocking {
        val twin = person("Twin")
        unlink(twin)
        twins(twin)
        val legend = born("Legend", twin, year = 1200)
        db.characterStateChangeDao().getChangesByField(twin, "__birth").single()
            .let { characters.updateStateChange(it.copy(year = 1144, newValue = "1144")) }
        val ask = asked { changeYear(1284) }
        assertEquals(listOf("Born"), ask.questions.single().events.map { it.title })
        changeYear(1284, ask.all(LifeDateChoice.MOVE_EVENT))
        assertEquals(listOf(1145, 1145, 1200), listOf(eventYear(), recorded(twin), eventYear(legend)))
    }

    @Test fun anEarlierAnswerDoesNotApplyToANewQuestion() = runBlocking {
        val answers = asked { changeYear(1284) }.all(LifeDateChoice.MOVE_EVENT)
        asked { changeYear(1290, answers) }
        assertEquals(1283 to 1144, standardYear() to eventYear())
    }

    private companion object {
        const val BIRTH = 20L
        const val AGE = 21L
        const val DEATH = 22L
        const val RANK = 23L
    }
}
