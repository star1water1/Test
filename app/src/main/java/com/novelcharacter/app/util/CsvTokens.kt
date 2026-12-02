package com.novelcharacter.app.util

/**
 * **쉼표로 갈리는 값의 규칙 — 앱 전체의 단일 소스** (순수 계층, Android 비의존).
 *
 * 이 규칙을 쓰는 자리는 둘이고 **한 벌이어야 한다**:
 * - **엑셀 목록 셀**(참여 캐릭터·태그·별칭처럼 앱이 이름을 이어 붙였다 되쪼개는 칸) — 규약 R-47.
 *   `excel/SheetSpec.kt`의 `joinCsv`/`splitCsv`가 이 객체를 부른다.
 * - **인앱 필드값 토큰**(통계·폼 자동완성·값 라이브러리·검색) — [FieldValueTokenizer].
 * - **인앱 다중값 입력칸**(태그·이명·별칭·선택지) — [MultiValueInput], 규약 R-63.
 * - **식별자를 담은 셀**(`대결 축` 시트의 필드 연결) — [DuelFieldLinks], B-261.
 *   감싸기는 셀 규약 그대로이고 **전각 정규화만 끈다**([split]의 `normalizeFullWidth`).
 *
 * 종전에는 앞쪽만 따옴표를 알고 뒤쪽은 `split(",")`이라 **같은 앱 안에서 같은 개념이 두 규칙**이었다
 * (B-178). `태그` 칸에 `"주인공, 남자"`라 적으면 한 값으로 들어오는데 복수 텍스트 필드 칸에 똑같이
 * 적으면 따옴표째 두 토큰으로 갈렸다.
 *
 * **규칙이 여기 사는 이유(계층):** `util`은 아무도 바라보지 않는 순수 계층이라 실행 검증이 되는
 * 거의 유일한 자리다(아키텍처 2장). 규칙을 `excel/`에 두면 `util`이 `excel`을 바라보게 되어
 * 의존 방향이 뒤집힌다 — 그래서 **정의는 여기, 엑셀 쪽 이름(`joinCsv`/`splitCsv`)은 위임**이다.
 *
 * ## 옛 값을 계속 읽는 경로가 이 규칙의 절반이다
 *
 * 저장·교환 형식이라 되돌리기 어려운 축이다(착수 규칙 3번 셋째). 따옴표가 없으면 [splitLegacy]가
 * 그대로 돌고, 그것이 **종전 구현 글자 그대로**다. 따옴표가 있어도 CSV 규칙에 어긋나면
 * (닫히지 않음 · 닫은 뒤 군더더기) 옛 규칙으로 되돌린다 — `"인용" 시리즈`처럼 따옴표를 글자로
 * 쓰던 값이 그대로 살아난다. 거부가 아니라 수용이다(개발 의도 4번).
 */
object CsvTokens {

