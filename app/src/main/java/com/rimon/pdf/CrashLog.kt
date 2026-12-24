package com.rimon.pdf

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Crash reports kept only on this phone, until the user chooses to share them. */
object CrashLog {
    private const val KEEP = 10
    private fun dir(ctx: Context) = File(ctx.noBackupFilesDir, "crash").apply { mkdirs() }

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { File(dir(app), "crash_${System.currentTimeMillis()}.txt").writeText(header(app) + "Thread: ${t.name}\n\n" + e.stackTraceToString().take(60_000)) } catch (_: Throwable) { }
            prev?.uncaughtException(t, e)
        }
    }

    private fun header(ctx: Context): String {
        val v = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (e: Exception) { "?" }
        return "RimonPDF $v\nAndroid ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n" +
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + "\n"
    }

    /** Freezes, native crashes and "out of memory" are not exceptions: Android itself remembers them. */
    fun collect(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 30) try {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val seen = Prefs.lastExitSeen
            val list = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 10)
            list.filter { it.timestamp > seen }.forEach { x ->
                val why = when (x.reason) {
                    ApplicationExitInfo.REASON_ANR -> "ANR (app not responding)"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native crash"
                    else -> return@forEach
                }
                val trace = try { x.traceInputStream?.bufferedReader()?.use { r -> r.readText().take(40_000) } } catch (e: Exception) { null }
                File(dir(ctx), "crash_${x.timestamp}.txt").writeText(header(ctx) + "$why\n${x.description ?: ""}\n\n" + (trace?.takeIf { x.reason == ApplicationExitInfo.REASON_ANR } ?: ""))
            }
            list.maxOfOrNull { it.timestamp }?.let { if (it > seen) Prefs.lastExitSeen = it }
        } catch (e: Exception) { }
        dir(ctx).listFiles()?.sortedByDescending { it.name }?.drop(KEEP)?.forEach { it.delete() }
    }

    fun files(ctx: Context): List<File> = dir(ctx).listFiles()?.sortedByDescending { it.name } ?: emptyList()
    fun hasNew(ctx: Context) = (files(ctx).firstOrNull()?.name ?: "") > Prefs.lastCrashShown
    fun markShown(ctx: Context) { files(ctx).firstOrNull()?.let { Prefs.lastCrashShown = it.name } }

    /** One text file with all reports, ready to share. */
    fun export(ctx: Context): File? {
        val all = files(ctx); if (all.isEmpty()) return null
        return File(ctx.cacheDir, "share/RimonPDF_crash_report.txt").apply { parentFile?.mkdirs(); writeText(all.joinToString("\n\n========================\n\n") { it.readText() }) }
    }
}
