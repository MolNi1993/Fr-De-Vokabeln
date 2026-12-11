package app.frvokabeln.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.frvokabeln.core.KeyWords
import app.frvokabeln.core.Norm
import app.frvokabeln.core.Template

object Origin {
    const val CURATED = 0
    const val EXCEL = 1
    const val DICT = 2
    const val MYMEMORY = 3
    const val MLKIT = 4
    const val USER = 5
    const val DEEPL = 6
}

object TransStatus {
    const val PENDING = 0
    const val OK = 1
    const val NONE = 2
}

data class Vocab(
    val id: Long,
    val fr: String,
    val frKey: String,
    val correct: Int,
    val wrong: Int,
    val learned: Boolean,
    val learnedAt: Long?,
    val createdAt: Long,
    val lastAsked: Long?,
    val due: Long,
    val source: String?,
    val transStatus: Int,
)

data class Trans(val id: Long, val vocabId: Long, val text: String, val origin: Int, val rank: Int) {
    val display: String get() = Template.display(text)
}

data class Source(val id: Long, val name: String, val uri: String?, val importedAt: Long, val rows: Int, val added: Int, val dup: Int)

data class Attempt(val ts: Long, val answer: String, val verdict: Int, val matched: String?)

data class Stats(val active: Int, val learned: Int, val pending: Int, val none: Int, val total: Int)

