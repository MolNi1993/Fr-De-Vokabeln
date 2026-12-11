package app.frvokabeln.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import app.frvokabeln.R
import app.frvokabeln.data.DictDb
import app.frvokabeln.data.Exporter
import app.frvokabeln.data.ImportSummary
import app.frvokabeln.data.Importer
import app.frvokabeln.data.InFile
import app.frvokabeln.data.OutputManager
import app.frvokabeln.data.QuizEngine
import app.frvokabeln.data.VocabDb
import app.frvokabeln.io.DebugLog
import app.frvokabeln.io.Prefs
import app.frvokabeln.ui.MainActivity

/** Zustand der Hintergrundarbeit, beobachtet von der Oberflaeche. */
data class WorkProgress(val running: Boolean, val title: String, val detail: String, val pct: Int, val summary: ImportSummary? = null, val message: String? = null, val seq: Long = 0)

object WorkState {
    private val _state = MutableStateFlow(WorkProgress(false, "", "", 0))
    val state: StateFlow<WorkProgress> = _state
    private var n = 0L
    fun set(p: WorkProgress) { _state.value = p.copy(seq = ++n) }
}

/**
 * Vordergrunddienst fuer laengere Arbeiten (Einlesen, Uebersetzungen suchen, Ausgabe):
 * laeuft weiter, wenn die App im Hintergrund ist; Fortschritt in der Benachrichtigung.
 */
class WorkService : Service() {
    companion object {
        const val CH_WORK = "work"
        const val CH_QUIZ = "quiz"
        private const val NID = 100
        const val ACTION_IMPORT_DOCS = "import_docs"
        const val ACTION_IMPORT_TREE = "import_tree"
        const val ACTION_TRANSLATE_MISSING = "translate_missing"
        const val ACTION_STOP = "stop"
        const val EXTRA_URIS = "uris"
        const val EXTRA_TREE = "tree"

        fun channels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_WORK, ctx.getString(R.string.ch_work), NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_QUIZ, ctx.getString(R.string.ch_quiz), NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null) })
        }

        fun start(ctx: Context, action: String, uris: List<Uri> = emptyList(), tree: Uri? = null) {
            val i = Intent(ctx, WorkService::class.java).setAction(action)
                .putStringArrayListExtra(EXTRA_URIS, ArrayList(uris.map { it.toString() }))
            tree?.let { i.putExtra(EXTRA_TREE, it.toString()) }
            ctx.startForegroundService(i)
        }

        @Volatile var running = false
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var queue = 0

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notif(title: String, text: String, pct: Int, ongoing: Boolean): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CH_WORK)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .apply { if (ongoing) setProgress(100, pct, pct <= 0) }
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channels(this)
        val action = intent?.action
        if (action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val n = notif(getString(R.string.app_name), getString(R.string.work_starting), 0, true)
        if (Build.VERSION.SDK_INT >= 29) ServiceCompat.startForeground(this, NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NID, n)
        running = true
        queue++
        val uris = intent?.getStringArrayListExtra(EXTRA_URIS)?.map { Uri.parse(it) } ?: emptyList()
        val tree = intent?.getStringExtra(EXTRA_TREE)?.let { Uri.parse(it) }
        scope.launch {
            try {
                work(action, uris, tree)
            } catch (e: Exception) {
                DebugLog.e("Hintergrundarbeit fehlgeschlagen ($action)", e)
                WorkState.set(WorkProgress(false, "", "", 100, message = getString(R.string.work_failed, e.message ?: e.javaClass.simpleName)))
            } finally {
                synchronized(this@WorkService) {
                    queue--
                    if (queue <= 0) { running = false; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                }
            }
        }
        return START_NOT_STICKY
    }

    @Synchronized
    private fun update(title: String, detail: String, pct: Int) {
        WorkState.set(WorkProgress(true, title, detail, pct))
        getSystemService(NotificationManager::class.java).notify(NID, notif(title, detail, pct, true))
    }

    private suspend fun work(action: String?, uris: List<Uri>, tree: Uri?) {
        DictDb.open(this) { pct -> update(getString(R.string.dict_setup), "$pct %", pct) }
        val imp = Importer(this)
        val title = getString(R.string.work_import)
        when (action) {
            ACTION_IMPORT_DOCS, ACTION_IMPORT_TREE -> {
                val files: List<InFile> = when (action) {
                    ACTION_IMPORT_TREE -> {
                        update(title, getString(R.string.work_listing), 0)
                        imp.listTree(tree!!, Prefs(this).subfolders)
                    }
                    else -> uris.map { InFile(imp.nameOf(it), it, null) }
                }
                DebugLog.i("Einlesen gestartet ($action): ${files.size} Dateien: ${files.joinToString { it.name }}")
                if (files.isEmpty()) {
                    WorkState.set(WorkProgress(false, "", "", 100, message = getString(R.string.import_nofiles)))
                    return
                }
                val sum = imp.run(files) { d, p -> update(title, d, p) }
                QuizEngine.get(this).invalidateAll()
                DebugLog.i("Einlesen fertig: $sum")
                WorkState.set(WorkProgress(false, title, "", 100, summary = sum))
                getSystemService(NotificationManager::class.java).notify(NID + 1,
                    notif(getString(R.string.import_done_title), getString(R.string.import_done_short, sum.added, sum.dup, sum.files), 100, false))
            }
            ACTION_TRANSLATE_MISSING -> {
                val db = VocabDb.get(this)
                val ids = (db.withoutTranslation() + db.pending()).map { it.id }
                val (ok, none) = imp.translatePending(ids) { d, t, fr -> update(getString(R.string.work_translate), "$d/$t: $fr", (d * 100) / maxOf(1, t)) }
                QuizEngine.get(this).invalidateAll()
                val d = imp.deeplNote?.let { n ->
                    "\n" + if (n.startsWith("ok:")) getString(R.string.deepl_used, n.removePrefix("ok:").toIntOrNull() ?: 0) else getString(R.string.deepl_failed, n.removePrefix("err:"))
                } ?: ""
                WorkState.set(WorkProgress(false, "", "", 100, message = getString(R.string.translate_done, ok, none) + d))
            }
        }
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }
}

/** Ausgabe des Lernstands (klein, laeuft direkt). */
object ProgressExport {
    fun run(ctx: Context): String {
        val ex = Exporter(ctx)
        val r = OutputManager(ctx).write(ex.progressFileName(), Exporter.XLSX, ex.progressWorkbook(Prefs(ctx).required))
        return r.where
    }
}
