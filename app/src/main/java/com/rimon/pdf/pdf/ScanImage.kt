package com.rimon.pdf.pdf

import android.content.Context
import android.graphics.*
import android.net.Uri
import android.os.Build
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import kotlin.math.*

/** Image quality for scans and imported pictures. maxDim 0 = keep the original resolution. */
enum class ImgQuality(val maxDim: Int, val jpeg: Float) {
    NORMAL(2600, 0.86f),      // ~220 DPI on A4
    HIGH(3508, 0.92f),        // 300 DPI on A4
    MAX(0, 0.95f),            // original resolution, high-quality JPEG
    LOSSLESS(0, 1f)           // original resolution; untouched JPEGs embedded byte-for-byte, otherwise lossless (PNG/Flate)
}

/** Per-page filter. AUTO = the colour option chosen for the whole scan. */
enum class PageFilter { AUTO, ORIGINAL, GRAY, BW, WHITEBOARD }

/** Every correction for one page. quad = 8 normalized coords (TL,TR,BR,BL) in the decoded source image. */
data class PageEdit(
    val quad: List<Float>? = null,
    val autoCrop: Boolean = false,      // detect the document edges when quad == null
    val rot90: Int = 0,                 // quarter turns clockwise
    val angle: Float = 0f,              // manual fine rotation, degrees clockwise
    val autoDeskew: Boolean = true,
    val flatten: Boolean = false,       // remove shadows / uneven light, white balance
    val autoLevels: Boolean = false,    // automatic contrast
    val brightness: Float = 0f,         // -1..1
    val contrast: Float = 0f,           // -1..1
    val sharpen: Float = 0f,            // 0..1
    val filter: PageFilter = PageFilter.AUTO
) {
    /** Nothing changes the pixels (except a possible global colour filter). */
    fun noPixelChanges() = quad == null && !autoCrop && rot90 % 4 == 0 && angle == 0f && !autoDeskew && !flatten && !autoLevels &&
        brightness == 0f && contrast == 0f && sharpen == 0f

    /** Same adjustments, without the page-specific geometry (for "apply to all pages"). */
    fun adjustmentsOnly(target: PageEdit) = target.copy(
        autoCrop = autoCrop, autoDeskew = autoDeskew, flatten = flatten, autoLevels = autoLevels,
        brightness = brightness, contrast = contrast, sharpen = sharpen, filter = filter
    )

    companion object {
        fun defaults(o: ScanOptions) = PageEdit(autoCrop = o.autoCrop, autoDeskew = o.autoDeskew, flatten = o.autoFlatten, autoLevels = o.autoEnhance)
        /** "Back to original": no correction at all. */
        val ORIGINAL = PageEdit(autoDeskew = false, filter = PageFilter.ORIGINAL)
        /** One-tap auto enhance. */
        fun auto(prev: PageEdit) = prev.copy(autoCrop = prev.quad == null, autoDeskew = true, flatten = true, autoLevels = true, filter = if (prev.filter == PageFilter.ORIGINAL) PageFilter.AUTO else prev.filter)
    }
}

data class ScanPage(val src: Uri, val edit: PageEdit)

object Img {

    /** Pixels we can safely hold for one page (source + result + working buffers ≈ 14 bytes/pixel). */
    fun budgetPixels(): Long {
        val rt = Runtime.getRuntime()
        val free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
        return (free / 14).coerceIn(1_500_000L, 64_000_000L)
    }

    fun open(ctx: Context, uri: Uri): InputStream? =
        if (uri.scheme == "file") File(uri.path!!).inputStream() else ctx.contentResolver.openInputStream(uri)

