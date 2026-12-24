package com.rimon.pdf

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.rimon.pdf.pdf.PdfOps

class RimonApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Prefs.init(this)
        com.rimon.pdf.ui.applyNightMode()
        PdfOps.init(this)
        com.rimon.pdf.pdf.DigitalSign.dir = java.io.File(filesDir, "certs")
        com.rimon.pdf.pdf.Gemini.onModelReplaced = { Prefs.geminiModel = it }
        Thread { try { Drafts.cleanup(this); CrashLog.collect(this) } catch (e: Exception) { e.printStackTrace() } }.start()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var visible = 0
            override fun onActivityStarted(a: Activity) { if (visible++ == 0) Lock.appBack() }
            override fun onActivityStopped(a: Activity) { if (--visible == 0 && !a.isChangingConfigurations) { Lock.appLeft(); RimonWidget.refresh(this@RimonApp) } }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }
}
