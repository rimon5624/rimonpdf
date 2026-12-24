package com.rimon.pdf.pdf

import android.content.Context
import android.graphics.*
import android.net.Uri
import android.os.Build
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.pdmodel.interactive.form.*
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import java.util.Calendar
import java.util.UUID
import kotlin.math.*

data class OutlineEntry(val title: String, val page: Int, val level: Int)
data class FormField(
    val name: String, val type: String, val value: String,
    val options: List<String>, val multiline: Boolean, val readOnly: Boolean, val page: Int
)
data class DocInfo(val title: String, val author: String, val pages: Int, val encrypted: Boolean, val version: Float, val producer: String)

/** Maps display coordinates (points, top-left origin, rotated as shown) <-> PDF user space. */
class PageGeo(page: PDPage) {
    private val box: PDRectangle = page.cropBox
    val llx = box.lowerLeftX; val lly = box.lowerLeftY; val urx = box.upperRightX; val ury = box.upperRightY
    val rot = ((page.rotation % 360) + 360) % 360
    /** displayed height */
    val dispH = if (rot == 90 || rot == 270) box.width else box.height

    fun toPdf(x: Float, y: Float): PointF = when (rot) {
        90 -> PointF(llx + y, lly + x)
        180 -> PointF(urx - x, lly + y)
        270 -> PointF(urx - y, ury - x)
        else -> PointF(llx + x, ury - y)
    }

    fun fromPdf(X: Float, Y: Float): PointF = when (rot) {
        90 -> PointF(Y - lly, X - llx)
        180 -> PointF(urx - X, Y - lly)
        270 -> PointF(ury - Y, urx - X)
        else -> PointF(X - llx, ury - Y)
    }

    fun rectToPdf(r: RectF): PDRectangle {
        val a = toPdf(r.left, r.top); val b = toPdf(r.right, r.bottom)
        val x0 = min(a.x, b.x); val y0 = min(a.y, b.y)
        return PDRectangle(x0, y0, abs(a.x - b.x), abs(a.y - b.y))
    }

    fun rectFromPdf(r: PDRectangle): RectF {
        val a = fromPdf(r.lowerLeftX, r.lowerLeftY); val b = fromPdf(r.upperRightX, r.upperRightY)
        return RectF(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
    }

    /** Matrix mapping display coordinates with y-UP (x, H - y) into PDF space. */
    fun displayUpMatrix(): Matrix = when (rot) {
        90 -> Matrix(0f, 1f, -1f, 0f, llx + dispH, lly)
        180 -> Matrix(-1f, 0f, 0f, -1f, urx, lly + dispH)
        270 -> Matrix(0f, -1f, 1f, 0f, urx - dispH, ury)
        else -> Matrix(1f, 0f, 0f, 1f, llx, lly)
    }
}

object PdfOps {

    @Volatile private var inited = false
    lateinit var appCtx: Context

    fun init(ctx: Context) {
        if (inited) return
        appCtx = ctx.applicationContext
        PDFBoxResourceLoader.init(appCtx)
        inited = true
    }

    fun load(file: File, password: String? = null): PDDocument = PDDocument.load(file, password ?: "", memory(file))

    /** Large files are parsed with a temporary file instead of holding everything in memory. */
    private fun memory(file: File): com.tom_roush.pdfbox.io.MemoryUsageSetting =
        if (file.length() < 24L * 1024 * 1024) com.tom_roush.pdfbox.io.MemoryUsageSetting.setupMainMemoryOnly()
        else com.tom_roush.pdfbox.io.MemoryUsageSetting.setupMixed(48L * 1024 * 1024).setTempDir(File(appCtx.cacheDir, "pdfbox_tmp").apply { mkdirs() })

    fun saveTo(doc: PDDocument, dst: File) {
        if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
        dst.parentFile?.mkdirs()
        doc.save(dst)
    }

    private inline fun edit(src: File, dst: File, block: (PDDocument) -> Unit) {
        load(src).use { doc -> block(doc); saveTo(doc, dst) }
    }

    // ------------------------------------------------------------------
    // Fonts / text
    // ------------------------------------------------------------------

    class Fonts(doc: PDDocument) {
        val regular: PDFont = PDType0Font.load(doc, appCtx.assets.open("fonts/DejaVuSans.ttf"))
        val bold: PDFont = PDType0Font.load(doc, appCtx.assets.open("fonts/DejaVuSans-Bold.ttf"))
        private val ok = HashMap<Char, Boolean>()
        fun sanitize(f: PDFont, s: String): String {
            val sb = StringBuilder()
            for (c in s) {
                val good = ok.getOrPut(c) { try { f.encode(c.toString()); true } catch (e: Exception) { false } }
                sb.append(if (good) c else if (c.isWhitespace()) ' ' else '?')
            }
            return sb.toString()
        }
        fun width(f: PDFont, s: String, size: Float): Float = try { f.getStringWidth(sanitize(f, s)) / 1000f * size } catch (e: Exception) { s.length * size * 0.5f }
    }

    fun toVisual(line: String): Pair<String, Boolean> {
        return try {
            val bidi = android.icu.text.Bidi()
            bidi.setPara(line, android.icu.text.Bidi.LEVEL_DEFAULT_LTR, null)
            val rtl = (bidi.paraLevel.toInt() and 1) == 1
            bidi.writeReordered(android.icu.text.Bidi.DO_MIRRORING.toInt()) to rtl
        } catch (e: Throwable) { line to false }
    }

    fun wrap(fonts: Fonts, f: PDFont, text: String, size: Float, maxW: Float): List<String> {
        val out = ArrayList<String>()
        for (para in text.split('\n')) {
            if (para.isEmpty()) { out.add(""); continue }
            var cur = ""
            for (word in para.split(' ')) {
                val cand = if (cur.isEmpty()) word else "$cur $word"
                if (fonts.width(f, cand, size) <= maxW || cur.isEmpty()) cur = cand
                else { out.add(cur); cur = word }
            }
            out.add(cur)
        }
        return out
    }

