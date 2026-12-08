@file:OptIn(ExperimentalMaterial3Api::class)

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

enum class Category { VIEW, ANNOTATE, DRAW, SIGN }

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
}

class ViewerUi {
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
}

class ViewerActivity : AppCompatActivity() {

    companion object { const val EXTRA_PATH = "path" }

    lateinit var session: DocSession
    lateinit var docView: PdfDocView
    val ui = ViewerUi()
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speakPage = 0
    private var pendingExtract: File? = null

    private val saveAsLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) lifecycleScope.launch {
            val ok = session.saveTo(uri)
            toast(if (ok) R.string.saved else R.string.save_failed)
            if (ok && finishAfterSave) finish()
        }
        finishAfterSave = false
    }
    private var finishAfterSave = false

    private val extractLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val f = pendingExtract
        if (uri != null && f != null) {
            try {
                contentResolver.openOutputStream(uri, "wt")!!.use { o -> f.inputStream().use { it.copyTo(o) } }
                toast(R.string.saved)
            } catch (e: Exception) { toast(R.string.save_failed) }
        }
        pendingExtract = null
    }

    private val imageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val at = ui.pendingImageAt
        ui.pendingImageAt = null
        if (uri != null && at != null) placeImage(uri, at.first, at.second)
    }

    private val appendLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val tmp = File(cacheDir, "append_${System.currentTimeMillis()}.pdf")
            try {
                contentResolver.openInputStream(uri)!!.use { i -> FileOutputStream(tmp).use { i.copyTo(it) } }
                session.fileOp(getString(R.string.working), true, { s, d -> PdfOps.appendFile(s, tmp, d) })
            } catch (e: Exception) { toast(R.string.error_generic) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        session = DocSession(this, lifecycleScope)
        docView = PdfDocView(this)
        docView.viewMode = try { ViewMode.valueOf(Prefs.viewMode) } catch (e: Exception) { ViewMode.VERTICAL }
        docView.colorMode = try { ColorMode.valueOf(Prefs.colorMode) } catch (e: Exception) { ColorMode.NORMAL }
        docView.textProvider = { session.pageText(it) }
        docView.listener = listener
        session.onEngine = { e, keep ->
            val restore = if (keep) -1 else (if (ui.page > 0) ui.page else (Prefs.recent(session.sourceUri.toString())?.page ?: 0))
            docView.setEngine(e, keep, restore.coerceAtMost(e.pageCount - 1))
            if (!keep && restore >= 0) ui.page = restore.coerceAtMost(e.pageCount - 1)
        }
        session.onTextReady = { docView.invalidate() }
        applyKeepOn()

        val uri = extractUri(intent)
        if (uri == null) { toast(R.string.error_open); finish(); return }
        session.open(uri)
        session.recordRecentLater()

        setContent { RimonTheme { ViewerScreen(this) } }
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
        tts?.shutdown()
        docView.release()
        session.close()
        if (isFinishing) session.cleanup()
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
        if (nt != Tool.SIGNATURE) ui.pendingSignature = null
        if (nt != Tool.STAMP) ui.pendingStamp = null
    }

    fun setToolColor(c: Int) {
        docView.style.color = c; Prefs.setToolColor(ui.tool.name, c); ui.styleVersion++; docView.invalidate()
    }

    fun setToolWidth(w: Float) {
        docView.style.width = w; Prefs.setToolWidth(ui.tool.name, w); ui.styleVersion++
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
    }

    fun editAnnot(a: Annot) {
        when (a) {
            is Annot.FreeText -> ui.dlg = Dlg.TextInput(a.page, PointF(a.rect.left, a.rect.top), a)
            is Annot.Note -> ui.dlg = Dlg.NoteInput(a.page, a.at, a)
            else -> {}
        }
    }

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

    fun placeImage(uri: Uri, page: Int, at: PointF) {
        lifecycleScope.launch {
            val f = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val bmp = PdfOps.decodeImage(this@ViewerActivity, uri, 1800) ?: return@withContext null
                val out = File(filesDir, "images/${System.currentTimeMillis()}.png").apply { parentFile?.mkdirs() }
                FileOutputStream(out).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                Triple(out, bmp.width, bmp.height)
            } ?: run { toast(R.string.error_generic); return@launch }
            val pw = session.engine?.pageSizes?.getOrNull(page)?.width ?: 600f
            val w = min(pw * 0.6f, f.second.toFloat()); val h = w * f.third / f.second
            session.addAnnot(Annot.Image(nextAnnotId(), page, 0, RectF(at.x - w / 2, at.y - h / 2, at.x + w / 2, at.y + h / 2), f.first.absolutePath, false))
            docView.annots = session.annots
        }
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

    fun save(thenFinish: Boolean = false) {
        lifecycleScope.launch {
            session.busy = getString(R.string.saving)
            val ok = if (session.canWriteSource()) session.save() else false
            session.busy = null
            if (ok) { toast(R.string.saved); if (thenFinish) finish() }
            else { finishAfterSave = thenFinish; saveAsLauncher.launch(suggestName()) }
        }
    }

    fun saveAs() = saveAsLauncher.launch(suggestName())

    fun suggestName(): String = session.title.let { if (it.endsWith(".pdf", true)) it else "$it.pdf" }

    fun share() {
        lifecycleScope.launch {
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

    Box(Modifier.fillMaxSize().background(Color(0xFFE2E2E6))) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())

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
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 14.dp, bottom = if (ui.barsVisible || ui.tool != Tool.NONE) 150.dp else 24.dp)
                    .clickable { ui.dlg = Dlg.GoTo }
            ) {
                Text("${ui.page + 1} / ${s.pageCount}", color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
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
    s.error?.let { err ->
        AlertDialog(onDismissRequest = { s.error = null },
            title = { Text(stringResource(R.string.error_title)) },
            text = { Text(err) },
            confirmButton = { TextButton(onClick = { s.error = null; if (s.engine == null) act.finish() }) { Text(stringResource(R.string.ok)) } })
    }
    ViewerDialogs(act)
}

@Composable
fun TopBar(act: ViewerActivity) {
    val s = act.session; val ui = act.ui
    var menu by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f), shadowElevation = 4.dp) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { if (s.dirty) ui.dlg = Dlg.ConfirmExit else act.finish() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
            Column(Modifier.weight(1f)) {
                Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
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
                    item(Icons.Filled.Settings, R.string.view_settings) { ui.dlg = Dlg.Settings }
                    item(Icons.Filled.Info, R.string.doc_info) { ui.dlg = Dlg.Info }
                    item(Icons.AutoMirrored.Filled.Help, R.string.help) { ui.dlg = Dlg.Help }
                }
            }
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
    Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 4.dp) {
        Column(Modifier.statusBarsPadding()) {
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
    Category.VIEW -> emptyList()
}

val palette = listOf(
    "#212121", "#FFFFFF", "#E53935", "#D81B60", "#8E24AA", "#3949AB", "#1E88E5", "#00ACC1",
    "#43A047", "#7CB342", "#FFEB3B", "#FFB300", "#FB8C00", "#6D4C41", "#9E9E9E"
).map { AColor.parseColor(it) }

@Composable
fun BottomTools(act: ViewerActivity) {
    val ui = act.ui
    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f), shadowElevation = 10.dp, shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)) {
        Column(Modifier.navigationBarsPadding()) {
            // style strip
            AnimatedVisibility(visible = ui.styleOpen && ui.tool != Tool.NONE && ui.tool != Tool.TEXT_SELECT && ui.tool != Tool.ERASER && ui.tool != Tool.SIGNATURE && ui.tool != Tool.IMAGE) {
                StyleStrip(act)
            }
            // tools row
            val tools = toolsFor(ui.category)
            if (tools.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 6.dp),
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
                    if (ui.tool != Tool.NONE && ui.tool != Tool.TEXT_SELECT && ui.tool != Tool.ERASER) {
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
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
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
            .padding(horizontal = 10.dp, vertical = 6.dp).widthIn(min = 52.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, label, tint = fg, modifier = Modifier.size(24.dp))
        Text(label, fontSize = 11.sp, color = fg, maxLines = 1)
    }
}

@Composable
fun CatButton(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val fg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.clip(RoundedCornerShape(50)).background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                .padding(horizontal = 16.dp, vertical = 3.dp)
        ) { Icon(icon, label, tint = fg) }
        Text(label, fontSize = 11.sp, color = fg, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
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
                        .border(if (sel) 3.dp else 1.dp, if (sel) MaterialTheme.colorScheme.primary else Color(0x33000000), CircleShape)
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
                    if (a is Annot.FreeText || a is Annot.Note) PopupBtn(Icons.Filled.Edit, R.string.edit) { act.editAnnot(a) }
                    if (a !is Annot.Image) PopupBtn(Icons.Filled.Palette, R.string.color) { colors = !colors }
                    PopupBtn(Icons.Filled.Delete, R.string.delete) {
                        act.session.removeAnnot(a); act.docView.annots = act.session.annots; act.docView.selectAnnot(null)
                    }
                    PopupBtn(Icons.Filled.Close, R.string.close) { act.docView.selectAnnot(null) }
                }
                if (colors) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(6.dp)) {
                        palette.forEach { c ->
                            Box(Modifier.padding(3.dp).size(28.dp).clip(CircleShape).background(Color(c)).border(1.dp, Color(0x33000000), CircleShape)
                                .clickable {
                                    val n: Annot = when (a) {
                                        is Annot.Ink -> a.copy(color = c); is Annot.Markup -> a.copy(color = c)
                                        is Annot.Shape -> a.copy(color = c); is Annot.FreeText -> a.copy(color = c)
                                        is Annot.Note -> a.copy(color = c); is Annot.Stamp -> a.copy(color = c)
                                        is Annot.Image -> a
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
