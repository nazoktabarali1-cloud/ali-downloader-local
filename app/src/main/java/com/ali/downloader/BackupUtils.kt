package com.ali.downloader

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object BackupUtils {

    fun exportFullBackup(ctx: Context): Pair<String, String> {
        val cfg = AppConfigStore.load(ctx)
        val sch = ScheduleStore.load(ctx)
        val lang = AppLang.load(ctx)
        val cookieFile = LocalEngine.getCookieFile(ctx)
        val cookiesText = if (cookieFile.exists()) cookieFile.readText() else ""

        val jobsArr = JSONArray()
        LocalEngine.jobs.values.forEach { jobsArr.put(it) }
        val reqObj = JSONObject()
        LocalEngine.jobRequests.forEach { (k, v) -> reqObj.put(k, v) }

        val backup = JSONObject().apply {
            put("app", "AliDownloaderPro")
            put("schema", 1)
            put("exported_at", System.currentTimeMillis())
            put("lang", lang)
            put("max_concurrent", LocalEngine.maxConcurrent)
            put(
                "network_config",
                JSONObject()
                    .put("proxy_enabled", cfg.proxyEnabled)
                    .put("proxy_type", cfg.proxyType)
                    .put("proxy_host", cfg.proxyHost)
                    .put("proxy_port", cfg.proxyPort)
                    .put("connections", cfg.connections)
                    .put("speed_limit_kbps", cfg.speedLimitKbps)
                    .put("user_agent", cfg.userAgent)
                    .put("verify_ssl", cfg.verifySsl)
                    .put("auth_user", cfg.authUser)
                    .put("auth_pass", cfg.authPass)
                    .put("auto_categorize", cfg.autoCategorize)
                    .put("vt_api_key", cfg.vtApiKey)
                    .put("ytdlp_mirror_url", cfg.ytdlpMirrorUrl)
            )
            put(
                "schedule_config",
                JSONObject()
                    .put("enabled", sch.enabled)
                    .put("start_hour", sch.startHour)
                    .put("start_min", sch.startMinute)
                    .put("stop_enabled", sch.stopEnabled)
                    .put("stop_hour", sch.stopHour)
                    .put("stop_min", sch.stopMinute)
            )
            put("cookies_txt", cookiesText)
            put("jobs", jobsArr)
            put("requests", reqObj)
        }

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "ali_dl_backup_$stamp.json"
        val uri = saveBackupFile(ctx, fileName, backup.toString(2))
        LocalEngine.addLog(ctx, "info", "BACKUP", "بک‌آپ کامل ذخیره شد: $fileName")
        return fileName to uri
    }

    fun restoreFullBackup(ctx: Context, uri: Uri): Int {
        val raw = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: throw IOException("امکان خواندن فایل بک‌آپ وجود ندارد.")
        val root = JSONObject(raw)
        if (root.optString("app") != "AliDownloaderPro") {
            throw IOException("این فایل بک‌آپ معتبر Ali Downloader Pro نیست.")
        }

        root.optString("lang").takeIf { it == "fa" || it == "en" }?.let {
            AppLang.save(ctx, it)
        }

        root.optJSONObject("network_config")?.let { n ->
            val restored = NetworkConfig(
                proxyEnabled = n.optBoolean("proxy_enabled", false),
                proxyType = n.optString("proxy_type", "http"),
                proxyHost = n.optString("proxy_host", "127.0.0.1"),
                proxyPort = n.optInt("proxy_port", 10808),
                connections = n.optInt("connections", 8).coerceIn(1, 16),
                speedLimitKbps = n.optInt("speed_limit_kbps", 0).coerceAtLeast(0),
                userAgent = n.optString("user_agent", LocalEngine.USER_AGENT),
                verifySsl = n.optBoolean("verify_ssl", true),
                authUser = n.optString("auth_user", ""),
                authPass = n.optString("auth_pass", ""),
                autoCategorize = n.optBoolean("auto_categorize", true),
                vtApiKey = n.optString("vt_api_key", ""),
                ytdlpMirrorUrl = n.optString("ytdlp_mirror_url", "")
            )
            AppConfigStore.save(ctx, restored)
        }

        root.optJSONObject("schedule_config")?.let { s ->
            ScheduleStore.saveAndApply(
                ctx,
                ScheduleConfig(
                    enabled = s.optBoolean("enabled", false),
                    startHour = s.optInt("start_hour", 2),
                    startMinute = s.optInt("start_min", 0),
                    stopEnabled = s.optBoolean("stop_enabled", false),
                    stopHour = s.optInt("stop_hour", 7),
                    stopMinute = s.optInt("stop_min", 0)
                )
            )
        }

        val cookiesText = root.optString("cookies_txt", "")
        if (cookiesText.isNotBlank()) {
            LocalEngine.getCookieFile(ctx).writeText(cookiesText)
        }

        LocalEngine.maxConcurrent = root.optInt("max_concurrent", 2).coerceIn(1, 5)
        val jobsArr = root.optJSONArray("jobs") ?: JSONArray()
        val reqObj = root.optJSONObject("requests") ?: JSONObject()
        var restoredJobs = 0

        for (i in 0 until jobsArr.length()) {
            val j = jobsArr.optJSONObject(i) ?: continue
            val id = j.optString("job_id")
            if (id.isBlank()) continue
            val st = j.optString("status")
            if (st == "downloading" || st == "processing") {
                j.put("status", "paused")
                j.put("stage_text", "بازیابی‌شده از بک‌آپ")
            }
            LocalEngine.jobs[id] = j
            restoredJobs++
        }
        val keys = reqObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            LocalEngine.jobRequests[k] = reqObj.optString(k)
        }
        LocalEngine.saveState(ctx)
        LocalEngine.emitJobs()
        LocalEngine.addLog(ctx, "info", "BACKUP", "بازیابی کامل انجام شد ($restoredJobs آیتم)")
        return restoredJobs
    }

    private fun saveBackupFile(ctx: Context, fileName: String, content: String): String {
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AliDownloader/Backups")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("خطا در ایجاد فایل بک‌آپ.")
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            ctx.contentResolver.update(uri, values, null, null)
            return uri.toString()
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "AliDownloader/Backups"
            ).apply { mkdirs() }
            val dst = File(dir, fileName)
            dst.writeBytes(bytes)
            MediaScannerConnection.scanFile(ctx, arrayOf(dst.absolutePath), arrayOf("application/json"), null)
            return Uri.fromFile(dst).toString()
        }
    }
}
