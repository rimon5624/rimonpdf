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

enum class Category { VIEW, ANNOTATE, DRAW, SIGN, TOOLS }

sealed class Dlg {
    data object None : Dlg()
    data class TextInput(val page: Int, val at: PointF, val edit: Annot.FreeText?) : Dlg()
    data class NoteInput(val page: Int, val at: PointF, val edit: Annot.Note?) : Dlg()
    data class Signature(val page: Int, val at: PointF?) : Dlg()
    data class Stamp(val page: Int, val at: PointF?) : Dlg()
    data object Panel : Dlg()
    data object Pages : Dlg()
    data object Forms : Dlg()
    data object Settings : Dlg()
    data object SetPassword : Dlg()
    data object Info : Dlg()
    data object GoTo : Dlg()
    data object Compress : Dlg()
    data class Existing(val e: ExistingAnnot) : Dlg()
    data object ConfirmExit : Dlg()
    data object Help : Dlg()
    data class EditText(val page: Int, val glyphs: List<Glyph>) : Dlg()
    data object Ocr : Dlg()
    data class Ai(val text: String?) : Dlg()
    data object Compare : Dlg()
    data object Marks : Dlg()
    data object DigitalSign : Dlg()
    data object Reflow : Dlg()
    data object ExportAnnots : Dlg()
    data object ExportImages : Dlg()
    data object Calibrate : Dlg()
    data object Profile : Dlg()
    data object AutoScroll : Dlg()
    data class SignedWarning(val thenFinish: Boolean) : Dlg()
}

