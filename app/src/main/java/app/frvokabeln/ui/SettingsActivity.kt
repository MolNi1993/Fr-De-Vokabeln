package app.frvokabeln.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.RadioButton
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import app.frvokabeln.BuildConfig
import app.frvokabeln.R
import app.frvokabeln.core.Tolerance
import app.frvokabeln.data.Curated
import app.frvokabeln.data.DictDb
import app.frvokabeln.data.OutputManager
import app.frvokabeln.data.QuizEngine
import app.frvokabeln.databinding.ActivitySettingsBinding
import app.frvokabeln.io.DebugLog
import app.frvokabeln.io.Prefs

class SettingsActivity : AppCompatActivity() {
    private lateinit var b: ActivitySettingsBinding
    private lateinit var p: Prefs

    private val pickOut = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) {
            runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
                .onFailure { DebugLog.e("Ausgabeordner: Berechtigung nicht dauerhaft", it) }
            p.outputTree = u.toString()
            DebugLog.i("Standard-Ausgabeordner gesetzt: $u")
            showOutput()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)
        p = Prefs(this)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.settings)

        // Sprache – Liste standardmaessig eingeklappt
        b.tvLanguage.text = Languages.name(p.language)
        Languages.ALL.forEachIndexed { i, (code, name) ->
            val rb = RadioButton(this).apply { id = View.generateViewId(); text = name; tag = code; isChecked = code == p.language; minHeight = (44 * resources.displayMetrics.density).toInt() }
            b.rgLanguage.addView(rb)
        }
        b.rowLanguage.setOnClickListener {
            val open = b.rgLanguage.visibility != View.VISIBLE
            b.rgLanguage.visibility = if (open) View.VISIBLE else View.GONE
            b.tvLangArrow.text = if (open) "▴" else "▾"
        }
        b.rgLanguage.setOnCheckedChangeListener { g, id ->
            val code = g.findViewById<RadioButton>(id)?.tag as? String ?: return@setOnCheckedChangeListener
            if (code != p.language) Languages.apply(p, code)
        }

        b.slRequired.value = p.required.toFloat().coerceIn(1f, 10f)
        b.tvRequired.text = getString(R.string.set_required, p.required)
        b.slRequired.addOnChangeListener { _, v, _ -> p.required = v.toInt(); b.tvRequired.text = getString(R.string.set_required, v.toInt()) }

        bind(b.swResetOnWrong, p.resetOnWrong) { p.resetOnWrong = it }
        bind(b.swTts, p.ttsAuto) { p.ttsAuto = it }
        bind(b.swNotif, p.notifQuiz) { p.notifQuiz = it }
        bind(b.swSynonyms, p.synonyms) { p.synonyms = it }
        bind(b.swCase, p.caseNotes) { p.caseNotes = it }
        bind(b.swNoAuto, p.noAutocorrect) { p.noAutocorrect = it }
        bind(b.swOnline, p.online) { p.online = it }
        bind(b.swMlkit, p.mlkit) { p.mlkit = it }
        bind(b.swAutoExport, p.autoExport) { p.autoExport = it }
        bind(b.swSubfolders, p.subfolders) { p.subfolders = it }
        bind(b.swVoiceAuto, p.voiceAuto) { p.voiceAuto = it }
        // V4: DeepL
        bind(b.swDeepl, p.deeplEnabled) { p.deeplEnabled = it }
        bind(b.swDeeplDict, p.deeplAddDict) { p.deeplAddDict = it }
        b.etDeeplKey.setText(p.deeplKey)
        b.tvDeeplStatus.text = if (p.deeplKey.isBlank()) getString(R.string.deepl_nokey) else ""
        b.etDeeplKey.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) {}
            override fun afterTextChanged(s: Editable?) {
                p.deeplKey = s?.toString() ?: ""
                b.tvDeeplStatus.text = if (p.deeplKey.isBlank()) getString(R.string.deepl_nokey) else ""
            }
        })
        b.btnDeeplCheck.setOnClickListener { checkDeepl() }
        bind(b.swVoiceOffline, p.voiceOffline) { p.voiceOffline = it }

        when (p.tolerance) {
            Tolerance.STRICT -> b.rbStrict.isChecked = true
            Tolerance.NORMAL -> b.rbNormal.isChecked = true
            Tolerance.LENIENT -> b.rbLenient.isChecked = true
        }
        b.rgTolerance.setOnCheckedChangeListener { _, id ->
            p.tolerance = when (id) { R.id.rbStrict -> Tolerance.STRICT; R.id.rbLenient -> Tolerance.LENIENT; else -> Tolerance.NORMAL }
            DebugLog.i("Einstellung Toleranz: ${p.tolerance}")
        }

        b.etEmail.setText(p.myMemoryEmail)
        b.etEmail.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) {}
            override fun afterTextChanged(s: Editable?) { p.myMemoryEmail = s?.toString() ?: "" }
        })

        b.btnMlkit.setOnClickListener {
            b.btnMlkit.isEnabled = false
            Toast.makeText(this, R.string.mlkit_loading, Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val t = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.FRENCH).setTargetLanguage(TranslateLanguage.GERMAN).build())
                runCatching { t.downloadModelIfNeeded(DownloadConditions.Builder().build()).await() }
                    .onSuccess { Toast.makeText(this@SettingsActivity, R.string.mlkit_ready, Toast.LENGTH_LONG).show(); DebugLog.i("ML-Kit-Modelle geladen") }
                    .onFailure { Toast.makeText(this@SettingsActivity, getString(R.string.mlkit_failed, it.message), Toast.LENGTH_LONG).show(); DebugLog.e("ML-Kit-Download", it) }
                t.close()
                b.btnMlkit.isEnabled = true
            }
        }

        b.btnOutput.setOnClickListener { pickOut.launch(p.outputTree?.let { Uri.parse(it) }) }
        b.btnOutputReset.setOnClickListener { p.outputTree = null; DebugLog.i("Ausgabeordner zurückgesetzt (= Eingabeordner)"); showOutput() }
        b.btnAllFiles.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 30) runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            }.onFailure { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        }
        val dictInfo = if (DictDb.ready) DictDb.info else getString(R.string.dict_setup)
        val curated = Curated.size(this)
        b.tvDictInfo.text = if (curated > 0) getString(R.string.set_dict_info, dictInfo, curated) else getString(R.string.set_dict_info_plain, dictInfo)
        b.tvVersion.text = getString(R.string.version_line, getString(R.string.app_name), BuildConfig.VERSION_NAME)
        b.tvAllFiles.text = getString(R.string.set_all_files_hint, BuildConfig.OUTPUT_FOLDER)
    }

    override fun onResume() { super.onResume(); showOutput() }

    /** V4: Schluessel pruefen und Verbrauch anzeigen. */
    private fun checkDeepl() {
        val key = p.deeplKey
        if (key.isBlank()) { b.tvDeeplStatus.text = getString(R.string.deepl_nokey); return }
        b.btnDeeplCheck.isEnabled = false
        b.tvDeeplStatus.text = getString(R.string.deepl_checking)
        lifecycleScope.launch {
            val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { app.frvokabeln.data.DeepL.usage(key) to app.frvokabeln.data.DeepL.translate(key, listOf("la réprimande")).firstOrNull() }
            }
            b.btnDeeplCheck.isEnabled = true
            r.onSuccess { (u, test) ->
                val nf = java.text.NumberFormat.getIntegerInstance()
                val plan = if (key.trim().endsWith(":fx")) "Free" else "Pro"
                b.tvDeeplStatus.text = getString(R.string.deepl_ok, plan, nf.format(u.count), nf.format(u.limit)) + (test?.let { "\nla réprimande → $it" } ?: "")
                b.tvDeeplStatus.setTextColor(androidx.core.content.ContextCompat.getColor(this@SettingsActivity, R.color.ok))
                DebugLog.i("DeepL-Schlüssel ${app.frvokabeln.data.DeepL.mask(key)} gültig ($plan), ${u.count}/${u.limit} Zeichen")
            }.onFailure {
                b.tvDeeplStatus.text = getString(R.string.deepl_bad, it.message ?: it.javaClass.simpleName)
                b.tvDeeplStatus.setTextColor(androidx.core.content.ContextCompat.getColor(this@SettingsActivity, R.color.bad))
                DebugLog.w("DeepL-Schlüsselprüfung fehlgeschlagen: ${it.message}")
            }
        }
    }

    override fun onPause() {
        super.onPause()
        QuizEngine.get(this).invalidateAll()
    }

    private fun showOutput() {
        val om = OutputManager(this)
        b.tvOutput.text = if (p.outputTree != null) om.treeName(Uri.parse(p.outputTree)) else getString(R.string.set_output_default, om.describeTarget())
        val granted = om.allFilesAccess()
        b.btnAllFiles.visibility = if (Build.VERSION.SDK_INT >= 30 && !granted) View.VISIBLE else View.GONE
        b.tvAllFiles.visibility = b.btnAllFiles.visibility
    }

    private fun bind(sw: com.google.android.material.materialswitch.MaterialSwitch, v: Boolean, set: (Boolean) -> Unit) {
        sw.isChecked = v
        sw.setOnCheckedChangeListener { _, c -> set(c); DebugLog.i("Einstellung ${resources.getResourceEntryName(sw.id)} = $c") }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
