package com.novelcharacter.app.data.repository

import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ProfileGap
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ProfileReading
import com.novelcharacter.app.util.TemporalFieldResolver.Reason
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value

/**
 * 프로필을 읽는 쪽(AI 문맥·공유 카드·PDF)이 값 옆에 함께 전할 **시점 기록의 사정**. 프로필 값이 기준연도의
 * 기록과 다르거나 기록으로 정해지지 않을 때만 적는다(설계 11.1). 프로필 값을 바꾸지 않으며, 후보가 여럿인
 * 항목을 하나로 고르지도 않는다.
 *
 * 이미지는 글로 전할 값이 아니어서 뺀다.
 */
internal class ProfileRecordNotes(
    /** 기록과 견준 해. 기록이 없거나 작품의 기준연도·달력이 없으면 null이다. */
    val year: Int?,
    val name: String?,
    /** 필드 정의 id → (필드 이름, 적을 말). */
    val fields: Map<Long, Pair<String, String>>,
    /** 문서에 적을 시점. 무엇을 읽은 결과인지 값과 함께 전한다. */
    val scope: String? = year?.let { "작품 기준연도 ${it}년" },
    val image: String? = null,
    /** 기준연도가 아닌 해를 읽을 때만 있다. */
    val references: References? = null
) {
    /** 그해의 기록이 없어 기준 프로필에서 가져온 것. 시간화하지 않은 별칭·메모 등은 언제나 여기에 든다. */
    class References(val fields: Set<Long>, val name: Boolean)

    fun mark(fieldId: Long): String = if (references != null && fieldId in references.fields) REFERENCE_MARK else ""

    /** 항목 이름과 사정의 짝. 프로필 값과 이름이 겹치지 않게 항목 이름에 `시점 기록`을 붙인다. */
    fun lines(): List<Pair<String, String>> =
        listOfNotNull(name?.let { "캐릭터명(시점 기록)" to it }) + fields.values.map { (field, text) -> "$field(시점 기록)" to text }

    companion object {
        const val REFERENCE_MARK = " *"
        val NONE = ProfileRecordNotes(null, null, emptyMap())

        fun of(readings: List<ProfileReading>): ProfileRecordNotes {
            val year = readings.firstNotNullOfOrNull { reading -> reading.year?.takeIf { reading.gap != ProfileGap.NO_WORK_YEAR } }
                ?: return NONE
            val notes = readings.mapNotNull { reading -> note(reading, year)?.let { reading to it } }
            return ProfileRecordNotes(
                year,
                notes.firstOrNull { it.first.subject.aspect == TemporalAspect.NAME }?.second,
                notes.filter { it.first.subject.aspect == TemporalAspect.FIELD }
                    .associate { (reading, text) -> reading.subject.fieldId to (reading.subject.field.name to text) }
            )
        }

        private fun note(reading: ProfileReading, year: Int): String? {
            if (reading.recorded != null) {
                return if (reading.matches) null else "${year}년 기록은 ${text(reading.subject, reading.recorded)}"
            }
            return reading.result?.let { undecidedRecord(reading.subject, it, year) }
        }
    }
}

/** [year]의 값이 기록으로 정해지지 않은 사정. 값이 정해졌거나 첫 기록보다 앞선 해면 null이다. */
internal fun undecidedRecord(subject: TemporalSubject, result: Result, year: Int): String? {
    fun values(values: List<Value>): String? = values.distinct().takeUnless { subject.aspect == TemporalAspect.IMAGE }?.joinToString(" / ") {
        when (it) {
            is Value.Text -> text(subject, it.raw)
            Value.Clear -> "비어 있음"
            Value.Unknown -> "미상"
            Value.NoRecord -> "기록 전"
        }
    }
    fun String.with(values: List<Value>) = values(values)?.let { "$this ($it)" } ?: this
    return when (result) {
        // 첫 기록보다 앞선 해에는 기록이 아무 말도 하지 않으므로 프로필 값이 그대로 기준 설정이다.
        is Result.Determined -> if (result.value == Value.Unknown) "${year}년 값은 미상으로 기록됨" else null
        is Result.OrderUnknown -> "${year}년 값은 순서가 정해지지 않아 확정되지 않음".with(result.alternatives.map { it.value })
        is Result.Conflict -> "${year}년 기록이 서로 다름".with(
            result.claims.values.flatten().map { it.value } + result.possibleValues.map { it.value })
        is Result.Unsupported -> when (result.reason) {
            Reason.CONTRADICTORY_ORDER -> "기록의 선후가 모순되어 ${year}년 값을 정할 수 없음"
            Reason.UNRESOLVED_CONTEXT, Reason.DIFFERENT_CALENDAR -> "기록의 달력을 작품의 연도와 견줄 수 없음"
        }
    }
}

private fun text(subject: TemporalSubject, raw: String): String =
    (if (subject.aspect == TemporalAspect.NAME) TemporalName.parse(raw)?.displayName ?: raw else raw).ifEmpty { "비어 있음" }