    // ------------------------------------------------------------------
    // Content stream helpers (display coordinates, y-down; converted inside)
    // ------------------------------------------------------------------

    class Pen(val cs: PDPageContentStream, val h: Float) {
        fun Y(y: Float) = h - y
        fun move(x: Float, y: Float) = cs.moveTo(x, Y(y))
        fun line(x: Float, y: Float) = cs.lineTo(x, Y(y))
        fun curve(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) = cs.curveTo(x1, Y(y1), x2, Y(y2), x3, Y(y3))
        fun rect(r: RectF) = cs.addRect(r.left, Y(r.bottom), r.width(), r.height())
        fun ellipse(r: RectF) {
            val k = 0.5523f
            val cx = r.centerX(); val cy = r.centerY(); val rx = r.width() / 2; val ry = r.height() / 2
            move(cx + rx, cy)
            curve(cx + rx, cy + ry * k, cx + rx * k, cy + ry, cx, cy + ry)
            curve(cx - rx * k, cy + ry, cx - rx, cy + ry * k, cx - rx, cy)
            curve(cx - rx, cy - ry * k, cx - rx * k, cy - ry, cx, cy - ry)
            curve(cx + rx * k, cy - ry, cx + rx, cy - ry * k, cx + rx, cy)
            cs.closePath()
        }
        fun roundRect(r: RectF, rad: Float) {
            val k = 0.5523f * rad
            move(r.left + rad, r.top); line(r.right - rad, r.top)
            curve(r.right - rad + k, r.top, r.right, r.top + rad - k, r.right, r.top + rad)
            line(r.right, r.bottom - rad)
            curve(r.right, r.bottom - rad + k, r.right - rad + k, r.bottom, r.right - rad, r.bottom)
            line(r.left + rad, r.bottom)
            curve(r.left + rad - k, r.bottom, r.left, r.bottom - rad + k, r.left, r.bottom - rad)
            line(r.left, r.top + rad)
            curve(r.left, r.top + rad - k, r.left + rad - k, r.top, r.left + rad, r.top)
            cs.closePath()
        }
        fun smooth(pts: List<PointF>) {
            if (pts.isEmpty()) return
            move(pts[0].x, pts[0].y)
            if (pts.size < 3) { pts.drop(1).forEach { line(it.x, it.y) }; return }
            var cx = pts[0].x; var cy = pts[0].y
            for (i in 1 until pts.size - 1) {
                val a = pts[i]; val b = pts[i + 1]
                val ex = (a.x + b.x) / 2; val ey = (a.y + b.y) / 2
                curve(cx + 2f / 3f * (a.x - cx), cy + 2f / 3f * (a.y - cy), ex + 2f / 3f * (a.x - ex), ey + 2f / 3f * (a.y - ey), ex, ey)
                cx = ex; cy = ey
            }
            val l = pts.last(); line(l.x, l.y)
        }
        fun text(fonts: Fonts, f: PDFont, s: String, x: Float, baseline: Float, size: Float) {
            val clean = fonts.sanitize(f, s)
            if (clean.isBlank()) return
            cs.beginText(); cs.setFont(f, size); cs.newLineAtOffset(x, Y(baseline)); cs.showText(clean); cs.endText()
        }
    }

    fun rgb(c: Int) = floatArrayOf(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)
    private fun pdColor(c: Int) = PDColor(rgb(c), PDDeviceRGB.INSTANCE)
    fun PDPageContentStream.stroke(c: Int) { val f = rgb(c); setStrokingColor(f[0], f[1], f[2]) }
    fun PDPageContentStream.fillC(c: Int) { val f = rgb(c); setNonStrokingColor(f[0], f[1], f[2]) }

    fun alphaState(op: Float, multiply: Boolean): PDExtendedGraphicsState {
        val gs = PDExtendedGraphicsState()
        gs.setStrokingAlphaConstant(op)
        gs.setNonStrokingAlphaConstant(op)
        if (multiply) gs.cosObject.setItem(COSName.BM, COSName.getPDFName("Multiply"))
        return gs
    }

    private fun newMarkup(subtype: String): PDAnnotationMarkup {
        val d = COSDictionary()
        d.setItem(COSName.TYPE, COSName.ANNOT)
        d.setName(COSName.SUBTYPE, subtype)
        return PDAnnotationMarkup(d)
    }

    private fun floats(vararg v: Float): COSArray { val a = COSArray(); v.forEach { a.add(COSFloat(it)) }; return a }

    /**
     * Create an annotation whose appearance is drawn in display coordinates.
     * [dispRect] is the display-space bounds (the annotation's Rect).
     */
    private fun buildAppearance(doc: PDDocument, geo: PageGeo, dispRect: RectF, draw: (Pen) -> Unit): Pair<PDRectangle, PDAppearanceDictionary> {
        val pdfRect = geo.rectToPdf(dispRect)
        val ap = PDAppearanceStream(doc)
        ap.setBBox(pdfRect)
        ap.setResources(PDResources())
        PDPageContentStream(doc, ap).use { cs ->
            cs.transform(geo.displayUpMatrix())
            draw(Pen(cs, geo.dispH))
        }
        val dict = PDAppearanceDictionary()
        dict.setNormalAppearance(ap)
        return pdfRect to dict
    }

    private fun stamp(a: PDAnnotationMarkup, page: PDPage, color: Int?, contents: String?) {
        a.setPage(page)
        color?.let { a.color = pdColor(it) }
        contents?.let { a.contents = it }
        a.isPrinted = true
        a.annotationName = UUID.randomUUID().toString()
        a.titlePopup = "RimonPDF"
        a.creationDate = Calendar.getInstance()
        a.setModifiedDate(Calendar.getInstance())
    }

    private fun border(a: PDAnnotation, w: Float) {
        val bs = COSDictionary(); bs.setItem(COSName.TYPE, COSName.getPDFName("Border")); bs.setFloat(COSName.W, w)
        a.cosObject.setItem(COSName.BS, bs)
    }

