package com.ali.downloader

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button as AndroidButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog as ComposeDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private val AmoledBg = Color(0xFF000000)
private val GlassFill = Color(0x16FFFFFF)
private val GlassFillStrong = Color(0x24FFFFFF)
private val GlassBorder = Color(0x2EFFFFFF)
private val AccentCyan = Color(0xFF38BDF8)
private val AccentOk = Color(0xFF22C55E)
private val AccentWarn = Color(0xFFF59E0B)
private val AccentErr = Color(0xFFEF4444)
private val AccentPurple = Color(0xFFA855F7)
private val TextPrimary = Color(0xFFF8FAFC)
private val TextMuted = Color(0xFF94A3B8)

class MainActivity : ComponentActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inspectSeq = AtomicInteger(0)

    @Volatile
    private var activeInspectProcId: String? = null

    private val engineReady = mutableStateOf(false)
    private val engineVersion = mutableStateOf("در حال راه‌اندازی...")
    private val engineError = mutableStateOf("")

    private val sharedUrlState = mutableStateOf("")
    private val detectedClipUrl = mutableStateOf("")
    private var lastCheckedClip = ""

    private val isInspecting = mutableStateOf(false)
    private val inspectProgressText = mutableStateOf("")
    private val inspectResult = mutableStateOf<JSONObject?>(null)

    private val isSearching = mutableStateOf(false)
    private val searchResults = mutableStateOf<List<JSONObject>>(emptyList())
    private val searchError = mutableStateOf("")

    private val jobsList = mutableStateOf<List<JSONObject>>(emptyList())
    private val maxConcurrent = mutableStateOf(2)
    private val logsList = mutableStateOf<List<JSONObject>>(emptyList())

    private val netConfig = mutableStateOf(NetworkConfig())
    private val scheduleConfig = mutableStateOf(ScheduleConfig())
    private val speedProfileConfig = mutableStateOf(SpeedProfileConfig())
    private val duplicatePolicy = mutableStateOf(DuplicatePolicy.AUTO_RENAME)
    private val pinEnabledState = mutableStateOf(false)
    private val appLangCode = mutableStateOf("fa")
    private val hashResultsMap = mutableStateMapOf<String, String>()

    private val cookieCount = mutableStateOf(0)
    private val isUpdating = mutableStateOf(false)
    private val updateMessage = mutableStateOf("")
    private val updateOk = mutableStateOf(true)
    private val isTestingNet = mutableStateOf(false)
    private val netResults = mutableStateOf<List<JSONObject>>(emptyList())

    private val isCheckingAppUpdate = mutableStateOf(false)
    private val appUpdateStatus = mutableStateOf("")
    private val appUpdateUrl = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestRuntimePermissions()

        LocalEngine.loadState(applicationContext)
        netConfig.value = AppConfigStore.load(applicationContext)
        scheduleConfig.value = ScheduleStore.load(applicationContext)
        speedProfileConfig.value = SpeedProfileStore.load(applicationContext)
        duplicatePolicy.value = DuplicatePolicyStore.load(applicationContext)
        pinEnabledState.value = PinLockStore.isEnabled(applicationContext)
        appLangCode.value = AppLang.load(applicationContext)
        cookieCount.value = getCookieCount()
        maxConcurrent.value = LocalEngine.maxConcurrent

        LocalEngine.uiListener = { event, json ->
            runOnUiThread {
                handleEngineEvent(event, json)
            }
        }

        handleIncomingIntent(intent)
        LocalEngine.emitJobs()
        LocalEngine.emitLogs()
        initLocalEngines()

        setContent {
            val uiStrings = AppLang.strings(appLangCode.value)
            val dir = if (uiStrings.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(LocalLayoutDirection provides dir) {
                MaterialTheme(
                    colorScheme = darkColorScheme(
                        primary = AccentCyan,
                        background = AmoledBg,
                        surface = Color(0xFF0A0A0A),
                        onBackground = TextPrimary,
                        onSurface = TextPrimary
                    )
                ) {
                    AliDownloaderApp()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val clip = getClipboardText()
        if (clip.isNotBlank() && clip != lastCheckedClip) {
            val isLink = clip.startsWith("http://", true) ||
                clip.startsWith("https://", true) ||
                clip.startsWith("magnet:?", true)
            if (isLink) {
                lastCheckedClip = clip
                detectedClipUrl.value = clip
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> if (intent.type == "text/plain") {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                val found = Regex("""(https?://\S+|magnet:\?\S+)""").find(text)?.value ?: text.trim()
                sharedUrlState.value = found
            }
            Intent.ACTION_VIEW -> {
                val data = intent.data ?: return
                val extracted = when (data.scheme?.lowercase(Locale.US)) {
                    "alidl" -> data.getQueryParameter("url") ?: data.toString().removePrefix("alidl://")
                    "magnet" -> data.toString()
                    else -> data.toString()
                }.trim()
                if (extracted.isNotBlank()) {
                    sharedUrlState.value = extracted
                }
            }
        }
    }

    private fun requestRuntimePermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        if (perms.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1001)
        }
    }

    private fun initLocalEngines() {
        scope.launch {
            try {
                LocalEngine.initEngines(applicationContext)
                runOnUiThread {
                    engineReady.value = true
                    engineVersion.value = "v4.0 • yt-dlp ${LocalEngine.ytdlpVersion} • FFmpeg • aria2c"
                    engineError.value = ""
                }
            } catch (e: Exception) {
                runOnUiThread {
                    engineReady.value = false
                    engineError.value = formatThrowable(e)
                    engineVersion.value = "خطا در آماده‌سازی موتور"
                }
            }
        }
    }

    private fun handleEngineEvent(event: String, json: String) {
        try {
            val obj = JSONObject(json)
            when (event) {
                "jobs" -> {
                    val arr = obj.optJSONArray("jobs") ?: JSONArray()
                    val list = ArrayList<JSONObject>(arr.length())
                    for (i in 0 until arr.length()) {
                        val j = arr.optJSONObject(i) ?: continue
                        list.add(j)
                        if (j.optString("status") == "downloading") {
                            val jobId = j.optString("job_id")
                            val speedBps = j.optLong("speed_bps", -1L).let {
                                if (it >= 0L) it else parseHumanBytes(j.optString("speed_text"))
                            }
                            val dlBytes = j.optLong("downloaded_bytes", -1L).let {
                                if (it >= 0L) it else parseHumanBytes(j.optString("downloaded_text"))
                            }
                            val totalBytes = j.optLong("total_bytes", -1L).let {
                                if (it >= 0L) it else parseHumanBytes(j.optString("total_text"))
                            }
                            DownloadTelemetryStore.record(
                                jobId = jobId,
                                speedBps = speedBps,
                                downloadedBytes = dlBytes,
                                totalBytes = totalBytes,
                                percent = j.optDouble("percent", 0.0).toFloat()
                            )
                        }
                    }
                    jobsList.value = list
                    maxConcurrent.value = obj.optInt("max_concurrent", LocalEngine.maxConcurrent)
                }
                "logs" -> {
                    val arr = obj.optJSONArray("logs") ?: JSONArray()
                    val list = ArrayList<JSONObject>(arr.length())
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { list.add(it) }
                    }
                    logsList.value = list
                }
                "download_saved" -> {
                    val savedName = obj.optString("name")
                    val savedCat = obj.optString("category", "other")
                    val savedSize = obj.optLong("size_bytes", 0L)
                    val savedJobId = obj.optString("job_id", "")
                    val peak = if (savedJobId.isNotBlank()) {
                        DownloadTelemetryStore.snapshot(savedJobId, savedSize, savedSize).peakSpeedBps
                    } else 0L
                    AnalyticsStore.recordCompleted(applicationContext, savedCat, savedSize, peak)
                    showToast("ذخیره شد: $savedName")
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun parseHumanBytes(raw: String): Long {
        val clean = raw.replace("/s", "", ignoreCase = true).trim()
        val m = Regex("""(\d+(?:\.\d+)?)\s*(B|KB|KiB|MB|MiB|GB|GiB)""", RegexOption.IGNORE_CASE).find(clean)
            ?: return 0L
        val num = m.groupValues[1].toDoubleOrNull() ?: return 0L
        return when (m.groupValues[2].uppercase(Locale.US)) {
            "GB", "GIB" -> (num * 1024.0 * 1024.0 * 1024.0).toLong()
            "MB", "MIB" -> (num * 1024.0 * 1024.0).toLong()
            "KB", "KIB" -> (num * 1024.0).toLong()
            else -> num.toLong()
        }
    }

    private fun showToast(msg: String) {
        runOnUiThread {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun getClipboardText(): String {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim() ?: ""
    }

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("ali_dl", text))
        showToast("کپی شد")
    }

    private fun formatThrowable(e: Throwable): String {
        val msg = e.message?.trim().orEmpty()
        val causeMsg = e.cause?.message?.trim().orEmpty()
        return buildString {
            append(if (msg.isNotBlank()) msg else e.javaClass.simpleName)
            if (causeMsg.isNotBlank() && !msg.contains(causeMsg)) {
                append(" | ").append(causeMsg)
            }
        }.take(320)
    }

    override fun onDestroy() {
        super.onDestroy()
        LocalEngine.uiListener = null
        activeInspectProcId?.let {
            try { YoutubeDL.getInstance().destroyProcessById(it) } catch (_: Exception) {}
        }
        scope.cancel()
    }

    private fun cancelInspect() {
        inspectSeq.incrementAndGet()
        val proc = activeInspectProcId
        activeInspectProcId = null
        if (proc != null) {
            scope.launch {
                try { YoutubeDL.getInstance().destroyProcessById(proc) } catch (_: Exception) {}
            }
        }
        isInspecting.value = false
        inspectProgressText.value = ""
    }

    private fun inspectUrl(rawUrl: String) {
        val url = rawUrl.trim()
        if (url.isBlank()) {
            showToast("ابتدا لینک را وارد کن")
            return
        }
        if (LocalEngine.isMagnetOrTorrent(url)) {
            startDownload(
                JSONObject()
                    .put("url", url)
                    .put("mode", "torrent")
                    .put("use_aria2", true)
            )
            return
        }

        val mySeq = inspectSeq.incrementAndGet()
        activeInspectProcId?.let {
            try { YoutubeDL.getInstance().destroyProcessById(it) } catch (_: Exception) {}
        }
        isInspecting.value = true
        inspectResult.value = null
        inspectProgressText.value = "در حال شروع بررسی..."

        scope.launch {
            val isYt = LocalEngine.isYoutubeUrl(url)
            val cfg = AppConfigStore.load(applicationContext)
            try {
                if (!isYt) {
                    val pathLow = (Uri.parse(url).path ?: "").lowercase(Locale.US)
                    val directExts = listOf(".zip", ".rar", ".7z", ".apk", ".pdf", ".exe", ".iso", ".tar", ".gz", ".bin", ".dmg", ".msi", ".mkv", ".avi", ".docx", ".xlsx")
                    if (directExts.any { pathLow.endsWith(it) }) {
                        runOnUiThread { inspectProgressText.value = "در حال بررسی فایل مستقیم..." }
                        val direct = probeDirectUrl(url)
                        if (inspectSeq.get() != mySeq) return@launch
                        if (direct != null) {
                            runOnUiThread {
                                isInspecting.value = false
                                inspectResult.value = direct
                            }
                            return@launch
                        }
                    }
                }

                runOnUiThread { inspectProgressText.value = "در حال آماده‌سازی موتور yt-dlp..." }
                LocalEngine.initEngines(applicationContext)
                if (inspectSeq.get() != mySeq) return@launch

                val isPlaylistLink = url.contains("/playlist?") ||
                    (url.contains("list=") && !url.contains("v=") && !url.contains("youtu.be/")) ||
                    url.contains("/sets/")

                val hasCk = LocalEngine.getCookieFile(applicationContext).let { it.exists() && it.length() > 10 }
                val strategies = if (isYt) {
                    buildList {
                        add("android_vr")
                        add("tv")
                        add("tv_embedded")
                        add("ios")
                        if (hasCk) add("cookies")
                    }
                } else {
                    buildList {
                        if (hasCk) add("cookies")
                        add("default")
                    }
                }

                var rawJson: JSONObject? = null
                var usedClient = "default"
                val attemptErrors = mutableListOf<String>()

                for ((idx, st) in strategies.withIndex()) {
                    if (inspectSeq.get() != mySeq) return@launch
                    runOnUiThread {
                        inspectProgressText.value = "تلاش ${idx + 1} از ${strategies.size} ($st)..."
                    }
                    val procId = "inspect_${mySeq}_$idx"
                    activeInspectProcId = procId
                    val done = AtomicBoolean(false)
                    val timedOut = AtomicBoolean(false)
                    val watchdog = scope.launch {
                        delay(25_000L)
                        if (!done.get()) {
                            timedOut.set(true)
                            try { YoutubeDL.getInstance().destroyProcessById(procId) } catch (_: Exception) {}
                        }
                    }

                    try {
                        val req = YoutubeDLRequest(url)
                        req.addOption("-J")
                        req.addOption("--skip-download")
                        req.addOption("--no-warnings")
                        req.addOption("--force-ipv4")
                        if (!isYt || st == "default" || st == "cookies") {
                            req.addOption("--user-agent", cfg.userAgent)
                        }
                        if (cfg.proxyUrl().isNotBlank()) req.addOption("--proxy", cfg.proxyUrl())
                        if (!cfg.verifySsl) req.addOption("--no-check-certificates")
                        req.addOption("--socket-timeout", "12")
                        req.addOption("--retries", "1")
                        req.addOption("--extractor-retries", "1")
                        if (isPlaylistLink) {
                            req.addOption("--flat-playlist")
                            req.addOption("--yes-playlist")
                        } else {
                            req.addOption("--no-playlist")
                        }
                        when (st) {
                            "android_vr" -> req.addOption("--extractor-args", "youtube:player_client=android_vr")
                            "tv" -> req.addOption("--extractor-args", "youtube:player_client=tv")
                            "tv_embedded" -> req.addOption("--extractor-args", "youtube:player_client=tv_embedded")
                            "ios" -> req.addOption("--extractor-args", "youtube:player_client=ios")
                            "cookies" -> {
                                req.addOption("--cookies", LocalEngine.getCookieFile(applicationContext).absolutePath)
                                req.addOption("--extractor-args", "youtube:player_client=tv,web")
                            }
                        }

                        val resp = YoutubeDL.getInstance().execute(req, procId) { _, _, _ -> }
                        if (inspectSeq.get() != mySeq) return@launch
                        val outText = (resp.out ?: "").trim()
                        if (outText.isBlank() || !outText.startsWith("{")) {
                            throw Exception((resp.err ?: "خروجی خالی از yt-dlp").trim().take(260))
                        }
                        rawJson = JSONObject(outText)
                        usedClient = st
                        break
                    } catch (e: Exception) {
                        if (inspectSeq.get() != mySeq) return@launch
                        val reason = if (timedOut.get()) "تایم‌اوت (بیش از ۲۵ ثانیه)" else formatThrowable(e)
                        attemptErrors.add("[$st] $reason")
                    } finally {
                        done.set(true)
                        watchdog.cancel()
                        if (activeInspectProcId == procId) activeInspectProcId = null
                    }
                }

                if (rawJson == null) {
                    if (!isYt) {
                        val direct = probeDirectUrl(url)
                        if (inspectSeq.get() != mySeq) return@launch
                        if (direct != null) {
                            runOnUiThread {
                                isInspecting.value = false
                                inspectResult.value = direct
                            }
                            return@launch
                        }
                    }
                    val combinedErr = attemptErrors.joinToString("\n")
                    val low = combinedErr.lowercase(Locale.US)
                    val needsAuth = low.contains("sign in") || low.contains("bot") || low.contains("login") || low.contains("cookie")
                    val errObj = JSONObject()
                        .put("ok", false)
                        .put("needs_auth", needsAuth)
                        .put("error", if (needsAuth) "نیاز به بروزرسانی yt-dlp یا تغییر سرور فیلترشکن / ورود کوکی" else (attemptErrors.lastOrNull() ?: "خطا در بررسی لینک"))
                        .put("details", combinedErr.take(900))
                    LocalEngine.addLog(applicationContext, "error", "INSPECT", errObj.optString("error"))
                    runOnUiThread {
                        isInspecting.value = false
                        inspectResult.value = errObj
                    }
                    return@launch
                }

                val parsed = parseInspectJson(rawJson, url, usedClient)
                runOnUiThread {
                    isInspecting.value = false
                    inspectResult.value = parsed
                }
            } catch (e: Exception) {
                if (inspectSeq.get() != mySeq) return@launch
                val errObj = JSONObject().put("ok", false).put("error", formatThrowable(e))
                runOnUiThread {
                    isInspecting.value = false
                    inspectResult.value = errObj
                }
            }
        }
    }

    private fun parseInspectJson(initialRaw: JSONObject, url: String, usedClient: String): JSONObject {
        val topEntries = initialRaw.optJSONArray("entries")
        if (initialRaw.optString("_type") == "playlist" || (topEntries != null && topEntries.length() > 1)) {
            val list = JSONArray()
            val total = minOf(topEntries?.length() ?: 0, 50)
            for (i in 0 until total) {
                val ent = topEntries?.optJSONObject(i) ?: continue
                var entUrl = ent.optString("webpage_url", ent.optString("url", ""))
                val entId = ent.optString("id", "")
                if (!entUrl.startsWith("http") && entId.isNotBlank()) {
                    entUrl = "https://www.youtube.com/watch?v=$entId"
                }
                list.put(
                    JSONObject()
                        .put("index", i + 1)
                        .put("title", ent.optString("title", "آیتم ${i + 1}"))
                        .put("url", entUrl.ifBlank { url })
                        .put("duration_text", formatDuration(ent.optLong("duration", 0L)))
                )
            }
            return JSONObject()
                .put("ok", true)
                .put("is_direct", false)
                .put("is_playlist", true)
                .put("title", initialRaw.optString("title", "پلی‌لیست"))
                .put("count", list.length())
                .put("entries", list)
        }

        val raw = if (topEntries != null && topEntries.length() == 1) topEntries.optJSONObject(0) ?: initialRaw else initialRaw
        val formats = raw.optJSONArray("formats") ?: JSONArray()
        val duration = raw.optDouble("duration", 0.0)
        var bestAudioSize = 0L
        for (i in 0 until formats.length()) {
            val f = formats.getJSONObject(i)
            val ac = f.optString("acodec", "")
            val vc = f.optString("vcodec", "")
            if (ac.isNotBlank() && ac != "none" && vc == "none") {
                val sz = f.optLong("filesize", f.optLong("filesize_approx", 0L))
                if (sz > bestAudioSize) bestAudioSize = sz
            }
        }

        val byHeight = linkedMapOf<Int, JSONObject>()
        for (i in 0 until formats.length()) {
            val f = formats.getJSONObject(i)
            val vcodec = f.optString("vcodec", "")
            val acodec = f.optString("acodec", "")
            val ext = f.optString("ext", "mp4").lowercase(Locale.US)
            if (vcodec == "none" || ext in listOf("mhtml", "jpg", "jpeg", "png", "webp", "vtt", "srt")) continue
            val h = f.optInt("height", 0)
            if (h < 144) continue
            val hasAudio = acodec != "none"
            var sz = f.optLong("filesize", f.optLong("filesize_approx", 0L))
            if (sz == 0L && f.optDouble("tbr", 0.0) > 0 && duration > 0) {
                sz = ((f.optDouble("tbr") * 1000.0 / 8.0) * duration).toLong()
            }
            val totalEst = sz + if (hasAudio) 0L else bestAudioSize
            val fps = f.optDouble("fps", 30.0)
            val score = (if (ext == "mp4") 200 else 100) + (if (hasAudio) 50 else 0) + (if (vcodec.contains("avc")) 10 else 0)
            val prev = byHeight[h]
            if (prev == null || score > prev.optInt("_score", 0)) {
                byHeight[h] = JSONObject()
                    .put("_score", score)
                    .put("format_id", f.optString("format_id", "best"))
                    .put("height", h)
                    .put("label", "${h}p" + if (fps >= 50) " (60fps)" else "")
                    .put("size_text", if (totalEst > 0) formatBytes(totalEst) else "تخمینی")
                    .put("quality", h.toString())
            }
        }

        val qArr = JSONArray()
        byHeight.values.sortedByDescending { it.optInt("height") }.forEach { qArr.put(it) }
        if (qArr.length() == 0) {
            qArr.put(JSONObject().put("format_id", "best").put("label", "بهترین کیفیت").put("size_text", "خودکار").put("quality", "best"))
        }

        return JSONObject()
            .put("ok", true)
            .put("is_direct", false)
            .put("is_playlist", false)
            .put("url", raw.optString("webpage_url", url))
            .put("title", raw.optString("title", "ویدیو"))
            .put("uploader", raw.optString("uploader", raw.optString("channel", "")))
            .put("duration_text", formatDuration(duration.toLong()))
            .put("yt_client", usedClient)
            .put("qualities", qArr)
    }

    private fun probeDirectUrl(urlStr: String): JSONObject? {
        return try {
            val cfg = AppConfigStore.load(applicationContext)
            var conn = (URL(urlStr).openConnection(cfg.toJavaProxy()) as HttpURLConnection).apply {
                requestMethod = "HEAD"
                instanceFollowRedirects = true
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("User-Agent", cfg.userAgent)
            }
            var code = conn.responseCode
            if (code >= 400) {
                conn.disconnect()
                conn = (URL(urlStr).openConnection(cfg.toJavaProxy()) as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("User-Agent", cfg.userAgent)
                    setRequestProperty("Range", "bytes=0-0")
                }
                code = conn.responseCode
            }
            if (code >= 400) {
                conn.disconnect()
                return null
            }
            val ctype = (conn.contentType ?: "").lowercase(Locale.US)
            if (ctype.contains("text/html")) {
                conn.disconnect()
                return null
            }
            var size = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) conn.contentLengthLong else conn.contentLength.toLong()
            val cr = conn.getHeaderField("Content-Range") ?: ""
            Regex("""/(\d+)""").find(cr)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { if (it > 0) size = it }
            val cd = conn.getHeaderField("Content-Disposition") ?: ""
            val utf8 = Regex("""filename\*=UTF-8''([^;]+)""", RegexOption.IGNORE_CASE).find(cd)?.groupValues?.getOrNull(1)
            val plain = Regex("""filename="?([^";]+)"?""", RegexOption.IGNORE_CASE).find(cd)?.groupValues?.getOrNull(1)
            val fname = when {
                !utf8.isNullOrBlank() -> try { URLDecoder.decode(utf8, "UTF-8") } catch (_: Exception) { utf8 }
                !plain.isNullOrBlank() -> plain.trim()
                else -> Uri.parse(conn.url.toString()).lastPathSegment?.substringBefore("?") ?: "direct_file.bin"
            }
            conn.disconnect()
            JSONObject()
                .put("ok", true)
                .put("is_direct", true)
                .put("is_playlist", false)
                .put("url", urlStr)
                .put("title", fname)
                .put("size_text", if (size > 0) formatBytes(size) else "نامشخص")
        } catch (_: Exception) {
            null
        }
    }

    private fun searchYoutube(query: String) {
        if (query.isBlank()) {
            showToast("متن جستجو را بنویس")
            return
        }
        isSearching.value = true
        searchError.value = ""
        searchResults.value = emptyList()
        scope.launch {
            val procId = "search_${System.currentTimeMillis()}"
            val done = AtomicBoolean(false)
            val watchdog = scope.launch {
                delay(25_000L)
                if (!done.get()) {
                    try { YoutubeDL.getInstance().destroyProcessById(procId) } catch (_: Exception) {}
                }
            }
            try {
                LocalEngine.initEngines(applicationContext)
                val cfg = AppConfigStore.load(applicationContext)
                val req = YoutubeDLRequest("ytsearch12:${query.trim()}")
                req.addOption("-J")
                req.addOption("--flat-playlist")
                req.addOption("--no-warnings")
                req.addOption("--force-ipv4")
                if (cfg.proxyUrl().isNotBlank()) req.addOption("--proxy", cfg.proxyUrl())
                if (!cfg.verifySsl) req.addOption("--no-check-certificates")
                req.addOption("--socket-timeout", "12")
                val resp = YoutubeDL.getInstance().execute(req, procId) { _, _, _ -> }
                val entries = JSONObject(resp.out).optJSONArray("entries") ?: JSONArray()
                val out = mutableListOf<JSONObject>()
                for (i in 0 until entries.length()) {
                    val ent = entries.optJSONObject(i) ?: continue
                    val id = ent.optString("id", "")
                    if (id.isBlank()) continue
                    out.add(
                        JSONObject()
                            .put("title", ent.optString("title", "بدون عنوان"))
                            .put("channel", ent.optString("channel", ent.optString("uploader", "")))
                            .put("duration_text", formatDuration(ent.optLong("duration", 0L)))
                            .put("url", "https://www.youtube.com/watch?v=$id")
                    )
                }
                runOnUiThread {
                    isSearching.value = false
                    searchResults.value = out
                }
            } catch (e: Exception) {
                runOnUiThread {
                    isSearching.value = false
                    searchError.value = formatThrowable(e)
                }
            } finally {
                done.set(true)
                watchdog.cancel()
            }
        }
    }

    private fun testNetwork() {
        isTestingNet.value = true
        netResults.value = emptyList()
        scope.launch {
            val res = listOf(
                testSingleEndpoint("YouTube", "https://www.youtube.com"),
                testSingleEndpoint("GitHub", "https://github.com"),
                testSingleEndpoint("GitHub Releases API", "https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest")
            )
            runOnUiThread {
                isTestingNet.value = false
                netResults.value = res
            }
        }
    }

    private fun testSingleEndpoint(label: String, targetUrl: String): JSONObject {
        val start = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        return try {
            val cfg = AppConfigStore.load(applicationContext)
            conn = (URL(targetUrl).openConnection(cfg.toJavaProxy()) as HttpURLConnection).apply {
                requestMethod = "HEAD"
                instanceFollowRedirects = true
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("User-Agent", cfg.userAgent)
            }
            val code = conn.responseCode
            val ms = System.currentTimeMillis() - start
            JSONObject().put("name", label).put("ok", code in 200..399).put("code", code).put("ms", ms)
        } catch (e: Exception) {
            JSONObject().put("name", label).put("ok", false).put("err", formatThrowable(e).take(100))
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun updateYtDlp() {
        isUpdating.value = true
        updateMessage.value = "در حال ارتباط با گیت‌هاب..."
        scope.launch {
            try {
                LocalEngine.initEngines(applicationContext)
                val status = YoutubeDL.getInstance().updateYoutubeDL(applicationContext)
                LocalEngine.ytdlpVersion = YoutubeDL.getInstance().version(applicationContext) ?: "ready"
                runOnUiThread {
                    isUpdating.value = false
                    updateOk.value = true
                    engineVersion.value = "v4.0 • yt-dlp ${LocalEngine.ytdlpVersion} • FFmpeg • aria2c"
                    updateMessage.value = "موفق: ${status?.name ?: "DONE"} (${LocalEngine.ytdlpVersion})"
                }
            } catch (e: Exception) {
                runOnUiThread {
                    isUpdating.value = false
                    updateOk.value = false
                    updateMessage.value = formatThrowable(e)
                }
            }
        }
    }

    private fun calculateFileHash(jobId: String, uriStr: String, algo: String) {
        hashResultsMap[jobId] = "در حال محاسبه $algo..."
        scope.launch {
            try {
                val hash = AppConfigStore.computeUriHash(applicationContext, uriStr, algo)
                LocalEngine.addLog(applicationContext, "info", "HASH", "$algo ($jobId): $hash")
                runOnUiThread {
                    hashResultsMap[jobId] = "$algo:\n$hash"
                }
            } catch (e: Exception) {
                runOnUiThread {
                    hashResultsMap[jobId] = "خطا در محاسبه $algo: ${formatThrowable(e)}"
                }
            }
        }
    }

    private fun startDownload(payload: JSONObject) {
        // نگهبان هوشمند Wi-Fi و باتری (v4.0)
        val (canGo, guardReason) = SmartGuardStore.checkCanDownload(applicationContext)
        if (!canGo) {
            showToast(guardReason)
            return
        }

        // اعمال پروفایل سرعت روزانه / شبانه
        val spCfg = SpeedProfileStore.load(applicationContext)
        if (spCfg.enabled) {
            val activeLimit = SpeedProfileStore.activeSpeedLimitKbps(applicationContext, netConfig.value.speedLimitKbps)
            if (activeLimit != netConfig.value.speedLimitKbps) {
                val synced = netConfig.value.copy(speedLimitKbps = activeLimit)
                netConfig.value = synced
                AppConfigStore.save(applicationContext, synced)
            }
        }

        // قوانین هوشمند پوشه‌بندی و گاوصندوق خصوصی (.nomedia)
        val url = payload.optString("url", "")
        val desiredName = payload.optString("custom_name").ifBlank {
            payload.optString("title").ifBlank { Uri.parse(url).lastPathSegment ?: "download.bin" }
        }
        val (ruleFolder, rulePrivate) = AutoRuleOrganizer.resolveFolder(applicationContext, url, desiredName)
        if (ruleFolder.isNotBlank() && !payload.has("target_folder")) {
            payload.put("target_folder", ruleFolder)
        }
        if (rulePrivate || payload.optBoolean("private_vault", false)) {
            payload.put("private_vault", true)
            val vaultDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "AliDownloader/Vault"
            )
            AutoRuleOrganizer.ensureNomedia(vaultDir)
        }

        // بررسی خودکار فایل / لینک تکراری
        val dlDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AliDownloader")
        val dupCheck = DuplicateGuard.check(
            url = url,
            targetDir = dlDir,
            desiredName = desiredName,
            existingJobs = LocalEngine.jobs.values,
            policy = DuplicatePolicyStore.load(applicationContext)
        )
        if (!dupCheck.shouldProceed) {
            showToast("لینک/فایل تکراری بود و رد شد")
            return
        }
        if ((dupCheck.isDuplicateFile || dupCheck.isDuplicateUrl) && dupCheck.resolvedName != desiredName) {
            payload.put("custom_name", dupCheck.resolvedName)
        }

        val intent = Intent(this, DownloadService::class.java).apply {
            action = DownloadService.ACTION_START
            putExtra("payload", payload.toString())
        }
        ContextCompat.startForegroundService(this, intent)
        showToast("به صف دانلود اضافه شد")
    }

    private fun sendServiceAction(action: String, jobId: String? = null, extraInt: Pair<String, Int>? = null) {
        val intent = Intent(this, DownloadService::class.java).apply {
            this.action = action
            jobId?.let { putExtra("job_id", it) }
            extraInt?.let { putExtra(it.first, it.second) }
        }
        if (action == DownloadService.ACTION_RESUME || action == DownloadService.ACTION_RESUME_ALL) {
            ContextCompat.startForegroundService(this, intent)
        } else {
            startService(intent)
        }
    }

    private fun removeJob(jobId: String) {
        LocalEngine.jobs.remove(jobId)
        LocalEngine.jobRequests.remove(jobId)
        hashResultsMap.remove(jobId)
        DownloadTelemetryStore.clear(jobId)
        LocalEngine.getPartialDir(applicationContext, jobId).deleteRecursively()
        LocalEngine.saveState(applicationContext)
        LocalEngine.emitJobs()
    }

    private fun openFile(uriStr: String, mime: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(uriStr), mime.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "باز کردن فایل"))
        } catch (_: Exception) {
            showToast("برنامه‌ای برای باز کردن این فایل پیدا نشد")
        }
    }

    private fun shareFile(uriStr: String, mime: String) {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "اشتراک‌گذاری فایل"))
        } catch (_: Exception) {}
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showCookieLoginDialog(startUrl: String) {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(AndroidColor.BLACK)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(AndroidColor.parseColor("#111111"))
            setPadding(20, 24, 20, 20)
            gravity = Gravity.CENTER_VERTICAL
        }
        val saveBtn = AndroidButton(this).apply {
            text = "ذخیره کوکی"
            setBackgroundColor(AndroidColor.parseColor("#16A34A"))
            setTextColor(AndroidColor.WHITE)
        }
        val closeBtn = AndroidButton(this).apply {
            text = "بستن"
            setBackgroundColor(AndroidColor.parseColor("#334155"))
            setTextColor(AndroidColor.WHITE)
        }
        val hint = TextView(this).apply {
            text = "بعد از ورود، ذخیره کوکی را بزن"
            setTextColor(AndroidColor.parseColor("#CBD5E1"))
            textSize = 12f
            setPadding(16, 0, 16, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        bar.addView(saveBtn)
        bar.addView(hint)
        bar.addView(closeBtn)

        val loginWeb = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = netConfig.value.userAgent
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
        }
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(loginWeb, true)

        saveBtn.setOnClickListener {
            cm.flush()
            val count = exportWebViewCookies(loginWeb.url ?: startUrl)
            cookieCount.value = count
            showToast("$count کوکی ذخیره شد")
            dialog.dismiss()
        }
        closeBtn.setOnClickListener { dialog.dismiss() }

        root.addView(bar)
        root.addView(loginWeb)
        dialog.setContentView(root)
        dialog.show()
        loginWeb.loadUrl(startUrl)
    }

    private fun exportWebViewCookies(currentUrl: String): Int {
        val cm = CookieManager.getInstance()
        val targets = mutableListOf(
            "https://www.youtube.com" to ".youtube.com",
            "https://m.youtube.com" to ".youtube.com",
            "https://accounts.google.com" to ".google.com",
            "https://www.google.com" to ".google.com",
            "https://www.instagram.com" to ".instagram.com",
            "https://www.tiktok.com" to ".tiktok.com",
            "https://x.com" to ".x.com"
        )
        val curHost = Uri.parse(currentUrl).host?.lowercase(Locale.US)
        if (!curHost.isNullOrBlank()) {
            val normalized = when {
                curHost.endsWith("youtube.com") -> ".youtube.com"
                curHost.endsWith("google.com") -> ".google.com"
                else -> if (curHost.startsWith(".")) curHost else ".$curHost"
            }
            if (targets.none { it.second == normalized }) targets.add("https://$curHost" to normalized)
        }
        val map = linkedMapOf<String, String>()
        val file = LocalEngine.getCookieFile(applicationContext)
        if (file.exists()) {
            file.readLines().forEach { ln ->
                val parts = ln.split("\t")
                if (parts.size >= 7 && !ln.startsWith("#")) map["${parts[0]}|${parts[5]}"] = ln
            }
        }
        for ((url, domain) in targets) {
            val raw = cm.getCookie(url) ?: continue
            raw.split(";").forEach { pair ->
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    val name = pair.substring(0, idx).trim()
                    val value = pair.substring(idx + 1).trim()
                    if (name.isNotBlank() && value.isNotBlank()) {
                        map["$domain|$name"] = "$domain\tTRUE\t/\tTRUE\t2147483647\t$name\t$value"
                    }
                }
            }
        }
        file.writeText("# Netscape HTTP Cookie File\n" + map.values.joinToString("\n") + "\n")
        return map.size
    }

    private fun getCookieCount(): Int {
        val file = LocalEngine.getCookieFile(applicationContext)
        if (!file.exists()) return 0
        return file.readLines().count { it.isNotBlank() && !it.startsWith("#") }
    }

    private fun formatDuration(sec: Long): String {
        if (sec <= 0) return "--:--"
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) String.format(Locale.US, "%02d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
    }

    private fun formatBytes(bytes: Long): String {
        val units = arrayOf("B", "KB", "MB", "GB")
        var v = bytes.toDouble()
        var idx = 0
        while (v >= 1024 && idx < units.lastIndex) { v /= 1024.0; idx++ }
        return if (idx >= 2) String.format(Locale.US, "%.1f %s", v, units[idx]) else String.format(Locale.US, "%.0f %s", v, units[idx])
    }

    @Composable
    private fun AliDownloaderApp() {
        var currentTab by remember { mutableIntStateOf(0) }
        var urlInput by remember { mutableStateOf("") }
        var batchInput by remember { mutableStateOf("") }
        var homeMode by remember { mutableStateOf("smart") }
        var useAria2 by remember { mutableStateOf(true) }
        var sponsorBlock by remember { mutableStateOf(false) }
        var muteAudio by remember { mutableStateOf(false) }
        var customName by remember { mutableStateOf("") }
        var clipStart by remember { mutableStateOf("") }
        var clipEnd by remember { mutableStateOf("") }
        var showAdvanced by remember { mutableStateOf(false) }

        var showSniffer by remember { mutableStateOf(false) }
        var showStudio by remember { mutableStateOf(false) }
        var showTorrentPicker by remember { mutableStateOf(false) }
        var showBulkGrabber by remember { mutableStateOf(false) }
        var showSplitMerge by remember { mutableStateOf(false) }
        var showMetadataEditor by remember { mutableStateOf(false) }
        var showSocialPresets by remember { mutableStateOf(false) }
        var showAdvancedDlg by remember { mutableStateOf(false) }
        var isLocked by remember { mutableStateOf(PinLockStore.isEnabled(applicationContext)) }

        val incomingShared by sharedUrlState
        LaunchedEffect(incomingShared) {
            if (incomingShared.isNotBlank()) {
                urlInput = incomingShared
                currentTab = 0
                inspectUrl(incomingShared)
                sharedUrlState.value = ""
            }
        }

        val activeCount = jobsList.value.count {
            val st = it.optString("status")
            st == "downloading" || st == "processing" || st == "queued"
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color(0x2A38BDF8), AmoledBg),
                        radius = 900f
                    )
                )
        ) {
            Column(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars)) {
                GlassHeader(
                    ready = engineReady.value,
                    subtitle = engineVersion.value
                )

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (currentTab) {
                        0 -> HomeTab(
                            mode = homeMode,
                            onModeChange = { homeMode = it },
                            urlInput = urlInput,
                            onUrlChange = { urlInput = it },
                            batchInput = batchInput,
                            onBatchChange = { batchInput = it },
                            useAria2 = useAria2,
                            onAria2Change = { useAria2 = it },
                            sponsorBlock = sponsorBlock,
                            onSponsorChange = { sponsorBlock = it },
                            muteAudio = muteAudio,
                            onMuteChange = { muteAudio = it },
                            customName = customName,
                            onCustomNameChange = { customName = it },
                            clipStart = clipStart,
                            onClipStartChange = { clipStart = it },
                            clipEnd = clipEnd,
                            onClipEndChange = { clipEnd = it },
                            showAdvanced = showAdvanced,
                            onToggleAdvanced = { showAdvanced = !showAdvanced },
                            onGoDownloads = { currentTab = 2 },
                            onGoSettings = { currentTab = 3 },
                            onOpenSniffer = { showSniffer = true },
                            onOpenStudio = { showStudio = true },
                            onOpenTorrentPicker = { showTorrentPicker = true },
                            onOpenBulkGrabber = { showBulkGrabber = true },
                            onOpenSplitMerge = { showSplitMerge = true },
                            onOpenMetadataEditor = { showMetadataEditor = true },
                            onOpenSocialPresets = { showSocialPresets = true },
                            onOpenAdvancedDlg = { showAdvancedDlg = true }
                        )
                        1 -> SearchTab(
                            onInspect = { u ->
                                urlInput = u
                                currentTab = 0
                                inspectUrl(u)
                            },
                            onDownloadAudio = { u, title ->
                                startDownload(
                                    JSONObject()
                                        .put("url", u)
                                        .put("title", title)
                                        .put("mode", "audio")
                                        .put("use_aria2", useAria2)
                                )
                                currentTab = 2
                            }
                        )
                        2 -> DownloadsTab()
                        3 -> SettingsTab()
                    }
                }

                GlassBottomBar(
                    currentTab = currentTab,
                    activeCount = activeCount,
                    onSelect = { currentTab = it }
                )
            }

            if (isLocked) {
                PinLockOverlay(
                    expectedPin = PinLockStore.getPin(applicationContext),
                    onUnlocked = { isLocked = false }
                )
            }
        }

        if (showSniffer) {
            MediaSnifferDialog(
                initialUrl = if (urlInput.startsWith("http")) urlInput else "https://www.google.com",
                userAgent = netConfig.value.userAgent,
                onDismiss = { showSniffer = false },
                onDownloadPicked = { pickedUrl, isStream ->
                    showSniffer = false
                    startDownload(
                        JSONObject()
                            .put("url", pickedUrl)
                            .put("mode", if (isStream) "video" else "direct")
                            .put("use_aria2", !isStream)
                    )
                    currentTab = 2
                }
            )
        }

        if (showStudio) {
            MediaStudioDialog(onDismiss = { showStudio = false })
        }

        if (showTorrentPicker) {
            TorrentPickerDialog(
                onDismiss = { showTorrentPicker = false },
                onStart = {
                    showTorrentPicker = false
                    currentTab = 2
                }
            )
        }

        if (showBulkGrabber) {
            BulkGrabberDialog(
                onDismiss = { showBulkGrabber = false },
                onEnqueueUrls = { urls ->
                    showBulkGrabber = false
                    urls.forEach { u ->
                        startDownload(
                            JSONObject()
                                .put("url", u)
                                .put("mode", if (u.endsWith(".m3u8", true)) "video" else "direct")
                                .put("use_aria2", useAria2)
                        )
                    }
                    currentTab = 2
                }
            )
        }

        if (showSplitMerge) {
            FileSplitMergeDialog(onDismiss = { showSplitMerge = false })
        }

        if (showMetadataEditor) {
            MetadataEditorDialog(onDismiss = { showMetadataEditor = false })
        }

        if (showSocialPresets) {
            SocialPresetsDialog(onDismiss = { showSocialPresets = false })
        }

        if (showAdvancedDlg) {
            AdvancedDownloadDialog(
                initialUrl = if (urlInput.startsWith("http")) urlInput else "",
                onDismiss = { showAdvancedDlg = false },
                onStart = { mainUrl, adv ->
                    showAdvancedDlg = false
                    val payload = JSONObject()
                        .put("url", mainUrl)
                        .put("mode", "direct")
                        .put("use_aria2", true)
                        .put("private_vault", adv.privateVault)
                        .put("expected_hash", adv.expectedHash)
                        .put("hash_algo", adv.hashAlgo)
                        .put("v4_options", adv.toJson())
                    startDownload(payload)
                    currentTab = 2
                }
            )
        }
    }

    @Composable
    private fun GlassHeader(ready: Boolean, subtitle: String) {
        val s = AppLang.strings(appLangCode.value)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(GlassFill)
                .border(1.dp, GlassBorder, RoundedCornerShape(20.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0x2B38BDF8))
                        .border(1.dp, AccentCyan, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Bolt, contentDescription = null, tint = AccentCyan)
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("Ali Downloader Pro", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = TextPrimary)
                    Text(subtitle, fontSize = 11.sp, color = TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0x18FFFFFF))
                    .border(1.dp, GlassBorder, RoundedCornerShape(50))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (ready) AccentOk else AccentWarn)
                )
                Spacer(Modifier.width(6.dp))
                Text(if (ready) s.statusReady else s.statusInit, fontSize = 11.sp, color = TextPrimary)
            }
        }
    }

    @Composable
    private fun GlassBottomBar(currentTab: Int, activeCount: Int, onSelect: (Int) -> Unit) {
        val s = AppLang.strings(appLangCode.value)
        val items = listOf(
            Triple(0, s.tabDownload, Icons.Rounded.Download),
            Triple(1, s.tabSearch, Icons.Rounded.Search),
            Triple(2, s.tabManager, Icons.Rounded.Layers),
            Triple(3, s.tabSettings, Icons.Rounded.Settings)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xD90A0A0A))
                .border(1.dp, GlassBorder, RoundedCornerShape(24.dp))
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEach { (idx, label, icon) ->
                val selected = currentTab == idx
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (selected) Color(0x2838BDF8) else Color.Transparent)
                        .clickable { onSelect(idx) }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            Icon(icon, contentDescription = label, tint = if (selected) AccentCyan else TextMuted, modifier = Modifier.size(22.dp))
                            if (idx == 2 && activeCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(x = 8.dp, y = (-4).dp)
                                        .clip(CircleShape)
                                        .background(AccentErr)
                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                ) {
                                    Text("$activeCount", fontSize = 9.sp, color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(label, fontSize = 11.sp, color = if (selected) AccentCyan else TextMuted, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
        }
    }

    @Composable
    private fun GlassCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(GlassFill)
                .border(1.dp, GlassBorder, RoundedCornerShape(20.dp))
                .padding(14.dp),
            content = content
        )
    }

    @Composable
    private fun GlassButton(
        text: String,
        onClick: () -> Unit,
        modifier: Modifier = Modifier,
        color: Color = AccentCyan,
        icon: ImageVector? = null,
        enabled: Boolean = true
    ) {
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.height(44.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = color.copy(alpha = 0.24f),
                contentColor = Color.White,
                disabledContainerColor = Color(0x14FFFFFF)
            ),
            border = BorderStroke(1.dp, color.copy(alpha = 0.7f)),
            contentPadding = PaddingValues(horizontal = 12.dp)
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = color)
                Spacer(Modifier.width(6.dp))
            }
            Text(text, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }

    @Composable
    private fun HomeTab(
        mode: String,
        onModeChange: (String) -> Unit,
        urlInput: String,
        onUrlChange: (String) -> Unit,
        batchInput: String,
        onBatchChange: (String) -> Unit,
        useAria2: Boolean,
        onAria2Change: (Boolean) -> Unit,
        sponsorBlock: Boolean,
        onSponsorChange: (Boolean) -> Unit,
        muteAudio: Boolean,
        onMuteChange: (Boolean) -> Unit,
        customName: String,
        onCustomNameChange: (String) -> Unit,
        clipStart: String,
        onClipStartChange: (String) -> Unit,
        clipEnd: String,
        onClipEndChange: (String) -> Unit,
        showAdvanced: Boolean,
        onToggleAdvanced: () -> Unit,
        onGoDownloads: () -> Unit,
        onGoSettings: () -> Unit,
        onOpenSniffer: () -> Unit,
        onOpenStudio: () -> Unit,
        onOpenTorrentPicker: () -> Unit,
        onOpenBulkGrabber: () -> Unit,
        onOpenSplitMerge: () -> Unit,
        onOpenMetadataEditor: () -> Unit,
        onOpenSocialPresets: () -> Unit,
        onOpenAdvancedDlg: () -> Unit
    ) {
        val s = AppLang.strings(appLangCode.value)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (detectedClipUrl.value.isNotBlank()) {
                GlassCard {
                    Text("لینک جدید در کلیپ‌بورد پیدا شد:", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = AccentCyan)
                    Spacer(Modifier.height(4.dp))
                    Text(detectedClipUrl.value, fontSize = 11.sp, color = TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassButton("بررسی سریع", {
                            val u = detectedClipUrl.value
                            detectedClipUrl.value = ""
                            onUrlChange(u)
                            inspectUrl(u)
                        }, color = AccentOk, modifier = Modifier.weight(1f))
                        GlassButton("بستن", { detectedClipUrl.value = "" }, color = TextMuted, modifier = Modifier.weight(0.6f))
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModeChip(s.modeSmart, mode == "smart", Modifier.weight(1f)) { onModeChange("smart") }
                ModeChip(s.modeDirect, mode == "direct", Modifier.weight(1f)) { onModeChange("direct") }
                ModeChip(s.modeBatch, mode == "batch", Modifier.weight(1f)) { onModeChange("batch") }
            }

            if (mode == "batch") {
                GlassCard {
                    Text("دانلود دسته‌ای و الگوساز (مثلاً ep[01-12].mp4)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = batchInput,
                        onValueChange = onBatchChange,
                        placeholder = { Text("https://dl.site.com/ep[01-12].mp4\nیا هر لینک در یک خط...", color = TextMuted, fontSize = 12.sp) },
                        modifier = Modifier.fillMaxWidth().height(110.dp),
                        shape = RoundedCornerShape(14.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassButton(
                            text = "باز کردن الگو",
                            icon = Icons.Rounded.AutoFixHigh,
                            color = AccentPurple,
                            modifier = Modifier.weight(0.85f),
                            onClick = {
                                val expanded = expandBatchPattern(batchInput)
                                if (expanded.isNotEmpty()) {
                                    onBatchChange(expanded.joinToString("\n"))
                                    showToast("${expanded.size} لینک تولید شد")
                                }
                            }
                        )
                        GlassButton(
                            text = "افزودن همه به صف",
                            icon = Icons.Rounded.RocketLaunch,
                            color = AccentOk,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val lines = expandBatchPattern(batchInput).filter { it.startsWith("http") || it.startsWith("magnet:?") }
                                if (lines.isEmpty()) {
                                    showToast("حداقل یک لینک معتبر وارد کن")
                                } else {
                                    lines.forEach { u ->
                                        startDownload(
                                            JSONObject()
                                                .put("url", u)
                                                .put("mode", if (LocalEngine.isMagnetOrTorrent(u)) "torrent" else "video")
                                                .put("quality", "720")
                                                .put("use_aria2", useAria2)
                                        )
                                    }
                                    onGoDownloads()
                                }
                            }
                        )
                    }
                }
            } else {
                GlassCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("آدرس ویدیو، پلی‌لیست، تورنت یا فایل", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        TextButton(onClick = {
                            val txt = getClipboardText()
                            if (txt.isNotBlank()) { onUrlChange(txt); showToast("لینک چسبانده شد") }
                        }) {
                            Icon(Icons.Rounded.ContentPaste, null, modifier = Modifier.size(16.dp), tint = AccentCyan)
                            Spacer(Modifier.width(4.dp))
                            Text("چسباندن", color = AccentCyan, fontSize = 12.sp)
                        }
                    }
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = onUrlChange,
                        singleLine = true,
                        placeholder = { Text("یوتیوب، اینستاگرام، magnet:? یا لینک مستقیم...", color = TextMuted, fontSize = 12.sp) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    if (mode == "smart") {
                        GlassButton(
                            text = if (isInspecting.value) "در حال بررسی..." else s.inspectBtn,
                            icon = Icons.Rounded.Search,
                            enabled = !isInspecting.value,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { inspectUrl(urlInput) }
                        )
                    } else {
                        GlassButton(
                            text = s.directBtn,
                            icon = Icons.Rounded.Bolt,
                            color = AccentWarn,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                if (urlInput.isBlank()) showToast("لینک را وارد کن")
                                else {
                                    startDownload(
                                        JSONObject()
                                            .put("url", urlInput.trim())
                                            .put("mode", if (LocalEngine.isMagnetOrTorrent(urlInput)) "torrent" else "direct")
                                            .put("use_aria2", useAria2)
                                            .put("custom_name", customName.trim())
                                    )
                                    onGoDownloads()
                                }
                            }
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    GlassButton(
                        text = "مرورگر شکارچی لینک (Media Sniffer)",
                        icon = Icons.Rounded.TravelExplore,
                        color = AccentPurple,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onOpenSniffer
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassButton(
                            text = "ضبط استریم زنده",
                            icon = Icons.Rounded.FiberManualRecord,
                            color = AccentErr,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (urlInput.isBlank()) showToast("لینک لایو را وارد کن")
                                else {
                                    startDownload(
                                        JSONObject()
                                            .put("url", urlInput.trim())
                                            .put("mode", "live")
                                            .put("live_from_start", false)
                                            .put("custom_name", customName.trim())
                                    )
                                    onGoDownloads()
                                }
                            }
                        )
                        GlassButton(
                            text = "استودیو FFmpeg",
                            icon = Icons.Rounded.VideoSettings,
                            color = AccentCyan,
                            modifier = Modifier.weight(1f),
                            onClick = onOpenStudio
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassButton(
                            text = "پریست تلگرام/ریلز",
                            icon = Icons.Rounded.AutoAwesome,
                            color = AccentPurple,
                            modifier = Modifier.weight(1f),
                            onClick = onOpenSocialPresets
                        )
                        GlassButton(
                            text = "Mirror / هدر / Vault",
                            icon = Icons.Rounded.Tune,
                            color = AccentWarn,
                            modifier = Modifier.weight(1f),
                            onClick = onOpenAdvancedDlg
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    GlassButton(
                        text = "انتخاب فایل‌های تورنت (.torrent)",
                        icon = Icons.Rounded.FolderOpen,
                        color = AccentOk,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onOpenTorrentPicker
                    )
                }
            }

            GlassCard {
                Text("جعبه ابزار حرفه‌ای (وب، فایل و متادیتا)", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = AccentCyan)
                Spacer(Modifier.height(8.dp))
                GlassButton(
                    text = "استخراج لینک از صفحه وب و M3U",
                    icon = Icons.Rounded.Link,
                    color = AccentPurple,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onOpenBulkGrabber
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassButton(
                        text = "تقسیم / ادغام فایل",
                        icon = Icons.Rounded.CallSplit,
                        color = AccentWarn,
                        modifier = Modifier.weight(1f),
                        onClick = onOpenSplitMerge
                    )
                    GlassButton(
                        text = "پاک‌ساز متادیتا",
                        icon = Icons.Rounded.AutoFixNormal,
                        color = AccentOk,
                        modifier = Modifier.weight(1f),
                        onClick = onOpenMetadataEditor
                    )
                }
            }

            GlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onToggleAdvanced() },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("استودیو پیشرفته (aria2c، برش، نام فایل)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Icon(if (showAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = AccentCyan)
                }
                if (showAdvanced) {
                    Spacer(Modifier.height(8.dp))
                    SwitchRow("شتاب‌دهنده چندکاناله aria2c", useAria2, onAria2Change)
                    SwitchRow("حذف تبلیغات یوتیوب (SponsorBlock)", sponsorBlock, onSponsorChange)
                    SwitchRow("حذف صدا از ویدیو (Mute)", muteAudio, onMuteChange)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = clipStart, onValueChange = onClipStartChange,
                            label = { Text("شروع (01:10)", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(12.dp)
                        )
                        OutlinedTextField(
                            value = clipEnd, onValueChange = onClipEndChange,
                            label = { Text("پایان (02:30)", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(12.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customName, onValueChange = onCustomNameChange,
                        label = { Text("نام دلخواه فایل خروجی", fontSize = 11.sp) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp)
                    )
                }
            }

            if (isInspecting.value) {
                GlassCard {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(inspectProgressText.value, fontSize = 12.sp, color = AccentWarn)
                        TextButton(onClick = { cancelInspect() }) {
                            Text("لغو", color = AccentErr, fontSize = 12.sp)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(50)), color = AccentCyan)
                }
            }

            inspectResult.value?.let { info ->
                InspectResultCard(
                    info = info,
                    useAria2 = useAria2,
                    sponsorBlock = sponsorBlock,
                    muteAudio = muteAudio,
                    clipStart = clipStart,
                    clipEnd = clipEnd,
                    customName = customName,
                    onGoDownloads = onGoDownloads,
                    onGoSettings = onGoSettings
                )
            }

            Spacer(Modifier.height(12.dp))
        }
    }

    @Composable
    private fun InspectResultCard(
        info: JSONObject,
        useAria2: Boolean,
        sponsorBlock: Boolean,
        muteAudio: Boolean,
        clipStart: String,
        clipEnd: String,
        customName: String,
        onGoDownloads: () -> Unit,
        onGoSettings: () -> Unit
    ) {
        GlassCard {
            if (!info.optBoolean("ok")) {
                Text("خطا در بررسی لینک", color = AccentErr, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(info.optString("error"), fontSize = 12.sp, color = TextPrimary)
                val details = info.optString("details")
                if (details.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        details,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFFFCA5A5),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0x33EF4444))
                            .padding(8.dp)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (info.optBoolean("needs_auth")) {
                        GlassButton("ورود مجدد", { showCookieLoginDialog("https://m.youtube.com") }, color = AccentOk, modifier = Modifier.weight(1f))
                    }
                    GlassButton("تست اتصال", { onGoSettings(); testNetwork() }, color = AccentCyan, modifier = Modifier.weight(1f))
                }
                return@GlassCard
            }

            if (info.optBoolean("is_direct")) {
                Text("فایل مستقیم شناسایی شد", color = AccentOk, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Text(info.optString("title"), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("حجم: ${info.optString("size_text")}", fontSize = 11.sp, color = TextMuted)
                Spacer(Modifier.height(10.dp))
                GlassButton(
                    text = "دانلود چندکاناله با aria2c",
                    icon = Icons.Rounded.Bolt,
                    color = AccentWarn,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        startDownload(
                            JSONObject()
                                .put("url", info.optString("url"))
                                .put("title", info.optString("title"))
                                .put("mode", "direct")
                                .put("use_aria2", useAria2)
                                .put("custom_name", customName.trim())
                        )
                        onGoDownloads()
                    }
                )
                return@GlassCard
            }

            if (info.optBoolean("is_playlist")) {
                val entries = info.optJSONArray("entries") ?: JSONArray()
                Text("${info.optString("title")} (${info.optInt("count")} آیتم)", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                GlassButton(
                    text = "دانلود همه آیتم‌ها (720p)",
                    color = AccentOk,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        for (i in 0 until entries.length()) {
                            val e = entries.optJSONObject(i) ?: continue
                            startDownload(
                                JSONObject()
                                    .put("url", e.optString("url"))
                                    .put("title", e.optString("title"))
                                    .put("mode", "video")
                                    .put("quality", "720")
                                    .put("use_aria2", useAria2)
                            )
                        }
                        onGoDownloads()
                    }
                )
                return@GlassCard
            }

            Text(info.optString("title"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(
                "${info.optString("uploader")} • ${info.optString("duration_text")} • ${info.optString("yt_client")}",
                fontSize = 11.sp, color = TextMuted
            )
            Spacer(Modifier.height(10.dp))

            val qualities = info.optJSONArray("qualities") ?: JSONArray()
            for (i in 0 until qualities.length()) {
                val q = qualities.optJSONObject(i) ?: continue
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(GlassFillStrong)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(q.optString("label"), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text("حجم تقریبی: ${q.optString("size_text")}", fontSize = 11.sp, color = TextMuted)
                    }
                    GlassButton(
                        text = "دانلود",
                        icon = Icons.Rounded.Download,
                        onClick = {
                            startDownload(
                                JSONObject()
                                    .put("url", info.optString("url"))
                                    .put("title", info.optString("title"))
                                    .put("yt_client", info.optString("yt_client"))
                                    .put("mode", "video")
                                    .put("format_id", q.optString("format_id"))
                                    .put("quality", q.optString("quality"))
                                    .put("use_aria2", useAria2)
                                    .put("sponsorblock", sponsorBlock)
                                    .put("mute_audio", muteAudio)
                                    .put("clip_start", clipStart.trim())
                                    .put("clip_end", clipEnd.trim())
                                    .put("custom_name", customName.trim())
                            )
                            onGoDownloads()
                        }
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassButton(
                    text = "فقط صدا (MP3)",
                    icon = Icons.Rounded.MusicNote,
                    color = AccentOk,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        startDownload(
                            JSONObject()
                                .put("url", info.optString("url"))
                                .put("title", info.optString("title"))
                                .put("mode", "audio")
                                .put("audio_format", "mp3")
                                .put("audio_bitrate", "192")
                                .put("use_aria2", useAria2)
                        )
                        onGoDownloads()
                    }
                )
                GlassButton(
                    text = "ساخت GIF",
                    icon = Icons.Rounded.GifBox,
                    color = AccentPurple,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        startDownload(
                            JSONObject()
                                .put("url", info.optString("url"))
                                .put("title", info.optString("title"))
                                .put("mode", "gif")
                        )
                        onGoDownloads()
                    }
                )
            }
        }
    }

    @Composable
    private fun SearchTab(
        onInspect: (String) -> Unit,
        onDownloadAudio: (String, String) -> Unit
    ) {
        var query by remember { mutableStateOf("") }
        val results = searchResults.value
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 4.dp)) {
            GlassCard {
                Text("جستجوی مستقیم در یوتیوب", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        placeholder = { Text("نام ویدیو یا موزیک...", color = TextMuted) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    )
                    GlassButton(
                        text = if (isSearching.value) "..." else "جستجو",
                        enabled = !isSearching.value,
                        onClick = { searchYoutube(query) }
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            if (searchError.value.isNotBlank()) {
                GlassCard { Text(searchError.value, color = AccentErr, fontSize = 12.sp) }
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(results.size) { i ->
                    val item = results[i]
                    GlassCard {
                        Text(item.optString("title"), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text("${item.optString("channel")} • ${item.optString("duration_text")}", fontSize = 11.sp, color = TextMuted)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassButton("بررسی کیفیت‌ها", { onInspect(item.optString("url")) }, modifier = Modifier.weight(1f))
                            GlassButton("MP3", { onDownloadAudio(item.optString("url"), item.optString("title")) }, color = AccentOk, modifier = Modifier.weight(0.6f))
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun DownloadsTab() {
        val s = AppLang.strings(appLangCode.value)
        var searchFilter by remember { mutableStateOf("") }
        var catFilter by remember { mutableStateOf("all") }
        var showLogs by remember { mutableStateOf(false) }

        val categories = listOf(
            "all" to "همه",
            "video" to "ویدیو",
            "audio" to "صدا",
            "torrent" to "تورنت",
            "archive" to "فشرده",
            "document" to "سند",
            "apk" to "برنامه"
        )

        val filtered = jobsList.value.filter { j ->
            val matchCat = catFilter == "all" || j.optString("category") == catFilter
            val matchSearch = searchFilter.isBlank() || j.optString("title").contains(searchFilter, ignoreCase = true)
            matchCat && matchSearch
        }

        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 4.dp)) {
            V4AnalyticsCard()
            Spacer(Modifier.height(8.dp))

            GlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (showLogs) "لاگ رویدادها و خطاها" else "صف دانلود (${filtered.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    TextButton(onClick = { showLogs = !showLogs }) {
                        Text(if (showLogs) "نمایش صف" else "مشاهده لاگ‌ها", color = AccentCyan, fontSize = 12.sp)
                    }
                }
                if (!showLogs) {
                    OutlinedTextField(
                        value = searchFilter,
                        onValueChange = { searchFilter = it },
                        singleLine = true,
                        placeholder = { Text("جستجو در دانلودها...", color = TextMuted, fontSize = 12.sp) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        categories.forEach { (id, label) ->
                            ModeChip(label, catFilter == id) { catFilter = id }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GlassButton(s.pauseAll, { sendServiceAction(DownloadService.ACTION_PAUSE_ALL) }, color = AccentWarn, modifier = Modifier.weight(1f))
                        GlassButton(s.resumeAll, { sendServiceAction(DownloadService.ACTION_RESUME_ALL) }, color = AccentOk, modifier = Modifier.weight(1f))
                        GlassButton(s.clearDone, { sendServiceAction(DownloadService.ACTION_CLEAR_DONE) }, color = AccentErr, modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GlassButton("خروجی CSV", {
                            scope.launch {
                                try {
                                    val (name, uri) = ExportAndUpdateUtils.exportHistoryCsv(applicationContext, jobsList.value)
                                    showToast("ذخیره شد: $name")
                                    runOnUiThread { shareFile(uri, "text/csv") }
                                } catch (e: Exception) {
                                    showToast("خطا: ${formatThrowable(e)}")
                                }
                            }
                        }, color = AccentCyan, modifier = Modifier.weight(1f))
                        GlassButton("خروجی JSON", {
                            scope.launch {
                                try {
                                    val (name, uri) = ExportAndUpdateUtils.exportHistoryJson(applicationContext, jobsList.value)
                                    showToast("ذخیره شد: $name")
                                    runOnUiThread { shareFile(uri, "application/json") }
                                } catch (e: Exception) {
                                    showToast("خطا: ${formatThrowable(e)}")
                                }
                            }
                        }, color = AccentPurple, modifier = Modifier.weight(1f))
                    }
                } else {
                    GlassButton("پاک کردن لاگ‌ها", { LocalEngine.clearLogs(applicationContext) }, color = AccentErr, modifier = Modifier.fillMaxWidth())
                }
            }

            Spacer(Modifier.height(10.dp))

            if (showLogs) {
                val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                val currentLogs = logsList.value
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(currentLogs.size) { i ->
                        val lg = currentLogs[i]
                        val lvl = lg.optString("level")
                        val clr = if (lvl == "error") AccentErr else if (lvl == "warn") AccentWarn else AccentCyan
                        GlassCard {
                            Text(
                                "[${fmt.format(Date(lg.optLong("time")))}] ${lg.optString("tag")}: ${lg.optString("msg")}",
                                fontSize = 11.sp,
                                color = clr
                            )
                        }
                    }
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(filtered.size) { i ->
                        JobCard(filtered[i])
                    }
                }
            }
        }
    }

    @Composable
    private fun JobCard(j: JSONObject) {
        val jobId = j.optString("job_id")
        val status = j.optString("status")
        val pctDouble = j.optDouble("percent", 0.0)
        val pct = (pctDouble / 100.0).toFloat().coerceIn(0f, 1f)
        val statusColor = when (status) {
            "completed" -> AccentOk
            "paused" -> AccentWarn
            "error", "cancelled" -> AccentErr
            else -> AccentCyan
        }
        var showTelemetry by remember(jobId) { mutableStateOf(status == "downloading") }
        var showRefreshDlg by remember(jobId) { mutableStateOf(false) }

        val dlBytes = j.optLong("downloaded_bytes", -1L).let {
            if (it >= 0L) it else parseHumanBytes(j.optString("downloaded_text"))
        }
        val totalBytes = j.optLong("total_bytes", -1L).let {
            if (it >= 0L) it else parseHumanBytes(j.optString("total_text"))
        }

        GlassCard {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                Text(j.optString("title"), fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (showTelemetry) "بستن نمودار" else "نمودار دقیق",
                        fontSize = 10.sp,
                        color = AccentCyan,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0x2238BDF8))
                            .clickable { showTelemetry = !showTelemetry }
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                    Text(
                        j.optString("engine"),
                        fontSize = 10.sp,
                        color = statusColor,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(statusColor.copy(alpha = 0.16f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(j.optString("stage_text"), fontSize = 11.sp, color = TextMuted)
            Spacer(Modifier.height(8.dp))

            if (showTelemetry) {
                ProDownloadTelemetryCard(
                    jobId = jobId,
                    downloadedBytes = dlBytes,
                    totalBytes = totalBytes,
                    percent = pctDouble.toFloat(),
                    connections = netConfig.value.connections
                )
            } else {
                LinearProgressIndicator(
                    progress = { pct },
                    modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(50)),
                    color = statusColor,
                    trackColor = Color(0x22FFFFFF)
                )
            }

            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${j.optString("downloaded_text")} / ${j.optString("total_text")}", fontSize = 11.sp, color = TextMuted)
                Text(j.optString("speed_text"), fontSize = 11.sp, color = statusColor, fontWeight = FontWeight.Bold)
            }
            val err = j.optString("error")
            if (err.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(err, fontSize = 11.sp, color = AccentErr)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                when (status) {
                    "downloading", "processing", "queued" -> {
                        GlassButton("توقف", { sendServiceAction(DownloadService.ACTION_PAUSE, jobId) }, color = AccentWarn, modifier = Modifier.weight(1f))
                        GlassButton("لغو", { sendServiceAction(DownloadService.ACTION_CANCEL, jobId) }, color = AccentErr, modifier = Modifier.weight(1f))
                    }
                    "paused", "error" -> {
                        GlassButton("ادامه", { sendServiceAction(DownloadService.ACTION_RESUME, jobId) }, color = AccentOk, modifier = Modifier.weight(1f))
                        GlassButton("تمدید لینک", { showRefreshDlg = true }, color = AccentCyan, modifier = Modifier.weight(1f))
                        GlassButton("حذف", { removeJob(jobId) }, color = TextMuted, modifier = Modifier.weight(0.75f))
                    }
                    "completed" -> {
                        val uri = j.optString("saved_uri")
                        val mime = j.optString("mime_type")
                        if (uri.isNotBlank()) {
                            GlassButton("پخش", { openFile(uri, mime) }, color = AccentOk, modifier = Modifier.weight(1f))
                            GlassButton("اشتراک", { shareFile(uri, mime) }, modifier = Modifier.weight(1f))
                        }
                        GlassButton("حذف", { removeJob(jobId) }, color = TextMuted, modifier = Modifier.weight(0.8f))
                    }
                    else -> {
                        GlassButton("حذف", { removeJob(jobId) }, color = TextMuted, modifier = Modifier.fillMaxWidth())
                    }
                }
            }

            if (showRefreshDlg) {
                RefreshExpiredLinkDialog(
                    jobTitle = j.optString("title"),
                    oldUrl = j.optString("url"),
                    onDismiss = { showRefreshDlg = false },
                    onConfirmNewUrl = { freshUrl ->
                        showRefreshDlg = false
                        j.put("url", freshUrl)
                        LocalEngine.saveState(applicationContext)
                        sendServiceAction(DownloadService.ACTION_RESUME, jobId)
                    }
                )
            }

            if (status == "completed") {
                val uri = j.optString("saved_uri")
                if (uri.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GlassButton("MD5", { calculateFileHash(jobId, uri, "MD5") }, color = AccentPurple, modifier = Modifier.weight(1f))
                        GlassButton("SHA-256", { calculateFileHash(jobId, uri, "SHA-256") }, color = AccentPurple, modifier = Modifier.weight(1f))
                        GlassButton("VirusTotal", {
                            val apiKey = netConfig.value.vtApiKey
                            if (apiKey.isBlank()) {
                                showToast("کلید API وایرال‌توتال را در تنظیمات وارد کن")
                                return@GlassButton
                            }
                            hashResultsMap[jobId] = "در حال محاسبه SHA-256 و اسکن VirusTotal..."
                            scope.launch {
                                try {
                                    val sha = AppConfigStore.computeUriHash(applicationContext, uri, "SHA-256")
                                    val vt = SecurityAndMirrorUtils.scanHashOnVirusTotal(applicationContext, sha, apiKey)
                                    LocalEngine.addLog(applicationContext, if (vt.malicious > 0) "warn" else "info", "VT", vt.message)
                                    runOnUiThread { hashResultsMap[jobId] = "VirusTotal:\n${vt.message}" }
                                } catch (e: Exception) {
                                    runOnUiThread { hashResultsMap[jobId] = "خطای اسکن: ${formatThrowable(e)}" }
                                }
                            }
                        }, color = AccentOk, modifier = Modifier.weight(1f))
                    }
                    val hText = hashResultsMap[jobId]
                    if (!hText.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            hText,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = AccentCyan,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { copyText(hText) }
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0x2238BDF8))
                                .padding(8.dp)
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun SettingsTab() {
        val s = AppLang.strings(appLangCode.value)
        val cfg = netConfig.value
        val sch = scheduleConfig.value
        val sp = speedProfileConfig.value

        var hostText by remember(cfg.proxyHost) { mutableStateOf(cfg.proxyHost) }
        var portText by remember(cfg.proxyPort) { mutableStateOf(cfg.proxyPort.toString()) }
        var limitText by remember(cfg.speedLimitKbps) { mutableStateOf(cfg.speedLimitKbps.toString()) }
        var uaText by remember(cfg.userAgent) { mutableStateOf(cfg.userAgent) }
        var authUserText by remember(cfg.authUser) { mutableStateOf(cfg.authUser) }
        var authPassText by remember(cfg.authPass) { mutableStateOf(cfg.authPass) }
        var vtKeyText by remember(cfg.vtApiKey) { mutableStateOf(cfg.vtApiKey) }
        var mirrorText by remember(cfg.ytdlpMirrorUrl) { mutableStateOf(cfg.ytdlpMirrorUrl) }

        var startTimeText by remember(sch.startHour, sch.startMinute) { mutableStateOf(sch.formatStart()) }
        var stopTimeText by remember(sch.stopHour, sch.stopMinute) { mutableStateOf(sch.formatStop()) }

        var nightStartText by remember(sp.nightStartHour) { mutableStateOf(sp.nightStartHour.toString()) }
        var nightEndText by remember(sp.nightEndHour) { mutableStateOf(sp.nightEndHour.toString()) }
        var dayLimitText by remember(sp.dayLimitKbps) { mutableStateOf(sp.dayLimitKbps.toString()) }
        var nightLimitText by remember(sp.nightLimitKbps) { mutableStateOf(sp.nightLimitKbps.toString()) }

        var pinInput by remember { mutableStateOf(PinLockStore.getPin(applicationContext)) }

        var freeBytes by remember { mutableLongStateOf(StorageUtils.getFreeSpaceBytes(applicationContext)) }
        var partialBytes by remember { mutableLongStateOf(StorageUtils.getPartialSizeBytes(applicationContext)) }

        val backupRestoreLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                scope.launch {
                    try {
                        val count = BackupUtils.restoreFullBackup(applicationContext, uri)
                        runOnUiThread {
                            netConfig.value = AppConfigStore.load(applicationContext)
                            scheduleConfig.value = ScheduleStore.load(applicationContext)
                            appLangCode.value = AppLang.load(applicationContext)
                            cookieCount.value = getCookieCount()
                            maxConcurrent.value = LocalEngine.maxConcurrent
                            showToast("بازیابی انجام شد ($count آیتم)")
                        }
                    } catch (e: Exception) {
                        showToast("خطای بازیابی: ${formatThrowable(e)}")
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            GlassCard {
                Text(s.languageTitle, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModeChip("فارسی (RTL)", appLangCode.value == "fa", Modifier.weight(1f)) {
                        appLangCode.value = "fa"
                        AppLang.save(applicationContext, "fa")
                    }
                    ModeChip("English (LTR)", appLangCode.value == "en", Modifier.weight(1f)) {
                        appLangCode.value = "en"
                        AppLang.save(applicationContext, "en")
                    }
                }
            }

            // سیاست فایل‌های تکراری
            GlassCard {
                Text("سیاست برخورد با لینک / فایل تکراری", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ModeChip("تغییر نام", duplicatePolicy.value == DuplicatePolicy.AUTO_RENAME, Modifier.weight(1f)) {
                        duplicatePolicy.value = DuplicatePolicy.AUTO_RENAME
                        DuplicatePolicyStore.save(applicationContext, DuplicatePolicy.AUTO_RENAME)
                    }
                    ModeChip("رد کردن", duplicatePolicy.value == DuplicatePolicy.SKIP, Modifier.weight(1f)) {
                        duplicatePolicy.value = DuplicatePolicy.SKIP
                        DuplicatePolicyStore.save(applicationContext, DuplicatePolicy.SKIP)
                    }
                    ModeChip("بازنویسی", duplicatePolicy.value == DuplicatePolicy.OVERWRITE, Modifier.weight(1f)) {
                        duplicatePolicy.value = DuplicatePolicy.OVERWRITE
                        DuplicatePolicyStore.save(applicationContext, DuplicatePolicy.OVERWRITE)
                    }
                }
            }

            // پروفایل سرعت روزانه / شبانه
            GlassCard {
                val activeNow = SpeedProfileStore.activeSpeedLimitKbps(applicationContext, cfg.speedLimitKbps)
                Text("پروفایل سرعت روزانه / شبانه", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    "سقف فعال فعلی: ${if (activeNow == 0) "نامحدود" else "$activeNow KB/s"}",
                    fontSize = 11.sp,
                    color = AccentCyan
                )
                Spacer(Modifier.height(4.dp))
                SwitchRow("فعال‌سازی پروفایل هوشمند سرعت", sp.enabled) { on ->
                    val updated = sp.copy(enabled = on)
                    speedProfileConfig.value = updated
                    SpeedProfileStore.save(applicationContext, updated)
                }
                if (sp.enabled) {
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = nightStartText, onValueChange = { nightStartText = it.filter { c -> c.isDigit() } },
                            label = { Text("شروع شب (ساعت)", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(12.dp)
                        )
                        OutlinedTextField(
                            value = nightEndText, onValueChange = { nightEndText = it.filter { c -> c.isDigit() } },
                            label = { Text("پایان شب (ساعت)", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(12.dp)
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = dayLimitText, onValueChange = { dayLimitText = it.filter { c -> c.isDigit() } },
                            label = { Text("سقف روز (KB/s)", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(12.dp)
                        )
                        OutlinedTextField(
                            value = nightLimitText, onValueChange = { nightLimitText = it.filter { c -> c.isDigit() } },
                            label = { Text("سقف شب (0=آزاد)", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(12.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    GlassButton("ذخیره پروفایل سرعت", {
                        val updated = sp.copy(
                            nightStartHour = nightStartText.toIntOrNull()?.coerceIn(0, 23) ?: 1,
                            nightEndHour = nightEndText.toIntOrNull()?.coerceIn(0, 23) ?: 7,
                            dayLimitKbps = dayLimitText.toIntOrNull()?.coerceAtLeast(0) ?: 500,
                            nightLimitKbps = nightLimitText.toIntOrNull()?.coerceAtLeast(0) ?: 0
                        )
                        speedProfileConfig.value = updated
                        SpeedProfileStore.save(applicationContext, updated)
                        showToast("پروفایل سرعت ذخیره شد")
                    }, color = AccentOk, modifier = Modifier.fillMaxWidth())
                }
            }

            // قفل امنیتی برنامه (PIN 4 رقمی)
            GlassCard {
                Text("قفل امنیتی برنامه (PIN ۴ رقمی)", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                SwitchRow("فعال‌سازی رمز هنگام ورود", pinEnabledState.value) { on ->
                    if (!on) {
                        pinEnabledState.value = false
                        PinLockStore.save(applicationContext, false, pinInput)
                    } else if (pinInput.length == 4) {
                        pinEnabledState.value = true
                        PinLockStore.save(applicationContext, true, pinInput)
                        showToast("قفل برنامه فعال شد")
                    } else {
                        showToast("ابتدا رمز ۴ رقمی را وارد و ذخیره کن")
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { pinInput = it.filter { c -> c.isDigit() }.take(4) },
                        label = { Text("رمز ۴ رقمی", fontSize = 11.sp) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )
                    GlassButton("ثبت رمز", {
                        if (pinInput.length != 4) {
                            showToast("رمز باید دقیقاً ۴ رقم باشد")
                        } else {
                            pinEnabledState.value = true
                            PinLockStore.save(applicationContext, true, pinInput)
                            showToast("رمز ۴ رقمی فعال شد")
                        }
                    }, color = AccentPurple)
                }
            }

            GlassCard {
                Text("مدیریت صف و همزمانی", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                Text("حداکثر دانلود همزمان: ${maxConcurrent.value}", fontSize = 12.sp, color = TextMuted)
                Slider(
                    value = maxConcurrent.value.toFloat(),
                    onValueChange = { maxConcurrent.value = it.toInt() },
                    onValueChangeFinished = {
                        sendServiceAction(DownloadService.ACTION_SET_CONFIG, extraInt = "max_concurrent" to maxConcurrent.value)
                    },
                    valueRange = 1f..5f,
                    steps = 3
                )
            }

            GlassCard {
                Text(s.scheduleTitle, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                SwitchRow("فعال‌سازی زمان‌بندی خودکار", sch.enabled) { on ->
                    val updated = sch.copy(enabled = on)
                    scheduleConfig.value = updated
                    ScheduleStore.saveAndApply(applicationContext, updated)
                }
                if (sch.enabled) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = startTimeText,
                        onValueChange = { startTimeText = it },
                        label = { Text("ساعت شروع (HH:mm)", fontSize = 11.sp) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )
                    SwitchRow("توقف خودکار در ساعت مشخص", sch.stopEnabled) { on ->
                        scheduleConfig.value = sch.copy(stopEnabled = on)
                    }
                    if (sch.stopEnabled) {
                        OutlinedTextField(
                            value = stopTimeText,
                            onValueChange = { stopTimeText = it },
                            label = { Text("ساعت توقف (HH:mm)", fontSize = 11.sp) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    GlassButton(
                        text = s.saveSchedule,
                        color = AccentOk,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val stParts = startTimeText.trim().split(":")
                            val spParts = stopTimeText.trim().split(":")
                            val updated = sch.copy(
                                startHour = stParts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: sch.startHour,
                                startMinute = stParts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: sch.startMinute,
                                stopHour = spParts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: sch.stopHour,
                                stopMinute = spParts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: sch.stopMinute
                            )
                            scheduleConfig.value = updated
                            ScheduleStore.saveAndApply(applicationContext, updated)
                            showToast(s.scheduleSaved)
                        }
                    )
                }
            }

            GlassCard {
                Text("مدیریت حافظه و پوشه‌بندی", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                Text("فضای آزاد گوشی: ${StorageUtils.formatBytes(freeBytes)}", fontSize = 12.sp, color = AccentOk)
                Text("حجم فایل‌های موقت (.part / .aria2): ${StorageUtils.formatBytes(partialBytes)}", fontSize = 12.sp, color = TextMuted)
                Spacer(Modifier.height(6.dp))
                SwitchRow("پوشه‌بندی خودکار بر اساس نوع فایل", cfg.autoCategorize) { on ->
                    val updated = cfg.copy(autoCategorize = on)
                    netConfig.value = updated
                    AppConfigStore.save(applicationContext, updated)
                }
                Spacer(Modifier.height(8.dp))
                GlassButton(
                    text = "پاک‌سازی فایل‌های موقت بلااستفاده",
                    icon = Icons.Rounded.CleaningServices,
                    color = AccentWarn,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val keepIds = LocalEngine.jobs.values
                            .filter { it.optString("status") in listOf("downloading", "processing", "queued", "paused") }
                            .map { it.optString("job_id") }
                            .toSet()
                        val freed = StorageUtils.cleanOrphanedPartials(applicationContext, keepIds)
                        freeBytes = StorageUtils.getFreeSpaceBytes(applicationContext)
                        partialBytes = StorageUtils.getPartialSizeBytes(applicationContext)
                        showToast("آزاد شد: ${StorageUtils.formatBytes(freed)}")
                    }
                )
            }

            GlassCard {
                Text("پروکسی، سرعت و امنیت", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))

                SwitchRow("فعال‌سازی پروکسی (HTTP / SOCKS5)", cfg.proxyEnabled) { on ->
                    val updated = cfg.copy(proxyEnabled = on)
                    netConfig.value = updated
                    AppConfigStore.save(applicationContext, updated)
                }

                if (cfg.proxyEnabled) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ModeChip("HTTP", cfg.proxyType == "http", Modifier.weight(1f)) {
                            val updated = cfg.copy(proxyType = "http")
                            netConfig.value = updated
                            AppConfigStore.save(applicationContext, updated)
                        }
                        ModeChip("SOCKS5", cfg.proxyType == "socks5", Modifier.weight(1f)) {
                            val updated = cfg.copy(proxyType = "socks5")
                            netConfig.value = updated
                            AppConfigStore.save(applicationContext, updated)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = hostText, onValueChange = { hostText = it },
                            label = { Text("آدرس", fontSize = 11.sp) },
                            modifier = Modifier.weight(1.6f), singleLine = true, shape = RoundedCornerShape(12.dp)
                        )
                        OutlinedTextField(
                            value = portText, onValueChange = { portText = it.filter { c -> c.isDigit() } },
                            label = { Text("پورت", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(12.dp)
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text("تعداد اتصالات aria2c: ${cfg.connections}", fontSize = 12.sp, color = TextMuted)
                Slider(
                    value = cfg.connections.toFloat(),
                    onValueChange = { netConfig.value = cfg.copy(connections = it.toInt()) },
                    onValueChangeFinished = { AppConfigStore.save(applicationContext, netConfig.value) },
                    valueRange = 1f..16f,
                    steps = 14
                )

                OutlinedTextField(
                    value = limitText, onValueChange = { limitText = it.filter { c -> c.isDigit() } },
                    label = { Text("محدودیت سرعت (KB/s، صفر = نامحدود)", fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = uaText, onValueChange = { uaText = it },
                    label = { Text("User-Agent سفارشی", fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = authUserText, onValueChange = { authUserText = it },
                        label = { Text("نام کاربری (اختیاری)", fontSize = 11.sp) },
                        modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(12.dp)
                    )
                    OutlinedTextField(
                        value = authPassText, onValueChange = { authPassText = it },
                        label = { Text("رمز عبور", fontSize = 11.sp) },
                        modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(12.dp)
                    )
                }

                SwitchRow("بررسی سخت‌گیرانه گواهی SSL", cfg.verifySsl) { on ->
                    val updated = cfg.copy(verifySsl = on)
                    netConfig.value = updated
                    AppConfigStore.save(applicationContext, updated)
                }

                Spacer(Modifier.height(8.dp))
                GlassButton(
                    text = "ذخیره تنظیمات شبکه و سرعت",
                    color = AccentOk,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val updated = cfg.copy(
                            proxyHost = hostText.trim().ifBlank { "127.0.0.1" },
                            proxyPort = portText.toIntOrNull()?.coerceIn(1, 65535) ?: 10808,
                            speedLimitKbps = limitText.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                            userAgent = uaText.trim().ifBlank { LocalEngine.USER_AGENT },
                            authUser = authUserText,
                            authPass = authPassText
                        )
                        netConfig.value = updated
                        AppConfigStore.save(applicationContext, updated)
                        showToast("تنظیمات شبکه ذخیره شد")
                    }
                )
            }

            GlassCard {
                Text("امنیت (VirusTotal) و آینه Mirror", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = vtKeyText, onValueChange = { vtKeyText = it },
                    label = { Text("کلید API وایرال‌توتال (اختیاری)", fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = mirrorText, onValueChange = { mirrorText = it },
                    label = { Text("آدرس Mirror برای آپدیت yt-dlp", fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassButton("ذخیره کلیدها", {
                        val updated = cfg.copy(vtApiKey = vtKeyText.trim(), ytdlpMirrorUrl = mirrorText.trim())
                        netConfig.value = updated
                        AppConfigStore.save(applicationContext, updated)
                        showToast("ذخیره شد")
                    }, color = AccentOk, modifier = Modifier.weight(1f))
                    GlassButton("آپدیت از Mirror", {
                        if (mirrorText.isBlank()) showToast("آدرس Mirror را وارد کن")
                        else {
                            isUpdating.value = true
                            updateMessage.value = "در حال دریافت از Mirror..."
                            scope.launch {
                                try {
                                    val msg = SecurityAndMirrorUtils.updateYtDlpFromMirror(applicationContext, mirrorText.trim())
                                    runOnUiThread { isUpdating.value = false; updateOk.value = true; updateMessage.value = msg }
                                } catch (e: Exception) {
                                    runOnUiThread { isUpdating.value = false; updateOk.value = false; updateMessage.value = formatThrowable(e) }
                                }
                            }
                        }
                    }, color = AccentWarn, modifier = Modifier.weight(1f))
                }
            }

            GlassCard {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("ورود و دریافت خودکار کوکی", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("${cookieCount.value} رکورد", fontSize = 11.sp, color = AccentCyan)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassButton("یوتیوب", { showCookieLoginDialog("https://m.youtube.com") }, color = AccentErr, modifier = Modifier.weight(1f))
                    GlassButton("اینستاگرام", { showCookieLoginDialog("https://www.instagram.com") }, color = AccentPurple, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassButton("ایکس (توییتر)", { showCookieLoginDialog("https://x.com/login") }, color = TextMuted, modifier = Modifier.weight(1f))
                    GlassButton("تیک‌تاک", { showCookieLoginDialog("https://www.tiktok.com/login") }, color = TextMuted, modifier = Modifier.weight(1f))
                }
            }

            GlassCard {
                Text("موتور yt-dlp و تست اتصال", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassButton(
                        text = if (isUpdating.value) "در حال آپدیت..." else "بروزرسانی yt-dlp",
                        enabled = !isUpdating.value,
                        onClick = { updateYtDlp() },
                        modifier = Modifier.weight(1f)
                    )
                    GlassButton(
                        text = if (isTestingNet.value) "در حال تست..." else "تست اتصال",
                        color = AccentWarn,
                        enabled = !isTestingNet.value,
                        onClick = { testNetwork() },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (updateMessage.value.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(updateMessage.value, fontSize = 11.sp, color = if (updateOk.value) AccentOk else AccentErr)
                }
                netResults.value.forEach { r ->
                    Spacer(Modifier.height(6.dp))
                    val ok = r.optBoolean("ok")
                    Text(
                        "${if (ok) "OK" else "ERR"} • ${r.optString("name")} " +
                            if (ok) "(HTTP ${r.optInt("code")} • ${r.optLong("ms")}ms)" else "(${r.optString("err")})",
                        fontSize = 11.sp,
                        color = if (ok) AccentOk else AccentErr
                    )
                }
            }

            GlassCard {
                Text("به‌روزرسانی خود برنامه", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                GlassButton(
                    text = if (isCheckingAppUpdate.value) "در حال بررسی..." else "بررسی نسخه جدید در GitHub",
                    enabled = !isCheckingAppUpdate.value,
                    color = AccentCyan,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        isCheckingAppUpdate.value = true
                        appUpdateStatus.value = "در حال اتصال به GitHub..."
                        appUpdateUrl.value = ""
                        scope.launch {
                            try {
                                val currentVer = packageManager.getPackageInfo(packageName, 0).versionName ?: "4.0.0"
                                val info = ExportAndUpdateUtils.checkGithubUpdate(
                                    applicationContext,
                                    "nazoktabarali1-cloud/ali-downloader-local",
                                    currentVer
                                )
                                runOnUiThread {
                                    isCheckingAppUpdate.value = false
                                    appUpdateStatus.value = if (info.hasUpdate) {
                                        "نسخه جدید ${info.latestTag} موجود است! (نسخه فعلی: ${info.currentVersion})"
                                    } else {
                                        "برنامه به‌روز است (نسخه ${info.currentVersion})"
                                    }
                                    if (info.hasUpdate) appUpdateUrl.value = info.releaseUrl
                                }
                            } catch (e: Exception) {
                                runOnUiThread {
                                    isCheckingAppUpdate.value = false
                                    appUpdateStatus.value = "خطا در بررسی آپدیت: ${formatThrowable(e)}"
                                }
                            }
                        }
                    }
                )
                if (appUpdateStatus.value.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(appUpdateStatus.value, fontSize = 11.sp, color = if (appUpdateUrl.value.isNotBlank()) AccentOk else TextMuted)
                }
                if (appUpdateUrl.value.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    GlassButton(
                        text = "باز کردن صفحه دانلود آپدیت",
                        color = AccentOk,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(appUpdateUrl.value)))
                            } catch (_: Exception) {}
                        }
                    )
                }
            }

            GlassCard {
                Text("بک‌آپ و بازیابی کامل", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassButton("گرفتن بک‌آپ (JSON)", {
                        scope.launch {
                            try {
                                val (name, uri) = BackupUtils.exportFullBackup(applicationContext)
                                showToast("ذخیره شد: $name")
                                runOnUiThread { shareFile(uri, "application/json") }
                            } catch (e: Exception) {
                                showToast("خطا: ${formatThrowable(e)}")
                            }
                        }
                    }, color = AccentOk, modifier = Modifier.weight(1f))
                    GlassButton("بازیابی بک‌آپ", {
                        backupRestoreLauncher.launch(arrayOf("application/json", "*/*"))
                    }, color = AccentCyan, modifier = Modifier.weight(1f))
                }
            }

            // کارت‌های جدید v4.0: نگهبان هوشمند Wi-Fi/باتری و Cloud Sync
            V4SettingsCards(jobsProvider = { jobsList.value })

            Spacer(Modifier.height(12.dp))
        }
    }

    @Composable
    private fun MediaStudioDialog(onDismiss: () -> Unit) {
        var videoUri by remember { mutableStateOf<Uri?>(null) }
        var subUri by remember { mutableStateOf<Uri?>(null) }
        var selectedType by remember { mutableStateOf(StudioTaskType.COMPRESS) }
        var trimStart by remember { mutableStateOf("00:00:00") }
        var trimEnd by remember { mutableStateOf("00:00:30") }
        var statusText by remember { mutableStateOf("") }
        var running by remember { mutableStateOf(false) }

        val pickVideo = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri -> if (uri != null) videoUri = uri }

        val pickSub = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri -> if (uri != null) subUri = uri }

        ComposeDialog(onDismissRequest = { if (!running) onDismiss() }) {
            GlassCard {
                Text("استودیو محلی FFmpeg", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = AccentCyan)
                Spacer(Modifier.height(8.dp))
                GlassButton(
                    text = videoUri?.let { "فایل: ${MediaStudio.getFileName(applicationContext, it).take(22)}" } ?: "انتخاب ویدیو / صوت",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { pickVideo.launch(arrayOf("video/*", "audio/*")) }
                )
                Spacer(Modifier.height(6.dp))
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ModeChip("فشرده‌سازی", selectedType == StudioTaskType.COMPRESS) { selectedType = StudioTaskType.COMPRESS }
                    ModeChip("MP3", selectedType == StudioTaskType.EXTRACT_MP3) { selectedType = StudioTaskType.EXTRACT_MP3 }
                    ModeChip("برش", selectedType == StudioTaskType.TRIM) { selectedType = StudioTaskType.TRIM }
                    ModeChip("سرعت 1.5x", selectedType == StudioTaskType.SPEED) { selectedType = StudioTaskType.SPEED }
                    ModeChip("Softsub", selectedType == StudioTaskType.SOFTSUB) { selectedType = StudioTaskType.SOFTSUB }
                    ModeChip("Hardsub", selectedType == StudioTaskType.HARDSUB) { selectedType = StudioTaskType.HARDSUB }
                }
                if (selectedType == StudioTaskType.SOFTSUB || selectedType == StudioTaskType.HARDSUB) {
                    Spacer(Modifier.height(6.dp))
                    GlassButton(
                        text = subUri?.let { "زیرنویس: ${MediaStudio.getFileName(applicationContext, it).take(20)}" } ?: "انتخاب فایل SRT/VTT",
                        color = AccentPurple,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { pickSub.launch(arrayOf("*/*")) }
                    )
                }
                if (selectedType == StudioTaskType.TRIM) {
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(trimStart, { trimStart = it }, label = { Text("شروع") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedTextField(trimEnd, { trimEnd = it }, label = { Text("پایان") }, modifier = Modifier.weight(1f), singleLine = true)
                    }
                }
                if (statusText.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(statusText, fontSize = 11.sp, color = AccentWarn)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassButton(
                        text = if (running) "در حال اجرا..." else "شروع پردازش",
                        color = AccentOk,
                        enabled = !running && videoUri != null,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val vUri = videoUri ?: return@GlassButton
                            running = true
                            statusText = "در حال آماده‌سازی..."
                            scope.launch {
                                try {
                                    val (outName, outUri) = MediaStudio.runTask(
                                        applicationContext,
                                        StudioTaskRequest(
                                            type = selectedType,
                                            inputUri = vUri,
                                            subtitleUri = subUri,
                                            trimStart = trimStart,
                                            trimEnd = trimEnd
                                        )
                                    ) { st -> runOnUiThread { statusText = st } }
                                    runOnUiThread {
                                        running = false
                                        statusText = "ذخیره شد: $outName"
                                        showToast("پردازش تکمیل شد")
                                        openFile(outUri, "*/*")
                                    }
                                } catch (e: Exception) {
                                    runOnUiThread {
                                        running = false
                                        statusText = "خطا: ${formatThrowable(e)}"
                                    }
                                }
                            }
                        }
                    )
                    GlassButton(
                        text = if (running) "لغو" else "بستن",
                        color = AccentErr,
                        modifier = Modifier.weight(0.6f),
                        onClick = {
                            if (running) MediaStudio.cancelActive() else onDismiss()
                        }
                    )
                }
            }
        }
    }

    @Composable
    private fun TorrentPickerDialog(onDismiss: () -> Unit, onStart: () -> Unit) {
        var torrentFile by remember { mutableStateOf<File?>(null) }
        var entries by remember { mutableStateOf<List<TorrentFileEntry>>(emptyList()) }
        val selected = remember { mutableStateMapOf<Int, Boolean>() }
        var status by remember { mutableStateOf("") }

        val picker = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                status = "در حال خواندن ساختار تورنت..."
                scope.launch {
                    try {
                        val f = SecurityAndMirrorUtils.copyTorrentToCache(applicationContext, uri)
                        val list = SecurityAndMirrorUtils.listTorrentFiles(applicationContext, f)
                        runOnUiThread {
                            torrentFile = f
                            entries = list
                            selected.clear()
                            list.forEach { selected[it.index] = true }
                            status = if (list.isEmpty()) "فایلی پیدا نشد" else "${list.size} فایل شناسایی شد"
                        }
                    } catch (e: Exception) {
                        runOnUiThread { status = "خطا: ${formatThrowable(e)}" }
                    }
                }
            }
        }

        ComposeDialog(onDismissRequest = onDismiss) {
            GlassCard {
                Text("انتخاب فایل‌های تورنت (.torrent)", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = AccentCyan)
                Spacer(Modifier.height(8.dp))
                GlassButton("انتخاب فایل .torrent از گوشی", { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth())
                if (status.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(status, fontSize = 11.sp, color = TextMuted)
                }
                if (entries.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    LazyColumn(modifier = Modifier.heightIn(max = 220.dp)) {
                        items(entries.size) { i ->
                            val ent = entries[i]
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = selected[ent.index] == true,
                                    onCheckedChange = { selected[ent.index] = it }
                                )
                                Text(
                                    "${ent.path.substringAfterLast('/')} ${ent.sizeText}",
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassButton("شروع دانلود", {
                        val f = torrentFile ?: return@GlassButton
                        val chosen = entries.filter { selected[it.index] == true }.map { it.index }.joinToString(",")
                        startDownload(
                            JSONObject()
                                .put("url", f.absolutePath)
                                .put("title", f.name)
                                .put("mode", "torrent")
                                .put("select_files", chosen)
                                .put("use_aria2", true)
                        )
                        onStart()
                    }, color = AccentOk, enabled = torrentFile != null, modifier = Modifier.weight(1f))
                    GlassButton("بستن", onDismiss, color = AccentErr, modifier = Modifier.weight(0.6f))
                }
            }
        }
    }

    @Composable
    private fun ModeChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(14.dp))
                .background(if (selected) Color(0x2B38BDF8) else GlassFill)
                .border(1.dp, if (selected) AccentCyan else GlassBorder, RoundedCornerShape(14.dp))
                .clickable { onClick() }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (selected) AccentCyan else TextMuted)
        }
    }

    @Composable
    private fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, fontSize = 12.sp, color = TextPrimary)
            Switch(checked = checked, onCheckedChange = onChange)
        }
    }
}
