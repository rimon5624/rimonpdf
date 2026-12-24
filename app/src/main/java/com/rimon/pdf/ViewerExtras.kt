package com.rimon.pdf

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import android.app.ActivityManager
import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.mutableStateListOf
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.lang.ref.WeakReference
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.unit.dp

/** Fingerprint / face / device PIN lock. */
object Lock {
    /** App-lock passed once in this process. */
    var unlocked = false

    fun available(ctx: Context) =
        BiometricManager.from(ctx).canAuthenticate(BIOMETRIC_WEAK or DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS

    /** The app was in the background longer than this → ask again. Long enough for file pickers and the system lock screen. */
    private const val GRACE_MS = 60_000L
    private var leftAt = 0L
    fun appLeft() { leftAt = android.os.SystemClock.elapsedRealtime() }
    fun appBack() { if (leftAt != 0L && android.os.SystemClock.elapsedRealtime() - leftAt > GRACE_MS) unlocked = false; leftAt = 0L }

    /** Without a screen lock on the phone nothing can be verified, so the content stays closed. */
    fun authenticate(act: FragmentActivity, title: String, onResult: (Boolean) -> Unit) {
        if (!available(act)) {
            android.widget.Toast.makeText(act, R.string.lock_missing, android.widget.Toast.LENGTH_LONG).show()
            onResult(false); return
        }
        val prompt = BiometricPrompt(act, ContextCompat.getMainExecutor(act), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { unlocked = true; onResult(true) }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { onResult(false) }
        })
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
                .build()
        )
    }
}

/** Registry of open documents (each one runs in its own task) — powers the tab strip. */
data class OpenDoc(val taskId: Int, val uri: String, val title: String, val ref: WeakReference<ViewerActivity>)

object OpenDocs {
    val list = mutableStateListOf<OpenDoc>()

    fun register(a: ViewerActivity, uri: String, title: String) {
        list.removeAll { it.taskId == a.taskId }
        list.add(OpenDoc(a.taskId, uri, title, WeakReference(a)))
    }

    fun rename(taskId: Int, title: String) {
        val i = list.indexOfFirst { it.taskId == taskId }
        if (i >= 0 && list[i].title != title) list[i] = list[i].copy(title = title)
    }

    fun unregister(taskId: Int) { list.removeAll { it.taskId == taskId } }

    fun switchTo(ctx: Context, taskId: Int) {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        try { am.moveTaskToFront(taskId, 0) } catch (e: Exception) { }
    }
}


/** Which URI permissions we really hold — never pass on a grant we don't own (that throws SecurityException). */
object UriAccess {
    /** Grant flags to forward with an intent, or null when the file can no longer be read. */
    fun flags(ctx: Context, uri: android.net.Uri): Int? {
        if (uri.scheme == "file") return 0
        if (uri.authority == "${ctx.packageName}.files") return android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val pid = android.os.Process.myPid(); val uid = android.os.Process.myUid()
        val granted = android.content.pm.PackageManager.PERMISSION_GRANTED
        val read = ctx.checkUriPermission(uri, pid, uid, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) == granted
        if (!read) {
            // some providers allow access without an explicit grant — probe it
            val ok = try { ctx.contentResolver.openFileDescriptor(uri, "r")?.close(); true } catch (e: Exception) { false }
            return if (ok) 0 else null
        }
        val write = ctx.checkUriPermission(uri, pid, uid, android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == granted
        return android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or (if (write) android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
    }
}

/**
 * Full-screen or centered "dialog".
 *  - full screen ([centered] = false): NOT a separate window. Drawn as an overlay inside the activity, so
 *    the system-bar insets are the activity's own (verified on the emulator: dialog windows are clamped
 *    between the bars by the system, which double-counted the top and hid the bottom). Insets are applied
 *    once, relative to where the overlay actually sits (same method as the viewer's own bars); the keyboard
 *    is respected too. Back closes it.
 *  - centered: a plain platform dialog; the system keeps it inside the safe area. Padding passed = 0.
 */
@androidx.compose.runtime.Composable
fun EdgeDialog(onDismiss: () -> Unit, centered: Boolean, content: @androidx.compose.runtime.Composable (androidx.compose.foundation.layout.PaddingValues) -> Unit) {
    if (centered) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = onDismiss,
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) { content(androidx.compose.foundation.layout.PaddingValues(0.dp)) }
        return
    }
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    val density = androidx.compose.ui.platform.LocalDensity.current
    val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
    val rootView = androidx.compose.ui.platform.LocalView.current
    var topPx by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var gapPx by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val sys = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val ime = WindowInsets.ime.getBottom(density)
    val pad = with(density) {
        androidx.compose.foundation.layout.PaddingValues.Absolute(      // real left/right: 'start' is the right side in Hebrew
            left = sys.getLeft(this, dir).toDp(),
            right = sys.getRight(this, dir).toDp(),
            top = (sys.getTop(this) - topPx).coerceAtLeast(0).toDp(),
            bottom = (maxOf(sys.getBottom(this), ime) - gapPx).coerceAtLeast(0).toDp()
        )
    }
    androidx.compose.foundation.layout.Box(
        androidx.compose.ui.Modifier.fillMaxSize()
            .onGloballyPositioned { c ->
                val y = c.positionInWindow().y.toInt()
                topPx = y.coerceAtLeast(0)
                gapPx = (rootView.rootView.height - (y + c.size.height)).coerceAtLeast(0)
            }
            // take every touch so nothing reaches the screen underneath
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
    ) { content(pad) }
}
