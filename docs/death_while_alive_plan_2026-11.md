# 생존 상태의 사망연도 — 지우지 않고 이력으로 넘긴다 (설계)

사용자 지정 작업(2026.11.29, 새 세션)의 설계 정본이다. 공통 작업 절차는 [AGENTS.md](../AGENTS.md),
제품 원칙은 [CLAUDE.md](../CLAUDE.md)를 따른다. 현재 상태는 [status.md](status.md)에 있다.
직전 작업(사망 기준 나이 · 양방향 관계 호칭)의 설계는
[relationship_label_death_age_plan_2026-11.md](relationship_label_death_age_plan_2026-11.md)이며,
이 판은 그 작업이 더한 `death_age` 역할의 처분까지 같은 규칙으로 맞춘다.

---

## 0. 착수 시점의 코드 상태 (2026.11.29 실측)

작업 브랜치 `claude/epic-sagan-f7lhh3`(직전 작업 `89e53fb` + 상태 문서 `16536fc`, 미커밋 없음).
착수 기준선은 status.md 4장의 2026.11.29판이다 — 순수 JVM **4,469 OK** · 컴파일 프로브 **585** ·
뷰 프로브 **77** · `tools/check_*.sh` 전수 실패 0 · Room 스키마 **v61**.

### 0-1. 결함 (코드로 확인)

`util/SemanticFieldSyncHelper.kt`의 `applyFieldsToStateChange` → `SemanticRole.ALIVE` 갈래
(현행 178~192행):

```kotlin
if (marker == CharacterStateChange.ALIVE_MARKER_ALIVE) {
    findFieldByRole(fields, SemanticRole.DEATH_YEAR)?.let { deleteFieldValueIfExists(characterId, it.id) }
    findFieldByRole(fields, SemanticRole.DEATH_AGE)?.let  { deleteFieldValueIfExists(characterId, it.id) }
    deleteStateChangeByKey(characterId, CharacterStateChange.KEY_DEATH)
}
```

- **고지가 한 줄도 없다.** 사용자가 적은 사망연도·사망 기준 나이가 저장 한 번에 사라진다.
- `SemanticAlivePrecedence.DeathDerivation.SKIP`이 그 삭제를 전제로 서 있다 — DEATH_YEAR 갈래가
  *"ALIVE 갈래가 지울 것이니 나는 적지 않는다"*로 비켜 준다.
- **엑셀 가져오기도 같은 경로다** — `excel/ExcelImportService.kt`의 `runPostImportSemanticSync`가
  캐릭터마다 `syncFieldToStateChange`를 부르므로, 파일에 적어 둔 사망연도가 들어온 뒤 사라지고
  `ImportResult`의 경고·오류 어디에도 적히지 않는다.
- 개발 의도 2번(변수 제어 — 사용자의 값을 조용히 유실하지 않는다)에 정면으로 어긋난다.

### 0-2. 기존 설비 (이 판이 올라설 자리)

| 자리 | 지금 하는 일 | 이 판에서의 쓸모 |
|---|---|---|
| `util/AliveAtYear.kt` | `__alive`·`__death`·`__birth`로 *어느 해에 살아 있는가* 판정. **사망연도 이전 시점이면 ALIVE** | 넘긴 `__death`가 이미 올바르게 읽힌다 — 소비처를 고칠 것이 없다 |
| `util/StandardYearLink.kt` | 캐릭터별 연동 켬/끔을 `__std_year_link`(year 0) 상태변화로 둔다 | 캐릭터별 토글의 **선례** |
| `util/SemanticAlivePrecedence.kt` | 루프 전에 한 번 접는 '명시가 파생을 이긴다' 판정 | 새 규칙을 이 접기 **안에서** 바꾼다(루프 차례가 답을 바꾸지 못하게) |
| `util/SemanticDeathAge.kt` | 사망연도 ↔ 사망 기준 나이 상호 파생(루프 **뒤**) | 같은 링크 판정을 쓴다 — 두 칸의 처분이 한 규칙 |
| `util/ConsistencyChecker.kt` + `ui/assistant/AssistantProviders.kt` | 모순을 *고치지 않고 말하는* 카드 자리 | 남는 모순(표준연도에 이미 죽어 있다)의 고지 |
| `ui/character/DynamicFieldFormBuilder.kt` | 필드 오른쪽 인라인 버튼 문법(🎲 ✨ 🧍 ⓘ) | 캐릭터별 토글이 설 자리 |
| `ui/field/FieldEditDialog.kt` | 역할별 조건부 구역(`linkageRuleContainer` — AGE 전용) | 필드 설정 스위치가 설 자리, **같은 삽입점** |
| `excel/ExcelImporter.kt` | 묻는 창 셋(옵션 · 미리보기 · 동명이인) + `reportAskUnanswered` 규약 | 행별 토글 창의 형제 자리 |

