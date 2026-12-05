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
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.CharacterRepository
import com.novelcharacter.app.data.repository.FieldValueLibraryRepository
import com.novelcharacter.app.data.repository.TrashRepository
import com.novelcharacter.app.util.color.ColorDictionary
import com.novelcharacter.app.util.color.ColorEntry
import com.novelcharacter.app.util.color.ColorPack
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2c — 세계관 이동·원본 되돌리기·사전 묶음 삭제에서 캐릭터의 색을 잃지 않는다
 * (설계 docs/color_owner_override_design_2026-12.md 4장 표·4-4·5장).
 */
@RunWith(AndroidJUnit4::class)
class ColorOverrideMoveRevertTest {
    private lateinit var db: AppDatabase
    private lateinit var characters: CharacterRepository

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, AppDatabase::class.java
        ).build()
        characters = CharacterRepository(
            db, db.characterDao(), db.characterFieldValueDao(),
            db.characterStateChangeDao(), db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao()
        )
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.universeDao().insert(Universe(id = 2, name = "Other", code = "other"))
        db.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book"))
        db.novelDao().insert(Novel(id = 11, title = "Other Book", universeId = 2, code = "other-book"))
        fun color(id: Long, universe: Long, key: String) =
            FieldDefinition(id = id, universeId = universe, key = key, name = key, type = FieldType.COLOR.name)
        db.fieldDefinitionDao().insert(color(30, 1, "hair"))
        db.fieldDefinitionDao().insert(color(31, 1, "eye"))     // 세계관 2에는 대응 필드가 없다
        db.fieldDefinitionDao().insert(color(40, 2, "hair"))
        db.characterDao().insert(Character(id = 100, name = "Ann", novelId = 10, code = "ann"))
        Unit
    }

    @After fun close() = db.close()

    private suspend fun pair(field: Long, word: String, color: String) = db.characterColorOverrideDao().upsert(
        CharacterColorOverride(characterId = 100, fieldDefinitionId = field, wordKey = word, word = word, colorCode = color)
    )

    private suspend fun colors(): Map<String, String> =
        db.characterColorOverrideDao().getByOwner(100).associate { "${it.fieldDefinitionId}/${it.wordKey}" to it.colorCode }

    private fun backups(): List<Long> =
        db.openHelper.readableDatabase.query("SELECT id FROM trash_snapshots ORDER BY id").use {
            val ids = ArrayList<Long>(); while (it.moveToNext()) ids.add(it.getLong(0)); ids
        }

    @Test fun universeMoveCarriesPairsAndRevertBringsTheOldOnesBackAndBackAgain() = runBlocking {
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = 100, fieldDefinitionId = 30, value = "gold"))
        pair(30, "gold", "#F4E3A1")
        pair(31, "blue", "#2255AA")   // 대응 필드가 없는 쉬는 짝 → 제거되고 백업에 담긴다

        characters.migrateCharacterToUniverse(db.characterDao().getCharacterById(100)!!, 2)
        db.characterDao().updateNovelIdForIds(listOf(100), 11, System.currentTimeMillis())
        assertEquals(mapOf("40/gold" to "#F4E3A1"), colors())
        val backup = backups().single()

        // 원본 되돌리기: 새 필드의 짝은 지워지고 옛 필드의 짝이 돌아온다.
        assertNotNull(TrashRepository(db).restoreSnapshot(backup, consentedRevert = true))
        assertEquals(mapOf("30/gold" to "#F4E3A1", "31/blue" to "#2255AA"), colors())
        assertEquals("gold", db.characterFieldValueDao().getValue(100, 30)?.value)

        // 되돌리기의 되돌리기: 옛 필드는 다시 "색 없음"으로, 새 필드에 짝이 돌아온다(4-4 rev 8.1).
        val again = backups().single()
        assertNotNull(TrashRepository(db).restoreSnapshot(again, consentedRevert = true))
        assertEquals(mapOf("40/gold" to "#F4E3A1"), colors())
    }

    @Test fun revertLeavesPairsOutsideItsFieldScopeAlone() = runBlocking {
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = 100, fieldDefinitionId = 30, value = "gold"))
        pair(30, "gold", "#F4E3A1")
        pair(31, "blue", "#2255AA")
        characters.migrateCharacterToUniverse(db.characterDao().getCharacterById(100)!!, 2)
        // 백업 뒤 사용자가 범위 밖 필드에 붙인 색 — 되돌리기가 지우지 않는다.
        db.fieldDefinitionDao().insert(
            FieldDefinition(id = 41, universeId = 2, key = "skin", name = "skin", type = FieldType.COLOR.name)
        )
        pair(41, "tan", "#D2B48C")
        assertNotNull(TrashRepository(db).restoreSnapshot(backups().single(), consentedRevert = true))
        assertEquals(
            mapOf("30/gold" to "#F4E3A1", "31/blue" to "#2255AA", "41/tan" to "#D2B48C"),
            colors()
        )
    }

    @Test fun packRemovalKeepsTheWordWhenTheCharacterHasItsOwnColor() = runBlocking {
        val word = "Harbor Skylight"
        db.characterDao().insert(Character(id = 101, name = "Bob", novelId = 10, code = "bob"))
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = 100, fieldDefinitionId = 30, value = word))
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = 101, fieldDefinitionId = 30, value = word))
        pair(30, word, "#B8322A")
        val pack = ColorPack("harbor", "Harbor", "", listOf(ColorEntry(0x2E5A9C, word)))
        val dictionary = ColorDictionary(listOf(pack))
        val library = FieldValueLibraryRepository(db)
        val impact = library.colorPackImpact(dictionary, pack.id)
        assertEquals("짝 없는 Bob만 영향", 1, impact.tokenCount)
        assertTrue(library.preserveColorNamesBeforePackRemoval(dictionary, pack.id, impact))
        assertEquals(word, db.characterFieldValueDao().getValue(100, 30)?.value)
        assertEquals("#2E5A9C", db.characterFieldValueDao().getValue(101, 30)?.value)
    }
}
