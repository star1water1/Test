package com.novelcharacter.app.util

import androidx.room.withTransaction
import android.content.Context
import com.google.gson.Gson
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.excel.ImageZipHelper
import java.io.File

/**
 * 이미지 파일 삭제 통합 가드.
 *
 * 경로 공유 배정(하나의 파일을 여러 엔티티가 참조)과 라이브러리(image_meta) 도입 이후,
 * 어떤 삭제 경로도 "다른 곳이 아직 쓰는 파일"이나 "라이브러리 관리 파일"을 지워서는 안 된다.
 * 보호 집합 = 엔티티(캐릭터/작품/세계관) 참조 ∪ 시점 기록이 쓰는 이미지 ∪ 휴지통 보류 ∪ image_meta ∪ 드래프트(컨텍스트 있을 때).
 * 비교는 canonical 경로로 한다(저장은 absolutePath — 코드베이스 관례).
 *
 * 적용처: 캐릭터 편집창 제거 정리, 휴지통 purge(pruneIfNeeded 자동 발화 포함),
 * 작품/세계관 삭제. 이미지 탭의 명시적 삭제는 예외(참조·meta·파일을 함께 제거하는 의도된 파괴).
 */
object ImageOwnershipGuard {

    /**
     * 보호 집합 조합(순수 함수) — 모든 입력을 canonical로 정규화해 합친다.
     * canonical 변환 실패 경로는 원문 그대로 포함(보수적 — 보호가 삭제보다 안전).
     *
     * **그 처분은 이제 [ImagePathMatch.canonical]이 든다 (B-106 ⓐ).** 종전에는 같은 한 줄이
     * 이 파일에만 셋, 저장소 전체로는 여덟 벌 복붙돼 있었고 **자리마다 실패 처분이 같지
     * 않았다** — 여기는 원문을 지켰지만 드래프트·저장 공간 쪽은 조용히 버렸다.
     */
    fun computeProtected(vararg pathSets: Collection<String>): Set<String> {
        val result = HashSet<String>()
        for (set in pathSets) {
            for (p in set) {
                val canon = ImagePathMatch.canonical(p)
                result.add(canon)
            }
        }
        return result
    }

    /**
     * 현재 보호 집합을 수집한다.
     * @param context null이면 드래프트 보호는 생략된다(Context 없는 저장소 계층 — 문서화된 트레이드오프).
     * @param excludeTrashSnapshotIds 이 스냅샷들 자신의 보류분은 보호에서 제외(purge 대상이므로).
     *        다른 스냅샷의 보류분은 계속 보호된다.
     */
    suspend fun collectProtectedPaths(
        db: AppDatabase,
        context: Context?,
        excludeTrashSnapshotIds: Set<Long> = emptySet()
    ): Set<String> {
        val gson = Gson()
        val entityPaths = ImageZipHelper.collectAllImagePaths(db, gson)
        val metaPaths = runCatching { db.imageMetaDao().getAllPaths() }.getOrDefault(emptyList())
        val draftPaths = context?.let { CharacterDraftPrefs.collectAllDraftImagePaths(it) } ?: emptySet()
        val trashPaths = collectTrashPaths(db, gson, excludeTrashSnapshotIds)
        return computeProtected(entityPaths, metaPaths, draftPaths, trashPaths, TemporalImageRecords.livePaths(db))
    }

    private suspend fun collectTrashPaths(db: AppDatabase, gson: Gson, excludeIds: Set<Long>): Set<String> {
        if (excludeIds.isEmpty()) return StorageAnalyzer.collectTrashHeldPaths(db, gson)
        val result = mutableSetOf<String>()
        // payload는 읽지 않는다 — 휴지통이 수만 행이 될 수 있고 필요한 것은 imagePaths뿐이다.
        val snapshots = runCatching { db.trashSnapshotDao().getAllImages() }.getOrDefault(emptyList())
        for (snap in snapshots) {
            if (snap.id in excludeIds) continue
            val json = snap.imagePaths
            if (json.isBlank() || json == "[]") continue
            val paths = runCatching {
                gson.fromJson<List<String?>>(json, GsonTypes.STRING_LIST)
            }.getOrNull() ?: continue
            paths.filterNotNull().forEach { result.add(it) }
        }
        return computeProtected(result, TemporalImageRecords.trashedPaths(db) { it !in excludeIds })
    }