---

## 1. 규칙 — 지우는 대신 넘긴다

### 1-1. 뜻

생존여부가 **'생존'**인데 사망연도가 적혀 있다 = *"표준연도에는 살아 있고 그 뒤에 죽는 인물"*이다.
`AliveAtYear.resolve`가 이미 **사망연도 이전 시점이면 ALIVE**를 내므로, `__death`를 등록해도
표준연도의 판정은 '생존'으로 남는다. 즉 **두 값이 모순이 아니라 한 사실의 두 면**이다.

### 1-2. 세 상태

| 연동 | 사망연도 필드값 | `__death` 이력 | 표준연도 판정 |
|---|---|---|---|
| **켬**(기본) | 그대로 둔다 | 등록한다(자동 표식과 함께) | 사망연도 이후면 사망, 이전이면 생존 |
| **끔** | **그대로 둔다** | 만들지 않는다 / 자동 등록분을 되돌린다 | 생존 |
| (종전) | **지운다 — 고지 없음** | 지운다 | 생존 |

**끔은 이력을 거두고, 값은 남긴다** (사용자 확정 2026.11.29 — 3장 Q2).

- **없어지는 것**은 사망연도·사망 기준 나이 **필드값**을 말없이 지우던 갈래다. 사용자가 적은
  글자를 앱이 치우는 자리가 남아 있으면 같은 결함이 토글 뒤에 숨는 것뿐이다(변수 제어).
- **남는 것**은 자동 등록된 `__death` **상태변화**를 지우는 일이다 — 그것이 곧 끔의 일이다.
  사용자가 말한 경로가 이것이다: *켜 둔 채로 사망연도를 적어 이력이 생겼는데, 그냥 사망연도
  칸으로만 쓰고 싶어져 끈다* → 이미 생긴 이력은 끔이 거둬 간다. 손으로 적은 사망 이력은
  건드리지 않는다(그 분간이 2-2의 출처 표식이 필요한 이유다).

즉 끔의 뜻은 *"이 칸을 사망 이력으로 쓰지 않는다"*이고, 값을 치우는 것은 사용자가 그 칸을
비우는 일이다.

### 1-3. 사망 기준 나이도 같은 규칙

`death_age`는 `__birth`·`__death`에서 파생되는 수이므로(새 상태변화 키가 없다) 처분이 자동으로
따라온다:

- **켬** — 사망 기준 나이만 적힌 캐릭터는 `SemanticDeathAge.deathYearOf`로 역산한 `__death`를
  등록한다(자동 표식과 함께). 사망연도만 적혀 있으면 `ageAt`으로 사망 기준 나이를 채운다.
- **끔** — 둘 다 값으로 남고 이력은 만들지 않는다.
- 두 칸이 서로 어긋나면 종전대로 **아무것도 파생시키지 않고** `DeathAgeMismatch` 카드로 말한다.

### 1-4. 남는 모순은 말한다 (고치지 않는다)

연동이 **켜져 있는데 사망연도가 표준연도 이전**이면 *"살아 있다"*와 *"그 전에 죽었다"*가 부딪친다.
이때 `AliveAtYear`는 `__alive = alive`를 따라 ALIVE를 내므로 **적어 둔 사망연도가 판정에 안 쓰인다** —
조용히 무시되는 셈이라 카드가 필요하다.

