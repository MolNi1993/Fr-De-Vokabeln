package app.frvokabeln.data

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Eine Tabellenzeile: Spalte A = Franzoesisch; V3: Spalte B = beste deutsche Uebersetzung,
 * Spalten C ff. = weitere (eine Zelle darf mehrere enthalten, getrennt mit ";").
 * [de] ist geordnet: zuerst die beste (B), dann die weiteren.
 */
data class Row(val fr: String, val de: List<String>, val sheet: String) {
    val best: String? get() = de.firstOrNull()
}

data class Sheet(val name: String, val rows: List<List<String>>)

class UnsupportedFormat(msg: String) : Exception(msg)

/** Schlanker .xlsx-Leser (ohne Apache POI) und CSV-Leser. */
object SheetReader {
    fun read(name: String, bytes: ByteArray): List<Sheet> {
        val lower = name.lowercase()
        val isZip = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        return when {
            isZip -> readXlsx(bytes)
            lower.endsWith(".xls") -> throw UnsupportedFormat("Altes Excel-Format (.xls) wird nicht unterstützt – bitte als .xlsx speichern.")
            else -> listOf(readCsv(name, bytes))
        }
    }

    private fun parser(b: ByteArray): XmlPullParser {
        val f = XmlPullParserFactory.newInstance(); f.isNamespaceAware = true
        return f.newPullParser().apply { setInput(ByteArrayInputStream(b), "UTF-8") }
    }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val out = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (!e.isDirectory) out[e.name.trimStart('/')] = z.readBytes()
            }
        }
        return out
    }

    fun readXlsx(bytes: ByteArray): List<Sheet> {
        val files = unzip(bytes)
        val wb = files["xl/workbook.xml"] ?: throw UnsupportedFormat("Keine Excel-Arbeitsmappe (xl/workbook.xml fehlt).")
        // Freigegebene Zeichenketten
        val shared = ArrayList<String>()
        files["xl/sharedStrings.xml"]?.let { b ->
            val p = parser(b)
            var sb: StringBuilder? = null
            var inT = false; var inRph = false
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                when (p.eventType) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "si" -> sb = StringBuilder()
                        "t" -> inT = true
                        "rPh" -> inRph = true
                    }
                    XmlPullParser.TEXT -> if (inT && !inRph) sb?.append(p.text)
                    XmlPullParser.END_TAG -> when (p.name) {
                        "si" -> { shared += sb?.toString() ?: ""; sb = null }
                        "t" -> inT = false
                        "rPh" -> inRph = false
                    }
                }
            }
        }
        // Blattnamen und Ziele
        val rels = HashMap<String, String>()
        files["xl/_rels/workbook.xml.rels"]?.let { b ->
            val p = parser(b)
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG && p.name == "Relationship") {
                    val id = p.getAttributeValue(null, "Id"); var t = p.getAttributeValue(null, "Target") ?: continue
                    t = if (t.startsWith("/")) t.trimStart('/') else "xl/" + t.removePrefix("./")
                    rels[id] = t
                }
            }
        }
        val sheets = ArrayList<Pair<String, String>>()
        run {
            val p = parser(wb)
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG && p.name == "sheet") {
                    val nm = p.getAttributeValue(null, "name") ?: "Blatt"
                    var rid: String? = null
                    for (i in 0 until p.attributeCount) if (p.getAttributeName(i) == "id") rid = p.getAttributeValue(i)
                    val target = rels[rid] ?: "xl/worksheets/sheet${sheets.size + 1}.xml"
                    sheets += nm to target
                }
            }
        }
        if (sheets.isEmpty()) files.keys.filter { it.startsWith("xl/worksheets/") && it.endsWith(".xml") }.sorted()
            .forEachIndexed { i, k -> sheets += "Blatt ${i + 1}" to k }
        return sheets.mapNotNull { (nm, path) -> files[path]?.let { Sheet(nm, readSheet(it, shared)) } }
    }

    private fun colIndex(ref: String?): Int {
        if (ref == null) return -1
        var c = 0
        for (ch in ref) { if (ch in 'A'..'Z') c = c * 26 + (ch - 'A' + 1) else break }
        return c - 1
    }

    private fun readSheet(b: ByteArray, shared: List<String>): List<List<String>> {
        val p = parser(b)
        val rows = ArrayList<List<String>>()
        var cur: MutableMap<Int, String>? = null
        var col = 0; var type: String? = null
        var value: StringBuilder? = null
        var inV = false; var inT = false; var nextCol = 0
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "row" -> { cur = HashMap(); nextCol = 0 }
                    "c" -> {
                        val ci = colIndex(p.getAttributeValue(null, "r"))
                        col = if (ci >= 0) ci else nextCol
                        type = p.getAttributeValue(null, "t"); value = StringBuilder()
                    }
                    "v" -> inV = true
                    "t" -> inT = true
                }
                XmlPullParser.TEXT -> if (inV || inT) value?.append(p.text)
                XmlPullParser.END_TAG -> when (p.name) {
                    "v" -> inV = false
                    "t" -> inT = false
                    "c" -> {
                        val raw = value?.toString() ?: ""
                        val v = when (type) {
                            "s" -> raw.trim().toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
                            else -> raw
                        }
                        cur?.put(col, v)
                        nextCol = col + 1; value = null
                    }
                    "row" -> {
                        val m = cur ?: emptyMap()
                        val maxC = m.keys.maxOrNull() ?: -1
                        rows += (0..maxC).map { m[it] ?: "" }
                        cur = null
                    }
                }
            }
        }
        return rows
    }

    fun readCsv(name: String, bytes: ByteArray): Sheet {
        var text = try {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            String(bytes, Charset.forName("windows-1252"))
        }
        text = text.removePrefix("﻿")
        val lines = text.split(Regex("\r\n|\n|\r"))
        val first = lines.firstOrNull() ?: ""
        val sep = when {
            first.count { it == '\t' } > 0 -> '\t'
            first.count { it == ';' } > 0 -> ';'
            first.count { it == ',' } > 0 && !name.endsWith(".txt") -> ','
            else -> null
        }
        val rows = lines.map { l -> if (sep == null) listOf(l) else splitCsv(l, sep) }
        return Sheet(name, rows)
    }

    private fun splitCsv(l: String, sep: Char): List<String> {
        val out = ArrayList<String>(); val sb = StringBuilder(); var q = false
        var i = 0
        while (i < l.length) {
            val c = l[i]
            when {
                q && c == '"' && i + 1 < l.length && l[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> q = !q
                c == sep && !q -> { out += sb.toString(); sb.clear() }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }

    private val HEADER = setOf(
        "französisch", "franzoesisch", "français", "francais", "french", "fr", "vokabel", "vokabeln", "mot", "mots",
        "vocabulaire", "expression", "wort", "ausdruck", "terme", "source"
    )

    private val CELL_SPLIT = Regex("\\s*[;|\\n]\\s*|\\s+/\\s+")
    private val SKIP_SHEETS = setOf("Gelernt (Verlauf)", "Quellen")

    /** Zellen B ff. -> Uebersetzungen (B zuerst). */
    fun splitCells(cells: List<String>): List<String> {
        val out = ArrayList<String>()
        for (c in cells) {
            val t = c.replace('\u00A0', ' ').trim()
            if (t.isEmpty()) continue
            for (p in t.split(CELL_SPLIT)) {
                val x = p.trim().trim(';')
                if (x.isNotEmpty() && x !in out) out += x
            }
        }
        return out
    }

    /** Zeilen eines Blattes -> Vokabelzeilen (Spalte A + Spalten B ff.), Kopfzeile wird erkannt. */
    fun toRows(sheets: List<Sheet>): List<Row> {
        val out = ArrayList<Row>()
        for (s in sheets) {
            if (s.name in SKIP_SHEETS) continue
            // Lernstand-Export der App: nur A (Franzoesisch) und B (beste Uebersetzung) uebernehmen
            val onlyB = s.name == SheetWriter.EXPORT_MARK + " Aktiv"
            s.rows.forEachIndexed { i, r ->
                val a = r.getOrNull(0)?.replace('\u00A0', ' ')?.trim().orEmpty()
                if (a.isEmpty()) return@forEachIndexed
                if (i == 0 && a.lowercase().trim(':') in HEADER) return@forEachIndexed
                val cells = if (r.size > 1) (if (onlyB) r.subList(1, 2) else r.subList(1, r.size)) else emptyList()
                out += Row(a, splitCells(cells), s.name)
            }
        }
        return out
    }

    /** Ist die Datei eine Ausgabe dieser App (Name endet auf _DE bzw. Markierung im Blatt)? */
    fun isOwnExport(sheets: List<Sheet>): Boolean = sheets.any { it.name.startsWith(SheetWriter.EXPORT_MARK) }

    fun readAll(input: InputStream): ByteArray = input.use { it.readBytes() }
}

/** Minimaler .xlsx-Schreiber (Inline-Strings, fette Kopfzeile, Spaltenbreiten). */
object SheetWriter {
    val EXPORT_MARK: String = app.frvokabeln.BuildConfig.EXPORT_PREFIX

    private fun esc(s: String) = buildString {
        for (c in s) when (c) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;")
            else -> if (c.code < 0x20 && c != '\t' && c != '\n' && c != '\r') append(' ') else append(c)
        }
    }

    private fun colName(i: Int): String {
        var n = i + 1; val sb = StringBuilder()
        while (n > 0) { val r = (n - 1) % 26; sb.insert(0, ('A' + r)); n = (n - 1) / 26 }
        return sb.toString()
    }

    /** [sheets]: Name -> Zeilen (erste Zeile = Kopfzeile, fett). */
    fun write(sheets: List<Pair<String, List<List<String>>>>, widths: List<Int> = emptyList()): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun put(name: String, content: String) {
                z.putNextEntry(ZipEntry(name)); z.write(content.toByteArray(Charsets.UTF_8)); z.closeEntry()
            }
            put("[Content_Types].xml", buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
                append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/>""")
                append("""<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
                append("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")
                sheets.indices.forEach { append("""<Override PartName="/xl/worksheets/sheet${it + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""") }
                append("</Types>")
            })
            put("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            put("xl/workbook.xml", buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>""")
                sheets.forEachIndexed { i, s -> append("""<sheet name="${esc(s.first.take(31))}" sheetId="${i + 1}" r:id="rId${i + 1}"/>""") }
                append("</sheets></workbook>")
            })
            put("xl/_rels/workbook.xml.rels", buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
                sheets.indices.forEach { append("""<Relationship Id="rId${it + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${it + 1}.xml"/>""") }
                append("""<Relationship Id="rId${sheets.size + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
                append("</Relationships>")
            })
            put("xl/styles.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf/></cellStyleXfs><cellXfs count="3"><xf/><xf fontId="1" applyFont="1"/><xf applyAlignment="1"><alignment wrapText="1" vertical="top"/></xf></cellXfs></styleSheet>""")
            sheets.forEachIndexed { si, s ->
                put("xl/worksheets/sheet${si + 1}.xml", buildString {
                    append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
                    append("""<sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>""")
                    if (widths.isNotEmpty()) {
                        append("<cols>")
                        widths.forEachIndexed { i, w -> append("""<col min="${i + 1}" max="${i + 1}" width="$w" customWidth="1"/>""") }
                        append("</cols>")
                    }
                    append("<sheetData>")
                    s.second.forEachIndexed { ri, row ->
                        append("""<row r="${ri + 1}">""")
                        row.forEachIndexed { ci, v ->
                            val style = if (ri == 0) 1 else 2
                            val num = v.toLongOrNull()
                            if (num != null && ri > 0 && v.length < 12) append("""<c r="${colName(ci)}${ri + 1}" s="$style"><v>$num</v></c>""")
                            else append("""<c r="${colName(ci)}${ri + 1}" t="inlineStr" s="$style"><is><t xml:space="preserve">${esc(v)}</t></is></c>""")
                        }
                        append("</row>")
                    }
                    append("</sheetData></worksheet>")
                })
            }
        }
        return bos.toByteArray()
    }
}