    /**
     * 쉼표로 나눈다. 값 안의 쉼표는 **따옴표로 감싼다**(엑셀·CSV와 같은 방식 — 사용자 확정
     * 2026.08.04, `judgment_confirmations_2026-08.md` 7-6): `"Smith, John", Alice`
     * → [`Smith, John`, `Alice`].
     *
     * @param quotedOnlyIfNeeded **감싼 칸을 인정하는 조건을 좁힌다.** false면 CSV 관용 그대로라
     *   `"전체"`가 `전체`로 읽힌다(엑셀도 똑같이 동작한다 — 엑셀 셀은 그 익숙함이 규약을 고른
     *   이유이므로 방언으로 피하지 않는다). true면 **감싼 칸 중 하나라도 감쌀 필요가 있었을 때만**
     *   (안쪽에 쉼표나 따옴표가 있는 칸이 하나라도 있을 때만) 감싼 것으로 본다.
     *
     *   **인앱 필드값이 true인 이유가 이 판정의 안전장치다**(B-178 착수 조건). 좁히지 않으면
     *   *양끝이 따옴표인 기존 값* 전부가 뜻이 바뀌는데, 그 집합은 사용자 데이터를 봐야 셀 수 있고
     *   착수 세션에는 그 데이터가 없다. 좁히면 뜻이 바뀌는 값이 **따옴표 안에 쉼표가 든 값뿐**이고,
     *   그것들은 지금도 `"a` · `b"`로 갈려 있어 **잃을 뜻이 애초에 없다** — 세지 않고도 위험이 0이다.
     *
     * @param normalizeFullWidth **전각 ASCII를 반각으로 고쳐 읽는가**([toHalfWidth] — F4).
     *   기본값이 `!quotedOnlyIfNeeded`인 것은 **오늘까지의 두 부름을 글자 하나 안 바꾸기 위해서다**
     *   (셀은 정규화하고 인앱 값은 안 한다).
     *
     *   **이 인자를 가른 것이 B-261이다.** 종전에는 두 축이 [quotedOnlyIfNeeded] 하나에 묶여
     *   있었다 — *따옴표를 어디까지 인정하는가*와 *전각을 고쳐 읽는가*. 그런데 **사용자 확정
     *   7-6이 정한 것은 앞의 축뿐이고**(『따옴표로 감싼다 — 엑셀·CSV와 같은 방식』),
     *   전각 정규화는 그보다 앞선 F4의 관대함이 딸려 온 것이다. 묶여 있는 동안 셋째 부류가
     *   고를 것이 없었다: **토큰이 식별자인 셀** — 값을 *찾는* 이름이 아니라 **글자 그대로가
     *   곧 정체인 칸**(`대결 축` 시트의 필드 연결. `DuelFieldLinks`).
     *
     *   그 칸에서 정규화는 관대함이 아니라 **손실**이다. 필드 키는 `FieldEditDialog`와 '필드 정의'
     *   시트가 **원문 그대로** 싣는데(어느 쪽도 정규화하지 않는다), 연결 칸만 고쳐 읽으면
     *   `ｐｏｗｅｒ`라는 키가 왕복 한 번에 `power`가 되어 **어느 필드도 가리키지 않는 죽은 연결**이
     *   된다 — 두 시트가 같은 키를 다르게 읽는 셈이다. 반대로 이름·코드를 담은 칸은 값을 *찾는*
     *   자리라 그 관대함이 값어치를 하고, 못 찾으면 가져오기 결과가 말한다. **그래서 축을 갈랐지
     *   규약을 뒤집지 않았다** — 감싸기는 셋 다 CSV 관용 그대로다.
     *
     *   **좁힌 모드(인앱 값)가 정규화를 안 하는 근거는 종전과 같다:** 엑셀 셀은 CJK 입력기가 넣은
     *   전각 쉼표(，)를 구분자로 받아 주지만(F4 — 사람이 손으로 고치는 자리라 관대함이 값어치다),
     *   인앱 값에 그 관대함을 들여오면 **오늘 한 토큰인 `가，나`가 두 토큰으로 갈린다.** 그것은 바로
     *   이 판정이 막으려던 *조용한 뜻 바뀜*이다
     *   (실제로 그 시험을 세우다 잡았다 — 규칙을 옮겨 오면서 정규화가 딸려 왔었다).
     */
    fun split(
        value: String,
        quotedOnlyIfNeeded: Boolean = false,
        normalizeFullWidth: Boolean = !quotedOnlyIfNeeded
    ): List<String> {
        val source = if (normalizeFullWidth) toHalfWidth(value) else value
        if (!source.contains('"')) return splitLegacy(source)
        return parseQuoted(source, quotedOnlyIfNeeded) ?: splitLegacy(source)
    }

    /**
     * **글자 그대로가 곧 정체인 칸**을 쪼갠다 — 전각을 고쳐 읽지 않는다 (B-261의 축, 2026.08.22).
     *
     * [split]의 기본 관대함([toHalfWidth])은 *값을 찾는* 칸을 위한 것이다: 이름·코드는 못 찾으면
     * 가져오기 결과가 말해 주므로 전각을 반각으로 낮춰 읽는 편이 값어치가 있다. 그런데 **조회
     * 없이 그대로 저장되는 칸**에서는 그 정규화가 관대함이 아니라 **손실**이다 — 말해 줄 상대가
     * 없기 때문이다.
     *
     * 태그가 정확히 그 부류다. `ＮＰＣ`(전각) 태그를 내보낸 파일을 **한 글자도 고치지 않고**
     * 다시 들이면 종전에는 `NPC`로 바뀌어 저장됐고 경고가 한 줄도 없었다. 그 태그를 쓰던
     * '목록 프리셋'의 태그 열은 원문(`ＮＰＣ`)으로 왕복하므로, 왕복 한 번에 **프리셋이 어떤
     * 캐릭터도 걸러 내지 못하게** 됐다 — 두 시트가 같은 글자를 다르게 읽는 셈이다.
     * `DuelFieldLinks`가 같은 사유로 먼저 이 축을 갈랐다(필드 키가 왕복 한 번에 죽은 연결이 되던 자리).
     *
     * **감싸기는 그대로다** — 쉼표를 품은 값은 [quote]가 감싸고 여기서 그대로 풀리므로,
     * 전각 쉼표를 품은 태그도 왕복에서 쪼개지지 않는다.
     *
     * 부르는 자리를 여기 이름으로 두는 것이 요점이다 — 호출부마다 인자를 적으면 다시 두 규칙이 된다.
     */
    fun splitIdentity(value: String): List<String> = split(value, normalizeFullWidth = false)

