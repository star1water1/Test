package com.novelcharacter.app.ui.assistant

import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.ui.stats.PatternAxis
import com.novelcharacter.app.ui.stats.PatternInsight
import com.novelcharacter.app.ui.stats.PatternSeverity
import com.novelcharacter.app.ui.stats.PatternType
import com.novelcharacter.app.util.BirthdayHelper
import com.novelcharacter.app.ui.image.ImageManagerFragment
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.util.CharacterRepresentativeImage
import com.novelcharacter.app.util.FolderRoundtripPrefs
import com.novelcharacter.app.util.GapEntity
import com.novelcharacter.app.util.ImageFilterHelper
import com.novelcharacter.app.util.RequiredFieldGaps
import com.novelcharacter.app.util.RequiredGap
import com.novelcharacter.app.util.RegexCharClasses

/**
 * 어시스턴트 행에 보일 캐릭터 그림 — 대표가 있으면 그 장, 없으면 시드 랜덤 (B-103 D4).
 *
 * [seed]는 [InsightContext.imageSeed] 하나를 모든 카드가 함께 쓴다 — 카드마다 따로 뽑으면
 * 같은 캐릭터가 카드마다 다른 그림으로 나온다.
 */
private fun rowImage(character: Character?, seed: Long): String? = character?.let {
    CharacterRepresentativeImage.path(it.imagePaths, it.representativeImagePath, seed, it.id)
}

/** 이름 목록 미리보기 — 앞의 [max]개만 콤마로 잇는다. */
private fun namesPreview(names: List<String>, max: Int = 3): String =
    names.take(max).joinToString(", ")

/** 캐릭터 상세로 이동하는 액션(공통). */
private fun openCharacter(res: android.content.Context, characterId: Long): InsightAction.Navigate =
    InsightAction.Navigate(
        destId = R.id.characterDetailFragment,
        characterId = characterId,
        label = res.getString(R.string.assistant_action_open_character)
    )

/**
 * 집계 카드 조립 — **핵심 규칙**: 영향 캐릭터가 1명이면 기존 인라인 기본버튼, **2명 이상이면 기본버튼이
 * '전체 보기(N명)'**가 되어 [AssistantInsight.affected] 전체를 시트로 펼친다(대량 데이터 대응).
 * many일 때는 "첫 캐릭터 열기" 같은 단건 부가액션은 시트가 대신하므로 제거하고, 카테고리 공통 부가액션만 남긴다.
 */
private fun aggregateCard(
    res: android.content.Context,
    id: String,
    category: InsightCategory,
    severity: Int,
    title: String,
    detail: String,
    affected: List<AffectedRow>,
    singlePrimary: InsightAction,
    singleExtraSecondary: List<InsightAction> = emptyList(),
    alwaysSecondary: List<InsightAction> = emptyList(),
    resurfaceValue: Int = affected.size,
    resurfaceExact: Boolean = false
): AssistantInsight {
    val many = affected.size > 1
    val primary = if (many) {
        InsightAction.ShowAffected(res.getString(R.string.assistant_action_view_all, affected.size))
    } else singlePrimary
    val secondaries = (if (many) emptyList() else singleExtraSecondary) + alwaysSecondary
    return AssistantInsight(
        id = id, category = category, severity = severity, title = title, detail = detail,
        count = affected.size, resurfaceValue = resurfaceValue, resurfaceExact = resurfaceExact,
        primaryAction = primary, secondaryActions = secondaries, affected = affected
    )
}

/** 정합성 카드의 재노출 시그니처 — 대상 캐릭터 집합이 바뀌면(새 오류 포함) 값이 달라져 반드시 재노출된다(P1-C). */
private fun affectedSignature(affected: List<AffectedRow>): Int =
    affected.map { it.characterId }.sorted().hashCode()

/**
 * 정합성 문제(오류) provider — 진짜 모순을 진지한 톤으로, 명료한 설명과 교정 경로와 함께 제시한다.
 * 여러 명이면 '전체 보기'로 전원을 펼쳐 각각 그 자리에서 교정(통계탭이 못 하는 차별점).
 */
class ConsistencyProvider : InsightProvider {
    override val category = InsightCategory.CONSISTENCY

