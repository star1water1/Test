package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterColorOverride
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.DefaultFieldTemplate
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.DefaultFieldTemplateRepository
import com.novelcharacter.app.data.repository.FieldValueLibraryRepository
import com.novelcharacter.app.data.repository.TrashRepository
import com.novelcharacter.app.util.color.ColorSlotEdits
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 칸 이름 바꿈에 주인의 색이 따라가고, 전파 백업으로 되돌리면 짝도 원래대로 돌아온다
 * (설계 docs/color_owner_override_design_2026-12.md 4-1, 12장 2b).
 */
@RunWith(AndroidJUnit4::class)
class ColorOverrideSlotRenameTest {
    private lateinit var db: AppDatabase

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, AppDatabase::class.java
        ).build()
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book"))
        Unit
    }

    @After fun close() = db.close()

    private fun config(vararg slots: String) = org.json.JSONObject().also {
        ColorFieldConfig(ColorFieldConfig.Mode.SLOTS, slots.toList()).writeTo(it)
    }.toString()

    private suspend fun pair(owner: Long, field: Long, slot: String, word: String, color: String) =
        db.characterColorOverrideDao().upsert(
            CharacterColorOverride(characterId = owner, fieldDefinitionId = field, slot = slot, wordKey = word, word = word, colorCode = color)
        )

    private suspend fun colorsOf(owner: Long): Map<String, String> =
        db.characterColorOverrideDao().getByOwner(owner).associate { "${it.slot}/${it.wordKey}" to it.colorCode }

    /** 템플릿 칸 left→side를 세계관 1에 전파 — 바꾸기 전 필드 id를 돌려준다. */
    private suspend fun propagateLeftToSide(prepare: suspend (fieldId: Long, alice: Long) -> Unit): Pair<Long, Long> {
        val templates = DefaultFieldTemplateRepository(db)
        val template = templates.createAndPlant(
            DefaultFieldTemplate(key = "eye", name = "Eye", type = FieldType.COLOR.name, config = config("left"))
        ).template
        val field = requireNotNull(db.fieldDefinitionDao().getFieldByKey(1, "eye"))
        val alice = db.characterDao().insert(Character(name = "Alice", novelId = 10, code = "alice"))
        prepare(field.id, alice)
        val next = templates.updateTemplate(template.copy(config = config("side")), ColorSlotEdits(mapOf("left" to "side"), emptySet()))
        val reopened = DefaultFieldTemplateRepository(db)
        val plan = reopened.planPropagate(requireNotNull(reopened.getByCode(next.code)))
        assertEquals(1, reopened.applyPropagate(next, plan, setOf(1L)).changed)
        return field.id to alice
    }

    private suspend fun backupId(): Long {
        val snapshots = db.trashSnapshotDao()
        return snapshots.getByOperation(snapshots.getOperationsOldestFirst().single().opKey, -1).single().id
    }

    @Test fun propagationMovesPairsAndItsBackupBringsBothBack() = runBlocking {
        // left/gold=빨강(쓰임), side/gold=파랑(쉼). left→side: 빨강이 남는다. 되돌리면 둘 다 원래대로.
        val (fieldId, alice) = propagateLeftToSide { fieldId, alice ->
            db.characterFieldValueDao().insert(CharacterFieldValue(characterId = alice, fieldDefinitionId = fieldId, value = "left: gold"))
            pair(alice, fieldId, "left", "gold", "#FF0000")
            pair(alice, fieldId, "side", "gold", "#0000FF")
            pair(alice, fieldId, "left", "silver", "#C0C0C0")   // 값에 없는 쉬는 짝도 따라간다
        }
        assertEquals("side: gold", db.characterFieldValueDao().getValue(alice, fieldId)?.value)
        assertEquals(mapOf("side/gold" to "#FF0000", "side/silver" to "#C0C0C0"), colorsOf(alice))

        TrashRepository(db).restoreSnapshot(backupId(), consentedRevert = true)
        assertEquals("left: gold", db.characterFieldValueDao().getValue(alice, fieldId)?.value)
        assertEquals(
            mapOf("left/gold" to "#FF0000", "side/gold" to "#0000FF", "left/silver" to "#C0C0C0"),
            colorsOf(alice)
        )
    }

    @Test fun backupDoesNotOverwriteAPairChangedAfterwards() = runBlocking {
        val (fieldId, alice) = propagateLeftToSide { fieldId, alice ->
            db.characterFieldValueDao().insert(CharacterFieldValue(characterId = alice, fieldDefinitionId = fieldId, value = "left: gold"))
            pair(alice, fieldId, "left", "gold", "#FF0000")
        }
        // 바꾼 뒤 사용자가 짝을 고쳤다 — 되돌리기는 낡음으로 멈추고 고친 색을 덮지 않는다.
        pair(alice, fieldId, "side", "gold", "#00FF00")
        val id = backupId()
        runCatching { TrashRepository(db).restoreSnapshot(id, consentedRevert = true) }
        assertEquals(mapOf("side/gold" to "#00FF00"), colorsOf(alice))
        assertEquals("side: gold", db.characterFieldValueDao().getValue(alice, fieldId)?.value)
    }

    @Test fun fieldEditorRenameMovesPairs() = runBlocking {
        val field = FieldDefinition(
            id = 22, universeId = 1, key = "hair", name = "Hair", type = FieldType.COLOR.name, config = config("root", "tip")
        )
        db.fieldDefinitionDao().insert(field)
        val alice = db.characterDao().insert(Character(name = "Alice", novelId = 10, code = "alice"))
        db.characterFieldValueDao().insert(CharacterFieldValue(characterId = alice, fieldDefinitionId = 22, value = "root: gold, tip: gold"))
        pair(alice, 22, "root", "gold", "#111111")
        pair(alice, 22, "tip", "gold", "#222222")
        val library = FieldValueLibraryRepository(db)
        val edits = ColorSlotEdits(mapOf("root" to "base"), emptySet())
        val preview = library.previewColorSlotEdit(field, edits)
        val updated = field.copy(config = config("base", "tip"))
        db.withTransaction {
            assertTrue(library.propagateColorSlotEdit(field, updated, preview))
            db.fieldDefinitionDao().update(updated)
        }
        assertEquals("base: gold, tip: gold", db.characterFieldValueDao().getValue(alice, 22)?.value)
        assertEquals(mapOf("base/gold" to "#111111", "tip/gold" to "#222222"), colorsOf(alice))
    }
}
