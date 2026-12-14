package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.SemanticRole
import com.novelcharacter.app.data.repository.CharacterRepository
import com.novelcharacter.app.data.repository.NovelRepository
import com.novelcharacter.app.data.repository.UniverseRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * 커스텀 필드(FieldDefinition)와 시스템 특수 필드(CharacterStateChange)를
 * SemanticRole 기반으로 양방향 동기화하는 헬퍼.
 */
class SemanticFieldSyncHelper(
    private val characterRepository: CharacterRepository,
    private val universeRepository: UniverseRepository,
    private val novelRepository: NovelRepository? = null
) {
    private val standardYearSyncHelper = StandardYearSyncHelper(characterRepository, universeRepository)
    // 양방향 동기화를 직렬화하는 단일 뮤텍스.
    // 동시에 양쪽 방향이 실행되어 비결정적 상태가 되는 것을 방지.
    private val syncMutex = Mutex()

    /**
     * 방향 1: 커스텀 필드값 저장 후 → CharacterStateChange 동기화.
     * 캐릭터의 필드값 목록에서 semanticRole이 있는 필드를 찾아 대응하는 상태변화를 생성/갱신.
     *
     * @param universeId **`null`은 "모른다"가 아니라 무소속이다** — 전역 구역의 필드로 돈다
     *   ([UniverseRepository.getFieldsForCharacterScope]). 종전에는 부르는 자리마다
     *   `if (universeId != null)`로 감싸 무소속이 통째로 빠져 있었다.
     */
    suspend fun syncFieldToStateChange(
        characterId: Long,
        universeId: Long?,
        values: List<CharacterFieldValue>,
        clearableFieldIds: Set<Long>? = null
    ) = syncMutex.withLock {
        applyFieldsToStateChange(
            characterId, universeRepository.getFieldsForCharacterScope(universeId), values, clearableFieldIds
        )
    }

    /**
     * 같은 일을 하되 **세계관 필드 목록을 부르는 쪽이 든다.**
     *
     * 캐릭터 루프에서 위 함수를 부르면 캐릭터마다 필드 전량을 다시 읽는다 — 그 목록은 루프
     * 불변량이라 한 번만 읽으면 된다. 표준연도 변경(작품 캐스트 전원) · 일괄 편집 ·
     * 가져오기 꼬리가 그 루프이고, 뒤의 둘은 **쓰기 트랜잭션 안**이다.
     *
     * **캐시를 헬퍼에 심지 않는다.** 이 헬퍼는 ViewModel과 수명이 같고, 사용자가 필드 편집
     * 창에서 `semanticRole`을 고친 직후 같은 ViewModel로 저장하는 경로가 실재한다 —
     * 무효화를 놓치면 역할 연동이 조용히 옛 정의로 돈다(변수 제어). 루프가 만들어 넘기는
     * 표는 그 노출이 원리적으로 없다.
     *
     * @param editedFieldId 이 쓰기가 나이와 출생연도 중 한 칸만 고쳤다면 그 칸. 둘이 표준연도와 맞지 않을 때
     *   짝을 이 칸에 맞춘다. 없으면 어느 쪽이 맞는지 알 수 없으므로 둘 다 적힌 대로 둔다.
     */
    suspend fun syncFieldToStateChange(
        characterId: Long,
        fields: List<FieldDefinition>,
        values: List<CharacterFieldValue>,
        clearableFieldIds: Set<Long>? = null,
        editedFieldId: Long? = null
    ) = syncMutex.withLock {
        applyFieldsToStateChange(characterId, fields, values, clearableFieldIds, editedFieldId)
    }

    /**
     * @param clearableFieldIds **비움을 판정해도 되는 필드 id**. `null`이면 판정하지 않는다.
     *
     *   `values`는 *있는 값*만 담는다 — 필드를 비우면 행 자체가 사라지므로 이 루프는
     *   *지워짐*이라는 신호를 **원리적으로 볼 수 없다.** 그래서 종전에는 생일 필드를 비워도
     *   `__birth`가 그대로 남아 **알림·홈 배너·위젯이 계속 울렸고**, 상태변화 편집 창이
     *   그 값을 필드에 되쓰기까지 했다.
     *
     *   부재를 곧 비움으로 읽으면 반대 사고가 난다 — 폼이 그 필드를 그리지도 않은 저장이나
     *   전량 조회를 넘기는 경로에서 **연표 사건으로 생긴 `__birth`가 지워진다.** 그래서
     *   *"이 화면이 그 칸을 그렸는데 빈 채로 돌아왔다"*를 아는 쪽만 그 범위를 넘긴다.
     */
    private suspend fun applyFieldsToStateChange(
        characterId: Long,
        fields: List<FieldDefinition>,
        values: List<CharacterFieldValue>,
        clearableFieldIds: Set<Long>?,
        editedFieldId: Long? = null
    ) {
        val fieldMap = fields.associateBy { it.id }
        // **명시가 파생을 이긴다 — 그 판단은 루프 전에 한 번 접는다**([SemanticAlivePrecedence]).
        // 루프는 값을 하나씩 처분하므로 *"같은 저장에 생존여부가 함께 실려 왔는가"*를 알 수
        // 없고, 몰랐기 때문에 사망연도 갈래가 사용자가 고른 '불명'을 매 저장마다 '사망'으로
        // 되덮었다. 미리 접으면 두 갈래의 **차례가 답을 바꾸지 못한다**.
        // 이 저장이 '생존'을 **명시로** 실어 왔는가 — 자동 등록 표식이 붙는 자리를 가른다
        // ('사망'·'불명'도 HISTORY_ONLY라, 처분만으로는 둘을 분간할 수 없다). 판정은 `__alive`
        // 행의 표식과 **같은 술어**다([SemanticAlivePrecedence.chosenAlive]).
        val chosenAlive = SemanticAlivePrecedence.chosenAlive(fields, values)
        // **사망 이력 연동도 루프 전에 한 번 읽는다** ([DeathWhileAliveLink]). 캐릭터별 토글이
        // 상태변화 행이므로 읽기가 한 번 든다 — 루프 안에서 읽으면 값마다 같은 질의를 친다.
        //
        // **'생존'을 고른 저장에서만 읽는다.** 그 밖에는 이 값을 쓰는 갈래가 하나도 없고
        // (ALIVE 갈래는 표식이 '생존'일 때만 돌고, 그 표식과 `chosenAlive`는 같은 술어다),
        // 무조건 읽으면 **모든 저장·일괄 편집·가져오기 꼬리가 캐릭터마다 질의 하나를 더 친다**
        // — 표준연도 변경은 그 루프가 작품 캐스트 전원이다(받쳐주는 확장성).
        val changesBefore =
            if (chosenAlive) characterRepository.getChangesByCharacterList(characterId) else emptyList()
        val deathWhileAliveEnabled = chosenAlive && DeathWhileAliveLink.enabled(
            findFieldByRole(fields, SemanticRole.DEATH_YEAR)?.config, changesBefore
        )
        // **남의 이력에 우리 이름을 적지 않는다.**
        //
        // 종전에는 '생존' + 연동 켬이면 `__death` 행에 **무조건** 자동 표식을 적었다. 그런데
        // 그 행이 사용자가 상태변화 창에서 손으로 적은 것일 수 있다 — 그러면 저장 한 번에
        // *우리가 세운 행*으로 바뀌고, 그 뒤 토글을 끄는 순간 [revertAutoDeath]가 **사용자의
        // 이력을 거둬 간다**(설명까지 함께). 연도 대조는 출처가 이미 덮인 뒤라 막지 못한다.
        // 한 저장 안에서도 같은 일이 난다: 폼이 토글을 끈 채 저장하면 동기화가 표식을 적고
        // 곧바로 [CharacterSaveCoordinator]의 꼬리가 그 행을 지운다.
        //
        // 그래서 표식은 **이 연동이 실제로 세운 행에만** 붙인다: 저장 전에 `__death`가
        // 없었거나(= 이번에 우리가 만든다), 있더라도 이미 우리 표식이 그 연도를 가리키고
        // 있던 경우(= 지난 저장에서 우리가 세운 행)뿐이다.
        // 판정 자체는 [DeathWhileAliveLink.mayClaim]이 든다(순수 — 시험이 닿는다).
        val mayClaimDeathRow = DeathWhileAliveLink.mayClaim(
            DeathWhileAliveLink.rowValueIn(changesBefore),
            if (chosenAlive) {
                SingletonStateChanges.pick(changesBefore, CharacterStateChange.KEY_DEATH)?.year
            } else null
        )
        val deathDerivation = SemanticAlivePrecedence.deathDerivation(
            fields, values, deathWhileAliveEnabled
        )
        // **비움 처분도 같은 판정을 쓴다.** 사망연도를 *비우는* 저장은 루프 뒤에 무조건 도는데,
        // 그쪽이 생존여부를 '생존'으로 되쓰면 **같은 저장에서 사용자가 고른 '사망'·'불명'을
        // 덮는다** — 위 갈래가 막은 되덮기와 방향만 반대인 같은 결함이다. 특히 «연도 불명
        // 사망»(아래 `deadVal` 갈래가 명시로 허용한다)은 사망연도 칸이 빈 채로 저장되므로
        // 편집 폼에서는 *언제나* 이 경로를 지난다 — 고른 '사망'이 저장 직후 '생존'이 됐다.
        val rewriteAliveOnClear = deathDerivation == SemanticAlivePrecedence.DeathDerivation.APPLY
        // **사망연도 ↔ 사망 기준 나이도 같은 이유로 미리 접는다**([SemanticDeathAge.derivation]).
        // 둘 다 값을 가진 캐릭터는 저장마다 두 갈래를 다 지나므로, 접지 않으면 최종 상태가
        // `values`의 차례에 달린다. 둘 다 실려 오면 아무것도 파생시키지 않는다(명시가 이긴다 —
        // 어긋남은 [ConsistencyChecker.DeathAgeMismatch]가 말한다).
        val deathAgeDerivation = SemanticDeathAge.derivation(fields, values)

        // **나이 ↔ 출생연도도 같은 이유로 미리 접는다.** 둘이 어긋난 채 두 갈래를 다 지나면 서로의 옛 값으로
        // 되써서, 고친 값이 사라지거나 두 값이 뒤바뀐다. 이번에 고친 칸을 알면 그 칸만 따르고, 모르면 둘 다
        // 둔다(어긋남은 [ConsistencyChecker]가 말한다).
        val ageAndBirthDiffer = ageAndBirthDiffer(characterId, fields, values)
        val ageLeads = ageAndBirthDiffer && editedFieldId != null && editedFieldId == findFieldByRole(fields, SemanticRole.AGE)?.id
        val birthLeads = ageAndBirthDiffer && editedFieldId != null && editedFieldId == findFieldByRole(fields, SemanticRole.BIRTH_YEAR)?.id

        for (value in values) {
            val field = fieldMap[value.fieldDefinitionId] ?: continue
            val role = SemanticRole.fromConfig(field.config) ?: continue

            when (role) {
                SemanticRole.BIRTH_YEAR -> {
                    if (ageLeads) continue
                    val year = value.value.trim().toIntOrNull() ?: continue
                    upsertStateChange(characterId, CharacterStateChange.KEY_BIRTH, year, null, null)
                    // standardYear가 있고 연동 활성이면 age 필드도 갱신
                    if (!ageAndBirthDiffer || birthLeads) syncBirthYearToAge(characterId, year, fields)
                }
                SemanticRole.BIRTH_DATE -> {
                    val parts = BirthDateFormat.parse(value.value) ?: continue
                    val existingBirth = findStateChange(characterId, CharacterStateChange.KEY_BIRTH)
                    val year = existingBirth?.year ?: 0
                    upsertStateChange(characterId, CharacterStateChange.KEY_BIRTH, year, parts.first, parts.second)
                    // **저장 모양을 여기서 맞춘다** — 편집 화면의 구조화 입력(월 칸·일 칸)은
                    // 0을 채우지 않아 `5-30`을 저장하는데, 바로 아래 역방향은 언제나
                    // `05-30`을 되쓴다. 그래서 같은 생일이 캐릭터 시트와 '캐릭터 상태변화'
                    // 시트에서 **다른 글자**로 나갔다(실측 2026.08.24 사용자 파일: 둘).
                    //
                    // 두 방향이 다 지나는 자리는 여기 하나뿐이라 문도 하나다 — 폼·일괄 편집·
                    // 가져오기가 전부 이 함수를 지난다. 읽을 수 없는 글자는 위에서 이미
                    // `continue`로 빠졌으므로, 여기서 값을 잃는 갈래는 없다.
                    if (BirthDateFormat.needsRepair(value.value)) {
                        upsertFieldValue(
                            characterId, value.fieldDefinitionId,
                            BirthDateFormat.of(parts.first, parts.second)
                        )
                    }
                }
                SemanticRole.DEATH_YEAR -> {
                    val raw = value.value.trim()
                    val year = raw.toIntOrNull()
                    if (year != null) {
                        when (deathDerivation) {
                            // 생존여부가 안 실려 온 저장 — 종전 그대로 파생시킨다.
                            SemanticAlivePrecedence.DeathDerivation.APPLY -> {
                                upsertStateChange(characterId, CharacterStateChange.KEY_DEATH, year, null, null)
                                syncDeathToAlive(characterId, fields, isDead = true)
                                // 생존여부가 안 실려 온 저장 — 이 이력은 사망연도에서 곧바로
                                // 나온 것이고 '생존' 연동과 무관하다(위 [clearAutoDeathMark]).
                                clearAutoDeathMark(characterId)
                            }

                            // '사망'·'불명' — 사망연도 이력은 사실이므로 남기되, 생존여부
                            // 필드값과 `__alive`는 아래 ALIVE 갈래가 정한다. 여기서 덮으면
                            // 사용자가 방금 고른 것이 저장 직후 사라진다.
                            SemanticAlivePrecedence.DeathDerivation.HISTORY_ONLY -> {
                                upsertStateChange(characterId, CharacterStateChange.KEY_DEATH, year, null, null)
                                // **'생존' + 연동 켬이면 이 행은 우리가 세운 것이다** — 그 사실을
                                // 적어 두어야 끔이 사용자가 손으로 적은 이력까지 거두지 않는다
                                // ([DeathWhileAliveLink.shouldRevert]). '사망'·'불명'은 사용자가
                                // 사망을 고른 것이므로 표식을 적지 않는다.
                                // `deathWhileAliveEnabled`는 `chosenAlive`를 이미 포함한다
                                // (위 접기) — '사망'·'불명'은 여기서 표식을 거둔다.
                                // `mayClaimDeathRow`는 **남의 행에 우리 이름을 적지 않는다**(위 접기).
                                if (deathWhileAliveEnabled && mayClaimDeathRow) {
                                    markAutoDeath(characterId, year)
                                } else if (!deathWhileAliveEnabled) {
                                    clearAutoDeathMark(characterId)
                                }
                            }
                            // '생존'인데 연동이 **꺼져 있다** — 이력을 만들지 않는다.
                            // **필드값은 지우지 않는다**(사용자 확정 2026.11.29) — 아래 ALIVE
                            // 갈래가 자동 등록분만 거둔다.
                            SemanticAlivePrecedence.DeathDerivation.SKIP -> Unit
                        }
                    } else if (raw.isEmpty()) {
                        // 빈 값이 이 루프에 실려 오는 경로는 실사용에 없다(비우면 값 행 자체가
                        // 사라진다) — 그래도 오면 아래 비움 처분과 **같은 함수·같은 인자**를 쓴다.
                        clearDeathDerived(characterId, fields, rewriteAlive = rewriteAliveOnClear)
                    }
                }
                // 사망 기준 나이는 **루프 뒤에서** 처분한다(아래 `applyDeathAgeDerivation`) —
                // 역산도 채우기도 `__birth` 정본 행을 읽어야 하는데, 그 행은 같은 루프의
                // BIRTH_YEAR 갈래가 고친다. 여기서 읽으면 답이 `values`의 차례에 달린다.
                SemanticRole.DEATH_AGE -> Unit
                SemanticRole.ALIVE -> {
                    val raw = value.value.trim()
                    if (raw.isEmpty()) continue
                    val aliveField = fieldMap[value.fieldDefinitionId] ?: continue
                    val config = try { JSONObject(aliveField.config) } catch (_: Exception) { continue }
                    val aliveVal = config.stringOr("aliveValue", "")
                    val deadVal = config.stringOr("deadValue", "")

                    // 값 → 표식의 대응은 [SemanticAlivePrecedence.aliveMarker]가 든다 —
                    // 1회 마이그레이션이 같은 대응을 따로 적었다가 갈렸던 자리다(그쪽 KDoc).
                    // 여기 남는 것은 표식마다의 **곁 처분**뿐이다.
                    val marker = SemanticAlivePrecedence.aliveMarker(raw, aliveVal, deadVal) ?: continue
                    upsertAliveStateChange(characterId, marker)
                    if (marker == CharacterStateChange.ALIVE_MARKER_ALIVE) {
                        // **'생존'은 사망연도를 지우는 선택이 아니다** ([DeathWhileAliveLink]).
                        //
                        // 종전에는 여기서 사망연도 필드값 · 사망 기준 나이 필드값 · `__death`를
                        // **고지 한 줄 없이 지웠다.** 엑셀 가져오기도 이 경로를 지나므로 파일에
                        // 적어 둔 사망연도가 들어온 뒤 사라졌다(개발 의도 2번 — 변수 제어).
                        //
                        // 지금은 두 갈래뿐이고 **어느 쪽도 필드값을 지우지 않는다**:
                        //   · 연동 켬 → 위 DEATH_YEAR 갈래가 `__death`를 세우고 자동 표식을 적었다.
                        //     여기서 할 일이 없다 — 표준연도에는 살아 있고 그 뒤에 죽는 인물이다
                        //     ([AliveAtYear]가 사망연도 이전 시점을 ALIVE로 판정한다).
                        //   · 연동 끔 → 자동 등록분만 거둔다. 사용자가 손으로 적은 사망 이력은
                        //     남긴다(연도 대조 — [DeathWhileAliveLink.shouldRevert]).
                        if (!deathWhileAliveEnabled) revertAutoDeath(characterId)
                    }
                    // "사망"·"불명"은 사망연도를 건드리지 않는다(연도 불명 사망을 허용한다).
                }
                SemanticRole.AGE -> {
                    if (ageAndBirthDiffer && !ageLeads) continue
                    // 나이 → 출생연도 역산: birthYear = standardYear - age
                    val age = value.value.trim().toIntOrNull() ?: continue
                    val novel = getNovelForCharacter(characterId) ?: continue
                    val stdYear = novel.standardYear ?: continue
                    if (!standardYearSyncHelper.isLinked(characterId)) continue
                    val birthYear = stdYear - age
                    upsertStateChange(characterId, CharacterStateChange.KEY_BIRTH, birthYear, null, null)
                    // birth_year 필드도 갱신
                    val birthYearField = findFieldByRole(fields, SemanticRole.BIRTH_YEAR)
                    if (birthYearField != null) {
                        upsertFieldValue(characterId, birthYearField.id, birthYear.toString())
                    }
                }
                // HEIGHT·WEIGHT·BODY_SIZE는 체형 분석이 값을 *읽기만* 하고, GENDER는
                // 아예 잇는 시스템 필드가 없는 **표식 전용**이다(그 역할의 `linkedKey`가
                // 비어 있는 것이 그 사실이다). 여기서 아무것도 안 하는 것이 그 역할의 성질이지
                // 빠뜨린 자리가 아니다.
                else -> Unit
            }
        }

        // **비워진 역할을 처분한다** — 위 루프가 볼 수 없는 신호다(위 KDoc).
        // 판정 자체는 [SemanticClearPlan]이 든다(순수 — 시험이 닿는다).
        val cleared = SemanticClearPlan.clearedRoles(fields, values, clearableFieldIds)
        // **처음부터 빈 칸이었던 것은 '비움'이 아니다.**
        //
        // [SemanticClearPlan.clearedRoles]는 *"폼이 그렸는데 빈 채로 돌아왔다"*만 보고
        // 판정하므로, **값이 한 번도 없던 사망연도 칸도 `cleared`에 든다**(폼은 그린 칸
        // 전부를 `clearableFieldIds`로 넘긴다 — `CharacterFormSaver`). 그 하나 때문에 아래
        // 역산 가드가 늘 걸려 **'사망 기준 나이만 적으면 사망연도를 역산한다'가 편집 폼에서
        // 영영 돌지 않았다**(신규 등록과 범위를 안 넘기는 호출처에서만 됐다).
        //
        // 그래서 *정말 지운 저장*만 가린다 — 지우기 전에 사망 기록이 있었는가. 질의는
        // **그 갈래에서만** 치른다(비움 판정이 선 저장은 드물다).
        val deathYearInCleared = SemanticRole.DEATH_YEAR in cleared
        val deathYearEmptied = deathYearInCleared && hadDeathRecord(characterId, fields)
        if (deathYearInCleared) {
            clearDeathDerived(characterId, fields, rewriteAlive = rewriteAliveOnClear)
        }
        val clearYear = SemanticRole.BIRTH_YEAR in cleared
        val clearDate = SemanticRole.BIRTH_DATE in cleared
        if (clearYear || clearDate) clearBirthDerived(characterId, fields, clearYear, clearDate)

        // **사망연도 ↔ 사망 기준 나이는 마지막에 푼다.** 위 루프가 `__birth`를 고칠 수 있고
        // (BIRTH_YEAR·AGE 갈래), 양쪽 파생이 그 행을 읽기 때문이다 — 루프 안에서 읽으면
        // 답이 `values`의 차례에 달린다. 비움 처분 뒤인 것도 같은 이유다(방금 지워진 사망을
        // 되살리지 않는다).
        if (!deathYearEmptied) {
            applyDeathAgeDerivation(
                characterId, fields, values, deathAgeDerivation, deathDerivation,
                chosenAlive, mayClaimDeathRow
            )
        }
    }

    /**
     * 사망연도와 사망 기준 나이 중 **한쪽에서 다른 쪽을 채운다** — 어느 쪽인지는
     * [SemanticDeathAge.derivation]이 이미 정했다(둘 다 실려 오면 [SemanticDeathAge.Derivation.NONE]).
     *
     * 생존여부의 양보 규칙은 사망연도 갈래가 쓰는 것을 **그대로** 쓴다 — 역산으로 들어온
     * 사망이라고 해서 사용자가 고른 '생존'을 덮지 않는다([SemanticAlivePrecedence]).
     */
    private suspend fun applyDeathAgeDerivation(
        characterId: Long,
        fields: List<FieldDefinition>,
        values: List<CharacterFieldValue>,
        derivation: SemanticDeathAge.Derivation,
        deathDerivation: SemanticAlivePrecedence.DeathDerivation,
        chosenAlive: Boolean,
        mayClaimDeathRow: Boolean
    ) {
        if (derivation == SemanticDeathAge.Derivation.NONE) return
        // '생존'을 골랐고 **연동이 꺼져 있다** — 이력을 만들지 않기로 한 저장이므로
        // 역산도 하지 않는다. 적힌 값은 양쪽 다 그대로 남는다(지우지 않는다).
        if (deathDerivation == SemanticAlivePrecedence.DeathDerivation.SKIP) return
        val birthYear = findStateChange(characterId, CharacterStateChange.KEY_BIRTH)?.year
        when (derivation) {
            SemanticDeathAge.Derivation.FROM_DEATH_YEAR -> {
                val deathYear = findStateChange(characterId, CharacterStateChange.KEY_DEATH)?.year
                val deathAgeField = findFieldByRole(fields, SemanticRole.DEATH_AGE) ?: return
                // null이면 **아무것도 쓰지 않는다** — 재료가 모자라거나 사망이 출생보다 앞선
                // 데이터다(그 모순은 [ConsistencyChecker.DeathBeforeBirth]가 든다). 근거 없는
                // 수를 적지도, 이미 적힌 값을 지우지도 않는다.
                val age = SemanticDeathAge.ageAt(birthYear, deathYear) ?: return
                upsertFieldValue(characterId, deathAgeField.id, age.toString())
            }
            SemanticDeathAge.Derivation.FROM_DEATH_AGE -> {
                val deathAgeField = findFieldByRole(fields, SemanticRole.DEATH_AGE) ?: return
                val age = values.firstOrNull { it.fieldDefinitionId == deathAgeField.id }
                    ?.value?.trim()?.toIntOrNull() ?: return
                // 출생연도를 모르면 사망연도를 지어내지 않는다 — 적은 나이만 남는다(자율성).
                val deathYear = SemanticDeathAge.deathYearOf(birthYear, age) ?: return
                upsertStateChange(characterId, CharacterStateChange.KEY_DEATH, deathYear, null, null)
                if (deathDerivation == SemanticAlivePrecedence.DeathDerivation.APPLY) {
                    syncDeathToAlive(characterId, fields, isDead = true)
                } else if (chosenAlive && mayClaimDeathRow) {
                    // '생존' + 연동 켬에서 **역산으로 세운 이력**이다 — 사망연도 갈래와 같은
                    // 표식을 적는다(두 자리가 같은 함수를 쓴다). 남의 행이면 적지 않는다.
                    markAutoDeath(characterId, deathYear)
                } else if (!chosenAlive) {
                    clearAutoDeathMark(characterId)
                }
                // 사망연도 필드값도 함께 적는다 — 이력만 적으면 폼이 빈 칸을 보여 주고,
                // 다음 저장의 접기가 그 빈 칸을 보고 역산을 또 한다.
                findFieldByRole(fields, SemanticRole.DEATH_YEAR)?.let {
                    upsertFieldValue(characterId, it.id, deathYear.toString())
                }
            }
            SemanticDeathAge.Derivation.NONE -> Unit
        }
    }

    /**
     * 출생 파생 정리 — **지운 칸에 해당하는 만큼만** 지운다.
     *
     * 출생연도를 비웠다고 월·일까지 날리면 사용자가 지우지 않은 것을 지우는 것이다. 그래서
     * 연도는 0(미상)으로 내리고 월·일은 그대로 두며, **셋이 다 비면 그때 행을 지운다.**
     * 연도를 비웠으면 그 연도에서 파생된 나이 값도 함께 지운다(안 지우면 나이만 남아
     * 근거 없는 수가 된다).
     */
    private suspend fun clearBirthDerived(
        characterId: Long,
        fields: List<FieldDefinition>,
        clearYear: Boolean,
        clearDate: Boolean
    ) {
        val existing = findStateChange(characterId, CharacterStateChange.KEY_BIRTH)
        if (existing != null) {
            val plan = SemanticClearPlan.planBirthClear(
                existing.year, existing.month, existing.day, clearYear, clearDate
            )
            if (plan.delete) {
                deleteStateChangeByKey(characterId, CharacterStateChange.KEY_BIRTH)
            } else {
                characterRepository.updateStateChange(
                    existing.copy(
                        year = plan.year, month = plan.month, day = plan.day,
                        newValue = buildStateChangeValue(CharacterStateChange.KEY_BIRTH, plan.year)
                    )
                )
            }
        }
        if (clearYear) {
            findFieldByRole(fields, SemanticRole.AGE)?.let { deleteFieldValueIfExists(characterId, it.id) }
        }
    }

    /**
     * 사망 파생 정리 — 사망연도를 비우면 사망 기록이 없어진 것이다.
     *
     * 이 본문은 종전에 `syncFieldToStateChange`의 *"사망연도가 빈 문자열이면"* 갈래에
     * 있었는데, **빈 값을 넘기는 호출처가 하나도 없어 닿지 못하는 코드였다**(필드를 비우면
     * 값 행 자체가 사라진다). 사건 삭제 경로([clearDeathInfo])와 같은 처분을 쓴다.
     *
     * @param rewriteAlive 생존여부까지 '생존'으로 되쓸 것인가. **같은 저장이 생존여부를
     *   명시로 실어 왔으면 `false`다** — 그때 생존여부를 정하는 것은 이쪽이 아니라 그 값이고
     *   ([SemanticAlivePrecedence] — 명시가 파생을 이긴다), 되쓰면 사용자가 방금 고른
     *   '사망'·'불명'이 저장 직후 '생존'으로 돌아간다. `__death` 이력을 지우는 것은 어느
     *   쪽이든 한다 — 사망연도를 비운 것은 사실이기 때문이다(연도 불명 사망은 허용된다).
     */
    private suspend fun clearDeathDerived(
        characterId: Long,
        fields: List<FieldDefinition>,
        rewriteAlive: Boolean
    ) {
        // **사망 기준 나이는 남긴다.** 사망연도 칸을 비운 것은 *연도를 모른다*는 뜻이고
        // (연도 불명 사망은 명시로 허용된다), *"스물에 죽었다"*는 그 자체로 아는 전부다.
        // 지우는 것은 사망 사건 삭제 — 사망 **기록 자체**가 없어질 때뿐이다
        // ('생존' 선택도 종전에는 여기 들었으나, 이제 값을 지우지 않는다 — [DeathWhileAliveLink]).
        deleteStateChangeByKey(characterId, CharacterStateChange.KEY_DEATH)
        // 이력이 없어졌으니 자동 등록 표식도 거둔다 — 안 거두면 지나간 연도를 가리킨다.
        clearAutoDeathMark(characterId)
        if (rewriteAlive) syncDeathToAlive(characterId, fields, isDead = false)
    }

    /**
     * 방향 2: CharacterStateChange 저장 후 → 커스텀 필드값 동기화.
     * 해당 유니버스에 대응 semanticRole 필드가 있으면 CharacterFieldValue를 갱신.
     */
    suspend fun syncStateChangeToField(
        characterId: Long,
        universeId: Long?,
        change: CharacterStateChange
    ) = syncMutex.withLock {
        applyStateChangeToFields(characterId, universeRepository.getFieldsForCharacterScope(universeId), change)
    }

    /**
     * 같은 일을 하되 **세계관 필드 목록을 부르는 쪽이 든다.**
     *
     * 사건 연쇄 이동처럼 한 세계관의 캐릭터 수십·수백을 잇달아 동기화할 때, 위 함수는
     * 캐릭터마다 필드 전량을 다시 읽는다(그 목록은 호출 사이에 바뀌지 않는다). 부르는 쪽이
     * 세계관당 한 번만 읽어 넘기면 그 반복이 사라진다 —
     * 단일 소스는 그대로다(아래 [applyStateChangeToFields] 하나가 판단을 든다).
     */
    suspend fun syncStateChangeToField(
        characterId: Long,
        fields: List<FieldDefinition>,
        change: CharacterStateChange
    ) = syncMutex.withLock {
        applyStateChangeToFields(characterId, fields, change)
    }

    /**
     * **연도만** 필드로 옮긴다 — 출생이면 출생연도 + 연동된 나이, 사망이면 사망연도.
     *
     * 가져오기가 '상태 변화' 시트에서 고친 연도를 살릴 때 쓴다([SemanticYearEditPrecedence]).
     * [syncStateChangeToField]는 이력의 **나머지**까지 옮긴다 — 생일(월·일)을 이력의 옛 값으로
     * 덮고, 사망이면 생존여부를 '사망'으로 되쓴다. 같은 파일이 그 칸들을 명시로 실어 왔으면
     * 그 명시를 지운다(PR #436 리뷰). 생존여부는 뒤의 필드 → 이력 동기화가
     * [SemanticAlivePrecedence]로 정한다.
     */
    suspend fun syncLifeYearToField(
        characterId: Long,
        fields: List<FieldDefinition>,
        fieldKey: String,
        year: Int
    ) = syncMutex.withLock {
        // **연도 0은 '모름'이다** — 고친 것이 모름이면 옛 연도를 남기지 않고 비운다. 남기면 뒤의
        // 필드 → 이력 동기화가 그 옛 연도로 방금 고친 이력을 도로 덮는다(PR #436 리뷰).
        // 출생이면 연동된 나이도 함께 비운다(남은 나이가 같은 일을 한다).
        if (year == 0) {
            when (fieldKey) {
                CharacterStateChange.KEY_BIRTH -> {
                    findFieldByRole(fields, SemanticRole.BIRTH_YEAR)?.let { deleteFieldValueIfExists(characterId, it.id) }
                    if (standardYearSyncHelper.isLinked(characterId)) {
                        findFieldByRole(fields, SemanticRole.AGE)?.let { deleteFieldValueIfExists(characterId, it.id) }
                    }
                }
                CharacterStateChange.KEY_DEATH ->
                    findFieldByRole(fields, SemanticRole.DEATH_YEAR)?.let { deleteFieldValueIfExists(characterId, it.id) }
            }
            return@withLock
        }
        when (fieldKey) {
            CharacterStateChange.KEY_BIRTH -> {
                findFieldByRole(fields, SemanticRole.BIRTH_YEAR)?.let { upsertFieldValue(characterId, it.id, year.toString()) }
                syncBirthYearToAge(characterId, year, fields)
                // 출생연도가 움직이면 사망 시점 나이도 움직인다 — 사망연도를 알 때만.
                findStateChange(characterId, CharacterStateChange.KEY_DEATH)?.year
                    ?.let { syncDeathAgeFromYears(characterId, it, fields, birthYearOverride = year) }
            }
            CharacterStateChange.KEY_DEATH -> {
                findFieldByRole(fields, SemanticRole.DEATH_YEAR)?.let { upsertFieldValue(characterId, it.id, year.toString()) }
                // 고친 사망연도에서 사망 기준 나이도 다시 센다 — 안 세면 옛 나이가 남아
                // 방금 고친 연도와 어긋난다(정합성 카드가 그 어긋남을 든다).
                syncDeathAgeFromYears(characterId, year, fields)
            }
        }
    }

    private suspend fun applyStateChangeToFields(
        characterId: Long,
        fields: List<FieldDefinition>,
        change: CharacterStateChange
    ) {
        when (change.fieldKey) {
            CharacterStateChange.KEY_BIRTH -> {
                // year → birth_year 필드
                val birthYearField = findFieldByRole(fields, SemanticRole.BIRTH_YEAR)
                if (birthYearField != null && change.year != 0) {
                    upsertFieldValue(characterId, birthYearField.id, change.year.toString())
                }
                // **연동된 나이도 함께 맞춘다** — 반대 방향(출생연도 필드 → 이력)이 하는 일과 같다.
                // 안 맞추면 남은 옛 나이가 다음 필드 → 이력 동기화의 AGE 갈래에서 출생연도를
                // 역산해 **방금 고친 연도를 도로 덮는다**(PR #436 리뷰 — 기준연도 1000·나이 30이면
                // 970→980 편집이 970으로 돌아간다). 연도 0(모름)은 위와 같이 건드리지 않는다.
                if (change.year != 0) {
                    syncBirthYearToAge(characterId, change.year, fields)
                    // 출생연도가 움직이면 사망 기준 나이도 움직인다 — 사망연도를 알 때만. 필드 → 이력
                    // 방향(위 `KEY_BIRTH` 갈래)과 엑셀 연도 동기화가 이미 하는 일이고, 이 갈래(개별 이력·연표)만
                    // 빠져 있어 출생 100→110 수정 뒤에도 나이 50이 남았다(코덱스 검토 2026.12.04 — 기대 40).
                    findStateChange(characterId, CharacterStateChange.KEY_DEATH)?.year?.takeIf { it != 0 }
                        ?.let { syncDeathAgeFromYears(characterId, it, fields, birthYearOverride = change.year) }
                }
                // month/day → birth_date 필드
                val birthDateField = findFieldByRole(fields, SemanticRole.BIRTH_DATE)
                if (birthDateField != null && change.month != null && change.day != null) {
                    upsertFieldValue(
                        characterId, birthDateField.id,
                        BirthDateFormat.of(change.month, change.day)
                    )
                }
            }
            CharacterStateChange.KEY_DEATH -> {
                val deathYearField = findFieldByRole(fields, SemanticRole.DEATH_YEAR)
                if (deathYearField != null && change.year != 0) {
                    upsertFieldValue(characterId, deathYearField.id, change.year.toString())
                }
                // 타임라인에서 사망 추가 시 alive 필드도 동기화
                syncDeathToAlive(characterId, fields, isDead = true)
                // 사망 기준 나이도 함께 채운다 — 연표로 들어온 사망도 필드 저장과 같은 결과를
                // 내야 한다(이 방향에는 «둘 다 실려 왔는가»가 없다: 이력 하나가 입력이다).
                if (change.year != 0) syncDeathAgeFromYears(characterId, change.year, fields)
            }
        }
    }

    /**
     * 출생 정보를 거둔다 — 사건을 지우며 사용자가 함께 지우기로 고른 인물에게만 쓴다.
     * - __birth CharacterStateChange 삭제
     * - birth_year, age, birth_date 필드값 클리어
     */
    suspend fun clearBirthInfo(characterId: Long, universeId: Long?) = syncMutex.withLock {
        val fields = universeRepository.getFieldsForCharacterScope(universeId)
        deleteStateChangeByKey(characterId, CharacterStateChange.KEY_BIRTH)
        findFieldByRole(fields, SemanticRole.BIRTH_YEAR)?.let { deleteFieldValueIfExists(characterId, it.id) }
        findFieldByRole(fields, SemanticRole.AGE)?.let { deleteFieldValueIfExists(characterId, it.id) }
        findFieldByRole(fields, SemanticRole.BIRTH_DATE)?.let { deleteFieldValueIfExists(characterId, it.id) }
    }

    /**
     * 사망 정보를 거둔다 — 사건을 지우며 사용자가 함께 지우기로 고른 인물에게만 쓴다.
     * - __death CharacterStateChange 삭제
     * - death_year 필드값 클리어
     * - alive 필드를 "생존"으로 복원 (출생 기록이 있을 때) 또는 클리어
     */
    suspend fun clearDeathInfo(characterId: Long, universeId: Long?) = syncMutex.withLock {
        val fields = universeRepository.getFieldsForCharacterScope(universeId)
        deleteStateChangeByKey(characterId, CharacterStateChange.KEY_DEATH)
        clearAutoDeathMark(characterId)
        findFieldByRole(fields, SemanticRole.DEATH_YEAR)?.let { deleteFieldValueIfExists(characterId, it.id) }
        // 사망 **기록 자체**가 없어진 것이므로 사망 기준 나이도 함께 지운다. 사망연도 칸만
        // 비우는 [clearDeathDerived]와는 다르다 — 그쪽은 연도만 모른다. **'생존' 선택과도 다르다** —
        // 그쪽은 이제 아무 값도 지우지 않는다([DeathWhileAliveLink]). 여기 남는 것은
        // *사용자가 사망 정보까지 지우기로 골랐다*는 명시적 삭제뿐이다.
        findFieldByRole(fields, SemanticRole.DEATH_AGE)?.let { deleteFieldValueIfExists(characterId, it.id) }
        syncDeathToAlive(characterId, fields, isDead = false)
    }

    /** 생일(월·일) 필드만 비운다 — 사건의 월이 바뀌어 옛 생일의 근거가 사라졌을 때. */
    suspend fun clearBirthDate(characterId: Long, fields: List<FieldDefinition>) = syncMutex.withLock {
        findFieldByRole(fields, SemanticRole.BIRTH_DATE)?.let { deleteFieldValueIfExists(characterId, it.id) }
    }

    /** standardYear 연동 활성 여부를 외부에서 확인할 수 있도록 프록시 제공 */
    suspend fun isLinked(characterId: Long): Boolean =
        standardYearSyncHelper.isLinked(characterId)

    private fun findFieldByRole(fields: List<FieldDefinition>, role: SemanticRole): FieldDefinition? {
        return fields.find { SemanticRole.fromConfig(it.config) == role }
    }

    /**
     * 이 캐릭터의 [fieldKey] **정본 행**. 쓰는 쪽(여기)과 읽는 쪽이 같은 행을 집게
     * [SingletonStateChanges.pick]이 든다 — 종전 `find`는 DAO의 `ORDER BY`에 기댄 답이라
     * 그 차례를 아는 사람만 두 자리가 같다는 것을 알 수 있었다(R-50).
     */
    private suspend fun findStateChange(characterId: Long, fieldKey: String): CharacterStateChange? {
        val changes = characterRepository.getChangesByCharacterList(characterId)
        return SingletonStateChanges.pick(changes, fieldKey)
    }

    private suspend fun upsertStateChange(
        characterId: Long,
        fieldKey: String,
        year: Int,
        month: Int?,
        day: Int?
    ) {
        val existing = findStateChange(characterId, fieldKey)
        if (existing != null) {
            characterRepository.updateStateChange(
                existing.copy(
                    year = if (year != 0) year else existing.year,
                    month = month ?: existing.month,
                    day = day ?: existing.day,
                    newValue = buildStateChangeValue(fieldKey, if (year != 0) year else existing.year)
                )
            )
        } else {
            characterRepository.insertStateChange(
                CharacterStateChange(
                    characterId = characterId,
                    year = year,
                    month = month,
                    day = day,
                    fieldKey = fieldKey,
                    newValue = buildStateChangeValue(fieldKey, year)
                )
            )
        }
    }

    private fun buildStateChangeValue(fieldKey: String, year: Int): String {
        return when (fieldKey) {
            CharacterStateChange.KEY_BIRTH -> year.toString()
            CharacterStateChange.KEY_DEATH -> year.toString()
            else -> ""
        }
    }

    /**
     * 출생연도 변경 시, standardYear가 있고 연동 활성이면 age 필드를 자동 갱신.
     */
    /** 연동 중인 인물의 나이와 출생연도가 둘 다 적혀 있는데 작품의 표준연도로 셈하면 맞지 않는가. */
    private suspend fun ageAndBirthDiffer(
        characterId: Long, fields: List<FieldDefinition>, values: List<CharacterFieldValue>
    ): Boolean {
        fun year(role: SemanticRole) = findFieldByRole(fields, role)?.let { field ->
            values.find { it.fieldDefinitionId == field.id }?.value?.trim()?.toIntOrNull()
        }
        val age = year(SemanticRole.AGE) ?: return false
        val birth = year(SemanticRole.BIRTH_YEAR) ?: return false
        val standard = getNovelForCharacter(characterId)?.standardYear ?: return false
        return standard - birth != age && standardYearSyncHelper.isLinked(characterId)
    }

    private suspend fun syncBirthYearToAge(characterId: Long, birthYear: Int, fields: List<FieldDefinition>) {
        val novel = getNovelForCharacter(characterId) ?: return
        val stdYear = novel.standardYear ?: return
        if (!standardYearSyncHelper.isLinked(characterId)) return
        val ageField = findFieldByRole(fields, SemanticRole.AGE) ?: return
        val age = stdYear - birthYear
        upsertFieldValue(characterId, ageField.id, if (age >= 0) age.toString() else "")
    }

    /**
     * 사망연도가 정해졌을 때 **사망 기준 나이**를 채운다 — 출생연도는 `__birth` 정본 행에서 읽는다.
     *
     * 산수는 [SemanticDeathAge.ageAt]이 들고, 그것이 null이면(연도가 모자라거나 사망이 출생보다
     * 앞선다) **아무것도 쓰지 않는다** — 근거 없는 수를 필드에 남기지 않고, 이미 적힌 값도
     * 지우지 않는다(사용자가 적은 값일 수 있다. 모순은 [ConsistencyChecker]가 말한다).
     */
    private suspend fun syncDeathAgeFromYears(
        characterId: Long,
        deathYear: Int,
        fields: List<FieldDefinition>,
        birthYearOverride: Int? = null
    ) {
        val deathAgeField = findFieldByRole(fields, SemanticRole.DEATH_AGE) ?: return
        // **방금 쓴 출생연도를 부르는 쪽이 넘길 수 있다** — 같은 호출에서 `__birth`를 고친
        // 자리는 그 값을 이미 알고, 다시 읽으면 쓰기 차례에 답이 달린다.
        val birthYear = birthYearOverride ?: findStateChange(characterId, CharacterStateChange.KEY_BIRTH)?.year
        val age = SemanticDeathAge.ageAt(birthYear, deathYear) ?: return
        upsertFieldValue(characterId, deathAgeField.id, age.toString())
    }

    private suspend fun getNovelForCharacter(characterId: Long): com.novelcharacter.app.data.model.Novel? {
        if (novelRepository == null) return null
        val character = characterRepository.getCharacterById(characterId) ?: return null
        val novelId = character.novelId ?: return null
        return novelRepository.getNovelById(novelId)
    }

    private suspend fun upsertFieldValue(characterId: Long, fieldId: Long, value: String) {
        val existing = characterRepository.getFieldValue(characterId, fieldId)
        if (existing != null) {
            characterRepository.updateFieldValue(existing.copy(value = value))
        } else {
            characterRepository.insertFieldValue(
                CharacterFieldValue(
                    characterId = characterId,
                    fieldDefinitionId = fieldId,
                    value = value
                )
            )
        }
    }

    // ── 생존여부 ↔ 사망연도 연동 헬퍼 ──

    /**
     * 사망연도 변경 시 alive 필드를 자동 갱신.
     * @param isDead true면 사망 확정, false면 사망연도 클리어됨
     */
    private suspend fun syncDeathToAlive(characterId: Long, fields: List<FieldDefinition>, isDead: Boolean) {
        val aliveField = findFieldByRole(fields, SemanticRole.ALIVE) ?: return
        val config = try { JSONObject(aliveField.config) } catch (_: Exception) { return }
        val targetValue = if (isDead) {
            config.stringOr("deadValue", "")
        } else {
            val hasBirth = findStateChange(characterId, CharacterStateChange.KEY_BIRTH) != null
            if (hasBirth) config.stringOr("aliveValue", "") else ""
        }
        if (targetValue.isNotBlank()) {
            upsertFieldValue(characterId, aliveField.id, targetValue)
            upsertAliveStateChange(
                characterId,
                if (isDead) CharacterStateChange.ALIVE_MARKER_DEAD
                else CharacterStateChange.ALIVE_MARKER_ALIVE
            )
        } else {
            deleteFieldValueIfExists(characterId, aliveField.id)
            deleteStateChangeByKey(characterId, CharacterStateChange.KEY_ALIVE)
        }
    }

    private suspend fun upsertAliveStateChange(characterId: Long, status: String) {
        val existing = findStateChange(characterId, CharacterStateChange.KEY_ALIVE)
        if (existing != null) {
            characterRepository.updateStateChange(existing.copy(newValue = status))
        } else {
            characterRepository.insertStateChange(
                CharacterStateChange(
                    characterId = characterId,
                    year = 0,
                    fieldKey = CharacterStateChange.KEY_ALIVE,
                    newValue = status
                )
            )
        }
    }

    private suspend fun deleteStateChangeByKey(characterId: Long, fieldKey: String) {
        val existing = findStateChange(characterId, fieldKey)
        if (existing != null) {
            // 파생 정리는 휴지통 스냅샷을 남기지 않는다 — 이 이력을 지우게 만든 원인(출생·사망
            // 사건 삭제, 필드값 변경)의 스냅샷이 이미 담고 있다. 여기서 또 담으면 같은 이력이
            // 두 벌 남아 복원이 중복되고, 휴지통에는 사용자가 지운 적 없는 항목이 쌓인다.
            characterRepository.deleteStateChange(existing, snapshot = false)
        }
    }

    /**
     * 이 저장 **전에** 사망 기록이 있었는가 — 이력 행이나 사망연도 필드값 어느 쪽이든.
     *
     * *정말 지운 저장*과 *처음부터 빈 칸이었던 저장*을 가르는 데만 쓴다(위 `deathYearEmptied`).
     * 둘을 봐야 하는 이유: 보통은 이력과 필드값이 함께 서지만, 가져오기·복원이 한쪽만 남긴
     * 데이터가 실재한다 — 한쪽만 보면 그 데이터에서 판정이 뒤집힌다.
     */
    private suspend fun hadDeathRecord(characterId: Long, fields: List<FieldDefinition>): Boolean {
        if (findStateChange(characterId, CharacterStateChange.KEY_DEATH) != null) return true
        val deathYearField = findFieldByRole(fields, SemanticRole.DEATH_YEAR) ?: return false
        return characterRepository.getValuesByCharacterList(characterId)
            .any { it.fieldDefinitionId == deathYearField.id && it.value.isNotBlank() }
    }

    /**
     * 자동 등록한 `__death`의 **출처 표식**을 적는다 — 그 연도까지 함께
     * ([DeathWhileAliveLink]의 `auto:<연도>`).
     *
     * 세 자리가 이 함수를 쓴다(사망연도 갈래 · 사망 기준 나이 역산 · 가져오기 꼬리). 표식 글자를
     * 자리마다 적으면 한쪽만 고쳐졌을 때 **끔이 사용자의 사망 이력을 거둬 가고 아무도 그 사실을
     * 모른다** — 그 부류를 막는 것이 이 함수다(R-51).
     */
    private suspend fun markAutoDeath(characterId: Long, year: Int) {
        upsertDeathLinkRow(characterId, DeathWhileAliveLink.valueFor(enabled = true, autoYear = year))
    }

    /**
     * **이 `__death`는 우리 것이 아니다**를 적는다 — 적혀 있던 자동 연도를 거둔다.
     *
     * 사용자가 '사망'·'불명'을 고르거나 생존여부를 비운 저장에서 부른다. 안 거두면 표식이
     * *지나간 자동 등록*을 계속 가리키고, 사용자가 그 뒤 **같은 연도로** 사망을 적어 두면
     * 나중에 연동을 끌 때 [revertAutoDeath]가 **사용자의 이력을 거둬 간다.** 그 자리를 막는다.
     *
     * 행이 없으면 아무것도 하지 않는다 — 행 부재는 *"끈 적 없고 자동 등록도 없다"*이고
     * 그것이 이미 맞는 상태다(없는 행을 만들면 모든 캐릭터에 내부 행이 하나 생긴다).
     */
    private suspend fun clearAutoDeathMark(characterId: Long) {
        val existing = findStateChange(characterId, DeathWhileAliveLink.KEY) ?: return
        if (DeathWhileAliveLink.autoYear(existing.newValue) == null) return
        characterRepository.updateStateChange(existing.copy(newValue = DeathWhileAliveLink.AUTO))
    }

    /**
     * 연동을 끈 캐릭터에서 **자동 등록분만** 거둔다.
     *
     * 판정은 [DeathWhileAliveLink.shouldRevert]가 든다 — 적어 둔 자동 연도와 현재 `__death`
     * 연도가 같을 때만 거둔다. 다르면 그 사이 사용자가 손으로 고쳤거나 다른 연도를 적은 것이다.
     *
     * **표식 행은 `none`으로 남긴다** — 꺼져 있다는 사실 자체가 캐릭터별 설정이고,
     * 정합성 검사가 그 캐릭터를 검사에서 빼는 근거이기도 하다(`__std_year_link = none`이
     * [ConsistencyChecker]에서 하는 것과 같다).
     */
    private suspend fun revertAutoDeath(characterId: Long) {
        val changes = characterRepository.getChangesByCharacterList(characterId)
        val rowValue = DeathWhileAliveLink.rowValueIn(changes)
        val currentDeathYear = SingletonStateChanges
            .pick(changes, CharacterStateChange.KEY_DEATH)?.year
        if (DeathWhileAliveLink.shouldRevert(rowValue, currentDeathYear)) {
            deleteStateChangeByKey(characterId, CharacterStateChange.KEY_DEATH)
        }
        upsertDeathLinkRow(characterId, DeathWhileAliveLink.NONE)
    }

    /**
     * 캐릭터별 사망 이력 연동 토글을 적는다 — **화면이 부르는 문**(요청 ③).
     *
     * 끄면 자동 등록분을 함께 거둔다(요청 ④). 켜는 것만으로는 이력이 서지 않는다 — 다음 저장의
     * 동기화가 사망연도를 보고 세운다(폼은 토글과 값을 **한 저장으로** 넘긴다).
     */
    suspend fun setDeathWhileAliveLinked(characterId: Long, linked: Boolean) = syncMutex.withLock {
        if (linked) {
            upsertDeathLinkRow(characterId, DeathWhileAliveLink.AUTO)
        } else {
            revertAutoDeath(characterId)
        }
    }

    /** 캐릭터별 토글의 현재 값 — 행이 없으면 필드 설정을 따른다. */
    suspend fun isDeathWhileAliveLinked(characterId: Long, fields: List<FieldDefinition>): Boolean =
        DeathWhileAliveLink.enabled(
            findFieldByRole(fields, SemanticRole.DEATH_YEAR)?.config,
            characterRepository.getChangesByCharacterList(characterId)
        )

    private suspend fun upsertDeathLinkRow(characterId: Long, value: String) {
        val existing = findStateChange(characterId, DeathWhileAliveLink.KEY)
        if (existing != null) {
            if (existing.newValue == value) return
            characterRepository.updateStateChange(existing.copy(newValue = value))
        } else {
            characterRepository.insertStateChange(
                CharacterStateChange(
                    characterId = characterId,
                    // **year 0이다** — 시간축과 무관한 시스템 행이라는 뜻이고, 연표·시점뷰가
                    // 그 사실로 이 행을 걸러낸다(`TimeSliderHelper`). 자동 등록 연도를 이 칸에
                    // 적으면 토글이 연표에 사건처럼 선다 — 그래서 연도는 `newValue`가 든다.
                    year = 0,
                    fieldKey = DeathWhileAliveLink.KEY,
                    newValue = value
                )
            )
        }
    }

    private suspend fun deleteFieldValueIfExists(characterId: Long, fieldId: Long) {
        characterRepository.deleteFieldValue(characterId, fieldId)
    }
}
