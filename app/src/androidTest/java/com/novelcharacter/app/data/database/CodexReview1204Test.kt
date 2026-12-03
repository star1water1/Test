package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.*
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.repository.*
import com.novelcharacter.app.util.SemanticFieldSyncHelper
import com.novelcharacter.app.util.color.ColorSlotEdits
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 코덱스 검토(2026.12.04)가 재현한 결함 — 실제 DB 경로로 잠근다. */
@RunWith(AndroidJUnit4::class)
class CodexReview1204Test {
    private lateinit var db: AppDatabase
    private lateinit var characters: CharacterRepository
    private lateinit var universes: UniverseRepository

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java).build()
        characters = CharacterRepository(db, db.characterDao(), db.characterFieldValueDao(),
            db.characterStateChangeDao(), db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao())
        universes = UniverseRepository(db, db.universeDao(), db.fieldDefinitionDao(), db.novelDao())
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book"))
        Unit
    }
    @After fun close() { db.close() }

    /** 1. 전역 구역 색상 필드의 칸 이름 전파가 무소속 캐릭터의 이력까지 바꾼다. */
    @Test fun globalColorSlotRenameAlsoRewritesUnassignedHistory() = runBlocking {
        fun config(slot: String) = org.json.JSONObject().also {
            ColorFieldConfig(ColorFieldConfig.Mode.SLOTS, listOf(slot)).writeTo(it)
        }.toString()
        val field = FieldDefinition(id = 30, universeId = null, key = "hair", name = "Hair",
            type = FieldType.COLOR.name, config = config("root"))
        db.fieldDefinitionDao().insert(field)
        val loner = db.characterDao().insert(Character(name = "Loner", novelId = null, code = "loner"))
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = loner, fieldDefinitionId = field.id, value = "root: #AABBCC"))
        val history = db.characterStateChangeDao()
        history.insert(CharacterStateChange(characterId = loner, year = 5, fieldKey = field.key, newValue = "root: #112233"))

        val library = FieldValueLibraryRepository(db)
        val edits = ColorSlotEdits(mapOf("root" to "base"), emptySet())
        val preview = library.previewColorSlotEdit(field, edits)
        assertEquals(2, preview.renamed)
        val updated = field.copy(config = config("base"))
        db.withTransaction {
            assertTrue(library.propagateColorSlotEdit(field, updated, preview))
            db.fieldDefinitionDao().update(updated)
        }
        assertEquals("base: #AABBCC", db.characterFieldValueDao().getValue(loner, field.id)?.value)
        assertEquals("base: #112233", history.getChangesByFieldKeyForCharacters(listOf(loner), field.key).single().newValue)
    }

    /** 4. 출생 이력을 고치면 사망 기준 나이도 다시 센다 — 출생 100·사망 150·나이 50 → 출생 110이면 40. */
    @Test fun editingBirthHistoryRecomputesDeathAge() = runBlocking {
        fun role(r: SemanticRole) = org.json.JSONObject().put("semanticRole", r.key).toString()
        val fields = db.fieldDefinitionDao()
        fields.insert(FieldDefinition(id = 41, universeId = 1, key = "birth", name = "출생연도", type = FieldType.NUMBER.name, config = role(SemanticRole.BIRTH_YEAR)))
        fields.insert(FieldDefinition(id = 42, universeId = 1, key = "death", name = "사망연도", type = FieldType.NUMBER.name, config = role(SemanticRole.DEATH_YEAR)))
        fields.insert(FieldDefinition(id = 43, universeId = 1, key = "death_age", name = "사망 기준 나이", type = FieldType.NUMBER.name, config = role(SemanticRole.DEATH_AGE)))
        val id = db.characterDao().insert(Character(name = "Elder", novelId = 10, code = "elder"))
        val values = db.characterFieldValueDao()
        values.insert(CharacterFieldValue(characterId = id, fieldDefinitionId = 41, value = "100"))
        values.insert(CharacterFieldValue(characterId = id, fieldDefinitionId = 42, value = "150"))
        values.insert(CharacterFieldValue(characterId = id, fieldDefinitionId = 43, value = "50"))
        val history = db.characterStateChangeDao()
        history.insert(CharacterStateChange(characterId = id, year = 100, fieldKey = CharacterStateChange.KEY_BIRTH, newValue = ""))
        history.insert(CharacterStateChange(characterId = id, year = 150, fieldKey = CharacterStateChange.KEY_DEATH, newValue = ""))

        val edited = CharacterStateChange(characterId = id, year = 110, fieldKey = CharacterStateChange.KEY_BIRTH, newValue = "")
        SemanticFieldSyncHelper(characters, universes).syncStateChangeToField(id, 1L, edited)
        assertEquals("110", values.getValue(id, 41)?.value)
        assertEquals("40", values.getValue(id, 43)?.value)
    }
}