`ConsistencyChecker`에 `AliveWithPastDeathYear`를 더한다(형제 `DeathBeforeBirth`와 같은 모양 —
열기 전용, 자동 교정 없음). **연동을 끈 캐릭터는 검사에서 제외한다** — `__std_year_link = none`이
`AgeMismatch`를 막는 것과 같은 근거다(명시적으로 끈 어긋남은 의도된 것이다).

---

## 2. 저장 형식

### 2-1. 필드 설정 (요청 ②)

사망연도 필드의 `config` JSON에 스위치 하나. 스키마 변경 없음.

```
"deathWhileAlive": true   // 기본 켬 — 없으면 켬으로 읽는다
```

**기본이 켬인 근거:** 끔이 기본이면 업데이트 뒤에도 기존 사용자의 값이 계속 사라진다. 이 작업이
고치려는 것이 그 유실이므로 기본은 켬이고, 그것이 사용자가 요청한 엑셀 기본값(전체 선택)과도 같다.

### 2-2. 캐릭터별 토글과 출처 표식 (요청 ③④)

**사용자 확정(2026.11.29): 토글 행에 함께 적는다** — 3장 Q1의 후보 A. 스키마 변경 없음(v61 유지).

```
__death_link  (상태변화 한 행, year = 0)
  newValue = "none"        끔
           | "auto"        켬 — 자동 등록한 이력이 없다
           | "auto:1303"   켬 — 1303년을 자동으로 등록했다
```

- 캐릭터별 켬/끔과 **자동 등록한 연도**를 한 행이 든다. `StandardYearLink`(`__std_year_link`)와
  같은 모양·같은 자리다.
- 되돌리기의 안전은 그 연도 대조가 든다 — `auto:1303`이고 현재 `__death`가 1303년이면
  **그 행은 우리가 세운 것**이므로 거둔다. 연도가 다르거나 표식이 `auto`뿐이면 사용자가
  손으로 적은 이력이므로 **건드리지 않는다**.
- 엑셀 상태변화 시트는 모든 행을 그대로 싣고 되읽으므로 **왕복 보존이 공짜다**(열이 늘지 않는다).
- 비용: 내부 키가 하나 늘어 `CharacterStateChangeDao.countByCharacterIds`의 SQL 쌍둥이에 제외를
  더해야 한다(`tools/check_dao_sql_twins.sh`가 본다).

---

## 3. 사용자 판정이 필요한 것

**셋 다 2026.11.29에 확정됐다.** 후보는 근거로 남긴다.

| # | 묻은 것 | 확정 |
|---|---|---|
| Q1 | 출처 표식의 저장 형식 | **A — 토글 행(`__death_link`)에 함께 적는다.** 스키마 변경 없음 |
| Q2 | 끔의 처분 | **필드값은 남기고, 자동 등록된 `__death`만 거둔다**(1-2). 질문이 두 가지를 섞어 물었고, 사용자가 그 분간을 바로잡았다 — *"그냥 사망연도 넣어서 쓰고 싶다"*가 되는 경로다 |
| Q3 | 물을 화면이 없을 때 | **a — 등록해 둔 채로 두고 고지한다**(건수 + 바로잡을 경로) |

### Q1 후보

| 후보 | 모양 | 비용 |
|---|---|---|
| **A. 토글 행에 함께 적는다** (추천) | `__death_link`(year 0) 상태변화 한 행. `newValue`가 `none`(끔) · `auto`(켬, 등록분 없음) · `auto:1303`(켬, 1303을 자동 등록했다) | 스키마 변경 없음. `StandardYearLink`와 **같은 모양**. 엑셀 상태변화 시트가 모든 행을 그대로 싣고 되읽으므로 **왕복 보존이 공짜**. 비용: 내부 키가 하나 늘어 `CharacterStateChangeDao.countByCharacterIds`의 SQL 쌍둥이에 제외를 더해야 한다(`tools/check_dao_sql_twins.sh`가 본다) |
| **B. 상태변화 표에 새 nullable 컬럼** | `character_state_changes.origin` — `null`(사용자) · `"auto_death_while_alive"` | Room **v62** 마이그레이션 + `tools/verify_room_migration_62.py` + CI가 생성하는 `62.json`. 엑셀 왕복을 지키려면 상태변화 시트에 **열 하나가 더 보인다**(없으면 왕복 한 번에 자동 표식이 사라져 끔이 되돌릴 대상을 잃는다). 범용성은 가장 높다(다른 자동 이력에도 쓸 수 있다) |
| **C. `__death` 행의 `설명`에 표식 글자** | 예: 설명 앞에 `[자동]` | 스키마 변경 없음·왕복 공짜. 다만 `설명`은 사용자가 자유롭게 적는 칸이라 **사용자가 그 줄을 고치면 자동 표식이 조용히 사라진다**. 방편식 패치에 가깝다 — 추천하지 않는다 |