    /** 종전 구현 그 자체 — 따옴표가 없거나 CSV 규칙에 어긋날 때의 경로. */
    fun splitLegacy(normalized: String): List<String> =
        normalized.split(",").map { it.trim() }.filter { it.isNotBlank() }

    /** 토큰들을 하나의 칸으로 잇는다 — [split]의 짝. 구분자를 품은 값만 감싼다. */
    fun join(values: Collection<String>): String = values.joinToString(", ") { quote(it) }

    /** 셀렉터를 받는 짝 — 호출부가 `joinToString(", ")`으로 되돌아가지 않게 한다. */
    fun <T> join(values: Collection<T>, selector: (T) -> String): String =
        values.joinToString(", ") { quote(selector(it)) }

    /** Write values whose full-width punctuation must round-trip literally. */
    fun <T> joinPreservingWidth(values: Collection<T>, selector: (T) -> String): String =
        values.joinToString(", ") { quote(selector(it), normalizeFullWidth = false) }

    /**
     * 한 값의 감싸기 판정. **감쌀지는 정규화한 모양으로 정한다** — 읽는 쪽이 [toHalfWidth] 뒤에
     * 파싱하므로 전각 쉼표(，)를 품은 값도 감싸지 않으면 그쪽에서 쪼개진다.
     */
    fun quote(value: String): String = quote(value, normalizeFullWidth = true)

    private fun quote(value: String, normalizeFullWidth: Boolean): String {
        val source = if (normalizeFullWidth) value.replace('＂', '"') else value
        if (!(if (normalizeFullWidth) needsQuoting(value) else source.any { it == ',' || it == '"' })) return value
        // 따옴표만 반각으로 고정한다 — 전각 따옴표를 그대로 두면 읽는 쪽의 정규화가
        // 그것을 따옴표로 바꿔 이스케이프 자리와 어긋난다(다른 전각 글자는 건드리지 않는다).
        return "\"" + source.replace("\"", "\"\"") + "\""
    }

    /** 이 값은 감싸야 하는가 — [quote]와 [split]의 좁힌 판정이 **같은 술어**를 보게 한다. */
    fun needsQuoting(value: String): Boolean =
        toHalfWidth(value).any { it == ',' || it == '"' }

    /**
     * 전각 ASCII(U+FF01–FF5E)를 반각으로 정규화한다. 엑셀에 CJK 입력기로 넣은 전각 쉼표(，)·
     * 전각 영숫자(Ｙ／１ 등)를 관대하게 수용하기 위한 공용 유틸 (F4). CJK 문자(예/참 등)는 그대로 둔다.
     */
    fun toHalfWidth(value: String): String {
        if (value.none { it.code in 0xFF01..0xFF5E }) return value
        return buildString(value.length) {
            for (c in value) append(if (c.code in 0xFF01..0xFF5E) (c.code - 0xFEE0).toChar() else c)
        }
    }

    /**
     * 불리언 셀이 켬으로 읽는 글자들 — **순서가 곧 안내 문구다**('입력 가능한 값' 칸과
     * 거절 사유가 이 목록을 그대로 잇는다. R-14 — 손으로 다시 적으면 어휘가 늘 때 문구만 낡는다).
     *
     * `켬`·`켜짐`·`ON`이 있는 이유: 시트의 기본값 표기 자체가 "켬"/"끔"이다
     * (`AppSettingsKeys.Domain.YesNo.defaultText`). **앱이 쓰는 낱말을 사용자가 셀에 적었는데
     * 정반대(끔)로 읽히는 것**이 종전 동작이었다.
     */
    val BOOLEAN_TRUE_TOKENS: List<String> =
        listOf("Y", "YES", "TRUE", "T", "1", "O", "예", "참", "켬", "켜짐", "ON")

    /** 불리언 셀이 끔으로 읽는 글자들. 빈 칸도 끔이지만 목록이 아니라 판정이 든다(아래 KDoc). */
    val BOOLEAN_FALSE_TOKENS: List<String> =
        listOf("N", "NO", "FALSE", "F", "0", "X", "아니오", "아니요", "거짓", "끔", "꺼짐", "OFF")

