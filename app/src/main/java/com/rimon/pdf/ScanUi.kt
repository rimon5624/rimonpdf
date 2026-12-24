@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package com.rimon.pdf

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.CalendarContract
import android.provider.DocumentsContract
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.rimon.pdf.pdf.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

data class SavedScan(val uri: Uri, val name: String, val category: String, val pages: Int, val text: String, val local: File, val receipt: ReceiptData?)
data class ScannedCode(val value: String, val isUrl: Boolean)

/** Everything that happens between "Scan" and the result sheet. */
class ScanController(private val act: MainActivity) {
    var showOptions by mutableStateOf(false)
    var showResults by mutableStateOf(false)
    var saved = mutableStateListOf<SavedScan>()
    var codes by mutableStateOf(listOf<ScannedCode>())
    var aiAnswer by mutableStateOf<String?>(null)
    var aiRunning by mutableStateOf(false)
    var faxFor by mutableStateOf<SavedScan?>(null)
    /** Edit-before-save screen (null = closed). */
    var review by mutableStateOf<ScanReviewState?>(null)
    private var nameOverride: String? = null

    companion object { const val SCAN = "scan"; const val IMAGES = "images"; const val EDIT = "edit" }
    private var reviewKind = SCAN
    /** Pages being processed now: if the screen is destroyed meanwhile, they come back to the edit screen. */
    private var processing: List<ScanPage>? = null
    private val pendingDir get() = File(act.noBackupFilesDir, "pending")

    private var opts = Prefs.scanOptions()
    private val queue = ArrayDeque<ScanOutput>()
    private var asking: ScanOutput? = null
    private var pageImages: List<Uri> = emptyList()

    private fun toast(s: String) = Toast.makeText(act, s, Toast.LENGTH_SHORT).show()
    private fun str(id: Int, vararg a: Any) = act.getString(id, *a)

    // ---------------- 1. start ----------------
    fun begin(o: ScanOptions) {
        opts = o; Prefs.setScanOptions(o); showOptions = false
        val b = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
        if (o.mode == ScanMode.ID_CARD) b.setPageLimit(2)
        GmsDocumentScanning.getClient(b.build()).getStartScanIntent(act)
            .addOnSuccessListener { sender -> act.scanLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener { toast(str(R.string.scanner_unavailable)) }
    }

    // ---------------- 2. review & process ----------------
    fun onScanResult(res: ActivityResult) {
        if (res.resultCode != Activity.RESULT_OK) return
        val r = GmsDocumentScanningResult.fromActivityResultIntent(res.data) ?: return
        val uris = r.pages?.map { it.imageUri } ?: emptyList()
        if (uris.isEmpty()) return
        pageImages = uris
        nameOverride = null
        reviewKind = SCAN
        startPages(uris.map { ScanPage(it, PageEdit.defaults(opts)) }, opts.review)
    }

    fun pickImages() = act.scanImagesLauncher.launch("image/*")

    private fun startPages(pages: List<ScanPage>, edit: Boolean) { if (edit) openReview(reviewKind, pages, nameOverride) else process(pages) }

    /** The edit screen for a scan, for pictures → PDF, or for a saved scan. */
    fun openReview(kind: String, pages: List<ScanPage>, name: String?) {
        reviewKind = kind; nameOverride = name
        showResults = false; showOptions = false     // these sheets are separate windows and would cover the edit screen
        review = if (kind == IMAGES) {
            val q = Prefs.imageQuality
            ScanReviewState(pages, ScanOptions(quality = q),
                onDone = { done -> review = null; if (done.isNotEmpty()) { processing = done; act.produce(str(R.string.creating_pdf), "Images", { processing = null }) { out -> PdfOps.imagesToPdfEdited(act, done, out, q) } } },
                onCancel = { review = null }, title = R.string.review_title_images, imagesMode = true)
        } else ScanReviewState(pages, opts, onDone = { done -> review = null; if (done.isNotEmpty()) process(done) }, onCancel = { review = null })
    }

    // ---------------- surviving the system closing the screen ----------------
    fun saveState(): String? {
        val pages = review?.pages?.toList() ?: processing ?: return null
        return JSONObject().put("kind", reviewKind).put("name", nameOverride ?: "").put("index", review?.index ?: 0).put("pages", Json.pages(pages)).toString()
    }

    fun restoreState(s: String) {
        try {
            val o = JSONObject(s)
            val pages = Json.pages(o.getJSONArray("pages")).filter { p -> p.src.scheme != "file" || File(p.src.path ?: "").exists() }
            if (pages.isEmpty()) return
            val kind = o.getString("kind")
            opts = Prefs.scanOptions().let { if (kind == EDIT) it.copy(splitBlank = false, smartName = false) else it }
            pageImages = pages.map { it.src }
            openReview(kind, pages, o.getString("name").ifEmpty { null })
            review?.index = o.optInt("index").coerceIn(0, pages.lastIndex)
        } catch (e: Exception) { e.printStackTrace() }
    }

    private fun pendingJson() = File(pendingDir, "pending.json")

    /** Finished scans that were not saved yet are listed on disk before the "save as" screen opens. */
    private fun persistPending() {
        val all = listOfNotNull(asking) + queue
        if (all.isEmpty()) { pendingJson().delete(); return }
        val a = org.json.JSONArray()
        all.forEach { a.put(JSONObject().put("f", it.file.path).put("n", it.name).put("c", it.category).put("p", it.pages).put("t", it.text)) }
        pendingDir.mkdirs(); pendingJson().writeText(a.toString())
    }

    private fun readPending(): List<ScanOutput> = try {
        val a = org.json.JSONArray(pendingJson().readText())
        (0 until a.length()).map { i -> val o = a.getJSONObject(i); ScanOutput(File(o.getString("f")), o.getString("n"), o.getString("c"), o.getInt("p"), o.getString("t")) }.filter { it.file.length() > 0 }
    } catch (e: Exception) { emptyList() }

    /** App start: scans whose saving was interrupted are stored inside the app and shown. */
    fun recoverPending() {
        val list = readPending()
        val keep = list.map { it.file.path }.toSet()
        pendingDir.listFiles()?.forEach { if (it.extension == "pdf" && it.path !in keep) it.delete() }
        if (list.isEmpty()) return
        act.lifecycleScope.launch {
            list.forEach { saveInternal(it) }
            pendingJson().delete()
            act.recents = Prefs.recents(); showResults = saved.isNotEmpty()
            toast(str(R.string.scan_recovered))
        }
    }

    /** Pictures from the gallery or shared from another app → the same editing + processing. They are copied first, so nothing is lost if access expires. */
    fun openImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        opts = Prefs.scanOptions(); nameOverride = null
        act.lifecycleScope.launch {
            act.busy = str(R.string.working)
            val local = copyToCache(uris, "scanin")
            act.busy = null
            if (local.isEmpty()) { toast(str(R.string.error_generic)); return@launch }
            pageImages = local
            reviewKind = SCAN
            startPages(local.map { ScanPage(it, PageEdit.defaults(opts)) }, true)
        }
    }