### Q2 후보

- **a. 값은 그대로 두고 이력만 거둔다** (확정). 어떤 경로에서도 글자가 사라지지 않는다.
  남는 상태(값은 있고 이력은 없다)는 사용자가 명시적으로 끈 것이므로 카드도 띄우지 않는다.
- **b. 종전처럼 사망연도·사망 기준 나이 값을 지운다. 단 고지한다.** 끔의 뜻이 *"생존이니 사망 칸을
  치운다"*가 된다. 고지는 하지만 사용자가 외부에서 적어 온 값이 토글 하나에 사라질 수 있다.

### Q3 후보 — 행별 토글 창을 **못 물었을 때**

창은 가져오기 **커밋 뒤**에 세운다(근거는 4-3). 그래서 "못 물었다"의 처분이 종전 세 창과 다르다.

- **a. 기본 처분(= 이력으로 등록)을 적용하고 결과·보관함에 고지한다** (추천). 아무 값도 잃지 않는
  쪽이 기본이고, 고지에 바로잡을 경로(캐릭터 편집의 토글)를 함께 적는다.
- **b. 아무것도 등록하지 않고(값만 보존) 고지한다.** 묻기로 한 것을 못 물었으면 멈춘다는 규약에
  가장 가깝다. 대신 사용자가 창을 못 본 경우 **사망 이력이 하나도 안 생긴다**.
- **c. 가져오기 자체를 중단한다.** 이미 커밋된 뒤라 실질적으로 불가능하다(되돌릴 트랜잭션이 없다) —
  기록만 남긴다.

---

## 4. 구현 설계 (판정 뒤 그대로 쓸 수 있는 모양)

확정된 Q1=A · Q2=a · Q3=a의 모양이다.

### 4-1. 새 순수 파일 — `util/DeathWhileAliveLink.kt`

`StandardYearLink`와 같은 자리·같은 이유(선언과 판정은 순수, 배선은 헬퍼) — 순수 JVM 하네스가 싣는다.

```kotlin
object DeathWhileAliveLink {
    const val KEY = "__death_link"
    const val CONFIG_KEY = "deathWhileAlive"
    const val NONE = "none"
    const val AUTO = "auto"

    fun enabledInConfig(configJson: String): Boolean      // 없으면 true (기본 켬)
    fun autoValueFor(year: Int?): String                  // "auto" | "auto:1303"
    fun isOff(newValue: String?): Boolean                 // newValue == NONE
    fun autoYear(newValue: String?): Int?                 // "auto:1303" → 1303, 그 밖 null
    fun isOffIn(changes: List<CharacterStateChange>): Boolean
    fun autoYearIn(changes: List<CharacterStateChange>): Int?
    /** 필드 설정과 캐릭터별 행을 합친 최종 판정 — 캐릭터별 행이 있으면 그것이 이긴다. */
    fun enabled(deathYearConfig: String?, changes: List<CharacterStateChange>): Boolean
}
```

판정이 이 한 자리인 것이 요점이다 — `SemanticFieldSyncHelper` · `ConsistencyChecker` ·
`ExcelImportService` · 두 화면이 모두 이 함수를 부른다(R-51 — 같은 술어를 자리마다 적지 않는다).

### 4-2. `SemanticFieldSyncHelper` — 접기 안에서 바꾼다

