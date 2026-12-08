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
