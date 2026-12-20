package com.ali.downloader

import android.content.Context
import android.os.Environment
import android.os.StatFs
import java.io.File
import java.util.Locale

object StorageUtils {

    fun getCategoryFolderName(category: String): String = when (category) {
        "video" -> "Videos"
        "audio" -> "Audio"
        "image" -> "Images"
        "archive" -> "Archives"
        "document" -> "Documents"
        "apk" -> "Apps"
        "torrent" -> "Torrents"
        else -> "Other"
    }

    fun getFreeSpaceBytes(ctx: Context): Long {
        return try {
            val target = Environment.getExternalStorageDirectory() ?: ctx.filesDir
            val stat = StatFs(target.absolutePath)
            stat.availableBytes
        } catch (_: Exception) {
            0L
        }
    }

    fun getTotalSpaceBytes(ctx: Context): Long {
        return try {
            val target = Environment.getExternalStorageDirectory() ?: ctx.filesDir
            val stat = StatFs(target.absolutePath)
            stat.totalBytes
        } catch (_: Exception) {
            0L
        }
    }

    fun getPartialRoot(ctx: Context): File = File(ctx.filesDir, "partial").apply { mkdirs() }

    fun getPartialSizeBytes(ctx: Context): Long {
        val root = getPartialRoot(ctx)
        if (!root.exists()) return 0L
        return root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun cleanOrphanedPartials(ctx: Context, activeJobIds: Set<String>): Long {
        val root = getPartialRoot(ctx)
        if (!root.exists()) return 0L
        var freed = 0L
        root.listFiles()?.forEach { dir ->
            val name = dir.name
            if (name.startsWith("job_")) {
                val id = name.removePrefix("job_")
                if (!activeJobIds.contains(id)) {
                    freed += dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                    dir.deleteRecursively()
                }
            }
        }
        return freed
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = bytes.toDouble()
        var idx = 0
        while (v >= 1024 && idx < units.lastIndex) {
            v /= 1024.0
            idx++
        }
        return if (idx >= 2) {
            String.format(Locale.US, "%.2f %s", v, units[idx])
        } else {
            String.format(Locale.US, "%.0f %s", v, units[idx])
        }
    }
}
