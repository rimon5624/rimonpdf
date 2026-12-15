package com.rimon.pdf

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

    fun authenticate(act: FragmentActivity, title: String, onResult: (Boolean) -> Unit) {
        if (!available(act)) { onResult(true); return }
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
 * Dialog that covers exactly the whole screen, edge to edge, so that system-bar / keyboard insets are
 * measured against the real screen and applied ONCE:
 *  - full screen ([centered] = false): the caller pads its own content with WindowInsets.safeDrawing.
 *  - centered: this wrapper keeps the card inside the safe area; tapping outside dismisses.
 */
@androidx.compose.runtime.Composable
fun EdgeDialog(onDismiss: () -> Unit, centered: Boolean, content: @androidx.compose.runtime.Composable (androidx.compose.foundation.layout.PaddingValues) -> Unit) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val view = androidx.compose.ui.platform.LocalView.current
        val dark = com.rimon.pdf.ui.isAppDark()
        val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        androidx.compose.runtime.SideEffect {
            window?.let { w ->
                w.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, false)
                w.statusBarColor = android.graphics.Color.TRANSPARENT
                w.navigationBarColor = android.graphics.Color.TRANSPARENT
                if (android.os.Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
                androidx.core.view.WindowCompat.getInsetsController(w, view).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
        }
        // Safe-area padding, counted once: the larger of the dialog's own insets and the activity's
        // (some devices report zero insets to dialog windows).
        val density = androidx.compose.ui.platform.LocalDensity.current
        val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
        val sd = WindowInsets.safeDrawing
        val act = androidx.compose.ui.platform.LocalContext.current.let { c ->
            var x = c; while (x is android.content.ContextWrapper && x !is android.app.Activity) x = x.baseContext; x as? android.app.Activity
        }
        val ai = act?.window?.decorView?.let { androidx.core.view.ViewCompat.getRootWindowInsets(it) }
            ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
        val pad = with(density) {
            androidx.compose.foundation.layout.PaddingValues(
                start = maxOf(sd.getLeft(this, dir), if (dir == androidx.compose.ui.unit.LayoutDirection.Ltr) ai?.left ?: 0 else ai?.right ?: 0).toDp(),
                top = maxOf(sd.getTop(this), ai?.top ?: 0).toDp(),
                end = maxOf(sd.getRight(this, dir), if (dir == androidx.compose.ui.unit.LayoutDirection.Ltr) ai?.right ?: 0 else ai?.left ?: 0).toDp(),
                bottom = maxOf(sd.getBottom(this), ai?.bottom ?: 0).toDp()
            )
        }
        if (!centered) content(pad)
        else {
            val noRipple = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            androidx.compose.foundation.layout.Box(
                androidx.compose.ui.Modifier.fillMaxSize()
                    .clickable(interactionSource = noRipple, indication = null, onClick = onDismiss)
                    .padding(pad)
                    .padding(vertical = 8.dp),
                contentAlignment = androidx.compose.ui.Alignment.Center
            ) {
                // swallow taps on the card itself so they don't dismiss
                androidx.compose.foundation.layout.Box(
                    androidx.compose.ui.Modifier.clickable(interactionSource = noRipple, indication = null, onClick = {})
                ) { content(pad) }
            }
        }
    }
}
