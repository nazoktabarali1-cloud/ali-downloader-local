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
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog as ComposeDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val V4Bg = Color(0xFF0A0F18)
private val V4Border = Color(0x2EFFFFFF)
private val V4Cyan = Color(0xFF38BDF8)
private val V4Ok = Color(0xFF22C55E)
private val V4Warn = Color(0xFFF59E0B)
private val V4Err = Color(0xFFEF4444)
private val V4Purple = Color(0xFFA855F7)
private val V4Muted = Color(0xFF94A3B8)

// ==========================================
// 1. داشبورد آمار مصرف (AMOLED Analytics)
// ==========================================
@Composable
fun V4AnalyticsCard(
    modifier: Modifier = Modifier,
    onReset: () -> Unit = {}
) {
    val ctx = LocalContext.current
    var snap by remember { mutableStateOf(AnalyticsStore.snapshot(ctx)) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0x16FFFFFF))
            .border(1.dp, V4Border, RoundedCornerShape(20.dp))
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("داشبورد آمار دانلود (v4.0)", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = V4Cyan)
            Text(
                "بازنشانی",
                fontSize = 11.sp,
                color = V4Err,
                modifier = Modifier.clickable {
                    AnalyticsStore.reset(ctx)
                    snap = AnalyticsStore.snapshot(ctx)
                    onReset()
                }
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            V4StatBox("حجم کل", StorageUtils.formatBytes(snap.totalDownloadedBytes), V4Cyan)
            V4StatBox("موفق", "${snap.completedCount} فایل", V4Ok)
            V4StatBox("رکورد سرعت", DownloadTelemetryStore.formatSpeed(snap.peakSpeedBps), V4Warn)
        }

        if (snap.categoryBytes.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            val total = snap.categoryBytes.values.sum().coerceAtLeast(1L).toFloat()
            val palette = listOf(V4Cyan, V4Ok, V4Purple, V4Warn, V4Err)
            Canvas(modifier = Modifier.fillMaxWidth().height(10.dp)) {
                var x = 0f
                snap.categoryBytes.entries.forEachIndexed { idx, (_, bytes) ->
                    val segW = (bytes.toFloat() / total) * size.width
                    drawRoundRect(
                        color = palette[idx % palette.size],
                        topLeft = Offset(x, 0f),
                        size = Size(segW.coerceAtLeast(4f), size.height),
                        cornerRadius = CornerRadius(4f, 4f)
                    )
                    x += segW
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                snap.categoryBytes.entries.forEachIndexed { idx, (cat, bytes) ->
                    Text(
                        "$cat: ${StorageUtils.formatBytes(bytes)}",
                        fontSize = 10.sp,
                        color = palette[idx % palette.size],
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun V4StatBox(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 10.sp, color = V4Muted)
        Text(value, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = color, fontFamily = FontFamily.Monospace)
    }
}

// ==========================================
// 2. دیالوگ تعویض لینک منقضی‌شده (Refresh Link)
// ==========================================
@Composable
fun RefreshExpiredLinkDialog(
    jobTitle: String,
    oldUrl: String,
    onDismiss: () -> Unit,
    onConfirmNewUrl: (String) -> Unit
) {
    var newUrl by remember { mutableStateOf(oldUrl) }
    ComposeDialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(V4Bg)
                .border(1.dp, V4Border, RoundedCornerShape(20.dp))
                .padding(14.dp)
        ) {
            Text("تعویض لینک منقضی‌شده", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = V4Warn)
            Spacer(Modifier.height(4.dp))
            Text(jobTitle, fontSize = 11.sp, color = V4Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = newUrl,
                onValueChange = { newUrl = it },
                label = { Text("لینک تازه (برای ادامه از .part قبلی)", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                V4Btn("جایگزینی و ادامه", V4Ok, enabled = newUrl.startsWith("http"), modifier = Modifier.weight(1f)) {
                    onConfirmNewUrl(newUrl.trim())
                }
                V4Btn("بستن", V4Err, modifier = Modifier.weight(0.6f), onClick = onDismiss)
            }
        }
    }
}

// ==========================================
// 3. دیالوگ پریست‌های آماده تلگرام / اینستاگرام (FFmpeg)
// ==========================================
@Composable
fun SocialPresetsDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var inputUri by remember { mutableStateOf<Uri?>(null) }
    var selected by remember { mutableStateOf(SocialPreset.TELEGRAM_COMPACT) }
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
                .background(V4Bg)
                .border(1.dp, V4Border, RoundedCornerShape(20.dp))
                .padding(14.dp)
        ) {
            Text("پریست‌های سریع شبکه‌های اجتماعی", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = V4Cyan)
            Spacer(Modifier.height(8.dp))
            V4Btn(
                text = inputUri?.let { "فایل: ${v4QueryName(ctx, it).take(22)}" } ?: "انتخاب ویدیو / صوت",
                color = V4Cyan,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) { picker.launch(arrayOf("video/*", "audio/*")) }

            Spacer(Modifier.height(8.dp))
            SocialPreset.values().forEach { preset ->
                val isSel = selected == preset
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSel) Color(0x2B38BDF8) else Color(0x14FFFFFF))
                        .border(1.dp, if (isSel) V4Cyan else V4Border, RoundedCornerShape(12.dp))
                        .clickable { selected = preset }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(preset.label, fontSize = 12.sp, color = if (isSel) V4Cyan else Color.White, fontWeight = FontWeight.SemiBold)
                    Text(".${preset.outputExt}", fontSize = 10.sp, color = V4Muted, fontFamily = FontFamily.Monospace)
                }
            }

            if (status.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(status, fontSize = 11.sp, color = V4Warn)
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                V4Btn(
                    text = if (busy) "در حال تبدیل..." else "شروع تبدیل",
                    color = V4Ok,
                    enabled = !busy && inputUri != null,
                    modifier = Modifier.weight(1f)
                ) {
                    busy = true
                    status = "در حال اجرای FFmpeg..."
                    scope.launch {
                        try {
                            val msg = withContext(Dispatchers.IO) {
                                LocalEngine.initEngines(ctx)
                                val ffmpegBin = v4FindFfmpeg(ctx)
                                    ?: throw IllegalStateException("باینری FFmpeg پیدا نشد")
                                val workDir = File(ctx.cacheDir, "v4_preset_work").apply {
                                    deleteRecursively()
                                    mkdirs()
                                }
                                val origName = v4QueryName(ctx, inputUri!!)
                                val src = v4CopyUri(ctx, inputUri!!, File(workDir, origName))
                                val outName = "${selected.id}_${origName.substringBeforeLast('.')}.${selected.outputExt}"
                                val outFile = File(workDir, outName)
                                val args = SocialPresetBuilder.buildFfmpegArgs(src.absolutePath, outFile.absolutePath, selected)
                                val pb = ProcessBuilder(listOf(ffmpegBin.absolutePath) + args)
                                pb.redirectErrorStream(true)
                                val libDir = File(ctx.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib").absolutePath
                                pb.environment()["LD_LIBRARY_PATH"] = "${ctx.applicationInfo.nativeLibraryDir}:$libDir"
                                val proc = pb.start()
                                val outText = proc.inputStream.bufferedReader().use { it.readText() }
                                val rc = proc.waitFor()
                                if (rc != 0 || !outFile.exists()) {
                                    throw IllegalStateException("خطای FFmpeg ($rc): ${outText.takeLast(180)}")
                                }
                                v4SaveToDownloads(ctx, outFile, outName, "*/*")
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
                V4Btn("بستن", V4Err, enabled = !busy, modifier = Modifier.weight(0.6f), onClick = onDismiss)
            }
        }
    }
}

// ==========================================
// 4. دیالوگ چندسروری، هدر سفارشی، چک‌سام و Vault خصوصی
// ==========================================
@Composable
fun AdvancedDownloadDialog(
    initialUrl: String,
    onDismiss: () -> Unit,
    onStart: (String, AdvancedRequestOptions) -> Unit
) {
    var mainUrl by remember { mutableStateOf(initialUrl) }
    var mirrorsText by remember { mutableStateOf("") }
    var referer by remember { mutableStateOf("") }
    var origin by remember { mutableStateOf("") }
    var authHeader by remember { mutableStateOf("") }
    var expectedHash by remember { mutableStateOf("") }
    var hashAlgo by remember { mutableStateOf("SHA-256") }
    var privateVault by remember { mutableStateOf(false) }

    ComposeDialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(V4Bg)
                .border(1.dp, V4Border, RoundedCornerShape(20.dp))
                .padding(14.dp)
        ) {
            Text("دانلود حرفه‌ای (Mirror / Headers / Vault)", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = V4Cyan)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = mainUrl, onValueChange = { mainUrl = it },
                singleLine = true, label = { Text("لینک اصلی", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(5.dp))
            OutlinedTextField(
                value = mirrorsText, onValueChange = { mirrorsText = it },
                label = { Text("لینک‌های آینه / Mirror (هر خط یکی)", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth().height(64.dp), shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(5.dp))
            OutlinedTextField(
                value = referer, onValueChange = { referer = it },
                singleLine = true, label = { Text("Referer (اختیاری)", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(5.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = origin, onValueChange = { origin = it },
                    singleLine = true, label = { Text("Origin", fontSize = 11.sp) },
                    modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)
                )
                OutlinedTextField(
                    value = authHeader, onValueChange = { authHeader = it },
                    singleLine = true, label = { Text("Authorization", fontSize = 11.sp) },
                    modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)
                )
            }
            Spacer(Modifier.height(5.dp))
            OutlinedTextField(
                value = expectedHash, onValueChange = { expectedHash = it },
                singleLine = true, label = { Text("هش مرجع ($hashAlgo) برای تایید خودکار", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("دانلود خصوصی (.nomedia Vault)", fontSize = 12.sp, color = Color.White)
                Switch(checked = privateVault, onCheckedChange = { privateVault = it })
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                V4Btn("شروع دانلود", V4Ok, enabled = mainUrl.startsWith("http"), modifier = Modifier.weight(1f)) {
                    val mirrors = mirrorsText.lines().map { it.trim() }.filter { it.startsWith("http") }
                    onStart(
                        mainUrl.trim(),
                        AdvancedRequestOptions(
                            mirrors = mirrors,
                            referer = referer.trim(),
                            origin = origin.trim(),
                            authorization = authHeader.trim(),
                            expectedHash = expectedHash.trim(),
                            hashAlgo = hashAlgo,
                            privateVault = privateVault
                        )
                    )
                }
                V4Btn("بستن", V4Err, modifier = Modifier.weight(0.6f), onClick = onDismiss)
            }
        }
    }
}

// ==========================================
// 5. دیالوگ قوانین هوشمند پوشه‌بندی (Auto-Rules)
// ==========================================
@Composable
fun AutoRulesDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var rules by remember { mutableStateOf(AutoRuleOrganizer.load(ctx)) }
    var pattern by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("") }
    var isPrivate by remember { mutableStateOf(false) }

    ComposeDialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(V4Bg)
                .border(1.dp, V4Border, RoundedCornerShape(20.dp))
                .padding(14.dp)
        ) {
            Text("قوانین هوشمند پوشه‌بندی و Vault", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = V4Cyan)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = pattern, onValueChange = { pattern = it },
                    singleLine = true, label = { Text("دامنه/پسوند", fontSize = 11.sp) },
                    modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)
                )
                OutlinedTextField(
                    value = folder, onValueChange = { folder = it },
                    singleLine = true, label = { Text("نام پوشه", fontSize = 11.sp) },
                    modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("مخفی از گالری (.nomedia)", fontSize = 11.sp, color = V4Muted)
                Switch(checked = isPrivate, onCheckedChange = { isPrivate = it })
            }
            V4Btn("افزودن قانون", V4Ok, enabled = pattern.isNotBlank() && folder.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                val updated = rules + DownloadRule(System.currentTimeMillis().toString(), pattern.trim(), folder.trim(), isPrivate)
                rules = updated
                AutoRuleOrganizer.save(ctx, updated)
                pattern = ""
                folder = ""
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(modifier = Modifier.heightIn(max = 170.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(rules.size) { i ->
                    val r = rules[i]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0x16FFFFFF))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${r.matchPattern} → ${r.targetFolder}${if (r.isPrivateVault) " (Vault)" else ""}",
                            fontSize = 11.sp,
                            color = if (r.isPrivateVault) V4Purple else Color.White
                        )
                        Text(
                            "حذف",
                            fontSize = 11.sp,
                            color = V4Err,
                            modifier = Modifier.clickable {
                                val updated = rules.filterNot { it.id == r.id }
                                rules = updated
                                AutoRuleOrganizer.save(ctx, updated)
                            }
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            V4Btn("بستن", V4Cyan, modifier = Modifier.fillMaxWidth(), onClick = onDismiss)
        }
    }
}

// ==========================================
// 6. کارت تنظیمات Cloud Sync و Smart Guard برای تب تنظیمات
// ==========================================
@Composable
fun V4SettingsCards(jobsProvider: () -> List<JSONObject>) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var guard by remember { mutableStateOf(SmartGuardStore.load(ctx)) }
    var syncCfg by remember { mutableStateOf(CloudSyncManager.load(ctx)) }
    var syncUrl by remember { mutableStateOf(syncCfg.serverUrl) }
    var syncToken by remember { mutableStateOf(syncCfg.syncToken) }
    var syncStatus by remember { mutableStateOf("") }
    var showRules by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Smart Guard
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0x16FFFFFF))
                .border(1.dp, V4Border, RoundedCornerShape(20.dp))
                .padding(14.dp)
        ) {
            Text("نگهبان هوشمند Wi-Fi و باتری (v4.0)", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = V4Ok)
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("فقط دانلود با Wi-Fi", fontSize = 12.sp, color = Color.White)
                Switch(checked = guard.wifiOnly, onCheckedChange = {
                    guard = guard.copy(wifiOnly = it)
                    SmartGuardStore.save(ctx, guard)
                })
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("توقف خودکار در باتری زیر ${guard.minBatteryPercent}%", fontSize = 12.sp, color = Color.White)
                Switch(checked = guard.pauseLowBattery, onCheckedChange = {
                    guard = guard.copy(pauseLowBattery = it)
                    SmartGuardStore.save(ctx, guard)
                })
            }
            Spacer(Modifier.height(6.dp))
            V4Btn("مدیریت قوانین پوشه‌بندی و Vault", V4Purple, modifier = Modifier.fillMaxWidth()) {
                showRules = true
            }
        }

        // Cloud Sync
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0x16FFFFFF))
                .border(1.dp, V4Border, RoundedCornerShape(20.dp))
                .padding(14.dp)
        ) {
            Text("همگام‌سازی ابری (Cloud Sync)", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = V4Cyan)
            if (syncCfg.lastSyncTime > 0L) {
                val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }
                Text("آخرین سینک: ${fmt.format(Date(syncCfg.lastSyncTime))}", fontSize = 10.sp, color = V4Muted)
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = syncUrl, onValueChange = { syncUrl = it },
                singleLine = true, label = { Text("آدرس سرور", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = syncToken, onValueChange = { syncToken = it },
                singleLine = true, label = { Text("توکن (اختیاری)", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                V4Btn("ارسال (Push)", V4Ok, modifier = Modifier.weight(1f)) {
                    syncCfg = syncCfg.copy(serverUrl = syncUrl.trim(), syncToken = syncToken.trim())
                    CloudSyncManager.save(ctx, syncCfg)
                    syncStatus = "در حال ارسال..."
                    scope.launch {
                        syncStatus = try {
                            withContext(Dispatchers.IO) {
                                CloudSyncManager.pushState(ctx, jobsProvider(), AutoRuleOrganizer.load(ctx))
                            }
                        } catch (e: Exception) {
                            "خطا: ${e.message ?: "نامشخص"}"
                        }
                    }
                }
                V4Btn("دریافت (Pull)", V4Cyan, modifier = Modifier.weight(1f)) {
                    syncCfg = syncCfg.copy(serverUrl = syncUrl.trim(), syncToken = syncToken.trim())
                    CloudSyncManager.save(ctx, syncCfg)
                    syncStatus = "در حال دریافت..."
                    scope.launch {
                        syncStatus = try {
                            val obj = withContext(Dispatchers.IO) { CloudSyncManager.pullState(ctx) }
                            val cnt = obj.optJSONArray("jobs")?.length() ?: 0
                            "دریافت شد ($cnt آیتم در سرور)"
                        } catch (e: Exception) {
                            "خطا: ${e.message ?: "نامشخص"}"
                        }
                    }
                }
            }
            if (syncStatus.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(syncStatus, fontSize = 11.sp, color = V4Warn)
            }
        }
    }

    if (showRules) {
        AutoRulesDialog(onDismiss = { showRules = false })
    }
}

// توابع کمکی
private fun v4FindFfmpeg(context: Context): File? {
    val candidates = listOf(
        File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so"),
        File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg"),
        File(context.filesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg")
    )
    return candidates.firstOrNull { it.exists() && it.canExecute() }
        ?: candidates.firstOrNull { it.exists() }
}

private fun v4QueryName(context: Context, uri: Uri): String {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) c.getString(idx)?.takeIf { it.isNotBlank() }?.let { return it }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: "file_${System.currentTimeMillis()}"
}

private fun v4CopyUri(context: Context, uri: Uri, dest: File): File {
    context.contentResolver.openInputStream(uri)?.use { inp ->
        FileOutputStream(dest).use { out -> inp.copyTo(out, 64 * 1024) }
    } ?: throw IllegalStateException("خطا در خواندن فایل")
    return dest
}

private fun v4SaveToDownloads(context: Context, src: File, name: String, mime: String) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AliDownloader")
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("خطا در ذخیره فایل")
        context.contentResolver.openOutputStream(uri)?.use { out ->
            FileInputStream(src).use { inp -> inp.copyTo(out, 64 * 1024) }
        }
    } else {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AliDownloader")
        if (!dir.exists()) dir.mkdirs()
        src.copyTo(File(dir, name), overwrite = true)
    }
}

@Composable
private fun V4Btn(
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
