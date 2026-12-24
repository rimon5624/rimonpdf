package com.rimon.pdf

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class Update(val version: String, val url: String, val size: Long, val notes: String)

/** New versions from the public GitHub releases of the app. No account and no token. */
object Updater {
    private const val LATEST = "https://api.github.com/repos/rimon5624/rimonpdf/releases/latest"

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
        val c = open(LATEST).apply { setRequestProperty("Accept", "application/vnd.github+json") }
        if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
        val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        Prefs.lastUpdateCheck = System.currentTimeMillis()
        val v = Regex("v(\\d+(?:\\.\\d+)*)").find(o.getString("tag_name"))?.groupValues?.get(1) ?: return null
        if (!newer(v, current(ctx))) return null
        val a = o.getJSONArray("assets")
        val apk = (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.getString("name").endsWith(".apk") } ?: return null
        val url = apk.getString("browser_download_url")
        if (!url.startsWith("https://github.com/rimon5624/rimonpdf/")) return null
        return Update(v, url, apk.optLong("size"), o.optString("body"))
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
