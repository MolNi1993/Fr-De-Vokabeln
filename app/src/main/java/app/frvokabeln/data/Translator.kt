package app.frvokabeln.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator as MlTranslator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import app.frvokabeln.core.Norm
import app.frvokabeln.io.DebugLog
import app.frvokabeln.io.Prefs
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Found(val text: String, val origin: Int)

/**
 * Sucht deutsche Uebersetzungen fuer einen franzoesischen Ausdruck:
 *  1. optionale, kuratierte Liste (assets/curated.json, falls vorhanden)
 *  2. eingebettetes Woerterbuch (Wiktionary/FreeDict)
 *  3. optional online: MyMemory (Uebersetzungsspeicher + maschinelle Uebersetzung)
 *  4. optional Google ML Kit (Uebersetzung auf dem Geraet, Modell wird einmalig geladen)
 */
class Translator(private val ctx: Context) {
    private val prefs = Prefs(ctx)
    private var ml: MlTranslator? = null
    private var mlFailed = false

    /** V4: dauerhafter DeepL-Fehler (Schluessel ungueltig, Kontingent erschoepft) – dann nur noch Ersatzquellen. */
    @Volatile var deeplError: DeepLException? = null
    var deeplCount = 0
        private set

    fun deeplUsable(): Boolean = prefs.deeplEnabled && prefs.deeplKey.isNotBlank() && deeplError == null

