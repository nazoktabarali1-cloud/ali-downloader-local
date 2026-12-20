package com.ali.downloader

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.ByteArrayInputStream
import java.util.Locale

data class SniffedMedia(
    val url: String,
    val type: String, // HLS, DASH, VIDEO, AUDIO, FILE
    val label: String
)

private object AdBlocker {
    private val blockedHosts = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.com", "popads.net", "popcash.net", "propellerads.com",
        "exoclick.com", "juicyads.com", "taboola.com", "outbrain.com",
        "adnxs.com", "mgid.com", "yektanet.com", "mediaad.org", "sabavision.com"
    )

    fun isAd(url: String): Boolean {
        val low = url.lowercase(Locale.US)
        return blockedHosts.any { low.contains(it) }
    }

    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
}

private fun classifyMediaUrl(url: String): SniffedMedia? {
    val clean = url.substringBefore("?").lowercase(Locale.US)
    val type = when {
        clean.endsWith(".m3u8") -> "HLS"
        clean.endsWith(".mpd") -> "DASH"
        clean.endsWith(".mp4") || clean.endsWith(".mkv") || clean.endsWith(".webm") || clean.endsWith(".mov") -> "VIDEO"
        clean.endsWith(".mp3") || clean.endsWith(".m4a") || clean.endsWith(".aac") || clean.endsWith(".opus") || clean.endsWith(".flac") -> "AUDIO"
        clean.endsWith(".zip") || clean.endsWith(".rar") || clean.endsWith(".7z") || clean.endsWith(".apk") || clean.endsWith(".pdf") -> "FILE"
        else -> return null
    }
    val fileName = url.substringBefore("?").substringAfterLast('/').take(46).ifBlank { type }
    return SniffedMedia(url = url, type = type, label = fileName)
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MediaSnifferDialog(
    initialUrl: String = "https://www.google.com",
    userAgent: String,
    onDismiss: () -> Unit,
    onDownloadPicked: (url: String, isStream: Boolean) -> Unit
) {
    var addressText by remember { mutableStateOf(initialUrl) }
    var currentLoadUrl by remember { mutableStateOf(initialUrl) }
    var isLoading by remember { mutableStateOf(false) }
    var adBlockEnabled by remember { mutableStateOf(true) }
    var showSheet by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val detected = remember { mutableStateListOf<SniffedMedia>() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .windowInsetsPadding(WindowInsets.systemBars)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(8.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0x22FFFFFF))
                        .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "بستن", tint = Color.White)
                    }
                    OutlinedTextField(
                        value = addressText,
                        onValueChange = { addressText = it },
                        singleLine = true,
                        placeholder = { Text("آدرس سایت...", fontSize = 12.sp, color = Color(0xFF94A3B8)) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    )
                    IconButton(
                        onClick = {
                            val target = addressText.trim().let {
                                if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it"
                            }
                            currentLoadUrl = target
                            webViewRef?.loadUrl(target)
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(Icons.Rounded.ArrowForward, contentDescription = "برو", tint = Color(0xFF38BDF8))
                    }
                    IconButton(
                        onClick = { adBlockEnabled = !adBlockEnabled },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Shield,
                            contentDescription = "AdBlock",
                            tint = if (adBlockEnabled) Color(0xFF22C55E) else Color(0xFF64748B)
                        )
                    }
                }

                if (isLoading) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(3.dp),
                        color = Color(0xFF38BDF8)
                    )
                }

                AndroidView(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mediaPlaybackRequiresUserGesture = false
                            settings.userAgentString = userAgent
                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    isLoading = true
                                    url?.let { addressText = it }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isLoading = false
                                    url?.let { addressText = it }
                                }

                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): WebResourceResponse? {
                                    val reqUrl = request?.url?.toString() ?: return null
                                    if (adBlockEnabled && AdBlocker.isAd(reqUrl)) {
                                        return AdBlocker.emptyResponse()
                                    }
                                    classifyMediaUrl(reqUrl)?.let { media ->
                                        post {
                                            if (detected.none { it.url == media.url }) {
                                                detected.add(0, media)
                                            }
                                        }
                                    }
                                    return super.shouldInterceptRequest(view, request)
                                }
                            }
                            loadUrl(currentLoadUrl)
                            webViewRef = this
                        }
                    }
                )
            }

            ExtendedFloatingActionButton(
                onClick = { showSheet = !showSheet },
                containerColor = if (detected.isNotEmpty()) Color(0xFF22C55E) else Color(0xFF1E293B),
                contentColor = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(18.dp),
                icon = { Icon(Icons.Rounded.Download, null) },
                text = { Text("لینک‌های یافت‌شده (${detected.size})", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
            )

            if (showSheet) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .padding(12.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xEE0B0F19))
                        .border(1.dp, Color(0x3338BDF8), RoundedCornerShape(22.dp))
                        .padding(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("مدیاهای شناسایی‌شده", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color.White)
                        Row {
                            TextButton(onClick = { detected.clear() }) {
                                Text("پاک کردن", color = Color(0xFFEF4444), fontSize = 12.sp)
                            }
                            TextButton(onClick = { showSheet = false }) {
                                Text("بستن", color = Color(0xFF94A3B8), fontSize = 12.sp)
                            }
                        }
                    }

                    if (detected.isEmpty()) {
                        Text(
                            "ویدیو یا فایل را در صفحه پخش کن تا لینک آن اینجا ظاهر شود.",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8),
                            modifier = Modifier.padding(vertical = 16.dp)
                        )
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(detected, key = { it.url }) { item ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0x1EFFFFFF))
                                        .clickable {
                                            val isStream = item.type == "HLS" || item.type == "DASH"
                                            onDownloadPicked(item.url, isStream)
                                            showSheet = false
                                        }
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "[${item.type}] ${item.label}",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            item.url,
                                            fontSize = 10.sp,
                                            color = Color(0xFF94A3B8),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Icon(Icons.Rounded.Download, null, tint = Color(0xFF22C55E))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
