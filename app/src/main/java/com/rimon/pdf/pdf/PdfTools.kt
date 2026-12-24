package com.rimon.pdf.pdf

import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.rimon.pdf.pdf.PdfOps.fillC
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import kotlin.math.*

/** Options for watermark / page numbers / header & footer. */
data class MarksOptions(
    val watermark: String = "",
    val wmColor: Int = Color.parseColor("#C62839"),
    val wmOpacity: Float = 0.18f,
    val wmSize: Float = 60f,
    val wmDiagonal: Boolean = true,
    val pageNumbers: Boolean = false,
    val numberFormat: String = "{n} / {N}",
    val numberPos: Int = 1,          // 0 = left, 1 = center, 2 = right
    val header: String = "",
    val footer: String = "",
    val fontSize: Float = 10f,
    val textColor: Int = Color.DKGRAY,
    val fromPage: Int = 0,
    val toPage: Int = Int.MAX_VALUE
)

enum class Security { NONE, RESTRICTED, PASSWORD }

data class AnnEntry(val page: Int, val type: String, val text: String, val comment: String)

/** Word with glyph indices (for comparing documents). */
data class Word(val text: String, val glyphs: List<Glyph>)

data class DiffItem(val page: Int, val added: Boolean, val text: String, val rects: List<RectF>)

object PdfTools {

    // ------------------------------------------------------------------
    // Security
    // ------------------------------------------------------------------

    fun security(file: File): Security = try {
        PDDocument.load(file).use { if (it.isEncrypted) Security.RESTRICTED else Security.NONE }
    } catch (e: InvalidPasswordException) { Security.PASSWORD } catch (e: Exception) { Security.NONE }

    /** The file carries at least one digital signature (editing it makes the signature invalid). */
    fun isSigned(file: File): Boolean = try { PdfOps.load(file).use { it.signatureDictionaries.isNotEmpty() } } catch (e: Throwable) { false }

    class Facts(val security: Security, val signed: Boolean, val existing: List<ExistingAnnot>, val outline: List<OutlineEntry>)

    /** Everything the viewer needs besides the pictures of the pages, in one pass over the file. */
    fun facts(file: File): Facts = PdfOps.load(file).use { d ->
        Facts(if (d.isEncrypted) Security.RESTRICTED else Security.NONE,
            try { d.signatureDictionaries.isNotEmpty() } catch (e: Exception) { false },
            try { PdfOps.readExisting(d) } catch (e: Exception) { emptyList() },
            try { PdfOps.outline(d) } catch (e: Exception) { emptyList() })
    }

    /** Opens the finished file again before it replaces anything. */
    fun check(file: File, password: String?, pages: Int) {
        val n = PdfOps.load(file, password).use { it.numberOfPages }
        if (n != pages) throw java.io.IOException("pages $n / $pages")
    }

    /** Removes owner restrictions (print/copy/edit locks). Needs no password. */
    fun stripSecurity(src: File, dst: File) {
        PDDocument.load(src).use { doc -> doc.isAllSecurityToBeRemoved = true; doc.save(dst) }
    }

    // ------------------------------------------------------------------
    // Redaction: affected pages are rasterised with the black areas burnt in,
    // so the hidden content is really removed from the file.
    // ------------------------------------------------------------------

