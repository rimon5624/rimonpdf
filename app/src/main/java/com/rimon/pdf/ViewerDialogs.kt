@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.rimon.pdf

import androidx.compose.foundation.selection.toggleable
import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.Paint
import android.graphics.Path as APath
import android.graphics.PointF
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rimon.pdf.pdf.*
import com.rimon.pdf.ui.Rimon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

@Composable
fun ViewerDialogs(act: ViewerActivity) {
    val ui = act.ui
    val close = { ui.dlg = Dlg.None }
    when (val d = ui.dlg) {
        is Dlg.None -> {}
        is Dlg.TextInput -> TextInputDialog(act, d, close)
        is Dlg.NoteInput -> NoteDialog(act, d, close)
        is Dlg.Signature -> SignatureDialog(act, d, close)
        is Dlg.Stamp -> StampDialog(act, d, close)
        is Dlg.Panel -> PanelSheet(act, close)
        is Dlg.Pages -> PageManagerDialog(act, close)
        is Dlg.Forms -> FormsSheet(act, close)
        is Dlg.Settings -> SettingsSheet(act, close)
        is Dlg.SetPassword -> SetPasswordDialog(act, close)
        is Dlg.Info -> InfoDialog(act, close)
        is Dlg.GoTo -> GoToDialog(act, close)
        is Dlg.Compress -> CompressDialog(act, close)
        is Dlg.Existing -> ExistingDialog(act, d.e, close)
        is Dlg.ConfirmExit -> ConfirmExitDialog(act, close)
        is Dlg.Help -> HelpDialog(close)
        is Dlg.EditText -> EditTextDialog(act, d, close)
        is Dlg.Ocr -> OcrDialog(act, close)
        is Dlg.Ai -> AiSheet(act, d.text, close)
        is Dlg.Compare -> CompareSheet(act, close)
        is Dlg.Marks -> MarksDialog(act, close)
        is Dlg.DigitalSign -> DigitalSignSheet(act, close)
        is Dlg.Reflow -> ReflowDialog(act, close)
        is Dlg.ExportAnnots -> ExportAnnotsDialog(act, close)
        is Dlg.ExportImages -> ExportImagesDialog(act, close)
        is Dlg.Calibrate -> CalibrateDialog(act, close)
        is Dlg.Profile -> ProfileDialog(close)
        is Dlg.AutoScroll -> AutoScrollDialog(act, close)
        is Dlg.PdfA -> AlertDialog(onDismissRequest = close, icon = { Icon(Icons.Filled.Archive, null) }, title = { Text(stringResource(R.string.export_pdfa)) },
            text = { Text(stringResource(R.string.export_pdfa_body)) },
            confirmButton = { Button(onClick = { close(); act.exportPdfA() }) { Text(stringResource(R.string.export_go)) } },
            dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } })
        is Dlg.SignedWarning -> SignedWarningDialog(act, d.thenFinish, close)
    }
}

// ----------------------------------------------------------------------