    override fun provide(ctx: InsightContext): List<AssistantInsight> {
        val res = ctx.context
        val out = mutableListOf<AssistantInsight>()
        // ConsistencyChecker 결과는 id/name만 담으므로 썸네일 imagePaths·정렬용 updatedAt은 스냅샷에서 조회.
        val charById = ctx.snapshot.characters.associateBy { it.id }

        val ages = ctx.consistency.ageMismatches
        if (ages.isNotEmpty()) {
            val first = ages.first()
            val detail = if (ages.size == 1) {
                res.getString(
                    R.string.assistant_age_detail_one,
                    first.characterName, first.standardYear, first.inputAge,
                    first.inputBirthYear, first.suggestedBirthYear, first.expectedAge
                )
            } else {
                res.getString(
                    R.string.assistant_age_detail_many,
                    first.characterName, ages.size - 1, first.standardYear
                )
            }
            val affected = ages.sortedBy { it.characterName }.map {
                AffectedRow(
                    characterId = it.characterId,
                    name = it.characterName,
                    // 기준연도·예상 나이를 함께 보여 무엇이 왜 어긋났는지 행에서도 즉시 이해되게(피드백).
                    subtitle = res.getString(
                        R.string.assistant_affected_age_subtitle,
                        it.standardYear, it.inputAge, it.inputBirthYear, it.expectedAge
                    ),
                    fixType = AffectedFixType.AGE_LINKAGE,
                    imagePath = rowImage(charById[it.characterId], ctx.imageSeed),
                    updatedAt = charById[it.characterId]?.updatedAt
                )
            }
            out.add(
                aggregateCard(
                    res, "consistency_age", category, InsightSeverity.CONSISTENCY,
                    res.getString(R.string.assistant_age_title, ages.size), detail, affected,
                    singlePrimary = InsightAction.Fix(
                        InsightAction.FixKind.AgeLinkage(first.characterId),
                        res.getString(R.string.assistant_action_fix)
                    ),
                    singleExtraSecondary = listOf(openCharacter(res, first.characterId)),
                    resurfaceValue = affectedSignature(affected), resurfaceExact = true
                )
            )
        }

        val deaths = ctx.consistency.deathBeforeBirth
        if (deaths.isNotEmpty()) {
            val first = deaths.first()
            val detail = if (deaths.size == 1) {
                res.getString(R.string.assistant_death_detail_one, first.characterName, first.birthYear, first.deathYear)
            } else {
                res.getString(R.string.assistant_death_detail_many, first.characterName, deaths.size - 1)
            }
            // 사망<출생은 무엇이 오타인지 알 수 없어 안전한 자동교정이 없다 → 열기 전용.
            val affected = deaths.sortedBy { it.characterName }.map {
                AffectedRow(
                    characterId = it.characterId,
                    name = it.characterName,
                    subtitle = res.getString(R.string.assistant_affected_death_subtitle, it.birthYear, it.deathYear),
                    imagePath = rowImage(charById[it.characterId], ctx.imageSeed),
                    updatedAt = charById[it.characterId]?.updatedAt
                )
            }
            out.add(
                aggregateCard(
                    res, "consistency_death", category, InsightSeverity.CONSISTENCY,
                    res.getString(R.string.assistant_death_title, deaths.size), detail, affected,
                    singlePrimary = InsightAction.Navigate(
                        R.id.characterDetailFragment, first.characterId,
                        res.getString(R.string.assistant_action_check)
                    ),
                    resurfaceValue = affectedSignature(affected), resurfaceExact = true
                )
            )
        }

        // 연표의 탄생·사망 연도 ↔ 캐릭터의 출생·사망연도. 두 숫자는 같은 사실인데 갈리면
        // **앱이 그것을 말하는 자리가 없었다**(실측 2026.08.24 사용자 파일: 연표 한 행이
        // 두 캐릭터의 탄생을 1303년이라 적고 그 둘의 출생연도는 1301년이었다).
        // 어느 쪽이 옳은지 알 수 없어 형제(사망<출생)와 같이 **열기 전용**이다.
        val eventYears = ctx.consistency.eventYearMismatches
        if (eventYears.isNotEmpty()) {
            val first = eventYears.first()
            val detail = if (eventYears.size == 1) {
                res.getString(
                    R.string.assistant_event_year_detail_one,
                    first.characterName, first.eventYear, first.characterYear
                )
            } else {
                res.getString(
                    R.string.assistant_event_year_detail_many,
                    first.characterName, eventYears.size - 1
                )
            }
            val affected = eventYears.sortedBy { it.characterName }.map {
                AffectedRow(
                    characterId = it.characterId,
                    name = it.characterName,
                    subtitle = res.getString(
                        R.string.assistant_affected_event_year_subtitle, it.eventYear, it.characterYear
                    ),
                    imagePath = rowImage(charById[it.characterId], ctx.imageSeed),
                    updatedAt = charById[it.characterId]?.updatedAt
                )
            }
            out.add(
                aggregateCard(
                    res, "consistency_event_year", category, InsightSeverity.CONSISTENCY,
                    res.getString(R.string.assistant_event_year_title, eventYears.size), detail, affected,
                    singlePrimary = InsightAction.Navigate(
                        R.id.characterDetailFragment, first.characterId,
                        res.getString(R.string.assistant_action_check)
                    ),
                    resurfaceValue = affectedSignature(affected), resurfaceExact = true
                )
            )
        }

        // 적어 둔 사망 기준 나이 ↔ 출생·사망연도. 셋 중 어느 것이 오타인지 알 수 없어
        // 형제(사망<출생)와 같이 **열기 전용**이다 — 자동으로 맞추면 사용자가 적은 쪽을
        // 우리가 고르는 것이 된다(저장 경로도 같은 이유로 둘 다 적힌 값을 파생시키지 않는다).
        val deathAges = ctx.consistency.deathAgeMismatches
        if (deathAges.isNotEmpty()) {
            val first = deathAges.first()
            val detail = if (deathAges.size == 1) {
                res.getString(
                    R.string.assistant_death_age_detail_one,
                    first.characterName, first.recordedAge,
                    first.birthYear, first.deathYear, first.expectedAge
                )
            } else {
                res.getString(R.string.assistant_death_age_detail_many, first.characterName, deathAges.size - 1)
            }
            val affected = deathAges.sortedBy { it.characterName }.map {
                AffectedRow(
                    characterId = it.characterId,
                    name = it.characterName,
                    subtitle = res.getString(
                        R.string.assistant_affected_death_age_subtitle,
                        it.recordedAge, it.expectedAge, it.birthYear, it.deathYear
                    ),
                    imagePath = rowImage(charById[it.characterId], ctx.imageSeed),
                    updatedAt = charById[it.characterId]?.updatedAt
                )
            }
            out.add(
                aggregateCard(
                    res, "consistency_death_age", category, InsightSeverity.CONSISTENCY,
                    res.getString(R.string.assistant_death_age_title, deathAges.size), detail, affected,
                    singlePrimary = InsightAction.Navigate(
                        R.id.characterDetailFragment, first.characterId,
                        res.getString(R.string.assistant_action_check)
                    ),
                    resurfaceValue = affectedSignature(affected), resurfaceExact = true
                )
            )
        }

        // '생존'인데 사망연도가 표준연도 이전이다 — 시점 보기·관계도는 사망연도부터 사망으로 그리지만
        // (`AliveAtYear`는 시점이 이긴다 · 2026.12.01 #470) 표준연도의 생존여부 칸은 '생존'이라 **두 자리가
        // 다른 말을 한다**(`ConsistencyChecker.AliveWithPastDeathYear`). 생존여부가 틀렸는지 연도가
        // 틀렸는지 알 수 없어 형제들과 같이 **열기 전용**이다.
        // 연동을 끈 캐릭터는 검사 자체에서 빠진다(`ConsistencyChecker`).
        val pastDeaths = ctx.consistency.aliveWithPastDeathYear
        if (pastDeaths.isNotEmpty()) {
            val first = pastDeaths.first()
            val detail = if (pastDeaths.size == 1) {
                res.getString(
                    R.string.assistant_alive_past_death_detail_one,
                    first.characterName, first.deathYear, first.standardYear
                )
            } else {
                res.getString(
                    R.string.assistant_alive_past_death_detail_many,
                    first.characterName, pastDeaths.size - 1
                )
            }
            val affected = pastDeaths.sortedBy { it.characterName }.map {
                AffectedRow(
                    characterId = it.characterId,
                    name = it.characterName,
                    subtitle = res.getString(
                        R.string.assistant_affected_alive_past_death_subtitle,
                        it.deathYear, it.standardYear
                    ),
                    imagePath = rowImage(charById[it.characterId], ctx.imageSeed),
                    updatedAt = charById[it.characterId]?.updatedAt
                )
            }
            out.add(
                aggregateCard(
                    res, "consistency_alive_past_death", category, InsightSeverity.CONSISTENCY,
                    res.getString(R.string.assistant_alive_past_death_title, pastDeaths.size),
                    detail, affected,
                    singlePrimary = InsightAction.Navigate(
                        R.id.characterDetailFragment, first.characterId,
                        res.getString(R.string.assistant_action_check)
                    ),
                    resurfaceValue = affectedSignature(affected), resurfaceExact = true
                )
            )
        }

        return out
    }
}

