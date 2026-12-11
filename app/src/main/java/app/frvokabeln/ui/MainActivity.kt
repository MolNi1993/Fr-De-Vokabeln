package app.frvokabeln.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.frvokabeln.BuildConfig
import app.frvokabeln.R
import app.frvokabeln.core.KeyWords
import app.frvokabeln.core.Template
import app.frvokabeln.core.Verdict
import app.frvokabeln.data.DictDb
import app.frvokabeln.data.ImportSummary
import app.frvokabeln.data.Outcome
import app.frvokabeln.data.QuizEngine
import app.frvokabeln.data.VocabDb
import app.frvokabeln.data.Vocab
import app.frvokabeln.databinding.ActivityMainBinding
import app.frvokabeln.io.DebugLog
import app.frvokabeln.io.Prefs
import app.frvokabeln.service.ProgressExport
import app.frvokabeln.service.QuizNotifier
import app.frvokabeln.service.WorkService
import app.frvokabeln.service.WorkState
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding
    private lateinit var prefs: Prefs
    private lateinit var db: VocabDb
    private lateinit var engine: QuizEngine
    private var current: Vocab? = null
    private var outcome: Outcome? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var exiting = false
    private var lastWorkSeq = -1L
    private var altExpanded = false
    private lateinit var voice: VoiceInput
    private var voiceHyps: List<String>? = null

    private val mimeTypes = arrayOf(
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-excel.sheet.macroEnabled.12",
        "application/vnd.ms-excel", "text/csv", "text/comma-separated-values", "text/plain",
        "text/tab-separated-values", "application/octet-stream"
    )

    private val pickOne = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let { startImportDocs(listOf(it)) } }
    private val pickMany = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> if (l.isNotEmpty()) startImportDocs(l) }
    private val pickTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> u?.let { startImportTree(it) } }
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> DebugLog.i("Benachrichtigungen erlaubt: $ok") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        prefs = Prefs(this); db = VocabDb.get(this); engine = QuizEngine.get(this)
        supportActionBar?.title = getString(R.string.app_name)
        DebugLog.i("Hauptansicht geöffnet")

        b.btnCheck.setOnClickListener { checkTyped() }
        b.etAnswer.setOnEditorActionListener { _, id, ev ->
            if (id == EditorInfo.IME_ACTION_DONE || (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) {
                if (outcome != null) nextItem() else checkTyped(); true
            } else false
        }
        b.btnDontKnow.setOnClickListener { dontKnow() }
        b.btnSkip.setOnClickListener { current?.let { engine.skip(it); nextItem() } }
        b.btnNext.setOnClickListener { nextItem() }
        b.btnOverride.setOnClickListener { overrideAnswer() }
        b.btnSpeak.setOnClickListener { speak() }
        b.btnEdit.setOnClickListener { editCurrent() }
        b.tvBest.setOnClickListener { markKeywords() }
        voice = VoiceInput(this,
            onListening = { on ->
                b.tilAnswer.setEndIconTintList(android.content.res.ColorStateList.valueOf(
                    if (on) ContextCompat.getColor(this, R.color.bad)
                    else com.google.android.material.color.MaterialColors.getColor(b.tilAnswer, androidx.appcompat.R.attr.colorPrimary)))
                b.tilAnswer.helperText = if (on) getString(R.string.voice_listening) else null
            },
            onPartial = { t -> if (outcome == null) b.etAnswer.setText(t) },
            onResult = { list ->
                if (outcome == null && current != null) {
                    b.etAnswer.setText(list.first()); b.etAnswer.setSelection(b.etAnswer.text?.length ?: 0)
                    voiceHyps = list
                    if (prefs.voiceAuto) submit(list, voice = true)
                }
            },
            onError = { msg -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() })
        b.tilAnswer.setEndIconOnClickListener { if (outcome == null && current != null) voice.toggle() }
        b.btnDelete.setOnClickListener { deleteCurrent() }
        b.tvAlternatives.setOnClickListener { altExpanded = !altExpanded; outcome?.let { showAlternatives(it.vocab) } }
        b.btnImport.setOnClickListener { importDialog() }
        b.btnEmptyImport.setOnClickListener { importDialog() }
        b.btnList.setOnClickListener { startActivity(Intent(this, ListActivity::class.java)) }
        b.btnHistory.setOnClickListener { startActivity(Intent(this, ListActivity::class.java).putExtra(ListActivity.EXTRA_TAB, 1)) }
        b.btnReset.setOnClickListener { resetDialog() }
        b.btnExit.setOnClickListener { exitApp() }

        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WorkState.state.collect { st -> onWork(st) }
            }
        }
        lifecycleScope.launch(Dispatchers.IO) {
            if (!DictDb.ready) {
                withContext(Dispatchers.Main) { showWork(true, getString(R.string.dict_setup), "", 0) }
                DictDb.open(this@MainActivity) { pct -> runOnUiThread { showWork(true, getString(R.string.dict_setup), "$pct %", pct) } }
                withContext(Dispatchers.Main) { if (!WorkService.running) showWork(false, "", "", 0) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        QuizNotifier.cancel(this)
        applyInputType()
        refresh(keepResult = true)
    }

    override fun onPause() {
        super.onPause()
        if (voice.listening) voice.stop()
        if (outcome == null) prefs.draftAnswer = b.etAnswer.text?.toString() ?: ""
    }

    override fun onStop() {
        super.onStop()
        if (!exiting && !isChangingConfigurations && prefs.notifQuiz) {
            lifecycleScope.launch(Dispatchers.IO) { QuizNotifier.post(applicationContext) }
        }
    }

    override fun onDestroy() {
        tts?.shutdown()
        voice.destroy()
        super.onDestroy()
    }

    private fun applyInputType() {
        val base = InputType.TYPE_CLASS_TEXT
        b.etAnswer.inputType = if (prefs.noAutocorrect) base or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS else base or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
    }

    // ------------------------------------------------------------------ Anzeige
    private fun refresh(keepResult: Boolean = false) {
        lifecycleScope.launch {
            val (st, v) = withContext(Dispatchers.IO) {
                val s = db.stats()
                val cur = if (keepResult && outcome != null) outcome!!.vocab else engine.current()
                s to cur
            }
            val total = st.total
            b.tvStats.text = getString(R.string.stats_line, st.active, st.learned, total) +
                (if (st.none > 0) " · " + getString(R.string.stats_none, st.none) else "") +
                (if (st.pending > 0) " · " + getString(R.string.stats_pending, st.pending) else "")
            b.pbLearned.progress = if (total > 0) (st.learned * 100) / total else 0
            b.cardEmpty.visibility = if (total == 0) View.VISIBLE else View.GONE
            if (total > 0 && v == null && st.active == 0 && st.pending == 0) {
                b.tvEmpty.text = if (st.none > 0) getString(R.string.all_done_none, st.none) else getString(R.string.all_done)
                b.cardEmpty.visibility = View.VISIBLE
            } else if (total == 0) b.tvEmpty.setText(R.string.empty_text)
            if (outcome != null && keepResult) return@launch
            showQuestion(v)
        }
    }

    private fun showQuestion(v: Vocab?) {
        current = v; outcome = null; altExpanded = false; voiceHyps = null
        b.cardResult.visibility = View.GONE
        b.cardQuiz.visibility = if (v == null) View.GONE else View.VISIBLE
        if (v == null) return
        b.tvFrench.text = v.fr
        b.tvSource.text = getString(R.string.from_source, v.source ?: "–")
        b.tvDots.text = dots(v.correct)
        b.etAnswer.isEnabled = true
        b.etAnswer.setText(prefs.draftAnswer)
        b.etAnswer.setSelection(b.etAnswer.text?.length ?: 0)
        b.btnCheck.isEnabled = true; b.btnDontKnow.isEnabled = true; b.btnSkip.isEnabled = true
        b.tvKeyHint.visibility = View.GONE
        lifecycleScope.launch {
            val keys = withContext(Dispatchers.Default) { engine.compiled(v).hasKeys }
            if (current?.id == v.id) b.tvKeyHint.visibility = if (keys) View.VISIBLE else View.GONE
        }
        b.etAnswer.requestFocus()
        if (prefs.ttsAuto) speak()
    }

    private fun dots(correct: Int): String {
        val req = prefs.required
        val c = correct.coerceAtMost(req)
        return "●".repeat(c) + "○".repeat(req - c) + "   " + getString(R.string.correct_of, c, req)
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(b.etAnswer.windowToken, 0)
    }

    /** Pruefen-Knopf: stammt der Text unveraendert aus der Spracheingabe, gelten deren Hypothesen. */
    private fun checkTyped() {
        val h = voiceHyps
        if (h != null && h.isNotEmpty() && b.etAnswer.text?.toString()?.trim() == h.first().trim()) submit(h, voice = true) else submit()
    }

    private fun submit(hypotheses: List<String> = emptyList(), voice: Boolean = false) {
        val v = current ?: return
        val ans = b.etAnswer.text?.toString()?.trim().orEmpty()
        if (ans.isEmpty()) { b.tilAnswer.error = getString(R.string.answer_empty); return }
        b.tilAnswer.error = null
        b.btnCheck.isEnabled = false
        lifecycleScope.launch {
            val o = withContext(Dispatchers.Default) { engine.check(v, ans, hypotheses, voice) }
            prefs.draftAnswer = ""
            if (o.answer != ans) b.etAnswer.setText(o.answer)
            showOutcome(o)
        }
    }

    private fun dontKnow() {
        val v = current ?: return
        lifecycleScope.launch {
            val o = withContext(Dispatchers.Default) { engine.dontKnow(v) }
            showOutcome(o)
        }
    }

    private fun overrideAnswer() {
        val o = outcome ?: return
        lifecycleScope.launch {
            val n = withContext(Dispatchers.IO) { engine.override(o) }
            showOutcome(n, overridden = true)
            Toast.makeText(this@MainActivity, getString(R.string.override_saved, o.answer), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showOutcome(o: Outcome, overridden: Boolean = false) {
        outcome = o
        hideKeyboard()
        b.etAnswer.isEnabled = false
        b.btnCheck.isEnabled = false; b.btnDontKnow.isEnabled = false; b.btnSkip.isEnabled = false
        b.cardResult.visibility = View.VISIBLE
        val req = prefs.required
        val (txt, color, bg) = when {
            overridden -> Triple(getString(R.string.verdict_overridden), R.color.ok, R.color.card_ok)
            o.result.verdict == Verdict.CORRECT -> Triple(getString(R.string.verdict_correct), R.color.ok, R.color.card_ok)
            o.result.verdict == Verdict.CORRECT_WITH_NOTES -> Triple(getString(R.string.verdict_notes), R.color.note, R.color.card_note)
            o.answer.isEmpty() -> Triple(getString(R.string.verdict_dontknow), R.color.bad, R.color.card_bad)
            else -> Triple(getString(R.string.verdict_wrong), R.color.bad, R.color.card_bad)
        }
        b.tvVerdict.text = txt + if (o.learnedNow) "\n" + getString(R.string.learned_now) else ""
        b.tvVerdict.setTextColor(ContextCompat.getColor(this, color))
        b.cardResult.setCardBackgroundColor(ContextCompat.getColor(this, bg))
        b.tvDots.text = dots(o.correctNow)
        val notes = if (overridden) emptyList() else o.result.notes
        b.tvNotes.visibility = if (notes.isEmpty()) View.GONE else View.VISIBLE
        b.tvNotes.text = ResultRenderer.notes(this, notes)
        lifecycleScope.launch {
            val tr = withContext(Dispatchers.IO) { db.translations(o.vocab.id) }
            val bestRaw = tr.firstOrNull()?.let { Template.first(it.text) } ?: "–"
            val best = KeyWords.strip(bestRaw)
            b.tvBest.text = KeyWordDialog.styled(bestRaw, ContextCompat.getColor(this@MainActivity, R.color.note))
            b.tvBestLabel.text = getString(R.string.best_translation) + "  ·  " + getString(R.string.best_tap_hint)
            val matched = o.result.matched
            val sol = when {
                overridden -> null
                o.result.verdict == Verdict.WRONG ->
                    if (matched != null && o.answer.isNotEmpty() && KeyWords.strip(matched) != best) getString(R.string.closest, KeyWords.strip(matched)) else null
                o.result.byKeys && matched != null -> getString(R.string.recognized_by_keys, matched)
                matched != null && KeyWords.strip(matched) != best -> getString(R.string.your_answer_matches, matched)
                else -> null
            }
            b.tvSolution.visibility = if (sol == null) View.GONE else View.VISIBLE
            b.tvSolution.text = sol ?: ""
            showAlternatives(o.vocab, tr.map { it.display })
        }
        b.btnOverride.visibility = if (o.result.verdict == Verdict.WRONG && o.answer.isNotEmpty() && !overridden) View.VISIBLE else View.GONE
        b.btnNext.requestFocus()
        b.scroll.post { b.scroll.smoothScrollTo(0, b.cardResult.top) }
        refreshStatsOnly()
    }

    private fun showAlternatives(v: Vocab, list: List<String>? = null) {
        lifecycleScope.launch {
            val all = list ?: withContext(Dispatchers.IO) { db.translations(v.id).map { it.display } }
            val shown = if (altExpanded) all else all.take(8)
            val sb = android.text.SpannableStringBuilder(getString(R.string.alternatives, ""))
            shown.forEachIndexed { i, t -> if (i > 0) sb.append(" · "); sb.append(KeyWordDialog.styled(t)) }
            if (!altExpanded && all.size > 8) sb.append("  ").append(getString(R.string.show_all, all.size))
            b.tvAlternatives.text = sb
        }
    }

    /** V3: Schluesselwoerter der Uebersetzungen markieren (Antippen der besten Uebersetzung). */
    private fun markKeywords() {
        val v = outcome?.vocab ?: current ?: return
        lifecycleScope.launch {
            val tr = withContext(Dispatchers.IO) { db.translations(v.id) }
            KeyWordDialog.show(this@MainActivity, tr.map { it.text }) { lines ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        tr.forEachIndexed { i, t -> if (lines[i] != t.text) db.updateTransText(t.id, lines[i]) }
                        engine.invalidate(v.id)
                    }
                    DebugLog.i("Schlüsselwörter gesetzt: #${v.id} \"${v.fr}\" -> ${lines.filter { KeyWords.has(it) }}")
                    Toast.makeText(this@MainActivity, R.string.keywords_saved, Toast.LENGTH_SHORT).show()
                    outcome?.let { o -> showOutcomeTexts(o) }
                }
            }
        }
    }

    private fun showOutcomeTexts(o: Outcome) {
        lifecycleScope.launch {
            val tr = withContext(Dispatchers.IO) { db.translations(o.vocab.id) }
            val bestRaw = tr.firstOrNull()?.let { Template.first(it.text) } ?: "–"
            b.tvBest.text = KeyWordDialog.styled(bestRaw, ContextCompat.getColor(this@MainActivity, R.color.note))
            showAlternatives(o.vocab, tr.map { it.display })
        }
    }

    private fun refreshStatsOnly() {
        lifecycleScope.launch {
            val st = withContext(Dispatchers.IO) { db.stats() }
            b.tvStats.text = getString(R.string.stats_line, st.active, st.learned, st.total) +
                (if (st.none > 0) " · " + getString(R.string.stats_none, st.none) else "")
            b.pbLearned.progress = if (st.total > 0) (st.learned * 100) / st.total else 0
        }
    }

    private fun nextItem() {
        val after = current?.id ?: -1
        prefs.draftAnswer = ""
        b.etAnswer.setText("")
        lifecycleScope.launch {
            val v = withContext(Dispatchers.IO) { engine.next(after) }
            showQuestion(v)
            refresh(keepResult = false)
            if (v != null) b.etAnswer.post {
                b.etAnswer.requestFocus()
                getSystemService(InputMethodManager::class.java)?.showSoftInput(b.etAnswer, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun speak() {
        val text = current?.fr ?: return
        if (tts == null) {
            tts = TextToSpeech(this) { st ->
                ttsReady = st == TextToSpeech.SUCCESS
                if (ttsReady) { tts?.language = Locale.FRENCH; tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "fr") }
                else Toast.makeText(this, R.string.tts_unavailable, Toast.LENGTH_SHORT).show()
            }
        } else if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "fr")
    }

    // ------------------------------------------------------------------ V2: Bearbeiten / Loeschen
    private fun editCurrent() {
        val v = outcome?.vocab ?: current ?: return
        lifecycleScope.launch {
            val fresh = withContext(Dispatchers.IO) { db.vocab(v.id) } ?: return@launch
            VocabEditor.show(this@MainActivity, fresh) { r ->
                when (r) {
                    VocabEditor.Result.DELETED -> { outcome = null; nextItem() }
                    VocabEditor.Result.PROGRESS -> { outcome = null; prefs.currentId = -1; refresh() }
                    VocabEditor.Result.EDITED -> lifecycleScope.launch {
                        val upd = withContext(Dispatchers.IO) { db.vocab(v.id) } ?: return@launch
                        b.tvFrench.text = upd.fr
                        current = upd
                        outcome?.let { o -> outcome = o.copy(vocab = upd); showAlternatives(upd) }
                    }
                }
            }
        }
    }

    private fun deleteCurrent() {
        val v = outcome?.vocab ?: current ?: return
        VocabEditor.confirmDelete(this, v) {
            outcome = null
            current = null
            prefs.draftAnswer = ""
            nextItem()
        }
    }

    // ------------------------------------------------------------------ Einlesen
    private fun importDialog() {
        val items = arrayOf(getString(R.string.import_single), getString(R.string.import_multi), getString(R.string.import_folder))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.import_title)
            .setItems(items) { _, w ->
                when (w) {
                    0 -> pickOne.launch(mimeTypes)
                    1 -> { Toast.makeText(this, R.string.import_multi_hint, Toast.LENGTH_LONG).show(); pickMany.launch(mimeTypes) }
                    2 -> pickTree.launch(prefs.lastInputTree?.let { Uri.parse(it) })
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        Toast.makeText(this, R.string.import_adds, Toast.LENGTH_SHORT).show()
    }

    private fun startImportDocs(uris: List<Uri>) {
        for (u in uris) runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        prefs.lastInputDoc = uris.first().toString(); prefs.lastInputTree = null
        DebugLog.i("Dateiauswahl: ${uris.size} Datei(en): ${uris.joinToString()}")
        WorkService.start(this, WorkService.ACTION_IMPORT_DOCS, uris)
    }

    private fun startImportTree(tree: Uri) {
        runCatching { contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            .onFailure { runCatching { contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        prefs.lastInputTree = tree.toString(); prefs.lastInputDoc = null
        DebugLog.i("Ordnerauswahl: $tree")
        WorkService.start(this, WorkService.ACTION_IMPORT_TREE, tree = tree)
    }

    private fun showWork(on: Boolean, title: String, detail: String, pct: Int) {
        b.cardWork.visibility = if (on) View.VISIBLE else View.GONE
        b.tvWorkTitle.text = title; b.tvWorkDetail.text = detail
        b.pbWork.isIndeterminate = pct <= 0
        b.pbWork.setProgressCompat(pct, true)
    }

    private fun onWork(st: app.frvokabeln.service.WorkProgress) {
        if (st.running) { showWork(true, st.title, st.detail, st.pct); return }
        if (st.seq == lastWorkSeq || st.seq == 0L) { if (!WorkService.running && DictDb.ready) b.cardWork.visibility = View.GONE; return }
        lastWorkSeq = st.seq
        showWork(false, "", "", 0)
        st.summary?.let { showSummary(it) }
        st.message?.let { MaterialAlertDialogBuilder(this).setMessage(it).setPositiveButton(android.R.string.ok, null).show() }
        refresh(keepResult = outcome != null)
    }

    private fun showSummary(s: ImportSummary) {
        val sb = StringBuilder()
        sb.append(getString(R.string.import_summary, s.files, s.rows, s.added, s.dup))
        if (s.translated + s.noTranslation > 0) sb.append("\n").append(getString(R.string.import_translated, s.translated, s.noTranslation))
        if (s.deletedSkipped > 0) sb.append("\n").append(getString(R.string.import_deleted_skipped, s.deletedSkipped))
        s.deepl?.let { d -> sb.append("\n").append(deeplLine(d)) }
        if (s.outputs.isNotEmpty()) sb.append("\n\n").append(getString(R.string.import_outputs)).append("\n• ").append(s.outputs.joinToString("\n• "))
        if (s.fallbackOutput) sb.append("\n\n").append(getString(R.string.output_fallback_hint, BuildConfig.OUTPUT_FOLDER))
        if (s.skipped.isNotEmpty()) sb.append("\n\n").append(getString(R.string.import_skipped)).append("\n• ").append(s.skipped.joinToString("\n• "))
        if (s.failed.isNotEmpty()) sb.append("\n\n").append(getString(R.string.import_failed)).append("\n• ").append(s.failed.joinToString("\n• "))
        MaterialAlertDialogBuilder(this).setTitle(R.string.import_done_title).setMessage(sb.toString())
            .setPositiveButton(android.R.string.ok, null).show()
    }

    /** V4: "ok:12" -> "DeepL: 12 Übersetzungen", "err:Grund" -> Hinweis auf Ersatzquellen. */
    private fun deeplLine(d: String): String =
        if (d.startsWith("ok:")) getString(R.string.deepl_used, d.removePrefix("ok:").toIntOrNull() ?: 0)
        else getString(R.string.deepl_failed, d.removePrefix("err:"))

    // ------------------------------------------------------------------ Zuruecksetzen / Beenden
    private fun resetDialog() {
        val items = arrayOf(getString(R.string.reset_input), getString(R.string.reset_progress), getString(R.string.reset_all))
        val checked = booleanArrayOf(true, false, false)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.reset_title)
            .setMultiChoiceItems(items, checked) { _, w, c -> checked[w] = c }
            .setPositiveButton(R.string.reset) { _, _ ->
                if (checked[2] || checked[1]) {
                    MaterialAlertDialogBuilder(this).setTitle(R.string.reset_confirm_title)
                        .setMessage(if (checked[2]) R.string.reset_all_confirm else R.string.reset_progress_confirm)
                        .setPositiveButton(R.string.reset) { _, _ -> doReset(checked) }
                        .setNegativeButton(android.R.string.cancel, null).show()
                } else doReset(checked)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun doReset(c: BooleanArray) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                if (c[0]) prefs.draftAnswer = ""
                if (c[2]) { db.deleteEverything(); engine.invalidateAll(); prefs.currentId = -1; DebugLog.i("Zurücksetzen: alles gelöscht") }
                else if (c[1]) { db.resetAllProgress(); prefs.currentId = -1; DebugLog.i("Zurücksetzen: Lernfortschritt") }
                if (c[0]) DebugLog.i("Zurücksetzen: Eingabe geleert")
            }
            b.etAnswer.setText("")
            outcome = null
            refresh()
            Toast.makeText(this@MainActivity, R.string.reset_done, Toast.LENGTH_SHORT).show()
        }
    }

    private fun exitApp() {
        val go = {
            exiting = true
            DebugLog.i("App wird beendet (Knopf Beenden)")
            QuizNotifier.cancel(this)
            startService(Intent(this, WorkService::class.java).setAction(WorkService.ACTION_STOP))
            stopService(Intent(this, WorkService::class.java))
            finishAndRemoveTask()
            Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 400)
        }
        if (WorkService.running) {
            MaterialAlertDialogBuilder(this).setMessage(R.string.exit_running)
                .setPositiveButton(R.string.exit) { _, _ -> go() }.setNegativeButton(android.R.string.cancel, null).show()
        } else go()
    }

    // ------------------------------------------------------------------ Menue
    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu); return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.m_settings -> startActivity(Intent(this, SettingsActivity::class.java))
            R.id.m_log -> startActivity(Intent(this, LogActivity::class.java))
            R.id.m_export -> lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { ProgressExport.run(applicationContext) } }
                r.onSuccess { MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.export_done).setMessage(it).setPositiveButton(android.R.string.ok, null).show() }
                    .onFailure { DebugLog.e("Export fehlgeschlagen", it); Toast.makeText(this@MainActivity, it.message, Toast.LENGTH_LONG).show() }
            }
            R.id.m_translate -> WorkService.start(this, WorkService.ACTION_TRANSLATE_MISSING)
            R.id.m_about -> MaterialAlertDialogBuilder(this).setTitle(R.string.app_name)
                .setMessage(getString(R.string.about_text, app.frvokabeln.BuildConfig.VERSION_NAME, DictDb.info))
                .setPositiveButton(android.R.string.ok, null).show()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }
}
