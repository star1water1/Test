package com.novelcharacter.app.stats

import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterColorOverride
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.ui.stats.StatsDataProvider
import com.novelcharacter.app.util.StatsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 쉬는 캐릭터별 색(설계 docs/color_owner_override_design_2026-12.md 6-4) — 지금 값에 없는 짝만 모으고,
 * 발견 사항 수에는 넣지 않는다.
 */
class RestingColorOverrideTest {
    private val provider = StatsDataProvider()

    private fun snapshot(fieldType: FieldType, overrides: List<CharacterColorOverride>) = StatsSnapshot(
        characters = listOf(Character(id = 100, name = "Ann", novelId = 1)),
        novels = listOf(Novel(id = 1, title = "Book", universeId = 1)),
        universes = listOf(Universe(id = 1, name = "World")),
        events = emptyList(), relationships = emptyList(), relationshipChanges = emptyList(),
        tags = emptyList(), nameBank = emptyList(), stateChanges = emptyList(),
        fieldDefinitions = listOf(FieldDefinition(id = 30, universeId = 1, key = "hair", name = "hair", type = fieldType.name)),
        fieldValues = listOf(CharacterFieldValue(characterId = 100, fieldDefinitionId = 30, value = "Harbor Skylight")),
        crossRefs = emptyList(),
        characterColorOverrides = overrides
    )

    private fun pair(owner: Long, word: String) = CharacterColorOverride(
        characterId = owner, fieldDefinitionId = 30, wordKey = word, word = word, colorCode = "#2E5A9C"
    )

    @Test fun onlyPairsMissingFromTheCurrentValueRest() {
        val s = snapshot(FieldType.COLOR, listOf(pair(100, "Harbor Skylight"), pair(100, "Old Word"), pair(999, "Old Word")))
        val resting = provider.collectRestingColorOverrides(s)
        // 스코프 밖 주인(999)은 이 화면이 말하지 않는다.
        assertEquals(listOf("Old Word"), resting.map { it.word })
        assertEquals("Ann", resting.single().ownerName)
        // 되살아날 수 있는 것이라 발견 사항이 아니다.
        val health = provider.computeDataHealth(s)
        assertEquals(1, health.restingColorOverrides.size)
        assertEquals(provider.computeDataHealth(snapshot(FieldType.COLOR, listOf(pair(100, "Harbor Skylight")))).issueCount, health.issueCount)
    }

    @Test fun aFieldThatIsNoLongerColorRestsAllItsPairs() {
        val resting = provider.collectRestingColorOverrides(snapshot(FieldType.TEXT, listOf(pair(100, "Harbor Skylight"))))
        assertEquals(listOf("Harbor Skylight"), resting.map { it.word })
    }
}
