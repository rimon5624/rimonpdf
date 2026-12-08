package com.rimon.pdf.pdf

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.googlecode.tesseract.android.TessBaseAPI
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.*

enum class ScanMode { DOCUMENT, ID_CARD, BOOK, RECEIPT, WHITEBOARD }
enum class ScanColor { COLOR, GRAY, BW }

data class ScanOptions(
    val mode: ScanMode = ScanMode.DOCUMENT,
    val color: ScanColor = ScanColor.COLOR,
    val targetKb: Int = 0,               // 0 = no size limit
    val ocr: Boolean = true,
    val autoRotate: Boolean = true,
    val smartName: Boolean = true,
    val dateStamp: Boolean = false,
    val splitBlank: Boolean = false,
    val protectIds: Boolean = true,
    val idWatermark: String = "",
    val rtlBook: Boolean = true
)

data class ScanOutput(
    val file: File, val name: String, val category: String, val pages: Int, val text: String
)

data class ReceiptData(val vendor: String, val date: String, val total: String, val vat: String)

object ScanPipeline {

    // ------------------------------------------------------------------
    // Image helpers
    // ------------------------------------------------------------------

    private fun lum(c: Int) = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000

    fun rotate(b: Bitmap, deg: Int): Bitmap {
        if (deg % 360 == 0) return b
        val m = Matrix().apply { postRotate(deg.toFloat()) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    private fun scaled(b: Bitmap, maxDim: Int): Bitmap {
        val s = min(1f, maxDim.toFloat() / max(b.width, b.height))
        return if (s >= 1f) b else Bitmap.createScaledBitmap(b, max(1, (b.width * s).toInt()), max(1, (b.height * s).toInt()), true)
    }

    fun grayscale(b: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        val p = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) }
        Canvas(out).drawBitmap(b, 0f, 0f, p)
        return out
    }

