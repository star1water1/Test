package com.novelcharacter.app.ui.fieldlibrary

import android.content.Context
import com.novelcharacter.app.R
import com.novelcharacter.app.data.repository.FieldValueLibraryRepository.PropagationReport
import com.novelcharacter.app.data.repository.FieldValuePlace

/**
 * 값이 바뀌는 자리와 건수 — 이름변경·병합·삭제·AI 정리가 모두 이것으로 말한다. 0건인 자리는 적지 않는다.
 *
 * `when`이 자리를 빠짐없이 요구하므로, 저장소가 늘면 여기가 컴파일되지 않아 안내에서 빠질 수 없다.
 *
 * @return 바뀌는 값이 하나도 없으면 빈 문자열.
 */
fun Context.placeCounts(counts: Map<FieldValuePlace, Int>): String = FieldValuePlace.entries.mapNotNull { place ->
    val count = counts[place]?.takeIf { it > 0 } ?: return@mapNotNull null
    getString(
        when (place) {
            FieldValuePlace.CHARACTER -> R.string.field_library_place_character
            FieldValuePlace.EVENT -> R.string.field_library_place_event
            FieldValuePlace.NOVEL -> R.string.field_library_place_novel
            FieldValuePlace.HISTORY -> R.string.field_library_place_history
            FieldValuePlace.RECORD -> R.string.field_library_place_record
        }, count
    )
}.joinToString(" · ")

fun Context.propagationMessage(counts: Map<FieldValuePlace, Int>): String =
    placeCounts(counts).let {
        if (it.isEmpty()) getString(R.string.field_library_propagation_none)
        else getString(R.string.field_library_propagation_message, it)
    }

private const val MAX_PROFILES = 5

/** '데이터에서도 삭제' 선택지 — 어디서 몇 건이 지워지고 무엇이 백업되는가(R-4). */
fun Context.deleteWithDataMessage(preview: PropagationReport): String = buildString {
    val counts = placeCounts(preview.counts)
    if (counts.isEmpty()) {
        append(getString(R.string.field_library_delete_with_data_none))
    } else {
        append(getString(R.string.field_library_delete_with_data, counts))
        if (preview.counts.any { (place, count) -> place.ofCharacter && count > 0 }) {
            append(getString(R.string.field_library_delete_backup))
        }
    }
    // 휴지통 스냅샷은 캐릭터 축만 든다 — 사건·작품 값은 되살릴 자리가 없으므로 실제로 걸릴 때만 덧붙인다.
    if (preview.count(FieldValuePlace.EVENT) + preview.count(FieldValuePlace.NOVEL) > 0) {
        append(getString(R.string.field_library_delete_no_backup))
    }
    append(unattributedHistoryLine(preview))
}

/**
 * 시점 기록까지 지워질 때 한 번 더 묻는 말 — 값이 비지 않고 **다른 값이 되는** 프로필을 이름으로 보인다.
 *
 * @return 지워지는 시점 기록이 없으면 null. 그때는 더 물을 것이 없다.
 */
fun Context.deleteRecordsMessage(preview: PropagationReport): String? {
    val records = preview.count(FieldValuePlace.RECORD).takeIf { it > 0 } ?: return null
    val profiles = preview.recalculatedProfiles
    return buildString {
        append(getString(R.string.field_library_delete_records, records))
        if (profiles.isEmpty()) return@buildString
        append("\n\n").append(getString(R.string.field_library_delete_recalculated, profiles.size))
        for (profile in profiles.take(MAX_PROFILES)) {
            append("\n").append(getString(R.string.field_library_delete_recalculated_item,
                profile.characterName, profile.before, profile.after))
        }
        if (profiles.size > MAX_PROFILES) {
            append("\n").append(getString(R.string.field_library_delete_recalculated_more, profiles.size - MAX_PROFILES))
        }
    }
}

/**
 * **가리지 못해 손대지 않은 상태변화 이력**의 고지 — 값 전파를 말하는 모든 자리의 단일 소스 (R-33).
 *
 * 값 이름변경·병합·삭제는 미분류 캐릭터(`novelId IS NULL`)의 값까지 고쳐 쓰지만, 그 캐릭터의
 * **이력 중 소속 세계관을 가릴 수 없는 몫**은 손대지 않는다(`UnassignedHistoryScope`).
 * 유실이 아니라 *옛 표기로 남는 것*이고, 말하지 않으면 사용자는 자기 연표 일부가 값과 어긋난
 * 것을 영영 모른다(개발 의도 2번 — 조용히 버리지 않는다).
 *
 * **자리가 다섯이라 함수로 모은다**(이름변경 확인 · 병합 확인 · 삭제 확인 · AI 정리 드라이런 ·
 * 실행 결과 알림). 문구를 자리마다 적으면 한 곳만 고쳐져 같은 수가 다른 말을 한다(R-51).
 */
fun Context.unattributedHistoryNotice(report: PropagationReport): String =
    if (report.unattributedHistoryCharacters > 0)
        getString(R.string.field_library_propagation_unattributed, report.unattributedHistoryCharacters)
    else ""

/**
 * 확인 다이얼로그 본문에 덧붙이는 꼴 — 앞 문장과 붙지 않게 줄을 바꾼다.
 *
 * 0건이면 **빈 문자열**이라 정상 조작에는 아무것도 붙지 않는다(원칙 04 — 잔소리를 달지 않는다).
 */
fun Context.unattributedHistoryLine(report: PropagationReport): String =
    unattributedHistoryNotice(report).let { if (it.isEmpty()) "" else "\n$it" }
