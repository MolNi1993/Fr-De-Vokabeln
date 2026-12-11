package app.frvokabeln.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import app.frvokabeln.core.Lexicon
import app.frvokabeln.core.Norm
import app.frvokabeln.io.DebugLog
import java.io.File

data class DictHit(val de: String, val gender: String?, val score: Double)

/**
 * Eingebettetes Woerterbuch (assets/dict.db): Franzoesisch->Deutsch (Wiktionary, FreeDict),
 * deutsche Wortformen (Tippfehler-Erkennung) und Synonyme (OpenThesaurus).
 * Wird beim ersten Start einmalig aus der APK in den App-Speicher entpackt.
 */
object DictDb : Lexicon {
    private const val ASSET = "dict.db"
    private const val VERSION = 1
    @Volatile private var db: SQLiteDatabase? = null
    @Volatile var info: String = ""
        private set

    val ready: Boolean get() = db != null

    @Synchronized
    fun open(ctx: Context, progress: (Int) -> Unit = {}): Boolean {
        if (db != null) return true
        val f = File(ctx.noBackupFilesDir, "dict_v$VERSION.db")
        try {
            val expected = runCatching { ctx.assets.open("dict.size").bufferedReader().use { it.readText().trim().toLong() } }.getOrDefault(-1L)
            if (!f.exists() || f.length() < 1_000_000 || (expected > 0 && f.length() != expected)) {
                val t0 = System.currentTimeMillis()
                DebugLog.i("Wörterbuch wird entpackt …")
                ctx.noBackupFilesDir.listFiles { x -> x.name.startsWith("dict_v") }?.forEach { it.delete() }
                val tmp = File(f.path + ".tmp")
                val total = runCatching { ctx.assets.open("dict.size").bufferedReader().use { it.readText().trim().toLong() } }.getOrDefault(90L * 1024 * 1024)
                ctx.assets.open(ASSET).use { inp ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        var done = 0L; var lastPct = -1
                        while (true) {
                            val n = inp.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n
                            val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) { lastPct = pct; progress(pct) }
                        }
                    }
                }
                tmp.renameTo(f)
                DebugLog.i("Wörterbuch entpackt: ${f.length() / 1048576} MB in ${System.currentTimeMillis() - t0} ms")
            }
            val d = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY)
            val meta = HashMap<String, String>()
            d.rawQuery("SELECT k, v FROM meta", null).use { while (it.moveToNext()) meta[it.getString(0)] = it.getString(1) }
            info = "FR-Einträge ${meta["fr_count"]}, Übersetzungen ${meta["tr_count"]}, dt. Wortformen ${meta["de_words"]}, Synonymgruppen ${meta["synsets"]}"
            DebugLog.i("Wörterbuch geöffnet: $info")
            db = d
            return true
        } catch (e: Exception) {
            DebugLog.e("Wörterbuch konnte nicht geöffnet werden", e)
            runCatching { f.delete() }
            return false
        }
    }

    override fun isKnownWord(folded: String): Boolean {
        val d = db ?: return false
        d.rawQuery("SELECT 1 FROM dew WHERE w=?", arrayOf(folded)).use { return it.moveToFirst() }
    }

    override fun synsets(key: String): Set<Int> {
        val d = db ?: return emptySet()
        val out = HashSet<Int>()
        d.rawQuery("SELECT s FROM syn WHERE w=?", arrayOf(key)).use { while (it.moveToNext()) out += it.getInt(0) }
        return out
    }

    private fun hitsFor(d: SQLiteDatabase, key: String, col: String): List<DictHit> {
        val out = ArrayList<DictHit>()
        d.rawQuery(
            "SELECT tr.de, tr.g, tr.score FROM fr JOIN tr ON tr.fr_id=fr.id WHERE fr.$col=? ORDER BY tr.score DESC", arrayOf(key)
        ).use { while (it.moveToNext()) out += DictHit(it.getString(0), it.getString(1), it.getDouble(2)) }
        return out
    }

    /** Uebersetzungen fuer einen franzoesischen Ausdruck (mit Artikel-/Formen-/Akzent-Rueckfall). */
    fun lookup(fr: String, max: Int = 15): List<DictHit> {
        val d = db ?: return emptyList()
        val keys = Norm.frLookupKeys(fr)
        val res = LinkedHashMap<String, DictHit>()
        val isAlt = fr.contains("/")
        for (k in keys) {
            var h = hitsFor(d, k, "w")
            if (h.isEmpty()) {
                d.rawQuery("SELECT lemma FROM frform WHERE form=?", arrayOf(k)).use { c ->
                    if (c.moveToFirst()) h = hitsFor(d, c.getString(0), "w")
                }
            }
            if (h.isEmpty()) h = hitsFor(d, Norm.frFold(k), "wf")
            for (x in h) res.putIfAbsent(x.de.lowercase(), x)
            if (res.isNotEmpty() && !isAlt) break
        }
        return res.values.sortedByDescending { it.score }.take(max)
    }
}
