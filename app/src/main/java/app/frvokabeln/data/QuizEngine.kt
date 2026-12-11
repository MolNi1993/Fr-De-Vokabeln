package app.frvokabeln.data

import android.content.Context
import app.frvokabeln.core.AnswerChecker
import app.frvokabeln.core.CheckResult
import app.frvokabeln.core.CompiledItem
import app.frvokabeln.core.EmptyLexicon
import app.frvokabeln.core.NoteType
import app.frvokabeln.core.Verdict
import app.frvokabeln.io.DebugLog
import app.frvokabeln.io.Prefs
import kotlin.random.Random

data class Outcome(
    val vocab: Vocab,
    val answer: String,
    val result: CheckResult,
    val correctNow: Int,
    val learnedNow: Boolean,
    val attemptId: Long,
)

object AttemptVerdict {
    const val WRONG = 0
    const val CORRECT = 1
    const val CORRECT_NOTES = 2
    const val DONT_KNOW = 3
    const val OVERRIDDEN = 4
}

/** Abfrage-Logik: Reihenfolge, Pruefen, Zaehlen (n-mal richtig = gelernt), "Doch richtig". */
class QuizEngine private constructor(private val ctx: Context) {
    companion object {
        @Volatile private var inst: QuizEngine? = null
        fun get(ctx: Context) = inst ?: synchronized(this) { inst ?: QuizEngine(ctx.applicationContext).also { inst = it } }

        /** Nur fuer Tests (Robolectric erzeugt je Test eine neue Application). */
        fun resetForTests() { inst = null }
    }