    // ------------------------------------------------------------------
    // Write in-app annotations into the file
    // ------------------------------------------------------------------

    fun applyAnnots(src: File, dst: File, annots: List<Annot>) = edit(src, dst) { doc ->
        val fonts by lazy { Fonts(doc) }
        val byPage = annots.groupBy { it.page }
        for ((pi, list) in byPage) {
            if (pi < 0 || pi >= doc.numberOfPages) continue
            val page = doc.getPage(pi)
            val geo = PageGeo(page)
            val pageAnnots = ArrayList(page.annotations)
            for (an in list) {
                val made = try { makeAnnot(doc, page, geo, an) { fonts } } catch (e: Exception) { e.printStackTrace(); null }
                if (made != null) pageAnnots.add(made)
            }
            page.annotations = pageAnnots
        }
    }

    private fun makeAnnot(doc: PDDocument, page: PDPage, geo: PageGeo, an: Annot, fonts: () -> Fonts): PDAnnotation? {
        when (an) {
            is Annot.Ink -> {
                val b = an.bounds()
                val a = newMarkup("Ink")
                stamp(a, page, an.color, null)
                val inkList = COSArray()
                an.strokes.forEach { s ->
                    val arr = COSArray()
                    s.forEach { p -> val q = geo.toPdf(p.x, p.y); arr.add(COSFloat(q.x)); arr.add(COSFloat(q.y)) }
                    inkList.add(arr)
                }
                a.cosObject.setItem(COSName.getPDFName("InkList"), inkList)
                border(a, an.width)
                a.constantOpacity = an.opacity
                val (r, ap) = buildAppearance(doc, geo, b) { pen ->
                    if (an.opacity < 1f) pen.cs.setGraphicsStateParameters(alphaState(an.opacity, an.opacity < 0.6f))
                    pen.cs.stroke(an.color); pen.cs.setLineWidth(an.width)
                    pen.cs.setLineCapStyle(1); pen.cs.setLineJoinStyle(1)
                    an.strokes.forEachIndexed { si, st ->
                        val ps = an.pressures?.getOrNull(si)
                        if (ps == null || ps.size != st.size || st.size < 2) { pen.smooth(st); pen.cs.stroke() }
                        else for (i in 1 until st.size) {
                            pen.cs.setLineWidth(AnnotPainter.pressureWidth(an.width, (ps[i - 1] + ps[i]) / 2f))
                            pen.move(st[i - 1].x, st[i - 1].y); pen.line(st[i].x, st[i].y); pen.cs.stroke()
                        }
                    }
                }
                a.rectangle = r; a.appearance = ap
                return a
            }
            is Annot.Markup -> {
                val sub = when (an.type) { MarkupType.HIGHLIGHT -> "Highlight"; MarkupType.UNDERLINE -> "Underline"; MarkupType.STRIKEOUT -> "StrikeOut"; MarkupType.SQUIGGLY -> "Squiggly" }
                val a = newMarkup(sub)
                stamp(a, page, an.color, an.text.ifEmpty { null })
                val quads = COSArray()
                an.rects.forEach { r ->
                    val ul = geo.toPdf(r.left, r.top); val ur = geo.toPdf(r.right, r.top)
                    val ll = geo.toPdf(r.left, r.bottom); val lr = geo.toPdf(r.right, r.bottom)
                    listOf(ul, ur, ll, lr).forEach { q -> quads.add(COSFloat(q.x)); quads.add(COSFloat(q.y)) }
                }
                a.cosObject.setItem(COSName.getPDFName("QuadPoints"), quads)
                val b = an.bounds().apply { inset(-2f, -2f) }
                val (r, ap) = buildAppearance(doc, geo, b) { pen ->
                    when (an.type) {
                        MarkupType.HIGHLIGHT -> {
                            pen.cs.setGraphicsStateParameters(alphaState(0.45f, true))
                            pen.cs.fillC(an.color); an.rects.forEach { pen.rect(it) }; pen.cs.fill()
                        }
                        MarkupType.UNDERLINE, MarkupType.STRIKEOUT -> {
                            pen.cs.stroke(an.color)
                            an.rects.forEach { rr ->
                                val w = max(0.8f, rr.height() * 0.07f); pen.cs.setLineWidth(w)
                                val y = if (an.type == MarkupType.UNDERLINE) rr.bottom - w else rr.centerY()
                                pen.move(rr.left, y); pen.line(rr.right, y); pen.cs.stroke()
                            }
                        }
                        MarkupType.SQUIGGLY -> {
                            pen.cs.stroke(an.color)
                            an.rects.forEach { rr ->
                                val amp = max(0.8f, rr.height() * 0.07f); pen.cs.setLineWidth(amp * 0.9f)
                                val y = rr.bottom - amp; var x = rr.left; var up = true
                                pen.move(x, y)
                                while (x < rr.right) { val nx = min(rr.right, x + amp * 2.5f); pen.line(nx, if (up) y - amp else y + amp); x = nx; up = !up }
                                pen.cs.stroke()
                            }
                        }
                    }
                }
                a.rectangle = r; a.appearance = ap
                return a
            }
            is Annot.Shape -> {
                val sub = when (an.type) { ShapeType.RECT -> "Square"; ShapeType.ELLIPSE -> "Circle"; else -> "Line" }
                val a = newMarkup(sub)
                stamp(a, page, an.color, null)
                border(a, an.width)
                a.constantOpacity = an.opacity
                val l = min(an.start.x, an.end.x); val t = min(an.start.y, an.end.y)
                val rr = RectF(l, t, max(an.start.x, an.end.x), max(an.start.y, an.end.y))
                if (an.type == ShapeType.LINE || an.type == ShapeType.ARROW) {
                    val p0 = geo.toPdf(an.start.x, an.start.y); val p1 = geo.toPdf(an.end.x, an.end.y)
                    a.cosObject.setItem(COSName.L, floats(p0.x, p0.y, p1.x, p1.y))
                    if (an.type == ShapeType.ARROW) {
                        val le = COSArray(); le.add(COSName.getPDFName("None")); le.add(COSName.getPDFName("OpenArrow"))
                        a.cosObject.setItem(COSName.getPDFName("LE"), le)
                    }
                }
                an.fillColor?.let { fc -> a.cosObject.setItem(COSName.IC, floats(*rgb(fc))) }
                val (r, ap) = buildAppearance(doc, geo, an.bounds()) { pen ->
                    if (an.opacity < 1f) pen.cs.setGraphicsStateParameters(alphaState(an.opacity, false))
                    pen.cs.stroke(an.color); pen.cs.setLineWidth(an.width)
                    pen.cs.setLineCapStyle(1); pen.cs.setLineJoinStyle(1)
                    val fill = an.fillColor
                    when (an.type) {
                        ShapeType.RECT -> { pen.rect(rr); if (fill != null) { pen.cs.fillC(fill); pen.cs.fillAndStroke() } else pen.cs.stroke() }
                        ShapeType.ELLIPSE -> { pen.ellipse(rr); if (fill != null) { pen.cs.fillC(fill); pen.cs.fillAndStroke() } else pen.cs.stroke() }
                        ShapeType.LINE -> { pen.move(an.start.x, an.start.y); pen.line(an.end.x, an.end.y); pen.cs.stroke() }
                        ShapeType.ARROW -> {
                            pen.move(an.start.x, an.start.y); pen.line(an.end.x, an.end.y)
                            val (h1, h2) = AnnotPainter.arrowHead(an.start, an.end, an.width)
                            pen.move(h1.x, h1.y); pen.line(an.end.x, an.end.y); pen.line(h2.x, h2.y)
                            pen.cs.stroke()
                        }
                    }
                }
                a.rectangle = r; a.appearance = ap
                return a
            }
            is Annot.FreeText -> {
                val f = fonts()
                val font = if (an.bold) f.bold else f.regular
                val a = newMarkup("FreeText")
                stamp(a, page, null, an.text)
                val c = rgb(an.color)
                a.cosObject.setString(COSName.DA, "/Helv ${an.fontSize} Tf ${c[0]} ${c[1]} ${c[2]} rg")
                border(a, 0f)
                val lines = wrap(f, font, an.text, an.fontSize, an.rect.width())
                val lh = an.fontSize * 1.25f
                val rect = RectF(an.rect.left, an.rect.top, an.rect.right, max(an.rect.bottom, an.rect.top + lines.size * lh + 4f))
                val (r, ap) = buildAppearance(doc, geo, rect) { pen ->
                    pen.cs.fillC(an.color)
                    lines.forEachIndexed { i, ln ->
                        val (vis, rtl) = toVisual(ln)
                        val w = f.width(font, vis, an.fontSize)
                        val x = if (rtl) rect.right - w else rect.left
                        pen.text(f, font, vis, x, rect.top + an.fontSize * 0.95f + i * lh, an.fontSize)
                    }
                }
                a.rectangle = r; a.appearance = ap
                return a
            }
            is Annot.Note -> {
                val a = newMarkup("Text")
                stamp(a, page, an.color, an.text)
                a.cosObject.setName(COSName.NAME, "Comment")
                val b = an.bounds()
                val (r, ap) = buildAppearance(doc, geo, b) { pen ->
                    val x = b.left; val y = b.top; val s = 22f
                    pen.cs.fillC(an.color)
                    pen.roundRect(RectF(x, y, x + s, y + s * 0.82f), 3f); pen.cs.fill()
                    pen.move(x + 5f, y + s * 0.8f); pen.line(x + 5f, y + s); pen.line(x + 10f, y + s * 0.8f); pen.cs.closePath(); pen.cs.fill()
                    pen.cs.stroke(Color.WHITE); pen.cs.setLineWidth(1.4f)
                    for (k in 0..2) { pen.move(x + 4f, y + 5f + k * 4.2f); pen.line(x + s - 4f, y + 5f + k * 4.2f); pen.cs.stroke() }
                }
                a.rectangle = r; a.appearance = ap
                return a
            }
            is Annot.Image -> {
                // JPEG files go in as they are (no re-encoding); PNG (signatures, edited pictures) losslessly
                val img: PDImageXObject = try { val fi = File(an.imagePath); if (fi.name.endsWith(".jpg")) Img.embedFile(doc, fi) else PDImageXObject.createFromFileByExtension(fi, doc) } catch (e: Throwable) {
                    val bmp = Img.decodeForDisplay(an.imagePath, 4096) ?: return null
                    LosslessFactory.createFromImage(doc, bmp)
                }
                val a = newMarkup("Stamp")
                stamp(a, page, null, if (an.isSignature) "Signature" else "Image")
                a.cosObject.setName(COSName.NAME, if (an.isSignature) "SignHere" else "Image")
                val rect = an.rect
                val (r, ap) = buildAppearance(doc, geo, rect) { pen ->
                    pen.cs.drawImage(img, rect.left, pen.Y(rect.bottom), rect.width(), rect.height())
                }
                a.rectangle = r; a.appearance = ap
                return a
            }
            is Annot.Stamp -> {
                val f = fonts()
                val a = newMarkup("Stamp")
                stamp(a, page, an.color, an.text)
                val rect = an.rect
                val (r, ap) = buildAppearance(doc, geo, rect) { pen ->
                    val sw = max(1.5f, rect.height() * 0.07f)
                    pen.cs.stroke(an.color); pen.cs.setLineWidth(sw)
                    val inner = RectF(rect); inner.inset(sw / 2, sw / 2)
                    pen.roundRect(inner, rect.height() * 0.18f); pen.cs.stroke()
                    var size = rect.height() * 0.5f
                    val (vis, _) = toVisual(an.text)
                    var w = f.width(f.bold, vis, size)
                    if (w > rect.width() * 0.88f) { size *= rect.width() * 0.88f / w; w = f.width(f.bold, vis, size) }
                    pen.cs.fillC(an.color)
                    pen.text(f, f.bold, vis, rect.centerX() - w / 2, rect.centerY() + size * 0.36f, size)
                }
                a.rectangle = r; a.appearance = ap
                return a
            }
            is Annot.Replace -> {
                val f = fonts()
                val font = if (an.bold) f.bold else f.regular
                val a = newMarkup("FreeText")
                stamp(a, page, null, an.text)
                val c = rgb(an.color)
                a.cosObject.setString(COSName.DA, "/Helv ${an.fontSize} Tf ${c[0]} ${c[1]} ${c[2]} rg")
                border(a, 0f)
                val lines = wrap(f, font, an.text, an.fontSize, max(an.cover.width(), 20f))
                val lh = an.fontSize * 1.2f
                val rect = RectF(an.cover.left, an.cover.top, an.cover.right, max(an.cover.bottom, an.cover.top + lines.size * lh))
                val (r, ap) = buildAppearance(doc, geo, rect) { pen ->
                    pen.cs.fillC(Color.WHITE); pen.rect(an.cover); pen.cs.fill()
                    pen.cs.fillC(an.color)
                    lines.forEachIndexed { i, ln ->
                        val (vis, rtl) = toVisual(ln)
                        val w = f.width(font, vis, an.fontSize)
                        val x = if (rtl) rect.right - w else rect.left
                        pen.text(f, font, vis, x, rect.top + an.fontSize * 0.9f + i * lh, an.fontSize)
                    }
                }
                a.rectangle = r; a.appearance = ap
                return a
            }
            is Annot.Redact -> return null   // applied separately (applyRedactions)
            is Annot.Measure -> {
                val f = fonts()
                val sub = if (an.closed) "Polygon" else if (an.points.size == 2) "Line" else "PolyLine"
                val a = newMarkup(sub)
                stamp(a, page, an.color, an.label)
                border(a, an.width)
                val pdfPts = an.points.map { geo.toPdf(it.x, it.y) }
                if (sub == "Line") a.cosObject.setItem(COSName.L, floats(pdfPts[0].x, pdfPts[0].y, pdfPts[1].x, pdfPts[1].y))
                else a.cosObject.setItem(COSName.getPDFName("Vertices"), floats(*pdfPts.flatMap { listOf(it.x, it.y) }.toFloatArray()))
                a.cosObject.setString(COSName.getPDFName("IT"), if (an.closed) "PolygonDimension" else "LineDimension")
                val b = an.bounds().apply { inset(-30f, -12f) }
                val (r, ap) = buildAppearance(doc, geo, b) { pen ->
                    val pts = an.points
                    pen.cs.stroke(an.color); pen.cs.setLineWidth(an.width); pen.cs.setLineCapStyle(1); pen.cs.setLineJoinStyle(1)
                    if (an.closed) {
                        pen.cs.saveGraphicsState()
                        pen.cs.setGraphicsStateParameters(alphaState(0.18f, false))
                        pen.cs.fillC(an.color)
                        pen.move(pts[0].x, pts[0].y); pts.drop(1).forEach { pen.line(it.x, it.y) }; pen.cs.closePath(); pen.cs.fill()
                        pen.cs.restoreGraphicsState()
                        pen.cs.stroke(an.color); pen.cs.setLineWidth(an.width)
                    }
                    pen.move(pts[0].x, pts[0].y); pts.drop(1).forEach { pen.line(it.x, it.y) }
                    if (an.closed) pen.cs.closePath()
                    pen.cs.stroke()
                    if (!an.closed && pts.size >= 2) {
                        for ((e, o) in listOf(pts.first() to pts[1], pts.last() to pts[pts.size - 2])) {
                            val ang = atan2(o.y - e.y, o.x - e.x) + (Math.PI / 2).toFloat()
                            pen.move(e.x - 6f * cos(ang), e.y - 6f * sin(ang)); pen.line(e.x + 6f * cos(ang), e.y + 6f * sin(ang)); pen.cs.stroke()
                        }
                    }
                    if (an.label.isNotEmpty()) {
                        val lp = an.labelPoint(); val size = 9f
                        val tw = f.width(f.bold, an.label, size)
                        val bg = RectF(lp.x - tw / 2 - 4f, lp.y - 15f, lp.x + tw / 2 + 4f, lp.y - 2f)
                        pen.cs.fillC(an.color); pen.roundRect(bg, 4f); pen.cs.fill()
                        pen.cs.fillC(Color.WHITE)
                        pen.text(f, f.bold, an.label, bg.left + 4f, bg.bottom - 3.5f, size)
                    }
                }
                a.rectangle = r; a.appearance = ap
                return a
            }
        }
        return null
    }

