package com.novelcharacter.app.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.lifecycle.lifecycleScope
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.backup.BackupEncryptor
import com.novelcharacter.app.backup.BackupSettingsStore
import com.novelcharacter.app.backup.BackupStatusStore
import com.novelcharacter.app.data.maintenance.SystemMaintenanceService
import com.novelcharacter.app.excel.ExportCancelledException
import com.novelcharacter.app.excel.ImageNoticeRes
import com.novelcharacter.app.share.WorldPackageExporter
import com.novelcharacter.app.ui.common.TaskProgressDialog
import com.novelcharacter.app.util.ProgressScale
import com.novelcharacter.app.util.SafFileCopy
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.novelcharacter.app.databinding.FragmentSettingsBinding
import com.novelcharacter.app.util.AppLogger
import com.novelcharacter.app.util.ThemeHelper
import com.novelcharacter.app.util.dismissSafely
import com.novelcharacter.app.util.setValidatedPositiveButton
import androidx.fragment.app.viewModels
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import com.novelcharacter.app.util.notifySuccess

class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    private lateinit var excel: com.novelcharacter.app.excel.ExcelTransferController
    /**
     * SAF 자리 고르기를 기다리는 내보내기 대상 — **그 파일의 처분까지 이 자리가 든다.**
     *
     * `ownsFile`은 [ExcelImporter.restoreFromLocalFile]이 세운 것과 같은 계약이다(B-238):
     * 참이면 이 화면이 만든 캐시 임시본이라 끝난 자리에서 지우고, 거짓이면 앱의 보관물
     * (`backups/`의 자동 백업)이라 **건드리지 않는다** — 남의 파일을 지우지 않는다.
     *
     * 종전에는 `File?` 하나였고, **자리 고르기를 취소하면 아무도 지우지 않았다** —
     * `uri == null` 갈래가 그 자리에서 돌아섰기 때문이다. 이식 가능 백업은 백업 크기만 한
     * 파일이라 취소할 때마다 캐시에 한 벌씩 쌓였다([ActiveTransfers]가 지키는 동안에도
     * 지워지지 않으므로, 지우는 것은 소유자인 여기여야 한다).
     */
    private data class PendingExport(val file: File, val ownsFile: Boolean)

    private var pendingBackupExport: PendingExport? = null

    /**
     * 화면이 사라진 뒤에도 도는 갈래가 쓰는 컨텍스트 — `onCreate`에서 잡는다
     * (액티비티 결과 콜백은 그 뒤에만 온다).
     */
    private lateinit var appContext: android.content.Context

    /**
     * 자리 고르기가 끝났다(건넸든 취소했든 실패했든) — 약속을 닫고 임시본을 처분한다.
     * **모든 종결 갈래가 여기를 지난다.** 갈래마다 적으면 이번에 고친 그 구멍이 다시 난다.
     */
    /**
     * 전송 임시본을 만든다 — **만드는 즉시** [ActiveTransfers]에 등재한다.
     *
     * 이 화면이 `cacheDir`에 만드는 파일은 전부 여기를 지난다. 자리마다 등재를 적으면
     * 다음에 느는 임시본이 또 빠지고, 빠진 그 경로만 비우기에 조용히 지워진다 —
     * 복호화가 도는 중이면 복원이 통째로 죽는 자리다.
     */
    private fun createTransferTemp(ctx: android.content.Context, prefix: String, suffix: String): File =
        File.createTempFile(prefix, suffix, ctx.cacheDir)
            .also { com.novelcharacter.app.excel.ActiveTransfers.hold(it) }

    /**
     * [createTransferTemp]이 만든 임시본을 **놓는다** — 만드는 문의 짝이다.
     *
     * @param handedOver 소유권을 받은 쪽이 있는가(가져오기·SAF 대기). 있으면 등재만 닫는다 —
     *   지우는 것은 받은 쪽의 몫이고, 그동안은 그쪽이 세운 구간이 캐시 비우기를 막는다.
     *   없으면 **지운다** — 화면이 사라져 인계가 못 일어난 갈래가 그것이고, 종전에는 그 파일이
     *   백업 한 벌 크기로 캐시에 영영 앉은 채 비우기에서 *"저장을 기다리는 파일"*이라는
     *   거짓 고지까지 받았다(콜드 검토 2026.08.21).
     */
    private suspend fun releaseTransferTemp(file: File?, handedOver: Boolean) {
        file ?: return
        com.novelcharacter.app.excel.ActiveTransfers.release(file)
        if (!handedOver) withContext(Dispatchers.IO) { file.delete() }
    }

    private fun finishPendingBackupExport() {
        val pending = pendingBackupExport ?: return
        pendingBackupExport = null
        com.novelcharacter.app.excel.ActiveTransfers.release(pending.file)
        if (pending.ownsFile) pending.file.delete()
    }

    /**
     * 정리 폴더 왕복 — **이미지 탭과 같은 컨트롤러를 쓴다**(흐름을 복제하지 않는다).
     *
     * 배너는 이 화면에 없으므로 콜백을 비워 둔다. 뷰모델은 이미지 탭의 것을 그대로 쓰되,
     * 이 화면에서는 목록을 적재하지 않으므로(`load()` 미호출) 비용이 없다.
     *
     * **필드 초기화 시점에 만드는 것이 계약이다** — 컨트롤러 생성자가 SAF 선택기를
     * `registerForActivityResult`로 등록하는데, STARTED 이후 등록은 예외가 난다.
     * 뷰모델은 그래서 람다로 넘긴다 — 이 시점엔 프래그먼트가 아직 붙기 전이라
     * `by viewModels()`를 바로 건드리면 "detached fragment" 예외가 난다.
     */
    private val organizeViewModel: com.novelcharacter.app.ui.image.ImageManagerViewModel by viewModels()
    private val organizeFolder =
        com.novelcharacter.app.ui.image.OrganizeFolderController(this, { organizeViewModel })

    private val restoreFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (!isAdded || uri == null) return@registerForActivityResult
        restoreFromEncryptedUri(uri)
    }

    /**
     * 자리를 고르고 돌아오는 자리 — **형제 경로([com.novelcharacter.app.excel.ExcelTransferController])와
     * 같은 처분을 쓴다.**
     *
     * 종전에는 세 갈래가 조용히 끝났다: ⓐ 화면이 없거나 대기 상태를 잃으면 아무것도 안 하고
     * 물러섰고(고른 자리에는 `CreateDocument`가 만든 **0바이트 파일**이 그대로 남았다),
     * ⓑ `openOutputStream`이 널이어도 성공 토스트로 갔으며, ⓒ 복사가 뷰 수명 스코프에서
     * 돌아 회전 한 번에 끊겼다. 목적지는 **사용자가 이미 고른 실제 파일**이므로 화면 유무는
     * 물러설 이유가 아니다 — 쓸 것이 있으면 끝까지 쓰고, 없으면 지운다.
     */
    private val backupExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        // 화면 유무는 한 번만 읽는다 — 두 갈래가 서로 다른 답을 보고 갈리지 않게.
        val onScreen = isAdded && _binding != null
        val ctx = appContext
        val pending = pendingBackupExport
        if (uri == null) {
            // 취소도 종결이다 — 캐시 임시본을 여기서 놓지 않으면 주인이 없어진다.
            finishPendingBackupExport()
            return@registerForActivityResult
        }
        if (pending == null) {
            // **자리를 고르고 왔는데 아무 일도 안 일어나면 저장된 줄 안다**(개발 의도 2번).
            // 인스턴스 상태 복원도 못 살린 회차(프로세스가 죽고 임시본까지 사라진 경우)가
            // 여기로 온다 — 쓸 것이 없으므로 만들어진 빈 문서를 지우는 것으로 처분한다.
            runCatching {
                android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, uri)
            }
            if (onScreen) {
                Toast.makeText(ctx, R.string.export_save_failed, Toast.LENGTH_LONG).show()
            }
            return@registerForActivityResult
        }
        // 이 회차가 소유권을 가져간다 — 아래 코루틴의 종결이 등재를 닫고 임시본을 처분한다.
        pendingBackupExport = null
        val file = pending.file
        val ownsFile = pending.ownsFile
        // 대용량 백업 복사도 진행 표시 — 조용한 실패와 구분(변수 제어).
        // 화면이 없으면 창도 없고, 작업은 그대로 진행된다.
        val progress = if (onScreen) createProgressDialog(R.string.backup_export_saving).also { it.show() } else null
        transferScope.launch {
            val result = SafFileCopy.copyOrDiscard(
                openOutput = { ctx.contentResolver.openOutputStream(uri) },
                openInput = { file.inputStream() },
                deleteDestination = {
                    android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, uri)
                }
            )
            // 종결은 화면과 무관하게 여기서 한다 — 약속을 닫고 소유한 임시본을 지운다.
            com.novelcharacter.app.excel.ActiveTransfers.release(file)
            if (ownsFile) file.delete()
            if (result is SafFileCopy.Result.Failed) {
                AppLogger.error("Settings", "백업 내보내기 실패", result.cause)
            }
            withContext(Dispatchers.Main) {
                progress?.dismissSafely()
                // 창이 없으면 말할 자리가 없다 — 이 경로에는 알림 통로가 없으므로 이력만 남는다.
                if (_binding == null) return@withContext
                when (result) {
                    is SafFileCopy.Result.Success ->
                        Toast.makeText(ctx, R.string.backup_export_success, Toast.LENGTH_SHORT).show()
                    is SafFileCopy.Result.Failed ->
                        Toast.makeText(
                            ctx,
                            getString(
                                if (result.destinationRemoved) R.string.backup_export_failed_destination_removed
                                else R.string.backup_export_failed_destination_unknown
                            ),
                            Toast.LENGTH_LONG
                        ).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appContext = requireContext().applicationContext
        // 런처 등록 순서 보존을 위해 onCreate에서 생성 (컨트롤러 KDoc 참조)
        excel = com.novelcharacter.app.excel.ExcelTransferController(this)
        excel.restoreState(savedInstanceState)
        restorePendingBackupExport(savedInstanceState)
    }

    /**
     * SAF 대기 상태를 되살린다 — 형제 경로의 `restoreState`와 같은 자리·같은 이유.
     *
     * 되살리지 못하면(임시본이 이미 사라졌으면) 대기를 세우지 않는다 — 그 회차는 위
     * 콜백의 `pending == null` 갈래가 **빈 문서를 지우고 말하는 것**으로 처분한다.
     * 프로세스가 죽었으면 정적 등재도 비어 있으므로 약속을 다시 세운다.
     */
    private fun restorePendingBackupExport(savedInstanceState: Bundle?) {
        val path = savedInstanceState?.getString(KEY_PENDING_BACKUP_FILE) ?: return
        val file = File(path)
        if (!file.exists()) return
        val owns = savedInstanceState.getBoolean(KEY_PENDING_BACKUP_OWNS)
        com.novelcharacter.app.excel.ActiveTransfers.hold(file)
        pendingBackupExport = PendingExport(file, owns)
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        updateThemeLabel()

        binding.themeRow.setOnClickListener {
            showThemeDialog()
        }

        // 읽기 화면의 필드 설명 ⓘ (B-44) — 저장은 즉시다(별도 확인 단계를 두지 않는다, 원칙 04).
        // 리스너를 붙이기 **전에** 상태를 세운다: 순서를 바꾸면 화면을 여는 것만으로
        // 저장된 값이 그대로 다시 저장돼 무해해 보이지만, 나중에 부수 효과가 붙으면 문다.
        binding.switchReadFieldNote.isChecked =
            com.novelcharacter.app.util.FieldNoteDisplayPrefs.isReadScreenNoteEnabled(requireContext())
        binding.switchReadFieldNote.setOnCheckedChangeListener { _, checked ->
            com.novelcharacter.app.util.FieldNoteDisplayPrefs
                .setReadScreenNoteEnabled(requireContext(), checked)
        }

        // 생일 축하 창 (사용자 요청 2026.08.20) — 위와 같은 규약(리스너 전에 상태를 세운다).
        binding.switchBirthdayCelebration.isChecked =
            com.novelcharacter.app.util.BirthdayCelebrationPrefs.isEnabled(requireContext())
        binding.switchBirthdayCelebration.setOnCheckedChangeListener { _, checked ->
            com.novelcharacter.app.util.BirthdayCelebrationPrefs
                .setEnabled(requireContext(), checked)
        }

        bindPcBridge()

        // Data management — 백업(전부 보관)과 데이터 추출(표로 뽑기)은 원하는 기본값이
        // 정반대라 행부터 갈라 둔다(설계 D1·D3)
        binding.fullBackupRow.setOnClickListener {
            excel.startFullBackup()
        }

        binding.exportRow.setOnClickListener {
            excel.showExportDialog()
        }

        binding.worldPackageRow.setOnClickListener {
            exportWorldPackage()
        }

        binding.importRow.setOnClickListener {
            excel.showImportDialog()
        }

        // 정리 폴더 왕복 — 이미지 탭에만 있던 것을 설정에서도 바로 쓸 수 있게(사용자 요청).
        // **결과 관측을 여기서도 건다** — 이미지 탭과 같은 배선이라야 반영 도중 회전해도
        // 결과 창과 AI 태그 검토 시트가 다시 선 화면에 닿는다(B-136과 같은 이유).
        organizeFolder.observeFolderTagRun()
        organizeFolder.observeOrganizeResult()
        binding.organizeFolderExportRow.setOnClickListener { organizeFolder.startOrganizeFolderExport() }
        binding.organizeFolderImportRow.setOnClickListener { organizeFolder.startOrganizeFolderImport() }
        binding.organizeFolderSettingsRow.setOnClickListener { organizeFolder.showOrganizeFolderSettings() }
        binding.organizeFolderHelpRow.setOnClickListener {
            com.novelcharacter.app.ui.common.HelpDialog.showHelp(
                requireContext(), com.novelcharacter.app.ui.common.HelpDialog.Topic.ORGANIZE_FOLDER
            )
        }

        binding.trashRow.setOnClickListener {
            findNavController().navigate(R.id.trashFragment)
        }

        binding.storageRow.setOnClickListener {
            findNavController().navigate(R.id.storageFragment)
        }

        binding.aiSettingsRow.setOnClickListener {
            findNavController().navigate(R.id.aiSettingsFragment)
        }

        binding.defaultFieldsRow.setOnClickListener {
            findNavController().navigate(R.id.defaultFieldManageFragment)
        }

        binding.colorPacksRow.setOnClickListener { findNavController().navigate(R.id.colorPackManageFragment) }

        binding.imageCompressRow.setOnClickListener {
            com.novelcharacter.app.ui.image.ImageSettingsDialog.show(this)
        }

        binding.operationHistoryRow.setOnClickListener {
            findNavController().navigate(R.id.operationHistoryFragment)
        }

        // 자동 백업 이미지 기본값이 데이터 전용으로 바뀐 것을 최초 1회 고지 (변수 제어 — 무통보 변경 금지)
        maybeShowBackupImageNotice()

        binding.backupRestoreRow.setOnClickListener {
            showBackupRestoreDialog()
        }

        setupBackupNow()

        binding.backupOptionsRow.setOnClickListener {
            showBackupOptionsDialog()
        }
        updateBackupOptionsLabel()

        // Maintenance
        val app = requireContext().applicationContext as NovelCharacterApp
        val maintenanceService = SystemMaintenanceService(requireContext().applicationContext, app.database)

        binding.integrityCheckRow.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                if (_binding == null) return@launch
                binding.maintenanceResult.visibility = View.VISIBLE
                binding.maintenanceResult.text = getString(R.string.maintenance_running)
                val fkResult = maintenanceService.checkForeignKeyIntegrity()
                if (_binding == null) return@launch
                val dupResult = maintenanceService.checkDuplicateDisplayOrders()
                if (_binding == null) return@launch
                val sb = StringBuilder()
                val hasIssues = fkResult.fkViolations > 0 || dupResult.duplicateOrders > 0 ||
                    dupResult.negativeOrders > 0 || dupResult.sparseOrders > 0
                if (!hasIssues) {
                    sb.append(getString(R.string.maintenance_no_issues))
                } else {
                    if (fkResult.fkViolations > 0) {
                        sb.appendLine(getString(R.string.maintenance_fk_violations, fkResult.fkViolations))
                    }
                    if (dupResult.duplicateOrders > 0) {
                        sb.appendLine(getString(R.string.maintenance_duplicate_order, dupResult.duplicateOrders))
                    }
                    if (dupResult.negativeOrders > 0) {
                        sb.appendLine(getString(R.string.maintenance_negative_orders, dupResult.negativeOrders))
                    }
                    if (dupResult.sparseOrders > 0) {
                        sb.appendLine(getString(R.string.maintenance_sparse_orders, dupResult.sparseOrders))
                    }
                    // Show detail items
                    val allDetails = fkResult.details + dupResult.details
                    if (allDetails.isNotEmpty()) {
                        sb.appendLine()
                        allDetails.take(20).forEach { sb.appendLine("  - $it") }
                        if (allDetails.size > 20) {
                            sb.appendLine("  ... (+${allDetails.size - 20}건)")
                        }
                    }
                }
                binding.maintenanceResult.text = sb.toString()
            }
        }

        binding.reindexRow.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                if (_binding == null) return@launch
                binding.maintenanceResult.visibility = View.VISIBLE
                binding.maintenanceResult.text = getString(R.string.maintenance_running)
                maintenanceService.reindexDisplayOrders()
                if (_binding == null) return@launch
                binding.maintenanceResult.text = getString(R.string.maintenance_reindex_done)
            }
        }

        binding.cleanOrphanRow.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                if (_binding == null) return@launch
                binding.maintenanceResult.visibility = View.VISIBLE
                binding.maintenanceResult.text = getString(R.string.maintenance_running)
                val result = maintenanceService.cleanOrphanData()
                if (_binding == null) return@launch
                val sb = StringBuilder()
                sb.appendLine(getString(R.string.maintenance_clean_orphan_done))
                result.details.forEach { sb.appendLine("  - $it") }
                binding.maintenanceResult.text = sb.toString()
            }
        }

        binding.checkImagesRow.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                if (_binding == null) return@launch
                binding.maintenanceResult.visibility = View.VISIBLE
                binding.maintenanceResult.text = getString(R.string.maintenance_running)
                val result = maintenanceService.checkBrokenImagePaths()
                if (_binding == null) return@launch
                if (result.orphanImages == 0) {
                    binding.maintenanceResult.text = getString(R.string.maintenance_no_issues)
                } else {
                    val sb = StringBuilder()
                    sb.appendLine(getString(R.string.maintenance_orphan_images, result.orphanImages))
                    result.details.take(10).forEach { sb.appendLine("  - $it") }
                    binding.maintenanceResult.text = sb.toString()
                }
            }
        }

        try {
            val pInfo = requireContext().packageManager.getPackageInfo(requireContext().packageName, 0)
            // **빌드 번호를 함께 보인다.** `versionName`은 손으로 올리는 값이라 모든 빌드가
            // 같은 문자열이고, 실제로 빌드를 가르는 것은 `versionCode`(CI 빌드 번호)다.
            // 그래서 종전 표시로는 **어느 빌드가 깔려 있는지 알 수 없었고**, 2026.08.02
            // 설치 충돌을 진단할 때 그 자리에서 막혔다(설치본과 아티팩트를 대조할 수 없었다).
            binding.versionText.text = getString(
                R.string.settings_version_format,
                pInfo.versionName,
                androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(pInfo)
            )
        } catch (e: Exception) {
            // 자기 패키지 조회라 사실상 실패하지 않지만, 실패했다면 **모른다고 말한다** —
            // 종전에는 "1.0"을 지어내 보여 줬고, 그것은 대조에 쓰면 틀린 답을 주는 값이다
            binding.versionText.text = getString(R.string.settings_version_unknown)
        }

        loadBackupStatus()

        // Error log section
        binding.viewErrorLogRow.setOnClickListener {
            showErrorLogDialog()
        }
        loadErrorLogSummary()

        // App reset
        binding.resetAppRow.setOnClickListener {
            showResetConfirmDialog()
        }
    }

    /** 자동 백업 폴더를 한 번 훑어 얻은 것 — 개수와 총 바이트 */
    private class BackupDirStats(val count: Int, val totalBytes: Long)

    private fun loadBackupStatus() {
        val app = requireContext().applicationContext as NovelCharacterApp
        val statusStore = app.backupStatusStore
        val filesDir = app.filesDir
        viewLifecycleOwner.lifecycleScope.launch {
            val status = statusStore.getStatus()
            if (_binding == null) return@launch
            // platform-parity-ok: 화면에 보이는 시각이다 — 사용자 로케일을 따르는 것이 옳다(R-22)
            val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            val sb = StringBuilder()

            val successText = if (status.lastSuccessAt > 0) {
                dateFormat.format(Date(status.lastSuccessAt))
            } else {
                getString(R.string.backup_never)
            }
            sb.appendLine(getString(R.string.backup_last_success, successText))
            // 성공한 백업이라도 이미지가 빠졌으면 반드시 보인다 — '완전한 백업'으로 오인 방지
            if (status.lastImageWarning.isNotBlank()) {
                sb.appendLine(status.lastImageWarning)
            }

            if (status.lastFailureAt > 0) {
                val failText = dateFormat.format(Date(status.lastFailureAt))
                sb.appendLine(getString(R.string.backup_last_failure, failText))
                if (status.lastFailureReason.isNotBlank()) {
                    sb.appendLine(getString(R.string.backup_failure_reason, status.lastFailureReason))
                }
            }

            // Count backup files + total size (용량 잠식을 사용자가 인지할 수 있도록)
            //
            // **디렉터리 훑기와 파일 크기 조회는 디스크를 친다** — 이 코루틴은
            // `viewLifecycleOwner.lifecycleScope`(= 주 스레드)에서 도는데, 자동 백업이
            // 쌓이면 파일마다 `length()`가 붙는다(설정 화면에 들어올 때마다). 값만 내고
            // 뷰를 만지지 않는 구간이라 그대로 IO로 내린다.
            val backupStats = withContext(Dispatchers.IO) {
                val backupDir = File(filesDir, "backups")
                val backupFiles = backupDir.listFiles { f ->
                    f.name.startsWith("NovelCharacter_AutoBackup_") && f.name.endsWith(".enc")
                } ?: emptyArray()
                BackupDirStats(backupFiles.size, backupFiles.sumOf { it.length() })
            }
            if (_binding == null) return@launch
            val totalMb = String.format(Locale.US, "%.1f", backupStats.totalBytes / 1024.0 / 1024.0)
            sb.appendLine(
                getString(R.string.backup_file_count, backupStats.count) +
                    getString(R.string.backup_total_size_suffix, totalMb)
            )
            // 기기 종속 암호화 상시 고지 — 폰 교체용 백업으로 오인하지 않도록
            sb.append(getString(R.string.backup_device_bound_caption))

            binding.backupStatusText.text = sb.toString()
        }
    }

    /**
     * 자동 백업 이미지 포함 기본값이 데이터 전용(false)으로 바뀐 것을 최초 1회 안내한다.
     * 무통보 변경 금지(변수 제어) — 이미지는 앱에 그대로 보관되며 재활성화 경로를 함께 알린다.
     *
     * 실제로 영향받는 사용자(현재 설정이 이미지 미포함인 경우)에게만 표시한다 — 이미지 포함을
     * 명시 ON으로 유지 중인 사용자에게는 오해 소지가 있어 띄우지 않는다. markShown은 show 성공
     * 이후에 기록해 드물게 표시 실패 시 고지가 소진되지 않게 한다.
     */
    private fun maybeShowBackupImageNotice() {
        val ctx = context ?: return
        if (com.novelcharacter.app.util.OnboardingPrefs.isShown(ctx, com.novelcharacter.app.util.OnboardingPrefs.KEY_BACKUP_IMAGE_NOTICE_SHOWN)) return
        viewLifecycleOwner.lifecycleScope.launch {
            val includeImages = com.novelcharacter.app.backup.BackupSettingsStore(ctx).getSettings().includeImages
            if (_binding == null || !isAdded) return@launch
            // 이미지 포함을 유지 중이면 변화가 없으므로 고지하지 않음
            if (includeImages) {
                com.novelcharacter.app.util.OnboardingPrefs.markShown(ctx, com.novelcharacter.app.util.OnboardingPrefs.KEY_BACKUP_IMAGE_NOTICE_SHOWN)
                return@launch
            }
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.backup_image_notice_title)
                .setMessage(R.string.backup_image_notice_message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            com.novelcharacter.app.util.OnboardingPrefs.markShown(ctx, com.novelcharacter.app.util.OnboardingPrefs.KEY_BACKUP_IMAGE_NOTICE_SHOWN)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        excel.saveState(outState)
        pendingBackupExport?.let {
            outState.putString(KEY_PENDING_BACKUP_FILE, it.file.absolutePath)
            outState.putBoolean(KEY_PENDING_BACKUP_OWNS, it.ownsFile)
        }
    }

    private fun updateThemeLabel() {
        val mode = ThemeHelper.getSavedTheme(requireContext())
        binding.themeValue.text = when (mode) {
            ThemeHelper.MODE_LIGHT -> getString(R.string.settings_theme_light)
            ThemeHelper.MODE_DARK -> getString(R.string.settings_theme_dark)
            else -> getString(R.string.settings_theme_system)
        }
    }

    private fun showThemeDialog() {
        val options = arrayOf(
            getString(R.string.settings_theme_system),
            getString(R.string.settings_theme_light),
            getString(R.string.settings_theme_dark)
        )
        val current = ThemeHelper.getSavedTheme(requireContext())

        val ctx = requireContext()
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.settings_theme)
            .setSingleChoiceItems(options, current) { dialog, which ->
                dialog.dismiss()
                viewLifecycleOwner.lifecycleScope.launch {
                    ThemeHelper.saveTheme(ctx.applicationContext, which)
                    ThemeHelper.applyTheme(which)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun exportWorldPackage() {
        if (!isAdded) return
        val app = requireContext().applicationContext as NovelCharacterApp

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val universes = withContext(Dispatchers.IO) {
                    app.database.universeDao().getAllUniversesList()
                }
                if (universes.isEmpty()) {
                    Toast.makeText(requireContext(), "내보낼 세계관이 없습니다", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                val names = universes.map { it.name }.toTypedArray()
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.share_world_package)
                    .setItems(names) { _, which ->
                        askWorldPackageImages { includeImages ->
                            runWorldPackageExport(universes[which].id, includeImages)
                        }
                    }
                    .show()
            } catch (e: Exception) {
                if (isAdded) Toast.makeText(requireContext(), e.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 월드패키지 '이미지 포함' 선택(곁다리 W-1 · B-73 해소).
     *
     * 종전에는 세계관을 고르는 즉시 기본값으로 나갔고, `share_world_include_images`는 정의만
     * 있고 참조가 0건이었다 — **수신측 고지("이미지 미포함 패키지")는 이미 배선돼 있었는데
     * 보내는 쪽에 고를 자리가 없었다.** 기본값은 현행 그대로 포함(true)이다.
     */
    private fun askWorldPackageImages(onChosen: (Boolean) -> Unit) {
        if (!isAdded) return
        val checked = booleanArrayOf(true)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.share_world_package)
            .setMultiChoiceItems(
                arrayOf(getString(R.string.share_world_include_images)), checked
            ) { _, _, isChecked -> checked[0] = isChecked }
            .setPositiveButton(R.string.confirm) { _, _ -> onChosen(checked[0]) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun runWorldPackageExport(universeId: Long, includeImages: Boolean) {
        if (!isAdded) return
        // 작업형 진행도(R-26 · B-51) — 종전에는 불확정 스피너라 대형 세계관에서 진행 중인지
        // 멈춘 것인지 알 수 없었다. 자료(절)와 이미지(장)는 단위가 달라 구간을 나눠 보고한다.
        // 취소는 산출물을 만들지 않고 멈추는 것이다(D5가 엑셀 내보내기에서 정한 것과 같다).
        val cancelled = AtomicBoolean(false)   // 메인이 쓰고 IO가 읽는다 — 평범한 var는 happens-before가 없어 취소가 안 보일 수 있다
        val progress = showTaskProgress(
            R.string.world_package_progress_title,
            total = 0,
            stageRes = R.string.world_package_stage_sections
        ) { cancelled.set(true) }
        val sectionsStage = getString(R.string.world_package_stage_sections)
        val imagesStage = getString(R.string.export_progress_stage_images)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val exporter = WorldPackageExporter(requireContext())
                val config = WorldPackageExporter.ExportConfig(
                    universeId = universeId,
                    includeImages = includeImages
                )
                val sink = WorldPackageExporter.ProgressSink(
                    onSections = { done, total -> postProgress(progress, done, total, sectionsStage) },
                    onImages = { done, total -> postProgress(progress, done, total, imagesStage) },
                    isCancelled = { cancelled.get() }
                )
                val result = withContext(Dispatchers.IO) { exporter.export(config, sink) }

                if (!isAdded) return@launch
                // 패키지에 싣지 못한 것은 전부 고지한다(무통보 유실 금지 — 개발 의도 2번).
                // **한 토스트에 모아 띄우는 것이 요점이다**: 셋이 각자 뜨면 뒤엣것이 앞엣것을
                // 밀어내 사용자가 마지막 줄만 본다(B-118에서 둘이 더 늘어 그 자리가 됐다).
                val dropNotices = buildList {
                    if (result.droppedFactionRelationships > 0) {
                        add(
                            getString(
                                R.string.world_package_dropped_faction_relationships,
                                result.droppedFactionRelationships
                            )
                        )
                    }
                    if (result.droppedDuelMatches > 0) {
                        add(getString(R.string.world_package_dropped_duel_matches, result.droppedDuelMatches))
                    }
                    if (result.droppedDuelVerdicts > 0) {
                        add(getString(R.string.world_package_dropped_duel_verdicts, result.droppedDuelVerdicts))
                    }
                    // 이미지도 같은 자리에서 고지한다(B-225). 종전에는 이 축만 계수가 없어,
                    // 한 장의 읽기 오류가 그 엔티티의 남은 장까지 무음으로 떨어뜨렸다 —
                    // 받는 기기에서 비어 보이는데 보낸 사람은 끝까지 모른다.
                    // 사유별 내역은 엑셀 백업과 같은 문구를 쓴다(ImageNoticeRes).
                    val images = result.images
                    if (images.hasLoss) {
                        add(
                            if (images.includedCount == 0) {
                                getString(R.string.world_package_images_none_included, images.referencedCount)
                            } else {
                                getString(
                                    R.string.world_package_images_incomplete,
                                    images.referencedCount, images.includedCount, images.excludedCount
                                )
                            }
                        )
                        for ((reason, count) in images.lossReasons()) {
                            add(getString(ImageNoticeRes.lossReason(reason), count))
                        }
                        // 표본 파일명까지 싣는다 — 모으기만 하고 안 쓰면 다음 사람이 쓰이고
                        // 있다고 믿는다(콜드 검토). 엑셀은 이력 상세에 같은 줄을 싣는데
                        // 월드패키지는 그 상세 화면이 없어 이 토스트가 유일한 자리다.
                        if (images.sampleNames.isNotEmpty()) {
                            add(getString(R.string.export_images_detail_samples, images.sampleNames.joinToString(", ")))
                        }
                    }
                    if (images.referencesIncomplete) {
                        add(getString(R.string.export_images_refs_unreadable, images.unreadableRefCount))
                    }
                }
                val uri = FileProvider.getUriForFile(
                    requireContext(),
                    "${requireContext().packageName}.fileprovider",
                    result.file
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val share = { startActivity(Intent.createChooser(shareIntent, getString(R.string.share_world_package))) }
                val temporal = result.temporal
                if (temporal != null && (temporal.referenceOnlyBases > 0 || temporal.detachedFieldLinks > 0 ||
                    temporal.unresolvedEventReferences > 0)) {
                    val review = dropNotices + buildList {
                        add(getString(R.string.world_package_temporal_records, temporal.records))
                        if (temporal.referenceOnlyBases > 0) {
                            add(getString(R.string.world_package_temporal_reference_only, temporal.referenceOnlyBases))
                        }
                        if (temporal.detachedFieldLinks > 0) {
                            add(getString(R.string.world_package_temporal_detached_fields, temporal.detachedFieldLinks))
                        }
                        if (temporal.unresolvedEventReferences > 0) {
                            add(getString(R.string.world_package_temporal_unresolved_events, temporal.unresolvedEventReferences))
                        }
                    }
                    progress?.dismiss()
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.share_world_package)
                        .setMessage(review.joinToString("\n"))
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.share_world_package) { _, _ -> share() }
                        .show()
                } else {
                    if (dropNotices.isNotEmpty()) {
                        Toast.makeText(requireContext(), dropNotices.joinToString("\n"), Toast.LENGTH_LONG).show()
                    }
                    share()
                }
            } catch (e: ExportCancelledException) {
                // 실패가 아니다 — 내보내는 쪽이 파일을 이미 지웠으므로 알리기만 한다.
                if (isAdded) {
                    Toast.makeText(requireContext(), R.string.world_package_cancelled, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                if (isAdded) {
                    Toast.makeText(requireContext(), e.message, Toast.LENGTH_LONG).show()
                }
            } finally {
                progress?.dismiss()
            }
        }
    }

    // ── 백업/복원 ──

    /**
     * '지금 백업'(설계 D2 · B-86) — 주기(최대 하루)를 기다리지 않고 한 벌 만든다.
     *
     * 결과 고지는 **상태 카드**가 한다. WorkManager 백그라운드 작업이라 진행도 다이얼로그의
     * 대상이 아니고(D5에서 제외), 그래서 끝난 것을 알 길이 필요하다 — 작업 상태를 관찰해
     * 끝나면 카드를 다시 읽는다. 관찰하지 않으면 사용자는 화면을 나갔다 와야 결과를 본다.
     *
     * 연타 방어는 **`ExistingWorkPolicy.KEEP`이 하고**(워커 쪽), 버튼 비활성은 보조 수단이다 —
     * 다만 도는 동안 눌러도 아무 일이 없으면서 "시작했습니다"만 뜨는 것은 거짓이므로,
     * 도는 동안에는 버튼이 그 사실을 말한다.
     */
    private fun setupBackupNow() {
        val appContext = requireContext().applicationContext
        binding.backupNowButton.setOnClickListener {
            com.novelcharacter.app.backup.AutoBackupWorker.enqueueManual(appContext)
            Toast.makeText(requireContext(), R.string.backup_now_started, Toast.LENGTH_SHORT).show()
        }
        androidx.work.WorkManager.getInstance(appContext)
            .getWorkInfosForUniqueWorkLiveData(
                com.novelcharacter.app.backup.AutoBackupWorker.MANUAL_WORK_NAME
            )
            .observe(viewLifecycleOwner) { infos ->
                if (_binding == null) return@observe
                val running = infos?.any { !it.state.isFinished } == true
                binding.backupNowButton.isEnabled = !running
                binding.backupNowButton.setText(
                    if (running) R.string.backup_now_running else R.string.backup_now
                )
                // 막 끝났다면 상태 카드의 '마지막 성공/실패'가 이미 갱신돼 있다 — 다시 읽는다
                if (!running) loadBackupStatus()
            }
    }

    /** 자동 백업 옵션 행의 현재값 라벨 갱신 + '지금 백업'의 성격 고지 */
    private fun updateBackupOptionsLabel() {
        viewLifecycleOwner.lifecycleScope.launch {
            val settings = BackupSettingsStore(requireContext().applicationContext).getSettings()
            if (_binding == null) return@launch
            val imagesText = getString(
                if (settings.includeImages) R.string.backup_option_images_on else R.string.backup_option_images_off
            )
            binding.backupOptionsValue.text =
                getString(R.string.backup_options_value, imagesText, settings.maxBackups)
            // '지금 백업'이 회전 풀을 주기와 공유한다는 사실을 숨기지 않는다 — 연타하면
            // 주기 이력이 밀려난다(설계 D2 고지). 보관 개수는 설정을 따르므로 함께 갱신한다.
            binding.backupNowCaption.text =
                getString(R.string.backup_now_purpose, settings.maxBackups)
        }
    }

    /** 자동 백업 옵션 다이얼로그 — 이미지 포함 토글, 보관 개수 선택 */
    private fun showBackupOptionsDialog() {
        if (!isAdded) return
        val store = BackupSettingsStore(requireContext().applicationContext)
        viewLifecycleOwner.lifecycleScope.launch {
            val settings = store.getSettings()
            if (_binding == null || !isAdded) return@launch
            val imagesLabel = getString(
                R.string.backup_option_toggle_images,
                getString(if (settings.includeImages) R.string.backup_option_images_on else R.string.backup_option_images_off)
            )
            val maxLabel = getString(R.string.backup_option_choose_max, settings.maxBackups)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.backup_options)
                .setItems(arrayOf(imagesLabel, maxLabel)) { _, which ->
                    when (which) {
                        0 -> viewLifecycleOwner.lifecycleScope.launch {
                            store.setIncludeImages(!settings.includeImages)
                            updateBackupOptionsLabel()
                        }
                        1 -> showMaxBackupsDialog(store, settings.maxBackups)
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun showMaxBackupsDialog(store: BackupSettingsStore, current: Int) {
        if (!isAdded) return
        val choices = BackupSettingsStore.MAX_BACKUPS_CHOICES
        val labels = choices.map { getString(R.string.backup_max_item, it) }.toTypedArray()
        val checked = choices.indexOf(current).coerceAtLeast(0)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.backup_option_max_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                viewLifecycleOwner.lifecycleScope.launch {
                    store.setMaxBackups(choices[which])
                    updateBackupOptionsLabel()
                }
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showBackupRestoreDialog() {
        if (!isAdded) return

        if (!BackupEncryptor.isKeyAvailable()) {
            // 기기 키가 없어도 암호(패스프레이즈)로 만든 이식 가능 백업은 복원할 수 있으므로
            // 외부 파일 복원 경로는 열어둔다
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.backup_restore_title)
                .setMessage(getString(R.string.backup_restore_key_missing) + "\n\n" + getString(R.string.backup_restore_portable_still_ok))
                .setPositiveButton(R.string.backup_restore_from_external) { _, _ ->
                    restoreFileLauncher.launch(arrayOf("application/octet-stream"))
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }

        val options = arrayOf(
            getString(R.string.backup_export_to_external),
            getString(R.string.backup_restore_from_internal),
            getString(R.string.backup_restore_from_external)
        )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.backup_restore_title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> exportBackupToExternal()
                    1 -> showInternalBackupList()
                    2 -> restoreFileLauncher.launch(arrayOf("application/octet-stream"))
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun exportBackupToExternal() {
        if (!isAdded) return
        val app = requireContext().applicationContext as NovelCharacterApp
        val backupDir = File(app.filesDir, "backups")
        val latestBackup = backupDir.listFiles { f ->
            f.name.startsWith("NovelCharacter_AutoBackup_") && f.name.endsWith(".enc")
        }?.maxByOrNull { it.lastModified() }

        if (latestBackup == null) {
            Toast.makeText(requireContext(), R.string.backup_restore_no_backups, Toast.LENGTH_SHORT).show()
            return
        }

        // 형식 선택: 이식 가능(암호 설정, 다른 기기 복원 가능) / 기기 전용(현재 기기에서만 복원)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.backup_export_format_title)
            .setItems(
                arrayOf(
                    getString(R.string.backup_export_portable),
                    getString(R.string.backup_export_device_only)
                )
            ) { _, which ->
                when (which) {
                    0 -> showSetPassphraseDialog { passphrase ->
                        exportPortableBackup(latestBackup, passphrase)
                    }
                    1 -> confirmDeviceOnlyExport(latestBackup)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** 기기 전용 내보내기 — 기기 종속 암호화 고지 후 원본 .enc를 그대로 복사 */
    private fun confirmDeviceOnlyExport(latestBackup: File) {
        if (!isAdded) return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.backup_device_bound_title)
            .setMessage(R.string.backup_device_bound_message)
            .setPositiveButton(R.string.backup_export_continue) { _, _ ->
                // 앱의 보관물이다 — 건네고 나서도 지우지 않는다.
                pendingBackupExport = PendingExport(latestBackup, ownsFile = false)
                val dateFormat = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US)
                val fileName = "NovelCharacter_Backup_${dateFormat.format(Date(latestBackup.lastModified()))}.enc"
                backupExportLauncher.launch(fileName)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * 이식 가능 백업용 암호 설정 다이얼로그 (암호 + 확인 입력).
     * 검증 통과 시에만 onSet 호출 — 최소 길이/일치 여부를 다이얼로그 안에서 안내.
     */
    private fun showSetPassphraseDialog(onSet: (CharArray) -> Unit) {
        if (!isAdded) return
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val pad = (24 * density).toInt()

        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, (8 * density).toInt(), pad, 0)
        }
        val passwordType =
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        val editPass = android.widget.EditText(ctx).apply {
            hint = getString(R.string.backup_passphrase_hint)
            inputType = passwordType
        }
        val editConfirm = android.widget.EditText(ctx).apply {
            hint = getString(R.string.backup_passphrase_confirm_hint)
            inputType = passwordType
        }
        container.addView(editPass)
        container.addView(editConfirm)

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.backup_passphrase_set_title)
            .setMessage(R.string.backup_passphrase_message)
            .setView(container)
            .setPositiveButton(R.string.confirm, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setValidatedPositiveButton {
            val pass = editPass.text.toString()
            val confirm = editConfirm.text.toString()
            when {
                pass.length < BackupEncryptor.MIN_PASSPHRASE_LENGTH -> {
                    Toast.makeText(
                        ctx,
                        getString(R.string.backup_passphrase_too_short, BackupEncryptor.MIN_PASSPHRASE_LENGTH),
                        Toast.LENGTH_SHORT
                    ).show()
                    false
                }
                pass != confirm -> {
                    Toast.makeText(ctx, R.string.backup_passphrase_mismatch, Toast.LENGTH_SHORT).show()
                    false
                }
                else -> {
                    onSet(pass.toCharArray())
                    true
                }
            }
        }
        dialog.show()
    }

    /** 복원용 암호 입력 다이얼로그. */
    /**
     * 복원 암호 입력 — **취소도 종결이다.**
     *
     * 이 창은 `restore_ext_*.enc`(백업 한 벌 크기)의 소유권을 쥔 채 뜬다. 종전에는 성공
     * 외에 나가는 통로가 없어서, 취소하거나 바깥을 눌러 닫으면 그 파일이 **주인 없이**
     * 캐시에 남았다 — 게다가 [com.novelcharacter.app.excel.ActiveTransfers] 등재가 그대로라
     * 프로세스가 사는 동안 [앱 캐시 비우기]가 *"저장을 기다리는 파일 N개는 남겼습니다"*라며
     * 건너뛰었다(거짓 고지 · 개발 의도 2번).
     *
     * @param onCancelled 암호를 받지 못한 채 창이 닫혔다 — 부르는 쪽이 임시본을 놓는다.
     */
    private fun showEnterPassphraseDialog(
        onCancelled: () -> Unit = {},
        onEntered: (CharArray) -> Unit
    ) {
        if (!isAdded) {
            // 띄우지도 못했다 — 이어받을 사람이 없으므로 여기서도 종결이다.
            onCancelled()
            return
        }
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val pad = (24 * density).toInt()

        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, (8 * density).toInt(), pad, 0)
        }
        val editPass = android.widget.EditText(ctx).apply {
            hint = getString(R.string.backup_passphrase_hint)
            inputType =
                android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        container.addView(editPass)

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.backup_passphrase_enter_title)
            .setView(container)
            .setPositiveButton(R.string.confirm, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        var entered = false
        dialog.setValidatedPositiveButton {
            val pass = editPass.text.toString()
            if (pass.isEmpty()) {
                Toast.makeText(ctx, R.string.backup_passphrase_enter_title, Toast.LENGTH_SHORT).show()
                false
            } else {
                entered = true
                onEntered(pass.toCharArray())
                true
            }
        }
        // 취소·바깥 누름·뒤로가기가 전부 여기를 지난다 — 갈래마다 적으면 하나가 빠진다.
        dialog.setOnDismissListener { if (!entered) onCancelled() }
        dialog.show()
    }

    /**
     * 복원 실패의 문구 — **메모리 부족은 갈라 말한다** (R-17).
     *
     * *"다시 시도하세요"*는 메모리가 모자란 회차에서 답이 아니다. 줄일 수 있는 축을
     * 말해야 사용자가 할 일이 생긴다(옛 형식 백업이면 새로 내보낸 뒤 복원).
     */
    private fun restoreFailureMessage(t: Throwable): String =
        if (t is OutOfMemoryError) getString(R.string.backup_restore_failed_out_of_memory)
        else getString(R.string.backup_restore_failed, t.message)

    /**
     * 이어받을 사람이 없어진 전송 임시본을 놓는다 — 등재를 닫고 지운다.
     * **화면 수명 밖에서 돈다**: 창이 닫히는 그 순간이 화면이 사라지는 순간일 수 있다.
     */
    private fun discardTransferTemp(file: File) {
        transferScope.launch { releaseTransferTemp(file, handedOver = false) }
    }

    /**
     * 이식 가능 백업 생성: 기기 전용 .enc 복호화 → 암호 기반 재암호화 → SAF 저장.
     * 중간 평문 파일은 재암호화 직후 즉시 삭제한다.
     */
    private fun exportPortableBackup(deviceEncFile: File, passphrase: CharArray) {
        if (!isAdded) return
        val ctx = requireContext().applicationContext
        // 두 구간(복호화 · 암호를 걸어 다시 쓰기)이 모두 바이트 순회이고 총량을 안다 —
        // 각자 자기 총량으로 보고한다(합치면 단위가 다른 둘이 한 막대에 섞인다. R-26 · D5).
        val decryptScale = ProgressScale.forBytes(deviceEncFile.length())
        val progressDialog = showTaskProgress(
            R.string.backup_portable_progress_title,
            total = decryptScale.totalSteps,
            stageRes = R.string.backup_restore_stage_decrypt,
            format = TaskProgressDialog.CountFormat.MEGABYTES
        )
        val decryptStage = getString(R.string.backup_restore_stage_decrypt)
        val encryptStage = getString(R.string.backup_portable_stage_encrypt)

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val portableFile = withContext(Dispatchers.IO) {
                    val plainTemp = createTransferTemp(ctx, "export_plain_", ".xlsx")
                    try {
                        BackupEncryptor.decryptFile(deviceEncFile, plainTemp) { read ->
                            postProgress(
                                progressDialog, decryptScale.stepsFor(read), decryptScale.totalSteps,
                                decryptStage, TaskProgressDialog.CountFormat.MEGABYTES
                            )
                        }
                        // 두 번째 구간의 총량은 **평문 크기**다 — 복호화가 끝나야 알 수 있으므로
                        // 여기서 눈금을 새로 잡는다(총량 확정 후에 보고한다).
                        val encryptScale = ProgressScale.forBytes(plainTemp.length())
                        val portable = createTransferTemp(ctx, "export_portable_", ".enc")
                        BackupEncryptor.encryptFilePortable(plainTemp, portable, passphrase) { written ->
                            postProgress(
                                progressDialog, encryptScale.stepsFor(written), encryptScale.totalSteps,
                                encryptStage, TaskProgressDialog.CountFormat.MEGABYTES
                            )
                        }
                        portable
                    } finally {
                        com.novelcharacter.app.excel.ActiveTransfers.release(plainTemp)
                        plainTemp.delete()
                    }
                }
                progressDialog?.dismiss()
                if (!isAdded || _binding == null) {
                    // 건넬 화면이 없다 — 인계가 못 일어나므로 여기서 놓는다.
                    releaseTransferTemp(portableFile, handedOver = false)
                    return@launch
                }
                // 이 화면이 캐시에 만든 임시본이다 — 끝나면 지우고, 그 사이에는 지켜야 한다.
                pendingBackupExport = PendingExport(portableFile, ownsFile = true)
                val dateFormat = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US)
                val fileName =
                    "NovelCharacter_Backup_${dateFormat.format(Date(deviceEncFile.lastModified()))}_portable.enc"
                backupExportLauncher.launch(fileName)
            } catch (e: Exception) {
                AppLogger.error("Settings", "이식 가능 백업 생성 실패", e)
                progressDialog?.dismiss()
                if (_binding != null) {
                    Toast.makeText(ctx, getString(R.string.backup_export_failed, e.message), Toast.LENGTH_LONG).show()
                }
            } finally {
                passphrase.fill('\u0000')
            }
        }
    }

    private fun showInternalBackupList() {
        if (!isAdded) return
        val app = requireContext().applicationContext as NovelCharacterApp
        val backupDir = File(app.filesDir, "backups")
        val backupFiles = backupDir.listFiles { f ->
            f.name.startsWith("NovelCharacter_AutoBackup_") && f.name.endsWith(".enc")
        }?.sortedByDescending { it.lastModified() } ?: emptyList()

        if (backupFiles.isEmpty()) {
            Toast.makeText(requireContext(), R.string.backup_restore_no_backups, Toast.LENGTH_SHORT).show()
            return
        }

        // platform-parity-ok: 화면에 보이는 시각이다 — 사용자 로케일을 따르는 것이 옳다(R-22)
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        val labels = backupFiles.map { file ->
            val date = dateFormat.format(Date(file.lastModified()))
            val sizeMb = String.format(Locale.US, "%.1f", file.length() / 1024.0 / 1024.0)
            "$date  (${sizeMb}MB)"
        }.toTypedArray()

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.backup_restore_select)
            .setItems(labels) { _, which ->
                confirmAndRestore(backupFiles[which])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmAndRestore(encFile: File) {
        if (!isAdded) return
        // platform-parity-ok: 화면에 보이는 시각이다 — 사용자 로케일을 따르는 것이 옳다(R-22)
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        val label = dateFormat.format(Date(encFile.lastModified()))

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.backup_restore_confirm_title)
            .setMessage(getString(R.string.backup_restore_confirm_message, label))
            .setPositiveButton(R.string.confirm) { _, _ ->
                restoreFromEncryptedFile(encFile)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun restoreFromEncryptedUri(uri: Uri) {
        if (!isAdded) return
        val ctx = requireContext().applicationContext
        // **임시본의 주인을 `finally`가 든다.**
        //
        // `createTransferTemp`은 만드는 즉시 `ActiveTransfers.hold`로 등재한다. 그런데 종전에는
        // 놓는 자리가 **정상 갈래 안쪽에만** 있어서, `withContext` 경계에서 취소가 걸리면
        // (회전 한 번이면 그렇게 된다 — 액티비티가 재생성된다) 대입도, `!isAdded` 삭제 갈래도,
        // 인계도 전부 지나가지 못했다. 남은 파일은 **백업 한 벌 크기로 캐시에 앉은 채
        // '저장을 기다리는 파일'로 등재돼 있어 캐시 비우기가 영영 건너뛴다** — 프로세스가
        // 죽기 전에는 아무도 그것을 놓지 않는다.
        //
        // 종전 `!isAdded` 갈래에도 구멍이 있었다: 파일은 지우면서 **등재는 안 닫았다.**
        // 둘을 함께 닫는 것이 `discardTransferTemp`이고, 그것은 **화면과 다른 스코프**
        // (`transferScope`)에서 돌므로 취소된 이 스코프의 `finally`에서도 끝까지 간다.
        var tempEncFile: File? = null
        var handedOver = false
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val temp = withContext(Dispatchers.IO) {
                    val t = createTransferTemp(ctx, "restore_ext_", ".enc")
                    tempEncFile = t
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        t.outputStream().use { output -> input.copyTo(output) }
                    } ?: throw Exception(getString(R.string.backup_file_open_failed))
                    t
                }
                tempEncFile = temp
                // **소유권을 함께 넘긴다.** 종전에는 *"비동기로 읽으므로 즉시 지우면 경쟁
                // 조건"*이라며 삭제를 포기하고 시스템에 맡겼는데, 받는 쪽도 남의 파일로 보아
                // 지우지 않아 **소유자가 아무도 없었다** — 복원할 때마다 옮겨 온 백업이
                // 캐시에 그대로 쌓였다. 만든 자리가 지운다(이 저장소의 규약).
                val isPortable = withContext(Dispatchers.IO) { BackupEncryptor.isPortableFormat(temp) }
                // 화면이 사라졌으면 아무도 이어받지 않는다 — 아래 `finally`가 놓는다.
                if (!isAdded) return@launch
                if (isPortable) {
                    // 이식 가능 형식 — 기기 키 대신 암호 입력으로 복원.
                    // **취소하면 여기서 놓는다** — 창이 소유권을 쥔 채 닫히면 주인이 없어진다.
                    showEnterPassphraseDialog(
                        onCancelled = { discardTransferTemp(temp) }
                    ) { passphrase ->
                        restoreFromPortableFile(temp, passphrase, ownsEncFile = true)
                    }
                } else {
                    restoreFromEncryptedFile(temp, ownsEncFile = true)
                }
                handedOver = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                // **취소는 실패가 아니다** — 삼키면 화면 파괴가 '복원 실패'로 둔갑한다(B-228).
                throw e
            } catch (t: Throwable) {
                // **`Error`도 받는다** — 옛 형식 백업의 복호화는 메모리를 크게 쓰고,
                // `OutOfMemoryError`가 여기를 그냥 지나가면 프로세스가 그대로 죽는다(R-70).
                AppLogger.error("Settings", "백업 복원 실패 (복호화)", t)
                if (_binding != null) {
                    Toast.makeText(ctx, restoreFailureMessage(t), Toast.LENGTH_LONG).show()
                }
            } finally {
                if (!handedOver) tempEncFile?.let { discardTransferTemp(it) }
            }
        }
    }

    /** 불확정 진행 표시 다이얼로그 (총량을 셀 수 없는 단발 IO 작업용) — 공용 유틸 위임 */
    private fun createProgressDialog(messageRes: Int): AlertDialog =
        com.novelcharacter.app.util.createProgressDialog(requireContext(), messageRes)

    // ---------- 작업형 진행도 (규약 R-26 · B-51) ----------
    //
    // 백업 복원(복호화)·이식 백업 만들기·월드패키지 내보내기는 전부 **총량을 아는** 작업인데
    // 종전에는 불확정 스피너뿐이었다 — 수백 MB짜리 백업에서 "도는 중"과 "멈춤"이 구분되지 않았다.
    // 바이트 구간은 MB 눈금으로 환산해 보고한다([ProgressScale] — 상한이 Int를 넘기 때문).

    /** 작업형 진행 창. 화면이 없으면 null이고 작업은 그대로 진행된다. */
    private fun showTaskProgress(
        @androidx.annotation.StringRes titleRes: Int,
        total: Int,
        @androidx.annotation.StringRes stageRes: Int,
        format: TaskProgressDialog.CountFormat = TaskProgressDialog.CountFormat.ITEMS,
        onCancel: (() -> Unit)? = null
    ): TaskProgressDialog.Handle? {
        if (!isAdded) return null
        return runCatching {
            TaskProgressDialog.show(
                requireContext(), titleRes = titleRes, total = total,
                stageRes = stageRes, format = format, onCancel = onCancel
            )
        }.getOrNull()
    }

    /** 진행도 갱신 — 작업은 IO, 갱신은 메인. 화면이 사라진 뒤의 갱신은 조용히 버린다. */
    private fun postProgress(
        handle: TaskProgressDialog.Handle?,
        current: Int,
        total: Int,
        stage: String? = null,
        format: TaskProgressDialog.CountFormat = TaskProgressDialog.CountFormat.ITEMS
    ) {
        handle ?: return
        activity?.runOnUiThread { if (isAdded) handle.update(current, total, stage, format) }
    }

    /**
     * @param ownsEncFile 넘긴 쪽이 **소유권까지 넘겼는가**(외부에서 옮겨 온 임시 .enc).
     *   자동 백업 목록에서 고른 파일은 앱의 보관물이라 **지우면 안 된다** — 그래서 기본은 false다.
     */
    private fun restoreFromEncryptedFile(encFile: File, ownsEncFile: Boolean = false) {
        if (!isAdded) return

        val ctx = requireContext()
        // 복호화는 총량(파일 바이트)을 아는 작업형이다(R-26 · B-51) — 종전의 불확정 스피너로는
        // 수백 MB짜리 백업에서 도는 중인지 멈춘 것인지 알 수 없었다(사용자 회신이 이 항목의 근거다).
        // 취소는 제공하지 않는다: 이어지는 가져오기가 DB를 갈아 끼우므로 중간 경계가 없고,
        // 복호화만 끊어 봐야 얻는 것이 없다.
        val scale = ProgressScale.forBytes(encFile.length())
        val progressDialog = showTaskProgress(
            R.string.backup_restore_progress_title,
            total = scale.totalSteps,
            stageRes = R.string.backup_restore_stage_decrypt,
            format = TaskProgressDialog.CountFormat.MEGABYTES
        )

        viewLifecycleOwner.lifecycleScope.launch {
            var tempXlsx: File? = null
            var handedOver = false
            try {
                // 복호화
                tempXlsx = withContext(Dispatchers.IO) {
                    val xlsx = createTransferTemp(ctx, "restore_", ".xlsx")
                    BackupEncryptor.decryptFile(encFile, xlsx) { read ->
                        postProgress(
                            progressDialog, scale.stepsFor(read), scale.totalSteps,
                            format = TaskProgressDialog.CountFormat.MEGABYTES
                        )
                    }
                    xlsx
                }
                if (_binding == null) return@launch

                // 복호화된 파일을 직접 전달 (불필요한 복사 없이)
                progressDialog?.dismiss()
                // 복호화 xlsx의 소유권을 가져오기에 넘긴다 — 다 읽은 뒤 그쪽이 지운다.
                excel.restoreFromLocalFile(tempXlsx!!, ownsFile = true)
                handedOver = true

            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                AppLogger.error("Settings", "백업 복원 실패", t)
                progressDialog?.dismiss()
                if (_binding != null) {
                    // 복호화 실패의 가장 흔한 원인(다른 기기의 백업)을 함께 안내.
                    // **메모리 부족에는 그 안내를 붙이지 않는다** — 원인이 기기 키가 아니다.
                    val message =
                        if (t is OutOfMemoryError) restoreFailureMessage(t)
                        else restoreFailureMessage(t) + "\n" + getString(R.string.backup_restore_device_hint)
                    Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
                }
            } finally {
                // **인계가 못 일어난 갈래에서 임시본의 주인은 여기다** — 실패도, 화면이
                // 사라져 조기 반환한 갈래도 전부 이 자리를 지난다.
                releaseTransferTemp(tempXlsx, handedOver)
                // 복호화가 끝났으면(성공이든 실패든) 옮겨 온 .enc는 더 볼 일이 없다.
                if (ownsEncFile) withContext(Dispatchers.IO) { encFile.delete() }
            }
        }
    }

    /**
     * 이식 가능(암호) 백업 복원. 잘못된 암호(GCM 태그 검증 실패)는
     * 오류로 끝내지 않고 재입력 다이얼로그로 되돌린다 — 변수 제어 원칙.
     */
    /**
     * @param ownsEncFile [restoreFromEncryptedFile]과 같은 계약. **암호 재입력 갈래에서는
     *   지우지 않고 소유권을 그대로 넘긴다** — 다음 시도가 같은 파일을 다시 읽는다.
     */
    private fun restoreFromPortableFile(encFile: File, passphrase: CharArray, ownsEncFile: Boolean = false) {
        if (!isAdded) return

        val ctx = requireContext()
        val scale = ProgressScale.forBytes(encFile.length())
        val progressDialog = showTaskProgress(
            R.string.backup_restore_progress_title,
            total = scale.totalSteps,
            stageRes = R.string.backup_restore_stage_decrypt,
            format = TaskProgressDialog.CountFormat.MEGABYTES
        )

        viewLifecycleOwner.lifecycleScope.launch {
            var tempXlsx: File? = null
            var handedOver = false
            try {
                tempXlsx = withContext(Dispatchers.IO) {
                    val xlsx = createTransferTemp(ctx, "restore_", ".xlsx")
                    try {
                        BackupEncryptor.decryptFilePortable(encFile, xlsx, passphrase) { read ->
                            postProgress(
                                progressDialog, scale.stepsFor(read), scale.totalSteps,
                                format = TaskProgressDialog.CountFormat.MEGABYTES
                            )
                        }
                    } catch (t: Throwable) {
                        // `Error`도 받는다 — 반쪽 xlsx가 캐시에 남지 않게(R-70). 되던지므로 처분은 그대로다.
                        xlsx.delete()
                        throw t
                    }
                    xlsx
                }
                if (_binding == null) return@launch

                progressDialog?.dismiss()
                // 복호화 xlsx의 소유권을 가져오기에 넘긴다 — 다 읽은 뒤 그쪽이 지운다.
                excel.restoreFromLocalFile(tempXlsx!!, ownsFile = true)
                handedOver = true
                if (ownsEncFile) withContext(Dispatchers.IO) { encFile.delete() }
            } catch (e: javax.crypto.AEADBadTagException) {
                // 잘못된 암호 — 재입력 기회 제공. **여기서는 .enc를 지우지 않는다**:
                // 다음 시도가 같은 파일을 다시 읽으므로 소유권을 그대로 넘긴다.
                progressDialog?.dismiss()
                if (_binding != null && isAdded) {
                    Toast.makeText(ctx, R.string.backup_passphrase_wrong, Toast.LENGTH_SHORT).show()
                    showEnterPassphraseDialog(
                        // 재입력을 취소했다 — 이 파일을 쥔 것은 이 갈래뿐이다.
                        onCancelled = { if (ownsEncFile) discardTransferTemp(encFile) }
                    ) { retry ->
                        restoreFromPortableFile(encFile, retry, ownsEncFile = ownsEncFile)
                    }
                } else if (ownsEncFile) {
                    // 다시 물을 화면이 없다 — 이어받을 사람이 없으므로 여기서 지운다.
                    withContext(Dispatchers.IO) { encFile.delete() }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                AppLogger.error("Settings", "이식 백업 복원 실패", t)
                progressDialog?.dismiss()
                if (ownsEncFile) withContext(Dispatchers.IO) { encFile.delete() }
                if (_binding != null) {
                    Toast.makeText(ctx, restoreFailureMessage(t), Toast.LENGTH_LONG).show()
                }
            } finally {
                releaseTransferTemp(tempXlsx, handedOver)
                passphrase.fill(' ')
            }
        }
    }

    // ── Error Log ──

    private fun loadErrorLogSummary() {
        viewLifecycleOwner.lifecycleScope.launch {
            val count = withContext(Dispatchers.IO) { AppLogger.getErrorCount() }
            if (_binding == null) return@launch
            if (count == 0) {
                binding.errorLogSummaryText.text = getString(R.string.error_log_no_errors)
            } else {
                val lastTime = withContext(Dispatchers.IO) { AppLogger.getLastErrorTime() }
                val timeStr = if (lastTime != null && lastTime > 0) {
                    // platform-parity-ok: 화면에 보이는 시각이다 — 사용자 로케일을 따르는 것이 옳다(R-22)
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(lastTime))
                } else "?"
                binding.errorLogSummaryText.text = getString(R.string.error_log_summary, timeStr, count)
            }
        }
    }

    private fun showErrorLogDialog() {
        viewLifecycleOwner.lifecycleScope.launch {
            val maxDisplay = 100
            val entries = withContext(Dispatchers.IO) { AppLogger.readAllLogs(maxDisplay + 1) }
            if (_binding == null) return@launch
            val ctx = requireContext()

            if (entries.isEmpty()) {
                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.settings_error_log)
                    .setMessage(getString(R.string.error_log_empty))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@launch
            }

            // platform-parity-ok: 화면에 보이는 시각이다 — 사용자 로케일을 따르는 것이 옳다(R-22)
            val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val displayEntries = entries.take(maxDisplay)
            val sb = StringBuilder()
            for (entry in displayEntries) {
                val timeStr = if (entry.timestamp > 0) dateFormat.format(Date(entry.timestamp)) else "?"
                sb.appendLine("[${entry.level}] $timeStr")
                sb.appendLine("[${entry.tag}] ${entry.message}")
                if (!entry.stackTrace.isNullOrBlank()) {
                    val trace = entry.stackTrace.lines().take(8).joinToString("\n")
                    sb.appendLine(trace)
                    if (entry.stackTrace.lines().size > 8) sb.appendLine("  ...")
                }
                sb.appendLine()
            }
            if (entries.size > maxDisplay) {
                sb.appendLine(getString(R.string.error_log_more, entries.size - maxDisplay))
            }

            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.settings_error_log)
                .setMessage(sb.toString().trimEnd())
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.error_log_share) { _, _ -> shareErrorLogs() }
                .setNegativeButton(R.string.error_log_clear) { _, _ -> confirmClearLogs() }
                .show()
        }
    }

    private fun shareErrorLogs() {
        val ctx = requireContext()
        val files = AppLogger.getLogFiles()
        if (files.isEmpty()) {
            Toast.makeText(ctx, R.string.error_log_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val authority = "${ctx.packageName}.fileprovider"
        val uris = files.mapNotNull { file ->
            try {
                androidx.core.content.FileProvider.getUriForFile(ctx, authority, file)
            } catch (_: Exception) { null }
        }
        if (uris.isEmpty()) return
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/plain"
            putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, ArrayList(uris))
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(android.content.Intent.createChooser(intent, getString(R.string.error_log_share)))
    }

    private fun confirmClearLogs() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_error_log)
            .setMessage(R.string.error_log_clear_confirm)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                AppLogger.clearAllLogs()
                Toast.makeText(requireContext(), R.string.error_log_cleared, Toast.LENGTH_SHORT).show()
                loadErrorLogSummary()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ── App Reset ──

    private fun showResetConfirmDialog() {
        val ctx = requireContext()
        val deleteBackupsCheckBox = android.widget.CheckBox(ctx).apply {
            text = getString(R.string.reset_delete_backups)
            setPadding((16 * resources.displayMetrics.density).toInt(), 0, 0, 0)
        }

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.reset_confirm_title)
            .setMessage(R.string.reset_confirm_message)
            .setView(deleteBackupsCheckBox)
            .setPositiveButton(R.string.reset_action) { _, _ ->
                // 2단계 최종 확인
                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.reset_confirm_title)
                    .setMessage(R.string.reset_final_confirm)
                    .setPositiveButton(R.string.reset_action) { _, _ ->
                        executeReset(deleteBackupsCheckBox.isChecked)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun executeReset(deleteBackups: Boolean) {
        val ctx = requireContext()
        val app = ctx.applicationContext as NovelCharacterApp
        val db = app.database

        // 대량 DB·파일 삭제 — 완료까지 진행 표시로 조용한 실패와 구분(변수 제어)
        val progress = createProgressDialog(R.string.reset_in_progress)
        progress.show()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                // DB 초기화 (트랜잭션 내 FK CASCADE 안전 순서)
                //
                // **비우는 범위의 단일 소스는 [ResetPlan]이다** (S-13). 아래 호출 순서는
                // ResetPlan.explicitOrder와 같아야 하며, 순수 JVM 테스트(ResetPlanTest)와
                // tools/verify_reset_coverage.py가 셋(엔티티 목록 · 계획 · 이 호출부)을 대조한다.
                // 엔티티를 늘리고 여기를 잊으면 그 테이블은 '모든 데이터 삭제' 뒤에도 살아남는다.
                db.withTransaction {
                    db.characterRelationshipChangeDao().deleteAll()
                    db.characterRelationshipDao().deleteAll()
                    db.factionMembershipDao().deleteAll()
                    db.factionDao().deleteAll()
                    db.characterStateChangeDao().deleteAll()
                    db.temporalRecordDao().deleteAllRecords()
                    db.temporalRecordDao().deleteAllOrderLinks()
                    db.temporalRecordDao().deleteAllBases()
                    db.temporalRecordDao().deleteAllNovelCalendars()
                    db.temporalRecordDao().deleteAllCalendars()
                    db.timelineDao().deleteAllCrossRefs()
                    db.timelineDao().deleteAllEventNovelCrossRefs()
                    db.timelineDao().deleteAllEvents()
                    db.characterDao().deleteAll()
                    db.fieldDefinitionDao().deleteAll()
                    db.novelDao().deleteAll()
                    db.universeDao().deleteAll()
                    db.nameBankDao().deleteAll()
                    db.userPresetTemplateDao().deleteAll()
                    db.searchPresetDao().deleteAll()
                    db.recentActivityDao().deleteAll()
                    // ── S-13: 여기부터가 종전에 빠져 있던 독립 테이블들이다 ──
                    // 스냅샷 행을 **파일 삭제보다 먼저** 지운다. 순서가 반대면 "스냅샷이 살아 있는 동안
                    // 그 파일은 남긴다"는 규약과 충돌하고, 그 사이 복원하면 깨진 캐릭터가 되살아난다.
                    db.trashSnapshotDao().deleteAll()
                    db.operationLogDao().clear()
                    db.naturalBatchJournalDao().deleteAll()
                    db.characterListPresetDao().deleteAll()
                    // image_meta는 FK가 없어 어떤 부모로도 지워지지 않았다. 이것을 지워야
                    // 자식 image_tags의 CASCADE도 비로소 성립한다(그전까지 태그가 영원히 남았다).
                    db.imageMetaDao().deleteAll()
                    // 전역 기본 필드 템플릿(B-119)은 세계관에 매달리지 않는다 — 위 universes
                    // 삭제로는 사라지지 않으므로 직접 지운다(ResetPlan이 explicit로 든 이유).
                    db.defaultFieldTemplateDao().deleteAll()
                    // 자동 색 기억(2026.12.06)도 전역 표다 — 직접 지운다.
                    db.colorNameMemoryDao().deleteAll()
                }

                // ⚠️ **뒤처리 전부가 한 `NonCancellable` 블록 안에 있어야 한다 — 나누면 샌다.**
                //
                // 위 트랜잭션이 커밋된 순간 DB는 이미 비었고, 남은 뒤처리(설정·파일·로그·백업·
                // DataStore)는 반드시 따라와야 한다. 남는 것의 해악은 이 함수 자신이 적어 두었다 —
                // `folder_roundtrip_prefs`가 남으면 사용자가 정리 폴더에 다시 놓은 이미지가
                // *"이미 내보낸 사본"*으로 판정돼 무통보로 안 들어온다. **시작한 초기화는 끝까지
                // 간다**(R-26이 취소를 요구하지 않는 부류다 — 반쪽 상태가 취소보다 나쁘다).
                //
                // **`NonCancellable`이 지키는 것은 블록 *안*뿐이다.** 블록이 끝나 바깥 코루틴으로
                // 돌아오는 순간 `DispatchedTask`가 바깥 잡을 다시 보고, 그사이 취소됐으면
                // 거기서 던진다. 그래서 종전처럼 두 블록으로 나누면 **첫 블록만 돌고 둘째 블록은
                // 시작조차 못 한다** — 회전 한 번이면(`MainActivity`에 `configChanges`가 없어
                // 액티비티가 재생성된다) 설정만 비고 파일·로그·백업·DataStore는 그대로 남았다.
                // 코루틴 하니스로 실측한 모양이다(2026.08.23). **여기를 다시 쪼개지 말 것.**
                //
                // 같은 이유로 **완료 고지도 이 블록 안에서 나간다.** 바깥으로 빼면 돌아오는 길에
                // 취소가 던져져 고지가 통째로 사라지고, 아래 `catch`가 그 취소를 잡아
                // *"초기화 실패"*라고 말한다 — 다 지워 놓고 실패했다고 말하는 자리다.

                // SharedPreferences 초기화 (테마 제외) — 초기화가 UI 상태 찌꺼기를 남기지 않게
                // 실제 사용 중인 prefs 파일명과 일치시켜 유지한다(과거 죽은 이름 4개 교정:
                // search_filters→search_ui_state, namebank_prefs→namebank_ui_state,
                // graph_prefs→graph_ui_state, universe_list_state→character_list_ui)
                withContext(Dispatchers.IO + NonCancellable) {
                    // 색 사전이 든 기억 사본도 비운 표에 맞춘다 — 남기면 초기화 뒤에도 옛 색으로 답한다.
                    app.colorPackRepository.reloadMemory()
                    listOf(
                        // **`image_index_prefs`는 이제 쓰는 코드가 없다 (B-106 ⓑ)** — 작품·세계관
                        // 카드도 시드 방식으로 옮겨 가며 저장소가 사라졌다. **그래도 목록에 남긴다:**
                        // 옛 버전에서 올라온 기기에는 그 파일이 그대로 있고, 지우는 경로가 여기뿐이다.
                        // 쓰는 코드가 없다는 이유로 이 줄을 걷어내면 **그 찌꺼기가 영영 남는다.**
                        "image_index_prefs", "timeline_ui_state", "stats_prefs",
                        "supplement_criteria", "supplement_ui_state", "search_ui_state",
                        "namebank_ui_state", "graph_ui_state", "character_list_ui",
                        "analysis_ui_state", "image_manager_ui_state", "field_manage_ui_state", "color_picker_ui_state",
                        "field_library_ui_state",
                        "assistant_prefs", "app_migrations",
                        // 편집 드래프트 — 초기화 후 재사용된 캐릭터 id에 이전 드래프트가 되살아나지 않도록
                        "character_edit_drafts",
                        // S-13: 이미지 폴더 왕복 장부(지문·개명 별칭). 데이터를 다 지우고도 이것이 남으면,
                        // 사용자가 정리 폴더에 다시 놓은 이미지가 "이미 내보낸 사본"으로 판정돼
                        // 진입 감지에 잡히지 않는다 — 조용히 안 들어온다(무통보 유실).
                        "folder_roundtrip_prefs"
                        // **일부러 남기는 것:** theme_cache(테마) · ai_keys · ai_providers ·
                        // ai_prompt_settings · onboarding_prefs. 이들은 '작품 데이터'가 아니라
                        // 사용자 설정·자격증명이며, 데이터를 지운다고 API 키를 다시 입력하게 만들
                        // 이유가 없다. 지우려면 확인 다이얼로그에 별도 항목으로 물어야 한다(자율성).
                    ).forEach { name ->
                        ctx.getSharedPreferences(name, android.content.Context.MODE_PRIVATE)
                            .edit().clear().apply()
                    }

                    // 파일 삭제 — 이미지 파일.
                    // 커밋 전 임시 산출물도 함께 지운다 — 회전 임시본은 `.tmp`라
                    // 확장자 목록에 걸리지 않아 초기화 뒤에도 홀로 남았다.
                    ctx.filesDir.listFiles()?.filter {
                        it.isFile && (
                            com.novelcharacter.app.util.ImageFileFormat.hasImageExtension(it.name) ||
                                com.novelcharacter.app.util.ImageImportHelper.isTempArtifact(it.name)
                            )
                    }?.forEach { it.delete() }

                    // 로그
                    AppLogger.clearAllLogs()

                    // 백업 (선택)
                    if (deleteBackups) {
                        java.io.File(ctx.filesDir, "backups").deleteRecursively()
                    }

                    // DataStore
                    app.backupStatusStore.clear()

                    // **고지는 화면이 사라져도 간다** — 앱 컨텍스트로, 이 블록 *안에서* 띄운다.
                    // 되돌릴 수 없는 파괴가 끝난 사실을 회전 한 번에 잃으면, 사용자는 초기화가
                    // 됐는지 만 것인지 알 방법이 없다(개발 의도 2번).
                    withContext(Dispatchers.Main) {
                        Toast.makeText(app, R.string.reset_complete, Toast.LENGTH_LONG).show()
                    }
                }

                // 뷰를 만지는 두 줄만 뷰가 살아 있을 때 돈다.
                if (_binding != null) {
                    loadBackupStatus()
                    loadErrorLogSummary()
                }
            } catch (e: CancellationException) {
                // **취소는 실패가 아니다.** 여기에 닿았다는 것은 파괴와 뒤처리가 위
                // `NonCancellable` 블록에서 끝났고 완료 고지도 이미 나갔다는 뜻이거나,
                // 트랜잭션이 롤백돼 **아무것도 지워지지 않았다**는 뜻이다. 둘 다 «실패»가
                // 아니므로 실패 고지를 띄우지 않는다 — 띄우면 다 지워 놓고 실패했다고 말한다.
                throw e
            } catch (e: Exception) {
                AppLogger.error("Settings", "앱 초기화 실패", e)
                Toast.makeText(app, "초기화 실패: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                progress.dismissSafely()
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val KEY_PENDING_BACKUP_FILE = "pendingBackupExportFilePath"
        private const val KEY_PENDING_BACKUP_OWNS = "pendingBackupExportOwnsFile"

        /**
         * SAF 저장을 **화면 수명에서 떼어 놓는** 스코프.
         *
         * 목적지는 사용자가 이미 고른 실제 파일이라, 복사가 회전 한 번에 끊기면 그 자리에
         * 반쪽 파일이 멀쩡한 이름으로 남는다. `ExcelExporter`가 같은 이유로 자기 스코프를
         * 드는 그 자리와 같은 처분이다. 프로세스 수명이며 회차마다 코루틴 하나뿐이다.
         */
        private val transferScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    // ===== PC에서 편집 (docs/pc_companion_design_2026-11.md) =====

    private val bridgeStore by lazy { com.novelcharacter.app.pcbridge.BridgeSettingsStore(requireContext().applicationContext) }

    /**
     * 서버 켬·끔과 접속 주소.
     *
     * **주소는 켜져 있을 때만 채운다.** 주소에 토큰이 들어 있고, 꺼진 상태의 주소를 보여 주면
     * 사용자가 그것을 PC에 적어 두고 *"왜 안 되지"*를 만난다.
     *
     * 리스너 전에 상태를 세우는 규약은 위 스위치들과 같다 — 세우는 순서가 바뀌면 화면을 열는
     * 것만으로 설정이 뒤집힌다.
     */
    private fun bindPcBridge() {
        viewLifecycleOwner.lifecycleScope.launch {
            val settings = bridgeStore.get()
            if (_binding == null) return@launch
            binding.switchPcBridge.isChecked = settings.enabled
            binding.switchPcBridgeTetherOnly.isChecked = settings.tetherOnly

            // **배선을 먼저 하고 주소 읽기를 맨 뒤에 둔다.** `refreshBridgeAddress`는
            // 네트워크 인터페이스를 IO에서 읽어 **중단된다** — 그 사이 사용자가 설정 화면을
            // 떠나면 `_binding`이 null이 되고, 이어지는 `binding.…`이 그 자리에서 죽는다
            // (`binding`은 `_binding!!`이다). 배선은 중단하지 않으므로 순서를 뒤집으면
            // 그 창이 사라진다.
            binding.switchPcBridge.setOnCheckedChangeListener { _, checked ->
                viewLifecycleOwner.lifecycleScope.launch {
                    bridgeStore.setEnabled(checked)
                    if (checked) {
                        // 토큰이 없으면 여기서 발급된다 — 주소를 그릴 때 이미 있어야 한다.
                        bridgeStore.ensureToken()
                        com.novelcharacter.app.pcbridge.PcBridgeService.start(requireContext().applicationContext)
                    } else {
                        com.novelcharacter.app.pcbridge.PcBridgeService.stop(requireContext().applicationContext)
                    }
                    refreshBridgeAddress()
                }
            }

            binding.switchPcBridgeTetherOnly.setOnCheckedChangeListener { _, checked ->
                viewLifecycleOwner.lifecycleScope.launch {
                    bridgeStore.setTetherOnly(checked)
                    // 범위가 바뀌면 **보여 줄 주소도 바뀐다** — 케이블 전용으로 좁히는 순간
                    // 와이파이 주소는 더 이상 쓸 수 없으므로 화면에서 사라져야 한다.
                    refreshBridgeAddress()
                    if (bridgeStore.get().enabled) {
                        com.novelcharacter.app.pcbridge.PcBridgeService.start(requireContext().applicationContext)
                    }
                }
            }

            binding.editPcBridgePort.setText(settings.port.toString())
            bindPcBridgePort()

            binding.btnPcBridgeCopy.setOnClickListener {
                val text = binding.pcBridgeAddressText.text?.toString().orEmpty()
                if (text.isBlank()) return@setOnClickListener
                val cm = requireContext().getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("url", text))
                notifySuccess(getString(R.string.pc_bridge_address_copied))
            }

            // **고지하고 나서 끊는다.** 새로 발급하면 PC 즐겨찾기가 죽으므로 묻지 않고
            // 바꾸지 않는다(개발 의도 2번 — 말없이 잃게 하지 않는다).
            binding.btnPcBridgeRegenerate.setOnClickListener {
                com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.pc_bridge_regenerate_confirm_title)
                    .setMessage(R.string.pc_bridge_regenerate_confirm_body)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        viewLifecycleOwner.lifecycleScope.launch {
                            bridgeStore.regenerateToken()
                            if (bridgeStore.get().enabled) {
                                com.novelcharacter.app.pcbridge.PcBridgeService.start(requireContext().applicationContext)
                            }
                            refreshBridgeAddress()
                            if (_binding != null) {
                                notifySuccess(getString(R.string.pc_bridge_regenerated))
                            }
                        }
                    }
                    .show()
            }

            // 배선이 끝난 뒤에 읽는다(위 상자의 이유).
            refreshBridgeAddress()
        }
    }

    /**
     * 포트 입력칸.
     *
     * **포커스를 떠날 때 반영한다** — 글자마다 저장하면 `8`을 적는 순간(범위 밖) 거절되고,
     * `87`에서 또 거절돼 사용자가 `8787`을 끝까지 적을 수 없다.
     *
     * **범위를 벗어나면 거절하고 되돌린다** — 조용히 깎아 넣지 않는다. 깎으면 사용자가 적은
     * 수와 서버가 쓰는 수가 달라지는데, 그 사실이 어디에도 적히지 않는다
     * (`BridgeSettingsStore.setPort`가 `coerceIn`을 하는 것은 **저장 계층의 마지막 방어**이고
     * 화면의 응답이 아니다).
     */
    private fun bindPcBridgePort() {
        binding.editPcBridgePort.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) return@setOnFocusChangeListener
            viewLifecycleOwner.lifecycleScope.launch {
                val typed = binding.editPcBridgePort.text?.toString()?.trim().orEmpty()
                val current = bridgeStore.get()
                val value = typed.toIntOrNull()
                if (value == null || value < com.novelcharacter.app.pcbridge.BridgeSettingsStore.MIN_PORT ||
                    value > com.novelcharacter.app.pcbridge.BridgeSettingsStore.MAX_PORT
                ) {
                    if (_binding == null) return@launch
                    binding.layoutPcBridgePort.error = getString(
                        R.string.pc_bridge_port_invalid,
                        com.novelcharacter.app.pcbridge.BridgeSettingsStore.MIN_PORT,
                        com.novelcharacter.app.pcbridge.BridgeSettingsStore.MAX_PORT
                    )
                    binding.editPcBridgePort.setText(current.port.toString())
                    return@launch
                }
                if (_binding != null) binding.layoutPcBridgePort.error = null
                if (value == current.port) return@launch
                bridgeStore.setPort(value)
                // 포트가 바뀌면 **주소도 서버도 바뀐다.** 켜져 있으면 새 포트로 다시 세운다 —
                // 그러지 않으면 화면의 주소와 실제로 열린 포트가 갈린다.
                if (current.enabled) {
                    com.novelcharacter.app.pcbridge.PcBridgeService.stop(requireContext().applicationContext)
                    com.novelcharacter.app.pcbridge.PcBridgeService.start(requireContext().applicationContext)
                }
                refreshBridgeAddress()
            }
        }
    }

    /** 지금 쓸 수 있는 주소 한 줄. 없으면 그 사실을 적는다 — 빈 칸으로 두지 않는다. */
    private suspend fun refreshBridgeAddress() {
        val settings = bridgeStore.get()
        if (_binding == null) return
        if (!settings.enabled || settings.token.isEmpty()) {
            binding.pcBridgeAddressText.text = ""
            return
        }
        val urls = withContext(Dispatchers.IO) {
            com.novelcharacter.app.pcbridge.BridgeAddresses
                .reachableUrls(settings.mode, settings.port, settings.token)
        }
        if (_binding == null) return
        binding.pcBridgeAddressText.text =
            if (urls.isEmpty()) getString(R.string.pc_bridge_address_none) else urls.joinToString("\n")
    }
}
