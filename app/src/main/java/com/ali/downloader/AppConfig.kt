package com.ali.downloader

import android.content.Context
import android.net.Uri
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.MessageDigest
import java.util.Locale

data class NetworkConfig(
    val proxyEnabled: Boolean = false,
    val proxyType: String = "http", // http یا socks5
    val proxyHost: String = "127.0.0.1",
    val proxyPort: Int = 10808,
    val connections: Int = 8,       // 1 تا 16
    val speedLimitKbps: Int = 0,    // 0 = بدون محدودیت
    val userAgent: String = LocalEngine.USER_AGENT,
    val verifySsl: Boolean = true,
    val authUser: String = "",
    val authPass: String = "",
    val autoCategorize: Boolean = true,
    val vtApiKey: String = "",
    val ytdlpMirrorUrl: String = ""
) {
    fun proxyUrl(): String {
        val h = proxyHost.trim()
        if (!proxyEnabled || h.isBlank() || proxyPort <= 0) return ""
        return if (proxyType == "socks5") "socks5://$h:$proxyPort" else "http://$h:$proxyPort"
    }

    fun toJavaProxy(): Proxy {
        val h = proxyHost.trim()
        if (!proxyEnabled || h.isBlank() || proxyPort <= 0) return Proxy.NO_PROXY
        val type = if (proxyType == "socks5") Proxy.Type.SOCKS else Proxy.Type.HTTP
        return Proxy(type, InetSocketAddress(h, proxyPort))
    }

    fun speedLimitArg(): String {
        return if (speedLimitKbps > 0) "${speedLimitKbps}K" else ""
    }
}

object AppConfigStore {
    private const val PREFS = "ali_dl_pro_config"

    fun load(ctx: Context): NetworkConfig {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return NetworkConfig(
            proxyEnabled = p.getBoolean("proxy_enabled", false),
            proxyType = p.getString("proxy_type", "http") ?: "http",
            proxyHost = p.getString("proxy_host", "127.0.0.1") ?: "127.0.0.1",
            proxyPort = p.getInt("proxy_port", 10808),
            connections = p.getInt("connections", 8).coerceIn(1, 16),
            speedLimitKbps = p.getInt("speed_limit_kbps", 0).coerceAtLeast(0),
            userAgent = p.getString("user_agent", LocalEngine.USER_AGENT)
                ?.ifBlank { LocalEngine.USER_AGENT } ?: LocalEngine.USER_AGENT,
            verifySsl = p.getBoolean("verify_ssl", true),
            authUser = p.getString("auth_user", "") ?: "",
            authPass = p.getString("auth_pass", "") ?: "",
            autoCategorize = p.getBoolean("auto_categorize", true),
            vtApiKey = p.getString("vt_api_key", "") ?: "",
            ytdlpMirrorUrl = p.getString("ytdlp_mirror_url", "") ?: ""
        )
    }

    fun save(ctx: Context, cfg: NetworkConfig) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("proxy_enabled", cfg.proxyEnabled)
            .putString("proxy_type", cfg.proxyType)
            .putString("proxy_host", cfg.proxyHost.trim())
            .putInt("proxy_port", cfg.proxyPort.coerceIn(1, 65535))
            .putInt("connections", cfg.connections.coerceIn(1, 16))
            .putInt("speed_limit_kbps", cfg.speedLimitKbps.coerceAtLeast(0))
            .putString("user_agent", cfg.userAgent.trim().ifBlank { LocalEngine.USER_AGENT })
            .putBoolean("verify_ssl", cfg.verifySsl)
            .putString("auth_user", cfg.authUser)
            .putString("auth_pass", cfg.authPass)
            .putBoolean("auto_categorize", cfg.autoCategorize)
            .putString("vt_api_key", cfg.vtApiKey.trim())
            .putString("ytdlp_mirror_url", cfg.ytdlpMirrorUrl.trim())
            .apply()
    }

    fun computeUriHash(ctx: Context, uriStr: String, algorithm: String): String {
        val md = MessageDigest.getInstance(algorithm)
        val uri = Uri.parse(uriStr)
        val inp = ctx.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("فایل قابل خواندن نیست")
        inp.use { stream ->
            val buf = ByteArray(64 * 1024)
            var read: Int
            while (stream.read(buf).also { read = it } != -1) {
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { String.format(Locale.US, "%02x", it) }
    }
}