    // ------------------------------------------------------------------
    // Existing annotations
    // ------------------------------------------------------------------

    fun readExisting(file: File): List<ExistingAnnot> = load(file).use { readExisting(it) }

    fun readExisting(doc: PDDocument): List<ExistingAnnot> {
        val out = ArrayList<ExistingAnnot>()
        for (pi in 0 until doc.numberOfPages) {
            val page = doc.getPage(pi); val geo = PageGeo(page)
            val list = try { page.annotations } catch (e: Exception) { emptyList<PDAnnotation>() }
            list.forEachIndexed { i, a ->
                val r = a.rectangle ?: return@forEachIndexed
                val sub = a.subtype ?: ""
                if (a.isHidden) return@forEachIndexed
                val fname = if (sub == "Widget") {
                    a.cosObject.getString(COSName.T) ?: (a.cosObject.getDictionaryObject(COSName.PARENT) as? COSDictionary)?.getString(COSName.T)
                } else null
                out.add(ExistingAnnot(pi, i, sub, geo.rectFromPdf(r), a.contents ?: "", fname))
            }
        }
        return out
    }

    fun deleteExisting(src: File, dst: File, items: List<ExistingAnnot>) = edit(src, dst) { doc ->
        items.groupBy { it.page }.forEach { (pi, list) ->
            val page = doc.getPage(pi)
            val annots = ArrayList(page.annotations)
            val removeIdx = list.map { it.indexOnPage }.toSet()
            val removed = annots.filterIndexed { i, _ -> i in removeIdx }.map { it.cosObject as Any }.toSet()
            val keep = annots.filterIndexed { i, a ->
                if (i in removeIdx) false
                else if (a.subtype == "Popup") {
                    val parent = a.cosObject.getDictionaryObject(COSName.PARENT)
                    parent == null || !removed.contains(parent as Any)
                } else true
            }
            page.annotations = keep
            PdfPurge.removeWidgets(doc, annots.filterIndexed { i, a -> i in removeIdx && a.subtype == "Widget" }.map { it.cosObject })
        }
    }