    /** Copy pictures into the app's cache (so access can't expire while editing). */
    suspend fun copyToCache(uris: List<Uri>, dirName: String): List<Uri> = withContext(Dispatchers.IO) {
        val dir = File(act.cacheDir, dirName).apply { deleteRecursively(); mkdirs() }
        uris.mapIndexedNotNull { i, u ->
            try {
                val f = File(dir, "img_%03d".format(i))
                act.contentResolver.openInputStream(u)!!.use { inp -> FileOutputStream(f).use { inp.copyTo(it) } }
                Uri.fromFile(f)
            } catch (e: Throwable) { null }
        }
    }

    /** Re-open a saved scan for editing (pictures are taken out of the PDF at their stored resolution). Saved as a new file. */
    fun editSaved(uri: Uri, name: String) {
        opts = Prefs.scanOptions().copy(splitBlank = false, smartName = false)
        act.lifecycleScope.launch {
            act.busy = str(R.string.working)
            val files = withContext(Dispatchers.IO) {
                try {
                    val pdf = File(act.cacheDir, "scanedit_src.pdf")
                    act.contentResolver.openInputStream(uri)!!.use { inp -> FileOutputStream(pdf).use { inp.copyTo(it) } }
                    Img.extractPageImages(pdf, File(act.cacheDir, "scanedit").apply { deleteRecursively() }) { d, t -> act.runOnUiThread { act.progress = d to t } }
                } catch (e: SecurityException) { null } catch (e: Throwable) { emptyList() }
            }
            act.busy = null; act.progress = null
            when {
                files == null -> toast(str(R.string.access_expired))
                files.isEmpty() -> toast(str(R.string.error_generic))
                else -> {
                    nameOverride = name.removeSuffix(".pdf") + "_" + str(R.string.edited_suffix)
                    pageImages = files.map { Uri.fromFile(it) }
                    reviewKind = EDIT
                    startPages(files.map { ScanPage(Uri.fromFile(it), PageEdit(autoDeskew = false, filter = PageFilter.ORIGINAL)) }, true)
                }
            }
        }
    }

    private fun process(pages: List<ScanPage>) {
        saved.clear(); codes = emptyList(); aiAnswer = null
        processing = pages
        act.lifecycleScope.launch {
            act.busy = str(R.string.scan_processing)
            try {
                val outDir = File(act.cacheDir, "scanout").apply { mkdirs() }
                val outs0 = withContext(Dispatchers.IO) {
                    ScanPipeline.process(act, pages, opts, outDir) { stage, d, t ->
                        act.runOnUiThread {
                            act.busy = when (stage) { "ocr" -> str(R.string.ocr_running); "pdf" -> str(R.string.creating_pdf); else -> str(R.string.scan_processing) }
                            act.progress = d to t
                        }
                    }
                }.map { o -> if (Prefs.aiClassify && Prefs.geminiKey.isNotBlank() && o.text.isNotBlank() && opts.mode == ScanMode.DOCUMENT) o.copy(category = aiCategory(o.text) ?: o.category) else o }
                val outs = nameOverride?.let { n -> outs0.mapIndexed { i, o -> o.copy(name = n + (if (outs0.size > 1) "_${i + 1}" else "") + ".pdf") } } ?: outs0
                lastSize = outs.firstOrNull()?.let { it.width to it.height }
                codes = withContext(Dispatchers.IO) { readCodes(pages.map { it.src }) }
                act.progress = null; act.busy = null
                if (outs.isEmpty()) { toast(str(R.string.error_generic)); return@launch }
                queue.clear()
                queue.addAll(withContext(Dispatchers.IO) {
                    pendingDir.mkdirs()
                    outs.map { o -> val t = File(pendingDir, o.file.name); if (o.file.renameTo(t)) o.copy(file = t) else o }
                })
                persistPending(); processing = null
                if (Prefs.scansFolder.isNotBlank()) {
                    while (queue.isNotEmpty()) {
                        val o = queue.removeFirst()
                        val uri = withContext(Dispatchers.IO) { saveToFolder(o) }
                        if (uri != null) finalize(o, uri) else { saveInternal(o); toast(str(R.string.scan_folder_failed)) }
                        persistPending()
                    }
                    afterAll()
                } else askNext()
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                processing = null
                act.progress = null; act.busy = null
                toast(if (e is OutOfMemoryError) str(R.string.out_of_memory) else (e.message ?: str(R.string.error_generic)))
            }
        }
    }

