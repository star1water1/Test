package com.novelcharacter.app.data.repository

import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterTag
import com.novelcharacter.app.util.SemanticFieldSyncHelper

/**
 * The form's entity, covered fields, semantic values and tags commit together — and only when the birth and death
 * dates they lead to still match the character's events, or the author said what to do ([LifeDateGuard]).
 */
class CharacterFormSaver(
    private val db: AppDatabase,
    private val characters: CharacterRepository,
    private val universes: UniverseRepository,
    private val novels: NovelRepository
) {
    data class Saved(val id: Long, val preserved: Int, val keptGlobal: Int)

    /** 나이와 출생연도를 둘 다 지키려고 이 저장과 함께 바꾸는 작품의 표준연도. */
    data class YearChange(val novelId: Long, val year: Int)

    private val guard = LifeDateGuard(db, characters, universes, novels)
    private val years = StandardYearChange(db, characters, universes, novels)

    suspend fun save(
        character: Character,
        values: List<CharacterFieldValue>,
        tags: List<String>,
        coveredIds: Set<Long>,
        updating: Boolean,
        crossUniverseId: Long?,
        leavingUniverse: Boolean,
        colorNames: Map<Long, Map<String, String>> = emptyMap(),
        /** 폼의 저장 전 짝(설계 color_owner_override 6-1-1) — 값과 같은 트랜잭션에서 적는다. */
        ownerColors: List<com.novelcharacter.app.util.color.OwnerColorEdits.Edit> = emptyList(),
        answers: LifeDateAnswers = LifeDateAnswers(),
        /** 폼의 사망 이력 연동 토글. null이면 바꾸지 않는다. */
        deathLinked: Boolean? = null,
        yearChange: YearChange? = null,
        /** 쓰기 직전에 같은 트랜잭션에서 돈다. 던지면 아무것도 쓰지 않는다. */
        beforeWrite: suspend () -> Unit = {}
    ): Saved {
        val own = listOfNotNull(character.id.takeIf { updating })
        val saved = guard.run(
            own + yearChange?.let { years.castOf(it.novelId) }.orEmpty(), answers,
            // 이 인물의 날짜는 폼에서 고친 것이다. 표준연도가 옮긴 것은 나머지 캐스트뿐이다.
            unlinksWhenKept = { yearChange != null && it != character.id },
            ruleOffer = { yearChange?.let { change -> novels.getNovelById(change.novelId)?.let { years.ruleOffer(it, answers) } } }
        ) {
            beforeWrite()
            yearChange?.let { years.write(it.novelId, it.year, answers) }
            // This synchronizer belongs to this transaction. A shared synchronizer can hold its
            // mutex while waiting for Room, producing the inverse lock order of an atomic form save.
            val semantic = SemanticFieldSyncHelper(characters, universes, novels)
            var preserved = 0
            var keptGlobal = 0
            val id: Long
            val syncedValues: List<CharacterFieldValue>
            val clearable: Set<Long>?
            if (!updating) {
                id = characters.insertCharacter(character)
                syncedValues = values.map { it.copy(characterId = id) }
                characters.saveAllFieldValues(id, syncedValues, runPostCommit = false)
                clearable = null
            } else {
                id = character.id
                when {
                    crossUniverseId != null -> {
                        val counts = characters.updateCharacterAcrossUniverse(character, values, crossUniverseId, runPostCommit = false)
                        keptGlobal = counts.keptGlobalValues
                    }
                    leavingUniverse -> {
                        val counts = characters.updateCharacterLeavingUniverse(character, values, coveredIds, runPostCommit = false)
                        preserved = counts.preserved
                        keptGlobal = counts.kept
                    }
                    else -> preserved = characters.updateCharacterWithFields(character, values, coveredIds, runPostCommit = false)
                }
                val moved = crossUniverseId != null || leavingUniverse
                syncedValues = if (moved) characters.getValuesByCharacterList(id) else values
                clearable = if (moved) null else coveredIds
            }
            val universeId = character.novelId?.let { novels.getNovelById(it)?.universeId }
            semantic.syncFieldToStateChange(id, universeId, syncedValues, clearable)
            deathLinked?.let { linkDeath(semantic, id, universeId, it) }
            characters.replaceAllTagsForCharacter(id, tags.map { CharacterTag(characterId = id, tag = it) })
            if (colorNames.isNotEmpty()) {
                FieldValueLibraryRepository(db).saveColorNames(id, colorNames.filterKeys { it in coveredIds })
            }
            // 짝은 세계관 이동(짝 옮기기)이 끝난 뒤에 적는다 — 폼의 필드 id는 이미 새 세계관의 것이다.
            val ownEdits = ownerColors.filter { it.key.fieldId in coveredIds }
            if (ownEdits.isNotEmpty()) FieldValueLibraryRepository(db).saveCharacterOwnerColors(id, ownEdits)
            Saved(id, preserved, keptGlobal)
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            characters.finishFormSave(saved.id, pruneMoveBackup = updating && crossUniverseId != null)
        }
        return saved
    }

    /** 켬은 다음 동기화가 이력을 세우므로 그 한 번을 여기서 돌린다. 끔은 자동으로 등록한 이력까지 거둔다. */
    private suspend fun linkDeath(semantic: SemanticFieldSyncHelper, id: Long, universeId: Long?, linked: Boolean) {
        val fields = universes.getFieldsForCharacterScope(universeId)
        if (semantic.isDeathWhileAliveLinked(id, fields) == linked) return
        semantic.setDeathWhileAliveLinked(id, linked)
        if (linked) semantic.syncFieldToStateChange(id, fields, characters.getValuesByCharacterList(id))
    }
}
