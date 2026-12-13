package com.novelcharacter.app.ui.character

import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.repository.CharacterAtYear
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordedCharacter
import com.novelcharacter.app.databinding.FragmentCharacterDetailBinding
import com.novelcharacter.app.ui.common.applyRange
import com.novelcharacter.app.util.SliderRange
import com.novelcharacter.app.util.LegacyStateChangeTime
import com.novelcharacter.app.util.loadCharacterThumbnail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TimeSliderHelper(
    private val binding: FragmentCharacterDetailBinding,
    private val viewLifecycleOwner: LifecycleOwner,
    private val fieldRenderer: DynamicFieldRenderer,
    initialState: ViewState
) {
    data class ViewState(val year: Int? = null, val sliderExpanded: Boolean = false)

    private data class Fields(
        val character: Character,
        val definitions: List<FieldDefinition>,
        val values: List<CharacterFieldValue>,
        val percentiles: Map<Long, DynamicFieldRenderer.PercentileInfo>,
        val calculated: Map<Long, String>,
        val supportsTimeView: Boolean
    )

    var state = initialState
        private set
    private var novel: Novel? = null
    private var fields: Fields? = null
    private var changes: List<CharacterStateChange>? = null
    private var recorded: RecordedCharacter? = null
    private var recordedYears: IntRange? = null
    private var renderJob: Job? = null
    private val context get() = binding.root.context

    fun setup(onChooseYear: (Int?) -> Unit, onOpenRecords: () -> Unit) {
        binding.timeSliderContainer.visibility = View.VISIBLE
        binding.btnChooseTimeYear.setOnClickListener { onChooseYear(state.year ?: novel?.standardYear) }
        binding.btnCharacterRecords.setOnClickListener { onOpenRecords() }
        binding.timeSliderHeader.setOnClickListener {
            state = state.copy(sliderExpanded = !state.sliderExpanded)
            renderControls(updateThumb = true)
        }
        binding.yearSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) selectYear(value.toInt(), updateThumb = false)
        }
        binding.btnResetTimeView.setOnClickListener { selectYear(null) }
        render()
    }

    fun bindFields(
        character: Character,
        novel: Novel?,
        definitions: List<FieldDefinition>,
        values: List<CharacterFieldValue>,
        percentiles: Map<Long, DynamicFieldRenderer.PercentileInfo> = emptyMap(),
        calculated: Map<Long, String> = emptyMap(),
        supportsTimeView: Boolean = true
    ) {
        this.novel = novel
        fields = Fields(character, definitions, values, percentiles, calculated, supportsTimeView)
        render()
    }

    fun bindChanges(records: List<CharacterStateChange>) {
        changes = records
        onHistoryChanged()
    }

    internal fun bindRecorded(records: RecordedCharacter) {
        recorded = records
        onHistoryChanged()
    }

    private fun onHistoryChanged() {
        val years = changes.orEmpty().mapNotNull(LegacyStateChangeTime::timelineYear) + recorded?.years.orEmpty()
        val min = years.minOrNull()
        val max = years.maxOrNull()
        recordedYears = if (min != null && max != null) min..max else null
        if (state.year == null) renderControls(updateThumb = true) else render()
    }

    fun selectYear(year: Int?, updateThumb: Boolean = true) {
        if (state.year == year || (year != null && fields?.supportsTimeView == false)) return
        state = state.copy(year = year)
        render(updateThumb)
    }

    private fun render(updateThumb: Boolean = true) {
        renderJob?.cancel()
        renderControls(updateThumb)
        val snapshot = fields ?: return
        val year = state.year
        val indicator = binding.timeViewIndicator
        indicator.visibility = if (!snapshot.supportsTimeView) View.VISIBLE else View.GONE
        indicator.setText(R.string.character_time_scope_unavailable)
        if (year == null || !snapshot.supportsTimeView) {
            binding.dynamicFieldsContainer.visibility = View.VISIBLE
            fieldRenderer.displayDynamicFields(snapshot.definitions, snapshot.values, snapshot.percentiles, snapshot.calculated)
            return
        }

        binding.timeContextLabel.text = context.getString(R.string.character_time_scope_pending, year)
        binding.dynamicFieldsContainer.visibility = View.INVISIBLE
        val history = changes ?: return
        val records = recorded ?: return
        val standardYear = novel?.standardYear
        renderJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) {
                CharacterAtYear.resolve(year, standardYear, snapshot.character, snapshot.definitions, snapshot.values, history, records)
            }
            fieldRenderer.displayResolvedFields(snapshot.definitions, result.state,
                result.notes.fields.mapValues { it.value.second }, identityRows(result))
            binding.dynamicFieldsContainer.visibility = View.VISIBLE
            binding.timeContextLabel.text = context.getString(
                if (result.unreadRecords) R.string.character_time_scope_unread else R.string.character_time_scope, year)
        }
    }

    /** 기록으로 정해진 이름·대표 이미지와, 정해지지 않은 사정. 기준 프로필의 것은 화면 위쪽에 이미 있다. */
    private fun identityRows(then: CharacterAtYear): List<View> = buildList {
        fun line(label: Int, value: String) = add(TextView(context).apply {
            text = context.getString(R.string.character_time_row, context.getString(label), value)
            textSize = 14f
        })
        (then.name?.displayName ?: then.notes.name)?.let { line(R.string.character_name, it) }
        when (val path = then.image) {
            null -> then.notes.image?.takeIf { then.imageIsUndecided }?.let { line(R.string.temporal_subject_image, it) }
            "" -> line(R.string.temporal_subject_image, context.getString(R.string.temporal_history_value_clear))
            else -> {
                line(R.string.temporal_subject_image, context.getString(R.string.character_time_image_recorded))
                add(ImageView(context).apply {
                    val size = (96 * resources.displayMetrics.density).toInt()
                    layoutParams = LinearLayout.LayoutParams(size, size)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = context.temporalImageLabel(path)
                    loadCharacterThumbnail(path, viewLifecycleOwner.lifecycleScope, size)
                })
            }
        }
    }

    private fun renderControls(updateThumb: Boolean) {
        val supportsTimeView = fields?.supportsTimeView == true
        val year = state.year
        val expanded = supportsTimeView && state.sliderExpanded
        binding.btnChooseTimeYear.isEnabled = supportsTimeView
        binding.btnResetTimeView.visibility = if (year != null) View.VISIBLE else View.GONE
        binding.timeSliderHeader.visibility = if (supportsTimeView) View.VISIBLE else View.GONE
        binding.timeSliderContent.visibility = if (expanded) View.VISIBLE else View.GONE
        binding.timeSliderTitle.setText(if (expanded) R.string.character_time_collapse_slider else R.string.character_time_expand_slider)
        binding.timeSliderToggleIcon.rotation = if (expanded) 180f else 0f

        if (fields != null && (year == null || !supportsTimeView)) {
            val work = novel
            binding.timeContextLabel.text = when {
                work == null -> context.getString(R.string.character_time_baseline_unassigned)
                work.standardYear == null -> context.getString(R.string.character_time_baseline_no_year)
                else -> context.getString(R.string.character_time_baseline, work.standardYear)
            }
        }
        if (!expanded) return

        val range = recordedYears
        binding.yearSlider.isEnabled = range != null
        binding.yearSlider.visibility = if (range != null) View.VISIBLE else View.GONE
        binding.yearRangeLabels.visibility = if (range != null) View.VISIBLE else View.GONE
        if (range == null) {
            binding.yearLabel.setText(R.string.character_time_no_records)
            return
        }
        if (updateThumb) {
            binding.yearSlider.applyRange(SliderRange.of(range.first, range.last, year ?: novel?.standardYear))
        }
        binding.minYearLabel.text = context.getString(R.string.slider_min_year, range.first)
        binding.maxYearLabel.text = context.getString(R.string.slider_max_year, range.last)
        // The thumb represents a grid position. A directly entered year may be outside the grid.
        binding.yearLabel.text = context.getString(R.string.year_label_format, binding.yearSlider.value.toInt())
    }
}
