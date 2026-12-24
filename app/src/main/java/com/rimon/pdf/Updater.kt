package com.rimon.pdf

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class Update(val version: String, val url: String, val size: Long)

/** New versions from the public GitHub releases of the app. No account and no token. */
object Updater {
    private const val BASE = "https://github.com/rimon5624/rimonpdf/releases"

    fun current(ctx: Context): String = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0"

    fun newer(a: String, b: String): Boolean {
        fun p(s: String) = s.split('.').map { x -> x.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val x = p(a); val y = p(b)
        for (i in 0 until maxOf(x.size, y.size)) { val d = (x.getOrElse(i) { 0 }) - (y.getOrElse(i) { 0 }); if (d != 0) return d > 0 }
        return false
    }

    private fun open(u: String) = (URL(u).openConnection() as HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 30_000; setRequestProperty("User-Agent", "RimonPDF") }

    /** null = this is the newest version. */
    fun check(ctx: Context): Update? {
        // the "latest" page redirects to the newest tag (no account, and no hourly limit as in the API)
        val c = open("$BASE/latest").apply { instanceFollowRedirects = false }
        val to = c.getHeaderField("Location") ?: throw IOException("HTTP ${c.responseCode}")
        c.disconnect()
        val tag = to.substringAfterLast("/tag/", "")
        val v = Regex("v(\\d+(?:\\.\\d+)*)").find(tag)?.groupValues?.get(1) ?: throw IOException("no release")
        Prefs.lastUpdateCheck = System.currentTimeMillis()
        if (!newer(v, current(ctx))) return null
        val url = "$BASE/download/$tag/RimonPDF-v$v.apk"
        val h = open(url).apply { requestMethod = "HEAD" }
        if (h.responseCode != 200) throw IOException("HTTP ${h.responseCode}")
        return Update(v, url, h.contentLengthLong.coerceAtLeast(0))
    }

    fun download(ctx: Context, u: Update, progress: (Int) -> Unit): File {
        val dir = File(ctx.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val f = File(dir, "RimonPDF-v${u.version}.apk")
        val c = open(u.url)
        if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
        val total = c.contentLengthLong.takeIf { it > 0 } ?: u.size
        c.inputStream.use { i -> f.outputStream().use { o ->
            val b = ByteArray(64 * 1024); var n = 0L; var last = -1
            while (true) { val k = i.read(b); if (k < 0) break; o.write(b, 0, k); n += k; val p = if (total > 0) (n * 100 / total).toInt() else 0; if (p != last) { last = p; progress(p) } }
        } }
        if (u.size > 0 && f.length() != u.size) { f.delete(); throw IOException("incomplete download") }
        // Android itself refuses an update that is not signed with the same key; this only gives a clearer message early
        val pkg = ctx.packageManager.getPackageArchiveInfo(f.path, 0)?.packageName
        if (pkg != ctx.packageName) { f.delete(); throw IOException("wrong package") }
        return f
    }

    /** false = the user must first allow installing from this app; the settings screen was opened. */
    fun install(ctx: Context, f: File): Boolean {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)))
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }
}
