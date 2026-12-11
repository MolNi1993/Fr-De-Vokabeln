package app.frvokabeln

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.runBlocking
import app.frvokabeln.core.Norm
import app.frvokabeln.data.DeepL
import app.frvokabeln.data.DeepLException
import app.frvokabeln.data.DictDb
import app.frvokabeln.data.Importer
import app.frvokabeln.data.InFile
import app.frvokabeln.data.Origin
import app.frvokabeln.data.QuizEngine
import app.frvokabeln.data.SheetWriter
import app.frvokabeln.data.Translator
import app.frvokabeln.data.VocabDb
import app.frvokabeln.io.Prefs
import app.frvokabeln.ui.SettingsActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.io.FileOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** V4: DeepL als erste Quelle, bisherige Quellen als Ersatz – gegen einen lokalen Schein-Server getestet. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "de-w411dp-h891dp-night-xxhdpi", fontScale = 1.15f)
class V4Test {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var server: FakeServer

    /** Antwortverhalten des Schein-Servers: Liste von HTTP-Codes, die nacheinander geliefert werden (danach 200). */
    private val codes = CopyOnWriteArrayList<Int>()
    private val requests = AtomicInteger()
    private val auth = CopyOnWriteArrayList<String>()
    private val sent = CopyOnWriteArrayList<List<String>>()

    private val fake = mapOf(
        "la maison" to "das Haus",
        "le chien" to "der Hund",
        "léger / légère" to "leicht / gering",
        "la réprimande" to "der Verweis",
        "un arbre" to "ein Baum",
    )

    @Before fun start() {
        QuizEngine.resetForTests()
        app.frvokabeln.data.Curated.setForTests(TestData.CURATED)
        server = FakeServer { path, headers, body ->
            when (path) {
                "/v2/translate" -> {
                    requests.incrementAndGet()
                    auth.add(headers["authorization"].orEmpty())
                    val code = if (codes.isEmpty()) 200 else codes.removeAt(0)
                    if (code == 200) {
                        val j = JSONObject(body)
                        assertEquals("FR", j.getString("source_lang")); assertEquals("DE", j.getString("target_lang"))
                        val t = j.getJSONArray("text")
                        val list = (0 until t.length()).map { t.getString(it) }
                        sent.add(list)
                        200 to JSONObject().put("translations", JSONArray(list.map {
                            JSONObject().put("detected_source_language", "FR").put("text", fake[it] ?: "DE:$it")
                        })).toString()
                    } else code to """{"message":"error $code"}"""
                }
                "/v2/usage" -> if (headers["authorization"] == "DeepL-Auth-Key test-key:fx")
                    200 to """{"character_count":12345,"character_limit":500000}""" else 403 to """{"message":"Forbidden"}"""
                else -> 404 to "{}"
            }
        }
        DeepL.baseOverride = "http://127.0.0.1:${server.port}"
        goOnline()
        assertTrue(DictDb.open(ctx))
        val p = Prefs(ctx)
        p.deeplEnabled = true; p.deeplKey = "test-key:fx"; p.deeplAddDict = false
        p.online = false; p.mlkit = false
    }

    @After fun stop() {
        DeepL.baseOverride = null
        Prefs(ctx).deeplKey = ""
        app.frvokabeln.data.Curated.setForTests(null)
        server.stop()
    }