/**
 * 데이터 건강 제안 provider — 부드럽고 끌 수 있음. 캐릭터 특정 카드는 여러 명이면 '전체 보기'로,
 * 아니면 그 캐릭터를 바로 연다. id는 스냅샷에서 직접 산출(`DataHealthStats`는 이름만 담음).
 */
class HealthProvider : InsightProvider {
    override val category = InsightCategory.HEALTH

    override fun provide(ctx: InsightContext): List<AssistantInsight> {
        val res = ctx.context
        val s = ctx.snapshot
        val out = mutableListOf<AssistantInsight>()

        val relCharIds = s.relationships.flatMap { listOf(it.characterId1, it.characterId2) }.toSet()
        val eventCharIds = s.crossRefs.map { it.characterId }.toSet()

        // 작품 미배정 — 그 자리 '작품 지정'(단건) / 전체 보기(다건, 시트에서 개별 배정)
        val noNovel = s.characters.filter { it.novelId == null }.sortedBy { it.name }
        if (noNovel.isNotEmpty()) {
            val first = noNovel.first()
            val affected = noNovel.map {
                AffectedRow(
                    it.id, it.name, fixType = AffectedFixType.ASSIGN_NOVEL,
                    imagePath = rowImage(it, ctx.imageSeed),
                    updatedAt = it.updatedAt
                )
            }
            out.add(
                aggregateCard(
                    res, "health_no_novel", category, InsightSeverity.HEALTH_NO_NOVEL,
                    res.getString(R.string.assistant_health_no_novel_title, noNovel.size),
                    res.getString(R.string.assistant_health_no_novel_detail, namesPreview(noNovel.map { it.name })),
                    affected,
                    singlePrimary = InsightAction.Fix(
                        InsightAction.FixKind.AssignNovel(first.id, first.name),
                        res.getString(R.string.assistant_action_assign_novel)
                    ),
                    singleExtraSecondary = listOf(openCharacter(res, first.id))
                )
            )
        }

        val healthDetailAction = InsightAction.Navigate(
            destId = R.id.statsDataHealthDetailFragment,
            label = res.getString(R.string.assistant_health_action)
        )
        // 관계 없음 / 사건 없음 / 이미지 없음 — 열기 전용, 다건이면 전체 보기 + 데이터 건강
        characterHealthCard(
            res, "health_isolated", InsightSeverity.HEALTH_ISOLATED,
            s.characters.filter { it.id !in relCharIds }.sortedBy { it.name },
            { n -> res.getString(R.string.assistant_health_isolated_title, n) },
            { p -> res.getString(R.string.assistant_health_isolated_detail, p) },
            healthDetailAction, ctx.imageSeed
        )?.let(out::add)
        characterHealthCard(
            res, "health_unlinked", InsightSeverity.HEALTH_UNLINKED,
            s.characters.filter { it.id !in eventCharIds }.sortedBy { it.name },
            { n -> res.getString(R.string.assistant_health_unlinked_title, n) },
            { p -> res.getString(R.string.assistant_health_unlinked_detail, p) },
            healthDetailAction, ctx.imageSeed
        )?.let(out::add)
        characterHealthCard(
            res, "health_no_image", InsightSeverity.HEALTH_NO_IMAGE,
            s.characters.filter { it.imagePaths.isBlank() || it.imagePaths == "[]" }.sortedBy { it.name },
            { n -> res.getString(R.string.assistant_health_no_image_title, n) },
            { p -> res.getString(R.string.assistant_health_no_image_detail, p) },
            healthDetailAction, ctx.imageSeed
        )?.let(out::add)

        // 캐릭터 특정이 아닌 카드 — 데이터 건강 화면으로만 이동(affected 없음)
        val h = ctx.dataHealth
        if (h.duplicateTags.isNotEmpty()) out.add(
            AssistantInsight(
                id = "health_dup_tags", category = category, severity = InsightSeverity.HEALTH_DUP_TAGS,
                title = res.getString(R.string.assistant_health_dup_tags_title, h.duplicateTags.size),
                detail = res.getString(R.string.assistant_health_dup_tags_detail, namesPreview(h.duplicateTags)),
                count = h.duplicateTags.size, primaryAction = healthDetailAction
            )
        )
        if (h.emptyDescRelationships > 0) out.add(
            AssistantInsight(
                id = "health_empty_rel", category = category, severity = InsightSeverity.HEALTH_EMPTY_REL,
                title = res.getString(R.string.assistant_health_empty_rel_title, h.emptyDescRelationships),
                detail = res.getString(R.string.assistant_health_empty_rel_detail),
                count = h.emptyDescRelationships, primaryAction = healthDetailAction
            )
        )

        // 흩어진 묶음의 나머지 — **장부 ③을 읽는다**(설계 image_folder_tag_ai 5-1).
        //
        // 상태에서 파생하지 않는 유일한 카드다. `clearGroupIfSingleton`이 1장짜리 그룹을 즉시
        // 없애므로 "혼자 남은 링크 그룹"은 현재 상태로 셀 수 없고, 고른 기준("원래 2장 이상이던
        // 묶음에서 혼자 남은 것")이 애초에 역사적 서술이라 기록이 정직한 구현이다.
        //
        // 파일이 사라진 항목은 세지 않고 **장부에서도 뺀다** — 안 그러면 영원히 안 사라지는
        // 카드가 된다(사용자가 손댈 수 없는 것을 계속 알리는 것은 알림이 아니라 소음이다).
        val scattered = runCatching { FolderRoundtripPrefs.scatteredPaths(res) }.getOrDefault(emptyList())
        if (scattered.isNotEmpty()) {
            val (alive, gone) = scattered.partition { runCatching { java.io.File(it).exists() }.getOrDefault(false) }
            if (gone.isNotEmpty()) runCatching { FolderRoundtripPrefs.removeScatteredPaths(res, gone) }
            if (alive.isNotEmpty()) out.add(
                AssistantInsight(
                    id = "health_scattered_links", category = category,
                    severity = InsightSeverity.HEALTH_SCATTERED,
                    title = res.getString(R.string.assistant_health_scattered_title, alive.size),
                    detail = res.getString(
                        R.string.assistant_health_scattered_detail,
                        namesPreview(alive.map { it.substringAfterLast('/') })
                    ),
                    count = alive.size,
                    primaryAction = InsightAction.Navigate(
                        destId = R.id.imageManagerFragment,
                        label = res.getString(R.string.assistant_health_scattered_action),
                        extras = mapOf(
                            ImageManagerFragment.ARG_LINK_FILTER to
                                ImageFilterHelper.LinkFilter.UNLINKED.name
                        )
                    )
                )
            )
        }
        return out
    }

