package com.rimon.pdf.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDOutputIntent
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.min

/**
 * PDF/A-2b copy for long-term archiving. Every page becomes a picture exactly as it looks, plus an invisible text layer
 * with an embedded font (search and copy keep working). This way the result conforms whatever the source file contains.
 */
object PdfA {
    fun export(ctx: Context, src: File, dst: File, title: String, dpi: Int = 220, progress: (Int, Int) -> Unit) {
        val tmp = File(ctx.cacheDir, "pdfbox_tmp").apply { mkdirs() }
        PDDocument(MemoryUsageSetting.setupMixed(32L * 1024 * 1024).setTempDir(tmp)).use { out ->
            PdfOps.load(src).use { text ->
                val fonts by lazy { PdfOps.Fonts(out) }
                ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { r ->
                        for (i in 0 until r.pageCount) {
                            progress(i, r.pageCount)
                            r.openPage(i).use { pg ->
                                val w = pg.width.toFloat(); val h = pg.height.toFloat()
                                val sc = min(dpi / 72f, 4200f / max(w, h))
                                val b = Bitmap.createBitmap(max(1, (w * sc).toInt()), max(1, (h * sc).toInt()), Bitmap.Config.ARGB_8888)
                                b.eraseColor(Color.WHITE)
                                pg.render(b, null, Matrix().apply { postScale(b.width / w, b.height / h) }, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                val page = PDPage(PDRectangle(w, h)); out.addPage(page)
                                val img = JPEGFactory.createFromImage(out, b, 0.88f); b.recycle()
                                PDPageContentStream(out, page).use { it.drawImage(img, 0f, 0f, w, h) }
                                val ws = try { words(PdfOps.extractPageText(text, i)) } catch (e: Exception) { emptyList() }
                                if (ws.isNotEmpty()) Ocr.writeTextLayer(out, page, ws, fonts)
                            }
                        }
                    }
                }
            }
            describe(ctx, out, title)
            dst.parentFile?.mkdirs(); out.save(dst)
        }
        progress(1, 1)
    }

    private fun words(t: PageText): List<Pair<String, RectF>> {
        val out = ArrayList<Pair<String, RectF>>()
        var cur = ArrayList<Glyph>()
        fun flush() { if (cur.isNotEmpty()) { val r = RectF(cur[0].rect); cur.forEach { r.union(it.rect) }; if (r.width() > 0 && r.height() > 0) out.add(t.logicalText(cur) to r) }; cur = ArrayList() }
        for (g in t.glyphs) {
            val p = cur.lastOrNull()
            if (g.ch.isBlank()) { flush(); continue }
            if (p != null && (p.line != g.line || g.rect.left - p.rect.right > g.rect.height() * 0.18f)) flush()
            cur.add(g)
        }
        flush()
        return out
    }

    private fun describe(ctx: Context, doc: PDDocument, title: String) {
        doc.version = 1.7f
        val now = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { set(Calendar.MILLISECOND, 0) }
        val clean = title.filter { it >= ' ' }.ifBlank { "Document" }
        doc.documentInformation = PDDocumentInformation().apply { setTitle(clean); setCreator("RimonPDF"); setProducer("RimonPDF"); setCreationDate(now); setModificationDate(now) }
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(now.time) + "+00:00"
        val t = clean.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val xmp = "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
            "<rdf:Description rdf:about=\"\" xmlns:pdfaid=\"http://www.aiim.org/pdfa/ns/id/\"><pdfaid:part>2</pdfaid:part><pdfaid:conformance>B</pdfaid:conformance></rdf:Description>" +
            "<rdf:Description rdf:about=\"\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title><rdf:Alt><rdf:li xml:lang=\"x-default\">$t</rdf:li></rdf:Alt></dc:title></rdf:Description>" +
            "<rdf:Description rdf:about=\"\" xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\"><xmp:CreatorTool>RimonPDF</xmp:CreatorTool><xmp:CreateDate>$iso</xmp:CreateDate><xmp:ModifyDate>$iso</xmp:ModifyDate></rdf:Description>" +
            "<rdf:Description rdf:about=\"\" xmlns:pdf=\"http://ns.adobe.com/pdf/1.3/\"><pdf:Producer>RimonPDF</pdf:Producer></rdf:Description>" +
            "</rdf:RDF></x:xmpmeta>\n<?xpacket end=\"w\"?>"
        doc.documentCatalog.metadata = PDMetadata(doc).apply { importXMPMetadata(xmp.toByteArray(Charsets.UTF_8)) }
        ctx.assets.open("icc/srgb.icc").use { s ->
            doc.documentCatalog.addOutputIntent(PDOutputIntent(doc, s).apply {
                setInfo("sRGB IEC61966-2.1"); setOutputCondition("sRGB IEC61966-2.1"); setOutputConditionIdentifier("sRGB IEC61966-2.1"); setRegistryName("http://www.color.org")
            })
        }
    }
}
