@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.rimon.pdf

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.rimon.pdf.pdf.PdfOps
import com.rimon.pdf.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    var recents by mutableStateOf(listOf<RecentFile>())
    var busy by mutableStateOf<String?>(null)
    private var pendingOutput: File? = null

    val openLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { openUri(it, persist = true) } }

    val saveNewLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val f = pendingOutput ?: return@registerForActivityResult
        pendingOutput = null
        if (uri != null) {
            try {
                contentResolver.openOutputStream(uri, "wt")!!.use { o -> f.inputStream().use { it.copyTo(o) } }
                openUri(uri, persist = true)
            } catch (e: Exception) { openFile(f) }
        } else openFile(f)
    }

    val mergeLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.size < 2) { if (uris.isNotEmpty()) toast(R.string.merge_need_two); return@registerForActivityResult }
        produce(getString(R.string.merging), "Merged") { out ->
            val files = uris.mapIndexed { i, u ->
                File(cacheDir, "m_$i.pdf").also { f -> contentResolver.openInputStream(u)!!.use { inp -> FileOutputStream(f).use { inp.copyTo(it) } } }
            }
            PdfOps.merge(files, out)
        }
    }

    val imagesLauncher = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        produce(getString(R.string.creating_pdf), "Images") { out -> PdfOps.imagesToPdf(this, uris, out) }
    }

    val scanLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val r = GmsDocumentScanningResult.fromActivityResultIntent(res.data)
            val pdfUri = r?.pdf?.uri
            if (pdfUri != null) produce(getString(R.string.saving), "Scan") { out ->
                contentResolver.openInputStream(pdfUri)!!.use { i -> FileOutputStream(out).use { i.copyTo(it) } }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RimonTheme {
                var chosen by remember { mutableStateOf(Prefs.languageChosen) }
                if (!chosen) LanguagePicker { tag -> Prefs.languageChosen = true; chosen = true; setLang(tag) }
                else HomeScreen(this)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        recents = Prefs.recents()
    }

    fun setLang(tag: String) {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
    }

    fun toast(id: Int) = Toast.makeText(this, id, Toast.LENGTH_SHORT).show()

    fun openUri(uri: Uri, persist: Boolean) {
        if (persist) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (e: Exception) {
                try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            }
        }
        startActivity(Intent(this, ViewerActivity::class.java).apply {
            data = uri; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        })
    }

    fun openFile(f: File) {
        startActivity(Intent(this, ViewerActivity::class.java).putExtra(ViewerActivity.EXTRA_PATH, f.absolutePath))
    }

    fun openRecent(r: RecentFile) {
        val u = Uri.parse(r.uri)
        if (u.scheme == "file") openFile(File(u.path ?: "")) else openUri(u, persist = false)
    }

    /** Builds a new PDF in the background, then asks where to save it and opens it. */
    fun produce(label: String, prefix: String, block: (File) -> Unit) {
        lifecycleScope.launch {
            busy = label
            val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
            val out = File(filesDir, "docs/${prefix}_$stamp.pdf").apply { parentFile?.mkdirs() }
            val ok = withContext(Dispatchers.IO) { try { block(out); true } catch (e: Throwable) { e.printStackTrace(); false } }
            busy = null
            if (!ok) { toast(R.string.error_generic); return@launch }
            pendingOutput = out
            saveNewLauncher.launch(out.name)
        }
    }

    fun startScan() {
        val opts = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(opts).getStartScanIntent(this)
            .addOnSuccessListener { sender -> scanLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener { toast(R.string.scanner_unavailable) }
    }
}

// ----------------------------------------------------------------------

@Composable
fun LanguagePicker(onPick: (String) -> Unit) {
    Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFFE2435A), Color(0xFF7A0F22)))),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            Box(Modifier.size(96.dp).clip(RoundedCornerShape(28.dp)).background(Color.White), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PictureAsPdf, null, tint = Rimon, modifier = Modifier.size(60.dp))
            }
            Spacer(Modifier.height(20.dp))
            Text("RimonPDF", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text("בחרו שפה · Choose language", color = Color.White.copy(alpha = 0.9f), fontSize = 16.sp)
            Spacer(Modifier.height(36.dp))
            LangButton("עברית", "🇮🇱") { onPick("iw") }
            Spacer(Modifier.height(14.dp))
            LangButton("English", "🇬🇧") { onPick("en") }
        }
    }
}

@Composable
fun LangButton(label: String, flag: String, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = Color.White, shadowElevation = 6.dp,
        modifier = Modifier.width(260.dp).clickable(onClick = onClick)) {
        Row(Modifier.padding(horizontal = 24.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(flag, fontSize = 26.sp)
            Spacer(Modifier.width(16.dp))
            Text(label, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF3A0A12))
        }
    }
}

