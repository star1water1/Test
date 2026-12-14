package com.novelcharacter.app.ui.timeline

import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.repository.TimelineEventWriter
import com.novelcharacter.app.util.cappedScrollView

/** 캐릭터에 기록된 출생·사망을 사건 화면에서 읽는 말로 적는다. */
internal object LifeInfoText {
    fun kind(context: Context, recorded: CharacterStateChange): String = context.getString(
        if (recorded.fieldKey == CharacterStateChange.KEY_BIRTH) R.string.life_info_birth else R.string.life_info_death
    )

    /** 기록의 연도 0은 '모름'이다. */
    fun date(context: Context, recorded: CharacterStateChange): String =
        date(context, recorded.year.takeIf { it != 0 }, recorded.month, recorded.day)

    fun date(context: Context, event: TimelineEvent): String = date(context, event.year, event.month, event.day)

    fun date(context: Context, date: com.novelcharacter.app.data.repository.LifeDate): String =
        date(context, date.year.takeIf { it != 0 }, date.month, date.day)

    private fun date(context: Context, year: Int?, month: Int?, day: Int?): String = listOfNotNull(
        year?.let { if (it < 0) "BC ${-it}년" else "${it}년" }, month?.let { "${it}월" }, day?.let { "${it}일" }
    ).joinToString(" ").ifEmpty { context.getString(R.string.life_info_date_unknown) }
}

/**
 * 사건 삭제 확인. 탄생·사망 사건이면 당사자의 출생·사망 정보도 지울지 인물마다 고르게 한다.
 * 처음에는 아무도 고르지 않은 상태다 — 사건만 지우는 것이 기본이다.
 */
internal object EventDeleteDialog {
    fun show(
        context: Context, event: TimelineEvent, message: String,
        lifeInfo: List<TimelineEventWriter.LifeInfo>, datedRecords: Int, onDelete: (Set<Long>) -> Unit
    ) {
        val notice = if (datedRecords == 0) message
            else "$message\n\n${context.getString(R.string.event_delete_dated_records, datedRecords)}"
        val builder = MaterialAlertDialogBuilder(context).setTitle(R.string.delete).setNegativeButton(R.string.cancel, null)
        if (lifeInfo.isEmpty()) {
            builder.setMessage(notice).setPositiveButton(R.string.delete) { _, _ -> onDelete(emptySet()) }.show()
            return
        }
        val density = context.resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).toInt()
        fun text(value: CharSequence, style: Int, top: Int) = TextView(context).apply {
            text = value
            setTextAppearance(style)
            setPadding(0, px(top), 0, 0)
        }
        val boxes = lifeInfo.map { info ->
            info.characterId to MaterialCheckBox(context).apply {
                text = "${info.characterName} · ${LifeInfoText.kind(context, info.recorded)} ${LifeInfoText.date(context, info.recorded)}"
            }
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(8), px(24), 0)
            addView(text(notice, R.style.TextAppearance_App_Body, 0))
            addView(text(context.getString(
                if (event.eventType == TimelineEvent.TYPE_BIRTH) R.string.event_delete_life_birth else R.string.event_delete_life_death
            ), R.style.TextAppearance_App_BodyStrong, 16))
            addView(text(context.getString(R.string.event_delete_life_hint), R.style.TextAppearance_App_Caption, 4))
            boxes.forEach { addView(it.second) }
        }
        builder.setView(cappedScrollView(context).apply { addView(content) })
            .setPositiveButton(R.string.delete) { _, _ ->
                onDelete(boxes.filter { it.second.isChecked }.mapTo(HashSet()) { it.first })
            }
            .show()
    }
}

/** 사건 저장 결과 — 캐릭터 정보를 바꾸지 않은 이유가 있으면 함께 알린다. */
internal object EventSaveNotice {
    fun of(context: Context, adding: Boolean, saved: TimelineEventWriter.Saved): String = listOfNotNull(
        context.getString(if (adding) R.string.result_event_added else R.string.result_event_updated),
        saved.keptDates.takeIf { it > 0 }?.let { context.getString(R.string.event_saved_kept_dates, it) },
        saved.leftInfo.takeIf { it > 0 }?.let { context.getString(R.string.event_saved_left_info, it) },
        saved.movedRecords.takeIf { it > 0 }?.let { context.getString(R.string.event_saved_moved_records, it) }
    ).joinToString("\n")
}
