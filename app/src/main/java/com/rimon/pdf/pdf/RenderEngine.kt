package com.rimon.pdf.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.SizeF
import kotlinx.coroutines.asCoroutineDispatcher
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Thin, thread-confined wrapper around Android's PdfRenderer (PDFium).
 * All rendering happens on a single background thread.
 */
class RenderEngine private constructor(
    val file: File,
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    pageSizes: List<SizeF>,
    private val measured: Int,
    val executor: ExecutorService
) {
    val dispatcher = executor.asCoroutineDispatcher()
    /** In long files the sizes of far pages are first assumed equal to the first page; see [measureRest]. */
    @Volatile var pageSizes: List<SizeF> = pageSizes
        private set
    val pageCount get() = pageSizes.size
    @Volatile var closed = false
        private set

    companion object {
        private const val QUICK = 40
        /** Opens a file. Throws SecurityException for encrypted PDFs. Must be called off the main thread. */
        /** [known]: page sizes from the previous version of the same document, when its pages did not change. */
        fun open(file: File, known: List<SizeF>? = null): RenderEngine {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try { PdfRenderer(pfd) } catch (e: Exception) { pfd.close(); throw e }
            val n = renderer.pageCount
            val sizes = ArrayList<SizeF>(n)
            var measured = n
            if (known != null && known.size == n) sizes.addAll(known)
            else {
                measured = if (n <= QUICK) n else QUICK
                for (i in 0 until measured) renderer.openPage(i).use { p -> sizes.add(SizeF(p.width.toFloat(), p.height.toFloat())) }
                while (sizes.size < n) sizes.add(sizes[0])
            }
            val ex = Executors.newSingleThreadExecutor { r -> Thread(r, "pdf-render").apply { priority = Thread.NORM_PRIORITY - 1 } }
            return RenderEngine(file, pfd, renderer, sizes, measured, ex)
        }
    }

    /** Render the whole page into a bitmap of the given pixel size. Call on [executor]. */
    fun renderPage(index: Int, w: Int, h: Int): Bitmap? = synchronized(this) {
        if (closed || index !in 0 until pageCount || w <= 0 || h <= 0) return null
        return try {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            renderer.openPage(index).use { p -> p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
            bmp
        } catch (e: Throwable) { null }
    }

    /**
     * Render a region. [scale] = pixels per point, (offX, offY) = top-left of region in page pixels at that scale.
     */
    fun renderRegion(index: Int, w: Int, h: Int, scale: Float, offX: Float, offY: Float): Bitmap? = synchronized(this) {
        if (closed || index !in 0 until pageCount || w <= 0 || h <= 0) return null
        return try {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            val m = Matrix()
            m.postScale(scale, scale)
            m.postTranslate(-offX, -offY)
            renderer.openPage(index).use { p -> p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
            bmp
        } catch (e: Throwable) { null }
    }

    fun renderThumb(index: Int, width: Int): Bitmap? {
        val s = pageSizes.getOrNull(index) ?: return null
        val h = (width * s.height / s.width).toInt().coerceAtLeast(1)
        return renderPage(index, width, h)
    }

    /** Measures the remaining pages in small steps between rendering jobs. [done] gets true when the layout must change. */
    fun measureRest(done: (Boolean) -> Unit) {
        if (measured >= pageCount) return
        val out = ArrayList(pageSizes)
        fun step(from: Int) {
            submit(Runnable {
                val to = minOf(from + 25, out.size)
                val ok = synchronized(this) {
                    if (closed) false else {
                        for (i in from until to) try { renderer.openPage(i).use { p -> out[i] = SizeF(p.width.toFloat(), p.height.toFloat()) } } catch (_: Throwable) { }
                        true
                    }
                }
                if (!ok) return@Runnable
                if (to < out.size) step(to) else { val changed = out != pageSizes; pageSizes = out; done(changed) }
            })
        }
        step(measured)
    }

    private val closing = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Submit work to the render thread; silently ignored after close. */
    fun submit(r: Runnable) {
        if (closing.get()) return
        try { executor.execute(r) } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    fun close() {
        if (!closing.compareAndSet(false, true)) return
        executor.execute {
            synchronized(this) {
                if (!closed) {
                    closed = true
                    try { renderer.close() } catch (_: Throwable) {}
                    try { pfd.close() } catch (_: Throwable) {}
                }
            }
        }
        executor.shutdown()
    }
}
