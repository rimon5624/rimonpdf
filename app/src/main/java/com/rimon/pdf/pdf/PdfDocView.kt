package com.rimon.pdf.pdf

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import kotlin.math.*

enum class ViewMode { VERTICAL, HORIZONTAL }
enum class ColorMode { NORMAL, NIGHT, SEPIA }

class ToolStyle(
    var color: Int = Color.parseColor("#E53935"),
    var width: Float = 2.5f,
    var opacity: Float = 1f,
    var fill: Int? = null,
    var fontSize: Float = 14f
)

interface DocViewListener {
    fun onPageChanged(page: Int, count: Int) {}
    fun onEmptyTap() {}
    fun onToolTap(tool: Tool, page: Int, at: PointF) {}
    fun onAnnotCreated(a: Annot) {}
    fun onAnnotChanged(old: Annot, new: Annot) {}
    fun onAnnotErased(a: Annot) {}
    fun onExistingErased(list: List<ExistingAnnot>) {}
    fun onExistingTapped(e: ExistingAnnot) {}
    fun onAnnotSelected(a: Annot?) {}
    fun onAnnotDoubleTapped(a: Annot) {}
    fun onTextSelected(page: Int, glyphs: List<Glyph>, anchor: PointF) {}
    fun onSelectionCleared() {}
    fun requestPageText(page: Int) {}
}

@SuppressLint("ViewConstructor")
class PdfDocView(context: Context) : View(context) {

    // ---------------- public state ----------------
    var listener: DocViewListener? = null
    var engine: RenderEngine? = null
        private set
    var tool: Tool = Tool.NONE
        set(v) { field = v; clearTextSelection(); if (v != Tool.NONE && v != Tool.SELECT) selectAnnot(null); invalidate() }
    val style = ToolStyle()
    var annots: List<Annot> = emptyList()
        set(v) { field = v; if (selectedId != null && v.none { it.id == selectedId }) selectAnnot(null); invalidate() }
    var existing: List<ExistingAnnot> = emptyList()
        set(v) { field = v; invalidate() }
    var textProvider: (Int) -> PageText? = { null }
    var searchHits: Map<Int, List<RectF>> = emptyMap()
        set(v) { field = v; invalidate() }
    var currentHit: Pair<Int, RectF>? = null
        set(v) { field = v; invalidate() }
    var bookmarkedPages: Set<Int> = emptySet()
        set(v) { field = v; invalidate() }
    var colorMode = ColorMode.NORMAL
        set(v) { field = v; updateColorFilter(); invalidate() }
    var viewMode = ViewMode.VERTICAL
        set(v) {
            if (field == v) return
            val p = currentPage; field = v; zoom = 1f; relayout(); clearDetail(); goToPage(p, false)
        }
    var darkBackground = false
        set(v) { field = v; invalidate() }

    var currentPage = 0
        private set
    val pageCount get() = engine?.pageCount ?: 0
    var zoom = 1f
        private set

    // ---------------- layout ----------------
    private val dp = resources.displayMetrics.density
    private var pageRects = arrayOf<RectF>()       // base (zoom=1) content coords in px
    private var docW = 0f
    private var docH = 0f
    private var sx = 0f
    private var sy = 0f