    /**
     * 엑셀 불리언 셀의 해석 — **단일 소스** (B-263 ⓑ에서 여기로 내렸다).
     *
     * [BOOLEAN_TRUE_TOKENS]·[BOOLEAN_FALSE_TOKENS]를 수용하고 전각 입력(Ｙ／１ 등)을
     * 정규화한다. **빈칸은 false다** — "열 있음 + 빈칸 = 비움 의도"(F1-A).
     * **그 밖의 글자는 null이다** — 오타를 조용히 '끔'으로 접으면 사용자가 적은 것과
     * 정반대 값이 들어갔는데 아무 말이 없다. 켬·끔을 갈라 말할 수 없는 값의 처분은
     * 부르는 쪽이 정한다(앱 설정 가져오기는 거절-유지, 그 밖의 관대한 자리는 [parseBoolean]).
     *
     * **왜 `excel/SheetSpec.kt`가 아니라 여기인가:** 그 파일은 POI를 import 해서 순수 JVM
     * 시험이 닿지 못한다. 복원 미리보기가 *파일 값과 현재 값이 같은가*를 판정하려면 이 해석이
     * 필요한데(`AppSettingsDiff`), 판정을 순수로 두는 것이 이 저장소가 R-33에서 세운 규칙이다.
     * `SheetSpec.parseSheetBoolean`은 [parseBoolean]으로 위임한다 — 바로 위 [toHalfWidth]와
     * 같은 꼴이고, **두 벌로 적으면 가져오기와 미리보기가 다른 값을 참이라 부르는 날이 온다.**
     */
    fun parseBooleanOrNull(value: String): Boolean? {
        val normalized = toHalfWidth(value.trim()).uppercase()
        return when {
            normalized.isEmpty() -> false
            BOOLEAN_TRUE_TOKENS.any { it == normalized } -> true
            BOOLEAN_FALSE_TOKENS.any { it == normalized } -> false
            else -> null
        }
    }

    /** [parseBooleanOrNull]의 관대판 — 켬으로 읽히는 글자만 켬, 나머지는 전부 끔. */
    fun parseBoolean(value: String): Boolean = parseBooleanOrNull(value) == true

    /**
     * 표준 CSV 규칙으로 판다. 규칙에 어긋나면 **null** — 호출측이 옛 규칙으로 되돌린다.
     * 따옴표는 **칸의 첫 글자일 때만** 감싼 것이고, 그 안의 `""`는 따옴표 한 글자다.
     */
    private fun parseQuoted(s: String, quotedOnlyIfNeeded: Boolean): List<String>? {
        val fields = ArrayList<String>()
        // 좁힌 모드의 인정 조건 — **감싼 칸 중 하나라도 감쌀 필요가 있었는가.**
        // *칸마다* 따지면(하나라도 불필요하면 통째로 옛 규칙) 사람이 CSV 습관대로 적은
        // `"가, 나", "다"`가 앱에서만 갈린다 — 엑셀 셀은 같은 글자를 한 값으로 읽으므로
        // **통일이 목적인 판정이 정작 두 규칙을 다시 만든다.** 반대로 *하나도 필요 없었으면*
        // 그것은 따옴표를 글자로 쓰던 옛 값이므로(`"별칭", 본명`) 손대지 않는다 —
        // 지키려는 것은 그 집합이고, 그 성질은 이 완화로 조금도 약해지지 않는다.
        var anyNeededQuoting = false
        var i = 0
        while (true) {
            // **공백의 뜻을 아래 `trim()`과 맞춘다.** 칸 앞을 `' '`만 건너뛰면, 엑셀에서 줄바꿈
            // (Alt+Enter)이나 붙여넣기로 들어온 탭이 앞에 붙는 순간 감싼 칸을 못 알아보고
            // 옛 규칙으로 쪼개진다 — 사용자는 규약대로 감쌌는데 아무 말 없이 값이 갈린다.
            // 판정에 실패하면 어차피 옛 규칙으로 되돌아가므로 넓히는 쪽이 손해가 없다.
            while (i < s.length && s[i].isWhitespace()) i++
            if (i < s.length && s[i] == '"') {
                i++
                val buf = StringBuilder()
                var closed = false
                while (i < s.length) {
                    if (s[i] == '"') {
                        if (i + 1 < s.length && s[i + 1] == '"') { buf.append('"'); i += 2 }
                        else { i++; closed = true; break }
                    } else { buf.append(s[i]); i++ }
                }
                if (!closed) return null                       // 닫히지 않은 따옴표
                while (i < s.length && s[i].isWhitespace()) i++
                if (i < s.length && s[i] != ',') return null   // 닫은 뒤 군더더기
                if (needsQuoting(buf.toString())) anyNeededQuoting = true
                fields.add(buf.toString())
            } else {
                val next = s.indexOf(',', i)
                val end = if (next < 0) s.length else next
                fields.add(s.substring(i, end).trim())
                i = end
            }
            if (i < s.length && s[i] == ',') { i++ } else break
        }
        // 감싼 칸이 하나도 감쌀 필요가 없었으면 이 글자는 우리가 쓴 것이 아니다 — 옛 규칙에 넘긴다
        if (quotedOnlyIfNeeded && !anyNeededQuoting) return null
        return fields.filter { it.isNotBlank() }
    }
}