@Composable
fun OpenPasswordDialog(act: ViewerActivity) {
    val s = act.session
    var pw by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { act.finish() },
        icon = { Icon(Icons.Filled.Lock, null) },
        title = { Text(stringResource(R.string.password_required)) },
        text = {
            Column {
                Text(stringResource(R.string.password_required_body))
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(pw, { pw = it }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    isError = s.wrongPassword, label = { Text(stringResource(R.string.password)) })
                if (s.wrongPassword) Text(stringResource(R.string.wrong_password), color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            }
        },
        confirmButton = { Button(onClick = { s.submitPassword(pw) }) { Text(stringResource(R.string.open)) } },
        dismissButton = { TextButton(onClick = { act.finish() }) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
fun ColorRow(selected: Int, onPick: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        palette.forEach { c ->
            Box(Modifier.padding(3.dp).size(if (c == selected) 32.dp else 28.dp).clip(CircleShape).background(Color(c))
                .border(if (c == selected) 3.dp else 1.dp, if (c == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                .clickable { onPick(c) })
        }
    }
}

@Composable
fun TextInputDialog(act: ViewerActivity, d: Dlg.TextInput, close: () -> Unit) {
    var text by remember { mutableStateOf(d.edit?.text ?: "") }
    var size by remember { mutableStateOf(d.edit?.fontSize ?: Prefs.toolWidth("TEXT_SIZE", 14f)) }
    var bold by remember { mutableStateOf(d.edit?.bold ?: false) }
    var color by remember { mutableStateOf(d.edit?.color ?: Prefs.toolColor(Tool.TEXT.name, act.defaultColor(Tool.TEXT))) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(if (d.edit == null) R.string.add_text else R.string.edit_text)) },
        text = {
            Column {
                OutlinedTextField(text, { text = it }, minLines = 3, modifier = Modifier.fillMaxWidth(),
                    colors = paperFieldColors(),
                    textStyle = LocalTextStyle.current.copy(color = Color(color), fontSize = (size).sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
                val chips = remember { Autofill.chips() + SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date()) }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    chips.forEach { v -> AssistChip(onClick = { text = if (text.isEmpty()) v else "$text $v" }, label = { Text(v, maxLines = 1) }); Spacer(Modifier.width(6.dp)) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.font_size), fontSize = 12.sp)
                    Slider(size, { size = it }, valueRange = 6f..48f, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                    Text("${size.toInt()}", fontSize = 12.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = bold, onClick = { bold = !bold }, label = { Text(stringResource(R.string.bold)) },
                        leadingIcon = { Icon(Icons.Filled.FormatBold, null) })
                }
                ColorRow(color) { color = it }
            }
        },
        confirmButton = {
            Button(onClick = {
                Prefs.setToolWidth("TEXT_SIZE", size); Prefs.setToolColor(Tool.TEXT.name, color)
                act.commitText(d, text, size, bold, color); close()
            }) { Text(stringResource(R.string.done)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
fun NoteDialog(act: ViewerActivity, d: Dlg.NoteInput, close: () -> Unit) {
    var text by remember { mutableStateOf(d.edit?.text ?: "") }
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Filled.StickyNote2, null) },
        title = { Text(stringResource(R.string.t_note)) },
        text = { OutlinedTextField(text, { text = it }, minLines = 4, modifier = Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.note_hint)) }) },
        confirmButton = { Button(onClick = { act.commitNote(d, text); close() }) { Text(stringResource(R.string.done)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
    )
}

// ----------------------------------------------------------------------
// Signature
// ----------------------------------------------------------------------

@Composable
fun SignatureDialog(act: ViewerActivity, d: Dlg.Signature, close: () -> Unit) {
    var drawing by remember { mutableStateOf(Prefs.signatures().isEmpty()) }
    var sigs by remember { mutableStateOf(Prefs.signatures()) }
    val strokes = remember { mutableStateListOf<SnapshotStateList<Offset>>() }
    var penColor by remember { mutableStateOf(AColor.parseColor("#0D2A7A")) }
    var penWidth by remember { mutableStateOf(4f) }

    fun use(path: String) {
        close()
        if (d.at != null && d.page >= 0) act.placeSignature(path, d.page, d.at)
        else { act.ui.pendingSignature = path; if (act.ui.tool != Tool.SIGNATURE) act.selectTool(Tool.SIGNATURE); act.toast(R.string.tap_to_place) }
    }

    EdgeDialog(onDismiss = close, centered = true) {
        Surface(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth(0.94f)) {
            Column(Modifier.padding(18.dp)) {
                Text(stringResource(R.string.t_signature), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                if (!drawing) {
                    Text(stringResource(R.string.saved_signatures), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    LazyColumn(Modifier.heightIn(max = 340.dp)) {
                        items(sigs) { f ->
                            val bmp = remember(f) { android.graphics.BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() }
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp))
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                                    .background(Color.White).clickable { use(f.absolutePath) }.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (bmp != null) Image(bmp, null, Modifier.weight(1f).height(64.dp), contentScale = ContentScale.Fit)
                                IconButton(onClick = { f.delete(); sigs = Prefs.signatures() }) { Icon(Icons.Filled.Delete, stringResource(R.string.delete), tint = Color.Gray) }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
                        Button(onClick = { drawing = true }) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.new_signature)) }
                    }
                } else {
                    Box(
                        Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(16.dp)).background(Color.White)
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
                    ) {
                        Text(stringResource(R.string.sign_here), color = Color(0x22000000), fontSize = 28.sp, modifier = Modifier.align(Alignment.Center))
                        HorizontalDivider(Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp, vertical = 48.dp), color = Color(0x33000000))
                        Canvas(
                            Modifier.fillMaxSize()
                                .pointerInput(Unit) {
                                    detectDragGestures(
                                        onDragStart = { o -> strokes.add(mutableStateListOf(o)) },
                                        onDrag = { ch, _ -> strokes.lastOrNull()?.add(ch.position) }
                                    )
                                }
                        ) {
                            strokes.forEach { st ->
                                if (st.size > 1) {
                                    val p = Path(); p.moveTo(st[0].x, st[0].y)
                                    for (i in 1 until st.size - 1) {
                                        val a = st[i]; val b = st[i + 1]
                                        p.quadraticBezierTo(a.x, a.y, (a.x + b.x) / 2, (a.y + b.y) / 2)
                                    }
                                    p.lineTo(st.last().x, st.last().y)
                                    drawPath(p, Color(penColor), style = Stroke(width = penWidth * density / 1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                                } else if (st.size == 1) drawCircle(Color(penColor), penWidth, st[0])
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        listOf("#0D2A7A", "#111111", "#C62839", "#1B5E20").forEach { hex ->
                            val c = AColor.parseColor(hex)
                            Box(Modifier.padding(4.dp).size(if (penColor == c) 34.dp else 28.dp).clip(CircleShape).background(Color(c))
                                .border(if (penColor == c) 3.dp else 0.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                .clickable { penColor = c })
                        }
                        Slider(penWidth, { penWidth = it }, valueRange = 2f..9f, modifier = Modifier.weight(1f).padding(start = 8.dp))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { strokes.clear() }) { Text(stringResource(R.string.clear)) }
                        Row {
                            TextButton(onClick = { if (sigs.isEmpty()) close() else drawing = false }) { Text(stringResource(R.string.cancel)) }
                            Button(enabled = strokes.isNotEmpty(), onClick = {
                                val f = saveSignature(strokes.map { it.toList() }, penColor, penWidth)
                                if (f != null) use(f.absolutePath)
                            }) { Text(stringResource(R.string.save_and_use)) }
                        }
                    }
                }
            }
        }
    }
}

/** Render strokes into a trimmed, transparent PNG (3x for sharpness). */
fun saveSignature(strokes: List<List<Offset>>, color: Int, width: Float): File? {
    val pts = strokes.flatten(); if (pts.isEmpty()) return null
    val pad = 12f
    val minX = pts.minOf { it.x } - pad; val minY = pts.minOf { it.y } - pad
    val maxX = pts.maxOf { it.x } + pad; val maxY = pts.maxOf { it.y } + pad
    val sc = 3f
    val w = ((maxX - minX) * sc).toInt().coerceIn(10, 3000); val h = ((maxY - minY) * sc).toInt().coerceIn(10, 1500)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    c.scale(sc, sc); c.translate(-minX, -minY)
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        this.color = color; strokeWidth = width * 1.6f
    }
    strokes.forEach { st ->
        val pts2 = st.map { PointF(it.x, it.y) }
        if (pts2.size == 1) { p.style = Paint.Style.FILL; c.drawCircle(pts2[0].x, pts2[0].y, width, p); p.style = Paint.Style.STROKE }
        else c.drawPath(AnnotPainter.smoothPath(pts2), p)
    }
    val f = File(Prefs.signatureDir, "sig_${System.currentTimeMillis()}.png")
    FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    return f
}

// ----------------------------------------------------------------------
// Stamps
// ----------------------------------------------------------------------

@Composable
fun StampDialog(act: ViewerActivity, d: Dlg.Stamp, close: () -> Unit) {
    val date = remember { SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date()) }
    val presets = listOf(
        stringResource(R.string.st_approved) to "#2E7D32",
        stringResource(R.string.st_rejected) to "#C62828",
        stringResource(R.string.st_draft) to "#1565C0",
        stringResource(R.string.st_confidential) to "#C62828",
        stringResource(R.string.st_final) to "#2E7D32",
        stringResource(R.string.st_received) to "#6A1B9A",
        stringResource(R.string.st_signed) to "#1565C0",
        stringResource(R.string.st_paid) to "#2E7D32",
        stringResource(R.string.st_copy) to "#455A64",
        date to "#455A64",
    )
    var custom by remember { mutableStateOf("") }
    fun pick(text: String, hex: String) {
        val c = AColor.parseColor(hex)
        close()
        if (d.at != null && d.page >= 0) act.placeStamp(text, c, d.page, d.at)
        else { act.ui.pendingStamp = text to c; if (act.ui.tool != Tool.STAMP) act.selectTool(Tool.STAMP); act.ui.pendingStamp = text to c; act.toast(R.string.tap_to_place) }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.t_stamp)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                presets.chunked(2).forEach { row ->
                    Row {
                        row.forEach { (t, hex) ->
                            val c = Color(AColor.parseColor(hex))
                            Box(
                                Modifier.weight(1f).padding(4.dp).clip(RoundedCornerShape(10.dp)).background(Color.White).border(2.dp, c, RoundedCornerShape(10.dp))
                                    .clickable { pick(t, hex) }.padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) { Text(t, color = c, fontWeight = FontWeight.Bold, maxLines = 1) }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(custom, { custom = it }, singleLine = true, label = { Text(stringResource(R.string.custom_stamp)) },
                    trailingIcon = { IconButton(enabled = custom.isNotBlank(), onClick = { pick(custom.trim(), "#C62839") }) { Icon(Icons.Filled.Check, stringResource(R.string.ok)) } })
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
    )
}

// ----------------------------------------------------------------------
// Panel: outline / bookmarks / annotations
// ----------------------------------------------------------------------

@Composable
fun PanelSheet(act: ViewerActivity, close: () -> Unit) {
    val s = act.session
    var tab by remember { mutableStateOf(if (s.outline.isNotEmpty()) 0 else 1) }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxHeight(0.85f)) {
            TabRow(selectedTabIndex = tab) {
                Tab(tab == 0, { tab = 0 }, text = { Text(stringResource(R.string.outline)) })
                Tab(tab == 1, { tab = 1 }, text = { Text(stringResource(R.string.bookmarks)) })
                Tab(tab == 2, { tab = 2 }, text = { Text(stringResource(R.string.annotations)) })
            }
            fun go(p: Int) { if (p >= 0) act.docView.goToPage(p); close() }
            when (tab) {
                0 -> if (s.outline.isEmpty()) EmptyNote(R.string.no_outline) else LazyColumn {
                    items(s.outline) { o ->
                        ListItem(
                            headlineContent = { Text(o.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = if (o.level == 0) FontWeight.SemiBold else FontWeight.Normal) },
                            trailingContent = { if (o.page >= 0) Text("${o.page + 1}", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                            modifier = Modifier.padding(start = (o.level * 16).dp).clickable { go(o.page) }
                        )
                    }
                }
                1 -> Column {
                    Button(onClick = { s.toggleBookmark(act.ui.page) }, modifier = Modifier.padding(12.dp)) {
                        Icon(if (s.bookmarks.contains(act.ui.page)) Icons.Filled.BookmarkRemove else Icons.Filled.BookmarkAdd, null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (s.bookmarks.contains(act.ui.page)) R.string.remove_bookmark else R.string.add_bookmark, act.ui.page + 1))
                    }
                    if (s.bookmarks.isEmpty()) EmptyNote(R.string.no_bookmarks) else LazyColumn {
                        items(s.bookmarks.sorted()) { p ->
                            ListItem(
                                leadingContent = { Icon(Icons.Filled.Bookmark, null, tint = MaterialTheme.colorScheme.primary) },
                                headlineContent = { Text(stringResource(R.string.page_n, p + 1)) },
                                trailingContent = { IconButton(onClick = { s.toggleBookmark(p) }) { Icon(Icons.Filled.Close, stringResource(R.string.delete)) } },
                                modifier = Modifier.clickable { go(p) }
                            )
                        }
                    }
                }
                else -> {
                    val entries = s.annots.map { Triple(it.page, annotLabel(it), (it as? Annot.Markup)?.text ?: (it as? Annot.FreeText)?.text ?: (it as? Annot.Note)?.text ?: "") } +
                            s.existing.filter { it.subtype !in setOf("Widget", "Link", "Popup") }.map { Triple(it.page, it.subtype, it.contents) }
                    if (entries.isEmpty()) EmptyNote(R.string.no_annotations) else LazyColumn {
                        items(entries.sortedBy { it.first }) { (p, label, txt) ->
                            ListItem(
                                headlineContent = { Text(label) },
                                supportingContent = { if (txt.isNotBlank()) Text(txt, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                trailingContent = { Text(stringResource(R.string.page_n, p + 1), fontSize = 12.sp) },
                                modifier = Modifier.clickable { go(p) }
                            )
                        }
                    }
                }
            }
        }
    }
}

fun annotLabel(a: Annot): String = when (a) {
    is Annot.Ink -> "Ink"
    is Annot.Markup -> a.type.name.lowercase().replaceFirstChar { it.uppercase() }
    is Annot.Shape -> a.type.name.lowercase().replaceFirstChar { it.uppercase() }
    is Annot.FreeText -> "Text"
    is Annot.Note -> "Note"
    is Annot.Image -> if (a.isSignature) "Signature" else "Image"
    is Annot.Stamp -> "Stamp"
    is Annot.Replace -> "Edited text"
    is Annot.Redact -> "Redaction"
    is Annot.Measure -> "Measure"
}

@Composable
fun EmptyNote(id: Int) {
    Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
        Text(stringResource(id), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ----------------------------------------------------------------------
// Page manager
// ----------------------------------------------------------------------

@Composable
fun Thumb(act: ViewerActivity, index: Int, modifier: Modifier = Modifier) {
    val s = act.session
    val bmp by produceState<ImageBitmap?>(null, s.engineVersion, index) {
        val e = s.engine
        value = try { if (e == null) null else withContext(e.dispatcher) { e.renderThumb(index, 260) }?.asImageBitmap() } catch (t: Throwable) { null }
    }
    Box(modifier.background(Color.White), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
}

@Composable
fun PageManagerDialog(act: ViewerActivity, close: () -> Unit) {
    val s = act.session
    val sel = remember { mutableStateListOf<Int>() }
    val working = stringResource(R.string.working)
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(s.pageCount) { sel.removeAll { it >= s.pageCount } }

    EdgeDialog(onDismiss = close, centered = false) { pad ->
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(pad)) {
                Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = close) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
                    Text(
                        if (sel.isEmpty()) stringResource(R.string.page_manager) else stringResource(R.string.n_selected, sel.size),
                        fontSize = 19.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { if (sel.size == s.pageCount) sel.clear() else { sel.clear(); sel.addAll(0 until s.pageCount) } }) {
                        Icon(Icons.Filled.SelectAll, stringResource(R.string.select_all))
                    }
                    IconButton(onClick = { s.undo() }, enabled = s.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.undo)) }
                }
                LazyVerticalGrid(GridCells.Adaptive(118.dp), Modifier.weight(1f), contentPadding = PaddingValues(10.dp)) {
                    items((0 until s.pageCount).toList(), key = { "${s.engineVersion}_$it" }) { i ->
                        val isSel = sel.contains(i)
                        val ratio = s.engine?.pageSizes?.getOrNull(i)?.let { it.width / it.height } ?: 0.707f
                        Column(
                            Modifier.padding(6.dp).clip(RoundedCornerShape(12.dp))
                                .border(if (isSel) 3.dp else 1.dp, if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                                .combinedClickable(
                                    onClick = {
                                        if (sel.isNotEmpty()) { if (isSel) sel.remove(i) else sel.add(i) }
                                        else { act.docView.goToPage(i, false); close() }
                                    },
                                    onLongClick = { if (isSel) sel.remove(i) else sel.add(i) }
                                )
                                .padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box {
                                Thumb(act, i, Modifier.fillMaxWidth().aspectRatio(ratio.coerceIn(0.3f, 3f)))
                                if (isSel) Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp))
                                if (s.bookmarks.contains(i)) Icon(Icons.Filled.Bookmark, null, tint = Rimon, modifier = Modifier.align(Alignment.TopStart).size(18.dp))
                            }
                            Text("${i + 1}", fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
                Text(
                    stringResource(if (sel.isEmpty()) R.string.pm_hint else R.string.pm_hint_sel),
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp)
                )
                // action bar
                Surface(tonalElevation = 3.dp) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(6.dp)) {
                        val target = if (sel.isEmpty()) listOf(act.ui.page) else sel.toList()
                        PopupBtn(Icons.Filled.RotateLeft, R.string.rotate_left) { s.fileOp(working, false, { a, b -> PdfOps.rotatePages(a, b, target, -90) }) }
                        PopupBtn(Icons.Filled.RotateRight, R.string.rotate_right) { s.fileOp(working, false, { a, b -> PdfOps.rotatePages(a, b, target, 90) }) }
                        PopupBtn(Icons.Filled.Delete, R.string.delete) { if (target.size < s.pageCount) confirmDelete = true }
                        PopupBtn(Icons.Filled.FileCopy, R.string.duplicate) { s.fileOp(working, true, { a, b -> PdfOps.duplicatePages(a, b, target) }); sel.clear() }
                        PopupBtn(Icons.Filled.ContentCut, R.string.extract) { act.extractPages(target) }
                        PopupBtn(Icons.Filled.KeyboardArrowUp, R.string.move_earlier) {
                            if (target.size == 1 && target[0] > 0) { val p = target[0]; s.fileOp(working, true, { a, b -> PdfOps.movePage(a, b, p, p - 1) }); sel.clear(); sel.add(p - 1) }
                        }
                        PopupBtn(Icons.Filled.KeyboardArrowDown, R.string.move_later) {
                            if (target.size == 1 && target[0] < s.pageCount - 1) { val p = target[0]; s.fileOp(working, true, { a, b -> PdfOps.movePage(a, b, p, p + 2) }); sel.clear(); sel.add(p + 1) }
                        }
                        PopupBtn(Icons.Filled.Add, R.string.insert_blank) { val p = target.max(); s.fileOp(working, true, { a, b -> PdfOps.insertBlank(a, b, p) }) }
                        PopupBtn(Icons.Filled.NoteAdd, R.string.append_pdf) { act.appendPdf() }
                    }
                }
            }
        }
    }
    if (confirmDelete) {
        val target = if (sel.isEmpty()) listOf(act.ui.page) else sel.toList()
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.delete_pages_q, target.size)) },
            text = { Text(stringResource(R.string.undo_available)) },
            confirmButton = { Button(onClick = { confirmDelete = false; s.fileOp(working, true, { a, b -> PdfOps.deletePages(a, b, target) }); sel.clear() }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

// ----------------------------------------------------------------------
// Forms
// ----------------------------------------------------------------------

@Composable
fun FormsSheet(act: ViewerActivity, close: () -> Unit) {
    val s = act.session
    var fields by remember { mutableStateOf<List<FormField>?>(null) }
    val values = remember { mutableStateMapOf<String, String>() }
    val working = stringResource(R.string.working)
    LaunchedEffect(Unit) {
        val f = s.cur
        fields = withContext(Dispatchers.IO) { try { PdfOps.readForm(f) } catch (e: Throwable) { emptyList() } }
        fields?.forEach { values[it.name] = it.value }
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxHeight(0.88f).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.fill_form), fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                val fl0 = fields
                if (!fl0.isNullOrEmpty()) FilledTonalButton(onClick = {
                    if (!Autofill.hasProfile()) { act.ui.dlg = Dlg.Profile; return@FilledTonalButton }
                    var n = 0
                    fl0.filter { it.type == "text" && !it.readOnly }.forEach { f -> Autofill.suggest(f.name)?.let { values[f.name] = it; n++ } }
                    act.toast(act.getString(R.string.autofilled_n, n))
                }) { Icon(Icons.Filled.AutoFixHigh, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.fill_my_details)) }
            }
            TextButton(onClick = { act.ui.dlg = Dlg.Profile }) { Text(stringResource(R.string.my_details)) }
            val fl = fields
            when {
                fl == null -> Box(Modifier.fillMaxWidth().padding(30.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                fl.isEmpty() -> {
                    EmptyNote(R.string.no_form)
                    Text(stringResource(R.string.no_form_tip), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                else -> {
                    LazyColumn(Modifier.weight(1f)) {
                        items(fl) { f ->
                            val label = f.name.substringAfterLast('.') + if (f.page >= 0) "  ·  ${f.page + 1}" else ""
                            when (f.type) {
                                "text" -> OutlinedTextField(values[f.name] ?: "", { values[f.name] = it }, label = { Text(label) },
                                    enabled = !f.readOnly, singleLine = !f.multiline, minLines = if (f.multiline) 3 else 1,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                                "check" -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                                    Checkbox(values[f.name] == "true", { values[f.name] = if (it) "true" else "false" }, enabled = !f.readOnly)
                                    Text(label)
                                }
                                else -> {
                                    var open by remember { mutableStateOf(false) }
                                    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                        OutlinedButton(onClick = { open = true }, enabled = !f.readOnly, modifier = Modifier.fillMaxWidth()) {
                                            Text("$label: ${values[f.name]?.ifEmpty { "—" } ?: "—"}", modifier = Modifier.weight(1f))
                                            Icon(Icons.Filled.ArrowDropDown, null)
                                        }
                                        DropdownMenu(open, { open = false }) {
                                            f.options.forEach { o -> DropdownMenuItem(text = { Text(o) }, onClick = { values[f.name] = o; open = false }) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { s.fileOp(working, false, { a, b -> PdfOps.flattenForm(a, b) }); close() }) { Text(stringResource(R.string.flatten_form)) }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = {
                            val changed = fl.filter { (values[it.name] ?: "") != it.value }.associate { it.name to (values[it.name] ?: "") }
                            if (changed.isNotEmpty()) s.fileOp(working, false, { a, b -> PdfOps.fillForm(a, b, changed) })
                            close()
                        }) { Text(stringResource(R.string.apply)) }
                    }
                }
            }
        }
    }
}

// ----------------------------------------------------------------------
// Settings, password, info, goto, compress, existing, exit, help
// ----------------------------------------------------------------------

@Composable
fun SettingsSheet(act: ViewerActivity, close: () -> Unit) {
    val v = act.docView
    var mode by remember { mutableStateOf(v.viewMode) }
    var color by remember { mutableStateOf(v.colorMode) }
    var keepOn by remember { mutableStateOf(Prefs.keepScreenOn) }
    ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 30.dp)) {
            Text(stringResource(R.string.view_settings), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.scroll_direction), fontWeight = FontWeight.SemiBold)
            Row {
                FilterChip(mode == ViewMode.VERTICAL, { mode = ViewMode.VERTICAL; v.viewMode = mode; Prefs.viewMode = mode.name },
                    label = { Text(stringResource(R.string.vertical)) }, leadingIcon = { Icon(Icons.Filled.SwapVert, null) })
                Spacer(Modifier.width(8.dp))
                FilterChip(mode == ViewMode.HORIZONTAL, { mode = ViewMode.HORIZONTAL; v.viewMode = mode; Prefs.viewMode = mode.name },
                    label = { Text(stringResource(R.string.horizontal)) }, leadingIcon = { Icon(Icons.Filled.SwapHoriz, null) })
                Spacer(Modifier.width(8.dp))
                FilterChip(mode == ViewMode.DOUBLE, { mode = ViewMode.DOUBLE; v.viewMode = mode; Prefs.viewMode = mode.name },
                    label = { Text(stringResource(R.string.two_pages)) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, null) })
            }
            if (mode == ViewMode.DOUBLE) {
                var rtl by remember { mutableStateOf(Prefs.rtlSpreads) }
                var cover by remember { mutableStateOf(Prefs.coverAlone) }
                SwitchRow(stringResource(R.string.rtl_spreads), rtl) { rtl = it; Prefs.rtlSpreads = it; v.rtlSpreads = it }
                SwitchRow(stringResource(R.string.cover_alone), cover) { cover = it; Prefs.coverAlone = it; v.coverAlone = it }
            }
            val scope = rememberCoroutineScope()
            SwitchRow(stringResource(R.string.crop_margins), act.ui.cropOn) { on ->
                act.ui.cropOn = on
                if (!on) v.cropFrac = null
                else scope.launch {
                    val f = act.session.computeCropFrac()
                    if (f == null) { act.toast(R.string.no_margins); act.ui.cropOn = false } else v.cropFrac = f
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.reading_mode), fontWeight = FontWeight.SemiBold)
            Row {
                listOf(ColorMode.NORMAL to R.string.mode_day, ColorMode.NIGHT to R.string.mode_night, ColorMode.SEPIA to R.string.mode_sepia).forEach { (m, l) ->
                    FilterChip(color == m, { color = m; v.colorMode = m; Prefs.colorMode = m.name }, label = { Text(stringResource(l)) })
                    Spacer(Modifier.width(8.dp))
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.keep_screen_on), modifier = Modifier.weight(1f))
                Switch(keepOn, { keepOn = it; Prefs.keepScreenOn = it; act.applyKeepOn() })
            }
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.spen), fontWeight = FontWeight.SemiBold)
            var penOnly by remember { mutableStateOf(Prefs.penOnly) }
            var quick by remember { mutableStateOf(Prefs.quickDraw) }
            SwitchRow(stringResource(R.string.pen_only), penOnly) { penOnly = it; Prefs.penOnly = it; v.penOnly = it }
            SwitchRow(stringResource(R.string.quick_draw), quick) { quick = it; Prefs.quickDraw = it; v.quickDraw = it }
            Text(stringResource(R.string.spen_hint), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.zoom), fontWeight = FontWeight.SemiBold)
            Row {
                listOf(1f to "100%", 1.5f to "150%", 2f to "200%", 3f to "300%").forEach { (z, l) ->
                    AssistChip(onClick = { v.zoomTo(z) }, label = { Text(l) }); Spacer(Modifier.width(6.dp))
                }
            }
        }
    }
}

