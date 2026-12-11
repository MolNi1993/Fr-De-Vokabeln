package app.frvokabeln.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import app.frvokabeln.core.Norm
import app.frvokabeln.io.DebugLog
import app.frvokabeln.io.Prefs
import kotlin.random.Random

/** Eine einzulesende Datei. [bytes] gesetzt bei mitgelieferten Listen. */
data class InFile(val name: String, val uri: Uri?, val tree: String?, val bytes: ByteArray? = null)

data class ImportSummary(
    val files: Int, val failed: List<String>, val skipped: List<String>, val rows: Int, val added: Int, val dup: Int,
    val translated: Int, val noTranslation: Int, val outputs: List<String>, val fallbackOutput: Boolean,
    val deletedSkipped: Int = 0,
    /** V4: Zusammenfassung DeepL (Anzahl bzw. Fehlergrund), null = DeepL nicht benutzt. */
    val deepl: String? = null,
)

class Importer(private val ctx: Context) {
    private val db = VocabDb.get(ctx)
    private val prefs = Prefs(ctx)

    /** V4: Ergebnis der DeepL-Nutzung beim letzten translatePending ("ok:<n>" bzw. "err:<Grund>"), sonst null. */
    var deeplNote: String? = null
        private set

    fun nameOf(u: Uri): String = runCatching {
        ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: (u.lastPathSegment?.substringAfterLast('/') ?: "Datei")

    private val EXT = setOf("xlsx", "xlsm", "csv", "tsv", "txt", "xls")

    /** Alle passenden Dateien eines Ordners (optional mit Unterordnern). Eigene _DE-Ausgaben werden uebersprungen. */
    fun listTree(tree: Uri, recursive: Boolean): List<InFile> {
        val root = DocumentFile.fromTreeUri(ctx, tree) ?: return emptyList()
        val out = ArrayList<InFile>()
        fun walk(d: DocumentFile, depth: Int) {
            for (f in d.listFiles().sortedBy { it.name?.lowercase() }) {
                if (f.isDirectory) { if (recursive && depth < 6) walk(f, depth + 1); continue }
                val n = f.name ?: continue
                if (n.startsWith(".") || n.startsWith("~$")) continue
                if (n.substringAfterLast('.', "").lowercase() !in EXT) continue
                if (n.substringBeforeLast('.').endsWith("_DE") || n.startsWith(app.frvokabeln.BuildConfig.EXPORT_PREFIX + "_Lernstand")) {
                    DebugLog.i("Ordner-Import: eigene Ausgabe übersprungen: $n"); continue
                }
                out += InFile(n, f.uri, tree.toString())
            }
        }
        walk(root, 0)
        DebugLog.i("Ordner-Import: ${out.size} Dateien in ${tree}")
        return out
    }

    /** Liest Dateien ein (ergaenzend, nie ersetzend), sucht Uebersetzungen und schreibt optional ergaenzte Listen. */
    suspend fun run(files: List<InFile>, progress: (String, Int) -> Unit): ImportSummary {
        val failed = ArrayList<String>(); val skipped = ArrayList<String>()
        var rows = 0; var added = 0; var dup = 0; var delSkipped = 0
        val touchedSources = ArrayList<Pair<Long, InFile>>()
        files.forEachIndexed { fi, f ->
            progress("${f.name} (${fi + 1}/${files.size})", (fi * 30) / maxOf(1, files.size))
            try {
                val bytes = f.bytes ?: ctx.contentResolver.openInputStream(f.uri!!)!!.use { it.readBytes() }
                val sheets = SheetReader.read(f.name, bytes)
                val list = SheetReader.toRows(sheets)
                if (list.isEmpty()) { skipped += "${f.name}: keine Einträge in Spalte A"; DebugLog.w("Import: ${f.name} ohne Einträge"); return@forEachIndexed }
                val sid = db.insertSource(f.name.substringBeforeLast('.'), f.uri?.toString())
                var a = 0; var d = 0
                val seen = HashSet<String>()
                val seq = prefs.seq
                val spread = maxOf(10, list.size)
                for (r in list) {
                    val key = Norm.frKey(r.fr)
                    if (key.isEmpty() || !seen.add(key)) continue
                    if (db.isDeleted(key)) { delSkipped++; continue }
                    val ex = db.byKey(key)
                    val id = if (ex != null) { d++; ex.id } else {
                        val id = db.insertVocab(r.fr, key, f.name.substringBeforeLast('.'), seq + Random.nextLong(spread.toLong()))
                        a++; id
                    }
                    db.link(id, sid)
                    if (r.de.isNotEmpty()) {
                        // V3: Spalte B = beste Uebersetzung (Rang -1000, steht immer zuerst), C ff. = weitere
                        var changed = false
                        r.de.forEachIndexed { pi, p -> if (db.addTranslation(id, p, Origin.EXCEL, if (pi == 0) -1000 else -900 + pi)) changed = true }
                        if (ex != null) db.setBest(id, r.de.first())
                        if (changed && ex != null && ex.transStatus != TransStatus.PENDING) db.refreshTransStatus(id)
                    }
                }
                db.updateSource(sid, list.size, a, d)
                rows += list.size; added += a; dup += d
                touchedSources += sid to f
                DebugLog.i("Import ${f.name}: ${list.size} Zeilen, $a neu, $d bereits vorhanden")
            } catch (e: UnsupportedFormat) {
                failed += "${f.name}: ${e.message}"; DebugLog.w("Import ${f.name}: ${e.message}")
            } catch (e: Exception) {
                failed += "${f.name}: ${e.javaClass.simpleName} ${e.message ?: ""}"; DebugLog.e("Import ${f.name} fehlgeschlagen", e)
            }
        }
        // Uebersetzungen suchen
        val (tr, none) = translatePending { done, total, fr ->
            progress("Übersetzungen $done/$total: $fr", 30 + (done * 60) / maxOf(1, total))
        }
        // Ergaenzte Listen ausgeben
        val outputs = ArrayList<String>()
        var fallback = false
        if (prefs.autoExport) {
            val om = OutputManager(ctx)
            val ex = Exporter(ctx)
            touchedSources.forEachIndexed { i, (sid, f) ->
                progress("Ausgabe ${i + 1}/${touchedSources.size}", 90 + (i * 10) / maxOf(1, touchedSources.size))
                runCatching {
                    val name = f.name.substringBeforeLast('.') + "_DE.xlsx"
                    val r = om.write(name, Exporter.XLSX, ex.sourceSheet(sid), OutputManager.InputRef(f.tree, if (f.tree == null) f.uri?.toString() else null))
                    outputs += r.where; if (r.fallback && f.uri != null) fallback = true
                }.onFailure { DebugLog.e("Ausgabe für ${f.name} fehlgeschlagen", it) }
            }
        }
        progress("Fertig", 100)
        if (delSkipped > 0) DebugLog.i("Import: $delSkipped früher gelöschte Vokabeln nicht wieder aufgenommen")
        return ImportSummary(files.size, failed, skipped, rows, added, dup, tr, none, outputs, fallback, delSkipped, deeplNote)
    }

    /** Uebersetzungen fuer alle noch offenen Vokabeln suchen. Rueckgabe: (gefunden, ohne Ergebnis). */
    suspend fun translatePending(onlyIds: Collection<Long>? = null, progress: (Int, Int, String) -> Unit): Pair<Int, Int> {
        val list = if (onlyIds != null) onlyIds.mapNotNull { db.vocab(it) } else db.pending()
        if (list.isEmpty()) return 0 to 0
        val t = Translator(ctx)
        var ok = 0; var none = 0
        var asked = false
        deeplNote = null
        try {
            // V4: DeepL zuerst – Sammelanfragen (je 50) fuer alle nicht kuratierten Ausdruecke
            val ask = list.filter { Curated.get(ctx, it.fr) == null }.map { it.fr }
            val pre: Map<String, String> = if (ask.isNotEmpty() && t.deeplUsable()) {
                progress(0, list.size, "DeepL …")
                t.deeplBatch(ask)
            } else emptyMap()
            val tried = ask.isNotEmpty() && prefs.deeplEnabled && prefs.deeplKey.isNotBlank()
            asked = tried
            list.forEachIndexed { i, v ->
                progress(i + 1, list.size, v.fr)
                val hasExcel = db.translations(v.id).any { it.origin == Origin.EXCEL }
                val found = runCatching { t.translate(v.fr, offlineOnly = hasExcel, prefetched = pre[v.fr], prefetchTried = tried) }
                    .getOrElse { DebugLog.e("Übersetzung fehlgeschlagen: ${v.fr}", it); emptyList() }
                var rank = db.maxRank(v.id) + 1
                found.forEach { if (db.addTranslation(v.id, it.text, it.origin, rank)) rank++ }
                db.refreshTransStatus(v.id)
                if (db.translations(v.id).isNotEmpty()) ok++ else { none++; DebugLog.w("Keine Übersetzung gefunden: ${v.fr}") }
            }
        } finally {
            t.close()
        }
        if (asked) {
            deeplNote = t.deeplError?.let { "err:" + it.message } ?: "ok:${t.deeplCount}"
        }
        return ok to none
    }
}
