package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterStateChange

/**
 * **'생존'인데 사망연도가 적혔을 때 — 지우지 않고 사망 이력으로 넘긴다**의 계약
 * (순수 로직 — JVM 시험 대상).
 *
 * ## 왜 생겼는가 — 저장이 사용자의 값을 말없이 지웠다
 *
 * 종전 [SemanticFieldSyncHelper]의 `ALIVE` 갈래는 표식이 '생존'이면 사망연도 필드값과
 * 사망 기준 나이 필드값, 그리고 `__death` 이력을 **고지 한 줄 없이 지웠다.** 엑셀 가져오기도
 * 같은 경로를 지나므로(`ExcelImportService.runPostImportSemanticSync`) 파일에 적어 둔
 * 사망연도가 들어온 뒤 사라지고 결과에도 적히지 않았다 — 개발 의도 2번(변수 제어)에 어긋난다.
 *
 * 처방은 **지우는 대신 넘기는 것**이다. '생존' + 사망연도는 모순이 아니라 한 사실의 두 면이다:
 * *표준연도에는 살아 있고 그 뒤에 죽는 인물*. [AliveAtYear]가 이미 *"사망연도 이전 시점이면
 * 살아 있다"*를 판정하므로 `__death`를 세워도 표준연도의 판정은 '생존'으로 남는다.
 *
 * ## 두 층으로 사용자가 가린다 (자율성 — 개발 의도 3번)
 *
 * 1. **필드 설정** — 사망연도 필드의 `config`에 [CONFIG_KEY]. 없으면 **켬**이다([enabledInConfig]).
 * 2. **캐릭터별 토글** — [KEY] 상태변화 한 행. 있으면 그것이 필드 설정을 **이긴다**([enabled]).
 *
 * 기본이 켬인 근거: 끔이 기본이면 업데이트 뒤에도 기존 사용자의 값이 계속 사라진다. 이 작업이
 * 고치려는 것이 그 유실이다.
 *
 * ## 한 행이 토글과 **출처 표식**을 함께 든다 (사용자 확정 2026.11.29)
 *
 * 끔이 자동 등록분만 거두고 **사용자가 손으로 적은 사망 이력은 건드리지 않으려면**, 그 행이
 * 자동 등록된 것인지 알아야 한다. 그 사실을 [KEY] 행의 `newValue`에 함께 적는다:
 *
 * | `newValue` | 뜻 |
 * |---|---|
 * | `none` | 끔 |
 * | `auto` | 켬 — 자동으로 등록한 이력이 없다 |
 * | `auto:1303` | 켬 — **1303년을 자동으로 등록했다** |
 *
 * 고른 근거:
 * - **스키마를 늘리지 않는다.** 상태변화 표에 컬럼을 더하면 Room 마이그레이션이 붙고, 엑셀
 *   왕복을 지키려면 사용자가 보는 열이 하나 늘어난다(없으면 왕복 한 번에 표식이 사라져
 *   끔이 되돌릴 대상을 잃는다).
 * - **엑셀 왕복이 공짜다.** 상태변화 시트는 모든 행을 그대로 싣고 되읽으므로 이 행도 함께 돈다.
 * - **선례가 있다.** [StandardYearLink]가 캐릭터별 연동 켬/끔을 `__std_year_link`(year 0)
 *   상태변화로 두는 것과 같은 모양·같은 자리다.
 *
 * ## 연도 대조가 되돌리기의 안전이다
 *
 * [shouldRevert]가 그 판정 하나를 든다 — `auto:1303`이고 현재 `__death`가 1303년이면 **우리가
 * 세운 행**이므로 거둔다. 연도가 다르거나 표식이 `auto`뿐이면 사용자가 손으로 적은 이력이므로
 * 남긴다. 이 술어가 두 자리에 따로 적히면(저장 경로와 엑셀 꼬리) 한쪽만 고쳤을 때 **사용자의
 * 사망 이력이 사라지고 아무도 그 사실을 모른다** — 그래서 여기 하나로 둔다(R-51).
 */
object DeathWhileAliveLink {

    /** 캐릭터별 켬/끔과 자동 등록 연도를 담는 시스템 상태변화의 필드 키. */
    const val KEY = "__death_link"

    /** 사망연도 필드 `config`의 설정 키. 없으면 켬이다. */
    const val CONFIG_KEY = "deathWhileAlive"

    /** 끔 — 사망연도를 적어도 사망 이력을 만들지 않는다(값은 그대로 둔다). */
    const val NONE = "none"

    /** 켬 — 자동으로 등록한 이력이 아직 없다. */
    const val AUTO = "auto"

    private const val AUTO_PREFIX = "$AUTO:"

