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
    data object PdfA : Dlg()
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
    var topBarPx by mutableStateOf(0)
    /** Pixels of the window that are NOT covered by our root (already inset by the system). */
    var rootTopPx by mutableStateOf(0)
    var rootGapPx by mutableStateOf(0)
    var stylusActive by mutableStateOf(false)
    var quickPaletteOpen by mutableStateOf(false)
}
