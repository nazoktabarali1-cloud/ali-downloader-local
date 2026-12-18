package com.ali.downloader

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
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
            val urlRegex = Regex("""https?://\S+""")
            val found = urlRegex.find(text)?.value ?: text.trim()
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

    inner class NativeBridge {

        @JavascriptInterface
        fun getClipboard(): String {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            return cm.primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString()?.trim() ?: ""
        }

        @JavascriptInterface
        fun inspectUrl(url: String) {
            scope.launch {
                try {
                    LocalEngine.initEngines(applicationContext)
                    val req = YoutubeDLRequest(url.trim())
                    req.addOption("-J")
                    req.addOption("--no-playlist")
                    req.addOption("--no-warnings")
                    val ck = LocalEngine.getCookieFile(applicationContext)
                    if (ck.exists() && ck.length() > 10) {
                        req.addOption("--cookies", ck.absolutePath)
                    }
                    val resp = YoutubeDL.getInstance().execute(req)
                    val raw = JSONObject(resp.out)

                    val formats = raw.optJSONArray("formats") ?: JSONArray()
                    val duration = raw.optDouble("duration", 0.0)
                    var bestAudioSize = 0L
                    for (i in 0 until formats.length()) {
                        val f = formats.getJSONObject(i)
                        if (f.optString("acodec") != "none" && f.optString("vcodec") == "none") {
                            val sz = f.optLong("filesize", f.optLong("filesize_approx", 0L))
                            if (sz > bestAudioSize) bestAudioSize = sz
                        }
                    }

                    val byHeight = linkedMapOf<Int, JSONObject>()
                    for (i in 0 until formats.length()) {
                        val f = formats.getJSONObject(i)
                        val vcodec = f.optString("vcodec", "")
                        val ext = f.optString("ext", "mp4").lowercase()
                        if (vcodec == "none" || ext in listOf("mhtml", "jpg", "png", "webp", "vtt", "srt")) continue
                        val h = f.optInt("height", 0)
                        if (h < 144) continue
                        val hasAudio = f.optString("acodec", "") != "none"
                        var sz = f.optLong("filesize", f.optLong("filesize_approx", 0L))
                        if (sz == 0L && f.optDouble("tbr", 0.0) > 0 && duration > 0) {
                            sz = ((f.optDouble("tbr") * 1000.0 / 8.0) * duration).toLong()
                        }
                        val totalEst = sz + if (hasAudio) 0L else bestAudioSize
                        val score = (if (ext == "mp4") 200 else 100) + (if (hasAudio) 50 else 0)
                        val prev = byHeight[h]
                        if (prev == null || score > prev.optInt("_score", 0)) {
                            byHeight[h] = JSONObject().apply {
                                put("_score", score)
                                put("format_id", f.optString("format_id", "best"))
                                put("height", h)
                                put("label", "${h}p")
                                put("size_text", if (totalEst > 0) formatBytes(totalEst) else "تخمینی")
                                put("quality", h.toString())
                            }
                        }
                    }

                    val qArr = JSONArray()
                    byHeight.values.sortedByDescending { it.optInt("height") }.forEach { qArr.put(it) }
                    if (qArr.length() == 0) {
                        qArr.put(
                            JSONObject()
                                .put("format_id", "best")
                                .put("label", "بهترین کیفیت موجود")
                                .put("size_text", "خودکار")
                                .put("quality", "best")
                        )
                    }

                    val out = JSONObject().apply {
                        put("ok", true)
                        put("url", raw.optString("webpage_url", url))
                        put("title", raw.optString("title", "ویدیو"))
                        put("uploader", raw.optString("uploader", raw.optString("channel", "")))
                        put("duration_text", formatDuration(duration.toLong()))
                        put("thumbnail", raw.optString("thumbnail", ""))
                        put("qualities", qArr)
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
        fun startDownload(payloadJson: String) {
            val intent = Intent(this@MainActivity, DownloadService::class.java).apply {
                action = DownloadService.ACTION_START
                putExtra("payload", payloadJson)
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
        return if (h > 0) String.format("%02d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    private fun formatBytes(bytes: Long): String {
        val units = arrayOf("B", "KB", "MB", "GB")
        var v = bytes.toDouble()
        var idx = 0
        while (v >= 1024 && idx < units.lastIndex) {
            v /= 1024.0
            idx++
        }
        return if (idx >= 2) String.format("%.1f %s", v, units[idx]) else String.format("%.0f %s", v, units[idx])
    }
}
