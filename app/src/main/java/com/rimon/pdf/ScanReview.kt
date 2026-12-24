@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.rimon.pdf

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.RotateLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rimon.pdf.pdf.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.*

/** State of the "edit scan before saving" screen. */
class ScanReviewState(
    initial: List<ScanPage>, val opts: ScanOptions, val onDone: (List<ScanPage>) -> Unit, val onCancel: () -> Unit = {},
    val title: Int = R.string.review_title,
    /** Pictures (not a scan): no "as scan setting" filter; auto enhance keeps the chosen filter. */
    val imagesMode: Boolean = false,
    /** One picture: no page strip, ordering or "apply to all". */
    val single: Boolean = false
) {
    val pages = mutableStateListOf<ScanPage>().apply { addAll(initial) }
    var index by mutableIntStateOf(0)
    var crop by mutableStateOf(false)
    val cur: ScanPage get() = pages[index.coerceIn(0, pages.lastIndex)]
    fun update(e: PageEdit) { if (pages.isNotEmpty()) pages[index.coerceIn(0, pages.lastIndex)] = cur.copy(edit = e) }
}

private const val PREVIEW_PX = 1400

@Composable
fun ScanReviewScreen(s: ScanReviewState) {
    var askCancel by remember { mutableStateOf(false) }
    EdgeDialog(onDismiss = { askCancel = true }, centered = false) { pad ->
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().padding(pad)) {
                if (s.pages.isEmpty()) { LaunchedEffect(Unit) { s.onCancel() }; return@Column }
                val page = s.cur
                // ---- top bar ----
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { askCancel = true }) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(s.title, s.index + 1, s.pages.size), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        ResolutionLine(page, s.opts)
                    }
                    Button(onClick = { s.onDone(s.pages.toList()) }, contentPadding = PaddingValues(horizontal = 14.dp)) {
                        Icon(Icons.Filled.Check, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.save))
                    }
                }
                // ---- mode tabs ----
                TabRow(if (s.crop) 1 else 0, containerColor = MaterialTheme.colorScheme.surface) {
                    Tab(!s.crop, { s.crop = false }, text = { Text(stringResource(R.string.review_tab_fix)) }, icon = { Icon(Icons.Filled.Tune, null) })
                    Tab(s.crop, { s.crop = true }, text = { Text(stringResource(R.string.review_tab_crop)) }, icon = { Icon(Icons.Filled.Crop, null) })
                }
                // ---- image ----
                Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF2B2B2B)), contentAlignment = Alignment.Center) {
                    if (s.crop) CropEditor(s) else ResultPreview(s)
                }
                // ---- controls ----
                Column(Modifier.fillMaxWidth().heightIn(max = 250.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
                    if (s.crop) CropControls(s) else FixControls(s)
                }
                if (!s.single) { HorizontalDivider(); Thumbs(s) } else Spacer(Modifier.height(6.dp))
            }
        }
    }
    if (askCancel) AlertDialog(
        onDismissRequest = { askCancel = false },
        title = { Text(stringResource(R.string.review_cancel_q)) },
        text = { Text(stringResource(R.string.review_cancel_body)) },
        confirmButton = { TextButton(onClick = { askCancel = false; s.onCancel() }) { Text(stringResource(R.string.review_discard)) } },
        dismissButton = { TextButton(onClick = { askCancel = false }) { Text(stringResource(R.string.review_keep_editing)) } }
    )
    LaunchedEffect(s.pages.size) { if (s.index > s.pages.lastIndex) s.index = max(0, s.pages.lastIndex) }
}

