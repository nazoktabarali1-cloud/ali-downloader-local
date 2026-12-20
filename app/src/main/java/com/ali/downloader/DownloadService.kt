package com.ali.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.regex.Pattern

object LocalEngine {
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private const val STATE_FILE = "jobs_state.json"
    private const val LOGS_FILE = "app_logs.json"
    private const val MAX_LOGS = 200

    @Volatile
    var isReady = false

    @Volatile
    var stateLoaded = false

    @Volatile
    var ytdlpVersion = ""

    @Volatile
    var maxConcurrent = 2

    @Volatile
    var uiListener: ((String, String) -> Unit)? = null

    val jobs = ConcurrentHashMap<String, JSONObject>()
    val jobRequests = ConcurrentHashMap<String, String>()
    val directProcesses = ConcurrentHashMap<String, Process>()
    val pausedFlags = ConcurrentHashMap<String, Boolean>()
    val cancelledFlags = ConcurrentHashMap<String, Boolean>()
    val logs = CopyOnWriteArrayList<JSONObject>()

    private val stateLock = Any()

    fun emit(event: String, payload: JSONObject) {
        uiListener?.invoke(event, payload.toString())
    }

    fun emitJobs() {
        val arr = JSONArray()
        jobs.values
            .sortedWith(
                compareByDescending<JSONObject> { it.optInt("priority", 2) }
                    .thenByDescending { it.optLong("created_at", 0L) }
            )
            .forEach { arr.put(it) }
        emit(
            "jobs",
            JSONObject()
                .put("jobs", arr)
                .put("max_concurrent", maxConcurrent)
        )
    }

    fun emitLogs() {
        val arr = JSONArray()
        logs.forEach { arr.put(it) }
        emit("logs", JSONObject().put("logs", arr))
    }

    fun getCookieFile(ctx: Context): File = File(ctx.filesDir, "cookies.txt")

    fun getPartialDir(ctx: Context, jobId: String): File =
        File(File(ctx.filesDir, "partial"), "job_$jobId").apply { mkdirs() }

    fun isYoutubeUrl(url: String): Boolean {
        val low = url.lowercase(Locale.US)
        return low.contains("youtube.com") || low.contains("youtu.be") || low.contains("music.youtube")
    }

    fun isMagnetOrTorrent(url: String): Boolean {
        val low = url.trim().lowercase(Locale.US)
        return low.startsWith("magnet:?") || low.substringBefore("?").endsWith(".torrent")
    }

    fun detectCategory(nameOrUrl: String, mode: String): String {
        if (mode == "torrent" || isMagnetOrTorrent(nameOrUrl)) return "torrent"
        if (mode == "audio") return "audio"
        if (mode == "subtitle") return "document"
        if (mode == "gif") return "image"
        if (mode == "video" || mode == "live") return "video"

        val ext = nameOrUrl.substringBefore("?").substringAfterLast('.', "").lowercase(Locale.US)
        return when (ext) {
            "mp4", "mkv", "avi", "mov", "webm", "flv", "wmv", "m4v" -> "video"
            "mp3", "m4a", "opus", "ogg", "wav", "flac", "aac" -> "audio"
            "jpg", "jpeg", "png", "webp", "gif", "bmp", "svg" -> "image"
            "zip", "rar", "7z", "tar", "gz", "bz2", "xz" -> "archive"
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "srt", "vtt", "epub" -> "document"
            "apk", "apks", "xapk", "exe", "msi", "dmg", "iso" -> "apk"
            else -> "other"
        }
    }

    fun loadState(ctx: Context) {
        if (stateLoaded) return
        synchronized(stateLock) {
            if (stateLoaded) return
            val stateFile = File(ctx.filesDir, STATE_FILE)
            if (stateFile.exists()) {
                try {
                    val root = JSONObject(stateFile.readText())
                    maxConcurrent = root.optInt("max_concurrent", 2).coerceIn(1, 5)
                    val jobsArr = root.optJSONArray("jobs") ?: JSONArray()
                    val reqObj = root.optJSONObject("requests") ?: JSONObject()

                    for (i in 0 until jobsArr.length()) {
                        val j = jobsArr.optJSONObject(i) ?: continue
                        val id = j.optString("job_id")
                        if (id.isBlank()) continue
                        val st = j.optString("status")
                        if (st == "downloading" || st == "processing") {
                            j.put("status", "paused")
                            j.put("stage_text", "بازیابی پس از بسته‌شدن برنامه (برای ادامه ▶️ را بزن)")
                            j.put("speed_text", "0 B/s")
                        }
                        if (!j.has("priority")) j.put("priority", 2)
                        if (!j.has("category")) j.put("category", detectCategory(j.optString("title"), j.optString("mode")))
                        jobs[id] = j
                    }

                    val keys = reqObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        jobRequests[k] = reqObj.optString(k)
                    }
                } catch (_: Exception) {
                }
            }

            val logFile = File(ctx.filesDir, LOGS_FILE)
            if (logFile.exists()) {
                try {
                    val arr = JSONArray(logFile.readText())
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { logs.add(it) }
                    }
                } catch (_: Exception) {
                }
            }

            stateLoaded = true
        }
    }

    fun saveState(ctx: Context) {
        synchronized(stateLock) {
            try {
                val jobsArr = JSONArray()
                jobs.values.forEach { jobsArr.put(it) }
                val reqObj = JSONObject()
                jobRequests.forEach { (k, v) -> reqObj.put(k, v) }

                val root = JSONObject().apply {
                    put("max_concurrent", maxConcurrent)
                    put("jobs", jobsArr)
                    put("requests", reqObj)
                }
                val tmp = File(ctx.filesDir, "$STATE_FILE.tmp")
                val target = File(ctx.filesDir, STATE_FILE)
                tmp.writeText(root.toString())
                if (!tmp.renameTo(target)) {
                    target.writeText(root.toString())
                    tmp.delete()
                }
            } catch (_: Exception) {
            }
        }
    }

    fun addLog(ctx: Context, level: String, tag: String, message: String) {
        val entry = JSONObject().apply {
            put("time", System.currentTimeMillis())
            put("level", level)
            put("tag", tag)
            put("msg", message.take(320))
        }
        logs.add(0, entry)
        while (logs.size > MAX_LOGS) {
            logs.removeAt(logs.lastIndex)
        }
        try {
            val arr = JSONArray()
            logs.forEach { arr.put(it) }
            File(ctx.filesDir, LOGS_FILE).writeText(arr.toString())
        } catch (_: Exception) {
        }
        emitLogs()
    }

    fun clearLogs(ctx: Context) {
        logs.clear()
        File(ctx.filesDir, LOGS_FILE).delete()
        emitLogs()
    }

    fun buildLdLibraryPath(ctx: Context): String {
        val paths = linkedSetOf(ctx.applicationInfo.nativeLibraryDir)
        val base = File(ctx.noBackupFilesDir, "youtubedl-android")
        if (base.exists()) {
            base.walkTopDown().maxDepth(5).forEach { f ->
                if (f.isDirectory && (f.name == "lib" || f.name == "libs")) {
                    paths.add(f.absolutePath)
                }
            }
        }
        return paths.joinToString(":")
    }

    fun initEngines(ctx: Context) {
        loadState(ctx.applicationContext)
        if (isReady) return
        synchronized(this) {
            if (isReady) return
            YoutubeDL.getInstance().init(ctx.applicationContext)
            FFmpeg.getInstance().init(ctx.applicationContext)
            Aria2c.getInstance().init(ctx.applicationContext)
            ytdlpVersion = YoutubeDL.getInstance().version(ctx.applicationContext) ?: "ready"
            isReady = true
            addLog(ctx.applicationContext, "info", "ENGINE", "موتورهای محلی آماده شدند (yt-dlp $ytdlpVersion)")
        }
    }
}