class ViewerUi {
    /** "Scan pages into this document": edit screen before inserting (null = closed). */
    var scanReview by mutableStateOf<ScanReviewState?>(null)
    var barsVisible by mutableStateOf(true)
    var page by mutableStateOf(0)
    var category by mutableStateOf(Category.VIEW)
    var tool by mutableStateOf(Tool.NONE)
    var styleOpen by mutableStateOf(false)
    var dlg by mutableStateOf<Dlg>(Dlg.None)
    var textSel by mutableStateOf<Triple<Int, List<Glyph>, PointF>?>(null)
    var selected by mutableStateOf<Annot?>(null)
    var searchOpen by mutableStateOf(false)
    var searchQuery by mutableStateOf("")
    var hitIndex by mutableStateOf(0)
    var pendingSignature by mutableStateOf<String?>(null)
    var pendingStamp by mutableStateOf<Pair<String, Int>?>(null)
    var pendingImageAt by mutableStateOf<Pair<Int, PointF>?>(null)
    var speaking by mutableStateOf(false)
    var styleVersion by mutableStateOf(0)
    var polyPoints by mutableStateOf(0)
    var autoScrolling by mutableStateOf(false)
    var progress by mutableStateOf<Pair<Int, Int>?>(null)
    var diffs by mutableStateOf<List<DiffItem>?>(null)
    var cropOn by mutableStateOf(false)
    var opened by mutableStateOf(false)
    /** Lock screen over the document. */
    var covered by mutableStateOf(false)
    var bottomBarPx by mutableStateOf(0)
    /** Pixels of the window that are NOT covered by our root (already inset by the system). */
    var rootTopPx by mutableStateOf(0)
    var rootGapPx by mutableStateOf(0)
    var stylusActive by mutableStateOf(false)
    var quickPaletteOpen by mutableStateOf(false)
}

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
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        val o = Prefs.scanOptions().copy(mode = ScanMode.DOCUMENT, splitBlank = false, smartName = false, dateStamp = false)
        val pages = uris.map { ScanPage(it, PageEdit.defaults(o)) }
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
        val o = com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setResultFormats(com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.SCANNER_MODE_FULL).build()
        com.google.mlkit.vision.documentscanner.GmsDocumentScanning.getClient(o).getStartScanIntent(this)
            .addOnSuccessListener { scanInsertLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener { toast(R.string.scanner_unavailable) }
    }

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
        if (session.signed && session.dirty && !signedOk) { ui.dlg = Dlg.SignedWarning(thenFinish); return }
        lifecycleScope.launch {
            session.busy = getString(R.string.saving)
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

@Composable
fun ViewerScreen(act: ViewerActivity) {
    val s = act.session
    val ui = act.ui
    val view = act.docView
    val scope = rememberCoroutineScope()

    // sync state into the view
    LaunchedEffect(s.annots) { view.annots = s.annots }
    LaunchedEffect(s.existing) { view.existing = s.existing }
    LaunchedEffect(s.bookmarks) { view.bookmarkedPages = s.bookmarks }
    LaunchedEffect(s.measureScale) { view.measureScale = s.measureScale }
    LaunchedEffect(s.searchResults) {
        view.searchHits = s.searchResults.groupBy({ it.page }, { it.rect })
    }

    BackHandler {
        when {
            ui.dlg != Dlg.None -> ui.dlg = Dlg.None
            ui.textSel != null -> { view.clearTextSelection(); ui.textSel = null }
            ui.selected != null -> view.selectAnnot(null)
            ui.searchOpen -> { ui.searchOpen = false; s.clearSearch(); view.currentHit = null }
            ui.tool != Tool.NONE -> act.selectTool(Tool.NONE)
            s.dirty -> ui.dlg = Dlg.ConfirmExit
            else -> act.finish()
        }
    }

    val dark = isAppDark()
    LaunchedEffect(dark) { view.darkBackground = dark }
    val rootView = androidx.compose.ui.platform.LocalView.current
    Box(Modifier.fillMaxSize().background(if (dark) Color(0xFF121011) else Color(0xFFE4E1E2))
        .onGloballyPositioned { c ->
            val y = c.positionInWindow().y.toInt()
            ui.rootTopPx = y.coerceAtLeast(0)
            ui.rootGapPx = (rootView.rootView.height - (y + c.size.height)).coerceAtLeast(0)
        }) {
        AndroidView(factory = { (view.parent as? android.view.ViewGroup)?.removeView(view); view }, modifier = Modifier.fillMaxSize())

        // ---------------- top bar ----------------
        AnimatedVisibility(
            visible = ui.barsVisible || ui.searchOpen || ui.tool != Tool.NONE,
            enter = slideInVertically { -it } + fadeIn(), exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            if (ui.searchOpen) SearchBar(act) else TopBar(act)
        }

        // ---------------- page chip ----------------
        if (s.pageCount > 0) {
            Surface(
                shape = RoundedCornerShape(50), color = Color(0xCC222222),
                modifier = Modifier.align(Alignment.BottomStart)
                    .padding(start = 14.dp, bottom = if (ui.barsVisible || ui.tool != Tool.NONE) with(LocalDensity.current) { ui.bottomBarPx.toDp() } + 12.dp else bottomInset(ui) + 16.dp)
                    .clickable { ui.dlg = Dlg.GoTo }
            ) {
                Text("${ui.page + 1} / ${s.pageCount}", color = Color.White, fontSize = 13.sp,
                    style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            }
        }

        // ---------------- bottom toolbar ----------------
        AnimatedVisibility(
            visible = ui.barsVisible || ui.tool != Tool.NONE,
            enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) { BottomTools(act) }

        // ---------------- selection popups ----------------
        ui.textSel?.let { sel -> TextSelectionPopup(act, sel.third) }
        ui.selected?.let { a -> AnnotPopup(act, a) }
        ToolBanners(act)
        QuickPenButton(act)

        // ---------------- read aloud bar ----------------
        if (ui.speaking) {
            Surface(
                shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primaryContainer, shadowElevation = 6.dp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 110.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 4.dp)) {
                    Icon(Icons.Filled.RecordVoiceOver, null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.reading_aloud))
                    IconButton(onClick = { act.toggleSpeak() }) { Icon(Icons.Filled.Stop, stringResource(R.string.stop)) }
                }
            }
        }

        // ---------------- loading / busy ----------------
        if (s.loading || s.busy != null) {
            Box(Modifier.fillMaxSize().background(Color(0x33000000)).clickable(enabled = true, onClick = {}), contentAlignment = Alignment.Center) {
                Surface(shape = RoundedCornerShape(20.dp), shadowElevation = 8.dp) {
                    Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(28.dp))
                        Spacer(Modifier.width(16.dp))
                        Text(s.busy ?: stringResource(R.string.loading))
                    }
                }
            }
        }
    }

    // ---------------- dialogs ----------------
    if (s.needPassword) OpenPasswordDialog(act)
    s.draftFound?.let { d -> DraftDialog(d.time, { s.answerDraft(true) }, { s.answerDraft(false) }) }
    s.error?.let { err ->
        AlertDialog(onDismissRequest = { s.error = null },
            title = { Text(stringResource(R.string.error_title)) },
            text = { Text(err) },
            confirmButton = { TextButton(onClick = { s.error = null; if (s.engine == null) act.finish() }) { Text(stringResource(R.string.ok)) } })
    }
    ViewerDialogs(act)
    act.ui.scanReview?.let { ScanReviewScreen(it) }
}

