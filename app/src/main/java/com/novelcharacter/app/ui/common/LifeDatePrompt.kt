package com.novelcharacter.app.ui.common

import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.novelcharacter.app.data.repository.LifeDateAnswers
import com.novelcharacter.app.data.repository.LifeDateChoice
import com.novelcharacter.app.data.repository.LifeDateUnresolved
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 어긋난 날짜를 어떻게 할지 고르지 않고 닫았다. 아무것도 저장되지 않았고, 실패가 아니라 사용자의 취소다. */
class LifeDateCancelled : Exception()

/**
 * 출생·사망 날짜가 사건과 어긋나는 저장을 **답을 받아 다시** 하는 자리. ViewModel이 든다.
 *
 * 쓰기가 [LifeDateUnresolved]로 되돌려지면 질문을 [pending]에 올려 두고 기다렸다가, 고른 답을 들고 같은
 * 쓰기를 처음부터 다시 한다. 질문과 고르던 답이 여기 있으므로 화면이 다시 만들어져도 창이 그대로 다시 뜬다.
 */
class LifeDatePrompt {
    class Pending internal constructor(val unresolved: LifeDateUnresolved, given: LifeDateAnswers) {
        val picks: MutableMap<String, LifeDateChoice> = unresolved.questions.mapNotNull { question ->
            given.choices[question.key]
                ?.takeUnless { it == LifeDateChoice.MOVE_EVENT && question.moveBlocked != null }
                ?.let { question.key to it }
        }.toMap(HashMap())
        var keepBirthRule: Boolean = given.keepBirthRule
        internal val reply = CompletableDeferred<LifeDateAnswers?>()

        /** 규칙을 바꾸면 표준연도가 출생연도를 옮기지 않는다 — 인물마다 고를 것이 남지 않는다. */
        val complete: Boolean
            get() = (keepBirthRule && unresolved.ruleOffer != null) || unresolved.questions.all { it.key in picks }

        fun apply() { reply.complete(LifeDateAnswers(picks.toMap(), keepBirthRule)) }
        fun cancel() { reply.complete(null) }
    }

    private val state = MutableLiveData<Pending?>()
    val pending: LiveData<Pending?> = state
    private val asking = Mutex()

    suspend fun <T> resolving(write: suspend (LifeDateAnswers) -> T): T {
        var answers = LifeDateAnswers()
        while (true) {
            try {
                return write(answers)
            } catch (e: LifeDateUnresolved) {
                answers = ask(e, answers) ?: throw LifeDateCancelled()
            }
        }
    }

    private suspend fun ask(unresolved: LifeDateUnresolved, given: LifeDateAnswers): LifeDateAnswers? = asking.withLock {
        withContext(Dispatchers.Main.immediate) {
            val question = Pending(unresolved, given)
            state.value = question
            try {
                question.reply.await()
            } finally {
                state.value = null
            }
        }
    }
}

/** [LifeDatePrompt]의 질문을 이 화면에 띄운다. `onViewCreated`에서 한 번 부른다. */
fun Fragment.showLifeDateQuestions(prompt: LifeDatePrompt) {
    var shown: AlertDialog? = null
    prompt.pending.observe(viewLifecycleOwner) { pending ->
        shown?.dismiss()
        shown = pending?.let { LifeDateDialog.show(requireContext(), it) }
    }
    // 화면이 사라질 때는 창만 걷는다. 답한 것이 아니므로 질문은 남고, 새 화면이 다시 띄운다.
    viewLifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) { shown?.dismiss() }
    })
}
