package com.novelcharacter.app.excel

import android.app.Activity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.novelcharacter.app.data.database.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.poi.ss.usermodel.WorkbookFactory
import android.util.Log
import android.graphics.Typeface
import com.novelcharacter.app.data.repository.LifeDateAnswers
import com.novelcharacter.app.data.repository.LifeDateUnresolved
import com.novelcharacter.app.ui.common.LifeDateDialog
import com.novelcharacter.app.ui.common.LifeDatePrompt
import com.novelcharacter.app.ui.common.TaskProgressDialog
import com.novelcharacter.app.util.CopyCancelledException
import com.novelcharacter.app.util.cappedScrollView
import com.novelcharacter.app.util.ProgressScale
import com.novelcharacter.app.util.copyWithLimit
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipFile

class ExcelImporter(context: Context) {

    private val appContext: Context = context.applicationContext
    private val db = AppDatabase.getDatabase(appContext)
    /**
     * 이 스코프의 **최후 방어선** — 형제 `ExcelExporter`가 이미 든 것과 같은 처방(R-70).
     *
     * 가져오기는 워크북 파싱이라 `OutOfMemoryError`가 실재하는 자리인데, 스코프에 핸들러가
     * 없으면 그것이 코루틴 밖으로 나가 **프로세스를 그대로 죽인다** — 백업 복원이 넘긴
     * xlsx를 실제로 파싱하는 것이 이 스코프라, 복원 쪽만 넓혀도 같은 회차의 다음 구간에서
     * 같은 모양으로 죽는다. 정상 실패 고지는 각 `launch` 안의 `catch`가 그대로 낸다.
     */
    private val importErrorHandler = kotlinx.coroutines.CoroutineExceptionHandler { _, t ->
        android.util.Log.e("ExcelImporter", "Unhandled in import scope", t)
        try {
            com.novelcharacter.app.util.AppLogger.error(
                "ExcelImporter", "가져오기 스코프에서 처리되지 않은 오류", t
            )
        } catch (_: Throwable) {
            // 로그조차 못 남기는 상태(OOM 등)에서 여기서 또 던지면 프로세스가 죽는다.
        }
    }

    @Volatile private var supervisorJob = kotlinx.coroutines.SupervisorJob()
    @Volatile private var importScope = CoroutineScope(Dispatchers.IO + supervisorJob + importErrorHandler)
    private val importService = ExcelImportService(db, appContext)
    private var pendingImageFailures = 0

    /**
     * 해제하다 **엔트리 자체가 깨져** 건너뛴 이미지 수(S25 4-ㄴ2).
     *
     * 2026-08-02 ~ 수정 전 빌드의 전체 백업은 첫 이미지 한 장의 deflate 스트림이 깨져 있다
     * (내보내기의 `setLevel` 전환 — [StoredZipEntry] 참조). 종전에는 그 한 장의 `ZipException`이
     * 가져오기 전체를 *"가져오기 실패"*로 끝내, **이미 사용자 손에 있는 백업이 통째로 쓸모없었다.**
     * 이미지 한 장은 데이터가 아니므로 그 장만 건너뛰고 결과에 사실대로 말한다.
     */
    private var pendingCorruptImageEntries = 0

    /**
     * 지금 돌고 있는 구간 (B-228). 도는 것이 없으면 null이다.
     *
     * 화면이 사라졌을 때 **끊는가 · 말하는가**를 [TransferInterruption]이 이 값으로 정한다.
     * 쓰는 쪽은 IO 코루틴이고 읽는 쪽은 메인(`onScreenGone`)이라 `@Volatile`이 필요하다.
     *
     * ⚠️ **이 값은 '지금 전송이 도는가'가 아니다.** 아래 [reportAbort]가 *"이 회차는 이미
     * 고지했다"*는 뜻으로 내리는데, 끊기지 않는 구간의 일은 그 뒤에도 돈다. 그 물음의
     * 답은 [ActiveTransfers]가 회차의 진짜 경계에서 따로 든다.
     */
    @Volatile private var phase: TransferPhase? = null

    /**
     * 이 회차에서 **사용자가** 취소를 눌렀는가 (B-228).
     *
     * 눌렀으면 그 사람은 화면 앞에 있고 토스트가 이미 말한다 — 뒤이어 화면이 사라져도
     * *"중단되었습니다"*를 또 띄우지 않는다. 회차마다 [beginPhase]가 되돌려 놓는다.
     */
    @Volatile private var userCancelled = false

    /** 회차의 시작 — 구간을 세우고 지난 회차의 취소 표식을 지운다. */
    private fun beginPhase(next: TransferPhase) {
        phase = next
        userCancelled = false
    }

    /** 회차 안의 구간 이동. 취소 표식은 회차 수명이라 건드리지 않는다. */
    private fun enterPhase(next: TransferPhase) {
        phase = next
    }

    /** 사용자가 취소를 눌렀다 — 창의 취소 콜백이 부른다. */
    private fun markUserCancelled() {
        userCancelled = true
    }

    /**
     * **이 회차는 여기서 끝난다** — 더 할 일이 없으므로 구간을 내린다 (B-228 콜드 검토).
     *
     * 구간을 내리지 않으면 **끝난 회차를 두고 *"중단되었습니다"*라고 말하게 된다.**
     * 바깥 `finally`가 어차피 내리지만 **그 사이가 짧지 않다** — 특히 옵션 창을 취소하면
     * `importFromZip`의 `finally`가 **해제 폴더를 통째로 지우고**(대형 백업에서는 수 초다)
     * 그다음에야 바깥 `finally`에 닿는다. 그 몇 초 동안 화면을 떠나면 — 방금 취소한 사람이
     * 화면을 떠나는 것은 **가장 자연스러운 다음 동작이다** — 취소한 가져오기에 대해
     * 중단 알림이 뜬다.
     *
     * 그래서 *"그만두기로 정한 자리"*마다 여기를 부른다. 바깥 `finally`의 `phase = null`은
     * 그대로 두었다 — 이 함수를 부르지 못하고 빠져나가는 길(예외)이 있기 때문이다.
     */
    private fun endRound() {
        phase = null
    }

    /**
     * **이번 가져오기가 filesDir에 새로 만든** 이미지 파일들 (B-77).
     *
     * `importAll`은 전체가 한 트랜잭션이라 실패하면 DB는 통째로 롤백되는데, 이미지 복사는
     * 그 **트랜잭션 밖에서 먼저** 일어난다 — 그래서 실패하면 가리킬 행이 없는 파일만 남았다.
     * 되돌리려면 남의 이미지를 건드리지 않아야 하므로 **새로 만든 것만** 여기 모은다
     * ([restoreImages]가 이미 존재하는 목적지를 건너뛰므로 이 목록은 정확히 신규분이다).
     */
    private var restoredImagePaths: List<String> = emptyList()

    private var importLauncher: androidx.activity.result.ActivityResultLauncher<Array<String>>? = null
    private var currentActivityRef: java.lang.ref.WeakReference<Activity>? = null

    /**
     * 행별 토글 창이 **답을 기다리는 중**이면 그 기다림을 끝낼 문 — 화면이 사라질 때 쓴다.
     *
     * 형제 창 셋(옵션·미리보기·동명이인)에는 이것이 필요 없다. 그쪽은 취소 가능한 스코프에서
     * 기다리므로 [onScreenGone]의 `supervisorJob.cancel()`이 기다림을 풀어 준다.
     *
     * **이 창은 커밋 뒤, `NonCancellable` 안에서 선다**(근거는 [applyDeathWhileAliveChoices]).
     * 그래서 스코프 취소가 닿지 않고, 액티비티가 파괴될 때 `AlertDialog`의 취소 리스너도
     * 불리지 않는다 — 그대로 두면 **커밋이 끝난 가져오기가 영영 멈춘 채** 결과 창도,
     * 못 물었다는 고지도, 워크북 닫기도, [ActiveTransfers] 퇴장도 못 한다.
     */
    private var pendingDeathLinkAsk: ((Set<Long>?) -> Unit)? = null

    fun registerLauncher(fragment: Fragment) {
        currentActivityRef = java.lang.ref.WeakReference(fragment.activity)
        try {
            importLauncher = fragment.registerForActivityResult(
                ActivityResultContracts.OpenDocument()
            ) { uri: Uri? ->
                uri?.let { importFromUri(it) }
            }
        } catch (e: IllegalStateException) {
            android.util.Log.w("ExcelImporter", "registerForActivityResult called too late in lifecycle", e)
        }
    }

    @Synchronized
    private fun ensureActiveScope(): CoroutineScope {
        if (supervisorJob.isCompleted || supervisorJob.isCancelled) {
            supervisorJob = kotlinx.coroutines.SupervisorJob()
            // 다시 세울 때도 **핸들러를 함께 싣는다** — 빠뜨리면 두 번째 회차부터 방어선이 없다.
            importScope = CoroutineScope(Dispatchers.IO + supervisorJob + importErrorHandler)
        }
        return importScope
    }

    /**
     * **화면이 사라졌다** — 진행 중인 가져오기를 끊고, 끊었다는 사실을 말한다 (B-228).
     *
     * 종전 이름은 `cleanup()`이었다. 하는 일이 정리가 아니라 **중단**이라 이름을 바꿨다 —
     * 정리로 읽히는 동안 *"끊는다"*는 사실이 부르는 쪽에서 보이지 않았고, B-56은 그 반대
     * (*"작업은 화면이 사라져도 계속 돈다"*)를 전제로 고지 설계를 세웠다.
     *
     * **끊기 전에 말하는 것이 이 함수의 요점이다.** 취소된 스코프 안에서는
     * `withContext(Dispatchers.Main)`이 그 자리에서 던지므로, 고지를 하려던 catch 블록이
     * **고지에 닿기도 전에 다시 튕겨 나간다**. 그래서 고지는 *끊기는 쪽*이 아니라
     * **끊는 쪽**이 한다 — 여기는 메인 스레드(프래그먼트 `onDestroy`)이고
     * [deliverOffscreen]은 suspend가 아니라 취소와 무관하게 끝난다.
     *
     * 말할 것이 있는지는 [TransferInterruption]이 정한다(돌던 것이 없거나 · 끊기지 않는
     * 구간이거나 · 사용자가 방금 취소를 눌렀으면 침묵이 옳다).
     *
     * @param screenReturns 같은 화면이 곧 다시 선다(회전 등 구성 변경). 이때는 알림을 띄우지
     *   않고 보관함에만 남긴다 — 사용자가 바로 앞에 있고 다음 진입에서 창으로 뜨므로,
     *   알림까지 쌓으면 그것은 고지가 아니라 소음이다.
     */
    @Synchronized
    fun onScreenGone(screenReturns: Boolean = false) {
        reportAbort(screenReturns)
        // **기다리는 창을 먼저 풀어 준다** — 취소가 닿지 않는 자리라(위 KDoc), 여기서
        // 풀지 않으면 커밋이 끝난 회차가 멈춘 채 남는다. 답이 없으므로 '못 물었다'로 끝낸다.
        pendingDeathLinkAsk?.invoke(null)
        pendingDeathLinkAsk = null
        supervisorJob.cancel()
        importLauncher = null
        currentActivityRef = null
    }

    private fun reportAbort(screenReturns: Boolean) {
        val kind = TransferInterruption.abortedKind(phase, userCancelled) ?: return
        phase = null
        // 이 클래스가 세우는 구간은 전부 가져오기라 지금은 걸리지 않는다 — 나중에 다른 종류가
        // 들어오면 **엉뚱한 문구를 조용히 쓰는 대신** 여기서 멈추라고 남겨 둔 가드다.
        if (kind != TransferKind.IMPORT) return
        deliverOffscreen(
            appContext.getString(com.novelcharacter.app.R.string.transfer_import_aborted_title),
            appContext.getString(com.novelcharacter.app.R.string.transfer_import_aborted_body),
            notify = !screenReturns
        )
    }

    // ── 작업형 진행도 (규약 R-26 · B-51 완결) ─────────────────────────────────────
    //
    // 가져오기는 구간이 **다섯**이고(복사 · 압축 풀기 · 이미지 되살리기 · 분석 · 반영)
    // 단위가 둘이다(MB와 건). 종전에는 가장 오래 걸리는 앞 두 구간에 **표시가 아예 없었고**
    // 표시가 있는 분석 단계가 맨 뒤였다 — 750MB 백업에서 몇 분 동안 화면이 멈춘 것과
    // 구분되지 않았다(사용자 회신이 이 항목의 착수 근거다).
    //
    // 착수 대조가 조사표를 넓혔다: 표는 "3구간"이라 적었으나 **이미지 되살리기 구간이 빠져
    // 있었다.** 그 구간도 총량(복원 대상 장 수)을 알고 파일 복사라 실제로 오래 걸린다.
    //
    // 창은 **한 번의 가져오기가 하나**를 공유한다 — 구간마다 새로 띄우면 다섯 번 깜빡인다.
    // 다만 사용자에게 묻는 창(옵션 · 미리보기 · 충돌 해결) 앞에서는 닫는다. 진행 창 위에
    // 선택 창을 겹치면 어느 쪽이 살아 있는지 알 수 없다.

    /**
     * 진행 창을 띄운다.
     *
     * 화면이 없으면(액티비티가 이미 사라진 뒤의 복원 등) null이고, **작업은 그대로 진행된다** —
     * 표시가 없는 것과 작업이 없는 것은 다른 일이다.
     */
    private suspend fun showTaskProgress(
        total: Int,
        @androidx.annotation.StringRes stageRes: Int,
        format: TaskProgressDialog.CountFormat = TaskProgressDialog.CountFormat.ITEMS,
        onCancel: (() -> Unit)? = null
    ): TaskProgressDialog.Handle? = withContext(Dispatchers.Main) {
        val act = currentActivityRef?.get()
        if (act == null || act.isFinishing || act.isDestroyed) return@withContext null
        runCatching {
            TaskProgressDialog.show(
                act,
                titleRes = com.novelcharacter.app.R.string.import_progress_title,
                total = total,
                stageRes = stageRes,
                format = format,
                onCancel = onCancel
            )
        }.getOrNull()
    }

    /**
     * 진행도 갱신 — 작업은 IO, 갱신은 메인(R-26).
     *
     * 화면이 사라진 뒤의 갱신은 조용히 버린다. 그래도 작업 자체는 계속 돈다(취소가 아니다).
     */
    private fun postProgress(
        handle: TaskProgressDialog.Handle?,
        current: Int,
        total: Int,
        stage: String? = null,
        format: TaskProgressDialog.CountFormat = TaskProgressDialog.CountFormat.ITEMS
    ) {
        if (handle == null) return
        importScope.launch(Dispatchers.Main) { handle.update(current, total, stage, format) }
    }

    /** 진행 창 닫기 — 완료·실패·취소와 무관하게 부른다. */
    private suspend fun dismissTaskProgress(handle: TaskProgressDialog.Handle?) {
        if (handle == null) return
        withContext(Dispatchers.Main) { handle.dismiss() }
    }

    /**
     * **화면이 없을 때의 고지** (B-56).
     *
     * 종전에는 이 자리가 전부 `Toast.makeText(appContext, …)`였다. 토스트는
     * ⓐ **앱이 앞에 없으면 안드로이드가 막고**(API 30+) ⓑ 떠도 사라져 상세가 없어진다.
     * 즉 *"화면이 없을 때"*라는 이 함수의 전제와 토스트가 실제로 보이는 조건이 정확히
     * 어긋나 있었다 — 가장 필요한 순간에 아무 일도 하지 않는 고지였다.
     *
     * **둘로 보낸다.** 알림은 앱 밖에 있는 사용자에게 지금 닿고, 보관함은 알림을 못 봤거나
     * 권한을 거절한 사용자에게 다음 진입에서 닿는다. 알림 권한 거절은 정당한 선택이라
     * 그것 하나에 걸면 거절한 사용자에게는 종전과 똑같이 아무 말도 없게 된다.
     *
     * **화면이 있으면 부르지 않는다** — 부르는 자리마다 먼저 창을 시도하고, 못 띄웠을 때만
     * 여기로 온다. 둘 다 하면 같은 결과가 창과 알림으로 두 번 뜬다.
     */
    /**
     * 화면 없이 보낼 요약 — **볼 것이 남아 있다는 사실을 한 줄에 담는다** (B-56).
     *
     * 창을 못 띄웠으면 '상세 보기' 버튼으로 갈 길도 없다. 건수마저 빼면 사용자는
     * *"들어왔다"*만 읽고 오류가 있었다는 것을 영영 모른다 — 이 판이 고치려는 것이
     * 정확히 그 침묵이다.
     */
    /**
     * 화면이 있으면 토스트, 없으면 알림 + 다음 진입 고지 (B-56).
     *
     * **어디까지 화면 밖으로 보내는가 — 경계를 여기 적어 둔다.** *작업이 실제로 돈 뒤의
     * 종결 고지*(결과 · 실패 · 월드 결과 · 물을 화면이 없었던 충돌)만 보낸다. 파일이 너무
     * 크다·형식이 아니다 같은 **거절은 토스트로 남긴다** — 그 시점에는 아무것도 돌지 않았고
     * 사용자가 방금 파일을 고른 직후라 화면이 있다. 취소도 마찬가지다(사용자가 방금 눌렀다).
     *
     * 전부 알림으로 보내면 파일을 잘못 고른 것 하나에 알림이 쌓여, 정작 **진짜 사고**를
     * 말하는 알림이 그 소음에 묻힌다.
     */
    private fun deliverTerminal(title: String, body: String) {
        if (hasScreen()) {
            Toast.makeText(appContext, body, Toast.LENGTH_LONG).show()
            return
        }
        deliverOffscreen(title, body)
    }

    /** 지금 무언가를 띄우거나 물을 화면이 있는가 — 판정은 [TransferScreenPresence] 한 자리가 든다. */
    private fun hasScreen(): Boolean = TransferScreenPresence.canShow(currentActivityRef?.get())

    /**
     * 묻는 창이 **답 없이** 닫혔다 — 그 뜻을 여기서 가른다 (B-228).
     *
     * 두 가지가 같은 `null`로 돌아온다: *사용자가 취소를 골랐다*와 *물을 화면이 없었다*.
     * 앞엣것은 사용자가 방금 고른 것이므로 조용히 끝내는 것이 맞고, 뒤엣것은
     * **파일을 열었는데 아무 일도 일어나지 않은 것**으로 보이므로 반드시 말해야 한다 —
     * B-56이 월드패키지 충돌에서 `ConflictChoice.NoScreen`으로 이미 정해 둔 처분이고,
     * 이 판이 그것을 형제 창 셋(옵션 · 미리보기 · 동명이인)에 마저 시행한다.
     *
     * **종전에는 셋 다 기본값으로 그냥 진행했다.** 미리보기가 특히 나빴다 — 물을 화면이 없으면
     * `MERGE`를 골라 **미리보기 없이 통째로 반영**했다. 묻기로 한 것을 못 물었으면 진행하지
     * 않는 것이 이 저장소의 규약이다(개발 의도 2번).
     */
    private fun reportAskUnanswered() {
        // 답이 없었든 사용자가 그만뒀든 **이 회차는 여기서 끝난다** — 구간을 먼저 내린다(B-228 콜드 검토).
        endRound()
        if (hasScreen()) return
        deliverOffscreen(
            appContext.getString(com.novelcharacter.app.R.string.transfer_import_aborted_title),
            appContext.getString(com.novelcharacter.app.R.string.import_no_screen_ask)
        )
    }

