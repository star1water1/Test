package com.novelcharacter.app.ui.character

import android.app.Dialog
import android.os.Bundle
import android.text.InputType
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novelcharacter.app.R
import com.novelcharacter.app.util.setValidatedPositiveButton
import com.novelcharacter.app.util.showInlineError

class CharacterTimeYearDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val padding = (24 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, 0, padding, 0)
        }
        val input = AppCompatEditText(requireContext())
        container.addView(input)
        input.hint = getString(R.string.event_year)
        input.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
        input.setText(savedInstanceState?.getString(INPUT) ?: arguments?.getString(INPUT).orEmpty())
        yearInput = input
        return MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.character_time_choose_year)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.character_time_show_year, null)
            .create().apply {
                setValidatedPositiveButton {
                    val raw = input.text.toString().trim()
                    val year = raw.toIntOrNull()
                    if (year == null) {
                        input.showInlineError(getString(if (raw.isEmpty()) R.string.year_required else R.string.enter_valid_year))
                        false
                    } else {
                        parentFragmentManager.setFragmentResult(TAG, bundleOf(YEAR to year))
                        true
                    }
                }
            }
    }

    private var yearInput: android.widget.EditText? = null

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        yearInput?.let { outState.putString(INPUT, it.text.toString()) }
    }

    override fun onDestroyView() {
        yearInput = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "characterTimeYear"
        const val YEAR = "year"
        private const val INPUT = "yearInput"

        fun newInstance(current: Int?) = CharacterTimeYearDialog().apply {
            arguments = bundleOf(INPUT to current?.toString())
        }
    }
}
