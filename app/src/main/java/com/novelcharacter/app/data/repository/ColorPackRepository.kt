package com.novelcharacter.app.data.repository

import android.content.Context
import android.util.AtomicFile
import com.novelcharacter.app.excel.ColorDictionaryWorkbook
import com.novelcharacter.app.util.color.BundledColorPacks
import com.novelcharacter.app.util.color.ColorDictionary
import com.novelcharacter.app.util.color.ColorPack
import com.novelcharacter.app.util.color.ColorPackFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream

class ColorPackRepository(context: Context) {
    private val assets = context.applicationContext.assets
    private val folder = File(context.applicationContext.filesDir, "color_packs")
    private val indexFile = AtomicFile(File(folder, "index.json"))
    val bundled by lazy { assets.open(BundledColorPacks.ASSET).use(ColorPackFile::read) }
    data class PackStatus(val pack: ColorPack, val enabled: Boolean, val imported: Boolean)
    data class ImportSummary(val packs: Int, val rows: Int, val ignored: Int)
    private data class Index(val imported: List<String> = emptyList(), val disabled: Set<String> = emptySet())
    private val validId = Regex("imported-[0-9a-f]{24}")
    private var cachedDictionary: ColorDictionary? = null
    private var cachedIndex: Index? = null

    val dictionary: ColorDictionary
        @Synchronized get() {
            cachedDictionary?.let { return it }
            val packs = readIndex().imported.map { id -> importedFile(id).openRead().use(ColorPackFile::read).single() }
            return ColorDictionary(bundled + packs).also { cachedDictionary = it }
        }

    @Synchronized
    fun statuses(): List<PackStatus> {
        val index = readIndex()
        return dictionary.packs.map { PackStatus(it, it.id !in index.disabled, it.id in index.imported) }
    }

    @Synchronized
    fun eligibleIds(configured: List<String>?): Set<String> {
        val index = readIndex()
        val all = dictionary.packs.mapTo(hashSetOf()) { it.id }
        return (configured?.toSet() ?: bundled.mapTo(hashSetOf()) { it.id })
            .intersect(all).minus(index.disabled)
    }

    fun importWorkbook(file: File): ImportSummary {
        val source = ColorDictionaryWorkbook.read(file)
        return synchronized(this) {
            val current = readIndex()
            val ids = current.imported.toMutableList()
            var rows = 0
            // An existing pack can be committed before a later pack or the index fails to write.
            cachedDictionary = null
            for (entry in source.packs) {
                val target = importedFile(entry.id)
                val existing = if (entry.id in ids) target.openRead().use(ColorPackFile::read).single() else null
                val merged = if (existing == null) entry else existing.copy(
                    attribution = (existing.attribution.lines() + entry.attribution.lines())
                        .filter(String::isNotBlank).distinct().joinToString("\n"),
                    entries = (existing.entries + entry.entries).distinct()
                )
                atomicWrite(target) { ColorPackFile.write(it, listOf(merged)) }
                rows += merged.entries.size - (existing?.entries?.size ?: 0)
                if (entry.id !in ids) ids.add(entry.id)
            }
            writeIndex(current.copy(imported = ids))
            ImportSummary(source.packs.size, rows, source.invalidRows)
        }
    }

    @Synchronized
    fun setEnabled(id: String, enabled: Boolean) {
        val current = readIndex()
        if (dictionary.packs.none { it.id == id }) return
        writeIndex(current.copy(disabled = if (enabled) current.disabled - id else current.disabled + id))
    }

    @Synchronized
    fun deleteImported(id: String): Boolean {
        val current = readIndex()
        if (id !in current.imported) return false
        writeIndex(current.copy(imported = current.imported - id, disabled = current.disabled - id))
        importedFile(id).delete()
        cachedDictionary = null
        return true
    }

    private fun importedFile(id: String): AtomicFile {
        require(validId.matches(id))
        return AtomicFile(File(folder, id + ".tsv.gz"))
    }

    private fun readIndex(): Index {
        cachedIndex?.let { return it }
        if (!indexFile.baseFile.exists()) return Index().also { cachedIndex = it }
        val root = JSONObject(indexFile.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
        fun values(key: String): List<String> {
            val list = root.optJSONArray(key) ?: return emptyList()
            return (0 until list.length()).mapNotNull { list.opt(it) as? String }.distinct()
        }
        return Index(values("imported").filter(validId::matches), values("disabled").toSet()).also { cachedIndex = it }
    }

    private fun writeIndex(index: Index) {
        val encoded = JSONObject().put("imported", JSONArray(index.imported))
            .put("disabled", JSONArray(index.disabled.toList())).toString()
        atomicWrite(indexFile) { it.write(encoded.toByteArray(Charsets.UTF_8)) }
        cachedIndex = index
    }

    private fun atomicWrite(file: AtomicFile, body: (OutputStream) -> Unit) {
        val stream = file.startWrite()
        try {
            body(object : FilterOutputStream(stream) {
                // The gzip writer finishes its trailer before AtomicFile fsyncs the file.
                override fun close() = flush()
                override fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)
            })
            file.finishWrite(stream)
        } catch (failure: Throwable) {
            file.failWrite(stream)
            throw failure
        }
    }
}
