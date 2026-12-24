@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.rimon.pdf

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.sp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.rimon.pdf.pdf.PdfOps
import com.rimon.pdf.pdf.ScanPage
import com.rimon.pdf.pdf.PageEdit
import com.rimon.pdf.pdf.ScanOptions
import com.rimon.pdf.pdf.PdfTools
import com.rimon.pdf.pdf.Security
import androidx.core.content.FileProvider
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
    var locked by mutableStateOf(Prefs.appLock && !Lock.unlocked)
    var unlockFile by mutableStateOf<File?>(null)      // waiting for a password
    var progress by mutableStateOf<Pair<Int, Int>?>(null)
    var folderVersion by mutableStateOf(0)
    /** Documents with unsaved work from a previous session. */
    var drafts by mutableStateOf(listOf<Draft>())
    val scan by lazy { ScanController(this) }

    companion object {
        const val ACTION_SCAN = "com.rimon.pdf.SCAN"
        const val ACTION_OPEN = "com.rimon.pdf.OPEN"
        const val ACTION_RECENT = "com.rimon.pdf.RECENT"
    }

    val cameraLauncher = registerForActivityResult(CameraScan()) { uris -> scan.onCamera(uris) }

    val scanSaveLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri -> scan.onAskSaved(uri) }

    val scansFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {}
            Prefs.scansFolder = uri.toString(); folderVersion++
        }
    }

    val expensesLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) try {
            contentResolver.openOutputStream(uri, "wt")!!.use { o -> Prefs.expensesFile.inputStream().use { it.copyTo(o) } }
            toast(R.string.saved)
        } catch (e: Exception) { toast(R.string.save_failed) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAction(intent)
        handleShared(intent)
    }
    private var pendingOutput: File? = null

    val openLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { openUri(it, persist = true) } }

    val saveNewLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val f = pendingOutput ?: return@registerForActivityResult
        pendingOutput = null
        if (uri != null) lifecycleScope.launch {
            busy = getString(R.string.saving)
            val ok = withContext(Dispatchers.IO) { try { SafeIo.copyToUri(this@MainActivity, f, uri); true } catch (e: Exception) { false } }
            busy = null
            // the private copy is only needed when saving failed
            if (ok) { f.delete(); openUri(uri, persist = true) } else { toast(R.string.save_failed_kept); openFile(f) }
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
        val q = Prefs.imageQuality
        if (!Prefs.editImages) {
            produce(getString(R.string.creating_pdf), "Images") { out -> PdfOps.imagesToPdf(this, uris, out, q) }
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            busy = getString(R.string.working)
            val local = scan.copyToCache(uris, "imgin")
            busy = null
            if (local.isEmpty()) { toast(R.string.error_generic); return@launch }
            scan.openReview(ScanController.IMAGES, local.map { ScanPage(it, PageEdit.ORIGINAL) }, null)
        }
    }

    val scanImagesLauncher = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris -> scan.openImages(uris) }

    /** Pictures shared from the gallery / another app open in the scan editor. */
    private fun handleShared(i: Intent?) {
        if (i == null || i.type?.startsWith("image/") != true) return
        val uris = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)) ?: emptyList<Uri>()
            else -> emptyList()
        }
        i.action = null   // handled once (not again after rotation)
        scan.openImages(uris)
    }

    val scanLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res -> scan.onScanResult(res) }

    val unlockLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val f = File(cacheDir, "unlock_${System.currentTimeMillis()}.pdf")
            val sec = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(uri)!!.use { i -> FileOutputStream(f).use { i.copyTo(it) } }
                PdfTools.security(f)
            }
            when (sec) {
                Security.NONE -> toast(R.string.not_protected)
                Security.RESTRICTED -> finishUnlock(f, null)
                Security.PASSWORD -> unlockFile = f
            }
        }
    }

    /** Removes the password (requires the correct one) and/or owner restrictions, then saves a copy. */
    fun finishUnlock(f: File, password: String?) {
        produce(getString(R.string.working), f.nameWithoutExtension.substringBefore("unlock_").ifBlank { "Unlocked" }) { out ->
            if (password != null) PdfOps.decryptTo(f, password, out) else PdfTools.stripSecurity(f, out)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val darkUi = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val barStyle = if (darkUi) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        setContent {
            RimonTheme {
                var chosen by remember { mutableStateOf(Prefs.languageChosen) }
                when {
                    !chosen -> LanguagePicker { tag -> Prefs.languageChosen = true; chosen = true; setLang(tag) }
                    locked -> LockedScreen { askUnlock() }
                    else -> HomeScreen(this)
                }
            }
        }
        if (locked) askUnlock()
        if (savedInstanceState == null) handleAction(intent)
        maintenance()
        if (savedInstanceState == null) { scan.recoverPending(); handleShared(intent) }
        else {
            // the system re-created the screen: bring back the work that was in progress
            pendingOutput = savedInstanceState.getString("out")?.let { File(it) }?.takeIf { it.exists() }
            unlockFile = savedInstanceState.getString("unlock")?.let { File(it) }?.takeIf { it.exists() }
            savedInstanceState.getString("review")?.let { scan.restoreState(it) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingOutput?.let { outState.putString("out", it.path) }
        unlockFile?.let { outState.putString("unlock", it.path) }
        scan.saveState()?.let { outState.putString("review", it) }
    }

    /** Protected app: no screenshots and no preview in the recent-apps screen. */
    fun updateSecure() {
        val w = android.view.WindowManager.LayoutParams.FLAG_SECURE
        if (Prefs.appLock) window.addFlags(w) else window.clearFlags(w)
    }

    // ---------------- widget, tile and shortcut ----------------
    private var afterUnlock: (() -> Unit)? = null
    private fun handleAction(i: Intent?) {
        val act: () -> Unit = when (i?.action) {
            ACTION_SCAN -> { { scan.showOptions = true } }
            ACTION_OPEN -> { { openLauncher.launch(arrayOf("application/pdf")) } }
            // only files that are already in the recent list
            ACTION_RECENT -> { val r = Prefs.recents().firstOrNull { it.uri == i.dataString } ?: return; { openRecent(r) } }
            else -> return
        }
        i.action = null
        if (locked) afterUnlock = act else act()
    }

    // ---------------- maintenance ----------------
    var update by mutableStateOf<Update?>(null)
    var updateProgress by mutableStateOf<Int?>(null)
    var crashFound by mutableStateOf(false)
    private var updateFile: File? = null

    private fun maintenance() {
        lifecycleScope.launch {
            crashFound = withContext(Dispatchers.IO) { CrashLog.hasNew(this@MainActivity) }
            if (Prefs.autoUpdateCheck && Prefs.languageChosen && System.currentTimeMillis() - Prefs.lastUpdateCheck > 86_400_000L)
                update = withContext(Dispatchers.IO) { try { Updater.check(this@MainActivity) } catch (e: Exception) { null } }
        }
    }

    fun checkUpdate() {
        lifecycleScope.launch {
            busy = getString(R.string.update_checking)
            val r = withContext(Dispatchers.IO) { runCatching { Updater.check(this@MainActivity) } }
            busy = null
            update = r.getOrNull()
            r.exceptionOrNull()?.let { android.util.Log.w("RimonPDF", "update check", it) }
            if (r.isFailure) toast(R.string.update_failed) else if (update == null) toast(R.string.update_none)
        }
    }

    fun installUpdate() {
        val u = update ?: return
        updateFile?.takeIf { it.exists() }?.let { Updater.install(this, it); return }
        lifecycleScope.launch {
            updateProgress = 0
            val f = withContext(Dispatchers.IO) { try { Updater.download(this@MainActivity, u) { p -> runOnUiThread { updateProgress = p } } } catch (e: Exception) { null } }
            updateProgress = null
            if (f == null) { toast(R.string.update_failed); return@launch }
            updateFile = f
            if (!Updater.install(this@MainActivity, f)) Toast.makeText(this@MainActivity, R.string.update_allow, Toast.LENGTH_LONG).show()
        }
    }

    fun shareCrash() {
        CrashLog.markShown(this); crashFound = false
        val f = CrashLog.export(this) ?: run { toast(R.string.crash_none); return }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(this, "$packageName.files", f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), getString(R.string.crash_share)))
    }

    private var backupPassword: CharArray? = null
    private val backupLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val pw = backupPassword; backupPassword = null
        if (uri != null && pw != null) lifecycleScope.launch {
            busy = getString(R.string.working)
            val ok = withContext(Dispatchers.IO) {
                val tmp = File(cacheDir, "share/backup.tmp").apply { parentFile?.mkdirs() }
                try { tmp.outputStream().use { Backup.write(this@MainActivity, Prefs.raw, pw, it) }; SafeIo.copyToUri(this@MainActivity, tmp, uri); true } catch (e: Exception) { e.printStackTrace(); false } finally { tmp.delete() }
            }
            busy = null; toast(if (ok) R.string.saved else R.string.save_failed)
        }
    }
    private val restoreLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val pw = backupPassword; backupPassword = null
        if (uri != null && pw != null) lifecycleScope.launch {
            busy = getString(R.string.working)
            val e = withContext(Dispatchers.IO) { runCatching { contentResolver.openInputStream(uri)!!.use { Backup.restore(this@MainActivity, Prefs.raw, pw, it) } }.exceptionOrNull() }
            busy = null
            toast(when (e) { null -> R.string.backup_restored; is Backup.WrongPassword -> R.string.wrong_password; else -> R.string.backup_invalid })
            if (e == null) { com.rimon.pdf.ui.applyNightMode(); recreate() }
        }
    }
    fun backup(pw: String) { backupPassword = pw.toCharArray(); backupLauncher.launch("RimonPDF_backup.rbk") }
    fun restoreBackup(pw: String) { backupPassword = pw.toCharArray(); restoreLauncher.launch(arrayOf("*/*")) }

    private var asking = false
    fun askUnlock() {
        if (asking) return
        asking = true
        Lock.authenticate(this, getString(R.string.unlock_title)) { ok -> asking = false; if (ok) { locked = false; afterUnlock?.let { afterUnlock = null; it() } } }
    }

    // ---------------- library search ----------------
    data class LibHit(val uri: String, val name: String, val page: Int, val snippet: String)

    private fun indexFile(r: RecentFile): List<String>? {
        val dir = File(filesDir, "index").apply { mkdirs() }
        val idx = File(dir, "${r.uri.hashCode()}.txt")
        val u = Uri.parse(r.uri)
        val tmp = File(cacheDir, "idx_${r.uri.hashCode()}.pdf")
        try {
            (if (u.scheme == "file") File(u.path ?: "").inputStream() else contentResolver.openInputStream(u))?.use { i -> FileOutputStream(tmp).use { i.copyTo(it) } }
                ?: return null
        } catch (e: Exception) { return null }
        val stamp = "${tmp.length()}"
        if (idx.exists()) {
            val txt = idx.readText()
            if (txt.substringBefore('\n') == stamp) { tmp.delete(); return txt.substringAfter('\n').split('\u000C') }
        }
        return try {
            val pages = PdfOps.load(tmp).use { doc -> (0 until doc.numberOfPages).map { p -> val t = PdfOps.extractPageText(doc, p); t.logicalText(t.glyphs) } }
            idx.writeText(stamp + "\n" + pages.joinToString("\u000C"))
            pages
        } catch (e: Exception) { null } finally { tmp.delete() }
    }

    suspend fun librarySearch(q: String): List<LibHit> = withContext(Dispatchers.IO) {
        val query = com.rimon.pdf.pdf.foldText(q.trim()).text
        if (query.isBlank()) return@withContext emptyList()
        val out = ArrayList<LibHit>()
        val files = Prefs.recents().filter { !Prefs.isLocked(it.uri) }
        files.forEachIndexed { i, r ->
            progress = i to files.size
            val pages = indexFile(r) ?: return@forEachIndexed
            pages.forEachIndexed { p, text ->
                val fold = com.rimon.pdf.pdf.foldText(text); val low = fold.text
                var at = low.indexOf(query)
                var n = 0
                while (at >= 0 && n < 3) {
                    val a = (fold.map[at] - 40).coerceAtLeast(0); val b = (fold.map[at + query.length - 1] + 41).coerceAtMost(text.length)
                    out.add(LibHit(r.uri, r.name, p, text.substring(a, b).replace('\n', ' ')))
                    at = low.indexOf(query, at + query.length); n++
                }
            }
        }
        progress = null
        out
    }

    fun openHit(h: LibHit, q: String) {
        val u0 = Uri.parse(h.uri)
        val u = if (u0.scheme == "file") FileProvider.getUriForFile(this, "$packageName.files", File(u0.path ?: "")) else u0
        launchViewer(u, persist = false, extras = Intent().putExtra(ViewerActivity.EXTRA_SEARCH, q).putExtra(ViewerActivity.EXTRA_PAGE, h.page))
    }

    override fun onResume() {
        super.onResume()
        recents = Prefs.recents()
        drafts = Drafts.list(this).filter { !Prefs.isLocked(it.uri) }
        updateSecure()
        if (Prefs.appLock && !Lock.unlocked && !locked) { locked = true; askUnlock() }
    }

    fun setLang(tag: String) {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
    }

    fun toast(id: Int) = Toast.makeText(this, id, Toast.LENGTH_SHORT).show()

    /** File whose access expired; the user re-picks it and the lists are updated. */
    private var reopenOld: String? = null
    private var reopenExtras: Intent? = null
    val reopenLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val old = reopenOld; val extras = reopenExtras
        reopenOld = null; reopenExtras = null
        if (uri == null || old == null) return@registerForActivityResult
        Prefs.removeRecent(old)
        Prefs.scans().firstOrNull { it.uri == old }?.let { r ->
            Prefs.removeScan(old)
            Prefs.addScan(r.copy(uri = uri.toString()))
            Prefs.setScanText(uri.toString(), Prefs.scanText(old))
        }
        if (Prefs.isLocked(old)) { Prefs.setLocked(old, false); Prefs.setLocked(uri.toString(), true) }
        recents = Prefs.recents()
        launchViewer(uri, persist = true, extras = extras)
    }

    private fun accessExpired(uri: Uri, extras: Intent?) {
        toast(R.string.access_expired)
        reopenOld = uri.toString(); reopenExtras = extras
        try { reopenLauncher.launch(arrayOf("application/pdf")) } catch (e: Exception) { }
    }

    /** Opens the viewer forwarding only the URI permissions we really hold. */
    fun launchViewer(uri: Uri, persist: Boolean, extras: Intent? = null) {
        if (persist) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (e: Exception) {
                try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            }
        }
        val flags = UriAccess.flags(this, uri) ?: run { accessExpired(uri, extras); return }
        val i = Intent(this, ViewerActivity::class.java).setData(uri).addFlags(flags)
        extras?.extras?.let { i.putExtras(it) }
        try { startActivity(i) } catch (e: SecurityException) { accessExpired(uri, extras) } catch (e: Exception) { toast(R.string.error_open) }
    }

    fun openUri(uri: Uri, persist: Boolean, category: String? = null) {
        launchViewer(uri, persist, category?.let { Intent().putExtra(ViewerActivity.EXTRA_CATEGORY, it) })
    }

    fun openDraft(d: Draft) {
        startActivity(Intent(this, ViewerActivity::class.java).setData(Uri.parse("draft:" + d.dir.name)).putExtra(ViewerActivity.EXTRA_DRAFT, d.dir.name))
    }

    fun openFile(f: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
        startActivity(Intent(this, ViewerActivity::class.java).setData(uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
    }

    fun openRecent(r: RecentFile) {
        val u = Uri.parse(r.uri)
        if (u.scheme == "file") openFile(File(u.path ?: "")) else openUri(u, persist = false)
    }

    /** Builds a new PDF in the background, then asks where to save it and opens it. */
    fun produce(label: String, prefix: String, done: () -> Unit = {}, block: (File) -> Unit) {
        lifecycleScope.launch {
            busy = label
            val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
            val out = SafeIo.unique(File(filesDir, "docs/${prefix}_$stamp.pdf")).apply { parentFile?.mkdirs() }
            val ok = withContext(Dispatchers.IO) { try { block(out); true } catch (e: Throwable) { e.printStackTrace(); false } }
            busy = null
            done()
            if (!ok) { toast(R.string.error_generic); return@launch }
            pendingOutput = out
            saveNewLauncher.launch(out.name)
        }
    }

    fun startScan() { scan.showOptions = true }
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
    var search by remember { mutableStateOf(false) }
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
                    IconButton(onClick = { search = true }) { Icon(Icons.Filled.ManageSearch, stringResource(R.string.library_search)) }
                    IconButton(onClick = { help = true }) { Icon(Icons.Filled.QuestionMark, stringResource(R.string.help)) }
                    IconButton(onClick = { settings = true }) { Icon(Icons.Filled.Settings, stringResource(R.string.settings)) }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { act.openLauncher.launch(arrayOf("application/pdf")) },
                icon = { Icon(Icons.Filled.FolderOpen, stringResource(R.string.open_pdf)) },
                text = { Text(stringResource(R.string.open_pdf)) },
                containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary
            )
        }
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(bottom = 96.dp)) {
            act.update?.let { u ->
                item(key = "update") {
                    NoticeCard(Icons.Filled.SystemUpdate, stringResource(R.string.update_found, u.version),
                        act.updateProgress?.let { stringResource(R.string.update_downloading, it) } ?: stringResource(R.string.update_tap, u.size / 1048576),
                        enabled = act.updateProgress == null, onClose = { act.update = null }) { act.installUpdate() }
                }
            }
            if (act.crashFound) item(key = "crash") {
                NoticeCard(Icons.Filled.BugReport, stringResource(R.string.crash_found), stringResource(R.string.crash_tap),
                    onClose = { CrashLog.markShown(act); act.crashFound = false }) { act.shareCrash() }
            }
            items(act.drafts, key = { "draft" + it.dir.name }) { d ->
                Surface(onClick = { act.openDraft(d) }, color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Row(Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Restore, null)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.draft_card), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(d.title, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        var ask by remember { mutableStateOf(false) }
                        IconButton(onClick = { ask = true }) { Icon(Icons.Filled.Delete, stringResource(R.string.draft_discard)) }
                        if (ask) AlertDialog(onDismissRequest = { ask = false }, title = { Text(stringResource(R.string.draft_discard_q)) }, text = { Text(d.title) },
                            confirmButton = { TextButton(onClick = { ask = false; Drafts.delete(d); act.drafts = act.drafts - d }) { Text(stringResource(R.string.draft_discard), color = MaterialTheme.colorScheme.error) } },
                            dismissButton = { TextButton(onClick = { ask = false }) { Text(stringResource(R.string.cancel)) } })
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    ActionCard(Icons.Filled.FolderOpen, stringResource(R.string.open_pdf), Color(0xFFC62839), Modifier.weight(1f)) { act.openLauncher.launch(arrayOf("application/pdf")) }
                    ActionCard(Icons.Filled.DocumentScanner, stringResource(R.string.scan), Color(0xFF1565C0), Modifier.weight(1f)) { act.startScan() }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    ActionCard(Icons.Filled.Collections, stringResource(R.string.images_to_pdf), Color(0xFF2E7D32), Modifier.weight(1f)) { act.imagesLauncher.launch("image/*") }
                    ActionCard(Icons.Filled.MergeType, stringResource(R.string.merge_pdfs), Color(0xFF6A1B9A), Modifier.weight(1f)) { act.mergeLauncher.launch(arrayOf("application/pdf")) }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    ActionCard(Icons.Filled.LockOpen, stringResource(R.string.remove_password_tool), Color(0xFFE65100), Modifier.weight(1f)) { act.unlockLauncher.launch(arrayOf("application/pdf")) }
                    ActionCard(Icons.Filled.ManageSearch, stringResource(R.string.library_search), Color(0xFF00838F), Modifier.weight(1f)) { search = true }
                }
                Spacer(Modifier.height(12.dp))
                TabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
                    Tab(tab == 0, { tab = 0 }, text = { Text(stringResource(R.string.recent)) }, icon = { Icon(Icons.Filled.History, null) })
                    Tab(tab == 1, { tab = 1 }, text = { Text(stringResource(R.string.favorites)) }, icon = { Icon(Icons.Filled.Star, null) })
                    Tab(tab == 2, { tab = 2 }, text = { Text(stringResource(R.string.scans_tab)) }, icon = { Icon(Icons.Filled.DocumentScanner, null) })
                }
            }
            if (tab == 2) item { ScansTab(act) }
            else if (list.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.Description, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(if (tab == 0) R.string.no_recent else R.string.no_favorites), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (tab != 2) items(list, key = { it.uri }) { r -> RecentRow(act, r) }
        }
        act.busy?.let { label ->
            // takes every touch, so nothing underneath can be started while working
            Box(Modifier.fillMaxSize().background(Color(0x55000000)).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }, contentAlignment = Alignment.Center) {
                Surface(shape = RoundedCornerShape(20.dp)) {
                    Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(28.dp)); Spacer(Modifier.width(16.dp))
                        Column {
                            Text(label)
                            act.progress?.let { (d, t) -> if (t > 1) Text("${d + 1} / $t", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr)) }
                        }
                    }
                }
            }
        }
    }
    if (settings) HomeSettings(act) { settings = false }
    if (act.scan.showOptions) ScanOptionsSheet(act.scan)
    if (act.scan.showResults) ScanResultSheet(act, act.scan)
    act.scan.review?.let { ScanReviewScreen(it) }
    if (search) LibrarySearchDialog(act) { search = false }
    act.unlockFile?.let { f ->
        var pw by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { act.unlockFile = null },
            icon = { Icon(Icons.Filled.Lock, null) },
            title = { Text(stringResource(R.string.password_required)) },
            text = {
                Column {
                    Text(stringResource(R.string.unlock_body))
                    OutlinedTextField(pw, { pw = it }, singleLine = true, label = { Text(stringResource(R.string.password)) },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                }
            },
            confirmButton = {
                Button(onClick = {
                    val ok = try { com.tom_roush.pdfbox.pdmodel.PDDocument.load(f, pw).close(); true } catch (e: Exception) { false }
                    if (ok) { act.unlockFile = null; act.finishUnlock(f, pw) } else act.toast(R.string.wrong_password)
                }) { Text(stringResource(R.string.remove_password)) }
            },
            dismissButton = { TextButton(onClick = { act.unlockFile = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }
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
            Text(label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 3)
        }
    }
}

@Composable
fun RecentRow(act: MainActivity, r: RecentFile) {
    var menu by remember { mutableStateOf(false) }
    val isLocked = remember(r.uri) { Prefs.isLocked(r.uri) }
    val thumb = remember(r.thumb) { if (isLocked) null else r.thumb?.let { android.graphics.BitmapFactory.decodeFile(it)?.asImageBitmap() } }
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
            else Icon(if (isLocked) Icons.Filled.Lock else Icons.Filled.PictureAsPdf, null, tint = Rimon)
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
            if (r.page > 0) Text(stringResource(R.string.continue_page, r.page + 1), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
            @Suppress("UNUSED_VARIABLE") val unused = ctx
        }
        IconButton(onClick = { Prefs.toggleFavorite(r.uri); act.recents = Prefs.recents() }) {
            Icon(if (r.favorite) Icons.Filled.Star else Icons.Filled.StarBorder, stringResource(R.string.favorites), tint = if (r.favorite) Color(0xFFFFB300) else MaterialTheme.colorScheme.outline)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more)) }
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
                FlowRow {
                    FilterChip(false, { act.setLang("iw") }, label = { Text("עברית") }, leadingIcon = { Icon(Icons.Filled.Language, null) })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(false, { act.setLang("en") }, label = { Text("English") }, leadingIcon = { Icon(Icons.Filled.Language, null) })
                }
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.app_theme), fontWeight = FontWeight.SemiBold)
                FlowRow {
                    listOf("SYSTEM" to R.string.theme_system, "LIGHT" to R.string.theme_light, "DARK" to R.string.theme_dark).forEach { (k, l) ->
                        FilterChip(theme == k, { theme = k; Prefs.appTheme = k; com.rimon.pdf.ui.applyNightMode() }, label = { Text(stringResource(l)) })
                        Spacer(Modifier.width(6.dp))
                    }
                }
                Spacer(Modifier.height(10.dp))
                var appLock by remember { mutableStateOf(Prefs.appLock) }
                SwitchRow(stringResource(R.string.app_lock), appLock) { on ->
                    if (on && !Lock.available(act)) act.toast(R.string.lock_unavailable)
                    else { appLock = on; Prefs.appLock = on; if (on) Lock.unlocked = true; act.updateSecure() }
                }
                var profile by remember { mutableStateOf(false) }
                OutlinedButton(onClick = { profile = true }) { Icon(Icons.Filled.Badge, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.my_details)) }
                if (profile) ProfileDialog { profile = false }
                Spacer(Modifier.height(10.dp))
                GeminiCard()
                Spacer(Modifier.height(10.dp))
                ScanSettings(act)
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = { Prefs.clearRecents(); act.recents = Prefs.recents() }) {
                    Icon(Icons.Filled.DeleteSweep, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.clear_recents))
                }
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.maintenance), fontWeight = FontWeight.SemiBold)
                var pwFor by remember { mutableStateOf(0) }       // 1 = backup, 2 = restore
                OutlinedButton(onClick = { pwFor = 1 }) { Icon(Icons.Filled.Backup, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.backup_make)) }
                OutlinedButton(onClick = { pwFor = 2 }) { Icon(Icons.Filled.Restore, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.backup_restore)) }
                if (pwFor != 0) BackupPasswordDialog(pwFor == 1, { pwFor = 0 }) { pw -> val m = pwFor; pwFor = 0; close(); if (m == 1) act.backup(pw) else act.restoreBackup(pw) }
                val wm = android.appwidget.AppWidgetManager.getInstance(act)
                if (wm.isRequestPinAppWidgetSupported) OutlinedButton(onClick = { close(); wm.requestPinAppWidget(android.content.ComponentName(act, RimonWidget::class.java), null, null) }) {
                    Icon(Icons.Filled.Widgets, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.widget_add))
                }
                OutlinedButton(onClick = { act.shareCrash() }) { Icon(Icons.Filled.BugReport, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.crash_share)) }
                OutlinedButton(onClick = { close(); act.checkUpdate() }) { Icon(Icons.Filled.SystemUpdate, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.update_check)) }
                var autoUp by remember { mutableStateOf(Prefs.autoUpdateCheck) }
                SwitchRow(stringResource(R.string.update_auto), autoUp) { autoUp = it; Prefs.autoUpdateCheck = it }
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.about), fontWeight = FontWeight.SemiBold)
                Text("RimonPDF v$version", fontSize = 13.sp)
                Text(stringResource(R.string.about_body), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.ok)) } }
    )
}