@Composable
fun TopBar(act: ViewerActivity) {
    val s = act.session; val ui = act.ui
    var menu by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 4.dp) {
      Column(Modifier.padding(top = topInset(ui))) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { if (s.dirty) ui.dlg = Dlg.ConfirmExit else act.finish() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (s.protectPassword != null || s.restricted) {
                        Icon(Icons.Filled.Lock, null, Modifier.size(14.dp), tint = if (s.protectPassword != null) Rimon else MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                }
                if (s.pageCount > 0) Text(stringResource(R.string.page_of, ui.page + 1, s.pageCount), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { s.undo() }, enabled = s.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.undo)) }
            IconButton(onClick = { s.redo() }, enabled = s.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, stringResource(R.string.redo)) }
            IconButton(onClick = { ui.searchOpen = true }) { Icon(Icons.Filled.Search, stringResource(R.string.search)) }
            Box {
                IconButton(onClick = { act.save() }) { Icon(Icons.Filled.Save, stringResource(R.string.save)) }
                if (s.dirty) Box(Modifier.size(9.dp).clip(CircleShape).background(Rimon).align(Alignment.TopEnd).offset((-6).dp, 8.dp))
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    @Composable fun item(icon: ImageVector, label: Int, onClick: () -> Unit) =
                        DropdownMenuItem(text = { Text(stringResource(label)) }, leadingIcon = { Icon(icon, null) }, onClick = { menu = false; onClick() })
                    item(Icons.Filled.SaveAs, R.string.save_as) { act.saveAs() }
                    item(Icons.Filled.Share, R.string.share) { act.share() }
                    item(Icons.Filled.Print, R.string.print) { act.print() }
                    HorizontalDivider()
                    item(if (s.bookmarks.contains(ui.page)) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder, R.string.toggle_bookmark) { s.toggleBookmark(ui.page) }
                    item(Icons.AutoMirrored.Filled.MenuBook, R.string.contents_panel) { ui.dlg = Dlg.Panel }
                    item(Icons.Filled.GridView, R.string.page_manager) { ui.dlg = Dlg.Pages }
                    item(Icons.Filled.Ballot, R.string.fill_form) { ui.dlg = Dlg.Forms }
                    item(Icons.Filled.Numbers, R.string.go_to_page) { ui.dlg = Dlg.GoTo }
                    item(Icons.Filled.RecordVoiceOver, R.string.read_aloud) { act.toggleSpeak() }
                    HorizontalDivider()
                    item(Icons.Filled.Lock, R.string.password) { ui.dlg = Dlg.SetPassword }
                    item(Icons.Filled.Compress, R.string.compress) { ui.dlg = Dlg.Compress }
                    item(Icons.Filled.NoteAdd, R.string.append_pdf) { act.appendPdf() }
                    HorizontalDivider()
                    item(Icons.Filled.AutoAwesome, R.string.ai_assistant) { ui.dlg = Dlg.Ai(null) }
                    item(Icons.Filled.DocumentScanner, R.string.ocr) { ui.dlg = Dlg.Ocr }
                    item(Icons.Filled.AddAPhoto, R.string.scan_insert) { act.scanIntoDocument() }
                    item(Icons.Filled.Verified, R.string.digital_signature) { ui.dlg = Dlg.DigitalSign }
                    item(Icons.Filled.Difference, R.string.compare) { ui.dlg = Dlg.Compare }
                    item(Icons.Filled.BrandingWatermark, R.string.marks) { ui.dlg = Dlg.Marks }
                    item(Icons.Filled.ChromeReaderMode, R.string.reflow) { ui.dlg = Dlg.Reflow }
                    item(Icons.Filled.PlayCircle, R.string.auto_scroll) { ui.dlg = Dlg.AutoScroll }
                    item(Icons.Filled.Summarize, R.string.export_annots) { ui.dlg = Dlg.ExportAnnots }
                    item(Icons.Filled.Collections, R.string.export_images) { ui.dlg = Dlg.ExportImages }
                    item(if (Prefs.isLocked(s.sourceUri.toString())) Icons.Filled.LockOpen else Icons.Filled.Fingerprint,
                        if (Prefs.isLocked(s.sourceUri.toString())) R.string.unlock_file else R.string.lock_file) { act.toggleFileLock() }
                    HorizontalDivider()
                    item(Icons.Filled.Settings, R.string.view_settings) { ui.dlg = Dlg.Settings }
                    item(Icons.Filled.Info, R.string.doc_info) { ui.dlg = Dlg.Info }
                    item(Icons.Filled.QuestionMark, R.string.help) { ui.dlg = Dlg.Help }
                }
            }
        }
        TabStrip(act)
      }
    }
}

