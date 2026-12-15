@file:OptIn(ExperimentalMaterial3Api::class)

package com.rimon.pdf

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rimon.pdf.pdf.Gemini
import com.rimon.pdf.pdf.GeminiHttpException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val KEY_RE = Regex("AIza[0-9A-Za-z_\\-]{35}")
private const val STUDIO_KEYS = "https://aistudio.google.com/apikey"
private const val STUDIO_HOME = "https://aistudio.google.com/"

private fun clipboardKey(ctx: Context): String? = try {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: ""
    KEY_RE.find(t)?.value
} catch (e: Exception) { null }

private fun open(ctx: Context, url: String) {
    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
}

/** Result of testing a key against Google. */
private sealed class TestResult {
    data object Ok : TestResult()
    data object BadKey : TestResult()
    data object NoInternet : TestResult()
    data class Other(val msg: String) : TestResult()
}

private suspend fun testKey(key: String): Pair<TestResult, List<String>> = withContext(Dispatchers.IO) {
    try {
        val models = Gemini.listModels(key)
        TestResult.Ok to models
    } catch (e: GeminiHttpException) {
        (if (e.code == 400 || e.code == 401 || e.code == 403) TestResult.BadKey else TestResult.Other("HTTP ${e.code}")) to emptyList()
    } catch (e: java.net.UnknownHostException) {
        TestResult.NoInternet to emptyList()
    } catch (e: java.io.IOException) {
        TestResult.NoInternet to emptyList()
    } catch (e: Exception) {
        TestResult.Other(e.message ?: e.toString()) to emptyList()
    }
}

private fun recommended(models: List<String>): String =
    models.firstOrNull { it == Gemini.DEFAULT_MODEL }
        ?: models.filter { "flash" in it && "lite" !in it && "exp" !in it && "preview" !in it }.maxOrNull()
        ?: models.firstOrNull { "flash" in it } ?: models.firstOrNull() ?: Gemini.DEFAULT_MODEL

/** Settings card: shows the connection status and opens the wizard. */
@Composable
fun GeminiCard() {
    var wizard by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf(Prefs.geminiKey) }
    var status by remember { mutableStateOf<String?>(null) }
    val co = rememberCoroutineScope()
    val ctx = LocalContext.current
    val connected = key.isNotBlank()
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.gemini_card_title), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (connected) okGreen() else MaterialTheme.colorScheme.outline))
            }
            Text(
                if (connected) stringResource(R.string.gemini_connected, Prefs.geminiModel) else stringResource(R.string.gemini_not_connected),
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)
            )
            status?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary) }
            Spacer(Modifier.height(6.dp))
            if (!connected) {
                Button(onClick = { wizard = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.AutoFixHigh, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.gemini_wizard))
                }
            } else {
                Row {
                    TextButton(onClick = {
                        status = ctx.getString(R.string.gemini_testing)
                        co.launch {
                            val (r, _) = testKey(key)
                            status = when (r) {
                                is TestResult.Ok -> ctx.getString(R.string.gemini_ok)
                                is TestResult.BadKey -> ctx.getString(R.string.gemini_bad_key)
                                is TestResult.NoInternet -> ctx.getString(R.string.gemini_no_internet)
                                is TestResult.Other -> r.msg
                            }
                        }
                    }) { Text(stringResource(R.string.gemini_test_again)) }
                    TextButton(onClick = { wizard = true }) { Text(stringResource(R.string.gemini_replace)) }
                    TextButton(onClick = { Prefs.geminiKey = ""; key = ""; status = null }) { Text(stringResource(R.string.remove_key), color = MaterialTheme.colorScheme.error) }
                }
                TextButton(onClick = { open(ctx, STUDIO_HOME) }) {
                    Icon(Icons.Filled.OpenInNew, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.gemini_usage_link), fontSize = 12.sp)
                }
            }
            Text(stringResource(R.string.gemini_paid_note), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (wizard) GeminiWizard { saved -> wizard = false; if (saved) { key = Prefs.geminiKey; status = null } }
}

