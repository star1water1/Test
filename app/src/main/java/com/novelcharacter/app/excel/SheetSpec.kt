package com.novelcharacter.app.excel

import com.novelcharacter.app.data.model.DuelAxis
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.GradeSystemRef
import com.novelcharacter.app.data.model.CharacterListPreset
import com.novelcharacter.app.data.model.SearchPreset
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.util.CsvTokens
import com.novelcharacter.app.util.FieldOptionParser
import com.novelcharacter.app.util.FieldValueTokenizer
import org.apache.poi.ss.usermodel.Row
import org.apache.poi.ss.util.CellRangeAddress
import com.novelcharacter.app.util.RegexCharClasses

/**
 * Single source of truth for Excel sheet column definitions.
 * Used by both ExcelExporter and ExcelImporter to ensure format consistency.
 */
data class ColumnSpec(
    val header: String,
    val required: Boolean = false,
    val readOnly: Boolean = false,
    val dropdownOptions: List<String>? = null,
    val width: Int = 5000,
    // ── 표현 속성(시각 개편 2026.08.14 — Q-1~Q-3 사용자 확정) — 스타일만 정하고 값·헤더는 건드리지 않는다 ──
    /** 장문 열: 줄바꿈을 보이게 그린다(wrapText + 세로 상단). 행 높이는 [estimateWrapLines]로 함께 기록한다. */
    val wrap: Boolean = false,
    /** 13자리 epoch millis 열: 숫자 서식 `0` — 값은 그대로 두고 과학표기만 차단한다(B-222 ①). */
    val millis: Boolean = false,
    /** CALCULATED 열: 소수 값에 서식 `0.00` — 앱 표시([FormulaDisplay.format] `%.2f`)와 글자까지 같게 그린다. */
    val calc: Boolean = false
)

/**
 * 엑셀의 **'텍스트로 저장된 숫자' 표식을 끌 열** — 순수 판정(내보내기가 부른다).
 *
 * ## 왜 끄는가
 *
 * 코드는 UUID의 앞 16자라(`generateEntityCode`) 16글자가 **전부 숫자일 수 있다** —
 * `(10/16)^16` ≈ 4만 3천분의 1이고, 항목이 천 단위면 파일마다 몇 건씩 나온다. 실측:
 * 사용자 파일의 캐릭터 코드 하나가 `2057265523594451`이었다.
 *
 * 그 칸에 엑셀이 녹색 삼각형과 **[숫자로 변환]**을 띄운다. 눌리면 16자리가 배정밀도
 * 부동소수(유효 15자리)로 접혀 **코드가 다른 글자로 바뀐다** — 열 단위로 누르면 그 시트의
 * 정체가 통째로 어긋나고, 가져오기는 *"코드를 찾지 못해 이름으로 매칭"*으로 떨어지거나
 * 남의 행을 가리킨다. 회색이라 *고치지 마세요*라 안내해 둔 칸을 **엑셀이 먼저 고치라고
 * 권하는** 셈이다.
 *
 * ## 무엇을 고르는가 — 둘이다
 *
 * ⓐ **앱이 채우는 회색 글자 열**(`readOnly`이고 [ColumnSpec.millis]가 아닌 것).
 *   millis 열을 빼는 것은 그쪽이 **진짜 숫자**로 나가 애초에 이 표식이 붙지 않아서다.
 *   함께 걸리는 '설명'·'입력 가능한 값' 같은 회색 글자 열에는 켜 두어도 잃을 신호가 없다.
 *
 * ⓑ **이름이 `코드`로 끝나는 열** — 회색이 아니어도. 참조 코드 열 일부는 **일부러 편집
 *   가능**하다(안내: *"참조 코드 열은 이름이 겹칠 때 직접 채워 대상을 확정할 수 있습니다"*).
 *   `이미지캐릭터코드`·`이미지작품코드`가 그것이고, 사용자가 **붙여 넣은** 코드도 같은
 *   위험을 진다. ⓐ만 보면 그 열이 빠진다 — 실제로 `NumberWarningFreeColumnsTest`의 전수
 *   검사가 그 누락을 잡았다.
 *
 * **표식 자체는 쓸모가 있어서 나머지는 켜 둔다** — 사용자가 나이 칸에 숫자를 텍스트로 넣으면
 * 그 경고가 맞다. 이름 규칙에 사용자 필드 열이 걸릴 수는 있으나(`필드:…코드`) 그때 잃는 것은
 * *권유 표식 하나*이고, 반대 방향의 실수는 **되돌릴 수 없다** — 그래서 이쪽으로 기운다.
 */
fun SheetSpec.numberWarningFreeColumns(): List<Int> =
    columns.withIndex()
        .filter { (_, col) -> (col.readOnly && !col.millis) || col.header.endsWith(CODE_COLUMN_SUFFIX) }
        .map { it.index }

/** 코드 열 이름의 꼬리 — 안내 시트가 쓰는 그 말('코드 컬럼'·'참조 코드')과 같은 어휘다. */
private const val CODE_COLUMN_SUFFIX = "코드"

data class SheetSpec(
    val sheetName: String,
    val columns: List<ColumnSpec>,
    /**
     * 틀 고정 열 수(시각 개편 V-6) — `createFreezePane(freezeCols, 1)`.
     * 행의 정체를 이루는 왼쪽 열들만 고정한다(캐릭터=이름, 전체 캐릭터=세계관·작품·이름).
     * `0`은 *"고정할 정체 열이 없다"*는 **답**이지 기본값이 아니다.
     *
     * ⚠️ **기본값을 두지 않는다.** 종전에는 `= 0`이라 새 시트가 이 칸을 안 적으면 조용히
     * 머리글만 고정됐고, **스물여덟 중 열넷이 그렇게 서 있었다**(실측 2026.08.24 사용자
     * 파일: 열 16개짜리 '관계 변화', 12개짜리 '대결 축'·'목록 프리셋', 10개짜리 세력 셋…).
     * 빠뜨렸다는 사실이 어디에도 안 적히므로 **빠뜨릴수록 결과가 깨끗해 보인다** — 규약 R-43이
     * 말하는 *침묵하는 목록*의 모양이다. 여기서는 검사를 세우는 대신 **컴파일이 답을
     * 강제하게** 한다(R-52와 같은 처방): 새 시트는 이 칸을 적지 않으면 서지 못한다.
     */
    val freezeCols: Int
) {
    val firstColumnHeader: String get() = columns.firstOrNull()?.header ?: ""

    /** Find column index by header name in an actual Excel header row (exact match). */
    fun findColumn(headerRow: Row, headerName: String): Int {
        val lastCol = headerRow.lastCellNum.toInt()
        for (col in 0 until lastCol) {
            val cell = headerRow.getCell(col) ?: continue
            val cellValue = try {
                cell.stringCellValue?.trim()
            } catch (_: Exception) {
                null
            }
            if (cellValue == headerName) return col
        }
        return -1
    }

    /** Find column index using normalized alias matching (tolerant import). */
    fun findColumnTolerant(headerRow: Row, headerName: String): Int {
        // Try exact match first
        val exact = findColumn(headerRow, headerName)
        if (exact >= 0) return exact
        // Try normalized comparison
        val normalized = headerName.trim().lowercase().replace(RegexCharClasses.HEADER_NOISE, "")
        val lastCol = headerRow.lastCellNum.toInt()
        for (col in 0 until lastCol) {
            val cell = headerRow.getCell(col) ?: continue
            val cellValue = try {
                cell.stringCellValue?.trim()?.lowercase()?.replace(RegexCharClasses.HEADER_NOISE, "")
            } catch (_: Exception) { null }
            if (cellValue == normalized) return col
        }
        return -1
    }
}

/**
 * 캐릭터 시트의 고정(커스텀 필드가 아닌) 열 헤더 — characterSpec과 가져오기 해석이 공유하는 단일 소스.
 * 커스텀 필드명이 이 목록과 겹치면 열 정체가 흔들리므로 내보내기가 필드키를 병기한다.
 */
val CHARACTER_FIXED_HEADERS = setOf(
    "이름", "성", "이름(First)", "이명", "이미지경로", "대표이미지", "작품", "메모", "태그",
    "코드", "작품코드", "정렬순서", "고정", "생성일"
)

/**
 * 커스텀 필드 헤더가 고정 열과 충돌하는지 — 가져오기와 **같은 별칭 규칙**으로 판정한다.
 * ('비고'는 별칭상 '메모'로 접히므로 이름이 달라도 충돌이다)
 */
fun collidesWithFixedHeader(fieldName: String): Boolean =
    ExcelHeaderAliases.canonical(fieldName) in CHARACTER_FIXED_HEADERS ||
        fieldName in CHARACTER_FIXED_HEADERS

/** 커스텀 필드 열 헤더에 병기하는 안정 식별자 형식 — 가져오기가 이 키로 열을 확정한다 */
fun characterFieldHeader(fieldName: String, fieldKey: String, disambiguate: Boolean): String =
    if (disambiguate) "$fieldName($fieldKey)" else fieldName

/**
 * 자동 필터가 걸릴 범위 — 머리글 행부터 **마지막 데이터 행까지**. `null`이면 걸지 않는다.
 *
 * 머리글이 0행이므로 마지막 데이터 행의 번호가 곧 [dataRowCount]다.
 *
 * **왜 순수 함수인가.** 종전 이 자리는 호출부에 `CellRangeAddress(0, 0, 0, lastCol - 1)`로
 * 인라인돼 있었고, 그래서 저장된 범위가 `A1:M1` — 머리글 한 줄뿐이었다. POI는 그것을
 * `_xlnm._FilterDatabase`에도 그대로 적는다. **파일은 멀쩡히 열리고 가져오기도 되므로**
 * 빠뜨렸다는 사실 자체를 자동 검증이 볼 방법이 없었다(「세션 착수 규칙」 4번의 그 사각).
 * 2026.08.23 검토가 내보낸 파일을 뜯어 보고서야 드러났고, 데이터가 있는 29개 시트 전부가
 * 그 상태였다. 판정을 여기로 꺼내면 시험이 그 수를 직접 잰다.
 */
fun autoFilterRange(dataRowCount: Int, columnCount: Int): CellRangeAddress? =
    if (dataRowCount <= 0 || columnCount <= 0) null
    else CellRangeAddress(0, dataRowCount, 0, columnCount - 1)

/** Default border color presets for color picker UI. */
val BORDER_COLOR_PRESETS = listOf(
    "#5C6BC0", "#FF7043", "#26A69A", "#AB47BC",
    "#EF5350", "#42A5F5", "#66BB6A", "#FFA726",
    "#EC407A", "#7E57C2", "#29B6F6", "#D4E157"
)

/** 사용 안내 시트명 — 내보내기·가져오기 공용 상수 */
const val GUIDE_SHEET_NAME = "사용 안내"

/** 세계관에 속하지 않은 캐릭터를 모으는 시트명 — 내보내기·가져오기 공용 상수 */
const val UNCLASSIFIED_SHEET_NAME = "미분류 캐릭터"

/** 전 세계관 캐릭터를 한 장에 모으는 읽기 전용 시트명 (U-12a) — 내보내기·가져오기 공용 상수 */
const val ALL_CHARACTERS_SHEET_NAME = "전체 캐릭터"

/**
 * 긴 드롭다운 목록을 담는 **숨김 시트**명 (B-221) — 내보내기·가져오기 공용 상수.
 *
 * 명시 목록 수식의 엑셀 한도(255자)를 넘는 목록은 이 시트의 한 열에 적고 범위 참조로 건다
 * ([DropdownListLimits]). **가져오기는 읽지 않는다** — 예약명이라 '인식되지 않은 시트' 경고에서도
 * 빠지고, 사용자가 편집할 것도 아니라 숨긴다. 필요한 export에만 생긴다.
 */
const val DROPDOWN_LIST_SHEET_NAME = "목록 데이터"

internal val HIDDEN_APP_SHEET_NAMES = setOf(DROPDOWN_LIST_SHEET_NAME, TemporalBackupSheet.NAME)

/** All reserved (non-universe) sheet names used by the app. */
val RESERVED_SHEET_NAMES = setOf(
    GUIDE_SHEET_NAME,
    universeSpec().sheetName,
    novelSpec(emptyList()).sheetName,
    fieldDefinitionSpec(emptyList()).sheetName,
    gradeSystemSpec().sheetName,
    defaultFieldSpec().sheetName,
    UNCLASSIFIED_SHEET_NAME,
    timelineSpec(emptyList()).sheetName,
    stateChangeSpec().sheetName,
    TemporalRecordSheet.NAME,
    quoteSpec().sheetName,
    relationshipSpec().sheetName,
    relationshipChangeSpec().sheetName,
    nameBankSpec().sheetName,
    factionSpec().sheetName,
    factionMembershipSpec().sheetName,
    factionRelationshipSpec().sheetName,
    userPresetTemplateSpec().sheetName,
    searchPresetSpec().sheetName,
    characterListPresetSpec().sheetName,
    appSettingsSpec().sheetName,
    imageMetaSpec().sheetName,
    fieldValueLibrarySpec().sheetName,
    characterFieldValueSpec().sheetName,
    novelFieldValueSpec().sheetName,
    eventFieldValueSpec().sheetName,
    ColorOverrideSheet.SHEET_NAME,
    ColorMemorySheet.SHEET_NAME,
    ColorPackSheet.SHEET_NAME,
    duelAxisSpec().sheetName,
    duelMatchSpec().sheetName,
    duelVerdictSpec().sheetName,
    ALL_CHARACTERS_SHEET_NAME
) + HIDDEN_APP_SHEET_NAMES

/**
 * **엑셀 자신이 예약한** 시트 이름 — 대소문자 무시. 앱의 예약명([RESERVED_SHEET_NAMES])과 달리
 * **어느 시트도 소유하지 못한다**(앱에는 이 이름을 쓰는 시트가 없다).
 *
 * `History`는 엑셀이 변경 내용 추적에 쓰는 이름이라 엑셀 안에서는 그 이름으로 시트를 만들거나
 * 바꿀 수 없다("예약된 이름"). 세계관 이름이 `History`면 내보내기가 그대로 시트명으로 써서,
 * 그 파일을 엑셀에서 손보려 할 때 걸렸다. 이제 `History(2)`로 밀리고, 가져오기는 접미사 조회
 * ([isSuffixedVariantOf])로 그 시트를 되찾는다 — 옛 파일의 평명 `History` 시트는 정확 일치로 읽는다.
 */
val EXCEL_RESERVED_SHEET_NAMES = setOf("History")

/**
 * 엑셀 시트명 정규화 — **내보내기·가져오기 단일 소스**.
 *
 * POI(5.2.5)의 실제 제약을 반영한다:
 * - 금칙문자 `[ ] * / \ ? :` 제거, 31자 제한
 * - 앞뒤 아포트로피 금지 (`createSheet`가 `IllegalArgumentException`으로 죽는다)
 * - 전부 제거되어 빈 이름이 되면 `Sheet`
 *
 * 가져오기 쪽이 이 함수를 쓰지 않고 같은 정규식을 따로 갖고 있으면 반드시 드리프트한다
 * (7장 규약: 헤더 규칙·유효값을 양쪽에 따로 두지 않는다).
 */
