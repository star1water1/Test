package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig

/** One draft per visible target. A draft exists only after a selection or a name change. */
class ColorPickerState(raw: String, val config: ColorFieldConfig) {
    data class Target(val slot: String?, val originalIndex: Int?, val original: String)
    data class Draft(val raw: String, val name: String? = null)
    data class Applied(val raw: String, val names: Map<String, String>)

    private val stored = ColorValue.parseList(raw, config.mode)
    val targets: List<Target> = when (config.mode) {
        ColorFieldConfig.Mode.SINGLE -> listOf(Target(null, stored.indices.firstOrNull(), stored.firstOrNull()?.raw.orEmpty()))
        ColorFieldConfig.Mode.LIST -> stored.mapIndexed { index, token -> Target(null, index, token.raw) } + Target(null, null, "")
        ColorFieldConfig.Mode.SLOTS -> {
            val assigned = HashSet<Int>()
            val configured = config.slots.map { name ->
                val index = stored.indexOfFirst { it.slot == name }.takeIf { it >= 0 }
                if (index != null) assigned.add(index)
                Target(name, index, index?.let { stored[it].raw }.orEmpty())
            }
            val unassigned = stored.mapIndexedNotNull { index, token ->
                if (index in assigned) null else Target(token.slot, index, token.raw)
            }
            (configured + unassigned).ifEmpty { listOf(Target(null, null, "")) }
        }
    }

    val drafts = LinkedHashMap<Int, Draft>()
    val approximateIntent = HashMap<Int, String>()
    fun current(index: Int): String = drafts[index]?.raw ?: targets[index].original

    fun select(index: Int, raw: String, resolved: ColorValue) {
        if (resolved is ColorValue.Approximate) approximateIntent[index] = raw
        val exact = (resolved as? ColorValue.Exact)?.rgb
        val value = exact?.let { ColorValue.format(it) } ?: raw.trim()
        val name = drafts[index]?.takeIf { it.raw == value }?.name
        val original = targets[index].original
        val unchanged = if (exact == null) value == original else ColorValue.exactRgb(original) == exact
        if (unchanged && name == null) drafts.remove(index)
        else drafts[index] = Draft(value, name)
    }

    fun name(index: Int, label: String) {
        val current = current(index)
        if (ColorValue.exactRgb(current) == null) return
        drafts[index] = Draft(current, label.trim())
    }

    fun availableSlotsFor(index: Int): List<Int> {
        if (config.mode != ColorFieldConfig.Mode.SLOTS || index < config.slots.size ||
            targets[index].originalIndex == null || current(index).isBlank()
        ) return emptyList()
        return config.slots.indices.filter { current(it).isBlank() }
    }

    fun assignSlot(from: Int, to: Int) {
        if (to !in availableSlotsFor(from)) return
        drafts[to] = drafts[from] ?: Draft(current(from))
        drafts[from] = Draft("")
        approximateIntent.remove(from)?.let { approximateIntent[to] = it }
    }

    fun apply(): Applied {
        val values = stored.toMutableList()
        val names = LinkedHashMap<String, String>()
        for ((index, draft) in drafts.toSortedMap()) {
            val target = targets[index]
            val token = ColorValue.Token(target.slot, draft.raw)
            val originalIndex = target.originalIndex
            if (originalIndex == null) values.add(token) else values[originalIndex] = token
            val name = draft.name
            val rgb = ColorValue.exactRgb(draft.raw)
            if (name != null && rgb != null) names[ColorValue.format(rgb)] = name
        }
        return Applied(ColorValue.joinList(values.filter { it.raw.isNotBlank() }, config.mode), names)
    }
}
