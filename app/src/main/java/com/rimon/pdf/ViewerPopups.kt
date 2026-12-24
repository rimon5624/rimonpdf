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
fun TextSelectionPopup(act: ViewerActivity, anchor: PointF) {
    val density = LocalDensity.current
    val top = freeTop(act.ui) + 8.dp
    val y = with(density) { (anchor.y - 64.dp.toPx()).coerceAtLeast(top.toPx()) }
    Surface(
        shape = RoundedCornerShape(16.dp), shadowElevation = 10.dp, color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.offset { IntOffset(0, y.toInt()) }.sideInsets().fillMaxWidth().padding(horizontal = 12.dp)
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
    Box(Modifier.fillMaxSize().sideInsets().padding(top = freeTop(act.ui) + 12.dp), contentAlignment = Alignment.TopCenter) {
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
