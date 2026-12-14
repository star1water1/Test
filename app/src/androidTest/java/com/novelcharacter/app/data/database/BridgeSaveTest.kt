package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterTag
import com.novelcharacter.app.data.model.EventParticipant
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.CharacterFormFields
import com.novelcharacter.app.data.repository.CharacterFormGates
import com.novelcharacter.app.data.repository.CharacterFormSaver
import com.novelcharacter.app.data.repository.CharacterRepository
import com.novelcharacter.app.data.repository.DefaultFieldTemplateRepository
import com.novelcharacter.app.data.repository.FactionRepository
import com.novelcharacter.app.data.repository.FieldValueLibraryRepository
import com.novelcharacter.app.data.repository.LifeDateChoice
import com.novelcharacter.app.data.repository.NovelRepository
import com.novelcharacter.app.data.repository.TimelineEventWriter
import com.novelcharacter.app.data.repository.UniverseRepository
import com.novelcharacter.app.pcbridge.BridgeData
import com.novelcharacter.app.pcbridge.BridgeData.SaveOutcome
import com.novelcharacter.app.ui.common.LifeDateText
import com.novelcharacter.app.util.FormMerge.Conflict
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** PC 폼을 연 뒤 휴대폰에서 같은 캐릭터를 고친 저장. 폼이 손대지 않은 값은 어느 것도 잃지 않는다. */
@RunWith(AndroidJUnit4::class)
class BridgeSaveTest {
    private lateinit var db: AppDatabase
    private lateinit var bridge: BridgeData
    private var hero = 0L

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, AppDatabase::class.java).build()
        val characters = CharacterRepository(db, db.characterDao(), db.characterFieldValueDao(),
            db.characterStateChangeDao(), db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao())
        val universes = UniverseRepository(db, db.universeDao(), db.fieldDefinitionDao(), db.novelDao())
        val novels = NovelRepository(db, db.novelDao())
        bridge = BridgeData(characters, novels, universes, FactionRepository(db),
            CharacterFormGates(db, characters, universes, novels, FieldValueLibraryRepository(db)),
            CharacterFormFields(universes, DefaultFieldTemplateRepository(db)),
            CharacterFormSaver(db, characters, universes, novels), null,
            LifeDateText(InstrumentationRegistry.getInstrumentation().targetContext))
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.universeDao().insert(Universe(id = 2, name = "Other", code = "other"))
        db.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book"))
        db.novelDao().insert(Novel(id = 11, title = "Far", universeId = 2, code = "far"))
        for ((id, world, key) in listOf(Triple(20L, 1L, "hair"), Triple(21L, 1L, "eye"), Triple(22L, 1L, "job"),
            Triple(30L, 2L, "hair"), Triple(31L, 2L, "eye"))) {
            db.fieldDefinitionDao().insert(FieldDefinition(id = id, universeId = world, key = key, name = key, type = FieldType.TEXT.name))
        }
        hero = db.characterDao().insert(Character(name = "Flame", memo = "a\r\nb", novelId = 10, code = "hero"))
        put(20, "gold\nlong"); put(21, "blue")
        db.characterTagDao().insert(CharacterTag(characterId = hero, tag = "mage"))
        Unit
    }

    @After fun close() { db.close() }

    private suspend fun put(field: Long, value: String) =
        db.characterFieldValueDao().upsert(CharacterFieldValue(characterId = hero, fieldDefinitionId = field, value = value))
    private suspend fun values() = db.characterFieldValueDao().getValuesByCharacterList(hero).associate { it.fieldDefinitionId to it.value }
    private suspend fun character() = checkNotNull(db.characterDao().getCharacterById(hero))

    /** 브라우저에 열린 폼. 한 줄 칸은 줄바꿈을 지우고 여러 줄 칸은 한 글자로 바꾼다. */
    private inner class Form(d: JSONObject) {
        private val base = d.getJSONObject("base")
        private val sent = JSONObject().apply {
            for (key in listOf("name", "lastName", "firstName", "anotherName", "tags")) put(key, d.getString(key))
            put("memo", d.getString("memo").replace("\r\n", "\n"))
            put("novelId", d.get("novelId"))
            put("fields", JSONObject().also { out ->
                val fields = d.getJSONArray("fields")
                for (i in 0 until fields.length()) fields.getJSONObject(i).let {
                    out.put(it.getLong("id").toString(), it.getString("value").replace("\n", ""))
                }
            })
        }
        private val shown = JSONObject(sent.toString())

        fun type(key: String, value: Any) = apply { sent.put(key, value) }
        fun type(field: Long, value: String) = apply { sent.getJSONObject("fields").put(field.toString(), value) }
        suspend fun save(resolve: JSONObject = JSONObject()) = bridge.save(hero,
            JSONObject(sent.toString()).put("base", base).put("shown", shown).put("resolve", resolve).toString())
    }

    private suspend fun open() = Form(JSONObject(checkNotNull(bridge.characterJson(hero))))
    private fun answers(conflicts: List<Conflict>, use: (Conflict) -> String) = JSONObject().put("items", JSONArray(conflicts.map {
        JSONObject().put("key", it.key).put("phone", it.now).put("pc", it.sent).put("use", use(it))
    }))
    private fun saved(outcome: SaveOutcome) = outcome as? SaveOutcome.Saved ?: throw AssertionError("$outcome")

    @Test fun onlyWhatThePcEditedIsWritten() = runBlocking {
        val form = open()
        // 폼이 열린 뒤 휴대폰에서 이름·눈 색·태그·이미지를 고쳤다.
        db.characterDao().update(character().copy(name = "Ignis", imagePaths = "[\"/new.png\"]"))
        put(21, "red")
        db.characterTagDao().insert(CharacterTag(characterId = hero, tag = "king"))

        val result = saved(form.type(22, "knight").type("anotherName", "Ember").save())

        assertEquals(3, result.phoneKept)
        assertEquals(setOf("name", "tags", "f:21"), result.differing.toSet())
        // 손대지 않은 원문은 폼을 거치며 달라진 모양(줄바꿈 없는 글)으로 바뀌지 않는다.
        assertEquals(mapOf(20L to "gold\nlong", 21L to "red", 22L to "knight"), values())
        character().let {
            assertEquals(listOf("Ignis", "Ember", "a\r\nb", "[\"/new.png\"]"), listOf(it.name, it.anotherName, it.memo, it.imagePaths))
        }
        assertEquals(setOf("mage", "king"), db.characterTagDao().getTagsByCharacterList(hero).map { it.tag }.toSet())
    }

    @Test fun differentEditsWaitForAChoiceAndNothingIsWrittenMeanwhile() = runBlocking {
        val form = open().type(21, "green").type(22, "knight").type("name", "Blaze")
        put(21, "red")
        db.characterDao().update(character().copy(name = "Ignis", lastName = "Ash"))

        val asked = (form.save() as SaveOutcome.Conflicted).conflicts
        assertEquals(listOf(Conflict("name", "이름", "Ignis (성 Ash)", "Blaze", true), Conflict("f:21", "eye", "red", "green", true)), asked)
        assertEquals(null, values()[22])

        // 묻는 사이 휴대폰의 값이 또 바뀌면 그 항목은 다시 묻는다.
        put(21, "black")
        val again = (form.save(answers(asked) { "pc" }) as SaveOutcome.Conflicted).conflicts
        assertEquals(listOf(Conflict("f:21", "eye", "black", "green", true)), again)

        val result = saved(form.save(answers(listOf(asked[0], again[0])) { if (it.key == "name") "phone" else "pc" }))
        assertEquals(listOf("name"), result.differing)
        assertEquals(mapOf(20L to "gold\nlong", 21L to "green", 22L to "knight"), values())
        assertEquals("Ignis" to "Ash", character().let { it.name to it.lastName })
    }

    @Test fun movingToAnotherWorldCarriesEditsAndASecondSaveLosesNothing() = runBlocking {
        val form = open().type("novelId", 11).type(21, "green")
        assertTrue(form.save() is SaveOutcome.Saved)
        assertEquals(mapOf(30L to "gold\nlong", 31L to "green"), values())

        // 옛 세계관의 칸을 그대로 든 폼으로 한 번 더 저장해도 새 세계관의 값이 지워지지 않는다.
        assertTrue(saved(form.save()).formChanged)
        assertEquals(mapOf(30L to "gold\nlong", 31L to "green"), values())
    }

    @Test fun enteringAWorldFromNoneCarriesTheValues() = runBlocking {
        db.fieldDefinitionDao().insert(FieldDefinition(id = 40, universeId = null, key = "hair", name = "hair", type = FieldType.TEXT.name))
        db.fieldDefinitionDao().insert(FieldDefinition(id = 41, universeId = null, key = "eye", name = "eye", type = FieldType.TEXT.name))
        db.characterDao().update(character().copy(novelId = null))
        db.characterFieldValueDao().replaceAllByCharacter(hero, listOf(40L to "gold", 41L to "blue").map { (id, value) ->
            CharacterFieldValue(characterId = hero, fieldDefinitionId = id, value = value) })
        saved(open().type("novelId", 10).type(41, "green").save())
        // PC에서 고친 칸은 새 값을 쓰고, 옛 값은 지우지 않고 무소속 칸에 보관한다(앱의 이동과 같은 규칙).
        assertEquals(mapOf(20L to "gold", 21L to "green", 41L to "blue"), values())
    }

    @Test fun anEditWithNoPlaceIsAskedAboutInsteadOfDropped() = runBlocking {
        val form = open().type(22, "knight")
        db.characterDao().update(character().copy(novelId = 11))
        db.characterFieldValueDao().replaceAllByCharacter(hero,
            listOf(CharacterFieldValue(characterId = hero, fieldDefinitionId = 30, value = "gold")))
        val asked = (form.save() as SaveOutcome.Conflicted).conflicts
        assertEquals(listOf(Conflict("f:22", "job", "", "knight", false)), asked)
        assertTrue(form.save(answers(asked) { "pc" }) is SaveOutcome.Conflicted)
        saved(form.save(answers(asked) { "phone" }))
        assertEquals(mapOf(30L to "gold"), values())
        assertEquals(11L, character().novelId)
    }

    @Test fun aBirthYearThatLeavesItsEventWaitsForAChoice() = runBlocking {
        db.fieldDefinitionDao().insert(FieldDefinition(id = 23, universeId = 1, key = "birth", name = "birth",
            type = FieldType.NUMBER.name, config = """{"semanticRole":"birth_year"}"""))
        val characters = CharacterRepository(db, db.characterDao(), db.characterFieldValueDao(),
            db.characterStateChangeDao(), db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao())
        val event = TimelineEventWriter(db, characters, UniverseRepository(db, db.universeDao(), db.fieldDefinitionDao(), db.novelDao()),
            NovelRepository(db, db.novelDao())).save(TimelineEventWriter.Draft(
            TimelineEvent(year = 1144, description = "Born", eventType = TimelineEvent.TYPE_BIRTH, universeId = 1, code = "born"),
            listOf(EventParticipant(hero, true)), listOf(10))).eventId
        suspend fun eventYear() = checkNotNull(db.timelineDao().getEventById(event)).year
        assertEquals("1144", values()[23])

        val form = open().type(23, "1145").type(22, "knight")
        val asked = form.save() as SaveOutcome.LifeDates
        assertEquals(listOf("1144", null), listOf(values()[23], values()[22]))
        val question = asked.questions.single()
        val key = question.key
        assertTrue(asked.text.people(question), "1145" in asked.text.people(question))

        // 모르는 답은 고르지 않은 것과 같다.
        assertTrue(form.save(JSONObject().put("lifeDates", JSONObject().put(key, "WHATEVER"))) is SaveOutcome.LifeDates)
        assertEquals(1144, eventYear())

        saved(form.save(JSONObject().put("lifeDates", JSONObject().put(key, LifeDateChoice.MOVE_EVENT.name))))
        assertEquals(listOf("1145", "knight"), listOf(values()[23], values()[22]))
        assertEquals(1145, eventYear())
    }

    @Test fun aFormWithoutItsOpeningStateIsRefused() = runBlocking {
        assertEquals(SaveOutcome.BadBody("base"), bridge.save(hero, """{"name":"X","fields":{}}"""))
        assertEquals("Flame", character().name)
    }
}
