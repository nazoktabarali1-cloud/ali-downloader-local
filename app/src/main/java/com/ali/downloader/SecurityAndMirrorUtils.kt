package com.ali.downloader

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class TorrentFileEntry(
    val index: Int,
    val path: String,
    val sizeText: String
)

data class VirusTotalResult(
    val ok: Boolean,
    val malicious: Int = 0,
    val suspicious: Int = 0,
    val harmless: Int = 0,
    val undetected: Int = 0,
    val message: String
)

object SecurityAndMirrorUtils {

    fun scanHashOnVirusTotal(
        ctx: Context,
        sha256: String,
        apiKey: String
    ): VirusTotalResult {
        val key = apiKey.trim()
        if (key.isBlank()) {
            return VirusTotalResult(false, message = "ابتدا کلید API وایرال‌توتال را در تنظیمات وارد کن.")
        }
        val cleanHash = sha256.trim().lowercase(Locale.US)
        if (cleanHash.length != 64) {
            return VirusTotalResult(false, message = "هش SHA-256 معتبر نیست.")
        }

        val cfg = AppConfigStore.load(ctx)
        val url = "https://www.virustotal.com/api/v3/files/$cleanHash"
        val conn = (URL(url).openConnection(cfg.toJavaProxy()) as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12000
            readTimeout = 12000
            setRequestProperty("x-apikey", key)
            setRequestProperty("Accept", "application/json")
        }

        return try {
            val code = conn.responseCode
            when (code) {
                200 -> {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val stats = JSONObject(body)
                        .getJSONObject("data")
                        .getJSONObject("attributes")
                        .getJSONObject("last_analysis_stats")
                    val mal = stats.optInt("malicious", 0)
                    val sus = stats.optInt("suspicious", 0)
                    val harm = stats.optInt("harmless", 0)
                    val und = stats.optInt("undetected", 0)
                    val status = if (mal > 0 || sus > 0) {
                        "هشدار: $mal مخرب، $sus مشکوک (سالم/نامشخص: ${harm + und})"
                    } else {
                        "پاک: ۰ مخرب، ۰ مشکوک (بررسی‌شده: ${harm + und})"
                    }
                    VirusTotalResult(true, mal, sus, harm, und, status)
                }
                404 -> VirusTotalResult(true, message = "این فایل قبلاً در دیتابیس VirusTotal ثبت نشده است.")
                401, 403 -> VirusTotalResult(false, message = "کلید API نامعتبر است یا دسترسی ندارد (HTTP $code).")
                429 -> VirusTotalResult(false, message = "سقف درخواست‌های دقیقه/روزانه VirusTotal پر شده است.")
                else -> VirusTotalResult(false, message = "خطای VirusTotal (HTTP $code).")
            }
        } catch (e: Exception) {
            VirusTotalResult(false, message = "خطای اتصال: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            conn.disconnect()
        }
    }

    fun updateYtDlpFromMirror(ctx: Context, mirrorUrl: String): String {
        val url = mirrorUrl.trim()
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            throw IOException("آدرس Mirror معتبر نیست.")
        }

        val targetDir = File(ctx.noBackupFilesDir, "youtubedl-android/yt-dlp")
        val targetFile = File(targetDir, "yt-dlp")
        if (!targetDir.exists()) targetDir.mkdirs()

        val cfg = AppConfigStore.load(ctx)
        val tmpFile = File(targetDir, "yt-dlp.tmp")
        val conn = (URL(url).openConnection(cfg.toJavaProxy()) as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("User-Agent", cfg.userAgent)
        }

        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("سرور Mirror خطای HTTP $code برگرداند.")
            }
            conn.inputStream.use { inp ->
                tmpFile.outputStream().use { out -> inp.copyTo(out) }
            }
            if (tmpFile.length() < 100_000L) {
                throw IOException("فایل دریافت‌شده از Mirror ناقص یا خیلی کوچک است.")
            }
            tmpFile.setExecutable(true)
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            targetFile.setExecutable(true)
            return "آپدیت از Mirror انجام شد (${StorageUtils.formatBytes(targetFile.length())})"
        } finally {
            if (tmpFile.exists()) tmpFile.delete()
            conn.disconnect()
        }
    }

    fun copyTorrentToCache(ctx: Context, uri: Uri): File {
        val dst = File(ctx.cacheDir, "picked_${System.currentTimeMillis()}.torrent")
        val inp = ctx.contentResolver.openInputStream(uri)
            ?: throw IOException("امکان خواندن فایل .torrent وجود ندارد.")
        inp.use { stream ->
            dst.outputStream().use { out -> stream.copyTo(out) }
        }
        return dst
    }

    fun listTorrentFiles(ctx: Context, torrentFile: File): List<TorrentFileEntry> {
        val ariaBin = File(ctx.applicationInfo.nativeLibraryDir, "libaria2c.so")
        if (!ariaBin.exists()) throw IOException("موتور aria2c در دسترس نیست.")

        val pb = ProcessBuilder(ariaBin.absolutePath, "--show-files=true", torrentFile.absolutePath)
        pb.environment()["LD_LIBRARY_PATH"] = LocalEngine.buildLdLibraryPath(ctx)
        pb.redirectErrorStream(true)
        val proc = pb.start()

        val result = mutableListOf<TorrentFileEntry>()
        val rowRegex = Regex("""^\s*(\d+)\|([^|]+)\|(.+)$""")
        val sizeRegex = Regex("""\(([^)]+)\)\s*$""")

        BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
            var line: String?
            var currentIndex = -1
            var currentPath = ""
            while (br.readLine().also { line = it } != null) {
                val ln = line ?: continue
                val m = rowRegex.find(ln)
                if (m != null) {
                    currentIndex = m.groupValues[1].toIntOrNull() ?: continue
                    val rest = m.groupValues[2].trim()
                    val sizeMatch = sizeRegex.find(m.groupValues[3])
                    val sizeText = sizeMatch?.groupValues?.get(1) ?: ""
                    currentPath = rest
                    result.add(TorrentFileEntry(currentIndex, currentPath, sizeText))
                } else if (currentIndex > 0 && ln.trim().startsWith("./")) {
                    val last = result.lastOrNull()
                    if (last != null && last.index == currentIndex) {
                        result[result.lastIndex] = last.copy(path = ln.trim())
                    }
                }
            }
        }
        proc.waitFor()
        return result
    }
}
