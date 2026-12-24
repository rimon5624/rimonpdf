@file:OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.rimon.pdf

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color as AColor
import android.graphics.PointF
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.rimon.pdf.pdf.*
import com.rimon.pdf.ui.*
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class ViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_SEARCH = "search"
        const val EXTRA_PAGE = "page"
        const val EXTRA_CATEGORY = "category"
        const val EXTRA_DRAFT = "draft"
    }

    lateinit var session: DocSession
    lateinit var docView: PdfDocView
    val ui = ViewerUi()
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speakPage = 0
    private var pendingExtract: File? = null

    private val saveAsLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) lifecycleScope.launch {
            val fin = finishAfterSave
            finishAfterSave = false
            val ok = session.saveTo(uri)
            toast(if (ok) R.string.saved else R.string.save_failed)
            if (ok && fin) finish()
        } else finishAfterSave = false
    }
    private var finishAfterSave = false

    private val extractLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val f = pendingExtract
        if (uri != null && f != null) lifecycleScope.launch {
            session.busy = getString(R.string.saving)
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { try { SafeIo.copyToUri(this@ViewerActivity, f, uri); true } catch (e: Exception) { false } }
            session.busy = null
            toast(if (ok) R.string.saved else R.string.save_failed)
        }
        pendingExtract = null
    }

    private val imageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val at = ui.pendingImageAt
        ui.pendingImageAt = null
        if (uri == null || at == null) return@registerForActivityResult
        if (!Prefs.editImages) { placeImage(ScanPage(uri, PageEdit.ORIGINAL), at.first, at.second); return@registerForActivityResult }
        lifecycleScope.launch {
            val local = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    val f = File(cacheDir, "imgin/img_${System.currentTimeMillis()}").apply { parentFile?.mkdirs() }
                    contentResolver.openInputStream(uri)!!.use { i -> FileOutputStream(f).use { i.copyTo(it) } }
                    Uri.fromFile(f)
                } catch (e: Throwable) { null }
            } ?: run { toast(R.string.error_generic); return@launch }
            ui.scanReview = ScanReviewState(
                listOf(ScanPage(local, PageEdit.ORIGINAL)), ScanOptions(quality = Prefs.imageQuality),
                onDone = { done -> ui.scanReview = null; done.firstOrNull()?.let { placeImage(it, at.first, at.second) } },
                onCancel = { ui.scanReview = null }, title = R.string.review_title_image, imagesMode = true, single = true
            )
        }
    }

    private val appendLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifecycleScope.launch {
            if (!session.awaitReady()) return@launch
            val tmp = File(cacheDir, "append_${System.currentTimeMillis()}.pdf")
            // the copy (possibly from the cloud) runs in the background too
            session.fileOp(getString(R.string.working), true, { s, d ->
                try {
                    contentResolver.openInputStream(uri)!!.use { i -> FileOutputStream(tmp).use { i.copyTo(it) } }
                    PdfOps.appendFile(s, tmp, d)
                } finally { tmp.delete() }
            })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val darkUi = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val barStyle = if (darkUi) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        session = DocSession(this, lifecycleScope)
        docView = PdfDocView(this)
        docView.viewMode = try { ViewMode.valueOf(Prefs.viewMode) } catch (e: Exception) { ViewMode.VERTICAL }
        docView.colorMode = try { ColorMode.valueOf(Prefs.colorMode) } catch (e: Exception) { ColorMode.NORMAL }
        docView.textProvider = { session.pageText(it) }
        docView.listener = listener
        docView.penOnly = Prefs.penOnly
        docView.quickDraw = Prefs.quickDraw
        docView.rtlSpreads = Prefs.rtlSpreads
        docView.coverAlone = Prefs.coverAlone
        docView.quickPenStyle.color = Prefs.toolColor(Tool.PEN.name, AColor.parseColor("#1565C0"))
        docView.quickPenStyle.width = Prefs.toolWidth(Tool.PEN.name, 2.2f)
        session.onEngine = { e, keep ->
            val restore = if (keep) -1 else (if (ui.page > 0) ui.page else (Prefs.recent(session.sourceUri.toString())?.page ?: 0))
            docView.setEngine(e, keep, restore.coerceAtMost(e.pageCount - 1))
            if (!keep && restore >= 0) ui.page = restore.coerceAtMost(e.pageCount - 1)
        }
        session.onSizes = { docView.onSizesMeasured() }
        session.onTextReady = { docView.invalidate() }
        applyKeepOn()

        session.pageForDraft = { ui.page }
        pendingExtract = savedInstanceState?.getString("extract")?.let { File(it) }?.takeIf { it.exists() }
        finishAfterSave = savedInstanceState?.getBoolean("finish") ?: false
        val draft = intent.getStringExtra(EXTRA_DRAFT)?.let { Drafts.byName(this, it) }
        val uri = draft?.let { Uri.parse(it.uri) } ?: extractUri(intent)
        if (uri == null || uri.scheme == "draft") { toast(R.string.error_open); finish(); return }
        docUri = uri
        updateSecure()
        setContent {
            RimonTheme {
                // not just an overlay: open sheets and dialogs are separate windows and would stay visible
                if (ui.covered) LockedScreen { askUnlock() } else ViewerScreen(this)
            }
        }
        afterUnlock = { openDoc(uri, draft, savedInstanceState != null) }
        if (needLock()) { ui.covered = true; askUnlock() } else runUnlocked()
    }

    // ---------------- lock ----------------
    private var docUri: Uri? = null
    private var afterUnlock: (() -> Unit)? = null
    private var asking = false
    private fun fileLocked() = docUri?.let { Prefs.isLocked(it.toString()) } == true || Prefs.isLocked(session.sourceUri.toString())
    private fun needLock() = (fileLocked() || Prefs.appLock) && (!Lock.unlocked || (fileLocked() && !ui.opened))

    private fun runUnlocked() { ui.covered = false; afterUnlock?.let { afterUnlock = null; it() } }

    fun askUnlock() {
        if (asking) return
        asking = true
        Lock.authenticate(this, getString(R.string.unlock_title)) { ok -> asking = false; if (ok) runUnlocked() }
    }

    /** No screenshots and no preview in the recent-apps screen for protected documents. */
    fun updateSecure() {
        if (Prefs.appLock || fileLocked()) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onResume() {
        super.onResume()
        if (ui.opened && needLock()) { ui.covered = true; askUnlock() }
    }

    override fun onStop() {
        super.onStop()
        session.flushDraft()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingExtract?.let { outState.putString("extract", it.path) }
        outState.putBoolean("finish", finishAfterSave)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val dark = (newConfig.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val st = if (dark) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = st, navigationBarStyle = st)
    }

    private fun openDoc(uri: Uri, draft: Draft?, recreated: Boolean) {
        ui.opened = true
        if (draft != null) { ui.page = draft.page; session.openDraft(draft) }
        else {
            if (recreated) Drafts.find(this, uri.toString())?.let { ui.page = it.page }
            session.open(uri, recreated)
        }
        session.recordRecentLater()
        OpenDocs.register(this, uri.toString(), session.title)
        if (intent.getStringExtra(EXTRA_CATEGORY) == "SIGN") { ui.category = Category.SIGN; ui.barsVisible = true }
        val q = intent.getStringExtra(EXTRA_SEARCH)
        val pg = intent.getIntExtra(EXTRA_PAGE, -1)
        if (pg >= 0) ui.page = pg
        lifecycleScope.launch {
            snapshotFlowFirstEngine()
            if (pg >= 0) docView.goToPage(pg, false)
            if (!q.isNullOrBlank()) {
                ui.searchQuery = q; ui.searchOpen = true
                session.search(q) { first ->
                    if (pg < 0 || first.page == pg) { docView.currentHit = first.page to first.rect; docView.goToPage(first.page, true, PointF(first.rect.centerX(), first.rect.centerY())) }
                }
            }
        }
    }

    private fun DocSession.recordRecentLater() {
        lifecycleScope.launch {
            snapshotFlowFirstEngine()
            recordRecent(Prefs.recent(sourceUri.toString())?.page ?: 0)
        }
    }

    private suspend fun snapshotFlowFirstEngine() {
        while (session.engine == null && !session.needPassword && session.error == null) kotlinx.coroutines.delay(150)
    }

    private fun extractUri(i: Intent?): Uri? {
        if (i == null) return null
        i.getStringExtra(EXTRA_PATH)?.let { return Uri.fromFile(File(it)) }
        i.data?.let { return it }
        @Suppress("DEPRECATION")
        return i.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
    }

    fun applyKeepOn() {
        if (Prefs.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    fun toast(id: Int) = Toast.makeText(this, id, Toast.LENGTH_SHORT).show()
    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onPause() {
        super.onPause()
        session.sourceUri?.let { Prefs.updateRecentPage(it.toString(), ui.page) }
    }

    override fun onDestroy() {
        super.onDestroy()
        OpenDocs.unregister(taskId)
        tts?.shutdown()
        docView.release()
        session.close()
        // swiping the app away also "finishes" it: unsaved work is only deleted when the user chose to
        if (isFinishing && (!session.dirty || session.discard)) session.cleanup() else session.leaveDraft()
    }

    // ------------------------------------------------------------------
    // Tools
    // ------------------------------------------------------------------

    fun defaultColor(t: Tool): Int = when (t) {
        Tool.HIGHLIGHT, Tool.HIGHLIGHTER -> AColor.parseColor("#FFEB3B")
        Tool.UNDERLINE, Tool.SQUIGGLY -> AColor.parseColor("#1E88E5")
        Tool.STRIKEOUT -> AColor.parseColor("#E53935")
        Tool.TEXT -> AColor.parseColor("#212121")
        Tool.NOTE -> AColor.parseColor("#FBC02D")
        Tool.PEN -> AColor.parseColor("#1565C0")
        Tool.MEASURE_DIST, Tool.MEASURE_AREA -> AColor.parseColor("#1565C0")
        Tool.EDIT_TEXT -> AColor.parseColor("#212121")
        else -> AColor.parseColor("#E53935")
    }

    fun defaultWidth(t: Tool): Float = when (t) {
        Tool.HIGHLIGHTER -> 14f
        Tool.PEN -> 2.2f
        else -> 2f
    }

    fun selectTool(t: Tool) {
        val nt = if (ui.tool == t) Tool.NONE else t
        ui.tool = nt
        docView.tool = nt
        docView.style.color = Prefs.toolColor(nt.name, defaultColor(nt))
        docView.style.width = Prefs.toolWidth(nt.name, defaultWidth(nt))
        docView.style.opacity = 1f
        ui.styleVersion++
        if (nt == Tool.MEASURE_DIST || nt == Tool.MEASURE_AREA) ui.styleOpen = true
        if (nt != Tool.SIGNATURE) ui.pendingSignature = null
        if (nt != Tool.STAMP) ui.pendingStamp = null
    }

    fun setToolColor(c: Int) {
        docView.style.color = c; Prefs.setToolColor(ui.tool.name, c); ui.styleVersion++; docView.invalidate()
        if (ui.tool == Tool.PEN) docView.quickPenStyle.color = c
    }

    fun setToolWidth(w: Float) {
        docView.style.width = w; Prefs.setToolWidth(ui.tool.name, w); ui.styleVersion++
        if (ui.tool == Tool.PEN) docView.quickPenStyle.width = w
    }

    /** S Pen colour/width used when writing without a selected tool (shared with the Pen tool). */
    fun setQuickPen(color: Int? = null, width: Float? = null) {
        color?.let { docView.quickPenStyle.color = it; Prefs.setToolColor(Tool.PEN.name, it) }
        width?.let { docView.quickPenStyle.width = it; Prefs.setToolWidth(Tool.PEN.name, it) }
        if (ui.tool == Tool.PEN) { docView.style.color = docView.quickPenStyle.color; docView.style.width = docView.quickPenStyle.width }
        ui.styleVersion++
    }

    private val listener = object : DocViewListener {
        override fun onPageChanged(page: Int, count: Int) { ui.page = page }
        override fun onEmptyTap() {
            if (ui.tool == Tool.NONE) ui.barsVisible = !ui.barsVisible
        }
        override fun onToolTap(tool: Tool, page: Int, at: PointF) {
            when (tool) {
                Tool.TEXT -> ui.dlg = Dlg.TextInput(page, at, null)
                Tool.NOTE -> ui.dlg = Dlg.NoteInput(page, at, null)
                Tool.SIGNATURE -> {
                    val sig = ui.pendingSignature
                    if (sig != null) placeSignature(sig, page, at) else ui.dlg = Dlg.Signature(page, at)
                }
                Tool.STAMP -> {
                    val st = ui.pendingStamp
                    if (st != null) placeStamp(st.first, st.second, page, at) else ui.dlg = Dlg.Stamp(page, at)
                }
                Tool.IMAGE -> { ui.pendingImageAt = page to at; imageLauncher.launch("image/*") }
                else -> {}
            }
        }
        override fun onAnnotCreated(a: Annot) { session.addAnnot(a); docView.annots = session.annots }
        override fun onAnnotChanged(old: Annot, new: Annot) {
            session.replaceAnnot(old, new); docView.annots = session.annots
            if (ui.selected?.id == old.id) { ui.selected = new }
        }
        override fun onAnnotErased(a: Annot) { session.removeAnnot(a); docView.annots = session.annots }
        override fun onExistingErased(list: List<ExistingAnnot>) { session.eraseExisting(list) }
        override fun onExistingTapped(e: ExistingAnnot) {
            if (e.subtype == "Widget") { ui.dlg = Dlg.Forms; return }
            if (e.subtype == "Link") return
            ui.dlg = Dlg.Existing(e)
        }
        override fun onAnnotSelected(a: Annot?) { ui.selected = a }
        override fun onAnnotDoubleTapped(a: Annot) { editAnnot(a) }
        override fun onTextSelected(page: Int, glyphs: List<Glyph>, anchor: PointF) { ui.textSel = Triple(page, glyphs, anchor) }
        override fun onSelectionCleared() { ui.textSel = null }
        override fun requestPageText(page: Int) { session.requestText(page) }
        override fun onEditTextLine(page: Int, glyphs: List<Glyph>) { ui.dlg = Dlg.EditText(page, glyphs) }
        override fun onPolygonChanged(points: Int) { ui.polyPoints = points }
        override fun onAutoScrollStopped() { ui.autoScrolling = false }
        override fun onStylusSeen() { ui.stylusActive = true }
    }

    fun editAnnot(a: Annot) {
        when (a) {
            is Annot.FreeText -> ui.dlg = Dlg.TextInput(a.page, PointF(a.rect.left, a.rect.top), a)
            is Annot.Note -> ui.dlg = Dlg.NoteInput(a.page, a.at, a)
            is Annot.Replace -> ui.dlg = Dlg.EditText(a.page, emptyList()).also { pendingReplaceEdit = a }
            else -> {}
        }
    }

    var pendingReplaceEdit: Annot.Replace? = null

    fun measureTextHeight(text: String, size: Float, width: Float, bold: Boolean): Float {
        val tp = TextPaint().apply { textSize = size; typeface = if (bold) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT }
        val l = StaticLayout.Builder.obtain(text, 0, text.length, tp, max(10, width.toInt())).setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
        return l.height.toFloat() + 2f
    }

    fun commitText(d: Dlg.TextInput, text: String, size: Float, bold: Boolean, color: Int) {
        val pageW = session.engine?.pageSizes?.getOrNull(d.page)?.width ?: 600f
        if (text.isBlank()) { d.edit?.let { session.removeAnnot(it); docView.annots = session.annots }; return }
        val tp = TextPaint().apply { textSize = size; typeface = if (bold) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT }
        val natural = text.split('\n').maxOf { tp.measureText(it) } + 4f
        val left = d.edit?.rect?.left ?: d.at.x
        val w = d.edit?.rect?.width()?.let { max(it, min(natural, pageW - left - 4f)) } ?: min(natural, max(40f, pageW - left - 8f))
        val h = measureTextHeight(text, size, w, bold)
        val top = d.edit?.rect?.top ?: d.at.y
        val rect = RectF(left, top, left + w, top + h)
        if (d.edit != null) session.replaceAnnot(d.edit, d.edit.copy(text = text, fontSize = size, bold = bold, color = color, rect = rect))
        else session.addAnnot(Annot.FreeText(nextAnnotId(), d.page, color, rect, text, size, bold))
        docView.annots = session.annots
    }

    fun commitNote(d: Dlg.NoteInput, text: String) {
        if (d.edit != null) {
            if (text.isBlank()) session.removeAnnot(d.edit) else session.replaceAnnot(d.edit, d.edit.copy(text = text))
        } else if (text.isNotBlank()) {
            session.addAnnot(Annot.Note(nextAnnotId(), d.page, Prefs.toolColor(Tool.NOTE.name, defaultColor(Tool.NOTE)), PointF(d.at.x - 11f, d.at.y - 11f), text))
        }
        docView.annots = session.annots
    }

    fun placeSignature(path: String, page: Int, at: PointF) {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(path, o)
        val ar = if (o.outWidth > 0) o.outHeight.toFloat() / o.outWidth else 0.4f
        val w = 150f; val h = w * ar
        session.addAnnot(Annot.Image(nextAnnotId(), page, 0, RectF(at.x - w / 2, at.y - h / 2, at.x + w / 2, at.y + h / 2), path, true))
        docView.annots = session.annots
        ui.pendingSignature = path
    }

    fun placeStamp(text: String, color: Int, page: Int, at: PointF) {
        val tp = TextPaint().apply { textSize = 18f; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val w = tp.measureText(text) + 34f; val h = 36f
        session.addAnnot(Annot.Stamp(nextAnnotId(), page, color, RectF(at.x - w / 2, at.y - h / 2, at.x + w / 2, at.y + h / 2), text))
        docView.annots = session.annots
        ui.pendingStamp = text to color
    }

    fun placeImage(p: ScanPage, page: Int, at: PointF) {
        val uri = p.src
        val untouched = p.edit.noPixelChanges() && (p.edit.filter == PageFilter.ORIGINAL || p.edit.filter == PageFilter.AUTO)
        lifecycleScope.launch {
            val f = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                // quality setting: lossless keeps an untouched JPEG byte-for-byte; otherwise decoded at the chosen resolution
                val q = Prefs.imageQuality
                val ts = System.currentTimeMillis()
                try {
                    if (untouched && q == ImgQuality.LOSSLESS && Img.passThroughJpeg(this@ViewerActivity, uri) != 0) {
                        val out = File(filesDir, "images/$ts.jpg").apply { parentFile?.mkdirs() }
                        contentResolver.openInputStream(uri)!!.use { i -> FileOutputStream(out).use { i.copyTo(it) } }
                        val sz = Img.fileSize(out)
                        Triple(out, sz[0], sz[1])
                    } else {
                        val md = if (q == ImgQuality.NORMAL) 1800 else q.maxDim
                        val bmp = (if (untouched) Img.decode(this@ViewerActivity, uri, md)
                            else ScanPipeline.editedBitmap(this@ViewerActivity, p, ScanOptions(quality = q), md)) ?: return@withContext null
                        // an edited picture is opaque (corners filled), so it can be JPEG; transparency only matters for untouched pictures
                        val png = (untouched && bmp.hasAlpha()) || q == ImgQuality.LOSSLESS || p.edit.filter == PageFilter.BW
                        val out = File(filesDir, "images/$ts.${if (png) "png" else "jpg"}").apply { parentFile?.mkdirs() }
                        if (png) Img.writePng(bmp, out) else Img.writeJpeg(bmp, out, q.jpeg)
                        Triple(out, bmp.width, bmp.height).also { bmp.recycle() }
                    }
                } catch (e: Throwable) { null }
            } ?: run { toast(R.string.error_generic); return@launch }
            val pw = session.engine?.pageSizes?.getOrNull(page)?.width ?: 600f
            val w = min(pw * 0.6f, f.second.toFloat()); val h = w * f.third / f.second
            session.addAnnot(Annot.Image(nextAnnotId(), page, 0, RectF(at.x - w / 2, at.y - h / 2, at.x + w / 2, at.y + h / 2), f.first.absolutePath, false))
            docView.annots = session.annots
        }
    }

    // ------------------------------------------------------------------
    // v1.1 actions
    // ------------------------------------------------------------------

    fun toggleFileLock() {
        val u = session.sourceUri?.toString() ?: return
        val now = !Prefs.isLocked(u)
        if (now && !Lock.available(this)) { toast(R.string.lock_unavailable); return }
        Prefs.setLocked(u, now)
        updateSecure()
        toast(if (now) R.string.file_locked else R.string.file_unlocked)
    }

    private val newTabLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {
                try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            }
            openInNewTab(uri)
        }
    }
    fun openNewTab() = newTabLauncher.launch(arrayOf("application/pdf"))
    fun openInNewTab(uri: Uri) {
        val flags = UriAccess.flags(this, uri) ?: run { toast(R.string.access_expired); return }
        try { startActivity(Intent(this, ViewerActivity::class.java).setData(uri).addFlags(flags)) }
        catch (e: Exception) { toast(R.string.access_expired) }
    }

    // ---- compare ----
    private val compareLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { runCompare(it) } }
    fun pickCompare() = compareLauncher.launch(arrayOf("application/pdf"))
    private fun runCompare(uri: Uri) {
        lifecycleScope.launch {
            session.busy = getString(R.string.comparing)
            try {
                val other = File(cacheDir, "compare_${System.currentTimeMillis()}.pdf")
                val mine = session.cur
                val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    contentResolver.openInputStream(uri)!!.use { i -> FileOutputStream(other).use { i.copyTo(it) } }
                    PdfTools.compare(mine, other) { d, n -> runOnUiThread { ui.progress = d to n } }
                }
                ui.diffs = res
                docView.searchHits = res.filter { !it.added }.flatMap { d -> d.rects.map { d.page to it } }.groupBy({ it.first }, { it.second })
                ui.dlg = Dlg.Compare
            } catch (e: Exception) { toast(e.message ?: getString(R.string.error_generic)) }
            ui.progress = null; session.busy = null
        }
    }

    // ---- export annotations ----
    private val exportTxtLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri -> uri?.let { writeExport(it, false) } }
    private val exportDocxLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.wordprocessingml.document")) { uri -> uri?.let { writeExport(it, true) } }
    fun exportAnnotations(docx: Boolean) {
        val base = session.title.removeSuffix(".pdf").removeSuffix(".PDF") + "_annotations"
        if (docx) exportDocxLauncher.launch("$base.docx") else exportTxtLauncher.launch("$base.txt")
    }
    private fun writeExport(uri: Uri, docx: Boolean) {
        lifecycleScope.launch {
            session.busy = getString(R.string.working)
            try {
                val entries = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { PdfTools.collectAnnotations(session.cur, session.annots) }
                val pageWord = getString(R.string.page_n, 0).replace("0", "%d")
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    contentResolver.openOutputStream(uri, "wt")!!.use { out ->
                        if (docx) {
                            val blocks = ArrayList<Pair<String, Int>>()
                            blocks.add(session.title to 1)
                            entries.forEach { e ->
                                blocks.add((String.format(pageWord, e.page + 1) + " · " + e.type) to 2)
                                if (e.text.isNotBlank()) blocks.add("\u201C" + e.text + "\u201D" to 0)
                                if (e.comment.isNotBlank()) blocks.add(e.comment to 0)
                            }
                            DocxWriter.write(out, blocks)
                        } else {
                            val sb = StringBuilder(session.title).append("\n\n")
                            entries.forEach { e ->
                                sb.append(String.format(pageWord, e.page + 1)).append(" · ").append(e.type).append('\n')
                                if (e.text.isNotBlank()) sb.append("  \"").append(e.text).append("\"\n")
                                if (e.comment.isNotBlank()) sb.append("  ").append(e.comment).append('\n')
                                sb.append('\n')
                            }
                            out.write(sb.toString().toByteArray(Charsets.UTF_8))
                        }
                    }
                }
                toast(getString(R.string.exported_n, entries.size))
            } catch (e: Exception) { toast(R.string.error_generic) }
            session.busy = null
        }
    }

    // ---- export pages as images ----
    private var pendingImages: Triple<List<Int>, Boolean, Int>? = null
    private val treeLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val p = pendingImages; pendingImages = null
        if (uri != null && p != null) lifecycleScope.launch {
            session.busy = getString(R.string.working)
            try {
                val n = session.pagesToImages(uri, p.first, p.second, p.third) { d, t -> runOnUiThread { ui.progress = d to t } }
                toast(getString(R.string.images_saved, n))
            } catch (e: Exception) { toast(e.message ?: getString(R.string.error_generic)) }
            ui.progress = null; session.busy = null
        }
    }
    fun exportImages(pages: List<Int>, png: Boolean, dpi: Int) { pendingImages = Triple(pages, png, dpi); treeLauncher.launch(null) }

    // ---- scan pages into this document ----
    // Pages come back as images (not Google's ready PDF), so the quality setting, the automatic corrections
    // and the edit screen apply exactly like a normal scan.
    private val scanInsertLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode != android.app.Activity.RESULT_OK) return@registerForActivityResult
        val uris = com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult.fromActivityResultIntent(res.data)?.pages?.map { it.imageUri }
        if (!uris.isNullOrEmpty()) reviewScanned(uris, false)
    }
    private val cameraLauncher = registerForActivityResult(CameraScan()) { uris -> if (uris.isNotEmpty()) reviewScanned(uris, true) }

    private fun reviewScanned(uris: List<Uri>, findEdges: Boolean) {
        val o = Prefs.scanOptions().copy(mode = ScanMode.DOCUMENT, splitBlank = false, smartName = false, dateStamp = false)
        val pages = uris.map { ScanPage(it, PageEdit.defaults(o).let { e -> if (findEdges) e.copy(autoCrop = true) else e }) }
        if (o.review) ui.scanReview = ScanReviewState(pages, o, onDone = { done -> ui.scanReview = null; if (done.isNotEmpty()) insertScanned(done, o) }, onCancel = { ui.scanReview = null })
        else insertScanned(pages, o)
    }

    private fun insertScanned(pages: List<ScanPage>, o: ScanOptions) {
        val after = ui.page
        session.fileOp(getString(R.string.scan_processing), true, { s, d ->
            val outs = ScanPipeline.process(this, pages, o, File(cacheDir, "scanout").apply { mkdirs() }) { _, _, _ -> }
            val f = outs.firstOrNull()?.file ?: throw java.io.IOException("scan")
            try { ScanPipeline.insertAfter(s, f, after, d) } finally { f.delete() }
        }) { toast(R.string.pages_inserted) }
    }

    fun scanIntoDocument() {
        if (Prefs.ownCamera) { cameraLauncher.launch(0); return }
        val o = com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setResultFormats(com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.SCANNER_MODE_FULL).build()
        com.google.mlkit.vision.documentscanner.GmsDocumentScanning.getClient(o).getStartScanIntent(this)
            .addOnSuccessListener { scanInsertLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener { cameraLauncher.launch(0) }
    }

    // ---- PDF/A ----
    private val pdfaLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) lifecycleScope.launch {
            if (!session.awaitReady()) return@launch
            session.busy = getString(R.string.working)
            val out = File(cacheDir, "extract_pdfa_${System.currentTimeMillis()}.pdf")
            val ok = try {
                val src = session.flatten(); val title = session.title.removeSuffix(".pdf").removeSuffix(".PDF")
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    PdfA.export(this@ViewerActivity, src, out, title) { d, n -> runOnUiThread { ui.progress = d to n } }
                    SafeIo.copyToUri(this@ViewerActivity, out, uri)
                }
                true
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { e.printStackTrace(); false } finally { out.delete() }
            ui.progress = null; session.busy = null
            toast(if (ok) R.string.saved else R.string.save_failed)
        }
    }
    fun exportPdfA() = pdfaLauncher.launch(suggestName().dropLast(4) + "_archive.pdf")

    // ---- OCR ----
    fun runOcr(pages: List<Int>, skipText: Boolean) {
        var count = 0
        session.fileOp(getString(R.string.ocr_running), false, { s, d ->
            count = Ocr.run(this, s, d, pages, skipText) { k, t -> runOnUiThread { ui.progress = k to t } }
        }) { ui.progress = null; toast(getString(R.string.ocr_done, count)) }
    }

    // ---- redaction ----
    fun applyRedactions() = session.fileOp(getString(R.string.working), false, { s, d -> s.copyTo(d, true) })

    // ---- digital signature ----
    private var pendingSign: Triple<CharArray, String, String>? = null
    private val signSaveLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val p = pendingSign; pendingSign = null
        if (uri != null && p != null) lifecycleScope.launch {
            session.busy = getString(R.string.signing)
            try {
                warnSigned()
                val f = session.flatten()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    contentResolver.openOutputStream(uri, "wt")!!.use { DigitalSign.sign(f, it, p.first, p.second, p.third) }
                }
                toast(R.string.signed_ok)
                openInNewTab(uri)
            } catch (e: Exception) {
                toast(if ((e.message ?: "").contains("password", true) || e is java.io.IOException) getString(R.string.wrong_password) else (e.message ?: getString(R.string.error_generic)))
            }
            session.busy = null
        }
    }
    fun startSign(password: CharArray, reason: String, location: String) {
        pendingSign = Triple(password, reason, location)
        signSaveLauncher.launch(session.title.removeSuffix(".pdf").removeSuffix(".PDF") + "_signed.pdf")
    }
    private var pendingP12: CharArray? = null
    private val p12Launcher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val pw = pendingP12; pendingP12 = null
        if (uri != null && pw != null) {
            try {
                val name = contentResolver.openInputStream(uri)!!.use { DigitalSign.importP12(it, pw) }
                Prefs.certName = name; toast(getString(R.string.cert_imported, name))
            } catch (e: Exception) { toast(R.string.cert_import_failed) }
        }
    }
    fun importP12(pw: CharArray) { pendingP12 = pw; p12Launcher.launch(arrayOf("application/x-pkcs12", "application/octet-stream", "*/*")) }

    // ---- AI ----
    fun shareUri(f: File): Uri = FileProvider.getUriForFile(this, "$packageName.files", f)

    suspend fun pageImageFile(page: Int): File = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val src = session.finalFile()
        val out = File(cacheDir, "share/${session.title.removeSuffix(".pdf")}_p${page + 1}.jpg").apply { parentFile?.mkdirs() }
        android.os.ParcelFileDescriptor.open(src, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            android.graphics.pdf.PdfRenderer(pfd).use { r ->
                r.openPage(page).use { pg ->
                    val sc = minOf(200f / 72f, 2600f / maxOf(pg.width, pg.height))
                    val b = android.graphics.Bitmap.createBitmap((pg.width * sc).toInt(), (pg.height * sc).toInt(), android.graphics.Bitmap.Config.ARGB_8888)
                    b.eraseColor(AColor.WHITE)
                    pg.render(b, null, android.graphics.Matrix().apply { postScale(sc, sc) }, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    FileOutputStream(out).use { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
                }
            }
        }
        out
    }

    fun pasteAsNote(text: String) {
        if (text.isBlank()) { toast(R.string.clipboard_empty); return }
        val n = session.annots.count { it is Annot.Note && it.page == ui.page }
        session.addAnnot(Annot.Note(nextAnnotId(), ui.page, AColor.parseColor("#7E57C2"), PointF(24f + n * 26f, 24f), text))
        docView.annots = session.annots
        toast(R.string.note_added)
    }

    fun clipboardText(): String {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() ?: ""
    }

    // ------------------------------------------------------------------
    // Text selection actions
    // ------------------------------------------------------------------

    fun selectionText(): String {
        val s = ui.textSel ?: return ""
        val t = session.pageText(s.first) ?: return ""
        return t.logicalText(s.second)
    }

    fun markupSelection(type: MarkupType) {
        val s = ui.textSel ?: return
        val t = session.pageText(s.first) ?: return
        val rects = t.lineRects(s.second)
        val tool = when (type) { MarkupType.HIGHLIGHT -> Tool.HIGHLIGHT; MarkupType.UNDERLINE -> Tool.UNDERLINE; MarkupType.STRIKEOUT -> Tool.STRIKEOUT; MarkupType.SQUIGGLY -> Tool.SQUIGGLY }
        if (rects.isNotEmpty()) session.addAnnot(Annot.Markup(nextAnnotId(), s.first, Prefs.toolColor(tool.name, defaultColor(tool)), type, rects, t.logicalText(s.second)))
        docView.annots = session.annots
        docView.clearTextSelection(); ui.textSel = null
    }

    fun copySelection() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("text", selectionText()))
        toast(R.string.copied)
        docView.clearTextSelection(); ui.textSel = null
    }

    fun shareText(text: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }, null))
    }

    // ------------------------------------------------------------------
    // File actions
    // ------------------------------------------------------------------

    fun save(thenFinish: Boolean = false, signedOk: Boolean = false) {
        lifecycleScope.launch {
            session.busy = getString(R.string.saving)
            session.awaitMeta()
            if (session.signed && session.dirty && !signedOk) { session.busy = null; ui.dlg = Dlg.SignedWarning(thenFinish); return@launch }
            val ok = if (session.canWriteSource()) session.save() else false
            session.busy = null
            if (ok) { toast(R.string.saved); if (thenFinish) finish() }
            else { finishAfterSave = thenFinish; saveAsLauncher.launch(suggestName()) }
        }
    }

    fun saveAs() = saveAsLauncher.launch(suggestName())

    /** Keeps the signed original untouched. */
    fun saveCopy(thenFinish: Boolean) {
        finishAfterSave = thenFinish
        saveAsLauncher.launch(suggestName().dropLast(4) + "_" + getString(R.string.edited_suffix) + ".pdf")
    }

    private fun warnSigned() { if (session.signed && session.dirty) Toast.makeText(this, R.string.signed_warn_short, Toast.LENGTH_LONG).show() }

    fun suggestName(): String = session.title.let { if (it.endsWith(".pdf", true)) it else "$it.pdf" }

    fun share() {
        lifecycleScope.launch {
            warnSigned()
            session.busy = getString(R.string.preparing)
            try {
                val f = session.shareFile()
                val uri = FileProvider.getUriForFile(this@ViewerActivity, "$packageName.files", f)
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "application/pdf"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, getString(R.string.share)))
            } catch (e: Exception) { toast(R.string.error_generic) }
            session.busy = null
        }
    }

    fun print() {
        lifecycleScope.launch {
            try {
                val f = session.finalFile()
                val pm = getSystemService(Context.PRINT_SERVICE) as PrintManager
                pm.print(session.title, FilePrintAdapter(f, session.title), PrintAttributes.Builder().build())
            } catch (e: Exception) { toast(R.string.error_generic) }
        }
    }

    fun extractPages(pages: List<Int>) {
        lifecycleScope.launch {
            session.busy = getString(R.string.working)
            try {
                val src = session.flatten()
                val out = File(cacheDir, "extract_${System.currentTimeMillis()}.pdf")
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { PdfOps.extractPages(src, out, pages) }
                pendingExtract = out
                extractLauncher.launch(session.title.removeSuffix(".pdf") + "_pages.pdf")
            } catch (e: Exception) { toast(R.string.error_generic) }
            session.busy = null
        }
    }

    fun appendPdf() = appendLauncher.launch(arrayOf("application/pdf"))

    // ------------------------------------------------------------------
    // Read aloud
    // ------------------------------------------------------------------

    fun toggleSpeak() {
        if (ui.speaking) { tts?.stop(); ui.speaking = false; return }
        if (tts == null) {
            tts = TextToSpeech(this) { st ->
                ttsReady = st == TextToSpeech.SUCCESS
                if (ttsReady) startSpeaking(ui.page) else toast(R.string.tts_unavailable)
            }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onError(id: String?) { runOnUiThread { ui.speaking = false } }
                override fun onDone(id: String?) {
                    runOnUiThread {
                        if (ui.speaking && speakPage + 1 < session.pageCount) {
                            docView.goToPage(speakPage + 1); startSpeaking(speakPage + 1)
                        } else ui.speaking = false
                    }
                }
            })
        } else if (ttsReady) startSpeaking(ui.page)
    }

    private fun startSpeaking(page: Int) {
        speakPage = page
        ui.speaking = true
        lifecycleScope.launch {
            val text = session.textOfPage(page)
            val heb = text.count { isRtlChar(it) } > text.length / 10
            tts?.setLanguage(if (heb) Locale("iw", "IL") else Locale.getDefault())
            if (text.isBlank()) {
                if (page + 1 < session.pageCount && ui.speaking) { docView.goToPage(page + 1); startSpeaking(page + 1) } else ui.speaking = false
                return@launch
            }
            val chunks = text.chunked(3800)
            chunks.forEachIndexed { i, c ->
                tts?.speak(c, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, if (i == chunks.size - 1) "p$page" else "p${page}_$i")
            }
        }
    }

    fun speakText(text: String) {
        if (tts == null) {
            tts = TextToSpeech(this) { st -> ttsReady = st == TextToSpeech.SUCCESS; if (ttsReady) speakText(text) }
            return
        }
        val heb = text.count { isRtlChar(it) } > text.length / 10
        tts?.setLanguage(if (heb) Locale("iw", "IL") else Locale.getDefault())
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sel")
    }
}

// ======================================================================
// Compose screen
// ======================================================================