fun sanitizeSheetNameBase(name: String): String {
    // 시트 이름에는 `_xHHHH_` 표기가 없다 — 실을 수 없는 글자는 금지 글자처럼 뺀다(R-72).
    // 남기면 POI가 `?`로 바꿔 **앱이 배정한 이름과 파일 속 이름이 갈린다**(takeSheetChars KDoc과 같은 부류).
    val cleaned = takeSheetChars(
        ExcelCellText.stripXmlIllegal(name).replace(Regex("[\\[\\]*/\\\\?:]"), ""), MAX_SHEET_NAME_LENGTH
    ).trim('\'')
    return if (cleaned.isBlank()) "Sheet" else cleaned
}

/** POI(엑셀)의 시트명 길이 상한. 값이 두 자리에 살면 갈리므로 이 상수 하나가 든다. */
const val MAX_SHEET_NAME_LENGTH = 31

/**
 * 시트명을 [max]자로 자르되 **짝 글자(서러게이트 쌍)를 쪼개지 않는다.**
 *
 * 코틀린 `String`은 UTF-16 코드 단위의 열이라 이모지 한 글자가 **두 칸**을 쓴다.
 * 그냥 `take(31)`하면 경계에 걸린 이모지가 반토막 나 **홀로 남은 앞짝**이 되는데,
 * 그것은 XML에 실을 수 없는 글자다.
 *
 * **실측(POI 5.2.5)**: 쓰기는 죽지 않는다 — 대신 그 자리가 파일에서 `?`로 바뀐다.
 * 그래서 **앱이 배정한 이름과 파일 속 이름이 갈린다**: 세계관 이름으로 시트를 되찾는 자리가
 * 그 시트를 못 알아보고, 앞짝이 같은 두 이모지(😀·😁은 앞짝이 같다)로 갈린 두 세계관은
 * 파일에서 **같은 이름 하나**가 된다. 왕복 무결성이 걸린 자리라 애초에 쪼개지 않는다.
 *
 * 그래서 경계가 앞짝이면 **한 칸 덜 가져온다**(그 이름은 30자가 된다 —
 * [isSuffixedVariantOf]의 '잘렸는가' 판정이 그 한 칸을 함께 본다).
 */
fun takeSheetChars(name: String, max: Int): String {
    if (name.length <= max) return name
    val end = if (Character.isHighSurrogate(name[max - 1])) max - 1 else max
    return name.substring(0, end)
}

/**
 * 워크북 안에서 유일한 시트명을 배정한다 — 4-5 규약을 '호출 순서'가 아니라 '규칙'으로 만든다.
 *
 * 종전에는 예약 시트가 캐릭터 시트보다 **앞줄에서 생성되는지**에 따라 이름을 지켜냈다.
 * 그래서 예약 시트 20개 중 실제로 보호되는 것은 7개뿐이었고, 그중 6개도 "옵션 ON + 데이터
 * 있음"일 때만이었다. 세계관 이름이 '세력'이면 세력 시트가, '이름 은행'이면 이름 은행 시트가
 * 이름을 빼앗겨 가져오기에서 통째로 무시됐다 — 첫 열 헤더가 '이름'인 spec들은 캐릭터 시트를
 * 그대로 통과시키기까지 해서, 4-6 삭제 가드(`canRestore`)도 함께 무력화됐다.
 *
 * 이제 **예약명은 그 소유자만 가질 수 있다.** 세계관 캐릭터 시트는 [ownerOf] 없이 부르므로
 * 어떤 예약명도 차지하지 못하고 `(2)` 접미사로 밀려나며, 가져오기의 접미사 루프가 구제한다.
 * 호출 순서·옵션·데이터 유무와 무관하게 성립한다.
 *
 * POI의 중복 판정이 **대소문자 무시**라는 점도 반영한다 — `myworld` 다음 `MyWorld`는
 * 대소문자를 구분하는 집합으로는 못 걸러 `createSheet`가 예외로 죽는다.
 *
 * @param ownerOf 이 시트가 소유권을 주장하는 예약명(예약 시트 자신). 세계관 시트는 null.
 */
fun assignSheetName(
    name: String,
    usedNames: MutableSet<String>,
    ownerOf: String? = null,
    /**
     * [EXCEL_RESERVED_SHEET_NAMES]를 피하는가. **내보내기는 언제나 피한다.** `false`는 가져오기가
     * 이 규칙 이전에 만든 파일의 배정을 되짚을 때만 쓴다([UniverseSheetPlan.build]).
     */
    avoidExcelReserved: Boolean = true
): String {
    val base = sanitizeSheetNameBase(name)

    fun taken(candidate: String): Boolean {
        if (usedNames.any { it.equals(candidate, ignoreCase = true) }) return true
        if (avoidExcelReserved && EXCEL_RESERVED_SHEET_NAMES.any { it.equals(candidate, ignoreCase = true) }) return true
        val reserved = RESERVED_SHEET_NAMES.any { it.equals(candidate, ignoreCase = true) }
        return reserved && !candidate.equals(ownerOf, ignoreCase = true)
    }

    var result = base
    var counter = 2
    while (taken(result)) {
        val suffix = "($counter)"
        // 접미사를 붙이므로 마지막 글자는 항상 ')'다 — 여기서 아포스트로피를 더 다듬으면
        // 이름이 한 글자 더 짧아져 `isSuffixedVariantOf`가 원명의 변형으로 알아보지 못하고,
        // 가져오기가 밀려난 시트를 영영 못 찾는다.
        result = takeSheetChars(base, MAX_SHEET_NAME_LENGTH - suffix.length) + suffix
        counter++
    }
    usedNames.add(result)
    return result
}

/**
 * 캐릭터 시트 전용 헤더 — 시트 이름이 겹칠 때 정체를 가르는 지문.
 *
 * '이미지경로'는 세계관 시트에도 있어 제외한다. 아래 4개는 어떤 예약 데이터 시트에도 없으므로
 * 첫 열이 '이름'으로 같아도 캐릭터 시트를 구분해 낸다. **여기에 항목을 더하거나 예약 spec에
 * 같은 헤더를 새로 넣으면 정상 시트가 거부된다** — `SheetNameAssignmentTest`가 그 충돌을 막는다.
 */
val CHARACTER_SHEET_FINGERPRINT = listOf("이명", "작품", "작품코드", "고정")

/**
 * 헤더 행이 [spec]의 시트인가 — **첫 열 하나로는 판별할 수 없다.**
 *
 * 세계관·이름 은행·세력·필드 템플릿·검색 프리셋·목록 프리셋의 첫 열은 전부 '이름'이라
 * 캐릭터 시트와 구분되지 않는다. 이름이 아니라 헤더가 시트의 정체를 정한다는 규약(R-7)을
 * 지키려면 앞쪽 열들이 **자리까지** 맞아야 한다 — 내보내기가 spec 순서대로 쓰므로
 * 진짜 그 시트라면 반드시 일치하고, 남의 시트는 두 번째 열에서 갈린다.
 */
fun headersMatchSpec(headers: List<String>, spec: SheetSpec): Boolean {
    // 견주는 열은 셋이되, **파일의 머리글이 더 짧으면 있는 만큼 견준다** (2026.08.20).
    // 열을 늘린 시트에서 옛 파일이 통째로 탈락하지 않게 하기 위해서다 — '앱 설정'이
    // 2열 → 4열이 되면서 실제로 그 자리가 생겼다(그 시트가 밀려 `앱 설정(2)`가 된 옛 백업은
    // 이 판정으로만 되찾는다).
    //
    // **다만 둘은 맞아야 한다.** 이 함수의 규약이 *"남의 시트는 두 번째 열에서 갈린다"*이고,
    // 하나로 줄이면 그 보장이 통째로 사라진다.
    val probe = minOf(3, spec.columns.size, headers.size)
    if (probe < minOf(2, spec.columns.size)) return false
    for (col in 0 until probe) {
        if (headers[col].trim() != spec.columns[col].header) return false
    }
    return true
}

/**
 * 시트명이 [base]의 접미사 변형(`이름(2)`)인가 — 가져오기가 밀려난 시트를 되찾는 판정.
 * 31자 절단으로 접미사 앞이 잘린 경우까지 받아들인다.
 */
fun isSuffixedVariantOf(sheetName: String, base: String): Boolean {
    if (sheetName == base) return false
    val stripped = sheetName.replace(Regex("\\([0-9]+\\)$"), "")
    if (stripped == sheetName) return false   // 접미사가 없다
    // **한 칸을 덜 봐 준다** — 짝 글자(이모지)가 경계에 걸리면 절단이 30자에서 멈춘다
    // ([takeSheetChars]). `>= 31`로만 보면 그렇게 잘린 이름을 *잘리지 않은 것*으로 읽어
    // 밀려난 시트를 영영 못 찾는다.
    return stripped == base ||
        (base.startsWith(stripped) && sheetName.length >= MAX_SHEET_NAME_LENGTH - 1)
}

/**
 * 전각 ASCII(U+FF01–FF5E)를 반각으로 정규화한다. 엑셀에 CJK 입력기로 넣은 전각 쉼표(，)·
 * 전각 영숫자(Ｙ／１ 등)를 관대하게 수용하기 위한 공용 유틸 (F4). CJK 문자(예/참 등)는 그대로 둔다.
 *
 * 정의는 [CsvTokens]에 있다 — 인앱 토큰 규칙(B-178)이 같은 정규화를 쓰는데 `util`은 `excel`을
 * 바라볼 수 없어서다(아키텍처 2장의 의존 방향). 이 이름은 `excel/`의 호출부를 위한 위임이다.
 */
fun toHalfWidth(value: String): String = CsvTokens.toHalfWidth(value)

/**
 * 목록 셀의 **분해** — 내보내기의 [joinCsv]와 한 쌍이다 (B-27 ② · 규약 R-47).
 *
 * **규칙의 정의는 [CsvTokens]에 있다**(2026.08.11, B-178) — 인앱 필드값 토큰([FieldValueTokenizer])이
 * 같은 규칙을 쓰는데 `util`은 `excel`을 바라볼 수 없어서다(아키텍처 2장의 의존 방향).
 * 종전에는 이 파일이 정의를 들고 있었고 인앱 쪽은 예외 없는 `split(",")`이라 **같은 앱 안에서
 * 같은 개념이 두 규칙**이었다. 이 이름은 `excel/`의 호출부(열한 자리)를 위한 위임으로 남긴다.
 *
 * 값 안의 쉼표는 **따옴표로 감싼다**(엑셀·CSV와 같은 방식 — 사용자 확정 2026.08.04,
 * `judgment_confirmations_2026-08.md` 7-6): `"Smith, John", Alice` → [`Smith, John`, `Alice`].
 * 옛 파일을 계속 읽는 경로와 그 한 자리 모호함(`"전체"` → `전체`)은 [CsvTokens]가 든다 —
 * **엑셀 셀은 좁히지 않는다**(CSV 관용 그대로. 좁히는 쪽은 인앱 값이고 사유는 그 문서에 있다).
 */
fun splitCsv(value: String): List<String> = CsvTokens.split(value)

/**
 * 목록 셀 중 **글자 그대로가 곧 정체인 칸** — 태그처럼 조회 없이 그대로 저장되는 자리다.
 * 사유와 계약은 [CsvTokens.splitIdentity]에 있다.
 */
fun splitCsvIdentity(value: String): List<String> = CsvTokens.splitIdentity(value)

/**
 * 목록 셀의 **결합** — 가져오기의 [splitCsv]와 한 쌍이다 (B-27 ② · 규약 R-47).
 * 값이 구분자를 품고 있으면 감싸고, 안의 따옴표는 겹쳐 쓴다(엑셀·CSV와 같은 방식).
 */
fun joinCsv(values: Collection<String>): String = CsvTokens.join(values)

/**
 * 셀렉터를 받는 짝 — 호출부가 `joinToString(", ") { ... }`로 되돌아가지 않게 한다.
 * **`List`가 아니라 `Collection`을 받는다** — 설정 저장소는 목록을 `Set`으로 들고 있어서
 * `List`로 좁히면 그 자리가 컴파일되지 않는데, 그 파일은 로컬 프로브 범위 밖이라 조용하다.
 */
fun <T> joinCsv(values: Collection<T>, selector: (T) -> String): String =
    CsvTokens.join(values, selector)

/** 한 값의 감싸기 판정 — 정의는 [CsvTokens.quote]다. */
fun quoteCsvToken(value: String): String = CsvTokens.quote(value)

/**
 * '커스텀관계유형' 셀이 JSON 배열이 아닐 때의 관대 해석 — 앱 공통 복수값 규약(쉼표 구분)을 그대로 쓴다.
 * JSON 파싱이 이미 실패한 값에만 적용되므로 유효 입력의 동작을 바꾸지 않는다.
 */
fun parseRelTypeTokens(raw: String): List<String> =
    splitCsv(raw).map { it.trim().trim('"') }.filter { it.isNotBlank() }.distinct()

/**
 * '커스텀관계색상' 셀이 JSON 객체가 아닐 때의 관대 해석 — '유형=#색상' 또는 '유형:#색상'을
 * 쉼표로 나열한 형태를 수용한다. 중괄호를 빠뜨린 JSON 조각도 따옴표를 벗겨 같은 규칙으로 걸린다.
 */
fun parseRelColorTokens(raw: String): List<Pair<String, String>> =
    splitCsv(raw).mapNotNull { token ->
        val sep = token.indexOfFirst { it == '=' || it == ':' }
        if (sep <= 0) return@mapNotNull null
        val k = token.substring(0, sep).trim().trim('"').trim('{').trim()
        val v = token.substring(sep + 1).trim().trim('"').trim('}').trim().trim('"')
        if (k.isBlank() || v.isBlank()) null else k to v
    }.distinctBy { it.first }

/**
 * 드롭다운(허용값) 열의 관대한 값 해석 (순수 함수 — 단위 테스트 대상).
 *
 * 표기 차이(앞뒤 공백·대소문자·전각 영숫자)만 흡수하고 **뜻이 다른 값은 해석하지 않는다**.
 * 반환값은 항상 [allowed]의 표준 표기라 저장값이 파일 표기에 오염되지 않는다.
 * 해석 실패는 null — 호출측이 경고 + 교정 경로를 안내한다(무음 폐기·무음 수용 모두 금지).
 * 빈 문자열은 '미지정'이므로 호출 전에 걸러야 한다.
 */
fun matchDropdownValue(raw: String, allowed: Collection<String>): String? {
    val normalized = toHalfWidth(raw).trim().lowercase()
    if (normalized.isEmpty()) return null
    return allowed.firstOrNull { toHalfWidth(it).trim().lowercase() == normalized }
}

/**
 * 엑셀 불리언 열 파싱 — 몸통은 [CsvTokens.parseBoolean]에 있다(위 [toHalfWidth]와 같은 꼴).
 *
 * **여기 다시 적지 않는 이유:** 이 파일은 POI를 import 해서 순수 JVM 시험이 닿지 못하는데,
 * 복원 미리보기의 '같은 값인가' 판정([AppSettingsDiff])이 같은 해석을 써야 한다(R-33).
 * 두 벌로 적으면 가져오기와 미리보기가 다른 값을 참이라 부르는 날이 온다.
 */
