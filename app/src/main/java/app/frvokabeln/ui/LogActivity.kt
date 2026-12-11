package app.frvokabeln.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import app.frvokabeln.R
import app.frvokabeln.databinding.ActivityLogBinding
import app.frvokabeln.io.DebugLog
import java.io.File

/** Debug-Protokolle ansehen, teilen, speichern, kopieren. */
class LogActivity : AppCompatActivity() {
    private lateinit var b: ActivityLogBinding
    private var files: List<File> = emptyList()
    private var sel: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityLogBinding.inflate(layoutInflater)
        setContentView(b.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.debug_log)
        b.spFiles.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { show(files.getOrNull(pos)) }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        b.btnShare.setOnClickListener {
            val f = sel ?: return@setOnClickListener
            val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, f.name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), getString(R.string.log_share)))
        }
        b.btnSave.setOnClickListener {
            val f = sel ?: return@setOnClickListener
            runCatching { DebugLog.saveToDownloads(this, f) }
                .onSuccess { Toast.makeText(this, getString(R.string.saved_to, it), Toast.LENGTH_LONG).show() }
                .onFailure { Toast.makeText(this, it.message, Toast.LENGTH_LONG).show() }
        }
        b.btnCopy.setOnClickListener {
            val f = sel ?: return@setOnClickListener
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(f.name, f.readText().takeLast(900_000)))
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
        }
        b.btnDeleteLogs.setOnClickListener {
            MaterialAlertDialogBuilder(this).setMessage(R.string.log_delete_q)
                .setPositiveButton(R.string.log_delete) { _, _ ->
                    val cur = DebugLog.currentFile()
                    DebugLog.files(this).filter { it != cur }.forEach { it.delete() }
                    load()
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        load()
    }

    private fun load() {
        files = DebugLog.files(this)
        val names = files.map { f -> f.name + (if (f == DebugLog.currentFile()) " ●" else "") + "  (${f.length() / 1024 + 1} KB)" }
        b.spFiles.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        show(files.firstOrNull())
    }

    private fun show(f: File?) {
        sel = f
        b.tvLog.text = f?.readText()?.takeLast(400_000) ?: getString(R.string.log_empty)
        b.svLog.post { b.svLog.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