/** "Source 3000×4000 px · saved ≈ 340 DPI (A4)": measured, not assumed. */
@Composable
private fun ResolutionLine(page: ScanPage, o: ScanOptions) {
    val ctx = LocalContext.current
    var sz by remember(page.src) { mutableStateOf<IntArray?>(null) }
    LaunchedEffect(page.src) { sz = withContext(Dispatchers.IO) { Img.size(ctx, page.src) } }
    val v = sz ?: return
    val long = max(v[0], v[1]); val short = min(v[0], v[1])
    val k = if (o.quality.maxDim > 0) min(1f, o.quality.maxDim.toFloat() / long) else 1f
    val dpi = (long * k / 11.69f).roundToInt()
    Text(stringResource(R.string.review_res, short, long, dpi), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ResultPreview(s: ScanReviewState) {
    val ctx = LocalContext.current
    val page = s.cur
    var img by remember { mutableStateOf<ImageBitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(page.src, page.edit) {
        delay(180)
        busy = true
        val r = withContext(Dispatchers.Default) {
            var sk = 0f
            val b = try { ScanPipeline.preview(ctx, page, s.opts, PREVIEW_PX) { sk = it } } catch (e: Throwable) { null }
            b to sk
        }
        failed = r.first == null
        if (r.first != null) img = r.first!!.asImageBitmap()
        lastSkew = r.second
        busy = false
    }
    img?.let { Image(it, null, Modifier.fillMaxSize().padding(8.dp), contentScale = ContentScale.Fit) }
    if (busy) CircularProgressIndicator(Modifier.size(36.dp), color = Color.White)
    if (failed && !busy) Text(stringResource(R.string.error_generic), color = Color.White)
}

/** Last automatic deskew angle measured by the preview (shown next to the switch). */
private var lastSkew by mutableFloatStateOf(0f)

@Composable
private fun FixControls(s: ScanReviewState) {
    val e = s.cur.edit
    FlowRow(verticalArrangement = Arrangement.Center) {
        AssistChip(onClick = { s.update(PageEdit.auto(e).let { if (s.imagesMode) it.copy(filter = e.filter) else it }) }, label = { Text(stringResource(R.string.review_auto)) },
            leadingIcon = { Icon(Icons.Filled.AutoFixHigh, null, Modifier.size(18.dp)) }, modifier = Modifier.padding(end = 6.dp))
        AssistChip(onClick = { s.update(PageEdit.ORIGINAL) }, label = { Text(stringResource(R.string.review_original)) },
            leadingIcon = { Icon(Icons.Filled.SettingsBackupRestore, null, Modifier.size(18.dp)) }, modifier = Modifier.padding(end = 6.dp))
        if (s.pages.size > 1 && !s.single) AssistChip(onClick = {
            val src = e
            for (i in s.pages.indices) s.pages[i] = s.pages[i].copy(edit = src.adjustmentsOnly(s.pages[i].edit))
        }, label = { Text(stringResource(R.string.review_apply_all)) }, leadingIcon = { Icon(Icons.Filled.DoneAll, null, Modifier.size(18.dp)) })
    }
    Text(stringResource(R.string.review_filter), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        (if (s.imagesMode) emptyList() else listOf(PageFilter.AUTO to R.string.f_auto)).plus(listOf(PageFilter.ORIGINAL to R.string.f_original, PageFilter.GRAY to R.string.color_gray,
            PageFilter.BW to R.string.color_bw, PageFilter.WHITEBOARD to R.string.mode_board)).forEach { (f, l) ->
            FilterChip(e.filter == f, { s.update(e.copy(filter = f)) }, label = { Text(stringResource(l)) }); Spacer(Modifier.width(6.dp))
        }
    }
    SwitchRow(stringResource(R.string.review_deskew), e.autoDeskew) { s.update(e.copy(autoDeskew = it)) }
    if (e.autoDeskew && abs(lastSkew) >= 0.1f) Text(stringResource(R.string.review_skew_found, "%.1f".format(abs(lastSkew))), fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
    SwitchRow(stringResource(R.string.review_flatten), e.flatten) { s.update(e.copy(flatten = it)) }
    SwitchRow(stringResource(R.string.review_levels), e.autoLevels) { s.update(e.copy(autoLevels = it)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.review_rotate), fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f))
        IconButton(onClick = { s.update(e.copy(rot90 = (e.rot90 + 3) % 4)) }) { Icon(Icons.AutoMirrored.Filled.RotateLeft, stringResource(R.string.rotate_left)) }
        IconButton(onClick = { s.update(e.copy(rot90 = (e.rot90 + 1) % 4)) }) { Icon(Icons.AutoMirrored.Filled.RotateRight, stringResource(R.string.rotate_right)) }
    }
    CommitSlider(stringResource(R.string.review_angle), e.angle, -15f..15f, "%.1f°") { s.update(s.cur.edit.copy(angle = it)) }
    CommitSlider(stringResource(R.string.review_brightness), e.brightness, -1f..1f, null) { s.update(s.cur.edit.copy(brightness = it)) }
    CommitSlider(stringResource(R.string.review_contrast), e.contrast, -1f..1f, null) { s.update(s.cur.edit.copy(contrast = it)) }
    CommitSlider(stringResource(R.string.review_sharpen), e.sharpen, 0f..1f, null) { s.update(s.cur.edit.copy(sharpen = it)) }
}

/** Slider that only commits when the finger is lifted (the full-quality preview is not recomputed while dragging). */
@Composable
private fun CommitSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, fmt: String?, commit: (Float) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, modifier = Modifier.width(92.dp))
        Slider(v, { v = it }, valueRange = range, onValueChangeFinished = { commit(if (abs(v) < (range.endInclusive - range.start) * 0.01f) 0f else v) }, modifier = Modifier.weight(1f))
        Text(if (fmt != null) fmt.format(v) else "%+d".format((v * 100).roundToInt()), fontSize = 12.sp, modifier = Modifier.width(48.dp))
        IconButton(onClick = { v = 0f; commit(0f) }, enabled = value != 0f, modifier = Modifier.size(32.dp)) { Icon(Icons.Filled.Refresh, stringResource(R.string.reset), Modifier.size(18.dp)) }
    }
}