    private fun exifRotation(ctx: Context, uri: Uri): Int = try {
        open(ctx, uri)?.use {
            when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270
                android.media.ExifInterface.ORIENTATION_NORMAL, android.media.ExifInterface.ORIENTATION_UNDEFINED -> 0
                else -> -1   // mirrored etc.
            }
        } ?: 0
    } catch (e: Throwable) { 0 }

    /** Size as displayed (EXIF rotation applied). */
    fun size(ctx: Context, uri: Uri): IntArray? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(ctx, uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0) null else {
            val r = exifRotation(ctx, uri)
            if (r == 90 || r == 270) intArrayOf(o.outHeight, o.outWidth) else intArrayOf(o.outWidth, o.outHeight)
        }
    } catch (e: Throwable) { null }

    /**
     * Memory-safe decode to a mutable ARGB_8888 bitmap, EXIF orientation applied.
     * maxDim 0 = original resolution (still limited by the memory budget). Retries smaller on OutOfMemoryError.
     */
    fun decode(ctx: Context, uri: Uri, maxDim: Int, budget: Long = budgetPixels()): Bitmap? {
        val sz = size(ctx, uri) ?: return null
        var s = 1.0
        if (maxDim > 0) s = min(s, maxDim.toDouble() / max(sz[0], sz[1]))
        val px = sz[0].toDouble() * sz[1]
        if (px * s * s > budget) s = sqrt(budget / px)
        repeat(4) {
            try { return decodeAt(ctx, uri, sz, s) } catch (e: OutOfMemoryError) { System.gc(); s *= 0.7 }
        }
        return null
    }

    private fun decodeAt(ctx: Context, uri: Uri, sz: IntArray, s: Double): Bitmap? {
        val tw = max(1, (sz[0] * s).roundToInt()); val th = max(1, (sz[1] * s).roundToInt())
        if (Build.VERSION.SDK_INT >= 28) {
            val src = if (uri.scheme == "file") ImageDecoder.createSource(File(uri.path!!)) else ImageDecoder.createSource(ctx.contentResolver, uri)
            val b = ImageDecoder.decodeBitmap(src) { dec, info, _ ->
                if (s < 0.999) dec.setTargetSize(if (info.size.width == sz[0]) tw else th, if (info.size.width == sz[0]) th else tw)
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                dec.isMutableRequired = true
            }
            return if (b.config != Bitmap.Config.ARGB_8888) b.copy(Bitmap.Config.ARGB_8888, true).also { b.recycle() } else b
        }
        val rot = max(0, exifRotation(ctx, uri))
        val rawMax = max(sz[0], sz[1])
        var sample = 1
        while (rawMax / (sample * 2) >= max(tw, th)) sample *= 2
        var b = open(ctx, uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample; inMutable = true }) } ?: return null
        if (rot != 0) { val m = Matrix().apply { postRotate(rot.toFloat()) }; val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true); if (r !== b) b.recycle(); b = r }
        if (b.width != tw || b.height != th) { val r = Bitmap.createScaledBitmap(b, tw, th, true); if (r !== b) b.recycle(); b = r }
        return if (b.config != Bitmap.Config.ARGB_8888 || !b.isMutable) b.copy(Bitmap.Config.ARGB_8888, true).also { b.recycle() } else b
    }

    /** Down-sampled decode of a file for on-screen display. */
    fun decodeForDisplay(path: String, maxDim: Int = 2048): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        var sample = 1
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= maxDim) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (e: Throwable) { null }

    /** JPEG components (1 = gray, 3 = colour, 4 = CMYK) from the SOF marker, or 0 if not a parsable JPEG. */
    fun jpegComponents(head: ByteArray): Int {
        if (head.size < 4 || head[0] != 0xFF.toByte() || head[1] != 0xD8.toByte()) return 0
        var i = 2
        while (i + 9 < head.size) {
            if (head[i] != 0xFF.toByte()) { i++; continue }
            val m = head[i + 1].toInt() and 0xFF
            if (m == 0xD8 || m == 0x01 || m in 0xD0..0xD7 || m == 0xFF) { i++; continue }
            val len = ((head[i + 2].toInt() and 0xFF) shl 8) or (head[i + 3].toInt() and 0xFF)
            if (m in 0xC0..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) return head[i + 9].toInt() and 0xFF
            i += 2 + len
        }
        return 0
    }

    /** Can this file go into a PDF byte-for-byte (lossless pass-through)? */
    fun passThroughJpeg(ctx: Context, uri: Uri): Int = try {
        val head = open(ctx, uri)?.use { s -> val b = ByteArray(256 * 1024); var n = 0; while (n < b.size) { val r = s.read(b, n, b.size - n); if (r <= 0) break; n += r }; b.copyOf(n) } ?: ByteArray(0)
        val comp = jpegComponents(head)
        if ((comp == 1 || comp == 3) && exifRotation(ctx, uri) == 0) comp else 0
    } catch (e: Throwable) { 0 }

    /** Embed a picture into a PDF honouring the quality setting. Returns the image or null. */
    fun embedUri(doc: PDDocument, ctx: Context, uri: Uri, q: ImgQuality): PDImageXObject? {
        if (q == ImgQuality.LOSSLESS) {
            val comp = passThroughJpeg(ctx, uri)
            if (comp != 0) open(ctx, uri)?.use { s ->
                val img = JPEGFactory.createFromStream(doc, s)
                if (comp == 1) img.colorSpace = PDDeviceGray.INSTANCE
                return img
            }
        }
        val b = decode(ctx, uri, q.maxDim) ?: return null
        return try { embedBitmap(doc, b, q) } finally { b.recycle() }
    }

    fun embedBitmap(doc: PDDocument, b: Bitmap, q: ImgQuality, lossless: Boolean = false): PDImageXObject =
        if (lossless || q == ImgQuality.LOSSLESS) LosslessFactory.createFromImage(doc, b) else JPEGFactory.createFromImage(doc, b, q.jpeg)

    /** Embed a page file written by the scan pipeline (.jpg = pass-through, .png = lossless). */
    fun embedFile(doc: PDDocument, f: File): PDImageXObject =
        if (f.name.endsWith(".jpg")) f.inputStream().use { s ->
            val img = JPEGFactory.createFromStream(doc, s)
            if (jpegComponents(f.inputStream().use { it.readNBytesCompat(256 * 1024) }) == 1) img.colorSpace = PDDeviceGray.INSTANCE
            img
        } else {
            val b = BitmapFactory.decodeFile(f.path) ?: throw java.io.IOException("decode ${f.name}")
            try { LosslessFactory.createFromImage(doc, b) } finally { b.recycle() }
        }

    private fun InputStream.readNBytesCompat(n: Int): ByteArray {
        val b = ByteArray(n); var k = 0
        while (k < n) { val r = read(b, k, n - k); if (r <= 0) break; k += r }
        return b.copyOf(k)
    }

    /** Pixel size of an image file without decoding it. */
    fun fileSize(f: File): IntArray {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        return intArrayOf(max(1, o.outWidth), max(1, o.outHeight))
    }

    fun writeJpeg(b: Bitmap, f: File, quality: Float) = FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.JPEG, (quality * 100).roundToInt().coerceIn(30, 100), it) }
    fun writePng(b: Bitmap, f: File) = FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }

    /**
     * The picture behind each page of a scanned PDF, at its stored resolution.
     * A page holding exactly one JPEG is copied byte-for-byte; other images are decoded (lossless PNG);
     * pages that are not a single picture are rendered at [dpi].
     */
    fun extractPageImages(src: File, dir: File, dpi: Int = 300, progress: (Int, Int) -> Unit = { _, _ -> }): List<File> {
        dir.mkdirs()
        val out = ArrayList<File>()
        PdfOps.load(src).use { doc ->
            val n = doc.numberOfPages
            for (i in 0 until n) {
                progress(i, n)
                val page = doc.getPage(i)
                val imgs = try {
                    val res = page.resources
                    res?.xObjectNames?.mapNotNull { nm -> res.getXObject(nm) as? PDImageXObject } ?: emptyList()
                } catch (e: Throwable) { emptyList() }
                var f: File? = null
                if (imgs.size == 1) {
                    val im = imgs[0]
                    try {
                        val filters = im.cosObject.filters
                        val onlyDct = filters is COSName && filters == COSName.DCT_DECODE
                        if (onlyDct && (im.colorSpace?.numberOfComponents ?: 3) in listOf(1, 3)) {
                            f = File(dir, "p%03d.jpg".format(i))
                            im.createInputStream(listOf(COSName.DCT_DECODE.name)).use { s -> FileOutputStream(f).use { s.copyTo(it) } }
                        } else {
                            val px = im.width.toLong() * im.height
                            val sub = if (px > budgetPixels()) ceil(sqrt(px.toDouble() / budgetPixels())).toInt() else 1
                            val b = im.getImage(null, sub)
                            f = File(dir, "p%03d.png".format(i)); writePng(b, f); b.recycle()
                        }
                    } catch (e: Throwable) { f = null }
                }
                if (f == null) {
                    f = File(dir, "p%03d.jpg".format(i))
                    ScanPipeline.renderPage(src, i, dpi, f)
                }
                out.add(f)
            }
        }
        return out
    }
}

