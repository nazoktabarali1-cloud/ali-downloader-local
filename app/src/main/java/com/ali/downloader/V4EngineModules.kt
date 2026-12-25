package com.ali.downloader

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

// ==========================================
// 1. نگهبان هوشمند Wi-Fi و باتری (Smart Guard)
// ==========================================
data class SmartGuardConfig(
    val wifiOnly: Boolean = false,
    val pauseLowBattery: Boolean = false,
    val minBatteryPercent: Int = 15
)

object SmartGuardStore {
    private const val PREF = "ali_v4_smart_guard"

    fun load(context: Context): SmartGuardConfig {
        val p = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return SmartGuardConfig(
            wifiOnly = p.getBoolean("wifi_only", false),
            pauseLowBattery = p.getBoolean("pause_low_bat", false),
            minBatteryPercent = p.getInt("min_bat", 15)
        )
    }

    fun save(context: Context, cfg: SmartGuardConfig) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean("wifi_only", cfg.wifiOnly)
            .putBoolean("pause_low_bat", cfg.pauseLowBattery)
            .putInt("min_bat", cfg.minBatteryPercent.coerceIn(5, 50))
            .apply()
    }

    fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }
        @Suppress("DEPRECATION")
        val info = cm.activeNetworkInfo ?: return false
        @Suppress("DEPRECATION")
        return info.isConnected && info.type == ConnectivityManager.TYPE_WIFI
    }

    fun getBatteryPercent(context: Context): Int {
        val ifilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val status = context.registerReceiver(null, ifilter) ?: return 100
        val level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) (level * 100) / scale else 100
    }

    fun isCharging(context: Context): Boolean {
        val ifilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val status = context.registerReceiver(null, ifilter) ?: return false
        val plugged = status.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        return plugged != 0
    }

    fun checkCanDownload(context: Context): Pair<Boolean, String> {
        val cfg = load(context)
        if (cfg.wifiOnly && !isOnWifi(context)) {
            return false to "متوقف‌شده توسط نگهبان هوشمند: اتصال Wi-Fi برقرار نیست"
        }
        if (cfg.pauseLowBattery && !isCharging(context)) {
            val bat = getBatteryPercent(context)
            if (bat <= cfg.minBatteryPercent) {
                return false to "متوقف‌شده توسط نگهبان هوشمند: شارژ باتری کم است ($bat%)"
            }
        }
        return true to "OK"
    }
}

// ==========================================
// 2. پریست‌های آماده FFmpeg (Social Presets)
// ==========================================
enum class SocialPreset(val id: String, val label: String, val outputExt: String) {
    TELEGRAM_COMPACT("tg_compact", "تلگرام (زیر ۵۰ مگ)", "mp4"),
    INSTAGRAM_REELS("ig_reels", "ریلز اینستاگرام 9:16", "mp4"),
    TELEGRAM_VOICE("tg_voice", "ویس تلگرام (OGG Opus)", "ogg"),
    FAST_MP4("fast_mp4", "تبدیل سریع به MP4", "mp4")
}

object SocialPresetBuilder {
    fun buildFfmpegArgs(inputPath: String, outputPath: String, preset: SocialPreset): List<String> {
        return when (preset) {
            SocialPreset.TELEGRAM_COMPACT -> listOf(
                "-y", "-i", inputPath,
                "-vf", "scale='min(1280,iw)':-2",
                "-c:v", "libx264", "-preset", "veryfast", "-crf", "28",
                "-c:a", "aac", "-b:a", "96k",
                "-movflags", "+faststart",
                outputPath
            )
            SocialPreset.INSTAGRAM_REELS -> listOf(
                "-y", "-i", inputPath,
                "-vf", "scale=1080:1920:force_original_aspect_ratio=decrease,pad=1080:1920:(ow-iw)/2:(oh-ih)/2:black",
                "-c:v", "libx264", "-preset", "veryfast", "-crf", "23",
                "-c:a", "aac", "-b:a", "128k",
                "-movflags", "+faststart",
                outputPath
            )
            SocialPreset.TELEGRAM_VOICE -> listOf(
                "-y", "-i", inputPath,
                "-vn", "-c:a", "libopus", "-b:a", "48k", "-ac", "1", "-ar", "48000",
                outputPath
            )
            SocialPreset.FAST_MP4 -> listOf(
                "-y", "-i", inputPath,
                "-c", "copy", "-movflags", "+faststart",
                outputPath
            )
        }
    }
}

