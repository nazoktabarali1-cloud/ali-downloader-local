package com.ali.downloader

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog as ComposeDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

private val DlgGlassFill = Color(0xFF0A0F18)
private val DlgGlassBorder = Color(0x2EFFFFFF)
private val DlgCyan = Color(0xFF38BDF8)
private val DlgOk = Color(0xFF22C55E)
private val DlgWarn = Color(0xFFF59E0B)
private val DlgErr = Color(0xFFEF4444)
private val DlgPurple = Color(0xFFA855F7)
private val DlgMuted = Color(0xFF94A3B8)

// ==========================================
// ذخیره سیاست فایل تکراری و قفل PIN
// ==========================================
object DuplicatePolicyStore {
    private const val PREF = "ali_dup_policy"

    fun load(context: Context): DuplicatePolicy {
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("policy", DuplicatePolicy.AUTO_RENAME.name)
        return try {
            DuplicatePolicy.valueOf(raw ?: DuplicatePolicy.AUTO_RENAME.name)
        } catch (_: Exception) {
            DuplicatePolicy.AUTO_RENAME
        }
    }

    fun save(context: Context, policy: DuplicatePolicy) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putString("policy", policy.name)
            .apply()
    }
}

object PinLockStore {
    private const val PREF = "ali_pin_lock"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean("enabled", false) &&
            getPin(context).length == 4

    fun getPin(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("pin", "") ?: ""

    fun save(context: Context, enabled: Boolean, pin: String) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", enabled && pin.length == 4)
            .putString("pin", pin.take(4))
            .apply()
    }
}

// ==========================================
// الگوساز لینک دسته‌ای (مثلاً ep[01-12].mp4 یا [a-f])
// ==========================================
fun expandBatchPattern(rawInput: String): List<String> {
    val numRegex = Regex("""\[(\d+)-(\d+)]""")
    val charRegex = Regex("""\[([a-zA-Z])-([a-zA-Z])]""")
    val out = mutableListOf<String>()

    rawInput.lines().map { it.trim() }.filter { it.isNotBlank() }.forEach { line ->
        val numMatch = numRegex.find(line)
        val charMatch = charRegex.find(line)
        when {
            numMatch != null -> {
                val startStr = numMatch.groupValues[1]
                val endStr = numMatch.groupValues[2]
                val start = startStr.toIntOrNull() ?: 1
                val end = endStr.toIntOrNull() ?: start
                val padWidth = if (startStr.startsWith("0")) startStr.length else 0
                val range = if (start <= end) start..minOf(end, start + 199) else start downTo maxOf(end, start - 199)
                for (n in range) {
                    val token = if (padWidth > 0) n.toString().padStart(padWidth, '0') else n.toString()
                    out.add(line.replaceRange(numMatch.range, token))
                }
            }
            charMatch != null -> {
                val c1 = charMatch.groupValues[1].first()
                val c2 = charMatch.groupValues[2].first()
                val range = if (c1 <= c2) c1..c2 else c1 downTo c2
                for (ch in range) {
                    out.add(line.replaceRange(charMatch.range, ch.toString()))
                }
            }
            else -> out.add(line)
        }
    }
    return out
}

// ==========================================
// صفحه قفل ۴ رقمی (PIN Overlay)
// ==========================================
@Composable
fun PinLockOverlay(
    expectedPin: String,
    onUnlocked: () -> Unit
) {
    var entered by remember { mutableStateOf("") }
    var errText by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xF8000000)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .clip(RoundedCornerShape(22.dp))
                .background(DlgGlassFill)
                .border(1.dp, DlgGlassBorder, RoundedCornerShape(22.dp))
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("قفل امنیتی Ali Downloader Pro", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = DlgCyan)
            Spacer(Modifier.height(6.dp))
            Text("رمز ۴ رقمی را وارد کن", fontSize = 12.sp, color = DlgMuted)
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = entered,
                onValueChange = { v ->
                    val digits = v.filter { it.isDigit() }.take(4)
                    entered = digits
                    errText = ""
                    if (digits.length == 4) {
                        if (digits == expectedPin) {
                            onUnlocked()
                        } else {
                            errText = "رمز اشتباه است"
                            entered = ""
                        }
                    }
                },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                placeholder = { Text("••••", color = DlgMuted) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            )
            if (errText.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(errText, fontSize = 11.sp, color = DlgErr)
            }
        }
    }
}

