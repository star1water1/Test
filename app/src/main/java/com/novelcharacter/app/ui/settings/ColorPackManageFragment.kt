package com.novelcharacter.app.ui.settings

import android.net.Uri
import android.os.Bundle
import android.text.util.Linkify
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.repository.ColorPackRepository.PackStatus
import com.novelcharacter.app.util.cappedScrollView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ColorPackManageFragment : Fragment() {
    private val app get() = requireActivity().application as NovelCharacterApp
    private var packList: LinearLayout? = null
    private var importButton: MaterialButton? = null
    private var rematchButton: MaterialButton? = null
    private var busy = false
    private val chooseWorkbook = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importWorkbook(uri)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val context = requireContext()
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(MaterialToolbar(context).apply {
                setTitle(R.string.color_packs_manage)
                setNavigationIcon(R.drawable.ic_arrow_back)
                setNavigationOnClickListener { findNavController().popBackStack() }
            })
            val content = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val pad = (resources.displayMetrics.density * 16).toInt()
                setPadding(pad, pad / 2, pad, pad)
            }
            content.addView(TextView(context).apply { setText(R.string.color_packs_manage_help) })
            importButton = MaterialButton(context).apply {
                setText(R.string.color_import_pack)
                setOnClickListener { openImport() }
            }.also(content::addView)
            // 자동 색 기억(설계 docs/color_name_memory_design_2026-12.md 4장) — 사전이 바뀌어도 이미 본 말의 색은
            // 그대로다. 지금 사전을 따르게 하는 길은 사용자가 고르는 이것 하나다.
            content.addView(TextView(context).apply { setText(R.string.color_memory_rematch_help) })
            rematchButton = MaterialButton(context).apply {
                setText(R.string.color_memory_rematch)
                setOnClickListener { previewRematch() }
            }.also(content::addView)
            packList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }.also(content::addView)
            // scroll-cap-exempt: 전체 화면에서 툴바 아래에 남은 높이를 받는다.
            addView(ScrollView(context).apply { addView(content) })
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (arguments?.getBoolean("importNow") == true && savedInstanceState == null) openImport()
        runWork { refresh() }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        packList = null
        importButton = null
        rematchButton = null
        busy = false
    }

    private fun openImport() {
        chooseWorkbook.launch(arrayOf(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/octet-stream"
        ))
    }

    private suspend fun refresh() {
        val repository = app.colorPackRepository
        val (packs, unreadable) = withContext(Dispatchers.IO) { repository.statuses() to repository.unreadableImportedIds() }
        val parent = packList ?: return
        parent.removeAllViews()
        for (pack in packs) addPack(parent, pack)
        // 파일이 깨져 읽지 못하는 사전 — 이름도 색도 모르지만, 보여 주고 지울 수 있게 한다(남겨 두면 덮어쓰기 복원으로 되살릴 수 있다).
        for (id in unreadable) addUnreadable(parent, id)
    }

    private fun addUnreadable(parent: LinearLayout, id: String) {
        val context = parent.context
        val area = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        area.addView(TextView(context).apply { setText(R.string.color_pack_unreadable_entry) })
        // 단추 줄은 다른 사전과 같은 꼴로 — 가로 줄에 넣어 폭이 글자에 맞게.
        val actions = LinearLayout(context)
        actions.addView(MaterialButton(context).apply {
            setText(R.string.delete)
            setOnClickListener {
                MaterialAlertDialogBuilder(context).setTitle(R.string.color_pack_unreadable_entry)
                    .setMessage(R.string.color_pack_unreadable_delete)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        runWork {
                            // 지우기 직전에 다시 읽는다 — 그새 읽히면(잠깐의 오류였으면) 지우지 않는다.
                            val deleted = withContext(Dispatchers.IO) { app.colorPackRepository.deleteUnreadable(id) }
                            if (!deleted) toast(getString(R.string.color_pack_unreadable_recovered))
                            refresh()
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        })
        area.addView(actions)
        parent.addView(area)
    }

    private fun addPack(parent: LinearLayout, status: PackStatus) {
        val context = parent.context
        val pack = status.pack
        val area = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        area.addView(MaterialSwitch(context).apply {
            text = getString(R.string.color_pack_entry, pack.name, pack.entries.size)
            isChecked = status.enabled
            setOnCheckedChangeListener { switch, checked ->
                if (busy) {
                    switch.post { switch.setChecked(status.enabled) }
                    return@setOnCheckedChangeListener
                }
                runWork {
                    val repository = app.colorPackRepository
                    withContext(Dispatchers.IO) { repository.setEnabled(pack.id, checked) }
                    refresh()
                }
            }
        })
        val actions = LinearLayout(context)
        actions.addView(MaterialButton(context).apply {
            setText(R.string.color_pack_sources)
            setOnClickListener {
                val caption = TextView(context).apply {
                    text = pack.attribution.ifBlank { pack.name }
                    setTextIsSelectable(true)
                    Linkify.addLinks(this, Linkify.WEB_URLS)
                    val pad = (context.resources.displayMetrics.density * 16).toInt()
                    setPadding(pad, pad, pad, pad)
                }
                MaterialAlertDialogBuilder(context).setTitle(pack.name)
                    .setView(cappedScrollView(context).apply { addView(caption) })
                    .setPositiveButton(R.string.close, null).show()
            }
        })
        if (status.imported) actions.addView(MaterialButton(context).apply {
            setText(R.string.delete)
            setOnClickListener { previewRemoval(pack.id, pack.name) }
        })
        area.addView(actions)
        parent.addView(area)
    }

    private fun importWorkbook(uri: Uri) = runWork {
        val application = app
        val result = withContext(Dispatchers.IO) {
            val file = File.createTempFile("color_dictionary_", ".xlsx", application.cacheDir)
            try {
                val input = requireNotNull(application.contentResolver.openInputStream(uri))
                input.use { from -> file.outputStream().use { to -> from.copyTo(to) } }
                application.colorPackRepository.importWorkbook(file)
            } finally {
                file.delete()
            }
        }
        refresh()
        toast(getString(R.string.color_import_result, result.packs, result.rows, result.ignored))
        if (result.unreadable > 0) toast(getString(R.string.color_import_unreadable_skipped, result.unreadable))
    }

    private fun previewRematch() = runWork {
        val application = app
        val (unreadable, changes) = withContext(Dispatchers.IO) {
            application.colorPackRepository.let { it.hasUnreadable() to it.rematchCandidates() }
        }
        // 읽지 못한 사전이 있으면 다시 맞추기를 하지 않는다 — '다른 색이 없다'와 구분해 까닭을 알린다.
        if (unreadable) {
            toast(getString(R.string.color_memory_rematch_unreadable))
            return@runWork
        }
        if (changes.isEmpty()) {
            toast(getString(R.string.color_memory_rematch_none))
            return@runWork
        }
        val shown = 30
        val lines = changes.take(shown).map {
            getString(R.string.color_memory_rematch_line, it.word,
                com.novelcharacter.app.util.color.ColorValue.format(it.before),
                com.novelcharacter.app.util.color.ColorValue.format(it.after))
        } + if (changes.size > shown) listOf(getString(R.string.color_memory_rematch_more, changes.size - shown)) else emptyList()
        val context = requireContext()
        val body = TextView(context).apply {
            text = lines.joinToString("\n")
            setTextIsSelectable(true)
            val pad = (context.resources.displayMetrics.density * 16).toInt()
            setPadding(pad, pad, pad, pad)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(getString(R.string.color_memory_rematch_title, changes.size))
            .setView(cappedScrollView(context).apply { addView(body) })
            .setPositiveButton(R.string.color_memory_rematch_apply) { _, _ ->
                runWork {
                    val applied = withContext(Dispatchers.IO) { application.colorPackRepository.applyRematch(changes) }
                    toast(if (applied) getString(R.string.color_memory_rematch_done, changes.size) else getString(R.string.color_pack_changed))
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun previewRemoval(id: String, name: String) = runWork {
        val application = app
        val dictionary = withContext(Dispatchers.IO) { application.colorPackRepository.dictionary }
        val impact = application.fieldValueLibraryRepository.colorPackImpact(dictionary, id)
        if (impact.tokenCount == 0) {
            // 기억한 말은 사전을 지워도 색이 남는다 — 바꿀 값이 없으면 '색 코드로 바꾸기'를 묻지 않는다.
            MaterialAlertDialogBuilder(requireContext()).setTitle(name)
                .setMessage(R.string.color_pack_delete_kept)
                .setPositiveButton(R.string.delete) { _, _ ->
                    runWork {
                        withContext(Dispatchers.IO) { application.colorPackRepository.deleteImported(id) }
                        refresh()
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return@runWork
        }
        MaterialAlertDialogBuilder(requireContext()).setTitle(name)
            .setMessage(getString(R.string.color_pack_delete_impact, impact.tokenCount, impact.characterCount))
            .setPositiveButton(R.string.color_pack_freeze_and_delete) { _, _ ->
                runWork {
                    val catalog = withContext(Dispatchers.IO) { application.colorPackRepository.dictionary }
                    val confirmed = application.fieldValueLibraryRepository.preserveColorNamesBeforePackRemoval(catalog, id, impact)
                    if (!confirmed) {
                        toast(getString(R.string.color_pack_changed))
                    } else {
                        withContext(Dispatchers.IO) { application.colorPackRepository.deleteImported(id) }
                        refresh()
                    }
                }
            }
            .setNeutralButton(R.string.color_pack_delete_as_is) { _, _ ->
                runWork {
                    withContext(Dispatchers.IO) { application.colorPackRepository.deleteImported(id) }
                    refresh()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun runWork(task: suspend () -> Unit) {
        if (busy || view == null) return
        busy = true
        importButton?.isEnabled = false
        rematchButton?.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                task()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                android.util.Log.e("ColorPackManage", "Color pack operation failed", failure)
                toast(getString(R.string.color_pack_operation_failed))
            } finally {
                busy = false
                importButton?.isEnabled = true
                rematchButton?.isEnabled = true
            }
        }
    }

    private fun toast(message: String) { context?.let { Toast.makeText(it, message, Toast.LENGTH_LONG).show() } }
}
