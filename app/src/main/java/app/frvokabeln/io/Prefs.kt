package app.frvokabeln.io

import android.content.Context
import android.content.SharedPreferences
import app.frvokabeln.BuildConfig
import app.frvokabeln.core.Tolerance

class Prefs(ctx: Context) {
    private val p: SharedPreferences = ctx.applicationContext.getSharedPreferences(BuildConfig.PREFS_NAME, Context.MODE_PRIVATE)

    private fun b(k: String, d: Boolean) = p.getBoolean(k, d)
    private fun s(k: String) = p.getString(k, null)
    private fun put(k: String, v: Any?) = p.edit().apply {
        when (v) {
            null -> remove(k)
            is Boolean -> putBoolean(k, v)
            is Int -> putInt(k, v)
            is Long -> putLong(k, v)
            is String -> putString(k, v)
        }
    }.apply()

    var language: String
        get() = s("language") ?: "de"
        set(v) = put("language", v)

    var firstRunDone: Boolean
        get() = b("firstRunDone", false)
        set(v) = put("firstRunDone", v)

    /** Wie oft eine Vokabel richtig beantwortet werden muss, bis sie als gelernt gilt. */
    var required: Int
        get() = p.getInt("required", 3).coerceIn(1, 20)
        set(v) = put("required", v.coerceIn(1, 20))

    var resetOnWrong: Boolean
        get() = b("resetOnWrong", false)
        set(v) = put("resetOnWrong", v)

    var tolerance: Tolerance
        get() = runCatching { Tolerance.valueOf(s("tolerance") ?: "NORMAL") }.getOrDefault(Tolerance.NORMAL)
        set(v) = put("tolerance", v.name)

    var synonyms: Boolean
        get() = b("synonyms", true)
        set(v) = put("synonyms", v)

    var caseNotes: Boolean
        get() = b("caseNotes", true)
        set(v) = put("caseNotes", v)

    var noAutocorrect: Boolean
        get() = b("noAutocorrect", true)
        set(v) = put("noAutocorrect", v)

    var online: Boolean
        get() = b("online", true)
        set(v) = put("online", v)

    var myMemoryEmail: String
        get() = s("mmEmail") ?: ""
        set(v) = put("mmEmail", v.trim())

    var mlkit: Boolean
        get() = b("mlkit", true)
        set(v) = put("mlkit", v)

    /** Persistenter Standard-Ausgabeordner (SAF-Baum-URI); leer = Eingabeordner. */
    var outputTree: String?
        get() = s("outputTree")
        set(v) = put("outputTree", v)

    var autoExport: Boolean
        get() = b("autoExport", true)
        set(v) = put("autoExport", v)

    var subfolders: Boolean
        get() = b("subfolders", false)
        set(v) = put("subfolders", v)

    var notifQuiz: Boolean
        get() = b("notifQuiz", false)
        set(v) = put("notifQuiz", v)

    var ttsAuto: Boolean
        get() = b("ttsAuto", false)
        set(v) = put("ttsAuto", v)

    /** V4: DeepL als erste Uebersetzungsquelle (Standard: an; ohne Schluessel wird DeepL uebersprungen). */
    var deeplEnabled: Boolean
        get() = b("deeplEnabled", true)
        set(v) = put("deeplEnabled", v)

    /** V4: DeepL-API-Schluessel (nur im privaten App-Speicher, wird nie protokolliert). */
    var deeplKey: String
        get() = s("deeplKey") ?: ""
        set(v) = put("deeplKey", v.trim())

    /** V4: trotz DeepL-Treffer zusaetzlich Woerterbuch-Varianten ergaenzen. */
    var deeplAddDict: Boolean
        get() = b("deeplAddDict", false)
        set(v) = put("deeplAddDict", v)

    /** V3: nach Spracheingabe sofort pruefen. */
    var voiceAuto: Boolean
        get() = b("voiceAuto", true)
        set(v) = put("voiceAuto", v)

    /** V3: Spracherkennung auf dem Geraet bevorzugen. */
    var voiceOffline: Boolean
        get() = b("voiceOffline", false)
        set(v) = put("voiceOffline", v)

    var lastInputTree: String?
        get() = s("lastInputTree")
        set(v) = put("lastInputTree", v)

    var lastInputDoc: String?
        get() = s("lastInputDoc")
        set(v) = put("lastInputDoc", v)

    /** Laufender Zaehler fuer die Abfrage-Reihenfolge. */
    var seq: Long
        get() = p.getLong("seq", 0L)
        set(v) = put("seq", v)

    var currentId: Long
        get() = p.getLong("currentId", -1L)
        set(v) = put("currentId", v)

    var draftAnswer: String
        get() = s("draft") ?: ""
        set(v) = put("draft", v)
}
