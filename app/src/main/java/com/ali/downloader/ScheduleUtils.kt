package com.ali.downloader

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import java.util.Calendar
import java.util.Locale

data class ScheduleConfig(
    val enabled: Boolean = false,
    val startHour: Int = 2,
    val startMinute: Int = 0,
    val stopEnabled: Boolean = false,
    val stopHour: Int = 7,
    val stopMinute: Int = 0
) {
    fun formatStart(): String = String.format(Locale.US, "%02d:%02d", startHour, startMinute)
    fun formatStop(): String = String.format(Locale.US, "%02d:%02d", stopHour, stopMinute)
}

object ScheduleStore {
    private const val PREFS = "ali_dl_pro_schedule"
    private const val REQ_START = 9001
    private const val REQ_STOP = 9002
    const val ACTION_ALARM_START = "com.ali.downloader.ALARM_START"
    const val ACTION_ALARM_STOP = "com.ali.downloader.ALARM_STOP"

    fun load(ctx: Context): ScheduleConfig {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return ScheduleConfig(
            enabled = p.getBoolean("enabled", false),
            startHour = p.getInt("start_hour", 2).coerceIn(0, 23),
            startMinute = p.getInt("start_min", 0).coerceIn(0, 59),
            stopEnabled = p.getBoolean("stop_enabled", false),
            stopHour = p.getInt("stop_hour", 7).coerceIn(0, 23),
            stopMinute = p.getInt("stop_min", 0).coerceIn(0, 59)
        )
    }

    fun saveAndApply(ctx: Context, cfg: ScheduleConfig) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", cfg.enabled)
            .putInt("start_hour", cfg.startHour.coerceIn(0, 23))
            .putInt("start_min", cfg.startMinute.coerceIn(0, 59))
            .putBoolean("stop_enabled", cfg.stopEnabled)
            .putInt("stop_hour", cfg.stopHour.coerceIn(0, 23))
            .putInt("stop_min", cfg.stopMinute.coerceIn(0, 59))
            .apply()

        cancelAlarms(ctx)
        if (cfg.enabled) {
            scheduleNext(ctx, ACTION_ALARM_START, REQ_START, cfg.startHour, cfg.startMinute)
            if (cfg.stopEnabled) {
                scheduleNext(ctx, ACTION_ALARM_STOP, REQ_STOP, cfg.stopHour, cfg.stopMinute)
            }
        }
    }

    fun cancelAlarms(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(buildPendingIntent(ctx, ACTION_ALARM_START, REQ_START))
        am.cancel(buildPendingIntent(ctx, ACTION_ALARM_STOP, REQ_STOP))
    }

    private fun scheduleNext(ctx: Context, action: String, reqCode: Int, hour: Int, minute: Int) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        val pi = buildPendingIntent(ctx, action, reqCode)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
    }

    private fun buildPendingIntent(ctx: Context, action: String, reqCode: Int): PendingIntent {
        val intent = Intent(ctx, DownloadScheduleReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            ctx,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

class DownloadScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val cfg = ScheduleStore.load(context)
        when (intent?.action) {
            ScheduleStore.ACTION_ALARM_START -> {
                val svc = Intent(context, DownloadService::class.java).apply {
                    action = DownloadService.ACTION_RESUME_ALL
                }
                ContextCompat.startForegroundService(context, svc)
                LocalEngine.addLog(context, "info", "SCHEDULE", "شروع خودکار صف دانلود (${cfg.formatStart()})")
                if (cfg.enabled) ScheduleStore.saveAndApply(context, cfg)
            }
            ScheduleStore.ACTION_ALARM_STOP -> {
                val svc = Intent(context, DownloadService::class.java).apply {
                    action = DownloadService.ACTION_PAUSE_ALL
                }
                context.startService(svc)
                LocalEngine.addLog(context, "info", "SCHEDULE", "توقف خودکار صف دانلود (${cfg.formatStop()})")
                if (cfg.enabled && cfg.stopEnabled) ScheduleStore.saveAndApply(context, cfg)
            }
        }
    }
}
