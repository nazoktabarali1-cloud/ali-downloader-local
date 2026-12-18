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
import java.util.regex.Pattern

object LocalEngine {
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    @Volatile
    var isReady = false

    @Volatile
    var ytdlpVersion = ""

    @Volatile
    var uiListener: ((String, String) -> Unit)? = null

    val jobs = ConcurrentHashMap<String, JSONObject>()
    val jobRequests = ConcurrentHashMap<String, String>()
    val directProcesses = ConcurrentHashMap<String, Process>()
    val pausedFlags = ConcurrentHashMap<String, Boolean>()
    val cancelledFlags = ConcurrentHashMap<String, Boolean>()

    fun emit(event: String, payload: JSONObject) {
        uiListener?.invoke(event, payload.toString())
    }

    fun emitJobs() {
        val arr = JSONArray()
        jobs.values.sortedByDescending { it.optLong("created_at", 0L) }.forEach { arr.put(it) }
        emit("jobs", JSONObject().put("jobs", arr))
    }

    fun getCookieFile(ctx: Context): File = File(ctx.filesDir, "cookies.txt")

    fun getPartialDir(ctx: Context, jobId: String): File =
        File(File(ctx.filesDir, "partial"), "job_$jobId").apply { mkdirs() }

    fun isYoutubeUrl(url: String): Boolean {
        val low = url.lowercase(Locale.US)
        return low.contains("youtube.com") || low.contains("youtu.be") || low.contains("music.youtube")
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
        if (isReady) return
        synchronized(this) {
            if (isReady) return
            YoutubeDL.getInstance().init(ctx.applicationContext)
            FFmpeg.getInstance().init(ctx.applicationContext)
            Aria2c.getInstance().init(ctx.applicationContext)
            ytdlpVersion = YoutubeDL.getInstance().version(ctx.applicationContext) ?: "ready"
            isReady = true
        }
    }
}

