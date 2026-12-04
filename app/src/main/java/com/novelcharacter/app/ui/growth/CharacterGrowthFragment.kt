package com.novelcharacter.app.ui.growth

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.*
import androidx.navigation.fragment.findNavController
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.components.XAxis
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.LineData
import com.github.mikephil.charting.data.LineDataSet
import com.github.mikephil.charting.formatter.ValueFormatter
import com.github.mikephil.charting.highlight.Highlight
import com.github.mikephil.charting.listener.OnChartValueSelectedListener
import com.google.android.material.chip.Chip
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.databinding.FragmentCharacterGrowthBinding
import kotlinx.coroutines.launch
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.ui.common.filterChip

class CharacterGrowthViewModel(application: android.app.Application) : AndroidViewModel(application) {
    private val app = application as NovelCharacterApp
    private val characterRepository = app.characterRepository
    private val universeRepository = app.universeRepository

    suspend fun getCharacter(id: Long): Character? = characterRepository.getCharacterById(id)
    suspend fun getStateChanges(characterId: Long): List<CharacterStateChange> =
        characterRepository.getChangesByCharacterList(characterId)
    suspend fun getFieldDefinitions(universeId: Long): List<FieldDefinition> =
        universeRepository.getFieldsByUniverseList(universeId)
    suspend fun getNovelById(id: Long) = app.novelRepository.getNovelById(id)
    suspend fun getAllCharacters() = characterRepository.getAllCharactersList()
}

class CharacterGrowthFragment : Fragment() {

    private var _binding: FragmentCharacterGrowthBinding? = null
    private val binding get() = _binding!!
    private val viewModel: CharacterGrowthViewModel by viewModels()

    private var characterId: Long = -1
    private var compareCharacterIds = mutableListOf<Long>()
    private var selectedFieldKeys = mutableSetOf<String>()

    // 기준 캐릭터 세계관의 필드 정의 (key → 정의). 등급 해석·라벨 표기에 사용.
    private var fieldsByKey: Map<String, FieldDefinition> = emptyMap()

    // 라인 색상 팔레트 — 앱 차트 팔레트(라이트·다크가 따로 든다). 종전의 고정 6색은 다크에서 바뀌지 않았다.
    private val lineColors: List<Int>
        get() = com.novelcharacter.app.ui.theme.ChartTheme.palette(requireContext())

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentCharacterGrowthBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // 고른 축과 비교 캐릭터는 **사용자가 정한 상태**다 — 회전이면 프래그먼트가 새로 서므로
        // 여기서만 살아남는다. 되살리지 않으면 칩이 하나도 안 켜진 채 첫 필드 한 줄만 남는다
        // (아래 적재가 `selectedFieldKeys`가 비었을 때 첫 필드를 자동으로 고르기 때문이다).
        savedInstanceState?.let { state ->
            state.getStringArray(STATE_SELECTED_FIELDS)?.let { selectedFieldKeys.addAll(it) }
            state.getLongArray(STATE_COMPARE_IDS)?.let { compareCharacterIds.addAll(it.toList()) }
        }

        characterId = arguments?.getLong("characterId", -1L) ?: -1L
        if (characterId == -1L) {
            findNavController().popBackStack()
            return
        }

