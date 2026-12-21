package com.ali.downloader

import android.content.Context
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale

// ==========================================
// ۱. تشخیص خودکار فایل تکراری و سیاست برخورد
// ==========================================
enum class DuplicatePolicy {
    AUTO_RENAME,
    SKIP,
    OVERWRITE
}

data class DuplicateCheckResult(
    val isDuplicateUrl: Boolean,
    val isDuplicateFile: Boolean,
    val resolvedName: String,
    val shouldProceed: Boolean
)

object DuplicateGuard {

    fun check(
        url: String,
        targetDir: File,
        desiredName: String,
        existingJobs: Collection<JSONObject>,
        policy: DuplicatePolicy
    ): DuplicateCheckResult {
        val cleanUrl = url.trim()
        val urlExists = existingJobs.any {
            it.optString("url").trim().equals(cleanUrl, ignoreCase = true) &&
                it.optString("status") !in listOf("error", "cancelled")
        }

        val targetFile = File(targetDir, desiredName)
        val fileExists = targetFile.exists()

        if (!urlExists && !fileExists) {
            return DuplicateCheckResult(false, false, desiredName, true)
        }

        return when (policy) {
            DuplicatePolicy.SKIP -> DuplicateCheckResult(
                isDuplicateUrl = urlExists,
                isDuplicateFile = fileExists,
                resolvedName = desiredName,
                shouldProceed = false
            )
            DuplicatePolicy.OVERWRITE -> DuplicateCheckResult(
                isDuplicateUrl = urlExists,
                isDuplicateFile = fileExists,
                resolvedName = desiredName,
                shouldProceed = true
            )
            DuplicatePolicy.AUTO_RENAME -> DuplicateCheckResult(
                isDuplicateUrl = urlExists,
                isDuplicateFile = fileExists,
                resolvedName = generateUniqueName(targetDir, desiredName),
                shouldProceed = true
            )
        }
    }

    fun generateUniqueName(dir: File, originalName: String): String {
        val dotIdx = originalName.lastIndexOf('.')
        val base = if (dotIdx > 0) originalName.substring(0, dotIdx) else originalName
        val ext = if (dotIdx > 0) originalName.substring(dotIdx) else ""
        var counter = 1
        var candidate = originalName
        while (File(dir, candidate).exists()) {
            candidate = "$base ($counter)$ext"
            counter++
        }
        return candidate
    }
}

// ==========================================
// ۲. استخراج‌کننده لینک از صفحه وب و فایل M3U
// ==========================================
data class GrabbedLink(
    val url: String,
    val fileName: String,
    val extension: String
)

object BulkLinkGrabber {

    val DEFAULT_EXTENSIONS = setOf(
        "mp4", "mkv", "webm", "avi", "mov",
        "mp3", "m4a", "flac", "ogg", "wav",
        "zip", "rar", "7z", "tar", "gz",
        "apk", "pdf", "epub", "iso", "m3u8"
    )

    private val urlRegex = Regex("""https?://[^\s"'<>()]+""", RegexOption.IGNORE_CASE)

    fun extractFromText(
        rawText: String,
        allowedExtensions: Set<String> = DEFAULT_EXTENSIONS
    ): List<GrabbedLink> {
        val seen = LinkedHashSet<String>()
        val results = mutableListOf<GrabbedLink>()

        urlRegex.findAll(rawText).forEach { match ->
            val clean = match.value.trimEnd('.', ',', ';', ']', '}')
            if (!seen.add(clean)) return@forEach

            val pathPart = clean.substringBefore('?').substringBefore('#')
            val name = pathPart.substringAfterLast('/', "")
            val ext = name.substringAfterLast('.', "").lowercase(Locale.US)

            if (allowedExtensions.isEmpty() || ext in allowedExtensions) {
                results.add(
                    GrabbedLink(
                        url = clean,
                        fileName = name.ifBlank { "file_${results.size + 1}.$ext" },
                        extension = ext
                    )
                )
            }
        }
        return results
    }

    fun fetchAndExtractFromWebPage(
        context: Context,
        pageUrl: String,
        allowedExtensions: Set<String> = DEFAULT_EXTENSIONS
    ): List<GrabbedLink> {
        val cfg = AppConfigStore.load(context)
        val conn = (URL(pageUrl).openConnection(cfg.toJavaProxy()) as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 10_000
            readTimeout = 12_000
            setRequestProperty("User-Agent", cfg.userAgent)
        }
        return try {
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            extractFromText(html, allowedExtensions)
        } finally {
            conn.disconnect()
        }
    }
}

// ==========================================
// ۳. تقسیم و ادغام فایل‌های حجیم
// ==========================================
object FileSplitMergeUtils {