    fun updateExistingContents(src: File, dst: File, item: ExistingAnnot, text: String) = edit(src, dst) { doc ->
        val a = doc.getPage(item.page).annotations.getOrNull(item.indexOnPage) ?: return@edit
        a.contents = text
    }

    // ------------------------------------------------------------------
    // Text
    // ------------------------------------------------------------------

    private class GlyphStripper : PDFTextStripper() {
        val list = ArrayList<TextPosition>()
        override fun processTextPosition(text: TextPosition) { list.add(text) }
    }

    fun extractPageText(doc: PDDocument, pageIndex: Int): PageText {
        val st = GlyphStripper()
        st.startPage = pageIndex + 1; st.endPage = pageIndex + 1
        st.sortByPosition = false
        try { st.getText(doc) } catch (e: Exception) { }
        data class G(val ch: String, val x: Float, val y: Float, val w: Float, val fs: Float, val h: Float)
        val gs = st.list.mapNotNull { tp ->
            val u = tp.unicode ?: return@mapNotNull null
            if (u.isEmpty()) return@mapNotNull null
            val fs = abs(tp.fontSizeInPt).let { if (it < 1f) max(abs(tp.heightDir), 6f) else it }
            G(u, tp.x, tp.y, max(tp.width, 0.5f), fs, tp.heightDir)
        }
        // group into lines by baseline
        val sorted = gs.sortedWith(compareBy({ it.y }, { it.x }))
        val lines = ArrayList<MutableList<G>>()
        for (g in sorted) {
            val last = lines.lastOrNull()
            if (last != null && abs(last[0].y - g.y) < max(2f, min(last[0].fs, g.fs) * 0.5f)) last.add(g)
            else lines.add(mutableListOf(g))
        }
        val out = ArrayList<Glyph>()
        lines.forEachIndexed { li, line ->
            line.sortBy { it.x }
            var prev: G? = null
            for (g in line) {
                val p = prev
                if (p != null && p.ch == g.ch && abs(p.x - g.x) < 0.8f) continue // fake-bold duplicates
                val top = g.y - max(g.h * 1.15f, g.fs * 0.78f)
                out.add(Glyph(g.ch, RectF(g.x, top, g.x + g.w, g.y + g.fs * 0.22f), li))
                prev = g
            }
        }
        return PageText(out)
    }