// ==========================================
// 3. همگام‌سازی ابری (Cloud Sync)
// ==========================================
data class CloudSyncConfig(
    val serverUrl: String = "https://ali-office.onrender.com/api/v1/ali-downloader",
    val syncToken: String = "",
    val lastSyncTime: Long = 0L
)

object CloudSyncManager {
    private const val PREF = "ali_v4_cloud_sync"

    fun load(context: Context): CloudSyncConfig {
        val p = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return CloudSyncConfig(
            serverUrl = p.getString("server_url", "https://ali-office.onrender.com/api/v1/ali-downloader")
                ?: "https://ali-office.onrender.com/api/v1/ali-downloader",
            syncToken = p.getString("sync_token", "") ?: "",
            lastSyncTime = p.getLong("last_sync", 0L)
        )
    }

    fun save(context: Context, cfg: CloudSyncConfig) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("server_url", cfg.serverUrl.trim().trimEnd('/'))
            .putString("sync_token", cfg.syncToken.trim())
            .putLong("last_sync", cfg.lastSyncTime)
            .apply()
    }

    fun pushState(context: Context, jobs: List<JSONObject>, rules: List<DownloadRule>): String {
        val cfg = load(context)
        val body = JSONObject().apply {
            put("app", "ali-downloader")
            put("version", "4.0.0")
            put("updated_at", System.currentTimeMillis())
            put("jobs", JSONArray(jobs.take(100)))
            put("rules", JSONArray().apply { rules.forEach { put(it.toJson()) } })
        }
        val endpoint = "${cfg.serverUrl.trimEnd('/')}/sync"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 12_000
            readTimeout = 15_000
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            if (cfg.syncToken.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${cfg.syncToken}")
            }
        }
        return try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code in 200..299) {
                save(context, cfg.copy(lastSyncTime = System.currentTimeMillis()))
                "همگام‌سازی موفق (HTTP $code)"
            } else {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() }?.take(120).orEmpty()
                "پاسخ سرور: HTTP $code ${if (err.isNotBlank()) "- $err" else ""}"
            }
        } finally {
            conn.disconnect()
        }
    }

    fun pullState(context: Context): JSONObject {
        val cfg = load(context)
        val endpoint = "${cfg.serverUrl.trimEnd('/')}/sync"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12_000
            readTimeout = 15_000
            if (cfg.syncToken.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${cfg.syncToken}")
            }
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("خطای سرور: HTTP $code")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            save(context, cfg.copy(lastSyncTime = System.currentTimeMillis()))
            JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }
}

// ==========================================
// 4. قوانین هوشمند پوشه‌بندی و گاوصندوق خصوصی (.nomedia)
// ==========================================
data class DownloadRule(
    val id: String,
    val matchPattern: String, // دامنه یا پسوند مثل github.com یا .pdf
    val targetFolder: String, // مثلاً Dev یا Books یا Vault
    val isPrivateVault: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("match", matchPattern)
        .put("folder", targetFolder)
        .put("private", isPrivateVault)

    companion object {
        fun fromJson(o: JSONObject): DownloadRule = DownloadRule(
            id = o.optString("id", System.currentTimeMillis().toString()),
            matchPattern = o.optString("match", ""),
            targetFolder = o.optString("folder", "General"),
            isPrivateVault = o.optBoolean("private", false)
        )
    }
}

object AutoRuleOrganizer {
    private const val PREF = "ali_v4_auto_rules"