fun parseSheetBoolean(value: String): Boolean = CsvTokens.parseBoolean(value)

/**
 * F1-A 불리언 열 규약의 단일 소스.
 *
 * @return null = **열 자체가 없음** → 호출측은 `?: existing.x`(갱신) / `?: 엔티티기본값`(신규).
 *         비-null = 열이 있음 → 빈칸을 포함한 셀 값의 해석 결과.
 *
 * 빈칸을 null로 돌려주는 변형을 만들지 말 것 — 그 순간 '비움 의도'가 사라져
 * 같은 이름의 드롭다운 열이 시트에 따라 반대로 동작한다.
 */
fun sheetBooleanOrKeep(columnPresent: Boolean, cellText: String): Boolean? =
    if (!columnPresent) null else parseSheetBoolean(cellText)

/**
 * XLSX 셀 텍스트 규격 한도. 내보내기 절단과 가져오기 저장 한도가 반드시 같은 값을 참조해야
 * 왕복(내보내기→들여오기)에서 데이터가 추가로 잘리지 않는다 — 단일 소스로 여기서만 정의한다.
 */
const val EXCEL_CELL_TEXT_LIMIT = 32767

/**
 * [limit] 한도로 자른다 — **서러게이트 쌍 경계를 지킨다** (순수 함수 — 단위 테스트 대상).
 * `String.take`는 UTF-16 유닛 단위라 한도 경계에 보충 평면 문자(이모지 등)가 걸리면 짝 잃은
 * 반쪽 서러게이트가 마지막 글자로 남는다. 한도 안이면 원문 그대로다 — 내보내기 절단과
 * 가져오기 저장 한도가 같은 함수를 써야 경계 처리도 함께 움직인다.
 */
fun truncateForCell(value: String, limit: Int = EXCEL_CELL_TEXT_LIMIT): String =
    // 경계 규칙(서러게이트 쌍을 쪼개지 않는다)은 `util/SafeTruncate` 한 벌이 든다 —
    // 두 벌로 두었더니 AI 기조 문구 절단만 맨 `take()`로 남아 있었다.
    com.novelcharacter.app.util.SafeTruncate.atCharLimit(value, limit)

// ── 시각 개편(2026.08.14 사용자 확정 Q-1~Q-3) — 표현 계층의 순수 판정들 ──

/**
 * NUMBER 필드값을 숫자 셀로 실어도 되는가 — 되면 그 수를, 아니면 null (Q-1 ⓐ).
 *
 * 조건은 **왕복 멱등성**이다: 가져오기의 숫자 정규화([ExcelCellValue.normalizeNumeric])가 이 수를
 * 도로 문자열로 만들었을 때 **저장 원문과 글자까지 같아야** 한다. 다르면 무편집 왕복에서 저장
 * 값이 조용히 바뀐다 — `"24.50"`→24.5→`"24.5"`, `"007"`→7, `"1e5"`→100000이 그 부류라 전부
 * 문자열 셀로 남긴다. 견주는 두 표현(정수는 `Long.toString`, 소수는
 * `BigDecimal.valueOf(d).stripTrailingZeros().toPlainString()`)은 normalizeNumeric이 쓰는 바로
 * 그것이라, 그쪽 규칙이 바뀌면 이 판정도 같은 자리에서 함께 틀어지는 대신 시험이 잡는다.
 *
 * ⚠️ 호출측 단서 하나: [SemanticRole.BIRTH_DATE] 필드에는 쓰지 말 것 — 가져오기가 그 열만
 * `dateHint=true`로 읽어, 서식 없는 정수 숫자 셀(1~2958465)을 날짜로 해석한다
 * (`ExcelImportService`의 `isDateField`). 판정은 내보내기 쪽 호출부가 같은
 * `SemanticRole.fromConfig` 하나로 한다.
 */
fun numericExportValueOrNull(raw: String): Double? =
    canonicalNumberOrNull(raw)?.takeIf { fitsSpreadsheetPrecision(it) }

/**
 * 숫자로 왕복할 글자인데 **자릿수만** 넘어 글자 칸으로 가는가([fitsSpreadsheetPrecision]).
 *
 * 그 칸에는 엑셀이 녹색 삼각형과 **[숫자로 변환]**을 띄우는데, 누르면 바로 그 15자리 접힘이
 * 일어난다 — 내보내기가 그 칸만 표식을 끈다(열 전체가 아니다: 나이 칸에 글자로 적은 숫자를
 * 알려 주는 표식은 쓸모가 있어 켜 둔다 — [numberWarningFreeColumns]).
 */
fun exceedsSpreadsheetPrecision(raw: String): Boolean =
    canonicalNumberOrNull(raw)?.let { !fitsSpreadsheetPrecision(it) } ?: false

/** 가져오기의 숫자 정규화가 **글자 그대로** 되돌려 줄 수인가 — 아니면 null(위 KDoc의 왕복 멱등성). */
private fun canonicalNumberOrNull(raw: String): Double? {
    if (raw.isEmpty() || raw != raw.trim()) return null
    val d = raw.toDoubleOrNull() ?: return null
    if (!d.isFinite()) return null
    val roundTrip = if (d == d.toLong().toDouble()) {
        d.toLong().toString()
    } else {
        java.math.BigDecimal.valueOf(d).stripTrailingZeros().toPlainString()
    }
    return if (roundTrip == raw) d else null
}

/**
 * 숫자 칸으로 실은 수가 **외부 편집기를 지나도 같은 수로 남는가** — 유효 숫자 15자리 이하.
 *
 * 엑셀은 숫자를 15자리로 다룬다 — 그 칸을 고치면 16번째 자리부터 0이 되고, openpyxl은 파일을
 * 다시 쓸 때 15자리로 적는다(2026.11.21 실측: `0.30000000000000004` → `0.3`). 앱 안에서는
 * 멀쩡한 값이 **손대지 않은 칸까지** 바뀌는 자리라, 넘는 수는 글자 칸으로 싣는다 — 가져오기는
 * 글자 칸도 같은 값으로 읽는다(숫자 계산이 안 되는 것이 대가이고, 그런 수는 대개 식별자다).
 */
fun fitsSpreadsheetPrecision(d: Double): Boolean =
    // NaN·무한대는 십진 자릿수가 없다 — `BigDecimal.valueOf`가 던지므로 먼저 거른다(던지면 내보내기와
    // 자동 백업이 통째로 죽는다). 그 값은 숫자 칸에 실을 수 없다는 뜻으로 false다.
    d.isFinite() &&
        java.math.BigDecimal.valueOf(d).stripTrailingZeros().precision() <= SPREADSHEET_PRECISION_DIGITS

/** 엑셀이 숫자로 지키는 유효 숫자 자릿수. */
const val SPREADSHEET_PRECISION_DIGITS = 15

/**
 * wrap 행 높이의 상한(줄) — 접힌 데이터를 보이게 하되(원칙 04) 초장문 메모가 화면을
 * 통째로 차지하지는 않게 한다. 넘친 줄은 셀을 열면 그대로 있다(값 불변).
 */
const val WRAP_MAX_LINES = 4

/**
 * wrap 열의 표시 줄수 추정(V-4 구현 노트) — **엑셀은 파일을 열 때 행 높이를 재계산하지 않는다.**
 * 명시 높이가 없으면 기본 15pt 한 줄로 그려 wrap이 있어도 첫 줄만 보인다(LibreOffice·구글시트는
 * 재계산하므로 렌더 검증에서는 드러나지 않는 함정). 그래서 내보내기가 줄수를 추정해 행 높이를
 * 함께 기록한다 — 셀 서식과 같은 자리(행을 쓰는 자리, R-49)에서.
 *
 * 근사 규칙: 한글·CJK·전각(U+1100 이상)은 표준 폭 2칸, 그 외 1칸. 열 폭은 1/256 문자 단위.
 * 정밀 측정이 아니라 "여러 줄임이 보이는가"의 추정이라 이 정도로 충분하다.
 */
fun estimateWrapLines(text: String, columnWidthUnits: Int): Int {
    if (text.isEmpty()) return 1
    val charsPerLine = (columnWidthUnits / 256.0).coerceAtLeast(4.0)
    var lines = 0
    for (seg in text.splitToSequence('\n')) {
        var units = 0.0
        for (ch in seg) units += if (ch.code >= 0x1100) 2.0 else 1.0
        lines += maxOf(1, kotlin.math.ceil(units / charsPerLine).toInt())
        if (lines >= WRAP_MAX_LINES) return WRAP_MAX_LINES
    }
    return lines
}

/**
 * 커스텀 필드 열의 타입별 기본 너비(V-8) — 시스템 열은 손튜닝인데 사용자가 만든 필드만
 * 일률 5000이라 쉼표 목록·접미사 붙은 헤더가 잘렸다. 쉼표 목록은 넓게, 등급·숫자처럼
 * 짧은 값은 좁게. 모르는 타입(null 포함)은 자유 입력으로 보고 넉넉히 둔다.
 */
fun customFieldColumnWidth(type: FieldType?, multiToken: Boolean): Int = when {
    multiToken -> 8000
    type == FieldType.NUMBER || type == FieldType.GRADE || type == FieldType.COLOR -> 4000
    type == FieldType.SELECT || type == FieldType.CALCULATED || type == FieldType.BODY_SIZE -> 4500
    else -> 6000
}

/** 엑셀 열 너비의 단위 — 기준 글꼴 한 글자가 256이다. */
private const val WIDTH_PER_CHAR = 256

/**
 * 열 이름이 넘치지 않을 만큼의 너비 상한. **이미 싣고 있는 가장 넓은 열**('앱 설정'의
 * `입력 가능한 값`)과 같다 — 이보다 넓어지면 이름 하나가 표를 못 쓰게 만든다.
 * 필드 이름은 사용자가 짓는 것이라 길이에 상한이 없으므로 여기서 접는다.
 */
private const val HEADER_FIT_WIDTH_CAP = 16000

/**
 * 이 글자가 **두 칸을 먹는가** — 한글·한자·가나·전각 기호.
 * 엑셀은 기준 글꼴의 '0' 너비로 열 너비를 세는데 CJK 글자는 그 두 배로 그려진다.
 */
private fun isWideGlyph(c: Char): Boolean = c.code in 0x1100..0x115F ||
    c.code in 0x2E80..0xA4CF || c.code in 0xAC00..0xD7A3 ||
    c.code in 0xF900..0xFAFF || c.code in 0xFE30..0xFE4F || c.code in 0xFF00..0xFF60

/**
 * 이 머리글이 잘리지 않을 최소 열 너비.
 *
 * ## 왜 필요했는가 — '전체 캐릭터'가 자기 열 이름을 못 보여 줬다
 *
 * 열 너비는 [customFieldColumnWidth]가 **필드 타입만 보고** 정한다. 세계관별 캐릭터 시트는
 * 머리글이 필드 이름뿐이라 그 값으로 넉넉한데, '전체 캐릭터' 시트의 머리글에는 언제나
 * `(필드키)`가, 같은 키가 타입별로 갈릴 때는 `·타입`까지 붙는다. 그래서 **그 시트에서만**
 * 머리글이 이웃 칸에 막혀 잘렸다(머리글은 가운데 정렬이고 줄바꿈이 없다).
 *
 * 실측(2026.08.23, 사용자가 내보낸 파일): 43열 중 **8열**이 잘렸다.
 * `초월자 세대(transcendent_generation)`는 너비 15.6칸에 이름이 36칸이었다.
 * 그 시트의 존재 이유가 *"정렬·필터·피벗을 걸 때 쓰세요"*인데 열 이름이 안 읽혔다.
 *
 * **판정을 열 하나하나가 아니라 [columnWidthFor] 한 자리에 두는 것이 요점이다** — 스펙마다
 * 손으로 넓히면 새 열이 생길 때마다 같은 자리를 다시 밟는다.
 */
fun headerFitWidth(header: String): Int {
    if (header.isEmpty()) return 0
    // 양옆 여백 두 칸 — 가운데 정렬이라 글자가 테두리에 붙지 않게 한다.
    var cells = 2
    for (c in header) cells += if (isWideGlyph(c)) 2 else 1
    return minOf(cells * WIDTH_PER_CHAR, HEADER_FIT_WIDTH_CAP)
}

/**
 * 이 열이 실제로 쓸 너비 — 스펙이 정한 값과 **머리글이 요구하는 값 중 넓은 쪽**.
 * 스펙 값은 *내용*을 보고 정한 것이라 그대로 살리고, 이름이 그보다 길 때만 늘린다.
 */
fun columnWidthFor(col: ColumnSpec): Int = maxOf(col.width, headerFitWidth(col.header))

/**
 * 내보내는 워크북 전체의 글꼴 (P-10 · 2026.08.17 사용자 지시 *"엑셀파일의 폰트를 고딕으로"*).
 *
 * ## 왜 이 자리에 상수 하나인가
 *
 * 시각 개편(`excel_visual_design_review_2026-08.md`)은 **폰트 축을 손대지 않았다** — 그 문서가
 * 스스로 *"색·폰트·열 너비·틀 고정·정렬·셀 서식은 어느 문서에도 결정이 없다"*고 적어 두고
 * P-1~P-9로 나머지만 정했다. 그래서 지금까지 글꼴은 **POI 기본값(Calibri)**이었고, Calibri에는
 * 한글 글자체가 없어 **한글은 뷰어가 고른 대체 글꼴로, 숫자·영문만 Calibri로** 그려졌다 —
 * 한 셀 안에서 두 글꼴이 섞이는 모양이다. 이름을 못박으면 그 섞임이 없어진다.
 *
 * `맑은 고딕`은 한글 고딕(산세리프)의 사실상 표준이다. **다른 고딕으로 바꾸려면 이 줄 하나만
 * 고치면 된다** — 워크북의 모든 셀이 [applyExportBaseFont]와 [createExportFont] 둘 중 하나를
 * 지나기 때문이다. 앱 전체에서 폰트·스타일을 만드는 자리가 `ExcelExporter.ExcelStyles`
 * 하나뿐인 것은 실측으로 확인했고(`createFont`·`createCellStyle` 전수 검색 — 다른 파일 0건),
 * 그 뒤로는 `tools/check_export_font.sh`가 기계로 지킨다(사본이 생기면 빨간불이다).
 *
 * ## 왕복에 관여하지 않는다
 *
 * 가져오기는 **셀의 값만** 읽고 글꼴은 보지 않는다 — 스타일에서 들여다보는 것은
 * [ExcelCellValue.Primitives]의 `dataFormatString`(표시 서식) 하나뿐이고, 글꼴 이름은 그 접근면에
 * 아예 없다. 그래서 이 값을 바꿔도 교환 형식·왕복 멱등성이 갈리지 않는다(시각 개편 5-0의
 * "스타일 레이어만 만진다"와 같은 갈래).
 *
 * ## ⚠️ 그러나 **레이아웃은 이 값에 묶여 있다** (콜드 검토 2026.08.17)
 *
 * *"스타일 레이어만 만진다"*를 **레이아웃도 안 움직인다**로 읽으면 틀린다. OOXML에서
 * **열 너비의 단위가 '기본 글꼴의 최대 숫자 폭'**이고 행 높이는 그리는 글꼴에 견주는 값이라,
 * 이 상수를 바꾸면 **저장된 숫자는 그대로인 채 그 숫자의 뜻이 바뀐다.**
 *
 * 실측(POI 5.3.0): `setColumnWidth(5000)`은 글꼴과 무관하게 **5000 그대로 저장되고**,
 * `defaultRowHeightInPoints`도 **15.0 그대로**다. 즉 POI는 환산해 주지 않는다 —
 * 환산은 여는 쪽이 하고, 그 기준이 방금 바뀐 것이다.
 *
 * 걸리는 자리 둘: [ColumnSpec.width](손튜닝된 값들 — 이름 6000·메모 10000·설명 15000)와
 * `finishDataRow`의 `lines * defaultRowHeightInPoints`([estimateWrapLines]가 준 줄 수).
 *
 * **다만 한글 몫은 대체로 그대로다** — 한글 글자는 이 변경 전에도 Calibri에 없어
 * *뷰어가 고른 한글 글꼴*이 그렸다. 새로 움직이는 것은 숫자·영문 쪽 기준이고,
 * 열 너비 단위가 하필 **최대 *숫자* 폭**이라 그 축이 직접 걸린다.
 *
 * **크기는 로컬에서 잴 수 없다**(글꼴 파일이 있어야 한다). 실기기 확인 항목은
 * `remaining_work_2026-07.md` **3-121 ㅇ**이고, 거기서 *헤더가 잘리는가 · wrap 여러 줄이
 * 여전히 보이는가*를 본다 — 후자는 시각 개편 V-4가 고친 그 결함의 자리다.
 *
 * 없는 글꼴은 뷰어가 대체한다(맥·안드로이드·구글시트). 그것은 **지금도 일어나는 일**이라
 * 이 변경이 새로 들여오는 위험이 아니다 — 오히려 대체의 출발점이 한글 글꼴이 된다.
 */
