package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.EventParticipant
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.CharacterRepository
import com.novelcharacter.app.data.repository.NovelRepository
import com.novelcharacter.app.data.repository.TimelineEventWriter
import com.novelcharacter.app.data.repository.TimelineEventWriter.Draft
import com.novelcharacter.app.data.repository.TimelineEventWriter.Shift
import com.novelcharacter.app.data.repository.TrashRepository
import com.novelcharacter.app.data.repository.UniverseRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineEventWriterTest {
    private lateinit var db: AppDatabase
    private lateinit var writer: TimelineEventWriter
    private var victim = 0L
    private var witness = 0L
    private val roles = mapOf(20L to "birth_year", 21L to "death_year", 22L to "alive", 23L to "age", 24L to "death_age", 25L to "birth_date")

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, AppDatabase::class.java).build()
        val characters = CharacterRepository(db, db.characterDao(), db.characterFieldValueDao(),
            db.characterStateChangeDao(), db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao())
        writer = TimelineEventWriter(db, characters,
            UniverseRepository(db, db.universeDao(), db.fieldDefinitionDao(), db.novelDao()), NovelRepository(db, db.novelDao()))
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book", standardYear = 1350))
        for ((id, role) in roles) db.fieldDefinitionDao().insert(FieldDefinition(id = id, universeId = 1, key = role, name = role,
            type = "TEXT", config = """{"semanticRole":"$role","aliveValue":"Alive","deadValue":"Dead"}"""))
        victim = db.characterDao().insert(Character(name = "Victim", novelId = 10, code = "victim"))
        witness = db.characterDao().insert(Character(name = "Witness", novelId = 10, code = "witness"))
    }

    @After fun close() = db.close()

    private fun death(year: Int = 1300, month: Int? = 5, day: Int? = 3, id: Long = 0) =
        TimelineEvent(id = id, year = year, month = month, day = day, description = "Fall", eventType = TimelineEvent.TYPE_DEATH,
            universeId = 1, code = "fall")

    private fun people(subject: Boolean? = true) = listOf(EventParticipant(victim, subject), EventParticipant(witness, false))
    private suspend fun recorded(id: Long, key: String = "__death") = db.characterStateChangeDao().getChangesByField(id, key).singleOrNull()
    private suspend fun date(id: Long, key: String = "__death") = recorded(id, key)?.let { Triple(it.year, it.month, it.day) }
    private suspend fun values(id: Long) = db.characterFieldValueDao().getValuesByCharacterList(id)
        .associate { roles.getValue(it.fieldDefinitionId) to it.value }
    private suspend fun save(event: TimelineEvent, shift: Shift? = null) = writer.save(Draft(event, people(), listOf(10)), shift).eventId
    private suspend fun born() {
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = victim, fieldDefinitionId = 20, value = "1270"))
        db.characterStateChangeDao().insert(CharacterStateChange(characterId = victim, year = 1270, fieldKey = "__birth", newValue = "1270"))
    }

    @Test fun onlyTheSubjectTakesTheDateAndFollowsIt() = runBlocking {
        val id = save(death())
        assertEquals(Triple(1300, 5, 3), date(victim))
        assertNull(recorded(witness))
        assertTrue(values(witness).isEmpty())
        assertEquals("1300", values(victim)["death_year"])
        save(death(1310, 6, 1, id))
        assertEquals(Triple(1310, 6, 1), date(victim))
        assertNull(recorded(witness))
    }

    @Test fun aDateTheUserChangedIsAskedAboutAndOtherwiseKept() = runBlocking {
        val id = save(death())
        db.characterStateChangeDao().update(requireNotNull(recorded(victim)).copy(year = 1305, newValue = "1305"))
        assertEquals("문구만 고친 저장은 날짜를 묻지 않는다", emptyList<Any>(), writer.dateConflicts(Draft(death(id = id).copy(description = "Edited"), people())))
        val moved = Draft(death(1320, id = id), people(), listOf(10))
        assertEquals(listOf("Victim"), writer.dateConflicts(moved).map { it.characterName })
        assertEquals(1, writer.save(moved).keptDates)
        assertEquals(1305, date(victim)?.first)
        writer.save(moved.copy(event = death(1330, id = id), adoptDates = setOf(victim)))
        assertEquals(Triple(1330, 5, 3), date(victim))
    }

    @Test fun changingTheTypeOrReleasingASubjectLeavesTheInformation() = runBlocking {
        val id = save(death())
        assertEquals(1, writer.save(Draft(death(id = id).copy(eventType = TimelineEvent.TYPE_NONE), people())).leftInfo)
        assertEquals(Triple(1300, 5, 3), date(victim))
        assertTrue(writer.participants(id).all { it.isSubject == null })
        save(death(id = id))
        assertEquals(1, writer.save(Draft(death(id = id), listOf(EventParticipant(witness, false)))).leftInfo)
        assertEquals(Triple(1300, 5, 3), date(victim))
    }

    @Test fun deletingTheEventKeepsTheInformationUnlessChosen() = runBlocking {
        val id = save(death())
        val event = requireNotNull(db.timelineDao().getEventById(id))
        assertEquals(listOf(victim), writer.lifeInfo(event).map { it.characterId })
        val before = values(victim)
        writer.delete(event)
        assertNull(db.timelineDao().getEventById(id))
        assertEquals(Triple(1300, 5, 3), date(victim))
        assertEquals(before, values(victim))
    }

    @Test fun chosenInformationGoesWithTheEventAndAllOfItComesBack() = runBlocking {
        born()
        val id = save(death())
        val before = values(victim)
        assertTrue(before.keys.containsAll(listOf("birth_year", "death_year", "death_age", "alive")))
        writer.delete(requireNotNull(db.timelineDao().getEventById(id)), setOf(victim, witness))
        assertNull(recorded(victim))
        assertTrue("death_year" !in values(victim))
        assertEquals("1270", values(victim)["birth_year"])

        val result = requireNotNull(TrashRepository(db).restoreSnapshot(db.trashSnapshotDao().latestId()))
        assertEquals(0, result.keptLifeInfo)
        assertEquals(before, values(victim))
        assertEquals(Triple(1300, 5, 3), date(victim))
        val restored = db.timelineDao().getAllEventsList().single()
        assertEquals(mapOf(victim to true, witness to false), writer.participants(restored.id).associate { it.characterId to it.isSubject })
    }

    @Test fun restoringDoesNotOverwriteWhatTheUserWroteAfterwards() = runBlocking {
        val id = save(death())
        writer.delete(requireNotNull(db.timelineDao().getEventById(id)), setOf(victim))
        db.characterStateChangeDao().insert(CharacterStateChange(characterId = victim, year = 1400, fieldKey = "__death", newValue = "1400"))
        val result = requireNotNull(TrashRepository(db).restoreSnapshot(db.trashSnapshotDao().latestId()))
        assertTrue(result.keptLifeInfo > 0)
        assertEquals(1400, date(victim)?.first)
    }

    @Test fun aChainMoveCarriesOtherSubjectsOnly() = runBlocking {
        val first = save(death())
        val birth = TimelineEvent(year = 1305, description = "Birth", eventType = TimelineEvent.TYPE_BIRTH, universeId = 1, code = "birth")
        writer.save(Draft(birth, listOf(EventParticipant(witness, true), EventParticipant(victim, false)), listOf(10)))
        save(death(1310, id = first), Shift(later = true, delta = 10, novelIds = listOf(10), universeId = 1))
        assertEquals(1310, date(victim)?.first)
        assertEquals(1315, date(witness, "__birth")?.first)
        assertNull(recorded(victim, "__birth"))
    }

    @Test fun aFailedSaveLeavesBothSidesUntouched() = runBlocking {
        val id = save(death())
        val broken = Draft(death(1400, id = id), people(), listOf(999_999))
        assertNotNull(runCatching { writer.save(broken) }.exceptionOrNull())
        assertEquals(1300, db.timelineDao().getEventById(id)?.year)
        assertEquals(1300, date(victim)?.first)
    }

    private suspend fun com.novelcharacter.app.data.dao.TrashSnapshotDao.latestId(): Long =
        getByOperation(getOperationsOldestFirst().last().opKey, -1).single().id
}