1. `SemanticAlivePrecedence.deathDerivation(fields, values)`에 인자 하나를 더한다:
   `deathWhileAliveEnabled: Boolean`. '생존'을 골랐을 때의 반환을
   - 켬 → `HISTORY_ONLY` (`__death`는 적고, 생존여부 필드값·`__alive`는 ALIVE 갈래의 몫)
   - 끔 → 종전 `SKIP`
   으로 가른다. **루프 전 접기를 그대로 쓰므로 `values`의 차례가 답을 바꾸지 못한다.**
2. ALIVE 갈래의 삭제 세 줄을 **처분 두 갈래**로 바꾼다.
   - 켬 → 아무것도 지우지 않는다. `__death`가 선 뒤 `__death_link = auto:<그 연도>`를 적는다.
   - 끔 → `__death_link = none`을 적고, `autoYearIn(changes)`가 현재 `__death` 행의 연도와 **같을
     때만** 그 행을 지운다(= 자동 등록분만 되돌린다. 사용자가 손으로 적은 사망 이력은 남는다).
3. `applyDeathAgeDerivation`(루프 뒤)도 같은 판정을 받는다 — 역산으로 `__death`를 세울 때
   자동 표식을 함께 적고, 끔이면 세우지 않는다.
4. 자동 표식 쓰기·되돌리기는 **private 함수 한 쌍**(`markAutoDeath` / `revertAutoDeath`)으로 모아
   세 자리(DEATH_YEAR 갈래 · ALIVE 갈래 · 사망 기준 나이 역산)가 같은 글자를 쓰게 한다.

### 4-3. 엑셀 가져오기 (요청 ⑤)

**감지는 커밋 전 트랜잭션 안, 묻기는 커밋 뒤다.** 근거:

- 행별 판정에는 *이 행이 어느 세계관의 어느 필드로 들어갔는가*가 필요하다. 그 대응은
  `analyzeAll` 시점에 확정되지 않는다(필드 생성·역할 매칭·동명이인 해소가 반영 단계의 일이다).
  분석 단계에서 미리 맞히면 **빗나간 추측으로 창을 띄우는** 자리가 생긴다.
- 반영 구간은 취소를 제공하지 않는다(`ExcelImporter`의 IMPORT_APPLY 주석 — 반쪽 상태 금지).
  그 구간 한가운데에 묻는 창을 세울 수 없다.

흐름:

1. `runPostImportSemanticSync`가 캐릭터를 돌 때, **생존여부가 '생존' + (사망연도 또는 사망 기준
   나이)가 값으로 있는** 캐릭터를 `pendingDeathWhileAlive`에 모은다(캐릭터 이름 · 작품 · 사망연도 ·
   작품 표준연도 · 표준연도 기준 생존 여부).
2. 동기화는 그 시점의 연동 판정(필드 설정 + 파일이 실어 온 `__death_link` 행)대로 **그대로 돈다** —
   기본 켬이므로 값은 보존되고 `__death`가 선다. 이 시점에 **잃는 것이 없다**는 것이 묻기를 뒤로
   미룰 수 있는 이유다.
3. `ImportResult`에 그 목록을 담아 `ExcelImporter`로 올린다.
4. 커밋·결과 창 뒤에 **행별 토글 창**을 세운다(묻는 창 셋의 형제 — 같은 `TransferPhase.IMPORT_ASK`
   어휘를 쓰되 구간은 새로 세운다). 기본 **전체 선택**. 각 줄은 `이름 (작품) — 사망연도 1303`,
   표준연도보다 앞선 연도는 `표준연도 1300에는 이미 사망` 꼬리를 붙인다(1-4의 모순).
5. 해제한 캐릭터만 **짧은 후속 트랜잭션**에서 `__death_link = none` + 자동 등록분 되돌리기를 돈다.
6. 창을 못 세웠으면(화면 없음·사용자 취소) Q3=a대로 **등록해 둔 상태 그대로** 두고,
   `ImportResult.warnings`와 화면 밖 고지에 건수와 바로잡을 경로를 적는다.

### 4-4. 화면 둘