@Composable
fun TabStrip(act: ViewerActivity) {
    val docs = OpenDocs.list
    val myTask = act.taskId
    LaunchedEffect(act.session.title) { OpenDocs.rename(myTask, act.session.title) }
    if (docs.size < 2) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        docs.forEach { d ->
            val me = d.taskId == myTask
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (me) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.padding(end = 6.dp).clickable(enabled = !me) { OpenDocs.switchTo(act, d.taskId) }
            ) {
                Row(Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.PictureAsPdf, null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(4.dp))
                    Text(d.title, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 140.dp),
                        fontWeight = if (me) FontWeight.Bold else FontWeight.Normal)
                    IconButton(onClick = {
                        if (me) { if (act.session.dirty) act.ui.dlg = Dlg.ConfirmExit else act.finishAndRemoveTask() }
                        else d.ref.get()?.let { o -> if (!o.session.dirty) o.finishAndRemoveTask() else OpenDocs.switchTo(act, d.taskId) }
                    }, modifier = Modifier.size(24.dp)) { Icon(Icons.Filled.Close, stringResource(R.string.close), Modifier.size(14.dp)) }
                }
            }
        }
        IconButton(onClick = { act.openNewTab() }, modifier = Modifier.size(30.dp)) { Icon(Icons.Filled.Add, stringResource(R.string.new_tab)) }
    }
}

/** Floating S Pen colour button: shown once a pen was used and no tool is selected. */
@Composable
fun QuickPenButton(act: ViewerActivity) {
    val ui = act.ui
    if (!ui.stylusActive || ui.tool != Tool.NONE || !act.docView.quickDraw) return
    val ver = ui.styleVersion
    val qc = remember(ver) { act.docView.quickPenStyle.color }
    val qw = remember(ver) { act.docView.quickPenStyle.width }
    val bottom = if (ui.barsVisible) with(LocalDensity.current) { ui.bottomBarPx.toDp() } + 16.dp else bottomInset(ui) + 16.dp
    Box(Modifier.fillMaxSize().padding(end = 14.dp, bottom = bottom), contentAlignment = Alignment.BottomEnd) {
        Column(horizontalAlignment = Alignment.End) {
            AnimatedVisibility(ui.quickPaletteOpen) {
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 10.dp, modifier = Modifier.padding(bottom = 10.dp).widthIn(max = 320.dp)) {
                    Column(Modifier.padding(10.dp)) {
                        Text(stringResource(R.string.spen_color), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        FlowRow {
                            palette.forEach { c ->
                                val sel = c == qc
                                Box(Modifier.padding(3.dp).size(if (sel) 32.dp else 28.dp).clip(CircleShape).background(Color(c))
                                    .border(if (sel) 3.dp else 1.dp, if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                                    .clickable { act.setQuickPen(color = c) })
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.thickness), fontSize = 12.sp, modifier = Modifier.width(52.dp))
                            var w by remember(ver) { mutableStateOf(qw) }
                            Slider(w, { w = it; act.setQuickPen(width = it) }, valueRange = 0.5f..12f, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 8.dp,
                modifier = Modifier.size(52.dp).clickable { ui.quickPaletteOpen = !ui.quickPaletteOpen }) {
                Box(contentAlignment = Alignment.Center) {
                    Box(Modifier.size(30.dp).clip(CircleShape).background(Color(qc)).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape))
                    Icon(Icons.Filled.Edit, stringResource(R.string.spen_color), Modifier.size(16.dp),
                        tint = if (androidx.core.graphics.ColorUtils.calculateLuminance(qc) > 0.5) Color.Black else Color.White)
                }
            }
        }
    }
}

@Composable
fun ToolBanners(act: ViewerActivity) {
    val ui = act.ui; val s = act.session; val v = act.docView
    Box(Modifier.fillMaxSize().padding(bottom = 170.dp), contentAlignment = Alignment.BottomCenter) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (s.annots.any { it is Annot.Redact }) {
                Banner(Icons.Filled.FormatColorFill, stringResource(R.string.redact_pending, s.annots.count { it is Annot.Redact })) {
                    Button(onClick = { act.applyRedactions() }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface)) { Text(stringResource(R.string.apply_redaction)) }
                }
            }
            if (ui.polyPoints > 0) {
                Banner(Icons.Filled.SquareFoot, stringResource(R.string.area_points, ui.polyPoints)) {
                    IconButton(onClick = { v.undoPolygonPoint() }) { Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.undo)) }
                    TextButton(onClick = { v.cancelPolygon() }) { Text(stringResource(R.string.cancel)) }
                    Button(enabled = ui.polyPoints >= 3, onClick = { v.finishPolygon() }) { Text(stringResource(R.string.done)) }
                }
            }
            if (ui.autoScrolling) {
                Banner(Icons.Filled.PlayCircle, stringResource(R.string.auto_scroll)) {
                    var sp by remember { mutableStateOf(Prefs.autoScrollSpeed) }
                    IconButton(onClick = { sp = (sp / 1.3f).coerceAtLeast(5f); Prefs.autoScrollSpeed = sp; v.setAutoScrollSpeed(sp) }) { Icon(Icons.Filled.Remove, null) }
                    Text("${sp.roundToInt()}", fontSize = 13.sp)
                    IconButton(onClick = { sp = (sp * 1.3f).coerceAtMost(600f); Prefs.autoScrollSpeed = sp; v.setAutoScrollSpeed(sp) }) { Icon(Icons.Filled.Add, null) }
                    IconButton(onClick = { v.stopAutoScroll() }) { Icon(Icons.Filled.Stop, stringResource(R.string.stop)) }
                }
            }
            val pr = ui.progress
            if (pr != null && s.busy != null) {
                Banner(Icons.Filled.HourglassTop, "${pr.first} / ${pr.second}") {
                    LinearProgressIndicator(progress = { if (pr.second > 0) pr.first.toFloat() / pr.second else 0f }, modifier = Modifier.width(120.dp))
                }
            }
        }
    }
}