/** The corrections themselves (Android bitmaps; maths in [ScanMath]). Every step may return a new bitmap and recycles the old one. */
object Enhance {

    private fun swap(old: Bitmap, new: Bitmap): Bitmap { if (new !== old) old.recycle(); return new }

    fun small(b: Bitmap, maxDim: Int): Bitmap {
        val s = min(1f, maxDim.toFloat() / max(b.width, b.height))
        return if (s >= 1f) b else Bitmap.createScaledBitmap(b, max(1, (b.width * s).toInt()), max(1, (b.height * s).toInt()), true)
    }

    fun luminance(b: Bitmap): ByteArray {
        val w = b.width; val h = b.height
        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
        return ByteArray(w * h) { val c = px[it]; ((((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000).toByte() }
    }

    fun detectQuad(b: Bitmap): FloatArray? {
        val s = small(b, 480)
        val q = ScanMath.detectQuad(luminance(s), s.width, s.height)
        if (s !== b) s.recycle()
        return q
    }

    fun detectSkew(b: Bitmap): Float {
        val s = small(b, 1100)
        val a = ScanMath.detectSkew(luminance(s), s.width, s.height)
        if (s !== b) s.recycle()
        return a
    }

    /** Perspective correction: the quad (normalized) becomes an upright rectangle. */
    fun warp(src: Bitmap, q: List<Float>, budget: Long): Bitmap {
        val W = src.width.toFloat(); val H = src.height.toFloat()
        val p = FloatArray(8) { if (it % 2 == 0) q[it] * W else q[it] * H }
        fun d(a: Int, b: Int) = hypot(p[a * 2] - p[b * 2], p[a * 2 + 1] - p[b * 2 + 1])
        var ow = max(d(0, 1), d(3, 2)); var oh = max(d(0, 3), d(1, 2))
        if (ow < 8 || oh < 8) return src
        val k = sqrt(min(1.0, budget.toDouble() / (ow * oh))).toFloat()
        ow *= k; oh *= k
        val out = Bitmap.createBitmap(ow.roundToInt(), oh.roundToInt(), Bitmap.Config.ARGB_8888)
        val m = Matrix()
        if (!m.setPolyToPoly(p, 0, floatArrayOf(0f, 0f, ow, 0f, ow, oh, 0f, oh), 0, 4)) { out.recycle(); return src }
        Canvas(out).apply { drawColor(Color.WHITE); drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)) }
        return swap(src, out)
    }

    fun rotate90(src: Bitmap, quarters: Int): Bitmap {
        val q = ((quarters % 4) + 4) % 4
        if (q == 0) return src
        val m = Matrix().apply { postRotate(90f * q) }
        return swap(src, Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true))
    }

