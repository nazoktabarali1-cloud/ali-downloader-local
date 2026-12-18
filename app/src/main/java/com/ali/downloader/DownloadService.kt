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
import java.io.IOException
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

object LocalEngine {
    @Volatile
    var isReady = false

    @Volatile
    var ytdlpVersion = ""

    @Volatile
    var uiListener: ((String, String) -> Unit)? = null

    val jobs = ConcurrentHashMap<String, JSONObject>()
    val directProcesses = ConcurrentHashMap<String, Process>()

    fun emit(event: String, payload: JSONObject) {
        uiListener?.invoke(event, payload.toString())
    }

    fun emitJobs() {
        val arr = JSONArray()
        jobs.values.sortedByDescending { it.optLong("created_at", 0L) }.forEach { arr.put(it) }
        val wrapper = JSONObject().put("jobs", arr)
        emit("jobs", wrapper)
    }

    fun getCookieFile(ctx: Context): File = File(ctx.filesDir, "cookies.txt")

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
    private val channelId = "ali_dl_local_channel"
    private val notifId = 4041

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

        if (action == ACTION_CANCEL) {
            val jobId = intent.getStringExtra("job_id") ?: return START_NOT_STICKY
            cancelJob(jobId)
            return START_NOT_STICKY
        }

        if (action == ACTION_START) {
            val payloadStr = intent.getStringExtra("payload") ?: return START_NOT_STICKY
            val req = JSONObject(payloadStr)
            val jobId = UUID.randomUUID().toString().substring(0, 10)
            val url = req.optString("url", "").trim()
            val mode = req.optString("mode", "video")
            val title = req.optString("title", "").ifBlank {
                Uri.parse(url).lastPathSegment ?: url.take(48)
            }
            val useAria2 = req.optBoolean("use_aria2", true)

            val job = JSONObject().apply {
                put("job_id", jobId)
                put("url", url)
                put("title", title)
                put("mode", mode)
                put("engine", if (mode == "direct") "aria2c" else if (useAria2) "yt-dlp+aria2c" else "yt-dlp")
                put("status", "downloading")
                put("stage_text", "در حال آماده‌سازی موتور محلی...")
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
            LocalEngine.emitJobs()

            startForegroundCompat(buildNotification("شروع دانلود", title, 0, true))

            scope.launch {
                try {
                    LocalEngine.initEngines(applicationContext)
                    if (mode == "direct") {
                        runAria2Direct(jobId, req)
                    } else {
                        runYtDlpLocal(jobId, req)
                    }
                } catch (e: Exception) {
                    if (LocalEngine.jobs[jobId]?.optString("status") != "cancelled") {
                        updateJob(jobId) {
                            put("status", "error")
                            put("stage_text", "خطا در دانلود")
                            put("error", (e.message ?: "خطای ناشناخته").take(260))
                        }
                    }
                } finally {
                    checkStopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun runAria2Direct(jobId: String, req: JSONObject) {
        val url = req.optString("url")
        val workDir = File(cacheDir, "work_$jobId").apply { mkdirs() }
        try {
            val ariaBin = File(applicationInfo.nativeLibraryDir, "libaria2c.so")
            if (!ariaBin.exists()) {
                throw IOException("فایل اجرایی libaria2c.so پیدا نشد.")
            }
            updateJob(jobId) { put("stage_text", "در حال دانلود ۸ کاناله مستقیم با aria2c...") }

            val pb = ProcessBuilder(
                ariaBin.absolutePath,
                "-x", "8", "-s", "8", "-k", "1M",
                "--continue=true",
                "--file-allocation=none",
                "--summary-interval=1",
                "--console-log-level=notice",
                "--allow-overwrite=true",
                "--auto-file-renaming=true",
                "--dir=${workDir.absolutePath}",
                url
            )
            pb.environment()["LD_LIBRARY_PATH"] = applicationInfo.nativeLibraryDir
            pb.redirectErrorStream(true)
            val proc = pb.start()
            LocalEngine.directProcesses[jobId] = proc

            var lastLine = ""
            BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                var line: String?
                while (br.readLine().also { line = it } != null) {
                    val ln = line ?: continue
                    if (ln.isNotBlank()) lastLine = ln
                    val m = aria2LineRe.matcher(ln)
                    if (m.find()) {
                        val dl = m.group(1) ?: "0 B"
                        val tot = m.group(2) ?: "--"
                        val pct = (m.group(3) ?: "0").toDoubleOrNull() ?: 0.0
                        val spd = (m.group(4) ?: "0 B") + "/s"
                        updateJob(jobId) {
                            put("percent", pct)
                            put("downloaded_text", dl)
                            put("total_text", tot)
                            put("speed_text", spd)
                            put("stage_text", "در حال دانلود چندکاناله با aria2c...")
                        }
                        updateNotification(
                            LocalEngine.jobs[jobId]?.optString("title") ?: "دانلود مستقیم",
                            "$dl از $tot ($spd)",
                            pct.toInt(),
                            false
                        )
                    }
                }
            }
            val rc = proc.waitFor()
            LocalEngine.directProcesses.remove(jobId)

            if (LocalEngine.jobs[jobId]?.optString("status") == "cancelled") return
            if (rc != 0) throw IOException("خطای aria2c (کد $rc): ${lastLine.take(180)}")

            val outFile = workDir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".aria2") }
                ?.maxByOrNull { it.length() }
                ?: throw IOException("فایل دانلودشده پیدا نشد.")

            finalizeFileToDownloads(jobId, outFile)
        } finally {
            LocalEngine.directProcesses.remove(jobId)
            workDir.deleteRecursively()
        }
    }

    private fun runYtDlpLocal(jobId: String, req: JSONObject) {
        val url = req.optString("url")
        val mode = req.optString("mode", "video")
        val formatId = req.optString("format_id", "")
        val quality = req.optString("quality", "720")
        val audioFmt = req.optString("audio_format", "mp3")
        val audioBit = req.optString("audio_bitrate", "192")
        val clipStart = req.optString("clip_start", "").trim()
        val clipEnd = req.optString("clip_end", "").trim()
        val sponsorBlock = req.optBoolean("sponsorblock", false)
        val hasClip = clipStart.isNotEmpty() || clipEnd.isNotEmpty()
        val useAria2 = req.optBoolean("use_aria2", true) && !hasClip

        val workDir = File(cacheDir, "work_$jobId").apply { mkdirs() }
        try {
            val ytReq = YoutubeDLRequest(url)
            ytReq.addOption("--no-playlist")
            ytReq.addOption("--newline")
            ytReq.addOption("--no-colors")
            ytReq.addOption("-o", File(workDir, "%(title).80s.%(ext)s").absolutePath)

            val cookieFile = LocalEngine.getCookieFile(applicationContext)
            if (cookieFile.exists() && cookieFile.length() > 10) {
                ytReq.addOption("--cookies", cookieFile.absolutePath)
            }

            if (mode == "audio") {
                ytReq.addOption("-f", "bestaudio/best")
                ytReq.addOption("-x")
                ytReq.addOption("--audio-format", audioFmt)
                ytReq.addOption("--audio-quality", "${audioBit}K")
                ytReq.addOption("--add-metadata")
                if (audioFmt == "mp3" || audioFmt == "m4a") {
                    ytReq.addOption("--embed-thumbnail")
                }
            } else {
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
                ytReq.addOption("--external-downloader-args", "aria2c:--summary-interval=1 -x 8 -s 8 -k 1M --file-allocation=none")
            }

            updateJob(jobId) {
                put("stage_text", if (useAria2) "در حال دانلود چندکاناله با aria2c..." else "در حال دانلود روی گوشی...")
            }

            YoutubeDL.getInstance().execute(ytReq, jobId) { progress, etaInSeconds, line ->
                val safeLine = line ?: ""
                if (LocalEngine.jobs[jobId]?.optString("status") == "cancelled") return@execute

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
                    safeLine.contains("[Merger]") || safeLine.contains("[ExtractAudio]") || safeLine.contains("[SponsorBlock]") -> {
                        updateJob(jobId) {
                            put("status", "processing")
                            put("stage_text", "در حال ادغام صدا و تصویر (FFmpeg)...")
                            put("speed_text", "--")
                        }
                        updateNotification(
                            LocalEngine.jobs[jobId]?.optString("title") ?: "پردازش",
                            "در حال ادغام با FFmpeg...",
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

            if (LocalEngine.jobs[jobId]?.optString("status") == "cancelled") return

            val outFile = workDir.listFiles()
                ?.filter {
                    it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") &&
                        !it.name.endsWith(".aria2") && !it.name.endsWith(".webp") && !it.name.endsWith(".jpg")
                }
                ?.maxByOrNull { it.length() }
                ?: workDir.listFiles()?.filter { it.isFile }?.maxByOrNull { it.length() }
                ?: throw IOException("فایل خروجی پس از دانلود پیدا نشد.")

            finalizeFileToDownloads(jobId, outFile)
        } finally {
            workDir.deleteRecursively()
        }
    }

    private fun finalizeFileToDownloads(jobId: String, srcFile: File) {
        updateJob(jobId) { put("stage_text", "در حال ذخیره در پوشه Downloads/AliDownloader...") }

        val cleanName = srcFile.name.replace(Regex("""[\\/*?:"<>|\r\n]+"""), "_").take(110)
        val ext = srcFile.extension.lowercase()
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

        val item = JSONObject().apply {
            put("name", cleanName)
            put("size", sizeStr)
            put("uri", savedUri)
            put("mime", mime)
            put("time", System.currentTimeMillis())
        }
        LocalEngine.emit("download_saved", item)
    }

    private fun cancelJob(jobId: String) {
        updateJob(jobId) {
            put("status", "cancelled")
            put("stage_text", "لغو شد")
            put("speed_text", "--")
        }
        try {
            YoutubeDL.getInstance().destroyProcessById(jobId)
        } catch (_: Exception) {}
        LocalEngine.directProcesses.remove(jobId)?.destroyForcibly()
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
            val ch = NotificationChannel(channelId, "دانلودهای Ali Downloader", NotificationManager.IMPORTANCE_LOW)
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

    private fun formatEta(sec: Long): String {
        if (sec < 0 || sec > 86400) return "--"
        val m = sec / 60
        val s = sec % 60
        return String.format("%02d:%02d", m, s)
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
        return if (idx >= 2) String.format("%.1f %s", v, units[idx]) else String.format("%.0f %s", v, units[idx])
    }

    companion object {
        const val ACTION_START = "com.ali.downloader.START"
        const val ACTION_CANCEL = "com.ali.downloader.CANCEL"
    }
}
