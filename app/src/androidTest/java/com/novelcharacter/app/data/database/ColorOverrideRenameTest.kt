package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterColorOverride
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.EventColorOverride
import com.novelcharacter.app.data.model.EventFieldValue
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.FieldValueEntry
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.FieldValueLibraryRepository
import com.novelcharacter.app.data.repository.TrashPayloadCodec
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 값 이름 바꾸기·병합에 주인의 색이 따라간다(설계 docs/color_owner_override_design_2026-12.md 4장·4-2·4-3, 12장 2b).
 */
@RunWith(AndroidJUnit4::class)
class ColorOverrideRenameTest {
    private lateinit var db: AppDatabase
    private lateinit var library: FieldValueLibraryRepository
    private lateinit var hair: FieldDefinition

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, AppDatabase::class.java
        ).build()
        library = FieldValueLibraryRepository(db)
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.fieldDefinitionDao().insert(
            FieldDefinition(
                id = 30, universeId = 1, key = "hair", name = "Hair", type = FieldType.COLOR.name,
                config = """{"color":{"mode":"list"}}"""
            )
        )
        hair = db.fieldDefinitionDao().getFieldById(30)!!
        db.characterDao().insert(Character(id = 100, name = "Ann", code = "ann"))
        db.characterDao().insert(Character(id = 101, name = "Bob", code = "bob"))
        Unit
    }

    @After fun close() = db.close()

    private suspend fun value(characterId: Long, text: String) =
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = characterId, fieldDefinitionId = 30, value = text))

    private suspend fun pair(owner: Long, word: String, color: String) = db.characterColorOverrideDao().upsert(
        CharacterColorOverride(characterId = owner, fieldDefinitionId = 30, wordKey = word, word = word, colorCode = color)
    )

    private suspend fun entry(word: String): FieldValueEntry {
        val id = db.fieldValueEntryDao().insert(FieldValueEntry(fieldDefinitionId = 30, value = word))
        return db.fieldValueEntryDao().getByField(30).single { it.id == id }
    }

    private suspend fun colorsOf(characterId: Long): Map<String, String> =
        db.characterColorOverrideDao().getByOwner(characterId).associate { it.wordKey to it.colorCode }

    private fun editBackups(): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM trash_snapshots").use { it.moveToFirst(); it.getInt(0) }

    @Test fun renameCarriesThePairToTheNewWord() = runBlocking {
        value(100, "gold, silver")
        pair(100, "gold", "#F4E3A1")
        pair(101, "gold", "#B8322A")   // 값에 없는 쉬는 짝도 따라간다
        val result = library.renameValue(hair, entry("gold"), "blond", keepOldAsAlias = true)
        assertTrue(result is FieldValueLibraryRepository.RenameResult.Renamed)
        assertEquals("blond, silver", db.characterFieldValueDao().getValue(100, 30)!!.value)
        assertEquals(mapOf("blond" to "#F4E3A1"), colorsOf(100))
        assertEquals(mapOf("blond" to "#B8322A"), colorsOf(101))
        // 겹침이 없으면 백업도 고지도 없다.
        assertEquals(0, (result as FieldValueLibraryRepository.RenameResult.Renamed).report.colorOverridesCollapsed)
        assertEquals(0, editBackups())
    }

    @Test fun visiblePairWinsOverARestingPairAndTheLoserIsBackedUp() = runBlocking {
        // 금발=노랑(쓰임) + 쉬는 밝은금발=파랑 → 금발을 밝은금발로: 노랑이 남고 파랑은 백업에 들어간다.
        value(100, "gold")
        pair(100, "gold", "#FFFF00")
        pair(100, "light", "#0000FF")
        val result = library.renameValue(hair, entry("gold"), "light", keepOldAsAlias = false)
            as FieldValueLibraryRepository.RenameResult.Renamed
        assertEquals(mapOf("light" to "#FFFF00"), colorsOf(100))
        assertEquals(1, result.report.colorOverridesCollapsed)
        assertEquals(1, editBackups())
        val backup = db.openHelper.readableDatabase.query("SELECT payload FROM trash_snapshots").use {
            it.moveToFirst(); TrashPayloadCodec.decode(it.getString(0))
        }
        assertTrue("진 짝이 백업에 담긴다", backup.contains("#0000FF"))
    }

    @Test fun mergeKeepsTheTargetWordsPairWhenBothAreVisible() = runBlocking {
        value(100, "goldish, gold")
        pair(100, "goldish", "#FFFF00")
        pair(100, "gold", "#0000FF")
        value(101, "goldish")
        pair(101, "goldish", "#B8322A")
        val target = entry("gold")
        val source = entry("goldish")
        val outcome = library.mergeValues(hair, target.id, listOf(source.id))!!
        assertEquals(mapOf("gold" to "#0000FF"), colorsOf(100))
        assertEquals(mapOf("gold" to "#B8322A"), colorsOf(101))
        assertEquals(1, outcome.report.colorOverridesCollapsed)
    }

    @Test fun caseIsNotFoldedOnRename() = runBlocking {
        value(100, "Gold, gold")
        pair(100, "Gold", "#111111")
        pair(100, "gold", "#222222")
        library.renameValue(hair, entry("Gold"), "blond", keepOldAsAlias = false)
        assertEquals("blond, gold", db.characterFieldValueDao().getValue(100, 30)!!.value)
        assertEquals(mapOf("blond" to "#111111", "gold" to "#222222"), colorsOf(100))
    }

    @Test fun eventPairFollowsTheRenameToo() = runBlocking {
        val eventField = FieldDefinition(
            id = 40, universeId = 1, key = "flag", name = "Flag", type = FieldType.COLOR.name,
            entityType = FieldDefinition.ENTITY_EVENT
        )
        db.fieldDefinitionDao().insert(eventField)
        db.timelineDao().insert(TimelineEvent(id = 200, year = 1, description = "battle", universeId = 1, code = "battle"))
        db.eventFieldValueDao().insertAll(listOf(EventFieldValue(eventId = 200, fieldDefinitionId = 40, value = "red")))
        db.eventColorOverrideDao().upsert(
            EventColorOverride(eventId = 200, fieldDefinitionId = 40, wordKey = "red", word = "red", colorCode = "#AA0000")
        )
        val red = db.fieldValueEntryDao().insert(FieldValueEntry(fieldDefinitionId = 40, value = "red"))
        library.renameValue(
            db.fieldDefinitionDao().getFieldById(40)!!,
            db.fieldValueEntryDao().getByField(40).single { it.id == red }, "crimson", keepOldAsAlias = false
        )
        assertEquals(
            listOf("crimson" to "#AA0000"),
            db.eventColorOverrideDao().getByOwner(200).map { it.wordKey to it.colorCode }
        )
    }
}