**ⓐ 필드 편집 창** (`ui/field/FieldEditDialog.kt`) — 역할이 `DEATH_YEAR`일 때만 보이는 스위치 하나.
`linkageRuleContainer`(AGE 전용)와 **같은 삽입점·같은 생성 방식**을 쓴다(`textSemanticRoleDesc` 뒤).
목적문 한 줄이 함께 붙는다(R-25 — "무엇이 어디서 어떻게"):

> 생존여부를 '생존'으로 두고 사망연도를 적으면, 그 연도를 캐릭터 상세의 **사망 이력**으로 등록합니다.
> 끄면 적은 값은 그대로 두고 이력만 만들지 않습니다.

**ⓑ 캐릭터 편집** (`ui/character/DynamicFieldFormBuilder.kt`) — 사망연도 필드 오른쪽 인라인 버튼.
🎲·✨·🧍·ⓘ와 같은 문법(`createInlineActionButton`)이고, 켬/끔이 보이는 체크형 버튼이다.
`contentDescription`은 "사망 이력 연동", 누르면 바뀐 상태를 토스트로 말한다. 값은 **폼 상태로 들고
저장과 함께** 쓴다(새 캐릭터는 저장 전 id가 없다 — 즉시 쓰기를 쓸 수 없다. 기존 폼 규약도 본체·필드·
시맨틱 값을 함께 저장한다).

필드 설정이 끔이면 이 버튼은 **보이지 않는다**(R-24 — 성립하지 않는 조합의 설정은 보이지 않는다).

---

## 5. 체크리스트 판정 (CLAUDE.md 「새 기능 체크리스트」)

1. **확장성** — 연동은 필드 설정 + 캐릭터별 토글 두 층으로 사용자가 가린다. 역할에 붙으므로
   사용자가 만든 어떤 필드든 사망연도 역할만 주면 같게 동작한다.
2. **실질성** — 사라졌던 값이 남고, 연표·관계도·통계가 읽는 `__death`로 선다. '표준연도에는 살아
   있고 나중에 죽는 인물'을 처음으로 적을 수 있게 된다.
3. **완결성** — 판정이 `DeathWhileAliveLink` 한 자리, 자동 표식 쓰기·되돌리기가 함수 한 쌍.
   삭제 갈래를 토글 뒤로 숨기지 않고 **없앤다**.
4. **연결성** — `AliveAtYear`·`SemanticDeathAge`·`ConsistencyChecker`·엑셀 왕복이 모두 기존 설비다.
   새 표도, 새 소비처도 없다.
5. **조작성** — 필드 설정 1회 + 캐릭터 편집의 필드 옆 1탭. 가져오기는 기본 전체 선택이라
   *아무것도 안 해도* 값이 남는다.
6. **의도 부합** (`docs/scalability_performance_2026-07.md` 7장 4단계)
   - **새 상한을 도입하는가** — 아니다. 캐릭터당 행이 최대 하나 늘어난다(`__death_link`,
     연동을 끈 캐릭터와 자동 등록이 있는 캐릭터만).
   - **비용이 어느 축에 붙는가** — 캐릭터 축이다. 동기화 루프가 이미 그 캐릭터의 상태변화 전량을
     읽으므로(`findStateChange`) 질의가 늘지 않는다. 정합성 검사는 `s.stateChanges` 한 번 접기로
     `__std_year_link` 제외와 **같은 모양**이다(캐릭터 수에 비례).
   - **스냅샷을 키우는가** — 상태변화 행 하나 분량. `StatsSnapshot`은 이미 전량을 담는다.
   - **엑셀 왕복을 키우는가** — **열이 늘지 않는다**(상태변화 시트의 행 하나). 확정된 Q1=A가
     고른 것이 이 성질이다.
7. **텍스트** — 새 스위치·새 버튼·새 창·새 카드의 문구는 `docs/text_style_guide_2026-07.md`를 따르고
   목적문을 붙인다. `tools/check_text_style.sh` 통과를 검증에 포함한다.

---

## 6. 검증 계획

status.md 4장의 명령을 쓴다. 기준선은 0장의 2026.11.29판이다.

### 6-1. 실행 결과 (2026.11.29)

