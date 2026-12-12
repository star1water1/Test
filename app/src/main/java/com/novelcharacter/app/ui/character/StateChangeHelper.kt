package com.novelcharacter.app.ui.character

import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.view.View
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import androidx.recyclerview.widget.LinearLayoutManager
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.databinding.SectionCharacterStateChangesBinding
import com.novelcharacter.app.ui.adapter.StateChangeAdapter
import com.novelcharacter.app.util.DetailListSort
import com.novelcharacter.app.util.StateChangeFieldNames
import com.novelcharacter.app.util.StateChangeDisplay
import com.novelcharacter.app.ui.common.shownValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class StateChangeHelper(
    private val binding: SectionCharacterStateChangesBinding,
    private val viewModel: CharacterViewModel,
    private val viewLifecycleOwner: LifecycleOwner,
    private val fragmentManager: FragmentManager,
    private val characterId: Long,
    private val contextGetter: () -> Context,
    private val getString: (Int) -> String,
    private val cachedFieldsGetter: () -> List<FieldDefinition>,
    private val onChanges: (List<CharacterStateChange>) -> Unit = {},
    /**
     * 출생·사망 이력의 저장이 **끝난 뒤** 불린다 — 그 저장은 출생연도·나이·사망연도 같은 필드값도
     * 함께 바꾼다(`CharacterViewModel.syncStateChangeToField`). 캐릭터 편집 화면은 이것으로 열린 폼을
     * 맞춘다 — 안 맞추면 이어서 누른 폼 저장이 옛 값으로 이력을 도로 덮는다(PR #469 리뷰).
     * 상세 화면은 필드를 DB에서 다시 그리므로 넘기지 않는다.
     */
    private val onLifeHistorySaved: (() -> Unit)? = null
) {
    private lateinit var stateChangeAdapter: StateChangeAdapter

    /** 보기 정렬(B-85). 상태 변화에는 저장 순서가 없어(DAO가 연·월·일 고정) 드래그와 충돌하지 않는다. */
    private var sortMode = DetailListSort.StateChangeMode.CHRONO

    /** 마지막으로 받은 원본 — 정렬만 바꿀 때 DB를 다시 읽지 않기 위해 들고 있는다. */
    private var currentChanges: List<CharacterStateChange> = emptyList()

    fun setup() {
        fragmentManager.setFragmentResultListener(StateChangeEditDialog.TAG, viewLifecycleOwner) { _, bundle ->
            val change = StateChangeEditDialog.result(bundle) ?: return@setFragmentResultListener
            if (change.characterId != characterId) return@setFragmentResultListener
            val job = if (change.id == 0L) viewModel.insertStateChange(change) else viewModel.updateStateChange(change)
            val callback = onLifeHistorySaved
            if (callback != null && change.fieldKey in setOf(CharacterStateChange.KEY_BIRTH, CharacterStateChange.KEY_DEATH)) {
                viewLifecycleOwner.lifecycleScope.launch { job.join(); callback() }
            }
        }
        stateChangeAdapter = StateChangeAdapter(
            onClick = { change -> showEditDeleteDialog(change) },
            onLongClick = { change -> showEditDeleteDialog(change) },
            labelOf = { ctx, key -> labelOf(ctx, key) }
        )
        binding.stateChangesRecyclerView.layoutManager = LinearLayoutManager(contextGetter())
        binding.stateChangesRecyclerView.adapter = stateChangeAdapter

        binding.btnAddStateChange.setOnClickListener {
            showStateChangeDialog(null)
        }

        sortMode = CharacterDetailSortPrefs.stateChangeMode(contextGetter())
        binding.btnSortStateChanges.setOnClickListener { showSortMenu(it) }
        updateSortButton()
    }

    fun observe() {
        viewModel.getChangesByCharacter(characterId).observe(viewLifecycleOwner) { changes ->
            currentChanges = changes
            render()
            onChanges(changes)
            loadOutsideNames(changes)
        }
    }

    /**
     * 폼 밖(다른 구역)에서 찾은 필드 이름 — 작품 미배정·세계관 이동으로 폼에서 빠진 필드를
     * 든 행도 **내부 키가 아니라 이름**으로 부르기 위해서다([StateChangeFieldNames]).
     */
    private var outsideNames: Map<String, String> = emptyMap()

    private fun loadOutsideNames(changes: List<CharacterStateChange>) {
        val keys = StateChangeFieldNames.customKeys(changes.map { it.fieldKey })
        if (keys.isEmpty()) return
        viewLifecycleOwner.lifecycleScope.launch {
            val names = StateChangeFieldNames.unambiguous(viewModel.getCharacterFieldsByKeys(keys))
            if (names == outsideNames) return@launch
            outsideNames = names
            stateChangeAdapter.notifyDataSetChanged()
        }
    }

    /** 행·수정 창·삭제 창이 **같은 한 자리**에서 이름을 짓는다. */
    private fun labelOf(context: Context, fieldKey: String): String =
        com.novelcharacter.app.ui.common.StateChangeFieldLabel
            .of(context, fieldKey, cachedFieldsGetter(), outsideNames)

    // ── 보기 정렬(B-85) ──

    private fun showSortMenu(anchor: View) {
        val context = try { contextGetter() } catch (_: Exception) { return }
        val modes = DetailListSort.StateChangeMode.values()
        android.widget.PopupMenu(context, anchor).apply {
            modes.forEachIndexed { i, m -> menu.add(0, i, i, sortLabelRes(m)) }
            setOnMenuItemClickListener { item ->
                sortMode = modes[item.itemId]
                CharacterDetailSortPrefs.setStateChangeMode(context, sortMode)
                updateSortButton()
                render()
                true
            }
            show()
        }
    }

    private fun updateSortButton() {
        binding.btnSortStateChanges.setText(sortLabelRes(sortMode))
    }

    private fun sortLabelRes(mode: DetailListSort.StateChangeMode): Int = when (mode) {
        DetailListSort.StateChangeMode.CHRONO -> R.string.sort_year_asc
        DetailListSort.StateChangeMode.CHRONO_DESC -> R.string.sort_year_desc
        DetailListSort.StateChangeMode.FIELD -> R.string.sort_field_key
    }

    /** 보이는 순서만 만든다 — 정렬을 바꿔도 DB를 다시 읽지 않는다(원칙 04). */
    private fun render() {
        // 내부 연동 플래그는 **이력이 아니라 설정이다** — 목록에 섞이면 번역도 안 되는 행으로
        // 보인다([StateChangeFieldNames.INTERNAL_FLAG_KEYS]가 그 명단의 단일 소스다).
        val sorted = currentChanges
            .filterNot { com.novelcharacter.app.util.StateChangeFieldNames.isInternalFlag(it.fieldKey) }
            .sortedWith(DetailListSort.stateChanges(sortMode))
        stateChangeAdapter.submitList(sorted)

        if (sorted.isEmpty()) {
            binding.textNoStateChanges.visibility = View.VISIBLE
            binding.stateChangesRecyclerView.visibility = View.GONE
        } else {
            binding.textNoStateChanges.visibility = View.GONE
            binding.stateChangesRecyclerView.visibility = View.VISIBLE
        }
    }

    private fun showStateChangeDialog(change: CharacterStateChange?) {
        if (fragmentManager.isStateSaved ||
            fragmentManager.findFragmentByTag(StateChangeEditDialog.TAG) != null
        ) return
        StateChangeEditDialog.newInstance(
            characterId, change, change?.let { labelOf(contextGetter(), it.fieldKey) }
        ).showNow(fragmentManager, StateChangeEditDialog.TAG)
    }

    /** 다른 화면이 고른 행을 목록에서 누른 것처럼 연다. @return 그 행이 아직 있는가. */
    suspend fun open(changeId: Long): Boolean {
        showEditDeleteDialog(viewModel.getChangesByCharacterList(characterId).find { it.id == changeId } ?: return false)
        return true
    }

    private fun showEditDeleteDialog(change: CharacterStateChange) {
        val context = try { contextGetter() } catch (_: Exception) { return }
        // 필드 이름은 목록 행과 **같은 함수**가 짓는다 — 종전에는 이 자리만 내부 키를
        // 날것으로 보여 줘, 같은 행이 목록에서는 '출생'이고 창에서는 `__birth`였다.
        val label = labelOf(context, change.fieldKey)
        MaterialAlertDialogBuilder(context)
            .setTitle(getString(R.string.edit_or_delete))
            .setMessage("$label → ${StateChangeDisplay.shownValue(context, change)}")
            .setPositiveButton(R.string.edit) { _, _ ->
                showStateChangeDialog(change)
            }
            .setNegativeButton(R.string.delete) { _, _ ->
                confirmDelete(change, label)
            }
            .setNeutralButton(R.string.cancel, null)
            .show()
    }

    /**
     * 삭제 전 한 번 더 묻는다 — **형제 자리(명대사)가 이미 그렇게 한다.**
     *
     * 종전에는 이 자리만 [삭제]를 누르는 즉시 지웠다. 그 버튼은 수정·취소와 나란히 선
     * 세 갈래 중 하나라 **오탭이 곧 유실**이었고, 상태변화는 되돌릴 경로가 화면에 없다
     * (R-4 — 파괴적 동작은 실행 전에 결과를 알리고 취소 경로를 남긴다).
     */
    private fun confirmDelete(change: CharacterStateChange, label: String) {
        val context = try { contextGetter() } catch (_: Exception) { return }
        MaterialAlertDialogBuilder(context)
            .setTitle(getString(R.string.delete))
            .setMessage(context.getString(R.string.state_change_delete_confirm, label, StateChangeDisplay.shownValue(context, change)))
            .setPositiveButton(R.string.delete) { _, _ ->
                // 결과는 viewModel.result 채널이 실제 완료 후 통보
                viewModel.deleteStateChange(change)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