    /** Pixel size of the first saved page (shown in the result sheet). */
    var lastSize by mutableStateOf<Pair<Int, Int>?>(null)

    private suspend fun aiCategory(text: String): String? = try {
        val ans = withContext(Dispatchers.IO) {
            Gemini.generate(Prefs.geminiKey, Prefs.geminiModel,
                "Classify this scanned document into exactly one of: IDs, Receipts, Bills, Forms, Letters, Documents. Answer with that single word only.\n\n" + text.take(3000), null)
        }
        listOf("IDs", "Receipts", "Bills", "Forms", "Letters", "Documents").firstOrNull { ans.contains(it, true) }
    } catch (e: Throwable) { null }

    private fun readCodes(uris: List<Uri>): List<ScannedCode> {
        val out = LinkedHashMap<String, ScannedCode>()
        val scanner = BarcodeScanning.getClient()
        for (u in uris) {
            try {
                val bmp = Img.decode(act, u, 2000) ?: continue
                val list = Tasks.await(scanner.process(InputImage.fromBitmap(bmp, 0)))
                list.forEach { b -> val v = b.rawValue ?: return@forEach; out[v] = ScannedCode(v, b.valueType == Barcode.TYPE_URL || v.startsWith("http")) }
            } catch (e: Throwable) { }
        }
        scanner.close()
        return out.values.toList()
    }

    // ---------------- 3. save ----------------
    private fun categoryLabel(c: String) = when (c) {
        "IDs" -> str(R.string.cat_ids); "Receipts" -> str(R.string.cat_receipts); "Bills" -> str(R.string.cat_bills)
        "Forms" -> str(R.string.cat_forms); "Letters" -> str(R.string.cat_letters); else -> str(R.string.cat_documents)
    }

