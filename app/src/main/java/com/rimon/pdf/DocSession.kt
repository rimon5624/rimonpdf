package com.rimon.pdf

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rimon.pdf.pdf.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream

data class SearchResult(val page: Int, val rect: RectF, val snippet: String)

class DocSession(private val ctx: Context, private val scope: CoroutineScope) {

    // ---------------- observable state ----------------
    var title by mutableStateOf("")
    var loading by mutableStateOf(true)
    var busy by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    var needPassword by mutableStateOf(false)
    var wrongPassword by mutableStateOf(false)
    var annots by mutableStateOf(listOf<Annot>())
        private set
    var existing by mutableStateOf(listOf<ExistingAnnot>())
        private set
    var dirty by mutableStateOf(false)
    var canUndo by mutableStateOf(false)
    var canRedo by mutableStateOf(false)
    var pageCount by mutableStateOf(0)
    var engineVersion by mutableStateOf(0)
    var outline by mutableStateOf(listOf<OutlineEntry>())
    var hasForm by mutableStateOf(false)
    var searchResults by mutableStateOf(listOf<SearchResult>())
    var searching by mutableStateOf(false)
    var protectPassword by mutableStateOf<String?>(null)   // password applied on save
    var bookmarks by mutableStateOf(setOf<Int>())
    /** File has owner restrictions (print/copy/edit locks) that will be removed on save. */
    var restricted by mutableStateOf(false)
    var measureScale by mutableStateOf(MeasureScale.DEFAULT)

    var sourceUri: Uri? = null
        private set
    var engine: RenderEngine? = null
        private set
    var onEngine: ((RenderEngine, Boolean) -> Unit)? = null
    var onTextReady: ((Int) -> Unit)? = null

    private val workDir = File(ctx.cacheDir, "work/" + System.currentTimeMillis()).apply { mkdirs() }
    private var version = 0
    var cur: File = File(workDir, "v0.pdf")
        private set
    var originalFile: File? = null
        private set

    private sealed class Entry {
        class Overlay(val before: List<Annot>, val after: List<Annot>) : Entry()
        class FileChange(val beforeFile: File, val beforeAnnots: List<Annot>, val afterFile: File, val afterAnnots: List<Annot>, val pagesChanged: Boolean) : Entry()
    }
    private val undoStack = ArrayList<Entry>()
    private val redoStack = ArrayList<Entry>()

    private fun nextFile() = File(workDir, "v${++version}.pdf")

    // ======================================================================
    // Open
    // ======================================================================

    fun open(uri: Uri) {
        sourceUri = uri
        title = displayName(uri)
        bookmarks = Prefs.bookmarks(uri.toString())
        Prefs.measureScale(uri.toString())?.let { measureScale = MeasureScale(it.first, it.second) }
        scope.launch {
            loading = true
            try {
                try {
                    withContext(Dispatchers.IO) {
                        ctx.contentResolver.openInputStream(uri)!!.use { inp -> FileOutputStream(cur).use { inp.copyTo(it) } }
                    }
                } catch (e: SecurityException) {
                    error = ctx.getString(R.string.access_expired); loading = false; return@launch
                } catch (e: java.io.FileNotFoundException) {
                    error = ctx.getString(R.string.file_missing); loading = false; return@launch
                }
                originalFile = cur
                val sec = withContext(Dispatchers.IO) { PdfTools.security(cur) }
                when (sec) {
                    Security.PASSWORD -> needPassword = true
                    Security.RESTRICTED -> {
                        // owner-restricted only: open a working copy without the restrictions
                        restricted = true
                        val dst = nextFile()
                        withContext(Dispatchers.IO) { PdfTools.stripSecurity(cur, dst) }
                        cur = dst
                        openEngine(cur, keep = false)
                    }
                    Security.NONE -> openEngine(cur, keep = false)
                }
            } catch (e: SecurityException) {
                needPassword = true
            } catch (e: Throwable) {
                if (isEncryptedError(e)) needPassword = true else error = e.message ?: e.toString()
            }
            loading = false
        }
    }