@Composable
fun HomeScreen(act: MainActivity) {
    var tab by remember { mutableStateOf(0) }
    var settings by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    val list = if (tab == 0) act.recents else act.recents.filter { it.favorite }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(Rimon), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.PictureAsPdf, null, tint = Color.White, modifier = Modifier.size(22.dp))
                        }
                        Spacer(Modifier.width(10.dp))
                        Text("RimonPDF", fontWeight = FontWeight.Bold)
                    }
                },
                actions = {
                    IconButton(onClick = { help = true }) { Icon(Icons.AutoMirrored.Filled.Help, stringResource(R.string.help)) }
                    IconButton(onClick = { settings = true }) { Icon(Icons.Filled.Settings, stringResource(R.string.settings)) }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { act.openLauncher.launch(arrayOf("application/pdf")) },
                icon = { Icon(Icons.Filled.FolderOpen, null) },
                text = { Text(stringResource(R.string.open_pdf)) },
                containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary
            )
        }
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(bottom = 96.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    ActionCard(Icons.Filled.FolderOpen, stringResource(R.string.open_pdf), Color(0xFFC62839), Modifier.weight(1f)) { act.openLauncher.launch(arrayOf("application/pdf")) }
                    ActionCard(Icons.Filled.DocumentScanner, stringResource(R.string.scan), Color(0xFF1565C0), Modifier.weight(1f)) { act.startScan() }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    ActionCard(Icons.Filled.Collections, stringResource(R.string.images_to_pdf), Color(0xFF2E7D32), Modifier.weight(1f)) { act.imagesLauncher.launch("image/*") }
                    ActionCard(Icons.Filled.MergeType, stringResource(R.string.merge_pdfs), Color(0xFF6A1B9A), Modifier.weight(1f)) { act.mergeLauncher.launch(arrayOf("application/pdf")) }
                }
                Spacer(Modifier.height(12.dp))
                TabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
                    Tab(tab == 0, { tab = 0 }, text = { Text(stringResource(R.string.recent)) }, icon = { Icon(Icons.Filled.History, null) })
                    Tab(tab == 1, { tab = 1 }, text = { Text(stringResource(R.string.favorites)) }, icon = { Icon(Icons.Filled.Star, null) })
                }
            }
            if (list.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.Description, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(if (tab == 0) R.string.no_recent else R.string.no_favorites), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(list, key = { it.uri }) { r -> RecentRow(act, r) }
        }
        act.busy?.let { label ->
            Box(Modifier.fillMaxSize().background(Color(0x55000000)), contentAlignment = Alignment.Center) {
                Surface(shape = RoundedCornerShape(20.dp)) {
                    Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(28.dp)); Spacer(Modifier.width(16.dp)); Text(label)
                    }
                }
            }
        }
    }
    if (settings) HomeSettings(act) { settings = false }
    if (help) HelpDialog { help = false }
}

@Composable
fun ActionCard(icon: ImageVector, label: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp), color = color.copy(alpha = 0.10f),
        modifier = modifier.padding(4.dp).clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick)
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(color), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = Color.White)
            }
            Spacer(Modifier.width(10.dp))
            Text(label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 2)
        }
    }
}

@Composable
fun RecentRow(act: MainActivity, r: RecentFile) {
    var menu by remember { mutableStateOf(false) }
    val thumb = remember(r.thumb) { r.thumb?.let { android.graphics.BitmapFactory.decodeFile(it)?.asImageBitmap() } }
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClick = { act.openRecent(r) }, onLongClick = { menu = true })
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(width = 52.dp, height = 68.dp).clip(RoundedCornerShape(8.dp)).background(Color.White)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (thumb != null) Image(thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(Icons.Filled.PictureAsPdf, null, tint = Rimon)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            val ctx = LocalContext.current
            Text(
                listOfNotNull(
                    if (r.pages > 0) stringResource(R.string.n_pages, r.pages) else null,
                    if (r.size > 0) String.format(Locale.US, "%.1f MB", r.size / 1048576.0) else null,
                    DateUtils.getRelativeTimeSpanString(r.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
                ).joinToString(" · "),
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (r.page > 0) Text(stringResource(R.string.continue_page, r.page + 1), fontSize = 12.sp, color = Rimon)
            @Suppress("UNUSED_VARIABLE") val unused = ctx
        }
        IconButton(onClick = { Prefs.toggleFavorite(r.uri); act.recents = Prefs.recents() }) {
            Icon(if (r.favorite) Icons.Filled.Star else Icons.Filled.StarBorder, stringResource(R.string.favorites), tint = if (r.favorite) Color(0xFFFFB300) else MaterialTheme.colorScheme.outline)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.remove_from_list)) }, leadingIcon = { Icon(Icons.Filled.Close, null) },
                    onClick = { menu = false; Prefs.removeRecent(r.uri); act.recents = Prefs.recents() })
            }
        }
    }
}

@Composable
fun HomeSettings(act: MainActivity, close: () -> Unit) {
    var theme by remember { mutableStateOf(Prefs.appTheme) }
    val ctx = LocalContext.current
    val version = remember { try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (e: Exception) { "" } }
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Filled.Settings, null) },
        title = { Text(stringResource(R.string.settings)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.language), fontWeight = FontWeight.SemiBold)
                Row {
                    FilterChip(false, { act.setLang("iw") }, label = { Text("עברית") }, leadingIcon = { Icon(Icons.Filled.Language, null) })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(false, { act.setLang("en") }, label = { Text("English") }, leadingIcon = { Icon(Icons.Filled.Language, null) })
                }
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.app_theme), fontWeight = FontWeight.SemiBold)
                Row {
                    listOf("SYSTEM" to R.string.theme_system, "LIGHT" to R.string.theme_light, "DARK" to R.string.theme_dark).forEach { (k, l) ->
                        FilterChip(theme == k, { theme = k; Prefs.appTheme = k; act.recreate() }, label = { Text(stringResource(l)) })
                        Spacer(Modifier.width(6.dp))
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = { Prefs.clearRecents(); act.recents = Prefs.recents() }) {
                    Icon(Icons.Filled.DeleteSweep, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.clear_recents))
                }
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.about), fontWeight = FontWeight.SemiBold)
                Text("RimonPDF v$version", fontSize = 13.sp)
                Text(stringResource(R.string.about_body), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.ok)) } }
    )
}
