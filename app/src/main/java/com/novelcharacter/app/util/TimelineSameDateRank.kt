package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.TimelineEvent

/**
 * 엑셀 '사건 연표' 시트의 **'같은 날짜 내 차례' 칸**(옛 머리글 '정렬순서')이 실어 나르는 값 — 같은 날짜 안의 차례 (순수 로직).
 *
 * ## 왜 있는가 (사용자 보고 2026.12.01 — "엑셀에서 연표 정렬 순서가 꼬인다")
 *
 * `displayOrder`는 DAO 술어 `ORDER BY year, month, day, displayOrder`의 **같은 날짜 안
 * 타이브레이크**일 뿐이다([TimelineDisplayOrder] KDoc). 그런데 종전 내보내기는 그 저장값을
 * 그대로 적었고, 저장값에는 **옛 가져오기가 남긴 시트 전체의 행 번호**(새 행의 기본값이 행
 * 번호였다)가 섞여 있었다. 실측(사용자 파일 2026.11.30, 139행): 행은 연도순(-20000 → 1500)으로
 * 바르게 나갔는데 이 칸은 3, 4, … 69, 71, 72, 70, 74, **138**, 75 … 103, **136**, 104 … 처럼
 * 연도와 어긋난 숫자를 들었다. 머리가 '정렬순서'이니 사람도 AI도 이 칸으로 시트를 정렬하고,
 * 그러면 연표가 실제로 꼬인다 — 앱 안에서는 그 숫자가 같은 날짜 안에서만 쓰여 멀쩡해 보인다.
 *
 * 그래서 이 칸은 이제 **같은 날짜(연·월·일) 안에서 몇 번째인가**(1부터)만 싣는다. 대부분의
 * 사건은 1이고, 같은 날짜에 사건이 여럿일 때만 2, 3…이 선다 — 시트 전체의 차례로 읽힐 여지가
 * 없다. 시트의 행 순서 자체는 DAO 술어 그대로(연도순, 음수=기원전이 앞)다.
 *
 * ## 왜 저장값을 이 숫자로 바꿔 쓰지 않는가
 *
 * 가져오기의 '변경' 판정은 `merged != existing`이다. 파일의 차례를 그대로 저장값에 쓰면
 * 아무것도 안 고친 왕복에서도 저장값(예: 57)과 차례(1)가 달라 **사건 전부가 '수정'으로 잡힌다**.
 * [resolve]는 파일 값이 *지금 저장된 순서와 같은 뜻*이면 저장값을 그대로 둔다.
 *
 * ## 숫자의 뜻은 머리글이 정한다 ([Format], 코덱스 검토 2026.12.04)
 *
 * 옛 내보내기는 이 칸을 '정렬순서'로, 저장값을 그대로 적었다. 12.01부터는 같은 머리글에 차례를 적었다.
 * 같은 숫자가 두 뜻을 가지니 **값만 보고는 가릴 수 없다** — 저장값 0·1인 A·B에서 B 행만 남긴 파일이
 * B에 1을 적었다면, 새 파일에서는 "B를 첫째로", 옛 파일에서는 "안 고침"이다. 그래서 내보내기는 이제
 * 머리글을 '같은 날짜 내 차례'로 쓰고, 그 머리글의 숫자는 **언제나 차례**로 읽는다([Format.RANK]).
 * 옛 머리글은 종전대로 값으로 가린다([Format.LEGACY]) — 12.01~12.04 파일은 거기서 여전히 애매하며,
 * 차례로 내보낸 파일임을 아는 사용자는 머리글을 새 이름으로 바꿔 가져오면 된다(안내 시트).
 */
object TimelineSameDateRank {

    /** 파일의 차례 칸이 무슨 숫자인가 — 머리글로 정한다(값으로 추측하지 않는다). */
    enum class Format {
        /** '같은 날짜 내 차례' 머리글 — 숫자는 같은 날짜 안 차례뿐이다. */
        RANK,
        /** 옛 머리글 '정렬순서' — 옛 저장값일 수도, 12.01~12.04 파일의 차례일 수도 있다. */
        LEGACY
    }

