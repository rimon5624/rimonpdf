package com.rimon.pdf

import android.app.Application
import com.rimon.pdf.pdf.PdfOps

class RimonApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        com.rimon.pdf.ui.applyNightMode()
        PdfOps.init(this)
        com.rimon.pdf.pdf.DigitalSign.dir = java.io.File(filesDir, "certs")
    }
}
