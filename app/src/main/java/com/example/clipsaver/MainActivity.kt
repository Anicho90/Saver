package com.example.clipsaver

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var urlInput: EditText
    private lateinit var audioOnly: CheckBox
    private lateinit var downloadBtn: Button
    private lateinit var updateBtn: Button
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var log: TextView

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    @Volatile private var engineReady = false
    @Volatile private var busy = false

    private val urlRegex = Regex("""https?://[^\s"'<>]+""")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        urlInput = findViewById(R.id.urlInput)
        audioOnly = findViewById(R.id.audioOnly)
        downloadBtn = findViewById(R.id.downloadBtn)
        updateBtn = findViewById(R.id.updateBtn)
        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        log = findViewById(R.id.log)

        findViewById<Button>(R.id.pasteBtn).setOnClickListener { pasteFromClipboard() }
        findViewById<Button>(R.id.clearBtn).setOnClickListener { urlInput.setText("") }
        downloadBtn.setOnClickListener { startDownloads() }
        updateBtn.setOnClickListener { updateEngine() }

        handleShareIntent(intent)
        requestStoragePermissionIfNeeded()
        initEngine()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    // ── 초기화 ──────────────────────────────────────────────

    private fun initEngine() {
        worker.execute {
            try {
                YoutubeDL.getInstance().init(applicationContext)
                FFmpeg.getInstance().init(applicationContext)
                engineReady = true
                ui.post {
                    status.text = "준비 완료. 링크를 넣고 다운로드를 누르세요."
                    refreshButtons()
                }
            } catch (e: Exception) {
                post("엔진 초기화 실패: ${e.message}")
                ui.post { status.text = "엔진을 시작하지 못했습니다. 앱을 다시 실행해 보세요." }
            }
        }
    }

    // ── 공유 / 붙여넣기 ─────────────────────────────────────

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        addUrls(text)
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrBlank()) {
            toast("클립보드가 비어 있습니다")
            return
        }
        addUrls(text)
    }

    private fun addUrls(text: String) {
        val found = urlRegex.findAll(text).map { it.value }.toList()
        if (found.isEmpty()) {
            toast("링크를 찾지 못했습니다")
            return
        }
        val existing = urlInput.text.toString().trim()
        val merged = (if (existing.isEmpty()) emptyList() else existing.lines()) + found
        urlInput.setText(merged.filter { it.isNotBlank() }.distinct().joinToString("\n"))
        urlInput.setSelection(urlInput.text.length)
    }

    // ── 다운로드 ────────────────────────────────────────────

    private fun startDownloads() {
        val urls = urlRegex.findAll(urlInput.text.toString()).map { it.value }.distinct().toList()
        if (urls.isEmpty()) {
            toast("다운로드할 링크를 넣어 주세요")
            return
        }
        val audio = audioOnly.isChecked
        busy = true
        refreshButtons()

        worker.execute {
            var ok = 0
            urls.forEachIndexed { i, url ->
                val label = "(${i + 1}/${urls.size})"
                ui.post {
                    progress.progress = 0
                    status.text = "$label 받는 중…"
                }
                post("▶ $label $url")
                try {
                    val files = download(url, audio, label)
                    ok++
                    files.forEach { post("  ✔ 저장됨: ${it.name}") }
                } catch (e: Exception) {
                    post("  ✖ 실패: ${shortError(e)}")
                }
            }
            val done = ok
            ui.post {
                busy = false
                refreshButtons()
                progress.progress = if (done > 0) 100 else 0
                status.text = "완료: ${urls.size}개 중 ${done}개 성공"
            }
        }
    }

    private fun download(url: String, audio: Boolean, label: String): List<File> {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "ClipSaver"
        )
        if (!dir.exists()) dir.mkdirs()
        val before = dir.listFiles()?.map { it.name }?.toSet() ?: emptySet()

        val request = YoutubeDLRequest(url)
        request.addOption("-o", "${dir.absolutePath}/%(extractor_key)s_%(id)s.%(ext)s")
        request.addOption("--no-playlist")
        request.addOption("--no-mtime")
        if (audio) {
            request.addOption("-x")
            request.addOption("--audio-format", "mp3")
        } else {
            // 가능하면 화질 좋은 영상+음성을 받아 mp4로 합칩니다
            request.addOption("-f", "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b")
            request.addOption("--merge-output-format", "mp4")
        }

        YoutubeDL.getInstance().execute(request, null) { pct, eta, _ ->
            ui.post {
                val p = pct.toInt().coerceIn(0, 100)
                progress.progress = p
                status.text = if (eta > 0) "$label ${p}% · 약 ${eta}초 남음" else "$label ${p}%"
            }
        }

        val newFiles = dir.listFiles()
            ?.filter { it.name !in before && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?: emptyList()
        if (newFiles.isNotEmpty()) {
            // 갤러리·파일 앱에 바로 보이도록 등록
            MediaScannerConnection.scanFile(
                applicationContext,
                newFiles.map { it.absolutePath }.toTypedArray(),
                null,
                null
            )
        }
        return newFiles
    }

    // ── 엔진 업데이트 ───────────────────────────────────────

    private fun updateEngine() {
        busy = true
        refreshButtons()
        status.text = "다운로드 엔진(yt-dlp)을 업데이트하는 중…"
        worker.execute {
            val msg = try {
                val result = YoutubeDL.getInstance()
                    .updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE)
                "엔진 업데이트 결과: $result"
            } catch (e: Exception) {
                "엔진 업데이트 실패: ${shortError(e)}"
            }
            post(msg)
            ui.post {
                busy = false
                refreshButtons()
                status.text = msg
            }
        }
    }

    // ── 도우미 ──────────────────────────────────────────────

    private fun refreshButtons() {
        downloadBtn.isEnabled = engineReady && !busy
        updateBtn.isEnabled = engineReady && !busy
        downloadBtn.text = when {
            !engineReady -> "준비 중…"
            busy -> "작업 중…"
            else -> "다운로드"
        }
    }

    private fun requestStoragePermissionIfNeeded() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
    }

    private fun shortError(e: Exception): String {
        val text = e.message ?: e.toString()
        val errLine = text.lines().lastOrNull { it.contains("ERROR") } ?: text.lines().firstOrNull() ?: text
        return when {
            errLine.contains("login", true) || errLine.contains("cookies", true) ->
                "로그인이 필요한 게시물입니다 (비공개 계정이거나 인스타그램이 차단). $errLine"
            errLine.contains("Unsupported URL", true) -> "지원하지 않는 링크입니다."
            else -> errLine.take(300)
        }
    }

    private fun post(line: String) {
        ui.post { log.append(line + "\n") }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