    /**
     * 시간순 목록(DAO 술어 그대로의 차례) → 사건 id별 같은 날짜 안 차례(**1부터**).
     *
     * 정렬을 다시 하지 않는다 — 넘어온 차례가 곧 앱이 보여 주는 차례이고, 정렬 규칙을 여기서
     * 다시 적으면 DAO 술어와 두 벌이 된다([TimelineDisplayOrder.arrange]와 같은 근거).
     */
    fun of(chronological: List<TimelineEvent>): Map<Long, Int> {
        val result = HashMap<Long, Int>(chronological.size * 2)
        var previous: TimelineDisplayOrder.DateKey? = null
        var rank = 0
        for (event in chronological) {
            val key = TimelineDisplayOrder.dateKeyOf(event)
            rank = if (key == previous) rank + 1 else 1
            previous = key
            result[event.id] = rank
        }
        return result
    }

    /**
     * 가져오기에서 기존 사건의 '정렬순서' 칸을 저장할 `displayOrder`로 옮긴다.
     *
     * @param existingDisplayOrder 지금 저장된 값
     * @param existingRank 가져오기 **전** DB 기준의 같은 날짜 안 차례([of]) — 이 시트가 방금
     *   만든 사건이면 null
     * @param fileValue 파일의 칸(빈칸·열 없음이면 null)
     * @param dateChanged 이 행이 사건의 연·월·일을 바꿨는가 — 바뀌었으면 옛 날짜의 차례는
     *   새 날짜에서 뜻이 없다
     */
    /**
     * 파일의 한 행이 기존 사건에 대해 요청하는 것 — 그 행이 둔 날짜와 '정렬순서' 칸.
     * 코드로 기존 사건에 맞춰진 행만 싣는다(가져오기와 미리보기가 같은 판정으로 모은다).
     */
    data class Request(val eventId: Long, val date: TimelineDisplayOrder.DateKey, val fileValue: Int?)