    /** Adaptive (local-mean) threshold → crisp black & white, good for text. */
    fun blackWhite(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val px = IntArray(w * h); src.getPixels(px, 0, w, 0, 0, w, h)
        val g = IntArray(w * h) { lum(px[it]) }
        val integ = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var row = 0L
            for (x in 0 until w) { row += g[y * w + x]; integ[(y + 1) * (w + 1) + x + 1] = integ[y * (w + 1) + x + 1] + row }
        }
        val r = max(8, min(w, h) / 40)
        for (y in 0 until h) for (x in 0 until w) {
            val x0 = max(0, x - r); val y0 = max(0, y - r); val x1 = min(w - 1, x + r); val y1 = min(h - 1, y + r)
            val cnt = (x1 - x0 + 1) * (y1 - y0 + 1)
            val sum = integ[(y1 + 1) * (w + 1) + x1 + 1] - integ[y0 * (w + 1) + x1 + 1] - integ[(y1 + 1) * (w + 1) + x0] + integ[y0 * (w + 1) + x0]
            px[y * w + x] = if (g[y * w + x] * cnt < sum * 88 / 100) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Whiteboard / screen photo: stretch levels and boost colour. */
    fun whiteboard(src: Bitmap): Bitmap {
        val small = scaled(src, 400)
        val sp = IntArray(small.width * small.height); small.getPixels(sp, 0, small.width, 0, 0, small.width, small.height)
        val hist = IntArray(256); sp.forEach { hist[lum(it)]++ }
        fun pct(p: Float): Int { var acc = 0; val target = sp.size * p; for (i in 0..255) { acc += hist[i]; if (acc >= target) return i }; return 255 }
        val lo = pct(0.02f).toFloat(); val hi = max(lo + 20f, pct(0.90f).toFloat())
        val k = 255f / (hi - lo)
        val cm = ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, -lo * k, 0f, k, 0f, 0f, -lo * k, 0f, 0f, k, 0f, -lo * k, 0f, 0f, 0f, 1f, 0f))
        cm.postConcat(ColorMatrix().apply { setSaturation(1.35f) })
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(cm) })
        return out
    }

    /** True for an (almost) empty page — used as a separator between documents. */
    fun isBlank(b: Bitmap): Boolean {
        val s = scaled(b, 120)
        val px = IntArray(s.width * s.height); s.getPixels(px, 0, s.width, 0, 0, s.width, s.height)
        // ignore a 6% border (scanner edges / shadows)
        val mx = (s.width * 0.06f).toInt(); val my = (s.height * 0.06f).toInt()
        var n = 0; var sum = 0.0; var sum2 = 0.0; var dark = 0
        for (y in my until s.height - my) for (x in mx until s.width - mx) {
            val l = lum(px[y * s.width + x]); n++; sum += l; sum2 += l * l; if (l < 120) dark++
        }
        if (n == 0) return false
        val mean = sum / n; val sd = sqrt(max(0.0, sum2 / n - mean * mean))
        return mean > 170 && sd < 14 && dark < n * 0.004
    }

    /** Diagonal repeated watermark, e.g. "לשימוש בנק X בלבד" on ID copies. */
    fun watermark(src: Bitmap, text: String): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(95, 198, 40, 57); textSize = out.width / 14f; typeface = Typeface.DEFAULT_BOLD
        }
        c.save(); c.rotate(-22f, out.width / 2f, out.height / 2f)
        val tw = p.measureText(text) + out.width * 0.12f
        var y = -out.height.toFloat() * 0.3f
        var row = 0
        while (y < out.height * 1.3f) {
            var x = -out.width * 0.5f + (if (row % 2 == 0) 0f else tw / 2)
            while (x < out.width * 1.5f) { c.drawText(text, x, y, p); x += tw }
            y += p.textSize * 2.6f; row++
        }
        c.restore()
        return out
    }

    // ------------------------------------------------------------------
    // Orientation via OCR confidence
    // ------------------------------------------------------------------

    private fun tessInit(ctx: Context): TessBaseAPI? = try {
        // Ocr.run copies the language data; make sure it exists by touching the same folder
        val base = File(ctx.filesDir, "tess")
        val td = File(base, "tessdata").apply { mkdirs() }
        for (lang in listOf("heb", "eng")) {
            val f = File(td, "$lang.traineddata")
            if (!f.exists() || f.length() < 1000) ctx.assets.open("tessdata/$lang.traineddata").use { i -> f.outputStream().use { i.copyTo(it) } }
        }
        val t = TessBaseAPI()
        if (t.init(base.absolutePath, "heb+eng", TessBaseAPI.OEM_LSTM_ONLY)) t else { t.recycle(); null }
    } catch (e: Throwable) { null }

    private fun confidence(t: TessBaseAPI, b: Bitmap): Int {
        t.setImage(b); t.getUTF8Text(); return t.meanConfidence()
    }

    /** Returns 0/90/180/270: the rotation that makes the text most readable. */
    private fun bestRotation(t: TessBaseAPI, b: Bitmap): Int {
        val s = scaled(b, 1000)
        val c0 = confidence(t, s)
        if (c0 >= 62) return 0
        var best = 0; var bestC = c0
        for (d in listOf(90, 180, 270)) {
            val c = confidence(t, rotate(s, d))
            if (c > bestC) { best = d; bestC = c }
        }
        return if (bestC >= c0 + 10) best else 0
    }

    // ------------------------------------------------------------------
    // Page building
    // ------------------------------------------------------------------

    private const val A4W = 595f
    private const val A4H = 842f

    private fun pageFor(doc: PDDocument, mode: ScanMode, b: Bitmap): Pair<PDPage, RectF> {
        return when (mode) {
            ScanMode.RECEIPT -> {
                val w = 227f; val h = w * b.height / b.width
                PDPage(PDRectangle(w, h)) to RectF(0f, 0f, w, h)
            }
            else -> {
                val land = b.width > b.height * 1.05f
                val pw = if (land) A4H else A4W; val ph = if (land) A4W else A4H
                val sc = min(pw / b.width, ph / b.height)
                val w = b.width * sc; val h = b.height * sc
                PDPage(PDRectangle(pw, ph)) to RectF((pw - w) / 2, (ph - h) / 2, (pw + w) / 2, (ph + h) / 2)
            }
        }
    }

    private fun drawImage(doc: PDDocument, cs: PDPageContentStream, b: Bitmap, r: RectF, bw: Boolean, quality: Float) {
        val img = if (bw) LosslessFactory.createFromImage(doc, b) else JPEGFactory.createFromImage(doc, b, quality)
        // r is in top-left coordinates of an unrotated page; PDF y is bottom-up — handled by caller via page height
        cs.drawImage(img, r.left, r.top, r.width(), r.height())
    }

    private fun stampText(doc: PDDocument, page: PDPage, fonts: PdfOps.Fonts, text: String) {
        val (vis, _) = PdfOps.toVisual(text)
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.setNonStrokingColor(0.45f, 0.45f, 0.45f)
            val clean = fonts.sanitize(fonts.regular, vis)
            cs.beginText(); cs.setFont(fonts.regular, 7.5f); cs.newLineAtOffset(14f, 10f); cs.showText(clean); cs.endText()
        }
    }

    private fun buildPdf(group: List<Bitmap>, o: ScanOptions, out: File, quality: Float, scale: Float) {
        PDDocument().use { doc ->
            val fonts by lazy { PdfOps.Fonts(doc) }
            val stamp = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(Date())
            val bw = o.color == ScanColor.BW
            fun fit(b: Bitmap) = if (scale < 0.999f) Bitmap.createScaledBitmap(b, max(1, (b.width * scale).toInt()), max(1, (b.height * scale).toInt()), true) else b
            if (o.mode == ScanMode.ID_CARD) {
                // up to 2 card sides per A4 page at real card size (85.6 x 54 mm)
                group.chunked(2).forEach { sides ->
                    val page = PDPage(PDRectangle(A4W, A4H)); doc.addPage(page)
                    PDPageContentStream(doc, page).use { cs ->
                        sides.forEachIndexed { i, b0 ->
                            val b = fit(b0)
                            val cardW = 85.6f / 25.4f * 72f * 1.25f; val cardH = 54f / 25.4f * 72f * 1.25f
                            val land = b.width >= b.height
                            val bw0 = if (land) cardW else cardH; val bh0 = if (land) cardH else cardW
                            val sc = min(bw0 / b.width, bh0 / b.height)
                            val w = b.width * sc; val h = b.height * sc
                            val cy = if (i == 0) A4H * 0.70f else A4H * 0.32f
                            drawImage(doc, cs, b, RectF((A4W - w) / 2, cy - h / 2, (A4W + w) / 2, cy + h / 2), bw, quality)
                        }
                    }
                    if (o.dateStamp) stampText(doc, page, fonts, "נסרק: $stamp")
                }
            } else {
                group.forEach { b0 ->
                    val b = fit(b0)
                    val (page, r) = pageFor(doc, o.mode, b)
                    doc.addPage(page)
                    val ph = page.mediaBox.height
                    PDPageContentStream(doc, page).use { cs ->
                        drawImage(doc, cs, b, RectF(r.left, ph - r.bottom, r.right, ph - r.top), bw, quality)
                    }
                    if (o.dateStamp) stampText(doc, page, fonts, "נסרק: $stamp")
                }
            }
            out.parentFile?.mkdirs()
            doc.save(out)
        }
    }

    // ------------------------------------------------------------------
    // Text understanding (free, on-device)
    // ------------------------------------------------------------------

    fun smartName(text: String, mode: ScanMode): String {
        val date = SimpleDateFormat("dd-MM-yyyy", Locale.US).format(Date())
        val line = text.lines().map { it.trim() }.firstOrNull { l ->
            l.count { it.isLetter() } >= 4 && l.split(Regex("\\s+")).size >= 2
        }
        val base = line?.split(Regex("\\s+"))?.take(5)?.joinToString(" ")?.take(40)
            ?.replace(Regex("[\\\\/:*?\"<>|#%&{}$!'@+`=]"), "")?.trim()
        val fallback = when (mode) { ScanMode.ID_CARD -> "ID"; ScanMode.RECEIPT -> "Receipt"; ScanMode.BOOK -> "Book"; ScanMode.WHITEBOARD -> "Board"; else -> "Scan" }
        return (if (base.isNullOrBlank()) fallback else base) + " " + date
    }

    private val catWords = linkedMapOf(
        "IDs" to listOf("תעודת זהות", "מדינת ישראל", "דרכון", "passport", "רישיון נהיגה", "driving licen", "identity card"),
        "Receipts" to listOf("קבלה", "חשבונית", "סה\"כ", "סה״כ", "מע\"מ", "מע״מ", "invoice", "receipt", "total", "עוסק מורשה"),
        "Bills" to listOf("לתשלום עד", "דרישת תשלום", "חשבון תקופתי", "ארנונה", "חשבון חשמל", "חשבון מים", "amount due", "due date"),
        "Forms" to listOf("טופס", "שם פרטי", "שם משפחה", "חתימת", "מספר זהות", "application form", "signature"),
        "Letters" to listOf("לכבוד", "הנדון", "בברכה", "dear", "sincerely", "regards")
    )

    fun classify(text: String, mode: ScanMode): String {
        if (mode == ScanMode.ID_CARD) return "IDs"
        if (mode == ScanMode.RECEIPT) return "Receipts"
        val low = text.lowercase()
        var best = "Documents"; var bestN = 0
        for ((cat, words) in catWords) {
            val n = words.count { low.contains(it.lowercase()) }
            if (n > bestN) { best = cat; bestN = n }
        }
        return best
    }

    private val numRe = Regex("(\\d{1,3}(?:[,\\u066C]\\d{3})*(?:[.]\\d{1,2})?|\\d+[.]\\d{2})")
    private val dateRe = Regex("\\b(\\d{1,2})[/.\\-](\\d{1,2})[/.\\-](\\d{2,4})\\b")

    fun receipt(text: String): ReceiptData {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val vendor = lines.firstOrNull { it.count(Char::isLetter) >= 3 }?.take(50) ?: ""
        val date = dateRe.find(text)?.value ?: ""
        fun after(keys: List<String>): String {
            for (l in lines) if (keys.any { l.contains(it, ignoreCase = true) }) {
                val nums = numRe.findAll(l).map { it.value.replace(",", "") }.filter { it.toDoubleOrNull() != null }.toList()
                nums.maxByOrNull { it.toDouble() }?.let { return it }
            }
            return ""
        }
        val total = after(listOf("סה\"כ לתשלום", "לתשלום", "סה\"כ", "סה״כ", "total", "סך הכל"))
        val vat = after(listOf("מע\"מ", "מע״מ", "vat"))
        return ReceiptData(vendor, date, total, vat)
    }

    /** Due date for bills (dd/mm/yyyy) — prefers a date right after "לתשלום עד"/"due". */
    fun dueDate(text: String): Calendar? {
        val keys = listOf("לתשלום עד", "תאריך אחרון", "יש לשלם עד", "עד לתאריך", "due date", "pay by", "due")
        val lines = text.lines()
        val candidates = ArrayList<String>()
        lines.forEach { l -> if (keys.any { l.contains(it, true) }) dateRe.findAll(l).forEach { candidates.add(it.value) } }
        if (candidates.isEmpty()) dateRe.findAll(text).forEach { candidates.add(it.value) }
        val now = Calendar.getInstance()
        return candidates.mapNotNull { s ->
            val m = dateRe.find(s) ?: return@mapNotNull null
            val d = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt(); var y = m.groupValues[3].toInt()
            if (y < 100) y += 2000
            if (d !in 1..31 || mo !in 1..12) return@mapNotNull null
            Calendar.getInstance().apply { set(y, mo - 1, d, 9, 0, 0) }
        }.filter { it.after(now) }.minByOrNull { it.timeInMillis }
    }

    // ------------------------------------------------------------------
    // Main entry
    // ------------------------------------------------------------------

    /**
     * Processes scanned page images into one or more PDFs (blank pages split documents).
     * [progress] receives (stage, done, total). Runs on a background thread.
     */
    fun process(ctx: Context, images: List<Uri>, o: ScanOptions, outDir: File, progress: (String, Int, Int) -> Unit): List<ScanOutput> {
        // 1. load
        val bitmaps = ArrayList<Bitmap>()
        images.forEachIndexed { i, u ->
            progress("load", i, images.size)
            PdfOps.decodeImage(ctx, u, 2600)?.let { bitmaps.add(if (it.config != Bitmap.Config.ARGB_8888) it.copy(Bitmap.Config.ARGB_8888, false) else it) }
        }
        if (bitmaps.isEmpty()) return emptyList()

        // 2. split documents on blank pages
        val groups = ArrayList<MutableList<Bitmap>>()
        var cur = ArrayList<Bitmap>()
        for (b in bitmaps) {
            if (o.splitBlank && isBlank(b)) { if (cur.isNotEmpty()) { groups.add(cur); cur = ArrayList() } }
            else cur.add(b)
        }
        if (cur.isNotEmpty()) groups.add(cur)
        if (groups.isEmpty()) return emptyList()

        // 3. per-page processing
        val tess = if (o.autoRotate && o.mode != ScanMode.WHITEBOARD) tessInit(ctx) else null
        val total = groups.sumOf { it.size }
        var done = 0
        val processed = groups.map { g ->
            g.flatMap { b0 ->
                progress("process", done++, total)
                var b = b0
                if (tess != null) { val r = try { bestRotation(tess, b) } catch (e: Throwable) { 0 }; if (r != 0) b = rotate(b, r) }
                var parts = listOf(b)
                if (o.mode == ScanMode.BOOK && b.width > b.height * 1.1f) {
                    val half = b.width / 2
                    val left = Bitmap.createBitmap(b, 0, 0, half, b.height)
                    val right = Bitmap.createBitmap(b, half, 0, b.width - half, b.height)
                    parts = if (o.rtlBook) listOf(right, left) else listOf(left, right)
                }
                parts.map { p0 ->
                    var p = p0
                    if (o.mode == ScanMode.WHITEBOARD) p = whiteboard(p)
                    p = when (o.color) { ScanColor.GRAY -> grayscale(p); ScanColor.BW -> blackWhite(p); else -> p }
                    if (o.mode == ScanMode.ID_CARD && o.idWatermark.isNotBlank()) p = watermark(p, o.idWatermark)
                    p
                }
            }
        }
        tess?.recycle()

        // 4. build, size-limit, OCR, name, classify
        val outputs = ArrayList<ScanOutput>()
        processed.forEachIndexed { gi, pages ->
            progress("pdf", gi, processed.size)
            val tmp = File(outDir, "scan_${System.currentTimeMillis()}_$gi.pdf")
            var q = 0.86f; var sc = 1f
            buildPdf(pages, o, tmp, q, sc)
            if (o.targetKb > 0) {
                var tries = 0
                while (tmp.length() > o.targetKb * 1024L && tries < 5) {
                    q = max(0.35f, q - 0.14f); sc *= 0.82f; tries++
                    buildPdf(pages, o, tmp, q, sc)
                }
            }
            var file = tmp
            if (o.ocr) {
                progress("ocr", gi, processed.size)
                val ocrOut = File(outDir, tmp.nameWithoutExtension + "_ocr.pdf")
                try { Ocr.run(ctx, tmp, ocrOut, (0 until pageCount(tmp)).toList(), false) { _, _ -> }; file = ocrOut; tmp.delete() } catch (e: Throwable) { }
            }
            val text = try { PdfOps.load(file).use { d -> (0 until min(d.numberOfPages, 30)).joinToString("\n") { p -> val t = PdfOps.extractPageText(d, p); t.logicalText(t.glyphs) } } } catch (e: Throwable) { "" }
            val name = if (o.smartName) smartName(text, o.mode) else {
                SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date()).let { "Scan_$it" + if (processed.size > 1) "_${gi + 1}" else "" }
            }
            outputs.add(ScanOutput(file, "$name.pdf", classify(text, o.mode), pages.size.let { if (o.mode == ScanMode.ID_CARD) (it + 1) / 2 else it }, text))
        }
        return outputs
    }

    fun pageCount(f: File): Int = try { PdfOps.load(f).use { it.numberOfPages } } catch (e: Throwable) { 0 }

    // ------------------------------------------------------------------
    // Make a scanned form fillable: text fields on blank underline lines
    // ------------------------------------------------------------------

    fun makeFillable(src: File, dst: File): Int {
        val fieldsPerPage = HashMap<Int, List<RectF>>()
        ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                for (pi in 0 until r.pageCount) r.openPage(pi).use { pg ->
                    val sc = 100f / 72f
                    val w = (pg.width * sc).toInt(); val h = (pg.height * sc).toInt()
                    val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); b.eraseColor(Color.WHITE)
                    pg.render(b, null, Matrix().apply { postScale(sc, sc) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h); b.recycle()
                    fun dark(x: Int, y: Int) = y in 0 until h && x in 0 until w && lum(px[y * w + x]) < 110
                    val minLen = (w * 0.10f).toInt()
                    val found = ArrayList<RectF>()
                    var y = 4
                    while (y < h - 4) {
                        var x = 0
                        while (x < w) {
                            if (!dark(x, y)) { x++; continue }
                            var e = x
                            while (e < w && (dark(e, y) || dark(e + 1, y))) e++
                            val len = e - x
                            if (len >= minLen) {
                                // thin line: rows 3px above and below mostly light; area above (field) mostly light
                                var thinOk = 0; var aboveDark = 0; var samples = 0
                                var k = x
                                while (k < e) {
                                    samples++
                                    if (!dark(k, y - 3) && !dark(k, y + 3)) thinOk++
                                    for (dy in 5..14) if (dark(k, y - dy)) { aboveDark++; break }
                                    k += 3
                                }
                                if (thinOk > samples * 0.8 && aboveDark < samples * 0.25) {
                                    val rect = RectF(x / sc, (y - 16 * sc) / sc, e / sc, (y - 1) / sc)
                                    if (found.none { RectF.intersects(it, rect) }) found.add(rect)
                                }
                            }
                            x = e + 1
                        }
                        y++
                    }
                    if (found.isNotEmpty()) fieldsPerPage[pi] = found.take(60)
                }
            }
        }
        var count = 0
        PdfOps.load(src).use { doc ->
            val form = doc.documentCatalog.acroForm ?: PDAcroForm(doc).also { doc.documentCatalog.acroForm = it }
            val dr = form.defaultResources ?: PDResources().also { form.defaultResources = it }
            dr.put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA)
            form.defaultAppearance = "/Helv 0 Tf 0 g"
            val fields = ArrayList(form.fields)
            for ((pi, rects) in fieldsPerPage) {
                val page = doc.getPage(pi); val geo = PageGeo(page)
                val annots = ArrayList(page.annotations)
                rects.forEachIndexed { i, r ->
                    val f = PDTextField(form)
                    f.partialName = "field_p${pi + 1}_${i + 1}"
                    f.defaultAppearance = "/Helv 10 Tf 0 g"
                    val wdg = f.widgets[0]
                    wdg.rectangle = geo.rectToPdf(r)
                    wdg.page = page
                    wdg.isPrinted = true
                    annots.add(wdg); fields.add(f); count++
                }
                page.annotations = annots
            }
            form.fields = fields
            PdfOps.saveTo(doc, dst)
        }
        return count
    }

    // ------------------------------------------------------------------
    // Insert pages of another PDF after a given page
    // ------------------------------------------------------------------

    fun insertAfter(src: File, other: File, after: Int, dst: File) {
        PdfOps.load(src).use { doc ->
            PdfOps.load(other).use { o ->
                var anchor = doc.getPage(after.coerceIn(0, doc.numberOfPages - 1))
                for (i in 0 until o.numberOfPages) {
                    val imported = doc.importPage(o.getPage(i))   // appended at the end
                    doc.removePage(imported)
                    doc.pages.insertAfter(imported, anchor)
                    anchor = imported
                }
                PdfOps.saveTo(doc, dst)
            }
        }
    }

    /** Render pages to JPEG files in [dir] (for "export as images"). */
    fun renderJpegs(src: File, dir: File, base: String, dpi: Int = 150): List<File> {
        val out = ArrayList<File>()
        ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                for (pi in 0 until r.pageCount) r.openPage(pi).use { pg ->
                    val sc = min(dpi / 72f, 4000f / max(pg.width, pg.height))
                    val b = Bitmap.createBitmap((pg.width * sc).toInt(), (pg.height * sc).toInt(), Bitmap.Config.ARGB_8888)
                    b.eraseColor(Color.WHITE)
                    pg.render(b, null, Matrix().apply { postScale(sc, sc) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val f = File(dir, "${base}_p${pi + 1}.jpg"); dir.mkdirs()
                    f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                    b.recycle(); out.add(f)
                }
            }
        }
        return out
    }
}