const val EXPORT_FONT_NAME = "맑은 고딕"

/**
 * 워크북의 **기본 글꼴**(폰트 0번)을 제자리에서 [EXPORT_FONT_NAME]으로 못박는다.
 *
 * 글꼴을 거는 자리는 둘이고 **한쪽만으로는 워크북이 덮이지 않는다** — 이 함수가 그중 하나다.
 * 아래 [createExportFont]만 쓰면 헤더·읽기전용·안내 제목까지만 덮이고 **평범한 데이터 셀이
 * 남는다**(`ExcelStyles.dataStyle`의 비-읽기전용 갈래와 `guideBody`는 `setFont`를 부르지 않는다).
 *
 * 실측(POI 5.3.0, DOM·스트리밍 양쪽 — `ExportPresentationSpecTest`가 잠근다): ⓐ 스타일이 아예
 * 없는 셀과 ⓑ 폰트를 걸지 않은 스타일의 셀이 **둘 다 폰트 0번으로 떨어지고**, ⓒ 이 제자리
 * 수정이 파일에 써서 되읽는 왕복에서 살아남는다.
 *
 * 갓 만든 워크북에는 폰트 0번이 반드시 있다(POI가 기본 스타일과 함께 세운다).
 * 빌린 워크북을 받는 자리가 생기면 그 전제가 깨진다.
 */
fun applyExportBaseFont(workbook: org.apache.poi.ss.usermodel.Workbook) {
    workbook.getFontAt(0).fontName = EXPORT_FONT_NAME
}

/**
 * 글꼴을 건 **새 폰트** — 글꼴을 거는 나머지 한 자리다([applyExportBaseFont]가 다른 하나).
 *
 * `workbook.createFont()`를 직접 부르면 안 된다: POI는 **매번 새 폰트를 Calibri로 세워
 * 돌려주므로**(실측) 기본 폰트를 고쳐 두어도 그 폰트에는 미치지 않는다. 굵기·크기·색은
 * 부르는 쪽이 얹는다.
 */
fun createExportFont(workbook: org.apache.poi.ss.usermodel.Workbook): org.apache.poi.ss.usermodel.Font =
    workbook.createFont().apply { fontName = EXPORT_FONT_NAME }

/**
 * 데이터 셀 스타일의 종류 — 열 명세와 값 성질(소수 CALCULATED)로 정해지는 순수 판정.
 * 행 홀짝(밴딩)은 여기 없다 — 그것은 시트 단위 결정과 rowNum으로 [ExcelExporter]가 얹는다.
 *
 * 우선순위가 곧 규칙이다: **읽기전용은 바탕·글자를 정할 뿐 서식을 가리지 않는다** — 밀리초 `0`과
 * CALCULATED 소수 `0.00`은 읽기전용 열에서도 붙는다. 처음 시행은 이 분기가 사적 클래스 안에 있어
 * 시험이 못 닿았고, 전 열이 읽기전용인 '전체 캐릭터'의 CALCULATED 소수만 캐릭터 시트("78.50")·앱과
 * 다른 글자("78.5")로 보였다 — 우선순위는 `ExportPresentationSpecTest`가 잠근다.
 */
enum class CellStyleKind {
    READ_ONLY_MILLIS, READ_ONLY_CALC_DECIMAL, READ_ONLY_WRAP, READ_ONLY,
    CALC_DECIMAL, MILLIS, WRAP, PLAIN
}

fun cellStyleKindFor(col: ColumnSpec, fractionalCalc: Boolean): CellStyleKind = when {
    col.readOnly && col.millis -> CellStyleKind.READ_ONLY_MILLIS
    col.readOnly && fractionalCalc -> CellStyleKind.READ_ONLY_CALC_DECIMAL
    // **읽기 전용이 wrap을 가리면 안 된다** (2026.08.20) — 종전에는 `col.readOnly`가 먼저
    // 걸려 `wrap`이 통째로 죽었다. 그때는 겹치는 열이 하나도 없어 드러나지 않았는데,
    // '앱 설정'의 `설명`·`입력 가능한 값`이 둘 다인 첫 열이다. 그 두 칸은 **여러 줄 안내가
    // 본체**라, wrap이 죽으면 행 높이만 늘고 글은 첫 줄에서 잘려 기능이 통째로 무의미해진다.
    col.readOnly && col.wrap -> CellStyleKind.READ_ONLY_WRAP
    col.readOnly -> CellStyleKind.READ_ONLY
    fractionalCalc -> CellStyleKind.CALC_DECIMAL
    col.millis -> CellStyleKind.MILLIS
    col.wrap -> CellStyleKind.WRAP
    else -> CellStyleKind.PLAIN
}

/**
 * 탭 색 그룹(P-8) — 20여 개 탭을 다섯 구획으로 가른다. 시트 수준 속성이라 값·왕복과 무관하고,
 * 가져오기는 탭 색을 읽지 않는다.
 *
 * **모든 예약 시트는 어느 한 그룹에 명시로 속해야 한다** — 새 예약 시트를 만들면
 * `ExportPresentationSpecTest`의 전수 분할 시험이 그룹 배정을 요구하며 깨진다(등재 누락이
 * 침묵이 되지 않게).
 * 예약명 밖(세계관 캐릭터 시트, `(2)` 접미사 변형)은 전부 캐릭터색이다.
 */
object SheetTabColors {
    val GUIDE = byteArrayOf(0x28, 0x35, 0x93.toByte())
    val STRUCTURE = byteArrayOf(0x39, 0x49, 0xAB.toByte())
    val CHARACTERS = byteArrayOf(0x26, 0xA6.toByte(), 0x9A.toByte())
    val RECORDS = byteArrayOf(0xEF.toByte(), 0x6C, 0x00)
    val TOOLS = byteArrayOf(0x75, 0x7F, 0x8C.toByte())
    val DERIVED = byteArrayOf(0x54, 0x6E, 0x7A)

    /** 구조 — 참조되는 정의들(세계관·작품·필드 계열). 가져오기 순서도 이쪽이 앞이다. */
    val STRUCTURE_SHEETS = setOf(
        universeSpec().sheetName, novelSpec(emptyList()).sheetName, gradeSystemSpec().sheetName,
        defaultFieldSpec().sheetName, fieldDefinitionSpec(emptyList()).sheetName,
        fieldValueLibrarySpec().sheetName, ColorMemorySheet.SHEET_NAME, ColorPackSheet.SHEET_NAME
    )

    /** 기록 — 사건·관계·대결처럼 시간·관계를 적는 시트. */
    val RECORD_SHEETS = setOf(
        timelineSpec(emptyList()).sheetName, stateChangeSpec().sheetName, TemporalRecordSheet.NAME, quoteSpec().sheetName,
        relationshipSpec().sheetName, ColorOverrideSheet.SHEET_NAME,
        relationshipChangeSpec().sheetName, factionSpec().sheetName, factionMembershipSpec().sheetName,
        factionRelationshipSpec().sheetName, duelAxisSpec().sheetName, duelMatchSpec().sheetName,
        duelVerdictSpec().sheetName, TemporalBackupSheet.NAME
    )

    /** 도구·설정 — 프리셋·이름 은행·앱 설정·이미지 메타. */
    val TOOL_SHEETS = setOf(
        nameBankSpec().sheetName, userPresetTemplateSpec().sheetName, searchPresetSpec().sheetName,
        characterListPresetSpec().sheetName, appSettingsSpec().sheetName, imageMetaSpec().sheetName
    )

    /**
     * 파생·오버플로 — 읽기 전용 집계와 잔여값 보관처.
     *
     * 드롭다운 목록 시트(B-221)도 여기다 — 데이터에서 파생된 읽기 전용 보관처이고
     * 가져오기가 읽지 않는다. **탭 색은 실제로 보이지 않지만**(숨김 시트) 이 표는
     * *예약명 전수가 한 그룹에 속하는가*를 잠그는 자리라 배정이 있어야 한다
     * (`ExportPresentationSpecTest` — 새 예약 시트가 등재 없이 빠지는 것을 막는 그물).
     */
    val DERIVED_SHEETS = setOf(
        ALL_CHARACTERS_SHEET_NAME, characterFieldValueSpec().sheetName,
        novelFieldValueSpec().sheetName, eventFieldValueSpec().sheetName,
        DROPDOWN_LIST_SHEET_NAME
    )

    /** 예약명 중 캐릭터 그룹 — 나머지 캐릭터 시트는 예약명 밖이라 자동으로 이 색이다. */
    val CHARACTER_SHEETS = setOf(UNCLASSIFIED_SHEET_NAME)

    fun forSheet(sheetName: String): ByteArray = when (sheetName) {
        GUIDE_SHEET_NAME -> GUIDE
        in STRUCTURE_SHEETS -> STRUCTURE
        in RECORD_SHEETS -> RECORDS
        in TOOL_SHEETS -> TOOLS
        in DERIVED_SHEETS -> DERIVED
        else -> CHARACTERS  // 세계관 캐릭터 시트 · 미분류 · 접미사 변형
    }
}

// ── Sheet Spec factories ──

fun universeSpec() = SheetSpec(
    sheetName = "세계관",
    freezeCols = 1,
    columns = listOf(
        ColumnSpec("이름", required = true, width = 8000),
        ColumnSpec("설명", width = 15000, wrap = true),
        ColumnSpec("코드", readOnly = true, width = 4000),
        ColumnSpec("정렬순서", width = 3000),
        ColumnSpec("테두리색", width = 4000),
        ColumnSpec("테두리두께", width = 3000),
        ColumnSpec("이미지경로", width = 8000),
        ColumnSpec("이미지모드", dropdownOptions = listOf("none", "custom", "random_character", "select_character", "random_novel", "select_novel"), width = 5000),
        ColumnSpec("커스텀관계유형", width = 10000),
        ColumnSpec("커스텀관계색상", width = 10000),
        ColumnSpec("이미지캐릭터코드", width = 5000),
        ColumnSpec("이미지작품코드", width = 5000),
        ColumnSpec("생성일", readOnly = true, width = 5000, millis = true)
    )
)

/**
 * 작품 시트. [novelFieldColumns]는 **작품 커스텀 필드**(확-3)의 동적 열이며 규칙은
 * [EntityFieldHeaders]가 단일 소스다 — 연표 시트의 사건 필드 열과 같은 규칙을 쓴다.
 */
/**
 * 커스텀 필드 열에 실을 드롭다운 — **세 시트가 이 한 함수를 부른다**(캐릭터·작품·사건).
 *
 * 종전에는 캐릭터 시트만, 그것도 SELECT만 실었다. GRADE는 값 집합이 정해져 있는데도
 * 빠졌고, 작품·사건 시트는 두 타입 다 빠져 **같은 필드가 시트에 따라 다르게 나갔다**
 * (R-18). 규칙을 세 번 적으면 다음 타입이 늘 때 한 자리가 빠진다.
 *
 * **`else`를 두지 않는다** — 타입이 늘면 여기가 컴파일을 깨서 답을 강제한다(B-55·R-52).
 */
fun customFieldDropdownOptions(
    field: FieldDefinition,
    /**
     * 이 파일이 그 열에 **실제로 싣는 값들**. 정의에 없는 값이 섞여 있을 수 있고, 그것이
     * 이 인자가 있는 이유다 — 아래 [withValuesInUse]의 근거.
     */
    valuesInUse: Collection<String> = emptyList()
): List<String>? {
    val defined = when (field.fieldType) {
        FieldType.SELECT ->
            FieldOptionParser.parseSelectOptions(field.config).takeIf { it.isNotEmpty() }
        FieldType.GRADE ->
            // **실효 표가 실제로 있을 때만** 싣는다 — `parseGradeOptions`의 C·B·A·S 폴백을
            // 그대로 실으면 들이기가 받아들이는 것보다 **좁은** 목록이 걸려, 사용자가 쓰던
            // 등급이 파일에서 거부당한다.
            if (GradeSystemRef.gradesFromConfig(field.config).isNotEmpty()) {
                FieldOptionParser.parseGradeOptions(field.config).takeIf { it.isNotEmpty() }
            } else null
        // 나머지는 값 집합이 열려 있어 목록을 세울 수 없다.
        FieldType.TEXT, FieldType.MULTI_TEXT, FieldType.NUMBER,
        FieldType.CALCULATED, FieldType.BODY_SIZE, FieldType.COLOR -> null
        null -> null
    } ?: return null
    return withValuesInUse(defined, valuesInUse)
}

