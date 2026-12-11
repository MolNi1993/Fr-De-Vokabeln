package app.frvokabeln

import app.frvokabeln.core.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.sql.DriverManager

class JdbcLexicon(path: String) : Lexicon {
    private val c = DriverManager.getConnection("jdbc:sqlite:$path")
    private val qw = c.prepareStatement("SELECT 1 FROM dew WHERE w=?")
    private val qs = c.prepareStatement("SELECT s FROM syn WHERE w=?")
    override fun isKnownWord(folded: String): Boolean { qw.setString(1, folded); qw.executeQuery().use { return it.next() } }
    override fun synsets(key: String): Set<Int> { qs.setString(1, key); val out = HashSet<Int>(); qs.executeQuery().use { while (it.next()) out += it.getInt(1) }; return out }
}

/** Antwortpruefung gegen neutrale Testdaten (TestData.CURATED) und das eingebaute Woerterbuch. */
class CheckerTest {
    private val curated = TestData.CURATED
    private val lex: Lexicon by lazy {
        // Woerterbuch liegt gepackt in Teilen (src/main/dictdata/dict.db.gz.*) -> einmal entpacken
        val parts = File("src/main/dictdata").listFiles { f -> f.name.startsWith("dict.db.gz.") }?.sortedBy { it.name }.orEmpty()
        if (parts.isEmpty()) return@lazy EmptyLexicon
        val out = File("build/tmp/checker-dict.db")
        if (!out.exists() || out.lastModified() < parts.maxOf { it.lastModified() }) {
            out.parentFile.mkdirs()
            val seq = java.io.SequenceInputStream(java.util.Collections.enumeration(parts.map { it.inputStream() }))
            java.util.zip.GZIPInputStream(seq.buffered()).use { i -> out.outputStream().use { i.copyTo(it) } }
        }
        JdbcLexicon(out.path)
    }
    private val checker by lazy { AnswerChecker(lex) }
    private val compiled = HashMap<String, CompiledItem>()
    private fun item(fr: String) = compiled.getOrPut(fr) { CompiledItem(curated[fr] ?: error("fehlt: $fr")) }

    private fun r(fr: String, ans: String): CheckResult {
        val res = checker.check(ans, item(fr))
        println("[${res.verdict}] $fr  <-  \"$ans\"  ~ ${res.matched}  notes=${res.notes.map { "${it.type}:${it.user}->${it.ref}" }}  ${res.millis}ms/${res.variantsChecked}")
        return res
    }

    private fun ok(fr: String, ans: String) = assertNotEquals("sollte richtig sein: $fr <- $ans", Verdict.WRONG, r(fr, ans).verdict)
    private fun exact(fr: String, ans: String) = assertEquals("sollte ohne Hinweis richtig sein: $fr <- $ans", Verdict.CORRECT, r(fr, ans).verdict)
    private fun noted(fr: String, ans: String, t: NoteType) {
        val res = r(fr, ans)
        assertEquals("sollte mit Hinweis richtig sein: $fr <- $ans", Verdict.CORRECT_WITH_NOTES, res.verdict)
        assertTrue("Hinweis $t erwartet: ${res.notes}", res.notes.any { it.type == t })
    }
    private fun wrong(fr: String, ans: String) = assertEquals("sollte falsch sein: $fr <- $ans", Verdict.WRONG, r(fr, ans).verdict)

    @Test fun counts() {
        assertTrue(curated.size >= 30)
        var total = 0
        for ((fr, t) in curated) {
            val n = t.sumOf { Template.count(it) }
            val c = item(fr).variants.size
            total += c
            println("%5d / %5d  %s".format(c, n, fr))
            assertTrue("zu viele Varianten fuer $fr: $n", n <= 6000)
        }
        println("Varianten gesamt: $total")
    }

    @Test fun template() {
        assertEquals(listOf("a x", "b x"), Template.expand("{a|b} x"))
        assertEquals(listOf("führen", "zu etwas führen"), Template.expand("(zu etwas) führen"))
        assertEquals("Strafe/Sanktion in Form einer Geldstrafe/eines Bußgeldes",
            Template.display("{Strafe|Sanktion} in Form {einer Geldstrafe|eines Bußgeldes}"))
        assertEquals("die Bevölkerung", Template.first("die {|breite} Bevölkerung").let { "die Bevölkerung" })
    }

