package com.rimon.pdf

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class RecentFile(
    val uri: String, val name: String, val time: Long, val page: Int,
    val pages: Int, val thumb: String?, val favorite: Boolean, val size: Long
)

object Prefs {
    private lateinit var sp: SharedPreferences
    lateinit var filesDir: File

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("rimonpdf", Context.MODE_PRIVATE)
        filesDir = ctx.filesDir
    }

    var languageChosen: Boolean
        get() = sp.getBoolean("lang_chosen", false)
        set(v) = sp.edit().putBoolean("lang_chosen", v).apply()

    var viewMode: String
        get() = sp.getString("view_mode", "VERTICAL")!!
        set(v) = sp.edit().putString("view_mode", v).apply()

    var colorMode: String
        get() = sp.getString("color_mode", "NORMAL")!!
        set(v) = sp.edit().putString("color_mode", v).apply()

    var keepScreenOn: Boolean
        get() = sp.getBoolean("keep_on", true)
        set(v) = sp.edit().putBoolean("keep_on", v).apply()

    var authorName: String
        get() = sp.getString("author", "")!!
        set(v) = sp.edit().putString("author", v).apply()

    var appTheme: String // SYSTEM / LIGHT / DARK
        get() = sp.getString("app_theme", "SYSTEM")!!
        set(v) = sp.edit().putString("app_theme", v).apply()

    fun toolColor(tool: String, def: Int): Int = sp.getInt("tc_$tool", def)
    fun setToolColor(tool: String, c: Int) = sp.edit().putInt("tc_$tool", c).apply()
    fun toolWidth(tool: String, def: Float): Float = sp.getFloat("tw_$tool", def)
    fun setToolWidth(tool: String, w: Float) = sp.edit().putFloat("tw_$tool", w).apply()

    // ---------------- recents ----------------
    fun recents(): List<RecentFile> {
        val arr = try { JSONArray(sp.getString("recents", "[]")) } catch (e: Exception) { JSONArray() }
        val out = ArrayList<RecentFile>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(RecentFile(o.getString("uri"), o.optString("name"), o.optLong("time"), o.optInt("page"),
                o.optInt("pages"), o.optString("thumb").ifEmpty { null }, o.optBoolean("fav"), o.optLong("size")))
        }
        return out.sortedByDescending { it.time }
    }

    private fun saveRecents(list: List<RecentFile>) {
        val arr = JSONArray()
        list.sortedByDescending { it.time }.take(60).forEach { r ->
            arr.put(JSONObject().apply {
                put("uri", r.uri); put("name", r.name); put("time", r.time); put("page", r.page)
                put("pages", r.pages); put("thumb", r.thumb ?: ""); put("fav", r.favorite); put("size", r.size)
            })
        }
        sp.edit().putString("recents", arr.toString()).apply()
    }

    fun upsertRecent(r: RecentFile) {
        val list = recents().filter { it.uri != r.uri }.toMutableList()
        val old = recents().firstOrNull { it.uri == r.uri }
        list.add(r.copy(favorite = old?.favorite ?: r.favorite))
        saveRecents(list)
    }

    fun recent(uri: String) = recents().firstOrNull { it.uri == uri }

    fun updateRecentPage(uri: String, page: Int) {
        val list = recents().map { if (it.uri == uri) it.copy(page = page, time = System.currentTimeMillis()) else it }
        saveRecents(list)
    }

    fun toggleFavorite(uri: String) = saveRecents(recents().map { if (it.uri == uri) it.copy(favorite = !it.favorite) else it })
    fun removeRecent(uri: String) = saveRecents(recents().filter { it.uri != uri })
    fun clearRecents() = saveRecents(recents().filter { it.favorite })

    // ---------------- bookmarks ----------------
    fun bookmarks(key: String): Set<Int> =
        sp.getString("bm_${key.hashCode()}", "")!!.split(',').mapNotNull { it.toIntOrNull() }.toSet()

    fun setBookmarks(key: String, s: Set<Int>) =
        sp.edit().putString("bm_${key.hashCode()}", s.sorted().joinToString(",")).apply()

    // ---------------- signatures ----------------
    val signatureDir: File get() = File(filesDir, "signatures").apply { mkdirs() }
    fun signatures(): List<File> = signatureDir.listFiles()?.filter { it.extension == "png" }?.sortedByDescending { it.lastModified() } ?: emptyList()
}
