package app.frvokabeln.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.frvokabeln.R
import app.frvokabeln.core.Template
import app.frvokabeln.data.AttemptVerdict
import app.frvokabeln.data.Exporter
import app.frvokabeln.data.OutputManager
import app.frvokabeln.data.QuizEngine
import app.frvokabeln.data.Source
import app.frvokabeln.data.TransStatus
import app.frvokabeln.data.VocabDb
import app.frvokabeln.data.Vocab
import app.frvokabeln.databinding.ActivityListBinding
import app.frvokabeln.databinding.DialogEditBinding
import app.frvokabeln.databinding.ItemVocabBinding
import app.frvokabeln.io.DebugLog
import app.frvokabeln.io.Prefs
import app.frvokabeln.service.WorkService
import java.text.DateFormat
import java.util.Date

/** Vokabelliste: Aktiv / Gelernt (Verlauf) / Quellen. */
class ListActivity : AppCompatActivity() {
    companion object { const val EXTRA_TAB = "tab" }

    private lateinit var b: ActivityListBinding
    private lateinit var db: VocabDb
    private lateinit var prefs: Prefs
    private var tab = 0
    private var query = ""
    private val adapter = Adapter()

    private sealed class Entry {
        data class V(val v: Vocab, val de: String, val n: Int) : Entry()
        data class S(val s: Source) : Entry()
        data class D(val d: VocabDb.Deleted) : Entry()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityListBinding.inflate(layoutInflater)
        setContentView(b.root)
        db = VocabDb.get(this); prefs = Prefs(this)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.vocab_list)
        listOf(R.string.tab_active, R.string.tab_learned, R.string.tab_sources, R.string.tab_deleted).forEach { b.tabs.addTab(b.tabs.newTab().setText(it)) }
        tab = intent.getIntExtra(EXTRA_TAB, 0)
        b.tabs.getTabAt(tab)?.select()
        b.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: TabLayout.Tab) { tab = t.position; load() }
            override fun onTabUnselected(t: TabLayout.Tab) {}
            override fun onTabReselected(t: TabLayout.Tab) {}
        })
        b.rv.layoutManager = LinearLayoutManager(this)
        b.rv.adapter = adapter
        b.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) {}
            override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim()?.lowercase() ?: ""; load() }
        })
    }

    override fun onResume() { super.onResume(); load() }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    private fun load() {
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) {
                when (tab) {
                    2 -> db.sources().filter { query.isEmpty() || it.name.lowercase().contains(query) }.map { Entry.S(it) }
                    3 -> db.deletedList().filter { query.isEmpty() || it.fr.lowercase().contains(query) }.map { Entry.D(it) }
                    else -> (if (tab == 0) db.active() else db.learned()).mapNotNull { v ->
                        val tr = db.translations(v.id)
                        val de = tr.take(4).joinToString(" · ") { it.display }
                        if (query.isNotEmpty() && !v.fr.lowercase().contains(query) && !tr.any { it.text.lowercase().contains(query) }) null
                        else Entry.V(v, de, tr.size)
                    }
                }
            }
            adapter.items = list
            adapter.notifyDataSetChanged()
            b.tvCount.text = getString(R.string.list_count, list.size)
        }
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.H>() {
        var items: List<Entry> = emptyList()
        inner class H(val v: ItemVocabBinding) : RecyclerView.ViewHolder(v.root)

        override fun onCreateViewHolder(p: ViewGroup, t: Int) = H(ItemVocabBinding.inflate(LayoutInflater.from(p.context), p, false))
        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: H, pos: Int) {
            val df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            when (val e = items[pos]) {
                is Entry.V -> {
                    val v = e.v
                    h.v.tvFr.text = v.fr
                    h.v.tvDe.text = when (v.transStatus) {
                        TransStatus.PENDING -> getString(R.string.trans_pending)
                        TransStatus.NONE -> getString(R.string.trans_none)
                        else -> e.de + if (e.n > 4) " …(+${e.n - 4})" else ""
                    }
                    h.v.tvDe.setTextColor(if (v.transStatus == TransStatus.OK) h.v.tvFr.currentTextColor else ContextCompat.getColor(this@ListActivity, R.color.bad))
                    h.v.tvState.text = if (v.learned) "✓" else "${v.correct}/${prefs.required}"
                    h.v.tvState.setTextColor(ContextCompat.getColor(this@ListActivity, if (v.learned) R.color.ok else R.color.muted))
                    h.v.tvMeta.text = getString(R.string.item_meta, v.source ?: "–", v.correct, v.wrong) +
                        (v.learnedAt?.let { " · " + getString(R.string.learned_at, df.format(Date(it))) } ?: "")
                    h.v.root.setOnClickListener { edit(v) }
                }
                is Entry.S -> {
                    h.v.tvFr.text = e.s.name
                    h.v.tvState.text = ""
                    h.v.tvDe.text = getString(R.string.source_line, e.s.rows, e.s.added, e.s.dup)
                    h.v.tvDe.setTextColor(h.v.tvFr.currentTextColor)
                    h.v.tvMeta.text = getString(R.string.imported_at, df.format(Date(e.s.importedAt)))
                    h.v.root.setOnClickListener { exportSource(e.s) }
                }
                is Entry.D -> {
                    h.v.tvFr.text = e.d.fr
                    h.v.tvState.text = "🗑"
                    h.v.tvDe.text = e.d.source ?: "–"
                    h.v.tvDe.setTextColor(h.v.tvFr.currentTextColor)
                    h.v.tvMeta.text = getString(R.string.deleted_meta, df.format(Date(e.d.deletedAt)))
                    h.v.root.setOnClickListener { restore(e.d) }
                }
            }
        }
    }

    private fun exportSource(s: Source) {
        MaterialAlertDialogBuilder(this).setTitle(s.name).setMessage(R.string.export_source_q)
            .setPositiveButton(R.string.export_do) { _, _ ->
                lifecycleScope.launch {
                    val r = withContext(Dispatchers.IO) {
                        runCatching { OutputManager(applicationContext).write(s.name + "_DE.xlsx", Exporter.XLSX, Exporter(applicationContext).sourceSheet(s.id)) }
                    }
                    r.onSuccess { Toast.makeText(this@ListActivity, getString(R.string.saved_to, it.where), Toast.LENGTH_LONG).show() }
                        .onFailure { DebugLog.e("Ausgabe fehlgeschlagen", it); Toast.makeText(this@ListActivity, it.message, Toast.LENGTH_LONG).show() }
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun edit(v: Vocab) {
        VocabEditor.show(this, v) { load() }
    }

    private fun restore(d: VocabDb.Deleted) {
        MaterialAlertDialogBuilder(this).setMessage(getString(R.string.restore_q, d.fr))
            .setPositiveButton(R.string.restore) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { db.restore(d, prefs.seq + (0..20).random()) }
                    DebugLog.i("Wiederhergestellt: \"${d.fr}\"")
                    WorkService.start(this@ListActivity, WorkService.ACTION_TRANSLATE_MISSING)
                    load()
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean { menuInflater.inflate(R.menu.list, menu); return true }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.m_translate -> { WorkService.start(this, WorkService.ACTION_TRANSLATE_MISSING); Toast.makeText(this, R.string.work_translate, Toast.LENGTH_SHORT).show() }
            R.id.m_export_lists -> lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    val om = OutputManager(applicationContext); val ex = Exporter(applicationContext)
                    db.sources().distinctBy { it.name }.mapNotNull { s -> runCatching { om.write(s.name + "_DE.xlsx", Exporter.XLSX, ex.sourceSheet(s.id)).where }.getOrNull() }
                }
                MaterialAlertDialogBuilder(this@ListActivity).setTitle(R.string.export_done)
                    .setMessage(if (res.isEmpty()) getString(R.string.nothing_to_export) else res.joinToString("\n• ", "• "))
                    .setPositiveButton(android.R.string.ok, null).show()
            }
            R.id.m_relearn_all -> MaterialAlertDialogBuilder(this).setMessage(R.string.relearn_all_q)
                .setPositiveButton(R.string.relearn_all) { _, _ ->
                    lifecycleScope.launch(Dispatchers.IO) {
                        db.learned().forEach { db.resetProgress(it.id, prefs.seq + (0..50).random()) }
                        withContext(Dispatchers.Main) { load() }
                    }
                }.setNegativeButton(android.R.string.cancel, null).show()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }
}