    private fun findOrCreateDir(tree: Uri, parentDoc: String, name: String): String? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDoc)
        act.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == name && c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) return c.getString(0)
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, parentDoc)
        val created = DocumentsContract.createDocument(act.contentResolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, name) ?: return null
        return DocumentsContract.getDocumentId(created)
    }

    private fun saveToFolder(o: ScanOutput): Uri? = try {
        val tree = Uri.parse(Prefs.scansFolder)
        var parentDoc = DocumentsContract.getTreeDocumentId(tree)
        if (Prefs.scansByCategory) findOrCreateDir(tree, parentDoc, categoryLabel(o.category))?.let { parentDoc = it }
        val uri = DocumentsContract.createDocument(act.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, parentDoc), "application/pdf", o.name)
        uri?.also { u ->
            try { SafeIo.copyToUri(act, o.file, u) } catch (e: Throwable) { try { DocumentsContract.deleteDocument(act.contentResolver, u) } catch (_: Exception) { }; throw e }
        }
    } catch (e: Throwable) { null }

    private fun askNext() {
        val o = queue.removeFirstOrNull()
        asking = o
        persistPending()
        if (o == null) { afterAll(); return }
        act.scanSaveLauncher.launch(o.name)
    }

    fun onAskSaved(uri: Uri?) {
        if (asking == null) readPending().let { l -> asking = l.firstOrNull(); queue.clear(); queue.addAll(l.drop(1)) }   // the process was restarted meanwhile
        val o = asking ?: return
        act.lifecycleScope.launch {
            if (uri != null) {
                try {
                    withContext(Dispatchers.IO) { SafeIo.copyToUri(act, o.file, uri) }
                    try { act.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {}
                    finalize(o, uri)
                } catch (e: Exception) { saveInternal(o); toast(str(R.string.save_failed_kept)) }
            } else saveInternal(o)
            askNext()
        }
    }

    private suspend fun saveInternal(o: ScanOutput) {
        // never replace an earlier scan that happens to have the same name
        val f = withContext(Dispatchers.IO) {
            SafeIo.unique(File(act.filesDir, "scans/${o.category}/${o.name}").apply { parentFile?.mkdirs() }).also { o.file.copyTo(it) }
        }
        finalize(o.copy(name = f.name), FileProvider.getUriForFile(act, "${act.packageName}.files", f))
    }

    private suspend fun finalize(o: ScanOutput, uri: Uri) {
        val thumb = withContext(Dispatchers.IO) {
            try {
                ScanPipeline.renderJpegs(o.file, File(act.cacheDir, "thumbtmp"), "t", 40).firstOrNull()?.let { j ->
                    val t = File(act.filesDir, "thumbs/${uri.toString().hashCode()}.jpg").apply { parentFile?.mkdirs() }
                    j.copyTo(t, true); t.absolutePath
                }
            } catch (e: Throwable) { null }
        }
        val size = o.file.length()
        Prefs.addScan(Prefs.ScanRecord(uri.toString(), o.name, System.currentTimeMillis(), o.category, o.pages, size, thumb))
        Prefs.setScanText(uri.toString(), o.text)
        Prefs.upsertRecent(RecentFile(uri.toString(), o.name, System.currentTimeMillis(), 0, o.pages, thumb, false, size))
        if (opts.protectIds && o.category == "IDs" && Lock.available(act)) Prefs.setLocked(uri.toString(), true)
        var rc: ReceiptData? = null
        if (o.category == "Receipts") {
            rc = extractReceipt(o)
            appendExpense(rc, o.name)
        }
        saved.add(SavedScan(uri, o.name, o.category, o.pages, o.text, o.file, rc))
    }

    private fun afterAll() {
        act.recents = Prefs.recents()
        showResults = saved.isNotEmpty()
        if (Prefs.driveBackup && saved.isNotEmpty()) ScanActions.toDrive(act, saved.map { localUri(it) })
    }

    // ---------------- receipts & bills ----------------
    private suspend fun extractReceipt(o: ScanOutput): ReceiptData {
        val local = ScanPipeline.receipt(o.text)
        if (Prefs.geminiKey.isBlank() || !Prefs.aiReceipts) return local
        return try {
            val ans = withContext(Dispatchers.IO) {
                Gemini.generate(Prefs.geminiKey, Prefs.geminiModel,
                    "Extract from this receipt/invoice a JSON object with keys vendor, date (DD/MM/YYYY), total, vat (numbers only, no currency). Reply with JSON only.", o.file)
            }
            val j = JSONObject(ans.substring(ans.indexOf('{'), ans.lastIndexOf('}') + 1))
            ReceiptData(j.optString("vendor", local.vendor), j.optString("date", local.date), j.optString("total", local.total), j.optString("vat", local.vat))
        } catch (e: Throwable) { local }
    }

    private fun appendExpense(r: ReceiptData, file: String) {
        val f = Prefs.expensesFile
        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        if (!f.exists()) f.writeText("﻿" + listOf(str(R.string.csv_date), str(R.string.csv_vendor), str(R.string.csv_total), str(R.string.csv_vat), str(R.string.csv_file)).joinToString(",") { q(it) } + "\n")
        f.appendText(listOf(r.date, r.vendor, r.total, r.vat, file).joinToString(",") { q(it) } + "\n")
    }

    fun reminder(s: SavedScan) {
        act.lifecycleScope.launch {
            var due = ScanPipeline.dueDate(s.text)
            if (due == null && Prefs.geminiKey.isNotBlank() && Prefs.aiReceipts) {
                try {
                    val ans = withContext(Dispatchers.IO) {
                        Gemini.generate(Prefs.geminiKey, Prefs.geminiModel, "What is the payment due date in this bill? Reply only YYYY-MM-DD, or none.", s.local)
                    }
                    Regex("(\\d{4})-(\\d{2})-(\\d{2})").find(ans)?.let { m ->
                        due = Calendar.getInstance().apply { set(m.groupValues[1].toInt(), m.groupValues[2].toInt() - 1, m.groupValues[3].toInt(), 9, 0, 0) }
                    }
                } catch (_: Throwable) {}
            }
            val i = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, str(R.string.bill_reminder_title, s.name.removeSuffix(".pdf")))
                .putExtra(CalendarContract.Events.DESCRIPTION, s.text.take(400))
                .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
            due?.let { i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, it.timeInMillis); i.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, it.timeInMillis + 3600_000) }
                ?: toast(str(R.string.no_due_date))
            try { act.startActivity(i) } catch (e: Exception) { toast(str(R.string.no_calendar)) }
        }
    }

    // ---------------- AI on a scan ----------------
    fun ai(s: SavedScan, prompt: String) {
        if (Prefs.geminiKey.isBlank()) {
            val t = Prefs.aiApp.split('/').takeIf { it.size == 2 }?.let { AiShare.Target(it[0], it[1], "", true) }
            AiShare.copyToClipboard(act, prompt); toast(str(R.string.prompt_copied))
            try { AiShare.send(act, t, prompt, localUri(s), "application/pdf") } catch (e: Exception) { AiShare.send(act, null, prompt, localUri(s), "application/pdf") }
            return
        }
        aiRunning = true; aiAnswer = ""
        act.lifecycleScope.launch {
            aiAnswer = try { withContext(Dispatchers.IO) { Gemini.generate(Prefs.geminiKey, Prefs.geminiModel, prompt, s.local) } }
            catch (e: Throwable) { "⚠ " + (e.message ?: e.toString()) }
            aiRunning = false
        }
    }

    fun localUri(s: SavedScan): Uri {
        val dir = File(act.cacheDir, "share").apply { mkdirs() }
        val f = File(dir, s.name.replace(Regex("[\\\\/:*?\"<>|]"), "_"))
        if (!f.exists() || f.length() != s.local.length()) s.local.copyTo(f, true)
        return FileProvider.getUriForFile(act, "${act.packageName}.files", f)
    }

    fun makeFillable(s: SavedScan) {
        act.lifecycleScope.launch {
            act.busy = str(R.string.working)
            try {
                val out = File(act.cacheDir, "scanout/fill_${System.currentTimeMillis()}.pdf")
                val n = withContext(Dispatchers.IO) {
                    val c = ScanPipeline.makeFillable(s.local, out)
                    SafeIo.copyToUri(act, out, s.uri, act.cacheDir)
                    out.copyTo(s.local, true); c
                }
                act.busy = null
                toast(str(R.string.fields_added, n))
                if (n > 0) act.openUri(s.uri, persist = false)
            } catch (e: Throwable) { act.busy = null; toast(e.message ?: str(R.string.error_generic)) }
        }
    }

    fun exportJpgs(s: SavedScan) {
        act.lifecycleScope.launch {
            val files = withContext(Dispatchers.IO) {
                val dir = File(act.cacheDir, "share/jpg_${System.currentTimeMillis()}")
                val base = s.name.removeSuffix(".pdf")
                when (Prefs.imageQuality) {
                    ImgQuality.NORMAL -> ScanPipeline.renderJpegs(s.local, dir, base, 200)
                    ImgQuality.HIGH -> ScanPipeline.renderJpegs(s.local, dir, base, 300)
                    // original page pictures, as stored (no re-rendering)
                    else -> Img.extractPageImages(s.local, File(dir, "x")).mapIndexed { i, f -> File(dir, "${base}_p${i + 1}.${f.extension}").also { f.renameTo(it) } }
                }
            }
            val uris = ArrayList(files.map { FileProvider.getUriForFile(act, "${act.packageName}.files", it) })
            act.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = if (files.all { it.extension == "jpg" }) "image/jpeg" else "image/*"; putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, null))
        }
    }

    fun exportWord(s: SavedScan) {
        act.lifecycleScope.launch {
            val f = withContext(Dispatchers.IO) {
                val f = File(act.cacheDir, "share/${s.name.removeSuffix(".pdf")}.docx").apply { parentFile?.mkdirs() }
                val blocks = ArrayList<Pair<String, Int>>()
                blocks.add(s.name.removeSuffix(".pdf") to 1)
                s.text.split('\n').forEach { blocks.add(it to 0) }
                FileOutputStream(f).use { DocxWriter.write(it, blocks) }
                f
            }
            ScanActions.share(act, FileProvider.getUriForFile(act, "${act.packageName}.files", f),
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        }
    }
}

