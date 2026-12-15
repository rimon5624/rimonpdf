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
