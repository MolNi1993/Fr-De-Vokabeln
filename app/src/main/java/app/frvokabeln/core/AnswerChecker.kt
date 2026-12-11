package app.frvokabeln.core

/** Zugriff auf die eingebettete deutsche Wortliste und die Synonyme (OpenThesaurus). */
interface Lexicon {
    /** Ist das gefaltete Wort eine bekannte deutsche Wortform? */
    fun isKnownWord(folded: String): Boolean
    /** Synonymgruppen fuer einen Synonym-Schluessel (siehe Norm.synKey). */
    fun synsets(key: String): Set<Int>
}

object EmptyLexicon : Lexicon {
    override fun isKnownWord(folded: String) = false
    override fun synsets(key: String) = emptySet<Int>()
}

enum class Tolerance { STRICT, NORMAL, LENIENT }

enum class Verdict { CORRECT, CORRECT_WITH_NOTES, WRONG }

enum class NoteType { SPELLING, UMLAUT, CASE, JOIN, MISSING_WORD, SYNONYM }

data class Note(val type: NoteType, val user: String, val ref: String, val segs: List<Dist.Seg> = emptyList())

data class CheckResult(
    val verdict: Verdict,
    /** Variante, mit der die Antwort verglichen wurde (bzw. die naechstliegende bei "falsch"). */
    val matched: String?,
    val notes: List<Note>,
    val cost: Double,
    val millis: Long = 0,
    val variantsChecked: Int = 0,
    /** V3: akzeptiert, weil alle Schluesselwoerter vorkommen. */
    val byKeys: Boolean = false,
)

/** Vorbereitete Varianten einer Vokabel (Schablonen expandiert, tokenisiert). */
class CompiledItem(val templates: List<String>, maxVariants: Int = 6000) {
    class Variant(val text: String, val toks: List<Tok>, val weights: DoubleArray, val wildcards: Int, val synKey: String) {
        val totalW = weights.sum()
        val contentCount = weights.count { it >= 1.0 }
    }

    /** V3: Variante mit Schluesselwoertern ([Wort]); alle markierten Woerter muessen in der Antwort vorkommen. */
    class KeyVariant(val text: String, val keys: List<Tok>, val folded: Set<String>)

    val variants: List<Variant>
    val keyVariants: List<KeyVariant>
    val hasKeys: Boolean get() = keyVariants.isNotEmpty()

    init {
        val seen = HashSet<String>()
        val list = ArrayList<Variant>()
        val kl = ArrayList<KeyVariant>()
        val kseen = HashSet<String>()
        for (t in templates) {
            if (!KeyWords.has(t)) continue
            for (v in Template.expand(t, cap = 2000)) {
                val keys = KeyWords.keys(v).map { Tok(it, Norm.fold(it)) }.filter { it.f.isNotEmpty() && it.f !in Norm.ARTICLES && it.f !in Norm.PLACEHOLDERS }
                if (keys.isEmpty()) continue
                if (!kseen.add(keys.joinToString(" ") { it.f })) continue
                kl += KeyVariant(KeyWords.strip(v), keys, Norm.tokens(v).map { it.f }.toSet())
            }
        }
        keyVariants = kl
        outer@ for (t in templates) {
            for (v0 in Template.expand(t, cap = 4000)) {
                val v = KeyWords.strip(v0)
                val all = Norm.tokens(v)
                val toks = ArrayList<Tok>()
                var wild = 0
                for (tk in all) {
                    when {
                        tk.f in Norm.ARTICLES -> {}
                        tk.f in Norm.PLACEHOLDERS -> wild++
                        else -> toks += tk
                    }
                }
                if (toks.isEmpty()) continue
                val key = toks.joinToString(" ") { it.f } + "#" + wild
                if (!seen.add(key)) continue
                list += Variant(v, toks, DoubleArray(toks.size) { AnswerChecker.weightOf(toks[it].f) }, wild, Norm.synKeyOf(all))
                if (list.size >= maxVariants) break@outer
            }
        }
        variants = list
    }
}

