package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.StructuredInputConfig

/**
 * 캐릭터 목록 정렬을 위해 저장된 필드값(String)을 비교키로 변환하는 단일 소스.
 *
 * 수치형(NUMBER/GRADE/BODY_SIZE/CALCULATED)의 변환 규칙은 통계 랭킹(`StatsDataProvider.computeRanking`)과
 * **동일한 하위 헬퍼**(`GradeValueResolver`·`StructuredInputConfig`·`FormulaEvaluator`)를 재사용해 일치시킨다.
 * TEXT/SELECT/MULTI_TEXT는 목록 탐색 직관성을 위해 **가나다순**(통계의 빈도순과 의도적으로 다름).
 *
 * CALCULATED는 캐릭터별 전체 필드맵이 필요하므로 여기서 다루지 않고 호출부(ViewModel)가
 * `FormulaEvaluator`로 계산한다. [isNumericSortType]로 수치/문자 정렬 경로를 구분한다.
 */
object FieldValueSorter {

    /**
     * 필드 타입이 수치 정렬 대상인지. (CALCULATED 포함 — 실제 계산은 호출부가 수행)
     *
     * **"이 타입이 수를 내는가"의 단일 소스다** (B-55, 2026.08.13). 같은 집합이 종전에 세 벌로
     * 적혀 있었다 — 여기 · 통계의 `NUMERIC_RANKING_TYPES` · 읽기 화면의 `numericTypes`. 셋이
     * 우연히 같았을 뿐이고, **갈리면 목록에서 수로 줄 세워지는 필드가 통계에서는 빈도로 세지는**
     * 모양이 된다. 위 KDoc이 이미 *"통계 랭킹과 동일한 하위 헬퍼를 재사용해 일치시킨다"*고
     * 적어 두었으므로, 여기서는 그 약속을 함수 하나로 만든 것뿐이다.
     *
     * **`when`을 쓰고 `in setOf(...)`를 안 쓰는 것이 요점이다** — 집합은 타입이 늘어도 조용히
     * 빠지지만 exhaustive `when`은 컴파일을 깨서 답을 강요한다(이 판의 전부).
     */
    fun isNumericSortType(type: FieldType?): Boolean = when (type) {
        FieldType.NUMBER, FieldType.GRADE, FieldType.BODY_SIZE, FieldType.CALCULATED -> true
        FieldType.TEXT, FieldType.SELECT, FieldType.MULTI_TEXT, FieldType.COLOR -> false
        // 모르는 타입은 수로 읽지 않는다 — 문자 정렬로 가면 적어도 값이 보인다.
        null -> false
    }

    /**
     * 수치형 필드값 → Double 비교키. 반드시 값이 속한 [ownerField](세계관별 config 차이 대응)로 해석한다.
     * 파싱 불가/빈 값은 null → 호출부가 최후순 배치. CALCULATED는 대상 아님(null 반환).
     */
    fun numericValue(ownerField: FieldDefinition, rawValue: String, bodySizePartIndex: Int?): Double? {
        if (rawValue.isBlank()) return null
        return when (ownerField.fieldType) {
            FieldType.NUMBER -> rawValue.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
            FieldType.GRADE -> GradeValueResolver.resolveFromConfig(ownerField, rawValue.trim())
            FieldType.BODY_SIZE -> {
                val sic = StructuredInputConfig.fromConfig(ownerField.config)
                val partIdx = (bodySizePartIndex ?: 0).coerceAtLeast(0)
                val parts = if (sic.enabled) {
                    rawValue.split(sic.separator).map { it.trim() }
                } else {
                    rawValue.split(RegexCharClasses.DASH_SLASH_WHITESPACE).map { it.trim() }
                }
                parts.getOrNull(partIdx)?.toDoubleOrNull()?.takeIf { it.isFinite() }
            }
            // CALCULATED는 캐릭터별 전체 필드맵이 필요해 호출부(ViewModel)가 계산한다 —
            // [isNumericSortType]은 참인데 여기서 null인 유일한 타입이라 따로 적어 둔다.
            FieldType.CALCULATED -> null
            FieldType.TEXT, FieldType.SELECT, FieldType.MULTI_TEXT, FieldType.COLOR -> null
            null -> null
        }
    }