    fun load(context: Context): List<DownloadRule> {
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("rules", null)
        if (raw.isNullOrBlank()) {
            return listOf(
                DownloadRule("r1", "github.com", "Dev", false),
                DownloadRule("r2", ".pdf", "Books", false),
                DownloadRule("r3", ".apk", "Apps", false)
            )
        }
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(DownloadRule::fromJson) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(context: Context, rules: List<DownloadRule>) {
        val arr = JSONArray()
        rules.forEach { arr.put(it.toJson()) }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putString("rules", arr.toString())
            .apply()
    }

    fun resolveFolder(context: Context, url: String, fileName: String): Pair<String, Boolean> {
        val lowUrl = url.lowercase(Locale.US)
        val lowName = fileName.lowercase(Locale.US)
        val matched = load(context).firstOrNull { rule ->
            val p = rule.matchPattern.trim().lowercase(Locale.US)
            p.isNotBlank() && (lowUrl.contains(p) || lowName.contains(p))
        }
        return if (matched != null) {
            matched.targetFolder.ifBlank { "General" } to matched.isPrivateVault
        } else {
            "" to false
        }
    }

    fun ensureNomedia(dir: File) {
        if (!dir.exists()) dir.mkdirs()
        val nomedia = File(dir, ".nomedia")
        if (!nomedia.exists()) {
            try { nomedia.createNewFile() } catch (_: Exception) {}
        }
    }
}

// ==========================================
// 5. چندسروری و هدرهای سفارشی (Multi-Mirror & Custom Headers)
// ==========================================
data class AdvancedRequestOptions(
    val mirrors: List<String> = emptyList(),
    val referer: String = "",
    val origin: String = "",
    val authorization: String = "",
    val customCookie: String = "",
    val expectedHash: String = "",
    val hashAlgo: String = "SHA-256",
    val privateVault: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("mirrors", JSONArray(mirrors))
        put("referer", referer)
        put("origin", origin)
        put("authorization", authorization)
        put("custom_cookie", customCookie)
        put("expected_hash", expectedHash)
        put("hash_algo", hashAlgo)
        put("private_vault", privateVault)
    }

    fun buildAria2Args(): List<String> {
        val args = mutableListOf<String>()
        if (referer.isNotBlank()) args.add("--referer=$referer")
        if (origin.isNotBlank()) args.add("--header=Origin: $origin")
        if (authorization.isNotBlank()) args.add("--header=Authorization: $authorization")
        if (customCookie.isNotBlank()) args.add("--header=Cookie: $customCookie")
        return args
    }
}

// ==========================================
// 6. تایید خودکار سلامت فایل (Auto Checksum Verifier)
// ==========================================
data class ChecksumResult(
    val matched: Boolean,
    val algorithm: String,
    val expected: String,
    val actual: String
)

object AutoChecksumVerifier {
    fun verifyFile(file: File, expectedHash: String, algorithm: String = "SHA-256"): ChecksumResult {
        val cleanExpected = expectedHash.trim().lowercase(Locale.US)
        val algo = if (algorithm.equals("MD5", true)) "MD5" else "SHA-256"
        val md = MessageDigest.getInstance(algo)
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { inp ->
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        val actual = md.digest().joinToString("") { "%02x".format(it) }
        return ChecksumResult(
            matched = cleanExpected.isBlank() || actual.equals(cleanExpected, ignoreCase = true),
            algorithm = algo,
            expected = cleanExpected,
            actual = actual
        )
    }
}

// ==========================================
// 7. داشبورد آمار و رکوردها (Analytics Store)
// ==========================================
data class AnalyticsSnapshot(
    val totalDownloadedBytes: Long,
    val completedCount: Int,
    val peakSpeedBps: Long,
    val categoryBytes: Map<String, Long>
)

object AnalyticsStore {
    private const val PREF = "ali_v4_analytics"

    fun recordCompleted(context: Context, category: String, sizeBytes: Long, peakBps: Long) {
        val p = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val safeCat = category.ifBlank { "other" }.lowercase(Locale.US)
        val total = p.getLong("total_bytes", 0L) + sizeBytes.coerceAtLeast(0L)
        val count = p.getInt("completed_count", 0) + 1
        val peak = maxOf(p.getLong("peak_bps", 0L), peakBps)
        val catTotal = p.getLong("cat_$safeCat", 0L) + sizeBytes.coerceAtLeast(0L)

        p.edit()
            .putLong("total_bytes", total)
            .putInt("completed_count", count)
            .putLong("peak_bps", peak)
            .putLong("cat_$safeCat", catTotal)
            .apply()
    }

    fun snapshot(context: Context): AnalyticsSnapshot {
        val p = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val cats = listOf("video", "audio", "torrent", "archive", "document", "apk", "other")
        val map = linkedMapOf<String, Long>()
        cats.forEach { c ->
            val v = p.getLong("cat_$c", 0L)
            if (v > 0L) map[c] = v
        }
        return AnalyticsSnapshot(
            totalDownloadedBytes = p.getLong("total_bytes", 0L),
            completedCount = p.getInt("completed_count", 0),
            peakSpeedBps = p.getLong("peak_bps", 0L),
            categoryBytes = map
        )
    }

    fun reset(context: Context) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