    /**
     * 후보들 중 보호되지 않은 파일만 삭제한다. @return 실제 삭제 수.
     * 보호된 후보는 그대로 남는다(공유 참조 유지 또는 라이브러리 미배정으로 잔존).
     *
     * @param filesDir 이미지 삭제 문지기([ImagePathMatch.isDeletableImage])의 뿌리 — **필수 인자**다.
     *        Context가 있으면 `context.filesDir`, 저장소 계층은 [AppFilesRoot.dir]. null이면 아무것도 지우지 않는다.
     */
    suspend fun deleteIfUnprotected(
        db: AppDatabase,
        context: Context?,
        candidates: Collection<String>,
        filesDir: File?,
        excludeTrashSnapshotId: Long? = null
    ): Int = deleteIfUnprotectedBatch(
        db, context, candidates, filesDir,
        excludeTrashSnapshotIds = if (excludeTrashSnapshotId == null) emptySet() else setOf(excludeTrashSnapshotId)
    )

    /**
     * 여러 스냅샷을 한 번에 정리할 때 쓰는 형태 — **보호 집합을 한 번만 계산한다.**
     *
     * 스냅샷마다 [collectProtectedPaths]를 부르면 그때마다 전 엔티티·전 스냅샷을 훑으므로
     * 항목 수의 제곱이 된다. 휴지통이 캐릭터 전용일 때는 최대 30행이라 견뎠지만, 세계관 삭제
     * 하나가 수백 항목을 만드는 지금은 '휴지통 비우기'가 그대로 멈춘다 — 받쳐주는 확장성 기준.
     */
    suspend fun deleteIfUnprotectedBatch(
        db: AppDatabase,
        context: Context?,
        candidates: Collection<String>,
        filesDir: File?,
        excludeTrashSnapshotIds: Set<Long>
    ): Int {
        if (candidates.isEmpty()) return 0
        return db.withTransaction {
            val protectedSet = collectProtectedPaths(db, context, excludeTrashSnapshotIds)
            deleteUnprotectedIn(candidates, protectedSet, filesDir)
        }
    }

    /**
     * 이미 계산해 둔 보호 집합으로 삭제한다 — 반복 호출에서 재계산을 피하기 위한 형태.
     *
     * 앱이 관리하는 그림이 아닌 경로([ImagePathMatch.isDeletableImage]가 거절 — 엑셀 칸으로
     * 들어온 `filesDir` 밖·백업·DB 경로 등)는 **지우지 않고 남긴다.**
     */
    fun deleteUnprotectedIn(candidates: Collection<String>, protectedSet: Set<String>, filesDir: File?): Int {
        var deleted = 0
        for (p in candidates) {
            if (!ImagePathMatch.isDeletableImage(p, filesDir)) continue
            val canon = ImagePathMatch.canonical(p)
            if (canon in protectedSet) continue
            val f = File(p)
            if (runCatching { f.exists() && f.delete() }.getOrDefault(false)) deleted++
        }
        return deleted
    }

    /**
     * 삭제 대신 입양: 소유자·meta가 없는(=이대로 두면 고아가 되어 이후 정리에 지워질) 후보를
     * 라이브러리(미배정)로 편입한다. "항상 미배정 복귀" 편집창 정책용. @return 입양 수.
     */
    suspend fun adoptOrphans(db: AppDatabase, context: Context?, candidates: Collection<String>): Int {
        if (candidates.isEmpty()) return 0
        val protectedSet = collectProtectedPaths(db, context)
        val now = System.currentTimeMillis()
        val targets = candidates.filter { p ->
            // 아직 참조·보류·meta 보호 중이면 입양이 불필요하고, 파일이 없으면 입양할 것이 없다.
            ImagePathMatch.canonical(p) !in protectedSet && File(p).exists()
        }
        if (targets.isEmpty()) return 0
        // 경로마다 왕복 셋을 치르던 `adopt`를 목록 하나로 내린다 (B-244).
        //
        // **`runCatching`이 감싸는 범위가 넓어졌다** — 종전에는 경로 하나의 실패가 그 경로만
        // 세지 않는 것이었고, 지금은 한 번의 실패가 전부를 되돌린다. 그래도 **고지가 갈리지
        // 않는 이유**는 옛 코드도 실패를 사용자에게 말하지 않았고(세지 않을 뿐이었다) 계수는
        // 여전히 *실제로 입양된 수*이기 때문이다. 게다가 일괄판에는 경로별 실패 모양이 없다 —
        // 못 얻은 경로가 있으면 [ImageAdoption]이 통째로 던진다(그쪽 계약).
        return runCatching { ImageAdoption.adoptAll(db, targets, now); targets.size }
            .getOrDefault(0)
    }
}
