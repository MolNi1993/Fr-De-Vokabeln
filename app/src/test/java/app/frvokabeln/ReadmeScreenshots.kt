package app.frvokabeln

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.frvokabeln.core.Norm
import app.frvokabeln.data.Curated
import app.frvokabeln.data.DictDb
import app.frvokabeln.data.Importer
import app.frvokabeln.data.InFile
import app.frvokabeln.data.QuizEngine
import app.frvokabeln.data.VocabDb
import app.frvokabeln.io.Prefs
import app.frvokabeln.ui.ListActivity
import app.frvokabeln.ui.MainActivity
import app.frvokabeln.ui.SettingsActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * Bildschirmfotos fuer die README (deutsche Oberflaeche, alle gleich gross).
 * Nur auf Wunsch: ./gradlew testGithubReleaseUnitTest -PreadmeScreenshots=true  -> app/build/readme-screens/
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "de-w411dp-h891dp-xxhdpi")
class ReadmeScreenshots {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun idle() { repeat(4) { Thread.sleep(250); shadowOf(Looper.getMainLooper()).idle() } }
    private fun shot(a: Activity, name: String) {
        idle()
        val v: View = a.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        val dir = File("build/readme-screens").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun readmeScreens() {
        assumeTrue(System.getProperty("readmeScreenshots") == "true")
        QuizEngine.resetForTests()
        Curated.setForTests(TestData.CURATED)
        val db = VocabDb.get(ctx); db.deleteEverything()
        val p = Prefs(ctx); p.online = false; p.mlkit = false; p.deeplKey = ""; p.required = 3
        runBlocking {
            DictDb.open(ctx)
            Importer(ctx).run(listOf(InFile("Beispielliste.xlsx", null, null, TestData.newFormatList()))) { _, _ -> }
        }
        // Frage
        p.currentId = db.byKey(Norm.frKey("en fin de compte"))!!.id
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shot(main, "1_abfrage")
        // Antwort mit Tippfehler -> richtig mit Hinweis
        main.findViewById<TextView>(R.id.etAnswer).text = "leztlich"
        main.findViewById<View>(R.id.btnCheck).performClick()
        shot(main, "2_ergebnis")
        // falsche Antwort
        main.findViewById<View>(R.id.btnNext).performClick(); idle()
        main.findViewById<TextView>(R.id.etAnswer).text = "der Gartenzaun"
        main.findViewById<View>(R.id.btnCheck).performClick()
        shot(main, "3_falsch")
        val list = Robolectric.buildActivity(ListActivity::class.java, Intent(ctx, ListActivity::class.java)).setup().get()
        shot(list, "4_vokabelliste")
        val set = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        shot(set, "5_einstellungen")
        Curated.setForTests(null)
    }
}