/** Sharing helpers for scans. */
object ScanActions {
    fun share(ctx: Context, uri: Uri, mime: String = "application/pdf", pkg: String? = null, subject: String? = null): Boolean {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = mime; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
            pkg?.let { setPackage(it) }
        }
        return try { ctx.startActivity(if (pkg == null) Intent.createChooser(i, null) else i); true } catch (e: Exception) { false }
    }

    fun installed(ctx: Context, pkg: String) = try { ctx.packageManager.getPackageInfo(pkg, 0); true } catch (e: Exception) { false }

    fun whatsapp(ctx: Context, uri: Uri) {
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { installed(ctx, it) }
        if (!share(ctx, uri, pkg = pkg)) share(ctx, uri)
    }

    fun email(ctx: Context, uri: Uri, subject: String, to: String? = null) {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"; putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_SUBJECT, subject)
            to?.let { putExtra(Intent.EXTRA_EMAIL, arrayOf(it)) }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            selector = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
        }
        try { ctx.startActivity(Intent.createChooser(i, null)) } catch (e: Exception) {
            share(ctx, uri, subject = subject)
        }
    }

    /** Google Drive upload screen (the Drive app asks for the folder; one tap to confirm). */
    fun toDrive(ctx: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val pkg = "com.google.android.apps.docs"
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).apply { putExtra(Intent.EXTRA_STREAM, uris[0]) }
        else Intent(Intent.ACTION_SEND_MULTIPLE).apply { putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris)) }
        i.type = "application/pdf"; i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (installed(ctx, pkg)) i.setPackage(pkg)
        try { ctx.startActivity(if (i.`package` == null) Intent.createChooser(i, null) else i) } catch (e: Exception) { }
    }
}

// ======================================================================
// Composables
// ======================================================================

@Composable
private fun OptSwitch(label: String, v: Boolean, on: (Boolean) -> Unit) = SwitchRow(label, v, on)