/**
 * 정의된 목록에 **그 시트에 실제로 실리는 값**을 이어 붙인다 — [RelationshipTypeOptions]가
 * 관계 유형 두 열에 세운 그 규칙을, 필드 열에도 세운다.
 *
 * ## 왜 필요한가 — 목록이 자기 시트의 값을 모르면 안내가 거짓이 된다
 *
 * 유효성 검사는 `showError = true`로 실린다. 그래서 목록 밖 값이 담긴 칸을 사용자가 고쳤다가
 * **원래 값으로 되돌리려 하면 엑셀이 막는다.** 관계 유형 두 열이 2026.08.24에 정확히 그
 * 모양이었고(135행 중 87행이 자기 시트의 드롭다운 밖 값), 그때 처방을 그 두 열에만 세웠다.
 *
 * **SELECT·GRADE 열은 같은 성질인데 그대로 남아 있었다.** 목록 밖 값은 지금도 생긴다 —
 * 안내 시트가 스스로 그 경로를 적어 둔다: *"체계에서 등급 행을 지우면 참조 필드의 그 등급도
 * 빠집니다. **캐릭터에 저장된 값은 지워지지 않고 해석만 빠집니다.**"* SELECT도 같다(선택지를
 * 지우거나 이름을 바꿔도 저장된 값은 남는다). 옛 파일로 들여온 값도 같은 자리에 온다.
 *
 * **좁히는 것이 아니라 넓히는 쪽이다** — 정의된 선택지는 차례까지 그대로 두고, 그 밖에
 * 실리는 값만 뒤에 사전순으로 붙인다. 목록이 길어져도 개수 한도는 없다
 * ([DropdownListLimits]가 숨김 시트 범위 참조로 옮겨 싣는다).
 *
 * **없던 목록을 만들지는 않는다** — [customFieldDropdownOptions]가 `null`을 돌려주는 타입
 * (열린 값 집합)과 실효 등급표가 없는 GRADE는 여기 오지 않는다. 쓰이는 값만으로 목록을 세우면
 * *들이기가 받아들이는 것보다 좁은* 목록이 되어, 그 함수가 이미 피한 함정에 다시 빠진다.
 */
private fun withValuesInUse(defined: List<String>, valuesInUse: Collection<String>): List<String> {
    if (valuesInUse.isEmpty()) return defined
    val taken = defined.toHashSet()
    val extra = valuesInUse
        .map { it.trim() }
        .filter { it.isNotEmpty() && it !in taken }
        .distinct()
        .sorted()
    return if (extra.isEmpty()) defined else defined + extra
}

fun novelSpec(
    universeNames: List<String>,
    novelFieldColumns: List<Pair<FieldDefinition, String>> = emptyList(),
    /** 필드 id → 이 시트에 실리는 값들 — 드롭다운이 자기 시트의 값을 알게 한다([withValuesInUse]). */
    fieldValuesInUse: Map<Long, Set<String>> = emptyMap()
) = SheetSpec(
    sheetName = "작품",
    freezeCols = 1,
    columns = listOf(
        ColumnSpec("제목", required = true, width = 8000),
        ColumnSpec("설명", width = 15000, wrap = true),
        ColumnSpec("세계관", dropdownOptions = universeNames.takeIf { it.isNotEmpty() }, width = 8000),
        ColumnSpec("코드", readOnly = true, width = 4000),
        ColumnSpec("세계관코드", readOnly = true, width = 4000),
        ColumnSpec("정렬순서", width = 3000),
        ColumnSpec("테두리색", width = 4000),
        ColumnSpec("테두리두께", width = 3000),
        ColumnSpec("이미지경로", width = 8000),
        ColumnSpec("이미지모드", dropdownOptions = listOf("none", "custom", "random_character", "select_character"), width = 5000),
        ColumnSpec("이미지캐릭터코드", width = 5000),
        ColumnSpec("테두리상속", dropdownOptions = listOf("Y", "N"), width = 3000),
        ColumnSpec("고정", dropdownOptions = listOf("Y", "N"), width = 3000),
        ColumnSpec("표준연도", width = 3000),
        ColumnSpec("생성일", readOnly = true, width = 5000, millis = true)
    ) + novelFieldColumns.map { (field, header) ->
        // 캐릭터 시트와 **같은 함수**로 드롭다운을 정한다 (확-3 · R-18)
        ColumnSpec(
            header,
            dropdownOptions = customFieldDropdownOptions(field, fieldValuesInUse[field.id].orEmpty()),
            width = 6000
        )
    }
)

fun fieldDefinitionSpec(
    universeNames: List<String>,
    gradeSystemNames: List<String> = emptyList()
) = SheetSpec(
    sheetName = "필드 정의",
    freezeCols = 3,
    columns = listOf(
        ColumnSpec("세계관", required = true, dropdownOptions = universeNames.takeIf { it.isNotEmpty() }, width = 5000),
        ColumnSpec("필드키", required = true, width = 5000),
        ColumnSpec("필드명", required = true, width = 5000),
        // 목록을 손으로 적지 않는다 (B-55) — 적으면 새 타입이 **엑셀에서만 못 고르는** 타입이 된다.
        // 앱에서는 만들 수 있는데 파일로는 표현이 안 되는 상태이고, 그것이 왕복 무결성이 깨지는 모양이다.
        ColumnSpec("타입", required = true, dropdownOptions = FieldType.entries.map { it.name }, width = 4000),
        ColumnSpec("설정(JSON)", width = 10000),
        ColumnSpec("그룹", width = 5000),
        ColumnSpec("순서", width = 3000),
        ColumnSpec("필수여부", dropdownOptions = listOf("Y", "N"), width = 4000),
        // config 파생 전용 열(A-1·A-2) — 사람이 고치는 값이라 JSON 셀에 뭉치지 않고 열을 판다.
        // 내보내기는 설정(JSON) 셀에서 두 키를 제거하고 여기에만 싣는다(FieldConfigColumns).
        ColumnSpec(FieldConfigColumns.COLUMN_AI_SUGGEST, dropdownOptions = FieldConfigColumns.AI_CELL_OPTIONS, width = 3500),
        ColumnSpec(FieldConfigColumns.COLUMN_DESCRIPTION, width = 12000, wrap = true),
        ColumnSpec("세계관코드", readOnly = true, width = 4000),
        // 캐릭터/사건/작품 필드 구분 — 이 열이 없던 구버전 파일은 캐릭터로 간주(관대 수용).
        // 모든 종류의 정의가 왕복되어야 신규 기기 복원 시 그 종류의 필드값이 유실되지 않는다.
        // 목록은 FieldValueSheetMapper가 단일 소스다 — 라벨을 두 벌 두면 반드시 갈린다.
        ColumnSpec("대상", dropdownOptions = FieldValueSheetMapper.ENTITY_LABELS, width = 3500),
        // GRADE 필드의 등급 체계 참조(U-1) — 같은 세계관 '등급 체계' 시트의 체계명.
        // config JSON의 참조 키는 내보내기에서 제거되고 이 열이 그 자리다(같은 사실 두 벌 금지).
        // 해석은 '등급체계코드' 우선, 없으면 (세계관, 이름) — 다른 참조 열들과 같은 규약이다.
        ColumnSpec("등급체계", dropdownOptions = gradeSystemNames.takeIf { it.isNotEmpty() }, width = 5000),
        ColumnSpec("등급체계코드", readOnly = true, width = 4000),
        // 전역 기본 필드 연결(B-119) — '기본 필드' 시트의 '코드'다. 빈 칸 = 연결 없음.
        //
        // ⚠️ **이 열은 없으면 건드리지 않는다**(R-36). B-119 이전에 내보낸 모든 파일이
        // *"이 열이 없는 파일"*이라, 없는 열을 빈 칸("해제하라")으로 읽으면 **다시 들이는
        // 것만으로 전 세계관의 기본 필드 연결이 지워진다.** 판별은 `cols.containsKey`이며
        // 해석은 [refColumnIntent]가 단일 소스다(이름 열 없이 코드 열만 있는 형태).
        //
        // readOnly로 두지 않는 이유: 엑셀에서 필드를 무더기로 만들 때 이 칸에 코드를 적어
        // 한 번에 연결하는 것이 실사용 가치가 있다('출처' 열과 같은 판단).
        ColumnSpec("기본필드코드", width = 4000)
    )
)

/**
 * **전역 기본 필드 템플릿** 시트 (B-119 — 설계 1-5).
 *
 * `필드 정의` 시트와 **같은 열에서 `세계관`을 뺀 것** + `코드`다. 전역이라 소속이 없고,
 * 그 하나가 이 시트가 따로 있는 이유 전부다 — 세계관 열에 무엇을 적어도 뜻이 없다.
 *
 * **가져오기 순서는 이 시트 → `필드 정의`**다(설계 1-5). `필드 정의`의 `기본필드코드`가
 * 여기서 만든 템플릿을 찾아야 하므로, 뒤에 두면 신규 기기 복원(빈 DB)에서 같은 파일 안에
 * 템플릿이 실려 있는데도 연결이 전부 강등된다 — 등급 체계가 필드 정의보다 앞인 것과
 * **같은 근거**이며, 확-3이 *"순서가 열보다 위험하다"*로 남긴 교훈이다.
 *
 * 첫 열이 '이름'이 아니라 캐릭터 시트 지문(`looksLikeCharacterSheet`)에 걸리지 않고,
 * 예약명이라 세계관 시트에 자리를 빼앗기지 않는다 — '필드 정의' 시트와 같은 두 겹 방어다.
 */
fun defaultFieldSpec() = SheetSpec(
    sheetName = "기본 필드",
    freezeCols = 2,
    columns = listOf(
        ColumnSpec("필드키", required = true, width = 5000),
        ColumnSpec("필드명", required = true, width = 5000),
        // 목록을 손으로 적지 않는다 (B-55) — 적으면 새 타입이 **엑셀에서만 못 고르는** 타입이 된다.
        // 앱에서는 만들 수 있는데 파일로는 표현이 안 되는 상태이고, 그것이 왕복 무결성이 깨지는 모양이다.
        ColumnSpec("타입", required = true, dropdownOptions = FieldType.entries.map { it.name }, width = 4000),
        ColumnSpec("설정(JSON)", width = 10000),
        ColumnSpec("그룹", width = 5000),
        ColumnSpec("순서", width = 3000),
        ColumnSpec("필수여부", dropdownOptions = listOf("Y", "N"), width = 4000),
        ColumnSpec(FieldConfigColumns.COLUMN_AI_SUGGEST, dropdownOptions = FieldConfigColumns.AI_CELL_OPTIONS, width = 3500),
        ColumnSpec(FieldConfigColumns.COLUMN_DESCRIPTION, width = 12000, wrap = true),
        ColumnSpec("대상", dropdownOptions = FieldValueSheetMapper.ENTITY_LABELS, width = 3500),
        ColumnSpec("코드", readOnly = true, width = 4000),
        ColumnSpec("생성일", readOnly = true, width = 5000, millis = true)
    )
)

/**
 * 세계관 등급 체계 (U-1) — **한 행 = 등급 하나**. '필드 데이터' 시트가 값 하나를 한 행으로
 * 다루는 것과 같은 형태라, 엑셀에서 필터·정렬·일괄 편집이 그대로 된다.
 *
 * 체계의 정체성은 '코드' 우선, 없으면 (세계관, 체계명)이다. 등급 순서 열이 없는 이유:
 * 앱의 등급 순서는 어디서나 숫자 오름차순으로 파생되므로(GradeTable·FieldOptionParser)
 * 순서를 따로 실으면 두 사실이 갈릴 자리만 생긴다.
 *
 * 첫 열이 '이름'이 아니라 캐릭터 시트 지문(looksLikeCharacterSheet)에 걸리지 않고,
 * 예약명이라 세계관 시트에 자리를 빼앗기지 않는다 — '필드 정의' 시트와 같은 두 겹 방어다.
 */
fun gradeSystemSpec(universeNames: List<String> = emptyList()) = SheetSpec(
    sheetName = "등급 체계",
    freezeCols = 2,
    columns = listOf(
        ColumnSpec("세계관", required = true, dropdownOptions = universeNames.takeIf { it.isNotEmpty() }, width = 5000),
        ColumnSpec("체계명", required = true, width = 6000),
        ColumnSpec("등급", required = true, width = 4000),
        ColumnSpec("기본숫자", required = true, width = 4000),
        ColumnSpec("세계관코드", readOnly = true, width = 4000),
        ColumnSpec("코드", readOnly = true, width = 4000)
    )
)

/** 필드 데이터 라이브러리 — 값 카탈로그 왕복 (별칭·표시라벨·카테고리·설명이 외부 편집 가능) */
fun fieldValueLibrarySpec(universeNames: List<String> = emptyList()) = SheetSpec(
    sheetName = "필드 데이터",
    freezeCols = 2,
    columns = listOf(
        ColumnSpec("세계관", required = true, dropdownOptions = universeNames.takeIf { it.isNotEmpty() }, width = 5000),
        ColumnSpec("필드키", required = true, width = 5000),
        ColumnSpec("필드명", readOnly = true, width = 5000),
        ColumnSpec("대상", dropdownOptions = FieldValueSheetMapper.ENTITY_LABELS, width = 3500),
        ColumnSpec("값", required = true, width = 6000),
        ColumnSpec("표시라벨", width = 5000),
        ColumnSpec(FieldValueSheetMapper.ALIAS_HEADER, width = 8000),
        ColumnSpec("카테고리", width = 5000),
        ColumnSpec("설명", width = 8000, wrap = true),
        ColumnSpec("숨김", dropdownOptions = listOf("Y", "N"), width = 3000),
        // 출처: AUTO(수확)·MANUAL(직접/큐레이션)·IMPORT(엑셀)·AI(AI 정리).
        // 복원이 이 값을 재현하지 못하면 '미사용 자동수집 정리'(source='AUTO' 필터)가 영구히 0건이 된다.
        // readOnly로 두지 않는 이유: 특정 값을 MANUAL로 올려 정리 대상에서 빼는 것은 실사용 가치가 있다.
        ColumnSpec("출처", dropdownOptions = listOf("AUTO", "MANUAL", "IMPORT", "AI"), width = 3500),
        ColumnSpec("사용횟수", readOnly = true, width = 3500),
        ColumnSpec("코드", readOnly = true, width = 4000),
        // 동명 세계관을 가르는 열 — 이름만으로는 같은 이름의 세계관 둘 중 어디 값인지 모른다
        // (S22 3-ㅅ-1: 한쪽 값이 빠지고 다른 쪽에 겹쳐 들어갔다). 형제 시트들과 같은 이름이다.
        // 맨 뒤에 둔다 — 앞 열의 위치 폴백(세계관 0 · 필드키 1)을 흔들지 않는다.
        ColumnSpec("세계관코드", readOnly = true, width = 4000),
        // 말에 짝지은 색(#RRGGBB) — 글자로 적은 값(`금발`)에 사용자가 정한 색(2026.12.05).
        // 빈 칸은 '색을 지운다', 열이 없으면 기존 색을 유지한다(R-36). 맨 뒤 — 앞 열 위치 폴백 불변.
        ColumnSpec(FieldValueSheetMapper.COLOR_HEADER, width = 3500)
    )
)

/**
 * 캐릭터 필드값 오버플로 — 캐릭터 시트가 **열로 표현할 수 없는** 필드값을 담는다.
 *
 * 캐릭터 시트는 그 시트의 세계관에 속한 필드만 열로 만든다. 따라서 (가) 미분류 캐릭터(세계관이
 * 없어 필드 열 자체가 없다), (나) 자기 세계관 소속이 아닌 필드 정의를 참조하는 잔여 값은
 * 캐릭터 시트로는 왕복할 수 없어 그대로 두면 무음 유실된다. 이 시트가 그 전부를 담는다.
 *
 * 정체성은 '필드 정의'·'필드 데이터' 시트와 **같은 (세계관, 필드키, 대상) 삼중키**를 쓴다 —
 * 새 헤더 문법을 만들면 내보내기/가져오기가 반드시 드리프트한다.
 * 첫 열이 "이름"이 아니어야 `findSheetForUniverse`가 이 시트를 캐릭터 시트로 오인하지 않는다.
 */
