package app.frvokabeln.ui

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import app.frvokabeln.data.DictDb
import app.frvokabeln.io.DebugLog
import app.frvokabeln.io.Prefs
import app.frvokabeln.service.WorkService
import kotlin.concurrent.thread

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        DebugLog.init(this)
        val p = Prefs(this)
        if (!p.firstRunDone) {
            // Standard bei Installation: Deutsch
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("de"))
            p.language = "de"
            p.firstRunDone = true
            DebugLog.i("Erster Start: Sprache Deutsch gesetzt")
        }
        DebugLog.i("Oberflächensprache: ${p.language}; App-Locales: ${AppCompatDelegate.getApplicationLocales().toLanguageTags()}")
        WorkService.channels(this)
        thread(name = "dict-open") { DictDb.open(this) }
    }
}

object Languages {
    /** Code -> Name in der jeweiligen Sprache. */
    val ALL = listOf(
        "de" to "Deutsch",
        "en" to "English",
        "zh" to "中文 (普通话)",
        "hi" to "हिन्दी",
        "es" to "Español",
        "fr" to "Français",
        "ar" to "العربية",
        "bn" to "বাংলা",
        "pt" to "Português",
        "ru" to "Русский",
        "ur" to "اردو",
    )

    fun name(code: String) = ALL.firstOrNull { it.first == code }?.second ?: code

    fun apply(p: Prefs, code: String) {
        p.language = code
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(code))
        DebugLog.i("Sprache geändert: $code")
    }
}
