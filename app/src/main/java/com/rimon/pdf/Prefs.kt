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

    // ---------------- S Pen ----------------
    var penOnly: Boolean
        get() = sp.getBoolean("pen_only", true)
        set(v) = sp.edit().putBoolean("pen_only", v).apply()
    var quickDraw: Boolean
        get() = sp.getBoolean("quick_draw", true)
        set(v) = sp.edit().putBoolean("quick_draw", v).apply()

    // ---------------- reading ----------------
    var rtlSpreads: Boolean
        get() = sp.getBoolean("rtl_spreads", true)
        set(v) = sp.edit().putBoolean("rtl_spreads", v).apply()
    var coverAlone: Boolean
        get() = sp.getBoolean("cover_alone", true)
        set(v) = sp.edit().putBoolean("cover_alone", v).apply()
    var autoScrollSpeed: Float
        get() = sp.getFloat("as_speed", 40f)
        set(v) = sp.edit().putFloat("as_speed", v).apply()
    var reflowSize: Float
        get() = sp.getFloat("reflow_size", 18f)
        set(v) = sp.edit().putFloat("reflow_size", v).apply()

    // ---------------- measurement scale (per document) ----------------
    fun measureScale(key: String): Pair<Float, String>? {
        val v = sp.getString("ms_${key.hashCode()}", null) ?: return null
        val parts = v.split('|'); return parts[0].toFloatOrNull()?.let { it to parts.getOrElse(1) { "cm" } }
    }
    fun setMeasureScale(key: String, unitsPerPt: Float, unit: String) =
        sp.edit().putString("ms_${key.hashCode()}", "$unitsPerPt|$unit").apply()

    // ---------------- app maintenance ----------------
    val raw: SharedPreferences get() = sp
    var lastExitSeen: Long
        get() = sp.getLong("last_exit", 0L)
        set(v) = sp.edit().putLong("last_exit", v).apply()
    var lastCrashShown: String
        get() = sp.getString("last_crash", "")!!
        set(v) = sp.edit().putString("last_crash", v).apply()
    /** Ask GitHub once a day whether there is a newer version. */
    var autoUpdateCheck: Boolean
        get() = sp.getBoolean("auto_update", true)
        set(v) = sp.edit().putBoolean("auto_update", v).apply()
    var lastUpdateCheck: Long
        get() = sp.getLong("last_update_check", 0L)
        set(v) = sp.edit().putLong("last_update_check", v).apply()
    /** Scan with the app's own full-resolution camera instead of Google's scanner. */
    var ownCamera: Boolean
        get() = sp.getBoolean("own_camera", false)
        set(v) = sp.edit().putBoolean("own_camera", v).apply()
    var autoCapture: Boolean
        get() = sp.getBoolean("auto_capture", true)
        set(v) = sp.edit().putBoolean("auto_capture", v).apply()

    // ---------------- security ----------------
    var appLock: Boolean
        get() = sp.getBoolean("app_lock", false)
        set(v) = sp.edit().putBoolean("app_lock", v).apply()
    fun lockedFiles(): Set<String> = sp.getStringSet("locked", emptySet())!!.toSet()
    fun isLocked(uri: String) = lockedFiles().contains(uri)
    fun setLocked(uri: String, locked: Boolean) {
        val s = lockedFiles().toMutableSet(); if (locked) s.add(uri) else s.remove(uri)
        sp.edit().putStringSet("locked", s).apply()
    }
    var certName: String
        get() = sp.getString("cert_name", "")!!
        set(v) = sp.edit().putString("cert_name", v).apply()

    // ---------------- AI ----------------
    /** Google Gemini API key (free tier; PAID beyond the free quota). Encrypted with the Android Keystore. */
    var geminiKey: String
        get() {
            val plain = sp.getString("gemini_key", "")!!
            if (plain.isNotEmpty()) { geminiKey = plain; sp.edit().remove("gemini_key").apply(); return plain } // migrate old plain value
            val enc = sp.getString("gemini_key_enc", "")!!
            return if (enc.isEmpty()) "" else SecureStore.decrypt(enc) ?: ""
        }
        set(v) {
            val t = v.trim()
            if (t.isEmpty()) sp.edit().remove("gemini_key_enc").apply()
            else SecureStore.encrypt(t)?.let { sp.edit().putString("gemini_key_enc", it).apply() }
        }
    var geminiModel: String
        get() = sp.getString("gemini_model", com.rimon.pdf.pdf.Gemini.DEFAULT_MODEL)!!
        set(v) = sp.edit().putString("gemini_model", v).apply()
    var aiApp: String  // "pkg/activity" or ""
        get() = sp.getString("ai_app", "")!!
        set(v) = sp.edit().putString("ai_app", v).apply()
    fun aiTemplates(): List<String> = try {
        val a = JSONArray(sp.getString("ai_templates", "[]")); (0 until a.length()).map { a.getString(it) }
    } catch (e: Exception) { emptyList() }
    fun setAiTemplates(list: List<String>) = sp.edit().putString("ai_templates", JSONArray(list).toString()).apply()

    // ---------------- personal details for autofill (stored on this device only) ----------------
    val profileKeys = listOf("first", "last", "id", "birth", "phone", "email", "street", "city", "zip", "company", "role")
    fun profile(k: String): String = sp.getString("pf_$k", "")!!
    fun setProfile(k: String, v: String) = sp.edit().putString("pf_$k", v.trim()).apply()

    // ---------------- scanning ----------------
    fun scanOptions(): com.rimon.pdf.pdf.ScanOptions {
        val o = try { JSONObject(sp.getString("scan_opts", "{}")) } catch (e: Exception) { JSONObject() }
        val d = com.rimon.pdf.pdf.ScanOptions()
        return d.copy(
            mode = runCatching { com.rimon.pdf.pdf.ScanMode.valueOf(o.optString("mode", d.mode.name)) }.getOrDefault(d.mode),
            color = runCatching { com.rimon.pdf.pdf.ScanColor.valueOf(o.optString("color", d.color.name)) }.getOrDefault(d.color),
            targetKb = o.optInt("kb", d.targetKb), ocr = o.optBoolean("ocr", d.ocr), autoRotate = o.optBoolean("rot", d.autoRotate),
            smartName = o.optBoolean("name", d.smartName), dateStamp = o.optBoolean("stamp", d.dateStamp),
            splitBlank = o.optBoolean("split", d.splitBlank), protectIds = o.optBoolean("protect", d.protectIds),
            idWatermark = o.optString("wm", d.idWatermark), rtlBook = o.optBoolean("rtl", d.rtlBook),
            quality = imageQuality,
            autoDeskew = o.optBoolean("deskew", d.autoDeskew), autoFlatten = o.optBoolean("flatten", d.autoFlatten),
            autoEnhance = o.optBoolean("enhance", d.autoEnhance), autoCrop = o.optBoolean("crop", d.autoCrop),
            review = o.optBoolean("review", d.review)
        )
    }
    fun setScanOptions(o: com.rimon.pdf.pdf.ScanOptions) = sp.edit().putString("scan_opts", JSONObject().apply {
        put("mode", o.mode.name); put("color", o.color.name); put("kb", o.targetKb); put("ocr", o.ocr); put("rot", o.autoRotate)
        put("name", o.smartName); put("stamp", o.dateStamp); put("split", o.splitBlank); put("protect", o.protectIds)
        put("wm", o.idWatermark); put("rtl", o.rtlBook)
        put("deskew", o.autoDeskew); put("flatten", o.autoFlatten); put("enhance", o.autoEnhance); put("crop", o.autoCrop); put("review", o.review)
    }.toString()).apply().also { imageQuality = o.quality }

    /** Open the edit screen before turning pictures into a PDF / placing a picture in a document. */
    var editImages: Boolean
        get() = sp.getBoolean("edit_images", true)
        set(v) = sp.edit().putBoolean("edit_images", v).apply()

    /** Quality for scans and imported pictures (one setting for the whole app). */
    var imageQuality: com.rimon.pdf.pdf.ImgQuality
        get() = runCatching { com.rimon.pdf.pdf.ImgQuality.valueOf(sp.getString("img_quality", "NORMAL")!!) }.getOrDefault(com.rimon.pdf.pdf.ImgQuality.NORMAL)
        set(v) = sp.edit().putString("img_quality", v.name).apply()

    /** Fixed scans folder (SAF tree URI) or "" = ask every time. */
    var scansFolder: String
        get() = sp.getString("scans_folder", "")!!
        set(v) = sp.edit().putString("scans_folder", v).apply()
    var scansByCategory: Boolean
        get() = sp.getBoolean("scans_bycat", true)
        set(v) = sp.edit().putBoolean("scans_bycat", v).apply()
    var driveBackup: Boolean
        get() = sp.getBoolean("drive_backup", false)
        set(v) = sp.edit().putBoolean("drive_backup", v).apply()
    /** e-mail-to-fax gateway domain of the user's (PAID) fax provider, e.g. "fax.provider.com". */
    var faxDomain: String
        get() = sp.getString("fax_domain", "")!!
        set(v) = sp.edit().putString("fax_domain", v.trim().removePrefix("@")).apply()
    /** Send receipts / bills to Gemini to read the details. Off until the user turns it on. */
    var aiReceipts: Boolean
        get() = sp.getBoolean("ai_receipts", false)
        set(v) = sp.edit().putBoolean("ai_receipts", v).apply()
    var aiClassify: Boolean
        get() = sp.getBoolean("ai_classify", false)
        set(v) = sp.edit().putBoolean("ai_classify", v).apply()

    data class ScanRecord(val uri: String, val name: String, val time: Long, val category: String, val pages: Int, val size: Long, val thumb: String?)

    fun scans(): List<ScanRecord> {
        val a = try { JSONArray(sp.getString("scans", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until a.length()).map { i -> val o = a.getJSONObject(i)
            ScanRecord(o.getString("uri"), o.optString("name"), o.optLong("time"), o.optString("cat", "Documents"), o.optInt("pages"), o.optLong("size"), o.optString("thumb").ifEmpty { null })
        }.sortedByDescending { it.time }
    }
    fun addScan(r: ScanRecord) {
        val list = scans().filter { it.uri != r.uri } + r
        val a = JSONArray()
        list.sortedByDescending { it.time }.take(500).forEach { x -> a.put(JSONObject().apply {
            put("uri", x.uri); put("name", x.name); put("time", x.time); put("cat", x.category); put("pages", x.pages); put("size", x.size); put("thumb", x.thumb ?: "")
        }) }
        sp.edit().putString("scans", a.toString()).apply()
    }
    fun removeScan(uri: String) {
        val a = JSONArray()
        scans().filter { it.uri != uri }.forEach { x -> a.put(JSONObject().apply {
            put("uri", x.uri); put("name", x.name); put("time", x.time); put("cat", x.category); put("pages", x.pages); put("size", x.size); put("thumb", x.thumb ?: "")
        }) }
        sp.edit().putString("scans", a.toString()).apply()
    }
    fun scanText(uri: String): String = File(filesDir, "scanidx/${uri.hashCode()}.txt").let { if (it.exists()) it.readText() else "" }
    fun setScanText(uri: String, text: String) { File(filesDir, "scanidx").mkdirs(); File(filesDir, "scanidx/${uri.hashCode()}.txt").writeText(text) }

    /** Expenses table (receipts) kept on this device; exported as CSV. */
    val expensesFile: File get() = File(filesDir, "expenses.csv")

    // ---------------- signatures ----------------
    val signatureDir: File get() = File(filesDir, "signatures").apply { mkdirs() }
    fun signatures(): List<File> = signatureDir.listFiles()?.filter { it.extension == "png" }?.sortedByDescending { it.lastModified() } ?: emptyList()
}


/** AES-256-GCM with a key that never leaves the Android Keystore. */
object SecureStore {
    private const val ALIAS = "rimonpdf_secret"

    private fun key(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? java.security.KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            android.security.keystore.KeyGenParameterSpec.Builder(ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String? = try {
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        android.util.Base64.encodeToString(out, android.util.Base64.NO_WRAP)
    } catch (e: Exception) { null }

    fun decrypt(enc: String): String? = try {
        val all = android.util.Base64.decode(enc, android.util.Base64.NO_WRAP)
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, all, 0, 12))
        String(c.doFinal(all, 12, all.size - 12), Charsets.UTF_8)
    } catch (e: Exception) { null }
}