/** Image quality choice (scans and imported pictures). */
@Composable
fun QualityChips(q: ImgQuality, on: (ImgQuality) -> Unit) {
    FlowRow {
        listOf(ImgQuality.NORMAL to R.string.q_normal, ImgQuality.HIGH to R.string.q_high, ImgQuality.MAX to R.string.q_max, ImgQuality.LOSSLESS to R.string.q_lossless).forEach { (v, l) ->
            FilterChip(q == v, { on(v) }, label = { Text(stringResource(l)) }); Spacer(Modifier.width(6.dp))
        }
    }
    Text(stringResource(when (q) { ImgQuality.NORMAL -> R.string.q_normal_hint; ImgQuality.HIGH -> R.string.q_high_hint; ImgQuality.MAX -> R.string.q_max_hint; ImgQuality.LOSSLESS -> R.string.q_lossless_hint }),
        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun ScanOptionsSheet(c: ScanController) {
    var o by remember { mutableStateOf(Prefs.scanOptions()) }
    ModalBottomSheet(onDismissRequest = { c.showOptions = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxHeight(0.92f).padding(horizontal = 18.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.DocumentScanner, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.scan), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.scan_mode), fontWeight = FontWeight.SemiBold)
            FlowRow {
                listOf(ScanMode.DOCUMENT to (R.string.mode_doc to Icons.Filled.Description), ScanMode.ID_CARD to (R.string.mode_id to Icons.Filled.Badge),
                    ScanMode.BOOK to (R.string.mode_book to Icons.AutoMirrored.Filled.MenuBook), ScanMode.RECEIPT to (R.string.mode_receipt to Icons.Filled.Receipt),
                    ScanMode.WHITEBOARD to (R.string.mode_board to Icons.Filled.CoPresent)).forEach { (m, li) ->
                    FilterChip(o.mode == m, { o = o.copy(mode = m) }, label = { Text(stringResource(li.first)) }, leadingIcon = { Icon(li.second, null, Modifier.size(18.dp)) })
                    Spacer(Modifier.width(6.dp))
                }
            }
            Text(stringResource(when (o.mode) {
                ScanMode.ID_CARD -> R.string.mode_id_hint; ScanMode.BOOK -> R.string.mode_book_hint; ScanMode.RECEIPT -> R.string.mode_receipt_hint
                ScanMode.WHITEBOARD -> R.string.mode_board_hint; else -> R.string.mode_doc_hint
            }), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (o.mode == ScanMode.ID_CARD) {
                OutlinedTextField(o.idWatermark, { o = o.copy(idWatermark = it) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    label = { Text(stringResource(R.string.id_watermark)) }, placeholder = { Text(stringResource(R.string.id_watermark_hint)) })
            }
            if (o.mode == ScanMode.BOOK) OptSwitch(stringResource(R.string.rtl_spreads), o.rtlBook) { o = o.copy(rtlBook = it) }

            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.scan_color), fontWeight = FontWeight.SemiBold)
            Row {
                listOf(ScanColor.COLOR to R.string.color_color, ScanColor.GRAY to R.string.color_gray, ScanColor.BW to R.string.color_bw).forEach { (v, l) ->
                    FilterChip(o.color == v, { o = o.copy(color = v) }, label = { Text(stringResource(l)) }); Spacer(Modifier.width(6.dp))
                }
            }
            Text(stringResource(R.string.scan_size), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            FlowRow {
                listOf(0 to R.string.size_any, 1024 to R.string.size_1mb, 2048 to R.string.size_2mb, 5120 to R.string.size_5mb).forEach { (v, l) ->
                    FilterChip(o.targetKb == v, { o = o.copy(targetKb = v) }, label = { Text(stringResource(l)) }); Spacer(Modifier.width(6.dp))
                }
            }
            Text(stringResource(R.string.img_quality), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            QualityChips(o.quality) { o = o.copy(quality = it) }
            Text(stringResource(R.string.scan_fix_title), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
            OptSwitch(stringResource(R.string.scan_opt_review), o.review) { o = o.copy(review = it) }
            OptSwitch(stringResource(R.string.review_deskew), o.autoDeskew) { o = o.copy(autoDeskew = it) }
            OptSwitch(stringResource(R.string.review_autocrop), o.autoCrop) { o = o.copy(autoCrop = it) }
            OptSwitch(stringResource(R.string.review_flatten), o.autoFlatten) { o = o.copy(autoFlatten = it) }
            OptSwitch(stringResource(R.string.review_levels), o.autoEnhance) { o = o.copy(autoEnhance = it) }
            Spacer(Modifier.height(8.dp))
            OptSwitch(stringResource(R.string.scan_opt_ocr), o.ocr) { o = o.copy(ocr = it) }
            OptSwitch(stringResource(R.string.scan_opt_rotate), o.autoRotate) { o = o.copy(autoRotate = it) }
            OptSwitch(stringResource(R.string.scan_opt_name), o.smartName) { o = o.copy(smartName = it) }
            OptSwitch(stringResource(R.string.scan_opt_stamp), o.dateStamp) { o = o.copy(dateStamp = it) }
            OptSwitch(stringResource(R.string.scan_opt_split), o.splitBlank) { o = o.copy(splitBlank = it) }
            OptSwitch(stringResource(R.string.scan_opt_protect), o.protectIds) { o = o.copy(protectIds = it) }
            Spacer(Modifier.height(8.dp))
            Text(
                if (Prefs.scansFolder.isBlank()) stringResource(R.string.scan_save_ask) else stringResource(R.string.scan_save_folder),
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = { c.begin(o) }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Icon(Icons.Filled.DocumentScanner, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.start_scan))
            }
            OutlinedButton(onClick = { Prefs.setScanOptions(o); c.showOptions = false; c.pickImages() }, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Icon(Icons.Filled.Collections, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.scan_from_images))
            }
        }
    }
}

@Composable
private fun ActionChip(icon: ImageVector, label: Int, onClick: () -> Unit) {
    AssistChip(onClick = onClick, label = { Text(stringResource(label), fontSize = 12.sp) }, leadingIcon = { Icon(icon, null, Modifier.size(16.dp)) },
        modifier = Modifier.padding(end = 6.dp))
}

@Composable
fun ScanResultSheet(act: MainActivity, c: ScanController) {
    val ctx = act
    ModalBottomSheet(onDismissRequest = { c.showResults = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxHeight(0.94f).padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CheckCircle, null, tint = okGreen())
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.scan_done, c.saved.size), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            c.lastSize?.let { (w, h) -> if (w > 0) Text(stringResource(R.string.scan_res_saved, min(w, h), max(w, h), (max(w, h) / 11.69f).toInt()), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            c.saved.forEach { s ->
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(s.name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(stringResource(R.string.scan_meta, categoryName(s.category), s.pages), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        s.receipt?.let { r ->
                            Text(stringResource(R.string.receipt_line, r.vendor.ifBlank { "—" }, r.date.ifBlank { "—" }, r.total.ifBlank { "—" }),
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(stringResource(R.string.scan_next), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        FlowRow {
                            ActionChip(Icons.Filled.FileOpen, R.string.open) { act.openUri(s.uri, persist = false) }
                            ActionChip(Icons.Filled.Draw, R.string.sign_fill_now) { act.openUri(s.uri, persist = false, category = "SIGN") }
                            ActionChip(Icons.Filled.Chat, R.string.whatsapp) { ScanActions.whatsapp(ctx, c.localUri(s)) }
                            ActionChip(Icons.Filled.Email, R.string.email_send) { ScanActions.email(ctx, c.localUri(s), s.name.removeSuffix(".pdf")) }
                            ActionChip(Icons.Filled.Share, R.string.share) { ScanActions.share(ctx, c.localUri(s)) }
                            ActionChip(Icons.Filled.Image, R.string.as_jpg) { c.exportJpgs(s) }
                            ActionChip(Icons.Filled.Description, R.string.as_word) { c.exportWord(s) }
                            ActionChip(Icons.Filled.EditNote, R.string.make_fillable) { c.makeFillable(s) }
                            ActionChip(Icons.Filled.EventAvailable, R.string.bill_reminder) { c.reminder(s) }
                            ActionChip(Icons.Filled.CloudUpload, R.string.drive_backup) { ScanActions.toDrive(ctx, listOf(c.localUri(s))) }
                            ActionChip(Icons.Filled.Fax, R.string.fax_send) { c.faxFor = s }
                        }
                        Text(stringResource(R.string.ai_on_scan), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                        FlowRow {
                            ActionChip(Icons.Filled.Summarize, R.string.ai_p_summarize) { c.ai(s, ctx.getString(R.string.ai_scan_summary)) }
                            ActionChip(Icons.Filled.Translate, R.string.ai_p_translate_he) { c.ai(s, ctx.getString(R.string.ai_p_translate_he)) }
                            ActionChip(Icons.Filled.Translate, R.string.ai_p_translate_en) { c.ai(s, ctx.getString(R.string.ai_p_translate_en)) }
                            ActionChip(Icons.Filled.Gesture, R.string.ai_handwriting) { c.ai(s, ctx.getString(R.string.ai_handwriting_prompt)) }
                        }
                    }
                }
            }
            if (c.codes.isNotEmpty()) {
                Text(stringResource(R.string.codes_found), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
                c.codes.forEach { code ->
                    ListItem(
                        leadingContent = { Icon(Icons.Filled.QrCode2, null) },
                        headlineContent = { Text(code.value, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp) },
                        trailingContent = {
                            Row {
                                IconButton(onClick = {
                                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("code", code.value))
                                    Toast.makeText(ctx, R.string.copied, Toast.LENGTH_SHORT).show()
                                }) { Icon(Icons.Filled.ContentCopy, stringResource(R.string.copy)) }
                                if (code.isUrl) IconButton(onClick = {
                                    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code.value))) } catch (_: Exception) {}
                                }) { Icon(Icons.Filled.OpenInNew, stringResource(R.string.open)) }
                            }
                        }
                    )
                }
            }
            val ans = c.aiAnswer
            if (ans != null) {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        if (c.aiRunning) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else {
                            SelectionContainer { Text(ans, style = LocalTextStyle.current.copy(textDirection = TextDirection.Content)) }
                            Row {
                                TextButton(onClick = { AiShare.copyToClipboard(ctx, ans); Toast.makeText(ctx, R.string.copied, Toast.LENGTH_SHORT).show() }) { Text(stringResource(R.string.copy)) }
                                TextButton(onClick = {
                                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, ans) }, null))
                                }) { Text(stringResource(R.string.share)) }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(30.dp))
        }
    }
    c.faxFor?.let { s -> FaxDialog(act, c, s) }
}

