package com.ali.downloader

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import org.json.JSONObject

class QuickShareActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sharedText = intent?.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent?.dataString
            ?: ""
        val foundUrl = Regex("""(https?://\S+|magnet:\?\S+)""").find(sharedText)?.value
            ?: sharedText.trim()

        if (foundUrl.isBlank()) {
            finish()
            return
        }

        val isMagnet = LocalEngine.isMagnetOrTorrent(foundUrl)

        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x99000000))
                        .clickable { finish() },
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(Color(0xF00B0F19))
                            .border(1.dp, Color(0x4438BDF8), RoundedCornerShape(24.dp))
                            .clickable(enabled = false) {}
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            "دانلود سریع — Ali Downloader Pro",
                            color = Color(0xFF38BDF8),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Text(
                            foundUrl,
                            color = Color(0xFFCBD5E1),
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )

                        if (isMagnet) {
                            QuickOptionBtn("دانلود تورنت با aria2c", Color(0xFF22C55E)) {
                                dispatchDownload(foundUrl, "torrent", "")
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                QuickOptionBtn("ویدیو 720p", Color(0xFF38BDF8), Modifier.weight(1f)) {
                                    dispatchDownload(foundUrl, "video", "720")
                                }
                                QuickOptionBtn("ویدیو 1080p", Color(0xFFA855F7), Modifier.weight(1f)) {
                                    dispatchDownload(foundUrl, "video", "1080")
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                QuickOptionBtn("صدا (MP3)", Color(0xFF22C55E), Modifier.weight(1f)) {
                                    dispatchDownload(foundUrl, "audio", "")
                                }
                                QuickOptionBtn("مستقیم aria2c", Color(0xFFF59E0B), Modifier.weight(1f)) {
                                    dispatchDownload(foundUrl, "direct", "")
                                }
                            }
                        }

                        QuickOptionBtn("باز کردن در برنامه اصلی (انتخاب دقیق)", Color(0xFF64748B)) {
                            val mainIntent = Intent(this@QuickShareActivity, MainActivity::class.java).apply {
                                action = Intent.ACTION_SEND
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, foundUrl)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            }
                            startActivity(mainIntent)
                            finish()
                        }
                    }
                }
            }
        }
    }

    private fun dispatchDownload(url: String, mode: String, quality: String) {
        val payload = JSONObject()
            .put("url", url)
            .put("mode", mode)
            .put("quality", quality)
            .put("use_aria2", true)
        val svc = Intent(this, DownloadService::class.java).apply {
            action = DownloadService.ACTION_START
            putExtra("payload", payload.toString())
        }
        ContextCompat.startForegroundService(this, svc)
        finish()
    }

    @androidx.compose.runtime.Composable
    private fun QuickOptionBtn(
        label: String,
        color: Color,
        modifier: Modifier = Modifier.fillMaxWidth(),
        onClick: () -> Unit
    ) {
        Button(
            onClick = onClick,
            modifier = modifier.height(44.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = color.copy(alpha = 0.24f),
                contentColor = Color.White
            ),
            border = BorderStroke(1.dp, color.copy(alpha = 0.75f))
        ) {
            Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}
