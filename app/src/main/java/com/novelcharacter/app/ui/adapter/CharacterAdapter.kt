package com.novelcharacter.app.ui.adapter

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.util.LruCache
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.databinding.ItemCharacterBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CharacterAdapter(
    private val coroutineScope: CoroutineScope,
    private val onClick: (Character) -> Unit,
    private val onEditClick: (Character) -> Unit,
    private val onDeleteClick: (Character) -> Unit,
    private val onPinClick: ((Character) -> Unit)? = null,
    /** 카드 롱프레스(일반 탐색 모드 한정) — 선택 모드 진입 가속기. 이미지 포함 카드 전체에 적용. 반환값 = 이벤트 소비 여부. */
    private val onLongClick: ((Character) -> Boolean)? = null
) : ReorderableListAdapter<Character, CharacterAdapter.CharacterViewHolder>(CharacterDiffCallback()) {

    override fun idOf(item: Character): Long = item.id

    private var isSelectionMode = false
    private var selectedIds = setOf<Long>()
    private var colorDots: Map<Long, List<com.novelcharacter.app.ui.character.CharacterViewModel.ColorDot>> = emptyMap()

    fun setColorDots(dots: Map<Long, List<com.novelcharacter.app.ui.character.CharacterViewModel.ColorDot>>) {
        val previous = colorDots
        if (dots == previous) return
        colorDots = dots
        for (position in 0 until itemCount) {
            val id = itemAt(position).id
            if (dots[id] != previous[id]) notifyItemChanged(position, COLOR_DOTS)
        }
    }

    // Thumbnail cache - max 20MB
    private val thumbnailCache: LruCache<String, Bitmap> = run {
        val maxMemory = (Runtime.getRuntime().maxMemory() / 1024).toInt()
        val cacheSize = maxMemory / 8  // Use 1/8th of available memory
        object : LruCache<String, Bitmap>(cacheSize.coerceIn(1024, 20 * 1024)) {
            override fun sizeOf(key: String, bitmap: Bitmap): Int {
                return bitmap.byteCount / 1024
            }
        }
    }

    /**
     * 이 화면 진입의 랜덤 시드(B-103 D3). **화면이 소유하고 어댑터는 들고만 있는다** —
     * 같은 시드가 유지되는 동안 스크롤 재바인드·검색·필터·정렬에 그림이 튀지 않고,
     * [refreshRandomImages]로 새 시드를 받으면 전 목록이 한 번에 다시 뽑힌다.
     *
     * **prefs를 쓰던 종전 방식을 대신한다** — 목록 진입마다 전량 읽기(`loadAll`)와
     * bind마다의 쓰기가 사라져 쓰기가 0이 됐다(P2-1이 걸었던 제약을 그대로 지킨다).
     */
    private var imageSeed: Long = com.novelcharacter.app.util.CharacterRepresentativeImage.newSeed()

    /** 캐릭터 이미지 표시를 랜덤으로 재설정 (화면 진입 1회 호출) */
    fun refreshRandomImages() {
        imageSeed = com.novelcharacter.app.util.CharacterRepresentativeImage.newSeed()
    }

    /**
     * 대표 추첨의 가중치 — 캐릭터 id → 그 캐릭터의 무게표 (B-104 소비처 ⓑ).
     *
     * **시드와 함께 갈린다.** 무게만 바꾸면 같은 시드가 다른 그림을 골라 목록이 손대지 않았는데
     * 움직인다 — B-103이 없앤 *"화면마다 다른 그림"*의 축소판이다. 그래서 무게가 실제로
     * 바뀔 때 **시드도 함께 새로 뽑아** 진입 1회 재추첨과 같은 한 번의 갱신으로 만든다.
     */
    private var representativeWeights: Map<Long, com.novelcharacter.app.util.RepresentativeWeighting.Weights> = emptyMap()

    fun setRepresentativeWeights(
        weights: Map<Long, com.novelcharacter.app.util.RepresentativeWeighting.Weights>
    ) {
        if (weights == representativeWeights) return
        representativeWeights = weights
        refreshRandomImages()
        notifyItemRangeChanged(0, itemCount)
    }

    fun setSelectionMode(enabled: Boolean) {
        isSelectionMode = enabled
        notifyItemRangeChanged(0, itemCount)
    }

    fun setSelectedIds(ids: Set<Long>) {
        selectedIds = ids
        notifyItemRangeChanged(0, itemCount)
    }

    /**
     * Batch reset: clears selection mode and selected IDs in a single notify.
     */
    fun resetState() {
        isSelectionMode = false
        selectedIds = emptySet()
        notifyItemRangeChanged(0, itemCount)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CharacterViewHolder {
        val binding = ItemCharacterBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return CharacterViewHolder(binding)
    }

    override fun onBindViewHolder(holder: CharacterViewHolder, position: Int) {
        holder.bind(itemAt(position))
    }

    override fun onBindViewHolder(holder: CharacterViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == COLOR_DOTS }) holder.bindColorDots(itemAt(position).id)
        else super.onBindViewHolder(holder, position, payloads)
    }

    override fun onViewRecycled(holder: CharacterViewHolder) {
        super.onViewRecycled(holder)
        holder.cancelLoad()
        holder.binding.characterImage.setImageDrawable(null)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        thumbnailCache.evictAll()
    }

    private var showAnotherName = false

    fun setShowAnotherName(show: Boolean) {
        showAnotherName = show
        notifyItemRangeChanged(0, itemCount)
    }

    @SuppressLint("ClickableViewAccessibility")
    inner class CharacterViewHolder(
        val binding: ItemCharacterBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private var loadJob: Job? = null

        // 카드의 기본 배경 ColorStateList — 선택 해제 시 이 값으로 되돌린다. 이전 코드는 root.setBackgroundColor(0)로
        // MaterialCardView의 모양 배경(둥근 모서리·엘리베이션)을 투명 ColorDrawable로 덮어 카드 모양을 망가뜨렸다.
        private val defaultCardColor = binding.root.cardBackgroundColor

        fun cancelLoad() {
            loadJob?.cancel()
            loadJob = null
        }

        fun bind(character: Character) {
            bindColorDots(character.id)
            binding.characterName.text = if (character.isPinned) {
                binding.root.context.getString(R.string.pinned_name_format, character.name)
            } else {
                character.name
            }

            // 이미지 설명은 그 캐릭터의 이름이다 — XML 기본값(@string/character_name = "이름")이 남으면
            // TalkBack이 모든 카드를 똑같이 "이름"으로 읽는다.
            binding.characterImage.contentDescription = character.name

            // anotherName subtitle (aliases joined)
            if (showAnotherName && character.aliases.isNotEmpty()) {
                binding.characterSubName.text = character.aliases.joinToString(", ")
                binding.characterSubName.visibility = View.VISIBLE
            } else {
                binding.characterSubName.visibility = View.GONE
            }

            // Drag handle visibility
            binding.dragHandle.visibility = if (isReorderMode()) View.VISIBLE else View.GONE
            // More button visibility
            binding.btnMore.setImageResource(R.drawable.ic_more_vert)
            binding.btnMore.visibility = if (isReorderMode() || isSelectionMode) View.GONE else View.VISIBLE

            if (isReorderMode()) {
                binding.dragHandle.setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        itemTouchHelper?.startDrag(this)
                    }
                    false
                }
                // Reorder mode: slight visual change, disable normal interactions
                binding.selectionCheck.visibility = View.GONE
                binding.root.alpha = 0.9f
                binding.root.setCardBackgroundColor(defaultCardColor)
                binding.root.setOnClickListener(null)
                binding.root.setOnLongClickListener(null)
                binding.root.isClickable = false
                binding.root.isLongClickable = false
            } else {
                binding.dragHandle.setOnTouchListener(null)
                // Selection indicator — 선택 카드엔 카드 배경 틴트 + 체크 배지, 미선택은 딤(alpha)만.
                // setCardBackgroundColor를 써야 카드 모양이 유지된다(setBackgroundColor는 모양 배경을 덮음).
                val selected = isSelectionMode && selectedIds.contains(character.id)
                binding.selectionCheck.visibility = if (selected) View.VISIBLE else View.GONE
                when {
                    selected -> {
                        binding.root.alpha = 1.0f
                        binding.root.setCardBackgroundColor(binding.root.context.getColor(R.color.primary_light))
                    }
                    isSelectionMode -> {
                        binding.root.alpha = 0.5f
                        binding.root.setCardBackgroundColor(defaultCardColor)
                    }
                    else -> {
                        binding.root.alpha = 1.0f
                        binding.root.setCardBackgroundColor(defaultCardColor)
                    }
                }

                binding.root.setOnClickListener { onClick(character) }
                // 선택 모드가 아닐 때만 롱프레스 = 선택 모드 진입(보조). 선택 모드에선 탭이 토글이므로 롱프레스 비활성.
                if (!isSelectionMode && onLongClick != null) {
                    binding.root.setOnLongClickListener { onLongClick.invoke(character) }
                    binding.root.isLongClickable = true
                } else {
                    binding.root.setOnLongClickListener(null)
                    binding.root.isLongClickable = false
                }
            }

            // More button popup menu
            binding.btnMore.setOnClickListener { view ->
                val popup = PopupMenu(view.context, view)
                // Pin/Unpin: search results do NOT reorder by pinned (search has its own ranking)
                // List views sort pinned items first via DAO query
                val pinLabel = if (character.isPinned) R.string.unpin else R.string.pin
                popup.menu.add(0, 3, 0, pinLabel)
                popup.menu.add(0, 1, 1, R.string.menu_edit)
                popup.menu.add(0, 2, 2, R.string.menu_delete)
                popup.setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        3 -> { onPinClick?.invoke(character); true }
                        1 -> { onEditClick(character); true }
                        2 -> { onDeleteClick(character); true }
                        else -> false
                    }
                }
                popup.show()
            }

            // 이미지 파싱 → 배지 + 클릭 + 로드
            val paths: List<String> = try {
                gson.fromJson(character.imagePaths, imagePathsType) ?: emptyList()
            } catch (e: Exception) {
                emptyList()
            }
            // 대표가 지정돼 있으면 언제나 그 장, 아니면 시드 랜덤 (B-103 D2·D4).
            // 기준 이미지 축이 있으면 그 랜덤이 **점수 가중**이다 (B-104 ⓑ · 설계 13-5).
            val pick = com.novelcharacter.app.util.CharacterRepresentativeImage.pickFrom(
                paths, character.representativeImagePath, imageSeed, character.id,
                representativeWeights[character.id]
            )
            val idx = pick.index.coerceAtLeast(0)

            // 이미지 개수 배지
            if (paths.size > 1) {
                binding.imageCountBadge.text = "${(idx % paths.size) + 1}/${paths.size}"
                binding.imageCountBadge.visibility = View.VISIBLE
            } else {
                binding.imageCountBadge.visibility = View.GONE
            }

            // 이미지 영역: 탭 → 상세(카드 탭과 동일), 롱프레스 → 일괄편집 진입(카드 전체와 동일).
            // 이미지가 셀 대부분을 차지하므로 롱프레스를 뷰어가 가로채면 '롱프레스=다중선택'이 안 먹는다
            // → 리스트에선 롱프레스를 다중선택에 양보하고, 이미지 뷰어는 상세화면(이미지 탭)에서 연다.
            // reorder/selection mode에서는 비활성.
            if (!isReorderMode() && !isSelectionMode) {
                binding.characterImage.setOnClickListener { onClick(character) }
                if (onLongClick != null) {
                    binding.characterImage.setOnLongClickListener { onLongClick.invoke(character) }
                    binding.characterImage.isLongClickable = true
                } else {
                    binding.characterImage.setOnLongClickListener(null)
                    binding.characterImage.isLongClickable = false
                }
            } else {
                binding.characterImage.setOnClickListener(null)
                binding.characterImage.isClickable = false
                binding.characterImage.setOnLongClickListener(null)
                binding.characterImage.isLongClickable = false
            }

            loadCharacterImage(character, paths, idx)
        }

        fun bindColorDots(characterId: Long) {
            val row = binding.characterColorDots
            row.removeAllViews()
            val dots = colorDots[characterId].orEmpty()
            row.visibility = if (dots.isEmpty()) View.GONE else View.VISIBLE
            val density = row.resources.displayMetrics.density
            val size = (9 * density).toInt()
            for ((name, value) in dots) {
                row.addView(View(row.context).apply {
                    background = com.novelcharacter.app.ui.character.ColorSwatchDrawable.of(row.context, value)
                        ?.apply { shape = android.graphics.drawable.GradientDrawable.OVAL }
                    contentDescription = name + " · " + value.raw
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                }, android.widget.LinearLayout.LayoutParams(size, size).apply { marginEnd = (4 * density).toInt() })
            }
        }

        private fun loadCharacterImage(character: Character, paths: List<String>, idx: Int) {
            loadJob?.cancel()
            binding.characterImage.setImageResource(R.drawable.ic_character_placeholder)

            if (paths.isNotEmpty()) {
                val path = paths[idx % paths.size]
                // Check cache first
                val cached = thumbnailCache.get(path)
                if (cached != null) {
                    binding.characterImage.setImageBitmap(cached)
                    return
                }

                val boundPath = path
                loadJob = coroutineScope.launch {
                    val bitmap = withContext(Dispatchers.IO) {
                        com.novelcharacter.app.util.CharacterImageLoader.decodeThumbnail(boundPath, binding.root.context.filesDir, 256)
                    }
                    if (bitmap != null) {
                        thumbnailCache.put(boundPath, bitmap)
                        // Only set if this ViewHolder still shows the same character
                        val pos = bindingAdapterPosition
                        if (pos != RecyclerView.NO_POSITION) {
                            val currentPaths: List<String> = try {
                                gson.fromJson(itemAt(pos).imagePaths, imagePathsType) ?: emptyList()
                            } catch (e: Exception) {
                                // List may have been updated between position check and getItem
                                emptyList()
                            }
                            if (currentPaths.isNotEmpty() && boundPath in currentPaths) {
                                binding.characterImage.setImageBitmap(bitmap)
                            }
                        }
                    }
                }
            }
        }

    }

    class CharacterDiffCallback : DiffUtil.ItemCallback<Character>() {
        override fun areItemsTheSame(oldItem: Character, newItem: Character) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Character, newItem: Character) = oldItem == newItem
    }

    companion object {
        private const val COLOR_DOTS = "color_dots"
        private val gson = Gson()
        private val imagePathsType = object : TypeToken<List<String>>() {}.type
    }
}
