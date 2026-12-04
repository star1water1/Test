package com.novelcharacter.app.ui.common

import android.content.Context
import android.view.ContextThemeWrapper
import com.google.android.material.chip.Chip
import com.novelcharacter.app.R

/**
 * **고르는(checkable) 칩은 이 함수로 만든다.**
 *
 * 앱 테마의 `chipStyle`은 Assist 칩(`Widget.App.Chip`)이다 — 누르면 동작하는 칩의 모양이라
 * 체크 표시가 없고, 고른 상태는 배경이 `secondaryContainer`로 한 단계 바뀌는 것뿐이다. 다크
 * 모드에서 그 차이는 `#2B3040` 대 표면색이라, 노트20 실기기(2026.12.04)에서 배색 창의
 * 어울림 칩(자동·보색·유사색…) 중 **무엇이 골라져 있는지 보이지 않았다.** XML의 칩은
 * `Widget.App.Chip.Filter`를 명시해 왔는데 코드로 만든 칩 스물몇 곳이 `Chip(context)`로
 * 기본 스타일을 받고 있었다.
 *
 * 필터 칩은 체크 아이콘을 함께 그리므로 **색에만 기대지 않고** 고른 것을 말한다.
 */
fun filterChip(context: Context): Chip =
    Chip(ContextThemeWrapper(context, R.style.ThemeOverlay_App_FilterChip))