fun characterFieldValueSpec(universeNames: List<String> = emptyList()) = SheetSpec(
    sheetName = "캐릭터 필드값",
    freezeCols = 2,
    columns = listOf(
        ColumnSpec("캐릭터코드", required = true, readOnly = true, width = 4000),
        ColumnSpec("캐릭터이름", readOnly = true, width = 6000),
        ColumnSpec("세계관", required = true, dropdownOptions = universeNames.takeIf { it.isNotEmpty() }, width = 5000),
        ColumnSpec("세계관코드", readOnly = true, width = 4000),
        ColumnSpec("필드키", required = true, width = 5000),
        ColumnSpec("필드명", readOnly = true, width = 5000),
        ColumnSpec("대상", readOnly = true, dropdownOptions = FieldValueSheetMapper.ENTITY_LABELS, width = 3500),
        ColumnSpec("값", width = 8000, wrap = true)
    )
)

/**
 * 작품 필드값 오버플로 — 작품 시트가 **열로 표현할 수 없는** 작품 필드값을 담는다 (B-65).
 *
 * 작품 시트는 전 구역의 작품 필드를 열로 싣지만, 같은 이름의 필드가 한 구역에 둘 있으면
 * 두 열의 머리가 글자까지 같아져 **열은 하나만 선다**([EntityFieldHeaders.plan]). 그 나머지가
 * 이 시트로 온다 — 종전에는 같은 이름의 열이 둘 그려졌고 가져오기가 뒤쪽을 경고와 함께 버려,
 * 그 필드의 값은 내보내도 결코 되돌아오지 못했다.
 *
 * 정체성은 '캐릭터 필드값' 시트와 **같은 (구역, 필드키, 대상) 삼중키**다 — 새 헤더 문법을
 * 만들면 내보내기/가져오기가 반드시 드리프트한다. 첫 열이 '제목'이 아니어야 이 시트가 작품
 * 시트로 오인되지 않는다(`characterFieldValueSpec`이 첫 열을 '캐릭터코드'로 둔 것과 같은 이유).
 */
fun novelFieldValueSpec(universeNames: List<String> = emptyList()) = SheetSpec(
    sheetName = "작품 필드값",
    freezeCols = 2,  // 작품코드·작품제목 — 오른쪽으로 넘겨도 행의 주인이 보인다 (V-6)
    columns = listOf(
        ColumnSpec("작품코드", required = true, readOnly = true, width = 4000),
        ColumnSpec("작품제목", readOnly = true, width = 8000),
        ColumnSpec("세계관", dropdownOptions = universeNames.takeIf { it.isNotEmpty() }, width = 5000),
        ColumnSpec("세계관코드", readOnly = true, width = 4000),
        ColumnSpec("필드키", required = true, width = 5000),
        ColumnSpec("필드명", readOnly = true, width = 5000),
        ColumnSpec("값", width = 8000, wrap = true)
    )
)

/**
 * 사건 필드값 오버플로 — 연표 시트가 **열로 표현할 수 없는** 사건 필드값을 담는다 (B-65).
 * 근거와 삼중키는 [novelFieldValueSpec]과 같다.
 *
 * **정체는 사건 코드 하나로만 잡는다.** 연도·설명으로 되짚으면 같은 해에 비슷한 문장이 둘 있을 때
 * 값이 남의 사건에 붙는데, 오배정은 생략보다 나쁘다(R-1). 코드가 빈 행은 경고하고 건너뛴다.
 */
fun eventFieldValueSpec(universeNames: List<String> = emptyList()) = SheetSpec(
    sheetName = "사건 필드값",
    freezeCols = 2,  // 사건코드·사건설명 (V-6)
    columns = listOf(
        ColumnSpec("사건코드", required = true, readOnly = true, width = 4000),
        ColumnSpec("사건설명", readOnly = true, width = 10000),
        ColumnSpec("세계관", dropdownOptions = universeNames.takeIf { it.isNotEmpty() }, width = 5000),
        ColumnSpec("세계관코드", readOnly = true, width = 4000),
        ColumnSpec("필드키", required = true, width = 5000),
        ColumnSpec("필드명", readOnly = true, width = 5000),
        ColumnSpec("값", width = 8000, wrap = true)
    )
)

/**
 * 대결(B-104) 시트 셋이 쓰는 **화면 밖 어휘** — 내보내기·가져오기 공용 단일 소스.
 *
 * 두 곳에 따로 적으면 반드시 드리프트한다(규약 R-7). 코드값이 아니라 사람이 읽는 말을 싣는
 * 것은 **엑셀이 사람이 고치는 자리**이기 때문이다 — `character`·`counter`를 적으라고 할 수는 없다.
 * 되읽을 때는 **한국어 말과 저장값을 모두** 받는다(외부 도구가 저장값을 그대로 쓸 수도 있다).
 */
object DuelSheetLabels {
    const val TARGET_CHARACTER = "캐릭터"
    const val TARGET_IMAGE = "이미지"
    val TARGETS = listOf(TARGET_CHARACTER, TARGET_IMAGE)

    /**
     * '대상' 칸 해석 — **관대하게 읽되, 못 알아본 것은 삼키지 않는다.**
     *
     * 빈 칸(과 열이 없는 파일)은 캐릭터다 — 이 열이 없던 시절의 축이 전부 캐릭터 축이고,
     * 그 기본값이 없으면 옛 파일이 통째로 안 들어온다.
     *
     * **그 밖의 못 알아본 글자는 `null`이다.** 이 열은 축의 *정체*를 이룬다
     * (자연키와 유니크 색인이 `(세계관, 대상, 이름)`이고, 만든 뒤에는 화면에서도
     * 바꿀 수 없다 — 편집 창이 그 구역을 감춘다). 그래서 오타 하나가 조용히 캐릭터 축을
     * 만들면 **파일로도 화면으로도 되돌릴 길이 없다**(R-36이 말한 *정체 열*의 예외 자리).
     * 부르는 쪽이 이 `null`을 받아 고지하고, 값은 기본값으로 이어 간다.
     *
     * 대소문자·앞뒤 공백·전각을 받아들이는 것은 형제 자리
     * (`FieldValueSheetMapper.entityTypeOf`)와 같은 결이다.
     */
    fun targetTypeOrNull(label: String): String? =
        when (toHalfWidth(label).trim().lowercase()) {
            "" -> DuelAxis.TARGET_CHARACTER
            TARGET_IMAGE.lowercase(), DuelAxis.TARGET_IMAGE -> DuelAxis.TARGET_IMAGE
            TARGET_CHARACTER.lowercase(), DuelAxis.TARGET_CHARACTER -> DuelAxis.TARGET_CHARACTER
            else -> null
        }

    const val KIND_COUNTER = "상성"
    const val KIND_UNDECIDED = "미정"
    val KINDS = listOf(KIND_COUNTER, KIND_UNDECIDED)

    const val SHAPE_DIRECT = "천적"
    const val SHAPE_CYCLE = "순환"

    /** 무승부를 적는 말. 빈 칸도 무승부로 읽지만, 내보낼 때는 **적어서** 뜻을 분명히 한다. */
    const val WINNER_DRAW = "비슷함"
}

/**
 * 대결 **축** 시트 (B-104 ㄹ1 — 사용자 확정 "엑셀 포함").
 *
 * **정의가 기록보다 앞이다** — 판·처분은 축을 가리키므로 축이 먼저 들어와야 붙을 자리가 있다
 * (확-3의 교훈). 시트 순서와 가져오기 순서를 모두 그렇게 둔다.
 *
 * 필드 연결(층 C·B-122)은 **키를 쉼표로 이은 글**이다. 앞머리 `▼`는 *작을수록 유리*이며
 * 해석은 `util/DuelFieldLinks`가 단일 소스다 — 사람이 손으로 고칠 수 있는 자리라 JSON을
 * 싣지 않는다. `프로필필드`에는 앞머리 `▼`가 뜻이 없다(견주지 않으므로 유리한 방향이 없다).
 *
 * **표식이 `-`에서 `▼`로 바뀌었다**(B-173) — 엑셀이 `-`로 시작하는 입력을 수식으로 읽어
 * `-age`를 손으로 치면 `#NAME?`가 떴다. *"사람이 손으로 고칠 수 있는 자리"*라 선언해 둔
 * 이 칸이 정작 그 한 갈래에서만 막혀 있던 셈이다. **읽기는 `▼`·`-`·`'-` 셋 다 받고 쓰기는
 * `▼` 하나**라, 이미 내보낸 파일과 저장된 축이 그대로 살아 있다(R-2).
 *
 * **키에는 커스텀 필드 말고 시스템 열도 적을 수 있다**(B-167) — `sys:another_name`(이명) ·
 * `sys:name` · `sys:first_name` · `sys:last_name` · `sys:memo` · `sys:novel`(작품 제목) ·
 * `sys:tags` · `sys:faction`(지금 속한 세력 — 겸직이면 쉼표로 여럿이다).
 * 종류의 원문은 `util/DuelSystemFields`의 `Column`이고 **여기 두 벌로 적지
 * 않는다**(적으면 낡는다 — 위 목록은 읽는 사람을 위한 예시다).
 * `▼` 앞머리와 겹쳐 `▼sys:name`처럼 적을 수 있다.
 * ⚠️ **`산출필드`에는 시스템 열이 성립하지 않는다** — 대결 결과를 이명·메모에 써 넣을 수
 * 없어서다. 적어 들어와도 연결은 지우지 않고(사용자가 적은 것을 버리지 않는다) 순위표의
 * 대조에서 빠지며, 축 편집 창이 그 사실을 사유와 함께 말한다.
 *
 * ⚠️ **연결 셋과 `후보필터(JSON)`은 열이 없으면 건드리지 않는다**
 * (`ExcelImportService.readDuelAxisRow`) — 그 열이 없던 시절에 내보낸 파일을 다시 들이는
 * 것만으로 값이 지워지면 안 되기 때문이다.
 * *빈 칸*("지워라")과 *없는 열*("이 파일은 그것을 말하지 않는다")은 다른 사실이다.
 *
 * `기준축`(B-104 ⓑ·ⓒ)은 *"이 축을 대표·정리의 기준으로"*다 — 켜진 축의 순위가 대표 이미지
 * 추첨의 가중치와 걸러낼 후보 제안을 정한다. **세계관당 하나뿐이고**, 한 세계관에 `Y`가
 * 여럿 적혀 들어오면 **마지막 행이 이긴다**(가져오기가 행 차례대로 켜면서 형제를 내리므로
 * 자연히 그렇게 된다 — 거부하지 않고 받아 정리하는 쪽이 개발 의도 4번에 맞는다).
 * 이미지 축이 아닌 행에 적혀 있으면 값은 남되 아무 일도 하지 않는다.
 *
 * `후보필터(JSON)`(B-168)은 연결 셋과 달리 **JSON을 그대로 싣는다** — 값 목록·일치 방식이
 * 딸린 구조라 쉼표 문법으로 펴면 값 안의 쉼표와 충돌한다. 프리셋 시트의 `필드필터(JSON)`과
 * 같은 규약이되, 필드를 id가 아니라 **키**(`fieldKey`)로 가리키므로 그쪽의 id 재해석
 * (`PortableFieldFilters`)이 필요 없다 — 키는 세계관 안에서 그 자체로 이식된다.
 */
fun duelAxisSpec(universeNames: List<String> = emptyList()) = SheetSpec(
    sheetName = "대결 축",
    freezeCols = 1,  // 축이름 (V-6)
    columns = listOf(
        ColumnSpec("축이름", required = true, width = 6000),
        ColumnSpec("세계관", required = true, dropdownOptions = universeNames.takeIf { it.isNotEmpty() }, width = 6000),
        ColumnSpec("세계관코드", readOnly = true, width = 4000),
        ColumnSpec("대상", dropdownOptions = DuelSheetLabels.TARGETS, width = 3500),
        ColumnSpec("영향필드", width = 10000),
        ColumnSpec("산출필드", width = 8000),
        ColumnSpec("프로필필드", width = 10000),
        ColumnSpec("후보필터(JSON)", width = 12000),
        ColumnSpec("기준축", dropdownOptions = listOf("Y", "N"), width = 3000),
        ColumnSpec("정렬순서", width = 3000),
        ColumnSpec("코드", readOnly = true, width = 4000),
        ColumnSpec("생성일", readOnly = true, width = 5000, millis = true)
    )
)

/**
 * 대결 **기록** 시트 — 한 행이 한 판이다.
 *
 * ⚠️ **이 앱에서 가장 큰 시트가 될 수 있다**(수만 행 — `scalability_performance` 4장).
 *
 * 참가자를 **이름과 코드 둘 다** 싣는 것은 다른 시트와 같은 규약이다: 코드가 정체이고
 * 이름은 사람이 읽는 몫이다. 승자는 **이름으로 적는다** — 코드를 적으라고 하면 사람이 고칠 수
 * 없고, 그러면 이 시트를 엑셀에 싣는 뜻이 없어진다. 비겼으면 `비슷함`이다.
 */
fun duelMatchSpec(axisNames: List<String> = emptyList()) = SheetSpec(
    sheetName = "대결 기록",
    freezeCols = 1,
    columns = listOf(
        ColumnSpec("축", required = true, dropdownOptions = axisNames.takeIf { it.isNotEmpty() }, width = 6000),
        ColumnSpec("축코드", readOnly = true, width = 4000),
        ColumnSpec("참가자1", required = true, width = 6000),
        ColumnSpec("참가자1코드", readOnly = true, width = 4000),
        ColumnSpec("참가자2", required = true, width = 6000),
        ColumnSpec("참가자2코드", readOnly = true, width = 4000),
        ColumnSpec("승자", width = 6000),
        ColumnSpec("묶음", width = 4000),
        ColumnSpec("판정일", readOnly = true, width = 5000, millis = true),
        ColumnSpec("코드", readOnly = true, width = 4000)
    )
)

/**
 * 대결 **상성** 시트 — 층 B의 사용자 처분(②미정 · ③상성).
 *
 * **파생이 아니라 판정이라 싣는다.** 점수·순위·상성 후보는 기록에서 다시 낼 수 있지만
 * 이것은 사용자가 고른 것이라 잃으면 되돌릴 수 없다.
 *
 * '모양'을 읽기 전용으로 둔 것은 **참가자 수가 그것을 정하기 때문**이다(둘이면 천적, 셋 이상이면
 * 순환). 사람이 적은 모양과 참가자 수가 어긋나면 어느 쪽이 진짜인지 알 수 없어진다.
 */
fun duelVerdictSpec(axisNames: List<String> = emptyList()) = SheetSpec(
    sheetName = "대결 상성",
    freezeCols = 1,  // 축 — 형제 시트(대결 기록)와 같은 자리 (V-6)
    columns = listOf(
        ColumnSpec("축", required = true, dropdownOptions = axisNames.takeIf { it.isNotEmpty() }, width = 6000),
        ColumnSpec("축코드", readOnly = true, width = 4000),
        ColumnSpec("종류", required = true, dropdownOptions = DuelSheetLabels.KINDS, width = 3500),
        ColumnSpec("모양", readOnly = true, width = 3500),
        ColumnSpec("참가자들", required = true, width = 10000),
        ColumnSpec("참가자코드들", readOnly = true, width = 8000),
        ColumnSpec("판정일", readOnly = true, width = 5000, millis = true),
        ColumnSpec("코드", readOnly = true, width = 4000)
    )
)

