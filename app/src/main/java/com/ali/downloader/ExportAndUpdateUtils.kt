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
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class UpdateInfo(
    val hasUpdate: Boolean,
    val latestTag: String,
    val currentVersion: String,
    val releaseUrl: String,
    val notes: String
)

object ExportAndUpdateUtils {

    private fun csvEscape(value: String): String {
        val clean = value.replace("\"", "\"\"")
        return "\"$clean\""
    }

    fun exportHistoryJson(ctx: Context, jobs: List<JSONObject>): Pair<String, String> {
        val arr = JSONArray()
        jobs.forEach { j ->
            arr.put(
                JSONObject()
                    .put("job_id", j.optString("job_id"))
                    .put("title", j.optString("title"))
                    .put("url", j.optString("url"))
                    .put("mode", j.optString("mode"))
                    .put("category", j.optString("category"))
                    .put("status", j.optString("status"))
                    .put("total", j.optString("total_text"))
                    .put("saved_name", j.optString("saved_name"))
                    .put("created_at", j.optLong("created_at"))
            )
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "ali_downloads_$stamp.json"
        val uri = saveTextToDownloads(ctx, fileName, "application/json", arr.toString(2))
        return fileName to uri
    }

    fun exportHistoryCsv(ctx: Context, jobs: List<JSONObject>): Pair<String, String> {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        // BOM برای نمایش درست حروف فارسی در اکسل
        sb.append('\uFEFF')
        sb.append("ID,Title,URL,Mode,Category,Status,Size,SavedName,Date\n")
        jobs.forEach { j ->
            val dt = dateFmt.format(Date(j.optLong("created_at", 0L)))
            sb.append(
                listOf(
                    csvEscape(j.optString("job_id")),
                    csvEscape(j.optString("title")),
                    csvEscape(j.optString("url")),
                    csvEscape(j.optString("mode")),
                    csvEscape(j.optString("category")),
                    csvEscape(j.optString("status")),
                    csvEscape(j.optString("total_text")),
                    csvEscape(j.optString("saved_name")),
                    csvEscape(dt)
                ).joinToString(",")
            ).append('\n')
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "ali_downloads_$stamp.csv"
        val uri = saveTextToDownloads(ctx, fileName, "text/csv", sb.toString())
        return fileName to uri
    }

    private fun saveTextToDownloads(ctx: Context, fileName: String, mime: String, content: String): String {
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AliDownloader/Exports")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("امکان ایجاد فایل خروجی وجود نداشت.")
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            ctx.contentResolver.update(uri, values, null, null)
            return uri.toString()
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "AliDownloader/Exports"
            ).apply { mkdirs() }
            val dst = File(dir, fileName)
            dst.writeBytes(bytes)
            MediaScannerConnection.scanFile(ctx, arrayOf(dst.absolutePath), arrayOf(mime), null)
            return Uri.fromFile(dst).toString()
        }
    }

    fun checkGithubUpdate(ctx: Context, repoSlug: String, currentVersion: String): UpdateInfo {
        val cfg = AppConfigStore.load(ctx)
        val apiUrl = "https://api.github.com/repos/$repoSlug/releases/latest"
        val conn = (URL(apiUrl).openConnection(cfg.toJavaProxy()) as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 10000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "AliDownloaderPro/$currentVersion")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("GitHub API خطای HTTP $code برگرداند.")
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(text)
            val tag = json.optString("tag_name", "").trim()
            val htmlUrl = json.optString("html_url", "https://github.com/$repoSlug/releases")
            val body = json.optString("body", "").take(220)
            val isNewer = isVersionNewer(tag, currentVersion)
            return UpdateInfo(
                hasUpdate = isNewer,
                latestTag = tag.ifBlank { currentVersion },
                currentVersion = currentVersion,
                releaseUrl = htmlUrl,
                notes = body
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun isVersionNewer(remoteTag: String, localVer: String): Boolean {
        val rParts = remoteTag.trimStart('v', 'V').split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val lParts = localVer.trimStart('v', 'V').split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val l = lParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }
        return false
    }
}