@Composable
fun Banner(icon: ImageVector, text: String, actions: @Composable RowScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(18.dp), shadowElevation = 8.dp, tonalElevation = 2.dp, modifier = Modifier.padding(6.dp)) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text(text, fontSize = 13.sp, modifier = Modifier.padding(end = 6.dp))
            actions()
        }
    }
}

@Composable
fun SearchBar(act: ViewerActivity) {
    val s = act.session; val ui = act.ui; val view = act.docView
    fun goHit(i: Int) {
        val list = s.searchResults; if (list.isEmpty()) return
        val idx = ((i % list.size) + list.size) % list.size
        ui.hitIndex = idx
        val h = list[idx]
        view.currentHit = h.page to h.rect
        view.goToPage(h.page, true, PointF(h.rect.centerX(), h.rect.centerY()))
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 4.dp) {
        Column(Modifier.padding(top = topInset(ui))) {
            Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { ui.searchOpen = false; s.clearSearch(); view.currentHit = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                }
                OutlinedTextField(
                    value = ui.searchQuery, onValueChange = { ui.searchQuery = it },
                    singleLine = true, placeholder = { Text(stringResource(R.string.search_hint)) },
                    modifier = Modifier.weight(1f).padding(vertical = 2.dp),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = {
                        ui.hitIndex = 0
                        s.search(ui.searchQuery) { first -> view.currentHit = first.page to first.rect; view.goToPage(first.page, true, PointF(first.rect.centerX(), first.rect.centerY())) }
                    }),
                    shape = RoundedCornerShape(28.dp)
                )
                IconButton(onClick = { goHit(ui.hitIndex - 1) }) { Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.previous)) }
                IconButton(onClick = { goHit(ui.hitIndex + 1) }) { Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.next)) }
            }
            if (s.searching || s.searchResults.isNotEmpty() || ui.searchQuery.isNotEmpty()) {
                Row(Modifier.padding(start = 56.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (s.searching) { CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
                    Text(
                        if (s.searchResults.isEmpty()) (if (s.searching) stringResource(R.string.searching) else stringResource(R.string.no_results))
                        else stringResource(R.string.result_of, ui.hitIndex + 1, s.searchResults.size),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** Top inset for our bars: status bar height minus what the system already reserved. */
@Composable
fun topInset(ui: ViewerUi): androidx.compose.ui.unit.Dp {
    val d = LocalDensity.current
    val raw = WindowInsets.statusBars.getTop(d)
    return with(d) { (raw - ui.rootTopPx).coerceIn(0, 64.dp.roundToPx()).toDp() }
}

/** Bottom inset: navigation bar height counted once, capped (3-button bar = 48dp). */
@Composable
fun bottomInset(ui: ViewerUi): androidx.compose.ui.unit.Dp {
    val d = LocalDensity.current
    val raw = WindowInsets.navigationBars.getBottom(d)
    return with(d) { (raw - ui.rootGapPx).coerceIn(0, 56.dp.roundToPx()).toDp() }
}

data class ToolDef(val tool: Tool, val icon: ImageVector, val label: Int)

fun toolsFor(c: Category): List<ToolDef> = when (c) {
    Category.ANNOTATE -> listOf(
        ToolDef(Tool.TEXT_SELECT, Icons.Filled.HighlightAlt, R.string.t_select_text),
        ToolDef(Tool.HIGHLIGHT, Icons.Filled.BorderColor, R.string.t_highlight),
        ToolDef(Tool.UNDERLINE, Icons.Filled.FormatUnderlined, R.string.t_underline),
        ToolDef(Tool.STRIKEOUT, Icons.Filled.FormatStrikethrough, R.string.t_strike),
        ToolDef(Tool.SQUIGGLY, Icons.Filled.Waves, R.string.t_squiggly),
        ToolDef(Tool.TEXT, Icons.Filled.TextFields, R.string.t_text),
        ToolDef(Tool.NOTE, Icons.Filled.StickyNote2, R.string.t_note),
        ToolDef(Tool.ERASER, Icons.Filled.AutoFixNormal, R.string.t_eraser),
    )
    Category.DRAW -> listOf(
        ToolDef(Tool.PEN, Icons.Filled.Edit, R.string.t_pen),
        ToolDef(Tool.HIGHLIGHTER, Icons.Filled.Highlight, R.string.t_marker),
        ToolDef(Tool.ERASER, Icons.Filled.AutoFixNormal, R.string.t_eraser),
        ToolDef(Tool.RECT, Icons.Filled.CropSquare, R.string.t_rect),
        ToolDef(Tool.ELLIPSE, Icons.Filled.RadioButtonUnchecked, R.string.t_ellipse),
        ToolDef(Tool.LINE, Icons.Filled.HorizontalRule, R.string.t_line),
        ToolDef(Tool.ARROW, Icons.Filled.NorthEast, R.string.t_arrow),
    )
    Category.SIGN -> listOf(
        ToolDef(Tool.SIGNATURE, Icons.Filled.Draw, R.string.t_signature),
        ToolDef(Tool.STAMP, Icons.Filled.Approval, R.string.t_stamp),
        ToolDef(Tool.IMAGE, Icons.Filled.Image, R.string.t_image),
        ToolDef(Tool.TEXT, Icons.Filled.TextFields, R.string.t_text),
    )
    Category.TOOLS -> listOf(
        ToolDef(Tool.EDIT_TEXT, Icons.Filled.EditNote, R.string.t_edit_text),
        ToolDef(Tool.REDACT, Icons.Filled.FormatColorFill, R.string.t_redact),
        ToolDef(Tool.MEASURE_DIST, Icons.Filled.Straighten, R.string.t_measure),
        ToolDef(Tool.MEASURE_AREA, Icons.Filled.SquareFoot, R.string.t_area),
    )
    Category.VIEW -> emptyList()
}

val palette = listOf(
    "#212121", "#FFFFFF", "#E53935", "#D81B60", "#8E24AA", "#3949AB", "#1E88E5", "#00ACC1",
    "#43A047", "#7CB342", "#FFEB3B", "#FFB300", "#FB8C00", "#6D4C41", "#9E9E9E"
).map { AColor.parseColor(it) }

@Composable
fun BottomTools(act: ViewerActivity) {
    val ui = act.ui
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 10.dp,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        modifier = Modifier.onGloballyPositioned { act.ui.bottomBarPx = it.size.height }) {
        Column(Modifier.padding(bottom = bottomInset(ui))) {
            // style strip
            AnimatedVisibility(visible = ui.styleOpen && ui.tool != Tool.NONE && ui.tool != Tool.TEXT_SELECT && ui.tool != Tool.ERASER && ui.tool != Tool.SIGNATURE && ui.tool != Tool.IMAGE && ui.tool != Tool.REDACT && ui.tool != Tool.EDIT_TEXT) {
                StyleStrip(act)
            }
            // tools row
            val tools = toolsFor(ui.category)
            if (tools.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    tools.forEach { td ->
                        ToolChip(td.icon, stringResource(td.label), ui.tool == td.tool) {
                            act.selectTool(td.tool)
                            if (ui.tool == Tool.SIGNATURE && ui.pendingSignature == null) ui.dlg = Dlg.Signature(-1, null)
                            if (ui.tool == Tool.STAMP && ui.pendingStamp == null) ui.dlg = Dlg.Stamp(-1, null)
                        }
                    }
                    if (ui.category == Category.SIGN) {
                        ToolChip(Icons.Filled.Ballot, stringResource(R.string.fill_form), false) { ui.dlg = Dlg.Forms }
                    }
                    if (ui.tool != Tool.NONE && ui.tool != Tool.TEXT_SELECT && ui.tool != Tool.ERASER && ui.tool != Tool.REDACT && ui.tool != Tool.EDIT_TEXT) {
                        Spacer(Modifier.width(4.dp))
                        val c = remember(ui.styleVersion) { act.docView.style.color }
                        Box(
                            Modifier.size(34.dp).clip(CircleShape).background(Color(c))
                                .border(2.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                .clickable { ui.styleOpen = !ui.styleOpen }
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
            // categories
            Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                CatButton(Icons.Filled.Visibility, stringResource(R.string.c_view), ui.category == Category.VIEW) {
                    ui.category = Category.VIEW; act.selectTool(Tool.NONE)
                }
                CatButton(Icons.Filled.BorderColor, stringResource(R.string.c_annotate), ui.category == Category.ANNOTATE) {
                    ui.category = Category.ANNOTATE; if (ui.tool != Tool.NONE) act.selectTool(Tool.NONE)
                }
                CatButton(Icons.Filled.Brush, stringResource(R.string.c_draw), ui.category == Category.DRAW) {
                    ui.category = Category.DRAW; if (ui.tool != Tool.NONE) act.selectTool(Tool.NONE)
                }
                CatButton(Icons.Filled.Draw, stringResource(R.string.c_sign), ui.category == Category.SIGN) {
                    ui.category = Category.SIGN; if (ui.tool != Tool.NONE) act.selectTool(Tool.NONE)
                }
                CatButton(Icons.Filled.Handyman, stringResource(R.string.c_tools), ui.category == Category.TOOLS) {
                    ui.category = Category.TOOLS; if (ui.tool != Tool.NONE) act.selectTool(Tool.NONE)
                }
                CatButton(Icons.Filled.GridView, stringResource(R.string.c_pages), false) { ui.dlg = Dlg.Pages }
            }
        }
    }
}

@Composable
fun ToolChip(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Column(
        Modifier.padding(horizontal = 3.dp).clip(RoundedCornerShape(14.dp)).background(bg).clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp).widthIn(min = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, label, tint = fg, modifier = Modifier.size(22.dp))
        Text(label, fontSize = 10.5.sp, color = fg, maxLines = 1)
    }
}

@Composable
fun CatButton(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val fg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.clip(RoundedCornerShape(50)).background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                .padding(horizontal = 14.dp, vertical = 2.dp)
        ) { Icon(icon, label, tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else fg, modifier = Modifier.size(22.dp)) }
        Text(label, fontSize = 10.5.sp, color = fg, maxLines = 1, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
    }
}

@Composable
fun StyleStrip(act: ViewerActivity) {
    val ui = act.ui
    val st = act.docView.style
    val ver = ui.styleVersion
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            palette.forEach { c ->
                val sel = remember(ver) { st.color } == c
                Box(
                    Modifier.padding(3.dp).size(if (sel) 32.dp else 28.dp).clip(CircleShape).background(Color(c))
                        .border(if (sel) 3.dp else 1.dp, if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                        .clickable { act.setToolColor(c) }
                )
            }
        }
        val widthTools = setOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.RECT, Tool.ELLIPSE, Tool.LINE, Tool.ARROW)
        if (ui.tool in widthTools) {
            var w by remember(ui.tool, ver) { mutableStateOf(st.width) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.thickness), fontSize = 12.sp, modifier = Modifier.width(64.dp))
                Slider(value = w, onValueChange = { w = it; act.setToolWidth(it) },
                    valueRange = if (ui.tool == Tool.HIGHLIGHTER) 6f..30f else 0.5f..12f, modifier = Modifier.weight(1f))
                Text(String.format(Locale.US, "%.1f", w), fontSize = 12.sp, modifier = Modifier.width(36.dp))
            }
        }
        if (ui.tool in setOf(Tool.PEN, Tool.RECT, Tool.ELLIPSE, Tool.LINE, Tool.ARROW)) {
            var op by remember(ui.tool) { mutableStateOf(st.opacity) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.opacity), fontSize = 12.sp, modifier = Modifier.width(64.dp))
                Slider(value = op, onValueChange = { op = it; st.opacity = it }, valueRange = 0.15f..1f, modifier = Modifier.weight(1f))
                Text("${(op * 100).roundToInt()}%", fontSize = 12.sp, modifier = Modifier.width(36.dp))
            }
        }
        if (ui.tool == Tool.MEASURE_DIST || ui.tool == Tool.MEASURE_AREA) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Icon(Icons.Filled.Straighten, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.scale_now, act.session.measureScale.fmtLen(72f)), fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { ui.dlg = Dlg.Calibrate }) { Text(stringResource(R.string.set_scale)) }
            }
            Text(stringResource(if (ui.tool == Tool.MEASURE_AREA) R.string.area_hint else R.string.measure_hint), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (ui.tool == Tool.RECT || ui.tool == Tool.ELLIPSE) {
            var fill by remember(ui.tool) { mutableStateOf(st.fill != null) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = fill, onCheckedChange = { fill = it; st.fill = if (it) st.color else null })
                Text(stringResource(R.string.fill_shape), fontSize = 13.sp)
            }
        }
    }
}

