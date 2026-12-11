package app.frvokabeln.ui

import android.content.DialogInterface
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.frvokabeln.R
import app.frvokabeln.core.Norm
import app.frvokabeln.data.AttemptVerdict
import app.frvokabeln.data.DictDb
import app.frvokabeln.data.Exporter
import app.frvokabeln.data.QuizEngine
import app.frvokabeln.data.Translator
import app.frvokabeln.data.VocabDb
import app.frvokabeln.data.Vocab
import app.frvokabeln.databinding.DialogEditBinding
import app.frvokabeln.io.DebugLog
import app.frvokabeln.io.Prefs
import java.text.DateFormat
import java.util.Date

/**
 * V2: Vokabel bearbeiten (franzoesischen Text kuerzen/erweitern, Uebersetzungen aendern) und dauerhaft loeschen.
 * Wird von der Abfrage (Hauptansicht) und der Vokabelliste benutzt.
 */
object VocabEditor {
    enum class Result { EDITED, DELETED, PROGRESS }

    /** Rueckfrage und dauerhaftes Loeschen. */
    fun confirmDelete(a: AppCompatActivity, v: Vocab, onDone: () -> Unit) {
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.delete_title)
            .setMessage(a.getString(R.string.delete_q_perm, v.fr))
            .setPositiveButton(R.string.delete_item) { _, _ ->
                a.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        VocabDb.get(a).deleteVocab(v.id, remember = true)
                        QuizEngine.get(a).invalidate(v.id)
                        val p = Prefs(a); if (p.currentId == v.id) p.currentId = -1
                    }
                    DebugLog.i("Dauerhaft gelöscht: #${v.id} \"${v.fr}\"")
                    Toast.makeText(a, a.getString(R.string.deleted_done, v.fr), Toast.LENGTH_SHORT).show()
                    onDone()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun show(a: AppCompatActivity, v: Vocab, onDone: (Result) -> Unit) {
        val db = VocabDb.get(a)
        val prefs = Prefs(a)
        val eb = DialogEditBinding.inflate(a.layoutInflater)
        a.lifecycleScope.launch {
            val (tr, att) = withContext(Dispatchers.IO) { db.translations(v.id) to db.attempts(v.id, 12) }
            eb.etFr.setText(v.fr)
            eb.etTrans.setText(tr.joinToString("\n") { it.text })
            eb.tvInfo.text = a.getString(R.string.edit_info, v.source ?: "–",
                tr.map { Exporter.originName(it.origin) }.distinct().joinToString(", ").ifEmpty { "–" })
            val df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            eb.tvAttempts.text = if (att.isEmpty()) a.getString(R.string.no_attempts) else a.getString(R.string.attempts_title) + "\n" + att.joinToString("\n") {
                val mark = when (it.verdict) {
                    AttemptVerdict.CORRECT -> "✓"; AttemptVerdict.CORRECT_NOTES -> "✓*"; AttemptVerdict.OVERRIDDEN -> "✓(!)"
                    AttemptVerdict.DONT_KNOW -> "?"; else -> "✗"
                }
                "$mark ${df.format(Date(it.ts))}  ${it.answer.ifEmpty { "–" }}"
            }
            eb.btnLearned.text = a.getString(if (v.learned) R.string.relearn else R.string.mark_learned)
            val dlg: AlertDialog = MaterialAlertDialogBuilder(a)
                .setTitle(R.string.edit_title)
                .setView(eb.root)
                .setPositiveButton(R.string.save, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create()
            dlg.setOnShowListener {
                dlg.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { save(a, v, eb, dlg, onDone) }
            }
            dlg.show()

            eb.btnKeywords.setOnClickListener {
                val lines = eb.etTrans.text?.toString()?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
                KeyWordDialog.show(a, lines) { out -> eb.etTrans.setText(out.joinToString("\n")) }
            }
            eb.btnRetranslate.setOnClickListener {
                val fr = eb.etFr.text?.toString()?.trim().orEmpty()
                if (fr.isEmpty()) { eb.tilFr.error = a.getString(R.string.fr_empty); return@setOnClickListener }
                eb.btnRetranslate.isEnabled = false
                eb.btnRetranslate.text = a.getString(R.string.work_translate) + " …"
                a.lifecycleScope.launch {
                    val found = withContext(Dispatchers.IO) {
                        DictDb.open(a)
                        val t = Translator(a)
                        try { runCatching { t.translate(fr) }.getOrElse { DebugLog.e("Neu übersetzen", it); emptyList() } } finally { t.close() }
                    }
                    eb.btnRetranslate.isEnabled = true
                    eb.btnRetranslate.setText(R.string.retranslate)
                    if (found.isEmpty()) Toast.makeText(a, R.string.retranslate_none, Toast.LENGTH_LONG).show()
                    else {
                        eb.etTrans.setText(found.joinToString("\n") { it.text })
                        Toast.makeText(a, a.getString(R.string.retranslate_done, found.size), Toast.LENGTH_SHORT).show()
                    }
                    DebugLog.i("Neu übersetzt (Bearbeiten): \"$fr\" -> ${found.size}")
                }
            }
            eb.btnLearned.setOnClickListener {
                a.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        if (v.learned) db.resetProgress(v.id, prefs.seq) else db.updateProgress(v.id, maxOf(v.correct, prefs.required), v.wrong, true, prefs.seq)
                    }
                    DebugLog.i("#${v.id} \"${v.fr}\": ${if (v.learned) "wieder lernen" else "als gelernt markiert"}")
                    dlg.dismiss(); onDone(Result.PROGRESS)
                }
            }
            eb.btnResetItem.setOnClickListener {
                a.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { db.resetProgress(v.id, prefs.seq) }
                    dlg.dismiss(); onDone(Result.PROGRESS)
                }
            }
            eb.btnDelete.setOnClickListener {
                confirmDelete(a, v) { dlg.dismiss(); onDone(Result.DELETED) }
            }
        }
    }

    private fun save(a: AppCompatActivity, v: Vocab, eb: DialogEditBinding, dlg: AlertDialog, onDone: (Result) -> Unit) {
        val fr = eb.etFr.text?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (fr.isEmpty()) { eb.tilFr.error = a.getString(R.string.fr_empty); return }
        val lines = eb.etTrans.text?.toString()?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        val db = VocabDb.get(a)
        a.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val key = Norm.frKey(fr)
                if (fr != v.fr || key != v.frKey) {
                    if (!db.updateFr(v.id, fr, key)) return@withContext false
                }
                db.replaceTranslations(v.id, lines)
                QuizEngine.get(a).invalidate(v.id)
                true
            }
            if (!ok) { eb.tilFr.error = a.getString(R.string.fr_exists); return@launch }
            DebugLog.i("Bearbeitet: #${v.id} \"${v.fr}\" -> \"$fr\"; ${lines.size} Übersetzungszeilen")
            Toast.makeText(a, R.string.edited, Toast.LENGTH_SHORT).show()
            dlg.dismiss()
            onDone(Result.EDITED)
        }
    }
}