@Composable
fun categoryName(c: String) = stringResource(when (c) {
    "IDs" -> R.string.cat_ids; "Receipts" -> R.string.cat_receipts; "Bills" -> R.string.cat_bills
    "Forms" -> R.string.cat_forms; "Letters" -> R.string.cat_letters; else -> R.string.cat_documents
})

@Composable
fun FaxDialog(act: MainActivity, c: ScanController, s: SavedScan) {
    var number by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf(Prefs.faxDomain) }
    AlertDialog(
        onDismissRequest = { c.faxFor = null },
        icon = { Icon(Icons.Filled.Fax, null) },
        title = { Text(stringResource(R.string.fax_send)) },
        text = {
            Column {
                Surface(shape = RoundedCornerShape(12.dp), color = Color(0x1AFFB300)) {
                    Text(stringResource(R.string.fax_paid_note), fontSize = 12.sp, modifier = Modifier.padding(10.dp))
                }
                OutlinedTextField(number, { number = it.filter { ch -> ch.isDigit() || ch == '+' } }, singleLine = true, label = { Text(stringResource(R.string.fax_number)) },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone))
                OutlinedTextField(domain, { domain = it.trim() }, singleLine = true, label = { Text(stringResource(R.string.fax_domain)) },
                    placeholder = { Text("fax.example.com") }, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.fax_how), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            Button(enabled = number.length >= 6 && domain.contains('.'), onClick = {
                Prefs.faxDomain = domain
                ScanActions.email(act, c.localUri(s), s.name.removeSuffix(".pdf"), "$number@${Prefs.faxDomain}")
                c.faxFor = null
            }) { Text(stringResource(R.string.fax_send_btn)) }
        },
        dismissButton = { TextButton(onClick = { c.faxFor = null }) { Text(stringResource(R.string.cancel)) } }
    )
}

