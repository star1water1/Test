package com.novelcharacter.app.ui.common

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ScrollView
import androidx.core.widget.NestedScrollView
import com.novelcharacter.app.util.DialogScrollCap

/**
 * 레이아웃 XML의 루트로 쓰는 **높이 상한 스크롤**(규약 R-31의 XML 축, 백로그 B-98).
 *
 * **왜 클래스인가:** 코드에서 쓰는 `cappedScrollView(context)`는 익명 객체였는데,
 * **XML은 익명 객체를 세울 수 없다.** 그래서 `setView(binding.root)` 꼴로 XML을 본문으로
 * 쓰는 다이얼로그 열둘은 상한 없이 남아 있었다 — 하필 가장 긴 폼들이 거기 있다
 * (필드 편집·연표 편집·작품 편집). 증상은 코드 쪽과 같다: **긴 내용이 잘리고 끝까지
 * 스크롤되지 않는다.**
 *
 * **규약이 갈리지 않게 하는 법:** 측정 규칙은 [DialogScrollCap] 한 벌이고 이 클래스는
 * 껍데기다. `cappedScrollView(context)`도 이 클래스를 돌려주므로 **구현은 하나다.**
 */
class CappedScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ScrollView(context, attrs, defStyleAttr) {

    /** 코드 경로가 다른 몫을 줄 수 있게 열어 둔다. XML은 기본값을 쓴다. */
    var capFraction: Float = DialogScrollCap.DEFAULT_FRACTION

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, cappedHeightSpec(context, heightMeasureSpec, capFraction))
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        releaseTextFocusOnOutsideTouch(this, ev)
        return super.onInterceptTouchEvent(ev)
    }
}

/**
 * [CappedScrollView]의 중첩 스크롤판 — 안에 `RecyclerView`가 있는 본문용(연표 편집).
 *
 * **왜 둘인가:** `ScrollView`와 `NestedScrollView`는 상속 계열이 달라 한 클래스가 둘 다
 * 될 수 없다. 대신 **규칙을 공유한다** — 둘 다 [cappedHeightSpec]만 부르므로 상한 규약은
 * 여전히 한 벌이다. `NestedScrollView`를 평범한 `ScrollView`로 바꾸면 안쪽 목록의
 * 중첩 스크롤이 깨지므로, 계열을 유지한 채 상한만 얹는다.
 */
class CappedNestedScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : NestedScrollView(context, attrs, defStyleAttr) {

    var capFraction: Float = DialogScrollCap.DEFAULT_FRACTION

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, cappedHeightSpec(context, heightMeasureSpec, capFraction))
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        releaseTextFocusOnOutsideTouch(this, ev)
        return super.onInterceptTouchEvent(ev)
    }
}

/**
 * **글자 칸 밖을 누르면 그 칸이 쥔 포커스를 놓는다** — 상한 스크롤 두 판이 함께 쓴다.
 *
 * **왜 (노트20 실기기 2026.12.04).** 필드 추가 창에서 필드 키를 적은 뒤 아래로 내려 색상의
 * 담는 방식을 '이름 붙은 칸'으로 바꾸거나 [빠른 채우기]를 누르면, 창이 **맨 위 필드 키 칸으로
 * 튀어 올라갔다** — 보던 자리를 잃고 다시 내려가야 했다. 입력을 끝낸 글자 칸이 포커스를 계속
 * 쥐고 있어서, 내용 높이가 바뀌는 순간(칸 목록이 나타남) 스크롤이 그 칸을 화면에 들이려
 * 끌려간 것이다. 같은 값만 다시 고르는 스피너는 높이가 그대로라 튀지 않았다(에뮬레이터 대조).
 * 이 스크롤은 긴 대화 창 여든 곳이 쓰므로 **한 자리에서** 막는다.
 *
 * 놓은 포커스는 **본문 묶음**이 받는다 — 그냥 `clearFocus()`하면 안드로이드가 창의 첫 글자
 * 칸(대개 맨 위 이름 칸)에 포커스를 다시 주어 똑같이 튄다. 본문은 화면보다 길어 그것이
 * 포커스를 받아도 스크롤이 움직이지 않는다. 다른 글자 칸을 누른 것이면 키보드는 그대로 두고
 * (그 칸이 이어 받는다), 아니면 키보드도 내린다 — 펼침 목록이 키보드에 가리지 않게.
 */
private fun releaseTextFocusOnOutsideTouch(scroll: ViewGroup, ev: MotionEvent) {
    if (ev.actionMasked != MotionEvent.ACTION_DOWN) return
    val focused = scroll.findFocus() as? EditText ?: return
    if (isInside(focused, ev.rawX, ev.rawY)) return
    val content = scroll.getChildAt(0) as? ViewGroup ?: return
    content.isFocusableInTouchMode = true
    content.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    content.requestFocus()
    if (findEditTextAt(content, ev.rawX, ev.rawY) == null) {
        (scroll.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(scroll.windowToken, 0)
    }
}

private fun isInside(view: View, rawX: Float, rawY: Float): Boolean {
    if (!view.isShown) return false
    val loc = IntArray(2)
    view.getLocationOnScreen(loc)
    return Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height).contains(rawX.toInt(), rawY.toInt())
}

private fun findEditTextAt(group: ViewGroup, rawX: Float, rawY: Float): EditText? {
    for (i in group.childCount - 1 downTo 0) {
        val child = group.getChildAt(i)
        if (!isInside(child, rawX, rawY)) continue
        if (child is EditText) return child
        if (child is ViewGroup) findEditTextAt(child, rawX, rawY)?.let { return it }
    }
    return null
}

/**
 * 부모가 준 높이 스펙을 상한이 걸린 `AT_MOST` 스펙으로 바꾼다.
 *
 * `AT_MOST`로 측정하면 두 가지가 한 번에 된다 — **짧으면 내용만큼만** 차지해 작은 창이
 * 유지되고, 길면 상한에서 멈춘 뒤 **안에서 스크롤**된다.
 */
private fun cappedHeightSpec(context: Context, heightMeasureSpec: Int, fraction: Float): Int {
    val capPx = DialogScrollCap.capPx(context.resources.displayMetrics.heightPixels, fraction)
    val bounded = MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED
    val limit = DialogScrollCap.limitPx(capPx, bounded, MeasureSpec.getSize(heightMeasureSpec))
    return MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST)
}
