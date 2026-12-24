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
        Column(Modifier.sideInsets().padding(bottom = bottomInset(ui))) {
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