// ==========================================
// دیالوگ ۱: شکارچی لینک از صفحه وب و فایل M3U
// ==========================================
@Composable
fun BulkGrabberDialog(
    onDismiss: () -> Unit,
    onEnqueueUrls: (List<String>) -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pageUrl by remember { mutableStateOf("") }
    var rawText by remember { mutableStateOf("") }
    var extFilter by remember { mutableStateOf("all") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var links by remember { mutableStateOf<List<GrabbedLink>>(emptyList()) }
    val selected = remember { mutableStateMapOf<String, Boolean>() }

    val extSets = mapOf(
        "all" to BulkLinkGrabber.DEFAULT_EXTENSIONS,
        "video" to setOf("mp4", "mkv", "webm", "avi", "mov", "m3u8"),
        "audio" to setOf("mp3", "m4a", "flac", "ogg", "wav"),
        "archive" to setOf("zip", "rar", "7z", "tar", "gz", "apk", "pdf")
    )

    ComposeDialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(DlgGlassFill)
                .border(1.dp, DlgGlassBorder, RoundedCornerShape(20.dp))
                .padding(14.dp)
        ) {
            Text("شکارچی لینک از صفحه وب / M3U", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = DlgCyan)
            Spacer(Modifier.height(8.dp))

            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DlgChip("همه", extFilter == "all") { extFilter = "all" }
                DlgChip("ویدیو", extFilter == "video") { extFilter = "video" }
                DlgChip("صوت", extFilter == "audio") { extFilter = "audio" }
                DlgChip("آرشیو/فایل", extFilter == "archive") { extFilter = "archive" }
            }

            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = pageUrl,
                onValueChange = { pageUrl = it },
                singleLine = true,
                label = { Text("آدرس صفحه وب (اختیاری)", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = rawText,
                onValueChange = { rawText = it },
                label = { Text("یا متن خام / محتوای M3U", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth().height(76.dp),
                shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(8.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DlgButton(
                    text = if (busy) "در حال اسکن..." else "اسکن صفحه وب",
                    color = DlgCyan,
                    enabled = !busy && pageUrl.startsWith("http"),
                    modifier = Modifier.weight(1f)
                ) {
                    busy = true
                    status = "در حال دریافت صفحه..."
                    scope.launch {
                        try {
                            val found = withContext(Dispatchers.IO) {
                                BulkLinkGrabber.fetchAndExtractFromWebPage(
                                    ctx,
                                    pageUrl.trim(),
                                    extSets[extFilter] ?: BulkLinkGrabber.DEFAULT_EXTENSIONS
                                )
                            }
                            links = found
                            selected.clear()
                            found.forEach { selected[it.url] = true }
                            status = "${found.size} لینک شناسایی شد"
                        } catch (e: Exception) {
                            status = "خطا: ${e.message ?: "نامشخص"}"
                        } finally {
                            busy = false
                        }
                    }
                }
                DlgButton(
                    text = "استخراج از متن",
                    color = DlgPurple,
                    enabled = !busy && rawText.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) {
                    val found = BulkLinkGrabber.extractFromText(
                        rawText,
                        extSets[extFilter] ?: BulkLinkGrabber.DEFAULT_EXTENSIONS
                    )
                    links = found
                    selected.clear()
                    found.forEach { selected[it.url] = true }
                    status = "${found.size} لینک استخراج شد"
                }
            }

            if (status.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(status, fontSize = 11.sp, color = DlgWarn)
            }

            if (links.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                LazyColumn(modifier = Modifier.heightIn(max = 190.dp)) {
                    items(links.size) { i ->
                        val item = links[i]
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = selected[item.url] == true,
                                onCheckedChange = { selected[item.url] = it }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.fileName, fontSize = 11.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.extension.uppercase(Locale.US), fontSize = 9.sp, color = DlgCyan)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val chosenCount = links.count { selected[it.url] == true }
                DlgButton(
                    text = "دانلود ($chosenCount)",
                    color = DlgOk,
                    enabled = chosenCount > 0 && !busy,
                    modifier = Modifier.weight(1f)
                ) {
                    val urls = links.filter { selected[it.url] == true }.map { it.url }
                    onEnqueueUrls(urls)
                }
                DlgButton("بستن", DlgErr, enabled = !busy, modifier = Modifier.weight(0.6f)) {
                    onDismiss()
                }
            }
        }
    }
}

// ==========================================
// دیالوگ ۲: تقسیم و ادغام فایل‌های حجیم
// ==========================================
@Composable
fun FileSplitMergeDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf("split") }
    var splitUri by remember { mutableStateOf<Uri?>(null) }
    var mergeUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var chunkMb by remember { mutableStateOf("50") }
    var progress by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    val pickSingle = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) splitUri = uri
    }
    val pickMultiple = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) mergeUris = uris
    }

    ComposeDialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(DlgGlassFill)
                .border(1.dp, DlgGlassBorder, RoundedCornerShape(20.dp))
                .padding(14.dp)
        ) {
            Text("تقسیم و ادغام فایل‌های حجیم", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = DlgCyan)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DlgChip("تقسیم (Split)", mode == "split", Modifier.weight(1f)) { mode = "split" }
                DlgChip("ادغام (Merge)", mode == "merge", Modifier.weight(1f)) { mode = "merge" }
            }
            Spacer(Modifier.height(10.dp))

            if (mode == "split") {
                DlgButton(
                    text = splitUri?.let { "فایل: ${queryDisplayName(ctx, it).take(22)}" } ?: "انتخاب فایل برای تقسیم",
                    color = DlgCyan,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) { pickSingle.launch(arrayOf("*/*")) }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = chunkMb,
                    onValueChange = { chunkMb = it.filter { c -> c.isDigit() } },
                    singleLine = true,
                    label = { Text("اندازه هر قطعه (مگابایت)", fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )
            } else {
                DlgButton(
                    text = if (mergeUris.isEmpty()) "انتخاب قطعات (.part001...)" else "${mergeUris.size} قطعه انتخاب شد",
                    color = DlgPurple,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) { pickMultiple.launch(arrayOf("*/*")) }
            }

            if (busy || progress > 0) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { (progress / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)),
                    color = DlgOk
                )
            }
            if (status.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(status, fontSize = 11.sp, color = DlgWarn)
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DlgButton(
                    text = if (busy) "در حال پردازش..." else "شروع",
                    color = DlgOk,
                    enabled = !busy && ((mode == "split" && splitUri != null) || (mode == "merge" && mergeUris.size >= 2)),
                    modifier = Modifier.weight(1f)
                ) {
                    busy = true
                    progress = 0
                    status = "در حال آماده‌سازی..."
                    scope.launch {
                        try {
                            val resultMsg = withContext(Dispatchers.IO) {
                                val workDir = File(ctx.cacheDir, "split_merge_work").apply {
                                    deleteRecursively()
                                    mkdirs()
                                }
                                if (mode == "split") {
                                    val uri = splitUri!!
                                    val name = queryDisplayName(ctx, uri)
                                    val srcFile = copyUriToFile(ctx, uri, File(workDir, name))
                                    val bytesPerChunk = (chunkMb.toLongOrNull()?.coerceAtLeast(1L) ?: 50L) * 1024L * 1024L
                                    val outDir = File(workDir, "parts").apply { mkdirs() }
                                    val parts = FileSplitMergeUtils.splitFile(srcFile, bytesPerChunk, outDir) { p ->
                                        progress = p
                                    }
                                    parts.forEach { part ->
                                        saveFileToDownloads(ctx, part, part.name, "application/octet-stream")
                                    }
                                    workDir.deleteRecursively()
                                    "تکمیل شد: ${parts.size} قطعه در پوشه Downloads/AliDownloader ذخیره شد"
                                } else {
                                    val copiedParts = mergeUris.mapIndexed { idx, uri ->
                                        val name = queryDisplayName(ctx, uri).ifBlank { "part_${idx + 1}" }
                                        copyUriToFile(ctx, uri, File(workDir, name))
                                    }
                                    val firstName = copiedParts.sortedBy { it.name }.first().name
                                    val outName = firstName.substringBeforeLast(".part").ifBlank { "merged_${System.currentTimeMillis()}.bin" }
                                    val mergedFile = File(workDir, outName)
                                    FileSplitMergeUtils.mergeFiles(copiedParts, mergedFile) { p ->
                                        progress = p
                                    }
                                    saveFileToDownloads(ctx, mergedFile, outName, "application/octet-stream")
                                    workDir.deleteRecursively()
                                    "ادغام کامل شد و با نام $outName در Downloads/AliDownloader ذخیره شد"
                                }
                            }
                            status = resultMsg
                        } catch (e: Exception) {
                            status = "خطا: ${e.message ?: "نامشخص"}"
                        } finally {
                            busy = false
                        }
                    }
                }
                DlgButton("بستن", DlgErr, enabled = !busy, modifier = Modifier.weight(0.6f)) { onDismiss() }
            }
        }
    }
}

