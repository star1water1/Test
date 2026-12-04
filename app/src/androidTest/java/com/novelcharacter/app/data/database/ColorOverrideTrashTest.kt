package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterColorOverride
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.NovelColorOverride
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.CharacterRepository
import com.novelcharacter.app.data.repository.TrashRepository
import com.novelcharacter.app.data.repository.UniverseRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 주인의 색은 값과 같은 생애를 산다 — 휴지통에 함께 들어가고 함께 돌아온다
 * (설계 docs/color_owner_override_design_2026-12.md 4장, 12장 2단계).
 */
@RunWith(AndroidJUnit4::class)
class ColorOverrideTrashTest {
    private lateinit var db: AppDatabase
    private lateinit var universes: UniverseRepository
    private lateinit var characters: CharacterRepository

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, AppDatabase::class.java
        ).build()
        universes = UniverseRepository(db, db.universeDao(), db.fieldDefinitionDao(), db.novelDao())
        characters = CharacterRepository(
            db, db.characterDao(), db.characterFieldValueDao(),
            db.characterStateChangeDao(), db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao()
        )
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book"))
        db.fieldDefinitionDao().insert(
            FieldDefinition(id = 30, universeId = 1, key = "hair", name = "Hair", type = FieldType.COLOR.name)
        )
        db.fieldDefinitionDao().insert(
            FieldDefinition(
                id = 31, universeId = 1, key = "cover", name = "Cover", type = FieldType.COLOR.name,
                entityType = FieldDefinition.ENTITY_NOVEL
            )
        )
        // 소속 캐릭터(세계관과 함께 지워진다)와 무소속 캐릭터(살아남아 이 필드의 짝을 보관한다).
        db.characterDao().insert(Character(id = 100, name = "Ann", novelId = 10, code = "ann"))
        db.characterDao().insert(Character(id = 101, name = "Bob", novelId = null, code = "bob"))
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = 100, fieldDefinitionId = 30, value = "gold"))
        db.characterColorOverrideDao().upsert(pair(100, "gold", "#F4E3A1"))
        // 쉬는 짝 — 값에 그 말이 없어도 담기고 돌아와야 한다.
        db.characterColorOverrideDao().upsert(pair(100, "silver", "#C0C0C0"))
        db.characterColorOverrideDao().upsert(pair(101, "gold", "#B8322A"))
        db.novelColorOverrideDao().upsert(
            NovelColorOverride(novelId = 10, fieldDefinitionId = 31, wordKey = "sea", word = "sea", colorCode = "#2255AA")
        )
        Unit
    }

    @After fun close() = db.close()

    private fun pair(owner: Long, word: String, color: String) = CharacterColorOverride(
        characterId = owner, fieldDefinitionId = 30, wordKey = word, word = word, colorCode = color
    )

    private suspend fun colorsOf(characterId: Long): Map<String, String> =
        db.characterColorOverrideDao().getByOwner(characterId).associate { it.wordKey to it.colorCode }

    private fun singleOperation(): String =
        db.openHelper.readableDatabase.query("SELECT DISTINCT operationId FROM trash_snapshots").use {
            assertEquals(1, it.count); it.moveToFirst(); it.getString(0)
        }

    @Test fun characterDeleteTakesItsColorsAndRestoreBringsThemBack() = runBlocking {
        characters.deleteCharacter(db.characterDao().getCharacterById(100)!!)
        assertTrue(colorsOf(100).isEmpty())

        val result = TrashRepository(db).restoreOperation(singleOperation())
        assertTrue(result.failed.isEmpty())
        assertEquals(0, result.losses.colorOverrides)
        val revived = db.characterDao().getCharacterByCode("ann")!!
        assertEquals(mapOf("gold" to "#F4E3A1", "silver" to "#C0C0C0"), colorsOf(revived.id))
        // 다른 캐릭터의 같은 말은 건드리지 않았다.
        assertEquals(mapOf("gold" to "#B8322A"), colorsOf(101))
    }

    @Test fun universeDeleteKeepsSurvivorColorsAndRestoreReattachesEverything() = runBlocking {
        universes.deleteUniverse(db.universeDao().getUniverseById(1)!!)
        // 필드가 사라졌으므로 살아남은 무소속 캐릭터의 짝도 CASCADE로 사라졌다.
        assertTrue(colorsOf(101).isEmpty())
        assertEquals(0, db.novelColorOverrideDao().count())

        val result = TrashRepository(db).restoreOperation(singleOperation())
        assertTrue(result.failed.isEmpty())
        assertEquals(0, result.losses.colorOverrides)
        val hair = db.fieldDefinitionDao().getAllFieldsAllTypes().single { it.key == "hair" }
        val ann = db.characterDao().getCharacterByCode("ann")!!
        assertEquals(mapOf("gold" to "#F4E3A1", "silver" to "#C0C0C0"), colorsOf(ann.id))
        assertEquals(mapOf("gold" to "#B8322A"), colorsOf(101))
        assertTrue(db.characterColorOverrideDao().getAll().all { it.fieldDefinitionId == hair.id })
        val book = db.novelDao().getNovelByCode("book")!!
        assertEquals(listOf("#2255AA"), db.novelColorOverrideDao().getByOwner(book.id).map { it.colorCode })
    }

    @Test fun fieldDeleteTakesEveryPairOfThatFieldAndRestoreBringsThemBack() = runBlocking {
        val trash = TrashRepository(db)
        universes.deleteField(db.fieldDefinitionDao().getFieldById(30)!!, trash)
        assertEquals(0, db.characterColorOverrideDao().count())

        val result = TrashRepository(db).restoreOperation(singleOperation())
        assertTrue(result.failed.isEmpty())
        assertEquals(0, result.losses.colorOverrides)
        assertEquals(mapOf("gold" to "#F4E3A1", "silver" to "#C0C0C0"), colorsOf(100))
        assertEquals(mapOf("gold" to "#B8322A"), colorsOf(101))
    }
}
