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

@Composable
fun TopBar(act: ViewerActivity) {
    val s = act.session; val ui = act.ui
    var menu by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 4.dp) {
      Column(Modifier.sideInsets().padding(top = topInset(ui))) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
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
                    item(Icons.Filled.Archive, R.string.export_pdfa) { ui.dlg = Dlg.PdfA }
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
    val bottom = freeBottom(ui) + 16.dp
    Box(Modifier.fillMaxSize().sideInsets().padding(end = 14.dp, bottom = bottom), contentAlignment = Alignment.BottomEnd) {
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
    Box(Modifier.fillMaxSize().sideInsets().padding(bottom = freeBottom(ui) + 48.dp), contentAlignment = Alignment.BottomCenter) {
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
                    IconButton(onClick = { sp = (sp / 1.3f).coerceAtLeast(5f); Prefs.autoScrollSpeed = sp; v.setAutoScrollSpeed(sp) }) { Icon(Icons.Filled.Remove, stringResource(R.string.slower)) }
                    Text("${sp.roundToInt()}", fontSize = 13.sp)
                    IconButton(onClick = { sp = (sp * 1.3f).coerceAtMost(600f); Prefs.autoScrollSpeed = sp; v.setAutoScrollSpeed(sp) }) { Icon(Icons.Filled.Add, stringResource(R.string.faster)) }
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
        Column(Modifier.sideInsets().padding(top = topInset(ui))) {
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

/** Keeps controls away from the phone buttons and the camera hole at the sides of a phone held sideways. */
@Composable
fun Modifier.sideInsets(): Modifier =
    windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal))

/** Where the free area starts, below whatever is shown at the top right now. */
@Composable
fun freeTop(ui: ViewerUi): androidx.compose.ui.unit.Dp =
    if (ui.barsVisible || ui.searchOpen || ui.tool != Tool.NONE) maxOf(with(LocalDensity.current) { ui.topBarPx.toDp() }, topInset(ui)) else topInset(ui)

/** Height taken at the bottom by whatever is shown there right now. */
@Composable
fun freeBottom(ui: ViewerUi): androidx.compose.ui.unit.Dp =
    if (ui.barsVisible || ui.tool != Tool.NONE) maxOf(with(LocalDensity.current) { ui.bottomBarPx.toDp() }, bottomInset(ui)) else bottomInset(ui)

/** Bottom inset: navigation bar height counted once, capped (3-button bar = 48dp). */
@Composable
fun bottomInset(ui: ViewerUi): androidx.compose.ui.unit.Dp {
    val d = LocalDensity.current
    val raw = WindowInsets.navigationBars.getBottom(d)
    return with(d) { (raw - ui.rootGapPx).coerceIn(0, 56.dp.roundToPx()).toDp() }
}
