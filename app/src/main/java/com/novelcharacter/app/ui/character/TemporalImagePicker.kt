package com.novelcharacter.app.ui.character

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.databinding.DialogTemporalImagePickerBinding
import com.novelcharacter.app.databinding.ItemTemporalImageBinding
import com.novelcharacter.app.util.ImagePathMatch
import com.novelcharacter.app.util.loadCharacterThumbnail
import kotlinx.coroutines.launch

/** Chooses one of the character's current or previously recorded images. The host receives the path on its channel. */
internal class TemporalImagePicker : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val view = DialogTemporalImagePickerBinding.inflate(layoutInflater)
        val selected = args.getString(SELECTED)
        view.imageChoices.layoutManager = GridLayoutManager(requireContext(), COLUMNS)
        val repository = TemporalRecordRepository((requireContext().applicationContext as NovelCharacterApp).database)
        lifecycleScope.launch {
            val images = repository.imageChoices(args.getLong(CHARACTER))
            view.imageChoicesEmpty.isVisible = images.isEmpty()
            view.imageChoices.adapter = Choices(images, selected)
        }
        return MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.temporal_image_choose)
            .setView(view.root).setNegativeButton(R.string.cancel, null).create()
    }

    private inner class Choices(private val paths: List<String>, private val selected: String?) : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = paths.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemTemporalImageBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val path = paths[position]
            val chosen = ImagePathMatch.same(path, selected)
            val label = getString(R.string.temporal_image_choice, position + 1, paths.size)
            holder.views.temporalImage.loadCharacterThumbnail(path, lifecycleScope, THUMBNAIL_PX) {
                holder.bindingAdapterPosition == position
            }
            holder.views.root.contentDescription = if (chosen) getString(R.string.temporal_image_choice_selected, label) else label
            holder.views.temporalImageSelected.isVisible = chosen
            holder.views.root.setOnClickListener {
                parentFragmentManager.setFragmentResult(requireNotNull(requireArguments().getString(CHANNEL)),
                    bundleOf(RESULT_PATH to path))
                dismissAllowingStateLoss()
            }
        }
    }

    private class Holder(val views: ItemTemporalImageBinding) : RecyclerView.ViewHolder(views.root)

    companion object {
        const val RESULT_PATH = "path"
        const val TAG = "temporalImagePicker"
        private const val CHARACTER = "character"
        private const val SELECTED = "selected"
        private const val CHANNEL = "channel"
        private const val COLUMNS = 3
        private const val THUMBNAIL_PX = 256

        fun open(manager: FragmentManager, characterId: Long, selected: String, channel: String) {
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
            TemporalImagePicker().apply {
                arguments = bundleOf(CHARACTER to characterId, SELECTED to selected, CHANNEL to channel)
            }.showNow(manager, TAG)
        }
    }
}
