package com.ali.downloader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.sqrt

data class TelemetrySample(
    val timestampMs: Long,
    val speedBps: Long,
    val emaBps: Long,
    val percent: Float
)

data class TelemetrySnapshot(
    val samples: List<TelemetrySample>,
    val currentSpeedBps: Long,
    val emaSpeedBps: Long,
    val peakSpeedBps: Long,
    val etaSeconds: Long,
    val stabilityPercent: Int
)

object DownloadTelemetryStore {
    private const val MAX_SAMPLES = 60
    private const val EMA_ALPHA = 0.25

    private class JobMetrics {
        val samples = ArrayDeque<TelemetrySample>(MAX_SAMPLES + 2)
        var emaSpeed: Double = 0.0
        var peakSpeed: Long = 0L
        var lastRecordedMs: Long = 0L
    }

    private val store = ConcurrentHashMap<String, JobMetrics>()

    fun record(
        jobId: String,
        speedBps: Long,
        downloadedBytes: Long,
        totalBytes: Long,
        percent: Float
    ) {
        val now = System.currentTimeMillis()
        val m = store.getOrPut(jobId) { JobMetrics() }
        synchronized(m) {
            if (now - m.lastRecordedMs < 450L && m.samples.isNotEmpty()) return
            m.lastRecordedMs = now

            val safeSpeed = max(0L, speedBps)
            m.emaSpeed = if (m.emaSpeed <= 0.0) {
                safeSpeed.toDouble()
            } else {
                EMA_ALPHA * safeSpeed + (1.0 - EMA_ALPHA) * m.emaSpeed
            }
            if (safeSpeed > m.peakSpeed) m.peakSpeed = safeSpeed

            if (m.samples.size >= MAX_SAMPLES) {
                m.samples.removeFirst()
            }
            m.samples.addLast(
                TelemetrySample(
                    timestampMs = now,
                    speedBps = safeSpeed,
                    emaBps = m.emaSpeed.toLong(),
                    percent = percent.coerceIn(0f, 100f)
                )
            )
        }
    }

    fun snapshot(jobId: String, downloadedBytes: Long, totalBytes: Long): TelemetrySnapshot {
        val m = store[jobId] ?: return TelemetrySnapshot(
            samples = emptyList(),
            currentSpeedBps = 0L,
            emaSpeedBps = 0L,
            peakSpeedBps = 0L,
            etaSeconds = -1L,
            stabilityPercent = 100
        )
        synchronized(m) {
            val list = m.samples.toList()
            val cur = list.lastOrNull()?.speedBps ?: 0L
            val ema = m.emaSpeed.toLong()
            val remaining = max(0L, totalBytes - downloadedBytes)
            val eta = if (totalBytes > 0L && ema > 0L) remaining / ema else -1L
            val stability = computeStability(list)
            return TelemetrySnapshot(
                samples = list,
                currentSpeedBps = cur,
                emaSpeedBps = ema,
                peakSpeedBps = m.peakSpeed,
                etaSeconds = eta,
                stabilityPercent = stability
            )
        }
    }

    fun clear(jobId: String) {
        store.remove(jobId)
    }

    private fun computeStability(samples: List<TelemetrySample>): Int {
        if (samples.size < 4) return 100
        val recent = samples.takeLast(15).map { it.speedBps.toDouble() }
        val mean = recent.average()
        if (mean <= 1.0) return 0
        val variance = recent.map { (it - mean) * (it - mean) }.average()
        val cv = sqrt(variance) / mean
        return ((1.0 - cv.coerceIn(0.0, 1.0)) * 100.0).toInt().coerceIn(0, 100)
    }