    /**
     * 화면 밖 종결 고지의 **(알림 본문, 보관함 본문)** 짝.
     *
     * 알림에는 건수와 약속만 싣고 **상세는 보관함에 싣는다** — 다음 진입에서 보관함 창이
     * 그대로 보여 주므로 "앱을 열면 상세를 보여 드립니다"가 참이 된다. 종전에는 둘 다
     * 건수뿐인데 문구가 *"앱에서 상세를 확인하세요"*여서 **확인할 상세가 앱 어디에도
     * 없었다**(거짓 고지 — 상세는 결과 창과 함께 사라졌다). 상세 본문은 화면의 '상세 보기'
     * 창과 같은 함수가 짓는다([TransferResultText] — 두 벌이면 한쪽만 고쳐진다).
     */
    private fun offscreenBodies(
        summary: String,
        errors: List<String>,
        warnings: List<String>
    ): Pair<String, String> {
        val parts = mutableListOf<String>()
        if (errors.isNotEmpty()) parts.add("오류 ${errors.size}건")
        if (warnings.isNotEmpty()) parts.add("경고 ${warnings.size}건")
        if (parts.isEmpty()) return summary to summary
        val notice = "$summary\n\n⚠ ${parts.joinToString(", ")} — 앱을 열면 상세를 보여 드립니다"
        val stored = "$notice\n\n${TransferResultText.detailBody(errors, warnings)}"
        return notice to stored
    }

    /**
     * @param notify 시스템 알림까지 띄우는가. 같은 화면이 곧 다시 서는 경우(회전)에는 false다 —
     *   보관함이 다음 진입에서 창으로 띄우므로, 알림은 같은 말을 한 번 더 하는 소음이 된다.
     */
    /**
     * 가져오기 결과를 **작업 이력**에 남긴다 — 내보내기·월드패키지·자동백업은 전부 남기는데
     * 가져오기만 무이력이라, 결과 창을 닫으면 요약·경고·오류를 다시 볼 길이 없었다.
     * 남기는 것은 *작업이 실제로 돈 뒤의 종결*뿐이다 — 취소·파일 거절은 사용자가 방금 한
     * 일이라 이력에 쌓으면 소음이다([deliverTerminal]의 경계와 같은 근거).
     */
    private fun logImportResult(result: com.novelcharacter.app.util.OpResult) {
        (appContext as? com.novelcharacter.app.NovelCharacterApp)
            ?.operationLogRepository?.logAsync(result)
    }

    /**
     * @param storedBody 보관함에 남길 본문 — 기본은 알림과 같다. 오류·경고 상세가 있는
     *   종결 고지는 여기에 상세를 실어([offscreenBodies]) 다음 진입 창이 보여 준다.
     */
    private fun deliverOffscreen(title: String, body: String, notify: Boolean = true, storedBody: String = body) {
        com.novelcharacter.app.util.TransferNoticeRelay.store(appContext, title, storedBody)
        if (!notify) return
        runCatching {
            com.novelcharacter.app.notification.NotificationHelper
                .showTransferResultNotification(appContext, title, body)
        }.onFailure {
            android.util.Log.w("ExcelImporter", "Failed to post transfer result notification", it)
        }
    }