    // ------------------------------------------------------------------
    // Outline, info
    // ------------------------------------------------------------------

    fun outline(file: File): List<OutlineEntry> = load(file).use { outline(it) }

    fun outline(doc: PDDocument): List<OutlineEntry> {
        val out = ArrayList<OutlineEntry>()
        val root = doc.documentCatalog.documentOutline ?: return out
        val index = HashMap<COSDictionary, Int>()          // indexOf() per bookmark is very slow in long books
        doc.pages.forEachIndexed { i, p -> index[p.cosObject] = i }
        fun walk(node: PDOutlineNode, level: Int) {
            for (item: PDOutlineItem in node.children()) {
                if (out.size > 3000) return
                val pg = try { item.findDestinationPage(doc)?.let { index[it.cosObject] } ?: -1 } catch (e: Exception) { -1 }
                out.add(OutlineEntry(item.title ?: "", pg, level))
                walk(item, level + 1)
            }
        }
        try { walk(root, 0) } catch (e: Exception) { }
        return out
    }

    fun info(file: File, encrypted: Boolean): DocInfo = load(file).use { doc ->
        val i = doc.documentInformation
        DocInfo(i.title ?: "", i.author ?: "", doc.numberOfPages, encrypted, doc.version, i.producer ?: "")
    }

    // ------------------------------------------------------------------
    // Pages
    // ------------------------------------------------------------------

    fun rotatePages(src: File, dst: File, pages: Collection<Int>, deg: Int) = edit(src, dst) { doc ->
        pages.forEach { i -> val p = doc.getPage(i); p.rotation = (((p.rotation + deg) % 360) + 360) % 360 }
    }

    fun deletePages(src: File, dst: File, pages: Collection<Int>) = edit(src, dst) { doc ->
        if (pages.toSet().size < doc.numberOfPages) PdfPurge.remove(doc, pages)
    }

    fun movePage(src: File, dst: File, from: Int, to: Int) = edit(src, dst) { doc ->
        val p = doc.getPage(from)
        doc.removePage(from)
        val t = to.coerceIn(0, doc.numberOfPages)
        if (t >= doc.numberOfPages) doc.addPage(p) else doc.pages.insertBefore(p, doc.getPage(t))
    }

    fun duplicatePages(src: File, dst: File, pages: Collection<Int>) = edit(src, dst) { doc ->
        pages.sortedDescending().forEach { i ->
            val orig = doc.getPage(i)
            val d = COSDictionary(orig.cosObject)
            d.removeItem(COSName.ANNOTS); d.removeItem(COSName.PARENT)
            doc.pages.insertAfter(PDPage(d), orig)
        }
    }

