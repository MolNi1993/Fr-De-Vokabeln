package app.frvokabeln.data

import android.content.Context
import androidx.annotation.VisibleForTesting
import app.frvokabeln.core.Norm
import org.json.JSONObject

/**
 * Optionale, von Hand geschriebene Uebersetzungen (assets/curated.json). Die App wird ohne diese Datei
 * ausgeliefert; wer sie anlegt, bekommt die Eintraege als erste Uebersetzungsquelle.
 * Format: {"items": [{"fr": "...", "de": ["...", "..."]}]}, Schablonen {a|b} und (x) erlaubt.
 */
object Curated {
    @Volatile private var map: Map<String, List<String>>? = null

    fun get(ctx: Context, fr: String): List<String>? = load(ctx)[Norm.frKey(fr)]

    fun size(ctx: Context) = load(ctx).size

    /** Fuer Tests: Eintraege direkt setzen (null = wieder aus assets laden). */
    @VisibleForTesting
    @Synchronized
    fun setForTests(items: Map<String, List<String>>?) {
        map = items?.mapKeys { Norm.frKey(it.key) }
    }

    fun parse(json: String): Map<String, List<String>> {
        val arr = JSONObject(json).getJSONArray("items")
        val m = LinkedHashMap<String, List<String>>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val de = o.getJSONArray("de")
            m[o.getString("fr")] = (0 until de.length()).map { de.getString(it) }
        }
        return m
    }

    @Synchronized
    private fun load(ctx: Context): Map<String, List<String>> {
        map?.let { return it }
        val json = runCatching { ctx.assets.open("curated.json").bufferedReader().use { it.readText() } }.getOrNull()
        val m = json?.let { runCatching { parse(it) }.getOrNull() }?.mapKeys { Norm.frKey(it.key) } ?: emptyMap()
        map = m
        return m
    }
}
