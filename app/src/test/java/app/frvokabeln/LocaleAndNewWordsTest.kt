package app.frvokabeln

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import app.frvokabeln.core.Verdict
import app.frvokabeln.data.DictDb
import app.frvokabeln.data.Importer
import app.frvokabeln.data.InFile
import app.frvokabeln.data.QuizEngine
import app.frvokabeln.data.VocabDb
import app.frvokabeln.io.Prefs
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
@Config(sdk = [34], qualifiers = "de-w411dp-h891dp-xxhdpi")
class LocaleAndNewWordsTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @org.junit.Before fun fresh() { app.frvokabeln.data.QuizEngine.resetForTests() }

    private fun shot(a: android.app.Activity, name: String) {
        shadowOf(Looper.getMainLooper()).idle()
        val v: View = a.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File("build/screens").mkdirs()
        FileOutputStream(File("build/screens/$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun iconRender() {
        val d = androidx.core.content.ContextCompat.getDrawable(ctx, R.mipmap.ic_launcher)!!
        val bmp = Bitmap.createBitmap(432, 432, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 432, 432); d.draw(Canvas(bmp))
        File("build/screens").mkdirs()
        FileOutputStream(File("build/screens/00_icon.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun newWordsFromDictionaryAndGermanUi() = runBlocking {
        VocabDb.get(ctx).deleteEverything()
        val p = Prefs(ctx); p.online = false; p.mlkit = false
        assertTrue(DictDb.open(ctx))
        val csv = "Französisch\nla boulangerie\nmalgré\nun engagement\nse dépêcher\nles vacances\nxyzabc inconnu\n".toByteArray()
        val s = Importer(ctx).run(listOf(InFile("Beispiel.csv", null, null, csv))) { _, _ -> }
        assertEquals(6, s.added)
        assertEquals(5, s.translated); assertEquals(1, s.noTranslation)
        val db = VocabDb.get(ctx); val e = QuizEngine.get(ctx)
        fun chk(fr: String, a: String) = e.check(db.byKey(fr)!!, a).also { println("$fr <- $a : ${it.result.verdict} ${it.result.matched} ${it.result.notes}") }.result.verdict
        assertEquals(Verdict.CORRECT, chk("la boulangerie", "die Bäckerei"))
        assertEquals(Verdict.CORRECT_WITH_NOTES, chk("la boulangerie", "Bäkerei"))
        assertEquals(Verdict.CORRECT, chk("malgré", "trotz"))
        assertEquals(Verdict.CORRECT, chk("se dépêcher", "sich beeilen"))
        assertNotEquals(Verdict.WRONG, chk("les vacances", "Urlaub"))
        assertEquals(Verdict.WRONG, chk("les vacances", "Arbeit"))
        println("Übersetzungen boulangerie: " + db.translations(db.byKey("la boulangerie")!!.id).map { it.text })

        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        Thread.sleep(300); shadowOf(Looper.getMainLooper()).idle()
        shot(main, "10_main_de")
        main.findViewById<android.widget.EditText>(R.id.etAnswer).setText("Dingsbums")
        main.findViewById<View>(R.id.btnCheck).performClick()
        Thread.sleep(500); shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(300); shadowOf(Looper.getMainLooper()).idle()
        shot(main, "11_wrong_de")
        val set = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        shot(set, "12_settings_de")
    }
}