    private fun isEncryptedError(e: Throwable): Boolean =
        e is SecurityException || (e.message ?: "").contains("password", true) || (e.message ?: "").contains("encrypt", true)

    fun submitPassword(pw: String) {
        scope.launch {
            busy = "…"
            try {
                val dst = nextFile()
                withContext(Dispatchers.IO) { PdfOps.decryptTo(cur, pw, dst) }
                cur = dst
                protectPassword = pw
                needPassword = false; wrongPassword = false
                openEngine(cur, keep = false)
            } catch (e: Throwable) {
                wrongPassword = true
            }
            busy = null
        }
    }

    private suspend fun openEngine(file: File, keep: Boolean) {
        val e = withContext(Dispatchers.IO) { RenderEngine.open(file) }
        engine = e
        pageCount = e.pageCount
        engineVersion++
        resetText()
        onEngine?.invoke(e, keep)
        refreshMeta()
    }

    private fun refreshMeta() {
        val f = cur
        scope.launch {
            val ex = withContext(Dispatchers.IO) { try { PdfOps.readExisting(f) } catch (e: Throwable) { emptyList() } }
            if (f == cur) { existing = ex; hasForm = ex.any { it.subtype == "Widget" && it.fieldName != null } }
            val ol = withContext(Dispatchers.IO) { try { PdfOps.outline(f) } catch (e: Throwable) { emptyList() } }
            if (f == cur) outline = ol
        }
    }