    /** 캐릭터 특정 건강 카드(열기 전용): 단건=첫 캐릭터 열기, 다건=전체 보기. 데이터 건강은 항상 부가. */
    private fun characterHealthCard(
        res: android.content.Context, id: String, severity: Int,
        chars: List<com.novelcharacter.app.data.model.Character>,
        title: (Int) -> String, detail: (String) -> String,
        healthDetailAction: InsightAction,
        // 시드는 묶음 하나에 하나여야 하므로 호출부(=provide)가 ctx의 것을 넘긴다(B-103 D3).
        seed: Long
    ): AssistantInsight? {
        if (chars.isEmpty()) return null
        val first = chars.first()
        val affected = chars.map {
            AffectedRow(
                it.id, it.name,
                imagePath = rowImage(it, seed),
                updatedAt = it.updatedAt
            )
        }
        return aggregateCard(
            res, id, category, severity,
            title(chars.size), detail(namesPreview(chars.map { it.name })), affected,
            singlePrimary = openCharacter(res, first.id),
            alwaysSecondary = listOf(healthDetailAction)
        )
    }
}

/**
 * **필수인데 비어 있는 칸** provider — B-90이 설계한 '필수 표식'의 소비처 ② (B-99).
 *
 * 소비처 ①(폼 표식 + 저장 시 알림)만 있을 때는 **그 항목을 열어 저장을 눌러 봐야** 빈 칸을
 * 알 수 있었다 — 원칙 04가 금지한 *"일일이 확인하지 않으면 존재를 알 수 없는 데이터"*다.
 *
 * **셋을 다 센다.** 표식이 종류를 가리지 않는 것이 B-90의 요점이므로, 여기서 캐릭터만 세면
 * 그 요점이 소비처에서 무너진다. 다만 **되돌아가는 길은 종류마다 다르다** — 캐릭터는
 * `affected` 시트로 한 명씩 열 수 있지만([AffectedRow]가 캐릭터 id를 받는다), 사건·작품은
 * 그 통로가 없어 목록 화면으로 보낸다. 통로를 넓히는 것은 이 슬라이스의 몫이 아니다.
 *
 * 세는 규칙은 [RequiredFieldGaps]가 단일 소스이고 폼과 같다.
 */
