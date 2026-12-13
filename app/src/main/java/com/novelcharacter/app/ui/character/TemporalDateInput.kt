package com.novelcharacter.app.ui.character

import com.novelcharacter.app.databinding.ViewTemporalDateFieldsBinding
import com.novelcharacter.app.util.TemporalFieldResolver.Date

internal class TemporalDateInput(yearText: String, monthText: String, dayText: String) {
    constructor(form: ViewTemporalDateFieldsBinding) : this(form.changeYear.text.toString(),
        form.changeMonth.text.toString(), form.changeDay.text.toString())

    val year = yearText.trim().toIntOrNull()
    private val month = monthText.trim().toIntOrNull()
    private val day = dayText.trim().toIntOrNull()
    val invalidMonth = monthText.isNotBlank() && (month == null || month <= 0)
    val invalidDay = dayText.isNotBlank() && (day == null || day <= 0 || month == null)
    val date = year?.takeUnless { invalidMonth || invalidDay }?.let { Date(it, month, day) }
}
