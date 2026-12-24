package com.rimon.pdf

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Settings, signatures, certificate and expenses in one password-encrypted file (AES-256-GCM, PBKDF2). */
object Backup {
    private val MAGIC = "RIMONBK1".toByteArray()
    private const val ROUNDS = 310_000
    class WrongPassword : IOException("password")

    /** Belongs to this phone or to files on it, so it is not copied. The Gemini key is tied to this phone's key store. */
    private val SKIP = setOf("gemini_key", "gemini_key_enc", "recents", "scans", "locked", "scans_folder", "app_lock", "last_exit", "last_crash", "last_update_check", "update_seen")
    private val SKIP_PREFIX = listOf("bm_", "ms_", "bookmarks_", "scale_")
    private val DIRS = listOf("signatures", "certs")

    private fun key(pw: CharArray, salt: ByteArray) =
        SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pw, salt, ROUNDS, 256)).encoded, "AES")

    fun write(ctx: Context, sp: SharedPreferences, pw: CharArray, out: OutputStream) {
        val raw = ByteArrayOutputStream()
        ZipOutputStream(raw).use { z ->
            fun put(name: String, b: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(b); z.closeEntry() }
            val o = JSONObject()
            sp.all.forEach { (k, v) ->
                if (k in SKIP || SKIP_PREFIX.any { k.startsWith(it) } || "://" in k) return@forEach
                val t = when (v) { is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is String -> "s"; is Set<*> -> "S"; else -> return@forEach }
                o.put(k, JSONArray().put(t).put(when (v) { is Float -> v.toDouble(); is Set<*> -> JSONArray(v.toList()); else -> v }))
            }
            put("settings.json", o.toString().toByteArray())
            for (d in DIRS) File(ctx.filesDir, d).listFiles()?.forEach { if (it.isFile) put("$d/${it.name}", it.readBytes()) }
            File(ctx.filesDir, "expenses.csv").takeIf { it.exists() }?.let { put("expenses.csv", it.readBytes()) }
        }
        val rnd = SecureRandom(); val salt = ByteArray(16).also { rnd.nextBytes(it) }; val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(pw, salt), GCMParameterSpec(128, iv)); updateAAD(MAGIC) }
        out.write(MAGIC); out.write(salt); out.write(iv); out.write(c.doFinal(raw.toByteArray())); out.flush()
    }

    /** Everything is decrypted and checked before the first change is made. */
    fun restore(ctx: Context, sp: SharedPreferences, pw: CharArray, input: InputStream) {
        val d = DataInputStream(input)
        val m = ByteArray(MAGIC.size); val salt = ByteArray(16); val iv = ByteArray(12)
        try { d.readFully(m); d.readFully(salt); d.readFully(iv) } catch (e: java.io.EOFException) { throw IOException("not a backup") }
        if (!m.contentEquals(MAGIC)) throw IOException("not a backup")
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(pw, salt), GCMParameterSpec(128, iv)); updateAAD(MAGIC) }
        val raw = try { c.doFinal(d.readBytes()) } catch (e: AEADBadTagException) { throw WrongPassword() }
        val files = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(raw)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val n = e.name
                val ok = n == "settings.json" || n == "expenses.csv" || (n.substringBefore('/') in DIRS && n.count { it == '/' } == 1 && ".." !in n)
                if (ok && !e.isDirectory) files[n] = z.readBytes()
            }
        }
        val o = JSONObject(String(files.remove("settings.json") ?: throw IOException("not a backup")))
        val ed = sp.edit()
        for (k in o.keys()) {
            if (k in SKIP) continue
            val a = o.getJSONArray(k)
            when (a.getString(0)) {
                "b" -> ed.putBoolean(k, a.getBoolean(1)); "i" -> ed.putInt(k, a.getInt(1)); "l" -> ed.putLong(k, a.getLong(1))
                "f" -> ed.putFloat(k, a.getDouble(1).toFloat()); "s" -> ed.putString(k, a.getString(1))
                "S" -> { val s = a.getJSONArray(1); ed.putStringSet(k, (0 until s.length()).map { s.getString(it) }.toSet()) }
            }
        }
        for ((n, b) in files) {
            val f = File(ctx.filesDir, n).apply { parentFile?.mkdirs() }
            if (n == "expenses.csv" && f.exists() && !f.readBytes().contentEquals(b)) SafeIo.unique(File(ctx.filesDir, "expenses_restored.csv")).writeBytes(b)   // current table is not overwritten
            else f.writeBytes(b)
        }
        ed.commit()
    }
}
