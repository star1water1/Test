package com.novelcharacter.app.ui.common

import android.content.Context
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.util.StateChangeDisplay

/** 상태변화 값의 화면 글자 — 목록 행과 수정·삭제 창이 같은 한 자리에서 짓는다. */
fun StateChangeDisplay.shownValue(context: Context, change: CharacterStateChange): String =
    value(
        change.fieldKey,
        change.newValue,
        alive = context.getString(R.string.alive),
        dead = context.getString(R.string.dead),
        unknown = context.getString(R.string.unknown)
    )