    fun applyRedactions(src: File, dst: File, redacts: List<Annot.Redact>, dpi: Float = 200f) {
        val byPage = redacts.groupBy { it.page }
        val renders = HashMap<Int, Pair<Bitmap, SizeFPair>>()
        ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                for ((pi, list) in byPage) {
                    if (pi !in 0 until r.pageCount) continue
                    r.openPage(pi).use { pg ->
                        val sc = min(dpi / 72f, 3200f / max(pg.width, pg.height))
                        val bmp = Bitmap.createBitmap((pg.width * sc).toInt(), (pg.height * sc).toInt(), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        pg.render(bmp, null, android.graphics.Matrix().apply { postScale(sc, sc) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val c = Canvas(bmp)
                        val p = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
                        list.forEach { c.drawRect(it.rect.left * sc, it.rect.top * sc, it.rect.right * sc, it.rect.bottom * sc, p) }
                        renders[pi] = bmp to SizeFPair(pg.width.toFloat(), pg.height.toFloat())
                    }
                }
            }
        }
        PdfOps.load(src).use { doc ->
            for ((pi, pair) in renders) {
                val (bmp, size) = pair
                val np = PdfPurge.blank(doc, doc.getPage(pi), size.w, size.h)
                val img = JPEGFactory.createFromImage(doc, bmp, 0.9f)
                PDPageContentStream(doc, np).use { it.drawImage(img, 0f, 0f, size.w, size.h) }
                bmp.recycle()
            }
            PdfOps.saveTo(doc, dst)
        }
    }

    data class SizeFPair(val w: Float, val h: Float)

    // ------------------------------------------------------------------
    // Watermark, page numbers, header, footer
    // ------------------------------------------------------------------

    fun addMarks(src: File, dst: File, o: MarksOptions) {
        PdfOps.load(src).use { doc ->
            val fonts = PdfOps.Fonts(doc)
            val n = doc.numberOfPages
            for (pi in o.fromPage.coerceAtLeast(0)..min(o.toPage, n - 1)) {
                val page = doc.getPage(pi)
                val geo = PageGeo(page)
                val w = if (geo.rot == 90 || geo.rot == 270) page.cropBox.height else page.cropBox.width
                val h = geo.dispH
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.transform(geo.displayUpMatrix())
                    val pen = PdfOps.Pen(cs, h)
                    // watermark
                    if (o.watermark.isNotBlank()) {
                        cs.saveGraphicsState()
                        cs.setGraphicsStateParameters(PdfOps.alphaState(o.wmOpacity, false))
                        cs.fillC(o.wmColor)
                        val (vis, _) = PdfOps.toVisual(o.watermark)
                        val clean = fonts.sanitize(fonts.bold, vis)
                        var size = o.wmSize
                        val ang = if (o.wmDiagonal) atan2(h, w).toDouble() else 0.0
                        val maxLen = if (o.wmDiagonal) hypot(w, h) * 0.8f else w * 0.85f
                        var tw = fonts.width(fonts.bold, clean, size)
                        if (tw > maxLen) { size *= maxLen / tw; tw = fonts.width(fonts.bold, clean, size) }
                        val cx = w / 2; val cy = h / 2
                        val tx = cx - cos(ang).toFloat() * tw / 2 + sin(ang).toFloat() * size * 0.35f
                        val ty = cy - sin(ang).toFloat() * tw / 2 - cos(ang).toFloat() * size * 0.35f
                        cs.beginText(); cs.setFont(fonts.bold, size)
                        cs.setTextMatrix(Matrix.getRotateInstance(ang, tx, ty))
                        cs.showText(clean); cs.endText()
                        cs.restoreGraphicsState()
                    }
                    cs.fillC(o.textColor)
                    fun put(text: String, pos: Int, baselineFromTop: Float) {
                        if (text.isBlank()) return
                        val t = text.replace("{n}", (pi + 1).toString()).replace("{N}", n.toString())
                        val (vis, _) = PdfOps.toVisual(t)
                        val tw = fonts.width(fonts.regular, vis, o.fontSize)
                        val x = when (pos) { 0 -> 30f; 2 -> w - 30f - tw; else -> (w - tw) / 2 }
                        pen.text(fonts, fonts.regular, vis, x, baselineFromTop, o.fontSize)
                    }
                    if (o.header.isNotBlank()) put(o.header, 1, 24f + o.fontSize)
                    if (o.footer.isNotBlank()) put(o.footer, if (o.pageNumbers && o.numberPos == 1) 0 else 1, h - 22f)
                    if (o.pageNumbers) put(o.numberFormat, o.numberPos, h - 22f)
                }
            }
            PdfOps.saveTo(doc, dst)
        }
    }

    // ------------------------------------------------------------------
    // Export annotations
    // ------------------------------------------------------------------

    private val markupTypes = setOf("Highlight", "Underline", "StrikeOut", "Squiggly")
    private val skipTypes = setOf("Widget", "Link", "Popup")

