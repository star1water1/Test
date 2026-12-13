package com.novelcharacter.app.pcbridge

import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.repository.CharacterFieldValueMerge
import com.novelcharacter.app.util.color.ColorValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeFormTest {

    private fun field(
        id: Long,
        type: String,
        key: String = "k$id",
        name: String = "필드$id",
        config: String = "{}",
        required: Boolean = false,
        group: String = "기본 정보"
    ) = FieldDefinition(
        id = id,
        universeId = 1L,
        key = key,
        name = name,
        type = type,
        config = config,
        groupName = group,
        isRequired = required
    )

    private fun viewOf(f: FieldDefinition, value: String = "", calc: Map<Long, String> = emptyMap()) =
        BridgeForm.describe(listOf(f), mapOf(f.id to value), calc).fields.single()

    // ───────── 타입별 기술자 ─────────

    @Test
    fun text_isPlainLine() {
        val v = viewOf(field(1, FieldType.TEXT.name), "안녕")
        assertEquals(BridgeForm.Input.Line("안녕"), v.input)
        assertFalse(v.readOnly)
        assertNull(v.notice)
        assertEquals("TEXT", v.type)
    }

    @Test
    fun number_isNumericButCarriedAsText() {
        // 소수·단위가 섞인 기존 값을 숫자로 접지 않는다.
        val v = viewOf(field(2, FieldType.NUMBER.name), "173.5")
        assertEquals(BridgeForm.Input.Numeric("173.5"), v.input)
    }

    @Test
    fun select_carriesOptionsFromConfig() {
        val v = viewOf(field(3, FieldType.SELECT.name, config = """{"options":["남","여","?"]}"""), "여")
        assertEquals(BridgeForm.Input.Choice("여", listOf("남", "여", "?")), v.input)
    }

    @Test
    fun grade_usesGradeOptionsIncludingDefault() {
        val v = viewOf(field(4, FieldType.GRADE.name), "A")
        assertEquals(BridgeForm.Input.Choice("A", listOf("C", "B", "A", "S")), v.input)
    }

    /** 다중값은 **저장된 줄 그대로** 나른다 — 쪼개 다시 붙이면 따옴표 관용이 갈린다(R-63). */
    @Test
    fun multiText_carriesStoredLineVerbatim() {
        val stored = """"별칭, 둘", 본명"""
        val v = viewOf(field(5, FieldType.MULTI_TEXT.name), stored)
        assertEquals(BridgeForm.Input.Line(stored), v.input)
    }

    @Test
    fun colorPickerChangesOnlyTheNamedSlotAndKeepsOtherTokens() {
        val config = """{"color":{"mode":"slots","slots":["왼눈","오른눈","가운데"]}}"""
        val field = field(5, FieldType.COLOR.name, config = config)
        val raw = """"왼눈: rgb(12, 34, 56)", 오른눈: #abc, 예전 칸: 무지갯빛, ": 기억: 푸른빛""""
        val view = viewOf(field, raw)
        assertEquals(BridgeForm.Input.Line(raw), view.input)
        assertEquals(listOf(
            BridgeForm.ColorSlot("왼눈", "#0C2238"),
            BridgeForm.ColorSlot("오른눈", "#AABBCC"),
            BridgeForm.ColorSlot("가운데", null)
        ), view.colorSlots)

        val picks = BridgeForm.Submitted.SlotColors(raw, mapOf(
            "오른눈" to "#2e5a9c", "가운데" to "#B8322A", "없는 칸" to "#000000", "왼눈" to "잘못된 값"
        ))
        val saved = BridgeForm.collect(listOf(field), mapOf(field.id to picks), 1).single()
        val tokens = ColorValue.parseList(saved.value, ColorFieldConfig.Mode.SLOTS)
        assertEquals(listOf(
            ColorValue.Token("왼눈", "rgb(12, 34, 56)"),
            ColorValue.Token("오른눈", "#2E5A9C"),
            ColorValue.Token("예전 칸", "무지갯빛"),
            ColorValue.Token(null, "기억: 푸른빛"),
            ColorValue.Token("가운데", "#B8322A")
        ), tokens)
        assertEquals(saved.value, BridgeForm.collect(listOf(field), mapOf(
            field.id to BridgeForm.Submitted.Text(saved.value)
        ), 1).single().value)
    }

    /** R-16 — 계산 필드는 저장 행이 없고, 웹에서도 읽기 전용이다. */
    @Test
    fun calculated_isReadOnlyWithReason() {
        val f = field(6, FieldType.CALCULATED.name)
        val v = viewOf(f, "무시됨", mapOf(6L to "42"))
        assertEquals(BridgeForm.Input.Readonly("42"), v.input)
        assertTrue(v.readOnly)
        assertEquals(BridgeForm.NOTICE_CALCULATED, v.notice)
    }

    /** 계산 실패를 0으로 접지 않는다 — 값이 없으면 빈 글자다. */
    @Test
    fun calculated_missingDisplayIsBlankNotZero() {
        val v = viewOf(field(7, FieldType.CALCULATED.name), "", emptyMap())
        assertEquals(BridgeForm.Input.Readonly(""), v.input)
    }

    /**
     * **모르는 타입을 TEXT로 접지 않는다.** 월드패키지·프리셋 JSON·손으로 고친 DB가
     * 모르는 글자를 실어 올 수 있고, 조용히 접으면 저장이 값의 모양을 바꾼다.
     */
    @Test
    fun unknownType_isReadOnlyWithReason_notFoldedToText() {
        val v = viewOf(field(8, "SOMETHING_NEW"), "원래 값")
        assertEquals(BridgeForm.TYPE_UNKNOWN, v.type)
        assertEquals(BridgeForm.Input.Readonly("원래 값"), v.input)
        assertTrue(v.readOnly)
        assertEquals(BridgeForm.NOTICE_UNKNOWN_TYPE, v.notice)
    }

    // ───────── 구조화 입력 ─────────

    /** BODY_SIZE는 설정이 없어도 B/W/H 3칸이다 — `DEFAULT_BODY_SIZE`가 단일 소스다. */
    @Test
    fun bodySize_defaultsToThreeNumericPartsWithUnit() {
        val v = viewOf(field(9, FieldType.BODY_SIZE.name), "88-60-90")
        val parts = (v.input as BridgeForm.Input.Parts).parts
        assertEquals(listOf("B", "W", "H"), parts.map { it.label })
        assertEquals(listOf("88", "60", "90"), parts.map { it.value })
        assertEquals(listOf("B (cm)", "W (cm)", "H (cm)"), parts.map { it.hint })
        assertTrue(parts.all { it.numeric })
    }

    @Test
    fun structuredText_usesConfiguredParts() {
        val cfg = """{"structuredInput":{"enabled":true,"separator":"-",
            "parts":[{"label":"월","inputType":"number"},{"label":"일","inputType":"number"}]}}"""
        val v = viewOf(field(10, FieldType.TEXT.name, config = cfg), "03-15")
        val parts = (v.input as BridgeForm.Input.Parts).parts
        assertEquals(listOf("월", "일"), parts.map { it.label })
        assertEquals(listOf("03", "15"), parts.map { it.value })
        // 단위가 없으면 힌트는 라벨 그대로다.
        assertEquals(listOf("월", "일"), parts.map { it.hint })
    }

    /** 빈 파트는 자리를 지킨다 — 어느 칸이 비었는지 PC에서도 보여야 한다. */
    @Test
    fun structured_emptyPartsKeepTheirSlots() {
        val v = viewOf(field(11, FieldType.BODY_SIZE.name), "88--90")
        val parts = (v.input as BridgeForm.Input.Parts).parts
        assertEquals(listOf("88", "", "90"), parts.map { it.value })
    }

    /**
     * 구조화를 켜기 전에 적은 **구분자 없는 자유 글**은 첫 파트로 몰린다.
     * 앱 편집 폼이 그렇게 채우므로(`DynamicFieldFormBuilder` 659행) PC도 같아야 한다 —
     * 읽기 화면의 `displayValue`를 닮으면 저장이 값을 바꾼다.
     */
    @Test
    fun structured_legacyFreeTextGoesToFirstPart_matchingAppEditForm() {
        val v = viewOf(field(12, FieldType.BODY_SIZE.name), "보통 체형")
        val parts = (v.input as BridgeForm.Input.Parts).parts
        assertEquals(listOf("보통 체형", "", ""), parts.map { it.value })
    }

    // ───────── 기술자 부가 정보 ─────────

    @Test
    fun describe_carriesNameKeyGroupRequiredDescription() {
        val f = field(
            13, FieldType.TEXT.name, key = "mana", name = "마나친화", required = true,
            group = "능력", config = """{"description":"타고난 친화도"}"""
        )
        val v = viewOf(f)
        assertEquals("mana", v.key)
        assertEquals("마나친화", v.name)
        assertEquals("능력", v.group)
        assertTrue(v.required)
        assertEquals("타고난 친화도", v.description)
    }

    // ───────── 커버 집합 (R-5) ─────────

    /**
     * 커버 집합은 기술자를 만든 목록에서 내고 **CALCULATED는 들지만 모르는 타입은 빠진다**.
     *
     * CALCULATED를 넣는 것은 앱 폼과 같다 — 계산값은 저장하지 않으므로 커버에 들어 있는 것이
     * 곧 "식이 바뀌면 옛 계산값을 남기지 않는다"다.
     *
     * 모르는 타입을 빼는 것은 이 폼이 그 필드를 **읽기 전용으로 그리기 때문**이다. 커버의 뜻이
     * *"폼이 전체 진실"*이고 폼에 없는 커버 id는 지워지므로([CharacterFieldValueMerge]),
     * 넣어 두면 *"보존한다"고 적어 둔 값이 이름 한 칸만 고쳐 저장해도 지워진다*(PR #462 리뷰 P1).
     * 앱 폼은 같은 자리를 편집 가능한 글 칸으로 그려 값이 왕복하므로 넣어도 잃지 않는다.
     */
    @Test
    fun coverSet_holdsCalculatedButNotUnknownTypes() {
        val fields = listOf(
            field(20, FieldType.TEXT.name),
            field(21, FieldType.CALCULATED.name),
            field(22, "WHO_KNOWS")
        )
        val d = BridgeForm.describe(fields, emptyMap())
        assertEquals(setOf(20L, 21L), d.coveredFieldDefinitionIds)
        // 기술자는 셋 다 낸다 — 보여 주기는 하고 고치는 길만 열지 않는다.
        assertEquals(3, d.fields.size)
    }

    /**
     * 모르는 타입의 값은 **다른 칸을 저장해도 살아남는다** — ①의 계약을 수집·병합까지 이어서 본다.
     *
     * 이 시험이 보는 것이 PR #462 리뷰 P1의 실패 모양이다: 읽기 전용으로 그려 둔 값이
     * 이름 한 칸을 고쳐 저장하는 것만으로 사라졌다.
     */
    @Test
    fun unknownTypeValueSurvivesSavingAnotherField() {
        val fields = listOf(field(30, FieldType.TEXT.name), field(31, "WHO_KNOWS"))
        val stored = mapOf(30L to "옛 이름", 31L to "건드리면 안 되는 값")
        val d = BridgeForm.describe(fields, stored)

        // 웹은 모르는 타입 칸을 되돌려보내지 않는다(읽기 전용이라 입력칸이 없다).
        val submitted = mapOf(30L to BridgeForm.Submitted.Text("새 이름"))
        val collected = BridgeForm.collect(fields, submitted, characterId = 7L)
        val existing = stored.map {
            CharacterFieldValue(characterId = 7L, fieldDefinitionId = it.key, value = it.value)
        }

        val merged = CharacterFieldValueMerge.merge(collected, d.coveredFieldDefinitionIds, existing)
        val byField = merged.associate { it.fieldDefinitionId to it.value }
        assertEquals("새 이름", byField[30L])
        assertEquals("건드리면 안 되는 값", byField[31L])
    }

    @Test
    fun coverSet_isEmptyWhenNothingRendered() {
        // "값이 전부 비었다"와 "애초에 렌더할 필드가 없다"는 다른 사실이다 (R-5).
        val d = BridgeForm.describe(emptyList(), emptyMap())
        assertTrue(d.coveredFieldDefinitionIds.isEmpty())
        assertTrue(d.fields.isEmpty())
    }

    // ───────── 숫자칸으로 그릴 수 없는 값 (PR #462 리뷰 P1) ─────────

    /**
     * 브라우저의 `input[type=number]`는 숫자로 읽히지 않는 값을 **빈 글자로 만든다.**
     * 그래서 그런 값은 숫자칸으로 내지 않는다 — 숫자 키패드보다 값이 먼저다.
     */
    @Test
    fun numberField_withNonNumericLegacyValue_fallsBackToTextLine() {
        // 엑셀에서 들여온 타입 불일치 값 — 경고만 하고 값은 보존해 둔 자리다.
        val v = viewOf(field(40, FieldType.NUMBER.name), "twenty")
        assertEquals(BridgeForm.Input.Line("twenty"), v.input)
        assertFalse(v.readOnly)
    }

    @Test
    fun numberField_withNumericOrEmptyValue_staysNumeric() {
        assertEquals(BridgeForm.Input.Numeric("173"), viewOf(field(41, FieldType.NUMBER.name), "173").input)
        assertEquals(BridgeForm.Input.Numeric("52.5"), viewOf(field(42, FieldType.NUMBER.name), "52.5").input)
        assertEquals(BridgeForm.Input.Numeric("-3"), viewOf(field(43, FieldType.NUMBER.name), "-3").input)
        assertEquals(BridgeForm.Input.Numeric(""), viewOf(field(44, FieldType.NUMBER.name), "").input)
    }

    /**
     * 구조화 파트도 같다 — 옛 체형 자유 글은 첫 파트로 몰리는데
     * (`structured_legacyFreeTextGoesToFirstPart_matchingAppEditForm`), 그 파트를 숫자칸으로
     * 그리면 저장이 값을 비운다. **그 파트만** 글 칸으로 내리고 나머지는 숫자칸을 지킨다.
     */
    @Test
    fun structuredPart_withNonNumericValue_dropsNumericOnThatPartOnly() {
        val v = viewOf(field(45, FieldType.BODY_SIZE.name), "보통 체형")
        val parts = (v.input as BridgeForm.Input.Parts).parts
        assertEquals(listOf("보통 체형", "", ""), parts.map { it.value })
        assertFalse(parts[0].numeric)   // 값이 숫자가 아니다 — 글 칸으로 낸다
        assertTrue(parts[1].numeric)    // 빈 값은 숫자칸이 안전하다
        assertTrue(parts[2].numeric)
    }

    @Test
    fun structuredPart_withNumericValues_staysNumeric() {
        val v = viewOf(field(46, FieldType.BODY_SIZE.name), "88-60-90")
        val parts = (v.input as BridgeForm.Input.Parts).parts
        assertEquals(listOf("88", "60", "90"), parts.map { it.value })
        assertTrue(parts.all { it.numeric })
    }

    // ───────── 값 수집 ─────────

    @Test
    fun collect_skipsCalculatedAndUnknownType() {
        val fields = listOf(
            field(30, FieldType.TEXT.name),
            field(31, FieldType.CALCULATED.name),
            field(32, "WHO_KNOWS")
        )
        val got = BridgeForm.collect(
            fields,
            mapOf(
                30L to BridgeForm.Submitted.Text("값"),
                31L to BridgeForm.Submitted.Text("계산값"),
                32L to BridgeForm.Submitted.Text("되돌려받은 값")
            ),
            characterId = 7L
        )
        assertEquals(listOf(30L), got.map { it.fieldDefinitionId })
        assertEquals("값", got.single().value)
        assertEquals(7L, got.single().characterId)
    }

    /** 빈 값은 담지 않는다 — 담지 않는 것이 "사용자가 비웠다"의 표현이다. */
    @Test
    fun collect_dropsBlankSoMergeCanDelete() {
        val fields = listOf(field(33, FieldType.TEXT.name), field(34, FieldType.TEXT.name))
        val got = BridgeForm.collect(
            fields,
            mapOf(
                33L to BridgeForm.Submitted.Text("   "),
                34L to BridgeForm.Submitted.Text(" 남는 값 ")
            ),
            characterId = 1L
        )
        assertEquals(listOf(34L), got.map { it.fieldDefinitionId })
        assertEquals("남는 값", got.single().value)
    }

    /** 보내지 않은 필드는 빈 값과 같게 다룬다. */
    @Test
    fun collect_missingSubmissionIsBlank() {
        val fields = listOf(field(35, FieldType.TEXT.name))
        assertTrue(BridgeForm.collect(fields, emptyMap(), 1L).isEmpty())
    }

    @Test
    fun collect_joinsStructuredPartsWithConfiguredSeparator() {
        val fields = listOf(field(36, FieldType.BODY_SIZE.name))
        val got = BridgeForm.collect(
            fields,
            mapOf(36L to BridgeForm.Submitted.Parts(listOf("88", "60", "90"))),
            characterId = 2L
        )
        assertEquals("88-60-90", got.single().value)
    }

    /** 파트가 전부 비면 값이 없는 것이다 — `-​-` 같은 껍데기를 저장하지 않는다. */
    @Test
    fun collect_allBlankPartsIsNoValue() {
        val fields = listOf(field(37, FieldType.BODY_SIZE.name))
        val got = BridgeForm.collect(
            fields,
            mapOf(37L to BridgeForm.Submitted.Parts(listOf("", "  ", ""))),
            characterId = 2L
        )
        assertTrue(got.isEmpty())
    }

    /** 일부만 비면 자리를 지켜 저장한다 — 앱 폼과 같은 모양이다. */
    @Test
    fun collect_partiallyFilledPartsKeepSlots() {
        val fields = listOf(field(38, FieldType.BODY_SIZE.name))
        val got = BridgeForm.collect(
            fields,
            mapOf(38L to BridgeForm.Submitted.Parts(listOf("88", "", "90"))),
            characterId = 2L
        )
        assertEquals("88--90", got.single().value)
    }

    @Test
    fun collect_multiTextStoresTheLineAsGiven() {
        val fields = listOf(field(39, FieldType.MULTI_TEXT.name))
        val got = BridgeForm.collect(
            fields,
            mapOf(39L to BridgeForm.Submitted.Text(""""별칭, 둘", 본명""")),
            characterId = 3L
        )
        assertEquals(""""별칭, 둘", 본명""", got.single().value)
    }

    /** 구조화가 꺼진 필드에 파트가 와도 앱의 비구조화 경로와 같게 붙인다. */
    @Test
    fun collect_partsOnNonStructuredFieldUsesDashJoin() {
        val fields = listOf(field(40, FieldType.NUMBER.name))
        val got = BridgeForm.collect(
            fields,
            mapOf(40L to BridgeForm.Submitted.Parts(listOf("1", "2"))),
            characterId = 4L
        )
        assertEquals("1-2", got.single().value)
    }

    @Test fun `고치지 않고 돌아온 모양은 브라우저의 칸을 따른다`() {
        assertEquals("ab", BridgeForm.echo(field(1, "TEXT"), "a\r\nb"))
        assertEquals("twenty", BridgeForm.echo(field(1, "NUMBER"), "twenty"))
        val choice = field(1, "SELECT", config = """{"options":["금발","흑발"]}""")
        assertEquals("흑발", BridgeForm.echo(choice, "흑발"))
        assertEquals("", BridgeForm.echo(choice, "목록에 없는 값"))
        assertEquals("", BridgeForm.echo(field(1, "CALCULATED"), "3"))
    }
}
