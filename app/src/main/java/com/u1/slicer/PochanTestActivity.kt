package com.u1.slicer

import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.u1.slicer.data.NightPrintGcodeAudit
import com.u1.slicer.data.NightPrintJobPackage
import com.u1.slicer.data.NightPrintRecipeContract
import com.u1.slicer.data.PochanReport
import com.u1.slicer.data.BambuConfig
import com.u1.slicer.data.BambuModel
import com.u1.slicer.data.PochanTestLink
import com.u1.slicer.data.Printer
import com.u1.slicer.data.PrinterKind
import com.u1.slicer.data.PrintersConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Po-chan test mode entry point.
 *
 * Flow: deep link -> CEO confirmation (one tap) -> https download with
 * SHA-256 verification -> NPJOB unpack -> recipe apply -> auto slice ->
 * existing audit/contract gates -> JSON report + G-code saved/shared.
 *
 * This activity deliberately has no print, upload, or printer-connection
 * action. Slice-only is enforced by [PochanTestLink] mode validation and by
 * the absence of any printer path here.
 */
class PochanTestActivity : ComponentActivity() {

    private val viewModel: SlicerViewModel by viewModels()

    private var request by mutableStateOf<PochanTestLink.Request?>(null)
    private var status by mutableStateOf("リンクを確認しています…")
    private var reportJson by mutableStateOf<String?>(null)
    private var reportFile by mutableStateOf<File?>(null)
    private var gcodeFile by mutableStateOf<File?>(null)
    private var started by mutableStateOf(false)
    private var pastedLink by mutableStateOf("")
    private var localPackage by mutableStateOf<File?>(null)
    private var localName by mutableStateOf<String?>(null)
    private var localSha256 by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent { PochanTestScreen() }
    }

    // singleTask: a deep link tapped while this screen is already open
    // arrives here instead of onCreate. Without this the old (empty)
    // state stayed on screen and the link looked ignored.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val raw = intent?.dataString
        if (raw.isNullOrBlank()) {
            if (request == null && localPackage == null) {
                status = "リンクがありません。ポーちゃんのリンクをタップするか、" +
                    "下に貼り付けてください。NPJOBファイルも選べます。"
            }
            return
        }
        applyLink(raw)
    }

    private fun applyLink(raw: String) {
        try {
            request = PochanTestLink.parsePasted(raw)
            localPackage = null
            localName = null
            localSha256 = null
            started = false
            reportJson = null
            reportFile = null
            gcodeFile = null
            status = "内容を確認して「テスト実行」を押してください。印刷はしません。"
        } catch (e: Exception) {
            request = null
            status = "リンクが不正です: ${e.message}"
        }
    }

    @Composable
    private fun PochanTestScreen() {
        val sliceState by viewModel.state.collectAsState()
        val filePicker = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri -> if (uri != null) acceptLocalPackage(uri) }
        MaterialTheme {
            Surface(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("ポーちゃんプリン", style = MaterialTheme.typography.headlineMedium)
                    Text("スライス検証のみ。印刷・送信はしません。")
                    request?.let { req ->
                        Text("ジョブ: ${req.name}")
                        Text("取得元: ${req.sourceHost}")
                        Text("SHA-256: ${req.sha256Short}…")
                        Text("モード: ${req.mode}")
                    }
                    localName?.let { Text("ファイル: $it") }
                    Text(status)
                    OutlinedTextField(
                        value = pastedLink,
                        onValueChange = { pastedLink = it },
                        label = { Text("ポーちゃんのリンクを貼り付け") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 4
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedButton(onClick = {
                            val clip = (getSystemService(Context.CLIPBOARD_SERVICE)
                                as? ClipboardManager)?.primaryClip
                            val text = clip?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)?.coerceToText(this@PochanTestActivity)
                                ?.toString()
                            if (text.isNullOrBlank()) {
                                status = "クリップボードにリンクがありません。" +
                                    "チャットでリンクを長押しコピーしてから押してください。"
                            } else {
                                pastedLink = text
                                applyLink(text)
                            }
                        }) { Text("コピーしたリンクを使う") }
                        OutlinedButton(onClick = {
                            if (pastedLink.isBlank()) {
                                status = "リンクを貼り付けてから押してください。"
                            } else {
                                applyLink(pastedLink)
                            }
                        }) { Text("貼り付けたリンクを読み込む") }
                    }
                    OutlinedButton(onClick = {
                        filePicker.launch(arrayOf("*/*"))
                    }) { Text("NPJOBファイルを選ぶ") }
                    when (val s = sliceState) {
                        is SlicerViewModel.SlicerState.Slicing ->
                            Text("スライス中: ${s.progress}% ${s.stage}")
                        is SlicerViewModel.SlicerState.Loading ->
                            Text("読込中: ${s.message}")
                        is SlicerViewModel.SlicerState.SliceComplete ->
                            Text("スライス完了。レポートを作成しました。")
                        is SlicerViewModel.SlicerState.Error ->
                            Text("停止: ${s.message}")
                        else -> Unit
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Button(
                            onClick = { execute() },
                            enabled = (request != null || localPackage != null) && !started
                        ) { Text("テスト実行（印刷しない）") }
                        OutlinedButton(onClick = { finish() }) { Text("やめる") }
                    }
                    reportFile?.let { file ->
                        Button(onClick = { shareFile(file, "application/json") }) {
                            Text("レポートJSONを共有")
                        }
                    }
                    gcodeFile?.let { file ->
                        OutlinedButton(onClick = { shareFile(file, "application/octet-stream") }) {
                            Text("G-codeを共有")
                        }
                    }
                    reportJson?.let { Text(it) }
                }
            }
        }
    }

    private fun execute() {
        val local = localPackage
        val req = request ?: local?.let {
            // Local file: hash is computed from the file itself for the
            // report; there is no download URL to verify against.
            PochanTestLink.Request(
                url = "https://local-file.invalid/",
                sha256 = localSha256 ?: PochanTestLink.sha256Hex(it),
                name = localName ?: it.name
            )
        } ?: return
        if (started) return
        started = true
        status = if (local != null) "ファイルを読込中…" else "ダウンロード中…"
        lifecycleScope.launch {
            try {
                val job = withContext(Dispatchers.IO) {
                    val pkg = local ?: downloadVerified(req)
                    pkg.inputStream().use {
                        NightPrintJobPackage.unpack(it, File(cacheDir, "nightprint_jobs"))
                    }
                }
                status = "材料 ${job.preset.material} / ${job.preset.nozzleC}℃・" +
                    "ベッド${job.preset.bedC}℃ でスライスします…"
                ensureOfflineA1Mini()
                viewModel.openNightPrintJob(job, autoSlice = true) { error ->
                    if (error != null) {
                        status = "開始できません: $error"
                        started = false
                    }
                }
                observeResult(req, job)
            } catch (e: Exception) {
                status = "停止: ${e.message ?: e.javaClass.simpleName}"
                started = false
            }
        }
    }

    private fun observeResult(req: PochanTestLink.Request, job: NightPrintJobPackage.Job) {
        lifecycleScope.launch {
            viewModel.state.collect { state ->
                when (state) {
                    is SlicerViewModel.SlicerState.SliceComplete -> {
                        val gcode = File(state.result.gcodePath)
                        withContext(Dispatchers.IO) { writeReport(req, job, gcode) }
                        return@collect
                    }
                    is SlicerViewModel.SlicerState.Error -> {
                        status = "HOLD: ${state.message}"
                        return@collect
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun writeReport(
        req: PochanTestLink.Request,
        job: NightPrintJobPackage.Job,
        gcode: File
    ) {
        val audit = NightPrintGcodeAudit.inspect(
            gcode, job.preset.material, job.preset.nozzleC, job.preset.bedC
        )
        val contract = NightPrintRecipeContract.verify(gcode, job.preset)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val jobId = "$stamp-pochan-test"
        val result = PochanReport.build(
            jobId = jobId,
            appPackage = packageName,
            appVersion = try {
                packageManager.getPackageInfo(packageName, 0).versionName ?: "unknown"
            } catch (_: Exception) {
                "unknown"
            },
            inputName = req.name,
            inputSha256 = req.sha256,
            expected = job.preset,
            gcode = gcode,
            audit = audit,
            contract = contract
        )
        // filesDir is covered by the existing FileProvider paths for sharing.
        val dir = File(filesDir, "NIGHTPRINT_POCHAN").apply { mkdirs() }
        val report = File(dir, "${jobId}_report.json").apply { writeText(result.json) }
        val gcodeCopy = File(dir, "$jobId.gcode")
        gcode.copyTo(gcodeCopy, overwrite = true)
        saveToDownloads(report, "application/json")
        saveToDownloads(gcodeCopy, "application/octet-stream")
        reportJson = result.json
        reportFile = report
        gcodeFile = gcodeCopy
        status = "判定: ${result.verdict}" +
            if (result.holdReasons.isEmpty()) "" else "\n" + result.holdReasons.joinToString("\n")
    }

    /** Copy a CEO-picked NPJOB into cache with the same 50 MB cap. */
    private fun acceptLocalPackage(uri: Uri) {
        lifecycleScope.launch {
            try {
                val (file, name, sha) = withContext(Dispatchers.IO) {
                    var display = "job.npjob"
                    contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && c.moveToFirst()) {
                            c.getString(idx)?.let { display = it }
                        }
                    }
                    val target = File(cacheDir, "pochan_local_package.npjob")
                    val input = contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("ファイルを開けません")
                    input.use { ins ->
                        target.outputStream().use { out ->
                            val buffer = ByteArray(8192)
                            var total = 0L
                            while (true) {
                                val n = ins.read(buffer)
                                if (n < 0) break
                                total += n
                                require(total <= PochanTestLink.MAX_PACKAGE_BYTES) {
                                    "Package exceeds 50 MB limit"
                                }
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                    require(target.length() > 0) { "ファイルが空です" }
                    Triple(target, display, PochanTestLink.sha256Hex(target))
                }
                localPackage = file
                localName = name
                localSha256 = sha
                request = null
                started = false
                reportJson = null
                reportFile = null
                gcodeFile = null
                status = "ファイルを受け付けました。内容を確認して「テスト実行」を" +
                    "押してください。印刷はしません。"
            } catch (e: Exception) {
                status = "ファイルを受け付けられません: ${e.message}"
            }
        }
    }

    /** https-only download, manual redirects re-validated, size + hash checked. */
    private fun downloadVerified(req: PochanTestLink.Request): File {
        var url = req.url
        repeat(4) {
            PochanTestLink.requireHttpsUrl(url)
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            when (conn.responseCode) {
                in 300..399 -> {
                    val location = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("Redirect without Location")
                    url = URL(URL(url), location).toString()
                    conn.disconnect()
                }
                200 -> {
                    val target = File(cacheDir, "pochan_package.npjob")
                    conn.inputStream.use { input ->
                        target.outputStream().use { out ->
                            val buffer = ByteArray(8192)
                            var total = 0L
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                total += n
                                require(total <= PochanTestLink.MAX_PACKAGE_BYTES) {
                                    "Package exceeds 50 MB limit"
                                }
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                    conn.disconnect()
                    PochanTestLink.verifyPackage(target, req)
                    return target
                }
                else -> throw IllegalStateException("Download failed: HTTP ${conn.responseCode}")
            }
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun saveToDownloads(file: File, mimeType: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/NIGHTPRINT_POCHAN"
                )
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return
            contentResolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            }
        } catch (_: Exception) {
            // App-private copy remains available for sharing.
        }
    }

    private fun shareFile(file: File, mimeType: String) {
        val uri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "ポーちゃんへ送る"))
    }

    /**
     * Slice-only offline A1 mini target.
     *
     * openNightPrintJob requires an active Bambu LAN A1 mini entry. This
     * build never connects to a printer, so seed/select a virtual entry with
     * empty ip/accessCode/serial (no credentials are entered, stored, or
     * sent) purely so the slicing target resolves to A1 mini geometry.
     * An already-registered real A1 mini is preferred and left untouched.
     */
    private suspend fun ensureOfflineA1Mini() {
        val repo = (application as U1SlicerApplication).container.printersRepository
        val cfg = repo.config.first()
        val active = cfg?.active
        if (active?.kind == PrinterKind.BAMBU_LAN &&
            active.bambu?.model == BambuModel.A1_MINI
        ) {
            return
        }
        val existing = cfg?.printers?.firstOrNull {
            it.kind == PrinterKind.BAMBU_LAN && it.bambu?.model == BambuModel.A1_MINI
        }
        if (existing != null) {
            repo.setActive(existing.id)
            return
        }
        val virtual = Printer(
            id = VIRTUAL_A1_MINI_ID,
            nickname = "ポーちゃんプリン仮想A1 mini（スライス専用）",
            kind = PrinterKind.BAMBU_LAN,
            bambu = BambuConfig(
                ip = "",
                accessCode = "",
                serial = "",
                model = BambuModel.A1_MINI
            ),
            extruderPresets = emptyList()
        )
        if (cfg == null) {
            repo.replace(PrintersConfig(printers = listOf(virtual), activeId = virtual.id))
        } else {
            repo.add(virtual)
            repo.setActive(virtual.id)
        }
    }

    private companion object {
        const val VIRTUAL_A1_MINI_ID = "pochan-purin-virtual-a1-mini"
    }
}