    fun formatSpeed(bps: Long): String {
        if (bps <= 0L) return "0 B/s"
        val kb = bps / 1024.0
        val mb = kb / 1024.0
        return when {
            mb >= 1.0 -> String.format(Locale.US, "%.2f MB/s", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.1f KB/s", kb)
            else -> "$bps B/s"
        }
    }

    fun formatEta(sec: Long): String {
        if (sec < 0L) return "--:--"
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }
}

@Composable
fun ProDownloadTelemetryCard(
    jobId: String,
    downloadedBytes: Long,
    totalBytes: Long,
    percent: Float,
    connections: Int = 8,
    modifier: Modifier = Modifier
) {
    val snap = remember(jobId, downloadedBytes, percent) {
        DownloadTelemetryStore.snapshot(jobId, downloadedBytes, totalBytes)
    }

    val cyan = Color(0xFF38BDF8)
    val green = Color(0xFF22C55E)
    val amber = Color(0xFFF59E0B)
    val red = Color(0xFFEF4444)
    val muted = Color(0xFF94A3B8)
    val stabilityColor = when {
        snap.stabilityPercent >= 75 -> green
        snap.stabilityPercent >= 45 -> amber
        else -> red
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF070A0F))
            .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(16.dp))
            .padding(12.dp)
    ) {
        // ردیف آمار کلیدی
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            MetricPill("سرعت لحظه‌ای", DownloadTelemetryStore.formatSpeed(snap.currentSpeedBps), cyan)
            MetricPill("میانگین EMA", DownloadTelemetryStore.formatSpeed(snap.emaSpeedBps), green)
            MetricPill("رکورد (Peak)", DownloadTelemetryStore.formatSpeed(snap.peakSpeedBps), amber)
            MetricPill("ETA دقیق", DownloadTelemetryStore.formatEta(snap.etaSeconds), Color.White)
        }

        Spacer(Modifier.height(10.dp))

        // نمودار زنده سرعت (لحظه‌ای + خط میانگین EMA)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF030508))
                .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(12.dp))
                .padding(horizontal = 8.dp, vertical = 8.dp)
        ) {
            val maxScale = max(
                snap.peakSpeedBps.toFloat() * 1.15f,
                1024f * 100f
            )

            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                // خطوط راهنمای افقی (۰٪، ۵۰٪، ۱۰۰٪)
                val gridColor = Color(0x1FFFFFFF)
                val dashGrid = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                listOf(0f, 0.5f, 1f).forEach { frac ->
                    val y = h * frac
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, y),
                        end = Offset(w, y),
                        strokeWidth = 1f,
                        pathEffect = dashGrid
                    )
                }

                val pts = snap.samples
                if (pts.size >= 2) {
                    val stepX = w / (pts.size - 1).coerceAtLeast(1)

                    val speedPath = Path()
                    val fillPath = Path()
                    val emaPath = Path()

                    pts.forEachIndexed { idx, s ->
                        val x = idx * stepX
                        val ySpeed = h - ((s.speedBps.toFloat() / maxScale).coerceIn(0f, 1f) * h)
                        val yEma = h - ((s.emaBps.toFloat() / maxScale).coerceIn(0f, 1f) * h)

                        if (idx == 0) {
                            speedPath.moveTo(x, ySpeed)
                            emaPath.moveTo(x, yEma)
                            fillPath.moveTo(x, h)
                            fillPath.lineTo(x, ySpeed)
                        } else {
                            val prevX = (idx - 1) * stepX
                            val prevY = h - ((pts[idx - 1].speedBps.toFloat() / maxScale).coerceIn(0f, 1f) * h)
                            val cx = (prevX + x) / 2f
                            speedPath.cubicTo(cx, prevY, cx, ySpeed, x, ySpeed)
                            fillPath.cubicTo(cx, prevY, cx, ySpeed, x, ySpeed)
                            emaPath.lineTo(x, yEma)
                        }
                    }

                    fillPath.lineTo(w, h)
                    fillPath.close()

                    // گرادیانت زیر منحنی
                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(cyan.copy(alpha = 0.32f), Color.Transparent)
                        )
                    )

                    // خط میانگین EMA
                    drawPath(
                        path = emaPath,
                        color = green.copy(alpha = 0.85f),
                        style = Stroke(
                            width = 2.2f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f)
                        )
                    )

                    // خط سرعت لحظه‌ای
                    drawPath(
                        path = speedPath,
                        color = cyan,
                        style = Stroke(width = 3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )

                    // نقطه زنده انتهای نمودار
                    val lastY = h - ((pts.last().speedBps.toFloat() / maxScale).coerceIn(0f, 1f) * h)
                    drawCircle(color = cyan.copy(alpha = 0.3f), radius = 10f, center = Offset(w, lastY))
                    drawCircle(color = Color.White, radius = 4.5f, center = Offset(w, lastY))
                }
            }

            Text(
                text = "سقف: ${DownloadTelemetryStore.formatSpeed(maxScale.toLong())}",
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace,
                color = muted,
                modifier = Modifier.align(Alignment.TopEnd)
            )
        }

        Spacer(Modifier.height(10.dp))

        // نوار پیشرفت دقیق + نقشه قطعات (Chunk Map)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = String.format(Locale.US, "پیشرفت دقیق: %.2f%%", percent.coerceIn(0f, 100f)),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = Color.White
            )
            Text(
                text = "پایداری: ${snap.stabilityPercent}% • $connections کانال",
                fontSize = 10.sp,
                color = stabilityColor,
                fontWeight = FontWeight.SemiBold
            )
        }

        Spacer(Modifier.height(6.dp))

        val segmentCount = connections.coerceIn(4, 16)
        val exactFill = (percent.coerceIn(0f, 100f) / 100f) * segmentCount

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
        ) {
            val gap = 4.dp.toPx()
            val segW = (size.width - gap * (segmentCount - 1)) / segmentCount
            val r = CornerRadius(4.dp.toPx(), 4.dp.toPx())

            for (i in 0 until segmentCount) {
                val left = i * (segW + gap)
                val segProgress = (exactFill - i).coerceIn(0f, 1f)

                drawRoundRect(
                    color = Color(0x1EFFFFFF),
                    topLeft = Offset(left, 0f),
                    size = Size(segW, size.height),
                    cornerRadius = r
                )
                if (segProgress > 0f) {
                    val color = if (segProgress >= 1f) green else cyan
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(left, 0f),
                        size = Size(segW * segProgress, size.height),
                        cornerRadius = r
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricPill(label: String, value: String, accent: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 9.sp, color = Color(0xFF94A3B8))
        Text(
            text = value,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = accent
        )
    }
}