class RequiredFieldsProvider : InsightProvider {
    override val category = InsightCategory.HEALTH

    override fun provide(ctx: InsightContext): List<AssistantInsight> {
        val res = ctx.context
        val s = ctx.snapshot
        val out = mutableListOf<AssistantInsight>()

        // ── 캐릭터 — 구역이 작품을 거쳐 정해진다. **작품이 없으면 전역 구역이다** ──
        // (`null`은 *모른다*가 아니라 하나의 구역이고, 그 구역에도 필수 필드가 있을 수 있다 —
        // 무소속 캐릭터의 편집 폼은 이미 그 필드를 그리고 저장 때 말한다.)
        val universeIdByNovel = s.novels.associate { it.id to it.universeId }
        val charGaps = RequiredFieldGaps.compute(
            definitions = s.fieldDefinitions,
            entities = s.characters.map {
                GapEntity(it.id, it.name, it.novelId?.let { n -> universeIdByNovel[n] })
            },
            filledDefIdsByEntity = filledDefIds(
                s.fieldValues, { it.characterId }, { it.fieldDefinitionId }, { it.value }
            )
        )
        if (charGaps.isNotEmpty()) {
            val charById = s.characters.associateBy { it.id }
            val affected = charGaps.map { gap ->
                val ch = charById[gap.entityId]
                AffectedRow(
                    gap.entityId, gap.entityName,
                    subtitle = namesPreview(gap.missingFieldNames),
                    imagePath = rowImage(ch, ctx.imageSeed),
                    updatedAt = ch?.updatedAt
                )
            }
            out.add(
                aggregateCard(
                    res, "required_gaps_character", category, InsightSeverity.HEALTH_REQUIRED_GAPS,
                    res.getString(R.string.assistant_required_character_title, charGaps.size),
                    res.getString(
                        R.string.assistant_required_character_detail,
                        namesPreview(charGaps.map { it.entityName }),
                        RequiredFieldGaps.slotCount(charGaps)
                    ),
                    affected,
                    singlePrimary = openCharacter(res, charGaps.first().entityId)
                )
            )
        }

        // ── 사건·작품 — 자기 값으로 세계관이 정해진다. 되돌아가는 길은 목록 화면이다 ──
        gapCard(
            res, "required_gaps_event", InsightSeverity.HEALTH_REQUIRED_GAPS,
            RequiredFieldGaps.compute(
                definitions = s.eventFieldDefinitions,
                entities = s.events.map { GapEntity(it.id, it.description, it.universeId) },
                filledDefIdsByEntity = filledDefIds(
                    s.eventFieldValues, { it.eventId }, { it.fieldDefinitionId }, { it.value }
                )
            ),
            R.string.assistant_required_event_title,
            R.string.assistant_required_event_detail,
            InsightAction.Navigate(
                destId = R.id.timelineFragment,
                label = res.getString(R.string.assistant_required_event_action)
            )
        )?.let(out::add)

        gapCard(
            res, "required_gaps_novel", InsightSeverity.HEALTH_REQUIRED_GAPS,
            RequiredFieldGaps.compute(
                definitions = s.novelFieldDefinitions,
                entities = s.novels.map { GapEntity(it.id, it.title, it.universeId) },
                filledDefIdsByEntity = filledDefIds(
                    s.novelFieldValues, { it.novelId }, { it.fieldDefinitionId }, { it.value }
                )
            ),
            R.string.assistant_required_novel_title,
            R.string.assistant_required_novel_detail,
            InsightAction.Navigate(
                destId = R.id.novelListFragment,
                label = res.getString(R.string.assistant_required_novel_action)
            )
        )?.let(out::add)

        return out
    }
}

