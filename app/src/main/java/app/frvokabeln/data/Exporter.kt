package app.frvokabeln.data

import android.content.Context
import app.frvokabeln.core.KeyWords
import app.frvokabeln.core.Template
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Erstellt die Ausgabedateien (.xlsx). */
class Exporter(private val ctx: Context) {
    companion object {
        const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        private val dateFmt = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY)
        fun originName(o: Int) = when (o) {
            Origin.CURATED -> "kuratiert"; Origin.EXCEL -> "Excel"; Origin.DICT -> "Wörterbuch"
            Origin.MYMEMORY -> "MyMemory"; Origin.MLKIT -> "ML Kit"; Origin.USER -> "eigene"; Origin.DEEPL -> "DeepL"; else -> "?"
        }
    }

    private val db = VocabDb.get(ctx)

    private fun mainAndOthers(id: Long): Triple<String, String, String> {
        val t = db.translations(id)
        val main = t.firstOrNull()?.let { KeyWords.strip(Template.first(it.text)) } ?: ""
        val others = t.joinToString("; ") { it.display }
        val orig = t.map { originName(it.origin) }.distinct().joinToString(", ")
        return Triple(main, others, orig)
    }

    /**
     * Ergaenzte Vokabelliste einer Quelldatei im Einlese-Format von V3:
     * A Franzoesisch, B beste deutsche Uebersetzung, C ff. weitere Uebersetzungen (je Spalte eine).
     */
    fun sourceSheet(sourceId: Long): ByteArray {
        val rows = ArrayList<List<String>>()
        var maxCols = 3
        val body = ArrayList<List<String>>()
        for (v in db.bySource(sourceId)) {
            val t = db.translations(v.id)
            val best = t.firstOrNull()?.let { KeyWords.strip(Template.first(it.text)) } ?: ""
            val others = t.drop(1).map { it.display }
            val r = listOf(v.fr, best) + others
            if (r.size > maxCols) maxCols = r.size
            body += r
        }
        rows += listOf("Französisch", "Deutsch (beste Übersetzung)") + (2 until maxCols).map { "weitere Übersetzung ${it - 1}" }
        rows += body
        return SheetWriter.write(listOf(SheetWriter.EXPORT_MARK + " FR-DE" to rows), listOf(44, 36) + List(maxCols - 2) { 30 })
    }

    /** Gesamter Lernstand: Aktiv, Gelernt (Verlauf), Quellen. */
    fun progressWorkbook(required: Int): ByteArray {
        fun vrow(v: Vocab): List<String> {
            val (m, o, _) = mainAndOthers(v.id)
            val st = when {
                v.learned -> "gelernt"
                v.transStatus == TransStatus.NONE -> "ohne Übersetzung"
                v.transStatus == TransStatus.PENDING -> "Übersetzung offen"
                else -> "${v.correct}/$required"
            }
            return listOf(v.fr, m, o, v.correct.toString(), v.wrong.toString(), st, v.learnedAt?.let { dateFmt.format(Date(it)) } ?: "", v.source ?: "")
        }
        val head = listOf("Französisch", "Deutsch", "Mögliche Übersetzungen", "Richtig", "Falsch", "Status", "Gelernt am", "Quelle")
        val active = listOf(head) + db.active().map { vrow(it) }
        val learned = listOf(head) + db.learned().map { vrow(it) }
        val sources = listOf(listOf("Datei", "Eingelesen am", "Zeilen", "Neu", "Bereits vorhanden")) +
            db.sources().map { listOf(it.name, dateFmt.format(Date(it.importedAt)), it.rows.toString(), it.added.toString(), it.dup.toString()) }
        return SheetWriter.write(
            listOf("${SheetWriter.EXPORT_MARK} Aktiv" to active, "Gelernt (Verlauf)" to learned, "Quellen" to sources),
            listOf(46, 30, 70, 9, 9, 16, 17, 28)
        )
    }

    fun progressFileName(): String = app.frvokabeln.BuildConfig.EXPORT_PREFIX + "_Lernstand_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.ROOT).format(Date()) + ".xlsx"
}
