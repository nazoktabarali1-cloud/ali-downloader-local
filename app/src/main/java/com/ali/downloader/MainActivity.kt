package com.ali.downloader

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pendingSharedUrl: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestRuntimePermissions()

        webView = WebView(this)
        setContentView(webView)

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
        }

        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(NativeBridge(), "Android")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                pendingSharedUrl?.let { shared ->
                    sendToWeb("shared_url", JSONObject().put("url", shared).toString())
                    pendingSharedUrl = null
                }
                LocalEngine.emitJobs()
                initLocalEngines()
            }
        }

        LocalEngine.uiListener = { event, json -> sendToWeb(event, json) }

        handleIncomingIntent(intent)
        webView.loadUrl("file:///android_asset/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val found = Regex("""https?://\S+""").find(text)?.value ?: text.trim()
            if (::webView.isInitialized) {
                sendToWeb("shared_url", JSONObject().put("url", found).toString())
            } else {
                pendingSharedUrl = found
            }
        }
    }

    private fun requestRuntimePermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        if (perms.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1001)
        }
    }

    private fun initLocalEngines() {
        scope.launch {
            try {
                LocalEngine.initEngines(applicationContext)
                sendToWeb(
                    "engine_status",
                    JSONObject()
                        .put("ready", true)
                        .put("version", LocalEngine.ytdlpVersion)
                        .toString()
                )
            } catch (e: Exception) {
                sendToWeb(
                    "engine_status",
                    JSONObject()
                        .put("ready", false)
                        .put("error", e.message ?: "خطا در راه‌اندازی موتور")
                        .toString()
                )
            }
        }
    }

    private fun sendToWeb(event: String, jsonPayload: String) {
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript(
                    "window.onNativeEvent && window.onNativeEvent(${JSONObject.quote(event)}, $jsonPayload);",
                    null
                )
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        LocalEngine.uiListener = null
        scope.cancel()
    }

    // ====================== مرورگر داخلی برای ورود و دریافت خودکار کوکی ======================
    @SuppressLint("SetJavaScriptEnabled")
    private fun showCookieLoginDialog(startUrl: String) {
        runOnUiThread {
            val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#0B1224"))
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }

            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(Color.parseColor("#111C33"))
                setPadding(20, 20, 20, 20)
                gravity = Gravity.CENTER_VERTICAL
            }

            val saveBtn = Button(this).apply {
                text = "✅ ذخیره خودکار کوکی"
                setBackgroundColor(Color.parseColor("#16A34A"))
                setTextColor(Color.WHITE)
                setPadding(24, 10, 24, 10)
            }

            val closeBtn = Button(this).apply {
                text = "✖️ بستن"
                setBackgroundColor(Color.parseColor("#334155"))
                setTextColor(Color.WHITE)
                setPadding(24, 10, 24, 10)
            }

            val hint = TextView(this).apply {
                text = "پس از ورود به حساب، دکمه سبز را بزن"
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 12f
                setPadding(16, 0, 16, 0)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            bar.addView(saveBtn)
            bar.addView(hint)
            bar.addView(closeBtn)

            val loginWeb = WebView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = LocalEngine.USER_AGENT
                webViewClient = WebViewClient()
                webChromeClient = WebChromeClient()
            }

            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(loginWeb, true)

            saveBtn.setOnClickListener {
                cm.flush()
                val count = exportWebViewCookies(loginWeb.url ?: startUrl)
                sendToWeb("cookie_saved", JSONObject().put("count", count).toString())
                dialog.dismiss()
            }
            closeBtn.setOnClickListener { dialog.dismiss() }

            root.addView(bar)
            root.addView(loginWeb)
            dialog.setContentView(root)
            dialog.show()
            loginWeb.loadUrl(startUrl)
        }
    }

    private fun exportWebViewCookies(currentUrl: String): Int {
        val cm = CookieManager.getInstance()
        val targets = mutableListOf(
            "https://www.youtube.com" to ".youtube.com",
            "https://m.youtube.com" to ".youtube.com",
            "https://accounts.google.com" to ".google.com",
            "https://www.google.com" to ".google.com",
            "https://www.instagram.com" to ".instagram.com",
            "https://www.tiktok.com" to ".tiktok.com",
            "https://x.com" to ".x.com",
            "https://twitter.com" to ".twitter.com"
        )
        val curHost = Uri.parse(currentUrl).host
        if (!curHost.isNullOrBlank()) {
            targets.add("https://$curHost" to ".$curHost")
        }

        val map = linkedMapOf<String, String>()
        val file = LocalEngine.getCookieFile(applicationContext)
        if (file.exists()) {
            file.readLines().forEach { ln ->
                val parts = ln.split("\t")
                if (parts.size >= 7 && !ln.startsWith("#")) {
                    map["${parts[0]}|${parts[5]}"] = ln
                }
            }
        }

        for ((url, domain) in targets) {
            val raw = cm.getCookie(url) ?: continue
            raw.split(";").forEach { pair ->
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    val name = pair.substring(0, idx).trim()
                    val value = pair.substring(idx + 1).trim()
                    if (name.isNotBlank()) {
                        val line = "$domain\tTRUE\t/\tTRUE\t2147483647\t$name\t$value"
                        map["$domain|$name"] = line
                    }
                }
            }
        }

        val content = buildString {
            append("# Netscape HTTP Cookie File\n")
            map.values.forEach { append(it).append('\n') }
        }
        file.writeText(content)
        return map.size
    }

    // ====================== بررسی فایل مستقیم برای پشتیبانی از تمام لینک‌ها ======================
    private fun probeDirectUrl(urlStr: String): JSONObject? {
        return try {
            var conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                instanceFollowRedirects = true
                connectTimeout = 12000
                readTimeout = 12000
                setRequestProperty("User-Agent", LocalEngine.USER_AGENT)
            }
            var code = conn.responseCode
            if (code >= 400) {
                conn.disconnect()
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 12000
                    readTimeout = 12000
                    setRequestProperty("User-Agent", LocalEngine.USER_AGENT)
                    setRequestProperty("Range", "bytes=0-0")
                }
                code = conn.responseCode
            }
            if (code >= 400) {
                conn.disconnect()
                return null
            }

            val ctype = (conn.contentType ?: "").lowercase(Locale.US)
            if (ctype.contains("text/html")) {
                conn.disconnect()
                return null
            }

            var size = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) conn.contentLengthLong else conn.contentLength.toLong()
            val cr = conn.getHeaderField("Content-Range") ?: ""
            val totalFromRange = Regex("""/(\d+)""").find(cr)?.groupValues?.getOrNull(1)?.toLongOrNull()
            if (totalFromRange != null && totalFromRange > 0) size = totalFromRange

            val cd = conn.getHeaderField("Content-Disposition") ?: ""
            val utf8 = Regex("""filename\*=UTF-8''([^;]+)""", RegexOption.IGNORE_CASE).find(cd)?.groupValues?.getOrNull(1)
            val plain = Regex("""filename="?([^";]+)"?""", RegexOption.IGNORE_CASE).find(cd)?.groupValues?.getOrNull(1)
            val fname = when {
                !utf8.isNullOrBlank() -> try { URLDecoder.decode(utf8, "UTF-8") } catch (_: Exception) { utf8 }
                !plain.isNullOrBlank() -> plain.trim()
                else -> Uri.parse(conn.url.toString()).lastPathSegment?.substringBefore("?") ?: "direct_file.bin"
            }
            conn.disconnect()

            JSONObject().apply {
                put("ok", true)
                put("is_direct", true)
                put("is_playlist", false)
                put("url", urlStr)
                put("title", fname)
                put("content_type", ctype.ifBlank { "application/octet-stream" })
                put("size_text", if (size > 0) formatBytes(size) else "نامشخص")
            }
        } catch (_: Exception) {
            null
        }
    }

    inner class NativeBridge {

        @JavascriptInterface
        fun getClipboard(): String {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            return cm.primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString()?.trim() ?: ""
        }

        @JavascriptInterface
        fun openLoginBrowser(url: String) {
            showCookieLoginDialog(url.ifBlank { "https://m.youtube.com" })
        }

        @JavascriptInterface
        fun inspectUrl(rawUrl: String) {
            scope.launch {
                val url = rawUrl.trim()
                try {
                    // ۱. تشخیص سریع پسوند فایل مستقیم
                    val pathLow = (Uri.parse(url).path ?: "").lowercase(Locale.US)
                    val directExts = listOf(".zip", ".rar", ".7z", ".apk", ".pdf", ".exe", ".iso", ".tar", ".gz", ".bin", ".dmg", ".msi", ".mkv", ".avi", ".docx", ".xlsx")
                    if (directExts.any { pathLow.endsWith(it) }) {
                        val direct = probeDirectUrl(url)
                        if (direct != null) {
                            sendToWeb("inspect_result", direct.toString())
                            return@launch
                        }
                    }

                    LocalEngine.initEngines(applicationContext)
                    val isPlaylistLink = url.contains("/playlist?") ||
                        (url.contains("list=") && !url.contains("v=") && !url.contains("youtu.be/")) ||
                        url.contains("/sets/")

                    val hasCk = LocalEngine.getCookieFile(applicationContext).let { it.exists() && it.length() > 10 }
                    val strategies = if (LocalEngine.isYoutubeUrl(url)) {
                        buildList {
                            if (hasCk) add("cookies")
                            add("android_vr")
                            add("tv_embedded")
                            add("ios")
                            add("default")
                        }
                    } else {
                        buildList {
                            if (hasCk) add("cookies")
                            add("default")
                        }
                    }

                    var rawJson: JSONObject? = null
                    var usedClient = "default"
                    var lastErr = ""

                    for (st in strategies) {
                        try {
                            val req = YoutubeDLRequest(url)
                            req.addOption("-J")
                            req.addOption("--no-warnings")
                            if (isPlaylistLink) {
                                req.addOption("--flat-playlist")
                                req.addOption("--yes-playlist")
                            } else {
                                req.addOption("--no-playlist")
                            }
                            when (st) {
                                "cookies" -> req.addOption("--cookies", LocalEngine.getCookieFile(applicationContext).absolutePath)
                                "android_vr" -> req.addOption("--extractor-args", "youtube:player_client=android_vr")
                                "tv_embedded" -> req.addOption("--extractor-args", "youtube:player_client=tv_embedded")
                                "ios" -> req.addOption("--extractor-args", "youtube:player_client=ios")
                            }
                            val resp = YoutubeDL.getInstance().execute(req)
                            rawJson = JSONObject(resp.out)
                            usedClient = st
                            break
                        } catch (e: Exception) {
                            lastErr = e.message ?: "خطا در بررسی لینک"
                        }
                    }

                    // اگر yt-dlp نتوانست، به عنوان فایل مستقیم بررسی کن
                    val nullableRaw = rawJson
                    if (nullableRaw == null) {
                        val direct = probeDirectUrl(url)
                        if (direct != null) {
                            sendToWeb("inspect_result", direct.toString())
                            return@launch
                        }
                        val low = lastErr.lowercase(Locale.US)
                        val needsAuth = low.contains("sign in") || low.contains("bot") || low.contains("login") || low.contains("cookie")
                        sendToWeb(
                            "inspect_result",
                            JSONObject()
                                .put("ok", false)
                                .put("needs_auth", needsAuth)
                                .put("error", lastErr.take(280))
                                .toString()
                        )
                        return@launch
                    }

                    val initialRaw: JSONObject = nullableRaw
                    val topEntries = initialRaw.optJSONArray("entries")
                    if (initialRaw.optString("_type") == "playlist" || (topEntries != null && topEntries.length() > 1)) {
                        val list = JSONArray()
                        val total = minOf(topEntries?.length() ?: 0, 50)
                        for (i in 0 until total) {
                            val ent = topEntries?.optJSONObject(i) ?: continue
                            var entUrl = ent.optString("webpage_url", ent.optString("url", ""))
                            val entId = ent.optString("id", "")
                            if (!entUrl.startsWith("http") && entId.isNotBlank()) {
                                entUrl = "https://www.youtube.com/watch?v=$entId"
                            }
                            list.put(
                                JSONObject().apply {
                                    put("index", i + 1)
                                    put("title", ent.optString("title", "آیتم ${i + 1}"))
                                    put("url", entUrl.ifBlank { url })
                                    put("duration_text", formatDuration(ent.optLong("duration", 0L)))
                                    put("thumbnail", ent.optString("thumbnail", ""))
                                }
                            )
                        }
                        sendToWeb(
                            "inspect_result",
                            JSONObject().apply {
                                put("ok", true)
                                put("is_direct", false)
                                put("is_playlist", true)
                                put("title", initialRaw.optString("title", "پلی‌لیست / مجموعه"))
                                put("count", list.length())
                                put("entries", list)
                            }.toString()
                        )
                        return@launch
                    }

                    val raw: JSONObject = if (topEntries != null && topEntries.length() == 1) {
                        topEntries.optJSONObject(0) ?: initialRaw
                    } else {
                        initialRaw
                    }

                    val formats = raw.optJSONArray("formats") ?: JSONArray()
                    val duration = raw.optDouble("duration", 0.0)
                    var bestAudioSize = 0L
                    for (i in 0 until formats.length()) {
                        val f = formats.getJSONObject(i)
                        val ac = f.optString("acodec", "")
                        val vc = f.optString("vcodec", "")
                        if (ac.isNotBlank() && ac != "none" && vc == "none") {
                            val sz = f.optLong("filesize", f.optLong("filesize_approx", 0L))
                            if (sz > bestAudioSize) bestAudioSize = sz
                        }
                    }

                    val byHeight = linkedMapOf<Int, JSONObject>()
                    val fallback = mutableListOf<JSONObject>()
                    for (i in 0 until formats.length()) {
                        val f = formats.getJSONObject(i)
                        val vcodec = f.optString("vcodec", "")
                        val acodec = f.optString("acodec", "")
                        val ext = f.optString("ext", "mp4").lowercase(Locale.US)
                        if (vcodec == "none" || ext in listOf("mhtml", "jpg", "jpeg", "png", "webp", "vtt", "srt")) continue
                        if (ext in listOf("m4a", "mp3", "opus", "ogg", "wav", "aac") && f.optInt("height", 0) == 0) continue

                        var h = f.optInt("height", 0)
                        if (h == 0) {
                            val res = f.optString("resolution", "") + " " + f.optString("format_note", "")
                            val mRes = Regex("""(\d{3,4})x(\d{3,4})""").find(res)
                            val mP = Regex("""(\d{3,4})p""", RegexOption.IGNORE_CASE).find(res)
                            h = mRes?.groupValues?.get(2)?.toIntOrNull()
                                ?: mP?.groupValues?.get(1)?.toIntOrNull()
                                ?: 0
                        }

                        val hasAudio = acodec != "none"
                        var sz = f.optLong("filesize", f.optLong("filesize_approx", 0L))
                        if (sz == 0L && f.optDouble("tbr", 0.0) > 0 && duration > 0) {
                            sz = ((f.optDouble("tbr") * 1000.0 / 8.0) * duration).toLong()
                        }
                        val totalEst = sz + if (hasAudio) 0L else bestAudioSize
                        val fps = f.optDouble("fps", 30.0)

                        if (h >= 144) {
                            val score = (if (ext == "mp4") 200 else 100) + (if (hasAudio) 50 else 0) + (if (vcodec.contains("avc")) 10 else 0)
                            val prev = byHeight[h]
                            if (prev == null || score > prev.optInt("_score", 0)) {
                                byHeight[h] = JSONObject().apply {
                                    put("_score", score)
                                    put("format_id", f.optString("format_id", "best"))
                                    put("height", h)
                                    put("label", "${h}p" + if (fps >= 50) " (60fps)" else "")
                                    put("size_text", if (totalEst > 0) formatBytes(totalEst) else "تخمینی")
                                    put("quality", h.toString())
                                }
                            }
                        } else if (f.optString("format_id").isNotBlank()) {
                            fallback.add(
                                JSONObject().apply {
                                    put("format_id", f.optString("format_id"))
                                    put("label", "${f.optString("format_note", f.optString("format_id"))} (${ext.uppercase(Locale.US)})")
                                    put("size_text", if (totalEst > 0) formatBytes(totalEst) else "تخمینی")
                                    put("quality", "best")
                                }
                            )
                        }
                    }

                    val qArr = JSONArray()
                    byHeight.values.sortedByDescending { it.optInt("height") }.forEach { qArr.put(it) }
                    if (qArr.length() == 0 && fallback.isNotEmpty()) {
                        fallback.take(8).forEach { qArr.put(it) }
                    }
                    if (qArr.length() == 0) {
                        qArr.put(
                            JSONObject()
                                .put("format_id", "best")
                                .put("label", "بهترین کیفیت موجود")
                                .put("size_text", "خودکار")
                                .put("quality", "best")
                        )
                    }

                    // زیرنویس‌های موجود
                    val subLangs = linkedSetOf<String>()
                    listOf("subtitles", "automatic_captions").forEach { key ->
                        val obj = raw.optJSONObject(key)
                        val keys = obj?.keys()
                        while (keys != null && keys.hasNext()) {
                            subLangs.add(keys.next())
                        }
                    }
                    val subsArr = JSONArray()
                    val priority = listOf("fa", "en", "en-US", "ar", "tr", "de", "fr")
                    subLangs.sortedBy { val idx = priority.indexOf(it); if (idx >= 0) idx else 99 }
                        .take(15)
                        .forEach { subsArr.put(it) }

                    val out = JSONObject().apply {
                        put("ok", true)
                        put("is_direct", false)
                        put("is_playlist", false)
                        put("url", raw.optString("webpage_url", url))
                        put("title", raw.optString("title", "ویدیو"))
                        put("uploader", raw.optString("uploader", raw.optString("channel", "")))
                        put("duration_text", formatDuration(duration.toLong()))
                        put("thumbnail", raw.optString("thumbnail", ""))
                        put("yt_client", usedClient)
                        put("qualities", qArr)
                        put("subtitles", subsArr)
                    }
                    sendToWeb("inspect_result", out.toString())
                } catch (e: Exception) {
                    sendToWeb(
                        "inspect_result",
                        JSONObject().put("ok", false).put("error", (e.message ?: "خطا در بررسی لینک").take(260)).toString()
                    )
                }
            }
        }

        @JavascriptInterface
        fun searchYoutube(query: String) {
            scope.launch {
                try {
                    LocalEngine.initEngines(applicationContext)
                    val req = YoutubeDLRequest("ytsearch12:${query.trim()}")
                    req.addOption("-J")
                    req.addOption("--flat-playlist")
                    req.addOption("--no-warnings")
                    val resp = YoutubeDL.getInstance().execute(req)
                    val raw = JSONObject(resp.out)
                    val entries = raw.optJSONArray("entries") ?: JSONArray()
                    val results = JSONArray()
                    for (i in 0 until entries.length()) {
                        val ent = entries.optJSONObject(i) ?: continue
                        val id = ent.optString("id", "")
                        if (id.isBlank()) continue
                        results.put(
                            JSONObject().apply {
                                put("id", id)
                                put("title", ent.optString("title", "بدون عنوان"))
                                put("channel", ent.optString("channel", ent.optString("uploader", "")))
                                put("duration_text", formatDuration(ent.optLong("duration", 0L)))
                                put("url", "https://www.youtube.com/watch?v=$id")
                                put("thumbnail", "https://i.ytimg.com/vi/$id/hqdefault.jpg")
                            }
                        )
                    }
                    sendToWeb("search_result", JSONObject().put("ok", true).put("results", results).toString())
                } catch (e: Exception) {
                    sendToWeb("search_result", JSONObject().put("ok", false).put("error", (e.message ?: "خطا در جستجو").take(200)).toString())
                }
            }
        }

        @JavascriptInterface
        fun saveThumbnail(thumbUrl: String, title: String) {
            scope.launch {
                try {
                    val conn = (URL(thumbUrl).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", LocalEngine.USER_AGENT)
                    }
                    val bytes = conn.inputStream.use { it.readBytes() }
                    conn.disconnect()
                    val clean = (title.ifBlank { "thumbnail" }).replace(Regex("""[\\/*?:"<>|\r\n]+"""), "_").take(60) + ".jpg"
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, clean)
                            put(MediaStore.Downloads.MIME_TYPE, "image/jpeg")
                            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AliDownloader")
                        }
                        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        if (uri != null) {
                            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        }
                    } else {
                        @Suppress("DEPRECATION")
                        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AliDownloader").apply { mkdirs() }
                        val dst = File(dir, clean)
                        dst.writeBytes(bytes)
                        MediaScannerConnection.scanFile(this@MainActivity, arrayOf(dst.absolutePath), arrayOf("image/jpeg"), null)
                    }
                    sendToWeb("toast", JSONObject().put("msg", "✅ کاور HD در Downloads/AliDownloader ذخیره شد").toString())
                } catch (e: Exception) {
                    sendToWeb("toast", JSONObject().put("msg", "❌ خطا در ذخیره کاور").toString())
                }
            }
        }

        @JavascriptInterface
        fun startDownload(payloadJson: String) {
            val intent = Intent(this@MainActivity, DownloadService::class.java).apply {
                action = DownloadService.ACTION_START
                putExtra("payload", payloadJson)
            }
            ContextCompat.startForegroundService(this@MainActivity, intent)
        }

        @JavascriptInterface
        fun pauseJob(jobId: String) {
            val intent = Intent(this@MainActivity, DownloadService::class.java).apply {
                action = DownloadService.ACTION_PAUSE
                putExtra("job_id", jobId)
            }
            startService(intent)
        }

        @JavascriptInterface
        fun resumeJob(jobId: String) {
            val intent = Intent(this@MainActivity, DownloadService::class.java).apply {
                action = DownloadService.ACTION_RESUME
                putExtra("job_id", jobId)
            }
            ContextCompat.startForegroundService(this@MainActivity, intent)
        }

        @JavascriptInterface
        fun cancelJob(jobId: String) {
            val intent = Intent(this@MainActivity, DownloadService::class.java).apply {
                action = DownloadService.ACTION_CANCEL
                putExtra("job_id", jobId)
            }
            startService(intent)
        }

        @JavascriptInterface
        fun removeJob(jobId: String) {
            LocalEngine.jobs.remove(jobId)
            LocalEngine.jobRequests.remove(jobId)
            LocalEngine.getPartialDir(applicationContext, jobId).deleteRecursively()
            LocalEngine.emitJobs()
        }

        @JavascriptInterface
        fun refreshJobs() {
            LocalEngine.emitJobs()
        }

        @JavascriptInterface
        fun updateYtDlp() {
            scope.launch {
                try {
                    LocalEngine.initEngines(applicationContext)
                    val status = YoutubeDL.getInstance().updateYoutubeDL(applicationContext)
                    LocalEngine.ytdlpVersion = YoutubeDL.getInstance().version(applicationContext) ?: ""
                    sendToWeb(
                        "update_result",
                        JSONObject()
                            .put("ok", true)
                            .put("status", status?.name ?: "DONE")
                            .put("version", LocalEngine.ytdlpVersion)
                            .toString()
                    )
                } catch (e: Exception) {
                    sendToWeb(
                        "update_result",
                        JSONObject().put("ok", false).put("error", (e.message ?: "خطا در بروزرسانی").take(200)).toString()
                    )
                }
            }
        }

        @JavascriptInterface
        fun saveCookies(text: String) {
            val file = LocalEngine.getCookieFile(applicationContext)
            if (text.isBlank()) {
                if (file.exists()) file.delete()
                CookieManager.getInstance().removeAllCookies(null)
                sendToWeb("cookie_saved", JSONObject().put("count", 0).toString())
            } else {
                val fixed = if (!text.contains("# Netscape") && text.contains("\t")) {
                    "# Netscape HTTP Cookie File\n$text"
                } else text
                file.writeText(fixed)
                val count = fixed.lines().count { it.isNotBlank() && !it.startsWith("#") }
                sendToWeb("cookie_saved", JSONObject().put("count", count).toString())
            }
        }

        @JavascriptInterface
        fun getCookieCount(): Int {
            val file = LocalEngine.getCookieFile(applicationContext)
            if (!file.exists()) return 0
            return file.readLines().count { it.isNotBlank() && !it.startsWith("#") }
        }

        @JavascriptInterface
        fun openFile(uriStr: String, mime: String) {
            runOnUiThread {
                try {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(Uri.parse(uriStr), mime.ifBlank { "*/*" })
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "باز کردن فایل"))
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun shareFile(uriStr: String, mime: String) {
            runOnUiThread {
                try {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = mime.ifBlank { "*/*" }
                        putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "اشتراک‌گذاری فایل"))
                } catch (_: Exception) {}
            }
        }
    }

    private fun formatDuration(sec: Long): String {
        if (sec <= 0) return "--:--"
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) String.format(Locale.US, "%02d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
    }

    private fun formatBytes(bytes: Long): String {
        val units = arrayOf("B", "KB", "MB", "GB")
        var v = bytes.toDouble()
        var idx = 0
        while (v >= 1024 && idx < units.lastIndex) {
            v /= 1024.0
            idx++
        }
        return if (idx >= 2) String.format(Locale.US, "%.1f %s", v, units[idx]) else String.format(Locale.US, "%.0f %s", v, units[idx])
    }
}