@Composable
fun SetPasswordDialog(act: ViewerActivity, close: () -> Unit) {
    val s = act.session
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Filled.Lock, null) },
        title = { Text(stringResource(R.string.password)) },
        text = {
            Column {
                Text(stringResource(if (s.protectPassword != null) R.string.pw_is_set else R.string.pw_not_set), fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(pw, { pw = it }, singleLine = true, label = { Text(stringResource(R.string.new_password)) },
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                OutlinedTextField(pw2, { pw2 = it }, singleLine = true, label = { Text(stringResource(R.string.confirm_password)) },
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    isError = pw2.isNotEmpty() && pw != pw2)
                Text(stringResource(R.string.pw_applied_on_save), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            Button(enabled = pw.length >= 1 && pw == pw2, onClick = { s.protectPassword = pw; s.dirty = true; act.toast(R.string.pw_set_toast); close() }) {
                Text(stringResource(R.string.set_password))
            }
        },
        dismissButton = {
            Row {
                if (s.protectPassword != null) TextButton(onClick = { s.protectPassword = null; s.dirty = true; act.toast(R.string.pw_removed_toast); close() }) {
                    Text(stringResource(R.string.remove_password))
                }
                TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
            }
        }
    )
}

@Composable
fun InfoDialog(act: ViewerActivity, close: () -> Unit) {
    val s = act.session
    val info by produceState<DocInfo?>(null) {
        val f = s.cur
        value = withContext(Dispatchers.IO) { try { PdfOps.info(f, s.protectPassword != null) } catch (e: Throwable) { null } }
    }
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Filled.Info, null) },
        title = { Text(stringResource(R.string.doc_info)) },
        text = {
            val i = info
            if (i == null) CircularProgressIndicator() else Column {
                @Composable fun row(l: Int, v: String) { Row(Modifier.padding(vertical = 3.dp)) { Text(stringResource(l) + ": ", fontWeight = FontWeight.SemiBold); Text(v.ifBlank { "—" }) } }
                row(R.string.file_name, s.title)
                row(R.string.title, i.title)
                row(R.string.author, i.author)
                row(R.string.pages, i.pages.toString())
                row(R.string.pdf_version, i.version.toString())
                row(R.string.file_size, String.format(Locale.US, "%.2f MB", s.cur.length() / 1048576.0))
                row(R.string.producer, i.producer)
                row(R.string.protected_label, stringResource(if (i.encrypted) R.string.yes else R.string.no))
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.ok)) } }
    )
}

