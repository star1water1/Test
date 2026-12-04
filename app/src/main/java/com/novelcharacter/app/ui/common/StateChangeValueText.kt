package com.novelcharacter.app.ui.common

import android.content.Context
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.util.StateChangeDisplay

/** 상태변화 값의 화면 글자 — 목록 행과 수정·삭제 창이 같은 한 자리에서 짓는다. */
fun StateChangeDisplay.shownValue(context: Context, change: CharacterStateChange): String =
    value(
        change,
        alive = context.getString(R.string.alive),
        dead = context.getString(R.string.dead),
        unknown = context.getString(R.string.unknown),
        date = { month, day ->
            if (day != null) context.getString(R.string.state_change_month_day, month, day)
            else context.getString(R.string.state_change_month_only, month)
        },
        undatedNoDate = context.getString(R.string.state_change_date_unknown)
    )

/** 상태변화 목록의 연도 칸 글자 — 목록 행이 쓴다. */
fun StateChangeDisplay.shownYear(context: Context, change: CharacterStateChange): String =
    yearLabel(
        change,
        baseline = context.getString(R.string.state_change_year_baseline),
        undated = context.getString(R.string.state_change_year_unknown)
    )
