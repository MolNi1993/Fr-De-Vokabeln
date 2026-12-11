package app.frvokabeln.core

/** CISTEM-Stemmer (Weissweiler & Fraser 2017) fuer gefaltete deutsche Woerter (a-z, ae/oe/ue/ss). */
object Cistem {
    private val stripGe = Regex("^ge(.{4,})")
    private val replXX = Regex("(.)\\1")
    private val replXXBack = Regex("(.)\\*")
    private val stripEmr = Regex("e[mr]$")
    private val stripNd = Regex("nd$")
    private val stripT = Regex("t$")
    private val stripEsn = Regex("[esn]$")

    fun stem(folded: String): String {
        if (folded.isEmpty()) return folded
        var w = folded.replace("ue", "u").replace("oe", "o").replace("ae", "a")
        w = stripGe.replace(w, "$1")
        w = w.replace("sch", "$").replace("ei", "%").replace("ie", "&")
        w = replXX.replace(w, "$1*")
        while (w.length > 3) {
            if (w.length > 5) {
                val a = stripEmr.replace(w, ""); if (a != w) { w = a; continue }
                val b = stripNd.replace(w, ""); if (b != w) { w = b; continue }
            }
            val c = stripT.replace(w, ""); if (c != w) { w = c; continue }
            val d = stripEsn.replace(w, ""); if (d != w) { w = d; continue }
            break
        }
        w = replXXBack.replace(w, "$1$1")
        return w.replace("%", "ei").replace("&", "ie").replace("$", "sch")
    }
}

object Dist {
    /** Optimal-String-Alignment-Distanz (Damerau-Levenshtein mit Vertauschung benachbarter Zeichen). */
    fun damerau(a: String, b: String, max: Int = Int.MAX_VALUE): Int {
        val n = a.length; val m = b.length
        if (kotlin.math.abs(n - m) > max) return max + 1
        if (n == 0) return m
        if (m == 0) return n
        var prev2 = IntArray(m + 1)
        var prev = IntArray(m + 1) { it }
        var cur = IntArray(m + 1)
        for (i in 1..n) {
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = minOf(v, prev2[j - 2] + 1)
                cur[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > max) return max + 1
            val t = prev2; prev2 = prev; prev = cur; cur = t
        }
        return prev[m]
    }

    enum class Op { SAME, SUB, INS, DEL, SWAP }

    /** Ausrichtung von [user] auf [ref] (beide in Original-Schreibung, Vergleich ohne Gross/Klein). */
    data class Seg(val op: Op, val user: String, val ref: String)

    fun align(user: String, ref: String): List<Seg> {
        val a = user.lowercase(); val b = ref.lowercase()
        val n = a.length; val m = b.length
        val d = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) d[i][0] = i
        for (j in 0..m) d[0][j] = j
        for (i in 1..n) for (j in 1..m) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            var v = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = minOf(v, d[i - 2][j - 2] + 1)
            d[i][j] = v
        }
        val out = ArrayList<Seg>()
        var i = n; var j = m
        while (i > 0 || j > 0) {
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1] && d[i][j] == d[i - 2][j - 2] + 1 && a[i - 1] != b[j - 1]) {
                out += Seg(Op.SWAP, user.substring(i - 2, i), ref.substring(j - 2, j)); i -= 2; j -= 2
            } else if (i > 0 && j > 0 && d[i][j] == d[i - 1][j - 1] + (if (a[i - 1] == b[j - 1]) 0 else 1)) {
                out += Seg(if (a[i - 1] == b[j - 1]) Op.SAME else Op.SUB, user.substring(i - 1, i), ref.substring(j - 1, j)); i--; j--
            } else if (i > 0 && d[i][j] == d[i - 1][j] + 1) {
                out += Seg(Op.INS, user.substring(i - 1, i), ""); i--
            } else {
                out += Seg(Op.DEL, "", ref.substring(j - 1, j)); j--
            }
        }
        out.reverse()
        // benachbarte gleiche Operationen zusammenfassen
        val merged = ArrayList<Seg>()
        for (s in out) {
            val last = merged.lastOrNull()
            if (last != null && last.op == s.op && s.op != Op.SWAP) merged[merged.size - 1] = Seg(s.op, last.user + s.user, last.ref + s.ref)
            else merged += s
        }
        return merged
    }
}