@Composable
fun GoToDialog(act: ViewerActivity, close: () -> Unit) {
    var t by remember { mutableStateOf("") }
    val n = act.session.pageCount
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.go_to_page)) },
        text = {
            OutlinedTextField(t, { t = it.filter { c -> c.isDigit() } }, singleLine = true, label = { Text("1 – $n", style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        },
        confirmButton = {
            Button(onClick = { t.toIntOrNull()?.let { act.docView.goToPage((it - 1).coerceIn(0, n - 1)) }; close() }) { Text(stringResource(R.string.go)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
fun CompressDialog(act: ViewerActivity, close: () -> Unit) {
    val s = act.session
    var level by remember { mutableStateOf(1) }
    val working = stringResource(R.string.working)
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Filled.Compress, null) },
        title = { Text(stringResource(R.string.compress)) },
        text = {
            Column {
                Text(stringResource(R.string.compress_body), fontSize = 13.sp)
                listOf(R.string.c_low, R.string.c_medium, R.string.c_high).forEachIndexed { i, l ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { level = i }) {
                        RadioButton(level == i, { level = i }); Text(stringResource(l))
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val (q, dim) = when (level) { 0 -> 0.8f to 2200; 1 -> 0.6f to 1600; else -> 0.4f to 1100 }
                val before = s.cur.length()
                s.fileOp(working, false, { a, b -> PdfOps.compress(a, b, q, dim) }) {
                    val after = s.cur.length()
                    act.toast(act.getString(R.string.compress_result, before / 1024, after / 1024))
                }
                close()
            }) { Text(stringResource(R.string.compress)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
fun ExistingDialog(act: ViewerActivity, e: ExistingAnnot, close: () -> Unit) {
    var text by remember { mutableStateOf(e.contents) }
    val editable = e.subtype in setOf("Text", "Highlight", "Underline", "StrikeOut", "Squiggly", "Square", "Circle", "Line", "Ink", "Stamp", "FreeText", "Polygon", "PolyLine")
    AlertDialog(
        onDismissRequest = close,
        title = { Text(e.subtype) },
        text = {
            Column {
                if (editable) OutlinedTextField(text, { text = it }, minLines = 3, label = { Text(stringResource(R.string.comment)) }, modifier = Modifier.fillMaxWidth())
                else Text(e.contents.ifBlank { "—" })
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { act.session.eraseExisting(listOf(e)); close() }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
                if (editable && text != e.contents) Button(onClick = { act.session.editExistingContents(e, text); close() }) { Text(stringResource(R.string.save)) }
                else TextButton(onClick = close) { Text(stringResource(R.string.close)) }
            }
        }
    )
}

/** Unsaved work of a previous session was found. */
@Composable
fun DraftDialog(time: Long, restore: () -> Unit, discard: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        icon = { Icon(Icons.Filled.Restore, null) },
        title = { Text(stringResource(R.string.draft_title)) },
        text = { Text(stringResource(R.string.draft_body, android.text.format.DateFormat.getDateFormat(LocalContext.current).format(java.util.Date(time)) + " " +
            android.text.format.DateFormat.getTimeFormat(LocalContext.current).format(java.util.Date(time)))) },
        confirmButton = { Button(onClick = restore) { Text(stringResource(R.string.draft_restore)) } },
        dismissButton = { TextButton(onClick = discard) { Text(stringResource(R.string.draft_discard), color = MaterialTheme.colorScheme.error) } }
    )
}

@Composable
fun SignedWarningDialog(act: ViewerActivity, thenFinish: Boolean, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Filled.Verified, null) },
        title = { Text(stringResource(R.string.signed_warn_title)) },
        text = { Text(stringResource(R.string.signed_warn_body)) },
        confirmButton = { Button(onClick = { close(); act.saveCopy(thenFinish) }) { Text(stringResource(R.string.signed_warn_copy)) } },
        dismissButton = {
            Row {
                TextButton(onClick = { close(); act.save(thenFinish, signedOk = true) }) { Text(stringResource(R.string.signed_warn_overwrite), color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
            }
        }
    )
}

@Composable
fun ConfirmExitDialog(act: ViewerActivity, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.unsaved_title)) },
        text = { Text(stringResource(R.string.unsaved_body)) },
        confirmButton = { Button(onClick = { close(); act.save(thenFinish = true) }) { Text(stringResource(R.string.save)) } },
        dismissButton = {
            Row {
                TextButton(onClick = { close(); act.session.discard = true; act.finish() }) { Text(stringResource(R.string.discard), color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
            }
        }
    )
}

@Composable
fun HelpDialog(close: () -> Unit) {
    EdgeDialog(onDismiss = close, centered = true) {
        Surface(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.86f)) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.QuestionMark, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.help), fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    IconButton(onClick = close) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
                }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    listOf(
                        R.string.h_view_t to R.string.h_view,
                        R.string.h_annot_t to R.string.h_annot,
                        R.string.h_draw_t to R.string.h_draw,
                        R.string.h_sign_t to R.string.h_sign,
                        R.string.h_pages_t to R.string.h_pages,
                        R.string.h_save_t to R.string.h_save,
                        R.string.h_more_t to R.string.h_more,
                        R.string.h_tools_t to R.string.h_tools,
                        R.string.h_ai_t to R.string.h_ai,
                        R.string.h_spen_t to R.string.h_spen,
                    ).forEach { (t, b) ->
                        Text(stringResource(t), fontWeight = FontWeight.Bold, fontSize = 16.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                        Text(stringResource(b), fontSize = 14.sp, lineHeight = 21.sp)
                    }
                }
            }
        }
    }
}


@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()
        .toggleable(checked, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onChange).heightIn(min = 48.dp).padding(vertical = 2.dp)) {
        Text(label, modifier = Modifier.weight(1f), fontSize = 14.sp)
        Switch(checked, null)
    }
}


/**
 * Text field that previews text exactly as it will appear on the page: white "paper" background
 * in both light and dark mode, so any ink colour the user picks stays visible.
 */
@Composable
fun paperFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = Color.White,
    unfocusedContainerColor = Color.White,
    focusedTextColor = Color(0xFF212121),
    unfocusedTextColor = Color(0xFF212121),
    cursorColor = Rimon,
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
    focusedPlaceholderColor = Color(0xFF8A8A8A),
    unfocusedPlaceholderColor = Color(0xFF8A8A8A),
    selectionColors = androidx.compose.foundation.text.selection.TextSelectionColors(handleColor = Rimon, backgroundColor = Rimon.copy(alpha = 0.3f))
)

/** Green that stays readable on both light and dark surfaces. */
@Composable
fun okGreen() = if (com.rimon.pdf.ui.isAppDark()) Color(0xFF81C784) else Color(0xFF2E7D32)