    /**
     * 필드 설정이 켜져 있는가. **설정이 없으면 켬이다** — 이 기본값이 적힌 자리는 여기 하나뿐이다.
     *
     * config를 못 읽어도 켬이다. 모른다고 끄면 사망연도를 적은 사용자가 이력을 영영 못 받고,
     * 그것이 이 작업이 고치려는 바로 그 유실이다([SemanticAlivePrecedence]의 같은 판단).
     */
    fun enabledInConfig(configJson: String?): Boolean {
        val json = configJson ?: return true
        if (!json.contains(CONFIG_KEY)) return true
        return try {
            org.json.JSONObject(json).optBoolean(CONFIG_KEY, true)
        } catch (_: Exception) {
            true
        }
    }

    /** 토글이 저장할 값. 켬이면 자동 등록 연도를 함께 싣는다(없으면 [AUTO]). */
    fun valueFor(enabled: Boolean, autoYear: Int? = null): String =
        if (!enabled) NONE else if (autoYear == null) AUTO else "$AUTO_PREFIX$autoYear"

    /** 이 값이 '끔'을 뜻하는가. `null`(= 그런 행이 없다)은 **끔이 아니다** — 끈 적이 없으면 켜져 있다. */
    fun isOff(newValue: String?): Boolean = newValue == NONE

    /** 이 값이 적어 둔 **자동 등록 연도**. 켬이 아니거나 등록분이 없으면 null. */
    fun autoYear(newValue: String?): Int? {
        val raw = newValue ?: return null
        if (!raw.startsWith(AUTO_PREFIX)) return null
        return raw.removePrefix(AUTO_PREFIX).trim().toIntOrNull()
    }

    /** 한 캐릭터의 상태변화 목록에서 [KEY] 행의 값. 없으면 null. */
    fun rowValueIn(changes: List<CharacterStateChange>): String? =
        changes.find { it.fieldKey == KEY }?.newValue

    /** 캐릭터별 토글이 **명시적으로 끔**인가. 행이 없으면 false. */
    fun isOffIn(changes: List<CharacterStateChange>): Boolean = isOff(rowValueIn(changes))

    /** 캐릭터별 행이 적어 둔 자동 등록 연도. */
    fun autoYearIn(changes: List<CharacterStateChange>): Int? = autoYear(rowValueIn(changes))

    /**
     * 최종 판정 — **캐릭터별 행이 있으면 그것이 필드 설정을 이긴다**(요청 ③: 캐릭터별 설정이다).
     *
     * @param deathYearConfig 사망연도 역할 필드의 `config`. 그 필드가 없으면 null — 그때는
     *   판정할 것이 없으므로 [enabledInConfig]의 기본값(켬)을 그대로 쓴다(부르는 쪽이 사망연도
     *   필드 없이 이 함수를 쓸 자리는 없지만, 기본값이 두 뜻을 갖지 않게 한다).
     */
    fun enabled(deathYearConfig: String?, changes: List<CharacterStateChange>): Boolean {
        val row = rowValueIn(changes) ?: return enabledInConfig(deathYearConfig)
        return !isOff(row)
    }

    /**
     * 끔으로 돌릴 때 **이 `__death` 행을 거둬야 하는가.**
     *
     * @param rowValue [KEY] 행의 값(끄기 **전**의 것 — 자동 등록 연도가 거기 적혀 있다)
     * @param currentDeathYear 지금 남아 있는 `__death` 행의 연도. 행이 없으면 null
     *
     * 자동 등록 연도와 현재 연도가 **같을 때만** true다. 다르면 그 사이에 사용자가 손으로
     * 고쳤거나 다른 연도를 적은 것이므로 남긴다.
     */
    fun shouldRevert(rowValue: String?, currentDeathYear: Int?): Boolean {
        val auto = autoYear(rowValue) ?: return false
        return currentDeathYear != null && auto == currentDeathYear
    }

    /**
     * 이 `__death` 행에 **자동 표식을 적어도 되는가** — 즉 *우리 행인가*.
     *
     * 되는 경우는 둘뿐이다:
     *  - 저장 전에 행이 **없었다**(`existingDeathYear == null`) — 이번에 우리가 세운다.
     *  - 있었지만 **이미 우리 표식이 그 연도를 가리키고 있었다** — 지난 저장에서 우리가 세운 행이다.
     *
     * 그 밖(사용자가 상태변화 창에서 손으로 적은 행, 사망 사건이 세운 행)에는 적지 않는다.
     * 적어 버리면 **출처가 덮여** [shouldRevert]의 연도 대조가 더는 지켜 주지 못하고, 토글을
     * 끄는 순간 사용자의 이력이 설명까지 함께 사라진다(개발 의도 2번 — 변수 제어).
     *
     * @param rowValue 저장 **전**의 [KEY] 행 값
     * @param existingDeathYear 저장 **전**의 `__death` 연도. 행이 없었으면 null
     */
    fun mayClaim(rowValue: String?, existingDeathYear: Int?): Boolean =
        existingDeathYear == null || shouldRevert(rowValue, existingDeathYear)
}
