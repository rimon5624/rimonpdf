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

        // the document view knows how much of it is covered, so no part of a page stays behind a bar
        val density = LocalDensity.current
        val statusPx = with(density) { topInset(ui).roundToPx() }
        val navPx = with(density) { bottomInset(ui).roundToPx() }
        val coverTop = if (ui.barsVisible || ui.searchOpen || ui.tool != Tool.NONE) maxOf(ui.topBarPx, statusPx) else statusPx
        val coverBottom = if (ui.barsVisible || ui.tool != Tool.NONE) maxOf(ui.bottomBarPx, navPx) else navPx
        LaunchedEffect(coverTop, coverBottom) { view.setCovered(coverTop, coverBottom) }

        // ---------------- top bar ----------------
        AnimatedVisibility(
            visible = ui.barsVisible || ui.searchOpen || ui.tool != Tool.NONE,
            enter = slideInVertically { -it } + fadeIn(), exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Box(Modifier.onGloballyPositioned { ui.topBarPx = it.size.height }) { if (ui.searchOpen) SearchBar(act) else TopBar(act) }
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
