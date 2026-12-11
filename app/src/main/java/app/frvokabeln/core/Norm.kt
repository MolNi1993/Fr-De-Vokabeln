package app.frvokabeln.core

import java.text.Normalizer
import java.util.Locale

/**
 * Normalisierung deutscher Antworten und franzoesischer Schluessel.
 * Die Faltung (fold) MUSS identisch zu tools/build_dict.py sein, weil das eingebettete
 * Woerterbuch (Wortliste, Synonyme) mit denselben Schluesseln gebaut wird.
 */
object Norm {
    val ARTICLES = setOf("der", "die", "das", "den", "dem", "des", "ein", "eine", "einen", "einem", "einer", "eines")

    /** Platzhalter wie "etwas", "jemanden", "+ Adjektiv" – stehen fuer ein beliebiges Wort. */
    val PLACEHOLDERS = setOf(
        "etw", "etwas", "jmd", "jmdn", "jmdm", "jmds", "jds", "jdn", "jdm", "jd", "jemand",
        "jemanden", "jemandem", "jemandes", "adj", "adjektiv"
    )

    /** Fast bedeutungslose Woerter: fehlen oder zusaetzlich – kaum Abzug. */
    val SOFT = setOf("sich", "zu")

    /** Funktionswoerter: geringes Gewicht (fehlen eines solchen Wortes wird toleriert, mit Hinweis). */
    val FUNCTION = setOf(
        "in", "im", "ins", "am", "an", "ans", "auf", "aus", "bei", "beim", "mit", "nach", "von", "vom", "zum", "zur",
        "fuer", "ueber", "unter", "vor", "hinter", "neben", "zwischen", "durch", "gegen", "um", "und", "oder",
        "aber", "doch", "nur", "noch", "schon", "auch", "so", "als", "wie", "es", "er", "sie", "ihr", "ihm", "ihn",
        "ihnen", "wir", "uns", "man", "ist", "sind", "war", "waren", "sein", "seine", "seiner", "seinem", "seinen",
        "seines", "ihre", "ihrer", "ihrem", "ihren", "ihres", "wird", "werden", "wurde", "wurden", "hat", "haben",
        "hatte", "dass", "ob", "wenn", "dann", "da", "dabei", "dafuer", "damit", "davon", "dazu", "hier", "dort",
        "sehr", "ganz", "mal", "eben", "ja", "wohl", "denn", "halt", "dieser", "diese", "dieses", "diesem",
        "diesen", "welcher", "welche", "welches", "mich", "dich", "mir", "dir", "ich", "du"
    )

    /** Verneinungen sind nie "unwichtig". */
    val NEGATIONS = setOf("nicht", "kein", "keine", "keinen", "keinem", "keiner", "keines", "nie", "niemals", "nichts", "ohne", "weder", "noch nicht")

    private val PUNCT = Regex("[.,;:!?\"„“”«»‚‘’'`´()\\[\\]{}<>/\\\\…+*=_|–—·•]")
    private val HYPHEN_IN_WORD = Regex("(?<=\\w)-(?=\\w)")
    private val MARKS = Regex("\\p{Mn}+")
    private val WS = Regex("\\s+")

    fun fold(token: String): String {
        var t = token.lowercase(Locale.GERMAN)
            .replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss")
        t = MARKS.replace(Normalizer.normalize(t, Normalizer.Form.NFD), "")
        val sb = StringBuilder(t.length)
        for (c in t) if (c in 'a'..'z' || c in '0'..'9') sb.append(c)
        return sb.toString()
    }

    /** Oberflaechen-Token (Original-Schreibung, ohne Satzzeichen). */
    fun surfaceTokens(s: String): List<String> {
        var x = HYPHEN_IN_WORD.replace(s, "")
        x = PUNCT.replace(x, " ").replace("-", " ")
        return x.split(WS).filter { it.isNotBlank() && fold(it).isNotEmpty() }
    }

    fun tokens(s: String): List<Tok> = surfaceTokens(s).map { Tok(it, fold(it)) }

    /** Schluessel fuer Synonym-Tabelle (wie syn_key in build_dict.py). */
    fun synKey(s: String): String =
        tokens(s).map { it.f }.filter { it !in ARTICLES && it !in PLACEHOLDERS && it != "sich" }.joinToString(" ")

    fun synKeyOf(toks: List<Tok>): String =
        toks.map { it.f }.filter { it !in ARTICLES && it !in PLACEHOLDERS && it != "sich" }.joinToString(" ")

    // ------------------------------------------------------------- Franzoesisch
    private val APOS = Regex("[’‘`´ʼ]")

    fun frKey(s: String): String {
        var x = APOS.replace(s, "'").lowercase(Locale.FRENCH)
        x = WS.replace(x, " ").trim()
        return x.trim(' ', '.', ',', ';', ':', '!', '?', '"', '«', '»')
    }

    fun frFold(s: String): String = MARKS.replace(Normalizer.normalize(frKey(s), Normalizer.Form.NFD), "")

    private val FR_ARTICLE = Regex("^(le |la |les |l'|un |une |des |du |de la |de l'|d')")
    private val PAREN = Regex("\\([^)]*\\)")

    /** Kandidaten fuer die Woerterbuchsuche: "une réprimande" -> "réprimande", "aboutir (à)" -> "aboutir" ... */
    fun frLookupKeys(s: String): List<String> {
        val out = LinkedHashSet<String>()
        val base = frKey(s)
        val alts = base.split(Regex("\\s+/\\s+|\\s*/\\s*")).map { it.trim() }.filter { it.isNotEmpty() }
        for (a0 in listOf(base) + alts) {
            val a = a0.replace(Regex("\\s*\\+\\s*(adjectif|adj\\.?|nom|infinitif|inf\\.?|qqch|qqn)\\b.*$"), "").trim()
            for (b in listOf(a, PAREN.replace(a, " ").replace(WS, " ").trim())) {
                if (b.isEmpty()) continue
                out += b
                val noArt = FR_ARTICLE.replace(b, "").trim()
                out += noArt
                if (noArt.startsWith("se ")) out += noArt.removePrefix("se ")
                if (noArt.startsWith("s'")) out += noArt.removePrefix("s'")
            }
        }
        return out.filter { it.isNotBlank() }
    }
}

data class Tok(val s: String, val f: String)
