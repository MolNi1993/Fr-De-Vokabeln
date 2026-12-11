package app.frvokabeln

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import app.frvokabeln.core.Verdict
import app.frvokabeln.data.DictDb
import app.frvokabeln.data.Exporter
import app.frvokabeln.data.Importer
import app.frvokabeln.data.InFile
import app.frvokabeln.data.QuizEngine
import app.frvokabeln.data.SheetReader
import app.frvokabeln.data.SheetWriter
import app.frvokabeln.data.VocabDb
import app.frvokabeln.io.Prefs
import app.frvokabeln.ui.ListActivity
import app.frvokabeln.ui.MainActivity
import app.frvokabeln.ui.SettingsActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class AppFlowTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @org.junit.Before fun fresh() { app.frvokabeln.data.QuizEngine.resetForTests(); app.frvokabeln.data.Curated.setForTests(TestData.CURATED) }
    @org.junit.After fun done() { app.frvokabeln.data.Curated.setForTests(null) }

    private val n = TestData.CURATED.size

    private fun importSample() = runBlocking {
        assertTrue(DictDb.open(ctx))
        val p = Prefs(ctx); p.online = false; p.mlkit = false; p.deeplKey = ""
        Importer(ctx).run(listOf(InFile("Beispielliste.xlsx", null, null, TestData.simpleList()))) { _, _ -> }
    }

    private fun shot(a: Activity, name: String) {
        shadowOf(Looper.getMainLooper()).idle()
        val v: View = a.window.decorView
        val w = v.width.takeIf { it > 0 } ?: 1233; val h = v.height.takeIf { it > 0 } ?: 2673
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        val dir = File("build/screens").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun readsExcelAndRoundtrips() {
        val sheets = SheetReader.read("Beispielliste.xlsx", TestData.simpleList())
        val rows = SheetReader.toRows(sheets)
        assertEquals(n, rows.size)
        assertEquals("terminer", rows.first().fr)
        assertEquals("pertinent / pertinente", rows.last().fr)
        val out = SheetWriter.write(listOf("Test" to listOf(listOf("Französisch", "Deutsch"), listOf("l’essai", "der Versuch & <Test>"))))
        val back = SheetReader.toRows(SheetReader.read("x.xlsx", out))
        assertEquals(1, back.size)
        assertEquals("der Versuch & <Test>", back[0].best)
    }

    @Test fun importIsAdditiveAndQuizWorks() {
        VocabDb.get(ctx).deleteEverything()
        val s1 = importSample()
        assertEquals(n, s1.added); assertEquals(0, s1.dup); assertEquals(n, s1.translated); assertEquals(0, s1.noTranslation)
        val s2 = importSample()   // erneut: ergaenzt, ersetzt nichts
        assertEquals(0, s2.added); assertEquals(n, s2.dup)
        val db = VocabDb.get(ctx)
        assertEquals(n, db.stats().total)
        assertEquals(2, db.sources().size)
        // Abfrage: 3x richtig -> gelernt
        val engine = QuizEngine.get(ctx)
        val v = db.byKey("un reproche")!!
        assertEquals(Verdict.CORRECT, engine.check(v, "eine Rüge").result.verdict)
        val o2 = engine.check(db.vocab(v.id)!!, "Zurechtweißung")
        assertEquals(Verdict.CORRECT_WITH_NOTES, o2.result.verdict)
        val o3 = engine.check(db.vocab(v.id)!!, "Tadel")
        assertTrue(o3.learnedNow)
        assertTrue(db.vocab(v.id)!!.learned)
        assertEquals(1, db.stats().learned)
        // falsch + "Doch richtig"
        val w = db.byKey("le report")!!
        val ow = engine.check(w, "die Umbuchung")
        assertEquals(Verdict.WRONG, ow.result.verdict)
        val ov = engine.override(ow)
        assertEquals(1, ov.correctNow)
        assertNotEquals(Verdict.WRONG, engine.check(db.vocab(w.id)!!, "Umbuchung").result.verdict)
        // Ausgabe der ergaenzten Liste
        val src = db.sources().last()
        val rows = SheetReader.toRows(SheetReader.read("a.xlsx", Exporter(ctx).sourceSheet(src.id)))
        assertEquals(n, rows.size)
        assertEquals("beenden", rows.first().best)
        val prog = SheetReader.read("b.xlsx", Exporter(ctx).progressWorkbook(3))
        assertEquals(3, prog.size)
    }

    @Test fun dictionaryLookups() {
        assertTrue(DictDb.open(ctx))
        val h = DictDb.lookup("une dérogation").map { it.de }
        println("dérogation -> $h")
        assertTrue(h.any { it.contains("Ausnahme") })
        assertTrue(DictDb.lookup("endiguer").any { it.de == "eindämmen" })
        assertTrue(DictDb.isKnownWord("abschliessen"))
        assertTrue(!DictDb.isKnownWord("abschliesen"))
        for (w in listOf("la boulangerie", "se dépêcher", "un engagement", "les vacances", "malgré", "s'engager")) println("$w -> " + DictDb.lookup(w).take(6).map { it.de })
    }

    @Test fun screenshots() {
        VocabDb.get(ctx).deleteEverything()
        importSample()
        val p = Prefs(ctx)
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(300); shadowOf(Looper.getMainLooper()).idle()
        shot(main, "01_main")
        val et = main.findViewById<android.widget.EditText>(R.id.etAnswer)
        val fr = main.findViewById<android.widget.TextView>(R.id.tvFrench).text.toString()
        println("Aktuelle Vokabel: $fr")
        // Tippfehler-Antwort aus der kuratierten Liste bilden
        val tr = VocabDb.get(ctx).translations(VocabDb.get(ctx).byKey(app.frvokabeln.core.Norm.frKey(fr))!!.id)
        val first = app.frvokabeln.core.Template.first(tr.first().text)
        val typo = first.dropLast(2) + first.takeLast(1) // ein Buchstabe fehlt
        et.setText(typo)
        main.findViewById<View>(R.id.btnCheck).performClick()
        Thread.sleep(500); shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(300); shadowOf(Looper.getMainLooper()).idle()
        shot(main, "02_result_typo")
        main.findViewById<View>(R.id.btnNext).performClick()
        Thread.sleep(400); shadowOf(Looper.getMainLooper()).idle()
        et.setText("völlig falsch")
        main.findViewById<View>(R.id.btnCheck).performClick()
        Thread.sleep(500); shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(300); shadowOf(Looper.getMainLooper()).idle()
        shot(main, "03_result_wrong")
        val set = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        shot(set, "04_settings")
        set.findViewById<View>(R.id.rowLanguage).performClick()
        shot(set, "05_settings_lang_open")
        val list = Robolectric.buildActivity(ListActivity::class.java).setup().get()
        Thread.sleep(400); shadowOf(Looper.getMainLooper()).idle()
        shot(list, "06_list")
        assertEquals(3, p.required)
    }
}
