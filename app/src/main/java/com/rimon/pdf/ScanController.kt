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
        if (Prefs.ownCamera) { act.cameraLauncher.launch(if (o.mode == ScanMode.ID_CARD) 2 else 0); return }
        val b = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
        if (o.mode == ScanMode.ID_CARD) b.setPageLimit(2)
        GmsDocumentScanning.getClient(b.build()).getStartScanIntent(act)
            .addOnSuccessListener { sender -> act.scanLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener { act.cameraLauncher.launch(if (o.mode == ScanMode.ID_CARD) 2 else 0) }     // no Google scanner on this phone: use our camera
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

    /** Pictures from the app's own camera: the desk around the page is still there, so edges are looked for. */
    fun onCamera(uris: List<Uri>) {
        if (uris.isEmpty()) return
        opts = Prefs.scanOptions(); pageImages = uris; nameOverride = null; reviewKind = SCAN
        startPages(uris.map { ScanPage(it, PageEdit.defaults(opts).copy(autoCrop = true)) }, opts.review)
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
