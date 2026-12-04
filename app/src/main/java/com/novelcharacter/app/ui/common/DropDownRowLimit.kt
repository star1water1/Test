package com.novelcharacter.app.ui.common

import android.database.DataSetObserver
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.AutoCompleteTextView
import android.widget.Filterable
import android.widget.FrameLayout
import android.widget.ListAdapter
import androidx.core.view.doOnAttach
import com.google.android.material.textfield.TextInputLayout

/**
 * 자동완성 목록을 **줄 수 상한** 안에서 펼치는 어댑터 설정.
 *
 * **왜 있나 (노트20 실기기 2026.12.04).** 관계 창의 호칭 칸은 펼침 단추(▼)로 후보 전체를 연다.
 * 자동완성 목록은 기본이 *내용만큼* 높고, 칸 아래에 키보드가 있으면 위로 펼친다 — 후보가
 * 스무 개 남짓이라 목록이 **창 윗부분을 통째로 덮어** 상대 캐릭터·관계 유형·짝 칩은 물론
 * 지금 적는 칸의 이름표까지 가렸다. 높이를 줄 수로 묶으면 남은 후보는 목록 안에서 스크롤된다.
 *
 * 줄이 적을 때는 내용만큼(높이를 고정하면 빈 칸이 남는다), 넘칠 때만 [maxRows]줄 높이로 묶는다.
 * 한 줄 높이는 그 어댑터가 실제로 그리는 줄을 재서 얻는다(글꼴 크기·테마를 따라간다).
 */
fun <T> AutoCompleteTextView.setAdapterWithRowLimit(adapter: T, maxRows: Int = DEFAULT_DROPDOWN_ROWS)
    where T : ListAdapter, T : Filterable {
    setAdapter(adapter)
    doOnAttach { anchorToOutlinedBox() }
    var rowHeight = 0
    fun fit() {
        val count = adapter.count
        if (count <= maxRows) {
            dropDownHeight = ViewGroup.LayoutParams.WRAP_CONTENT
            return
        }
        if (rowHeight <= 0) rowHeight = measureRow(adapter)
        if (rowHeight <= 0) {
            dropDownHeight = ViewGroup.LayoutParams.WRAP_CONTENT
            return
        }
        // 펼침 목록의 높이는 **창 전체** 높이다 — 배경(둥근 판)의 안쪽 여백까지 더해야 줄이 덜 잘린다.
        val pad = Rect().also { dropDownBackground?.getPadding(it) }
        // 반 줄을 더 보여 *아래에 더 있다*는 것을 말한다(스크롤 막대만으로는 늦게 보인다).
        dropDownHeight = rowHeight * maxRows + rowHeight / 2 + pad.top + pad.bottom
    }
    // 필터가 결과를 싣는 순간(목록을 펼치기 직전) 높이를 맞춘다 — `ArrayAdapter`의 필터는
    // 결과를 실으며 이 관측자를 부르고, 그 뒤에 자동완성 칸이 목록을 연다.
    adapter.registerDataSetObserver(object : DataSetObserver() {
        override fun onChanged() = fit()
        override fun onInvalidated() = fit()
    })
    fit()
}

/**
 * 어댑터가 실제로 그리는 한 줄의 높이.
 *
 * 줄 레이아웃은 높이를 **LayoutParams로 못 박는** 경우가 많다(`simple_dropdown_item_1line`은
 * `?android:attr/dropdownListPreferredItemHeight`). `measure`는 LayoutParams를 읽지 않으므로
 * 높이 제약 없이 재면 글자 높이만 나온다 — 에뮬레이터에서 4줄 반으로 잡은 목록이 한 줄 남짓만
 * 보였다(2026.12.04). 목록(ListView)이 줄을 잴 때처럼 고정 높이면 그 높이로 잰다.
 */
private fun AutoCompleteTextView.measureRow(adapter: ListAdapter): Int {
    if (adapter.count == 0) return 0
    val parent = FrameLayout(context)
    val row = adapter.getView(0, null, parent)
    val lp = row.layoutParams
    val widthSpec = View.MeasureSpec.makeMeasureSpec(
        (if (dropDownWidth > 0) dropDownWidth else width).coerceAtLeast(1), View.MeasureSpec.AT_MOST
    )
    val heightSpec = if (lp != null && lp.height > 0) {
        View.MeasureSpec.makeMeasureSpec(lp.height, View.MeasureSpec.EXACTLY)
    } else {
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
    }
    row.measure(widthSpec, heightSpec)
    return row.measuredHeight
}

/**
 * 목록을 칸을 감싼 [TextInputLayout] 전체에 붙인다.
 *
 * 기본 기준점은 안쪽 글 칸이라, 아래 자리가 모자라 **위로** 펼치면 테두리에 걸친 칸 이름표
 * (예: 'Alice이(가) 부르는 호칭')를 목록이 덮었다(에뮬레이터 2026.12.04). 상자 전체에 붙이면
 * 위로 펼쳐도 이름표 위에서 멈추고, 아래로 펼치면 상자 바로 밑에서 시작한다.
 */
private fun AutoCompleteTextView.anchorToOutlinedBox() {
    var p = parent
    repeat(3) {
        if (p is TextInputLayout) {
            val box = p as TextInputLayout
            if (box.id == View.NO_ID) box.id = View.generateViewId()
            dropDownAnchor = box.id
            return
        }
        p = p?.parent
    }
}

/** 대화 창 안의 자동완성 기본 상한 — 창의 제목·주 입력이 가려지지 않는 높이. */
const val DEFAULT_DROPDOWN_ROWS = 4
