package com.novelcharacter.app.ui.common

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.radiobutton.MaterialRadioButton
import com.novelcharacter.app.R
import com.novelcharacter.app.data.repository.BirthRuleOffer
import com.novelcharacter.app.data.repository.LifeDateChoice
import com.novelcharacter.app.data.repository.LifeDateQuestion
import com.novelcharacter.app.databinding.DialogLifeDateBinding
import com.novelcharacter.app.databinding.ItemLifeDateQuestionBinding
import com.novelcharacter.app.ui.timeline.LifeInfoText

/**
 * 인물의 출생·사망 날짜가 사건과 어긋날 때 고르는 창(설계 5.4.1). 처음에는 아무것도 고르지 않은 상태이고,
 * 모두 골라야 저장할 수 있다. 닫으면 아무것도 저장하지 않는다.
 */
internal object LifeDateDialog {
    fun show(context: Context, pending: LifeDatePrompt.Pending): AlertDialog {
        val texts = LifeDateText(context)
        val questions = pending.unresolved.questions
        val binding = DialogLifeDateBinding.inflate(LayoutInflater.from(context))
        var dialog: AlertDialog? = null
        fun refresh() { dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = pending.complete }

        val cards = questions.map { question ->
            card(binding.questionList, texts, question, pending.picks[question.key]) {
                pending.picks[question.key] = it
                refresh()
            }
        }
        binding.pickAll.visibility = if (questions.size > 1) View.VISIBLE else View.GONE
        listOf(
            binding.pickAllMove to LifeDateChoice.MOVE_EVENT,
            binding.pickAllRelease to LifeDateChoice.RELEASE,
            binding.pickAllKeep to LifeDateChoice.KEEP_DATE
        ).forEach { (button, choice) -> button.setOnClickListener { cards.forEach { it.pick(choice) } } }

        val offer = pending.unresolved.ruleOffer
        binding.ruleCheck.visibility = if (offer == null) View.GONE else View.VISIBLE
        if (offer != null) {
            fun showRule(checked: Boolean) {
                binding.questionGroup.visibility = if (checked) View.GONE else View.VISIBLE
            }
            binding.ruleCheck.text = texts.titled(texts.ruleTitle(), texts.ruleEffect(offer))
            binding.ruleCheck.isChecked = pending.keepBirthRule
            showRule(pending.keepBirthRule)
            binding.ruleCheck.setOnCheckedChangeListener { _, checked ->
                pending.keepBirthRule = checked
                showRule(checked)
                refresh()
            }
        }
        // 고를 것이 많은 창이라 낮은 화면에서도 위아래 여백을 좁혀 본문과 버튼이 함께 보이게 한다.
        val inset = context.resources.getDimensionPixelSize(R.dimen.form_conflict_side)
        return MaterialAlertDialogBuilder(context)
            .setBackgroundInsetTop(inset)
            .setBackgroundInsetBottom(inset)
            .setTitle(R.string.life_date_title)
            .setView(binding.root)
            .setPositiveButton(R.string.form_conflict_save) { _, _ -> pending.apply() }
            .setNegativeButton(R.string.cancel) { _, _ -> pending.cancel() }
            .setOnCancelListener { pending.cancel() }
            .show()
            .also { dialog = it; refresh() }
    }

    private class Card(private val buttons: Map<LifeDateChoice, MaterialRadioButton>) {
        fun pick(choice: LifeDateChoice) { buttons.getValue(choice).let { if (it.isEnabled) it.isChecked = true } }
    }

    private fun card(
        list: LinearLayout, texts: LifeDateText, question: LifeDateQuestion, picked: LifeDateChoice?, onPick: (LifeDateChoice) -> Unit
    ): Card {
        val row = ItemLifeDateQuestionBinding.inflate(LayoutInflater.from(list.context), list, true)
        row.lifeDatePeople.text = texts.people(question)
        row.lifeDateEvents.text = texts.events(question)
        val buttons = mapOf(
            LifeDateChoice.MOVE_EVENT to row.lifeDateMove,
            LifeDateChoice.RELEASE to row.lifeDateRelease,
            LifeDateChoice.KEEP_DATE to row.lifeDateKeep
        )
        buttons.forEach { (choice, button) ->
            button.text = texts.titled(texts.title(question, choice), texts.effect(question, choice))
        }
        row.lifeDateMove.isEnabled = question.moveBlocked == null
        picked?.let { buttons.getValue(it).isChecked = true }
        row.lifeDateChoices.setOnCheckedChangeListener { _, checked ->
            buttons.entries.firstOrNull { it.value.id == checked }?.let { onPick(it.key) }
        }
        return Card(buttons)
    }
}