    private val db = VocabDb.get(ctx)
    private val prefs = Prefs(ctx)
    private val cache = object : LinkedHashMap<Long, CompiledItem>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CompiledItem>?) = size > 24
    }
    private var checker: AnswerChecker? = null
    private var checkerHasLexicon = false

    @Synchronized
    private fun checker(): AnswerChecker {
        val ready = DictDb.ready
        var c = checker
        if (c == null || (ready && !checkerHasLexicon)) {
            c = AnswerChecker(if (ready) DictDb else EmptyLexicon)
            checker = c; checkerHasLexicon = ready
        }
        c.tolerance = prefs.tolerance
        c.synonyms = prefs.synonyms
        return c
    }

    @Synchronized
    fun compiled(v: Vocab): CompiledItem = cache.getOrPut(v.id) { CompiledItem(db.translations(v.id).map { it.text }) }

    @Synchronized
    fun invalidate(id: Long) { cache.remove(id) }

    @Synchronized
    fun invalidateAll() { cache.clear() }

    /** Aktuelle Vokabel (bleibt ueber Neustarts erhalten), sonst die naechste faellige. */
    fun current(): Vocab? {
        val id = prefs.currentId
        if (id >= 0) db.vocab(id)?.takeIf { !it.learned && it.transStatus == TransStatus.OK }?.let { return it }
        return next(-1)
    }

    fun next(afterId: Long): Vocab? {
        prefs.seq = prefs.seq + 1
        val v = db.nextDue(afterId)
        prefs.currentId = v?.id ?: -1
        prefs.draftAnswer = ""
        return v
    }

    private fun gapCorrect(): Long = maxOf(4L, db.stats().active / 2L) + Random.nextLong(4)
    private fun gapWrong(): Long = 2L + Random.nextLong(3)

    /**
     * Prueft eine Antwort. [alternatives]: weitere Hypothesen der Spracherkennung (V3) – die erste passende zaehlt.
     * Bei Spracheingabe ([voice]) werden Rechtschreib-Hinweise weggelassen (die Schreibweise stammt vom Erkenner).
     */
    fun check(v: Vocab, answer0: String, alternatives: List<String> = emptyList(), voice: Boolean = false): Outcome {
        val item = compiled(v)
        val c = checker()
        var answer = answer0
        var res = c.check(answer, item)
        if (res.verdict == Verdict.WRONG) {
            for (alt in alternatives) {
                if (alt == answer0 || alt.isBlank()) continue
                val r = c.check(alt, item)
                if (r.verdict != Verdict.WRONG) { res = r; answer = alt; break }
            }
        }
        val drop = HashSet<NoteType>()
        if (!prefs.caseNotes) drop += NoteType.CASE
        if (voice) drop += setOf(NoteType.CASE, NoteType.SPELLING, NoteType.UMLAUT, NoteType.JOIN)
        if (drop.isNotEmpty() && res.notes.any { it.type in drop }) {
            val n = res.notes.filter { it.type !in drop }
            res = res.copy(notes = n, verdict = if (res.verdict == Verdict.WRONG) Verdict.WRONG else if (n.isEmpty()) Verdict.CORRECT else Verdict.CORRECT_WITH_NOTES)
        }
        val ok = res.verdict != Verdict.WRONG
        val required = prefs.required
        val seq = prefs.seq
        var correct = v.correct; var wrong = v.wrong
        if (ok) correct++ else { wrong++; if (prefs.resetOnWrong) correct = 0 }
        val learned = correct >= required
        db.updateProgress(v.id, correct, wrong, learned, seq + if (ok) gapCorrect() else gapWrong())
        val aid = db.recordAttempt(
            v.id, answer,
            when (res.verdict) { Verdict.CORRECT -> AttemptVerdict.CORRECT; Verdict.CORRECT_WITH_NOTES -> AttemptVerdict.CORRECT_NOTES; else -> AttemptVerdict.WRONG },
            res.matched
        )
        DebugLog.i("Abfrage #${v.id} \"${v.fr}\" <- \"$answer\"${if (voice) " (Sprache, " + (alternatives.size) + " Hypothesen)" else ""}${if (res.byKeys) " [Schlüsselwörter]" else ""}: ${res.verdict} (≈ ${res.matched}; ${res.notes.joinToString { it.type.name + ":" + it.user + "→" + it.ref }}; ${res.millis} ms, ${res.variantsChecked} Varianten) -> $correct/$required${if (learned) " GELERNT" else ""}")
        return Outcome(v, answer, res, correct, learned, aid)
    }

    fun dontKnow(v: Vocab): Outcome {
        val seq = prefs.seq
        var correct = v.correct
        if (prefs.resetOnWrong) correct = 0
        db.updateProgress(v.id, correct, v.wrong + 1, false, seq + gapWrong())
        val aid = db.recordAttempt(v.id, "", AttemptVerdict.DONT_KNOW, null)
        DebugLog.i("Abfrage #${v.id} \"${v.fr}\": weiß ich nicht")
        val first = compiled(v).variants.firstOrNull()?.text
        return Outcome(v, "", CheckResult(Verdict.WRONG, first, emptyList(), 99.0), correct, false, aid)
    }

    /** "Doch richtig": Antwort als gueltige Variante speichern und als richtig zaehlen. */
    fun override(o: Outcome): Outcome {
        val v = db.vocab(o.vocab.id) ?: return o
        val required = prefs.required
        val correct = o.vocab.correct + 1
        val wrong = o.vocab.wrong
        val learned = correct >= required
        db.updateProgress(v.id, correct, wrong, learned, prefs.seq + gapCorrect())
        db.updateAttemptVerdict(o.attemptId, AttemptVerdict.OVERRIDDEN)
        if (o.answer.isNotBlank()) db.addTranslation(v.id, o.answer.trim(), Origin.USER, db.maxRank(v.id) + 1)
        invalidate(v.id)
        DebugLog.i("Doch richtig: #${v.id} \"${v.fr}\" <- \"${o.answer}\" als Variante gespeichert -> $correct/$required")
        return o.copy(correctNow = correct, learnedNow = learned, result = o.result.copy(verdict = Verdict.CORRECT))
    }

    fun skip(v: Vocab) {
        db.setDue(v.id, prefs.seq + gapWrong() + 2)
        DebugLog.i("Übersprungen: #${v.id} \"${v.fr}\"")
    }
}