/**
 * 항목 id → **값이 비어 있지 않은** 필드 정의 id 집합.
 *
 * 세 값 테이블(캐릭터·사건·작품)이 서로 다른 타입이라 접근자를 받는다 — 같은 것을 세 번
 * 적으면 한 곳만 고치는 실수가 난다. **빈 문자열 행은 채운 것이 아니므로 여기서 거른다**
 * (행이 있는 것과 값이 있는 것은 다르다).
 */
private fun <T> filledDefIds(
    values: List<T>,
    entityIdOf: (T) -> Long,
    defIdOf: (T) -> Long,
    valueOf: (T) -> String
): Map<Long, Set<Long>> =
    values.asSequence()
        .filter { valueOf(it).isNotBlank() }
        .groupBy(entityIdOf) { defIdOf(it) }
        .mapValues { it.value.toSet() }

/** 사건·작품 카드 — 캐릭터와 달리 `affected` 통로가 없어 목록 화면으로 보낸다. */
private fun gapCard(
    res: android.content.Context,
    id: String,
    severity: Int,
    gaps: List<RequiredGap>,
    titleRes: Int,
    detailRes: Int,
    action: InsightAction
): AssistantInsight? {
    if (gaps.isEmpty()) return null
    return AssistantInsight(
        id = id,
        category = InsightCategory.HEALTH,
        severity = severity,
        title = res.getString(titleRes, gaps.size),
        detail = res.getString(detailRes, namesPreview(gaps.map { it.entityName }), RequiredFieldGaps.slotCount(gaps)),
        count = gaps.size,
        primaryAction = action
    )
}

/**
 * 편향·패턴 인사이트 provider — "어쩌라고" 해결(실질화):
 * ① 편중/이상치 카드는 **해당 값 캐릭터를 '전체 보기'로 드릴다운**(통계탭이 못 하는 차별점).
 *    다세계관 병합 id 전체를 순회해 과소집계 없이 뽑는다.
 * ② **규모 제어**: 최소 모집단 미만 필드 카드 제외(소표본 노이즈), 심각도순 카드 상한 — 데이터가
 *    많아질수록 카드가 쏟아지던 문제를 막는다. 임계값은 사용자 설정([AssistantPrefs]).
 */
class BiasProvider : InsightProvider {
    override val category = InsightCategory.BIAS

    override fun provide(ctx: InsightContext): List<AssistantInsight> {
        val res = ctx.context
        val minPop = AssistantPrefs(res).biasMinPopulation()
        // 필드 편향/이상치/균형 카드는 스코프 모집단이 최소치 미만이면 제외(소표본 노이즈).
        // 카드 수 상한은 '숨김 반영 후'에 적용해야 숨긴 카드가 슬롯을 먹지 않으므로 ViewModel에서 처리한다.
        return ctx.patterns
            .filterNot { it.mergedFieldDefIds.isNotEmpty() && it.population in 1 until minPop }
            .map { p -> buildCard(res, ctx, p, severityOf(p)) }
    }

    private fun severityOf(p: PatternInsight): Int = when {
        p.type == PatternType.BALANCE -> InsightSeverity.BIAS_INFO
        p.severity == PatternSeverity.HIGH -> InsightSeverity.BIAS_HIGH
        p.severity == PatternSeverity.MEDIUM -> InsightSeverity.BIAS_MEDIUM
        else -> InsightSeverity.BIAS_LOW
    }