    /** DeepL-Ergebnis aufbereiten: "pertinent / pertinente" -> "relevant / relevant" wird in Einzelvarianten zerlegt. */
    fun deeplParts(fr: String, r: String?): List<String> {
        val t = r?.trim()?.trim('.', ';')?.takeIf { it.isNotBlank() && Norm.frKey(it) != Norm.frKey(fr) } ?: return emptyList()
        val parts = if (fr.contains('/')) t.split(Regex("\\s*/\\s*")) else listOf(t)
        return parts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    /** Mehrere Ausdruecke auf einmal bei DeepL (je 50). Rueckgabe: Ausdruck -> Uebersetzung; bei Fehler leer. */
    fun deeplBatch(frs: List<String>): Map<String, String> {
        val out = HashMap<String, String>()
        if (!deeplUsable() || frs.isEmpty()) return out
        if (!online()) {
            DebugLog.w("DeepL übersprungen: keine Internetverbindung")
            deeplError = DeepLException(-1, "offline")
            return out
        }
        for (chunk in frs.distinct().chunked(DeepL.MAX_TEXTS)) {
            try {
                val r = DeepL.translate(prefs.deeplKey, chunk)
                chunk.forEachIndexed { i, fr -> r.getOrNull(i)?.let { out[fr] = it } }
                DebugLog.i("DeepL: ${chunk.size} Ausdrücke übersetzt (Schlüssel ${DeepL.mask(prefs.deeplKey)})")
            } catch (e: DeepLException) {
                DebugLog.w("DeepL fehlgeschlagen (${e.code}): ${e.message}")
                if (e.code == 401 || e.code == 403 || e.code == 456) deeplError = e
                break
            } catch (e: Exception) {
                DebugLog.w("DeepL nicht erreichbar: ${e.javaClass.simpleName} ${e.message}")
                deeplError = DeepLException(-1, "nicht erreichbar")
                break
            }
        }
        return out
    }

    fun online(): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun article(fr: String, gender: String?, de: String): String {
        if (gender == null || de.contains(' ')) return de
        if (!de.first().isUpperCase()) return de
        val k = Norm.frKey(fr)
        return when {
            k.startsWith("un ") || k.startsWith("une ") -> when (gender) { "f" -> "eine $de"; "m", "n" -> "ein $de"; else -> de }
            k.startsWith("le ") || k.startsWith("la ") || k.startsWith("l'") -> when (gender) { "f" -> "die $de"; "m" -> "der $de"; "n" -> "das $de"; else -> de }
            else -> de
        }
    }

    /**
     * [prefetched]: bereits per Sammelanfrage geholtes DeepL-Ergebnis; [prefetchTried]: DeepL wurde dafuer schon gefragt.
     * V4-Reihenfolge: kuratiert -> DeepL -> (nur wenn DeepL scheitert) Woerterbuch, MyMemory, ML Kit.
     */
    suspend fun translate(fr: String, offlineOnly: Boolean = false, prefetched: String? = null, prefetchTried: Boolean = false): List<Found> {
        val out = ArrayList<Found>()
        val seen = HashSet<String>()
        fun add(t: String, o: Int) {
            val c = t.trim().trim('.', ';', ',', '"', '«', '»', '“', '„')
            // Schablonen (kuratiert) duerfen lang sein, fremde Treffer nicht
            if (c.isEmpty() || (o != Origin.CURATED && c.length > 120)) return
            val key = Norm.tokens(c).joinToString(" ") { it.f }.removePrefix("der ").removePrefix("die ").removePrefix("das ")
            val k2 = Norm.tokens(c).filter { it.f !in Norm.ARTICLES }.joinToString(" ") { it.f }
            if (k2.isEmpty() || !seen.add(k2) || key.isEmpty()) return
            out += Found(c, o)
        }
        Curated.get(ctx, fr)?.let { list ->
            list.forEach { add(it, Origin.CURATED) }
            DebugLog.d("Übersetzung kuratiert: \"$fr\" -> ${list.size} Schablonen")
            return out
        }
        // V4: DeepL zuerst
        if (deeplUsable()) {
            val r: String? = when {
                prefetched != null -> prefetched
                prefetchTried -> null
                !online() -> { DebugLog.d("DeepL übersprungen: offline"); null }
                else -> try {
                    DeepL.translate(prefs.deeplKey, listOf(fr)).firstOrNull()
                } catch (e: DeepLException) {
                    DebugLog.w("DeepL fehlgeschlagen für \"$fr\" (${e.code}): ${e.message}")
                    if (e.code == 401 || e.code == 403 || e.code == 456) deeplError = e
                    null
                } catch (e: Exception) {
                    DebugLog.w("DeepL nicht erreichbar für \"$fr\": ${e.message}"); null
                }
            }
            val parts = deeplParts(fr, r)
            if (parts.isNotEmpty()) {
                parts.forEach { add(it, Origin.DEEPL) }
                deeplCount++
                DebugLog.d("Übersetzung DeepL: \"$fr\" -> ${parts.joinToString(" | ")}")
                if (!prefs.deeplAddDict) return out
                // auf Wunsch: Varianten aus dem eingebauten Woerterbuch ergaenzen (offline)
                DictDb.lookup(fr).forEach { add(article(fr, it.gender, it.de), Origin.DICT) }
                return out
            }
            DebugLog.d("DeepL ohne Ergebnis für \"$fr\" – Ersatzquellen")
        }
        val hits = DictDb.lookup(fr)
        hits.forEach { add(article(fr, it.gender, it.de), Origin.DICT) }
        DebugLog.d("Übersetzung Wörterbuch: \"$fr\" -> ${hits.joinToString(" | ") { it.de }}")
        val words = Norm.frKey(fr).replace(Regex("^(le |la |les |l'|un |une |des |du )"), "").split(' ').count { it.isNotBlank() }
        val needMore = !offlineOnly && (hits.isEmpty() || words >= 2)
        if (needMore && prefs.online && online()) {
            runCatching { myMemory(fr) }.onSuccess { r ->
                r.forEach { add(it, Origin.MYMEMORY) }
                DebugLog.d("Übersetzung MyMemory: \"$fr\" -> ${r.joinToString(" | ")}")
            }.onFailure { DebugLog.w("MyMemory fehlgeschlagen für \"$fr\": ${it.message}") }
        }
        if (needMore && prefs.mlkit && !mlFailed) {
            runCatching { mlkit(fr) }.onSuccess { r ->
                if (r != null) { add(r, Origin.MLKIT); DebugLog.d("Übersetzung ML Kit: \"$fr\" -> $r") }
            }.onFailure { DebugLog.w("ML Kit fehlgeschlagen: ${it.message}"); mlFailed = true }
        }
        return out
    }

    private fun myMemory(fr: String): List<String> {
        val q = URLEncoder.encode(fr.replace('’', '\''), "UTF-8")
        val email = prefs.myMemoryEmail.takeIf { it.contains('@') }?.let { "&de=" + URLEncoder.encode(it, "UTF-8") } ?: ""
        val url = URL("https://api.mymemory.translated.net/get?q=$q&langpair=fr%7Cde$email")
        val con = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000; readTimeout = 12000
            setRequestProperty("User-Agent", app.frvokabeln.BuildConfig.EXPORT_PREFIX + "/" + app.frvokabeln.BuildConfig.VERSION_CODE + " (Android)")
        }
        try {
            if (con.responseCode != 200) throw IllegalStateException("HTTP ${con.responseCode}")
            val j = JSONObject(con.inputStream.bufferedReader().use { it.readText() })
            val res = ArrayList<String>()
            val main = j.optJSONObject("responseData")?.optString("translatedText").orEmpty()
            val bad = { s: String -> s.isBlank() || s.contains("MYMEMORY WARNING", true) || s.contains("QUERY LENGTH", true) || Norm.frKey(s) == Norm.frKey(fr) }
            if (!bad(main)) res += main
            val matches = j.optJSONArray("matches")
            if (matches != null) for (i in 0 until matches.length()) {
                val m = matches.getJSONObject(i)
                val seg = m.optString("segment"); val tr = m.optString("translation")
                val match = m.optDouble("match", 0.0)
                val quality = m.optString("quality").toIntOrNull() ?: 0
                if (match >= 0.95 && (quality >= 70 || quality == 0) && Norm.frKey(seg) == Norm.frKey(fr) && !bad(tr)) res += tr
            }
            return res.distinct().take(5)
        } finally {
            con.disconnect()
        }
    }

    private suspend fun mlkit(fr: String): String? {
        val t = ml ?: Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.FRENCH).setTargetLanguage(TranslateLanguage.GERMAN).build()
        ).also { ml = it }
        withTimeout(120_000) { t.downloadModelIfNeeded(DownloadConditions.Builder().build()).await() }
        val r = withTimeout(20_000) { t.translate(fr.replace('’', '\'')).await() }
        return r?.takeIf { it.isNotBlank() && Norm.frKey(it) != Norm.frKey(fr) }
    }

    fun close() { runCatching { ml?.close() } }
}