class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channelId = "ali_dl_pro_channel"
    private val notifId = 4042
    private val activeJobIds = ConcurrentHashMap.newKeySet<String>()
    private val queueLock = Any()

    private val ytdlpLineRe = Pattern.compile(
        """\[download\]\s+([\d.]+)%\s+of\s+~?\s*([\d.]+\s*[KMGTP]?i?B)(?:\s+at\s+([\d.]+\s*[KMGTP]?i?B/s))?""",
        Pattern.CASE_INSENSITIVE
    )
    private val aria2LineRe = Pattern.compile(
        """\[#[0-9a-f]+\s+([\d.]+[KMGTP]?i?B)/([\d.]+[KMGTP]?i?B)\((\d+)%\).*?DL:([\d.]+[KMGTP]?i?B)""",
        Pattern.CASE_INSENSITIVE
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        LocalEngine.loadState(applicationContext)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        LocalEngine.loadState(applicationContext)
        val action = intent?.action ?: return START_NOT_STICKY

        when (action) {
            ACTION_SET_CONFIG -> {
                val maxC = intent.getIntExtra("max_concurrent", LocalEngine.maxConcurrent).coerceIn(1, 5)
                LocalEngine.maxConcurrent = maxC
                LocalEngine.saveState(applicationContext)
                LocalEngine.addLog(applicationContext, "info", "QUEUE", "حداکثر دانلود همزمان: $maxC")
                LocalEngine.emitJobs()
                processQueue()
            }
            ACTION_PRIORITY -> {
                val jobId = intent.getStringExtra("job_id") ?: return START_NOT_STICKY
                val priority = intent.getIntExtra("priority", 2).coerceIn(1, 3)
                updateJob(jobId, persist = true) { put("priority", priority) }
                LocalEngine.addLog(applicationContext, "info", "QUEUE", "اولویت دانلود $jobId تغییر کرد به $priority")
                processQueue()
            }
            ACTION_PAUSE -> {
                val jobId = intent.getStringExtra("job_id") ?: return START_NOT_STICKY
                pauseJob(jobId)
            }
            ACTION_PAUSE_ALL -> {
                LocalEngine.jobs.values.forEach { j ->
                    val st = j.optString("status")
                    if (st == "downloading" || st == "processing" || st == "queued") {
                        pauseJob(j.optString("job_id"), skipQueueCheck = true)
                    }
                }
                checkStopSelf()
            }
            ACTION_RESUME -> {
                val jobId = intent.getStringExtra("job_id") ?: return START_NOT_STICKY
                if (!LocalEngine.jobRequests.containsKey(jobId)) return START_NOT_STICKY
                LocalEngine.pausedFlags.remove(jobId)
                LocalEngine.cancelledFlags.remove(jobId)
                updateJob(jobId, persist = true) {
                    put("status", "queued")
                    put("stage_text", "در صف انتظار برای ادامه دانلود...")
                    put("error", "")
                }
                processQueue()
            }
            ACTION_RESUME_ALL -> {
                LocalEngine.jobs.values.forEach { j ->
                    val st = j.optString("status")
                    val id = j.optString("job_id")
                    if ((st == "paused" || st == "error") && LocalEngine.jobRequests.containsKey(id)) {
                        LocalEngine.pausedFlags.remove(id)
                        LocalEngine.cancelledFlags.remove(id)
                        updateJob(id, persist = false) {
                            put("status", "queued")
                            put("stage_text", "در صف انتظار...")
                            put("error", "")
                        }
                    }
                }
                LocalEngine.saveState(applicationContext)
                processQueue()
            }
            ACTION_CANCEL -> {
                val jobId = intent.getStringExtra("job_id") ?: return START_NOT_STICKY
                cancelJob(jobId)
            }
            ACTION_CLEAR_DONE -> {
                val toRemove = LocalEngine.jobs.values
                    .filter { it.optString("status") in listOf("completed", "cancelled") }
                    .map { it.optString("job_id") }
                toRemove.forEach { id ->
                    LocalEngine.jobs.remove(id)
                    LocalEngine.jobRequests.remove(id)
                    LocalEngine.getPartialDir(applicationContext, id).deleteRecursively()
                }
                LocalEngine.saveState(applicationContext)
                LocalEngine.emitJobs()
                checkStopSelf()
            }
            ACTION_START -> {
                val payloadStr = intent.getStringExtra("payload") ?: return START_NOT_STICKY
                val req = JSONObject(payloadStr)
                val jobId = UUID.randomUUID().toString().substring(0, 10)
                val url = req.optString("url", "").trim()
                val rawMode = req.optString("mode", "video")
                val mode = if (LocalEngine.isMagnetOrTorrent(url)) "torrent" else rawMode
                val customName = req.optString("custom_name", "").trim()
                val priority = req.optInt("priority", 2).coerceIn(1, 3)
                val title = customName.ifBlank {
                    req.optString("title", "").ifBlank {
                        Uri.parse(url).lastPathSegment?.takeIf { it.isNotBlank() } ?: url.take(48)
                    }
                }
                val useAria2 = req.optBoolean("use_aria2", true)
                val category = LocalEngine.detectCategory(title.ifBlank { url }, mode)

                val engineLabel = when (mode) {
                    "torrent" -> "aria2c Torrent"
                    "live" -> "yt-dlp Live"
                    "direct" -> "aria2c / Direct"
                    "subtitle" -> "Subtitle SRT"
                    "gif" -> "FFmpeg GIF"
                    else -> if (useAria2) "yt-dlp + aria2c" else "yt-dlp"
                }

                val job = JSONObject().apply {
                    put("job_id", jobId)
                    put("url", url)
                    put("title", title)
                    put("mode", mode)
                    put("category", category)
                    put("priority", priority)
                    put("engine", engineLabel)
                    put("status", "queued")
                    put("stage_text", "در صف دانلود...")
                    put("percent", 0.0)
                    put("downloaded_text", "0 B")
                    put("total_text", "در حال بررسی...")
                    put("speed_text", "--")
                    put("eta_text", "--")
                    put("error", "")
                    put("saved_uri", "")
                    put("saved_name", "")
                    put("mime_type", "")
                    put("created_at", System.currentTimeMillis())
                }
                LocalEngine.jobs[jobId] = job
                LocalEngine.jobRequests[jobId] = payloadStr
                LocalEngine.pausedFlags.remove(jobId)
                LocalEngine.cancelledFlags.remove(jobId)
                LocalEngine.saveState(applicationContext)
                LocalEngine.addLog(applicationContext, "info", "QUEUE", "اضافه شد به صف: $title")
                LocalEngine.emitJobs()

                processQueue()
            }
        }
        return START_NOT_STICKY
    }

    private fun processQueue() {
        val toLaunch = mutableListOf<Pair<String, JSONObject>>()
        synchronized(queueLock) {
            val available = (LocalEngine.maxConcurrent - activeJobIds.size).coerceAtLeast(0)
            if (available == 0) return

            val nextJobs = LocalEngine.jobs.values
                .filter { it.optString("status") == "queued" && !activeJobIds.contains(it.optString("job_id")) }
                .sortedWith(
                    compareByDescending<JSONObject> { it.optInt("priority", 2) }
                        .thenBy { it.optLong("created_at", 0L) }
                )
                .take(available)

            for (j in nextJobs) {
                val id = j.optString("job_id")
                val payload = LocalEngine.jobRequests[id] ?: continue
                activeJobIds.add(id)
                synchronized(j) {
                    j.put("status", "downloading")
                    j.put("stage_text", "در حال آماده‌سازی موتور...")
                    j.put("error", "")
                }
                toLaunch.add(id to JSONObject(payload))
            }
        }

        if (toLaunch.isNotEmpty()) {
            LocalEngine.saveState(applicationContext)
            LocalEngine.emitJobs()
            val firstId = toLaunch.first().first
            val firstTitle = LocalEngine.jobs[firstId]?.optString("title") ?: "دانلود"
            startForegroundCompat(buildNotification(firstId, firstTitle, "شروع دانلود...", 0, true, isPaused = false))
            toLaunch.forEach { (id, req) -> launchJobExecution(id, req) }
        } else {
            checkStopSelf()
        }
    }

    private fun launchJobExecution(jobId: String, req: JSONObject) {
        scope.launch {
            val url = req.optString("url", "").trim()
            val rawMode = req.optString("mode", "video")
            val mode = if (LocalEngine.isMagnetOrTorrent(url)) "torrent" else rawMode
            try {
                LocalEngine.initEngines(applicationContext)
                when (mode) {
                    "torrent" -> runTorrentJob(jobId, req)
                    "live" -> runLiveStreamJob(jobId, req)
                    "direct" -> runDirectJob(jobId, req)
                    "subtitle" -> runSubtitleJob(jobId, req)
                    else -> runYtDlpJob(jobId, req)
                }
            } catch (e: Exception) {
                val isPaused = LocalEngine.pausedFlags[jobId] == true
                val isCancelled = LocalEngine.cancelledFlags[jobId] == true
                if (!isPaused && !isCancelled) {
                    val errText = (e.message ?: "خطای ناشناخته").take(280)
                    updateJob(jobId, persist = true) {
                        put("status", "error")
                        put("stage_text", "خطا در دانلود")
                        put("error", errText)
                    }
                    LocalEngine.addLog(applicationContext, "error", "DOWNLOAD", "خطا در $jobId: $errText")
                }
            } finally {
                activeJobIds.remove(jobId)
                val isPaused = LocalEngine.pausedFlags[jobId] == true
                if (!isPaused) {
                    val status = LocalEngine.jobs[jobId]?.optString("status")
                    if (status == "completed" || status == "cancelled") {
                        LocalEngine.getPartialDir(applicationContext, jobId).deleteRecursively()
                    }
                }
                LocalEngine.saveState(applicationContext)
                processQueue()
            }
        }
    }

    // ====================== دانلود تورنت و Magnet با aria2c ======================
    private fun runTorrentJob(jobId: String, req: JSONObject) {
        val url = req.optString("url").trim()
        val workDir = LocalEngine.getPartialDir(applicationContext, jobId)
        val ariaBin = File(applicationInfo.nativeLibraryDir, "libaria2c.so")
        if (!ariaBin.exists()) {
            throw IOException("موتور aria2c برای دانلود تورنت در دسترس نیست.")
        }

        val cfg = AppConfigStore.load(applicationContext)
        updateJob(jobId, persist = true) {
            put("stage_text", "در حال اتصال به DHT و دریافت فهرست تورنت...")
        }

        val cmd = mutableListOf(
            ariaBin.absolutePath,
            "--seed-time=0",
            "--enable-dht=true",
            "--enable-peer-exchange=true",
            "--bt-enable-lpd=true",
            "--continue=true",
            "--file-allocation=none",
            "--summary-interval=1",
            "--console-log-level=notice",
            "--follow-torrent=true",
            "--bt-stop-timeout=300",
            "--dir=${workDir.absolutePath}"
        )
        if (cfg.proxyUrl().isNotBlank()) {
            cmd.add("--all-proxy=${cfg.proxyUrl()}")
        }
        if (cfg.speedLimitArg().isNotBlank()) {
            cmd.add("--max-download-limit=${cfg.speedLimitArg()}")
        }
        val selectFiles = req.optString("select_files", "").trim()
        if (selectFiles.isNotBlank()) {
            cmd.add("--select-file=$selectFiles")
        }
        cmd.add(url)

        val pb = ProcessBuilder(cmd)
        pb.environment()["LD_LIBRARY_PATH"] = LocalEngine.buildLdLibraryPath(applicationContext)
        pb.redirectErrorStream(true)
        val proc = pb.start()
        LocalEngine.directProcesses[jobId] = proc

        BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
            var line: String?
            while (br.readLine().also { line = it } != null) {
                if (LocalEngine.pausedFlags[jobId] == true || LocalEngine.cancelledFlags[jobId] == true) break
                val ln = line ?: continue
                val m = aria2LineRe.matcher(ln)
                if (m.find()) {
                    val dl = m.group(1) ?: "0 B"
                    val tot = m.group(2) ?: "--"
                    val pct = (m.group(3) ?: "0").toDoubleOrNull() ?: 0.0
                    val spd = (m.group(4) ?: "0 B") + "/s"
                    updateJob(jobId) {
                        put("percent", pct.coerceIn(0.0, 99.5))
                        put("downloaded_text", dl)
                        put("total_text", tot)
                        put("speed_text", spd)
                        put("stage_text", "در حال دانلود تورنت با aria2c...")
                    }
                    updateNotification(
                        jobId,
                        LocalEngine.jobs[jobId]?.optString("title") ?: "دانلود تورنت",
                        "$dl از $tot • $spd",
                        pct.toInt(),
                        false,
                        isPaused = false
                    )
                }
            }
        }

        val rc = proc.waitFor()
        LocalEngine.directProcesses.remove(jobId)
        if (LocalEngine.pausedFlags[jobId] == true || LocalEngine.cancelledFlags[jobId] == true) return
        if (rc != 0) throw IOException("دانلود تورنت با خطای aria2c (کد $rc) متوقف شد.")

        val outFiles = workDir.walkTopDown()
            .filter { it.isFile && !it.name.endsWith(".aria2") && !it.name.endsWith(".torrent") }
            .toList()
        if (outFiles.isEmpty()) throw IOException("فایلی در پوشه خروجی تورنت پیدا نشد.")

        val mainFile = outFiles.maxByOrNull { it.length() }!!
        outFiles.filter { it != mainFile }.forEach { extra ->
            saveSingleFileToDownloads(extra, extra.name, "torrent")
        }
        finalizeFileToDownloads(jobId, mainFile, req.optString("custom_name", ""))
    }

    // ====================== ضبط استریم زنده (Live Stream Recorder) ======================
    private fun runLiveStreamJob(jobId: String, req: JSONObject) {
        val url = req.optString("url")
        val customName = req.optString("custom_name", "").trim()
        val fromStart = req.optBoolean("live_from_start", false)
        val workDir = LocalEngine.getPartialDir(applicationContext, jobId)
        val cfg = AppConfigStore.load(applicationContext)

        val ytReq = YoutubeDLRequest(url)
        ytReq.addOption("--no-playlist")
        ytReq.addOption("--hls-use-mpegts")
        ytReq.addOption("--newline")
        ytReq.addOption("--no-colors")
        ytReq.addOption("--user-agent", cfg.userAgent)
        if (cfg.proxyUrl().isNotBlank()) ytReq.addOption("--proxy", cfg.proxyUrl())
        if (!cfg.verifySsl) ytReq.addOption("--no-check-certificates")
        if (fromStart) ytReq.addOption("--live-from-start")
        ytReq.addOption("-o", File(workDir, "%(title).70s_live.%(ext)s").absolutePath)
        applyAuthAndClient(ytReq, url, req.optString("yt_client", ""))

        updateJob(jobId, persist = true) {
            put("stage_text", "در حال ضبط استریم زنده... (برای اتمام روی توقف بزن)")
        }

        try {
            YoutubeDL.getInstance().execute(ytReq, jobId) { _, _, line ->
                val safe = line ?: ""
                if (safe.contains("time=") || safe.contains("[download]")) {
                    updateJob(jobId) {
                        put("stage_text", "در حال ضبط زنده...")
                        put("speed_text", safe.takeLast(24))
                    }
                }
            }
        } catch (_: Exception) {
        }

        val outFile = workDir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && !it.name.endsWith(".ytdl") }
            ?.maxByOrNull { it.length() }
            ?: throw IOException("فایلی از استریم زنده ضبط نشد.")

        finalizeFileToDownloads(jobId, outFile, customName)
    }

    // ====================== دانلود فایل مستقیم (aria2c + پشتیبان بومی Resumable) ======================
    private fun runDirectJob(jobId: String, req: JSONObject) {
        val url = req.optString("url")
        val customName = req.optString("custom_name", "").trim()
        val workDir = LocalEngine.getPartialDir(applicationContext, jobId)
        val ariaBin = File(applicationInfo.nativeLibraryDir, "libaria2c.so")

        if (ariaBin.exists() && req.optBoolean("use_aria2", true)) {
            val ariaOk = tryAria2Direct(jobId, url, customName, workDir, ariaBin)
            if (ariaOk || LocalEngine.pausedFlags[jobId] == true || LocalEngine.cancelledFlags[jobId] == true) {
                return
            }
        }
        runNativeDirect(jobId, url, customName, workDir)
    }

    private fun tryAria2Direct(
        jobId: String,
        url: String,
        customName: String,
        workDir: File,
        ariaBin: File
    ): Boolean {
        var receivedProgress = false
        try {
            val cfg = AppConfigStore.load(applicationContext)
            val conns = cfg.connections.coerceIn(1, 16).toString()
            updateJob(jobId) { put("stage_text", "در حال دانلود $conns کاناله با aria2c...") }

            val cmd = mutableListOf(
                ariaBin.absolutePath,
                "-x", conns, "-s", conns, "-k", "1M",
                "--continue=true",
                "--file-allocation=none",
                "--summary-interval=1",
                "--console-log-level=notice",
                "--allow-overwrite=true",
                "--auto-file-renaming=false",
                "--user-agent=${cfg.userAgent}",
                "--dir=${workDir.absolutePath}"
            )
            if (cfg.proxyUrl().isNotBlank()) {
                cmd.add("--all-proxy=${cfg.proxyUrl()}")
            }
            if (cfg.speedLimitArg().isNotBlank()) {
                cmd.add("--max-download-limit=${cfg.speedLimitArg()}")
            }
            if (!cfg.verifySsl) {
                cmd.add("--check-certificate=false")
            }
            if (cfg.authUser.isNotBlank()) {
                cmd.add("--http-user=${cfg.authUser}")
                cmd.add("--http-passwd=${cfg.authPass}")
            }
            if (customName.isNotBlank()) {
                cmd.add("-o")
                cmd.add(sanitizeName(customName))
            }
            cmd.add(url)

            val pb = ProcessBuilder(cmd)
            pb.environment()["LD_LIBRARY_PATH"] = LocalEngine.buildLdLibraryPath(applicationContext)
            pb.redirectErrorStream(true)
            val proc = pb.start()
            LocalEngine.directProcesses[jobId] = proc

            BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                var line: String?
                while (br.readLine().also { line = it } != null) {
                    if (LocalEngine.pausedFlags[jobId] == true || LocalEngine.cancelledFlags[jobId] == true) break
                    val ln = line ?: continue
                    val m = aria2LineRe.matcher(ln)
                    if (m.find()) {
                        receivedProgress = true
                        val dl = m.group(1) ?: "0 B"
                        val tot = m.group(2) ?: "--"
                        val pct = (m.group(3) ?: "0").toDoubleOrNull() ?: 0.0
                        val spd = (m.group(4) ?: "0 B") + "/s"
                        updateJob(jobId) {
                            put("percent", pct.coerceIn(0.0, 99.5))
                            put("downloaded_text", dl)
                            put("total_text", tot)
                            put("speed_text", spd)
                            put("stage_text", "در حال دانلود چندکاناله با aria2c...")
                        }
                        updateNotification(
                            jobId,
                            LocalEngine.jobs[jobId]?.optString("title") ?: "دانلود مستقیم",
                            "$dl از $tot • $spd",
                            pct.toInt(),
                            false,
                            isPaused = false
                        )
                    }
                }
            }
            val rc = proc.waitFor()
            LocalEngine.directProcesses.remove(jobId)

            if (LocalEngine.pausedFlags[jobId] == true || LocalEngine.cancelledFlags[jobId] == true) {
                return true
            }
            if (rc != 0) {
                if (!receivedProgress) return false
                throw IOException("خطای aria2c (کد $rc)")
            }

            val outFile = workDir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".aria2") }
                ?.maxByOrNull { it.length() }
                ?: return false

            finalizeFileToDownloads(jobId, outFile, customName)
            return true
        } catch (e: Exception) {
            LocalEngine.directProcesses.remove(jobId)
            if (!receivedProgress) return false
            throw e
        }
    }

    private fun runNativeDirect(jobId: String, urlStr: String, customName: String, workDir: File) {
        updateJob(jobId, persist = true) {
            put("engine", "Native HTTP")
            put("stage_text", "در حال دانلود مستقیم با موتور بومی...")
        }

        val existing = workDir.listFiles()?.firstOrNull { it.isFile && !it.name.endsWith(".aria2") }
        val existingLen = existing?.length() ?: 0L

        val cfg = AppConfigStore.load(applicationContext)
        val conn = (URL(urlStr).openConnection(cfg.toJavaProxy()) as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20000
            readTimeout = 30000
            setRequestProperty("User-Agent", cfg.userAgent)
            if (cfg.authUser.isNotBlank()) {
                val raw = "${cfg.authUser}:${cfg.authPass}".toByteArray()
                val token = Base64.encodeToString(raw, Base64.NO_WRAP)
                setRequestProperty("Authorization", "Basic $token")
            }
            if (existingLen > 0) {
                setRequestProperty("Range", "bytes=$existingLen-")
            }
        }
        conn.connect()

        val code = conn.responseCode
        if (code >= 400) {
            throw IOException("سرور فایل خطای HTTP $code برگرداند.")
        }

        val isResume = (code == HttpURLConnection.HTTP_PARTIAL && existing != null)
        val contentLen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) conn.contentLengthLong else conn.contentLength.toLong()
        val totalBytes = if (contentLen > 0) (if (isResume) existingLen + contentLen else contentLen) else 0L

        val cd = conn.getHeaderField("Content-Disposition") ?: ""
        val cdName = extractFilenameFromHeader(cd)
        val urlName = Uri.parse(conn.url.toString()).lastPathSegment?.substringBefore("?")
        val fileName = sanitizeName(
            customName.ifBlank { cdName.ifBlank { urlName ?: "download_${jobId}.bin" } }
        )
        val outFile = if (isResume && existing != null) existing else File(workDir, fileName)

        var downloaded = if (isResume) existingLen else 0L
        var lastEmit = System.currentTimeMillis()
        var lastBytes = downloaded

        conn.inputStream.use { inp ->
            FileOutputStream(outFile, isResume).use { out ->
                val buf = ByteArray(32 * 1024)
                var read: Int
                while (inp.read(buf).also { read = it } != -1) {
                    if (LocalEngine.pausedFlags[jobId] == true || LocalEngine.cancelledFlags[jobId] == true) {
                        conn.disconnect()
                        return
                    }
                    out.write(buf, 0, read)
                    downloaded += read

                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 600) {
                        val dt = (now - lastEmit).coerceAtLeast(1)
                        val spd = ((downloaded - lastBytes) * 1000L) / dt
                        val pct = if (totalBytes > 0) (downloaded * 100.0 / totalBytes) else 0.0
                        val eta = if (spd > 0 && totalBytes > downloaded) (totalBytes - downloaded) / spd else -1L
                        updateJob(jobId) {
                            put("percent", pct.coerceIn(0.0, 99.5))
                            put("downloaded_text", formatBytes(downloaded))
                            put("total_text", if (totalBytes > 0) formatBytes(totalBytes) else "نامشخص")
                            put("speed_text", "${formatBytes(spd)}/s")
                            put("eta_text", formatEta(eta))
                        }
                        updateNotification(
                            jobId,
                            LocalEngine.jobs[jobId]?.optString("title") ?: fileName,
                            "${formatBytes(downloaded)} • ${formatBytes(spd)}/s",
                            pct.toInt(),
                            totalBytes <= 0,
                            isPaused = false
                        )
                        lastEmit = now
                        lastBytes = downloaded
                    }
                }
            }
        }
        conn.disconnect()
        finalizeFileToDownloads(jobId, outFile, customName)
    }

    // ====================== دانلود زیرنویس SRT ======================
    private fun runSubtitleJob(jobId: String, req: JSONObject) {
        val url = req.optString("url")
        val lang = req.optString("sub_lang", "fa").ifBlank { "fa" }
        val workDir = LocalEngine.getPartialDir(applicationContext, jobId)
        val cfg = AppConfigStore.load(applicationContext)
        val ytReq = YoutubeDLRequest(url)
        ytReq.addOption("--no-playlist")
        ytReq.addOption("--skip-download")
        ytReq.addOption("--write-subs")
        ytReq.addOption("--write-auto-subs")
        ytReq.addOption("--sub-langs", "$lang,$lang-orig,en")
        ytReq.addOption("--convert-subs", "srt")
        ytReq.addOption("--user-agent", cfg.userAgent)
        if (cfg.proxyUrl().isNotBlank()) ytReq.addOption("--proxy", cfg.proxyUrl())
        if (!cfg.verifySsl) ytReq.addOption("--no-check-certificates")
        ytReq.addOption("-o", File(workDir, "%(title).80s.%(ext)s").absolutePath)
        applyAuthAndClient(ytReq, url, req.optString("yt_client", ""))

        updateJob(jobId) { put("stage_text", "در حال دریافت و تبدیل زیرنویس ($lang)...") }
        YoutubeDL.getInstance().execute(ytReq, jobId) { _, _, _ -> }

        val subFile = workDir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".srt") || it.name.endsWith(".vtt")) }
            ?.sortedBy { if (it.name.contains(".$lang.")) 0 else 1 }
            ?.firstOrNull()
            ?: throw IOException("زیرنویسی برای زبان انتخابی پیدا نشد.")

        finalizeFileToDownloads(jobId, subFile, req.optString("custom_name", ""))
    }

    // ====================== دانلود ویدیو / صدا / GIF با yt-dlp + FFmpeg ======================
    private fun runYtDlpJob(jobId: String, req: JSONObject) {
        val url = req.optString("url")
        val mode = req.optString("mode", "video")
        val formatId = req.optString("format_id", "")
        val quality = req.optString("quality", "720")
        val audioFmt = req.optString("audio_format", "mp3")
        val audioBit = req.optString("audio_bitrate", "192")
        val clipStart = req.optString("clip_start", "").trim()
        val clipEnd = req.optString("clip_end", "").trim()
        val sponsorBlock = req.optBoolean("sponsorblock", false)
        val compressCrf = req.optInt("compress_crf", 0)
        val muteAudio = req.optBoolean("mute_audio", false)
        val speed = req.optDouble("speed", 1.0)
        val customName = req.optString("custom_name", "").trim()
        val preferredClient = req.optString("yt_client", "")
        val hasClip = clipStart.isNotEmpty() || clipEnd.isNotEmpty()
        val useAria2 = req.optBoolean("use_aria2", true) && !hasClip && mode != "gif"

        val cfg = AppConfigStore.load(applicationContext)
        val workDir = LocalEngine.getPartialDir(applicationContext, jobId)
        val clientAttempts = buildClientAttempts(url, preferredClient)
        var lastError: Exception? = null

        for ((idx, clientMode) in clientAttempts.withIndex()) {
            if (LocalEngine.pausedFlags[jobId] == true || LocalEngine.cancelledFlags[jobId] == true) return
            try {
                if (idx > 0) {
                    updateJob(jobId) { put("stage_text", "تلاش با مسیر جایگزین ($clientMode)...") }
                }
                val ytReq = YoutubeDLRequest(url)
                ytReq.addOption("--no-playlist")
                ytReq.addOption("--continue")
                ytReq.addOption("--newline")
                ytReq.addOption("--no-colors")
                ytReq.addOption("--retries", "5")
                ytReq.addOption("-o", File(workDir, "%(title).80s.%(ext)s").absolutePath)
                applyAuthAndClient(ytReq, url, clientMode)

                ytReq.addOption("--user-agent", cfg.userAgent)
                if (cfg.proxyUrl().isNotBlank()) {
                    ytReq.addOption("--proxy", cfg.proxyUrl())
                }
                if (!cfg.verifySsl) {
                    ytReq.addOption("--no-check-certificates")
                }
                if (cfg.speedLimitArg().isNotBlank()) {
                    ytReq.addOption("--limit-rate", cfg.speedLimitArg())
                }
                if (cfg.authUser.isNotBlank()) {
                    ytReq.addOption("--username", cfg.authUser)
                    ytReq.addOption("--password", cfg.authPass)
                }

                when (mode) {
                    "audio" -> {
                        ytReq.addOption("-f", "bestaudio/best")
                        ytReq.addOption("-x")
                        ytReq.addOption("--audio-format", audioFmt)
                        ytReq.addOption("--audio-quality", "${audioBit}K")
                        ytReq.addOption("--add-metadata")
                        if (audioFmt == "mp3" || audioFmt == "m4a") {
                            ytReq.addOption("--embed-thumbnail")
                        }
                    }
                    "gif" -> {
                        ytReq.addOption("-f", "bestvideo[height<=480][ext=mp4]+bestaudio/best[height<=480]/best")
                        ytReq.addOption("--recode-video", "gif")
                        val gifArgs = if (hasClip) {
                            "-vf fps=12,scale=480:-1:flags=lanczos"
                        } else {
                            "-t 12 -vf fps=12,scale=480:-1:flags=lanczos"
                        }
                        ytReq.addOption("--postprocessor-args", "VideoConvertor+ffmpeg_o:$gifArgs")
                    }
                    else -> {
                        if (formatId.isNotBlank() && formatId != "best") {
                            ytReq.addOption("-f", "$formatId+bestaudio[ext=m4a]/$formatId+bestaudio/$formatId/best")
                        } else if (quality.isNotBlank() && quality.all { it.isDigit() }) {
                            ytReq.addOption(
                                "-f",
                                "bestvideo[height<=$quality][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=$quality]+bestaudio/best[height<=$quality]/best"
                            )
                        } else {
                            ytReq.addOption("-f", "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best")
                        }
                        ytReq.addOption("--merge-output-format", "mp4")

                        val needsEdit = compressCrf > 0 || muteAudio || kotlin.math.abs(speed - 1.0) > 0.02
                        if (needsEdit) {
                            ytReq.addOption("--recode-video", "mp4")
                            val ff = mutableListOf<String>()
                            val crf = if (compressCrf in listOf(24, 28, 32)) compressCrf else 24
                            if (kotlin.math.abs(speed - 1.0) > 0.02) {
                                val pts = String.format(Locale.US, "%.4f", 1.0 / speed)
                                ff.add("-vf setpts=${pts}*PTS")
                            }
                            ff.add("-c:v libx264 -preset veryfast -crf $crf")
                            if (muteAudio) {
                                ff.add("-an")
                            } else {
                                if (kotlin.math.abs(speed - 1.0) > 0.02) {
                                    ff.add("-af atempo=${String.format(Locale.US, "%.2f", speed)}")
                                }
                                ff.add("-c:a aac -b:a 128k")
                            }
                            ytReq.addOption("--postprocessor-args", "VideoConvertor+ffmpeg_o:${ff.joinToString(" ")}")
                        }
                    }
                }

                if (hasClip) {
                    val section = "*${clipStart.ifBlank { "0" }}-${clipEnd.ifBlank { "inf" }}"
                    ytReq.addOption("--download-sections", section)
                    ytReq.addOption("--force-keyframes-at-cuts")
                }

                if (sponsorBlock) {
                    ytReq.addOption("--sponsorblock-remove", "sponsor,selfpromo,intro,outro")
                }

                if (useAria2) {
                    val conns = cfg.connections.coerceIn(1, 16)
                    val ariaArgs = buildString {
                        append("aria2c:--continue=true --summary-interval=1 -x $conns -s $conns -k 1M --file-allocation=none")
                        if (cfg.speedLimitArg().isNotBlank()) append(" --max-download-limit=${cfg.speedLimitArg()}")
                        if (cfg.proxyUrl().isNotBlank()) append(" --all-proxy=${cfg.proxyUrl()}")
                        if (!cfg.verifySsl) append(" --check-certificate=false")
                    }
                    ytReq.addOption("--downloader", "libaria2c.so")
                    ytReq.addOption("--external-downloader-args", ariaArgs)
                }

                updateJob(jobId) {
                    put("stage_text", if (useAria2) "در حال دانلود چندکاناله با aria2c..." else "در حال دانلود روی گوشی...")
                }

                YoutubeDL.getInstance().execute(ytReq, jobId) { progress, etaInSeconds, line ->
                    if (LocalEngine.pausedFlags[jobId] == true || LocalEngine.cancelledFlags[jobId] == true) return@execute
                    val safeLine = line ?: ""
                    val am = aria2LineRe.matcher(safeLine)
                    val ym = ytdlpLineRe.matcher(safeLine)

                    when {
                        am.find() -> {
                            val dl = am.group(1) ?: "0 B"
                            val tot = am.group(2) ?: "--"
                            val pct = (am.group(3) ?: "0").toDoubleOrNull() ?: 0.0
                            val spd = (am.group(4) ?: "0 B") + "/s"
                            updateJob(jobId) {
                                put("percent", pct.coerceIn(0.0, 99.5))
                                put("downloaded_text", dl)
                                put("total_text", tot)
                                put("speed_text", spd)
                                put("stage_text", "در حال دانلود با aria2c روی گوشی...")
                            }
                            updateNotification(
                                jobId,
                                LocalEngine.jobs[jobId]?.optString("title") ?: "دانلود",
                                "$dl از $tot ($spd)",
                                pct.toInt(),
                                false,
                                isPaused = false
                            )
                        }
                        ym.find() -> {
                            val pct = (ym.group(1) ?: "0").toDoubleOrNull() ?: progress.toDouble()
                            val tot = ym.group(2) ?: "--"
                            val spd = ym.group(3) ?: "--"
                            updateJob(jobId) {
                                put("percent", pct.coerceIn(0.0, 99.5))
                                put("total_text", tot)
                                put("downloaded_text", "${pct.toInt()}٪ از $tot")
                                put("speed_text", spd)
                                put("eta_text", formatEta(etaInSeconds))
                                put("stage_text", "در حال دانلود روی گوشی...")
                            }
                            updateNotification(
                                jobId,
                                LocalEngine.jobs[jobId]?.optString("title") ?: "دانلود",
                                "${pct.toInt()}٪ از $tot • $spd",
                                pct.toInt(),
                                false,
                                isPaused = false
                            )
                        }
                        safeLine.contains("[Merger]") || safeLine.contains("[ExtractAudio]") ||
                            safeLine.contains("[VideoConvertor]") || safeLine.contains("[SponsorBlock]") -> {
                            updateJob(jobId) {
                                put("status", "processing")
                                put("stage_text", "در حال ادغام و پردازش (FFmpeg)...")
                                put("speed_text", "--")
                            }
                            updateNotification(
                                jobId,
                                LocalEngine.jobs[jobId]?.optString("title") ?: "پردازش",
                                "در حال پردازش با FFmpeg...",
                                99,
                                true,
                                isPaused = false
                            )
                        }
                        progress >= 0f -> {
                            updateJob(jobId) {
                                put("percent", progress.toDouble().coerceIn(0.0, 99.5))
                                put("eta_text", formatEta(etaInSeconds))
                            }
                        }
                    }
                }

                if (LocalEngine.pausedFlags[jobId] == true || LocalEngine.cancelledFlags[jobId] == true) return

                val outFile = workDir.listFiles()
                    ?.filter {
                        it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") &&
                            !it.name.endsWith(".aria2") && !it.name.endsWith(".webp") && !it.name.endsWith(".jpg")
                    }
                    ?.maxByOrNull { it.length() }
                    ?: workDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }?.maxByOrNull { it.length() }
                    ?: throw IOException("فایل خروجی پس از دانلود پیدا نشد.")

                finalizeFileToDownloads(jobId, outFile, customName)
                return
            } catch (e: Exception) {
                if (LocalEngine.pausedFlags[jobId] == true || LocalEngine.cancelledFlags[jobId] == true) return
                lastError = e
                val msg = (e.message ?: "").lowercase(Locale.US)
                val retryable = msg.contains("sign in") || msg.contains("bot") || msg.contains("403") || msg.contains("format")
                if (!retryable) throw e
            }
        }
        throw lastError ?: IOException("دانلود با خطا مواجه شد.")
    }

    private fun buildClientAttempts(url: String, preferred: String): List<String> {
        val list = mutableListOf<String>()
        if (preferred.isNotBlank()) list.add(preferred)
        if (LocalEngine.isYoutubeUrl(url)) {
            val hasCk = LocalEngine.getCookieFile(applicationContext).let { it.exists() && it.length() > 10 }
            if (hasCk) list.add("cookies")
            list.add("android_vr")
            list.add("tv_embedded")
            list.add("ios")
            list.add("default")
        } else {
            val hasCk = LocalEngine.getCookieFile(applicationContext).let { it.exists() && it.length() > 10 }
            if (hasCk) list.add("cookies")
            list.add("default")
        }
        return list.distinct()
    }

    private fun applyAuthAndClient(ytReq: YoutubeDLRequest, url: String, mode: String) {
        val ck = LocalEngine.getCookieFile(applicationContext)
        when (mode) {
            "cookies" -> {
                if (ck.exists() && ck.length() > 10) ytReq.addOption("--cookies", ck.absolutePath)
            }
            "android_vr" -> ytReq.addOption("--extractor-args", "youtube:player_client=android_vr")
            "tv_embedded" -> ytReq.addOption("--extractor-args", "youtube:player_client=tv_embedded")
            "ios" -> ytReq.addOption("--extractor-args", "youtube:player_client=ios")
            else -> {
                if (!LocalEngine.isYoutubeUrl(url) && ck.exists() && ck.length() > 10) {
                    ytReq.addOption("--cookies", ck.absolutePath)
                }
            }
        }
    }

    private fun finalizeFileToDownloads(jobId: String, srcFile: File, customName: String) {
        val origExt = srcFile.extension.lowercase(Locale.US)
        val rawName = if (customName.isNotBlank()) {
            if (customName.contains(".")) customName else if (origExt.isNotBlank()) "$customName.$origExt" else customName
        } else {
            srcFile.name
        }
        val cleanName = sanitizeName(rawName)
        val ext = File(cleanName).extension.lowercase(Locale.US)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val sizeStr = formatBytes(srcFile.length())
        val category = LocalEngine.detectCategory(cleanName, LocalEngine.jobs[jobId]?.optString("mode") ?: "direct")
        val cfg = AppConfigStore.load(applicationContext)
        val subFolder = if (cfg.autoCategorize) "/${StorageUtils.getCategoryFolderName(category)}" else ""
        val relativePath = Environment.DIRECTORY_DOWNLOADS + "/AliDownloader" + subFolder

        updateJob(jobId) { put("stage_text", "در حال ذخیره در $relativePath...") }

        val savedUri: String
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, cleanName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("امکان ایجاد فایل در Downloads وجود نداشت.")
            contentResolver.openOutputStream(uri)?.use { out ->
                srcFile.inputStream().use { inp -> inp.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            savedUri = uri.toString()
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "AliDownloader$subFolder"
            ).apply { mkdirs() }
            val dst = File(dir, cleanName)
            srcFile.copyTo(dst, overwrite = true)
            MediaScannerConnection.scanFile(this, arrayOf(dst.absolutePath), arrayOf(mime), null)
            savedUri = Uri.fromFile(dst).toString()
        }

        updateJob(jobId, persist = true) {
            put("status", "completed")
            put("category", category)
            put("stage_text", "ذخیره شد در $relativePath")
            put("percent", 100.0)
            put("downloaded_text", sizeStr)
            put("total_text", sizeStr)
            put("speed_text", "تکمیل شد")
            put("eta_text", "00:00")
            put("saved_uri", savedUri)
            put("saved_name", cleanName)
            put("mime_type", mime)
        }
        LocalEngine.addLog(applicationContext, "info", "DONE", "تکمیل و ذخیره شد: $cleanName ($sizeStr)")

        LocalEngine.emit(
            "download_saved",
            JSONObject().apply {
                put("name", cleanName)
                put("size", sizeStr)
                put("uri", savedUri)
                put("mime", mime)
                put("category", category)
                put("time", System.currentTimeMillis())
            }
        )
    }

    private fun saveSingleFileToDownloads(srcFile: File, rawName: String, category: String) {
        val cfg = AppConfigStore.load(applicationContext)
        val subFolder = if (cfg.autoCategorize) "/${StorageUtils.getCategoryFolderName(category)}" else ""
        val cleanName = sanitizeName(rawName)
        val ext = File(cleanName).extension.lowercase(Locale.US)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, cleanName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AliDownloader" + subFolder)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            contentResolver.openOutputStream(uri)?.use { out ->
                srcFile.inputStream().use { inp -> inp.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "AliDownloader$subFolder"
            ).apply { mkdirs() }
            val dst = File(dir, cleanName)
            srcFile.copyTo(dst, overwrite = true)
            MediaScannerConnection.scanFile(this, arrayOf(dst.absolutePath), arrayOf(mime), null)
        }
    }

    private fun pauseJob(jobId: String, skipQueueCheck: Boolean = false) {
        LocalEngine.pausedFlags[jobId] = true
        updateJob(jobId, persist = true) {
            put("status", "paused")
            put("stage_text", "متوقف شده (برای ادامه بزن روی ▶️)")
            put("speed_text", "0 B/s")
        }
        try {
            YoutubeDL.getInstance().destroyProcessById(jobId)
        } catch (_: Exception) {}
        LocalEngine.directProcesses.remove(jobId)?.destroyForcibly()
        activeJobIds.remove(jobId)
        if (!skipQueueCheck) processQueue()
    }

    private fun cancelJob(jobId: String) {
        LocalEngine.cancelledFlags[jobId] = true
        LocalEngine.pausedFlags.remove(jobId)
        updateJob(jobId, persist = true) {
            put("status", "cancelled")
            put("stage_text", "لغو شد")
            put("speed_text", "--")
        }
        try {
            YoutubeDL.getInstance().destroyProcessById(jobId)
        } catch (_: Exception) {}
        LocalEngine.directProcesses.remove(jobId)?.destroyForcibly()
        activeJobIds.remove(jobId)
        LocalEngine.getPartialDir(applicationContext, jobId).deleteRecursively()
        LocalEngine.addLog(applicationContext, "warn", "CANCEL", "دانلود لغو شد: $jobId")
        processQueue()
    }

    private fun updateJob(jobId: String, persist: Boolean = false, block: JSONObject.() -> Unit) {
        val job = LocalEngine.jobs[jobId] ?: return
        synchronized(job) { job.block() }
        if (persist) LocalEngine.saveState(applicationContext)
        LocalEngine.emitJobs()
    }

    private fun checkStopSelf() {
        val hasActive = LocalEngine.jobs.values.any {
            val st = it.optString("status")
            st == "downloading" || st == "processing" || st == "queued"
        }
        if (!hasActive) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(channelId, "دانلودهای Ali Downloader Pro", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildServiceAction(action: String, jobId: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, DownloadService::class.java).apply {
            this.action = action
            putExtra("job_id", jobId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getService(this, requestCode, intent, flags)
    }

    private fun buildNotification(
        jobId: String,
        title: String,
        text: String,
        progress: Int,
        indeterminate: Boolean,
        isPaused: Boolean
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE)
        val activeCount = activeJobIds.size
        val displayTitle = if (activeCount > 1) "($activeCount فعال) $title" else title

        val builder = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(displayTitle)
            .setContentText(text)
            .setProgress(100, progress.coerceIn(0, 100), indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)

        if (isPaused) {
            builder.addAction(
                android.R.drawable.ic_media_play,
                "ادامه",
                buildServiceAction(ACTION_RESUME, jobId, 101)
            )
        } else {
            builder.addAction(
                android.R.drawable.ic_media_pause,
                "توقف",
                buildServiceAction(ACTION_PAUSE, jobId, 102)
            )
        }
        builder.addAction(
            android.R.drawable.ic_menu_close_clear_cancel,
            "لغو",
            buildServiceAction(ACTION_CANCEL, jobId, 103)
        )
        return builder.build()
    }

    private fun startForegroundCompat(notif: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(this, notifId, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(notifId, notif)
        }
    }

    private fun updateNotification(
        jobId: String,
        title: String,
        text: String,
        progress: Int,
        indeterminate: Boolean,
        isPaused: Boolean
    ) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(notifId, buildNotification(jobId, title, text, progress, indeterminate, isPaused))
        } catch (_: Exception) {
        }
    }

    private fun sanitizeName(name: String): String {
        val cleaned = name.replace(Regex("""[\\/*?:"<>|\r\n\t]+"""), "_").trim().trim('.')
        return if (cleaned.isBlank()) "download.bin" else cleaned.take(110)
    }

    private fun extractFilenameFromHeader(cd: String): String {
        val utf8 = Regex("""filename\*=UTF-8''([^;]+)""", RegexOption.IGNORE_CASE).find(cd)?.groupValues?.getOrNull(1)
        if (!utf8.isNullOrBlank()) return try { URLDecoder.decode(utf8, "UTF-8") } catch (_: Exception) { utf8 }
        val plain = Regex("""filename="?([^";]+)"?""", RegexOption.IGNORE_CASE).find(cd)?.groupValues?.getOrNull(1)
        return plain?.trim() ?: ""
    }

    private fun formatEta(sec: Long): String {
        if (sec < 0 || sec > 86400) return "--"
        val m = sec / 60
        val s = sec % 60
        return String.format(Locale.US, "%02d:%02d", m, s)
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        var v = bytes.toDouble()
        var idx = 0
        while (v >= 1024 && idx < units.lastIndex) {
            v /= 1024.0
            idx++
        }
        return if (idx >= 2) String.format(Locale.US, "%.1f %s", v, units[idx]) else String.format(Locale.US, "%.0f %s", v, units[idx])
    }

    companion object {
        const val ACTION_START = "com.ali.downloader.START"
        const val ACTION_PAUSE = "com.ali.downloader.PAUSE"
        const val ACTION_RESUME = "com.ali.downloader.RESUME"
        const val ACTION_CANCEL = "com.ali.downloader.CANCEL"
        const val ACTION_SET_CONFIG = "com.ali.downloader.SET_CONFIG"
        const val ACTION_PRIORITY = "com.ali.downloader.PRIORITY"
        const val ACTION_PAUSE_ALL = "com.ali.downloader.PAUSE_ALL"
        const val ACTION_RESUME_ALL = "com.ali.downloader.RESUME_ALL"
        const val ACTION_CLEAR_DONE = "com.ali.downloader.CLEAR_DONE"
    }
}
