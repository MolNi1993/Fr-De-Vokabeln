package app.frvokabeln.core

/**
 * V3: Schluesselwoerter in einer Uebersetzung, markiert mit eckigen Klammern:
 *   "die Kritik, die man [einstecken] musste"
 * Enthaelt eine Antwort alle markierten Woerter einer Zeile, gilt sie als richtig – der Rest ist egal.
 */
object KeyWords {
    private val BRACKET = Regex("\\[([^\\]]*)]")
    private val WORD = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}'’\\-]*")

    fun has(s: String): Boolean = BRACKET.containsMatchIn(s)

    /** Text ohne Klammern. */
    fun strip(s: String): String = s.replace("[", "").replace("]", "")

    /** Markierte Woerter (Oberflaeche) einer Variante. */
    fun keys(s: String): List<String> = BRACKET.findAll(s).flatMap { Norm.surfaceTokens(it.groupValues[1]) }.toList()

    /** Ein Wort einer Zeile (fuer die Auswahl per Chips). */
    data class Word(val start: Int, val end: Int, val text: String, val marked: Boolean, val selectable: Boolean)

    /** Zerlegt eine Zeile: Text ohne Klammern + Woerter mit Markierung. */
    fun parse(line: String): Pair<String, List<Word>> {
        val sb = StringBuilder()
        val markedRanges = ArrayList<IntRange>()
        var i = 0
        var open = -1
        while (i < line.length) {
            val c = line[i]
            when (c) {
                '[' -> open = sb.length
                ']' -> { if (open >= 0) markedRanges += open until sb.length; open = -1 }
                else -> sb.append(c)
            }
            i++
        }
        val plain = sb.toString()
        val words = WORD.findAll(plain).map { m ->
            val f = Norm.fold(m.value)
            val marked = markedRanges.any { m.range.first in it }
            Word(m.range.first, m.range.last + 1, m.value, marked, f.isNotEmpty() && f !in Norm.ARTICLES && f !in Norm.PLACEHOLDERS)
        }.toList()
        return plain to words
    }

    /** Baut die Zeile mit Klammern um die gewaehlten Woerter neu auf. */
    fun build(plain: String, words: List<Word>, marked: Set<Int>): String {
        val sb = StringBuilder(plain)
        // von hinten einfuegen, damit die Positionen stimmen
        for (idx in words.indices.reversed()) {
            if (idx !in marked) continue
            val w = words[idx]
            sb.insert(w.end, ']'); sb.insert(w.start, '[')
        }
        return sb.toString()
    }

    /** Zeilen mit Schablonen-Syntax koennen nur im Textfeld markiert werden. */
    fun isTemplate(line: String) = line.any { it == '{' || it == '}' || it == '(' || it == ')' }
}