    private fun buildCard(res: android.content.Context, ctx: InsightContext, p: PatternInsight, severity: Int): AssistantInsight {
        val id = "bias_${p.type.name}_${p.fieldDefId ?: p.description.hashCode()}"
        val detail = if (p.suggestion.isBlank()) p.description else "${p.description}\n\n${p.suggestion}"

        // 드릴다운(편중/이상치): 해당 값 캐릭터를 펼쳐 각자 열어볼 수 있게 → 카드가 실제로 쓸모 있어진다.
        //
        // **축을 먼저 묻는다(R-13).** 이 시트는 캐릭터 모양이다 — 행이 `characterId`를 들고,
        // 썸네일을 그리고, 누르면 캐릭터 편집으로 간다. 사건·작품 축 카드의 `mergedFieldDefIds`를
        // 여기 넘기면 `s.fieldDefinitions`에서 정의를 못 찾아 **null → 빈 목록 → 말없이 아래
        // 폴백**으로 떨어진다. 계산 못 하는 것과 조용히 안 하는 것은 다르므로 **애초에 묻지 않고**,
        // 그 축은 아래 폴백(필드 화면 이동)이 정식 경로다 — 그 화면은 세 축의 카드를 모두 그린다.
        if (p.axis == PatternAxis.CHARACTER && p.drilldownValues.isNotEmpty() && p.mergedFieldDefIds.isNotEmpty()) {
            // null = 대상 필드 정의를 스냅샷에서 찾지 못함(R-17). 여기서는 mergedFieldDefIds가
            // 같은 스냅샷의 detectPatterns에서 나오므로 정상 경로에선 발생하지 않는다 —
            // 발생하면 드릴다운 없이 카드만 낸다(빈 목록과 같은 처리이되 의미는 구분해 둔다).
            val chars = ctx.statsProvider.getCharactersByFieldKeyValues(
                ctx.snapshot, p.mergedFieldDefIds, p.drilldownValues.toSet(), p.drilldownExclude,
                valuesByDefId = ctx.valuesByDefId
            ).orEmpty()
            if (chars.isNotEmpty()) {
                val updatedById = ctx.snapshot.characters.associate { it.id to it.updatedAt }
                val affected = chars.map {
                    AffectedRow(
                        characterId = it.characterId,
                        name = it.characterName,
                        // 편중(단일 값 포함)은 모든 행이 같은 값이라 서브타이틀 생략(중복 노이즈). 이상치는 값별로 달라 표시.
                        subtitle = if (p.drilldownValues.size == 1 && !p.drilldownExclude) null
                        else it.fieldValue.ifBlank { null },
                        imagePath = it.imageUri,
                        updatedAt = updatedById[it.characterId]
                    )
                }
                return aggregateCard(
                    res, id, category, severity, p.title, detail, affected,
                    singlePrimary = openCharacter(res, affected.first().characterId),
                    resurfaceValue = severity
                )
            }
        }

        // 폴백: 값별 캐릭터가 없거나(예: 100% 단일값) 필드 패턴이 아니면 필드 인사이트로 이동.
        val primary = p.fieldDefId?.let {
            InsightAction.Navigate(
                destId = R.id.statsFieldInsightFragment,
                label = res.getString(R.string.assistant_bias_action)
            )
        }
        return AssistantInsight(
            id = id, category = category, severity = severity,
            title = p.title, detail = detail, count = 0,
            resurfaceValue = severity, primaryAction = primary
        )
    }
}

/**
 * 넛지 provider — 임박한 생일, 미사용 이름은행, 오래 방치된 캐릭터 등 상황 알림.
 */
class NudgeProvider : InsightProvider {
    override val category = InsightCategory.NUDGE

    override fun provide(ctx: InsightContext): List<AssistantInsight> {
        val res = ctx.context
        val s = ctx.snapshot
        val out = mutableListOf<AssistantInsight>()

        // 1) 임박한 생일 (실제 달력 기준). daysUntil 오름차순.
        val birthChanges = s.stateChanges.filter {
            it.fieldKey == CharacterStateChange.KEY_BIRTH && it.month != null && it.day != null
        }
        val upcoming = BirthdayHelper.filterUpcoming(birthChanges, daysAhead = 7)
        if (upcoming.isNotEmpty()) {
            val charById = s.characters.associateBy { it.id }
            val nearest = upcoming.first()
            val nearestName = charById[nearest.characterId]?.name ?: ""
            val whenText = whenText(res, nearest.daysUntil)
            val detail = if (upcoming.size == 1) {
                res.getString(R.string.assistant_nudge_birthday_detail_one, nearestName, whenText)
            } else {
                res.getString(R.string.assistant_nudge_birthday_detail_many, nearestName, upcoming.size - 1, whenText)
            }
            val affected = upcoming.mapNotNull { u ->
                val c = charById[u.characterId] ?: return@mapNotNull null
                AffectedRow(
                    c.id, c.name, subtitle = whenText(res, u.daysUntil),
                    imagePath = rowImage(c, ctx.imageSeed),
                    updatedAt = c.updatedAt
                )
            }
            out.add(
                aggregateCard(
                    res, "nudge_birthday", category, InsightSeverity.NUDGE_BIRTHDAY,
                    res.getString(R.string.assistant_nudge_birthday_title, upcoming.size), detail, affected,
                    singlePrimary = InsightAction.Navigate(
                        R.id.characterDetailFragment, nearest.characterId,
                        res.getString(R.string.assistant_nudge_birthday_action)
                    ),
                    // 개수가 같아도 날짜가 가까워지면 다시 뜨도록.
                    resurfaceValue = upcoming.size + (7 - nearest.daysUntil)
                )
            )
        }

        // 2) 미사용 이름은행 (충분히 쌓였을 때만) — affected 없음(캐릭터 키 아님)
        val unusedNames = s.nameBank.filter { it.usedByCharacterId == null }
        if (unusedNames.size >= UNUSED_NAMES_THRESHOLD) {
            out.add(
                AssistantInsight(
                    id = "nudge_unused_names", category = category, severity = InsightSeverity.NUDGE_UNUSED_NAMES,
                    title = res.getString(R.string.assistant_nudge_unused_names_title, unusedNames.size),
                    detail = res.getString(R.string.assistant_nudge_unused_names_detail),
                    count = unusedNames.size,
                    primaryAction = InsightAction.Navigate(
                        R.id.nameBankFragment, label = res.getString(R.string.assistant_nudge_unused_names_action)
                    )
                )
            )
        }

        // 3) 오래 손대지 않은 캐릭터 (3개월+, 3명 이상). updatedAt 오름차순(오래된 순).
        val now = System.currentTimeMillis()
        val stale = s.characters.filter { now - it.updatedAt > STALE_THRESHOLD_MS }.sortedBy { it.updatedAt }
        if (stale.size >= STALE_MIN_COUNT) {
            val oldest = stale.first()
            val affected = stale.map {
                AffectedRow(
                    it.id, it.name,
                    imagePath = rowImage(it, ctx.imageSeed),
                    updatedAt = it.updatedAt
                )
            }
            out.add(
                aggregateCard(
                    res, "nudge_stale", category, InsightSeverity.NUDGE_STALE,
                    res.getString(R.string.assistant_nudge_stale_title, stale.size),
                    res.getString(R.string.assistant_nudge_stale_detail, namesPreview(stale.map { it.name })),
                    affected,
                    singlePrimary = InsightAction.Navigate(
                        R.id.characterDetailFragment, oldest.id,
                        res.getString(R.string.assistant_nudge_stale_action)
                    )
                )
            )
        }

        return out
    }