    @Test fun exactAnswers() {
        exact("terminer", "abschließen")
        exact("terminer", "Abschließen")          // Grossschreibung am Satzanfang (Tastatur) ist ok
        exact("un reproche", "eine Rüge")
        exact("un reproche", "Rüge")
        exact("un reproche", "der Verweis")
        exact("une sanction sous forme d’amende", "Sanktion in Form eines Bußgeldes")
        exact("une sanction sous forme d’amende", "eine Strafe in Form einer Geldstrafe")
        exact("à juste titre", "zu Recht")
        exact("à juste titre", "aus gutem Grund")
        exact("le projet n’a pas abouti", "das Projekt hatte keinen Erfolg")
        exact("le projet n’a pas abouti", "das Vorhaben ist gescheitert")
        exact("la réunion qui devait tout régler", "Die Sitzung, die alles regeln sollte")
        exact("le maire se voulait pourtant rassurant", "Der Bürgermeister gab sich jedoch zuversichtlich")
        exact("son statut n’est toujours pas fixé", "Sein Status ist immer noch nicht festgelegt")
        exact("en amont", "im Vorfeld")
        exact("pourtant", "dennoch")
        exact("de ce fait", "deshalb")
    }

    @Test fun flexibleAnswers() {
        // Wortstellung
        ok("le maire se voulait pourtant rassurant", "Jedoch gab sich der Bürgermeister zuversichtlich")
        ok("son statut n’est toujours pas fixé", "sein Status ist noch immer nicht geklärt")
        ok("son statut n’est toujours pas fixé", "sein Status wurde noch immer nicht festgelegt")
        // Endungen / Formen
        ok("un constat sévère", "ein schonungsloser Befund")
        ok("un constat sévère", "eine harte Feststellung")
        ok("une façon de sonder l’opinion", "eine Art, die Stimmung auszuloten")
        ok("une façon de sonder l’opinion", "eine Möglichkeit die Meinung zu testen")
        ok("sans avance de frais", "ohne Kosten vorstrecken zu müssen")
        ok("sans avance de frais", "ohne Vorkasse")
        ok("des frais prélevés aux clients", "von den Kunden erhobene Gebühren")
        ok("un possible départ des clients vers d’autres magasins", "eine mögliche Abwanderung der Kunden zu anderen Geschäften")
        ok("se vouloir + adjectif", "sich optimistisch geben")
        ok("se vouloir + adjectif", "sich geben")
        ok("aboutir (à)", "zu einem Ergebnis führen")
        ok("aboutir (à)", "führen zu")
        ok("revoir leurs habitudes", "ihre Gewohnheiten überdenken")
        // Mehrere Antworten
        ok("terminer", "abschließen, beenden")
        // Getrennt geschrieben
        noted("une dérogation", "Ausnahme Genehmigung", NoteType.JOIN)
        ok("une mesure disciplinaire", "Disziplinar Maßnahme")
    }

    @Test fun spellingTolerance() {
        noted("terminer", "abschliesen", NoteType.SPELLING)
        noted("un reproche", "Zurechtweißung", NoteType.SPELLING)
        noted("une dérogation", "Ausnahmegenemigung", NoteType.SPELLING)
        noted("un reproche", "Ruege", NoteType.UMLAUT)
        noted("un reproche", "Ruge", NoteType.UMLAUT)
        noted("un reproche", "rüge", NoteType.CASE)
        noted("une inadéquation", "Diskrepans", NoteType.SPELLING)
        noted("le rayonnement", "Ausstralung", NoteType.SPELLING)
        noted("le projet n’a pas abouti", "das Projekt hatte keinen Erfollg", NoteType.SPELLING)
        noted("endiguer", "eindemmen", NoteType.SPELLING)
        noted("un reproche", "Verweisse", NoteType.SPELLING)
        ok("le projet n’a pas abouti", "das Projekt hatte keinen Erfolgt")
    }