    fun displayName(uri: Uri): String {
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) { val n = c.getString(0); if (!n.isNullOrBlank()) return n }
            }
        } catch (_: Throwable) {}
        return uri.lastPathSegment?.substringAfterLast('/') ?: "document.pdf"
    }

    fun canWriteSource(): Boolean {
        val u = sourceUri ?: return false
        if (u.scheme == "file") return File(u.path ?: "").canWrite()
        return try {
            ctx.contentResolver.persistedUriPermissions.any { it.uri == u && it.isWritePermission } ||
                ctx.checkUriPermission(u, android.os.Process.myPid(), android.os.Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } catch (e: Throwable) { false }
    }

    // ======================================================================
    // Overlay annotations
    // ======================================================================

    private fun pushUndo(e: Entry) {
        undoStack.add(e); if (undoStack.size > 80) undoStack.removeAt(0)
        redoStack.clear(); updateFlags()
    }

    private fun updateFlags() { canUndo = undoStack.isNotEmpty(); canRedo = redoStack.isNotEmpty() }

    fun addAnnot(a: Annot) {
        val before = annots; annots = annots + a
        pushUndo(Entry.Overlay(before, annots)); dirty = true
    }

    fun removeAnnot(a: Annot) {
        if (annots.none { it.id == a.id }) return
        val before = annots; annots = annots.filter { it.id != a.id }
        pushUndo(Entry.Overlay(before, annots)); dirty = true
    }

    fun replaceAnnot(old: Annot, new: Annot) {
        val before = annots; annots = annots.map { if (it.id == old.id) new else it }
        pushUndo(Entry.Overlay(before, annots)); dirty = true
    }

    fun undo() {
        val e = undoStack.removeLastOrNull() ?: return
        redoStack.add(e)
        when (e) {
            is Entry.Overlay -> annots = e.before
            is Entry.FileChange -> switchFile(e.beforeFile, e.beforeAnnots, e.pagesChanged)
        }
        dirty = true; updateFlags()
    }

    fun redo() {
        val e = redoStack.removeLastOrNull() ?: return
        undoStack.add(e)
        when (e) {
            is Entry.Overlay -> annots = e.after
            is Entry.FileChange -> switchFile(e.afterFile, e.afterAnnots, e.pagesChanged)
        }
        dirty = true; updateFlags()
    }

    private fun switchFile(f: File, a: List<Annot>, pagesChanged: Boolean) {
        cur = f; annots = a
        scope.launch { openEngine(f, keep = !pagesChanged) }
    }

    // ======================================================================
    // File operations (with undo)
    // ======================================================================

    /** Writes overlay annotations (and burns in pending redactions) from [src] into a new version. */
    private fun writeOverlay(src: File, list: List<Annot>): File {
        var cur0 = src
        val normal = list.filter { it !is Annot.Redact }
        val redacts = list.filterIsInstance<Annot.Redact>()
        if (normal.isNotEmpty()) { val t = nextFile(); PdfOps.applyAnnots(cur0, t, normal); cur0 = t }
        if (redacts.isNotEmpty()) { val t = nextFile(); PdfTools.applyRedactions(cur0, t, redacts); cur0 = t }
        return cur0
    }

    val hasPendingRedactions get() = annots.any { it is Annot.Redact }

    /** Runs an operation producing a new file version. Pending overlay annotations are written first. */
    fun fileOp(label: String, pagesChanged: Boolean, block: (src: File, dst: File) -> Unit, after: (() -> Unit)? = null) {
        scope.launch {
            busy = label
            val beforeFile = cur; val beforeAnnots = annots
            try {
                val dst = withContext(Dispatchers.IO) {
                    val src = if (beforeAnnots.isNotEmpty()) writeOverlay(beforeFile, beforeAnnots) else beforeFile
                    val d = nextFile(); block(src, d); d
                }
                cur = dst; annots = emptyList()
                pushUndo(Entry.FileChange(beforeFile, beforeAnnots, dst, emptyList(), pagesChanged))
                dirty = true
                openEngine(dst, keep = !pagesChanged)
                after?.invoke()
            } catch (e: Throwable) {
                e.printStackTrace(); error = e.message ?: e.toString()
            }
            busy = null
        }
    }

    /** Writes overlay annotations into the working file (no-op if none). */
    suspend fun flatten(): File {
        if (annots.isEmpty()) return cur
        val beforeFile = cur; val beforeAnnots = annots
        val dst = withContext(Dispatchers.IO) { writeOverlay(beforeFile, beforeAnnots) }
        cur = dst; annots = emptyList()
        pushUndo(Entry.FileChange(beforeFile, beforeAnnots, dst, emptyList(), false))
        openEngine(dst, keep = true)
        return dst
    }

    fun eraseExisting(list: List<ExistingAnnot>) =
        fileOp("…", false, { s, d -> PdfOps.deleteExisting(s, d, list) })

    fun editExistingContents(e: ExistingAnnot, text: String) =
        fileOp("…", false, { s, d -> PdfOps.updateExistingContents(s, d, e, text) })

    // ======================================================================
    // Save
    // ======================================================================

    /** Produces the final file (annotations written, password applied). */
    suspend fun finalFile(): File {
        val f = flatten()
        val pw = protectPassword
        if (pw.isNullOrEmpty()) return f   // restrictions were already removed from the working copy
        return withContext(Dispatchers.IO) { File(workDir, "protected.pdf").also { PdfOps.protect(f, it, pw, pw) } }
    }

    suspend fun saveTo(uri: Uri): Boolean {
        return try {
            val f = finalFile()
            withContext(Dispatchers.IO) {
                ctx.contentResolver.openOutputStream(uri, "wt")!!.use { out -> f.inputStream().use { it.copyTo(out) } }
            }
            if (uri != sourceUri) {
                sourceUri = uri; title = displayName(uri)
            }
            dirty = false
            recordRecent()
            true
        } catch (e: Throwable) {
            e.printStackTrace(); false
        }
    }

    suspend fun save(): Boolean {
        val u = sourceUri ?: return false
        if (!canWriteSource() && u.scheme != "content") return false
        return saveTo(u)
    }

    suspend fun shareFile(): File {
        val f = finalFile()
        val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
        val name = title.let { if (it.endsWith(".pdf", true)) it else "$it.pdf" }
        val out = File(dir, name.replace(Regex("[\\\\/:*?\"<>|]"), "_"))
        withContext(Dispatchers.IO) { f.copyTo(out, overwrite = true) }
        return out
    }

    fun recordRecent(page: Int = 0) {
        val u = sourceUri ?: return
        val e = engine
        scope.launch {
            val thumb = withContext(Dispatchers.IO) {
                try {
                    if (e == null) null else {
                        val bmp = withContext(e.dispatcher) { e.renderThumb(0, 240) }
                        bmp?.let {
                            val tf = File(ctx.filesDir, "thumbs/${u.toString().hashCode()}.jpg").apply { parentFile?.mkdirs() }
                            FileOutputStream(tf).use { o -> it.compress(Bitmap.CompressFormat.JPEG, 82, o) }
                            tf.absolutePath
                        }
                    }
                } catch (t: Throwable) { null }
            }
            val size = try { cur.length() } catch (_: Throwable) { 0L }
            Prefs.upsertRecent(RecentFile(u.toString(), title, System.currentTimeMillis(), page, pageCount, thumb, false, size))
        }
    }

    // ======================================================================
    // Text index & search
    // ======================================================================

    private val textMutex = Mutex()
    private var textDoc: PDDocument? = null
    private var textDocFile: File? = null
    private val textCache = HashMap<Int, PageText>()
    private val textPending = HashSet<Int>()

    private fun resetText() {
        synchronized(textCache) { textCache.clear(); textPending.clear() }
    }

    fun pageText(page: Int): PageText? = synchronized(textCache) { textCache[page] }

    fun requestText(page: Int) {
        synchronized(textCache) { if (textCache.containsKey(page) || !textPending.add(page)) return }
        val f = cur
        scope.launch {
            val t = loadText(f, page)
            synchronized(textCache) { textPending.remove(page); if (t != null && f == cur) textCache[page] = t }
            if (t != null) onTextReady?.invoke(page)
        }
    }

    private suspend fun loadText(f: File, page: Int): PageText? = withContext(Dispatchers.IO) {
        textMutex.withLock {
            try {
                if (textDocFile != f) { textDoc?.close(); textDoc = PdfOps.load(f); textDocFile = f }
                PdfOps.extractPageText(textDoc!!, page)
            } catch (e: Throwable) { null }
        }
    }

    private var searchJob: Job? = null

    fun search(q: String, onFirst: (SearchResult) -> Unit) {
        searchJob?.cancel()
        searchResults = emptyList()
        val query = q.trim()
        if (query.isEmpty()) return
        val f = cur
        val hasRtl = query.any { isRtlChar(it) }
        val variants = listOfNotNull(query.lowercase(), if (hasRtl) query.lowercase().reversed() else null).distinct()
        searchJob = scope.launch {
            searching = true
            val found = ArrayList<SearchResult>()
            for (p in 0 until pageCount) {
                if (!isActive) break
                val t = pageText(p) ?: loadText(f, p)?.also { pt -> synchronized(textCache) { textCache[p] = pt } } ?: continue
                val hay = t.text.lowercase()
                for (v in variants) {
                    var idx = hay.indexOf(v)
                    while (idx >= 0) {
                        val gIdx = (idx until idx + v.length).map { t.map[it] }.filter { it >= 0 }
                        if (gIdx.isNotEmpty()) {
                            t.lineRects(t.glyphRange(gIdx.min(), gIdx.max())).forEach { r ->
                                val s = (idx - 30).coerceAtLeast(0); val e = (idx + v.length + 30).coerceAtMost(t.text.length)
                                val snip = t.text.substring(s, e).replace('\n', ' ')
                                val res = SearchResult(p, r, if (hasRtl) visualToLogical(snip) else snip)
                                found.add(res)
                                if (found.size == 1) onFirst(res)
                            }
                        }
                        idx = hay.indexOf(v, idx + v.length)
                    }
                }
                if (p % 4 == 3) searchResults = found.toList()
            }
            searchResults = found.toList()
            searching = false
        }
    }

    fun clearSearch() { searchJob?.cancel(); searchResults = emptyList(); searching = false }

    suspend fun textOfPage(p: Int): String {
        val t = pageText(p) ?: loadText(cur, p)
        return t?.let { it.logicalText(it.glyphs) } ?: ""
    }

    // ======================================================================
    // Bookmarks
    // ======================================================================

    fun toggleBookmark(page: Int) {
        val u = sourceUri?.toString() ?: return
        bookmarks = if (bookmarks.contains(page)) bookmarks - page else bookmarks + page
        Prefs.setBookmarks(u, bookmarks)
    }

    fun setScale(sc: MeasureScale) {
        measureScale = sc
        annots = annots.map { if (it is Annot.Measure) it.copy(label = measureLabel(it, sc)) else it }
        sourceUri?.let { Prefs.setMeasureScale(it.toString(), sc.unitsPerPt, sc.unit) }
    }

    /** Uniform content box (fractions) from sampled pages, for "crop margins". */
    suspend fun computeCropFrac(): RectF? {
        val e = engine ?: return null
        val n = e.pageCount
        val sample = if (n <= 12) (0 until n).toList() else (0 until 12).map { it * (n - 1) / 11 }.distinct()
        var l = 1f; var t = 1f; var r = 0f; var b = 0f; var any = false
        for (i in sample) {
            val bmp = try { withContext(e.dispatcher) { e.renderThumb(i, 220) } } catch (x: Throwable) { null } ?: continue
            val w = bmp.width; val h = bmp.height
            val px = IntArray(w * h); bmp.getPixels(px, 0, w, 0, 0, w, h)
            var minX = w; var minY = h; var maxX = -1; var maxY = -1
            for (y in 0 until h) for (x in 0 until w) {
                val c = px[y * w + x]
                val lum = (android.graphics.Color.red(c) * 3 + android.graphics.Color.green(c) * 6 + android.graphics.Color.blue(c)) / 10
                if (lum < 235) { if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y }
            }
            if (maxX < 0) continue
            any = true
            l = minOf(l, minX.toFloat() / w); t = minOf(t, minY.toFloat() / h)
            r = maxOf(r, (maxX + 1f) / w); b = maxOf(b, (maxY + 1f) / h)
        }
        if (!any) return null
        val pad = 0.015f
        val f = RectF((l - pad).coerceAtLeast(0f), (t - pad).coerceAtLeast(0f), (r + pad).coerceAtMost(1f), (b + pad).coerceAtMost(1f))
        return if (f.width() > 0.97f && f.height() > 0.97f) null else f
    }

    /** Renders pages to PNG/JPEG files inside a folder chosen by the user (SAF tree). */
    suspend fun pagesToImages(tree: Uri, pages: List<Int>, png: Boolean, dpi: Int, progress: (Int, Int) -> Unit): Int {
        val f = finalFile()
        val base = title.removeSuffix(".pdf").removeSuffix(".PDF")
        return withContext(Dispatchers.IO) {
            var ok = 0
            val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
            android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                android.graphics.pdf.PdfRenderer(pfd).use { r ->
                    pages.forEachIndexed { k, pi ->
                        progress(k, pages.size)
                        r.openPage(pi).use { pg ->
                            val sc = minOf(dpi / 72f, 6000f / maxOf(pg.width, pg.height))
                            val bmp = Bitmap.createBitmap((pg.width * sc).toInt(), (pg.height * sc).toInt(), Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(android.graphics.Color.WHITE)
                            pg.render(bmp, null, android.graphics.Matrix().apply { postScale(sc, sc) }, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val name = "${base}_p${pi + 1}" + if (png) ".png" else ".jpg"
                            val uri = android.provider.DocumentsContract.createDocument(ctx.contentResolver, parent, if (png) "image/png" else "image/jpeg", name)
                            if (uri != null) {
                                ctx.contentResolver.openOutputStream(uri)?.use { o -> bmp.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 92, o) }
                                ok++
                            }
                            bmp.recycle()
                        }
                    }
                }
            }
            ok
        }
    }

    fun close() {
        searchJob?.cancel()
        engine?.close(); engine = null
        scope.launch(Dispatchers.IO) { textMutex.withLock { textDoc?.close(); textDoc = null } }
    }

    fun cleanup() {
        try { workDir.deleteRecursively() } catch (_: Throwable) {}
    }
}
