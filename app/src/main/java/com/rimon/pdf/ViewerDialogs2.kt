@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package com.rimon.pdf

import android.graphics.Color as AColor
import android.graphics.RectF
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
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
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

// ----------------------------------------------------------------------
// Edit existing text (white-out + replacement)
// ----------------------------------------------------------------------

@Composable
fun EditTextDialog(act: ViewerActivity, d: Dlg.EditText, close: () -> Unit) {
    val existing = if (d.glyphs.isEmpty()) act.pendingReplaceEdit else null
    val pt = remember(d) { PageText(d.glyphs) }
    val original = remember(d) { if (d.glyphs.isNotEmpty()) pt.logicalText(d.glyphs) else "" }
    val cover = remember(d) {
        existing?.cover ?: RectF(d.glyphs.first().rect).also { r -> d.glyphs.forEach { r.union(it.rect) }; r.inset(-1.5f, -1f) }
    }
    val autoSize = remember(d) { existing?.fontSize ?: (d.glyphs.map { it.rect.height() }.sorted().getOrElse(d.glyphs.size / 2) { 12f } * 0.82f).coerceIn(5f, 60f) }
    var text by remember { mutableStateOf(existing?.text ?: original) }
    var size by remember { mutableStateOf(autoSize) }
    var bold by remember { mutableStateOf(existing?.bold ?: false) }
    var color by remember { mutableStateOf(existing?.color ?: AColor.parseColor("#212121")) }
    AlertDialog(
        onDismissRequest = { act.pendingReplaceEdit = null; close() },
        icon = { Icon(Icons.Filled.EditNote, null) },
        title = { Text(stringResource(R.string.t_edit_text)) },
        text = {
            Column {
                if (original.isNotEmpty()) Text(stringResource(R.string.original_text, original), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(text, { text = it }, minLines = 2, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    colors = paperFieldColors(),
                    textStyle = LocalTextStyle.current.copy(fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, color = Color(color)))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.font_size), fontSize = 12.sp)
                    Slider(size, { size = it }, valueRange = 5f..48f, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                    Text(String.format(Locale.US, "%.0f", size), fontSize = 12.sp)
                }
                FilterChip(bold, { bold = !bold }, label = { Text(stringResource(R.string.bold)) }, leadingIcon = { Icon(Icons.Filled.FormatBold, null) })
                ColorRow(color) { color = it }
                Text(stringResource(R.string.edit_text_note), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            Button(onClick = {
                val s = act.session
                if (existing != null) s.replaceAnnot(existing, existing.copy(text = text, fontSize = size, bold = bold, color = color))
                else s.addAnnot(Annot.Replace(nextAnnotId(), d.page, color, cover, text, size, bold))
                act.docView.annots = s.annots
                act.pendingReplaceEdit = null; close()
            }) { Text(stringResource(R.string.done)) }
        },
        dismissButton = { TextButton(onClick = { act.pendingReplaceEdit = null; close() }) { Text(stringResource(R.string.cancel)) } }
    )
}

// ----------------------------------------------------------------------
// OCR
// ----------------------------------------------------------------------

@Composable
fun OcrDialog(act: ViewerActivity, close: () -> Unit) {
    val n = act.session.pageCount
    var scope by remember { mutableStateOf(1) }
    var from by remember { mutableStateOf("1") }
    var to by remember { mutableStateOf(n.toString()) }
    var skip by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Filled.DocumentScanner, null) },
        title = { Text(stringResource(R.string.ocr)) },
        text = {
            Column {
                Text(stringResource(R.string.ocr_body), fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                listOf(R.string.current_page, R.string.all_pages, R.string.page_range).forEachIndexed { i, l ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { scope = i }) {
                        RadioButton(scope == i, { scope = i }); Text(stringResource(l))
                    }
                }
                if (scope == 2) Row {
                    OutlinedTextField(from, { from = it.filter(Char::isDigit) }, singleLine = true, label = { Text(stringResource(R.string.from)) },
                        modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(to, { to = it.filter(Char::isDigit) }, singleLine = true, label = { Text(stringResource(R.string.to)) },
                        modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                SwitchRow(stringResource(R.string.ocr_skip_text), skip) { skip = it }
            }
        },
        confirmButton = {
            Button(onClick = {
                val pages = when (scope) {
                    0 -> listOf(act.ui.page)
                    1 -> (0 until n).toList()
                    else -> { val a = (from.toIntOrNull() ?: 1).coerceIn(1, n); val b = (to.toIntOrNull() ?: n).coerceIn(a, n); (a - 1 until b).toList() }
                }
                close(); act.runOcr(pages, skip && scope != 0)
            }) { Text(stringResource(R.string.start)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
    )
}

// ----------------------------------------------------------------------
// AI: send to any AI app (free) or Gemini API (free tier, PAID beyond)
// ----------------------------------------------------------------------

@Composable
fun AiSheet(act: ViewerActivity, selection: String?, close: () -> Unit) {
    val s = act.session
    val co = rememberCoroutineScope()
    // 0 = selection, 1 = page text, 2 = page image, 3 = whole document
    var scope by remember { mutableStateOf(if (selection != null) 0 else 1) }
    val presets = listOf(
        R.string.ai_p_summarize, R.string.ai_p_explain, R.string.ai_p_translate_he, R.string.ai_p_translate_en,
        R.string.ai_p_points, R.string.ai_p_questions, R.string.ai_p_rewrite, R.string.ai_handwriting_prompt
    ).map { stringResource(it) }
    var templates by remember { mutableStateOf(Prefs.aiTemplates()) }
    var prompt by remember { mutableStateOf(presets[0]) }
    var tab by remember { mutableStateOf(0) }
    var answer by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf(Prefs.geminiKey) }
    var model by remember { mutableStateOf(Prefs.geminiModel) }
    var models by remember { mutableStateOf(listOf<String>()) }
    var defaultApp by remember { mutableStateOf(Prefs.aiApp) }
    val mime = when (scope) { 2 -> "image/jpeg"; 3 -> "application/pdf"; else -> "text/plain" }
    val targets = remember(mime) { AiShare.targets(act, mime) }

    suspend fun contentText(): String = when (scope) {
        0 -> selection ?: ""
        1 -> s.textOfPage(act.ui.page)
        else -> ""
    }

    fun sendTo(t: AiShare.Target?) {
        co.launch {
            try {
                when (scope) {
                    0, 1 -> {
                        val body = contentText()
                        if (body.isBlank()) { act.toast(R.string.no_text_on_page); return@launch }
                        AiShare.send(act, t, prompt + "\n\n" + body, null, "text/plain")
                    }
                    2 -> {
                        val f = act.pageImageFile(act.ui.page)
                        AiShare.copyToClipboard(act, prompt); act.toast(R.string.prompt_copied)
                        AiShare.send(act, t, prompt, act.shareUri(f), "image/jpeg")
                    }
                    else -> {
                        val f = s.shareFile()
                        AiShare.copyToClipboard(act, prompt); act.toast(R.string.prompt_copied)
                        AiShare.send(act, t, prompt, act.shareUri(f), "application/pdf")
                    }
                }
            } catch (e: Exception) { act.toast(e.message ?: act.getString(R.string.error_generic)) }
        }
    }

    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxHeight(0.92f).padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ai_assistant), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.ai_what), fontWeight = FontWeight.SemiBold)
            FlowRow {
                val opts = listOfNotNull(
                    if (selection != null) 0 to R.string.ai_scope_selection else null,
                    1 to R.string.ai_scope_page, 2 to R.string.ai_scope_image, 3 to R.string.ai_scope_doc
                )
                opts.forEach { (i, l) -> FilterChip(scope == i, { scope = i }, label = { Text(stringResource(l)) }); Spacer(Modifier.width(6.dp)) }
            }
            if (scope == 0 && selection != null) Text(selection, maxLines = 3, overflow = TextOverflow.Ellipsis, fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.ai_instruction), fontWeight = FontWeight.SemiBold)
            FlowRow {
                (presets + templates).forEach { p -> AssistChip(onClick = { prompt = p }, label = { Text(p, maxLines = 1) }); Spacer(Modifier.width(6.dp)) }
            }
            OutlinedTextField(prompt, { prompt = it }, minLines = 2, modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    IconButton(onClick = {
                        if (prompt.isNotBlank() && prompt !in templates && prompt !in presets) { templates = templates + prompt; Prefs.setAiTemplates(templates); act.toast(R.string.template_saved) }
                    }) { Icon(Icons.Filled.BookmarkAdd, stringResource(R.string.save_template)) }
                })
            if (templates.isNotEmpty()) TextButton(onClick = { templates = emptyList(); Prefs.setAiTemplates(emptyList()) }) { Text(stringResource(R.string.clear_templates), fontSize = 12.sp) }

            Spacer(Modifier.height(8.dp))
            TabRow(selectedTabIndex = tab) {
                Tab(tab == 0, { tab = 0 }, text = { Text(stringResource(R.string.ai_tab_apps)) })
                Tab(tab == 1, { tab = 1 }, text = { Text(stringResource(R.string.ai_tab_gemini)) })
            }
            Spacer(Modifier.height(8.dp))
            if (tab == 0) {
                Text(stringResource(R.string.ai_apps_body), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                val sorted = targets.sortedByDescending { "${it.pkg}/${it.activity}" == defaultApp }
                FlowRow {
                    sorted.forEach { t ->
                        val isDef = "${t.pkg}/${t.activity}" == defaultApp
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isDef) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.padding(3.dp).combinedClickable(
                                onClick = { sendTo(t) },
                                onLongClick = { defaultApp = "${t.pkg}/${t.activity}"; Prefs.aiApp = defaultApp; act.toast(act.getString(R.string.ai_default_set, t.label)) })
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (isDef) { Icon(Icons.Filled.Star, null, Modifier.size(14.dp), tint = Color(0xFFFFB300)); Spacer(Modifier.width(4.dp)) }
                                Text(t.label, fontWeight = if (t.known) FontWeight.SemiBold else FontWeight.Normal)
                            }
                        }
                    }
                    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.padding(3.dp).clickable { sendTo(null) }) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) { Icon(Icons.Filled.Share, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.other_app)) }
                    }
                }
                Text(stringResource(R.string.ai_longpress_default), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Surface(shape = RoundedCornerShape(12.dp), color = Color(0x1AFFB300), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.gemini_paid_note), fontSize = 12.sp, modifier = Modifier.padding(10.dp))
                }
                Spacer(Modifier.height(6.dp))
                if (Prefs.geminiKey.isBlank()) {
                    var wizard by remember { mutableStateOf(false) }
                    Button(onClick = { wizard = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.AutoFixHigh, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.gemini_wizard))
                    }
                    if (wizard) GeminiWizard { saved -> wizard = false; if (saved) { key = Prefs.geminiKey; model = Prefs.geminiModel } }
                    Text(stringResource(R.string.gemini_key_how), fontSize = 12.sp)
                    OutlinedTextField(key, { key = it }, singleLine = true, label = { Text(stringResource(R.string.gemini_key)) },
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    Button(enabled = key.isNotBlank(), onClick = { Prefs.geminiKey = key; key = Prefs.geminiKey }) { Text(stringResource(R.string.save)) }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        var open by remember { mutableStateOf(false) }
                        Box(Modifier.weight(1f)) {
                            OutlinedButton(onClick = {
                                open = true
                                if (models.isEmpty()) co.launch {
                                    models = try { withContext(Dispatchers.IO) { Gemini.listModels(Prefs.geminiKey) } } catch (e: Exception) { act.toast(e.message ?: ""); emptyList() }
                                }
                            }, modifier = Modifier.fillMaxWidth()) { Text(model, maxLines = 1); Icon(Icons.Filled.ArrowDropDown, null) }
                            DropdownMenu(open, { open = false }) {
                                models.forEach { m -> DropdownMenuItem(text = { Text(m) }, onClick = { model = m; Prefs.geminiModel = m; open = false }) }
                            }
                        }
                        TextButton(onClick = { Prefs.geminiKey = ""; key = "" }) { Text(stringResource(R.string.remove_key)) }
                    }
                    Button(enabled = !running, modifier = Modifier.fillMaxWidth(), onClick = {
                        running = true; answer = null
                        co.launch {
                            try {
                                val res = when (scope) {
                                    0, 1 -> {
                                        val body = contentText()
                                        withContext(Dispatchers.IO) { Gemini.generate(Prefs.geminiKey, model, prompt + "\n\n" + body, null) }
                                    }
                                    2 -> {
                                        // a single page: send that page as its own small PDF
                                        val src = s.finalFile()
                                        val one = java.io.File(act.cacheDir, "ai_page.pdf")
                                        withContext(Dispatchers.IO) { PdfOps.extractPages(src, one, listOf(act.ui.page)); Gemini.generate(Prefs.geminiKey, model, prompt, one) }
                                    }
                                    else -> {
                                        val f = s.finalFile()
                                        if (f.length() > 18L * 1024 * 1024) {
                                            val sb = StringBuilder()
                                            for (p in 0 until s.pageCount) { sb.append(s.textOfPage(p)).append("\n\n"); if (sb.length > 400_000) break }
                                            withContext(Dispatchers.IO) { Gemini.generate(Prefs.geminiKey, model, prompt + "\n\n" + sb.take(400_000), null) }
                                        } else withContext(Dispatchers.IO) { Gemini.generate(Prefs.geminiKey, model, prompt, f) }
                                    }
                                }
                                answer = res
                            } catch (e: Exception) { answer = "⚠ " + (e.message ?: e.toString()) }
                            running = false
                        }
                    }) {
                        if (running) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
                        Text(stringResource(R.string.ai_run))
                    }
                    answer?.let { a ->
                        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            Column(Modifier.padding(12.dp)) {
                                SelectionContainer { Text(a, style = LocalTextStyle.current.copy(textDirection = TextDirection.Content)) }
                                Row {
                                    TextButton(onClick = { AiShare.copyToClipboard(act, a); act.toast(R.string.copied) }) { Text(stringResource(R.string.copy)) }
                                    TextButton(onClick = { act.pasteAsNote(a) }) { Text(stringResource(R.string.add_as_note)) }
                                    TextButton(onClick = { act.shareText(a) }) { Text(stringResource(R.string.share)) }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = { act.pasteAsNote(act.clipboardText()) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.ContentPaste, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.paste_answer_note))
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ----------------------------------------------------------------------
// Compare
// ----------------------------------------------------------------------

@Composable
fun CompareSheet(act: ViewerActivity, close: () -> Unit) {
    val diffs = act.ui.diffs
    val done = {
        act.ui.diffs = null
        act.docView.searchHits = act.session.searchResults.groupBy({ it.page }, { it.rect })
        act.docView.currentHit = null
        close()
    }
    ModalBottomSheet(onDismissRequest = { close() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        Column(Modifier.fillMaxHeight(0.8f).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Difference, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.compare), fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (diffs != null) TextButton(onClick = done) { Text(stringResource(R.string.clear_marks)) }
            }
            if (diffs == null) {
                Text(stringResource(R.string.compare_body), fontSize = 13.sp)
                Spacer(Modifier.height(10.dp))
                Button(onClick = { close(); act.pickCompare() }) { Icon(Icons.Filled.FolderOpen, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.choose_other_file)) }
            } else {
                val rem = diffs.count { !it.added }; val add = diffs.count { it.added }
                Text(stringResource(R.string.compare_summary, rem, add), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (diffs.isEmpty()) EmptyNote(R.string.compare_identical)
                LazyColumn(Modifier.weight(1f)) {
                    items(diffs) { d ->
                        ListItem(
                            leadingContent = {
                                Box(Modifier.clip(RoundedCornerShape(6.dp)).background(if (d.added) Color(0xFF2E7D32) else Color(0xFFC62828)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                                    Text(if (d.added) "+" else "−", color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            },
                            headlineContent = { Text(d.text, maxLines = 3, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text(stringResource(if (d.added) R.string.diff_added else R.string.diff_removed)) },
                            trailingContent = { Text(stringResource(R.string.page_n, d.page + 1), fontSize = 12.sp) },
                            modifier = Modifier.clickable {
                                val r = d.rects.firstOrNull()
                                act.docView.currentHit = r?.let { d.page to it }
                                act.docView.goToPage(d.page, true, r?.let { android.graphics.PointF(it.centerX(), it.centerY()) })
                                close()
                            }
                        )
                    }
                }
                OutlinedButton(onClick = { close(); act.pickCompare() }) { Text(stringResource(R.string.choose_other_file)) }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

// ----------------------------------------------------------------------
// Watermark / page numbers / header & footer
// ----------------------------------------------------------------------

@Composable
fun MarksDialog(act: ViewerActivity, close: () -> Unit) {
    val n = act.session.pageCount
    var wm by remember { mutableStateOf("") }
    var wmColor by remember { mutableStateOf(AColor.parseColor("#C62839")) }
    var wmOpacity by remember { mutableStateOf(0.18f) }
    var wmSize by remember { mutableStateOf(60f) }
    var diag by remember { mutableStateOf(true) }
    var numbers by remember { mutableStateOf(false) }
    var fmtIdx by remember { mutableStateOf(1) }
    var pos by remember { mutableStateOf(1) }
    var header by remember { mutableStateOf("") }
    var footer by remember { mutableStateOf("") }
    var fs by remember { mutableStateOf(10f) }
    var from by remember { mutableStateOf("1") }
    var to by remember { mutableStateOf(n.toString()) }
    val formats = listOf("{n}", "{n} / {N}", stringResource(R.string.fmt_page_of))
    val working = stringResource(R.string.working)
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(shape = RoundedCornerShape(24.dp), modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(vertical = 8.dp).fillMaxWidth(0.95f).fillMaxHeight(0.9f)) {
            Column(Modifier.padding(18.dp)) {
                Text(stringResource(R.string.marks), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.watermark), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
                    OutlinedTextField(wm, { wm = it }, singleLine = true, label = { Text(stringResource(R.string.watermark_text)) }, modifier = Modifier.fillMaxWidth())
                    if (wm.isNotBlank()) {
                        ColorRow(wmColor) { wmColor = it }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.opacity), fontSize = 12.sp, modifier = Modifier.width(64.dp))
                            Slider(wmOpacity, { wmOpacity = it }, valueRange = 0.05f..0.8f, modifier = Modifier.weight(1f))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.font_size), fontSize = 12.sp, modifier = Modifier.width(64.dp))
                            Slider(wmSize, { wmSize = it }, valueRange = 16f..140f, modifier = Modifier.weight(1f))
                        }
                        SwitchRow(stringResource(R.string.diagonal), diag) { diag = it }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    SwitchRow(stringResource(R.string.page_numbers), numbers) { numbers = it }
                    if (numbers) {
                        FlowRow { formats.forEachIndexed { i, f -> FilterChip(fmtIdx == i, { fmtIdx = i }, label = { Text(f.replace("{n}", "3").replace("{N}", "12")) }); Spacer(Modifier.width(6.dp)) } }
                        Row { listOf(R.string.pos_left, R.string.pos_center, R.string.pos_right).forEachIndexed { i, l -> FilterChip(pos == i, { pos = i }, label = { Text(stringResource(l)) }); Spacer(Modifier.width(6.dp)) } }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    OutlinedTextField(header, { header = it }, singleLine = true, label = { Text(stringResource(R.string.header)) }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(footer, { footer = it }, singleLine = true, label = { Text(stringResource(R.string.footer)) }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.marks_vars), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.font_size), fontSize = 12.sp, modifier = Modifier.width(64.dp))
                        Slider(fs, { fs = it }, valueRange = 6f..20f, modifier = Modifier.weight(1f))
                        Text("${fs.roundToInt()}", fontSize = 12.sp)
                    }
                    Row {
                        OutlinedTextField(from, { from = it.filter(Char::isDigit) }, singleLine = true, label = { Text(stringResource(R.string.from)) }, modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Spacer(Modifier.width(8.dp))
                        OutlinedTextField(to, { to = it.filter(Char::isDigit) }, singleLine = true, label = { Text(stringResource(R.string.to)) }, modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
                    Button(enabled = wm.isNotBlank() || numbers || header.isNotBlank() || footer.isNotBlank(), onClick = {
                        val a = (from.toIntOrNull() ?: 1).coerceIn(1, n); val b = (to.toIntOrNull() ?: n).coerceIn(a, n)
                        val o = MarksOptions(wm.trim(), wmColor, wmOpacity, wmSize, diag, numbers, formats[fmtIdx], pos, header, footer, fs,
                            AColor.DKGRAY, a - 1, b - 1)
                        act.session.fileOp(working, false, { s, d -> PdfTools.addMarks(s, d, o) })
                        close()
                    }) { Text(stringResource(R.string.apply)) }
                }
            }
        }
    }
}

// ----------------------------------------------------------------------
// Digital signature
// ----------------------------------------------------------------------

@Composable
fun DigitalSignSheet(act: ViewerActivity, close: () -> Unit) {
    val s = act.session
    var hasCert by remember { mutableStateOf(DigitalSign.hasCertificate()) }
    var sigs by remember { mutableStateOf<List<SigInfo>?>(null) }
    LaunchedEffect(Unit) {
        val f = s.originalFile ?: s.cur
        sigs = withContext(Dispatchers.IO) { try { DigitalSign.verify(f) } catch (e: Exception) { emptyList() } }
    }
    var name by remember { mutableStateOf(Autofill.valueFor("full")) }
    var email by remember { mutableStateOf(Prefs.profile("email")) }
    var org by remember { mutableStateOf(Prefs.profile("company")) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var location by remember { mutableStateOf(Prefs.profile("city")) }
    var creating by remember { mutableStateOf(false) }
    val co = rememberCoroutineScope()
    val df = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()) }

    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxHeight(0.92f).padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Verified, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.digital_signature), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))
            // existing signatures
            Text(stringResource(R.string.sigs_in_doc), fontWeight = FontWeight.SemiBold)
            val sl = sigs
            when {
                sl == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                sl.isEmpty() -> Text(stringResource(R.string.no_sigs), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> sl.forEach { g ->
                    val ok = g.valid == true && g.coversWholeFile
                    ListItem(
                        leadingContent = { Icon(if (ok) Icons.Filled.Verified else Icons.Filled.GppMaybe, null, tint = if (ok) okGreen() else MaterialTheme.colorScheme.error) },
                        headlineContent = { Text(g.name) },
                        supportingContent = {
                            Text(listOfNotNull(g.date?.let { df.format(it) }, g.reason.ifBlank { null },
                                stringResource(when { g.valid == false -> R.string.sig_invalid; !g.coversWholeFile -> R.string.sig_changed_after; g.valid == true -> R.string.sig_valid; else -> R.string.sig_unknown })
                            ).joinToString(" · "), fontSize = 12.sp)
                        }
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            Text(stringResource(R.string.my_certificate), fontWeight = FontWeight.SemiBold)
            if (!hasCert) {
                Text(stringResource(R.string.cert_none_body), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.full_name)) }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(email, { email = it }, singleLine = true, label = { Text(stringResource(R.string.email)) }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(org, { org = it }, singleLine = true, label = { Text(stringResource(R.string.organization)) }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(pw, { pw = it }, singleLine = true, label = { Text(stringResource(R.string.cert_password)) },
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(pw2, { pw2 = it }, singleLine = true, label = { Text(stringResource(R.string.confirm_password)) },
                    visualTransformation = PasswordVisualTransformation(), isError = pw2.isNotEmpty() && pw != pw2, modifier = Modifier.fillMaxWidth())
                Row(Modifier.padding(top = 6.dp)) {
                    Button(enabled = !creating && name.isNotBlank() && pw.length >= 4 && pw == pw2, onClick = {
                        creating = true
                        co.launch {
                            try {
                                withContext(Dispatchers.Default) { DigitalSign.createSelfSigned(name.trim(), email.trim(), org.trim(), pw.toCharArray()) }
                                Prefs.certName = name.trim(); hasCert = true; pw2 = ""
                                act.toast(R.string.cert_created)
                            } catch (e: Exception) { act.toast(e.message ?: act.getString(R.string.error_generic)) }
                            creating = false
                        }
                    }) { Text(stringResource(R.string.create_cert)) }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(enabled = pw.isNotEmpty(), onClick = { act.importP12(pw.toCharArray()); close() }) { Text(stringResource(R.string.import_p12)) }
                }
                Text(stringResource(R.string.import_p12_hint), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Badge, null); Spacer(Modifier.width(8.dp))
                    Text(Prefs.certName.ifBlank { "—" }, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { DigitalSign.deleteCertificate(); Prefs.certName = ""; hasCert = false }) {
                        Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                    }
                }
                OutlinedTextField(pw, { pw = it }, singleLine = true, label = { Text(stringResource(R.string.cert_password)) },
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(reason, { reason = it }, singleLine = true, label = { Text(stringResource(R.string.sign_reason)) }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(location, { location = it }, singleLine = true, label = { Text(stringResource(R.string.sign_location)) }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.sign_note), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(enabled = pw.isNotEmpty(), modifier = Modifier.fillMaxWidth().padding(top = 6.dp), onClick = { act.startSign(pw.toCharArray(), reason, location); close() }) {
                    Icon(Icons.Filled.Verified, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.sign_and_save))
                }
            }
            Spacer(Modifier.height(10.dp))
            Surface(shape = RoundedCornerShape(12.dp), color = Color(0x1AFFB300)) {
                Text(stringResource(R.string.cert_paid_note), fontSize = 12.sp, modifier = Modifier.padding(10.dp))
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ----------------------------------------------------------------------
// Reflow (text-only reading)
// ----------------------------------------------------------------------

private fun reflowParagraphs(text: String): List<String> {
    val out = ArrayList<String>(); val cur = StringBuilder()
    for (raw in text.split('\n')) {
        val line = raw.trim()
        if (line.isEmpty()) { if (cur.isNotEmpty()) { out.add(cur.toString()); cur.clear() }; continue }
        if (cur.isNotEmpty()) cur.append(' ')
        cur.append(line)
        if (line.last() in ".:!?;״\"") { out.add(cur.toString()); cur.clear() }
    }
    if (cur.isNotEmpty()) out.add(cur.toString())
    return out
}

@Composable
fun ReflowDialog(act: ViewerActivity, close: () -> Unit) {
    val s = act.session
    var size by remember { mutableStateOf(Prefs.reflowSize) }
    val night = act.docView.colorMode == com.rimon.pdf.pdf.ColorMode.NIGHT
    val sepia = act.docView.colorMode == com.rimon.pdf.pdf.ColorMode.SEPIA
    val bg = when { night -> Color(0xFF151517); sepia -> Color(0xFFF6ECD2); else -> Color(0xFFFFFDF9) }
    val fg = if (night) Color(0xFFE6E6E6) else Color(0xFF222222)
    val listState = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = act.ui.page.coerceIn(0, max(0, s.pageCount - 1)))
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = bg) {
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = close) { Icon(Icons.Filled.Close, stringResource(R.string.close), tint = fg) }
                    Text(stringResource(R.string.reflow), color = fg, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    IconButton(onClick = { size = (size - 2).coerceAtLeast(12f); Prefs.reflowSize = size }) { Icon(Icons.Filled.TextDecrease, null, tint = fg) }
                    Text("${size.roundToInt()}", color = fg)
                    IconButton(onClick = { size = (size + 2).coerceAtMost(40f); Prefs.reflowSize = size }) { Icon(Icons.Filled.TextIncrease, null, tint = fg) }
                }
                LazyColumn(state = listState, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)) {
                    items((0 until s.pageCount).toList()) { p ->
                        val text by produceState<String?>(null, p) { value = s.textOfPage(p) }
                        Text(stringResource(R.string.page_n, p + 1), color = if (night) Color(0xFFFFB3B1) else Rimon, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
                        val t = text
                        if (t == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else if (t.isBlank()) Text(stringResource(R.string.no_text_on_page), color = fg.copy(alpha = 0.6f), fontSize = 13.sp)
                        else SelectionContainer {
                            Column {
                                reflowParagraphs(t).forEach { para ->
                                    Text(para, color = fg, fontSize = size.sp, lineHeight = (size * 1.55f).sp,
                                        style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                                        modifier = Modifier.fillMaxWidth().padding(bottom = (size * 0.6f).dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ----------------------------------------------------------------------
// Export annotations / images
// ----------------------------------------------------------------------

@Composable
fun ExportAnnotsDialog(act: ViewerActivity, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Filled.Summarize, null) },
        title = { Text(stringResource(R.string.export_annots)) },
        text = { Text(stringResource(R.string.export_annots_body)) },
        confirmButton = {
            Row {
                OutlinedButton(onClick = { close(); act.exportAnnotations(false) }) { Text(stringResource(R.string.fmt_txt)) }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { close(); act.exportAnnotations(true) }) { Text(stringResource(R.string.fmt_word)) }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
fun ExportImagesDialog(act: ViewerActivity, close: () -> Unit) {
    val n = act.session.pageCount
    var scope by remember { mutableStateOf(0) }
    var png by remember { mutableStateOf(false) }
    var dpi by remember { mutableStateOf(150) }
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Filled.Collections, null) },
        title = { Text(stringResource(R.string.export_images)) },
        text = {
            Column {
                listOf(R.string.current_page, R.string.all_pages).forEachIndexed { i, l ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { scope = i }) { RadioButton(scope == i, { scope = i }); Text(stringResource(l)) }
                }
                Row { FilterChip(!png, { png = false }, label = { Text("JPG") }); Spacer(Modifier.width(8.dp)); FilterChip(png, { png = true }, label = { Text("PNG") }) }
                Row { listOf(96, 150, 300).forEach { d -> FilterChip(dpi == d, { dpi = d }, label = { Text("$d DPI") }); Spacer(Modifier.width(6.dp)) } }
                Text(stringResource(R.string.choose_folder_hint), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            Button(onClick = { close(); act.exportImages(if (scope == 0) listOf(act.ui.page) else (0 until n).toList(), png, dpi) }) { Text(stringResource(R.string.choose_folder)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
    )
}

// ----------------------------------------------------------------------
// Measurement scale
// ----------------------------------------------------------------------

@Composable
fun CalibrateDialog(act: ViewerActivity, close: () -> Unit) {
    val s = act.session
    val paperCm = 2.54f / 72f
    val presets = listOf(
        stringResource(R.string.scale_paper_cm) to MeasureScale(paperCm, "cm"),
        stringResource(R.string.scale_paper_mm) to MeasureScale(paperCm * 10f, "mm"),
        stringResource(R.string.scale_paper_in) to MeasureScale(1f / 72f, "in"),
        "1:50 (m)" to MeasureScale(paperCm / 100f * 50f, "m"),
        "1:100 (m)" to MeasureScale(paperCm / 100f * 100f, "m"),
        "1:200 (m)" to MeasureScale(paperCm / 100f * 200f, "m"),
        "1:500 (m)" to MeasureScale(paperCm / 100f * 500f, "m"),
        "1:1000 (m)" to MeasureScale(paperCm / 100f * 1000f, "m"),
    )
    val ref = (act.ui.selected as? Annot.Measure)?.takeIf { !it.closed }
        ?: s.annots.filterIsInstance<Annot.Measure>().lastOrNull { !it.closed }
    var real by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf("m") }
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Filled.Straighten, null) },
        title = { Text(stringResource(R.string.set_scale)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.scale_presets), fontWeight = FontWeight.SemiBold)
                FlowRow {
                    presets.forEach { (l, sc) -> AssistChip(onClick = { s.setScale(sc); close() }, label = { Text(l) }); Spacer(Modifier.width(6.dp)) }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text(stringResource(R.string.scale_from_line), fontWeight = FontWeight.SemiBold)
                if (ref == null) Text(stringResource(R.string.scale_need_line), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else {
                    Text(stringResource(R.string.scale_line_now, ref.label), fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(real, { real = it.replace(',', '.').filter { c -> c.isDigit() || c == '.' } }, singleLine = true,
                            label = { Text(stringResource(R.string.real_length)) }, modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                        Spacer(Modifier.width(8.dp))
                        OutlinedTextField(unit, { unit = it.take(6) }, singleLine = true, label = { Text(stringResource(R.string.unit)) }, modifier = Modifier.width(90.dp))
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = ref != null && (real.toFloatOrNull() ?: 0f) > 0f, onClick = {
                val r = ref ?: return@Button
                s.setScale(MeasureScale(real.toFloat() / r.lengthPts(), unit.ifBlank { "m" })); close()
            }) { Text(stringResource(R.string.apply)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
    )
}

// ----------------------------------------------------------------------
// Personal details (autofill) and auto-scroll
// ----------------------------------------------------------------------

@Composable
fun ProfileDialog(close: () -> Unit) {
    val labels = mapOf(
        "first" to R.string.pf_first, "last" to R.string.pf_last, "id" to R.string.pf_id, "birth" to R.string.pf_birth,
        "phone" to R.string.pf_phone, "email" to R.string.email, "street" to R.string.pf_street, "city" to R.string.pf_city,
        "zip" to R.string.pf_zip, "company" to R.string.organization, "role" to R.string.pf_role
    )
    val values = remember { mutableStateMapOf<String, String>().apply { Prefs.profileKeys.forEach { put(it, Prefs.profile(it)) } } }
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Filled.Badge, null) },
        title = { Text(stringResource(R.string.my_details)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.my_details_body), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Prefs.profileKeys.forEach { k ->
                    OutlinedTextField(values[k] ?: "", { values[k] = it }, singleLine = true, label = { Text(stringResource(labels[k] ?: R.string.title)) },
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = when (k) { "id", "zip" -> KeyboardType.Number; "phone" -> KeyboardType.Phone; "email" -> KeyboardType.Email; else -> KeyboardType.Text }))
                }
            }
        },
        confirmButton = { Button(onClick = { values.forEach { (k, v) -> Prefs.setProfile(k, v) }; close() }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
fun AutoScrollDialog(act: ViewerActivity, close: () -> Unit) {
    var sp by remember { mutableStateOf(Prefs.autoScrollSpeed) }
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Filled.PlayCircle, null) },
        title = { Text(stringResource(R.string.auto_scroll)) },
        text = {
            Column {
                Text(stringResource(R.string.auto_scroll_body), fontSize = 13.sp)
                Slider(sp, { sp = it }, valueRange = 5f..300f)
                Text(stringResource(R.string.speed_n, sp.roundToInt()), fontSize = 12.sp)
            }
        },
        confirmButton = {
            Button(onClick = { Prefs.autoScrollSpeed = sp; act.docView.startAutoScroll(sp); act.ui.autoScrolling = true; act.ui.barsVisible = false; close() }) {
                Text(stringResource(R.string.start))
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
    )
}
