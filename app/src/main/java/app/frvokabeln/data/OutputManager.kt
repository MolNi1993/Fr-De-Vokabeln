package app.frvokabeln.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import app.frvokabeln.BuildConfig
import app.frvokabeln.io.DebugLog
import app.frvokabeln.io.Prefs
import java.io.File

/** Wo eine Ausgabe gelandet ist. */
data class OutputResult(val where: String, val uri: Uri?, val fallback: Boolean)

/**
 * Ausgabeordner:
 *  1. fester Standard-Ausgabeordner aus den Einstellungen (persistent),
 *  2. sonst der Eingabeordner (Ordner-Auswahl: direkt; Einzeldatei: ueber "Zugriff auf alle Dateien"),
 *  3. sonst Ersatz: Download/<OUTPUT_FOLDER>.
 */
class OutputManager(private val ctx: Context) {
    private val prefs = Prefs(ctx)

    /** Eingabeort einer Datei: Baum-URI (Ordnerauswahl) oder Dokument-URI (Einzeldatei). */
    data class InputRef(val tree: String?, val doc: String?)

    fun lastInput() = InputRef(prefs.lastInputTree, prefs.lastInputDoc)

    fun describeTarget(input: InputRef = lastInput()): String {
        prefs.outputTree?.let { return treeName(Uri.parse(it)) }
        input.tree?.let { return treeName(Uri.parse(it)) + " (Eingabeordner)" }
        input.doc?.let { d -> resolveDir(Uri.parse(d))?.let { return it.path + " (Eingabeordner)" } }
        return "Download/" + BuildConfig.OUTPUT_FOLDER
    }

    fun treeName(u: Uri): String = runCatching {
        val id = DocumentsContract.getTreeDocumentId(u)
        id.substringAfter(':').ifEmpty { id }.let { p -> if (id.startsWith("primary:")) "Interner Speicher/$p" else p }
    }.getOrDefault(u.toString())

    fun write(name: String, mime: String, bytes: ByteArray, input: InputRef = lastInput()): OutputResult {
        prefs.outputTree?.let { t ->
            runCatching { return writeTree(Uri.parse(t), name, mime, bytes) }
                .onFailure { DebugLog.w("Ausgabeordner nicht beschreibbar: ${it.message}") }
        }
        input.tree?.let { t ->
            runCatching { return writeTree(Uri.parse(t), name, mime, bytes) }
                .onFailure { DebugLog.w("Eingabeordner (Baum) nicht beschreibbar: ${it.message}") }
        }
        input.doc?.let { d ->
            val dir = resolveDir(Uri.parse(d))
            if (dir != null && allFilesAccess()) {
                runCatching {
                    val f = File(dir, name); f.writeBytes(bytes)
                    DebugLog.i("Ausgabe geschrieben: ${f.path}")
                    return OutputResult(f.path, Uri.fromFile(f), false)
                }.onFailure { DebugLog.w("Eingabeordner nicht beschreibbar (${dir.path}): ${it.message}") }
            } else DebugLog.i("Eingabeordner nicht direkt beschreibbar (Pfad=${dir?.path}, Alle-Dateien-Zugriff=${allFilesAccess()})")
        }
        return writeDownloads(name, mime, bytes)
    }

    fun allFilesAccess(): Boolean = Build.VERSION.SDK_INT >= 30 && runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)

    private fun writeTree(tree: Uri, name: String, mime: String, bytes: ByteArray): OutputResult {
        val root = DocumentFile.fromTreeUri(ctx, tree) ?: throw IllegalStateException("Baum ungültig")
        root.findFile(name)?.delete()
        val f = root.createFile(mime, name) ?: throw IllegalStateException("createFile fehlgeschlagen")
        ctx.contentResolver.openOutputStream(f.uri, "wt")!!.use { it.write(bytes) }
        val where = treeName(tree) + "/" + (f.name ?: name)
        DebugLog.i("Ausgabe geschrieben: $where")
        return OutputResult(where, f.uri, false)
    }

    private fun writeDownloads(name: String, mime: String, bytes: ByteArray): OutputResult {
        val folder = Environment.DIRECTORY_DOWNLOADS + "/" + BuildConfig.OUTPUT_FOLDER
        if (Build.VERSION.SDK_INT >= 29) {
            val res = ctx.contentResolver
            // vorhandene Datei gleichen Namens ersetzen
            res.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?", arrayOf(name, "$folder/"), null)?.use { c ->
                while (c.moveToNext()) runCatching { res.delete(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)), null, null) }
            }
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            }
            val uri = res.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: throw IllegalStateException("MediaStore insert")
            res.openOutputStream(uri)!!.use { it.write(bytes) }
            DebugLog.i("Ausgabe (Ersatzordner) geschrieben: $folder/$name")
            return OutputResult("$folder/$name", uri, true)
        }
        @Suppress("DEPRECATION")
        val d = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), BuildConfig.OUTPUT_FOLDER).apply { mkdirs() }
        val f = File(d, name); f.writeBytes(bytes)
        return OutputResult(f.path, Uri.fromFile(f), true)
    }

    /** Versucht, den Ordner einer per Dateiauswahl gewaehlten Datei als echten Pfad zu bestimmen. */
    fun resolveDir(doc: Uri): File? = runCatching {
        val auth = doc.authority ?: return null
        val id = if (DocumentsContract.isDocumentUri(ctx, doc)) DocumentsContract.getDocumentId(doc) else null
        val path: String? = when {
            auth == "com.android.externalstorage.documents" && id != null -> {
                val type = id.substringBefore(':'); val rel = id.substringAfter(':', "")
                if (type.equals("primary", true)) Environment.getExternalStorageDirectory().path + "/" + rel
                else "/storage/$type/$rel"
            }
            auth == "com.android.providers.downloads.documents" && id != null -> when {
                id.startsWith("raw:") -> id.removePrefix("raw:")
                id.startsWith("msf:") -> mediaPath(MediaStore.Files.getContentUri("external"), id.removePrefix("msf:").toLong())
                id.all { it.isDigit() } -> mediaPath(Uri.parse("content://downloads/public_downloads"), id.toLong())
                    ?: (Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path + "/" + displayName(doc))
                else -> null
            }
            auth == "com.android.providers.media.documents" && id != null -> {
                val type = id.substringBefore(':'); val n = id.substringAfter(':').toLongOrNull()
                val base = when (type) {
                    "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    else -> MediaStore.Files.getContentUri("external")
                }
                n?.let { mediaPath(base, it) }
            }
            else -> {
                // z. B. Samsung "Eigene Dateien": Pfad steckt oft in der URI
                val p = Uri.decode(doc.path ?: "")
                val i = p.indexOf("/storage/")
                when {
                    i >= 0 -> p.substring(i)
                    p.contains("/device_storage/") -> Environment.getExternalStorageDirectory().path + "/" + p.substringAfter("/device_storage/").substringAfter('/')
                    else -> dataColumn(doc)
                }
            }
        }
        path?.let { File(it).parentFile }
    }.getOrNull()

    private fun displayName(u: Uri): String? = runCatching {
        ctx.contentResolver.query(u, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun mediaPath(base: Uri, id: Long): String? = runCatching {
        ctx.contentResolver.query(ContentUris.withAppendedId(base, id), arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun dataColumn(u: Uri): String? = runCatching {
        ctx.contentResolver.query(u, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()
}
