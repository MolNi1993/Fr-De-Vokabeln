package app.frvokabeln

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import app.frvokabeln.core.Norm
import app.frvokabeln.core.Verdict
import app.frvokabeln.data.DictDb
import app.frvokabeln.data.Exporter
import app.frvokabeln.data.Importer
import app.frvokabeln.data.InFile
import app.frvokabeln.data.Origin
import app.frvokabeln.data.QuizEngine
import app.frvokabeln.data.SheetReader
import app.frvokabeln.data.VocabDb
import app.frvokabeln.io.Prefs
import app.frvokabeln.ui.MainActivity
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
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "de-w411dp-h891dp-night-xxhdpi", fontScale = 1.15f)
class V3Test {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val sample: ByteArray get() = TestData.newFormatList()
    private val n = TestData.NEW_FORMAT.size

    private fun idle() { repeat(3) { Thread.sleep(250); shadowOf(Looper.getMainLooper()).idle() } }
    private fun shot(v: View, name: String) {
        idle()
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File("build/screens").mkdirs()
        FileOutputStream(File("build/screens/$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @org.junit.Before fun fresh() { QuizEngine.resetForTests() }

    private fun importSample() = runBlocking {
        assertTrue(DictDb.open(ctx))
        val p = Prefs(ctx); p.online = false; p.mlkit = false; p.deeplKey = ""
        Importer(ctx).run(listOf(InFile("Beispielliste_neu.xlsx", null, null, sample))) { _, _ -> }
    }

    @Test fun readsNewFormat() {
        val rows = SheetReader.toRows(SheetReader.read("neu.xlsx", sample))
        assertEquals(n, rows.size)
        val r = rows.first { it.fr == "en fin de compte" }
        assertEquals(listOf("letztlich", "letzten Endes", "unterm Strich"), r.de)
        assertEquals("die Hütte", rows.first().best)
        assertEquals(listOf("der Nistkasten"), rows.first { it.fr == "un nichoir" }.de)
    }

    @Test fun importBestFirstAndKeyWords() {
        val db = VocabDb.get(ctx); db.deleteEverything()
        val s = importSample()
        assertEquals(n, s.added)
        assertEquals(0, s.noTranslation)
        val e = QuizEngine.get(ctx)
        fun v(fr: String) = db.byKey(Norm.frKey(fr))!!
        // Spalte B steht zuerst (beste Uebersetzung), C ff. folgen
        assertEquals("die Hütte", db.best(v("la cabane").id))
        val tr = db.translations(v("en fin de compte").id)
        assertEquals(listOf("letztlich", "letzten Endes", "unterm Strich"), tr.take(3).map { it.text })
        assertTrue(tr.take(3).all { it.origin == Origin.EXCEL })
        assertEquals(Verdict.CORRECT, e.check(v("en fin de compte"), "unterm Strich").result.verdict)
        assertEquals(Verdict.CORRECT, e.check(v("seconder"), "jdm. zur Seite stehen").result.verdict)
        assertEquals(Verdict.CORRECT, e.check(v("seconder"), "unterstützen").result.verdict)
        assertNotEquals(Verdict.WRONG, e.check(v("en avoir assez de"), "die Nase voll haben").result.verdict)
        // Schluesselwoerter: vorher falsch, nach Markierung richtig
        val k = v("les critiques essuyées")
        assertEquals(Verdict.WRONG, e.check(k, "einstecken").result.verdict)
        val t0 = db.translations(k.id).first()
        db.updateTransText(t0.id, "die Kritik, die man [einstecken] musste"); e.invalidate(k.id)
        val o = e.check(db.vocab(k.id)!!, "einstecken")
        assertEquals(Verdict.CORRECT, o.result.verdict); assertTrue(o.result.byKeys)
        assertEquals("die Kritik, die man einstecken musste", db.best(k.id))
        // Spracheingabe: mehrere Hypothesen, die passende zaehlt; keine Rechtschreib-Hinweise
        val h = e.check(db.vocab(v("la cabane").id)!!, "Hüte", listOf("Hüte", "die Hütte"), voice = true)
        assertEquals(Verdict.CORRECT, h.result.verdict); assertEquals("die Hütte", h.answer)
        val sp = e.check(db.vocab(v("la gouttière").id)!!, "Dachrine", listOf("Dachrine"), voice = true)
        assertEquals(Verdict.CORRECT, sp.result.verdict)
        // Ausgabe im neuen Format: A, B = beste, C ff.
        val src = db.sources().first()
        val back = SheetReader.toRows(SheetReader.read("x.xlsx", Exporter(ctx).sourceSheet(src.id)))
        assertEquals(n, back.size)
        val r = back.first { it.fr == "en fin de compte" }
        assertEquals("letztlich", r.best); assertTrue(r.de.containsAll(listOf("letzten Endes", "unterm Strich")))
    }

    @Test fun uiBestTranslationKeywordsVoice() {
        val db = VocabDb.get(ctx); db.deleteEverything()
        importSample()
        val p = Prefs(ctx); p.currentId = db.byKey(Norm.frKey("les critiques essuyées"))!!.id; p.required = 2
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        assertEquals("les critiques essuyées", main.findViewById<TextView>(R.id.tvFrench).text.toString())
        shot(main.window.decorView, "30_v3_question_mic")
        main.findViewById<TextView>(R.id.etAnswer).text = "die Kritik, die man einstecken musste"
        main.findViewById<View>(R.id.btnCheck).performClick()
        idle()
        assertEquals("die Kritik, die man einstecken musste", main.findViewById<TextView>(R.id.tvBest).text.toString())
        shot(main.window.decorView, "31_v3_result_best")
        // Schluesselwoerter per Antippen der besten Uebersetzung
        main.findViewById<View>(R.id.tvBest).performClick()
        idle()
        val dlg = ShadowDialog.getLatestDialog() as AlertDialog
        shot(dlg.window!!.decorView, "32_v3_keywords_dialog")
        val chip = findChip(dlg.window!!.decorView, "einstecken")!!
        chip.performClick()
        idle()
        shot(dlg.window!!.decorView, "33_v3_keywords_marked")
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idle()
        val k = db.byKey(Norm.frKey("les critiques essuyées"))!!
        assertEquals("die Kritik, die man [einstecken] musste", db.translations(k.id).first().text)
        shot(main.window.decorView, "34_v3_result_after_keys")
    }

    private fun findChip(v: View, text: String): com.google.android.material.chip.Chip? {
        if (v is com.google.android.material.chip.Chip && v.text.toString() == text) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findChip(v.getChildAt(i), text)?.let { return it }
        return null
    }
}
