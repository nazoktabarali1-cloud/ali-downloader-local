package com.ali.downloader

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.util.Locale
import java.util.UUID

enum class StudioTaskType {
    COMPRESS,
    EXTRACT_MP3,
    TRIM,
    SPEED,
    SOFTSUB,
    HARDSUB
}

data class StudioTaskRequest(
    val type: StudioTaskType,
    val inputUri: Uri,
    val subtitleUri: Uri? = null,
    val crf: Int = 26,
    val trimStart: String = "00:00:00",
    val trimEnd: String = "00:00:30",
    val speed: Double = 1.5
)

object MediaStudio {

    @Volatile
    private var activeProc: Process? = null

    fun cancelActive() {
        try {
            activeProc?.destroyForcibly()
        } catch (_: Exception) {}
        activeProc = null
    }

    fun getFileName(ctx: Context, uri: Uri): String {
        var name = "media_${System.currentTimeMillis()}"
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) name = c.getString(idx) ?: name
            }
        }
        return name
    }

    fun runTask(
        ctx: Context,
        req: StudioTaskRequest,
        onStatus: (String) -> Unit
    ): Pair<String, String> {
        LocalEngine.initEngines(ctx.applicationContext)
        val ffmpegBin = File(ctx.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!ffmpegBin.exists()) {
            throw IOException("موتور libffmpeg.so در برنامه پیدا نشد.")
        }

        val workDir = File(ctx.filesDir, "studio_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        try {
            onStatus("در حال کپی فایل ورودی...")
            val origName = getFileName(ctx, req.inputUri)
            val baseName = origName.substringBeforeLast('.').replace(Regex("""[\\/*?:"<>|]+"""), "_").take(60)
            val inExt = origName.substringAfterLast('.', "mp4").lowercase(Locale.US)
            val inFile = File(workDir, "input.$inExt")
            copyUriToFile(ctx, req.inputUri, inFile)

            val subFile = req.subtitleUri?.let { sUri ->
                val sName = getFileName(ctx, sUri)
                val sExt = sName.substringAfterLast('.', "srt").lowercase(Locale.US)
                File(workDir, "sub.$sExt").also { copyUriToFile(ctx, sUri, it) }
            }

            val (outName, outFile, args) = when (req.type) {
                StudioTaskType.COMPRESS -> {
                    val out = File(workDir, "out.mp4")
                    Triple(
                        "${baseName}_crf${req.crf}.mp4",
                        out,
                        listOf(
                            "-y", "-i", inFile.absolutePath,
                            "-c:v", "libx264", "-preset", "veryfast", "-crf", req.crf.coerceIn(18, 36).toString(),
                            "-c:a", "aac", "-b:a", "128k",
                            out.absolutePath
                        )
                    )
                }
                StudioTaskType.EXTRACT_MP3 -> {
                    val out = File(workDir, "out.mp3")
                    Triple(
                        "${baseName}.mp3",
                        out,
                        listOf(
                            "-y", "-i", inFile.absolutePath,
                            "-vn", "-c:a", "libmp3lame", "-b:a", "192k",
                            out.absolutePath
                        )
                    )
                }
                StudioTaskType.TRIM -> {
                    val out = File(workDir, "out.mp4")
                    Triple(
                        "${baseName}_trim.mp4",
                        out,
                        listOf(
                            "-y", "-ss", req.trimStart.ifBlank { "00:00:00" },
                            "-to", req.trimEnd.ifBlank { "00:00:30" },
                            "-i", inFile.absolutePath,
                            "-c:v", "libx264", "-preset", "veryfast", "-crf", "23",
                            "-c:a", "aac", "-b:a", "128k",
                            out.absolutePath
                        )
                    )
                }
                StudioTaskType.SPEED -> {
                    val out = File(workDir, "out.mp4")
                    val spd = req.speed.coerceIn(0.5, 2.0)
                    val pts = String.format(Locale.US, "%.4f", 1.0 / spd)
                    val atempo = String.format(Locale.US, "%.2f", spd)
                    Triple(
                        "${baseName}_${atempo}x.mp4",
                        out,
                        listOf(
                            "-y", "-i", inFile.absolutePath,
                            "-vf", "setpts=$pts*PTS",
                            "-af", "atempo=$atempo",
                            "-c:v", "libx264", "-preset", "veryfast", "-crf", "24",
                            "-c:a", "aac", "-b:a", "128k",
                            out.absolutePath
                        )
                    )
                }
                StudioTaskType.SOFTSUB -> {
                    if (subFile == null) throw IOException("ابتدا فایل زیرنویس (SRT/VTT) را انتخاب کن.")
                    val out = File(workDir, "out.mkv")
                    Triple(
                        "${baseName}_softsub.mkv",
                        out,
                        listOf(
                            "-y", "-i", inFile.absolutePath,
                            "-i", subFile.absolutePath,
                            "-c", "copy", "-c:s", "srt",
                            out.absolutePath
                        )
                    )
                }
                StudioTaskType.HARDSUB -> {
                    if (subFile == null) throw IOException("ابتدا فایل زیرنویس (SRT/ASS) را انتخاب کن.")
                    val out = File(workDir, "out.mp4")
                    val escapedSub = subFile.absolutePath.replace(":", "\\:").replace("'", "\\'")
                    Triple(
                        "${baseName}_hardsub.mp4",
                        out,
                        listOf(
                            "-y", "-i", inFile.absolutePath,
                            "-vf", "subtitles='$escapedSub'",
                            "-c:v", "libx264", "-preset", "veryfast", "-crf", "24",
                            "-c:a", "aac", "-b:a", "128k",
                            out.absolutePath
                        )
                    )
                }
            }

            onStatus("در حال پردازش با FFmpeg...")
            val cmd = mutableListOf(ffmpegBin.absolutePath).apply { addAll(args) }
            val pb = ProcessBuilder(cmd)
            pb.environment()["LD_LIBRARY_PATH"] = LocalEngine.buildLdLibraryPath(ctx)
            pb.redirectErrorStream(true)
            val proc = pb.start()
            activeProc = proc

            var lastTimeLine = ""
            BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                var line: String?
                while (br.readLine().also { line = it } != null) {
                    val ln = line ?: continue
                    if (ln.contains("time=")) {
                        val t = Regex("""time=([0-9:.]+)""").find(ln)?.groupValues?.getOrNull(1)
                        if (!t.isNullOrBlank() && t != lastTimeLine) {
                            lastTimeLine = t
                            onStatus("در حال پردازش FFmpeg... (زمان: $t)")
                        }
                    }
                }
            }

            val rc = proc.waitFor()
            activeProc = null
            if (rc != 0 || !outFile.exists() || outFile.length() == 0L) {
                throw IOException("خطای FFmpeg در پردازش فایل (کد $rc)")
            }

            onStatus("در حال ذخیره در Downloads/AliDownloader/Studio...")
            val savedUri = saveStudioOutput(ctx, outFile, outName)
            LocalEngine.addLog(ctx, "info", "STUDIO", "پردازش تکمیل شد: $outName")
            return outName to savedUri
        } finally {
            activeProc = null
            workDir.deleteRecursively()
        }
    }

    private fun copyUriToFile(ctx: Context, uri: Uri, dst: File) {
        val inp = ctx.contentResolver.openInputStream(uri)
            ?: throw IOException("امکان خواندن فایل انتخابی وجود ندارد.")
        inp.use { stream ->
            dst.outputStream().use { out -> stream.copyTo(out) }
        }
    }

    private fun saveStudioOutput(ctx: Context, src: File, fileName: String): String {
        val ext = File(fileName).extension.lowercase(Locale.US)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AliDownloader/Studio")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("خطا در ایجاد فایل خروجی در حافظه.")
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                src.inputStream().use { inp -> inp.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            ctx.contentResolver.update(uri, values, null, null)
            return uri.toString()
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "AliDownloader/Studio"
            ).apply { mkdirs() }
            val dst = File(dir, fileName)
            src.copyTo(dst, overwrite = true)
            MediaScannerConnection.scanFile(ctx, arrayOf(dst.absolutePath), arrayOf(mime), null)
            return Uri.fromFile(dst).toString()
        }
    }
}
