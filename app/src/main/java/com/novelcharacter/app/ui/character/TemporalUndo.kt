package com.novelcharacter.app.ui.character

import android.content.Context
import android.util.Log
import android.view.View
import androidx.annotation.StringRes
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TemporalOperationKind
import com.novelcharacter.app.data.repository.TemporalJournal
import com.novelcharacter.app.data.repository.TemporalJournal.Outcome
import com.novelcharacter.app.data.repository.TemporalJournal.Reason
import com.novelcharacter.app.data.repository.TemporalJournal.Subject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Says that an edit of the recorded time was saved and offers to take it back. [anchor] decides which window shows it. */
internal class TemporalUndo(private val activity: FragmentActivity, private val anchor: View) {
    private val journal = TemporalJournal((activity.application as NovelCharacterApp).database)

    fun offer(@StringRes message: Int, operation: Long?) {
        Snackbar.make(anchor, message, if (operation == null) Snackbar.LENGTH_SHORT else Snackbar.LENGTH_LONG).apply {
            if (operation != null) setAction(R.string.temporal_undo) { turn(operation, undo = true) }
        }.show()
    }

    fun turn(operation: Long, undo: Boolean) {
        activity.lifecycleScope.launch {
            val message = try {
                when (val outcome = journal.turn(operation, undo)) {
                    Outcome.Done -> if (undo) R.string.temporal_undone else R.string.temporal_redone
                    Outcome.Settled -> R.string.temporal_undo_settled
                    is Outcome.Blocked -> return@launch explain(outcome, undo)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.e("TemporalUndo", "Turning an operation around", failure)
                R.string.temporal_undo_error
            }
            if (anchor.isAttachedToWindow) Snackbar.make(anchor, message, Snackbar.LENGTH_SHORT).show()
        }
    }

    private fun explain(outcome: Outcome.Blocked, undo: Boolean) {
        if (activity.isFinishing || activity.isDestroyed) return
        val reasons = outcome.reasons.map { (reason, subjects) ->
            val text = activity.getString(when (reason) {
                Reason.EDITED -> R.string.temporal_undo_edited
                Reason.JOINED -> R.string.temporal_undo_joined
                Reason.EVENT -> R.string.temporal_undo_event
                Reason.IMAGE -> R.string.temporal_undo_image
                Reason.ORDER -> R.string.temporal_undo_order
            })
            (listOf(text) + subjects.map { "· ${it.characterName} · ${activity.label(it)}" }).joinToString("\n")
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(if (undo) R.string.temporal_undo_blocked else R.string.temporal_redo_blocked)
            .setMessage((reasons + activity.getString(R.string.temporal_undo_blocked_hint)).joinToString("\n\n"))
            .setPositiveButton(R.string.confirm, null)
            .show()
    }
}

private fun Context.label(subject: Subject) = temporalSubjectLabel(subject.aspect, subject.fieldName)

/** What was done and to which items, such as `값·메모 정정 · 눈 색`. */
internal fun Context.temporalOperationLabel(entry: TemporalJournal.Entry): String {
    val kind = getString(when (entry.kind) {
        TemporalOperationKind.CHANGE -> R.string.temporal_history_change
        TemporalOperationKind.OBSERVATION -> R.string.temporal_history_observation
        TemporalOperationKind.CORRECTION -> R.string.temporal_record_correct_value
        TemporalOperationKind.WITHDRAWAL -> R.string.temporal_record_withdraw
        TemporalOperationKind.RESTORATION -> R.string.temporal_record_restore
        TemporalOperationKind.DATE -> R.string.temporal_operation_date
        TemporalOperationKind.SEPARATION -> R.string.temporal_operation_separation
        TemporalOperationKind.ORDER -> R.string.temporal_operation_order
        TemporalOperationKind.EVENT -> R.string.temporal_operation_event
    })
    val moved = entry.moved?.takeIf { entry.kind == TemporalOperationKind.DATE }
    val detail = if (moved != null) {
        val (from, to) = moved
        getString(R.string.temporal_operation_moved, temporalDateLabel(from.year, from.month, from.day),
            temporalDateLabel(to.year, to.month, to.day))
    } else {
        val subjects = entry.subjects.distinctBy { it.aspect to it.fieldName }
        val named = subjects.take(NAMED_SUBJECTS).joinToString { label(it) }
        if (subjects.size <= NAMED_SUBJECTS) named
        else getString(R.string.temporal_operation_more, named, subjects.size - NAMED_SUBJECTS)
    }
    return if (detail.isEmpty()) kind else "$kind · $detail"
}

private const val NAMED_SUBJECTS = 3