    /** Rotate by any angle (clockwise degrees), expanding the canvas and filling with the paper colour. */
    fun rotateFine(src: Bitmap, deg: Float, fill: Int = Color.WHITE): Bitmap {
        if (abs(deg) < 0.05f) return src
        val r = Math.toRadians(deg.toDouble())
        val w = src.width; val h = src.height
        val nw = (abs(w * cos(r)) + abs(h * sin(r))).roundToInt(); val nh = (abs(w * sin(r)) + abs(h * cos(r))).roundToInt()
        val out = Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(fill)
            translate(nw / 2f, nh / 2f); rotate(deg); translate(-w / 2f, -h / 2f)
            drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
        return swap(src, out)
    }

    /** Paper colour (bright percentile) for filling rotated corners. */
    fun paperColor(b: Bitmap): Int {
        val s = small(b, 200)
        val px = IntArray(s.width * s.height); s.getPixels(px, 0, s.width, 0, 0, s.width, s.height)
        if (s !== b) s.recycle()
        val sorted = px.sortedBy { (((it shr 16) and 0xFF) + ((it shr 8) and 0xFF) + (it and 0xFF)) }
        return sorted[(sorted.size * 0.9).toInt().coerceIn(0, sorted.size - 1)] or 0xFF000000.toInt()
    }

    /** Remove shadows / uneven lighting and neutralise the paper colour (in place, row stripes). */
    fun flatten(b: Bitmap) {
        val s = small(b, 96)
        val gw = s.width; val gh = s.height
        val sp = IntArray(gw * gh); s.getPixels(sp, 0, gw, 0, 0, gw, gh)
        if (s !== b) s.recycle()
        val r = max(2, min(gw, gh) / 18)
        val bgR = ScanMath.background(IntArray(sp.size) { (sp[it] shr 16) and 0xFF }, gw, gh, r)
        val bgG = ScanMath.background(IntArray(sp.size) { (sp[it] shr 8) and 0xFF }, gw, gh, r)
        val bgB = ScanMath.background(IntArray(sp.size) { sp[it] and 0xFF }, gw, gh, r)
        val w = b.width; val h = b.height
        val rows = max(1, 1_000_000 / w)
        val buf = IntArray(w * rows)
        var y0 = 0
        while (y0 < h) {
            val n = min(rows, h - y0)
            b.getPixels(buf, 0, w, 0, y0, w, n)
            for (yy in 0 until n) {
                val y = y0 + yy
                for (x in 0 until w) {
                    val i = yy * w + x; val c = buf[i]
                    // gain capped at 1.9x: real shadows on paper are evened out, a dark desk around the page is not blown up
                    val fr = min(1.9f, 245f / max(40, ScanMath.sample(bgR, gw, gh, x, y, w, h)))
                    val fg = min(1.9f, 245f / max(40, ScanMath.sample(bgG, gw, gh, x, y, w, h)))
                    val fb = min(1.9f, 245f / max(40, ScanMath.sample(bgB, gw, gh, x, y, w, h)))
                    val rr = min(255, (((c shr 16) and 0xFF) * fr).toInt()); val gg = min(255, (((c shr 8) and 0xFF) * fg).toInt()); val bb = min(255, ((c and 0xFF) * fb).toInt())
                    buf[i] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                }
            }
            b.setPixels(buf, 0, w, 0, y0, w, n)
            y0 += n
        }
    }

