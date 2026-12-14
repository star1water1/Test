package com.novelcharacter.app.util.color

import com.novelcharacter.app.util.stringOr
import com.novelcharacter.app.data.model.ColorFieldConfig.Mode
import org.json.JSONArray
import org.json.JSONObject

/** The editor tracks slot identity explicitly. Reordering or deleting a row never implies a rename. */
data class ColorSlotEdits(val renamed: Map<String, String>, val removed: Set<String>) {
    data class ValueChange(val value: String, val renamedCount: Int, val detachedCount: Int)
    data class Preview(
        val edits: ColorSlotEdits,
        val originalSlots: List<String>,
        val renamed: Int,
        val detached: Int,
        val valueSignature: String
    )

    data class Rewrite(val rowKey: String, val before: String, val after: String) {
        fun reversed(): Rewrite = copy(before = after, after = before)
    }

    /** The renames that lead back to the earlier slot names. */
    fun reversedNames(): Map<String, String> = renamed.entries.associate { (before, after) -> after to before }

    fun apply(raw: String): ValueChange {
        var changed = 0
        var detached = 0
        val values = ColorValue.parseList(raw, Mode.SLOTS).map { token ->
            if (token.slot in removed) detached++
            val replacement = renamed[token.slot]
            if (replacement == null) token else {
                changed++
                token.copy(slot = replacement)
            }
        }
        return ValueChange(if (changed == 0) raw else ColorValue.joinList(values, Mode.SLOTS), changed, detached)
    }
}

/** Records explicit slot identities on a default template until its linked worlds catch up. */
object ColorSlotTemplateHistory {
    private const val KEY = "_colorSlotTransitions"
    private data class Transition(val from: List<String>, val to: List<String>, val edits: ColorSlotEdits)

    fun withoutHistory(config: String): String {
        val json = decode(config) ?: return config
        if (!json.has(KEY)) return config
        json.remove(KEY)
        return json.toString()
    }

    fun record(previous: String, next: String, edits: ColorSlotEdits?): String {
        val before = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(previous)
        val after = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(next)
        if (before.mode != Mode.SLOTS || after.mode != Mode.SLOTS) return withoutHistory(next)
        val history = transitions(previous).toMutableList()
        if (before.slots != after.slots || edits != null) {
            val explicit = edits ?: ColorSlotEdits(emptyMap(), before.slots.toSet() - after.slots.toSet())
            history.add(Transition(before.slots, after.slots, explicit))
        }
        if (history.isEmpty()) return withoutHistory(next)
        return (decode(next) ?: JSONObject()).put(KEY, JSONArray().apply {
            for (transition in history) put(JSONObject().apply {
                put("from", JSONArray(transition.from))
                put("to", JSONArray(transition.to))
                put("renamed", JSONObject(transition.edits.renamed))
                put("removed", JSONArray(transition.edits.removed))
            })
        }).toString()
    }

    fun hasChanges(config: String): Boolean = transitions(config).any {
        it.edits.renamed.isNotEmpty() || it.edits.removed.isNotEmpty()
    }

    fun pending(config: String, sourceSlots: List<String>, destinationSlots: List<String>): ColorSlotEdits? {
        if (sourceSlots == destinationSlots) return null
        val history = transitions(config)
        val sourceNames = sourceSlots.toSet()
        val exact = history.indices.filter { history[it].from == sourceSlots }
        val starts = if (exact.isNotEmpty() || sourceNames == destinationSlots.toSet()) exact
            else history.indices.filter { history[it].from.toSet() == sourceNames }
        // If reused names correspond to different mappings, the source slots cannot identify the revision.
        return starts.map { compose(history.subList(it, history.size), sourceSlots, destinationSlots) }
            .distinct().singleOrNull()?.takeIf { it.renamed.isNotEmpty() || it.removed.isNotEmpty() }
    }

    private fun compose(applied: List<Transition>, sourceSlots: List<String>, destinationSlots: List<String>): ColorSlotEdits? {
        if (applied.last().to != destinationSlots || applied.zipWithNext().any { (a, b) -> a.to != b.from }) return null
        val renamed = linkedMapOf<String, String>()
        val detached = linkedSetOf<String>()
        for (original in sourceSlots) {
            var current = original
            for (transition in applied) {
                if (current in transition.edits.removed) {
                    detached.add(original)
                    break
                }
                current = transition.edits.renamed[current] ?: current
            }
            if (original !in detached && current != original && current in destinationSlots) renamed[original] = current
        }
        return ColorSlotEdits(renamed, detached)
    }

    private fun decode(config: String): JSONObject? = runCatching { JSONObject(config) }.getOrNull()

    private fun transitions(config: String): List<Transition> {
        val rows = decode(config)?.optJSONArray(KEY) ?: return emptyList()
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val from = names(row.optJSONArray("from"))
            val to = names(row.optJSONArray("to"))
            val rename = row.optJSONObject("renamed") ?: return@mapNotNull null
            val renamed = rename.keys().asSequence().associateWith { rename.stringOr(it) }
            val removed = names(row.optJSONArray("removed")).toSet()
            if (from.isEmpty() || to.isEmpty() || !from.containsAll(renamed.keys + removed) ||
                !to.containsAll(renamed.values)
            ) return@mapNotNull null
            Transition(from, to, ColorSlotEdits(renamed, removed))
        }
    }

    private fun names(rows: JSONArray?): List<String> = (0 until (rows?.length() ?: 0)).mapNotNull {
        (rows?.opt(it) as? String)?.takeIf(com.novelcharacter.app.data.model.ColorFieldConfig::isValidSlot)
    }
}