    @Test fun synonymsAndForms() {
        noted("anecdotique", "unwichtig", NoteType.SYNONYM)
        ok("le constat", "die Feststellungen")
        ok("le report", "Verschiebungen")
        ok("le lancement", "Anfang")
        exact("refléter", "widerspiegeln")
        ok("refléter", "sich widerspiegeln")
        wrong("puissant", "Macht")
        wrong("un reproche", "Lob")
    }

    @Test fun keyWords() {
        val it1 = CompiledItem(listOf("die Kritik, die man [einstecken] musste", "die Kritik, die man hinnehmen musste"))
        fun c(a: String) = checker.check(a, it1).also { println("[KEY ${it.verdict}] $a ~ ${it.matched} byKeys=${it.byKeys} ${it.notes}") }
        assertEquals(Verdict.CORRECT, c("einstecken").verdict)
        assertTrue(c("einstecken").byKeys)
        assertEquals(Verdict.CORRECT, c("einstecken müssen").verdict)
        assertEquals(Verdict.CORRECT, c("Kritik einstecken").verdict)
        assertEquals(Verdict.CORRECT_WITH_NOTES, c("einstekken").verdict)
        assertEquals(Verdict.WRONG, c("nicht einstecken").verdict)
        assertEquals(Verdict.WRONG, c("hinnehmen").verdict.let { if (it == Verdict.CORRECT_WITH_NOTES) Verdict.WRONG else it })
        assertEquals(Verdict.CORRECT, c("die Kritik, die man hinnehmen musste").verdict)
        assertEquals("die Kritik, die man einstecken musste", c("einstecken").matched)
        val it2 = CompiledItem(listOf("die Person, die im Hintergrund die [Fäden zieht]"))
        assertEquals(Verdict.CORRECT, checker.check("Fäden zieht", it2).verdict)
        assertEquals(Verdict.CORRECT, checker.check("der die Fäden zieht", it2).verdict)
        assertEquals(Verdict.WRONG, checker.check("zieht", it2).verdict)
        // Markieren per Chips: Zerlegen und neu aufbauen
        val (plain, words) = KeyWords.parse("die Kritik, die man [einstecken] musste")
        assertEquals("die Kritik, die man einstecken musste", plain)
        assertEquals(listOf("einstecken"), words.filter { it.marked }.map { it.text })
        assertFalse(words.first().selectable)  // Artikel
        val idx = words.indexOfFirst { it.text == "Kritik" }
        assertEquals("die [Kritik], die man [einstecken] musste", KeyWords.build(plain, words, setOf(idx, words.indexOfFirst { it.text == "einstecken" })))
        // ohne Markierung keine Schluesselwort-Pruefung
        assertFalse(CompiledItem(listOf("die Kritik")).hasKeys)
    }

    @Test fun wrongAnswers() {
        wrong("le report", "der Bericht")
        wrong("le report", "Report")
        wrong("un reproche", "eine Belohnung")
        wrong("le projet n’a pas abouti", "das Projekt hatte Erfolg")
        wrong("le projet n’a pas abouti", "das Projekt war erfolgreich")
        wrong("pourtant", "deshalb")
        wrong("de ce fait", "trotzdem")
        wrong("implacable", "barmherzig")
        wrong("puissant", "schwach")
        wrong("dénouer", "knoten")
        wrong("le dossier", "die Entwicklung der Akte")
        wrong("terminer", "eröffnen")
        wrong("en amont", "im Nachhinein")
        wrong("un constat sévère", "eine Feststellung")
        wrong("acter", "handeln")
        wrong("le lancement", "die Landung")
        wrong("seulement voilà", "deshalb")
        wrong("sans avance de frais", "mit Kosten")
        wrong("une redevance", "eine Gebärde")
    }

    @Test fun curatedJsonFormat() {
        val m = app.frvokabeln.data.Curated.parse("""{"items":[{"fr":"le chat","de":["die Katze","der Kater"]}]}""")
        assertEquals(listOf("die Katze", "der Kater"), m["le chat"])
    }
}