@Composable
fun TextSelectionPopup(act: ViewerActivity, anchor: PointF) {
    val density = LocalDensity.current
    val y = with(density) { (anchor.y - 64.dp.toPx()).coerceAtLeast(90.dp.toPx()) }
    Surface(
        shape = RoundedCornerShape(16.dp), shadowElevation = 10.dp, color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.offset { IntOffset(0, y.toInt()) }.fillMaxWidth().padding(horizontal = 12.dp)
    ) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(4.dp)) {
            PopupBtn(Icons.Filled.ContentCopy, R.string.copy) { act.copySelection() }
            PopupBtn(Icons.Filled.BorderColor, R.string.t_highlight) { act.markupSelection(MarkupType.HIGHLIGHT) }
            PopupBtn(Icons.Filled.FormatUnderlined, R.string.t_underline) { act.markupSelection(MarkupType.UNDERLINE) }
            PopupBtn(Icons.Filled.FormatStrikethrough, R.string.t_strike) { act.markupSelection(MarkupType.STRIKEOUT) }
            PopupBtn(Icons.Filled.Waves, R.string.t_squiggly) { act.markupSelection(MarkupType.SQUIGGLY) }
            PopupBtn(Icons.Filled.Share, R.string.share) { act.shareText(act.selectionText()) }
            PopupBtn(Icons.Filled.RecordVoiceOver, R.string.speak) { act.speakText(act.selectionText()) }
            PopupBtn(Icons.Filled.AutoAwesome, R.string.ai_short) { val t = act.selectionText(); act.docView.clearTextSelection(); act.ui.textSel = null; act.ui.dlg = Dlg.Ai(t) }
        }
    }
}