    // ---------------- caches ----------------
    private val maxMem = Runtime.getRuntime().maxMemory()
    private val cache = object : LruCache<Int, Bitmap>(min(maxMem / 4, 220L * 1024 * 1024).toInt()) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }
    private val pending = HashSet<Int>()
    private val stale = HashSet<Int>()
    private class Tile(val page: Int, val base: RectF, val bmp: Bitmap, val zoom: Float)
    private val tiles = HashMap<Int, Tile>()
    private var gen = 0
    private var detailGen = 0
    private val main = Handler(Looper.getMainLooper())

    // ---------------- paints ----------------
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val whitePaint = Paint().apply { color = Color.WHITE }
    private val shadowPaint = Paint().apply { color = Color.argb(40, 0, 0, 0) }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT }
    private val selPaint = Paint().apply { color = Color.argb(90, 33, 150, 243) }
    private val hitPaint = Paint().apply { color = Color.argb(110, 255, 193, 7) }
    private val curHitPaint = Paint().apply { color = Color.argb(150, 255, 87, 34) }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1E88E5") }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#1E88E5"); strokeWidth = 1.5f * resources.displayMetrics.density
        pathEffect = DashPathEffect(floatArrayOf(10f, 6f), 0f)
    }
    private val imageCache = LruCache<String, Bitmap>(24 * 1024 * 1024)

    // ---------------- gestures ----------------
    private val scroller = OverScroller(context)
    private var zoomAnim: ValueAnimator? = null
    private var multiTouch = false
    private var scaling = false

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var lfx = 0f
        private var lfy = 0f
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            scaling = true; scroller.forceFinished(true); lfx = d.focusX; lfy = d.focusY; return true
        }
        override fun onScale(d: ScaleGestureDetector): Boolean {
            sx -= d.focusX - lfx; sy -= d.focusY - lfy; lfx = d.focusX; lfy = d.focusY
            zoomAround(zoom * d.scaleFactor, d.focusX, d.focusY); return true
        }
        override fun onScaleEnd(d: ScaleGestureDetector) { scaling = false; scheduleIdle() }
    })

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true); zoomAnim?.cancel(); return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaling) return true
            scrollByPx(dx, dy); return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (scaling) return true
            if (viewMode == ViewMode.HORIZONTAL && zoom <= 1.05f) {
                val dir = if (abs(vx) > 400) (if (vx < 0) 1 else -1) else 0
                snapToPage((currentPage + dir).coerceIn(0, max(0, pageCount - 1)))
                return true
            }
            val (mx, my) = maxScroll()
            scroller.fling(sx.toInt(), sy.toInt(), -vx.toInt(), -vy.toInt(), 0, mx.toInt(), 0, my.toInt())
            postInvalidateOnAnimation(); return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            hitOverlay(e.x, e.y)?.let { listener?.onAnnotDoubleTapped(it); return true }
            val target = if (zoom < 1.6f) 2.5f else 1f
            animateZoom(target, e.x, e.y); return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { handleTap(e.x, e.y); return true }
        override fun onLongPress(e: MotionEvent) {
            if (multiTouch || tool != Tool.NONE) return
            val (pg, pt) = screenToPage(e.x, e.y) ?: return
            val t = textProvider(pg)
            if (t == null) { listener?.requestPageText(pg); return }
            val r = t.wordAt(pt.x, pt.y) ?: return
            selPage = pg; selA = r.first; selB = r.last
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            finishTextSelection(); invalidate()
        }
    })

    init {
        isFocusable = true
    }

    // ======================================================================
    // Document
    // ======================================================================

    /** Set a (new) engine. keepBitmaps = true keeps old renderings until refreshed (no flicker). */
    fun setEngine(e: RenderEngine, keepBitmaps: Boolean, restorePage: Int = -1) {
        val old = engine
        val samePages = old != null && old.pageSizes == e.pageSizes
        engine = e
        gen++
        pending.clear()
        if (keepBitmaps && samePages) {
            stale.clear(); stale.addAll(0 until e.pageCount)
        } else {
            cache.evictAll(); stale.clear()
            clearDetail()
            relayout()
            if (restorePage >= 0) goToPage(restorePage, false)
        }
        old?.let { if (it !== e) it.close() }
        if (keepBitmaps && samePages) { tiles.clear(); scheduleIdle() }
        invalidate()
    }

    fun release() { engine?.close(); engine = null; cache.evictAll(); tiles.clear() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val p0 = if (pendingGoto >= 0) pendingGoto else currentPage
        relayout(); cache.evictAll(); clearDetail(); goToPage(p0, false)
    }

    private fun relayout() {
        val e = engine ?: return
        val vw = width.toFloat(); val vh = height.toFloat()
        if (vw <= 0 || vh <= 0) return
        val m = 8 * dp; val gap = 10 * dp
        val n = e.pageCount
        pageRects = Array(n) { RectF() }
        if (viewMode == ViewMode.VERTICAL) {
            val maxW = vw - 2 * m
            var y = m
            for (i in 0 until n) {
                val s = e.pageSizes[i]
                val w = maxW; val h = w * s.height / s.width
                pageRects[i].set(m, y, m + w, y + h)
                y += h + gap
            }
            docW = vw; docH = max(vh, y - gap + m)
        } else {
            for (i in 0 until n) {
                val s = e.pageSizes[i]
                val sc = min((vw - 2 * m) / s.width, (vh - 2 * m) / s.height)
                val w = s.width * sc; val h = s.height * sc
                val l = i * vw + (vw - w) / 2; val t = (vh - h) / 2
                pageRects[i].set(l, t, l + w, t + h)
            }
            docW = n * vw; docH = vh
        }
        clampScroll()
    }

    // ======================================================================
    // Coordinates
    // ======================================================================

    private fun offX() = max(0f, (width - docW * zoom) / 2)
    private fun offY() = max(0f, (height - docH * zoom) / 2)
    private fun maxScroll() = Pair(max(0f, docW * zoom - width), max(0f, docH * zoom - height))
    private fun clampScroll() {
        val (mx, my) = maxScroll(); sx = sx.coerceIn(0f, mx); sy = sy.coerceIn(0f, my)
    }

    fun pageScreenRect(i: Int, out: RectF = RectF()): RectF {
        val r = pageRects[i]; val ox = offX() - sx; val oy = offY() - sy
        out.set(r.left * zoom + ox, r.top * zoom + oy, r.right * zoom + ox, r.bottom * zoom + oy)
        return out
    }

    /** px per PDF point on screen for page i. */
    private fun ptScale(i: Int): Float {
        val e = engine ?: return 1f
        return pageRects[i].width() / e.pageSizes[i].width * zoom
    }

    fun screenToPage(x: Float, y: Float, strict: Boolean = false): Pair<Int, PointF>? {
        if (pageRects.isEmpty()) return null
        val r = RectF(); var best = -1; var bestD = Float.MAX_VALUE
        for (i in visibleRange()) {
            pageScreenRect(i, r)
            if (r.contains(x, y)) { best = i; bestD = 0f; break }
            val d = if (viewMode == ViewMode.VERTICAL) min(abs(y - r.top), abs(y - r.bottom)) else min(abs(x - r.left), abs(x - r.right))
            if (d < bestD) { bestD = d; best = i }
        }
        if (best < 0 || (strict && bestD > 0f)) return null
        pageScreenRect(best, r)
        val s = ptScale(best)
        return best to PointF((x - r.left) / s, (y - r.top) / s)
    }

    private fun pointInPage(page: Int, x: Float, y: Float): PointF {
        val r = pageScreenRect(page); val s = ptScale(page)
        val sz = engine!!.pageSizes[page]
        return PointF(((x - r.left) / s).coerceIn(0f, sz.width), ((y - r.top) / s).coerceIn(0f, sz.height))
    }

    fun pageToScreen(page: Int, pt: PointF): PointF {
        val r = pageScreenRect(page); val s = ptScale(page)
        return PointF(r.left + pt.x * s, r.top + pt.y * s)
    }

    private fun visibleRange(): IntRange {
        if (pageRects.isEmpty()) return IntRange.EMPTY
        val r = RectF(); var first = -1; var last = -1
        // binary search for first visible
        var lo = 0; var hi = pageRects.size - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            pageScreenRect(mid, r)
            val end = if (viewMode == ViewMode.VERTICAL) r.bottom else r.right
            if (end < 0) lo = mid + 1 else hi = mid
        }
        first = lo; last = lo
        while (last + 1 < pageRects.size) {
            pageScreenRect(last + 1, r)
            val start = if (viewMode == ViewMode.VERTICAL) r.top else r.left
            if (start > (if (viewMode == ViewMode.VERTICAL) height else width)) break
            last++
        }
        return first..last
    }

    // ======================================================================
    // Navigation
    // ======================================================================

    private var pendingGoto = -1

    fun goToPage(page: Int, animate: Boolean = true, offsetPt: PointF? = null) {
        if (pageRects.isEmpty() || width == 0) { pendingGoto = page; return }
        pendingGoto = -1
        val i = page.coerceIn(0, pageRects.size - 1)
        val r = pageRects[i]
        scroller.forceFinished(true)
        var tx: Float; var ty: Float
        if (viewMode == ViewMode.VERTICAL) {
            tx = sx
            ty = r.top * zoom - 8 * dp + (offsetPt?.let { it.y * ptScale(i) - height / 3f } ?: 0f)
            if (offsetPt != null) tx = r.left * zoom + offsetPt.x * ptScale(i) - width / 2f
        } else {
            tx = i * width * zoom; ty = sy
        }
        val (mx, my) = maxScroll()
        tx = tx.coerceIn(0f, mx); ty = ty.coerceIn(0f, my)
        if (animate) {
            scroller.startScroll(sx.toInt(), sy.toInt(), (tx - sx).toInt(), (ty - sy).toInt(), 350)
            postInvalidateOnAnimation()
        } else { sx = tx; sy = ty; onScrolled() }
        if (!animate && currentPage != i) { currentPage = i; listener?.onPageChanged(i, pageCount) }
        invalidate()
    }

    private fun snapToPage(i: Int) {
        val tx = (i * width * zoom).coerceIn(0f, maxScroll().first)
        scroller.startScroll(sx.toInt(), sy.toInt(), (tx - sx).toInt(), 0, 300)
        postInvalidateOnAnimation()
    }

    fun scrollByPx(dx: Float, dy: Float) {
        sx += dx; sy += dy; clampScroll(); onScrolled(); invalidate()
    }

    private fun zoomAround(z: Float, fx: Float, fy: Float) {
        val minZ = if (viewMode == ViewMode.HORIZONTAL) 1f else 0.5f
        val nz = z.coerceIn(minZ, 10f)
        val bx = (fx - offX() + sx) / zoom
        val by = (fy - offY() + sy) / zoom
        zoom = nz
        sx = bx * zoom - fx + offX()
        sy = by * zoom - fy + offY()
        clampScroll(); onScrolled(); invalidate()
    }

    private fun animateZoom(target: Float, fx: Float, fy: Float) {
        zoomAnim?.cancel()
        zoomAnim = ValueAnimator.ofFloat(zoom, target).apply {
            duration = 260; interpolator = DecelerateInterpolator()
            addUpdateListener { zoomAround(it.animatedValue as Float, fx, fy) }
            start()
        }
        scheduleIdle(320)
    }

    fun zoomTo(target: Float) = animateZoom(target, width / 2f, height / 2f)

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            sx = scroller.currX.toFloat(); sy = scroller.currY.toFloat()
            clampScroll(); onScrolled(); postInvalidateOnAnimation()
            if (scroller.isFinished) scheduleIdle()
        }
    }

    private fun onScrolled() {
        if (pageRects.isEmpty()) return
        val r = RectF(); var best = currentPage; var bestA = -1f
        for (i in visibleRange()) {
            pageScreenRect(i, r)
            val vis = if (viewMode == ViewMode.VERTICAL) min(r.bottom, height.toFloat()) - max(r.top, 0f)
            else min(r.right, width.toFloat()) - max(r.left, 0f)
            if (vis > bestA) { bestA = vis; best = i }
        }
        if (best != currentPage) { currentPage = best; listener?.onPageChanged(best, pageCount) }
        scheduleIdle()
    }

    private val idleRunnable = Runnable { requestDetail() }
    private fun scheduleIdle(delay: Long = 140) { main.removeCallbacks(idleRunnable); main.postDelayed(idleRunnable, delay) }

    // ======================================================================
    // Rendering
    // ======================================================================

    private fun requestBase(i: Int) {
        val e = engine ?: return
        if (pending.contains(i)) return
        pending.add(i)
        val w = pageRects[i].width().toInt(); val h = pageRects[i].height().toInt()
        val g = gen
        e.submit {
            val b = e.renderPage(i, w, h)
            main.post {
                pending.remove(i)
                if (g == gen && b != null && engine === e) { cache.put(i, b); stale.remove(i); invalidate() }
            }
        }
    }

    private fun requestDetail() {
        val e = engine ?: return
        if (zoom < 1.15f || scaling) { if (tiles.isNotEmpty() && zoom < 1.15f) { tiles.clear(); invalidate() }; return }
        val dg = ++detailGen; val g = gen
        val r = RectF()
        for (i in visibleRange()) {
            pageScreenRect(i, r)
            val vis = RectF(max(r.left, 0f), max(r.top, 0f), min(r.right, width.toFloat()), min(r.bottom, height.toFloat()))
            if (vis.width() < 2 || vis.height() < 2) continue
            val s = ptScale(i)
            val offXpx = vis.left - r.left; val offYpx = vis.top - r.top
            val w = vis.width().toInt(); val h = vis.height().toInt()
            // base coords of the tile
            val base = RectF((vis.left - offX() + sx) / zoom, (vis.top - offY() + sy) / zoom,
                (vis.right - offX() + sx) / zoom, (vis.bottom - offY() + sy) / zoom)
            val z = zoom
            e.submit {
                if (dg != detailGen) return@submit
                val b = e.renderRegion(i, w, h, s, offXpx, offYpx)
                main.post {
                    if (b != null && dg == detailGen && g == gen && engine === e) {
                        tiles[i] = Tile(i, base, b, z); invalidate()
                    }
                }
            }
        }
    }

    private fun clearDetail() { tiles.clear(); detailGen++ }

    private fun updateColorFilter() {
        bmpPaint.colorFilter = when (colorMode) {
            ColorMode.NORMAL -> null
            ColorMode.NIGHT -> ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                -0.9f, 0f, 0f, 0f, 240f,
                0f, -0.9f, 0f, 0f, 240f,
                0f, 0f, -0.9f, 0f, 240f,
                0f, 0f, 0f, 1f, 0f)))
            ColorMode.SEPIA -> ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                0.393f * 0.9f + 0.1f, 0.769f * 0.9f, 0.189f * 0.9f, 0f, 8f,
                0.349f * 0.9f, 0.686f * 0.9f + 0.1f, 0.168f * 0.9f, 0f, 4f,
                0.272f * 0.8f, 0.534f * 0.8f, 0.131f * 0.8f + 0.1f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f)))
        }
        whitePaint.color = when (colorMode) {
            ColorMode.NORMAL -> Color.WHITE
            ColorMode.NIGHT -> Color.rgb(30, 30, 30)
            ColorMode.SEPIA -> Color.rgb(246, 236, 210)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bg = if (darkBackground || colorMode == ColorMode.NIGHT) Color.rgb(18, 18, 20) else Color.rgb(226, 226, 230)
        canvas.drawColor(bg)
        if (engine == null || pageRects.isEmpty()) return
        val r = RectF()
        val range = visibleRange()
        for (i in range) {
            pageScreenRect(i, r)
            canvas.drawRect(r.left + 2 * dp, r.top + 3 * dp, r.right + 2 * dp, r.bottom + 3 * dp, shadowPaint)
            canvas.drawRect(r, whitePaint)
            val b = cache.get(i)
            if (b != null) canvas.drawBitmap(b, null, r, bmpPaint)
            if (b == null || stale.contains(i)) requestBase(i)
            tiles[i]?.let { t ->
                val ox = offX() - sx; val oy = offY() - sy
                val d = RectF(t.base.left * zoom + ox, t.base.top * zoom + oy, t.base.right * zoom + ox, t.base.bottom * zoom + oy)
                canvas.save(); canvas.clipRect(r); canvas.drawBitmap(t.bmp, null, d, bmpPaint); canvas.restore()
            }
            drawOverlay(canvas, i, r)
            if (bookmarkedPages.contains(i)) drawBookmarkRibbon(canvas, r)
        }
        // prefetch neighbours
        if (!range.isEmpty()) {
            listOf(range.first - 1, range.last + 1).forEach { if (it in pageRects.indices && cache.get(it) == null) requestBase(it) }
        }
        drawFastScroller(canvas)
    }

    private fun drawBookmarkRibbon(c: Canvas, r: RectF) {
        p.style = Paint.Style.FILL; p.color = Color.parseColor("#C62839")
        val w = 14 * dp; val h = 22 * dp; val x = r.right - w - 10 * dp; val y = r.top
        val path = Path().apply { moveTo(x, y); lineTo(x + w, y); lineTo(x + w, y + h); lineTo(x + w / 2, y + h - 6 * dp); lineTo(x, y + h); close() }
        c.drawPath(path, p)
    }

    // ---------------- overlay ----------------

    private fun drawOverlay(c: Canvas, page: Int, r: RectF) {
        val s = ptScale(page)
        c.save(); c.translate(r.left, r.top); c.scale(s, s)
        // search hits
        searchHits[page]?.forEach { c.drawRect(it, hitPaint) }
        currentHit?.let { if (it.first == page) c.drawRect(it.second, curHitPaint) }
        // overlay annotations
        for (a in drawList()) if (a.page == page) AnnotPainter.draw(c, a, p, textPaint, imageCache)
        // in-progress
        if (page == drawPage) drawInProgress(c)
        // text selection
        if (page == selPage && selA >= 0) {
            textProvider(page)?.let { t -> t.lineRects(t.glyphRange(selA, selB)).forEach { c.drawRect(it, selPaint) } }
        }
        // selected annotation
        selectedId?.let { id ->
            drawList().firstOrNull { it.id == id && it.page == page }?.let { a ->
                val b = a.bounds()
                dashPaint.strokeWidth = 1.5f * dp / s
                dashPaint.pathEffect = DashPathEffect(floatArrayOf(8f * dp / s, 5f * dp / s), 0f)
                c.drawRect(b, dashPaint)
                if (a.isResizable()) c.drawCircle(b.right, b.bottom, 7 * dp / s, handlePaint)
            }
        }
        c.restore()
    }

    private fun drawInProgress(c: Canvas) {
        when (tool) {
            Tool.PEN, Tool.HIGHLIGHTER -> {
                if (curStroke.size > 1) {
                    p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
                    p.color = style.color; p.strokeWidth = style.width
                    p.alpha = ((if (tool == Tool.HIGHLIGHTER) 0.4f else style.opacity) * 255).toInt()
                    c.drawPath(AnnotPainter.smoothPath(curStroke), p); p.alpha = 255
                }
            }
            Tool.RECT, Tool.ELLIPSE, Tool.LINE, Tool.ARROW -> {
                val a0 = dragStart; val a1 = dragEnd
                if (a0 != null && a1 != null) {
                    val st = when (tool) { Tool.RECT -> ShapeType.RECT; Tool.ELLIPSE -> ShapeType.ELLIPSE; Tool.LINE -> ShapeType.LINE; else -> ShapeType.ARROW }
                    AnnotPainter.draw(c, Annot.Shape(0, drawPage, style.color, st, a0, a1, style.width, style.fill, style.opacity), p, textPaint, imageCache)
                }
            }
            Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT, Tool.SQUIGGLY -> {
                val a0 = dragStart; val a1 = dragEnd
                if (selA < 0 && a0 != null && a1 != null) {
                    p.style = Paint.Style.FILL; p.color = style.color; p.alpha = 90
                    c.drawRect(min(a0.x, a1.x), min(a0.y, a1.y), max(a0.x, a1.x), max(a0.y, a1.y), p); p.alpha = 255
                }
            }
            Tool.ERASER -> {
                dragEnd?.let { pt ->
                    p.style = Paint.Style.STROKE; p.color = Color.GRAY; p.strokeWidth = 1f
                    c.drawCircle(pt.x, pt.y, eraserRadiusPt(), p)
                }
            }
            else -> {}
        }
    }

    private fun drawFastScroller(c: Canvas) {
        if (viewMode != ViewMode.VERTICAL || pageCount < 3) return
        val (_, my) = maxScroll(); if (my <= 0) return
        val now = System.currentTimeMillis()
        val visible = fastDragging || now - lastScrollTime < 1500
        if (!visible) return
        val h = 44 * dp; val w = 6 * dp
        val y = (sy / my) * (height - h)
        p.style = Paint.Style.FILL; p.color = Color.parseColor("#CCC62839")
        val rr = RectF(width - w - 4 * dp, y, width - 4 * dp, y + h)
        c.drawRoundRect(rr, w, w, p)
        if (fastDragging) {
            val label = "${currentPage + 1} / $pageCount"
            textPaint.textSize = 15 * dp; textPaint.color = Color.WHITE
            val tw = textPaint.measureText(label)
            val bub = RectF(width - tw - 48 * dp, y + h / 2 - 18 * dp, width - 20 * dp, y + h / 2 + 18 * dp)
            p.color = Color.parseColor("#E6C62839"); c.drawRoundRect(bub, 18 * dp, 18 * dp, p)
            c.drawText(label, bub.left + 14 * dp, bub.centerY() + 5 * dp, textPaint)
        }
        postInvalidateDelayed(1600)
    }

    // ======================================================================
    // Touch
    // ======================================================================

    private var drawPage = -1
    private var curStroke = ArrayList<PointF>()
    private var dragStart: PointF? = null
    private var dragEnd: PointF? = null
    private var selPage = -1
    private var selA = -1
    private var selB = -1
    private var selectedId: Long? = null
    private var movingAnnot: Annot? = null
    private var resizing = false
    private var moveStart: PointF? = null
    private val erasedExisting = LinkedHashSet<ExistingAnnot>()
    private var fastDragging = false
    private var lastScrollTime = 0L
    private var toolGesture = false

    private fun eraserRadiusPt() = 10 * dp / max(0.01f, ptScale(max(0, drawPage)))

    fun selectAnnot(a: Annot?) {
        selectedId = a?.id; listener?.onAnnotSelected(a); invalidate()
    }
    val selectedAnnot get() = selectedId?.let { id -> annots.firstOrNull { it.id == id } }

    fun clearTextSelection() {
        if (selA >= 0 || selPage >= 0) { selA = -1; selB = -1; selPage = -1; listener?.onSelectionCleared(); invalidate() }
    }

    private fun isDrawingTool(t: Tool) = t in setOf(
        Tool.TEXT_SELECT, Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT, Tool.SQUIGGLY,
        Tool.PEN, Tool.HIGHLIGHTER, Tool.ERASER, Tool.RECT, Tool.ELLIPSE, Tool.LINE, Tool.ARROW
    )

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (engine == null) return true
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN) { multiTouch = false; lastScrollTime = System.currentTimeMillis() }
        if (e.pointerCount > 1 && !multiTouch) {
            multiTouch = true
            if (toolGesture) cancelToolGesture()
            if (movingAnnot != null) { movingAnnot = null; invalidate() }
        }
        lastScrollTime = System.currentTimeMillis()

        // fast scroller
        if (handleFastScroller(e)) return true

        // move / resize selected annotation
        if (!multiTouch && handleAnnotDrag(e)) return true

        scaleDetector.onTouchEvent(e)
        // drawing tools (single finger); two fingers pan/zoom
        if (isDrawingTool(tool)) {
            if (!multiTouch) handleToolTouch(e)
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) scheduleIdle()
            return true
        }
        gestures.onTouchEvent(e)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (viewMode == ViewMode.HORIZONTAL && zoom <= 1.05f && scroller.isFinished) snapToPage(currentPage)
            scheduleIdle()
        }
        return true
    }

    private fun handleFastScroller(e: MotionEvent): Boolean {
        if (viewMode != ViewMode.VERTICAL || pageCount < 3 || multiTouch) { fastDragging = false; return false }
        val (_, my) = maxScroll(); if (my <= 0) return false
        val h = 44 * dp
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val y = (sy / my) * (height - h)
                if (e.x > width - 32 * dp && e.y in (y - 12 * dp)..(y + h + 12 * dp)) {
                    fastDragging = true; scroller.forceFinished(true); invalidate(); return true
                }
            }
            MotionEvent.ACTION_MOVE -> if (fastDragging) {
                sy = ((e.y - h / 2) / (height - h)).coerceIn(0f, 1f) * my; onScrolled(); invalidate(); return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (fastDragging) {
                fastDragging = false; scheduleIdle(); invalidate(); return true
            }
        }
        return fastDragging
    }

    private fun handleAnnotDrag(e: MotionEvent): Boolean {
        if (tool != Tool.NONE && tool != Tool.SELECT) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val a = selectedAnnot ?: return false
                val sr = pageScreenRect(a.page); val s = ptScale(a.page)
                val b = a.bounds()
                val hx = sr.left + b.right * s; val hy = sr.top + b.bottom * s
                if (a.isResizable() && hypot(e.x - hx, e.y - hy) < 22 * dp) {
                    resizing = true; movingAnnot = a; moveStart = PointF(e.x, e.y); return true
                }
                val inside = RectF(sr.left + b.left * s, sr.top + b.top * s, sr.left + b.right * s, sr.top + b.bottom * s)
                inside.inset(-8 * dp, -8 * dp)
                if (inside.contains(e.x, e.y) && a !is Annot.Markup) {
                    resizing = false; movingAnnot = a; moveStart = PointF(e.x, e.y); return true
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val a = movingAnnot ?: return false
                val st = moveStart ?: return false
                val s = ptScale(a.page)
                val dx = (e.x - st.x) / s; val dy = (e.y - st.y) / s
                val moved = if (resizing) {
                    val b = a.bounds()
                    val nr = when (a) {
                        is Annot.FreeText -> RectF(a.rect.left, a.rect.top, max(a.rect.left + 20, a.rect.right + dx), max(a.rect.top + 10, a.rect.bottom + dy))
                        is Annot.Image -> {
                            val ar = a.rect.height() / max(1f, a.rect.width())
                            val nw = max(20f, a.rect.width() + dx)
                            RectF(a.rect.left, a.rect.top, a.rect.left + nw, a.rect.top + nw * ar)
                        }
                        is Annot.Stamp -> RectF(a.rect.left, a.rect.top, max(a.rect.left + 30, a.rect.right + dx), max(a.rect.top + 12, a.rect.bottom + dy))
                        is Annot.Shape -> RectF(min(a.start.x, a.end.x), min(a.start.y, a.end.y), max(a.start.x, a.end.x) + dx, max(a.start.y, a.end.y) + dy)
                        else -> b
                    }
                    a.withRect(nr)
                } else a.translated(dx, dy)
                annotsPreview = moved; invalidate(); return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val a = movingAnnot ?: return false
                val moved = annotsPreview
                movingAnnot = null; annotsPreview = null; moveStart = null
                if (moved != null && moved != a) listener?.onAnnotChanged(a, moved)
                else invalidate()
                return true
            }
        }
        return false
    }

    private var annotsPreview: Annot? = null

    private fun handleToolTouch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hit = screenToPage(e.x, e.y, strict = true)
                if (hit == null) { toolGesture = false; return }
                toolGesture = true
                drawPage = hit.first
                val pt = hit.second
                curStroke = arrayListOf(pt); dragStart = pt; dragEnd = pt
                erasedExisting.clear()
                if (tool in setOf(Tool.TEXT_SELECT, Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT, Tool.SQUIGGLY)) {
                    val t = textProvider(drawPage)
                    if (t == null) listener?.requestPageText(drawPage)
                    selPage = drawPage
                    selA = t?.nearestGlyph(pt.x, pt.y) ?: -1; selB = selA
                    if (selA < 0) selPage = -1
                }
                if (tool == Tool.ERASER) eraseAt(pt)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!toolGesture) return
                for (h in 0 until e.historySize) addToolPoint(pointInPage(drawPage, e.getHistoricalX(h), e.getHistoricalY(h)))
                addToolPoint(pointInPage(drawPage, e.x, e.y))
                autoScrollEdge(e)
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                if (!toolGesture) return
                toolGesture = false
                finishToolGesture()
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> cancelToolGesture()
        }
    }

    private fun autoScrollEdge(e: MotionEvent) {
        if (tool != Tool.TEXT_SELECT && tool !in setOf(Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT, Tool.SQUIGGLY)) return
        val edge = 48 * dp
        if (e.y > height - edge) scrollByPx(0f, 12 * dp) else if (e.y < edge) scrollByPx(0f, -12 * dp)
    }

    private fun addToolPoint(pt: PointF) {
        dragEnd = pt
        when (tool) {
            Tool.PEN, Tool.HIGHLIGHTER -> {
                val last = curStroke.last()
                if (hypot(pt.x - last.x, pt.y - last.y) > 0.6f) curStroke.add(pt)
            }
            Tool.ERASER -> eraseAt(pt)
            Tool.TEXT_SELECT, Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT, Tool.SQUIGGLY -> {
                val t = textProvider(drawPage)
                if (t != null) {
                    val g = t.nearestGlyph(pt.x, pt.y)
                    if (g >= 0) { if (selA < 0) { selA = g; selPage = drawPage }; selB = g }
                }
            }
            else -> {}
        }
    }

    private fun eraseAt(pt: PointF) {
        val rad = eraserRadiusPt()
        annots.filter { it.page == drawPage && AnnotPainter.hitTest(it, pt, rad) }.forEach { listener?.onAnnotErased(it) }
        existing.filter { it.page == drawPage && it.subtype !in nonErasable && RectF(it.rect).apply { inset(-rad, -rad) }.contains(pt.x, pt.y) }
            .forEach { erasedExisting.add(it) }
    }

    private val nonErasable = setOf("Widget", "Link", "Popup")

    private fun finishToolGesture() {
        val a0 = dragStart; val a1 = dragEnd
        when (tool) {
            Tool.PEN, Tool.HIGHLIGHTER -> {
                if (curStroke.size >= 2 || (curStroke.size == 1)) {
                    val pts = if (curStroke.size == 1) listOf(curStroke[0], PointF(curStroke[0].x + 0.5f, curStroke[0].y + 0.5f)) else curStroke.toList()
                    val hl = tool == Tool.HIGHLIGHTER
                    listener?.onAnnotCreated(Annot.Ink(nextAnnotId(), drawPage, style.color, listOf(pts),
                        if (hl) max(style.width, 10f) else style.width, if (hl) 0.4f else style.opacity))
                }
            }
            Tool.RECT, Tool.ELLIPSE, Tool.LINE, Tool.ARROW -> {
                if (a0 != null && a1 != null && hypot(a1.x - a0.x, a1.y - a0.y) > 4f) {
                    val st = when (tool) { Tool.RECT -> ShapeType.RECT; Tool.ELLIPSE -> ShapeType.ELLIPSE; Tool.LINE -> ShapeType.LINE; else -> ShapeType.ARROW }
                    listener?.onAnnotCreated(Annot.Shape(nextAnnotId(), drawPage, style.color, st, a0, a1, style.width, style.fill, style.opacity))
                }
            }
            Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT, Tool.SQUIGGLY -> {
                val mt = when (tool) { Tool.HIGHLIGHT -> MarkupType.HIGHLIGHT; Tool.UNDERLINE -> MarkupType.UNDERLINE; Tool.STRIKEOUT -> MarkupType.STRIKEOUT; else -> MarkupType.SQUIGGLY }
                val t = textProvider(drawPage)
                if (t != null && selA >= 0) {
                    val gs = t.glyphRange(selA, selB)
                    val rects = t.lineRects(gs)
                    if (rects.isNotEmpty()) listener?.onAnnotCreated(Annot.Markup(nextAnnotId(), drawPage, style.color, mt, rects, t.logicalText(gs)))
                } else if (a0 != null && a1 != null && abs(a1.x - a0.x) > 4 && abs(a1.y - a0.y) > 3) {
                    val r = RectF(min(a0.x, a1.x), min(a0.y, a1.y), max(a0.x, a1.x), max(a0.y, a1.y))
                    listener?.onAnnotCreated(Annot.Markup(nextAnnotId(), drawPage, style.color, mt, listOf(r), ""))
                }
                selA = -1; selB = -1; selPage = -1
            }
            Tool.TEXT_SELECT -> { finishTextSelection(); dragStart = null; dragEnd = null; curStroke = ArrayList(); return }
            Tool.ERASER -> if (erasedExisting.isNotEmpty()) { listener?.onExistingErased(erasedExisting.toList()); erasedExisting.clear() }
            else -> {}
        }
        curStroke = ArrayList(); dragStart = null; dragEnd = null; drawPage = -1
    }

    private fun finishTextSelection() {
        val t = textProvider(selPage) ?: return
        if (selA < 0) return
        val gs = t.glyphRange(selA, selB)
        val rects = t.lineRects(gs); if (rects.isEmpty()) return
        val top = rects.first()
        val anchor = pageToScreen(selPage, PointF(top.centerX(), top.top))
        listener?.onTextSelected(selPage, gs, anchor)
    }

    private fun cancelToolGesture() {
        toolGesture = false; curStroke = ArrayList(); dragStart = null; dragEnd = null; drawPage = -1
        if (tool != Tool.TEXT_SELECT) { selA = -1; selB = -1; selPage = -1 }
        invalidate()
    }

    private fun hitOverlay(x: Float, y: Float): Annot? {
        val (pg, pt) = screenToPage(x, y, strict = true) ?: return null
        val rad = 8 * dp / ptScale(pg)
        return annots.lastOrNull { it.page == pg && AnnotPainter.hitTest(it, pt, rad) }
    }

    private fun handleTap(x: Float, y: Float) {
        val hit = screenToPage(x, y, strict = true)
        when (tool) {
            Tool.TEXT, Tool.NOTE, Tool.SIGNATURE, Tool.IMAGE, Tool.STAMP -> {
                if (hit != null) listener?.onToolTap(tool, hit.first, hit.second)
                return
            }
            else -> {}
        }
        if (selA >= 0) { clearTextSelection(); return }
        if (tool == Tool.NONE || tool == Tool.SELECT) {
            val a = hitOverlay(x, y)
            if (a != null) { selectAnnot(a); return }
            if (selectedId != null) { selectAnnot(null); return }
            if (hit != null) {
                val (pg, pt) = hit
                val ex = existing.lastOrNull { it.page == pg && RectF(it.rect).apply { inset(-4f, -4f) }.contains(pt.x, pt.y) && it.subtype != "Popup" }
                if (ex != null) { listener?.onExistingTapped(ex); return }
            }
        }
        listener?.onEmptyTap()
    }

    /** Annotations used for drawing (with live preview of a moved/resized annotation). */
    private fun drawList(): List<Annot> {
        val pv = annotsPreview ?: return annots
        return annots.map { if (it.id == pv.id) pv else it }
    }
}