    fun splitFile(
        source: File,
        chunkSizeBytes: Long,
        outputDir: File = source.parentFile ?: source.absoluteFile.parentFile!!,
        onProgress: (Int) -> Unit = {}
    ): List<File> {
        require(source.exists() && source.isFile) { "فایل مبدا پیدا نشد" }
        require(chunkSizeBytes >= 1024L * 1024L) { "حداقل اندازه هر قطعه ۱ مگابایت است" }

        if (!outputDir.exists()) outputDir.mkdirs()

        val totalSize = source.length().coerceAtLeast(1L)
        val parts = mutableListOf<File>()
        val buffer = ByteArray(64 * 1024)
        var totalRead = 0L
        var partIndex = 1

        BufferedInputStream(FileInputStream(source)).use { input ->
            while (totalRead < totalSize) {
                val partFile = File(
                    outputDir,
                    String.format(Locale.US, "%s.part%03d", source.name, partIndex)
                )
                var writtenForPart = 0L

                BufferedOutputStream(FileOutputStream(partFile)).use { output ->
                    while (writtenForPart < chunkSizeBytes) {
                        val toRead = minOf(
                            buffer.size.toLong(),
                            chunkSizeBytes - writtenForPart
                        ).toInt()
                        val read = input.read(buffer, 0, toRead)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        writtenForPart += read
                        totalRead += read
                        onProgress(((totalRead * 100L) / totalSize).toInt().coerceIn(0, 100))
                    }
                }

                if (writtenForPart > 0L) {
                    parts.add(partFile)
                    partIndex++
                } else {
                    partFile.delete()
                    break
                }
            }
        }
        return parts
    }

    fun mergeFiles(
        partFiles: List<File>,
        outputFile: File,
        onProgress: (Int) -> Unit = {}
    ): File {
        require(partFiles.isNotEmpty()) { "لیست قطعات خالی است" }
        val sorted = partFiles.sortedBy { it.name }
        val totalSize = sorted.sumOf { it.length() }.coerceAtLeast(1L)
        val buffer = ByteArray(64 * 1024)
        var written = 0L

        BufferedOutputStream(FileOutputStream(outputFile)).use { output ->
            for (part in sorted) {
                BufferedInputStream(FileInputStream(part)).use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        written += read
                        onProgress(((written * 100L) / totalSize).toInt().coerceIn(0, 100))
                    }
                }
            }
        }
        return outputFile
    }
}

// ==========================================
// ۴. پروفایل هوشمند سرعت روزانه / شبانه
// ==========================================
data class SpeedProfileConfig(
    val enabled: Boolean = false,
    val nightStartHour: Int = 1,
    val nightEndHour: Int = 7,
    val dayLimitKbps: Int = 500,
    val nightLimitKbps: Int = 0 // 0 = نامحدود
)

object SpeedProfileStore {
    private const val PREF_NAME = "ali_speed_profiles"

    fun load(context: Context): SpeedProfileConfig {
        val p = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return SpeedProfileConfig(
            enabled = p.getBoolean("enabled", false),
            nightStartHour = p.getInt("night_start", 1),
            nightEndHour = p.getInt("night_end", 7),
            dayLimitKbps = p.getInt("day_limit", 500),
            nightLimitKbps = p.getInt("night_limit", 0)
        )
    }

    fun save(context: Context, cfg: SpeedProfileConfig) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", cfg.enabled)
            .putInt("night_start", cfg.nightStartHour.coerceIn(0, 23))
            .putInt("night_end", cfg.nightEndHour.coerceIn(0, 23))
            .putInt("day_limit", cfg.dayLimitKbps.coerceAtLeast(0))
            .putInt("night_limit", cfg.nightLimitKbps.coerceAtLeast(0))
            .apply()
    }

    fun activeSpeedLimitKbps(context: Context, fallbackLimitKbps: Int): Int {
        val cfg = load(context)
        if (!cfg.enabled) return fallbackLimitKbps

        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val isNight = if (cfg.nightStartHour <= cfg.nightEndHour) {
            hour in cfg.nightStartHour until cfg.nightEndHour
        } else {
            hour >= cfg.nightStartHour || hour < cfg.nightEndHour
        }
        return if (isNight) cfg.nightLimitKbps else cfg.dayLimitKbps
    }
}

// ==========================================
// ۵. پاک‌ساز و ویرایشگر متادیتا با FFmpeg (-c copy)
// ==========================================
data class MetadataEditSpec(
    val stripAllTags: Boolean = true,
    val title: String = "",
    val artist: String = "",
    val comment: String = ""
)

object MediaMetadataBuilder {

    fun buildFfmpegArgs(
        inputPath: String,
        outputPath: String,
        spec: MetadataEditSpec
    ): List<String> {
        val args = mutableListOf("-y", "-i", inputPath)
        if (spec.stripAllTags) {
            args.addAll(listOf("-map_metadata", "-1"))
        }
        if (spec.title.isNotBlank()) {
            args.addAll(listOf("-metadata", "title=${spec.title.trim()}"))
        }
        if (spec.artist.isNotBlank()) {
            args.addAll(listOf("-metadata", "artist=${spec.artist.trim()}"))
        }
        if (spec.comment.isNotBlank()) {
            args.addAll(listOf("-metadata", "comment=${spec.comment.trim()}"))
        }
        args.addAll(listOf("-c", "copy", outputPath))
        return args
    }
}