    fun insertBlank(src: File, dst: File, after: Int) = edit(src, dst) { doc ->
        val ref = doc.getPage(after.coerceIn(0, doc.numberOfPages - 1))
        val box = ref.mediaBox
        val np = PDPage(PDRectangle(box.width, box.height))
        np.rotation = ref.rotation
        doc.pages.insertAfter(np, ref)
    }

    fun extractPages(src: File, dst: File, pages: List<Int>) = edit(src, dst) { doc ->
        // delete the others (with their content) instead of importing pages: imported links can drag whole other pages along
        val keep = pages.toSet()
        PdfPurge.remove(doc, (0 until doc.numberOfPages).filter { it !in keep })
        for (k in listOf("Outlines", "Names", "Dests", "OpenAction")) doc.documentCatalog.cosObject.removeItem(COSName.getPDFName(k))
    }

    fun merge(files: List<File>, dst: File) {
        val docs = files.map { load(it) }
        try {
            val out = PDDocument()
            val m = PDFMergerUtility()
            docs.forEach { d -> if (d.isEncrypted) d.isAllSecurityToBeRemoved = true; m.appendDocument(out, d) }
            dst.parentFile?.mkdirs(); out.save(dst); out.close()
        } finally { docs.forEach { it.close() } }
    }

    fun appendFile(src: File, other: File, dst: File) = merge(listOf(src, other), dst)

    // ------------------------------------------------------------------
    // Security
    // ------------------------------------------------------------------

    /** Returns null when no password is needed, else throws InvalidPasswordException for wrong one. */
    fun decryptTo(src: File, password: String, dst: File) {
        PDDocument.load(src, password).use { doc ->
            doc.isAllSecurityToBeRemoved = true
            doc.save(dst)
        }
    }

    fun protect(src: File, dst: File, userPw: String, ownerPw: String) {
        load(src).use { doc ->
            val ap = AccessPermission()
            val pol = StandardProtectionPolicy(ownerPw.ifEmpty { userPw }, userPw, ap)
            pol.encryptionKeyLength = 256     // AES-256
            pol.isPreferAES = true
            doc.protect(pol)
            doc.save(dst)
        }
    }

    // ------------------------------------------------------------------
    // Compress
    // ------------------------------------------------------------------

    fun compress(src: File, dst: File, quality: Float, maxDim: Int) = edit(src, dst) { doc ->
        for (page in doc.pages) {
            val res = page.resources ?: continue
            for (name in res.xObjectNames.toList()) {
                try {
                    val xo = res.getXObject(name)
                    if (xo is PDImageXObject) {
                        if (xo.cosObject.containsKey(COSName.SMASK) || xo.cosObject.containsKey(COSName.MASK) || xo.isStencil) continue
                        if (xo.width * xo.height < 160_000) continue
                        val bmp = xo.image ?: continue
                        val sc = min(1f, maxDim.toFloat() / max(bmp.width, bmp.height))
                        val scaled = if (sc < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * sc).toInt(), (bmp.height * sc).toInt(), true) else bmp
                        val rgbBmp = if (scaled.config != Bitmap.Config.ARGB_8888) scaled.copy(Bitmap.Config.ARGB_8888, false) else scaled
                        res.put(name, JPEGFactory.createFromImage(doc, rgbBmp, quality))
                    } else if (xo is PDFormXObject) {
                        // nested forms left untouched
                    }
                } catch (e: Throwable) { }
            }
        }
    }

    // ------------------------------------------------------------------
    // Images -> PDF
    // ------------------------------------------------------------------

    fun decodeImage(ctx: Context, uri: Uri, maxDim: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            val srcI = android.graphics.ImageDecoder.createSource(ctx.contentResolver, uri)
            android.graphics.ImageDecoder.decodeBitmap(srcI) { dec, info, _ ->
                val s = min(1f, maxDim.toFloat() / max(info.size.width, info.size.height))
                dec.setTargetSize(max(1, (info.size.width * s).toInt()), max(1, (info.size.height * s).toInt()))
                dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            var sample = 1
            while (max(o.outWidth, o.outHeight) / sample > maxDim * 2) sample *= 2
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        }
    } catch (e: Throwable) { null }

    /** Edited pictures → PDF: unchanged pictures go in like [imagesToPdf]; edited ones are rendered one at a time. */
    fun imagesToPdfEdited(ctx: Context, pages: List<ScanPage>, dst: File, q: ImgQuality) {
        val o = ScanOptions(quality = q)
        val tmpDir = File(dst.parentFile, "pdfbox_tmp").apply { mkdirs() }
        PDDocument(com.tom_roush.pdfbox.io.MemoryUsageSetting.setupMixed(24L * 1024 * 1024).setTempDir(tmpDir)).use { doc ->
            for (p in pages) {
                val untouched = p.edit.noPixelChanges() && (p.edit.filter == PageFilter.ORIGINAL || p.edit.filter == PageFilter.AUTO)
                val img = try {
                    if (untouched) Img.embedUri(doc, ctx, p.src, q)
                    else ScanPipeline.editedBitmap(ctx, p, o, q.maxDim)?.let { b ->
                        try { Img.embedBitmap(doc, b, q, lossless = p.edit.filter == PageFilter.BW) } finally { b.recycle() }
                    }
                } catch (e: OutOfMemoryError) { System.gc(); null } ?: continue
                val iw = img.width.toFloat(); val ih = img.height.toFloat()
                val landscape = iw > ih
                val pw = if (landscape) 842f else 595f; val ph = if (landscape) 595f else 842f
                val page = PDPage(PDRectangle(pw, ph)); doc.addPage(page)
                val m = 18f
                val sc = min((pw - 2 * m) / iw, (ph - 2 * m) / ih)
                val w = iw * sc; val h = ih * sc
                PDPageContentStream(doc, page).use { cs -> cs.drawImage(img, (pw - w) / 2, (ph - h) / 2, w, h) }
            }
            if (doc.numberOfPages == 0) throw java.io.IOException("no pages")
            dst.parentFile?.mkdirs(); doc.save(dst)
        }
        tmpDir.deleteRecursively()
    }

