package com.novelcharacter.app.ui.character

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ComparedPoint
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ComparedSubject
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Comparison
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.databinding.DialogTemporalCompareBinding
import com.novelcharacter.app.databinding.ItemTemporalCompareBinding
import com.novelcharacter.app.ui.common.showSearchableChoice
import com.novelcharacter.app.util.CharacterImageLoader
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shows one character at two boundaries. Each side keeps its own judgement and evidence; nothing here is saved. */
internal class TemporalCompareDialog : DialogFragment() {
    private enum class Side(val label: Int, val choose: Int, val channel: String) {
        LEFT(R.string.temporal_compare_left, R.string.temporal_compare_choose_left, "temporalCompareLeft"),
        RIGHT(R.string.temporal_compare_right, R.string.temporal_compare_choose_right, "temporalCompareRight")
    }

    private val repository by lazy { TemporalRecordRepository((requireContext().applicationContext as NovelCharacterApp).database) }
    private val characterId get() = requireArguments().getLong(CHARACTER)
    private val times = mutableMapOf<Side, Time>()
    private var binding: DialogTemporalCompareBinding? = null
    private var shown: Comparison? = null
    private var shownImages: Pair<Result, Result>? = null
    private var divider = DIVIDER_MIDDLE
    private var showAll = false
    private var reading: Job? = null
    private var imageJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.Theme_NovelCharacter)
        val state = savedInstanceState ?: requireArguments()
        for (side in Side.entries) times[side] = checkNotNull(state.getBundle(side.name)?.readTemporalTime())
        divider = state.getInt(DIVIDER, DIVIDER_MIDDLE)
        showAll = state.getBoolean(SHOW_ALL)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        DialogTemporalCompareBinding.inflate(inflater, container, false).also { binding = it }.root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val form = checkNotNull(binding)
        ViewCompat.setOnApplyWindowInsetsListener(view) { root, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            root.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        form.compareToolbar.setNavigationOnClickListener { dismiss() }
        form.compareLeftPoint.setOnClickListener { choosePoint(Side.LEFT) }
        form.compareRightPoint.setOnClickListener { choosePoint(Side.RIGHT) }
        for (side in Side.entries) {
            childFragmentManager.setFragmentResultListener(side.channel, viewLifecycleOwner) { _, result ->
                result.readTemporalTime()?.let { setTime(side, it) }
            }
        }
        if (isCompact()) listOf(form.comparePoints, form.compareImageActions).forEach(::stack)
        form.compareImages.onDividerDragged = { moveDivider((it * 100).toInt()) }
        form.compareDivider.isSaveEnabled = false
        form.compareDivider.addOnChangeListener { _, value, fromUser -> if (fromUser) moveDivider(value.toInt()) }
        form.compareShowLeft.setOnClickListener { moveDivider(100) }
        form.compareShowRight.setOnClickListener { moveDivider(0) }
        moveDivider(divider)
        form.compareFilter.isSaveEnabled = false
        form.compareFilter.check(if (showAll) R.id.compareAll else R.id.compareChanged)
        form.compareFilter.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                showAll = id == R.id.compareAll
                renderFields()
            }
        }
        read()
    }

    private fun read() {
        reading?.cancel()
        val left = times.getValue(Side.LEFT)
        val right = times.getValue(Side.RIGHT)
        reading = viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                repository.observeComparison(characterId, left, right).catch { error ->
                    Log.w(TAG, "Comparing two boundaries", error)
                    render(null, R.string.temporal_history_error)
                }.collect { render(it, R.string.temporal_compare_unavailable) }
            }
        }
    }

    private fun render(comparison: Comparison?, problem: Int) {
        val form = binding ?: return
        if (comparison != null) shown = comparison
        form.compareStatus.isVisible = comparison == null
        form.compareContent.isVisible = comparison != null
        if (comparison == null) {
            form.compareStatus.setText(problem)
            form.compareLeftPoint.setText(Side.LEFT.choose)
            form.compareRightPoint.setText(Side.RIGHT.choose)
            return
        }
        form.compareCharacter.text = comparison.characterName
        form.compareLeftPoint.text = pointLabel(Side.LEFT, comparison.left, comparison)
        form.compareRightPoint.text = pointLabel(Side.RIGHT, comparison.right, comparison)
        bind(form.compareName, comparison.name)
        bind(form.compareImageRow, comparison.image)
        renderFields()
        val images = comparison.image.left to comparison.image.right
        if (images != shownImages) {
            shownImages = images
            renderImages(images)
        }
    }

    private fun renderImages(images: Pair<Result, Result>) {
        imageJob?.cancel()
        val context = requireContext()
        val size = resources.displayMetrics.widthPixels.coerceAtMost(MAX_IMAGE_PX)
        imageJob = viewLifecycleOwner.lifecycleScope.launch {
            suspend fun side(result: Result): TemporalImageComparisonView.Side {
                // The frame names the state only. Candidates and reasons are in the image row below it.
                val value = (result as? Result.Determined)?.value
                    ?: return TemporalImageComparisonView.Side(null, getString(R.string.temporal_compare_image_undecided))
                val path = (value as? Value.Text)?.raw ?: return TemporalImageComparisonView.Side(null,
                    if (value == Value.NoRecord) getString(R.string.temporal_compare_image_none)
                    else context.temporalValueLabel(value, TemporalAspect.IMAGE))
                val image = withContext(Dispatchers.IO) { CharacterImageLoader.decodeThumbnail(path, context.filesDir, size) }
                return TemporalImageComparisonView.Side(image,
                    if (image == null) getString(R.string.temporal_compare_image_missing) else context.temporalImageLabel(path))
            }
            val left = side(images.first)
            val right = side(images.second)
            val form = binding ?: return@launch
            form.compareImages.show(left, right)
            val comparable = left.image != null || right.image != null
            form.compareDivider.isVisible = comparable
            form.compareImageActions.isVisible = comparable
        }
    }

    private fun renderFields() {
        val form = binding ?: return
        val comparison = shown ?: return
        val rows = if (showAll) comparison.fields else comparison.fields.filter { it.differs }
        form.compareFields.removeAllViews()
        for (row in rows) bind(ItemTemporalCompareBinding.inflate(layoutInflater, form.compareFields, true), row)
        val differs = comparison.name.differs || comparison.image.differs
        form.compareEmpty.isVisible = rows.isEmpty() && (showAll || !differs)
        form.compareEmpty.setText(if (showAll) R.string.temporal_compare_no_fields else R.string.temporal_compare_no_change)
    }

    private fun bind(item: ItemTemporalCompareBinding, row: ComparedSubject) {
        val context = requireContext()
        val title = context.temporalSubjectLabel(row.subject)
        item.comparedSubject.text = title
        if (isCompact()) stack(item.comparedValues)
        fun cell(view: TextView, side: Side, result: Result) {
            val value = context.temporalResultLabel(result, row.subject.aspect)
            // Stacked values lose their position, so the side is written out.
            view.text = if (isCompact()) getString(R.string.temporal_compare_point, getString(side.label), value) else value
            view.contentDescription = getString(R.string.temporal_compare_cell, title, getString(side.label), value)
            view.setOnClickListener {
                val manager = childFragmentManager
                if (!manager.isStateSaved && manager.findFragmentByTag(TemporalHistorySheet.TAG) == null) {
                    TemporalHistorySheet.evidence(characterId, row.subject, times.getValue(side))
                        .showNow(manager, TemporalHistorySheet.TAG)
                }
            }
        }
        cell(item.comparedLeft, Side.LEFT, row.left)
        cell(item.comparedRight, Side.RIGHT, row.right)
    }

    private fun pointLabel(side: Side, point: ComparedPoint, comparison: Comparison): String =
        getString(R.string.temporal_compare_point, getString(side.label), timeLabel(point, comparison))

    private fun timeLabel(point: ComparedPoint, comparison: Comparison): String {
        val context = requireContext()
        val calendar = point.calendar?.let { context.temporalCalendarLabel(it, comparison.calendars) }
        return when (val time = point.time) {
            is Time.Occurrence -> context.temporalBoundaryLabel(checkNotNull(point.basis), time.phase, calendar)
            is Time.PeriodEnd -> getString(R.string.temporal_history_end, getString(R.string.temporal_history_with_calendar,
                calendar ?: time.calendar, context.temporalDateLabel(time.date.year, time.date.month, time.date.day)))
            is Time.NewOccurrence -> error("Cannot display an unsaved boundary")
        }
    }

    private fun choosePoint(side: Side) {
        val comparison = shown
        val points = comparison?.recordedPoints.orEmpty()
        val labels = listOf(getString(R.string.temporal_compare_enter_date)) + points.map { timeLabel(it, checkNotNull(comparison)) }
        requireContext().showSearchableChoice(getString(side.choose), labels) { index ->
            if (index > 0) return@showSearchableChoice setTime(side, points[index - 1].time)
            val manager = childFragmentManager
            if (!manager.isStateSaved && manager.findFragmentByTag(TemporalPointDialog.TAG) == null) {
                val calendar = (if (side == Side.LEFT) comparison?.left else comparison?.right)?.calendar?.code
                TemporalPointDialog.newInstance(calendar, side.channel).showNow(manager, TemporalPointDialog.TAG)
            }
        }
    }

    private fun setTime(side: Side, time: Time) {
        times[side] = time
        read()
    }

    private fun moveDivider(percent: Int) {
        divider = percent.coerceIn(0, 100)
        val form = binding ?: return
        form.compareImages.divider = divider / 100f
        if (form.compareDivider.value.toInt() != divider) form.compareDivider.value = divider.toFloat()
    }

    /** Two columns need room for a date and a value in each. Large text uses that room up sooner. */
    private fun isCompact(): Boolean = resources.configuration.let { it.screenWidthDp / it.fontScale < COMPACT_WIDTH_DP }

    private fun stack(row: LinearLayout) {
        row.orientation = LinearLayout.VERTICAL
        for (index in 0 until row.childCount) row.getChildAt(index).updateLayoutParams<LinearLayout.LayoutParams> {
            width = LinearLayout.LayoutParams.MATCH_PARENT
            weight = 0f
            marginEnd = 0
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        for ((side, time) in times) outState.putBundle(side.name, time.toBundle())
        outState.putInt(DIVIDER, divider)
        outState.putBoolean(SHOW_ALL, showAll)
    }

    override fun onDestroyView() {
        binding = null
        shownImages = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "temporalCompare"
        private const val CHARACTER = "character"
        private const val DIVIDER = "divider"
        private const val SHOW_ALL = "showAll"
        private const val DIVIDER_MIDDLE = 50
        private const val MAX_IMAGE_PX = 1440
        private const val COMPACT_WIDTH_DP = 340

        fun newInstance(characterId: Long, left: Time, right: Time) = TemporalCompareDialog().apply {
            arguments = bundleOf(CHARACTER to characterId, Side.LEFT.name to left.toBundle(), Side.RIGHT.name to right.toBundle())
        }
    }
}