@Composable
private fun CropControls(s: ScanReviewState) {
    val ctx = LocalContext.current
    val e = s.cur.edit
    var detecting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Text(stringResource(R.string.review_crop_hint), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow {
        AssistChip(enabled = !detecting, onClick = {
            detecting = true
            val src = s.cur.src
            scope.launch {
                val q = withContext(Dispatchers.Default) { try { Img.decode(ctx, src, 900)?.let { b -> Enhance.detectQuad(b).also { b.recycle() } } } catch (e: Throwable) { null } }
                detecting = false
                if (q != null) s.update(s.cur.edit.copy(quad = q.toList(), autoCrop = false))
                else Toast.makeText(ctx, R.string.review_no_edges, Toast.LENGTH_SHORT).show()
            }
        }, label = { Text(stringResource(R.string.review_detect)) }, leadingIcon = { Icon(Icons.Filled.CenterFocusStrong, null, Modifier.size(18.dp)) },
            modifier = Modifier.padding(end = 6.dp))
        AssistChip(onClick = { s.update(e.copy(quad = null, autoCrop = false)) }, label = { Text(stringResource(R.string.review_full)) },
            leadingIcon = { Icon(Icons.Filled.Fullscreen, null, Modifier.size(18.dp)) })
    }
    SwitchRow(stringResource(R.string.review_autocrop), e.autoCrop && e.quad == null) { s.update(e.copy(autoCrop = it, quad = if (it) null else e.quad)) }
}

private val FULL = listOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)