    private fun goOnline() {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    @Test fun endpointsAndMasking() {
        DeepL.baseOverride = null
        assertEquals("https://api-free.deepl.com", DeepL.base("abc-123:fx"))
        assertEquals("https://api.deepl.com", DeepL.base("abc-123"))
        assertEquals("abcd…:fx", DeepL.mask("abcdefgh-1234:fx"))
        if (BuildConfig.FLAVOR == "github") {
            assertEquals("app_name", "Fr Vokabeln", ctx.getString(R.string.app_name))
            assertEquals("app.frvokabeln", BuildConfig.APPLICATION_ID)
            assertEquals("5.0", BuildConfig.VERSION_NAME)
        }
        assertTrue(ctx.getString(R.string.app_name).isNotBlank())
        assertEquals(5, BuildConfig.VERSION_CODE)
    }

    @Test fun deeplFirstFallbacksOnlyOnFailure() = runBlocking {
        val t = Translator(ctx)
        // 1. DeepL liefert -> nur DeepL, kein Woerterbuch
        val a = t.translate("la maison")
        assertEquals(listOf("das Haus"), a.map { it.text })
        assertTrue(a.all { it.origin == Origin.DEEPL })
        assertEquals("DeepL-Auth-Key test-key:fx", auth.first())
        // 2. Schraegstrich-Varianten werden getrennt
        assertNull(app.frvokabeln.data.Curated.get(ctx, "léger / légère"))
        assertEquals(listOf("leicht", "gering"), t.translate("léger / légère").map { it.text })
        // kuratierte Liste (falls vorhanden) bleibt vor DeepL
        assertTrue(t.translate("pertinent / pertinente").all { it.origin == Origin.CURATED })
        // 3. Option "zusaetzlich Woerterbuch": DeepL zuerst, danach Woerterbuch-Varianten
        Prefs(ctx).deeplAddDict = true
        val b = Translator(ctx).translate("le chien")
        assertEquals("der Hund", b.first().text); assertEquals(Origin.DEEPL, b.first().origin)
        assertTrue(b.drop(1).all { it.origin == Origin.DICT })
        Prefs(ctx).deeplAddDict = false
        // 4. Schluessel ungueltig (403) -> Ersatzquelle Woerterbuch, DeepL danach nicht mehr gefragt
        val t2 = Translator(ctx)
        codes += 403
        val c = t2.translate("la maison")
        assertTrue("Woerterbuch als Ersatz", c.isNotEmpty() && c.all { it.origin == Origin.DICT })
        assertEquals(403, t2.deeplError?.code)
        assertFalse(t2.deeplUsable())
        val before = requests.get()
        t2.translate("le chien")
        assertEquals(before, requests.get())
        // 5. Kontingent erschoepft (456) ebenso
        val t3 = Translator(ctx); codes += 456
        assertTrue(t3.translate("le chien").all { it.origin == Origin.DICT })
        assertEquals(456, t3.deeplError?.code)
        // 6. ohne Schluessel: DeepL uebersprungen
        Prefs(ctx).deeplKey = ""
        val n = requests.get()
        assertTrue(Translator(ctx).translate("la maison").all { it.origin == Origin.DICT })
        assertEquals(n, requests.get())
        // 7. DeepL abgeschaltet: ebenso
        Prefs(ctx).deeplKey = "test-key:fx"; Prefs(ctx).deeplEnabled = false
        assertTrue(Translator(ctx).translate("la maison").all { it.origin == Origin.DICT })
        assertEquals(n, requests.get())
    }

    @Test fun retryOn429AndServerDown() = runBlocking {
        codes += 429
        val r = Translator(ctx).translate("un arbre")
        assertEquals(listOf("ein Baum"), r.map { it.text })
        assertEquals(2, requests.get())
        // Server nicht erreichbar -> Ersatzquellen
        server.stop()
        // sicher nicht erreichbar: freien Port belegen, wieder freigeben und dorthin zeigen
        val closedPort = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
        DeepL.baseOverride = "http://127.0.0.1:$closedPort"
        val t = Translator(ctx)
        val m = t.deeplBatch(listOf("la maison"))
        assertTrue("keine DeepL-Antwort erwartet: $m", m.isEmpty()); assertEquals(-1, t.deeplError?.code)
        val fb = t.translate("la maison")
        assertTrue("Ersatzquelle erwartet: ${fb.map { it.text + "/" + it.origin }}", fb.all { it.origin == Origin.DICT })
    }

    @Test fun batchesOf50InOrder() {
        val t = Translator(ctx)
        val frs = (1..60).map { "mot numéro $it" }
        val m = t.deeplBatch(frs)
        assertEquals(60, m.size)
        assertEquals(2, requests.get())
        assertEquals(listOf(50, 10), sent.map { it.size })
        assertEquals("DE:mot numéro 37", m["mot numéro 37"])
        assertNull(t.deeplError)
    }

    @Test fun usageAndBadKey() {
        val u = DeepL.usage("test-key:fx")
        assertEquals(12345L, u.count); assertEquals(500000L, u.limit)
        val e = runCatching { DeepL.usage("wrong:fx") }.exceptionOrNull()
        assertTrue(e is DeepLException); assertEquals(403, (e as DeepLException).code)
        assertEquals("API-Schlüssel ungültig", e.message)
    }

    private fun xlsx(vararg fr: String) = SheetWriter.write(listOf("Liste" to (listOf(listOf("Français")) + fr.map { listOf(it) })))

    @Test fun importUsesDeeplWithOneBatchAndReports() = runBlocking {
        val db = VocabDb.get(ctx); db.deleteEverything()
        val s = Importer(ctx).run(listOf(InFile("neu.xlsx", null, null, xlsx("la maison", "le chien", "la réprimande")))) { _, _ -> }
        assertEquals(3, s.added); assertEquals(0, s.noTranslation)
        assertEquals("ok:3", s.deepl)
        assertEquals("eine Sammelanfrage für alle neuen Vokabeln", 1, requests.get())
        val v = db.byKey(Norm.frKey("la réprimande"))!!
        assertEquals("der Verweis", db.best(v.id))
        assertEquals(Origin.DEEPL, db.translations(v.id).first().origin)
        // Excel-Spalte B bleibt die beste Uebersetzung, DeepL kommt dahinter
        val s2 = Importer(ctx).run(listOf(InFile("mit_b.xlsx", null, null,
            SheetWriter.write(listOf("Liste" to listOf(listOf("Français"), listOf("un arbre", "der Baum (Excel)"))))))) { _, _ -> }
        assertEquals(1, s2.added)
        val a = db.byKey(Norm.frKey("un arbre"))!!
        val tr = db.translations(a.id)
        assertEquals("der Baum (Excel)", tr.first().text); assertEquals(Origin.EXCEL, tr.first().origin)
        assertTrue(tr.any { it.origin == Origin.DEEPL && it.text == "ein Baum" })
        // DeepL scheitert beim Import -> Woerterbuch, Hinweis in der Zusammenfassung
        codes += 456
        val s3 = Importer(ctx).run(listOf(InFile("x.xlsx", null, null, xlsx("le pont")))) { _, _ -> }
        assertEquals(1, s3.added); assertEquals(0, s3.noTranslation)
        assertTrue(s3.deepl!!.startsWith("err:Kontingent"))
        assertTrue(db.translations(db.byKey(Norm.frKey("le pont"))!!.id).all { it.origin == Origin.DICT })
        // Ohne Schluessel: keine DeepL-Zeile
        Prefs(ctx).deeplKey = ""
        val s4 = Importer(ctx).run(listOf(InFile("y.xlsx", null, null, xlsx("la fenêtre")))) { _, _ -> }
        assertNull(s4.deepl)
    }

    private fun idle() { repeat(4) { Thread.sleep(250); shadowOf(Looper.getMainLooper()).idle() } }

    @Test fun settingsShowDeeplFirst() {
        val set = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        idle()
        val key = set.findViewById<TextInputEditText>(R.id.etDeeplKey)
        assertEquals("test-key:fx", key.text.toString())
        set.findViewById<View>(R.id.btnDeeplCheck).performClick()
        repeat(10) { if (set.findViewById<TextView>(R.id.tvDeeplStatus).text.startsWith("✓")) return@repeat; idle() }
        val st = set.findViewById<TextView>(R.id.tvDeeplStatus).text.toString()
        assertTrue(st, st.startsWith("✓ Schlüssel gültig (Free)") && st.contains("der Verweis"))
        // DeepL steht vor den Ersatzquellen
        val sw = set.findViewById<View>(R.id.swDeepl)
        val dict = set.findViewById<View>(R.id.tvDictInfo)
        val loc = IntArray(2); val loc2 = IntArray(2)
        sw.getLocationInWindow(loc); dict.getLocationInWindow(loc2)
        assertTrue(loc[1] < loc2[1])
        var sv: View? = sw
        while (sv != null && sv !is ScrollView && sv !is androidx.core.widget.NestedScrollView) sv = sv.parent as? View
        sv?.scrollTo(0, (sw.top - 40).coerceAtLeast(0))
        var y = 0; var p: View? = sw
        while (p != null && p !== sv) { y += p.top; p = p.parent as? View }
        sv?.scrollTo(0, (y - 120).coerceAtLeast(0))
        idle()
        val root = set.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File("build/screens").mkdirs()
        FileOutputStream(File("build/screens/40_v4_settings_deepl.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // falscher Schluessel -> rote Meldung
        key.setText("wrong:fx"); idle()
        set.findViewById<View>(R.id.btnDeeplCheck).performClick()
        repeat(10) { if (set.findViewById<TextView>(R.id.tvDeeplStatus).text.startsWith("✗")) return@repeat; idle() }
        assertEquals("✗ API-Schlüssel ungültig", set.findViewById<TextView>(R.id.tvDeeplStatus).text.toString())
    }
}

/** Minimaler HTTP-Server fuer Tests (nur was DeepL.kt benoetigt). */
class FakeServer(private val handler: (String, Map<String, String>, String) -> Pair<Int, String>) {
    private val socket = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort
    @Volatile private var running = true

    init {
        Thread {
            while (running) {
                val c = runCatching { socket.accept() }.getOrNull() ?: break
                Thread { serve(c) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun serve(c: Socket) = c.use {
        val inp = java.io.BufferedInputStream(c.getInputStream())
        fun line(): String {
            val sb = StringBuilder()
            while (true) { val b = inp.read(); if (b < 0 || b == '\n'.code) break; if (b != '\r'.code) sb.append(b.toChar()) }
            return sb.toString()
        }
        val req = line().split(' ')
        val headers = HashMap<String, String>()
        while (true) {
            val l = line(); if (l.isEmpty()) break
            val i = l.indexOf(':'); if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val body = ByteArray(len); var off = 0
        while (off < len) { val n = inp.read(body, off, len - off); if (n < 0) break; off += n }
        val (code, text) = runCatching { handler(req.getOrElse(1) { "/" }, headers, String(body, Charsets.UTF_8)) }
            .getOrElse { 500 to """{"message":"${it.message}"}""" }
        val out = text.toByteArray(Charsets.UTF_8)
        val os = c.getOutputStream()
        os.write("HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray())
        os.write(out); os.flush()
    }

    fun stop() { running = false; runCatching { socket.close() } }
}