fun characterSpec(
    fields: List<FieldDefinition>,
    novelTitles: List<String>,
    /** 필드 id → 이 시트에 실리는 값들 — 드롭다운이 자기 시트의 값을 알게 한다([withValuesInUse]). */
    fieldValuesInUse: Map<Long, Set<String>> = emptyMap()
) = SheetSpec(
    sheetName = "",  // Sheet name is set dynamically (universe name or "미분류 캐릭터")
    freezeCols = 1,  // 이름 열 — 오른쪽으로 스크롤해도 행의 주인이 보인다 (V-6)
    columns = buildList {
        add(ColumnSpec("이름", required = true, width = 6000))
        add(ColumnSpec("성", width = 4000))
        add(ColumnSpec("이름(First)", width = 4000))
        add(ColumnSpec("이명", width = 6000))
        // Dynamic field columns — 머리를 짓는 규칙과 **어느 필드가 열을 받는가**는 모두
        // [CharacterFieldHeaders]가 든다. 셀을 쓰는 `ExcelExporter.exportCharacterSheet`도
        // 같은 계획을 도는 것이 요점이다 — 두 벌로 돌면 한쪽만 걸러질 때 **전 필드 값이 한
        // 칸씩 밀린다**(그 오염은 어느 결함보다 나쁘다).
        for ((field, headerName) in CharacterFieldHeaders.plan(fields).columns) {
            // 파싱은 앱의 단일 소스에 맡긴다 — 종전에는 이 자리만 `org.json`으로 다시 읽어
            // 규칙이 두 벌이었다(형제 시트와도 갈렸다).
            val options = customFieldDropdownOptions(field, fieldValuesInUse[field.id].orEmpty())
            val multiToken = FieldValueTokenizer.isMultiToken(field)
            add(ColumnSpec(
                headerName,
                required = field.isRequired,
                dropdownOptions = options,
                // 타입별 기본 너비(V-8) — 시스템 열은 손튜닝인데 커스텀 필드만 일률 5000이었다.
                width = customFieldColumnWidth(field.fieldType, multiToken),
                calc = field.fieldType == FieldType.CALCULATED
            ))
        }
        // 편집이 반영되는 열이다 — 세계관·작품 시트의 같은 열, 사용 안내(B-222 WD-6)와 한 규약.
        // 회색(readOnly)으로 잠그면 범례("앱이 채우는 열 — 그대로 두세요")를 믿는 사용자가
        // 문서화된 편집 능력을 영영 못 쓴다.
        add(ColumnSpec("이미지경로", width = 4000))
        // 대표 이미지(B-103 D8). 사람이 읽고 고칠 수 있어야 값어치가 있고,
        // 그래서 내부 경로 원문이 아니라 파일명을 싣는다.
        add(ColumnSpec("대표이미지", width = 5000))
        add(ColumnSpec("작품", dropdownOptions = novelTitles.takeIf { it.isNotEmpty() }, width = 6000))
        add(ColumnSpec("메모", width = 10000, wrap = true))
        add(ColumnSpec("태그", width = 8000))
        add(ColumnSpec("코드", readOnly = true, width = 4000))
        add(ColumnSpec("작품코드", readOnly = true, width = 4000))
        add(ColumnSpec("정렬순서", width = 3000))
        add(ColumnSpec("고정", dropdownOptions = listOf("Y", "N"), width = 3000))
        add(ColumnSpec("생성일", readOnly = true, width = 5000, millis = true))
    }
)

/**
 * 전 세계관 캐릭터를 한 장에 모으는 **읽기 전용** 시트 (U-12a).
 *
 * 캐릭터 시트는 세계관마다 갈리고 열 구성도 다르다(실사용 표본은 10장 · 49·38·42·13열).
 * 그래서 엑셀의 최대 강점인 **전체 정렬·필터·피벗을 전 인원에 걸 수 없다** — 이 시트가 그 자리다.
 *
 * **가져오기는 이 시트를 읽지 않는다.** 예약명이라 세계관 캐릭터 시트로 오인되지 않고,
 * 첫 열이 '이름'이 아니라 `looksLikeCharacterSheet`의 지문에도 걸리지 않는다
 * (`characterFieldValueSpec`이 첫 열을 '캐릭터코드'로 둔 것과 같은 이유다).
 * 왕복 규약을 건드리지 않으므로 **고칠 곳은 여전히 캐릭터 시트**이며, 그 사실을 사용 안내가 말한다.
 *
 * [sharedFieldHeaders]는 **여러 세계관이 함께 쓰는 필드**의 열이다. 한 세계관에만 있는 필드까지
 * 실으면 열이 전 세계관의 합집합이 되어 피벗이라는 이 시트의 쓸모가 사라진다. 판정은
 * **(필드키, 타입)** — 통계의 세계관 병합과 같은 규칙이라 새 개념을 만들지 않는다.
 */
fun allCharactersSpec(
    sharedFieldHeaders: List<String> = emptyList(),
    /** [sharedFieldHeaders]와 같은 차례의 [FieldType.name] — 열 너비·CALCULATED 소수 서식 판정용(시각 개편). 비우면 기본 치수. */
    sharedFieldTypes: List<String> = emptyList()
) = SheetSpec(
    sheetName = ALL_CHARACTERS_SHEET_NAME,
    freezeCols = 3,  // 세계관·작품·이름 — 피벗용 넓은 시트의 정체 열 (V-6)
    columns = buildList {
        add(ColumnSpec("세계관", readOnly = true, width = 5000))
        add(ColumnSpec("작품", readOnly = true, width = 6000))
        add(ColumnSpec("이름", readOnly = true, width = 6000))
        add(ColumnSpec("성", readOnly = true, width = 4000))
        add(ColumnSpec("이름(First)", readOnly = true, width = 4000))
        add(ColumnSpec("이명", readOnly = true, width = 6000))
        add(ColumnSpec("태그", readOnly = true, width = 8000))
        add(ColumnSpec("고정", readOnly = true, width = 3000))
        add(ColumnSpec("정렬순서", readOnly = true, width = 3000))
        add(ColumnSpec("생성일", readOnly = true, width = 5000, millis = true))
        add(ColumnSpec("코드", readOnly = true, width = 4000))
        add(ColumnSpec("작품코드", readOnly = true, width = 4000))
        sharedFieldHeaders.forEachIndexed { i, header ->
            val type = sharedFieldTypes.getOrNull(i)?.let { FieldType.fromName(it) }
            add(ColumnSpec(
                header, readOnly = true,
                width = customFieldColumnWidth(type, multiToken = type == FieldType.MULTI_TEXT),
                calc = type == FieldType.CALCULATED
            ))
        }
    }
)

fun timelineSpec(
    novelTitles: List<String>,
    eventFieldColumns: List<Pair<FieldDefinition, String>> = emptyList(),
    universeNames: List<String> = emptyList(),
    /** 필드 id → 이 시트에 실리는 값들 — 드롭다운이 자기 시트의 값을 알게 한다([withValuesInUse]). */
    fieldValuesInUse: Map<Long, Set<String>> = emptyMap()
) = SheetSpec(
    sheetName = "사건 연표",
    freezeCols = 1,
    columns = listOf(
        ColumnSpec("연도", required = true, width = 3000),
        ColumnSpec("월", width = 2000),
        ColumnSpec("일", width = 2000),
        ColumnSpec("역법", width = 3000),
        ColumnSpec("사건 유형", dropdownOptions = listOf("일반", "탄생", "사망"), width = 3000),
        ColumnSpec("사건 설명", required = true, width = 15000, wrap = true),
        ColumnSpec("관련 작품", dropdownOptions = novelTitles.takeIf { it.isNotEmpty() }, width = 6000),
        ColumnSpec("관련 캐릭터", width = 10000),
        ColumnSpec("관련작품코드", readOnly = true, width = 4000),
        // 관련 캐릭터를 코드로도 싣는다 — 동명이인 오결합 방지(P1-I). 가져오기는 코드 우선, 없으면 이름 매칭.
        ColumnSpec("관련캐릭터코드", readOnly = true, width = 4000),
        // 같은 날짜 안 차례 — 옛 '정렬순서'와 머리글로 구분해야 가져오기가 숫자의 뜻을 안다(TimelineSameDateRank).
        ColumnSpec(ExcelHeaderAliases.TIMELINE_SAME_DATE_RANK_HEADER, width = 3000),
        ColumnSpec("임시배치", dropdownOptions = listOf("Y", "N"), width = 3000),
        ColumnSpec("코드", readOnly = true, width = 4000),
        ColumnSpec("생성일", readOnly = true, width = 5000, millis = true),
        // 사건의 세계관 소속 — 작품 미연결 사건도 신규 기기 복원 시 세계관을 잃지 않게 한다.
        // 이 열이 없던 구버전 파일은 기존처럼 관련 작품의 세계관에서 유도한다(하위 호환).
        ColumnSpec("세계관", dropdownOptions = universeNames.takeIf { it.isNotEmpty() }, width = 6000),
        ColumnSpec("세계관코드", readOnly = true, width = 4000),
        ColumnSpec(EventSubjectColumn.HEADER, width = 6000)
    ) + eventFieldColumns.map { (field, header) ->
        // 캐릭터 시트와 **같은 함수**로 드롭다운을 정한다 (B-10 · R-18)
        ColumnSpec(
            header,
            dropdownOptions = customFieldDropdownOptions(field, fieldValuesInUse[field.id].orEmpty()),
            width = 6000
        )
    }
)

fun stateChangeSpec() = SheetSpec(
    sheetName = "캐릭터 상태변화",
    freezeCols = 1,
    columns = listOf(
        ColumnSpec("캐릭터", required = true, width = 5000),
        ColumnSpec("작품", width = 5000),
        ColumnSpec("연도", required = true, width = 3000),
        ColumnSpec("월", width = 2000),
        ColumnSpec("일", width = 2000),
        ColumnSpec("필드키", required = true, width = 5000),
        ColumnSpec("새 값", width = 5000),
        ColumnSpec("설명", width = 10000, wrap = true),
        ColumnSpec("캐릭터코드", readOnly = true, width = 4000),
        ColumnSpec("코드", readOnly = true, width = 4000),
        ColumnSpec("생성일", readOnly = true, width = 5000, millis = true)
    )
)

/**
 * 캐릭터 명대사 (사용자 요청 2026.08.20).
 *
 * 첫 열이 `이름`이 아니라 `캐릭터`인 것은 형제 기록 시트의 규약이다 — 캐릭터 시트와 앞
 * 세 열이 겹치면 [headersMatchSpec]이 시트 정체를 가릴 수 없다(R-7).
 *
 * `상황` 칸은 **빈 값이 일반이고 `__birthday`가 생일 전용**이다. 사람이 손으로 고칠 수
 * 있어야 하므로(개발 의도 4번) 예약 글자를 그대로 싣고, 드롭다운으로 둘을 제안하되
 * **닫지는 않는다** — 사용자가 자기 상황을 적어 넣을 수 있다(원칙 01).
 */
fun quoteSpec() = SheetSpec(
    sheetName = "캐릭터 명대사",
    freezeCols = 1,
    columns = listOf(
        ColumnSpec("캐릭터", required = true, width = 5000),
        ColumnSpec("작품", width = 5000),
        ColumnSpec("대사", required = true, width = 14000, wrap = true),
        ColumnSpec("상황", width = 4000),
        ColumnSpec("출처", width = 8000, wrap = true),
        ColumnSpec("표시순서", width = 2500),
        ColumnSpec("캐릭터코드", readOnly = true, width = 4000),
        ColumnSpec("코드", readOnly = true, width = 4000),
        ColumnSpec("생성일", readOnly = true, width = 5000, millis = true)
    )
)

fun relationshipSpec(
    /**
     * '관계 유형' 드롭다운에 실을 목록 — 기본 유형만이 아니라 **이 시트에 실제로 실리는 값**을
     * 담아야 한다. 목록을 짓는 판정은 [RelationshipTypeOptions.forCharacterRelations]가 든다.
     */
    relationshipTypes: List<String> = Universe.DEFAULT_RELATIONSHIP_TYPES,
    factionNames: List<String> = emptyList()
) = SheetSpec(
    sheetName = "캐릭터 관계",
    freezeCols = 2,
    columns = listOf(
        ColumnSpec("캐릭터1", required = true, width = 6000),
        ColumnSpec("캐릭터2", required = true, width = 6000),
        ColumnSpec("관계 유형", required = true, dropdownOptions = relationshipTypes, width = 5000),
        // 양방향 관계 호칭 (2026.11.29 사용자 요청) — **말하는 쪽을 헤더에 담는다.**
        // '캐릭터1 호칭'으로 두면 *"캐릭터1을 부르는 말"*로도 읽혀, 한 번 뒤집히면 왕복 양쪽이
        // 서로의 호칭을 바꿔 쓴 채 남는다(그 어긋남은 아무 신호도 내지 않는다).
        // **드롭다운을 달지 않는다**: 호칭은 자유 입력이 본질이고, 유효성 검사는 목록 밖 값에
        // 경고 상자를 띄운다 — 새 호칭을 적을 때마다 상자가 뜨면 그것이 마찰이다(원칙 04).
        ColumnSpec("캐릭터1이 부르는 호칭", width = 5000),
        ColumnSpec("캐릭터2가 부르는 호칭", width = 5000),
        ColumnSpec("설명", width = 10000, wrap = true),
        ColumnSpec("강도", width = 3000),
        ColumnSpec("양방향", dropdownOptions = listOf("Y", "N"), width = 3000),
        ColumnSpec("표시순서", width = 3000),
        ColumnSpec("캐릭터1코드", readOnly = true, width = 4000),
        ColumnSpec("캐릭터2코드", readOnly = true, width = 4000),
        // 편집 가능한 참조 열 — 비우면 자동 관계가 수동 관계로 풀린다('세력 소속' 시트의 '세력'과 동형).
        // 참조의 '유무'는 이 열이, '대상'은 아래 '세력코드'가 정한다(refColumnIntent).
        ColumnSpec("세력", dropdownOptions = factionNames.takeIf { it.isNotEmpty() }, width = 5000),
        // 세력 자동 관계의 소속을 코드로도 싣는다 — 이름 충돌·기기 이전에도 연결이 유지되게(코드 우선 해석)
        ColumnSpec("세력코드", readOnly = true, width = 4000),
        ColumnSpec("생성일", readOnly = true, width = 5000, millis = true),
        // 관계 자체의 안정 식별자 — 이 열이 있으면 '관계 유형'을 고쳐도 같은 관계로 인식한다
        // (자연키가 캐릭터1+캐릭터2+유형이라 코드 없이는 rename과 신규를 구별할 수 없다)
        ColumnSpec("코드", readOnly = true, width = 4000)
    )
)

