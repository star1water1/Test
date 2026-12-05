package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.*
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.repository.*
import com.novelcharacter.app.util.color.ColorDictionary
import com.novelcharacter.app.util.color.ColorEntry
import com.novelcharacter.app.util.color.ColorPack
import com.novelcharacter.app.util.color.ColorSlotEdits
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CharacterFormSaveTest {
    private lateinit var db: AppDatabase
    private lateinit var saver: CharacterFormSaver
    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java).build()
        val characters = CharacterRepository(db, db.characterDao(), db.characterFieldValueDao(),
            db.characterStateChangeDao(), db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao())
        saver = CharacterFormSaver(db, characters,
            UniverseRepository(db, db.universeDao(), db.fieldDefinitionDao(), db.novelDao()),
            NovelRepository(db, db.novelDao()))
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book"))
        db.fieldDefinitionDao().insert(FieldDefinition(id = 20, universeId = 1, key = "visible", name = "Visible", type = FieldType.TEXT.name))
        db.fieldDefinitionDao().insert(FieldDefinition(id = 21, universeId = 1, key = "hidden", name = "Hidden", type = FieldType.TEXT.name))
        Unit
    }
    @After fun close() { db.close() }

    @Test fun defaultColorSlotPropagationUpdatesSelectedWorldAndItsBackupRestoresValues() = runBlocking {
        fun config(slot: String) = org.json.JSONObject().also {
            ColorFieldConfig(ColorFieldConfig.Mode.SLOTS, listOf(slot)).writeTo(it)
        }.toString()
        db.universeDao().insert(Universe(id = 2, name = "Other", code = "other"))
        db.novelDao().insert(Novel(id = 11, title = "Other Book", universeId = 2, code = "other-book"))
        val templates = DefaultFieldTemplateRepository(db)
        val previous = templates.createAndPlant(DefaultFieldTemplate(
            key = "eye", name = "Eye", type = FieldType.COLOR.name, config = config("left")
        )).template
        val fields = db.fieldDefinitionDao()
        val first = requireNotNull(fields.getFieldByKey(1, "eye"))
        val second = requireNotNull(fields.getFieldByKey(2, "eye"))
        val alice = db.characterDao().insert(Character(name = "Alice", novelId = 10, code = "alice"))
        val bob = db.characterDao().insert(Character(name = "Bob", novelId = 11, code = "bob"))
        val values = db.characterFieldValueDao()
        values.insert(CharacterFieldValue(characterId = alice, fieldDefinitionId = first.id, value = "left: #AABBCC"))
        values.insert(CharacterFieldValue(characterId = bob, fieldDefinitionId = second.id, value = "left: #112233"))

        val intermediate = templates.updateTemplate(
            previous.copy(config = config("side")), ColorSlotEdits(mapOf("left" to "side"), emptySet())
        )
        val next = templates.updateTemplate(
            intermediate.copy(config = config("left eye")), ColorSlotEdits(mapOf("side" to "left eye"), emptySet())
        )
        val reopened = DefaultFieldTemplateRepository(db)
        val plan = reopened.planPropagate(requireNotNull(reopened.getByCode(next.code)))
        assertEquals(1, plan.items.single { it.universeId == 1L }.colorSlots?.renamed)
        assertEquals(1, plan.items.single { it.universeId == 2L }.colorSlots?.renamed)
        assertEquals(1, reopened.applyPropagate(next, plan, setOf(1L)).changed)
        assertFalse(requireNotNull(fields.getFieldById(first.id)).config.contains("_colorSlotTransitions"))
        assertEquals("left eye: #AABBCC", values.getValue(alice, first.id)?.value)
        assertEquals("left: #112233", values.getValue(bob, second.id)?.value)

        val snapshots = db.trashSnapshotDao()
        val backup = snapshots.getByOperation(snapshots.getOperationsOldestFirst().single().opKey, -1).single()
        assertNotNull(TrashRepository(db).restoreSnapshot(backup.id, consentedRevert = true))
        assertEquals(first.config, fields.getFieldById(first.id)?.config)
        assertEquals("left: #AABBCC", values.getValue(alice, first.id)?.value)
    }

    @Test fun colorSlotRenameRejectsStalePreviewAndUpdatesCurrentValueAndHistory() = runBlocking {
        fun config(firstSlot: String) = org.json.JSONObject().also {
            ColorFieldConfig(ColorFieldConfig.Mode.SLOTS, listOf(firstSlot, "tip")).writeTo(it)
        }.toString()
        val field = FieldDefinition(id = 22, universeId = 1, key = "hair", name = "Hair",
            type = FieldType.COLOR.name, config = config("root"))
        db.fieldDefinitionDao().insert(field)
        val characterId = db.characterDao().insert(Character(name = "Alice", novelId = 10, code = "alice"))
        val values = db.characterFieldValueDao()
        values.insert(CharacterFieldValue(characterId = characterId, fieldDefinitionId = field.id, value = "root: #AABBCC, tip: blue"))
        val history = db.characterStateChangeDao()
        history.insert(CharacterStateChange(characterId = characterId, year = 12, fieldKey = field.key, newValue = "root: #DDEEFF"))
        val library = FieldValueLibraryRepository(db)
        val edits = ColorSlotEdits(mapOf("root" to "base"), emptySet())
        val updated = field.copy(config = config("base"))
        val stale = library.previewColorSlotEdit(field, edits)
        assertEquals(2, stale.renamed)
        val current = requireNotNull(values.getValue(characterId, field.id))
        values.update(current.copy(value = "root: #112233, tip: blue"))
        assertFalse(db.withTransaction { library.propagateColorSlotEdit(field, updated, stale) })
        assertEquals("root: #DDEEFF", history.getChangesByFieldKeyForUniverse(1, "hair").single().newValue)

        val fresh = library.previewColorSlotEdit(field, edits)
        db.withTransaction {
            assertTrue(library.propagateColorSlotEdit(field, updated, fresh))
            db.fieldDefinitionDao().update(updated)
        }
        assertEquals("base: #112233, tip: blue", values.getValue(characterId, field.id)?.value)
        assertEquals("base: #DDEEFF", history.getChangesByFieldKeyForUniverse(1, "hair").single().newValue)

        val renamedValue = requireNotNull(values.getValue(characterId, field.id))
        val renamedHistory = history.getChangesByFieldKeyForUniverse(1, "hair").single()
        val restore = listOf(
            ColorSlotEdits.Rewrite("character-of/$characterId", "root: #112233, tip: blue", renamedValue.value),
            ColorSlotEdits.Rewrite("history/${renamedHistory.id}", "root: #DDEEFF", renamedHistory.newValue)
        ).map(ColorSlotEdits.Rewrite::reversed)
        val trash = TrashRepository(db)
        trash.snapshotFieldDefinitions(1, listOf(field), "Hair", mapOf(field.id to restore))
        val snapshots = db.trashSnapshotDao()
        val snapshot = snapshots.getByOperation(snapshots.getOperationsOldestFirst().single().opKey, -1).single()
        history.update(renamedHistory.copy(newValue = "base: #FF0000"))
        assertEquals(TrashRepository.RestoreBlocker.STALE_COLOR_SLOT_VALUES, trash.previewRestore(snapshot.id)?.blocker)
        assertNull(trash.restoreSnapshot(snapshot.id, consentedRevert = true))
        assertEquals(renamedValue.value, values.getValue(characterId, field.id)?.value)
        history.update(renamedHistory)
        // 캐릭터 저장은 값 행을 지우고 새 id로 다시 넣는다 — 백업은 행 id가 아니라 주인으로 대상을 찾아야 한다.
        values.replaceAllByCharacter(characterId, listOf(renamedValue.copy(id = 0)))
        assertTrue(values.getValue(characterId, field.id)!!.id != renamedValue.id)
        assertNull(trash.previewRestore(snapshot.id)?.blocker)
        assertNotNull(trash.restoreSnapshot(snapshot.id, consentedRevert = true))
        assertEquals(field.config, db.fieldDefinitionDao().getFieldById(field.id)?.config)
        assertEquals("root: #112233, tip: blue", values.getValue(characterId, field.id)?.value)
        assertEquals("root: #DDEEFF", history.getChangesByFieldKeyForUniverse(1, "hair").single().newValue)
    }

    @Test fun preservingImportedColorRefreshesTheValueLibrary() = runBlocking {
        val fieldId = 22L
        db.fieldDefinitionDao().insert(FieldDefinition(id = fieldId, universeId = 1, key = "hair", name = "Hair", type = FieldType.COLOR.name))
        val characterId = db.characterDao().insert(Character(name = "Alice", novelId = 10, code = "alice"))
        val original = "Harbor Skylight"
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = characterId, fieldDefinitionId = fieldId, value = original))
        val library = FieldValueLibraryRepository(db)
        db.fieldValueEntryDao().insert(FieldValueEntry(fieldDefinitionId = fieldId, value = original, usageCount = 1))
        assertEquals(1, library.entriesForField(fieldId).single().usageCount)

        val pack = ColorPack("harbor", "Harbor", "", listOf(ColorEntry(0x2E5A9C, original)))
        val dictionary = ColorDictionary(listOf(pack))
        val impact = library.colorPackImpact(dictionary, pack.id)
        assertEquals(1, impact.tokenCount)
        assertTrue(library.preserveColorNamesBeforePackRemoval(dictionary, pack.id, impact))

        assertEquals("#2E5A9C", db.characterFieldValueDao().getValue(characterId, fieldId)?.value)
        assertEquals(mapOf(original to 0, "#2E5A9C" to 1), library.entriesForField(fieldId).associate { it.value to it.usageCount })
    }

    @Test fun failedFieldInsertRollsBackNewCharacterAndAllowsSingleRetry() = runBlocking {
        val character = Character(name = "Alice", novelId = 10, code = "alice")
        try {
            saver.save(character, listOf(CharacterFieldValue(characterId = -1, fieldDefinitionId = 999, value = "bad")),
                listOf("tag"), setOf(20), false, null, false)
            fail("Missing field must reject save")
        } catch (_: android.database.sqlite.SQLiteConstraintException) { }
        assertTrue(db.characterDao().getAllCharactersList().isEmpty())
        assertTrue(db.characterTagDao().getAllTagsList().isEmpty())
        val saved = saver.save(character, listOf(CharacterFieldValue(characterId = -1, fieldDefinitionId = 20, value = "good")),
            listOf("tag"), setOf(20), false, null, false)
        assertEquals(1, db.characterDao().getAllCharactersList().size)
        assertEquals("good", db.characterFieldValueDao().getValuesByCharacterList(saved.id).single().value)
        assertEquals("tag", db.characterTagDao().getAllTagsList().single().tag)
    }

    @Test fun failedTagWriteRollsBackNameAndFields() = runBlocking {
        val id = db.characterDao().insert(Character(name = "Before", novelId = 10, code = "alice"))
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = id, fieldDefinitionId = 20, value = "before"))
        db.characterTagDao().insert(CharacterTag(characterId = id, tag = "before"))
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_tag BEFORE INSERT ON character_tags WHEN NEW.tag = 'reject' BEGIN SELECT RAISE(ABORT, 'tag failure'); END")
        try {
            saver.save(db.characterDao().getCharacterById(id)!!.copy(name = "After"),
                listOf(CharacterFieldValue(characterId = id, fieldDefinitionId = 20, value = "after")),
                listOf("reject"), setOf(20), true, null, false)
            fail("Trigger must reject save")
        } catch (_: android.database.sqlite.SQLiteException) { }
        assertEquals("Before", db.characterDao().getCharacterById(id)!!.name)
        assertEquals("before", db.characterFieldValueDao().getValuesByCharacterList(id).single().value)
        assertEquals("before", db.characterTagDao().getAllTagsList().single().tag)
    }

    @Test fun editingCoveredFieldsPreservesUnrenderedValuesAndStableCode() = runBlocking {
        val id = db.characterDao().insert(Character(name = "Before", novelId = 10, code = "alice"))
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = id, fieldDefinitionId = 20, value = "before"))
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = id, fieldDefinitionId = 21, value = "hidden value"))
        val saved = saver.save(db.characterDao().getCharacterById(id)!!.copy(name = "After"),
            listOf(CharacterFieldValue(characterId = id, fieldDefinitionId = 20, value = "after")),
            listOf("new tag"), setOf(20), true, null, false)
        assertEquals(1, saved.preserved)
        assertEquals("alice", db.characterDao().getCharacterById(id)!!.code)
        assertEquals(mapOf(20L to "after", 21L to "hidden value"),
            db.characterFieldValueDao().getValuesByCharacterList(id).associate { it.fieldDefinitionId to it.value })
    }

    /** 설계 color_owner_override 6-1-1 — 폼 저장이 '새 색'은 넣고 '되돌림'은 지우고 '그대로'는 건드리지 않는다. */
    @Test fun formSaveWritesOwnerColorEditsAndLeavesUntouchedPairs() = runBlocking {
        db.fieldDefinitionDao().insert(FieldDefinition(id = 30, universeId = 1, key = "hair", name = "Hair", type = FieldType.COLOR.name))
        val id = db.characterDao().insert(Character(name = "Ann", novelId = 10, code = "ann"))
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = id, fieldDefinitionId = 30, value = "gold, silver, copper"))
        val dao = db.characterColorOverrideDao()
        fun pair(word: String, color: String) = CharacterColorOverride(characterId = id, fieldDefinitionId = 30, wordKey = word, word = word, colorCode = color)
        dao.upsert(pair("silver", "#C0C0C0"))
        dao.upsert(pair("copper", "#B87333"))   // 폼이 손대지 않은 키 — 다른 화면에서 바꾼 짝이 남아야 한다
        val edits = com.novelcharacter.app.util.color.OwnerColorEdits().apply {
            set(30, "", "gold", "#F4E3A1")
            revert(30, "", "silver")
        }
        saver.save(db.characterDao().getCharacterById(id)!!,
            listOf(CharacterFieldValue(characterId = id, fieldDefinitionId = 30, value = "gold, silver, copper")),
            emptyList(), setOf(30), true, null, false, ownerColors = edits.all())
        assertEquals(mapOf("gold" to "#F4E3A1", "copper" to "#B87333"), dao.getByOwner(id).associate { it.wordKey to it.colorCode })
    }

    @Test fun newCharacterGetsItsOwnerColorsOnSave() = runBlocking {
        db.fieldDefinitionDao().insert(FieldDefinition(id = 30, universeId = 1, key = "hair", name = "Hair", type = FieldType.COLOR.name))
        val edits = com.novelcharacter.app.util.color.OwnerColorEdits().apply { set(30, "", "gold", "#F4E3A1") }
        val saved = saver.save(Character(name = "New", novelId = 10, code = "new"),
            listOf(CharacterFieldValue(characterId = -1, fieldDefinitionId = 30, value = "gold")),
            emptyList(), setOf(30), false, null, false, ownerColors = edits.all())
        assertEquals("#F4E3A1", db.characterColorOverrideDao().get(saved.id, 30, "", "gold")?.colorCode)
    }
}