    /**
     * 문자열형 필드값 → 가나다 비교키(소문자 정규화).
     * **여러 토큰을 담는 필드는 토큰 중 사전순 최소값**이 대표값이다. 빈 값은 null → 최후순.
     *
     * **쪼갤지 말지를 여기서 판단하지 않는다 (B-37).** 종전에는 `field.type == "MULTI_TEXT"`를
     * 직접 견줘, **쉼표 목록 표시 형식의 TEXT가 `"검, 활"` 통문자열로 정렬**됐다 — 같은 값이
     * 통계에서는 두 토큰인데 목록 정렬에서는 하나였다(S-18이 순위에서 없앤 하드코딩의 쌍둥이).
     * 이제 [FieldValueTokenizer]가 그 판단의 단일 소스이므로, 다중 토큰 타입이 늘어도
     * 이 함수는 따라 움직인다.
     *
     * **대표값 규칙은 "토큰 중 사전순 최소"다** — 종전 `MULTI_TEXT`가 쓰던 그대로이고
     * 확정 7-5가 그것을 나머지 타입으로 넓히기로 정했다. 기각된 쪽(맨 앞 토큰)이었다면
     * 기존 `MULTI_TEXT` 필드의 정렬이 전부 조용히 달라졌을 자리다.
     *
     * **다만 "사전순"의 잣대는 뒤에 한 번 고쳐졌다**(2026.08.23) — 대표를 고를 때도
     * 소문자로 접는다. 그래서 대소문자가 섞인 `MULTI_TEXT` 값(`Zebra, apple`)의 정렬키는
     * 이때 바뀌었다. 사유는 아래 블록 주석에 있다.
     */
    /*
     * **대표를 고르는 잣대와 줄 세우는 잣대가 같아야 한다.** 종전에는 `minOrNull()`이
     * **원문 토큰**에 대해 돌아 대문자가 소문자보다 먼저인 UTF-16 순서로 대표를 고르고,
     * 그 뒤에야 `lowercase()`가 걸렸다 — 같은 함수 안에 잣대가 두 벌이었다. 그래서
     * `Zebra, apple`의 정렬키가 `zebra`가 되어(대표는 `apple`이어야 한다) 그 캐릭터가
     * `banana`보다 뒤에 섰고, 사용자는 자기 데이터에 `apple`이 있는데도 앞에 안 오는
     * 이유를 알 수 없었다. 한글만 든 값은 답이 바뀌지 않는다.
     */
    fun textValue(
        field: FieldDefinition,
        rawValue: String,
        /** 이 주인의 색 짝 — 있으면 색 정렬이 주인의 색 → 말의 색 → 사전 순으로 읽는다(설계 color_owner_override 5장). */
        colorOverrides: List<com.novelcharacter.app.data.model.ColorOverrideRow> = emptyList(),
        namedColor: (String) -> Int? = { null }
    ): String? {
        if (field.fieldType == FieldType.COLOR && colorOverrides.isNotEmpty()) {
            val mode = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(field.config).mode
            val resolution = com.novelcharacter.app.util.color.ColorResolution.of(mode, colorOverrides, namedColor)
            return com.novelcharacter.app.util.color.ColorValue.parseList(rawValue, mode).mapNotNull {
                com.novelcharacter.app.util.color.ColorAnalytics.orderKey(resolution.resolve(it))
            }.minOrNull()
        }
        val tokens = FieldValueTokenizer.tokenize(field, rawValue)
        if (field.fieldType == FieldType.COLOR) {
            return tokens.mapNotNull { token ->
                com.novelcharacter.app.util.color.ColorAnalytics.orderKey(
                    com.novelcharacter.app.util.color.ColorValue.parse(token, namedColor)
                )
            }.minOrNull()
        }
        return tokens.minOfOrNull { it.lowercase() }
    }
}
