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
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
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
                    if (files.isEmpty()) post("  · 새로 저장된 파일이 없습니다 (이미 받은 파일일 수 있음)")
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

        val ytPostId = youTubePostId(url)
        when {
            ytPostId != null -> downloadYouTubePostImages(ytPostId, audio, dir, label)
            url.contains("instagram.com") -> downloadInstagram(url, audio, dir, label)
            else -> runYtDlp(url, audio, dir, label, ignoreNoFormats = false)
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

    /** 인스타그램: 먼저 게시물을 분석해 영상은 yt-dlp로, 사진은 직접 내려받습니다. */
    private fun downloadInstagram(url: String, audio: Boolean, dir: File, label: String) {
        ui.post { status.text = "$label 게시물 분석 중…" }
        val probe = YoutubeDLRequest(url)
        probe.addOption("-J")
        probe.addOption("--ignore-no-formats-error")
        probe.addOption("--no-playlist")
        val info = JSONObject(YoutubeDL.getInstance().execute(probe, null, null).out)

        val postId = safeName(info.optString("id", "post"))
        val entries = info.optJSONArray("entries")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        } ?: listOf(info)

        var hasVideo = false
        val images = mutableListOf<Pair<String, String>>() // 주소, 파일 이름
        entries.forEachIndexed { i, entry ->
            if (hasFormats(entry)) {
                hasVideo = true
            } else {
                val img = bestThumbnail(entry)
                if (img != null) {
                    val suffix = if (entries.size > 1) "_${i + 1}" else ""
                    images += img to "Instagram_${postId}$suffix"
                }
            }
        }
        post("  · 영상 ${if (hasVideo) "있음" else "없음"}, 사진 ${images.size}장")

        if (hasVideo) runYtDlp(url, audio, dir, label, ignoreNoFormats = true)
        if (images.isNotEmpty()) {
            if (audio) post("  · '소리만 받기'가 켜져 있어 사진은 건너뜁니다")
            else saveImages(images, dir, label)
        }
    }

    /** 유튜브 커뮤니티(게시물) 이미지: 페이지의 ytInitialData에서 이미지 주소를 찾습니다. */
    private fun downloadYouTubePostImages(postId: String, audio: Boolean, dir: File, label: String) {
        if (audio) {
            post("  · 이미지 게시물이라 '소리만 받기'를 끄고 다시 시도하세요")
            return
        }
        ui.post { status.text = "$label 게시물 분석 중…" }
        val html = httpGetText("https://www.youtube.com/post/$postId")
        val marker = "ytInitialData = "
        val start = html.indexOf(marker)
        if (start < 0) throw IOException("유튜브 게시물 정보를 찾지 못했습니다")
        val data = JSONTokener(html.substring(start + marker.length)).nextValue()
        val attachment = findKey(data, "backstageAttachment")
            ?: throw IOException("이 게시물에는 이미지가 없습니다")

        val renderers = mutableListOf<JSONObject>()
        collectKey(attachment, "backstageImageRenderer", renderers)
        val urls = renderers.mapNotNull { r ->
            r.optJSONObject("image")?.optJSONArray("thumbnails")?.let { bestOf(it) }
        }.distinct()
        if (urls.isEmpty()) throw IOException("이 게시물에는 이미지가 없습니다")
        post("  · 사진 ${urls.size}장")

        val safeId = safeName(postId)
        saveImages(
            urls.mapIndexed { i, u ->
                u to "YouTubePost_${safeId}" + (if (urls.size > 1) "_${i + 1}" else "")
            },
            dir,
            label
        )
    }

    private fun saveImages(images: List<Pair<String, String>>, dir: File, label: String) {
        images.forEachIndexed { i, (imageUrl, baseName) ->
            ui.post {
                progress.progress = (i * 100) / images.size
                status.text = "$label 사진 ${i + 1}/${images.size} 받는 중…"
            }
            try {
                val big = fullSizeGoogleImage(imageUrl)
                try {
                    httpDownload(big, dir, baseName)
                } catch (e: Exception) {
                    if (big == imageUrl) throw e
                    httpDownload(imageUrl, dir, baseName) // 원본 크기가 안 되면 기본 크기로
                }
            } catch (e: Exception) {
                post("  ✖ 사진 ${i + 1} 실패: ${e.message}")
            }
        }
    }

    private fun runYtDlp(url: String, audio: Boolean, dir: File, label: String, ignoreNoFormats: Boolean) {
        val request = YoutubeDLRequest(url)
        if (ignoreNoFormats) request.addOption("--ignore-no-formats-error")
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
    }

    // ── 이미지 도우미 ───────────────────────────────────────

    private fun youTubePostId(url: String): String? {
        if (!url.contains("youtube.com")) return null
        Regex("""youtube\.com/post/([A-Za-z0-9_-]+)""").find(url)?.let { return it.groupValues[1] }
        return Regex("""[?&]lb=([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)
    }

    private fun hasFormats(entry: JSONObject): Boolean {
        val formats = entry.optJSONArray("formats")
        return (formats != null && formats.length() > 0) || entry.optString("url").isNotEmpty()
    }

    private fun bestThumbnail(entry: JSONObject): String? {
        entry.optJSONArray("thumbnails")?.let { bestOf(it) }?.let { return it }
        return entry.optString("thumbnail").takeIf { it.startsWith("http") }
    }

    /** 썸네일 목록에서 가장 큰 이미지 주소 (크기 정보가 없으면 마지막 것) */
    private fun bestOf(arr: JSONArray): String? {
        var best: String? = null
        var bestArea = -1L
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            val u = t.optString("url")
            if (!u.startsWith("http")) continue
            val area = t.optLong("width", 0) * t.optLong("height", 0)
            if (area >= bestArea) {
                bestArea = area
                best = u
            }
        }
        return best
    }

    /** 유튜브 이미지 주소의 크기 지정(=s640 등)을 원본 크기로 바꿉니다 */
    private fun fullSizeGoogleImage(u: String): String {
        val isGoogle = u.contains("ggpht.com") || u.contains("googleusercontent.com")
        return if (isGoogle && u.contains("=")) u.substringBeforeLast("=") + "=s0" else u
    }

    private fun findKey(node: Any?, key: String): Any? {
        when (node) {
            is JSONObject -> {
                if (node.has(key)) return node.get(key)
                val keys = node.keys()
                while (keys.hasNext()) {
                    val found = findKey(node.opt(keys.next()), key)
                    if (found != null) return found
                }
            }
            is JSONArray -> for (i in 0 until node.length()) {
                val found = findKey(node.opt(i), key)
                if (found != null) return found
            }
        }
        return null
    }

    private fun collectKey(node: Any?, key: String, out: MutableList<JSONObject>) {
        when (node) {
            is JSONObject -> {
                (node.opt(key) as? JSONObject)?.let { out += it }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k != key) collectKey(node.opt(k), key, out)
                }
            }
            is JSONArray -> for (i in 0 until node.length()) collectKey(node.opt(i), key, out)
        }
    }

    private fun openConnection(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept-Language", "ko-KR,ko;q=0.9,en;q=0.8")
        conn.setRequestProperty("Cookie", "SOCS=CAI")
        return conn
    }

    private fun httpGetText(url: String): String {
        val conn = openConnection(url)
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun httpDownload(url: String, dir: File, baseName: String): File {
        val conn = openConnection(url)
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            val type = conn.contentType ?: ""
            val ext = when {
                type.contains("png") -> "png"
                type.contains("webp") -> "webp"
                type.contains("gif") -> "gif"
                type.contains("heic") -> "heic"
                else -> "jpg"
            }
            val file = File(dir, "$baseName.$ext")
            conn.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
            return file
        } finally {
            conn.disconnect()
        }
    }

    private fun safeName(s: String) = s.replace(Regex("[^A-Za-z0-9_-]"), "_").take(60)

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

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
