package com.novelcharacter.app.data.database

import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.ai.CharacterFieldAiSuggester
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.repository.ProfileRecordNotes
import com.novelcharacter.app.data.repository.TemporalName
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TemporalSubject
import com.novelcharacter.app.share.CharacterCardRenderer
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 관계도·AI·공유가 시점 기록을 읽는 두 조회 — 연도별 이름과, 프로필 값 옆에 전할 사정. */
@RunWith(AndroidJUnit4::class)
class TemporalConsumerTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase
    private lateinit var repo: TemporalRecordRepository
    private var work = 0L
    private var hero = 0L
    private var rival = 0L
    private var hair = 0L

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        repo = TemporalRecordRepository(db)
        work = db.novelDao().insert(Novel(title = "Work", code = "work", standardYear = 10))
        hero = db.characterDao().insert(Character(name = "Ignis", code = "hero", novelId = work))
        rival = db.characterDao().insert(Character(name = "Rival", code = "rival"))
        hair = db.fieldDefinitionDao().insert(FieldDefinition(universeId = null, key = "hair", name = "Hair", type = "TEXT"))
        repo.applyNovelCalendar(repo.planNovelCalendar(work, CalendarSelection.Create(TemporalCalendar("local", "Local"))))
        repo.registerCalendar(TemporalCalendar("other", "Other"))
    }

    @After fun close() = db.close()

    private fun name(text: String) = Value.Text(TemporalName(text).encode())
    private suspend fun at(code: String, target: Target, year: Int, value: Value, calendar: String = "local") =
        repo.create(code, target, Kind.OBSERVATION, Content(Time.PeriodEnd(calendar, Date(year)), value))
    private suspend fun change(code: String, target: Target, year: Int?, value: Value) =
        repo.create(code, target, Kind.CHANGE, Content(Time.NewOccurrence("$code-when", "local", year?.let(::Date), Phase.AFTER), value))
    private suspend fun notes() = ProfileRecordNotes.of(repo.readProfiles(listOf(hero, rival)).filter { it.target.characterId == hero })

    @Test fun namesFollowEachCharactersOwnCalendar() = runBlocking {
        at("young", Target(hero, TemporalSubject.NAME), 1, name("Flame"))
        change("renamed", Target(hero, TemporalSubject.NAME), 5, name("Ignis"))
        at("stray", Target(rival, TemporalSubject.NAME), 3, name("Nobody"), "other")
        at("withdrawn", Target(hero, TemporalSubject.NAME), 7, name("Wrong"))
        repo.withdraw("withdrawn", 0)

        val names = repo.recordedNames()
        assertEquals(setOf(1, 5), names.years.toSet())
        assertEquals(setOf("local"), names.calendars(listOf(hero, rival)))
        assertEquals(mapOf(hero to null, rival to null), names.at(0))
        assertEquals("Flame", names.at(1)[hero])
        assertEquals("Flame", names.at(4)[hero])
        assertEquals("Ignis", names.at(9)[hero])
        // 작품에 달력이 없으면 어느 해에도 정할 수 없다.
        assertNull(names.at(9)[rival])

        change("someday", Target(hero, TemporalSubject.NAME), null, name("Ash"))
        assertNull(repo.recordedNames().at(9)[hero])
    }

    @Test fun notesSayOnlyWhatTheProfileDoesNotShow() = runBlocking {
        val field = Target(hero, hair)
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = hero, fieldDefinitionId = hair, value = "gold"))
        assertNull(notes().year)

        at("now", field, 8, Value.Text("gold"))
        at("same", Target(hero, TemporalSubject.NAME), 8, name("Ignis"))
        notes().let {
            assertEquals(10, it.year)
            assertNull(it.name)
            assertTrue(it.fields.isEmpty())
        }
        at("later", field, 9, Value.Text("silver"))
        assertEquals("Hair" to "10년 기록은 silver", notes().fields[hair])
        at("clear", field, 10, Value.Clear)
        assertEquals("10년 기록은 비어 있음", notes().fields[hair]?.second)
        repo.withdraw("clear", 0)
        change("someday", field, null, Value.Text("black"))
        val undecided = checkNotNull(notes().fields[hair]).second
        assertTrue(undecided, "확정되지 않음" in undecided && "silver" in undecided && "black" in undecided)
        change("alias", Target(hero, TemporalSubject.NAME), 9, name("Ash"))
        assertEquals("10년 기록은 Ash", notes().name)

        // 추천 대상 필드의 값은 [입력된 필드]에서 빠지지만 그 사정은 남는다.
        val prompt = CharacterFieldAiSuggester.buildUserPrompt(
            CharacterFieldAiSuggester.CharacterAiContext(name = "Ignis", aliases = emptyList(), tags = emptyList(), memo = "",
                filledFields = notes().lines() + ("Hair" to "gold"), imageTags = emptyList(), factions = emptyList(), relationships = emptyList()),
            listOf(CharacterFieldAiSuggester.FieldSpec(key = "hair", name = "Hair", type = FieldType.TEXT, options = emptyList(), isBirthDate = false,
                numberRange = null, currentValue = "gold"))).text
        assertTrue(prompt, "캐릭터명(시점 기록): 10년 기록은 Ash" in prompt && "Hair(시점 기록): $undecided" in prompt)
        assertTrue(prompt, "Hair: gold" !in prompt)

        // 프로필 값은 그대로이고, 카드는 그 아래에 사정을 적는다.
        assertEquals("gold", db.characterFieldValueDao().getValue(hero, hair)?.value)
        val card = CharacterCardRenderer(context).render(
            checkNotNull(db.characterDao().getCharacterById(hero)), db.characterFieldValueDao().getValuesByCharacterList(hero),
            checkNotNull(db.fieldDefinitionDao().getFieldById(hair)).let(::listOf), emptyList(), null,
            CharacterCardRenderer.CardConfig(), notes())
        File(context.getExternalFilesDir(null), "card-records.png").outputStream().use { card.compress(Bitmap.CompressFormat.PNG, 100, it) }
        card.recycle()

        // 기준연도가 없으면 견줄 해가 없다.
        db.novelDao().update(checkNotNull(db.novelDao().getNovelById(work)).copy(standardYear = null))
        assertNull(notes().year)
    }
}
