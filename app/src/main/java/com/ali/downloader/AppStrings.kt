package com.ali.downloader

import android.content.Context

data class UiStrings(
    val isRtl: Boolean,
    val tabDownload: String,
    val tabSearch: String,
    val tabManager: String,
    val tabSettings: String,
    val statusReady: String,
    val statusInit: String,
    val modeSmart: String,
    val modeDirect: String,
    val modeBatch: String,
    val inspectBtn: String,
    val directBtn: String,
    val pauseAll: String,
    val resumeAll: String,
    val clearDone: String,
    val languageTitle: String,
    val scheduleTitle: String,
    val saveSchedule: String,
    val scheduleSaved: String
)

object AppLang {
    private const val PREFS = "ali_dl_pro_lang"

    fun load(ctx: Context): String {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("lang", "fa") ?: "fa"
    }

    fun save(ctx: Context, code: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("lang", if (code == "en") "en" else "fa")
            .apply()
    }

    fun strings(code: String): UiStrings {
        return if (code == "en") {
            UiStrings(
                isRtl = false,
                tabDownload = "Download",
                tabSearch = "Search",
                tabManager = "Queue",
                tabSettings = "Settings",
                statusReady = "Ready",
                statusInit = "Init",
                modeSmart = "Smart",
                modeDirect = "Direct",
                modeBatch = "Batch",
                inspectBtn = "Inspect Link",
                directBtn = "Direct Download (aria2c)",
                pauseAll = "Pause All",
                resumeAll = "Resume All",
                clearDone = "Clear Done",
                languageTitle = "App Language",
                scheduleTitle = "Download Scheduler",
                saveSchedule = "Save Schedule",
                scheduleSaved = "Schedule saved"
            )
        } else {
            UiStrings(
                isRtl = true,
                tabDownload = "دانلود",
                tabSearch = "جستجو",
                tabManager = "مدیریت",
                tabSettings = "تنظیمات",
                statusReady = "آماده",
                statusInit = "راه‌اندازی",
                modeSmart = "هوشمند",
                modeDirect = "مستقیم",
                modeBatch = "دسته‌ای",
                inspectBtn = "بررسی هوشمند لینک",
                directBtn = "دانلود مستقیم چندکاناله (aria2c)",
                pauseAll = "توقف همه",
                resumeAll = "ادامه همه",
                clearDone = "پاک کردن",
                languageTitle = "زبان برنامه",
                scheduleTitle = "زمان‌بندی دانلودها",
                saveSchedule = "ذخیره زمان‌بندی",
                scheduleSaved = "زمان‌بندی ذخیره شد"
            )
        }
    }
}
