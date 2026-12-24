package com.rimon.pdf

import android.content.Context
import android.net.Uri
import com.rimon.pdf.pdf.Annot
import com.rimon.pdf.pdf.Json
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.zip.CRC32

/** Unsaved work of an open document: a private folder with the working file + draft.json. */
data class Draft(
    val dir: File, val uri: String, val title: String, val file: String, val time: Long, val page: Int,
    val password: String?, val passwordLost: Boolean, val annots: JSONArray
)

object Drafts {
    private const val NAME = "draft.json"
    private const val KEEP_DAYS = 14L
    /** Folders used by documents that are open right now. */
    private val active: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val started = System.currentTimeMillis()

    fun root(ctx: Context) = File(ctx.noBackupFilesDir, "work")

    @Synchronized fun newDir(ctx: Context): File {
        var t = System.currentTimeMillis()
        while (File(root(ctx), "$t").exists()) t++
        return File(root(ctx), "$t").apply { mkdirs(); active.add(name) }
    }

    fun take(dir: File) { active.add(dir.name) }
    fun release(dir: File) { active.remove(dir.name) }

    @Synchronized fun write(dir: File, uri: String, title: String, file: File, page: Int, password: String?, annots: List<Annot>) {
        if (!dir.exists()) return
        val o = JSONObject().put("uri", uri).put("title", title).put("file", file.name).put("time", System.currentTimeMillis()).put("page", page).put("annots", Json.annots(annots))
        if (!password.isNullOrEmpty()) o.put("pw", SecureStore.encrypt(password) ?: "")
        val tmp = File(dir, "$NAME.tmp")
        FileOutputStream(tmp).use { it.write(o.toString().toByteArray()); it.fd.sync() }
        if (!tmp.renameTo(File(dir, NAME))) throw IOException("draft")
    }

    @Synchronized fun remove(dir: File) { File(dir, NAME).delete() }

    private fun read(dir: File): Draft? = try {
        val o = JSONObject(File(dir, NAME).readText())
        val pw = if (o.has("pw")) SecureStore.decrypt(o.getString("pw")) else null
        Draft(dir, o.getString("uri"), o.getString("title"), o.getString("file"), o.getLong("time"), o.optInt("page"), pw, o.has("pw") && pw == null, o.getJSONArray("annots"))
            .takeIf { File(dir, it.file).length() > 0 }
    } catch (e: Exception) { null }

    /** Drafts that do not belong to a document that is open now, newest first. */
    fun list(ctx: Context): List<Draft> = (root(ctx).listFiles() ?: emptyArray()).filter { it.isDirectory && it.name !in active }
        .mapNotNull { read(it) }.sortedByDescending { it.time }

    fun find(ctx: Context, uri: String) = list(ctx).firstOrNull { it.uri == uri }
    fun byName(ctx: Context, name: String) = list(ctx).firstOrNull { it.dir.name == name }

    fun delete(d: Draft) { active.remove(d.dir.name); d.dir.deleteRecursively() }

    /**
     * Runs once per process start: working copies (they may be decrypted) and temporary files left behind by a
     * previous run are deleted. Folders with real unsaved work are kept for two weeks.
     */
    fun cleanup(ctx: Context) {
        val now = System.currentTimeMillis()
        root(ctx).listFiles()?.forEach { d ->
            val t = d.name.toLongOrNull() ?: 0L
            if (t >= started || d.name in active) return@forEach
            val draft = read(d)
            if (draft == null || now - draft.time > KEEP_DAYS * 86_400_000L) d.deleteRecursively()
        }
        File(ctx.cacheDir, "work").deleteRecursively()        // location used before v1.4.0
        val temp = Regex("(m|idx|unlock|append|compare|extract)_.*\\.pdf|ai_page\\.pdf|scanedit_src\\.pdf")
        ctx.cacheDir.listFiles()?.forEach { f -> if (f.isFile && temp.matches(f.name) && f.lastModified() < started) f.delete() }
        // may still be needed by another app or by a scan that is being edited
        for (n in listOf("share", "scanout", "thumbtmp", "imgin", "scanin", "scanedit", "scanwork", "pdfbox_tmp", "camscan", "update"))
            File(ctx.cacheDir, n).walkBottomUp().forEach { f -> if (now - f.lastModified() > 2 * 86_400_000L) f.delete() }
    }
}

object SafeIo {
    private fun crc(i: InputStream): Pair<Long, Long> {
        val c = CRC32(); val b = ByteArray(64 * 1024); var n = 0L
        while (true) { val k = i.read(b); if (k < 0) break; c.update(b, 0, k); n += k }
        return n to c.value
    }

    /**
     * Copies [src] over [uri] and reads it back. Any difference or error throws, so the caller never reports
     * "saved" for a damaged file. If writing itself fails, the previous content is put back (when [backupDir] is given).
     */
    fun copyToUri(ctx: Context, src: File, uri: Uri, backupDir: File? = null) {
        if (src.length() <= 0) throw IOException("empty file")
        val cr = ctx.contentResolver
        val backup = backupDir?.let { d ->
            val b = File(d, "backup.pdf")
            try { cr.openInputStream(uri)?.use { i -> FileOutputStream(b).use { i.copyTo(it) } }; b.takeIf { it.length() > 0 } } catch (e: Exception) { null }
        }
        fun write(f: File) = cr.openOutputStream(uri, "wt")!!.use { out ->
            f.inputStream().use { it.copyTo(out) }
            out.flush()
            (out as? FileOutputStream)?.let { try { it.fd.sync() } catch (_: Exception) { } }
        }
        try {
            try { write(src) } catch (e: Exception) {
                if (backup != null) try { write(backup) } catch (_: Exception) { }
                throw e
            }
            val want = src.inputStream().use { crc(it) }
            val got = cr.openInputStream(uri)?.use { crc(it) }
            if (got != null && got != want) throw IOException("verification failed")
        } finally { backup?.delete() }
    }

    /** "name.pdf", or "name (2).pdf" when that file already exists. */
    fun unique(f: File): File {
        if (!f.exists()) return f
        var n = 2
        while (true) { val c = File(f.parentFile, "${f.nameWithoutExtension} ($n).${f.extension}"); if (!c.exists()) return c; n++ }
    }
}
