package app.frvokabeln.data

import app.frvokabeln.io.DebugLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Fehler der DeepL-API (HTTP-Code, z. B. 403 Schluessel ungueltig, 456 Kontingent erschoepft). */
class DeepLException(val code: Int, msg: String) : IOException(msg)

/**
 * V4: DeepL-API (Free oder Pro) – erste Uebersetzungsquelle.
 * Free-Schluessel enden auf ":fx" und nutzen api-free.deepl.com, Pro-Schluessel api.deepl.com.
 * Authentifizierung per Header "Authorization: DeepL-Auth-Key <Schluessel>".
 */
object DeepL {
    /** Nur fuer Tests: anderer Server statt DeepL. */
    @Volatile var baseOverride: String? = null

    const val MAX_TEXTS = 50

    fun base(key: String): String = baseOverride ?: if (key.trim().endsWith(":fx")) "https://api-free.deepl.com" else "https://api.deepl.com"

    fun mask(key: String): String = if (key.length <= 6) "***" else key.take(4) + "…" + key.takeLast(3)

    private fun open(key: String, path: String, method: String): HttpURLConnection =
        (URL(base(key) + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000; readTimeout = 20_000
            setRequestProperty("Authorization", "DeepL-Auth-Key ${key.trim()}")
            setRequestProperty("User-Agent", app.frvokabeln.BuildConfig.EXPORT_PREFIX + "/" + app.frvokabeln.BuildConfig.VERSION_CODE + " (Android)")
        }

    private fun errorText(code: Int): String = when (code) {
        400 -> "Ungültige Anfrage"
        401, 403 -> "API-Schlüssel ungültig"
        404 -> "Endpunkt nicht gefunden"
        413 -> "Anfrage zu groß"
        429 -> "Zu viele Anfragen"
        456 -> "Kontingent erschöpft"
        500, 502, 503, 504, 529 -> "DeepL vorübergehend nicht erreichbar"
        else -> "HTTP $code"
    }

    /**
     * Uebersetzt Franzoesisch -> Deutsch. Liefert die Uebersetzungen in derselben Reihenfolge (hoechstens 50 je Aufruf).
     * Bei 429/5xx wird bis zu 3-mal mit wachsender Pause wiederholt.
     */
    fun translate(key: String, texts: List<String>): List<String> {
        require(texts.size <= MAX_TEXTS)
        if (texts.isEmpty()) return emptyList()
        val body = JSONObject().apply {
            put("text", JSONArray(texts.map { it.replace('’', '\'') }))
            put("source_lang", "FR")
            put("target_lang", "DE")
        }.toString().toByteArray(Charsets.UTF_8)
        var wait = 1000L
        var attempt = 0
        while (true) {
            attempt++
            val con = open(key, "/v2/translate", "POST")
            try {
                con.doOutput = true
                con.setRequestProperty("Content-Type", "application/json")
                con.outputStream.use { it.write(body) }
                val code = con.responseCode
                if (code == 200) {
                    val j = JSONObject(con.inputStream.bufferedReader().use { it.readText() })
                    val arr = j.getJSONArray("translations")
                    return (0 until arr.length()).map { arr.getJSONObject(it).optString("text").trim() }
                }
                val retry = code == 429 || code >= 500
                if (retry && attempt < 4) {
                    DebugLog.w("DeepL HTTP $code – neuer Versuch in $wait ms")
                    Thread.sleep(wait); wait *= 2
                    continue
                }
                throw DeepLException(code, errorText(code))
            } finally {
                con.disconnect()
            }
        }
    }

    data class Usage(val count: Long, val limit: Long)

    /** Verbrauch des Kontingents (prueft zugleich den Schluessel). */
    fun usage(key: String): Usage {
        val con = open(key, "/v2/usage", "GET")
        try {
            val code = con.responseCode
            if (code != 200) throw DeepLException(code, errorText(code))
            val j = JSONObject(con.inputStream.bufferedReader().use { it.readText() })
            return Usage(j.optLong("character_count"), j.optLong("character_limit"))
        } finally {
            con.disconnect()
        }
    }
}