/** Scans library: thumbnails, category filter and full-text search over the recognized text. */
@Composable
fun ScansTab(act: MainActivity) {
    var q by remember { mutableStateOf("") }
    var cat by remember { mutableStateOf<String?>(null) }
    var list by remember { mutableStateOf(Prefs.scans()) }
    LaunchedEffect(act.recents) { list = Prefs.scans() }
    val filtered = remember(list, q, cat) {
        val qq = q.trim().lowercase()
        list.filter { (cat == null || it.category == cat) && (qq.isEmpty() || it.name.lowercase().contains(qq) || Prefs.scanText(it.uri).lowercase().contains(qq)) }
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        OutlinedTextField(q, { q = it }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            placeholder = { Text(stringResource(R.string.scans_search)) }, leadingIcon = { Icon(Icons.Filled.Search, null) }, shape = RoundedCornerShape(28.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
            FilterChip(cat == null, { cat = null }, label = { Text(stringResource(R.string.cat_all)) }); Spacer(Modifier.width(6.dp))
            listOf("IDs", "Receipts", "Bills", "Forms", "Letters", "Documents").forEach { c ->
                FilterChip(cat == c, { cat = if (cat == c) null else c }, label = { Text(categoryName(c)) }); Spacer(Modifier.width(6.dp))
            }
        }
        if (Prefs.expensesFile.exists()) {
            OutlinedButton(onClick = { act.expensesLauncher.launch("expenses.csv") }) {
                Icon(Icons.Filled.TableChart, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.export_expenses))
            }
        }
        if (filtered.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.DocumentScanner, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.outline)
                Text(stringResource(R.string.no_scans), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        filtered.forEach { r ->
            val locked = Prefs.isLocked(r.uri)
            val thumb = remember(r.thumb, locked) { if (locked) null else r.thumb?.let { android.graphics.BitmapFactory.decodeFile(it)?.asImageBitmap() } }
            var menu by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .combinedClickable(onClick = { act.openUri(Uri.parse(r.uri), persist = false) }, onLongClick = { menu = true }).padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(width = 48.dp, height = 62.dp).clip(RoundedCornerShape(8.dp)).background(Color.White)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                    if (thumb != null) Image(thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Icon(if (locked) Icons.Filled.Lock else Icons.Filled.DocumentScanner, null, tint = Color(0xFFC62839))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text(categoryName(r.category) + " · " + stringResource(R.string.n_pages, r.pages) + " · " +
                        DateUtils.getRelativeTimeSpanString(r.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.edit_scan)) }, leadingIcon = { Icon(Icons.Filled.Tune, null) },
                            onClick = {
                                menu = false
                                if (locked) Lock.authenticate(act, act.getString(R.string.unlock_title)) { ok -> if (ok) act.scan.editSaved(Uri.parse(r.uri), r.name) }
                                else act.scan.editSaved(Uri.parse(r.uri), r.name)
                            })
                        DropdownMenuItem(text = { Text(stringResource(R.string.remove_from_list)) }, leadingIcon = { Icon(Icons.Filled.Close, null) },
                            onClick = { menu = false; Prefs.removeScan(r.uri); list = Prefs.scans() })
                    }
                }
            }
        }
        Spacer(Modifier.height(90.dp))
    }
}

/** Scans section in the app settings. */
@Composable
fun ScanSettings(act: MainActivity) {
    var folder by remember { mutableStateOf(Prefs.scansFolder) }
    LaunchedEffect(act.folderVersion) { folder = Prefs.scansFolder }
    var byCat by remember { mutableStateOf(Prefs.scansByCategory) }
    var drive by remember { mutableStateOf(Prefs.driveBackup) }
    var aiCls by remember { mutableStateOf(Prefs.aiClassify) }
    Text(stringResource(R.string.scans_settings), fontWeight = FontWeight.SemiBold)
    Text(
        if (folder.isBlank()) stringResource(R.string.scan_save_ask) else stringResource(R.string.scan_folder_is, Uri.parse(folder).lastPathSegment?.substringAfterLast(':') ?: folder),
        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Row {
        OutlinedButton(onClick = { act.scansFolderLauncher.launch(null) }) { Text(stringResource(R.string.choose_folder)) }
        if (folder.isNotBlank()) TextButton(onClick = { Prefs.scansFolder = ""; folder = "" }) { Text(stringResource(R.string.ask_each_time)) }
    }
    var q by remember { mutableStateOf(Prefs.imageQuality) }
    Text(stringResource(R.string.img_quality), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
    QualityChips(q) { q = it; Prefs.imageQuality = it }
    var ed by remember { mutableStateOf(Prefs.editImages) }
    SwitchRow(stringResource(R.string.edit_images_setting), ed) { ed = it; Prefs.editImages = it }
    SwitchRow(stringResource(R.string.scans_by_category), byCat) { byCat = it; Prefs.scansByCategory = it }
    SwitchRow(stringResource(R.string.drive_auto), drive) { drive = it; Prefs.driveBackup = it }
    SwitchRow(stringResource(R.string.ai_classify), aiCls) { aiCls = it; Prefs.aiClassify = it }
    var aiRec by remember { mutableStateOf(Prefs.aiReceipts) }
    SwitchRow(stringResource(R.string.ai_receipts), aiRec) { aiRec = it; Prefs.aiReceipts = it }
    Text(stringResource(R.string.ai_classify_note), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