    /** Auto levels + brightness + contrast, one LUT pass (in place). */
    fun tone(b: Bitmap, auto: Boolean, brightness: Float, contrast: Float) {
        if (!auto && brightness == 0f && contrast == 0f) return
        val (lo, hi) = if (auto) { val s = small(b, 400); val l = ScanMath.autoLevels(luminance(s)); if (s !== b) s.recycle(); l } else 0 to 255
        val lut = ScanMath.toneLut(lo, hi, brightness, contrast)
        val w = b.width; val h = b.height
        val rows = max(1, 1_000_000 / w)
        val buf = IntArray(w * rows)
        var y0 = 0
        while (y0 < h) {
            val n = min(rows, h - y0)
            b.getPixels(buf, 0, w, 0, y0, w, n)
            for (i in 0 until w * n) { val c = buf[i]; buf[i] = (0xFF shl 24) or (lut[(c shr 16) and 0xFF] shl 16) or (lut[(c shr 8) and 0xFF] shl 8) or lut[c and 0xFF] }
            b.setPixels(buf, 0, w, 0, y0, w, n)
            y0 += n
        }
    }

    /** Unsharp mask with a 3x3 box (in place, keeps one row of history). */
    fun sharpen(b: Bitmap, amount: Float) {
        if (amount <= 0.01f) return
        val w = b.width; val h = b.height
        if (w < 3 || h < 3) return
        val a = amount * 1.6f
        var prev = IntArray(w); var cur = IntArray(w); var next = IntArray(w); val out = IntArray(w)
        b.getPixels(prev, 0, w, 0, 0, w, 1); b.getPixels(cur, 0, w, 0, 0, w, 1)
        for (y in 0 until h) {
            if (y + 1 < h) b.getPixels(next, 0, w, 0, y + 1, w, 1) else System.arraycopy(cur, 0, next, 0, w)
            for (x in 0 until w) {
                val xl = max(0, x - 1); val xr = min(w - 1, x + 1)
                var oc = 0xFF shl 24
                var sh = 16
                while (sh >= 0) {
                    val sum = ((prev[xl] shr sh) and 0xFF) + ((prev[x] shr sh) and 0xFF) + ((prev[xr] shr sh) and 0xFF) +
                        ((cur[xl] shr sh) and 0xFF) + ((cur[x] shr sh) and 0xFF) + ((cur[xr] shr sh) and 0xFF) +
                        ((next[xl] shr sh) and 0xFF) + ((next[x] shr sh) and 0xFF) + ((next[xr] shr sh) and 0xFF)
                    val v = (cur[x] shr sh) and 0xFF
                    oc = oc or ((v + a * (v - sum / 9f)).roundToInt().coerceIn(0, 255) shl sh)
                    sh -= 8
                }
                out[x] = oc
            }
            b.setPixels(out, 0, w, 0, y, w, 1)
            val t = prev; prev = cur; cur = next; next = t
        }
    }

    /**
     * Geometry + tone for one page. Colour filters are applied by the pipeline afterwards.
     * [skew] receives the automatic deskew angle that was used (for display).
     */
    fun apply(src: Bitmap, e: PageEdit, budget: Long, skew: (Float) -> Unit = {}): Bitmap {
        var b = src
        val quad = e.quad ?: if (e.autoCrop) detectQuad(b)?.toList() else null
        if (quad != null) b = warp(b, quad, budget)
        b = rotate90(b, e.rot90)
        var ang = e.angle
        if (e.autoDeskew) { val s = detectSkew(b); skew(s); ang -= s }
        if (abs(ang) >= 0.05f) b = rotateFine(b, ang, paperColor(b))
        if (e.flatten) flatten(b)
        tone(b, e.autoLevels, e.brightness, e.contrast)
        sharpen(b, e.sharpen)
        return b
    }
}
