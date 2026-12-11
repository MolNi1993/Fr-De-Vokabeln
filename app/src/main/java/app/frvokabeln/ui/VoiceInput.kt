package app.frvokabeln.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import app.frvokabeln.R
import app.frvokabeln.io.DebugLog
import app.frvokabeln.io.Prefs

/**
 * V3: Deutsche Spracheingabe (de-DE) als Alternative zur Tastatur.
 * Nutzt den Spracherkenner des Geraets (Google/Samsung); Teilergebnisse erscheinen live im Antwortfeld.
 * Ist kein Erkennungsdienst einbindbar, wird der System-Dialog "Sprechen" geoeffnet.
 */
class VoiceInput(
    private val a: AppCompatActivity,
    private val onListening: (Boolean) -> Unit,
    private val onPartial: (String) -> Unit,
    private val onResult: (List<String>) -> Unit,
    private val onError: (String) -> Unit,
) {
    private var sr: SpeechRecognizer? = null
    var listening = false
        private set

    private val perm = a.registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        DebugLog.i("Mikrofon-Berechtigung: $ok")
        if (ok) start() else onError(a.getString(R.string.voice_permission))
    }

    private val systemDialog = a.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        onListening(false); listening = false
        val list = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty()
        DebugLog.i("Spracheingabe (System-Dialog): $list")
        if (list.isNotEmpty()) onResult(list)
    }

    private fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "de-DE")
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "de-DE")
        putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, Prefs(a).voiceOffline)
        putExtra(RecognizerIntent.EXTRA_PROMPT, a.getString(R.string.voice_listening))
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, a.packageName)
    }

    fun toggle() = if (listening) stop() else start()

    fun start() {
        if (ContextCompat.checkSelfPermission(a, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            perm.launch(Manifest.permission.RECORD_AUDIO); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(a)) {
            DebugLog.w("Kein Spracherkennungsdienst – System-Dialog")
            try { listening = true; onListening(true); systemDialog.launch(intent()) }
            catch (e: ActivityNotFoundException) { listening = false; onListening(false); onError(a.getString(R.string.voice_unavailable)) }
            return
        }
        val r = sr ?: SpeechRecognizer.createSpeechRecognizer(a).also { sr = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { DebugLog.d("Spracheingabe bereit") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partial: Bundle?) {
                partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { if (it.isNotBlank()) onPartial(it) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onResults(results: Bundle?) {
                listening = false; onListening(false)
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().filter { it.isNotBlank() }
                DebugLog.i("Spracheingabe erkannt: $list")
                if (list.isEmpty()) onError(a.getString(R.string.voice_no_match)) else onResult(list)
            }
            override fun onError(error: Int) {
                listening = false; onListening(false)
                DebugLog.w("Spracheingabe Fehler $error")
                onError(when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> a.getString(R.string.voice_no_match)
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> a.getString(R.string.voice_permission)
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> a.getString(R.string.voice_error, "Netzwerk")
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> a.getString(R.string.voice_error, "de-DE")
                    else -> a.getString(R.string.voice_error, error.toString())
                })
            }
        })
        listening = true; onListening(true)
        try {
            r.startListening(intent())
        } catch (e: Exception) {
            listening = false; onListening(false)
            DebugLog.e("Spracheingabe Start", e)
            onError(a.getString(R.string.voice_unavailable))
        }
    }

    fun stop() {
        runCatching { sr?.stopListening() }
        listening = false; onListening(false)
    }

    fun destroy() { runCatching { sr?.destroy() }; sr = null }
}