    private fun whenText(res: android.content.Context, daysUntil: Int): String = when (daysUntil) {
        0 -> res.getString(R.string.assistant_nudge_birthday_today)
        1 -> res.getString(R.string.assistant_nudge_birthday_tomorrow)
        else -> res.getString(R.string.assistant_nudge_birthday_days, daysUntil)
    }

    companion object {
        private const val UNUSED_NAMES_THRESHOLD = 20
        private const val STALE_MIN_COUNT = 3
        private const val STALE_THRESHOLD_MS = 90L * 24 * 60 * 60 * 1000 // 90일
    }
}

/**
 * 값 라이브러리 품질 — 규칙으로 잡히는 근접 중복 표기(대소문자·공백 변형)를 발견해
 * 라이브러리 정리(병합·AI 정리)로 안내한다. 토크나이저가 의도적으로 자동 병합하지 않는
 * 변형들을 사용자가 '일일이 확인하지 않아도' 알 수 있게 하는 발견 표면 (원칙 04).
 * 스냅샷 데이터만 사용 — 추가 쿼리 없음.
 */
class LibraryQualityProvider : InsightProvider {
    override val category = InsightCategory.HEALTH

    override fun provide(ctx: InsightContext): List<AssistantInsight> {
        val res = ctx.context
        val s = ctx.snapshot
        val out = mutableListOf<AssistantInsight>()

        val aliasFold = s.valueEntries.groupBy { it.fieldDefinitionId }
            .mapValues { (_, entries) -> com.novelcharacter.app.util.FieldValueResolver(entries) }

        for (fd in s.fieldDefinitions + s.eventFieldDefinitions) {
            if (!com.novelcharacter.app.util.FieldValueTokenizer.supportsLibrary(fd)) continue
            val rawValues = if (fd.entityType == com.novelcharacter.app.data.model.FieldDefinition.ENTITY_EVENT) {
                s.eventFieldValues.filter { it.fieldDefinitionId == fd.id }.map { it.value }
            } else {
                ctx.valuesByDefId[fd.id].orEmpty().map { it.value }
            }
            if (rawValues.isEmpty()) continue
            val resolver = aliasFold[fd.id]
            val canonicals = rawValues
                .flatMap { com.novelcharacter.app.util.FieldValueTokenizer.tokenize(fd, it) }
                .map { resolver?.canonical(it) ?: it }
                .distinct()
            if (canonicals.size < 2) continue

            // 근접 중복: 소문자화 + 내부 공백 제거가 같은데 표기가 다른 canonical 묶음
            val collisions = canonicals
                .groupBy { it.lowercase().replace(RegexCharClasses.WHITESPACE_RUN, "") }
                .values.filter { it.size > 1 }
            if (collisions.isEmpty()) continue

            val example = collisions.first().joinToString(" / ")
            out.add(
                AssistantInsight(
                    id = "library_quality_${fd.id}",
                    category = InsightCategory.HEALTH,
                    severity = InsightSeverity.HEALTH_DUP_TAGS,
                    title = res.getString(R.string.assistant_library_quality_title, fd.name),
                    detail = res.getString(
                        R.string.assistant_library_quality_detail, collisions.size, example),
                    count = collisions.size,
                    primaryAction = InsightAction.Navigate(
                        destId = R.id.fieldLibraryHomeFragment,
                        label = res.getString(R.string.assistant_library_quality_action)
                    )
                )
            )
        }
        return out
    }
}
