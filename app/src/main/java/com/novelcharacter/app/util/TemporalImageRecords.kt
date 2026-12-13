package com.novelcharacter.app.util

import androidx.room.withTransaction
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.repository.TemporalJournal

/**
 * The image files that dated records show.
 *
 * A past image can outlive its place in the character's current list, so every decision about a file's use, removal
 * or backup asks here as well. The app identifies an image by its path: whoever moves a file calls [followRenames].
 */
internal object TemporalImageRecords {
    /** Canonical path to the number of retained records, withdrawn ones included, that show it for a living character. */
    suspend fun liveUses(db: AppDatabase): Map<String, Int> = db.temporalRecordDao().liveImageUses()
        .groupingBy { ImagePathMatch.canonical(it.path) }.fold(0) { total, use -> total + use.recordCount }

    suspend fun livePaths(db: AppDatabase): Set<String> = db.temporalRecordDao().liveImageUses().mapTo(hashSetOf()) { it.path }

    /** Files that deleted characters' records need again if [include] accepts the trash entry holding them. */
    suspend fun trashedPaths(db: AppDatabase, include: (snapshotId: Long) -> Boolean = { true }): Set<String> =
        db.temporalRecordDao().trashedImages().filter { include(it.snapshotId) }.mapTo(hashSetOf()) { it.path }

    /** Moves records along with their files. The fact is unchanged, so revisions stay as they are. */
    suspend fun followRenames(db: AppDatabase, renames: Map<String, String>): Int {
        if (renames.isEmpty()) return 0
        return db.withTransaction {
            val dao = db.temporalRecordDao()
            val byCanonicalPath = renames.entries.associate { ImagePathMatch.canonical(it.key) to it.value }
            fun moved(path: String) = renames[path] ?: byCanonicalPath[ImagePathMatch.canonical(path)]
            TemporalJournal(db).followRenames(::moved)
            dao.imageRecords().count { record ->
                val path = checkNotNull(record.rawText)
                val moved = moved(path)
                (moved != null && moved != path).also { if (it) dao.moveImage(record.code, checkNotNull(moved)) }
            }
        }
    }
}