class AnswerChecker(
    private val lexicon: Lexicon = EmptyLexicon,
    var tolerance: Tolerance = Tolerance.NORMAL,
    var synonyms: Boolean = true,
) {
    companion object {
        fun weightOf(f: String): Double = when (f) {
            in Norm.NEGATIONS -> 1.0
            in Norm.SOFT -> 0.15
            in Norm.FUNCTION -> 0.35
            else -> 1.0
        }

        private val SEPARATORS = Regex("\\s*[,;/]\\s*|\\s+(oder|bzw\\.?)\\s+")
    }

    private enum class Kind { EXACT, FORM, SPELL, JOIN, SYN }

    private class M(val ai: IntArray, val vj: IntArray, val cost: Double, val kind: Kind)

    private val knownCache = HashMap<String, Boolean>()
    private val synCache = HashMap<String, Set<Int>>()

    private fun known(f: String) = knownCache.getOrPut(f) { lexicon.isKnownWord(f) }
    private val hasWordList: Boolean by lazy { lexicon.isKnownWord("haus") && lexicon.isKnownWord("gehen") }
    private fun syns(k: String) = synCache.getOrPut(k) { if (k.isBlank()) emptySet() else lexicon.synsets(k) }

    fun allowedEdits(len: Int): Int {
        val base = when {
            len <= 3 -> 0
            len <= 6 -> 1
            len <= 11 -> 2
            len <= 17 -> 3
            else -> 4
        }
        return when (tolerance) {
            Tolerance.STRICT -> maxOf(0, base - 1)
            Tolerance.NORMAL -> base
            Tolerance.LENIENT -> if (len >= 5) base + 1 else base
        }
    }

    private fun zuInfix(x: String, y: String): Boolean {
        if (x.length != y.length + 2) return false
        var i = x.indexOf("zu")
        while (i >= 1) {
            if (x.removeRange(i, i + 2) == y) return true
            i = x.indexOf("zu", i + 1)
        }
        return false
    }

    private fun negPrefix(x: String, y: String): Boolean {
        for (p in arrayOf("un", "nicht", "miss", "in")) {
            if (x == p + y || y == p + x) return true
        }
        return false
    }

    /** Umlaut ohne e getippt (Ruge statt Ruege) – Rechtschreibfehler, auch wenn es ein echtes Wort ergibt. */
    private fun umlautDrop(a: String, v: String): Boolean {
        if (a.length + 1 != v.length) return false
        for (i in 1 until v.length) {
            if (v[i] == 'e' && v[i - 1] in "aou" && v.removeRange(i, i + 1) == a) return true
        }
        return false
    }

    private val tokCache = HashMap<String, Pair<Double, Kind>?>()

    private fun tokenMatch(a: String, v: String, vWeight: Double): Pair<Double, Kind>? {
        val key = "$a|$v"
        if (tokCache.containsKey(key)) return tokCache[key]
        val r = tokenMatch0(a, v, vWeight)
        tokCache[key] = r
        return r
    }

    private fun tokenMatch0(a: String, v: String, vWeight: Double): Pair<Double, Kind>? {
        if (a == v) return 0.0 to Kind.EXACT
        if (negPrefix(a, v)) return null
        if (zuInfix(a, v) || zuInfix(v, a)) return 0.1 to Kind.FORM
        if (umlautDrop(a, v)) return 0.35 to Kind.SPELL
        if (a.length >= 4 && v.length >= 4) {
            val sa = Cistem.stem(a); val sv = Cistem.stem(v)
            if (sa.length >= 3 && sa == sv) {
                // Gleicher Wortstamm: andere Form eines echten Wortes ist ok, ein Nicht-Wort ist ein Tippfehler.
                return if (hasWordList && !known(a)) (0.3 to Kind.SPELL) else (0.1 to Kind.FORM)
            }
        }
        val allowed = allowedEdits(v.length)
        if (allowed > 0 && a.isNotEmpty() && a[0].isLetter()) {
            val d = Dist.damerau(a, v, allowed)
            if (d <= allowed) {
                // Ein anderes echtes deutsches Wort ist kein Tippfehler (Mund statt Hund).
                if (!known(a)) return (0.3 + 0.25 * d) to Kind.SPELL
            }
        }
        if (synonyms && vWeight >= 1.0 && a.length >= 3 && v.length >= 3) {
            val s1 = syns(a)
            if (s1.isNotEmpty()) {
                val s2 = syns(v)
                if (s2.isNotEmpty() && s1.any { it in s2 }) return 0.6 to Kind.SYN
            }
        }
        return null
    }

    private class Eval(val variant: CompiledItem.Variant, val ok: Boolean, val cost: Double, val matches: List<M>, val missing: List<Int>)

    private fun evaluate(ans: List<Tok>, aw: DoubleArray, v: CompiledItem.Variant): Eval {
        val vt = v.toks
        val cands = ArrayList<M>()
        for (i in ans.indices) for (j in vt.indices) {
            val r = tokenMatch(ans[i].f, vt[j].f, v.weights[j]) ?: continue
            cands += M(intArrayOf(i), intArrayOf(j), r.first, r.second)
        }
        cands.sortWith(compareBy<M> { it.cost }.thenBy { kotlin.math.abs(it.ai[0] - it.vj[0]) })
        val usedA = BooleanArray(ans.size)
        val usedV = BooleanArray(vt.size)
        val chosen = ArrayList<M>()
        for (m in cands) {
            if (usedA[m.ai[0]] || usedV[m.vj[0]]) continue
            usedA[m.ai[0]] = true; usedV[m.vj[0]] = true; chosen += m
        }
        // Getrennt-/Zusammenschreibung: zwei benachbarte Woerter <-> ein Wort
        for (j in vt.indices) {
            if (usedV[j]) continue
            for (i in 0 until ans.size - 1) {
                if (usedA[i] || usedA[i + 1]) continue
                val r = tokenMatch(ans[i].f + ans[i + 1].f, vt[j].f, v.weights[j]) ?: continue
                if (r.second == Kind.SYN) continue
                usedA[i] = true; usedA[i + 1] = true; usedV[j] = true
                chosen += M(intArrayOf(i, i + 1), intArrayOf(j), r.first + 0.2, Kind.JOIN); break
            }
        }
        for (i in ans.indices) {
            if (usedA[i]) continue
            for (j in 0 until vt.size - 1) {
                if (usedV[j] || usedV[j + 1]) continue
                val r = tokenMatch(ans[i].f, vt[j].f + vt[j + 1].f, 1.0) ?: continue
                if (r.second == Kind.SYN) continue
                usedA[i] = true; usedV[j] = true; usedV[j + 1] = true
                chosen += M(intArrayOf(i), intArrayOf(j, j + 1), r.first + 0.2, Kind.JOIN); break
            }
        }
        val missing = vt.indices.filter { !usedV[it] }
        val missingW = missing.sumOf { v.weights[it] }
        val extras = ans.indices.filter { !usedA[it] }.map { aw[it] }.sortedDescending().toMutableList()
        repeat(minOf(v.wildcards, extras.size)) { extras.removeAt(0) }
        val extraW = extras.sum()
        val matchedContent = chosen.any { m -> m.vj.any { v.weights[it] >= 1.0 } }
        val needContent = v.contentCount > 0
        val missAllowed = 0.4 + if (v.totalW >= 5.0) 0.35 else 0.0
        val extraAllowed = if (v.contentCount <= 1) 0.4 else 1.0
        val matchCost = chosen.sumOf { it.cost }
        val cost = matchCost + 2.0 * missingW + 1.0 * extraW
        val noContentMissing = missing.none { v.weights[it] >= 1.0 }
        val ok = (!needContent || matchedContent) && noContentMissing && missingW <= missAllowed + 1e-9 &&
            extraW <= extraAllowed + 1e-9 && chosen.isNotEmpty()
        return Eval(v, ok, cost, chosen, missing)
    }

    fun check(answer: String, item: CompiledItem): CheckResult {
        val t0 = System.currentTimeMillis()
        tokCache.clear()
        if (knownCache.size > 50_000) knownCache.clear()
        if (synCache.size > 50_000) synCache.clear()
        val whole = checkPart(answer, item)
        if (whole.verdict != Verdict.WRONG) return whole.copy(millis = System.currentTimeMillis() - t0)
        // Mehrere Antworten ("abschließen, beenden"): jede muss passen
        val parts = answer.split(SEPARATORS).map { it.trim() }.filter { Norm.tokens(it).isNotEmpty() }
        if (parts.size >= 2) {
            val rs = parts.map { checkPart(it, item) }
            if (rs.all { it.verdict != Verdict.WRONG }) {
                val notes = rs.flatMap { it.notes }
                return CheckResult(
                    if (notes.isEmpty()) Verdict.CORRECT else Verdict.CORRECT_WITH_NOTES,
                    rs.joinToString(" · ") { it.matched ?: "" }, notes, rs.sumOf { it.cost },
                    System.currentTimeMillis() - t0, whole.variantsChecked
                )
            }
        }
        // V3: Schluesselwoerter allein entscheiden
        if (item.hasKeys) checkKeys(answer, item)?.let { return it.copy(millis = System.currentTimeMillis() - t0, variantsChecked = whole.variantsChecked) }
        return whole.copy(millis = System.currentTimeMillis() - t0)
    }

    /** Alle markierten Woerter einer Zeile kommen (auch mit Tippfehler/anderer Form) in der Antwort vor? */
    private fun checkKeys(answer: String, item: CompiledItem): CheckResult? {
        val ans = Norm.tokens(answer).filter { it.f !in Norm.ARTICLES && it.f !in Norm.PLACEHOLDERS }
        if (ans.isEmpty()) return null
        var best: Pair<CompiledItem.KeyVariant, List<Triple<Int, Int, Pair<Double, Kind>>>>? = null
        var bestCost = Double.MAX_VALUE
        for (kv in item.keyVariants) {
            // Verneinung in der Antwort, die in der Loesung nicht vorkommt -> nicht akzeptieren
            if (ans.any { it.f in Norm.NEGATIONS && it.f !in kv.folded }) continue
            val used = BooleanArray(ans.size)
            val found = ArrayList<Triple<Int, Int, Pair<Double, Kind>>>()
            var ok = true
            for ((ki, k) in kv.keys.withIndex()) {
                var bi = -1; var br: Pair<Double, Kind>? = null
                for (i in ans.indices) {
                    if (used[i]) continue
                    val r = tokenMatch(ans[i].f, k.f, 1.0) ?: continue
                    if (br == null || r.first < br.first) { bi = i; br = r }
                }
                if (br == null) { ok = false; break }
                used[bi] = true; found += Triple(bi, ki, br)
            }
            if (!ok) continue
            val cost = found.sumOf { it.third.first }
            if (cost < bestCost) { bestCost = cost; best = kv to found }
        }
        val (kv, found) = best ?: return null
        val notes = ArrayList<Note>()
        for ((ai, ki, r) in found) {
            val u = ans[ai].s; val ref = kv.keys[ki].s
            when (r.second) {
                Kind.SPELL -> notes += Note(if (umlautOnly(u, ref)) NoteType.UMLAUT else NoteType.SPELLING, u, ref, Dist.align(u, ref))
                Kind.SYN -> notes += Note(NoteType.SYNONYM, u, ref)
                Kind.EXACT -> if (u.lowercase() != ref.lowercase()) notes += Note(NoteType.UMLAUT, u, ref, Dist.align(u, ref))
                    else if (ref.isNotEmpty() && u.isNotEmpty() && ref[0].isUpperCase() && u[0].isLowerCase()) notes += Note(NoteType.CASE, u, ref, Dist.align(u, ref))
                else -> {}
            }
        }
        return CheckResult(if (notes.isEmpty()) Verdict.CORRECT else Verdict.CORRECT_WITH_NOTES, kv.text, notes, bestCost, byKeys = true)
    }

    private fun checkPart(answer: String, item: CompiledItem): CheckResult {
        val all = Norm.tokens(answer)
        val ans = all.filter { it.f !in Norm.ARTICLES && it.f !in Norm.PLACEHOLDERS }
        if (ans.isEmpty()) return CheckResult(Verdict.WRONG, item.variants.firstOrNull()?.text, emptyList(), 99.0)
        val aw = DoubleArray(ans.size) { weightOf(ans[it].f) }
        var best: Eval? = null
        var closest: Eval? = null
        var n = 0
        for (v in item.variants) {
            n++
            val e = evaluate(ans, aw, v)
            if (e.ok && (best == null || e.cost < best.cost - 1e-9 ||
                    (kotlin.math.abs(e.cost - best.cost) < 1e-9 && v.text.length < best.variant.text.length))) {
                best = e
                if (e.cost == 0.0 && e.missing.isEmpty() && v.toks.size == ans.size) break
            }
            if (closest == null || e.cost < closest.cost) closest = e
        }
        if (best != null) return build(best, ans, all, n)
        // Ganze Wendung als Synonym (z. B. "zum Abschluss bringen" ~ "beenden")
        if (synonyms) {
            val ak = Norm.synKeyOf(all)
            val s1 = syns(ak)
            if (s1.isNotEmpty()) {
                var checked = 0
                for (v in item.variants) {
                    if (++checked > 400) break
                    val s2 = syns(v.synKey)
                    if (s2.isNotEmpty() && s1.any { it in s2 }) {
                        return CheckResult(Verdict.CORRECT_WITH_NOTES, v.text,
                            listOf(Note(NoteType.SYNONYM, answer.trim(), v.text)), 1.0, variantsChecked = n)
                    }
                }
            }
        }
        return CheckResult(Verdict.WRONG, closest?.variant?.text, emptyList(), closest?.cost ?: 99.0, variantsChecked = n)
    }

    private fun build(e: Eval, ans: List<Tok>, all: List<Tok>, n: Int): CheckResult {
        val notes = ArrayList<Note>()
        val firstSurface = all.firstOrNull()
        val vt = e.variant.toks
        for (m in e.matches.sortedBy { it.vj[0] }) {
            val u = m.ai.joinToString(" ") { ans[it].s }
            val r = m.vj.joinToString(" ") { vt[it].s }
            when (m.kind) {
                Kind.SPELL -> notes += Note(if (umlautOnly(u, r)) NoteType.UMLAUT else NoteType.SPELLING, u, r, Dist.align(u, r))
                Kind.JOIN -> notes += Note(NoteType.JOIN, u, r)
                Kind.SYN -> notes += Note(NoteType.SYNONYM, u, r)
                Kind.EXACT -> {
                    val a = ans[m.ai[0]]; val v = vt[m.vj[0]]
                    if (a.s.lowercase() != v.s.lowercase()) {
                        notes += Note(NoteType.UMLAUT, a.s, v.s, Dist.align(a.s, v.s))
                    } else if (a.s != v.s && a.s.isNotEmpty() && v.s.isNotEmpty() && a.s[0].isLetter()) {
                        val isFirst = firstSurface != null && a === ans.firstOrNull() && firstSurface.s == a.s
                        val nounLower = v.s[0].isUpperCase() && a.s[0].isLowerCase()
                        val wrongUpper = v.s[0].isLowerCase() && a.s[0].isUpperCase() && !isFirst
                        if (nounLower || wrongUpper) notes += Note(NoteType.CASE, a.s, v.s, Dist.align(a.s, v.s))
                    }
                }
                Kind.FORM -> {}
            }
        }
        for (j in e.missing) notes += Note(NoteType.MISSING_WORD, "", vt[j].s)
        return CheckResult(if (notes.isEmpty()) Verdict.CORRECT else Verdict.CORRECT_WITH_NOTES, e.variant.text, notes, e.cost, variantsChecked = n)
    }

    private fun umlautOnly(u: String, r: String): Boolean {
        val x = u.lowercase().replace("ae", "ä").replace("oe", "ö").replace("ue", "ü").replace("ss", "ß")
        val y = r.lowercase()
        if (x == y) return true
        // fehlende Puenktchen: a statt ä usw.
        val strip = { s: String -> s.replace('ä', 'a').replace('ö', 'o').replace('ü', 'u').replace("ß", "ss") }
        return strip(u.lowercase()) == strip(y)
    }
}
