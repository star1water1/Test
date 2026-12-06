package com.novelcharacter.app.data.repository

import android.content.Context
import android.util.AtomicFile
import com.novelcharacter.app.excel.ColorDictionaryWorkbook
import com.novelcharacter.app.util.color.BundledColorPacks
import com.novelcharacter.app.util.color.ColorDictionary
import com.novelcharacter.app.util.color.ColorPack
import com.novelcharacter.app.util.color.ColorPackFile
import com.novelcharacter.app.data.dao.ColorNameMemoryDao
import com.novelcharacter.app.data.model.ColorNameMemory
import com.novelcharacter.app.util.color.ColorNameMemoryBook
import com.novelcharacter.app.util.color.ColorValue
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream

/**
 * 색 묶음(기본 + 들인 것)과 **자동 색 기억**을 든다.
 *
 * [dictionary]는 기억([memoryDao])을 품고 만든다 — 사전이 말에 처음 답한 색을 DB에 남기고, 그 뒤로는 묶음이
 * 바뀌어도 그 색으로 답한다(설계 `docs/color_name_memory_design_2026-12.md`). [memoryDao]가 없으면(시험)
 * 기억 없이 지금 사전으로만 답한다.
 */
class ColorPackRepository(
    context: Context,
    private val memoryDao: ColorNameMemoryDao? = null,
    /** 들인 사전을 두는 곳 — 시험만 바꾼다(앱의 사전을 건드리지 않게). */
    private val folder: File = File(context.applicationContext.filesDir, "color_packs")
) {
    private val assets = context.applicationContext.assets
    private val indexFile = AtomicFile(File(folder, "index.json"))
    val bundled by lazy { assets.open(BundledColorPacks.ASSET).use(ColorPackFile::read) }
    data class PackStatus(val pack: ColorPack, val enabled: Boolean, val imported: Boolean)
    /** @property unreadable 앱에 있는 같은 사전의 파일이 깨져 건드리지 않은 사전의 수. */
    data class ImportSummary(val packs: Int, val rows: Int, val ignored: Int, val unreadable: Int = 0)
    private data class Index(val imported: List<String> = emptyList(), val disabled: Set<String> = emptySet())
    private val validId = Regex("imported-[0-9a-f]{24}")
    private var cachedDictionary: ColorDictionary? = null
    private var cachedUnreadable: List<String> = emptyList()
    private var lastRecheck = 0L
    private var cachedIndex: Index? = null

    val dictionary: ColorDictionary
        @Synchronized get() {
            cachedDictionary?.let { cached ->
                if (!unreadableRecovered()) return cached
                cachedDictionary = null
            }
            // 깨진 사전 파일은 빼고 만든다 — 파일 하나 때문에 색 기능 전체(색 고르기·내보내기의 앱 설정·관리 화면)가
            // 멈추지 않게. 뺀 사전은 [unreadableImportedIds]로 관리 화면이 보여 주고 지울 수 있게 한다.
            val read = readImportedPacks()
            cachedUnreadable = read.unreadableIds
            lastRecheck = System.currentTimeMillis()
            // 읽지 못한 사전이 있는 동안에는 **새로 기억하지 않는다** — 그 사전이 답하던 말을 다른 사전이 대신 답하는데,
            // 그 답을 기억하면 사전을 되살려도 색이 돌아오지 않는다(기억은 처음 답한 색을 지킨다). 기억한 말은 그대로 읽는다.
            return ColorDictionary(bundled + read.packs, memory(), learn = read.unreadableIds.isEmpty())
                .also { cachedDictionary = it }
        }

    /**
     * 읽지 못했던 사전을 다시 읽을 수 있게 되었는가 — 잠깐의 읽기 오류가 앱이 끝날 때까지 남지 않게 다시 확인한다.
     * 사전은 화면마다 자주 묻으므로 몇 초에 한 번만 확인한다.
     */
    private fun unreadableRecovered(): Boolean {
        if (cachedUnreadable.isEmpty()) return false
        val now = System.currentTimeMillis()
        if (now - lastRecheck < RECHECK_MILLIS) return false
        lastRecheck = now
        return cachedUnreadable.any { readImported(it, quiet = true) is Stored.Read }
    }

    /** 읽지 못한 사전이 있는가 — 있으면 사전이 새로 기억하지 않고, 다시 맞추기도 하지 않는다. */
    @Synchronized
    fun hasUnreadable(): Boolean = unreadableImportedIds().isNotEmpty()

    /** 들인 사전 중 파일이 깨졌거나 없어 [dictionary]에서 뺀 것의 식별자 — 관리 화면이 보여 주고 지울 수 있게 한다. */
    @Synchronized
    fun unreadableImportedIds(): List<String> {
        dictionary
        return cachedUnreadable
    }

    /**
     * 읽지 못한 사전 하나를 지운다 — 지우기 **직전에 다시 읽어**, 그새 읽히면(잠깐의 오류였으면) 지우지 않고 false.
     * 멀쩡한 사전을 '깨졌다'는 낡은 판단으로 지우지 않게 한다.
     */
    @Synchronized
    fun deleteUnreadable(id: String): Boolean {
        if (id !in readIndex().imported) return false
        if (readImported(id, quiet = true) is Stored.Read) {
            cachedDictionary = null
            return false
        }
        return deleteImported(id)
    }

    // ── 자동 색 기억 ──

    /** 기억 쓰기는 한 줄로 — 처음 본 말이 화면에서 들어와도 그리기를 막지 않고, 쓰는 순서가 섞이지 않는다. */
    private val memoryWriter by lazy {
        Executors.newSingleThreadExecutor { Thread(it, "color-name-memory").apply { isDaemon = true } }
    }
    @Volatile private var memoryBook: ColorNameMemoryBook? = null

    /** 기억 사본 — 처음 부를 때 DB에서 읽는다(IO 스레드에서 부를 것: [dictionary]와 같다). */
    private fun memory(): ColorNameMemoryBook? {
        val dao = memoryDao ?: return null
        memoryBook?.let { return it }
        synchronized(this) {
            memoryBook?.let { return it }
            val book = ColorNameMemoryBook(loadMemory(dao)) { fresh ->
                memoryWriter.execute {
                    runCatching { dao.insertIfAbsentBlocking(listOf(fresh.toRow())) }
                        .onFailure { android.util.Log.e("ColorPackRepository", "Could not store color memory", it) }
                }
            }
            memoryBook = book
            return book
        }
    }

    /**
     * 사본을 DB와 다시 맞춘다 — 가져오기·초기화처럼 **표를 직접 바꾼 뒤** 부른다. 아직 사본을 만들지 않았으면
     * 할 일이 없다(처음 만들 때 DB를 읽는다). 앞서 줄 선 쓰기가 끝난 뒤에 읽어, 방금 기억한 말이 빠지지 않게 한다.
     */
    fun reloadMemory() {
        val dao = memoryDao ?: return
        val book = memoryBook ?: return
        runCatching { memoryWriter.submit {}.get() }
        // 읽기에 실패하면 사본을 그대로 둔다 — 빈 목록으로 바꾸면 이번 실행 내내 옛 기억이 사라진 듯 보인다.
        val rows = readMemory(dao) ?: return
        book.replaceAll(rows)
    }

    /**
     * 다시 맞추기 후보 — 지금 사전이 기억과 **다르게** 답하는 말. 답하지 못하는 말(묶음을 지운 경우)과 사용자가
     * 엑셀에서 정한 말([ColorNameMemoryBook.USER_SOURCE])은 뺀다 — 사용자가 정한 색을 사전 색으로 되돌리지 않는다.
     */
    data class Rematch(val word: String, val before: Int, val after: Int, val source: String)

    fun rematchCandidates(): List<Rematch> {
        val book = memory() ?: return emptyList()
        // 읽지 못한 사전이 있으면 그 사전이 답하던 말이 다른 색으로 보여 후보가 된다 — 그 색으로 기억을 바꾸지 않는다.
        if (hasUnreadable()) return emptyList()
        val current = dictionary
        return book.snapshot().mapNotNull { remembered ->
            if (remembered.source == ColorNameMemoryBook.USER_SOURCE) return@mapNotNull null
            val live = current.liveNamed(remembered.word) ?: return@mapNotNull null
            if (live.entry.rgb == remembered.rgb) null
            else Rematch(remembered.word, remembered.rgb, live.entry.rgb, live.pack.name)
        }.sortedBy { ColorNameMemoryBook.key(it.word) }
    }

    /**
     * 사용자가 고른 다시 맞추기 — [changes]의 말을 지금 사전의 색으로 기억한다. 화면이 보여 준 목록과 지금 후보가
     * 다르면(그 사이 묶음이 바뀜) 아무것도 바꾸지 않고 false.
     */
    suspend fun applyRematch(changes: List<Rematch>): Boolean {
        val dao = memoryDao ?: return false
        val book = memory() ?: return false
        if (rematchCandidates() != changes) return false
        val now = System.currentTimeMillis()
        val rows = changes.map { ColorNameMemoryBook.Remembered(it.word, it.after, it.source, now) }
        dao.upsertAll(rows.map { it.toRow() })
        book.override(rows)
        return true
    }

    private fun loadMemory(dao: ColorNameMemoryDao): List<ColorNameMemoryBook.Remembered> = readMemory(dao).orEmpty()

    /** DB의 기억 — 읽지 못하면 null(빈 표와 구분한다). */
    private fun readMemory(dao: ColorNameMemoryDao): List<ColorNameMemoryBook.Remembered>? =
        runCatching { dao.getAllBlocking() }
            .onFailure { android.util.Log.e("ColorPackRepository", "Could not read color memory", it) }
            .getOrNull()
            ?.mapNotNull { row ->
                val rgb = ColorValue.exactRgb(row.colorCode) ?: return@mapNotNull null
                ColorNameMemoryBook.Remembered(row.word, rgb, row.source, row.createdAt)
            }

    private fun ColorNameMemoryBook.Remembered.toRow() =
        ColorNameMemory(key, word, ColorValue.format(rgb), source, createdAt)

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
        // 앱에 있는 같은 사전의 파일이 깨졌으면 건드리지 않고 센다 — 못 읽은 색을 덮어 잃지 않게(엑셀 병합과 같다).
        // 파일이 아예 없는 사전은 잃을 색이 없으므로 들인다.
        var unreadable = 0
        val rows = mergePacks(source.packs, skipUnreadable = true) { unreadable++ }
        return ImportSummary(source.packs.size, rows, source.invalidRows, unreadable)
    }

    /** 들인 사전들 — 들인 차례대로(엑셀 '색 사전' 시트가 싣는 것, 설계 color_pack_backup 2장). 깨진 파일은 뺀다. */
    fun importedPacks(): List<ColorPack> = readImportedPacks().packs

    /** 들인 사전 읽기의 결과 — 읽은 사전, 파일이 깨진 사전, 목록에만 있고 파일이 없는 사전. */
    data class ImportedRead(val packs: List<ColorPack>, val brokenIds: List<String>, val missingIds: List<String> = emptyList()) {
        /** 읽지 못한 사전 전부(깨진 것 + 파일이 없는 것) — 들인 차례대로. */
        val unreadableIds: List<String> get() = (brokenIds + missingIds)
    }

    /**
     * 들인 사전을 **파일 하나씩** 읽는다 — 깨진 파일 하나가 나머지까지 막지 않게(엑셀 백업·복원이 쓴다).
     * 읽지 못한 사전은 [ImportedRead.unreadableIds]로 돌려줘, 부르는 쪽이 사용자에게 알린다.
     */
    @Synchronized
    fun readImportedPacks(): ImportedRead {
        val ids = readIndex().imported
        val packs = ArrayList<ColorPack>()
        val broken = ArrayList<String>()
        val missing = ArrayList<String>()
        for (id in ids) {
            when (val stored = readImported(id)) {
                is Stored.Read -> packs.add(stored.pack)
                Stored.Broken -> broken.add(id)
                Stored.Missing -> missing.add(id)
            }
        }
        return ImportedRead(packs, broken, missing)
    }

    /** 들인 사전 파일의 상태 — 읽음, 파일이 없음(목록만 남음), 깨짐. */
    private sealed interface Stored {
        data class Read(val pack: ColorPack) : Stored
        data object Missing : Stored
        data object Broken : Stored
    }

    /** @param quiet 다시 확인할 때 — 같은 실패를 되풀이해 기록하지 않는다. */
    private fun readImported(id: String, quiet: Boolean = false): Stored {
        val input = try {
            importedFile(id).openRead()
        } catch (e: java.io.FileNotFoundException) {
            if (!quiet) android.util.Log.w("ColorPackRepository", "Imported color pack $id has no file", e)
            return Stored.Missing
        }
        return try {
            Stored.Read(input.use(ColorPackFile::read).single())
        } catch (e: Exception) {
            if (!quiet) android.util.Log.w("ColorPackRepository", "Could not read imported color pack $id", e)
            Stored.Broken
        }
    }

    /**
     * 사전들을 **합친다** — 같은 사전이 있으면 색을 더하고(겹치는 색은 하나로), 없으면 새로 들인다.
     * '사전 가져오기'와 엑셀 가져오기(병합)가 같이 쓴다. 더한 색의 수를 돌려준다.
     *
     * 같은 사전의 파일이 깨져 읽히지 않으면 — [skipUnreadable]이 거짓이면 던지고(종전과 같다), 참이면 그 사전은
     * 건드리지 않고 넘긴다(못 읽은 색을 병합이 덮어 잃지 않게). 엑셀 가져오기는 넘기고 따로 알린다.
     */
    fun mergePacks(
        packs: List<ColorPack>,
        skipUnreadable: Boolean = false,
        /** 깨진 파일이라 넘긴 사전마다 불린다([skipUnreadable]일 때). */
        onSkipped: (String) -> Unit = {}
    ): Int = synchronized(this) {
        val current = readIndex()
        val ids = current.imported.toMutableList()
        var rows = 0
        // An existing pack can be committed before a later pack or the index fails to write.
        cachedDictionary = null
        for (entry in packs) {
            val target = importedFile(entry.id)
            // 파일이 아예 없는 사전(목록만 남음)은 잃을 색이 없으므로 새로 쓴다.
            val existing = if (entry.id !in ids) null
                else if (skipUnreadable) when (val stored = readImported(entry.id)) {
                    is Stored.Read -> stored.pack
                    Stored.Missing -> null
                    Stored.Broken -> { onSkipped(entry.id); continue }
                }
                else try {
                    target.openRead()
                } catch (e: java.io.FileNotFoundException) {
                    null
                }?.use(ColorPackFile::read)?.single()
            val merged = if (existing == null) entry else combine(existing, entry)
            if (merged != existing) atomicWrite(target) { ColorPackFile.write(it, listOf(merged)) }
            rows += merged.entries.size - (existing?.entries?.size ?: 0)
            if (entry.id !in ids) ids.add(entry.id)
        }
        if (ids != current.imported) writeIndex(current.copy(imported = ids))
        rows
    }

    /**
     * 들인 사전을 [packs]로 **바꾼다**(엑셀 가져오기의 덮어쓰기) — 같은 사전은 파일의 색 그대로, 파일에 없는
     * 들인 사전은 지운다. 기본 사전은 건드리지 않는다. 지운 사전의 켜고 끔도 지운다([deleteImported]와 같다).
     *
     * @param mergeIds 파일에서 행 일부를 읽지 못한 사전 — 바꾸지 않고 색을 더하기만 하며, 파일에 없어도 지우지 않는다.
     * @param deleteMissing 거짓이면 파일에 없는 사전을 지우지 않는다(시트가 비었거나 어느 사전인지 모를 행이 있을 때).
     * @return 지운 사전의 수.
     */
    fun replacePacks(
        packs: List<ColorPack>,
        mergeIds: Set<String> = emptySet(),
        deleteMissing: Boolean = true
    ): Int = synchronized(this) {
        val current = readIndex()
        cachedDictionary = null
        for (pack in packs) {
            val target = importedFile(pack.id)
            val stored = if (pack.id in current.imported) readImported(pack.id) else Stored.Missing
            val existing = (stored as? Stored.Read)?.pack
            // 깨진 파일 — 바꿀 사전이면 파일의 것으로 되살리고, 더하기만 할 사전이면 건드리지 않는다(못 읽은 색을 잃지 않게).
            // 파일이 아예 없으면 잃을 색이 없으므로 어느 쪽이든 쓴다.
            if (stored == Stored.Broken && pack.id in mergeIds) continue
            val next = if (existing != null && pack.id in mergeIds) combine(existing, pack) else pack
            if (existing != next) atomicWrite(target) { ColorPackFile.write(it, listOf(next)) }
        }
        val keep = packs.map { it.id }
        val gone = if (!deleteMissing) emptyList() else current.imported.filter { it !in keep && it !in mergeIds }
        // 새 목록을 먼저 쓴다 — 파일을 먼저 지우면 목록 쓰기가 실패했을 때 없는 파일을 가리킨다.
        // 남는 것 = 지우지 않는 옛 사전(제 차례 그대로) + 새로 든 사전.
        val goneSet = gone.toSet()
        writeIndex(current.copy(
            imported = (current.imported.filter { it !in goneSet } + keep).distinct(),
            disabled = current.disabled - goneSet
        ))
        for (id in gone) importedFile(id).delete()
        gone.size
    }

    /** 같은 사전 둘을 합친다 — 색을 더하고(겹치는 색은 하나로) 출처 줄도 합친다. */
    private fun combine(existing: ColorPack, incoming: ColorPack): ColorPack = existing.copy(
        attribution = (existing.attribution.lines() + incoming.attribution.lines())
            .filter(String::isNotBlank).distinct().joinToString("\n"),
        entries = (existing.entries + incoming.entries).distinct()
    )

    /** 꺼 둔 사전(지금 있는 것만) — '앱 설정' 시트가 싣는다. */
    @Synchronized
    fun disabledIds(): Set<String> = readIndex().disabled.intersect(dictionary.packs.mapTo(hashSetOf()) { it.id })

    /**
     * 꺼 둘 사전을 통째로 정한다 — 지금 없는 사전은 버린다. 파일이 깨져 읽지 못하는 사전은 이름을 몰라 정할 수
     * 없으므로 켜고 끔을 그대로 둔다(되살렸을 때 예전처럼 꺼져 있게).
     */
    @Synchronized
    fun setDisabled(ids: Set<String>) {
        val known = dictionary.packs.mapTo(hashSetOf()) { it.id }
        val current = readIndex()
        val keep = current.disabled.intersect(cachedUnreadable.toSet())
        writeIndex(current.copy(disabled = ids.intersect(known) + keep))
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

/** 읽지 못했던 사전 파일을 다시 확인하는 간격 — [ColorPackRepository.dictionary]는 화면마다 자주 불린다. */
private const val RECHECK_MILLIS = 5_000L