class VocabDb internal constructor(ctx: Context, name: String = "vocab.db") : SQLiteOpenHelper(ctx.applicationContext, name, null, 2) {
    companion object {
        @Volatile private var inst: VocabDb? = null
        fun get(ctx: Context): VocabDb = inst ?: synchronized(this) { inst ?: VocabDb(ctx).also { inst = it } }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE vocab(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            fr TEXT NOT NULL,
            fr_key TEXT NOT NULL UNIQUE,
            correct INTEGER NOT NULL DEFAULT 0,
            wrong INTEGER NOT NULL DEFAULT 0,
            learned INTEGER NOT NULL DEFAULT 0,
            learned_at INTEGER,
            created_at INTEGER NOT NULL,
            last_asked INTEGER,
            due INTEGER NOT NULL DEFAULT 0,
            source TEXT,
            trans_status INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("""CREATE TABLE trans(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            vocab_id INTEGER NOT NULL,
            text TEXT NOT NULL,
            origin INTEGER NOT NULL,
            rank INTEGER NOT NULL DEFAULT 0,
            UNIQUE(vocab_id, text))""")
        db.execSQL("CREATE INDEX trans_v ON trans(vocab_id)")
        db.execSQL("""CREATE TABLE source(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            name TEXT NOT NULL, uri TEXT, imported_at INTEGER NOT NULL,
            rows INTEGER NOT NULL DEFAULT 0, added INTEGER NOT NULL DEFAULT 0, dup INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE TABLE vocab_source(vocab_id INTEGER NOT NULL, source_id INTEGER NOT NULL, PRIMARY KEY(vocab_id, source_id))")
        db.execSQL("""CREATE TABLE attempt(
            id INTEGER PRIMARY KEY AUTOINCREMENT, vocab_id INTEGER NOT NULL, ts INTEGER NOT NULL,
            answer TEXT NOT NULL, verdict INTEGER NOT NULL, matched TEXT)""")
        db.execSQL("CREATE INDEX attempt_v ON attempt(vocab_id)")
        createDeleted(db)
    }

    /** V2: dauerhaft geloeschte Vokabeln (werden beim erneuten Einlesen nicht wieder aufgenommen). */
    private fun createDeleted(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS deleted(fr_key TEXT PRIMARY KEY, fr TEXT NOT NULL, source TEXT, deleted_at INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createDeleted(db)
    }

    private fun Cursor.vocab() = Vocab(
        getLong(0), getString(1), getString(2), getInt(3), getInt(4), getInt(5) == 1,
        if (isNull(6)) null else getLong(6), getLong(7), if (isNull(8)) null else getLong(8), getLong(9),
        getString(10), getInt(11)
    )

    private val VCOLS = "id, fr, fr_key, correct, wrong, learned, learned_at, created_at, last_asked, due, source, trans_status"

    private fun vocabQuery(where: String, args: Array<String>? = null, order: String = "id", limit: String? = null): List<Vocab> {
        val out = ArrayList<Vocab>()
        readableDatabase.rawQuery("SELECT $VCOLS FROM vocab WHERE $where ORDER BY $order" + (limit?.let { " LIMIT $it" } ?: ""), args).use {
            while (it.moveToNext()) out += it.vocab()
        }
        return out
    }

    fun vocab(id: Long): Vocab? = vocabQuery("id=?", arrayOf(id.toString())).firstOrNull()
    fun byKey(key: String): Vocab? = vocabQuery("fr_key=?", arrayOf(key)).firstOrNull()
    fun active(): List<Vocab> = vocabQuery("learned=0", order = "id")
    fun learned(): List<Vocab> = vocabQuery("learned=1", order = "learned_at DESC")
    fun all(): List<Vocab> = vocabQuery("1=1")
    fun pending(): List<Vocab> = vocabQuery("trans_status=0")
    fun withoutTranslation(): List<Vocab> = vocabQuery("trans_status=2")
    fun bySource(sourceId: Long): List<Vocab> =
        vocabQuery("id IN (SELECT vocab_id FROM vocab_source WHERE source_id=?)", arrayOf(sourceId.toString()))

    /** Naechste faellige Vokabel (mit Uebersetzung, noch nicht gelernt). */
    fun nextDue(excludeId: Long): Vocab? {
        val c = vocabQuery("learned=0 AND trans_status=1 AND id<>?", arrayOf(excludeId.toString()), "due ASC, RANDOM()", "1")
        return c.firstOrNull() ?: vocabQuery("learned=0 AND trans_status=1", null, "due ASC", "1").firstOrNull()
    }

    fun stats(): Stats {
        readableDatabase.rawQuery(
            """SELECT SUM(learned=0 AND trans_status=1), SUM(learned=1), SUM(trans_status=0 AND learned=0),
               SUM(trans_status=2 AND learned=0), COUNT(*) FROM vocab""", null
        ).use {
            it.moveToFirst()
            return Stats(it.getInt(0), it.getInt(1), it.getInt(2), it.getInt(3), it.getInt(4))
        }
    }

    fun insertVocab(fr: String, key: String, source: String?, due: Long): Long {
        val cv = ContentValues().apply {
            put("fr", fr.trim()); put("fr_key", key); put("created_at", System.currentTimeMillis())
            put("due", due); put("source", source); put("trans_status", TransStatus.PENDING)
        }
        return writableDatabase.insertWithOnConflict("vocab", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Loescht eine Vokabel samt Varianten, Versuchen und Lernstand; [remember] = auch kuenftig nicht wieder einlesen. */
    fun deleteVocab(id: Long, remember: Boolean = true) {
        val v = vocab(id)
        writableDatabase.apply {
            beginTransaction()
            try {
                if (remember && v != null) {
                    val cv = ContentValues().apply {
                        put("fr_key", v.frKey); put("fr", v.fr); put("source", v.source); put("deleted_at", System.currentTimeMillis())
                    }
                    insertWithOnConflict("deleted", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
                delete("trans", "vocab_id=?", arrayOf(id.toString()))
                delete("attempt", "vocab_id=?", arrayOf(id.toString()))
                delete("vocab_source", "vocab_id=?", arrayOf(id.toString()))
                delete("vocab", "id=?", arrayOf(id.toString()))
                setTransactionSuccessful()
            } finally {
                endTransaction()
            }
        }
    }

    data class Deleted(val frKey: String, val fr: String, val source: String?, val deletedAt: Long)

    fun isDeleted(key: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM deleted WHERE fr_key=?", arrayOf(key)).use { it.moveToFirst() }

    fun deletedList(): List<Deleted> {
        val out = ArrayList<Deleted>()
        readableDatabase.rawQuery("SELECT fr_key, fr, source, deleted_at FROM deleted ORDER BY deleted_at DESC", null).use {
            while (it.moveToNext()) out += Deleted(it.getString(0), it.getString(1), it.getString(2), it.getLong(3))
        }
        return out
    }

    /** Geloeschte Vokabel wiederherstellen (Uebersetzungen werden neu gesucht). */
    fun restore(d: Deleted, due: Long): Long {
        writableDatabase.delete("deleted", "fr_key=?", arrayOf(d.frKey))
        return insertVocab(d.fr, d.frKey, d.source, due)
    }

    /** Franzoesischen Text aendern. Rueckgabe false, wenn es den Ausdruck schon als andere Vokabel gibt. */
    fun updateFr(id: Long, fr: String, key: String): Boolean {
        val other = byKey(key)
        if (other != null && other.id != id) return false
        writableDatabase.execSQL("UPDATE vocab SET fr=?, fr_key=? WHERE id=?", arrayOf<Any>(fr.trim(), key, id))
        writableDatabase.delete("deleted", "fr_key=?", arrayOf(key))
        return true
    }

    fun setTransStatus(id: Long, st: Int) {
        writableDatabase.execSQL("UPDATE vocab SET trans_status=? WHERE id=?", arrayOf<Any>(st, id))
    }

    fun refreshTransStatus(id: Long) {
        val n = translations(id).size
        setTransStatus(id, if (n > 0) TransStatus.OK else TransStatus.NONE)
    }

    fun translations(vocabId: Long): List<Trans> {
        val out = ArrayList<Trans>()
        readableDatabase.rawQuery("SELECT id, vocab_id, text, origin, rank FROM trans WHERE vocab_id=? ORDER BY rank, id", arrayOf(vocabId.toString())).use {
            while (it.moveToNext()) out += Trans(it.getLong(0), it.getLong(1), it.getString(2), it.getInt(3), it.getInt(4))
        }
        return out
    }

    /** Fuegt eine Uebersetzung hinzu (Duplikate – auch in anderer Schreibweise – werden ignoriert). */
    fun addTranslation(vocabId: Long, text: String, origin: Int, rank: Int): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val key = Norm.tokens(Template.first(t)).joinToString(" ") { it.f }
        if (t.none { it == '{' || it == '(' }) {
            val dup = translations(vocabId).any { Norm.tokens(it.text).joinToString(" ") { x -> x.f } == key && it.text.none { c -> c == '{' || c == '(' } }
            if (dup) return false
        }
        val cv = ContentValues().apply { put("vocab_id", vocabId); put("text", t); put("origin", origin); put("rank", rank) }
        return writableDatabase.insertWithOnConflict("trans", null, cv, SQLiteDatabase.CONFLICT_IGNORE) > 0
    }

    fun replaceTranslations(vocabId: Long, lines: List<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val old = translations(vocabId).associateBy { it.text }
            db.delete("trans", "vocab_id=?", arrayOf(vocabId.toString()))
            lines.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEachIndexed { i, l ->
                val cv = ContentValues().apply {
                    put("vocab_id", vocabId); put("text", l); put("origin", old[l]?.origin ?: Origin.USER); put("rank", i)
                }
                db.insertWithOnConflict("trans", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refreshTransStatus(vocabId)
    }

    fun updateTransText(transId: Long, text: String) {
        writableDatabase.execSQL("UPDATE OR IGNORE trans SET text=? WHERE id=?", arrayOf<Any>(text.trim(), transId))
    }

    /** V3: diese Uebersetzung als beste markieren (steht dann zuerst). */
    fun setBest(vocabId: Long, text: String) {
        val t = text.trim()
        writableDatabase.execSQL("UPDATE trans SET rank=-950 WHERE vocab_id=? AND rank<=-1000 AND text<>?", arrayOf<Any>(vocabId, t))
        writableDatabase.execSQL("UPDATE trans SET rank=-1000 WHERE vocab_id=? AND text=?", arrayOf<Any>(vocabId, t))
    }

    /** Beste Uebersetzung (erste nach Rang) – ohne Schluesselwort-Klammern. */
    fun best(vocabId: Long): String? = translations(vocabId).firstOrNull()?.let { KeyWords.strip(Template.first(it.text)) }

    fun maxRank(vocabId: Long): Int =
        readableDatabase.rawQuery("SELECT COALESCE(MAX(rank), -1) FROM trans WHERE vocab_id=?", arrayOf(vocabId.toString())).use { it.moveToFirst(); it.getInt(0) }

    // ---------------------------------------------------------------- Quellen
    fun insertSource(name: String, uri: String?): Long {
        val cv = ContentValues().apply { put("name", name); put("uri", uri); put("imported_at", System.currentTimeMillis()) }
        return writableDatabase.insert("source", null, cv)
    }

    fun updateSource(id: Long, rows: Int, added: Int, dup: Int) {
        writableDatabase.execSQL("UPDATE source SET rows=?, added=?, dup=? WHERE id=?", arrayOf<Any>(rows, added, dup, id))
    }

    fun link(vocabId: Long, sourceId: Long) {
        writableDatabase.execSQL("INSERT OR IGNORE INTO vocab_source(vocab_id, source_id) VALUES(?,?)", arrayOf<Any>(vocabId, sourceId))
    }

    fun sources(): List<Source> {
        val out = ArrayList<Source>()
        readableDatabase.rawQuery("SELECT id, name, uri, imported_at, rows, added, dup FROM source ORDER BY imported_at DESC", null).use {
            while (it.moveToNext()) out += Source(it.getLong(0), it.getString(1), it.getString(2), it.getLong(3), it.getInt(4), it.getInt(5), it.getInt(6))
        }
        return out
    }

    fun source(id: Long): Source? = sources().firstOrNull { it.id == id }

    // ---------------------------------------------------------------- Lernstand
    fun recordAttempt(vocabId: Long, answer: String, verdict: Int, matched: String?): Long {
        val cv = ContentValues().apply {
            put("vocab_id", vocabId); put("ts", System.currentTimeMillis()); put("answer", answer); put("verdict", verdict); put("matched", matched)
        }
        return writableDatabase.insert("attempt", null, cv)
    }

    fun updateAttemptVerdict(attemptId: Long, verdict: Int) {
        writableDatabase.execSQL("UPDATE attempt SET verdict=? WHERE id=?", arrayOf<Any>(verdict, attemptId))
    }

    fun attempts(vocabId: Long, limit: Int = 30): List<Attempt> {
        val out = ArrayList<Attempt>()
        readableDatabase.rawQuery("SELECT ts, answer, verdict, matched FROM attempt WHERE vocab_id=? ORDER BY ts DESC LIMIT $limit", arrayOf(vocabId.toString())).use {
            while (it.moveToNext()) out += Attempt(it.getLong(0), it.getString(1), it.getInt(2), it.getString(3))
        }
        return out
    }

    fun updateProgress(id: Long, correct: Int, wrong: Int, learned: Boolean, due: Long) {
        writableDatabase.execSQL(
            "UPDATE vocab SET correct=?, wrong=?, learned=?, learned_at=CASE WHEN ?=1 THEN COALESCE(learned_at, ?) ELSE NULL END, last_asked=?, due=? WHERE id=?",
            arrayOf<Any>(correct, wrong, if (learned) 1 else 0, if (learned) 1 else 0, System.currentTimeMillis(), System.currentTimeMillis(), due, id)
        )
    }

    fun setDue(id: Long, due: Long) = writableDatabase.execSQL("UPDATE vocab SET due=? WHERE id=?", arrayOf<Any>(due, id))

    fun resetProgress(id: Long, due: Long) {
        writableDatabase.execSQL("UPDATE vocab SET correct=0, wrong=0, learned=0, learned_at=NULL, due=? WHERE id=?", arrayOf<Any>(due, id))
    }

    fun resetAllProgress() {
        writableDatabase.apply {
            execSQL("UPDATE vocab SET correct=0, wrong=0, learned=0, learned_at=NULL, last_asked=NULL, due=ABS(RANDOM() % 1000)")
            execSQL("DELETE FROM attempt")
        }
    }

    fun deleteEverything() {
        writableDatabase.apply {
            execSQL("DELETE FROM attempt"); execSQL("DELETE FROM vocab_source"); execSQL("DELETE FROM trans")
            execSQL("DELETE FROM vocab"); execSQL("DELETE FROM source"); execSQL("DELETE FROM deleted")
        }
    }
}
