package com.rimon.pdf.pdf

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Google Gemini over its REST API.
 * Free tier with usage limits; usage beyond the free quota is PAID (billed by Google).
 */
object Gemini {
    const val DEFAULT_MODEL = "gemini-3.8-flash"
    /** Called when a retired model was replaced automatically. */
    var onModelReplaced: ((String) -> Unit)? = null
    private val FLASH = Regex("gemini-(\\d+)(?:\\.(\\d+))?-flash")

    /** Newest stable Flash model of the list. */
    fun bestModel(models: List<String>): String? =
        models.mapNotNull { m -> FLASH.matchEntire(m)?.let { r -> m to (r.groupValues[1].toInt() * 1000 + (r.groupValues[2].toIntOrNull() ?: 0)) } }.maxByOrNull { it.second }?.first
            ?: models.filter { "flash" in it && "image" !in it && "tts" !in it && "live" !in it }.maxOrNull() ?: models.firstOrNull()
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"

    /** Models are retired from time to time (HTTP 404): then the newest available Flash model is used and remembered. */
    fun generate(key: String, model: String, prompt: String, pdf: File?): String = try { call(key, model, prompt, pdf) } catch (e: GeminiHttpException) {
        if (e.code != 404) throw e
        val next = bestModel(listModels(key).filter { it != model.removePrefix("models/") }) ?: throw e
        call(key, next, prompt, pdf).also { onModelReplaced?.invoke(next) }
    }

    private fun call(key: String, model: String, prompt: String, pdf: File?): String {
        val parts = JSONArray()
        if (pdf != null) {
            val b64 = Base64.encodeToString(pdf.readBytes(), Base64.NO_WRAP)
            parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", "application/pdf").put("data", b64)))
        }
        parts.put(JSONObject().put("text", prompt))
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
        val conn = (URL("$BASE/models/${model.removePrefix("models/")}:generateContent").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true
            connectTimeout = 30_000; readTimeout = 180_000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("x-goog-api-key", key.trim())
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) {
            val msg = try { JSONObject(text).getJSONObject("error").getString("message") } catch (e: Exception) { text.take(300) }
            throw GeminiHttpException(code, msg)
        }
        val json = JSONObject(text)
        val cands = json.optJSONArray("candidates") ?: throw IllegalStateException("Empty answer")
        val ps = cands.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until ps.length()) sb.append(ps.getJSONObject(i).optString("text"))
        return sb.toString().trim()
    }

    fun listModels(key: String): List<String> {
        val conn = (URL("$BASE/models?pageSize=200").openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000; readTimeout = 30_000
            setRequestProperty("x-goog-api-key", key.trim())
        }
        val code = conn.responseCode
        if (code !in 200..299) throw GeminiHttpException(code, conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "")
        val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        val arr = json.optJSONArray("models") ?: return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val m = arr.getJSONObject(i)
            val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
            val name = m.optString("name").removePrefix("models/")
            if ("generateContent" in methods && name.startsWith("gemini")) out.add(name)
        }
        return out.sorted()
    }
}

class GeminiHttpException(val code: Int, body: String) : IllegalStateException("Gemini $code: " + body.take(200))

/** Hands text / files to any AI app installed on the phone (no API key needed). */
object AiShare {
    val known = linkedMapOf(
        "com.openai.chatgpt" to "ChatGPT",
        "com.google.android.apps.bard" to "Gemini",
        "com.anthropic.claude" to "Claude",
        "com.microsoft.copilot" to "Copilot",
        "ai.perplexity.app.android" to "Perplexity",
        "com.deepseek.chat" to "DeepSeek",
        "com.x.grok" to "Grok",
        "com.google.android.googlequicksearchbox" to "Google"
    )

    data class Target(val pkg: String, val activity: String, val label: String, val known: Boolean)

    fun targets(ctx: Context, mime: String): List<Target> {
        val pm = ctx.packageManager
        val list: List<ResolveInfo> = pm.queryIntentActivities(Intent(Intent.ACTION_SEND).setType(mime), 0)
        return list.map {
            val pkg = it.activityInfo.packageName
            Target(pkg, it.activityInfo.name, known[pkg] ?: it.loadLabel(pm).toString(), pkg in known)
        }.distinctBy { it.pkg }.sortedWith(compareBy({ !it.known }, { it.label }))
    }

    fun copyToClipboard(ctx: Context, text: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("prompt", text))
    }

    /** [target] null = system chooser. */
    fun send(ctx: Context, target: Target?, text: String, file: Uri?, mime: String) {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_TEXT, text)
            if (file != null) { putExtra(Intent.EXTRA_STREAM, file); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            if (target != null) setClassName(target.pkg, target.activity)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (file != null) i.clipData = ClipData.newRawUri("file", file)
        ctx.startActivity(if (target == null) Intent.createChooser(i, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else i)
    }
}

/** Minimal .docx writer (Word / Google Docs / LibreOffice compatible), RTL aware. */
object DocxWriter {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun para(text: String, bold: Boolean = false, size: Int = 22, color: String? = null): String {
        val rtl = text.any { isRtlChar(it) }
        val pPr = if (rtl) "<w:pPr><w:bidi/><w:jc w:val=\"right\"/></w:pPr>" else ""
        val rPr = buildString {
            append("<w:rPr>")
            if (bold) append("<w:b/><w:bCs/>")
            if (color != null) append("<w:color w:val=\"$color\"/>")
            append("<w:sz w:val=\"$size\"/><w:szCs w:val=\"$size\"/>")
            if (rtl) append("<w:rtl/>")
            append("</w:rPr>")
        }
        return "<w:p>$pPr<w:r>$rPr<w:t xml:space=\"preserve\">${esc(text)}</w:t></w:r></w:p>"
    }

    /** blocks: (text, style) where style 0=body, 1=heading, 2=small/grey. */
    fun write(out: java.io.OutputStream, blocks: List<Pair<String, Int>>) {
        val body = blocks.joinToString("") { (t, st) ->
            when (st) { 1 -> para(t, true, 30, "C62839"); 2 -> para(t, false, 18, "666666"); else -> para(t) }
        }
        val doc = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>$body" +
            "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1200\" w:right=\"1200\" w:bottom=\"1200\" w:left=\"1200\"/></w:sectPr></w:body></w:document>"
        val types = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>"
        val rels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>"
        java.util.zip.ZipOutputStream(out).use { z ->
            fun put(name: String, s: String) { z.putNextEntry(java.util.zip.ZipEntry(name)); z.write(s.toByteArray(Charsets.UTF_8)); z.closeEntry() }
            put("[Content_Types].xml", types); put("_rels/.rels", rels); put("word/document.xml", doc)
        }
    }
}
