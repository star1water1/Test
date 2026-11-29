package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.DefaultFieldTemplate
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.SemanticRole

/**
 * **사망 기준 나이 기본 필드의 선언** — 한 자리에 둔다 (2026.11.29 사용자 요청).
 *
 * ## 왜 상수가 아니라 파일인가
 *
 * 이 필드는 **두 길로 사용자에게 간다**:
 *
 * 1. 내장 프리셋([PresetTemplates])으로 — 새 세계관을 프리셋으로 만들 때.
 * 2. 전역 기본 필드 템플릿(B-119)으로 — **이미 쓰고 있는 세계관**에도 심긴다
 *    (사용자 확정 Q3. 심기는 `NovelCharacterApp`의 1회 경로가 부른다).
 *
 * 두 길이 key·이름·타입·config를 각자 적으면 **같은 필드가 경로에 따라 다른 모양으로 생긴다** —
 * 그러면 전역 템플릿의 심기가 프리셋이 심어 둔 필드를 *다른 자리*로 보고 둘째 필드를 만들거나
 * (key가 갈린 경우), 같은 자리를 노려 유니크 제약에 걸린다. 선언을 하나로 두면 그 갈림이
 * 원리적으로 없다(R-45와 같은 근거 — 선언·읽기·쓰기가 갈리면 늘지 않는다).
 */
object DeathAgeDefaultField {

    /** 심는 자리의 key. 세계관을 넘어 **안정**해야 한다 — 통계의 `(key, type)` 머지가 그 위에 선다. */
    const val KEY = "death_age"

    const val NAME = "사망 기준 나이"

    /** 기본 그룹 — 출생연도·나이·생존 여부와 같은 자리에 선다. */
    const val GROUP = "기본 정보"

    /**
     * 목적문 한 줄을 `description`으로 싣는다(R-25) — 필드 설명은 폼·필드 관리가 그대로 보여 준다.
     * 역할 표식은 [SemanticRole.DEATH_AGE]이며, 그것이 파생·정합성 검사를 켜는 유일한 끈이다.
     */
    val CONFIG: String = """{"semanticRole":"${SemanticRole.DEATH_AGE.key}","description":"죽은 시점의 나이. 사망연도·출생연도를 둘 다 적어 두면 저절로 채워집니다"}"""

    /** 프리셋에 실리는 모양 — `universeId`·`displayOrder`는 싣는 쪽이 정한다. */
    fun presetField(): FieldDefinition = FieldDefinition(
        universeId = 0,
        key = KEY,
        name = NAME,
        type = FieldType.NUMBER.name,
        config = CONFIG,
        groupName = GROUP
    )

    /**
     * 전역 기본 필드 템플릿의 모양 — `displayOrder`·`code`는 저장소가 정한다
     * ([com.novelcharacter.app.data.repository.DefaultFieldTemplateRepository.createAndPlant]).
     */
    fun template(): DefaultFieldTemplate = DefaultFieldTemplate(
        key = KEY,
        name = NAME,
        type = FieldType.NUMBER.name,
        config = CONFIG,
        groupName = GROUP,
        entityType = FieldDefinition.ENTITY_CHARACTER
    )
}