| 검증 | 결과 |
|---|---|
| 순수 JVM 하네스 | **4,502 OK**(기준선 4,469 + 새 시험 33건: 연동 계약 23 · 양보 규칙과 `chosenAlive` 8 · 정합성 카드 10 — 일부는 한 시험이 여러 경우를 돈다) |
| 컴파일 프로브 | **585** — 변경 없는 `origin/master` 워크트리와 **메시지까지 대조해 신규 0 · 소멸 0** |
| 뷰 프로브 | **77** — 같은 대조로 신규 0 · 소멸 0 |
| `tools/check_*.sh` 전수 | 실패 0(`check_dao_sql_twins.sh`가 새 내부 키의 SQL 쌍둥이를 짝지었고, `check_text_style.sh`·`check_resources.sh`가 새 문구를 통과시켰다) |
| `verify_room_migration*.py` · `verify_reset_coverage.py` | 기록대로 — `_43`의 실패 1건만 재현(이 환경의 질의 계획 의존, master에서도 같다). **스키마는 v61 그대로**이며 이 판에 마이그레이션이 없다 |
| 엑셀 왕복 | **실파일로 못 봤다** — 이 환경에 그 파일·기기가 없다. 상태변화 시트가 모든 행을 글자 그대로 싣고 되읽는 경로를 코드로 확인했고, 표식 글자의 왕복은 순수 시험이 잠갔다 |
| 화면 확인 | **0건** — 이 환경(클라우드)은 KVM이 없어 에뮬레이터를 띄울 수 없다. 남은 항목은 아래 6-2 |

### 6-2. 남은 화면 확인

- 필드 편집 창에서 역할을 **사망연도**로 고르면 스위치와 목적문이 서는지, 끄고 저장한 뒤 다시 열면 끔으로 남는지.
- 캐릭터 편집의 사망연도 칸 **오른쪽 `†` 버튼** — 켬/끔이 보이는지, 누를 때 토스트가 맞는 말을 하는지,
  회전 뒤 상태가 남는지, 필드 설정이 끔이면 버튼이 안 보이는지.
- 생존 + 사망연도를 적어 저장한 뒤 **캐릭터 상세·연표에 사망 이력이 서는지**, 표준연도 판정이 '생존'으로 남는지.
- 그 상태에서 `†`를 끄고 저장하면 **그 이력만 사라지고** 사망연도 칸은 그대로인지.
- 사용자가 손으로 적은 사망 이력은 `†`를 꺼도 **남는지**(연도 대조).
- 엑셀 가져오기의 **행별 토글 창** — 기본 전체 선택, 전체 선택 해제, 몇 개만 해제, 표준연도 꼬리말,
  취소했을 때의 고지 한 줄.
- 정합성 카드(생존인데 사망연도가 표준연도 이전)와, 상태변화 목록에서 `__death_link`·`__std_year_link`가
  **더 이상 보이지 않는지**.

### 6-3. 계획했던 범위

| 검증 | 범위 |
|---|---|
| 순수 JVM 하네스 | `DeathWhileAliveLink`(판정·파싱·기본값) · 바뀐 `SemanticAlivePrecedence.deathDerivation` · `ConsistencyChecker.AliveWithPastDeathYear`. 새 시험 파일은 `tools/run_jvm_tests.sh` 목록에 등재한다(`tools/check_jvm_test_targets.sh`가 누락을 본다) |
| 컴파일·뷰 프로브 | 변경 없는 `origin/master` 체크아웃과 **메시지까지** 대조 |
| `tools/check_*.sh` 전수 | 실패 0. `check_dao_sql_twins.sh`(새 내부 키 제외) · `check_text_style.sh`(새 문구)가 이 판의 관문 |
| Room | **스키마 변경 없음**(v61 유지 — Q1=A). 마이그레이션·스키마 JSON·검증 스크립트를 더할 것이 없다 |
| 엑셀 왕복 | 생존+사망연도 캐릭터를 담은 파일을 내보내기 → 외부 편집 → 가져오기로 돌려, 값·`__death`·`__death_link`가 보존되는지 본다 |
| 화면 확인 | **못 본다** — 이 환경(클라우드)은 KVM이 없어 에뮬레이터를 띄울 수 없다. 남는 항목을 완료 보고와 status.md에 적는다 |
