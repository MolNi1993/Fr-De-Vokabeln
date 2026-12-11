package app.frvokabeln.service

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import app.frvokabeln.R
import app.frvokabeln.core.Template
import app.frvokabeln.core.Verdict
import app.frvokabeln.data.DictDb
import app.frvokabeln.data.QuizEngine
import app.frvokabeln.data.VocabDb
import app.frvokabeln.io.DebugLog
import app.frvokabeln.io.Prefs
import app.frvokabeln.ui.MainActivity

/**
 * Lernen im Hintergrund: Die aktuelle Vokabel erscheint als Benachrichtigung mit Antwortfeld.
 * Die Antwort wird im Hintergrund geprueft, danach kommt die naechste Vokabel.
 */
object QuizNotifier {
    const val NID = 102
    const val KEY_ANSWER = "answer"
    const val ACTION_ANSWER = "app.frvokabeln.ANSWER"
    const val ACTION_DONTKNOW = "app.frvokabeln.DONTKNOW"
    const val ACTION_OFF = "app.frvokabeln.QUIZ_OFF"

    fun allowed(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun cancel(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(NID)

    fun post(ctx: Context, feedback: String? = null) {
        if (!Prefs(ctx).notifQuiz || !allowed(ctx)) return
        WorkService.channels(ctx)
        val v = QuizEngine.get(ctx).current()
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (v == null) {
            if (feedback != null) nm.notify(NID, base(ctx).setContentTitle(feedback).setContentText(ctx.getString(R.string.quiz_all_done)).build())
            else nm.cancel(NID)
            return
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val ri = RemoteInput.Builder(KEY_ANSWER).setLabel(ctx.getString(R.string.answer_hint)).build()
        val answerPi = PendingIntent.getBroadcast(ctx, 1, Intent(ctx, QuizReceiver::class.java).setAction(ACTION_ANSWER).putExtra("id", v.id), flags)
        val dkPi = PendingIntent.getBroadcast(ctx, 2, Intent(ctx, QuizReceiver::class.java).setAction(ACTION_DONTKNOW).putExtra("id", v.id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val offPi = PendingIntent.getBroadcast(ctx, 3, Intent(ctx, QuizReceiver::class.java).setAction(ACTION_OFF), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val req = Prefs(ctx).required
        val text = (feedback?.let { "$it\n\n" } ?: "") + ctx.getString(R.string.quiz_translate) + "\n" + v.fr + "   (${v.correct}/$req)"
        val n = base(ctx)
            .setContentTitle(v.fr)
            .setContentText(feedback ?: ctx.getString(R.string.quiz_translate))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .addAction(NotificationCompat.Action.Builder(R.drawable.ic_notif, ctx.getString(R.string.answer), answerPi).addRemoteInput(ri).setAllowGeneratedReplies(false).build())
            .addAction(0, ctx.getString(R.string.dont_know), dkPi)
            .addAction(0, ctx.getString(R.string.quiz_notif_off), offPi)
            .build()
        nm.notify(NID, n)
    }

    private fun base(ctx: Context) = NotificationCompat.Builder(ctx, WorkService.CH_QUIZ)
        .setSmallIcon(R.drawable.ic_notif)
        .setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE))
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
}

class QuizReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ctx = context.applicationContext
        DebugLog.init(ctx)
        if (intent.action == QuizNotifier.ACTION_OFF) {
            Prefs(ctx).notifQuiz = false
            QuizNotifier.cancel(ctx)
            DebugLog.i("Abfrage per Benachrichtigung ausgeschaltet")
            return
        }
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                DictDb.open(ctx)
                val engine = QuizEngine.get(ctx)
                val id = intent.getLongExtra("id", -1)
                val v = VocabDb.get(ctx).vocab(id)
                if (v == null) { QuizNotifier.post(ctx); return@launch }
                val feedback = if (intent.action == QuizNotifier.ACTION_DONTKNOW) {
                    val o = engine.dontKnow(v)
                    ctx.getString(R.string.notif_solution, v.fr, o.result.matched ?: "")
                } else {
                    val ans = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(QuizNotifier.KEY_ANSWER)?.toString().orEmpty()
                    val o = engine.check(v, ans)
                    val req = Prefs(ctx).required
                    when (o.result.verdict) {
                        Verdict.CORRECT -> ctx.getString(R.string.notif_correct, ans, o.correctNow, req)
                        Verdict.CORRECT_WITH_NOTES -> ctx.getString(R.string.notif_correct_notes, ans, o.result.matched ?: "", o.correctNow, req)
                        Verdict.WRONG -> ctx.getString(R.string.notif_wrong, ans, o.result.matched?.let { Template.display(it) } ?: "")
                    } + if (o.learnedNow) " " + ctx.getString(R.string.learned_now) else ""
                }
                engine.next(v.id)
                QuizNotifier.post(ctx, feedback)
            } catch (e: Exception) {
                DebugLog.e("Antwort aus Benachrichtigung fehlgeschlagen", e)
            } finally {
                pending.finish()
            }
        }
    }
}