// ==========================================
// دیالوگ ۳: پاک‌ساز و ویرایشگر متادیتا (FFmpeg -c copy)
// ==========================================
@Composable
fun MetadataEditorDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var inputUri by remember { mutableStateOf<Uri?>(null) }
    var stripAll by remember { mutableStateOf(true) }
    var title by remember { mutableStateOf("") }
    var artist by remember { mutableStateOf("") }
    var comment by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) inputUri = uri
    }

    ComposeDialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(DlgGlassFill)
                .border(1.dp, DlgGlassBorder, RoundedCornerShape(20.dp))
                .padding(14.dp)
        ) {
            Text("پاک‌ساز و ویرایشگر متادیتا (-c copy)", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = DlgCyan)
            Spacer(Modifier.height(8.dp))
            DlgButton(
                text = inputUri?.let { "فایل: ${queryDisplayName(ctx, it).take(22)}" } ?: "انتخاب ویدیو یا فایل صوتی",
                color = DlgCyan,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) { picker.launch(arrayOf("video/*", "audio/*")) }

            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("حذف کامل تگ‌های تبلیغاتی قبلی", fontSize = 12.sp, color = Color.White)
                Switch(checked = stripAll, onCheckedChange = { stripAll = it })
            }
            OutlinedTextField(
                value = title, onValueChange = { title = it },
                singleLine = true, label = { Text("عنوان جدید (Title)", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = artist, onValueChange = { artist = it },
                singleLine = true, label = { Text("سازنده / هنرمند (Artist)", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = comment, onValueChange = { comment = it },
                singleLine = true, label = { Text("توضیح (Comment)", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)
            )

            if (status.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(status, fontSize = 11.sp, color = DlgWarn)
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DlgButton(
                    text = if (busy) "در حال اجرا..." else "اعمال بدون افت کیفیت",
                    color = DlgOk,
                    enabled = !busy && inputUri != null,
                    modifier = Modifier.weight(1f)
                ) {
                    busy = true
                    status = "در حال اجرای FFmpeg..."
                    scope.launch {
                        try {
                            val msg = withContext(Dispatchers.IO) {
                                LocalEngine.initEngines(ctx)
                                val ffmpegBin = findFfmpegBinary(ctx)
                                    ?: throw IllegalStateException("باینری FFmpeg پیدا نشد")
                                val workDir = File(ctx.cacheDir, "meta_work").apply {
                                    deleteRecursively()
                                    mkdirs()
                                }
                                val origName = queryDisplayName(ctx, inputUri!!)
                                val srcFile = copyUriToFile(ctx, inputUri!!, File(workDir, origName))
                                val outName = "clean_$origName"
                                val outFile = File(workDir, outName)

                                val args = MediaMetadataBuilder.buildFfmpegArgs(
                                    inputPath = srcFile.absolutePath,
                                    outputPath = outFile.absolutePath,
                                    spec = MetadataEditSpec(
                                        stripAllTags = stripAll,
                                        title = title,
                                        artist = artist,
                                        comment = comment
                                    )
                                )
                                val pb = ProcessBuilder(listOf(ffmpegBin.absolutePath) + args)
                                pb.redirectErrorStream(true)
                                val env = pb.environment()
                                val libDir = File(ctx.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib").absolutePath
                                env["LD_LIBRARY_PATH"] = "${ctx.applicationInfo.nativeLibraryDir}:$libDir"
                                val proc = pb.start()
                                val procOut = proc.inputStream.bufferedReader().use { it.readText() }
                                val rc = proc.waitFor()
                                if (rc != 0 || !outFile.exists()) {
                                    throw IllegalStateException("خطای FFmpeg ($rc): ${procOut.takeLast(180)}")
                                }
                                saveFileToDownloads(ctx, outFile, outName, "*/*")
                                workDir.deleteRecursively()
                                "ذخیره شد: $outName در Downloads/AliDownloader"
                            }
                            status = msg
                        } catch (e: Exception) {
                            status = "خطا: ${e.message ?: "نامشخص"}"
                        } finally {
                            busy = false
                        }
                    }
                }
                DlgButton("بستن", DlgErr, enabled = !busy, modifier = Modifier.weight(0.6f)) { onDismiss() }
            }
        }
    }
}

// ==========================================
// توابع کمکی فایل و UI داخل دیالوگ‌ها
// ==========================================
private fun findFfmpegBinary(context: Context): File? {
    val candidates = listOf(
        File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so"),
        File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg"),
        File(context.filesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg")
    )
    return candidates.firstOrNull { it.exists() && it.canExecute() }
        ?: candidates.firstOrNull { it.exists() }
}

private fun queryDisplayName(context: Context, uri: Uri): String {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) {
                val n = c.getString(idx)
                if (!n.isNullOrBlank()) return n
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: "file_${System.currentTimeMillis()}"
}

private fun copyUriToFile(context: Context, uri: Uri, dest: File): File {
    context.contentResolver.openInputStream(uri)?.use { input ->
        FileOutputStream(dest).use { output ->
            input.copyTo(output, 64 * 1024)
        }
    } ?: throw IllegalStateException("امکان خواندن فایل انتخاب‌شده وجود ندارد")
    return dest
}

private fun saveFileToDownloads(context: Context, src: File, displayName: String, mime: String) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AliDownloader")
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("امکان ذخیره در MediaStore وجود ندارد")
        context.contentResolver.openOutputStream(uri)?.use { out ->
            FileInputStream(src).use { inp -> inp.copyTo(out, 64 * 1024) }
        }
    } else {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AliDownloader")
        if (!dir.exists()) dir.mkdirs()
        src.copyTo(File(dir, displayName), overwrite = true)
    }
}

@Composable
private fun DlgChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Color(0x2B38BDF8) else Color(0x16FFFFFF))
            .border(1.dp, if (selected) DlgCyan else DlgGlassBorder, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (selected) DlgCyan else DlgMuted)
    }
}

@Composable
private fun DlgButton(
    text: String,
    color: Color,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(42.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = color.copy(alpha = 0.24f),
            contentColor = Color.White,
            disabledContainerColor = Color(0x14FFFFFF)
        ),
        border = BorderStroke(1.dp, color.copy(alpha = 0.7f)),
        contentPadding = PaddingValues(horizontal = 10.dp)
    ) {
        Text(text, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