/** Card at the top of the home screen: one action, and a way to dismiss it. */
@Composable
fun NoticeCard(icon: ImageVector, title: String, text: String, enabled: Boolean = true, onClose: () -> Unit, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) { Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp); Text(text, fontSize = 12.sp) }
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
        }
    }
}

@Composable
private fun BackupPasswordDialog(create: Boolean, close: () -> Unit, go: (String) -> Unit) {
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    val hide = androidx.compose.ui.text.input.PasswordVisualTransformation()
    val kb = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(if (create) R.string.backup_make else R.string.backup_restore)) },
        text = {
            Column {
                Text(stringResource(if (create) R.string.backup_body else R.string.backup_restore_body), fontSize = 13.sp)
                OutlinedTextField(a, { a = it }, singleLine = true, label = { Text(stringResource(R.string.password)) }, visualTransformation = hide, keyboardOptions = kb)
                if (create) OutlinedTextField(b, { b = it }, singleLine = true, label = { Text(stringResource(R.string.confirm_password)) }, visualTransformation = hide, keyboardOptions = kb, isError = b.isNotEmpty() && a != b)
            }
        },
        confirmButton = { Button(enabled = if (create) a.length >= 6 && a == b else a.isNotEmpty(), onClick = { go(a) }) { Text(stringResource(R.string.next)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
fun LockedScreen(onUnlock: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFFE2435A), Color(0xFF7A0F22)))), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Filled.Fingerprint, null, tint = Color.White, modifier = Modifier.size(88.dp))
            Spacer(Modifier.height(16.dp))
            Text("RimonPDF", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(24.dp))
            Button(onClick = onUnlock, colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Rimon)) {
                Text(stringResource(R.string.unlock_title))
            }
        }
    }
}