@Composable
private fun CropEditor(s: ScanReviewState) {
    val ctx = LocalContext.current
    val page = s.cur
    var src by remember(page.src) { mutableStateOf<Bitmap?>(null) }
    var auto by remember(page.src) { mutableStateOf<List<Float>?>(null) }
    LaunchedEffect(page.src) {
        val r = withContext(Dispatchers.Default) {
            val b = try { Img.decode(ctx, page.src, PREVIEW_PX) } catch (e: Throwable) { null }
            val q = if (b != null && page.edit.autoCrop && page.edit.quad == null) try { Enhance.detectQuad(b)?.toList() } catch (e: Throwable) { null } else null
            b to q
        }
        src = r.first; auto = r.second
    }
    val bmp = src
    if (bmp == null) { CircularProgressIndicator(Modifier.size(36.dp), color = Color.White); return }
    val img = remember(bmp) { bmp.asImageBitmap() }
    val committed = page.edit.quad ?: auto ?: FULL
    var q by remember(page.src, committed) { mutableStateOf(committed) }
    var drag by remember { mutableIntStateOf(-1) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val handleR = with(density) { 13.dp.toPx() }
    val grab = with(density) { 44.dp.toPx() }
    val margin = with(density) { 22.dp.toPx() }
    val primary = MaterialTheme.colorScheme.primary
    fun fit(): Rect {
        val bw = box.width - 2 * margin; val bh = box.height - 2 * margin
        if (bw <= 0 || bh <= 0) return Rect.Zero
        val sc = min(bw / img.width, bh / img.height)
        val w = img.width * sc; val h = img.height * sc
        return Rect(Offset((box.width - w) / 2, (box.height - h) / 2), Size(w, h))
    }
    Canvas(Modifier.fillMaxSize().onSizeChanged { box = it }.pointerInput(img, committed) {
        detectDragGestures(
            onDragStart = { p ->
                val r = fit()
                var best = -1; var bd = grab
                for (i in 0..3) {
                    val d = hypot(r.left + q[i * 2] * r.width - p.x, r.top + q[i * 2 + 1] * r.height - p.y)
                    if (d < bd) { bd = d; best = i }
                }
                drag = best
            },
            onDragEnd = {
                if (drag >= 0) {
                    val nq = q.toFloatArray()
                    if (ScanMath.convex(nq) && ScanMath.polyArea(nq) > 0.02) s.update(s.cur.edit.copy(quad = q, autoCrop = false)) else q = committed
                }
                drag = -1
            },
            onDragCancel = { drag = -1; q = committed },
            onDrag = { ch, d ->
                ch.consume()
                val i = drag; if (i < 0) return@detectDragGestures
                val r = fit(); if (r.width <= 0f) return@detectDragGestures
                val nq = q.toMutableList()
                nq[i * 2] = (nq[i * 2] + d.x / r.width).coerceIn(0f, 1f)
                nq[i * 2 + 1] = (nq[i * 2 + 1] + d.y / r.height).coerceIn(0f, 1f)
                q = nq
            }
        )
    }) {
        val r = fit(); if (r.width <= 0f) return@Canvas
        drawImage(img, srcOffset = IntOffset.Zero, srcSize = IntSize(img.width, img.height),
            dstOffset = IntOffset(r.left.roundToInt(), r.top.roundToInt()), dstSize = IntSize(r.width.roundToInt(), r.height.roundToInt()))
        val pts = (0..3).map { Offset(r.left + q[it * 2] * r.width, r.top + q[it * 2 + 1] * r.height) }
        val path = Path().apply { moveTo(pts[0].x, pts[0].y); for (k in 1..3) lineTo(pts[k].x, pts[k].y); close() }
        drawPath(path, primary.copy(alpha = 0.16f))
        drawPath(path, primary, style = Stroke(width = 2.5.dp.toPx()))
        pts.forEachIndexed { i, p ->
            drawCircle(Color.White, handleR + 2.dp.toPx(), p)
            drawCircle(if (i == drag) Color(0xFFFFB300) else primary, handleR, p)
        }
        // magnifier while dragging a corner
        val i = drag
        if (i >= 0) {
            val p = pts[i]
            val rad = 52.dp.toPx(); val zoom = 2.6f
            val c = Offset(if (p.x < size.width / 2) size.width - rad - 12.dp.toPx() else rad + 12.dp.toPx(), rad + 12.dp.toPx())
            val circle = Path().apply { addOval(Rect(c, rad)) }
            clipPath(circle) {
                drawRect(Color.Black, topLeft = Offset(c.x - rad, c.y - rad), size = Size(rad * 2, rad * 2))
                val sc = r.width / img.width * zoom
                val half = rad / sc
                val ix = q[i * 2] * img.width; val iy = q[i * 2 + 1] * img.height
                val sx = (ix - half).roundToInt(); val sy = (iy - half).roundToInt(); val sw = (half * 2).roundToInt().coerceAtLeast(1)
                val cx0 = sx.coerceIn(0, img.width - 1); val cy0 = sy.coerceIn(0, img.height - 1)
                val cw = min(sw - (cx0 - sx), img.width - cx0); val chh = min(sw - (cy0 - sy), img.height - cy0)
                if (cw > 0 && chh > 0) drawImage(img, IntOffset(cx0, cy0), IntSize(cw, chh),
                    IntOffset((c.x - rad + (cx0 - sx) * sc).roundToInt(), (c.y - rad + (cy0 - sy) * sc).roundToInt()), IntSize((cw * sc).roundToInt(), (chh * sc).roundToInt()))
            }
            drawCircle(Color.White, rad, c, style = Stroke(2.dp.toPx()))
            drawLine(primary, Offset(c.x - 10.dp.toPx(), c.y), Offset(c.x + 10.dp.toPx(), c.y), 1.5.dp.toPx())
            drawLine(primary, Offset(c.x, c.y - 10.dp.toPx()), Offset(c.x, c.y + 10.dp.toPx()), 1.5.dp.toPx())
        }
    }
}

@Composable
private fun Thumbs(s: ScanReviewState) {
    val ctx = LocalContext.current
    val state = rememberLazyListState()
    LaunchedEffect(s.index) { if (s.pages.isNotEmpty()) state.animateScrollToItem(s.index.coerceIn(0, s.pages.lastIndex)) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        LazyRow(state = state, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) {
            itemsIndexed(s.pages) { i, p ->
                var t by remember(p.src) { mutableStateOf<ImageBitmap?>(null) }
                LaunchedEffect(p.src) { t = withContext(Dispatchers.IO) { try { Img.decode(ctx, p.src, 220)?.asImageBitmap() } catch (e: Throwable) { null } } }
                val sel = i == s.index
                Box(Modifier.padding(4.dp).size(54.dp, 72.dp).clip(RoundedCornerShape(8.dp)).background(Color.White)
                    .border(BorderStroke(if (sel) 3.dp else 1.dp, if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(8.dp))
                    .clickable { s.index = i }, contentAlignment = Alignment.BottomCenter) {
                    t?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    Text("${i + 1}", fontSize = 11.sp, color = Color.White, modifier = Modifier.background(Color(0x99000000), RoundedCornerShape(6.dp)).padding(horizontal = 5.dp))
                }
            }
        }
        if (s.pages.size > 1) {
            IconButton(onClick = { val i = s.index; if (i > 0) { val p = s.pages.removeAt(i); s.pages.add(i - 1, p); s.index = i - 1 } }, enabled = s.index > 0) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.review_move_before))
            }
            IconButton(onClick = { val i = s.index; if (i < s.pages.lastIndex) { val p = s.pages.removeAt(i); s.pages.add(i + 1, p); s.index = i + 1 } }, enabled = s.index < s.pages.lastIndex) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.review_move_after))
            }
            IconButton(onClick = { val i = s.index; s.pages.removeAt(i); s.index = min(i, s.pages.lastIndex) }) {
                Icon(Icons.Filled.Delete, stringResource(R.string.delete))
            }
        }
    }
}
