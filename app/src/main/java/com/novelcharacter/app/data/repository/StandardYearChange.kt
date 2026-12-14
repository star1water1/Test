package com.novelcharacter.app.data.repository

import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.SemanticRole
import com.novelcharacter.app.util.StandardYearLink
import com.novelcharacter.app.util.StandardYearSyncHelper

/**
 * 작품의 표준연도를 바꾸고 캐스트의 나이·출생연도를 다시 맞추는 한 명령.
 *
 * 작품 편집·연표·캐릭터 폼·도우미 교정이 모두 이것을 쓴다. 작품 저장과 재계산은 한 트랜잭션이고,
 * 옮겨진 출생연도가 탄생 사건과 어긋나면 [LifeDateGuard]가 답을 받을 때까지 아무것도 저장하지 않는다.
 */
class StandardYearChange(
    private val db: AppDatabase,
    private val characters: CharacterRepository,
    private val universes: UniverseRepository,
    private val novels: NovelRepository
) {
    private val guard = LifeDateGuard(db, characters, universes, novels)

    /** @param write 작품 행과 함께 저장할 것. 작품 행을 먼저 적은 뒤 돈다. */
    suspend fun <T> save(novel: Novel, answers: LifeDateAnswers, write: suspend () -> T): T = guard.run(
        castOf(novel.id), answers, unlinksWhenKept = { true }, ruleOffer = { ruleOffer(novel, answers) }
    ) {
        novels.updateNovel(novel)
        val result = write()
        recalculate(novel, answers)
        result
    }

    /** 이미 열린 [LifeDateGuard.run] 안에서 쓴다. */
    internal suspend fun write(novelId: Long, year: Int, answers: LifeDateAnswers) {
        val novel = novels.getNovelById(novelId)?.copy(standardYear = year) ?: return
        novels.updateNovel(novel)
        recalculate(novel, answers)
    }

    internal suspend fun castOf(novelId: Long): List<Long> = characters.getCharactersByNovelList(novelId).map { it.id }

    /** 규칙을 이미 골랐거나 나이를 지키는 규칙이 아니면 권할 것이 없다. */
    internal suspend fun ruleOffer(novel: Novel, answers: LifeDateAnswers): BirthRuleOffer? {
        if (answers.keepBirthRule) return null
        val age = ageField(novel) ?: return null
        if (StandardYearLink.ruleOf(age.config) != StandardYearLink.RULE_AGE_ANCHOR) return null
        val scope = novel.universeId
        val siblings = novels.getAllNovelsList().filter { it.universeId == scope && it.standardYear != null }
        val (here, elsewhere) = siblings.partition { it.id == novel.id }
        return BirthRuleOffer(
            scope?.let { universes.getUniverseById(it)?.name }, followers(here), followers(elsewhere)
        )
    }

    private suspend fun recalculate(novel: Novel, answers: LifeDateAnswers) {
        if (answers.keepBirthRule) ageField(novel)?.let {
            universes.updateField(it.copy(config = StandardYearLink.withRule(it.config, StandardYearLink.RULE_BIRTH_ANCHOR)))
        }
        StandardYearSyncHelper(characters, universes).recalculate(novel)
    }

    private suspend fun ageField(novel: Novel): FieldDefinition? =
        universes.getFieldsForCharacterScope(novel.universeId).find { SemanticRole.fromConfig(it.config) == SemanticRole.AGE }

    /** 표준연도를 따라 나이가 움직일 인물 — 연동이 켜져 있고 출생연도를 아는 사람만. */
    private suspend fun followers(novels: List<Novel>): Int {
        val ids = novels.flatMap { castOf(it.id) }
        val changes = characters.getChangesForCharacters(ids).groupBy { it.characterId }
        return ids.count { id ->
            val own = changes[id].orEmpty()
            !StandardYearLink.isUnlinkedIn(own) && own.any { it.fieldKey == CharacterStateChange.KEY_BIRTH && it.year != 0 }
        }
    }
}