@Composable
fun LibrarySearchDialog(act: MainActivity, close: () -> Unit) {
    var q by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<MainActivity.LibHit>?>(null) }
    var running by remember { mutableStateOf(false) }
    val co = rememberCoroutineScope()
    EdgeDialog(onDismiss = close, centered = false) { pad ->
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(pad).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = close) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
                    Text(stringResource(R.string.library_search), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedTextField(q, { q = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.search_hint)) },
                    shape = RoundedCornerShape(28.dp),
                    trailingIcon = {
                        IconButton(enabled = q.isNotBlank() && !running, onClick = {
                            running = true; hits = null
                            co.launch { hits = act.librarySearch(q); running = false }
                        }) { Icon(Icons.Filled.Search, stringResource(R.string.search)) }
                    })
                Text(stringResource(R.string.library_search_body), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
                val pr = act.progress
                if (running) LinearProgressIndicator(progress = { if (pr != null && pr.second > 0) pr.first.toFloat() / pr.second else 0f }, modifier = Modifier.fillMaxWidth())
                val hl = hits
                if (hl != null) {
                    Text(stringResource(R.string.lib_results, hl.size, hl.map { it.uri }.distinct().size), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    LazyColumn {
                        items(hl) { h ->
                            ListItem(
                                headlineContent = { Text(h.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { Text("…" + h.snippet + "…", maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 12.sp) },
                                trailingContent = { Text(stringResource(R.string.page_n, h.page + 1), fontSize = 12.sp) },
                                leadingContent = { Icon(Icons.Filled.PictureAsPdf, null, tint = MaterialTheme.colorScheme.primary) },
                                modifier = Modifier.clickable { act.openHit(h, q.trim()) }
                            )
                        }
                    }
                }
            }
        }
    }
}