/** Step-by-step connection wizard. [onClose] gets true when a key was saved. */
@Composable
fun GeminiWizard(onClose: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val co = rememberCoroutineScope()
    var step by remember { mutableStateOf(0) }
    var key by remember { mutableStateOf("") }
    var detected by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<TestResult?>(null) }
    var models by remember { mutableStateOf(listOf<String>()) }
    var model by remember { mutableStateOf(Gemini.DEFAULT_MODEL) }

    // When the user comes back from the browser, look for a key in the clipboard.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, step) {
        val obs = LifecycleEventObserver { _, ev ->
            if (ev == Lifecycle.Event.ON_RESUME && step == 2) co.launch { delay(450); clipboardKey(ctx)?.let { if (it != key) detected = it } }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(step) { if (step == 2) { delay(300); clipboardKey(ctx)?.let { if (it != key) detected = it } } }

    fun runTest() {
        testing = true; result = null
        co.launch {
            val (r, m) = testKey(key.trim())
            result = r; models = m; testing = false
            if (r is TestResult.Ok) { model = recommended(m); step = 3 }
        }
    }

    val steps = 4
    Dialog(onDismissRequest = { onClose(false) }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(shape = RoundedCornerShape(24.dp), modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(vertical = 8.dp).fillMaxWidth(0.95f).fillMaxHeight(0.88f)) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.gemini_wizard), fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    IconButton(onClick = { onClose(false) }) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
                }
                LinearProgressIndicator(progress = { (step + 1f) / steps }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                Text(stringResource(R.string.wizard_step, step + 1, steps), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    when (step) {
                        0 -> {
                            Text(stringResource(R.string.wz1_title), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.wz1_body), fontSize = 14.sp, lineHeight = 21.sp)
                            Spacer(Modifier.height(10.dp))
                            Surface(shape = RoundedCornerShape(12.dp), color = Color(0x1AFFB300)) {
                                Text(stringResource(R.string.gemini_paid_note), fontSize = 13.sp, modifier = Modifier.padding(10.dp))
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(stringResource(R.string.wz1_alt), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        1 -> {
                            Text(stringResource(R.string.wz2_title), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(8.dp))
                            listOf(R.string.wz2_s1, R.string.wz2_s2, R.string.wz2_s3, R.string.wz2_s4).forEachIndexed { i, s ->
                                Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
                                    Box(Modifier.size(24.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                                        Text("${i + 1}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Text(stringResource(s), fontSize = 14.sp, lineHeight = 20.sp)
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = { open(ctx, STUDIO_KEYS); step = 2 }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Filled.OpenInNew, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.wz2_open))
                            }
                            TextButton(onClick = { step = 2 }) { Text(stringResource(R.string.wz2_have_key)) }
                        }
                        2 -> {
                            Text(stringResource(R.string.wz3_title), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(8.dp))
                            detected?.let { d ->
                                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth().clickable { key = d; detected = null }) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.ContentPaste, null)
                                        Spacer(Modifier.width(8.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(stringResource(R.string.wz3_detected), fontWeight = FontWeight.SemiBold)
                                            Text(d.take(8) + "••••••••" + d.takeLast(4), fontSize = 12.sp)
                                        }
                                        Text(stringResource(R.string.wz3_use), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                            OutlinedTextField(key, { key = it.trim(); result = null }, singleLine = true, label = { Text(stringResource(R.string.gemini_key)) },
                                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                                supportingText = { if (key.isNotEmpty() && !KEY_RE.matches(key)) Text(stringResource(R.string.wz3_format_warn)) })
                            TextButton(onClick = { clipboardKey(ctx)?.let { key = it } ?: run {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                key = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim() ?: key
                            } }) { Icon(Icons.Filled.ContentPaste, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.wz3_paste)) }
                            when (val r = result) {
                                is TestResult.BadKey -> Text(stringResource(R.string.gemini_bad_key), color = MaterialTheme.colorScheme.error)
                                is TestResult.NoInternet -> Text(stringResource(R.string.gemini_no_internet), color = MaterialTheme.colorScheme.error)
                                is TestResult.Other -> Text(r.msg, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                                else -> {}
                            }
                            Text(stringResource(R.string.wz3_private), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                        }
                        else -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.CheckCircle, null, tint = okGreen())
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.wz4_title), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.wz4_body), fontSize = 14.sp)
                            Spacer(Modifier.height(6.dp))
                            val rec = recommended(models)
                            models.ifEmpty { listOf(Gemini.DEFAULT_MODEL) }.forEach { m ->
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { model = m }) {
                                    RadioButton(model == m, { model = m })
                                    Text(m, modifier = Modifier.weight(1f))
                                    if (m == rec) AssistChip(onClick = { model = m }, label = { Text(stringResource(R.string.recommended), fontSize = 11.sp) })
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (step > 0) TextButton(onClick = { step-- }) { Text(stringResource(R.string.back)) }
                    Spacer(Modifier.weight(1f))
                    when (step) {
                        0 -> Button(onClick = { step = 1 }) { Text(stringResource(R.string.next)) }
                        1 -> {}
                        2 -> Button(enabled = key.isNotBlank() && !testing, onClick = { runTest() }) {
                            if (testing) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(6.dp)) }
                            Text(stringResource(R.string.wz3_test))
                        }
                        else -> Button(onClick = { Prefs.geminiKey = key.trim(); Prefs.geminiModel = model; onClose(true) }) { Text(stringResource(R.string.wz4_save)) }
                    }
                }
            }
        }
    }
}