/** 어긋난 날짜와 선택의 결과를 적는 말. 앱의 창과 PC 화면이 함께 쓴다. */
class LifeDateText(private val context: Context) {
    fun people(question: LifeDateQuestion): String = question.people.joinToString("\n") { person ->
        val kind = context.getString(if (question.birth) R.string.life_info_birth else R.string.life_info_death)
        val after = LifeInfoText.date(context, person.after)
        val before = person.before?.let { LifeInfoText.date(context, it) }
        if (before == null || before == after) context.getString(R.string.life_date_person, person.name, kind, after)
        else context.getString(R.string.life_date_person_changed, person.name, kind, before, after)
    }

    fun events(question: LifeDateQuestion): String = question.events.joinToString("\n") {
        context.getString(
            if (question.birth) R.string.life_date_event_birth else R.string.life_date_event_death,
            it.title, LifeInfoText.date(context, it.from)
        )
    }

    fun title(question: LifeDateQuestion, choice: LifeDateChoice): String = context.getString(
        when (choice) {
            LifeDateChoice.MOVE_EVENT -> R.string.life_date_move
            LifeDateChoice.RELEASE -> R.string.life_date_release
            LifeDateChoice.KEEP_DATE -> if (question.birth) R.string.life_date_keep_birth else R.string.life_date_keep_death
        }
    )

    fun effect(question: LifeDateQuestion, choice: LifeDateChoice): String = when (choice) {
        LifeDateChoice.MOVE_EVENT -> moveEffect(question)
        LifeDateChoice.RELEASE -> context.getString(R.string.life_date_release_effect, question.people.joinToString(", ") { it.name })
        LifeDateChoice.KEEP_DATE -> keepEffect(question)
    }

    private fun moveEffect(question: LifeDateQuestion): String = when (question.moveBlocked) {
        LifeDateQuestion.Blocked.DIFFERENT_DATES -> context.getString(R.string.life_date_move_different)
        LifeDateQuestion.Blocked.ORDER -> context.getString(R.string.life_date_move_order)
        null -> buildList {
            add(context.getString(R.string.life_date_move_effect,
                question.events.map { LifeInfoText.date(context, it.to) }.distinct().joinToString(", ")))
            if (question.followers.isNotEmpty()) {
                add(context.getString(R.string.life_date_move_followers, question.followers.joinToString(", ")))
            }
            if (question.records > 0) {
                add(context.getString(R.string.life_date_move_records, question.records, question.recordPeople.joinToString(", ")))
            }
        }.joinToString("\n")
    }

    private fun keepEffect(question: LifeDateQuestion): String = buildList {
        question.people.forEach { person ->
            val date = LifeInfoText.date(context, person.kept)
            add(person.keptAge?.let { context.getString(R.string.life_date_keep_effect_age, person.name, date, it) }
                ?: context.getString(R.string.life_date_keep_effect, person.name, date))
        }
        if (question.people.any { it.unlinks }) add(context.getString(R.string.life_date_keep_unlinks))
    }.joinToString("\n")

    fun ruleTitle(): String = context.getString(R.string.life_date_rule)

    fun ruleEffect(offer: BirthRuleOffer): String = buildList {
        add(context.getString(R.string.life_date_rule_cast, offer.cast))
        if (offer.others > 0) {
            add(if (offer.scope != null) context.getString(R.string.life_date_rule_others, offer.scope, offer.others)
            else context.getString(R.string.life_date_rule_others_global, offer.others))
        }
    }.joinToString("\n")

    /** 선택지 이름 아래에 결과를 작은 글씨로 붙인다. */
    fun titled(title: String, detail: String): CharSequence = SpannableStringBuilder(title).append("\n").apply {
        val start = length
        append(detail)
        setSpan(RelativeSizeSpan(0.875f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}