    /**
     * 차례를 바꾸라는 요청이 든 **날짜 묶음 전체**를 다시 매긴다 (PR #469 리뷰).
     *
     * [resolve]는 한 행만 본다. 같은 날짜의 A·B·C가 옛 저장값 57·70·80을 들고 1·2·3으로 나간 뒤
     * 엑셀에서 B·C만 맞바꿔(1·3·2) 들이면, 바뀐 B·C에는 3·2가 적히고 안 바뀐 A는 57로 남아
     * **두 번호 체계가 섞인다** — DAO는 C·B·A로 읽어 손대지 않은 A까지 맨 뒤로 간다.
     * 그래서 요청이 하나라도 든 묶음은 구성원 전부에 1부터 새 번호를 준다.
     *
     * 묶음의 차례는 **빼서 끼워 넣기**다(코덱스 검토 2026.12.04): 일부만 적힌 묶음은 옮긴 사건을
     * 요청한 자리에 먼저 놓고, 나머지는 지금 순서대로 빈자리를 채운다. 앞 판은 옮긴 사건의 숫자와
     * 나머지의 지금 차례를 한 줄로 견주고 같으면 옮긴 사건을 앞에 두었다 — 앞으로 옮길 때는 맞지만,
     * A·B·C에서 B를 3으로 옮기면 B를 뺀 뒤 한 칸 당겨졌어야 할 C(지금 3)보다 B가 앞에 서서 순서가
     * 그대로였다.
     *
     * **새 형식([Format.RANK])은 전원이 적힌 파일도 같은 끼워 넣기를 쓴다** (코덱스 검토 2026.12.04).
     * 숫자의 뜻이 차례 하나뿐이라, 지금 차례와 다른 숫자가 적힌 행만 옮긴 사건이고 나머지는 파일에
     * 적혀 있어도 빈자리를 채우는 쪽이다 — 그래서 같은 수정은 파일에 다른 행이 함께 있든 없든 결과가
     * 같다. 앞 판은 전원 파일을 숫자의 크고 작음과 방향으로 세워, A를 3째·D를 2째로 옮긴 같은 수정이
     * 부분 파일에서는 B·D·A·C, 전원 파일(3·2·3·2)에서는 D·B·C·A로 갈렸다.
     *
     * 옛 형식의 전원 파일은 저장값(57·70 …)이 실려 숫자를 자리로 못 쓰므로 크고 작음으로 세우되,
     * 같은 숫자는 **방향**으로 가른다 — 앞으로 옮긴 사건, 그대로인 사건, 뒤로 옮긴 사건 순.
     * 이 갈래는 여럿을 함께 옮기면 끼워 넣기와 다를 수 있다(숫자의 뜻을 모르는 파일의 한계).
     *
     * @param chronological 가져오기 **전** DB의 시간순 목록(DAO 술어 그대로)
     * @return 다시 매긴 사건 id → 새 `displayOrder`. 요청이 든 묶음의 구성원만 담긴다 —
     *   파일에 없는 같은 날짜 사건도 담기므로 부르는 쪽이 그 행까지 적어야 번호가 섞이지 않는다.
     */
    fun planGroups(
        chronological: List<TimelineEvent>,
        requests: List<Request>,
        format: Format = Format.LEGACY
    ): Map<Long, Int> {
        if (requests.isEmpty()) return emptyMap()
        val ranks = of(chronological)
        val requestById = requests.associateBy { it.eventId }
        // 지금과 같은 뜻의 숫자인가 — 새 형식은 차례 하나만, 옛 형식은 저장값도 "그대로"로 받는다.
        fun sameAsNow(event: TimelineEvent, value: Int?): Boolean =
            value == ranks[event.id] || (format == Format.LEGACY && value == event.displayOrder)
        fun isReorder(event: TimelineEvent): Boolean {
            val request = requestById[event.id] ?: return false
            val value = request.fileValue ?: return false
            if (format == Format.LEGACY && value == event.displayOrder) return false   // 옛 파일의 저장값 그대로
            val sameDate = request.date == TimelineDisplayOrder.dateKeyOf(event)
            return !sameDate || value != ranks[event.id]
        }
        val effectiveDate = { event: TimelineEvent ->
            requestById[event.id]?.date ?: TimelineDisplayOrder.dateKeyOf(event)
        }
        val result = HashMap<Long, Int>()
        for ((date, members) in chronological.groupBy(effectiveDate)) {
            // **묶음 전원이 파일에 있으면 숫자의 뜻을 가리지 않고 차례만 본다** (코덱스 검토 2026.12.04).
            // 옛 저장값(0, 1)과 새 차례(1, 2)는 숫자가 겹친다 — 저장값 0·1인 A·B를 2·1로 바꾸면 B의 1이
            // "저장값 그대로"로 읽혀 요청에서 빠지고, 남은 A(2)만 보고 원래 순서가 남았다. 숫자가 어느 체계든
            // 파일 안에서의 **크고 작음**은 원하는 차례이므로, 전원이 적혀 있으면 그 차례를 지금 차례와 견준다.
            // 같으면 손대지 않는다(안 고친 왕복은 어느 체계든 지금 차례와 같다). 일부만 적힌 묶음은 빈 자리의
            // 사건을 어디에 끼울지 숫자의 뜻이 필요하므로 아래 행 단위 판정을 그대로 쓴다.
            // 이 갈래는 **옛 형식만** 탄다 — 새 형식은 전원 파일도 아래 끼워 넣기를 쓴다(위 KDoc).
            val listed = format == Format.LEGACY && members.all { requestById[it.id]?.fileValue != null }
            if (listed) {
                // 방향은 **그 숫자의 체계 안에서** 잰다(PR #476 리뷰). 옛 머리글 파일은 저장값(57·70·80)을 실을 수
                // 있어, C를 80→70으로 올린 것을 차례(3)와 견주면 "뒤로"로 읽힌다. 그대로인 구성원이 어느 체계와
                // 맞는지로 묶음의 체계를 정하고, 가릴 근거가 없으면 종전대로 옮긴 사건을 앞에 둔다.
                val fileOf = { e: TimelineEvent -> requestById.getValue(e.id).fileValue!! }
                val storedVotes = members.count { fileOf(it) == it.displayOrder && fileOf(it) != ranks[it.id] }
                val rankVotes = members.count { fileOf(it) == ranks[it.id] && fileOf(it) != it.displayOrder }
                val current: ((TimelineEvent) -> Int)? = when {
                    format == Format.RANK || rankVotes > storedVotes -> { e -> ranks[e.id] ?: Int.MAX_VALUE }
                    storedVotes > rankVotes -> { e -> e.displayOrder }
                    else -> null
                }
                val wanted = members.sortedWith(
                    compareBy<TimelineEvent>(
                        { requestById.getValue(it.id).fileValue!! },
                        // 같은 숫자면 **옮긴 방향**이 가른다 — 앞으로 옮긴 사건은 그 자리에 있던 사건 앞에, 뒤로 옮긴
                        // 사건은 뒤에 선다(B를 2→3: A1·B3·C3이면 A·C·B). 어느 체계로도 지금과 같은 숫자는 안 바꾼 것이다.
                        {
                            val v = requestById.getValue(it.id).fileValue!!
                            when {
                                sameAsNow(it, v) -> 1
                                current == null || v < current(it) -> 0
                                else -> 2
                            }
                        },
                        { ranks[it.id] ?: Int.MAX_VALUE },
                        { it.id }
                    )
                )
                val moved = members.any { TimelineDisplayOrder.dateKeyOf(it) != date }
                // 손대지 않고 넘기려면 **차례가 같고, 행 하나하나도 그대로여야** 한다. 넘긴 묶음은 부르는 쪽이
                // 행마다 [resolve]로 적으므로, 차례만 같고 숫자를 고친 행(57·70이 1·3으로 나가 B만 3으로 고침)이
                // 있으면 A는 57, B는 3으로 남아 **두 체계가 섞여 B·A로 뒤집힌다**(PR #474 리뷰). 그때는 묶음 전체에 새 번호를 준다.
                val unchanged = members.all { sameAsNow(it, requestById.getValue(it.id).fileValue) }
                if (!moved && unchanged && wanted.map { it.id } == members.map { it.id }) continue
                wanted.forEachIndexed { index, event -> result[event.id] = index + 1 }
                continue
            }
            if (members.none(::isReorder)) continue
            val byNow = compareBy<TimelineEvent>({ ranks[it.id] ?: Int.MAX_VALUE }, { it.id })
            val movers = members.filter(::isReorder)
                .sortedWith(compareBy<TimelineEvent> { requestById.getValue(it.id).fileValue!! }.then(byNow))
            val slots = placeMovers(movers.map { requestById.getValue(it.id).fileValue!! }, members.size)
            val order = arrayOfNulls<TimelineEvent>(members.size)
            movers.forEachIndexed { i, event -> order[slots[i]] = event }
            val rest = members.filterNot(::isReorder).sortedWith(byNow).iterator()
            for (i in order.indices) if (order[i] == null) order[i] = rest.next()
            order.forEachIndexed { index, event -> result[event!!.id] = index + 1 }
        }
        return result
    }

