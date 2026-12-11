package app.frvokabeln.core

/**
 * Kleine Schablonensprache fuer Uebersetzungen:
 *   {a|b|c}  = eine der Alternativen
 *   (x)      = optional
 * Beispiel: "eine {Disziplinarstrafe|Disziplinarmaßnahme} in Form {einer Verwarnung|einer Abmahnung}"
 * Verschachtelung ist erlaubt.
 */
object Template {
    private sealed class Node {
        data class Text(val t: String) : Node()
        data class Alt(val options: List<List<Node>>) : Node()
        data class Opt(val seq: List<Node>) : Node()
    }

    private class Parser(val s: String) {
        var i = 0
        fun parseSeq(stop: Set<Char>): List<Node> {
            val out = ArrayList<Node>()
            val sb = StringBuilder()
            fun flush() { if (sb.isNotEmpty()) { out += Node.Text(sb.toString()); sb.clear() } }
            while (i < s.length) {
                val c = s[i]
                when {
                    c in stop -> break
                    c == '{' -> {
                        flush(); i++
                        val opts = ArrayList<List<Node>>()
                        while (true) {
                            opts += parseSeq(setOf('|', '}'))
                            if (i >= s.length) break
                            if (s[i] == '|') { i++; continue }
                            if (s[i] == '}') { i++; break }
                        }
                        out += Node.Alt(opts)
                    }
                    c == '(' -> {
                        flush(); i++
                        val seq = parseSeq(setOf(')'))
                        if (i < s.length && s[i] == ')') i++
                        out += Node.Opt(seq)
                    }
                    c == '}' || c == ')' || c == '|' -> { i++ } // verwaiste Klammer ignorieren
                    else -> { sb.append(c); i++ }
                }
            }
            flush()
            return out
        }
    }

    private fun parse(s: String): List<Node> = Parser(s).parseSeq(emptySet())

    private fun expandSeq(seq: List<Node>, cap: Int): List<String> {
        var acc = listOf("")
        for (n in seq) {
            val parts: List<String> = when (n) {
                is Node.Text -> listOf(n.t)
                is Node.Alt -> n.options.flatMap { expandSeq(it, cap) }
                is Node.Opt -> listOf("") + expandSeq(n.seq, cap)
            }
            val next = ArrayList<String>(minOf(cap, acc.size * parts.size))
            loop@ for (a in acc) for (p in parts) {
                next += a + p
                if (next.size >= cap) break@loop
            }
            acc = next
        }
        return acc
    }

    private val WS = Regex("\\s+")
    private val SPACE_BEFORE_PUNCT = Regex("\\s+([,.;:!?])")

    fun tidy(s: String): String = SPACE_BEFORE_PUNCT.replace(WS.replace(s, " "), "$1").trim().trim(',').trim()

    /** Alle Varianten (hoechstens [cap]). */
    fun expand(template: String, cap: Int = 3000): List<String> {
        if (template.none { it == '{' || it == '(' }) return listOf(tidy(template))
        return expandSeq(parse(template), cap).map { tidy(it) }.filter { it.isNotEmpty() }.distinct()
    }

    fun count(template: String): Long {
        fun cnt(seq: List<Node>): Long = seq.fold(1L) { acc, n ->
            acc * when (n) {
                is Node.Text -> 1L
                is Node.Alt -> n.options.sumOf { cnt(it) }
                is Node.Opt -> 1L + cnt(n.seq)
            }
        }
        return cnt(parse(template))
    }

    /** Lesbare Darstellung: {a|b} -> a/b, (x) -> (x). Schluesselwort-Klammern [ ] bleiben erhalten. */
    fun display(template: String): String {
        fun render(seq: List<Node>): String = seq.joinToString("") { n ->
            when (n) {
                is Node.Text -> n.t
                is Node.Alt -> n.options.joinToString("/") { render(it).trim() }
                is Node.Opt -> "(" + render(n.seq).trim() + ")"
            }
        }
        return tidy(render(parse(template)))
    }

    /** Erste (einfachste) Variante – fuer die Hauptuebersetzung. */
    fun first(template: String): String {
        fun render(seq: List<Node>): String = seq.joinToString("") { n ->
            when (n) {
                is Node.Text -> n.t
                is Node.Alt -> render(n.options.firstOrNull() ?: emptyList())
                is Node.Opt -> ""
            }
        }
        return tidy(render(parse(template)))
    }
}