class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channelId = "ali_dl_pro_channel"
    private val notifId = 4042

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
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY

        when (action) {
            ACTION_PAUSE -> {
                val jobId = intent.getStringExtra("job_id") ?: return START_NOT_STICKY
                pauseJob(jobId)
            }
            ACTION_CANCEL -> {
                val jobId = intent.getStringExtra("job_id") ?: return START_NOT_STICKY
                cancelJob(jobId)
            }
            ACTION_RESUME -> {
                val jobId = intent.getStringExtra("job_id") ?: return START_NOT_STICKY
                val savedPayload = LocalEngine.jobRequests[jobId] ?: return START_NOT_STICKY
                LocalEngine.pausedFlags.remove(jobId)
                LocalEngine.cancelledFlags.remove(jobId)
                updateJob(jobId) {
                    put("status", "downloading")
                    put("stage_text", "در حال ادامه دانلود از محل توقف...")
                    put("error", "")
                }
                launchJobExecution(jobId, JSONObject(savedPayload))
            }
            ACTION_START -> {
                val payloadStr = intent.getStringExtra("payload") ?: return START_NOT_STICKY
                val req = JSONObject(payloadStr)
                val jobId = UUID.randomUUID().toString().substring(0, 10)
                val url = req.optString("url", "").trim()
                val mode = req.optString("mode", "video")
                val customName = req.optString("custom_name", "").trim()
                val title = customName.ifBlank {
                    req.optString("title", "").ifBlank {
                        Uri.parse(url).lastPathSegment?.takeIf { it.isNotBlank() } ?: url.take(48)
                    }
                }
                val useAria2 = req.optBoolean("use_aria2", true)

                val engineLabel = when (mode) {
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
                    put("engine", engineLabel)
                    put("status", "downloading")
                    put("stage_text", "در حال آماده‌سازی موتور...")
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
                LocalEngine.emitJobs()

                launchJobExecution(jobId, req)
            }
        }
        return START_NOT_STICKY
    }

    private fun launchJobExecution(jobId: String, req: JSONObject) {
        val title = LocalEngine.jobs[jobId]?.optString("title") ?: "دانلود"
        startForegroundCompat(buildNotification("شروع دانلود", title, 0, true))

        scope.launch {
            val mode = req.optString("mode", "video")
            try {
                LocalEngine.initEngines(applicationContext)
                when (mode) {
                    "direct" -> runDirectJob(jobId, req)
                    "subtitle" -> runSubtitleJob(jobId, req)
                    else -> runYtDlpJob(jobId, req)
                }
            } catch (e: Exception) {
                val isPaused = LocalEngine.pausedFlags[jobId] == true
                val isCancelled = LocalEngine.cancelledFlags[jobId] == true
                if (!isPaused && !isCancelled) {
                    updateJob(jobId) {
                        put("status", "error")
                        put("stage_text", "خطا در دانلود")
                        put("error", (e.message ?: "خطای ناشناخته").take(280))
                    }
                }
            } finally {
                val isPaused = LocalEngine.pausedFlags[jobId] == true
                if (!isPaused) {
                    val status = LocalEngine.jobs[jobId]?.optString("status")
                    if (status == "completed" || status == "cancelled") {
                        LocalEngine.getPartialDir(applicationContext, jobId).deleteRecursively()
                    }
                }
                checkStopSelf()
            }
        }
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
            updateJob(jobId) { put("stage_text", "در حال دانلود ۸ کاناله با aria2c...") }
            val cmd = mutableListOf(
                ariaBin.absolutePath,
                "-x", "8", "-s", "8", "-k", "1M",
                "--continue=true",
                "--file-allocation=none",
                "--summary-interval=1",
                "--console-log-level=notice",
                "--allow-overwrite=true",
                "--auto-file-renaming=false",
                "--user-agent=${LocalEngine.USER_AGENT}",
                "--dir=${workDir.absolutePath}"
            )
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
                            LocalEngine.jobs[jobId]?.optString("title") ?: "دانلود مستقیم",
                            "$dl از $tot • $spd",
                            pct.toInt(),
                            false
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
        updateJob(jobId) {
            put("engine", "Native HTTP")
            put("stage_text", "در حال دانلود مستقیم با موتور بومی...")
        }

        val existing = workDir.listFiles()?.firstOrNull { it.isFile && !it.name.endsWith(".aria2") }
        val existingLen = existing?.length() ?: 0L

        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20000
            readTimeout = 30000
            setRequestProperty("User-Agent", LocalEngine.USER_AGENT)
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
                            LocalEngine.jobs[jobId]?.optString("title") ?: fileName,
                            "${formatBytes(downloaded)} • ${formatBytes(spd)}/s",
                            pct.toInt(),
                            totalBytes <= 0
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
        val ytReq = YoutubeDLRequest(url)
        ytReq.addOption("--no-playlist")
        ytReq.addOption("--skip-download")
        ytReq.addOption("--write-subs")
        ytReq.addOption("--write-auto-subs")
        ytReq.addOption("--sub-langs", "$lang,$lang-orig,en")
        ytReq.addOption("--convert-subs", "srt")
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

                        // پردازش FFmpeg (فشرده‌سازی / بی‌صدا / سرعت)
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
                    ytReq.addOption("--downloader", "libaria2c.so")
                    ytReq.addOption("--external-downloader-args", "aria2c:--continue=true --summary-interval=1 -x 8 -s 8 -k 1M --file-allocation=none")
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
                                LocalEngine.jobs[jobId]?.optString("title") ?: "دانلود",
                                "$dl از $tot ($spd)",
                                pct.toInt(),
                                false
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
                                LocalEngine.jobs[jobId]?.optString("title") ?: "دانلود",
                                "${pct.toInt()}٪ از $tot • $spd",
                                pct.toInt(),
                                false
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
                                LocalEngine.jobs[jobId]?.optString("title") ?: "پردازش",
                                "در حال پردازش با FFmpeg...",
                                99,
                                true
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
        updateJob(jobId) { put("stage_text", "در حال ذخیره در Downloads/AliDownloader...") }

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
        val savedUri: String

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, cleanName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AliDownloader")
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
                "AliDownloader"
            ).apply { mkdirs() }
            val dst = File(dir, cleanName)
            srcFile.copyTo(dst, overwrite = true)
            MediaScannerConnection.scanFile(this, arrayOf(dst.absolutePath), arrayOf(mime), null)
            savedUri = Uri.fromFile(dst).toString()
        }

        updateJob(jobId) {
            put("status", "completed")
            put("stage_text", "ذخیره شد در Downloads/AliDownloader")
            put("percent", 100.0)
            put("downloaded_text", sizeStr)
            put("total_text", sizeStr)
            put("speed_text", "تکمیل شد")
            put("eta_text", "00:00")
            put("saved_uri", savedUri)
            put("saved_name", cleanName)
            put("mime_type", mime)
        }

        LocalEngine.emit(
            "download_saved",
            JSONObject().apply {
                put("name", cleanName)
                put("size", sizeStr)
                put("uri", savedUri)
                put("mime", mime)
                put("time", System.currentTimeMillis())
            }
        )
    }

    private fun pauseJob(jobId: String) {
        LocalEngine.pausedFlags[jobId] = true
        updateJob(jobId) {
            put("status", "paused")
            put("stage_text", "متوقف شده (برای ادامه بزن روی ▶️)")
            put("speed_text", "0 B/s")
        }
        try {
            YoutubeDL.getInstance().destroyProcessById(jobId)
        } catch (_: Exception) {}
        LocalEngine.directProcesses.remove(jobId)?.destroyForcibly()
        checkStopSelf()
    }

    private fun cancelJob(jobId: String) {
        LocalEngine.cancelledFlags[jobId] = true
        LocalEngine.pausedFlags.remove(jobId)
        updateJob(jobId) {
            put("status", "cancelled")
            put("stage_text", "لغو شد")
            put("speed_text", "--")
        }
        try {
            YoutubeDL.getInstance().destroyProcessById(jobId)
        } catch (_: Exception) {}
        LocalEngine.directProcesses.remove(jobId)?.destroyForcibly()
        LocalEngine.getPartialDir(applicationContext, jobId).deleteRecursively()
        checkStopSelf()
    }

    private fun updateJob(jobId: String, block: JSONObject.() -> Unit) {
        val job = LocalEngine.jobs[jobId] ?: return
        synchronized(job) { job.block() }
        LocalEngine.emitJobs()
    }

    private fun checkStopSelf() {
        val hasActive = LocalEngine.jobs.values.any {
            val st = it.optString("status")
            st == "downloading" || st == "processing"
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

    private fun buildNotification(title: String, text: String, progress: Int, indeterminate: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, progress.coerceIn(0, 100), indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .build()
    }

    private fun startForegroundCompat(notif: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(this, notifId, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(notifId, notif)
        }
    }

    private fun updateNotification(title: String, text: String, progress: Int, indeterminate: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(notifId, buildNotification(title, text, progress, indeterminate))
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
    }
}