    /**
     * 파일 고르는 창을 연다 — **여기가 그 실패를 말하는 단일 소스다** (B-229 ①).
     *
     * 종전에는 진입 넷 중 하나(작품 목록)만 자기 자리에서 감쌌고, 그 감싼 문구가
     * *"파일이 너무 큽니다"*였다 — **아직 파일을 고르지도 않았는데** 크기를 말했다.
     * 실패는 사실상 둘이고 둘 다 크기와 무관하다: **고를 앱이 없거나**(SAF 없는 기기·
     * 파일 관리자를 끈 기기), 런처가 아직 안 섰거나. 어느 쪽인지 말하지 않으면 사용자는
     * 있지도 않은 큰 파일을 찾아 헤맨다(개발 의도 2번 — 알림은 사실이어야 한다).
     *
     * 진입마다 감싸면 넷이 서로 다른 말을 하게 되므로 자리를 여기 하나로 둔다.
     */
    fun showImportDialog(fragment: Fragment) {
        val launcher = importLauncher
        if (launcher == null) {
            Toast.makeText(appContext, com.novelcharacter.app.R.string.importer_restart, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            launcher.launch(arrayOf(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "application/vnd.ms-excel",
                "application/zip",
                "application/octet-stream"
            ))
        } catch (e: android.content.ActivityNotFoundException) {
            Log.w("ExcelImporter", "No document picker available", e)
            Toast.makeText(appContext, com.novelcharacter.app.R.string.import_no_file_picker, Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            // 남은 갈래는 런처가 등록 전·해제 뒤인 경우다(IllegalStateException) — 앱을 다시
            // 세우면 풀리므로 위의 미등록과 같은 말을 한다. **삼키지 않는 것이 요점이다:**
            // 감싸지 않으면 목록 화면이 그대로 죽고, 감싸고 거짓말을 하면 고칠 길이 사라진다.
            Log.w("ExcelImporter", "Failed to open document picker", e)
            Toast.makeText(appContext, com.novelcharacter.app.R.string.importer_restart, Toast.LENGTH_LONG).show()
        }
    }

    /** 외부에서 URI로 직접 가져오기 (하위호환) */
    fun importFromExcel(uri: Uri) {
        importFromUri(uri)
    }

    /**
     * 로컬 파일을 직접 가져오기 (복사 없이).
     * 복호화된 백업 파일 등 이미 로컬에 있는 파일에 사용.
     * 호출자가 파일 수명을 관리해야 함 (가져오기 완료 후 삭제 가능).
     */
    /**
     * 앱 안에 이미 있는 파일을 가져온다.
     *
     * @param ownsFile 넘긴 쪽이 **소유권까지 넘겼는가.** 참이면 가져오기가 끝난 뒤
     *   이 함수가 파일을 지운다 — 형제 [importFromUri]가 자기 임시 파일에 대해 이미 하는
     *   그 자리(`try { routeImport(...) } finally { delete() }`)와 같은 규약이다.
     *
     *   **없으면 소유자가 아무도 없다**: 부르는 쪽은 *"비동기로 읽으므로 즉시 지우면 경쟁
     *   조건"*이라며 삭제를 포기하고, 받는 쪽은 남의 파일로 보아 지우지 않았다. 그래서
     *   복원할 때마다 백업 두 벌 크기(복호화 xlsx + 옮겨 온 .enc)가 캐시에 쌓였다.
     *   이 자리는 가져오기가 끝난 뒤라 경쟁 조건이 원리적으로 없고, 취소·예외·화면 파괴
     *   어느 갈래로 빠져나가도 지나간다.
     */
    fun restoreFromLocalFile(file: File, ownsFile: Boolean = false) {
        // **구간은 `launch` 밖에서 세운다** (B-228) — 안에서 세우면 코루틴이 실제로 돌기 전의
        // 짧은 틈에 화면이 사라졌을 때 [TransferInterruption]이 *"돌던 것이 없다"*로 읽어 침묵한다.
        beginPhase(TransferPhase.IMPORT_INTAKE)
        // 캐시 비우기가 이 회차의 임시 파일을 앗아가지 않게 등재한다 — 내리는 것은
        // 바깥 `finally`다(고지 부기를 내리는 자리가 아니다. [ActiveTransfers] KDoc).
        ActiveTransfers.enter(this)
        // **본문 진입을 보장한다**(`ATOMIC`) — 등재(`ActiveTransfers.enter`)는 코루틴 밖에서
        // 오르는데 짝인 하차는 본문의 `finally`에만 있다. 그 사이(디스패치 대기)에 취소가
        // 들어오면 본문이 **한 줄도 돌지 않아** 등재가 영영 남고, 그때부터 '캐시 비우기'가
        // *전송 중*이라며 영원히 거절한다(정적 집합이라 앱을 다시 켜야 풀린다).
        ensureActiveScope().launch(start = kotlinx.coroutines.CoroutineStart.ATOMIC) {
            try {
                try {
                    routeImport(file, restoreTemporalBackup = true)
                } finally {
                    if (ownsFile) file.delete()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 화면이 사라져 끊겼다 — 고지는 [onScreenGone]이 이미 했다(B-228).
                // 여기서 '실패'로 적으면 실패가 아닌 것을 실패라 말하게 된다.
                throw e
            } catch (e: Exception) {
                android.util.Log.e("ExcelImporter", "Import failed", e)
                logImportResult(
                    com.novelcharacter.app.util.OpResult.failure(
                        com.novelcharacter.app.util.OpResult.CAT_EXCEL,
                        appContext.getString(com.novelcharacter.app.R.string.import_failed_title),
                        e.message
                    )
                )
                withContext(Dispatchers.Main) {
                    // 작업이 돈 뒤의 종결 고지라 화면이 없으면 알림으로 보낸다 (B-56).
                    deliverTerminal(
                        appContext.getString(com.novelcharacter.app.R.string.import_failed_title),
                        appContext.getString(com.novelcharacter.app.R.string.import_failed_retry)
                    )
                }
            } finally {
                phase = null
                ActiveTransfers.exit(this@ExcelImporter)
            }
        }
    }

    private fun importFromUri(uri: Uri) {
        // 구간은 `launch` 밖에서 세운다 — 근거는 [restoreFromLocalFile]의 같은 줄에 있다(B-228).
        beginPhase(TransferPhase.IMPORT_INTAKE)
        ActiveTransfers.enter(this)
        // **본문 진입을 보장한다**(`ATOMIC`) — 등재(`ActiveTransfers.enter`)는 코루틴 밖에서
        // 오르는데 짝인 하차는 본문의 `finally`에만 있다. 그 사이(디스패치 대기)에 취소가
        // 들어오면 본문이 **한 줄도 돌지 않아** 등재가 영영 남고, 그때부터 '캐시 비우기'가
        // *전송 중*이라며 영원히 거절한다(정적 집합이라 앱을 다시 켜야 풀린다).
        ensureActiveScope().launch(start = kotlinx.coroutines.CoroutineStart.ATOMIC) {
            // 복사 구간의 취소는 **폐기**다 — 반쯤 받아온 파일은 어차피 열 수 없고, 아직 DB에
            // 아무것도 쓰지 않았으므로 되돌릴 것도 없다(R-26: 반쪽 항목을 남기지 않는다).
            //
            // **플래그는 스레드를 건넌다** (B-219 ③): 취소 버튼은 메인에서 쓰고 `copyWithLimit`은
            // IO에서 읽는다. 캡처된 지역 `var`에는 가시성 보장이 없어 눌린 취소가 안 보인 채
            // 수백 MB 복사가 끝까지 갈 수 있다.
            val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
            var progress: TaskProgressDialog.Handle? = null
            try {
                // 파일 크기 체크 (외부 파일 전체 상한 — 이미지 포함 ZIP 왕복을 보장하는 수준으로 넉넉히)
                val fileSize = appContext.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
                if (fileSize > MAX_EXTERNAL_FILE_SIZE) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(appContext, com.novelcharacter.app.R.string.import_file_too_large, Toast.LENGTH_LONG).show()
                    }
                    return@launch
                }

                // 파일을 임시로 복사하여 형식 감지
                // statSize를 보고하지 않는 콘텐츠 프로바이더(-1L)가 있으므로 복사 단계에서도 크기 상한을 강제한다
                val tempFile = File(appContext.cacheDir, "import_temp_${System.currentTimeMillis()}")
                try {
                    // 크기를 보고하지 않는 프로바이더면 총량 눈금이 0이 되고, 창은 퍼센트 대신
                    // 불확정 막대와 "지금까지 N MB"를 그린다(퍼센트를 지어내지 않는다).
                    val scale = ProgressScale.forBytes(fileSize)
                    progress = showTaskProgress(
                        total = scale.totalSteps,
                        stageRes = com.novelcharacter.app.R.string.import_progress_stage_copy,
                        format = TaskProgressDialog.CountFormat.MEGABYTES
                    ) { cancelled.set(true); markUserCancelled() }

                    val copied = appContext.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(tempFile).use { output ->
                            copyWithLimit(
                                input, output, MAX_EXTERNAL_FILE_SIZE,
                                onProgress = { done ->
                                    postProgress(
                                        progress, scale.stepsFor(done), scale.totalSteps,
                                        format = TaskProgressDialog.CountFormat.MEGABYTES
                                    )
                                },
                                isCancelled = { cancelled.get() }
                            )
                        }
                    } ?: throw Exception("Cannot open file input stream")
                    if (copied > MAX_EXTERNAL_FILE_SIZE) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(appContext, com.novelcharacter.app.R.string.import_file_too_large, Toast.LENGTH_LONG).show()
                        }
                        return@launch
                    }

                    routeImport(tempFile, progress)
                } finally {
                    tempFile.delete()
                }
            } catch (e: CopyCancelledException) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(appContext, com.novelcharacter.app.R.string.import_cancelled, Toast.LENGTH_SHORT).show()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 화면이 사라져 끊겼다 — 고지는 [onScreenGone]이 이미 했다(B-228).
                throw e
            } catch (e: Exception) {
                android.util.Log.e("ExcelImporter", "Import failed", e)
                logImportResult(
                    com.novelcharacter.app.util.OpResult.failure(
                        com.novelcharacter.app.util.OpResult.CAT_EXCEL,
                        appContext.getString(com.novelcharacter.app.R.string.import_failed_title),
                        e.message
                    )
                )
                withContext(Dispatchers.Main) {
                    deliverTerminal(
                        appContext.getString(com.novelcharacter.app.R.string.import_failed_title),
                        appContext.getString(com.novelcharacter.app.R.string.import_failed_retry)
                    )
                }
            } finally {
                phase = null
                ActiveTransfers.exit(this@ExcelImporter)
                dismissTaskProgress(progress)
            }
        }
    }

    // ── 형식 판별 3분기 (S-5) ──

    /**
     * 판별([ImportFileFormat])에 따라 경로를 나눈다:
     * - 앱 백업 ZIP(data.xlsx) → 기존 엑셀 ZIP 경로
     * - 월드패키지(manifest.json) → [importWorldPackage] (종전에는 xlsx로 오판되어 일반 오류만 떴다)
     * - 그 외 ZIP → 원인별 안내 (일반 "가져오기 실패" 금지)
     * - ZIP 아님/평범한 xlsx → 기존 xlsx 경로 (구형 .xls는 POI가 판별)
     */
    private suspend fun routeImport(
        file: File,
        progress: TaskProgressDialog.Handle? = null,
        restoreTemporalBackup: Boolean = false
    ) {
        when (ImportFileFormat.detect(file)) {
            ImportFileKind.EXCEL_BACKUP_ZIP -> {
                // 이미지 포함 백업(ZIP)은 전체 크기 대신 해제 단계에서 엔트리별 상한을 검사한다
                // (전체 상한을 걸면 앱이 만든 대용량 백업이 스스로 복원 불가가 됨)
                importFromZip(file, progress, restoreTemporalBackup)
            }
            ImportFileKind.WORLD_PACKAGE -> importWorldPackage(file)
            ImportFileKind.OTHER_ZIP -> withContext(Dispatchers.Main) {
                Toast.makeText(appContext, com.novelcharacter.app.R.string.import_unsupported_zip, Toast.LENGTH_LONG).show()
            }
            // **암호 파일·통합문서 아님은 열기 전에 가린다.** 종전에는 둘 다 열어 본 뒤
            // 예외 클래스로 판정해, 같은 파일이 크기에 따라(DOM ↔ 스트리밍) 다른 안내를 받았다.
            // 아직 아무것도 돌기 전의 거절이라 토스트만 내고 이력에도 남기지 않는다
            // (OTHER_ZIP과 같은 처분 — deliverTerminal KDoc의 경계).
            ImportFileKind.ENCRYPTED_WORKBOOK -> withContext(Dispatchers.Main) {
                Toast.makeText(
                    appContext, com.novelcharacter.app.R.string.import_workbook_encrypted, Toast.LENGTH_LONG
                ).show()
            }
            ImportFileKind.NOT_WORKBOOK -> withContext(Dispatchers.Main) {
                Toast.makeText(
                    appContext, com.novelcharacter.app.R.string.import_not_workbook, Toast.LENGTH_LONG
                ).show()
            }
            // B-8: 크기로 거부하지 않는다. 큰 파일은 스트리밍 경로가 받는다([openImportSource]) —
            // 종전에는 앱이 만든 백업이 128MB를 넘으면 앱 자신이 복원을 거부했다(자기모순).
            ImportFileKind.PLAIN_XLSX, ImportFileKind.LEGACY_OLE2 ->
                importFromXlsx(file, progress = progress, restoreTemporalBackup = restoreTemporalBackup)
        }
    }

    // ── 월드패키지 가져오기 (S-5) ──

    private val worldPackageImporter by lazy {
        com.novelcharacter.app.share.WorldPackageImporter(appContext)
    }

    private suspend fun importWorldPackage(pkgFile: File) {
        val extractDir = File(appContext.cacheDir, "world_import_${System.currentTimeMillis()}")
        var progressDialog: AlertDialog? = null
        try {
            extractDir.mkdirs()
            val read = worldPackageImporter.read(pkgFile, extractDir)
            val contents = when (read) {
                is com.novelcharacter.app.share.WorldPackageImporter.ReadResult.Ok -> read.contents
                is com.novelcharacter.app.share.WorldPackageImporter.ReadResult.Failed -> {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(appContext, parseFailureMessage(read.parse), Toast.LENGTH_LONG).show()
                    }
                    return
                }
                com.novelcharacter.app.share.WorldPackageImporter.ReadResult.TooLarge -> {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(appContext, com.novelcharacter.app.R.string.world_package_too_large, Toast.LENGTH_LONG).show()
                    }
                    return
                }
                com.novelcharacter.app.share.WorldPackageImporter.ReadResult.ImagesTooLarge -> {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(appContext, com.novelcharacter.app.R.string.world_package_too_many_images, Toast.LENGTH_LONG).show()
                    }
                    return
                }
            }

            // 깨져서 건너뛴 이미지 엔트리 — 가져오기가 "패키지에 없던 장"과 갈라 세어 고지한다.
            val corruptImageEntries =
                (read as? com.novelcharacter.app.share.WorldPackageImporter.ReadResult.Ok)?.corruptImageEntries.orEmpty()

            // 충돌 3분기: 덮어쓰기 / 새로 생성 / 건너뛰기 (검증 → 알림 → 바로잡을 경로)
            enterPhase(TransferPhase.IMPORT_ASK)
            val conflict = worldPackageImporter.findConflict(contents.universe)
            var overwriteTarget: com.novelcharacter.app.data.model.Universe? = null
            val mode: com.novelcharacter.app.share.WorldPackageImporter.Mode
            if (conflict == null) {
                mode = com.novelcharacter.app.share.WorldPackageImporter.Mode.CLEAN
            } else {
                mode = when (val choice = showWorldConflictDialog(contents.universe.name, conflict)) {
                    is ConflictChoice.Chosen -> choice.mode
                    // 사용자가 건너뛰기를 골랐다 — 그 뜻대로 조용히 끝낸다.
                    // [endRound]가 없으면 그 '조용히'가 깨진다 — 끝난 회차를 두고 중단 알림이 뜬다(B-228 콜드 검토).
                    ConflictChoice.Skipped -> return endRound()
                    // **물을 화면이 없었다.** 종전에는 이것이 건너뛰기와 같은 `null`이라
                    // 가져오기가 통째로 조용히 사라졌다 — 사용자는 파일을 열었는데 아무 일도
                    // 안 일어난 것으로 본다(B-56). **고를 수 없으면 고르지 않는 것이 맞다**:
                    // 덮어쓰기는 파괴적이고 새로 만들기는 중복을 남기므로 어느 쪽도 대신
                    // 정해 줄 수 없다. 대신 **아무것도 바꾸지 않았다는 사실을 말한다.**
                    ConflictChoice.NoScreen -> {
                        // 여기서 이미 말했으므로 구간을 내려야 한다 — 안 내리면 같은 일에
                        // 중단 알림이 **한 번 더** 붙는다(B-228 콜드 검토).
                        endRound()
                        deliverOffscreen(
                            appContext.getString(com.novelcharacter.app.R.string.world_package_import_title),
                            appContext.getString(com.novelcharacter.app.R.string.import_notice_no_screen_conflict)
                        )
                        return
                    }
                }
                if (mode == com.novelcharacter.app.share.WorldPackageImporter.Mode.OVERWRITE) {
                    val target = conflict.target ?: return endRound()
                    // 파괴적 동작은 실행 전에 결과를 알리고 취소 경로를 남긴다 (R-4)
                    if (!confirmWorldOverwrite(target, contents.temporal == null)) return endRound()
                    overwriteTarget = target
                }
            }

            withContext(Dispatchers.Main) {
                val act = currentActivityRef?.get()
                if (act != null && !act.isFinishing && !act.isDestroyed) {
                    progressDialog = createWorldProgressDialog(act)
                    progressDialog?.show()
                }
            }

            // **화면이 사라져도 이 반영은 끝까지 간다** (B-228 · [TransferPhase.IMPORT_APPLY]).
            // 교체와 시점 자료를 포함한 세계관 저장은 같은 트랜잭션에서 적용된다.
            enterPhase(TransferPhase.IMPORT_APPLY)
            val outcome = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    worldPackageImporter.import(contents, mode, overwriteTarget, extractDir, corruptImageEntries)
                }
            } catch (e: Exception) {
                android.util.Log.e("ExcelImporter", "World package import failed", e)
                // **고지는 취소와 무관하게 나간다** (B-228) — 종전에는 이 `withContext`가
                // 취소된 스코프에서 그 자리에 던져, 바로 아래에서 *"가장 값진 전환"*이라 적어 둔
                // 그 고지가 **정작 화면이 사라진 경우에만 통째로 사라졌다.**
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    dismissDialogSafely(progressDialog)
                    val messageRes = if (mode == com.novelcharacter.app.share.WorldPackageImporter.Mode.OVERWRITE) {
                        com.novelcharacter.app.R.string.world_package_import_failed_after_overwrite
                    } else {
                        com.novelcharacter.app.R.string.world_package_import_failed
                    }
                    deliverTerminal(
                        appContext.getString(com.novelcharacter.app.R.string.world_package_import_title),
                        appContext.getString(messageRes)
                    )
                }
                return
            }

            // 반영이 끝난 뒤의 결과 고지 — 반영을 끊지 않기로 했으므로 그 결과도 끊기지 않는다(B-228).
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                dismissDialogSafely(progressDialog)
                showWorldResultDialog(outcome)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // 화면이 사라져 끊겼다 — 고지는 [onScreenGone]이 이미 했다(B-228).
            throw e
        } catch (e: Exception) {
            android.util.Log.e("ExcelImporter", "World package import failed", e)
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                dismissDialogSafely(progressDialog)
                deliverTerminal(
                    appContext.getString(com.novelcharacter.app.R.string.world_package_import_title),
                    appContext.getString(com.novelcharacter.app.R.string.world_package_import_failed)
                )
            }
        } finally {
            extractDir.deleteRecursively()
        }
    }

    /** 형식 인식 실패의 원인별 메시지 — 일반 "가져오기 실패" 토스트 금지 (S-5). */
    private fun parseFailureMessage(parse: com.novelcharacter.app.share.WorldPackageParseResult): String {
        return when (parse) {
            is com.novelcharacter.app.share.WorldPackageParseResult.UnsupportedVersion ->
                appContext.getString(com.novelcharacter.app.R.string.world_package_unsupported_version, parse.found)
            is com.novelcharacter.app.share.WorldPackageParseResult.MissingEntry ->
                appContext.getString(com.novelcharacter.app.R.string.world_package_corrupted, parse.entryName)
            is com.novelcharacter.app.share.WorldPackageParseResult.Malformed ->
                appContext.getString(com.novelcharacter.app.R.string.world_package_corrupted, parse.entryName)
            else -> appContext.getString(com.novelcharacter.app.R.string.world_package_not_a_package)
        }
    }

    /**
     * 세계관 충돌에서 사용자가 고른 것 (B-56).
     *
     * **종전에는 이 자리가 `Mode?`였고, 그 `null`이 두 가지를 한 값에 담고 있었다** —
     * *"사용자가 건너뛰기를 골랐다"*와 *"물을 화면이 없었다"*. 부르는 쪽은 둘을 가릴 수 없어
     * 후자에서도 조용히 끝냈고, 그러면 **사용자는 파일을 열었는데 아무 일도 일어나지 않은
     * 것으로 본다.** 타입을 갈라 두면 그 혼동이 컴파일 단계에서 불가능해진다.
     */
    private sealed class ConflictChoice {
        data class Chosen(val mode: com.novelcharacter.app.share.WorldPackageImporter.Mode) : ConflictChoice()

        /** 사용자가 건너뛰기를 골랐거나 창을 닫았다 — 그 뜻대로 끝낸다. */
        object Skipped : ConflictChoice()

        /** 물을 화면이 없었다 — **아무것도 바꾸지 않았고, 그 사실을 말해야 한다.** */
        object NoScreen : ConflictChoice()
    }

    private suspend fun showWorldConflictDialog(
        universeName: String,
        conflict: com.novelcharacter.app.share.WorldPackageImporter.Conflict
    ): ConflictChoice {
        val activity = currentActivityRef?.get()
        if (activity == null || activity.isFinishing || activity.isDestroyed) return ConflictChoice.NoScreen
        return withContext(Dispatchers.Main) {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                val act = currentActivityRef?.get()
                if (act == null || act.isFinishing || act.isDestroyed) {
                    // 위에서 살아 있었는데 메인으로 건너오는 사이 사라졌다 — 같은 처분이다.
                    cont.resume(ConflictChoice.NoScreen, null)
                    return@suspendCancellableCoroutine
                }
                var resumed = false
                fun finish(mode: com.novelcharacter.app.share.WorldPackageImporter.Mode?) {
                    if (!resumed) {
                        resumed = true
                        cont.resume(
                            if (mode == null) ConflictChoice.Skipped else ConflictChoice.Chosen(mode),
                            null
                        )
                    }
                }
                val message = when {
                    conflict.byCode -> appContext.getString(
                        com.novelcharacter.app.R.string.world_package_conflict_code, universeName
                    )
                    conflict.target != null -> appContext.getString(
                        com.novelcharacter.app.R.string.world_package_conflict_name, universeName
                    )
                    else -> appContext.getString(
                        com.novelcharacter.app.R.string.world_package_conflict_name_multi,
                        universeName, conflict.nameMatches
                    )
                }
                val builder = MaterialAlertDialogBuilder(act)
                    .setTitle(com.novelcharacter.app.R.string.share_world_conflict_title)
                    .setMessage(message)
                    .setNegativeButton(com.novelcharacter.app.R.string.share_world_conflict_skip) { _, _ -> finish(null) }
                    .setOnCancelListener { finish(null) }
                if (conflict.target != null) {
                    builder.setPositiveButton(com.novelcharacter.app.R.string.share_world_conflict_overwrite) { _, _ ->
                        finish(com.novelcharacter.app.share.WorldPackageImporter.Mode.OVERWRITE)
                    }
                    builder.setNeutralButton(com.novelcharacter.app.R.string.share_world_conflict_new) { _, _ ->
                        finish(com.novelcharacter.app.share.WorldPackageImporter.Mode.AS_NEW)
                    }
                } else {
                    // 동명 세계관이 여럿 — 덮어쓰기 대상이 모호하므로 그 선택지는 내리지 않는다
                    builder.setPositiveButton(com.novelcharacter.app.R.string.share_world_conflict_new) { _, _ ->
                        finish(com.novelcharacter.app.share.WorldPackageImporter.Mode.AS_NEW)
                    }
                }
                builder.show()
            }
        }
    }

    private suspend fun confirmWorldOverwrite(target: com.novelcharacter.app.data.model.Universe, withoutTime: Boolean): Boolean {
        val characterCount = db.characterDao().getCharactersByUniverseList(target.id).size
        val replacedTime = withoutTime && db.temporalRecordDao().hasWorldTime(target.id)
        val activity = currentActivityRef?.get()
        if (activity == null || activity.isFinishing || activity.isDestroyed) return false
        return withContext(Dispatchers.Main) {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                val act = currentActivityRef?.get()
                if (act == null || act.isFinishing || act.isDestroyed) {
                    cont.resume(false, null)
                    return@suspendCancellableCoroutine
                }
                var resumed = false
                fun finish(confirmed: Boolean) {
                    if (!resumed) {
                        resumed = true
                        cont.resume(confirmed, null)
                    }
                }
                MaterialAlertDialogBuilder(act)
                    .setTitle(com.novelcharacter.app.R.string.share_world_conflict_overwrite)
                    .setMessage(buildString {
                        append(appContext.getString(
                            com.novelcharacter.app.R.string.world_package_overwrite_confirm,
                            target.name, characterCount
                        ))
                        if (replacedTime) {
                            append("\n\n")
                            append(appContext.getString(com.novelcharacter.app.R.string.world_package_overwrite_time_missing))
                        }
                    })
                    .setPositiveButton(com.novelcharacter.app.R.string.confirm) { _, _ -> finish(true) }
                    .setNegativeButton(com.novelcharacter.app.R.string.cancel) { _, _ -> finish(false) }
                    .setOnCancelListener { finish(false) }
                    .show()
            }
        }
    }

    private fun createWorldProgressDialog(act: Activity): AlertDialog {
        val dp16 = (16 * act.resources.displayMetrics.density).toInt()
        val dp8 = dp16 / 2
        val layout = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp16 * 2, dp16, dp16 * 2, dp16)
        }
        layout.addView(ProgressBar(act).apply { isIndeterminate = true })
        layout.addView(TextView(act).apply {
            text = appContext.getString(com.novelcharacter.app.R.string.world_package_importing)
            gravity = Gravity.CENTER
            setPadding(0, dp8, 0, 0)
        })
        return MaterialAlertDialogBuilder(act)
            .setTitle(appContext.getString(com.novelcharacter.app.R.string.world_package_import_title))
            .setView(layout)
            .setCancelable(false)
            .create()
    }

    private fun showWorldResultDialog(outcome: com.novelcharacter.app.share.WorldPackageImporter.Outcome) {
        val parts = mutableListOf<String>()
        if (outcome.novels > 0) parts.add("작품 ${outcome.novels}")
        if (outcome.characters > 0) parts.add("캐릭터 ${outcome.characters}")
        if (outcome.fieldDefinitions > 0) parts.add("필드 ${outcome.fieldDefinitions}")
        if (outcome.gradeSystems > 0) parts.add("등급 체계 ${outcome.gradeSystems}")
        if (outcome.fieldValues > 0) parts.add("필드값 ${outcome.fieldValues}")
        if (outcome.events > 0) parts.add("사건 ${outcome.events}")
        if (outcome.eventFieldValues > 0) parts.add("사건 필드값 ${outcome.eventFieldValues}")
        if (outcome.novelFieldValues > 0) parts.add("작품 필드값 ${outcome.novelFieldValues}")
        if (outcome.tags > 0) parts.add("태그 ${outcome.tags}")
        if (outcome.stateChanges > 0) parts.add("상태변화 ${outcome.stateChanges}")
        outcome.temporal?.let {
            if (it.records > 0) parts.add(appContext.getString(com.novelcharacter.app.R.string.world_package_temporal_records, it.records))
            if (it.orderLinks > 0) parts.add(appContext.getString(com.novelcharacter.app.R.string.world_package_temporal_order, it.orderLinks))
        }
        if (outcome.quotes > 0) parts.add("명대사 ${outcome.quotes}")
        if (outcome.relationships > 0) parts.add("관계 ${outcome.relationships}")
        if (outcome.relationshipChanges > 0) parts.add("관계변화 ${outcome.relationshipChanges}")
        if (outcome.factions > 0) parts.add("세력 ${outcome.factions}")
        if (outcome.factionMemberships > 0) parts.add("세력 소속 ${outcome.factionMemberships}")
        if (outcome.factionRelationships > 0) parts.add("세력 관계 ${outcome.factionRelationships}")
        // v6(B-118) — 축·판·상성은 뜻이 다른 셋이라 따로 센다. 이 줄이 없으면 대결이 담겨
        // 들어왔는지 사용자가 요약만 보고는 알 수 없다(그것을 아는 것이 이 판의 목적이다).
        if (outcome.duelAxes > 0) parts.add("대결 축 ${outcome.duelAxes}")
        if (outcome.duelMatches > 0) parts.add("대결 기록 ${outcome.duelMatches}")
        if (outcome.duelVerdicts > 0) parts.add("대결 상성 ${outcome.duelVerdicts}")
        if (outcome.libraryEntries > 0) parts.add("값 라이브러리 ${outcome.libraryEntries}")
        val nameBankTotal = outcome.nameBankNew + outcome.nameBankLinked
        if (nameBankTotal > 0) parts.add("이름 은행 $nameBankTotal")
        if (outcome.restoredImages > 0) parts.add("이미지 ${outcome.restoredImages}")

        val summary = appContext.getString(
            com.novelcharacter.app.R.string.world_package_import_done,
            outcome.universeName,
            if (parts.isEmpty()) appContext.getString(com.novelcharacter.app.R.string.import_result_empty)
            else parts.joinToString(", ")
        )
        val act = currentActivityRef?.get()
        if (act == null || !hasScreen()) {
            // 월드패키지도 같은 처분이다(B-56) — 알림에 건수를, 보관함에 안내 상세까지 싣는다.
            val (notice, stored) = offscreenBodies(summary, emptyList(), outcome.warnings)
            deliverOffscreen(
                appContext.getString(com.novelcharacter.app.R.string.world_package_import_title),
                notice,
                storedBody = stored
            )
            return
        }
        val message = if (outcome.warnings.isEmpty()) summary else "$summary\n\n⚠ ${outcome.warnings.size}건 안내"
        val builder = MaterialAlertDialogBuilder(act)
            .setTitle(appContext.getString(com.novelcharacter.app.R.string.world_package_import_title))
            .setMessage(message)
        if (outcome.warnings.isNotEmpty()) {
            builder.setNeutralButton(appContext.getString(com.novelcharacter.app.R.string.import_result_details)) { _, _ ->
                showWorldWarningsDialog(act, outcome.warnings)
            }
        }
        builder.setPositiveButton(appContext.getString(com.novelcharacter.app.R.string.confirm), null)
        builder.show()
    }

    private fun showWorldWarningsDialog(act: android.app.Activity, warnings: List<String>) {
        if (act.isFinishing || act.isDestroyed) return
        // 안내 줄은 경고 수만큼 늘어난다 — 상한 없이는 긴 목록이 잘린다(B-91).
        val scrollView = cappedScrollView(act)
        val textView = TextView(act).apply {
            text = warnings.joinToString("\n") { "• $it" }
            val dp16 = (16 * act.resources.displayMetrics.density).toInt()
            setPadding(dp16, dp16, dp16, dp16)
            setTextIsSelectable(true)
        }
        scrollView.addView(textView)
        MaterialAlertDialogBuilder(act)
            .setTitle(appContext.getString(com.novelcharacter.app.R.string.import_result_details))
            .setView(scrollView)
            .setPositiveButton(appContext.getString(com.novelcharacter.app.R.string.confirm), null)
            .show()
    }

    // ── ZIP에서 가져오기 ──

    private suspend fun importFromZip(
        zipTempFile: File,
        progress: TaskProgressDialog.Handle? = null,
        restoreTemporalBackup: Boolean = false
    ) {
        // 회차 계수는 이 가져오기 한 번의 것이다 — 지난 회차가 조기 반환으로 남긴 값을 비운다(PR #432 리뷰).
        pendingCorruptImageEntries = 0
        val extractDir = File(appContext.cacheDir, "import_extract_${System.currentTimeMillis()}")
        // 해제 구간의 취소는 안전하다 — 산출물이 전부 [extractDir] 안에 있고 아래 finally가
        // 통째로 지운다. 아직 DB에도 filesDir에도 쓴 것이 없다.
        //
        // **플래그는 스레드를 건넌다** (B-219 ③): 쓰는 쪽은 취소 버튼(메인), 읽는 쪽은 해제
        // 루프(IO)다. 캡처된 지역 `var`는 가시성 보장이 없어 **눌린 취소가 영영 안 보일 수
        // 있다** — 그러면 '취소 중'인 채로 압축이 끝까지 풀린다.
        val extractCancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        // 이 함수가 **직접 연** 진행 창. 이어받은 것(progress)은 연 쪽이 닫는다.
        // 아래 본문에는 조기 반환이 여럿이라(파일 없음·상한 초과·취소) 여기에 두지 않으면
        // 멈춘 가져오기의 창이 '진행 중'인 채로 영영 남는다 (B-219 ①).
        var ownedProgress: TaskProgressDialog.Handle? = null
        try {
            extractDir.mkdirs()

            // ZIP 해제
            var xlsxFile: File? = null
            var imageMapJson: String? = null
            val hasImages: Boolean

            // 해제 구간의 진행 창 — 복사 구간에서 이어받은 것이 있으면 그대로 쓴다(창을 다시
            // 띄우면 한 번의 가져오기에 창이 두 번 깜빡인다). 없으면(백업 복원처럼 복사 없이
            // 들어온 경로) 여기서 연다.
            val extractStage = appContext.getString(com.novelcharacter.app.R.string.import_progress_stage_extract)
            val entryTotal = ZipFile(zipTempFile).use { it.size() }
            val extractProgress = progress ?: showTaskProgress(
                total = entryTotal,
                stageRes = com.novelcharacter.app.R.string.import_progress_stage_extract
            ) { extractCancelled.set(true); markUserCancelled() }.also { ownedProgress = it }
            postProgress(extractProgress, 0, entryTotal, extractStage)

            // ZIP bomb 방어는 전체 파일 크기가 아니라 해제 지점에서 엔트리별로 수행한다
            // (엔트리 헤더의 크기 선언은 신뢰할 수 없으므로 실제 해제 바이트를 계수)
            ZipFile(zipTempFile).use { zip ->
                var imageCount = 0
                // 상한(엔트리 수)은 **시도한** 이미지 엔트리로 센다 — 깨져 건너뛴 장도 해제를 시도한
                // 일이다. 성공한 장만 세면 깨진 엔트리를 되풀이한 파일이 상한을 우회한다(PR #432 리뷰).
                var imageEntriesSeen = 0
                var imageTotalBytes = 0L
                var processed = 0
                for (entry in zip.entries()) {
                    // 이어받은 창은 취소 버튼이 복사 구간에서 붙은 것이라, 눌린 사실은 창이 들고
                    // 있다([Handle.isCancelled]). 새로 연 창은 위 람다가 플래그를 세운다.
                    if (extractCancelled.get() || extractProgress?.isCancelled == true) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(appContext, com.novelcharacter.app.R.string.import_cancelled, Toast.LENGTH_SHORT).show()
                        }
                        return
                    }
                    processed++
                    postProgress(extractProgress, processed, entryTotal, extractStage)
                    if (entry.isDirectory) continue
                    when {
                        entry.name == "data.xlsx" -> {
                            val target = File(extractDir, "data.xlsx")
                            xlsxFile = target
                            // 이 상한은 **파서 한계가 아니라 zip-bomb·디스크 방어**다 (B-8).
                            // 파싱 쪽 한계는 스트리밍 경로가 없앴으므로, 앱이 만든 큰 백업이
                            // 여기서 걸려 되돌아오지 못하는 일이 없도록 넉넉히 잡는다.
                            val copied = zip.getInputStream(entry).use { input ->
                                FileOutputStream(target).use { output -> copyWithLimit(input, output, MAX_EXTRACTED_XLSX_SIZE) }
                            }
                            if (copied > MAX_EXTRACTED_XLSX_SIZE) {
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(appContext, com.novelcharacter.app.R.string.import_xlsx_too_large, Toast.LENGTH_LONG).show()
                                }
                                return
                            }
                        }
                        entry.name == "image_map.json" -> {
                            val bos = java.io.ByteArrayOutputStream()
                            val copied = zip.getInputStream(entry).use { input -> copyWithLimit(input, bos, MAX_IMAGE_MAP_SIZE) }
                            if (copied > MAX_IMAGE_MAP_SIZE) {
                                // 비정상적으로 큰 매핑 파일은 무시 (이미지 재매핑 없이 데이터만 가져오기)
                                Log.w("ExcelImporter", "image_map.json exceeds limit, ignoring")
                                imageMapJson = null
                            } else {
                                imageMapJson = bos.toString(Charsets.UTF_8.name())
                            }
                        }
                        entry.name.startsWith("images/") -> {
                            if (imageEntriesSeen >= MAX_IMAGE_ENTRY_COUNT) {
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(appContext, com.novelcharacter.app.R.string.import_too_many_images, Toast.LENGTH_LONG).show()
                                }
                                return
                            }
                            val imageFile = File(extractDir, entry.name)
                            // zip-slip 방어 — 판정은 [ImagePathMatch.isInside] (B-106 ⓐ · R-39).
                            if (!com.novelcharacter.app.util.ImagePathMatch.isInside(imageFile.path, extractDir)) {
                                Log.w("ExcelImporter", "Skipping suspicious zip entry: ${entry.name}")
                                continue
                            }
                            imageFile.parentFile?.mkdirs()
                            imageEntriesSeen++
                            // **깨진 이미지 엔트리 한 장은 건너뛴다** — 위 [pendingCorruptImageEntries].
                            // data.xlsx가 깨진 것은 여기 오지 않는다(그쪽은 종전대로 실패다).
                            val copied = try {
                                zip.getInputStream(entry).use { input ->
                                    FileOutputStream(imageFile).use { output ->
                                        copyWithLimit(input, output, MAX_IMAGE_TOTAL_SIZE - imageTotalBytes)
                                    }
                                }
                            } catch (e: java.io.IOException) {
                                // ZipException(손상)·EOFException(잘림)만 건너뛴다 — 그 밖의 I/O 실패
                                // (디스크 가득 등)는 종전대로 가져오기 실패다.
                                if (e !is java.util.zip.ZipException && e !is java.io.EOFException) throw e
                                // **깨지기 전에 쓴 바이트도 총량 상한에 센다**(PR #432 리뷰) —
                                // 세지 않으면 깨진 엔트리를 되풀이한 파일이 8GB 상한을 우회한다.
                                imageTotalBytes += imageFile.length()
                                imageFile.delete()
                                pendingCorruptImageEntries++
                                Log.w("ExcelImporter", "Skipping corrupt image entry: ${entry.name}", e)
                                if (imageTotalBytes > MAX_IMAGE_TOTAL_SIZE) {
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(appContext, com.novelcharacter.app.R.string.import_images_too_large, Toast.LENGTH_LONG).show()
                                    }
                                    return
                                }
                                continue
                            }
                            imageTotalBytes += copied
                            if (imageTotalBytes > MAX_IMAGE_TOTAL_SIZE) {
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(appContext, com.novelcharacter.app.R.string.import_images_too_large, Toast.LENGTH_LONG).show()
                                }
                                return
                            }
                            imageCount++
                        }
                    }
                }
                hasImages = imageCount > 0
            }

            if (xlsxFile?.exists() != true) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(appContext, com.novelcharacter.app.R.string.import_zip_no_data, Toast.LENGTH_LONG).show()
                }
                return
            }

            // 이미지 경로 재매핑 생성
            val imagePathRemap = buildImageRemap(imageMapJson, extractDir)

            // 묻는 창을 띄우기 전에 진행 창을 닫는다 — 겹치면 어느 쪽이 살아 있는지 알 수 없다.
            dismissTaskProgress(extractProgress)

            // 가져오기 옵션 다이얼로그 표시
            enterPhase(TransferPhase.IMPORT_ASK)
            val options = showImportOptionsDialog(hasImages) ?: return reportAskUnanswered()

            // 선택 뒤의 두 구간(이미지 되살리기 · 분석)이 공유하는 창.
            //
            // **이 구간부터는 취소를 제공하지 않는다.** 되살린 이미지는 filesDir에 남는데 그것을
            // 가리킬 DB 행은 아직 안 들어왔으므로, 중간에 끊으면 참조 없는 파일이 남는다 —
            // R-26이 금지한 "조용한 반쪽 상태"다. 되돌리려면 이번에 만든 파일만 골라 지워야
            // 하는데, 재복원 멱등화(같은 경로로 매핑되는 기존 파일)와 섞여 있어 남의 이미지를
            // 지울 위험이 있다. 표시는 하되 끊지 않는 쪽이 안전하다.
            var stageProgress: TaskProgressDialog.Handle? = null
            try {
                // 이미지 복원: extractDir에서 filesDir로 복사
                pendingImageFailures = 0
                restoredImagePaths = emptyList()
                if (options.images && hasImages) {
                    // 총량은 재매핑 크기다 — restoreImages가 도는 대상이 정확히 그 집합이고
                    // (재매핑에 없는 원본은 건너뛴다), 실행과 같은 값을 쓰므로 갈리지 않는다.
                    val imagesStage = appContext.getString(com.novelcharacter.app.R.string.import_progress_stage_images)
                    stageProgress = showTaskProgress(
                        total = imagePathRemap.size,
                        stageRes = com.novelcharacter.app.R.string.import_progress_stage_images
                    )
                    // **화면이 사라져도 이 블록은 끝까지 간다** (B-228 · [TransferPhase.IMPORT_RESTORE_IMAGES]).
                    // 바로 위 주석이 *"이 구간부터는 취소를 제공하지 않는다"*고 선언해 두었는데,
                    // 프래그먼트 파괴는 그 선언을 무시하고 끊고 있었다 — 사용자에게는 못 끊게 해 놓고
                    // 화면 파괴로는 끊으면 계약이 한쪽에서만 지켜진다. 여기서 끊기면 filesDir에
                    // 반쯤 복사된 장과 절반만 옮겨진 이름 별칭·대결 참가자 경로가 남는다.
                    enterPhase(TransferPhase.IMPORT_RESTORE_IMAGES)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        val restored = restoreImages(imageMapJson, extractDir, imagePathRemap) { done, total ->
                            postProgress(stageProgress, done, total, imagesStage)
                        }
                        pendingImageFailures = restored.failedCount
                        // 가져오기가 실패하면 이 목록만 지운다(B-77) — DB는 한 트랜잭션이라 스스로 롤백된다.
                        restoredImagePaths = restored.createdPaths
                        // 복원은 원 파일이 없을 때 새 UUID로 자리를 잡는다 = 정리 폴더 토큰이 끊긴다.
                        // 별칭을 남겨 다른 기기에서 내보낸 사본도 같은 이미지로 이어지게 한다(C-1).
                        runCatching {
                            com.novelcharacter.app.util.FolderRoundtripPrefs.recordRenames(
                                appContext,
                                imagePathRemap.filter { (old, new) -> old != new }
                            )
                        }
                        // 같은 재매핑을 대결의 이미지 축도 따라간다(R-42). **이 기기에서도 일어난다** —
                        // 원 파일이 사라진 자리를 복원이 새 UUID로 채우면, 그 경로를 참가자로 담고
                        // 있던 판이 여기서 옮겨지지 않는 한 통째로 고아가 된다.
                        runCatching {
                            com.novelcharacter.app.data.repository.DuelRepository(db)
                                .followImageRenames(imagePathRemap.filter { (old, new) -> old != new })
                        }
                        runCatching {
                            com.novelcharacter.app.util.TemporalImageRecords
                                .followRenames(db, imagePathRemap.filter { (old, new) -> old != new })
                        }
                    }
                }

                // xlsx 가져오기
                val verifiedXlsx = xlsxFile ?: return  // already checked above
                importService.imagePathRemap = if (options.images) imagePathRemap else emptyMap()
                importFromXlsx(verifiedXlsx, options, stageProgress, restoreTemporalBackup)
            } finally {
                // **표는 어느 길로 나가든 비운다.** 종전에는 `importFromXlsx` 바로 뒤에 있어
                // 예외·취소로 나가면 이 회차의 개명 표가 서비스에 **남았고**, 다음 가져오기가
                // 그것을 든 채 돌았다. 지금은 무해하거나 옳은 쪽으로 접히지만(사슬을 따라가면
                // 이 기기에 실재하는 경로다) 다음 소비처가 그 성질을 물려받는다는 보장이 없다.
                importService.imagePathRemap = emptyMap()
                // **되살려 놓고 반영에 닿지 못한 장은 여기서 지운다** (B-228).
                // 미리보기·충돌 창에서 사용자가 취소하면 `importFromXlsx`가 **예외 없이** 돌아오므로
                // B-77의 되돌리기(그쪽은 catch에 있다)가 돌지 않는다 — 그러면 가리킬 행이 없는
                // 파일이 filesDir에 영영 남았다. 반영까지 간 회차는 그 자리에서 목록을 비우므로
                // 이 호출이 지울 것이 없다(멱등).
                rollbackRestoredImages()
                dismissTaskProgress(stageProgress)
            }

        } finally {
            // **지우기가 먼저다.** 아래 닫기는 메인으로 건너가는 suspend 호출이라 스코프가
            // 취소된 상태면 그 자리에서 던진다 — 순서가 반대면 해제 폴더가 캐시에 남는다.
            extractDir.deleteRecursively()
            // 옵션 창 취소 등 조기 반환에도 깨진 장 수가 다음 가져오기에 새지 않게 비운다(PR #432 리뷰).
            // 정상 경로는 결과에 싣고 이미 0으로 만들었다.
            pendingCorruptImageEntries = 0
            // 조기 반환·예외·취소 어느 쪽으로 나가도 내가 연 창은 닫는다 (B-219 ①).
            // 정상 경로는 옵션 창을 띄우기 전에 이미 닫았고, `dismiss`가 멱등이라 무해하다.
            dismissTaskProgress(ownedProgress)
        }
    }

    private fun buildImageRemap(imageMapJson: String?, extractDir: File): Map<String, String> {
        if (imageMapJson == null) return emptyMap()
        val gson = com.google.gson.Gson()
        val type = object : com.google.gson.reflect.TypeToken<Map<String, String>>() {}.type
        val originalMap: Map<String, String> = try {
            gson.fromJson(imageMapJson, type)
        } catch (_: Exception) { return emptyMap() }

        val remap = mutableMapOf<String, String>()
        val appDir = appContext.filesDir
        for ((originalPath, zipRelPath) in originalMap) {
            val extractedFile = File(extractDir, zipRelPath)
            // 매핑의 ZIP 쪽 경로도 해제 폴더 밖을 가리킬 수 없다 — 엔트리 이름에 거는 zip-slip
            // 방어(B-106 ⓐ · R-39)와 같은 판정이다. 없으면 `../../shared_prefs/…` 같은 매핑이
            // 앱 내부 파일을 그림으로 복사해 들였다. restoreImages는 이 표에 없는 항목을 건너뛴다.
            if (!com.novelcharacter.app.util.ImagePathMatch.isInside(extractedFile.path, extractDir)) {
                Log.w("ExcelImporter", "Skipping image_map entry outside extract dir: $zipRelPath")
                continue
            }
            if (!extractedFile.exists()) continue
            // 같은 기기 재복원 멱등화: 원경로 파일이 이미 있으면 자기 자신으로 매핑한다
            // (파일명이 UUID라 경로 일치 = 같은 파일). 새 UUID 발급 시 복원마다 파일·meta가
            // 복제되고 링크 그룹이 기존 멤버 합산으로 팽창하던 문제 차단. restoreImages는
            // destFile.exists()로 복사를 건너뛴다.
            // **앱 저장소 안의 원경로만** 자기 자신으로 잇는다 — 매핑의 원경로는 파일에 적힌 글자라
            // `databases/…`처럼 그림이 아닌 기존 파일을 가리킬 수 있다. 그런 항목은 아래에서
            // 새 이름의 사본으로 복원된다(그림은 살고, 엉뚱한 파일이 그림 자리에 들어오지 않는다).
            if (com.novelcharacter.app.util.ImagePathMatch.isInside(originalPath, appDir) &&
                runCatching { File(originalPath).exists() }.getOrDefault(false)) {
                remap[originalPath] = originalPath
                continue
            }
            // 원 파일명의 프리픽스·확장자 보존 — 복원 후에도 앱관리 이미지 분류(img_=라이브러리 임포트 등)와
            // 파일 형식 표기가 유지된다 ("char_" 고정 하드코딩이던 것을 교정, G3)
            val origName = File(originalPath).name
            val prefix = com.novelcharacter.app.util.StorageAnalyzer.IMAGE_PREFIXES
                .firstOrNull { origName.startsWith(it) } ?: "char_"
            val ext = origName.substringAfterLast('.', "").ifBlank { "jpg" }
            val newFileName = "$prefix${UUID.randomUUID()}.$ext"
            val newPath = File(appDir, newFileName).absolutePath
            remap[originalPath] = newPath
        }
        return remap
    }

    /**
     * 해제된 이미지를 filesDir로 되살린다.
     *
     * [onProgress]는 (처리한 장, 전체 장)을 받는다 — 전체는 [imagePathRemap]의 크기다.
     * 이 루프가 도는 대상이 정확히 그 집합이라(재매핑에 없는 원본은 건너뛴다) 총량과 실행이
     * 갈리지 않는다(R-26: 따로 세면 막대가 100%를 넘거나 못 미친 채 끝난다).
     *
     * @return 복원 실패 수와 이번에 새로 만든 경로 ([RestoreImagesOutcome]).
     */
    private fun restoreImages(
        imageMapJson: String?, extractDir: File, imagePathRemap: Map<String, String>,
        onProgress: ((Int, Int) -> Unit)? = null
    ): RestoreImagesOutcome {
        if (imageMapJson == null) return RestoreImagesOutcome()
        val gson = com.google.gson.Gson()
        val type = object : com.google.gson.reflect.TypeToken<Map<String, String>>() {}.type
        val originalMap: Map<String, String> = try {
            gson.fromJson(imageMapJson, type)
        } catch (_: Exception) { return RestoreImagesOutcome() }

        val total = imagePathRemap.size
        var processed = 0
        var failedCount = 0
        val created = mutableListOf<String>()
        for ((originalPath, zipRelPath) in originalMap) {
            val newPath = imagePathRemap[originalPath] ?: continue
            processed++
            onProgress?.invoke(processed, total)
            val extractedFile = File(extractDir, zipRelPath)
            // buildImageRemap이 이미 걸렀다 — 두 함수가 같은 매핑을 따로 읽으므로 여기서도 막는다.
            if (!com.novelcharacter.app.util.ImagePathMatch.isInside(extractedFile.path, extractDir)) { failedCount++; continue }
            if (!extractedFile.exists()) { failedCount++; continue }
            val destFile = File(newPath)
            // 이미 있는 목적지는 건드리지 않는다 — 그래서 아래 copyTo에 닿는 것은
            // **전부 이번에 새로 만드는 파일**이고, 되돌릴 때 남의 이미지를 지울 일이 없다(B-77).
            if (destFile.exists()) continue
            try {
                extractedFile.copyTo(destFile)
                created.add(newPath)
            } catch (_: Exception) { failedCount++ }
        }
        return RestoreImagesOutcome(failedCount, created)
    }

    /**
     * [restoreImages]의 결과.
     *
     * @param createdPaths **이번에 새로 만든** 파일만. 이미 있던 목적지는 들어오지 않으므로
     *   실패 되돌리기가 기존 이미지를 건드리지 않는다(B-77 처방 ②).
     */
    private data class RestoreImagesOutcome(
        val failedCount: Int = 0,
        val createdPaths: List<String> = emptyList()
    )

    /**
     * 가져오기가 실패했을 때 **이번에 만든 이미지 파일만** 지운다 (B-77 처방 ②).
     *
     * `importAll`은 전체가 한 트랜잭션이라 DB는 스스로 롤백된다 — 트랜잭션 밖에서 먼저 복사된
     * 이 파일들만 남으므로 여기서 짝을 맞춘다. 파일 삭제가 실패해도 조용히 넘긴다:
     * 이미 실패를 알리는 중이고, 남은 파일은 다음 가져오기가 같은 경로로 덮어쓴다.
     *
     * **이름 별칭(`FolderRoundtripPrefs.recordRenames`)은 되돌리지 않는다 — 실패 반경을
     * 재어 두고 그러기로 한 것이다** (B-230 ⓒ, 2026.08.16).
     *
     * 그 쓰기는 SharedPreferences라 **DB 트랜잭션 밖이고 `apply()`라 롤백이라는 개념이 없다.**
     * 그래서 가져오기가 실패하면 별칭만 살아남는다. 남는 것의 반경은 이렇다:
     * - 가리키는 새 경로의 파일은 바로 위에서 지워지므로 **별칭은 없는 파일을 가리킨다.**
     *   읽는 쪽(정리 폴더 토큰 잇기)은 실재하지 않는 경로에서 아무것도 찾지 못하고 넘어간다.
     * - 장부는 `putRenameBounded`로 상한이 걸려 있어 **무한히 쌓이지 않는다.**
     *
     * ⚠️ 종전 이 자리는 *"다시 시도하면 같은 재매핑이 나와 별칭이 그대로 유효하다"*라고
     * 적혀 있었는데 **사실이 아니다** — 원 파일이 없는 자리를 복원은 `UUID.randomUUID()`로
     * 채우므로(아래 `newFileName`) 재시도는 **다른 경로**를 만들고 별칭이 하나 더 는다.
     * 그래도 되돌리지 않는 판단은 그대로다: 상한이 걸린 장부에 죽은 항목 하나가 느는 것이,
     * 트랜잭션 밖 저장소를 트랜잭션과 짝 맞추려 드는 것보다 싸다.
     */
    private fun rollbackRestoredImages() {
        val paths = restoredImagePaths
        restoredImagePaths = emptyList()
        if (paths.isEmpty()) return
        var deleted = 0
        for (p in paths) {
            if (runCatching { File(p).delete() }.getOrDefault(false)) deleted++
        }
        Log.i("ExcelImporter", "import failed — rolled back $deleted/${paths.size} restored images")
    }

    // ── XLSX에서 가져오기 ──

    /**
     * 가져오기 원본을 연다 — 파일 크기에 따라 DOM/스트리밍을 고른다 (B-8 / 색출 로드맵 6).
     *
     * **경로가 둘이어도 해석은 하나다.** 두 구현 모두 [ImportWorkbook]이고, 값 정규화는
     * [ExcelCellValue] 하나를 탄다(`ImportSource.kt` 참조). 그래서 어느 경로로 읽든 같은
     * 파일은 같은 값이 된다 — 왕복 무결성이 구조적으로 보존된다.
     *
     * **DOM을 남겨 둔 이유:** 검증된 기준을 버리지 않기 위해서다. 작은 파일은 종전 그대로
     * 돌고, 스트리밍은 종전이라면 **거부되거나 OOM으로 죽던** 크기에서만 켜진다.
     */
    private fun openImportSource(xlsxFile: File): OpenedImportSource {
        val budget = domParseBudgetBytes()
        // **구형 .xls는 크기와 무관하게 DOM으로 간다** (2026.08.22).
        //
        // 스트리밍 리더는 원리적으로 OOXML 전용이다(`OPCPackage.open`). 그런데 이 함수는
        // **형식이 아니라 크기만** 보고 경로를 골랐고, `importFromXlsx`의 입구는 `PLAIN_XLSX`와
        // `LEGACY_OLE2`를 같이 받는다. 그래서 예산을 넘는 .xls가 스트리밍으로 흘러가
        // `OLE2NotOfficeXmlFileException`을 냈고, 호출부의 `catch`가 그것을
        // `UnsupportedFileFormatException`으로 접어 **"이 파일은 엑셀 통합문서가 아닙니다 —
        // CSV는 …"**라는 거짓 고지로 거절했다. 멀쩡한 통합문서이고, 같은 파일이 예산 이하였다면
        // 그냥 열렸을 것이다. 문구가 CSV 변환을 권해 엉뚱한 교정으로 보내기까지 했다.
        // 예산 하한이 8MB인데 .xls는 65,536행까지 담으므로 닿는 크기다.
        //
        // **앞 판이 암호 파일에서 이미 고친 부류의 남은 절반이다** — `ImportFileFormat`이
        // *"판정이 파일이 아니라 어느 여는 경로를 탔는가에 붙어 있었다 — 파일 크기라는 무관한
        // 축이 문구를 갈랐다"*고 적으며 `ENCRYPTED_WORKBOOK`만 파일 쪽으로 옮겼고,
        // `LEGACY_OLE2`는 그대로 크기가 경로를 정하게 남아 있었다. 이제 셋 다 파일이 정한다.
        //
        // DOM이 이 크기를 못 버티면 아래 `OutOfMemoryError` 갈래가 받는다 — 다만 그쪽의
        // 스트리밍 폴백도 .xls에는 소용이 없으므로 형식을 함께 본다.
        val isLegacyOle2 = ImportFileFormat.detect(xlsxFile) == ImportFileKind.LEGACY_OLE2
        if (!isLegacyOle2 && xlsxFile.length() > budget) {
            Log.i("ExcelImporter", "streaming import: ${xlsxFile.length()} bytes > budget $budget")
            val wb = StreamingImportWorkbook(xlsxFile)
            return OpenedImportSource(wb, closer = wb)
        }
        return try {
            val poi = xlsxFile.inputStream().use { WorkbookFactory.create(it) }
            OpenedImportSource(DomImportWorkbook(poi), closer = poi)
        } catch (oom: OutOfMemoryError) {
            // 예산 안이라 DOM으로 갔는데도 이 기기 힙엔 벅찼다 — 조용히 죽는 대신 스트리밍으로 물러선다.
            // **여는 단계에서만** 폴백한다: 이 시점엔 DB에 쓴 것이 없어 다시 시작해도 안전하다
            // (importAll 도중의 OOM을 여기서 되잡으면 부분 반영 위에 두 번 쓰게 된다).
            Log.w("ExcelImporter", "DOM open OOM — falling back to streaming", oom)
            // .xls에는 스트리밍이 없다 — 폴백해 봐야 형식 오류로 바뀔 뿐이라 사실대로 던진다.
            if (isLegacyOle2) throw oom
            val wb = StreamingImportWorkbook(xlsxFile)
            OpenedImportSource(wb, closer = wb)
        }
    }

    /**
     * DOM(XSSFWorkbook)으로 열어도 좋은 파일 크기 상한.
     *
     * XSSF DOM은 XMLBeans 객체 그래프를 모든 시트에 대해 동시에 들고 있어 실사용에서 파일
     * 크기의 **10~20배** 힙을 쓴다. 그래서 고정 상수가 아니라 이 기기의 힙에서 역산한다 —
     * 상수로 두면 힙이 작은 기기에서는 여전히 죽고, 큰 기기에서는 공연히 스트리밍으로 샌다.
     * 힙의 1/4을 DOM 파싱에 허용한다고 보고 12배를 나눈 값이며, 양끝은 상식선에서 자른다.
     */
    private fun domParseBudgetBytes(): Long {
        val maxHeap = Runtime.getRuntime().maxMemory()
        return (maxHeap / 4 / 12).coerceIn(8L * 1024 * 1024, 64L * 1024 * 1024)
    }

    /**
     * 연 원본과 그 자원. [ImportWorkbook]은 닫는 방법을 모르므로 닫개를 따로 들고 다닌다.
     *
     * 어느 경로로 열렸는지는 **사용자에게 알리지 않는다** — 두 경로의 결과가 같다는 것이
     * 이 설계의 전제이므로(설계 문서 "사용자에겐 투명, 임계값 자동"), 알릴 것이 있다면
     * 그것은 결함이지 정보가 아니다. 진단은 [openImportSource]의 로그가 남긴다.
     */
    private class OpenedImportSource(
        val source: ImportWorkbook,
        private val closer: java.io.Closeable
    ) : java.io.Closeable {
        override fun close() = closer.close()
    }

    private suspend fun importFromXlsx(
        xlsxFile: File,
        options: ExportOptions = ExportOptions(),
        progress: TaskProgressDialog.Handle? = null,
        restoreTemporalBackup: Boolean = false
    ) {
        var opened: OpenedImportSource? = null
        // 분석 구간의 창 — 앞 구간에서 이어받은 것이 있으면 그것을 그대로 쓴다.
        var stageProgress: TaskProgressDialog.Handle? = progress
        // 실패 고지가 "어디서 멈췄는가"를 말하려면 마지막 진행 지점이 catch에서도 보여야 한다(B-77 처방 ③).
        // **진행 보고는 각 단계가 '끝났을 때' 오므로 이것은 마지막으로 '끝낸' 단계다** —
        // 실패한 단계는 그다음이다. 문구도 그렇게 말한다(모르는 것을 아는 척하지 않는다).
        var lastDonePhase = ""
        var lastDoneRows = 0

        // **여는 것부터 분석 구간이다** (B-228). `openImportSource`는 대형 파일에서 오래 걸리는데
        // 구간을 그 뒤에 세우면, 그동안 화면이 사라져도 [TransferInterruption]이 *"돌던 것이
        // 없다"*로 읽어 침묵한다 — 이 판이 없애려는 그 침묵이 바로 여기 남는다.
        enterPhase(TransferPhase.IMPORT_ANALYZE)
        try {
            org.apache.poi.openxml4j.util.ZipSecureFile.setMinInflateRatio(0.01)
            // 압축비(setMinInflateRatio)로 zip-bomb를 막고, 엔트리 크기 상한은 POI 허용 최댓값까지 열어
            // 대형 백업의 압축 해제된 시트 XML이 상한에 걸려 거부되지 않게 한다.
            org.apache.poi.openxml4j.util.ZipSecureFile.setMaxEntrySize(POI_MAX_ENTRY_SIZE)

            opened = try {
                openImportSource(xlsxFile)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: org.apache.poi.EncryptedDocumentException) {
                // 암호가 걸린 것은 통합문서가 **맞다** — "형식이 아니다"로 말하면 CSV 변환
                // 안내가 오답이 된다(콜드 검토 2026.08.20). 처분은 아래와 같은 부류다
                // (아무것도 돌기 전의 거절 → 토스트, 이력 없음).
                android.util.Log.e("ExcelImporter", "Workbook is password-protected", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        appContext,
                        com.novelcharacter.app.R.string.import_workbook_encrypted,
                        Toast.LENGTH_LONG
                    ).show()
                }
                return
            } catch (e: Exception) {
                // **형식 문제로 단정할 수 있는 부류만 형식 안내를 낸다** — 통합문서가 아닌
                // 파일은 POI가 UnsupportedFileFormatException 계열로, 스트리밍 파서는 zip이
                // 아니라는 ZipException으로 거절한다. 그 밖(캐시 읽기 실패 등)은 형식이 아니라
                // 읽기의 실패이므로 종전 일반 실패 경로로 던진다 — 멀쩡한 형식에 "통합문서가
                // 아니다"라고 단정하면 사용자를 CSV 변환으로 보낸다(확인 없는 단정 금지 — B-225).
                // **이 목록은 이제 방어선이다** — 정체 판정은 열기 전에 [ImportFileFormat]이
                // 파일에 물어서 끝낸다(같은 문구를 가리키므로 둘이 갈리지 않는다). 여기 남는
                // 것은 OLE2 머리를 달고도 POI가 열지 못한 부류(깨진 구형 .xls 등)다.
                val notWorkbook = e is org.apache.poi.UnsupportedFileFormatException ||
                    e is org.apache.poi.EmptyFileException ||
                    e is java.util.zip.ZipException
                if (!notWorkbook) throw e
                // 일반 실패 창은 "그 단계의 시트를 확인"하라고 안내하는데, 통합문서가 아닌
                // 파일(csv를 확장자만 바꾼 것 등)에는 확인할 시트가 없다. 아직 아무것도 돌기
                // 전의 거절이므로 토스트로 남긴다(OTHER_ZIP과 같은 처분 — deliverTerminal
                // KDoc의 경계). 이력에도 남기지 않는다(같은 근거).
                android.util.Log.e("ExcelImporter", "Cannot open file as a workbook", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        appContext,
                        com.novelcharacter.app.R.string.import_not_workbook,
                        Toast.LENGTH_LONG
                    ).show()
                }
                return
            }
            val workbook = opened.source

            // Phase 1: 분석 구간의 진행 창(작업형 · R-26).
            //
            // 총량(행 수)은 [ExcelImportService.analyzeAll]이 세므로 **첫 보고가 와야 안다**.
            // 그때까지는 총량 0 = 불확정으로 두고, 첫 보고에서 막대가 확정으로 바뀐다 —
            // 모르는 동안 퍼센트를 지어내지 않는다(R-26 후단).
            val analyzeStage = appContext.getString(com.novelcharacter.app.R.string.import_progress_stage_analyze)
            if (stageProgress == null) {
                stageProgress = showTaskProgress(
                    total = 0,
                    stageRes = com.novelcharacter.app.R.string.import_progress_stage_analyze
                )
            } else {
                postProgress(stageProgress, 0, 0, analyzeStage)
            }
            val analyzeWindow = stageProgress

            // Phase 2: 백업 내용 분석. 읽기만 하므로 화면이 사라지면 끊는다(끊어도 바뀐 것이 없다 —
            // 구간은 이 함수 머리에서 이미 세웠다).
            val temporalAnalysis = if (restoreTemporalBackup && options.stateChanges) {
                importService.analyzeTemporalBackup(workbook)
            } else null
            val baseAnalysis = importService.analyzeAll(workbook, options, restoreTemporalBackup) { p ->
                postProgress(
                    analyzeWindow, p.processedRows, p.totalRows,
                    appContext.getString(
                        com.novelcharacter.app.R.string.import_progress_stage_detail,
                        analyzeStage, p.currentPhase
                    )
                )
            }
            val analysis = if (temporalAnalysis != null) {
                baseAnalysis.copy(categories = baseAnalysis.categories + temporalAnalysis)
            } else baseAnalysis

            // 묻는 창(미리보기·충돌 해결) 앞에서는 진행 창을 닫는다.
            dismissTaskProgress(stageProgress)
            stageProgress = null

            // Phase 3: 미리보기 + 전략 선택 다이얼로그
            enterPhase(TransferPhase.IMPORT_ASK)
            val (strategy, deleteOpts) = showRestorePreviewDialog(analysis)
                ?: return reportAskUnanswered()
            val effectiveOptions = if (deleteOpts.hasAny) options.copy(deleteOptions = deleteOpts) else options

            // Phase 3.5: 동명이인 충돌 해결 다이얼로그
            // OVERWRITE 전략은 기존 데이터 전부 삭제 후 재삽입이므로 충돌 해결 불필요
            val resolvedConflicts: Map<String, CharacterConflict> = if (
                strategy != ImportStrategy.OVERWRITE && analysis.characterConflicts.isNotEmpty()
            ) {
                showConflictResolutionDialog(analysis.characterConflicts)
                    ?: return reportAskUnanswered()
            } else {
                emptyMap()
            }

            // Phase 3.6: 시점 기록 — 앱과 파일이 다르게 고친 항목을 사용자가 직접 고른다(설계 D-6).
            val temporalChoices = analysis.temporal?.takeIf { it.needsDecision }?.let {
                askTemporalReview(it) ?: return reportAskUnanswered()
            } ?: TemporalSheetImport.Choices()

            // Phase 4: 실제 가져오기 진행.
            //
            // **이 구간은 취소를 제공하지 않는다.** 전략(덮어쓰기·병합)이 여러 표에 걸쳐 반영되므로
            // 중간에 끊으면 반쯤 덮인 DB가 남는다 — 항목 단위로 완결되지 않는 작업이라
            // R-26이 취소를 요구하지 않는 자리다(반쪽 상태 금지가 우선한다).
            //
            // **화면 파괴도 이 구간을 끊지 못한다** (B-228 · [TransferPhase.IMPORT_APPLY]).
            // 종전에는 바로 위 문장이 사용자에게만 걸려 있었다 — 취소 버튼은 없는데
            // 프래그먼트 파괴(회전 포함)는 `cleanup()`으로 통째로 끊었다. 트랜잭션이 롤백해 주어
            // DB가 반쯤 덮이지는 않았지만, **사용자는 몇 분을 기다린 반영을 회전 한 번에 잃고
            // 그 사실조차 듣지 못했다.** 지금은 끝까지 가고, 화면이 없으면 결과를
            // [showResultDialog]가 알림·보관함으로 보낸다(B-56).
            //
            // 파일이 옮긴 날짜가 탄생·사망 사건과 어긋나면 반영은 통째로 되돌려진다. 그때는 묻는 구간으로
            // 돌아가 답을 받고 처음부터 다시 반영한다.
            var lifeDates = LifeDateAnswers()
            while (true) {
                enterPhase(TransferPhase.IMPORT_APPLY)
                val unresolved = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    val applyStage = appContext.getString(com.novelcharacter.app.R.string.import_progress_stage_apply)
                    stageProgress = showTaskProgress(
                        total = 0,
                        stageRes = com.novelcharacter.app.R.string.import_progress_stage_apply
                    )
                    val applyWindow = stageProgress

                    // 진행 콜백이 이미 시트 이름과 행 수를 나르므로 따로 세지 않는다 — 따로 세면 갈린다.
                    val result = try { importService.importAll(
                        workbook, effectiveOptions, strategy, resolvedConflicts, restoreTemporalBackup, temporalChoices, lifeDates
                    ) { p ->
                        lastDonePhase = p.currentPhase
                        lastDoneRows = p.processedRows
                        postProgress(
                            applyWindow, p.processedRows, p.totalRows,
                            appContext.getString(
                                com.novelcharacter.app.R.string.import_progress_stage_detail,
                                applyStage, p.currentPhase
                            )
                        )
                    } } catch (e: LifeDateUnresolved) {
                        // 반영하는 동안 화면이 사라졌으면 물을 수 없다. 묻지 못한 것은 진행하지 않는다.
                        if (hasScreen()) {
                            enterPhase(TransferPhase.IMPORT_ASK)
                            return@withContext e
                        }
                        reportAskUnanswered()
                        return@withContext null
                    }

                    if (pendingImageFailures > 0) {
                        result.warnings.add("${pendingImageFailures}개 이미지 복원 실패")
                        pendingImageFailures = 0
                    }
                    if (pendingCorruptImageEntries > 0) {
                        // **맨 앞에 둔다** — 빈 앱 복원은 행마다 *"새로 생성됨"* 안내가 수천 줄 붙어,
                        // 끝에 달면 상세·이력의 길이 상한에 잘려 **유일하게 데이터가 빠진 사실이 안 보인다.**
                        result.warnings.add(
                            0,
                            appContext.getString(
                                com.novelcharacter.app.R.string.import_corrupt_image_entries,
                                pendingCorruptImageEntries
                            )
                        )
                        pendingCorruptImageEntries = 0
                    }
                    // 여기까지 왔으면 트랜잭션이 커밋됐다 — 되살린 이미지는 이제 가리킬 행이 있다.
                    restoredImagePaths = emptyList()

                    // **결과 창보다 먼저 묻는다** — 요약이 처분을 말할 수 있어야 한다(요청 ⑤).
                    // 커밋 뒤이므로 이 시점에 값은 이미 보존되어 있고 이력도 서 있다.
                    applyDeathWhileAliveChoices(result)

                    val message = buildResultMessage(result)
                    withContext(Dispatchers.Main) {
                        stageProgress?.dismiss()
                        showResultDialog(result, message)
                    }
                    null
                } ?: return
                dismissTaskProgress(stageProgress)
                stageProgress = null
                lifeDates = askLifeDates(unresolved, lifeDates) ?: return reportAskUnanswered()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // 화면이 사라져 끊겼다 — **실패가 아니다.** 고지는 [onScreenGone]이 이미 했다(B-228).
            // 되살린 이미지만 걷고 그대로 던져 스코프를 정직하게 닫는다(삼키면 취소가 완료로 보인다).
            rollbackRestoredImages()
            throw e
        } catch (e: Exception) {
            android.util.Log.e("ExcelImporter", "Import failed", e)
            rollbackRestoredImages()
            withContext(Dispatchers.Main) {
                stageProgress?.dismiss()
                showImportFailedDialog(lastDonePhase, lastDoneRows)
            }
        } catch (oom: OutOfMemoryError) {
            // 여는 단계는 openImportSource가 스트리밍으로 물러서므로, 여기 오는 것은 그 뒤(분석·반영)의
            // OOM이다. 그 지점은 이미 DB에 쓰고 있을 수 있어 자동 재시도가 위험하다 —
            // Error는 위 Exception catch로 안 잡히므로 여기서 받아 조용한 크래시 대신 원인을 알린다(변수 제어).
            try { opened?.close() } catch (_: Exception) {}
            opened = null
            android.util.Log.e("ExcelImporter", "Import out of memory", oom)
            // OOM도 트랜잭션은 롤백된다 — 트랜잭션 밖에서 만든 이미지 파일만 남으므로 함께 지운다(B-77).
            rollbackRestoredImages()
            withContext(Dispatchers.Main) {
                stageProgress?.dismiss()
                // 작업이 한참 돈 뒤의 종결 고지다 — OOM은 큰 파일에서 나고, 큰 파일일수록
                // 사용자가 기다리다 앱을 벗어나 있다(B-56).
                logImportResult(
                    com.novelcharacter.app.util.OpResult.failure(
                        com.novelcharacter.app.util.OpResult.CAT_EXCEL,
                        appContext.getString(com.novelcharacter.app.R.string.import_failed_title),
                        appContext.getString(com.novelcharacter.app.R.string.import_oom)
                    )
                )
                deliverTerminal(
                    appContext.getString(com.novelcharacter.app.R.string.import_failed_title),
                    appContext.getString(com.novelcharacter.app.R.string.import_oom)
                )
            }
        } finally {
            // 어느 갈래로 빠져나가든 진행 창은 닫힌다 — 위 catch들이 이미 닫았어도 무해하다.
            withContext(kotlinx.coroutines.NonCancellable) { dismissTaskProgress(stageProgress) }
            try { opened?.close() } catch (e: Exception) { android.util.Log.w("ExcelImporter", "Failed to close workbook", e) }
            // 실패·OOM으로 빠져나가면 ZIP 회차가 세어 둔 이미지 복원 실패 수가 남아, 다음
            // 가져오기(이미지와 무관한 xlsx 포함)의 성공 결과에 지난 회차의 "N개 이미지 복원
            // 실패" **거짓 경고**가 붙는다 — 계수를 가져오기 한 번의 수명으로 좁힌다.
            // (성공 갈래는 소비 직후 이미 0이라 이 대입은 무해하다.)
            pendingImageFailures = 0
            pendingCorruptImageEntries = 0
        }
    }

    // ── 복원 미리보기 + 전략 선택 다이얼로그 ──

    /**
     * @return Pair(strategy, deleteOptions). null이면 **묻지 못했다**(사용자 취소이거나 화면이 없다) —
     *   부르는 쪽이 [reportAskUnanswered]로 그 뜻을 가른다(B-228).
     *
     * **종전에는 화면이 없으면 `MERGE`를 골라 그대로 반영했다.** 미리보기를 건너뛴 채
     * 백업 전체가 병합되는 자리라, 이 판이 셋 중 가장 급하게 고친 곳이다.
     */
    private suspend fun showRestorePreviewDialog(analysis: RestoreAnalysis): Pair<ImportStrategy, DeleteOptions>? {
        val activity = currentActivityRef?.get()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            return null
        }

        return withContext(Dispatchers.Main) {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                val act = currentActivityRef?.get()
                if (act == null || act.isFinishing || act.isDestroyed) {
                    // 위에서 살아 있었는데 메인으로 건너오는 사이 사라졌다 — 같은 처분이다.
                    cont.resume(null, null)
                    return@suspendCancellableCoroutine
                }

                val dp = act.resources.displayMetrics.density
                val dp8 = (8 * dp).toInt()
                val dp16 = (16 * dp).toInt()

                // 범주 블록이 파일에 담긴 범주 수만큼 쌓이고 삭제 옵션까지 붙는다 —
                // 상한 없이는 아래쪽 옵션과 버튼이 화면 밖으로 밀린다(B-91).
                val scrollView = cappedScrollView(act)
                val container = LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp16, dp16, dp16, dp8)
                }
                scrollView.addView(container)

                // 카테고리별 분석 결과
                // (`hasAnyChange`가 여기 있었다 — **아무도 읽지 않는 지역 변수**였다. B-187이
                //  '비움'을 더하며 그 식을 함께 고치려다 발견했고, 고칠 것이 아니라 없앨 것이었다.
                //  범주별 '변경 없음' 판정은 아래 블록이 각자 하고 있다.)
                // **덮어쓰기가 실제로 지우는 범주만 센다** (B-263 ⓑ). 앱 설정은 가져오기에
                // 지우는 경로가 없어 여기 들어오면 *"앱 설정 N개를 삭제합니다"*라는 거짓 고지가
                // 경고문에 실린다 — 범주별 *"백업에 없음: N개"* 줄은 참이라 그대로 남는다.
                val totalOnlyInDb = analysis.categories
                    // 아래 삭제 목록과 **같은 모집단**이다 — 못 읽은 시트를 여기만 세면 경고가 뜨고
                    // 목록은 비는 거짓 경고가 된다(PR #440 리뷰).
                    .filter { it.deletedByOverwrite && !it.sheetUnreadable }
                    .sumOf { it.onlyInDb.coerceAtLeast(0) }

                for (cat in analysis.categories) {
                    val catLayout = LinearLayout(act).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(0, dp8 / 2, 0, dp8 / 2)
                    }

                    val labelText = TextView(act).apply {
                        text = cat.label
                        setTypeface(null, Typeface.BOLD)
                        textSize = 14f
                    }
                    catLayout.addView(labelText)

                    // B-102 ⓑ: 실행되지 않을 행은 '신규'가 아니라 '건너뜀'이다.
                    // "신규 N건"이라 예고해 놓고 아무것도 넣지 않으면 미리보기가 거짓말이 된다.
                    fun addSkippedLine() {
                        if (cat.skippedCount <= 0) return
                        catLayout.addView(TextView(act).apply {
                            text = appContext.getString(
                                com.novelcharacter.app.R.string.restore_preview_skipped, cat.skippedCount)
                            textSize = 11f
                            setPadding(dp8, 0, 0, 0)
                        })
                    }

                    // B-187: 비움은 신규도 변경도 아니면서 **값을 지운다** — 따로 말한다.
                    // '건너뜀'과 같은 방식(0이면 줄 자체가 없다)이라 다른 범주의 화면은 그대로다.
                    fun addClearedLine() {
                        if (cat.clearedCount <= 0) return
                        catLayout.addView(TextView(act).apply {
                            text = appContext.getString(
                                com.novelcharacter.app.R.string.restore_preview_cleared, cat.clearedCount)
                            textSize = 11f
                            setPadding(dp8, 0, 0, 0)
                        })
                    }

                    if (cat.newCount == 0 && cat.updateCount == 0 && cat.clearedCount == 0 && cat.inBackup > 0) {
                        val detailText = TextView(act).apply {
                            text = appContext.getString(com.novelcharacter.app.R.string.restore_preview_no_change) +
                                    "  (${appContext.getString(com.novelcharacter.app.R.string.restore_preview_db_info, cat.existingTotal, cat.onlyInDb.coerceAtLeast(0))})"
                            textSize = 12f
                            setPadding(dp8, 0, 0, 0)
                        }
                        catLayout.addView(detailText)
                    } else if (cat.inBackup == 0) {
                        val detailText = TextView(act).apply {
                            text = appContext.getString(com.novelcharacter.app.R.string.restore_preview_no_data, cat.existingTotal)
                            textSize = 12f
                            setPadding(dp8, 0, 0, 0)
                        }
                        catLayout.addView(detailText)
                    } else {
                        val summaryText = TextView(act).apply {
                            text = appContext.getString(com.novelcharacter.app.R.string.restore_preview_summary,
                                cat.newCount, cat.updateCount, cat.unchangedCount)
                            textSize = 12f
                            setPadding(dp8, 0, 0, 0)
                        }
                        catLayout.addView(summaryText)
                        val dbInfoText = TextView(act).apply {
                            text = appContext.getString(com.novelcharacter.app.R.string.restore_preview_db_info,
                                cat.existingTotal, cat.onlyInDb.coerceAtLeast(0))
                            textSize = 11f
                            setPadding(dp8, 0, 0, 0)
                            alpha = 0.7f
                        }
                        catLayout.addView(dbInfoText)
                    }
                    addClearedLine()
                    addSkippedLine()
                    for (detail in cat.details) {
                        catLayout.addView(TextView(act).apply {
                            text = detail
                            textSize = 12f
                            setPadding(dp8, 0, 0, 0)
                        })
                    }

                    container.addView(catLayout)
                }

                // 구분선
                val divider = android.view.View(act).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 1
                    ).apply { setMargins(0, dp8, 0, dp8) }
                    setBackgroundColor(0x33888888)
                }
                container.addView(divider)

                // 전략 선택
                val strategyLabel = TextView(act).apply {
                    text = appContext.getString(com.novelcharacter.app.R.string.restore_strategy_label)
                    setTypeface(null, Typeface.BOLD)
                    textSize = 14f
                    setPadding(0, 0, 0, dp8)
                }
                container.addView(strategyLabel)

                val radioGroup = RadioGroup(act)
                val mergeRadio = RadioButton(act).apply {
                    id = android.view.View.generateViewId()
                    text = appContext.getString(com.novelcharacter.app.R.string.restore_strategy_merge)
                    isChecked = true
                }
                radioGroup.addView(mergeRadio)
                val mergeDesc = TextView(act).apply {
                    text = appContext.getString(com.novelcharacter.app.R.string.restore_strategy_merge_desc)
                    textSize = 12f
                    setPadding(dp16 * 2, 0, 0, dp8)
                    alpha = 0.7f
                }
                radioGroup.addView(mergeDesc)

                val overwriteRadio = RadioButton(act).apply {
                    id = android.view.View.generateViewId()
                    text = appContext.getString(com.novelcharacter.app.R.string.restore_strategy_overwrite)
                }
                radioGroup.addView(overwriteRadio)
                val overwriteDesc = TextView(act).apply {
                    text = appContext.getString(com.novelcharacter.app.R.string.restore_strategy_overwrite_desc)
                    textSize = 12f
                    setPadding(dp16 * 2, 0, 0, 0)
                    alpha = 0.7f
                }
                radioGroup.addView(overwriteDesc)

                // **읽지 못한 행의 몫이 `onlyInDb`에 섞여 있는가** — 덮어쓰기 경고와 병합
                // 삭제 목록이 **함께 쓰는 판정**이다. 두 갈래가 같은 `onlyInDb`를 근거로
                // 지우므로 사유의 거짓됨도 똑같이 성립한다: 종전에는 덮어쓰기 쪽만 그 사실을
                // 밝히고 병합 쪽은 *"캐릭터 (3개)"*라고만 적어, 사용자가 **파일에 적혀 있는
                // 항목**을 '파일에 없다'는 근거로 체크해 지웠다.
                //
                // **판정은 목록마다 그 목록의 모집단으로 한다**(R-51 — 고지가 가리키는 수와
                // 고지를 켜는 근거가 같은 행에서 나와야 한다). 종전에는 판정 **하나**를 두
                // 목록이 같이 썼는데 **두 목록의 모집단이 다르다**: 덮어쓰기는
                // `deletedByOverwrite`인 범주만 지우고, 병합 삭제는 `deletableKeys`인 범주만
                // 목록에 올린다. 그래서 어느 목록에도 안 뜨는 범주가 읽히지 않았다는 이유로
                // **그 목록과 무관한 경고**가 붙었다.
                val overwriteDeleteCats = analysis.categories
                    .filter { it.deletedByOverwrite && !it.sheetUnreadable && it.onlyInDb > 0 }
                val unreadMixedInOverwrite = overwriteDeleteCats.any { it.skippedCount > 0 }

                // 덮어쓰기 경고
                val overwriteWarning = TextView(act).apply {
                    visibility = android.view.View.GONE
                    textSize = 12f
                    setPadding(dp16 * 2, dp8 / 2, 0, 0)
                    setTextColor(0xFFFF5722.toInt())
                }

                // **읽지 못한 행의 몫이 이 수에 섞여 있다** (2026.08.22).
                //
                // 수 자체는 맞다 — 삭제는 `id !in matchedIds`로 도는데 건너뛴 행은 매칭 id를
                // 만들지 않으므로 그 항목은 **실제로 지워진다.** 틀린 것은 *사유*였다:
                // 종전 문구가 *"DB에만 있는 데이터"* · *"백업에 없음"*이라 적어, **파일에
                // 적혀 있는데 앱이 못 읽은 항목**까지 *파일에 없다*는 근거로 지우게 했다.
                // 사용자가 취소할지 정하는 근거가 그 사유이므로(개발 의도 2번 — 변수 제어),
                // 문구를 *"이 파일이 갱신하지 않는"*으로 바꾸고 섞임을 한 줄로 밝힌다.
                if (totalOnlyInDb > 0) {
                    val deleteParts = overwriteDeleteCats
                        .map { appContext.getString(com.novelcharacter.app.R.string.restore_overwrite_delete_item, it.label, it.onlyInDb) }
                    overwriteWarning.text = appContext.getString(
                        com.novelcharacter.app.R.string.restore_overwrite_warning,
                        deleteParts.joinToString(", ")
                    ) + if (unreadMixedInOverwrite) {
                        "\n" + appContext.getString(
                            com.novelcharacter.app.R.string.restore_overwrite_unread_note)
                    } else ""
                }
                radioGroup.addView(overwriteWarning)

                container.addView(radioGroup)

                // MERGE 모드 항목별 삭제 옵션 (삭제 지원 카테고리만 표시)
                val deletableKeys = setOf("characters", "timeline", "stateChanges", "quotes", "relationships",
                    "relationshipChanges", "nameBank", "factions", "factionMemberships", "factionRelationships")
                // 열 이름 행을 못 찾아 가져오기가 건너뛸 시트는 지울 수 없다 — 올리면 거짓 예고다(PR #440 리뷰).
                val deletableCats = analysis.categories.filter { it.onlyInDb > 0 && it.key in deletableKeys && !it.sheetUnreadable }
                // 이 목록의 모집단으로 다시 잰다 — 위 덮어쓰기 판정과 대상이 다르다.
                val unreadMixedInDelete = deletableCats.any { it.skippedCount > 0 }
                val deleteSectionLabel = TextView(act).apply {
                    text = appContext.getString(com.novelcharacter.app.R.string.restore_merge_delete_option)
                    setTypeface(null, Typeface.BOLD)
                    textSize = 13f
                    setPadding(0, dp16, 0, dp8 / 2)
                    visibility = if (deletableCats.isNotEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                }
                container.addView(deleteSectionLabel)

                // 덮어쓰기 경고와 **같은 문구**를 단다 — 두 갈래가 같은 수를 근거로 지운다.
                val deleteUnreadNote = TextView(act).apply {
                    text = appContext.getString(
                        com.novelcharacter.app.R.string.restore_overwrite_unread_note)
                    textSize = 12f
                    setPadding(dp16, 0, 0, dp8 / 2)
                    setTextColor(0xFFFF5722.toInt())
                    visibility = android.view.View.GONE
                }
                container.addView(deleteUnreadNote)

                // 카테고리별 체크박스 생성
                data class DeleteCatCheckbox(val key: String, val checkbox: CheckBox)
                val deleteCatCheckboxes = mutableListOf<DeleteCatCheckbox>()
                val deleteContainer = LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp16, 0, 0, 0)
                    visibility = if (deletableCats.isNotEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                }
                for (cat in deletableCats) {
                    val cb = CheckBox(act).apply {
                        // 40줄 위 덮어쓰기 경고가 쓰는 것과 **같은 서식 리소스**다 —
                        // 손으로 짜면 두 자리의 표기가 갈린다.
                        text = appContext.getString(
                            com.novelcharacter.app.R.string.restore_overwrite_delete_item,
                            cat.label, cat.onlyInDb)
                        textSize = 13f
                    }
                    deleteContainer.addView(cb)
                    deleteCatCheckboxes.add(DeleteCatCheckbox(cat.key, cb))
                }
                container.addView(deleteContainer)

                // OVERWRITE 선택 시 삭제 옵션 숨김
                radioGroup.setOnCheckedChangeListener { _, checkedId ->
                    overwriteWarning.visibility = if (checkedId == overwriteRadio.id && totalOnlyInDb > 0) {
                        android.view.View.VISIBLE
                    } else {
                        android.view.View.GONE
                    }
                    val showDelete = checkedId == mergeRadio.id && deletableCats.isNotEmpty()
                    deleteSectionLabel.visibility = if (showDelete) android.view.View.VISIBLE else android.view.View.GONE
                    deleteContainer.visibility = if (showDelete) android.view.View.VISIBLE else android.view.View.GONE
                    deleteUnreadNote.visibility =
                        if (showDelete && unreadMixedInDelete) android.view.View.VISIBLE else android.view.View.GONE
                }

                MaterialAlertDialogBuilder(act)
                    .setTitle(com.novelcharacter.app.R.string.restore_preview_title)
                    .setView(scrollView)
                    .setPositiveButton(com.novelcharacter.app.R.string.restore_action) { _, _ ->
                        val strategy = if (overwriteRadio.isChecked) ImportStrategy.OVERWRITE else ImportStrategy.MERGE
                        // 카테고리별 삭제 옵션 수집
                        val deleteOpts = if (mergeRadio.isChecked) {
                            val checked = deleteCatCheckboxes.filter { it.checkbox.isChecked }.map { it.key }.toSet()
                            DeleteOptions(
                                characters = "characters" in checked,
                                timeline = "timeline" in checked,
                                stateChanges = "stateChanges" in checked,
                                quotes = "quotes" in checked,
                                relationships = "relationships" in checked,
                                relationshipChanges = "relationshipChanges" in checked,
                                nameBank = "nameBank" in checked,
                                factions = "factions" in checked,
                                factionMemberships = "factionMemberships" in checked,
                                factionRelationships = "factionRelationships" in checked
                            )
                        } else DeleteOptions()
                        cont.resume(Pair(strategy, deleteOpts), null)
                    }
                    .setNegativeButton(com.novelcharacter.app.R.string.cancel) { _, _ ->
                        cont.resume(null, null)
                    }
                    .setOnCancelListener {
                        cont.resume(null, null)
                    }
                    .show()
            }
        }
    }

    /** 파일이 옮긴 출생·사망 날짜가 사건과 어긋날 때 묻는다. null이면 고르지 않았거나 물을 화면이 없었다. */
    private suspend fun askLifeDates(unresolved: LifeDateUnresolved, given: LifeDateAnswers): LifeDateAnswers? =
        withContext(Dispatchers.Main) {
            val act = currentActivityRef?.get()
            if (act == null || act.isFinishing || act.isDestroyed) return@withContext null
            val pending = LifeDatePrompt.Pending(unresolved, given)
            val dialog = LifeDateDialog.show(act, pending)
            try {
                pending.reply.await()
            } finally {
                dialog.dismiss()
            }
        }

    private suspend fun askTemporalReview(review: TemporalSheetImport.Review): TemporalSheetImport.Choices? =
        withContext(Dispatchers.Main) {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                val act = currentActivityRef?.get()
                if (act == null || act.isFinishing || act.isDestroyed) cont.resume(null, null)
                else TemporalReviewDialog.show(act, review) { cont.resume(it, null) }
            }
        }

    // ── 동명이인 충돌 해결 다이얼로그 ──

    /** @return null이면 **묻지 못했다** — 부르는 쪽이 [reportAskUnanswered]로 그 뜻을 가른다(B-228). */
    private suspend fun showConflictResolutionDialog(
        conflicts: List<CharacterConflict>
    ): Map<String, CharacterConflict>? {
        val activity = currentActivityRef?.get()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            // 물을 화면이 없다 — 동명이인의 처분을 대신 정해 주지 않는다(B-228).
            return null
        }

        // 사전에 소설 제목 및 세계관 이름 로드 (IO 스레드)
        val novelTitleCache = mutableMapOf<Long, String>()
        val novelUniverseNameCache = mutableMapOf<Long, String?>()
        for (conflict in conflicts) {
            for (char in conflict.existingCharacters) {
                val nid = char.novelId ?: continue
                if (nid !in novelTitleCache) {
                    val novel = db.novelDao().getNovelById(nid)
                    novelTitleCache[nid] = novel?.title
                        ?: appContext.getString(com.novelcharacter.app.R.string.duplicate_novel_none)
                    val univName = novel?.universeId?.let { db.universeDao().getUniverseById(it)?.name }
                    novelUniverseNameCache[nid] = univName
                }
            }
        }

        return withContext(Dispatchers.Main) {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                val act = currentActivityRef?.get()
                if (act == null || act.isFinishing || act.isDestroyed) {
                    // 위에서 살아 있었는데 메인으로 건너오는 사이 사라졌다 — 같은 처분이다.
                    cont.resume(null, null)
                    return@suspendCancellableCoroutine
                }

                val dp = act.resources.displayMetrics.density
                val dp8 = (8 * dp).toInt()
                val dp16 = (16 * dp).toInt()

                // 충돌 블록이 이름 충돌 건수만큼 쌓인다 — 상한 없이는 뒤쪽 선택지가 잘린다(B-91).
                val scrollView = cappedScrollView(act).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }
                val container = LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp16, dp8, dp16, dp8)
                }
                scrollView.addView(container)

                // 안내 메시지
                val messageView = TextView(act).apply {
                    text = appContext.getString(com.novelcharacter.app.R.string.import_conflict_message, conflicts.size)
                    textSize = 13f
                    setPadding(0, 0, 0, dp8)
                }
                container.addView(messageView)

                // 충돌별 RadioGroup 매핑
                data class ConflictUI(
                    val conflict: CharacterConflict,
                    val radioGroup: RadioGroup,
                    val skipRadioId: Int,
                    val updateRadios: Map<Int, Long>,
                    val cleanupCheckboxes: Map<Int, CheckBox> = emptyMap()  // updateRadioId → CheckBox
                )
                val conflictUIs = mutableListOf<ConflictUI>()

                for (conflict in conflicts) {
                    // 구분선
                    val divider = android.view.View(act).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, 1
                        ).apply { setMargins(0, dp8, 0, dp8) }
                        setBackgroundColor(0x33888888)
                    }
                    container.addView(divider)

                    // 행 정보
                    val rowLabel = TextView(act).apply {
                        text = appContext.getString(com.novelcharacter.app.R.string.import_conflict_row_format,
                            conflict.excelRowIndex, conflict.excelName)
                        setTypeface(null, Typeface.BOLD)
                        textSize = 13f
                    }
                    container.addView(rowLabel)

                    if (!conflict.excelNovelTitle.isNullOrBlank()) {
                        val novelLabel = TextView(act).apply {
                            text = "  작품: ${conflict.excelNovelTitle}"
                            textSize = 11f
                            alpha = 0.7f
                        }
                        container.addView(novelLabel)
                    }

                    // 선택지 RadioGroup
                    val radioGroup = RadioGroup(act).apply {
                        setPadding(dp8, dp8 / 2, 0, 0)
                    }

                    // 옵션 1: 건너뛰기
                    val skipRadio = RadioButton(act).apply {
                        id = android.view.View.generateViewId()
                        text = appContext.getString(com.novelcharacter.app.R.string.import_conflict_skip)
                        textSize = 12f
                    }
                    radioGroup.addView(skipRadio)

                    // 옵션 2: 동명이인으로 새로 생성 (기본값)
                    val createNewRadio = RadioButton(act).apply {
                        id = android.view.View.generateViewId()
                        text = appContext.getString(com.novelcharacter.app.R.string.import_conflict_create_new)
                        textSize = 12f
                        isChecked = true
                    }
                    radioGroup.addView(createNewRadio)

                    // 옵션 3+: 기존 캐릭터 업데이트 (매칭된 캐릭터당 1개)
                    val updateRadios = mutableMapOf<Int, Long>()
                    val cleanupCheckboxes = mutableMapOf<Int, CheckBox>()
                    val importingSheetName = conflict.sheetName
                    for (existing in conflict.existingCharacters) {
                        val novelTitle = existing.novelId?.let { nid ->
                            novelTitleCache[nid]
                        } ?: appContext.getString(com.novelcharacter.app.R.string.duplicate_novel_none)
                        val updateRadio = RadioButton(act).apply {
                            id = android.view.View.generateViewId()
                            text = appContext.getString(com.novelcharacter.app.R.string.import_conflict_update_format,
                                existing.name, novelTitle)
                            textSize = 12f
                        }
                        updateRadios[updateRadio.id] = existing.id
                        radioGroup.addView(updateRadio)

                        // 세계관이 다른 캐릭터면 필드 정리 체크박스 추가
                        val existingUniverseName = existing.novelId?.let { novelUniverseNameCache[it] }
                        if (existingUniverseName != null
                            && existingUniverseName != importingSheetName
                            && importingSheetName != UNCLASSIFIED_SHEET_NAME) {
                            val cleanupCb = CheckBox(act).apply {
                                text = appContext.getString(com.novelcharacter.app.R.string.import_conflict_cleanup_fields,
                                    existingUniverseName)
                                textSize = 11f
                                alpha = 0.85f
                                setPadding((32 * dp).toInt(), 0, 0, 0)
                                visibility = android.view.View.GONE
                                isChecked = true
                            }
                            cleanupCheckboxes[updateRadio.id] = cleanupCb
                            radioGroup.addView(cleanupCb)
                        }
                    }

                    // 라디오 선택 변경 시 해당 체크박스만 표시
                    radioGroup.setOnCheckedChangeListener { _, checkedId ->
                        cleanupCheckboxes.values.forEach { it.visibility = android.view.View.GONE }
                        cleanupCheckboxes[checkedId]?.visibility = android.view.View.VISIBLE
                    }

                    container.addView(radioGroup)
                    conflictUIs.add(ConflictUI(conflict, radioGroup, skipRadio.id, updateRadios, cleanupCheckboxes))
                }

                MaterialAlertDialogBuilder(act)
                    .setTitle(com.novelcharacter.app.R.string.import_conflict_title)
                    .setView(scrollView)
                    .setPositiveButton(com.novelcharacter.app.R.string.import_conflict_confirm) { _, _ ->
                        // 각 충돌의 선택 결과 수집
                        val resultMap = mutableMapOf<String, CharacterConflict>()
                        for (ui in conflictUIs) {
                            val checkedId = ui.radioGroup.checkedRadioButtonId
                            val key = "${ui.conflict.sheetName}:${ui.conflict.excelRowIndex}"
                            val selectedExistingId = ui.updateRadios[checkedId]
                            val resolution = when {
                                selectedExistingId != null -> ConflictResolution.UPDATE_EXISTING
                                checkedId == ui.skipRadioId -> ConflictResolution.SKIP
                                else -> ConflictResolution.CREATE_NEW
                            }
                            val cleanupOldFields = if (selectedExistingId != null) {
                                ui.cleanupCheckboxes[checkedId]?.isChecked == true
                            } else false
                            resultMap[key] = ui.conflict.copy(
                                resolution = resolution,
                                selectedExistingId = selectedExistingId,
                                cleanupOldFields = cleanupOldFields
                            )
                        }
                        cont.resume(resultMap, null)
                    }
                    .setNegativeButton(com.novelcharacter.app.R.string.duplicate_action_cancel) { _, _ ->
                        cont.resume(null, null)
                    }
                    .setOnCancelListener {
                        cont.resume(null, null)
                    }
                    .show()
            }
        }
    }

    // ── 생존인데 사망연도가 적힌 행의 행별 토글 (요청 ⑤ · 2026.11.29) ──

    /**
     * **생존인데 사망연도가 적힌** 캐릭터의 처분을 묻고 적용한다.
     *
     * 기본은 **전체 선택**(= 사망 이력으로 등록)이고, 해제한 캐릭터만 연동을 끄고 자동
     * 등록분을 거둔다. 묻는 자리가 커밋 **뒤**인 근거는
     * [ExcelImportService.collectDeathWhileAlive]의 KDoc에 있다.
     *
     * **못 물었을 때의 처분은 형제 창 셋과 다르다**(사용자 확정 Q3) — 그쪽은 아직 아무것도
     * 반영하지 않은 자리라 멈추는 것이 맞지만, 여기는 이미 커밋됐고 **등록해 둔 상태가 아무
     * 값도 잃지 않는 쪽**이다. 그래서 그대로 두고 건수와 바로잡을 경로를 고지한다
     * (결과 상세·보관함이 그 줄을 싣는다).
     */
    private suspend fun applyDeathWhileAliveChoices(result: ImportResult) {
        val rows = result.deathWhileAlive.toList()
        if (rows.isEmpty()) return
        val keep = showDeathWhileAliveDialog(rows)
        if (keep == null) {
            result.warnings.add(
                appContext.getString(
                    com.novelcharacter.app.R.string.death_while_alive_import_unanswered, rows.size
                )
            )
            return
        }
        val optOut = rows.map { it.characterId }.filter { it !in keep }
        if (optOut.isNotEmpty()) {
            runCatching { importService.applyDeathWhileAliveOptOut(optOut) }
                .onFailure { android.util.Log.w("ExcelImporter", "Death link opt-out failed", it) }
        }
        result.warnings.add(
            appContext.getString(
                com.novelcharacter.app.R.string.death_while_alive_import_applied,
                keep.size, optOut.size
            )
        )
    }

    /**
     * @return 사망 이력으로 **등록해 둘** 캐릭터 id. `null`이면 **묻지 못했다**(화면 없음·취소) —
     *   부르는 쪽이 고지로 가른다(위 KDoc. 형제 창들의 [reportAskUnanswered]와 처분이 다르다).
     */
    private suspend fun showDeathWhileAliveDialog(
        rows: List<com.novelcharacter.app.excel.DeathWhileAliveRow>
    ): Set<Long>? {
        val activity = currentActivityRef?.get()
        if (activity == null || activity.isFinishing || activity.isDestroyed) return null

        return withContext(Dispatchers.Main) {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                val act = currentActivityRef?.get()
                if (act == null || act.isFinishing || act.isDestroyed) {
                    // 위에서 살아 있었는데 메인으로 건너오는 사이 사라졌다 — 형제 창들과 같은 처분.
                    cont.resume(null, null)
                    return@suspendCancellableCoroutine
                }
                val dp = act.resources.displayMetrics.density
                val dp8 = (8 * dp).toInt()
                val dp16 = (16 * dp).toInt()

                // 행이 캐릭터 수만큼 쌓인다 — 상한 없이는 뒤쪽 행과 버튼이 잘린다(B-91).
                val scrollView = cappedScrollView(act).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }
                val container = LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp16, dp8, dp16, dp8)
                }
                scrollView.addView(container)

                container.addView(TextView(act).apply {
                    text = appContext.getString(
                        com.novelcharacter.app.R.string.death_while_alive_import_message
                    )
                    textSize = 13f
                    setPadding(0, 0, 0, dp8)
                })

                // **재개는 한 번만, 모든 경로에서.** 버튼·취소·닫힘·화면 파괴가 모두 이 문을
                // 지난다 — 닫힘 리스너는 버튼 처리 뒤에도 불리므로 멱등이어야 한다.
                val answered = java.util.concurrent.atomic.AtomicBoolean(false)
                fun finish(answer: Set<Long>?) {
                    if (!answered.compareAndSet(false, true)) return
                    pendingDeathLinkAsk = null
                    cont.resume(answer, null)
                }
                pendingDeathLinkAsk = { finish(null) }

                val boxes = mutableMapOf<Long, CheckBox>()
                // 전체 선택 — 행이 많을 때 한 번에 되돌릴 자리가 없으면 해제가 편도가 된다(원칙 04).
                val selectAll = CheckBox(act).apply {
                    text = appContext.getString(
                        com.novelcharacter.app.R.string.death_while_alive_import_select_all
                    )
                    isChecked = true
                    minHeight = (48 * dp).toInt()
                }
                container.addView(selectAll)

                for (row in rows) {
                    val label = buildString {
                        append(
                            if (row.novelTitle.isBlank()) {
                                appContext.getString(
                                    com.novelcharacter.app.R.string.death_while_alive_import_row,
                                    row.characterName, row.deathYear
                                )
                            } else {
                                appContext.getString(
                                    com.novelcharacter.app.R.string.death_while_alive_import_row_novel,
                                    row.characterName, row.novelTitle, row.deathYear
                                )
                            }
                        )
                        // 표준연도 기준으로 이미 죽어 있는 행은 그 사실을 꼬리에 적는다 —
                        // 같은 조합이지만 뜻이 다르다(그쪽은 정합성 카드가 뒤따른다).
                        if (row.pastDeath && row.standardYear != null) {
                            append('\n')
                            append(
                                appContext.getString(
                                    com.novelcharacter.app.R.string.death_while_alive_import_row_past,
                                    row.standardYear
                                )
                            )
                        }
                    }
                    val box = CheckBox(act).apply {
                        text = label
                        isChecked = true
                        minHeight = (48 * dp).toInt()
                    }
                    boxes[row.characterId] = box
                    container.addView(box)
                }

                selectAll.setOnCheckedChangeListener { _, checked ->
                    boxes.values.forEach { it.isChecked = checked }
                }

                MaterialAlertDialogBuilder(act)
                    .setTitle(
                        appContext.getString(
                            com.novelcharacter.app.R.string.death_while_alive_import_title, rows.size
                        )
                    )
                    .setView(scrollView)
                    .setPositiveButton(com.novelcharacter.app.R.string.import_conflict_confirm) { _, _ ->
                        finish(boxes.filterValues { it.isChecked }.keys.toSet())
                    }
                    .setNegativeButton(com.novelcharacter.app.R.string.duplicate_action_cancel) { _, _ ->
                        finish(null)
                    }
                    .setOnCancelListener { finish(null) }
                    // 뒤로·바깥 터치·명시적 닫기까지 **같은 문**을 지난다(위 `finish`).
                    .setOnDismissListener { finish(null) }
                    .show()
            }
        }
    }

    // ── 가져오기 옵션 다이얼로그 ──

    /** @return null이면 **묻지 못했다** — 부르는 쪽이 [reportAskUnanswered]로 그 뜻을 가른다(B-228). */
    private suspend fun showImportOptionsDialog(hasImages: Boolean): ExportOptions? {
        val activity = currentActivityRef?.get()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            // 물을 화면이 없다 — 기본값으로 대신 정해 주지 않는다(B-228).
            return null
        }

        return withContext(Dispatchers.Main) {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                val checked = ExportOptions.ALL.toBooleanArray()
                // 이미지 옵션: ZIP에 이미지가 있을 때만 기본 선택
                checked[checked.size - 1] = hasImages

                // 항목 선택 창은 [ExportOptionsDialog]가 단일 소스 — 내보내기와 **같은 창**이라
                // '전부 선택/해제'가 양쪽에 함께 붙는다(종전엔 내보내기에만 있었다).
                // isActive 가드: 버튼과 취소 리스너는 서로 배타적이지만, 두 번 resume 되면
                // 크래시다. 값싼 가드로 그 가능성 자체를 없앤다.
                ExportOptionsDialog.showForImport(
                    context = activity,
                    initial = checked,
                    onConfirm = { if (cont.isActive) cont.resume(it, null) },
                    onCancel = { if (cont.isActive) cont.resume(null, null) }
                )
            }
        }
    }

    // ── 결과 메시지 ──

    private fun buildResultMessage(result: ImportResult): String {
        val r = appContext.resources
        val parts = mutableListOf<String>()
        val charTotal = result.newCharacters + result.updatedCharacters
        val eventTotal = result.newEvents + result.updatedEvents

        if (result.newUniverses > 0 || result.updatedUniverses > 0)
            parts.add(r.getString(com.novelcharacter.app.R.string.import_result_universes, result.newUniverses + result.updatedUniverses))
        if (result.newNovels > 0 || result.updatedNovels > 0)
            parts.add(r.getString(com.novelcharacter.app.R.string.import_result_novels, result.newNovels + result.updatedNovels))
        if (result.newFields > 0 || result.updatedFields > 0)
            parts.add(r.getString(com.novelcharacter.app.R.string.import_result_fields, result.newFields + result.updatedFields))
        val gsTotal = result.newGradeSystems + result.updatedGradeSystems
        if (gsTotal > 0) parts.add("등급 체계 ${gsTotal}건")
        if (result.deletedGradeSystems > 0) parts.add("등급 체계 삭제 ${result.deletedGradeSystems}건")
        val dfTotal = result.newDefaultFields + result.updatedDefaultFields
        if (dfTotal > 0) parts.add("기본 필드 ${dfTotal}건")
        // 찾지 못한 연결은 **거부가 아니라 강등**이며(B-119, 설계 1-5), 조용히 넘기지 않는다.
        if (result.demotedDefaultFieldLinks > 0)
            parts.add("기본 필드 연결 ${result.demotedDefaultFieldLinks}건을 찾지 못해 일반 필드로 두었습니다")
        if (charTotal > 0) {
            parts.add(if (result.updatedCharacters > 0) {
                r.getString(com.novelcharacter.app.R.string.import_result_characters_updated, charTotal, result.updatedCharacters)
            } else {
                r.getString(com.novelcharacter.app.R.string.import_result_characters, charTotal)
            })
        }
        if (eventTotal > 0) {
            parts.add(if (result.updatedEvents > 0) {
                r.getString(com.novelcharacter.app.R.string.import_result_events_updated, eventTotal, result.updatedEvents)
            } else {
                r.getString(com.novelcharacter.app.R.string.import_result_events, eventTotal)
            })
        }
        val scTotal = result.newStateChanges + result.updatedStateChanges
        if (scTotal > 0) {
            parts.add(if (result.updatedStateChanges > 0) {
                r.getString(com.novelcharacter.app.R.string.import_result_state_changes_updated, scTotal, result.updatedStateChanges)
            } else {
                r.getString(com.novelcharacter.app.R.string.import_result_state_changes, scTotal)
            })
        }
        val temporalTotal = result.newTemporalRecords + result.updatedTemporalRecords
        if (temporalTotal > 0) {
            parts.add(r.getString(com.novelcharacter.app.R.string.import_result_temporal, temporalTotal, result.updatedTemporalRecords))
        }
        // 명대사 (사용자 요청 2026.08.20) — 상태 변화와 같은 모양으로 갱신 수를 함께 적는다.
        val quoteTotal = result.newQuotes + result.updatedQuotes
        if (quoteTotal > 0) {
            parts.add(if (result.updatedQuotes > 0) {
                r.getString(com.novelcharacter.app.R.string.import_result_quotes_updated, quoteTotal, result.updatedQuotes)
            } else {
                r.getString(com.novelcharacter.app.R.string.import_result_quotes, quoteTotal)
            })
        }
        val relTotal = result.newRelationships + result.updatedRelationships
        if (relTotal > 0) parts.add(r.getString(com.novelcharacter.app.R.string.import_result_relationships, relTotal))
        // **신규와 갱신을 함께 센다** — 형제 '관계'가 그 모양이다(`relTotal`). 종전에는 신규만
        // 세어, 이미 있는 관계 변화의 연도·유형만 고친 왕복이 이 줄을 통째로 잃었다.
        val rcTotal = result.newRelationshipChanges + result.updatedRelationshipChanges
        if (rcTotal > 0) parts.add(r.getString(com.novelcharacter.app.R.string.import_result_relationship_changes, rcTotal))
        val nbTotal = result.newNameBank + result.updatedNameBank
        if (nbTotal > 0) parts.add(r.getString(com.novelcharacter.app.R.string.import_result_names, nbTotal))
        val ptTotal = result.newPresetTemplates + result.updatedPresetTemplates
        if (ptTotal > 0) parts.add(r.getString(com.novelcharacter.app.R.string.import_result_preset_templates, ptTotal))
        val spTotal = result.newSearchPresets + result.updatedSearchPresets
        if (spTotal > 0) parts.add(r.getString(com.novelcharacter.app.R.string.import_result_search_presets, spTotal))
        val lpTotal = result.newListPresets + result.updatedListPresets
        if (lpTotal > 0) parts.add("목록 프리셋 ${lpTotal}건")
        // **세력 셋을 시트 차례대로 말한다.** 종전에는 '세력 관계'만 있었고 세력 자신과
        // 세력 소속은 세기만 하고 **한 번도 말하지 않았다** — 세력만 고친 왕복이 결과창에서
        // *"바뀐 것 없음"*으로 끝났고, 사용자는 가져오기가 먹었는지 알 길이 없었다.
        val facTotal = result.newFactions + result.updatedFactions
        if (facTotal > 0) parts.add("세력 ${facTotal}건")
        val fmTotal = result.newFactionMemberships + result.updatedFactionMemberships
        if (fmTotal > 0) parts.add("세력 소속 ${fmTotal}건")
        val frTotal = result.newFactionRelationships + result.updatedFactionRelationships
        if (frTotal > 0) parts.add("세력 관계 ${frTotal}건")
        val imTotal = result.newImageMeta + result.updatedImageMeta
        if (imTotal > 0) parts.add("이미지 태그·링크 ${imTotal}건")
        val fvTotal = result.newFieldValueEntries + result.updatedFieldValueEntries
        if (fvTotal > 0) parts.add("필드 데이터 ${fvTotal}건")
        // 대결(B-104) — 축과 기록·상성을 갈라 말한다. 판은 수만 건이 될 수 있어 한 숫자에
        // 합치면 *"축 2건"*이 그 안에 묻힌다.
        val daTotal = result.newDuelAxes + result.updatedDuelAxes
        if (daTotal > 0) parts.add("대결 축 ${daTotal}건")
        val dmTotal = result.newDuelMatches + result.updatedDuelMatches
        if (dmTotal > 0) parts.add("대결 기록 ${dmTotal}건")
        val dvTotal = result.newDuelVerdicts + result.updatedDuelVerdicts
        if (dvTotal > 0) parts.add("대결 상성 ${dvTotal}건")
        if (result.restoredSettings > 0) parts.add(r.getString(com.novelcharacter.app.R.string.import_result_settings, result.restoredSettings))
        if (result.skippedRows > 0)
            parts.add(r.getString(com.novelcharacter.app.R.string.import_result_skipped, result.skippedRows))
        if (result.nameBasedMappings > 0)
            parts.add(r.getString(com.novelcharacter.app.R.string.import_result_name_mappings, result.nameBasedMappings))
        if (result.newCodesGenerated > 0)
            parts.add(r.getString(com.novelcharacter.app.R.string.import_result_new_codes, result.newCodesGenerated))

        // 삭제 건수 요약
        val totalDeleted = result.deletedCharacters + result.deletedRelationships + result.deletedEvents +
            result.deletedStateChanges + result.deletedQuotes + result.deletedRelationshipChanges + result.deletedNameBank +
            result.deletedFactions + result.deletedFactionMemberships +
            result.deletedFactionRelationships
        if (totalDeleted > 0) {
            val delParts = mutableListOf<String>()
            if (result.deletedCharacters > 0) delParts.add("캐릭터 ${result.deletedCharacters}")
            if (result.deletedEvents > 0) delParts.add("사건 ${result.deletedEvents}")
            if (result.deletedRelationships > 0) delParts.add("관계 ${result.deletedRelationships}")
            if (result.deletedStateChanges > 0) delParts.add("상태변화 ${result.deletedStateChanges}")
            if (result.deletedQuotes > 0) delParts.add("명대사 ${result.deletedQuotes}")
            if (result.deletedRelationshipChanges > 0) delParts.add("관계변화 ${result.deletedRelationshipChanges}")
            if (result.deletedNameBank > 0) delParts.add("이름 ${result.deletedNameBank}")
            if (result.deletedFactions > 0) delParts.add("세력 ${result.deletedFactions}")
            if (result.deletedFactionMemberships > 0) delParts.add("세력소속 ${result.deletedFactionMemberships}")
            if (result.deletedFactionRelationships > 0) delParts.add("세력관계 ${result.deletedFactionRelationships}")
            parts.add("🗑 삭제: ${delParts.joinToString(", ")}")
        }

        // 빈 셀로 비워진 값 요약 (F1-A 규칙 가: 열은 있으나 셀이 비어 삭제된 필드/태그)
        if (result.clearedFields > 0) {
            parts.add("🧹 빈 셀로 지워진 값 ${result.clearedFields}건")
        }

        // **'바뀐 것 없음'은 경고가 있어도 말한다**(S22 3-ㅅ-13) — 종전에는 경고 줄이 `parts`를
        // 채워 아래 갈래에 닿지 못했고, 아무것도 바뀌지 않은 가져오기가 "⚠ 21건 경고"로만 보였다.
        // **오류도 요약에 센다**(S22) — 시트를 통째로 건너뛴 오류("첫 번째 컬럼은 …이어야 합니다 —
        // 시트를 건너뛰었습니다")가 '상세'에만 있고 요약은 경고 수만 말해, 시트 하나가 빠진 가져오기가
        // 경고 몇 건짜리로 보였다. 화면 밖 고지([offscreenBodies])는 이미 둘 다 센다.
        val issues = buildList {
            if (result.errors.isNotEmpty()) add("⛔ ${result.errors.size}건 오류")
            if (result.warnings.isNotEmpty()) add("⚠ ${result.warnings.size}건 경고")
        }
        if (parts.isEmpty() && result.unchangedRows > 0 && issues.isNotEmpty()) {
            return r.getString(
                com.novelcharacter.app.R.string.import_result_unchanged_with_issues,
                result.unchangedRows, issues.joinToString(", ")
            )
        }
        parts.addAll(issues)

        // **'바뀐 것 없음'과 '데이터 없음'을 가른다 (B-111).** `updated*`가 *실제로 바뀐 행*만
        // 세게 되면서, 아무것도 고치지 않은 파일을 다시 넣으면 모든 수가 0이 된다. 그때
        // *"데이터 없음"*이라 말하면 **파일에는 데이터가 가득했는데 가져오기가 실패한 것처럼
        // 읽힌다** — 고치려던 거짓말을 더 나쁜 거짓말로 바꾸는 셈이다.
        if (parts.isEmpty() && result.unchangedRows > 0) {
            return r.getString(
                com.novelcharacter.app.R.string.import_result_unchanged, result.unchangedRows
            )
        }
        return if (parts.isEmpty()) r.getString(com.novelcharacter.app.R.string.import_result_empty)
        else r.getString(com.novelcharacter.app.R.string.import_result_complete, parts.joinToString(", "))
    }

    private fun showResultDialog(result: ImportResult, summaryMessage: String) {
        // 결과 창은 닫히면 사라진다 — 화면 유무와 무관하게 이력에 먼저 남긴다. 오류가 하나라도
        // 있으면 실패 표시로 남겨 이력 화면에서 눈에 띈다(부분 반영이라는 사실이 요약에 있다).
        logImportResult(
            com.novelcharacter.app.util.OpResult(
                category = com.novelcharacter.app.util.OpResult.CAT_EXCEL,
                summary = summaryMessage,
                success = result.errors.isEmpty(),
                detail = TransferResultText.detailBody(result.errors, result.warnings)
                    .takeIf { it.isNotBlank() }
            )
        )
        val act = currentActivityRef?.get()
        // **생존이 아니라 가시성으로 가른다**([TransferScreenPresence]). 홈으로 나가면 액티비티는
        // `onStop`일 뿐 살아 있어, 종전 판정(`isDestroyed`)은 보이지 않는 화면에 창을 세우고
        // 알림을 건너뛰었다 — 몇 분짜리 복원이 끝나도 앱 밖의 사용자는 아무 소식도 못 받았다
        // (S26 3-ㅂ-5). 종결 토스트([deliverTerminal])는 이미 이 잣대였고 창 셋만 빠져 있었다.
        if (act == null || !hasScreen()) {
            // 화면이 사라진 뒤에 끝났다 — 알림 + 다음 진입 고지로 보낸다(B-56).
            // 알림에는 건수를, **보관함에는 상세까지** 싣는다 — 창을 못 띄웠어도 상세가
            // 사라지지 않고 다음 진입에서 그대로 뜬다([offscreenBodies]).
            val (notice, stored) = offscreenBodies(summaryMessage, result.errors, result.warnings)
            deliverOffscreen(
                appContext.getString(com.novelcharacter.app.R.string.import_result_title),
                notice,
                storedBody = stored
            )
            return
        }

        val hasDetails = result.errors.isNotEmpty() || result.warnings.isNotEmpty()
        val builder = MaterialAlertDialogBuilder(act)
            // 제목을 글자가 아니라 뷰로 두는 것은 **`?`를 붙일 자리가 여기뿐**이기 때문이다
            // (B-180). 버튼 세 자리는 이미 상세 보기·확인이 쓰고 있고, 남은 한 자리에
            // 도움말을 넣으면 그것을 누른 사용자가 **결과를 잃는다**(창이 닫힌다).
            .setCustomTitle(matchingHelpTitle(act))
            .setMessage(summaryMessage)

        if (hasDetails) {
            builder.setNeutralButton(appContext.getString(com.novelcharacter.app.R.string.import_result_details)) { _, _ ->
                showErrorDetailDialog(act, result)
            }
        }
        builder.setPositiveButton(appContext.getString(com.novelcharacter.app.R.string.confirm), null)
        builder.show()
    }

    /**
     * 가져오기가 도중에 죽었을 때의 고지 (B-77 처방 ③).
     *
     * **토스트가 아니라 창인 이유:** 여기서 말할 것이 둘인데(전부 아니면 전무라는 사실 + 고칠 자리)
     * 사라지는 문구로는 "어느 시트 몇 행에서 멈췄는가"가 남지 않는다.
     *
     * 반영분이 없다고 단언할 수 있는 근거는 [ExcelImportService]가 가져오기 **전체를 한
     * 트랜잭션으로** 감싸기 때문이다 — 도중에 죽으면 DB는 통째로 롤백된다.
     * 트랜잭션 밖에서 만든 이미지 파일은 [rollbackRestoredImages]가 이미 지웠다.
     */
    private fun showImportFailedDialog(lastDonePhase: String, lastDoneRows: Int) {
        // [lastDonePhase]는 **마지막으로 알려 온 자리**다.
        //
        // 종전 문구는 *"마지막으로 끝낸 단계 … 그다음 단계에서 멈췄습니다"*였다 — 진행 보고가
        // 시트 종료 시점에만 왔기 때문이다. 2026.08.23에 시트 **안에서도** 알리게 되면서
        // (`dataRows`) 그 문장이 사실이 아니게 됐다: 이제 여기 담기는 것은 *끝낸* 단계가 아니라
        // *돌던* 자리다. 문구를 그 사실에 맞췄다 — **더 유용해졌다**(어느 시트에서 멈췄는지 말한다).
        //
        // 누적 행 수는 여전히 파일 전체 기준이라 "그 시트의 몇 번째 행"이 아니다 — 문구가 그대로 말한다.
        val where = if (lastDonePhase.isBlank()) {
            appContext.getString(com.novelcharacter.app.R.string.import_failed_where_unknown)
        } else {
            appContext.getString(com.novelcharacter.app.R.string.import_failed_where, lastDonePhase, lastDoneRows)
        }
        val body = appContext.getString(com.novelcharacter.app.R.string.import_failed_nothing_applied, where)
        // 전부-아니면-전무와 멈춘 자리를 말하는 고지다 — 이력에도 남겨 나중에 다시 볼 수 있게 한다.
        logImportResult(
            com.novelcharacter.app.util.OpResult.failure(
                com.novelcharacter.app.util.OpResult.CAT_EXCEL,
                appContext.getString(com.novelcharacter.app.R.string.import_failed_title),
                body
            )
        )
        val act = currentActivityRef?.get()
        if (act == null || !hasScreen()) {
            // **이 고지야말로 사라지면 안 된다** — 전부 아니면 전무라는 사실과 멈춘 자리를
            // 말하는 자리라, 못 보면 사용자는 반쯤 들어온 줄 알고 다시 가져온다(B-56).
            deliverOffscreen(
                appContext.getString(com.novelcharacter.app.R.string.import_failed_title),
                body
            )
            return
        }
        MaterialAlertDialogBuilder(act)
            .setTitle(appContext.getString(com.novelcharacter.app.R.string.import_failed_title))
            .setMessage(body)
            .setPositiveButton(appContext.getString(com.novelcharacter.app.R.string.confirm), null)
            .show()
    }

    /**
     * 가져오기 결과 창의 제목 줄 — 제목 + `?` 도움말(B-180).
     *
     * **`?`가 여기 붙는 이유:** `매칭`은 표2(유지) 판정을 받은 말이고, 표2는 *"처음 등장하는
     * 화면에 `?` 도움말을 단다"*를 의무로 건다. 그 말이 사용자에게 **처음 나타나는 자리가
     * 바로 이 결과·경고 화면**이다("이름 매칭 N건" · 매칭 경고들).
     *
     * 도움말을 눌러도 **결과 창은 그대로 있다** — 도움말은 그 위에 뜨고, 닫으면 결과가
     * 다시 보인다. 버튼 자리에 넣었다면 누르는 순간 결과를 잃었을 것이고, 그러면
     * *"경고를 읽으려고 열었는데 없어졌다"*가 된다.
     */
    private fun matchingHelpTitle(act: android.app.Activity): View {
        val dp = act.resources.displayMetrics.density
        val dp24 = (24 * dp).toInt()
        val dp16 = (16 * dp).toInt()
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp24, dp16 + (dp16 / 2), dp24, 0)
        }
        row.addView(
            TextView(act).apply {
                text = appContext.getString(com.novelcharacter.app.R.string.import_result_title)
                // 앱 스타일을 쓴다 — 이 저장소는 크기·굵기를 코드에 적지 않고
                // `TextAppearance.App.*`로 모아 두는 규약이다(styles.xml 머리 주석).
                setTextAppearance(com.novelcharacter.app.R.style.TextAppearance_App_TitleLarge)
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(
            android.widget.ImageButton(act).apply {
                setImageResource(com.novelcharacter.app.R.drawable.ic_help)
                contentDescription = appContext.getString(com.novelcharacter.app.R.string.help_icon_desc)
                // 배경은 지우되 **눌림 표시는 남긴다** — 투명 색으로 덮으면 리플까지 없어져
                // 눌리는 것인지 알 수 없다(레이아웃 쪽 `?attr/selectableItemBackground`와 같은 뜻).
                background = android.util.TypedValue().let { tv ->
                    act.theme.resolveAttribute(
                        android.R.attr.selectableItemBackgroundBorderless, tv, true
                    )
                    androidx.core.content.ContextCompat.getDrawable(act, tv.resourceId)
                }
                setOnClickListener {
                    com.novelcharacter.app.ui.common.HelpDialog.showHelp(
                        act, com.novelcharacter.app.ui.common.HelpDialog.Topic.EXCEL_MATCHING
                    )
                }
            }
        )
        return row
    }

    private fun showErrorDetailDialog(act: android.app.Activity, result: ImportResult) {
        if (act.isFinishing || act.isDestroyed) return

        // 본문은 보관함(화면 밖 종결 고지)과 같은 함수가 짓는다 — 두 벌이면 한쪽만 고쳐진다.
        val body = TransferResultText.detailBody(result.errors, result.warnings)

        // 오류·경고를 각각 최대 30건까지 적으므로 60줄 넘는 본문이 나온다(B-91).
        val scrollView = cappedScrollView(act)
        val textView = TextView(act).apply {
            text = body
            val dp16 = (16 * act.resources.displayMetrics.density).toInt()
            setPadding(dp16, dp16, dp16, dp16)
            setTextIsSelectable(true)
        }
        scrollView.addView(textView)

        MaterialAlertDialogBuilder(act)
            .setTitle(appContext.getString(com.novelcharacter.app.R.string.import_result_details))
            .setView(scrollView)
            .setPositiveButton(appContext.getString(com.novelcharacter.app.R.string.confirm), null)
            .show()
    }

    private fun dismissDialogSafely(dialog: AlertDialog?) {
        try {
            val act = currentActivityRef?.get()
            if (dialog != null && dialog.isShowing && act != null && !act.isFinishing && !act.isDestroyed) {
                dialog.dismiss()
            }
        } catch (e: Exception) {
            android.util.Log.w("ExcelImporter", "Failed to dismiss progress dialog", e)
        }
    }

    companion object {
        // 왕복 무결성: 앱이 내보낸 백업은 크기와 무관하게 그 앱으로 다시 복원되어야 한다.
        //
        // **B-8 이후 상한의 뜻이 바뀌었다.** 종전의 128MB는 '메모리 바운드'였다 — POI가 data.xlsx를
        // 통째로 메모리에 올리므로 그 이상은 읽을 수 없었고, 그래서 앱이 만든 큰 백업을 앱이
        // 거부했다. 스트리밍 경로가 그 메모리 바운드를 없앴으므로(파일 크기가 아니라 가장 큰 시트
        // 하나에 비례), 파싱에는 더 이상 크기 상한이 없다. 남은 상한은 전부 '디스크/개수 바운드'이며
        // zip-bomb 방어의 몫이다.
        private const val MAX_EXTRACTED_XLSX_SIZE = 1024L * 1024 * 1024 // ZIP에서 꺼내는 data.xlsx 상한(디스크·zip-bomb 방어)
        private const val MAX_EXTERNAL_FILE_SIZE = 4L * 1024 * 1024 * 1024 // 외부/전체 파일 상한(스트리밍 복사 — 디스크 바운드, 4GB)
        private const val MAX_IMAGE_ENTRY_COUNT = 50000 // ZIP 이미지 엔트리 개수 상한
        private const val MAX_IMAGE_TOTAL_SIZE = 8L * 1024 * 1024 * 1024 // ZIP 이미지 총 해제 용량 상한 (8GB)
        private const val MAX_IMAGE_MAP_SIZE = 64L * 1024 * 1024 // image_map.json 상한
        // POI ZipSecureFile.setMaxEntrySize 허용 최댓값(0xFFFFFFFF ≈ 4GB−1). 이를 초과하면 IllegalArgumentException.
        private const val POI_MAX_ENTRY_SIZE = 4L * 1024 * 1024 * 1024 - 1
    }
}
