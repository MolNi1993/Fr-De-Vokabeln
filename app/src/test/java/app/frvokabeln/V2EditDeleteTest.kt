package app.frvokabeln

import android.content.Context
import android.content.DialogInterface
import android.database.sqlite.SQLiteDatabase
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
import app.frvokabeln.data.Importer
import app.frvokabeln.data.InFile
import app.frvokabeln.data.QuizEngine
import app.frvokabeln.data.VocabDb
import app.frvokabeln.io.Prefs
import app.frvokabeln.ui.ListActivity
import app.frvokabeln.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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
@Config(sdk = [34], qualifiers = "de-w411dp-h891dp-night-xxhdpi", fontScale = 1.3f)
class V2EditDeleteTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @org.junit.Before fun fresh() { app.frvokabeln.data.QuizEngine.resetForTests(); app.frvokabeln.data.Curated.setForTests(TestData.CURATED) }
    @org.junit.After fun done() { app.frvokabeln.data.Curated.setForTests(null) }
    private val n = TestData.CURATED.size

    private fun idle() { repeat(3) { Thread.sleep(250); shadowOf(Looper.getMainLooper()).idle() } }

    private fun shotView(v: View, name: String) {
        idle()
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File("build/screens").mkdirs()
        FileOutputStream(File("build/screens/$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun importSample() = runBlocking {
        assertTrue(DictDb.open(ctx))
        val p = Prefs(ctx); p.online = false; p.mlkit = false; p.deeplKey = ""
        Importer(ctx).run(listOf(InFile("Beispielliste.xlsx", null, null, TestData.simpleList()))) { _, _ -> }
    }

    @Test fun upgradeFromV1KeepsData() {
        // Datenbank im Format von V1 anlegen
        val f = ctx.getDatabasePath("upgrade_test.db"); f.parentFile!!.mkdirs(); f.delete()
        SQLiteDatabase.openOrCreateDatabase(f, null).use { d ->
            d.execSQL("CREATE TABLE vocab(id INTEGER PRIMARY KEY AUTOINCREMENT, fr TEXT NOT NULL, fr_key TEXT NOT NULL UNIQUE, correct INTEGER NOT NULL DEFAULT 0, wrong INTEGER NOT NULL DEFAULT 0, learned INTEGER NOT NULL DEFAULT 0, learned_at INTEGER, created_at INTEGER NOT NULL, last_asked INTEGER, due INTEGER NOT NULL DEFAULT 0, source TEXT, trans_status INTEGER NOT NULL DEFAULT 0)")
            d.execSQL("CREATE TABLE trans(id INTEGER PRIMARY KEY AUTOINCREMENT, vocab_id INTEGER NOT NULL, text TEXT NOT NULL, origin INTEGER NOT NULL, rank INTEGER NOT NULL DEFAULT 0, UNIQUE(vocab_id, text))")
            d.execSQL("CREATE TABLE source(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, uri TEXT, imported_at INTEGER NOT NULL, rows INTEGER NOT NULL DEFAULT 0, added INTEGER NOT NULL DEFAULT 0, dup INTEGER NOT NULL DEFAULT 0)")
            d.execSQL("CREATE TABLE vocab_source(vocab_id INTEGER NOT NULL, source_id INTEGER NOT NULL, PRIMARY KEY(vocab_id, source_id))")
            d.execSQL("CREATE TABLE attempt(id INTEGER PRIMARY KEY AUTOINCREMENT, vocab_id INTEGER NOT NULL, ts INTEGER NOT NULL, answer TEXT NOT NULL, verdict INTEGER NOT NULL, matched TEXT)")
            d.execSQL("INSERT INTO vocab(fr, fr_key, correct, learned, created_at, trans_status) VALUES('le report', 'le report', 2, 0, 1, 1)")
            d.execSQL("INSERT INTO trans(vocab_id, text, origin) VALUES(1, 'die Verschiebung', 0)")
            d.version = 1
        }
        val db = VocabDb(ctx, "upgrade_test.db")
        val v = db.byKey("le report")!!
        assertEquals(2, v.correct)
        assertEquals(1, db.translations(v.id).size)
        db.deleteVocab(v.id)
        assertTrue(db.isDeleted("le report"))
        db.close()
    }

    @Test fun deleteEditRestoreAndReimport() {
        val db = VocabDb.get(ctx)
        db.deleteEverything()
        importSample()
        assertEquals(n, db.stats().total)
        // Bearbeiten: Text kuerzen
        val v = db.byKey(Norm.frKey("le maire se voulait pourtant rassurant"))!!
        assertTrue(db.updateFr(v.id, "le maire se voulait rassurant", Norm.frKey("le maire se voulait rassurant")))
        assertEquals("le maire se voulait rassurant", db.vocab(v.id)!!.fr)
        // Kollision mit bestehender Vokabel wird abgelehnt
        assertFalse(db.updateFr(v.id, "pourtant", Norm.frKey("pourtant")))
        // Uebersetzungen erweitern
        db.replaceTranslations(v.id, db.translations(v.id).map { it.text } + "der Bürgermeister war hoffnungsvoll")
        QuizEngine.get(ctx).invalidate(v.id)
        assertNotEquals(Verdict.WRONG, QuizEngine.get(ctx).check(db.vocab(v.id)!!, "der Bürgermeister war hoffnungsvoll").result.verdict)
        // Loeschen: dauerhaft, auch beim erneuten Einlesen
        val r = db.byKey("le report")!!
        db.deleteVocab(r.id)
        assertNull(db.byKey("le report"))
        assertEquals(n - 1, db.stats().total)
        val s = importSample()
        assertEquals(1, s.deletedSkipped)
        assertNull(db.byKey("le report"))
        // geaenderter Text: Original kommt beim erneuten Einlesen als neue Vokabel zurueck (bewusst)
        assertEquals(1, s.added)
        // Wiederherstellen
        val d = db.deletedList().first { it.frKey == "le report" }
        db.restore(d, 0)
        assertTrue(db.byKey("le report") != null)
        assertFalse(db.isDeleted("le report"))
    }

    @Test fun uiDeleteAndEditDialog() {
        val db = VocabDb.get(ctx)
        db.deleteEverything()
        importSample()
        Prefs(ctx).required = 2
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        shotView(main.window.decorView, "20_v2_main_night_font130")
        val fr1 = main.findViewById<TextView>(R.id.tvFrench).text.toString()
        // Loeschen-Knopf -> Rueckfrage -> loeschen
        main.findViewById<View>(R.id.btnDelete).performClick()
        idle()
        val dlg = ShadowDialog.getLatestDialog() as AlertDialog
        shotView(dlg.window!!.decorView, "21_v2_delete_confirm")
        dlg.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        idle()
        assertNull(db.byKey(Norm.frKey(fr1)))
        assertTrue(db.isDeleted(Norm.frKey(fr1)))
        val fr2 = main.findViewById<TextView>(R.id.tvFrench).text.toString()
        assertNotEquals(fr1, fr2)
        // Bearbeiten-Dialog
        main.findViewById<View>(R.id.btnEdit).performClick()
        idle()
        val ed = ShadowDialog.getLatestDialog() as AlertDialog
        val et = ed.findViewById<TextView>(R.id.etFr)!!
        assertEquals(fr2, et.text.toString())
        shotView(ed.window!!.decorView, "22_v2_edit_dialog")
        et.text = "$fr2 (bearbeitet)"
        ed.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        idle()
        assertEquals("$fr2 (bearbeitet)", main.findViewById<TextView>(R.id.tvFrench).text.toString())
        assertTrue(db.byKey(Norm.frKey("$fr2 (bearbeitet)")) != null)
        shotView(main.window.decorView, "23_v2_after_edit")
        val list = Robolectric.buildActivity(ListActivity::class.java, android.content.Intent(ctx, ListActivity::class.java).putExtra(ListActivity.EXTRA_TAB, 3)).setup().get()
        idle()
        shotView(list.window.decorView, "24_v2_list_deleted")
    }
}
