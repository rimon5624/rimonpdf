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
            var own by remember { mutableStateOf(Prefs.ownCamera) }
            Text(stringResource(R.string.camera_which), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            FlowRow {
                FilterChip(!own, { own = false; Prefs.ownCamera = false }, label = { Text(stringResource(R.string.camera_google)) }); Spacer(Modifier.width(6.dp))
                FilterChip(own, { own = true; Prefs.ownCamera = true }, label = { Text(stringResource(R.string.camera_own)) })
            }
            Text(stringResource(if (own) R.string.camera_own_hint else R.string.camera_google_hint), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        val qq = foldText(q.trim()).text
        list.filter { (cat == null || it.category == cat) && (qq.isEmpty() || foldText(it.name).text.contains(qq) || foldText(Prefs.scanText(it.uri)).text.contains(qq)) }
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
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more)) }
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
    FlowRow {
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