    fun collectAnnotations(file: File, overlay: List<Annot>): List<AnnEntry> {
        val out = ArrayList<AnnEntry>()
        PdfOps.load(file).use { doc ->
            for (pi in 0 until doc.numberOfPages) {
                val page = doc.getPage(pi)
                val list = try { page.annotations } catch (e: Exception) { emptyList() }
                if (list.isEmpty()) continue
                var text: PageText? = null
                val geo = PageGeo(page)
                for (a in list) {
                    val sub = a.subtype ?: continue
                    if (sub in skipTypes) continue
                    var marked = ""
                    if (sub in markupTypes) {
                        val q = a.cosObject.getDictionaryObject(COSName.getPDFName("QuadPoints")) as? COSArray
                        if (q != null && q.size() >= 8) {
                            if (text == null) text = PdfOps.extractPageText(doc, pi)
                            val t = text
                            val rects = ArrayList<RectF>()
                            var k = 0
                            while (k + 7 < q.size()) {
                                val xs = (0 until 4).map { (q.getObject(k + it * 2) as COSNumber).floatValue() }
                                val ys = (0 until 4).map { (q.getObject(k + it * 2 + 1) as COSNumber).floatValue() }
                                val p1 = geo.fromPdf(xs.min(), ys.min()); val p2 = geo.fromPdf(xs.max(), ys.max())
                                rects.add(RectF(min(p1.x, p2.x), min(p1.y, p2.y), max(p1.x, p2.x), max(p1.y, p2.y)))
                                k += 8
                            }
                            val gs = t.glyphs.filter { g -> rects.any { r -> r.contains(g.rect.centerX(), g.rect.centerY()) } }
                            marked = t.logicalText(gs)
                        }
                    }
                    val comment = a.contents ?: ""
                    if (marked.isBlank() && comment.isBlank() && sub !in setOf("Ink", "Square", "Circle", "Line", "Stamp", "Polygon", "PolyLine")) continue
                    out.add(AnnEntry(pi, sub, marked, comment))
                }
            }
        }
        overlay.forEach { a ->
            val (type, text, comment) = when (a) {
                is Annot.Markup -> Triple(a.type.name.lowercase().replaceFirstChar { it.uppercase() }, a.text, "")
                is Annot.FreeText -> Triple("FreeText", "", a.text)
                is Annot.Note -> Triple("Text", "", a.text)
                is Annot.Replace -> Triple("FreeText", "", a.text)
                is Annot.Measure -> Triple("Measure", "", a.label)
                is Annot.Stamp -> Triple("Stamp", "", a.text)
                is Annot.Ink -> Triple("Ink", "", "")
                is Annot.Shape -> Triple(a.type.name.lowercase(), "", "")
                is Annot.Image -> Triple(if (a.isSignature) "Signature" else "Image", "", "")
                is Annot.Redact -> Triple("Redact", "", "")
            }
            out.add(AnnEntry(a.page, type, text, comment))
        }
        return out.sortedBy { it.page }
    }

    // ------------------------------------------------------------------
    // Compare
    // ------------------------------------------------------------------

    fun words(t: PageText): List<Word> {
        val out = ArrayList<Word>()
        var cur = ArrayList<Glyph>()
        var prev: Glyph? = null
        fun flush() { if (cur.isNotEmpty()) { out.add(Word(cur.joinToString("") { it.ch }, cur)); cur = ArrayList() } }
        for (g in t.glyphs) {
            val p = prev
            if (g.ch.isBlank()) { flush(); prev = null; continue }
            if (p != null && (p.line != g.line || g.rect.left - p.rect.right > g.rect.height() * 0.18f)) flush()
            cur.add(g); prev = g
        }
        flush()
        return out
    }

    /** Word-level diff of every page. [progress] gets (done, total). */
    fun compare(a: File, b: File, progress: (Int, Int) -> Unit): List<DiffItem> {
        val out = ArrayList<DiffItem>()
        PdfOps.load(a).use { da ->
            PdfOps.load(b).use { db ->
                val n = max(da.numberOfPages, db.numberOfPages)
                for (pi in 0 until n) {
                    progress(pi, n)
                    val wa = if (pi < da.numberOfPages) words(PdfOps.extractPageText(da, pi)) else emptyList()
                    val wb = if (pi < db.numberOfPages) words(PdfOps.extractPageText(db, pi)) else emptyList()
                    out.addAll(diffPage(pi, wa, wb))
                }
            }
        }
        return out
    }

    private fun diffPage(page: Int, a: List<Word>, b: List<Word>): List<DiffItem> {
        val out = ArrayList<DiffItem>()
        if (a.size * b.size > 9_000_000) {
            // too large for LCS: fall back to set difference
            val sb = b.map { it.text }.toHashSet(); val sa = a.map { it.text }.toHashSet()
            a.filter { it.text !in sb }.forEach { out.add(DiffItem(page, false, visualToLogical(it.text), lineRectsOf(it.glyphs))) }
            b.filter { it.text !in sa }.forEach { out.add(DiffItem(page, true, visualToLogical(it.text), emptyList())) }
            return out
        }
        val n = a.size; val m = b.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
            dp[i][j] = if (a[i].text == b[j].text) dp[i + 1][j + 1] + 1 else max(dp[i + 1][j], dp[i][j + 1])
        var i = 0; var j = 0
        val rem = ArrayList<Word>(); val add = ArrayList<Word>()
        fun flush() {
            if (rem.isNotEmpty()) { out.add(DiffItem(page, false, rem.joinToString(" ") { visualToLogical(it.text) }, lineRectsOf(rem.flatMap { it.glyphs }))); rem.clear() }
            if (add.isNotEmpty()) { out.add(DiffItem(page, true, add.joinToString(" ") { visualToLogical(it.text) }, emptyList())); add.clear() }
        }
        while (i < n && j < m) {
            when {
                a[i].text == b[j].text -> { flush(); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> { rem.add(a[i]); i++ }
                else -> { add.add(b[j]); j++ }
            }
        }
        while (i < n) rem.add(a[i++])
        while (j < m) add.add(b[j++])
        flush()
        return out
    }

    private fun lineRectsOf(gs: List<Glyph>): List<RectF> = PageText(gs).lineRects(gs)
}