fun relationshipChangeSpec() = SheetSpec(
    sheetName = "관계 변화",
    freezeCols = 2,  // 캐릭터1·캐릭터2 — 형제 시트(캐릭터 관계)와 같은 자리 (V-6)
    columns = listOf(
        ColumnSpec("캐릭터1", required = true, width = 6000),
        ColumnSpec("캐릭터2", required = true, width = 6000),
        ColumnSpec("연도", required = true, width = 3000),
        ColumnSpec("월", width = 2000),
        ColumnSpec("일", width = 2000),
        ColumnSpec("관계 유형", width = 5000),
        ColumnSpec("설명", width = 10000, wrap = true),
        ColumnSpec("강도", width = 3000),
        ColumnSpec("양방향", dropdownOptions = listOf("Y", "N"), width = 3000),
        // 사건 참조는 코드 기반 — DB id는 복원/기기 이전 시 변해 참조로 부적합.
        // 가져오기는 구버전 "연결사건ID" 컬럼도 계속 인식한다 (하위 호환).
        ColumnSpec("연결사건코드", readOnly = true, width = 4000),
        ColumnSpec("코드", readOnly = true, width = 4000),
        ColumnSpec("캐릭터1코드", readOnly = true, width = 4000),
        ColumnSpec("캐릭터2코드", readOnly = true, width = 4000),
        ColumnSpec("생성일", readOnly = true, width = 5000, millis = true),
        // 이 이력이 붙은 **부모 관계**의 유형. 위 '관계 유형'(변화 시점의 유형)과 다른 값이다.
        // 같은 두 캐릭터 사이에 유형이 다른 관계가 여러 개일 수 있어(유니크 키가 쌍+유형),
        // 이 열이 없으면 이력이 어느 관계의 것인지 파일만으로 알 수 없다.
        ColumnSpec("부모관계유형", readOnly = true, width = 5000),
        // 부모 관계의 안정 식별자 — 유형까지 편집된 파일에서도 이력이 정확히 따라간다(코드 우선)
        ColumnSpec("관계코드", readOnly = true, width = 4000)
    )
)

fun nameBankSpec() = SheetSpec(
    sheetName = "이름 은행",
    freezeCols = 1,  // 이름 (V-6)
    columns = listOf(
        ColumnSpec("이름", required = true, width = 5000),
        ColumnSpec("성별", width = 3000),
        ColumnSpec("출처", width = 5000),
        ColumnSpec("메모", width = 8000, wrap = true),
        ColumnSpec("사용여부", dropdownOptions = listOf("Y", "N"), width = 4000),
        ColumnSpec("사용 캐릭터", width = 5000),
        ColumnSpec("사용캐릭터코드", readOnly = true, width = 4000),
        ColumnSpec("생성일", readOnly = true, width = 5000, millis = true),
        // 이름 은행 항목 자체의 안정 식별자 (F3-D) — 왕복 매칭 기준, 수정 금지
        ColumnSpec("코드", readOnly = true, width = 4000)
    )
)

fun userPresetTemplateSpec() = SheetSpec(
    sheetName = "필드 템플릿",
    freezeCols = 1,  // 이름 (V-6)
    columns = listOf(
        ColumnSpec("이름", required = true, width = 8000),
        ColumnSpec("설명", width = 15000, wrap = true),
        ColumnSpec("설정(JSON)", width = 15000),
        ColumnSpec("기본제공", dropdownOptions = listOf("Y", "N"), width = 4000),
        ColumnSpec("생성일", readOnly = true, width = 6000, millis = true),
        ColumnSpec("수정일", readOnly = true, width = 6000, millis = true)
    )
)

/**
 * 캐릭터 목록 프리셋(필터+정렬 조합) 왕복 — 이름이 유니크 키.
 * 작품 필터는 DB id가 기기마다 달라지므로 **작품코드 콤마 목록**으로 왕복한다(이식성).
 */
fun characterListPresetSpec() = SheetSpec(
    sheetName = "목록 프리셋",
    freezeCols = 1,  // 이름 (V-6)
    columns = listOf(
        ColumnSpec("이름", required = true, width = 8000),
        ColumnSpec("태그(JSON)", width = 10000),
        ColumnSpec("필드필터(JSON)", width = 15000),
        // 드롭다운 목록과 가져오기 유효값 검증이 **같은 상수**를 본다(검색 프리셋과 같은 규약) —
        // 리터럴로 나열해 두었더니 B-117이 정렬 하나를 더할 때 이 자리가 뒤처졌다.
        ColumnSpec("정렬종류", dropdownOptions = CharacterListPreset.SORT_KINDS.toList(), width = 4000),
        ColumnSpec("정렬필드키", width = 5000),
        // 대결 점수 정렬(B-117)의 대상 축. **코드**이지 이름이 아니다 — 축 이름은 세계관마다
        // 겹치고, 이 앱의 축은 판·처분·휴지통이 전부 코드로 가리킨다(R-1).
        ColumnSpec("대결축코드", width = 5000),
        ColumnSpec("정렬오름차순", dropdownOptions = listOf("Y", "N"), width = 4000),
        ColumnSpec("신체파트번호", width = 4000),
        ColumnSpec("작품코드목록", width = 10000),
        ColumnSpec("기본값", dropdownOptions = listOf("Y", "N"), width = 4000),
        ColumnSpec("생성일", readOnly = true, width = 6000, millis = true),
        ColumnSpec("수정일", readOnly = true, width = 6000, millis = true)
    )
)

fun searchPresetSpec() = SheetSpec(
    sheetName = "검색 프리셋",
    freezeCols = 1,  // 이름 (V-6)
    columns = listOf(
        ColumnSpec("이름", required = true, width = 8000),
        ColumnSpec("검색어", width = 10000),
        ColumnSpec("필터(JSON)", width = 15000),
        // 드롭다운 목록과 가져오기 유효값 검증이 같은 상수를 본다 — 규칙을 양쪽에 두면 드리프트한다
        ColumnSpec("정렬모드", dropdownOptions = SearchPreset.SORT_MODES, width = 5000),
        ColumnSpec("기본값", dropdownOptions = listOf("Y", "N"), width = 4000),
        ColumnSpec("생성일", readOnly = true, width = 6000, millis = true),
        ColumnSpec("수정일", readOnly = true, width = 6000, millis = true)
    )
)

fun factionSpec(universeNames: List<String> = emptyList()) = SheetSpec(
    sheetName = "세력",
    freezeCols = 1,  // 이름 (V-6)
    columns = listOf(
        ColumnSpec("이름", required = true, width = 8000),
        ColumnSpec("세계관", dropdownOptions = universeNames.takeIf { it.isNotEmpty() }, width = 8000),
        ColumnSpec("세계관코드", readOnly = true, width = 4000),
        ColumnSpec("설명", width = 15000, wrap = true),
        ColumnSpec("색상", width = 4000),
        ColumnSpec("자동관계유형", required = true, width = 6000),
        ColumnSpec("자동관계강도", width = 3000),
        ColumnSpec("코드", readOnly = true, width = 4000),
        ColumnSpec("정렬순서", width = 3000),
        ColumnSpec("생성일", readOnly = true, width = 5000, millis = true)
    )
)

fun factionMembershipSpec(factionNames: List<String> = emptyList()) = SheetSpec(
    sheetName = "세력 소속",
    freezeCols = 2,  // 세력·캐릭터 — 이 둘이 행의 정체다 (V-6)
    columns = listOf(
        ColumnSpec("세력", required = true, dropdownOptions = factionNames.takeIf { it.isNotEmpty() }, width = 8000),
        ColumnSpec("캐릭터", required = true, width = 8000),
        ColumnSpec("가입연도", width = 3000),
        ColumnSpec("탈퇴연도", width = 3000),
        ColumnSpec("탈퇴유형", dropdownOptions = listOf("", "순수제거", "설정상탈퇴"), width = 5000),
        ColumnSpec("탈퇴후관계유형", width = 6000),
        ColumnSpec("탈퇴후강도", width = 3000),
        ColumnSpec("세력코드", readOnly = true, width = 4000),
        ColumnSpec("캐릭터코드", readOnly = true, width = 4000),
        ColumnSpec("생성일", readOnly = true, width = 5000, millis = true)
    )
)

fun factionRelationshipSpec(
    factionNames: List<String> = emptyList(),
    /** 판정은 [RelationshipTypeOptions.forFactionRelations]가 든다 — 근거는 그 문서에 있다. */
    relationshipTypes: List<String> = Universe.DEFAULT_RELATIONSHIP_TYPES
) = SheetSpec(
    sheetName = "세력 관계",
    freezeCols = 2,  // 세력1·세력2 — 형제 시트(캐릭터 관계)와 같은 자리 (V-6)
    columns = listOf(
        ColumnSpec("세력1", required = true, dropdownOptions = factionNames.takeIf { it.isNotEmpty() }, width = 8000),
        ColumnSpec("세력2", required = true, dropdownOptions = factionNames.takeIf { it.isNotEmpty() }, width = 8000),
        ColumnSpec("관계 유형", required = true, dropdownOptions = relationshipTypes, width = 5000),
        ColumnSpec("설명", width = 10000, wrap = true),
        ColumnSpec("강도", width = 3000),
        ColumnSpec("양방향", dropdownOptions = listOf("Y", "N"), width = 3000),
        ColumnSpec("표시순서", width = 3000),
        ColumnSpec("세력1코드", readOnly = true, width = 4000),
        ColumnSpec("세력2코드", readOnly = true, width = 4000),
        ColumnSpec("생성일", readOnly = true, width = 5000, millis = true),
        // 관계 자체의 안정 식별자 — 형제 시트('캐릭터 관계')와 **같은 자리에 같은 뜻**이다.
        // 이 열이 있으면 '관계 유형'을 고쳐도 같은 관계로 인식한다(자연키가 세력1+세력2+유형이라
        // 코드 없이는 rename과 신규를 구별할 수 없어, 고친 행마다 관계가 하나씩 늘었다).
        ColumnSpec("코드", readOnly = true, width = 4000)
    )
)

/**
 * '앱 설정' 시트 — `설정값`만 고치는 자리이고, 나머지 셋은 **읽는 자리**다.
 *
 * `설명`·`입력 가능한 값` 두 칸은 2026.08.20 사용자 요청으로 생겼다:
 * *"각각의 칸이 뭘 의미하고 어떤 입력을 받는지를 알 방법이 없거든?"* — 그전까지 허용 범위는
 * 전부 코드 안에만 있었고, 사용자가 알 수 있는 길은 **틀린 값을 넣고 가져오기를 돌려 경고를
 * 읽는 것**뿐이었다(범위 밖 숫자는 조용히 좁혀져 그 경고조차 안 떴다).
 *
 * 두 칸이 `readOnly`인 것이 안내의 절반이다 — 사용 안내의 색 범례가 이미 *"회색 헤더/셀 =
 * 앱이 채우는 열"*이라 말하고 있어, 따로 설명하지 않아도 고칠 칸이 어디인지 보인다.
 * 가져오기는 이 두 열을 읽지 않는다(`importAppSettings`가 `설정키`·`설정값`만 본다).
 *
 * **옛 파일(두 칸짜리)도 그대로 들어온다** — 열은 이름으로 찾고 `설정값`만 필수다.
 */
fun appSettingsSpec() = SheetSpec(
    sheetName = "앱 설정",
    freezeCols = 1,  // 설정키 (V-6)
    columns = listOf(
        ColumnSpec("설정키", required = true, width = 8000),
        // AI 메시지 양식이 여러 줄이라 wrap을 켠다 — 안 켜면 셀을 열기 전에는 첫 줄만 보인다.
        ColumnSpec("설정값", width = 12000, wrap = true),
        ColumnSpec("설명", readOnly = true, width = 12000, wrap = true),
        ColumnSpec("입력 가능한 값", readOnly = true, width = 16000, wrap = true)
    )
)

/**
 * 이미지 라이브러리 메타(태그·링크 그룹) 시트 (G3).
 * 파일명은 basename만 기록한다 — 절대경로는 기기 간 이식성이 없으므로, 가져오기에서
 * zip 리맵(원경로 basename 매칭) 또는 로컬 filesDir 존재 확인으로 해석한다.
 * 링크그룹 토큰은 내보낸 값을 그대로 보존해 재가져오기가 멱등이 되게 한다.
 */
/**
 * '이미지' 시트에서 **그 행이 어느 그림인가**를 담는 칸의 이름.
 *
 * 상수인 이유는 **'사용 안내'가 이 이름을 그대로 싣기 때문이다.** 종전 안내는 그 자리를
 * *"'이미지' 시트의 이미지경로"*라 적었는데 그런 열은 없었다 — 캐릭터·세계관·작품 시트의
 * 열 이름이 안내에 그대로 옮겨 붙은 것이다. 두 자리가 같은 이름을 각자 적는 한 또 갈린다.
 */
const val IMAGE_SHEET_IDENTITY_COLUMN = "파일명"

fun imageMetaSpec() = SheetSpec(
    sheetName = "이미지",
    freezeCols = 1,  // 파일명 — 그 행의 정체다 (V-6)
    columns = listOf(
        ColumnSpec(IMAGE_SHEET_IDENTITY_COLUMN, required = true, readOnly = true, width = 10000),
        ColumnSpec("태그", width = 10000),
        // 편집 가능(결정 D2) — 같은 문자열을 쓴 행끼리 한 묶음이 된다. 회색으로 두면 "앱이 채우는
        // 열"로 읽혀 아무도 손대지 않는다. 여는 이상 규약도 태그 열과 같아야 한다:
        // 열이 없으면 기존 유지, 열이 있고 빈칸이면 해제(설계 9장 C-3).
        ColumnSpec("링크그룹", width = 9000),
        // **`char:` 토큰이 누구인지 파일 안에서 읽을 수 있게 한다.** 자동 링크 토큰은
        // `char:<캐릭터 내부 id>`인데(`AutoLinkPlanner.AUTO_TOKEN_PREFIX`), 이 워크북의 다른
        // 참조는 전부 16자리 코드라 **그 숫자를 캐릭터로 되짚을 길이 파일 어디에도 없었다**
        // (실측 2026.08.24 사용자 파일: 1,443행 중 1,437행이 `char:273` 꼴이다).
        //
        // 토큰 자체는 그대로 둔다 — 자동 링크 엔진의 불변식이고, 표기를 바꾸면 그 엔진과
        // DAO 질의까지 함께 옮겨야 한다. 대신 **읽기 전용 이름 열**을 곁에 세운다.
        // 형제 시트가 이미 쓰는 관용구다('이름 은행'의 사용 캐릭터 · '작품 필드값'의 작품제목).
        ColumnSpec("링크 캐릭터", readOnly = true, width = 6000),
        // 뗀 이미지 서랍(B-107 D1) — **빈칸 = 뗀 적 없음**이라 열 하나가 값과 상태를 겸한다.
        // 편집 가능한 이유는 서랍을 엑셀에서도 비울 수 있어야 하기 때문이다(개발 의도 4번).
        // 규약은 태그·링크그룹과 같다: 열이 없으면 기존 유지, 열이 있고 빈칸이면 해제.
        ColumnSpec("뗀날짜", width = 5000, millis = true),
        // 출처는 **읽기 전용**이다 — 사용자가 여기 캐릭터 코드를 손으로 적을 이유가 없고,
        // 없는 코드를 적으면 화면이 "지워진 캐릭터"라고 말하게 된다(고칠 길 없는 거짓).
        ColumnSpec("뗀곳", readOnly = true, width = 6000)
    )
)
