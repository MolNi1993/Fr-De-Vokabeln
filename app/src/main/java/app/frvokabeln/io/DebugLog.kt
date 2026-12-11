package app.frvokabeln.io

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import app.frvokabeln.BuildConfig
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ausfuehrliches Debug-Protokoll: pro Nutzung (Prozessstart) eine .txt-Datei in files/logs.
 * Die letzten 40 Protokolle bleiben erhalten.
 */
object DebugLog {
    private val TAG = BuildConfig.EXPORT_PREFIX
    private const val KEEP = 40
    private var file: File? = null
    private var writer: FileWriter? = null
    private val tsFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)

    fun dir(ctx: Context) = File(ctx.filesDir, "logs").apply { mkdirs() }

    @Synchronized
    fun init(ctx: Context) {
        if (writer != null) return
        val d = dir(ctx)
        val name = BuildConfig.LOG_PREFIX + "_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date()) + ".txt"
        file = File(d, name)
        writer = FileWriter(file!!, true)
        d.listFiles { f -> f.name.endsWith(".txt") }?.sortedByDescending { it.name }?.drop(KEEP)?.forEach { it.delete() }
        val rt = Runtime.getRuntime()
        raw("==== " + ctx.getString(app.frvokabeln.R.string.app_name) + " – Debug-Protokoll ====")
        raw("Start: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date()))
        raw("App: ${BuildConfig.APPLICATION_ID} ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
        raw("Gerät: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}), Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
        raw("Sprache System: ${Locale.getDefault().toLanguageTag()}, Speicher max ${rt.maxMemory() / 1048576} MB")
        raw("=============================================")
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            e("Absturz in Thread ${t.name}", e)
            runCatching { writer?.flush() }
            old?.uncaughtException(t, e)
        }
    }

    @Synchronized
    private fun raw(line: String) {
        try {
            writer?.apply { write(line); write("\n"); flush() }
        } catch (_: Exception) {
        }
    }

    private fun line(level: String, msg: String) {
        val l = "${tsFmt.format(Date())} $level [${Thread.currentThread().name}] $msg"
        when (level) {
            "E" -> Log.e(TAG, msg)
            "W" -> Log.w(TAG, msg)
            else -> Log.i(TAG, msg)
        }
        raw(l)
    }

    fun i(msg: String) = line("I", msg)
    fun d(msg: String) = line("D", msg)
    fun w(msg: String) = line("W", msg)
    fun e(msg: String, t: Throwable? = null) {
        val sw = StringWriter()
        if (t != null) t.printStackTrace(PrintWriter(sw))
        line("E", msg + if (t != null) "\n$sw" else "")
    }

    fun currentFile(): File? = file

    fun files(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.name.endsWith(".txt") }?.sortedByDescending { it.name } ?: emptyList()

    /** Kopie nach Download/<OUTPUT_FOLDER>/ (ohne Berechtigung ueber MediaStore). */
    fun saveToDownloads(ctx: Context, f: File): String {
        val folder = Environment.DIRECTORY_DOWNLOADS + "/" + BuildConfig.OUTPUT_FOLDER
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                ?: throw IllegalStateException("MediaStore insert fehlgeschlagen")
            ctx.contentResolver.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
        } else {
            @Suppress("DEPRECATION")
            val d = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), BuildConfig.OUTPUT_FOLDER).apply { mkdirs() }
            f.copyTo(File(d, f.name), overwrite = true)
        }
        return "$folder/${f.name}"
    }
}