    /** Pictures → PDF. The quality setting decides the resolution; "lossless" puts untouched JPEGs in byte-for-byte. */
    fun imagesToPdf(ctx: Context, uris: List<Uri>, dst: File, q: ImgQuality = ImgQuality.NORMAL) {
        val tmpDir = File(dst.parentFile, "pdfbox_tmp").apply { mkdirs() }
        PDDocument(com.tom_roush.pdfbox.io.MemoryUsageSetting.setupMixed(24L * 1024 * 1024).setTempDir(tmpDir)).use { doc ->
            for (u in uris) {
                val img = try { Img.embedUri(doc, ctx, u, q) } catch (e: OutOfMemoryError) { System.gc(); null } ?: continue
                val iw = img.width.toFloat(); val ih = img.height.toFloat()
                val landscape = iw > ih
                val pw = if (landscape) 842f else 595f; val ph = if (landscape) 595f else 842f
                val page = PDPage(PDRectangle(pw, ph)); doc.addPage(page)
                val m = 18f
                val sc = min((pw - 2 * m) / iw, (ph - 2 * m) / ih)
                val w = iw * sc; val h = ih * sc
                PDPageContentStream(doc, page).use { cs -> cs.drawImage(img, (pw - w) / 2, (ph - h) / 2, w, h) }
            }
            dst.parentFile?.mkdirs(); doc.save(dst)
        }
        tmpDir.deleteRecursively()
    }

    // ------------------------------------------------------------------
    // Forms
    // ------------------------------------------------------------------

    fun readForm(file: File): List<FormField> = load(file).use { doc ->
        val form = doc.documentCatalog.acroForm ?: return@use emptyList()
        val out = ArrayList<FormField>()
        for (f in form.fieldTree) {
            if (f !is PDTerminalField) continue
            val pageIdx = try {
                f.widgets.firstOrNull()?.page?.let { doc.pages.indexOf(it) } ?: -1
            } catch (e: Exception) { -1 }
            val ro = f.isReadOnly
            val name = f.fullyQualifiedName ?: continue
            val ff = when (f) {
                is PDTextField -> FormField(name, "text", f.value ?: "", emptyList(), f.isMultiline, ro, pageIdx)
                is PDCheckBox -> FormField(name, "check", if (f.isChecked) "true" else "false", emptyList(), false, ro, pageIdx)
                is PDRadioButton -> FormField(name, "radio", f.value ?: "", f.onValues.toList(), false, ro, pageIdx)
                is PDChoice -> FormField(name, "choice", f.value.firstOrNull() ?: "", f.optionsDisplayValues.ifEmpty { f.options }, false, ro, pageIdx)
                is PDSignatureField -> FormField(name, "sig", "", emptyList(), false, true, pageIdx)
                else -> null
            }
            if (ff != null && ff.type != "sig") out.add(ff)
        }
        out
    }

    fun fillForm(src: File, dst: File, values: Map<String, String>) = edit(src, dst) { doc ->
        val form = doc.documentCatalog.acroForm ?: return@edit
        val fonts by lazy { Fonts(doc) }
        for ((name, v) in values) {
            val f = form.getField(name) ?: continue
            try {
                when (f) {
                    is PDCheckBox -> if (v == "true") f.check() else f.unCheck()
                    is PDRadioButton -> f.setValue(v)
                    is PDChoice -> {
                        val opts = f.options; val disp = f.optionsDisplayValues
                        val idx = disp.indexOf(v)
                        f.setValue(if (idx >= 0 && idx < opts.size) opts[idx] else v)
                    }
                    is PDTextField -> {
                        try { f.value = v } catch (e: Exception) { f.cosObject.setString(COSName.V, v) }
                        drawTextFieldAppearance(doc, f, v, fonts)
                    }
                    else -> {}
                }
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private fun drawTextFieldAppearance(doc: PDDocument, f: PDTextField, v: String, fonts: Fonts) {
        val da = f.defaultAppearance ?: ""
        val sizeM = Regex("([0-9.]+)\\s+Tf").find(da)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
        for (w: PDAnnotationWidget in f.widgets) {
            val r = w.rectangle ?: continue
            val wd = r.width; val ht = r.height
            val size = if (sizeM > 0f) sizeM else min(12f, max(6f, ht * 0.62f)).let { if (f.isMultiline) min(it, 11f) else it }
            val ap = PDAppearanceStream(doc)
            ap.setBBox(PDRectangle(0f, 0f, wd, ht))
            ap.setResources(PDResources())
            PDPageContentStream(doc, ap).use { cs ->
                cs.beginMarkedContent(COSName.getPDFName("Tx"))
                cs.setNonStrokingColor(0f, 0f, 0f)
                val font = fonts.regular
                val lines = if (f.isMultiline) wrap(fonts, font, v, size, wd - 4f) else listOf(v.replace('\n', ' '))
                lines.forEachIndexed { i, ln ->
                    val (vis, rtl) = toVisual(ln)
                    val tw = fonts.width(font, vis, size)
                    val x = when {
                        f.q == 1 -> (wd - tw) / 2
                        f.q == 2 || rtl -> wd - tw - 2f
                        else -> 2f
                    }
                    val y = if (f.isMultiline) ht - 2f - size * (i + 1) * 1.15f + size * 0.2f else (ht - size) / 2 + size * 0.22f
                    val clean = fonts.sanitize(font, vis)
                    if (clean.isNotBlank()) { cs.beginText(); cs.setFont(font, size); cs.newLineAtOffset(x, y); cs.showText(clean); cs.endText() }
                }
                cs.endMarkedContent()
            }
            val dict = PDAppearanceDictionary(); dict.setNormalAppearance(ap)
            w.appearance = dict
        }
    }

    fun flattenForm(src: File, dst: File) = edit(src, dst) { doc ->
        doc.documentCatalog.acroForm?.flatten()
    }
}
