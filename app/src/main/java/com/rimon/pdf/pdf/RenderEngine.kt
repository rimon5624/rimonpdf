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
    val pageSizes: List<SizeF>,
    val executor: ExecutorService
) {
    val dispatcher = executor.asCoroutineDispatcher()
    val pageCount get() = pageSizes.size
    @Volatile var closed = false
        private set

    companion object {
        /** Opens a file. Throws SecurityException for encrypted PDFs. Must be called off the main thread. */
        fun open(file: File): RenderEngine {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try { PdfRenderer(pfd) } catch (e: Exception) { pfd.close(); throw e }
            val sizes = ArrayList<SizeF>(renderer.pageCount)
            for (i in 0 until renderer.pageCount) {
                renderer.openPage(i).use { p -> sizes.add(SizeF(p.width.toFloat(), p.height.toFloat())) }
            }
            val ex = Executors.newSingleThreadExecutor { r -> Thread(r, "pdf-render").apply { priority = Thread.NORM_PRIORITY - 1 } }
            return RenderEngine(file, pfd, renderer, sizes, ex)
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
