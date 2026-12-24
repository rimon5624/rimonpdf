package com.rimon.pdf.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.googlecode.tesseract.android.TessBaseAPI
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Offline OCR (Tesseract, Hebrew + English). Adds an invisible text layer so scanned pages
 * become searchable, selectable and copyable — in RimonPDF and in any other PDF viewer.
 */
object Ocr {

    private fun dataDir(ctx: Context): File {
        val base = File(ctx.filesDir, "tess")
        val td = File(base, "tessdata").apply { mkdirs() }
        for (lang in listOf("heb", "eng")) {
            val f = File(td, "$lang.traineddata")
            if (!f.exists() || f.length() < 1000) {
                ctx.assets.open("tessdata/$lang.traineddata").use { i -> FileOutputStream(f).use { i.copyTo(it) } }
            }
        }
        return base
    }

    /** Pages that already contain plenty of real text are skipped when [skipTextPages] is true. */
    fun run(ctx: Context, src: File, dst: File, pages: List<Int>, skipTextPages: Boolean, progress: (Int, Int) -> Unit): Int {
        val base = dataDir(ctx)
        val tess = TessBaseAPI()
        if (!tess.init(base.absolutePath, "heb+eng", TessBaseAPI.OEM_LSTM_ONLY)) {
            tess.recycle(); throw IllegalStateException("OCR engine failed to start")
        }
        tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
        var done = 0
        try {
            PdfOps.load(src).use { doc ->
                val fonts = PdfOps.Fonts(doc)
                ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { r ->
                        pages.forEachIndexed { k, pi ->
                            progress(k, pages.size)
                            if (pi !in 0 until r.pageCount) return@forEachIndexed
                            if (skipTextPages && PdfOps.extractPageText(doc, pi).glyphs.count { !it.ch.isBlank() } > 25) return@forEachIndexed
                            var sc = 1f
                            val bmp = r.openPage(pi).use { pg ->
                                sc = min(300f / 72f, 3400f / max(pg.width, pg.height))
                                val b = Bitmap.createBitmap((pg.width * sc).toInt(), (pg.height * sc).toInt(), Bitmap.Config.ARGB_8888)
                                b.eraseColor(Color.WHITE)
                                pg.render(b, null, android.graphics.Matrix().apply { postScale(sc, sc) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                b
                            }
                            tess.setImage(bmp)
                            tess.getUTF8Text()
                            val words = ArrayList<Pair<String, RectF>>()
                            val it = tess.resultIterator
                            if (it != null) {
                                it.begin()
                                do {
                                    val w = it.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                                    val rc = it.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                                    if (!w.isNullOrBlank() && it.confidence(TessBaseAPI.PageIteratorLevel.RIL_WORD) > 25f) {
                                        words.add(w.trim() to RectF(rc.left / sc, rc.top / sc, rc.right / sc, rc.bottom / sc))
                                    }
                                } while (it.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
                                it.delete()
                            }
                            bmp.recycle()
                            if (words.isNotEmpty()) { writeTextLayer(doc, doc.getPage(pi), words, fonts); done++ }
                        }
                        progress(pages.size, pages.size)
                    }
                }
                PdfOps.saveTo(doc, dst)
            }
        } finally {
            tess.recycle()
        }
        return done
    }

    internal fun writeTextLayer(doc: PDDocument, page: PDPage, words: List<Pair<String, RectF>>, fonts: PdfOps.Fonts) {
        val geo = PageGeo(page)
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.transform(geo.displayUpMatrix())
            cs.beginText()
            cs.setRenderingMode(RenderingMode.NEITHER)
            for ((w, r) in words) {
                val vis = if (w.any { isRtlChar(it) }) PdfOps.toVisual(w).first else w
                val clean = fonts.sanitize(fonts.regular, vis)
                if (clean.isBlank()) continue
                val size = max(3f, r.height() * 0.82f)
                val natural = fonts.width(fonts.regular, clean, size)
                val hs = if (natural > 0.1f) (r.width() / natural * 100f).coerceIn(15f, 500f) else 100f
                cs.setFont(fonts.regular, size)
                cs.setHorizontalScaling(hs)
                cs.setTextMatrix(Matrix(1f, 0f, 0f, 1f, r.left, geo.dispH - r.bottom + r.height() * 0.2f))
                cs.showText(clean)
            }
            cs.endText()
        }
    }
}
