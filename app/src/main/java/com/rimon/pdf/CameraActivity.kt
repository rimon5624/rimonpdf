package com.rimon.pdf

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.rimon.pdf.pdf.ScanMath
import com.rimon.pdf.ui.RimonTheme
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Opens the app's own camera; the result is the list of full-resolution pictures. */
class CameraScan : ActivityResultContract<Int, List<Uri>>() {
    override fun createIntent(context: Context, input: Int) = Intent(context, CameraActivity::class.java).putExtra("max", input)
    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> =
        if (resultCode != Activity.RESULT_OK) emptyList() else intent?.getStringArrayListExtra("files")?.map { Uri.fromFile(File(it)) } ?: emptyList()
}

/**
 * Document camera: highest resolution the phone gives to apps, live document outline, and automatic capture when the
 * page is held still. Cropping and straightening happen later, in the edit screen, on the full picture.
 */
class CameraActivity : AppCompatActivity() {
    private val files = mutableStateListOf<String>()
    private var quad by mutableStateOf<FloatArray?>(null)
    private var steady by mutableFloatStateOf(0f)
    private var saving by mutableStateOf(false)
    private var torch by mutableStateOf(false)
    private var hasTorch by mutableStateOf(false)
    private var auto by mutableStateOf(Prefs.autoCapture)
    private var allowed by mutableStateOf(false)
    private var denied by mutableStateOf(false)
    private var resolution by mutableStateOf<Size?>(null)
    private var failed by mutableStateOf(false)
    private var camera: Camera? = null
    private var capture: ImageCapture? = null
    private val worker = Executors.newSingleThreadExecutor()
    private var maxPages = 0
    private lateinit var tilt: OrientationEventListener

    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> allowed = ok; denied = !ok }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        maxPages = intent.getIntExtra("max", 0)
        savedInstanceState?.getStringArrayList("files")?.filter { File(it).exists() }?.let { files.addAll(it) }
        allowed = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (!allowed && savedInstanceState == null) ask.launch(Manifest.permission.CAMERA)
        tilt = object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o == ORIENTATION_UNKNOWN) return
                capture?.targetRotation = when (o) { in 60..120 -> Surface.ROTATION_270; in 150..210 -> Surface.ROTATION_180; in 240..300 -> Surface.ROTATION_90; else -> Surface.ROTATION_0 }
            }
        }
        setContent { RimonTheme { Screen() } }
    }

    override fun onStart() { super.onStart(); if (tilt.canDetectOrientation()) tilt.enable() }
    override fun onStop() { super.onStop(); tilt.disable() }
    override fun onResume() { super.onResume(); if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) { allowed = true; denied = false } }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putStringArrayList("files", ArrayList(files)) }
    override fun onDestroy() { super.onDestroy(); worker.shutdown() }

    private fun done() {
        setResult(Activity.RESULT_OK, Intent().putStringArrayListExtra("files", ArrayList(files)))
        finish()
    }

    private fun bind(view: PreviewView) {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            try {
                val p = f.get()
                fun sel(st: ResolutionStrategy, high: Boolean) = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).setResolutionStrategy(st)
                    .apply { if (high) setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE) }.build()
                val preview = Preview.Builder().setResolutionSelector(sel(ResolutionStrategy(Size(1440, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER), false)).build()
                    .also { it.surfaceProvider = view.surfaceProvider }
                val cap = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setJpegQuality(97)
                    .setResolutionSelector(sel(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY, true)).build()
                val an = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setResolutionSelector(sel(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER), false)).build()
                    .also { it.setAnalyzer(worker, ::analyze) }
                p.unbindAll()
                camera = p.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, cap, an)
                capture = cap
                hasTorch = camera?.cameraInfo?.hasFlashUnit() == true
                resolution = cap.resolutionInfo?.resolution
            } catch (e: Exception) { e.printStackTrace(); failed = true }
        }, ContextCompat.getMainExecutor(this))
    }

    // ---------------- live outline ----------------
    private var last: FloatArray? = null
    private var still = 0
    private var shotAt: FloatArray? = null        // position of the page that was already taken

    private fun analyze(img: ImageProxy) {
        val q = try {
            val pl = img.planes[0]; val buf = pl.buffer; val rs = pl.rowStride; val ps = pl.pixelStride
            val rot = img.imageInfo.rotationDegrees
            val step = max(1, max(img.width, img.height) / 220)
            val w0 = img.width / step; val h0 = img.height / step
            val turned = rot == 90 || rot == 270
            val w = if (turned) h0 else w0; val h = if (turned) w0 else h0
            val g = ByteArray(w * h)
            for (y in 0 until h0) for (x in 0 until w0) {
                val v = buf.get(y * step * rs + x * step * ps)
                val i = when (rot) { 90 -> x * w + (w - 1 - y); 180 -> (h - 1 - y) * w + (w - 1 - x); 270 -> (h - 1 - x) * w + y; else -> y * w + x }
                g[i] = v
            }
            ScanMath.detectQuad(g, w, h)
        } catch (e: Exception) { null } finally { img.close() }
        val p = last; last = q
        val moved = if (q == null || p == null) 1f else (0..7).maxOf { abs(q[it] - p[it]) }
        still = if (moved < 0.015f) still + 1 else 0
        val same = shotAt?.let { s -> q != null && (0..7).maxOf { abs(q[it] - s[it]) } < 0.08f } ?: false
        if (!same && (q == null || moved >= 0.015f)) { if (q == null) shotAt = null }
        val ready = q != null && !same
        runOnUiThread {
            quad = q
            steady = if (ready && auto) min(1f, still / 14f) else 0f
            if (ready && auto && still >= 14 && !saving) { still = 0; shotAt = q; take() }
        }
    }

    private fun take() {
        val c = capture ?: return
        if (saving) return
        if (maxPages > 0 && files.size >= maxPages) { done(); return }
        saving = true
        shotAt = last
        val f = File(cacheDir, "camscan/img_${System.currentTimeMillis()}.jpg").apply { parentFile?.mkdirs() }
        c.takePicture(ImageCapture.OutputFileOptions.Builder(f).build(), ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(r: ImageCapture.OutputFileResults) { saving = false; files.add(f.path); if (maxPages > 0 && files.size >= maxPages) done() }
            override fun onError(e: ImageCaptureException) { saving = false; f.delete(); Toast.makeText(this@CameraActivity, R.string.camera_failed, Toast.LENGTH_SHORT).show() }
        })
    }

    @Composable
    private fun Screen() {
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { finish() }) { Icon(Icons.Filled.Close, stringResource(R.string.cancel), tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.camera_title), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    resolution?.let { Text(stringResource(R.string.camera_res, min(it.width, it.height), max(it.width, it.height), it.width.toLong() * it.height / 1_000_000), color = Color(0xFFCCCCCC), fontSize = 11.sp) }
                }
                if (hasTorch) IconButton(onClick = { torch = !torch; camera?.cameraControl?.enableTorch(torch) }) {
                    Icon(if (torch) Icons.Filled.FlashOn else Icons.Filled.FlashOff, stringResource(R.string.camera_torch), tint = Color.White)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (!allowed || failed) Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                    Text(stringResource(if (failed) R.string.camera_failed else R.string.camera_permission), color = Color.White, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    if (denied) Button(onClick = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }) { Text(stringResource(R.string.camera_open_settings)) }
                } else Box(Modifier.aspectRatio(3f / 4f)) {
                    AndroidView(factory = { c -> PreviewView(c).apply { scaleType = PreviewView.ScaleType.FIT_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE; bind(this) } }, modifier = Modifier.fillMaxSize())
                    val q = quad
                    // picture coordinates: never mirrored, also in a right-to-left interface
                    if (q != null) Canvas(Modifier.fillMaxSize()) {
                        val pts = (0..3).map { Offset(q[it * 2] * size.width, q[it * 2 + 1] * size.height) }
                        val path = Path().apply { moveTo(pts[0].x, pts[0].y); for (k in 1..3) lineTo(pts[k].x, pts[k].y); close() }
                        val col = if (steady > 0.99f) Color(0xFF43A047) else Color(0xFFE2435A)
                        drawPath(path, col.copy(alpha = 0.15f + 0.2f * steady)); drawPath(path, col, style = Stroke(3.dp.toPx()))
                    }
                    if (auto) Text(stringResource(if (q == null) R.string.camera_find else R.string.camera_hold), color = Color.White, fontSize = 13.sp,
                        modifier = Modifier.align(Alignment.TopCenter).padding(10.dp).background(Color(0x99000000), CircleShape).padding(horizontal = 14.dp, vertical = 6.dp))
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    FilterChip(auto, { auto = !auto; Prefs.autoCapture = auto }, label = { Text(stringResource(R.string.camera_auto)) },
                        colors = FilterChipDefaults.filterChipColors(labelColor = Color.White))
                }
                val label = stringResource(R.string.camera_shoot)
                Box(Modifier.size(76.dp).clip(CircleShape).border(4.dp, Color.White, CircleShape).padding(8.dp).clip(CircleShape)
                    .background(if (saving) Color.Gray else Color.White).semantics { contentDescription = label }
                    .clickable(enabled = allowed && !saving && !failed, role = Role.Button) { take() }, contentAlignment = Alignment.Center) {
                    if (saving) CircularProgressIndicator(Modifier.size(28.dp), color = Color.White)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    if (files.isNotEmpty()) Button(onClick = { done() }, enabled = !saving) { Text(stringResource(R.string.camera_done, files.size)) }
                }
            }
        }
    }
}