@Composable
fun PopupBtn(icon: ImageVector, label: Int, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(label), fontSize = 11.sp)
    }
}

@Composable
fun AnnotPopup(act: ViewerActivity, a: Annot) {
    var colors by remember(a.id) { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().padding(top = 100.dp), contentAlignment = Alignment.TopCenter) {
        Surface(shape = RoundedCornerShape(18.dp), shadowElevation = 10.dp) {
            Column {
                Row(Modifier.padding(4.dp)) {
                    if (a is Annot.FreeText || a is Annot.Note || a is Annot.Replace) PopupBtn(Icons.Filled.Edit, R.string.edit) { act.editAnnot(a) }
                    if (a !is Annot.Image && a !is Annot.Redact) PopupBtn(Icons.Filled.Palette, R.string.color) { colors = !colors }
                    PopupBtn(Icons.Filled.Delete, R.string.delete) {
                        act.session.removeAnnot(a); act.docView.annots = act.session.annots; act.docView.selectAnnot(null)
                    }
                    PopupBtn(Icons.Filled.Close, R.string.close) { act.docView.selectAnnot(null) }
                }
                if (colors) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(6.dp)) {
                        palette.forEach { c ->
                            Box(Modifier.padding(3.dp).size(28.dp).clip(CircleShape).background(Color(c)).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                .clickable {
                                    val n: Annot = when (a) {
                                        is Annot.Ink -> a.copy(color = c); is Annot.Markup -> a.copy(color = c)
                                        is Annot.Shape -> a.copy(color = c); is Annot.FreeText -> a.copy(color = c)
                                        is Annot.Note -> a.copy(color = c); is Annot.Stamp -> a.copy(color = c)
                                        is Annot.Image -> a
                                        is Annot.Replace -> a.copy(color = c); is Annot.Measure -> a.copy(color = c)
                                        is Annot.Redact -> a
                                    }
                                    act.session.replaceAnnot(a, n); act.docView.annots = act.session.annots; act.ui.selected = n
                                })
                        }
                    }
                }
            }
        }
    }
}

/** Print adapter that streams an existing PDF file. */
class FilePrintAdapter(private val file: File, private val name: String) : android.print.PrintDocumentAdapter() {
    override fun onLayout(old: PrintAttributes?, new: PrintAttributes?, cancel: android.os.CancellationSignal?, cb: LayoutResultCallback, extras: Bundle?) {
        if (cancel?.isCanceled == true) { cb.onLayoutCancelled(); return }
        cb.onLayoutFinished(android.print.PrintDocumentInfo.Builder(name).setContentType(android.print.PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), true)
    }
    override fun onWrite(pages: Array<out android.print.PageRange>?, dest: android.os.ParcelFileDescriptor, cancel: android.os.CancellationSignal?, cb: WriteResultCallback) {
        try {
            file.inputStream().use { i -> java.io.FileOutputStream(dest.fileDescriptor).use { i.copyTo(it) } }
            cb.onWriteFinished(arrayOf(android.print.PageRange.ALL_PAGES))
        } catch (e: Exception) { cb.onWriteFailed(e.message) }
    }
}