        binding.toolbar.setNavigationOnClickListener { findNavController().popBackStack() }
        setupChart()
        loadData()
    }

    private fun setupChart() {
        binding.lineChart.apply {
            // 범례·축 글자색·격자를 테마에서 — 지정하지 않으면 라이브러리 기본(검정)이라 다크에서 사라졌다.
            com.novelcharacter.app.ui.theme.ChartTheme.apply(this)
            description.isEnabled = false
            setTouchEnabled(true)
            isDragEnabled = true
            setScaleEnabled(true)
            setPinchZoom(true)
            legend.isEnabled = true
            legend.textSize = 11f

            xAxis.position = XAxis.XAxisPosition.BOTTOM
            xAxis.granularity = 1f
            xAxis.valueFormatter = object : ValueFormatter() {
                override fun getFormattedValue(value: Float): String {
                    val year = value.toInt()
                    return if (year < 0) "BC ${-year}" else "$year"
                }
            }

            axisRight.isEnabled = false
            axisLeft.granularity = 1f

            setOnChartValueSelectedListener(object : OnChartValueSelectedListener {
                override fun onValueSelected(e: Entry?, h: Highlight?) {
                    e?.let {
                        val year = it.x.toInt()
                        val value = it.y
                        binding.tooltipText.visibility = View.VISIBLE
                        binding.tooltipText.text = getString(R.string.year_label_format, year) + ": " + String.format("%.1f", value)
                    }
                }
                override fun onNothingSelected() {
                    binding.tooltipText.visibility = View.GONE
                }
            })
        }
    }

    private fun loadData() {
        viewLifecycleOwner.lifecycleScope.launch {
            val character = viewModel.getCharacter(characterId) ?: return@launch
            if (_binding == null) return@launch
            binding.toolbar.title = getString(R.string.growth_chart_title, character.name)

            // 세계관 필드 정의 가져오기
            val novel = character.novelId?.let { viewModel.getNovelById(it) }
            val universeId = novel?.universeId
            val fields = if (universeId != null) viewModel.getFieldDefinitions(universeId) else emptyList()
            if (_binding == null) return@launch

            // NUMBER, GRADE 타입 필드만 필터
            val numericFields = fields.filter { it.fieldType == FieldType.NUMBER || it.fieldType == FieldType.GRADE }
            fieldsByKey = numericFields.associateBy { it.key }
            // 되살린 고른 축 중 **지금 목록에 없는 것은 버린다**(그 사이 필드가 지워지거나
            // 타입이 바뀐 경우). 남겨 두면 칩도 자료도 없는 유령이 되는데, 그것이
            // "하나도 안 골랐다"는 판정을 영영 막아 아래 기본 선택이 서지 않는다.
            selectedFieldKeys.retainAll(fieldsByKey.keys)

            if (numericFields.isEmpty()) {
                binding.emptyState.visibility = View.VISIBLE
                binding.lineChart.visibility = View.GONE
                return@launch
            }

            setupFieldChips(numericFields)
            setupCompareButton()

            // 기본적으로 첫 번째 필드 선택
            if (selectedFieldKeys.isEmpty() && numericFields.isNotEmpty()) {
                selectedFieldKeys.add(numericFields.first().key)
            }

            updateChart()
        }
    }

    private fun setupFieldChips(fields: List<FieldDefinition>) {
        binding.fieldChipGroup.removeAllViews()
        val ctx = context ?: return
        fields.forEach { field ->
            val chip = filterChip(ctx).apply {
                text = field.name
                isCheckable = true
                isChecked = selectedFieldKeys.contains(field.key)
                tag = field.key
                setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) selectedFieldKeys.add(field.key)
                    else selectedFieldKeys.remove(field.key)
                    viewLifecycleOwner.lifecycleScope.launch { updateChart() }
                }
            }
            binding.fieldChipGroup.addView(chip)
        }
    }

    private fun setupCompareButton() {
        binding.btnAddCompare.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val allChars = viewModel.getAllCharacters()
                    .filter { it.id != characterId && it.id !in compareCharacterIds }

                if (allChars.isEmpty()) return@launch
                if (!isAdded || _binding == null) return@launch
                val ctx = context ?: return@launch

                val names = allChars.map { it.name }.toTypedArray()
                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.growth_add_compare)
                    .setItems(names) { _, which ->
                        compareCharacterIds.add(allChars[which].id)
                        viewLifecycleOwner.lifecycleScope.launch { updateChart() }
                    }
                    .show()
            }
        }
    }

    private suspend fun updateChart() {
        val allCharIds = mutableListOf(characterId)
        allCharIds.addAll(compareCharacterIds)

        val dataSets = mutableListOf<LineDataSet>()
        var colorIndex = 0

        for (charId in allCharIds) {
            val char = viewModel.getCharacter(charId) ?: continue
            val changes = viewModel.getStateChanges(charId)

            for (fieldKey in selectedFieldKeys) {
                val fieldChanges = changes.filter { it.fieldKey == fieldKey }
                if (fieldChanges.isEmpty()) continue

                val entries = fieldChanges.map { change ->
                    val value = parseNumericValue(change.newValue, fieldKey)
                    Entry(change.year.toFloat(), value)
                }.sortedBy { it.x }

                if (entries.isEmpty()) continue

                val label = "${char.name} - ${fieldsByKey[fieldKey]?.name ?: fieldKey}"
                val dataSet = LineDataSet(entries, label).apply {
                    color = lineColors[colorIndex % lineColors.size]
                    setCircleColor(color)
                    lineWidth = 2.5f
                    circleRadius = 4f
                    setDrawValues(false)
                    mode = LineDataSet.Mode.CUBIC_BEZIER
                    cubicIntensity = 0.15f
                }
                dataSets.add(dataSet)
                colorIndex++
            }
        }

        if (_binding == null) return

        if (dataSets.isEmpty()) {
            binding.emptyState.visibility = View.VISIBLE
            binding.lineChart.visibility = View.GONE
            return
        }

        binding.emptyState.visibility = View.GONE
        binding.lineChart.visibility = View.VISIBLE
        binding.lineChart.data = LineData(dataSets.toList())
        binding.lineChart.invalidate()
        binding.lineChart.animateX(500)
    }

    private fun parseNumericValue(value: String, fieldKey: String): Float {
        // 숫자인 경우 직접 파싱
        value.toFloatOrNull()?.let { return it }

        // GRADE 라벨: 필드 config의 사용자 정의 등급 우선, 미정의 시 표준 기본맵 폴백 — 통계 랭킹·수식과 동일 해석
        return com.novelcharacter.app.util.GradeValueResolver
            .resolveForDisplay(fieldsByKey[fieldKey], value)?.toFloat() ?: 0f
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArray(STATE_SELECTED_FIELDS, selectedFieldKeys.toTypedArray())
        outState.putLongArray(STATE_COMPARE_IDS, compareCharacterIds.toLongArray())
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private companion object {
        /** 고른 축·비교 캐릭터를 회전 너머로 나르는 키(싣는 쪽과 꺼내는 쪽이 이 상수를 쓴다). */
        const val STATE_SELECTED_FIELDS = "growth_selected_field_keys"
        const val STATE_COMPARE_IDS = "growth_compare_character_ids"
    }
}