    /**
     * 빼서 끼워 넣기의 자리 고르기 — 옮긴 사건들이 요청한 숫자(작은 것부터, 같으면 지금 앞이던 것부터)
     * → 0부터 센 자리. 나머지 사건은 부르는 쪽이 지금 순서대로 남은 자리에 채운다.
     *
     * - 범위 밖 숫자는 가둔다: 1보다 작으면 맨 앞, 묶음 크기보다 크면 맨 끝.
     * - 같은 자리를 여럿이 요청하면 넘어온 순서대로 그 자리와 다음 자리를 잡는다.
     * - 뒤로 밀려 끝을 넘으면 끝에서부터 당긴다 — 그래서 **옮긴 사건끼리는 언제나 요청한 숫자 순**이다
     *   (4째와 9째를 요청한 4명 묶음에서 9째가 4째보다 앞에 서지 않는다).
     */
    internal fun placeMovers(requested: List<Int>, size: Int): IntArray {
        val slots = IntArray(requested.size)
        for (i in requested.indices) {
            val want = requested[i].coerceIn(1, size) - 1
            slots[i] = if (i == 0) want else maxOf(want, slots[i - 1] + 1)
        }
        for (i in requested.indices.reversed()) {
            val limit = if (i == requested.lastIndex) size - 1 else slots[i + 1] - 1
            slots[i] = minOf(slots[i], limit)
        }
        return slots
    }

    fun resolve(
        existingDisplayOrder: Int,
        existingRank: Int?,
        fileValue: Int?,
        dateChanged: Boolean,
        format: Format = Format.LEGACY
    ): Int = when {
        fileValue == null -> existingDisplayOrder
        // 옛 내보내기는 저장값을 그대로 적었다 — 그 파일은 안 고쳤으면 같은 숫자를 든다.
        // 새 형식에서는 이 비교를 하지 않는다 — 저장값과 우연히 같은 차례도 차례다.
        format == Format.LEGACY && fileValue == existingDisplayOrder -> existingDisplayOrder
        // 새 내보내기의 차례 — 안 고쳤으면 지금 차례와 같다.
        !dateChanged && existingRank != null && fileValue == existingRank -> existingDisplayOrder
        else -> fileValue
    }
}
