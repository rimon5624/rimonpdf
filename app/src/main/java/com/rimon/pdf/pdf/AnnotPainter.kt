package com.rimon.pdf.pdf

import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import kotlin.math.*

/** Draws in-app annotations on a canvas that is already scaled to PDF points. */
object AnnotPainter {

    fun smoothPath(pts: List<PointF>): Path {
        val path = Path()
        if (pts.isEmpty()) return path
        path.moveTo(pts[0].x, pts[0].y)
        if (pts.size < 3) { pts.drop(1).forEach { path.lineTo(it.x, it.y) }; return path }
        for (i in 1 until pts.size - 1) {
            val a = pts[i]; val b = pts[i + 1]
            path.quadTo(a.x, a.y, (a.x + b.x) / 2, (a.y + b.y) / 2)
        }
        val l = pts.last(); path.lineTo(l.x, l.y)
        return path
    }

    fun arrowHead(a: PointF, b: PointF, w: Float): Pair<PointF, PointF> {
        val ang = atan2(b.y - a.y, b.x - a.x)
        val len = max(8f, w * 4f)
        val s = 0.45f
        return PointF(b.x - len * cos(ang - s), b.y - len * sin(ang - s)) to
                PointF(b.x - len * cos(ang + s), b.y - len * sin(ang + s))
    }

    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)

    fun draw(c: Canvas, a: Annot, p: Paint, textPaint: Paint, images: LruCache<String, Bitmap>) {
        p.reset(); p.isAntiAlias = true
        when (a) {
            is Annot.Ink -> {
                p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
                p.color = a.color; p.strokeWidth = a.width; p.alpha = (a.opacity * 255).toInt()
                val pr = a.pressures
                a.strokes.forEachIndexed { si, st ->
                    val ps = pr?.getOrNull(si)
                    if (ps == null || ps.size != st.size || st.size < 2) c.drawPath(smoothPath(st), p)
                    else for (i in 1 until st.size) {
                        p.strokeWidth = pressureWidth(a.width, (ps[i - 1] + ps[i]) / 2f)
                        c.drawLine(st[i - 1].x, st[i - 1].y, st[i].x, st[i].y, p)
                    }
                }
            }
            is Annot.Markup -> {
                p.color = a.color
                when (a.type) {
                    MarkupType.HIGHLIGHT -> {
                        p.style = Paint.Style.FILL; p.alpha = 100
                        a.rects.forEach { c.drawRect(it, p) }
                    }
                    MarkupType.UNDERLINE -> {
                        p.style = Paint.Style.STROKE
                        a.rects.forEach { r -> p.strokeWidth = max(0.8f, r.height() * 0.07f); val y = r.bottom - p.strokeWidth; c.drawLine(r.left, y, r.right, y, p) }
                    }
                    MarkupType.STRIKEOUT -> {
                        p.style = Paint.Style.STROKE
                        a.rects.forEach { r -> p.strokeWidth = max(0.8f, r.height() * 0.07f); c.drawLine(r.left, r.centerY(), r.right, r.centerY(), p) }
                    }
                    MarkupType.SQUIGGLY -> {
                        p.style = Paint.Style.STROKE
                        a.rects.forEach { r -> p.strokeWidth = max(0.7f, r.height() * 0.06f); c.drawPath(squiggle(r), p) }
                    }
                }
            }
            is Annot.Shape -> {
                val l = min(a.start.x, a.end.x); val t = min(a.start.y, a.end.y)
                val r = max(a.start.x, a.end.x); val b = max(a.start.y, a.end.y)
                if (a.fillColor != null && (a.type == ShapeType.RECT || a.type == ShapeType.ELLIPSE)) {
                    p.style = Paint.Style.FILL; p.color = a.fillColor; p.alpha = (a.opacity * 255).toInt()
                    if (a.type == ShapeType.RECT) c.drawRect(l, t, r, b, p) else c.drawOval(l, t, r, b, p)
                }
                p.style = Paint.Style.STROKE; p.color = a.color; p.strokeWidth = a.width; p.alpha = (a.opacity * 255).toInt()
                p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
                when (a.type) {
                    ShapeType.RECT -> c.drawRect(l, t, r, b, p)
                    ShapeType.ELLIPSE -> c.drawOval(l, t, r, b, p)
                    ShapeType.LINE -> c.drawLine(a.start.x, a.start.y, a.end.x, a.end.y, p)
                    ShapeType.ARROW -> {
                        c.drawLine(a.start.x, a.start.y, a.end.x, a.end.y, p)
                        val (h1, h2) = arrowHead(a.start, a.end, a.width)
                        c.drawLine(a.end.x, a.end.y, h1.x, h1.y, p); c.drawLine(a.end.x, a.end.y, h2.x, h2.y, p)
                    }
                }
            }
            is Annot.FreeText -> {
                tp.reset(); tp.isAntiAlias = true
                tp.color = a.color; tp.textSize = a.fontSize
                tp.typeface = if (a.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                val w = max(10, a.rect.width().toInt())
                val layout = StaticLayout.Builder.obtain(a.text, 0, a.text.length, tp, w)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
                c.save(); c.translate(a.rect.left, a.rect.top); layout.draw(c); c.restore()
            }
            is Annot.Note -> drawNoteIcon(c, a.at.x, a.at.y, a.color, p)
            is Annot.Image -> {
                val bmp = images.get(a.imagePath) ?: Img.decodeForDisplay(a.imagePath, 1600)?.also { images.put(a.imagePath, it) }
                if (bmp != null) {
                    val bp = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                    c.drawBitmap(bmp, null, a.rect, bp)
                }
            }
            is Annot.Stamp -> drawStamp(c, a.rect, a.text, a.color, p)
            is Annot.Replace -> {
                p.style = Paint.Style.FILL; p.color = Color.WHITE
                c.drawRect(a.cover, p)
                tp.reset(); tp.isAntiAlias = true; tp.color = a.color; tp.textSize = a.fontSize
                tp.typeface = if (a.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                val w = max(10, a.cover.width().toInt())
                val layout = StaticLayout.Builder.obtain(a.text, 0, a.text.length, tp, w)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
                c.save(); c.translate(a.cover.left, a.cover.top); layout.draw(c); c.restore()
            }
            is Annot.Redact -> {
                p.style = Paint.Style.FILL; p.color = Color.argb(150, 0, 0, 0)
                c.drawRect(a.rect, p)
                p.style = Paint.Style.STROKE; p.color = Color.rgb(229, 57, 53); p.strokeWidth = 1.2f
                c.drawRect(a.rect, p)
                c.save(); c.clipRect(a.rect)
                var x = a.rect.left - a.rect.height()
                while (x < a.rect.right) { c.drawLine(x, a.rect.bottom, x + a.rect.height(), a.rect.top, p); x += 7f }
                c.restore()
            }
            is Annot.Measure -> drawMeasure(c, a, p)
        }
    }

    fun pressureWidth(w: Float, pressure: Float) = w * (0.35f + 0.9f * pressure.coerceIn(0f, 1f))

    fun drawMeasure(c: Canvas, a: Annot.Measure, p: Paint) {
        val pts = a.points; if (pts.isEmpty()) return
        p.style = Paint.Style.STROKE; p.color = a.color; p.strokeWidth = a.width
        p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
        val path = Path(); path.moveTo(pts[0].x, pts[0].y)
        pts.drop(1).forEach { path.lineTo(it.x, it.y) }
        if (a.closed && pts.size > 2) {
            path.close()
            p.style = Paint.Style.FILL; p.alpha = 45; c.drawPath(path, p); p.alpha = 255; p.style = Paint.Style.STROKE
        }
        c.drawPath(path, p)
        if (!a.closed && pts.size >= 2) {
            for ((e, o) in listOf(pts.first() to pts[1], pts.last() to pts[pts.size - 2])) {
                val ang = atan2(o.y - e.y, o.x - e.x) + (Math.PI / 2).toFloat()
                val t = 6f
                c.drawLine(e.x - t * cos(ang), e.y - t * sin(ang), e.x + t * cos(ang), e.y + t * sin(ang), p)
            }
        } else pts.forEach { pt -> p.style = Paint.Style.FILL; c.drawCircle(pt.x, pt.y, a.width * 1.4f, p); p.style = Paint.Style.STROKE }
        if (a.label.isNotEmpty()) {
            val lp = a.labelPoint()
            tp.reset(); tp.isAntiAlias = true; tp.textSize = 9f; tp.typeface = Typeface.DEFAULT_BOLD; tp.color = Color.WHITE
            val tw = tp.measureText(a.label)
            val bg = RectF(lp.x - tw / 2 - 4f, lp.y - 15f, lp.x + tw / 2 + 4f, lp.y - 2f)
            p.style = Paint.Style.FILL; p.color = a.color
            c.drawRoundRect(bg, 4f, 4f, p)
            c.drawText(a.label, bg.left + 4f, bg.bottom - 3.5f, tp)
        }
    }

    fun drawNoteIcon(c: Canvas, x: Float, y: Float, color: Int, p: Paint) {
        val s = 22f
        p.style = Paint.Style.FILL; p.color = color
        c.drawRoundRect(x, y, x + s, y + s * 0.82f, 3f, 3f, p)
        val path = Path().apply { moveTo(x + 5f, y + s * 0.8f); lineTo(x + 5f, y + s); lineTo(x + 10f, y + s * 0.8f); close() }
        c.drawPath(path, p)
        p.color = Color.WHITE; p.strokeWidth = 1.4f; p.style = Paint.Style.STROKE
        for (k in 0..2) c.drawLine(x + 4f, y + 5f + k * 4.2f, x + s - 4f, y + 5f + k * 4.2f, p)
    }

    fun drawStamp(c: Canvas, r: RectF, text: String, color: Int, p: Paint) {
        p.style = Paint.Style.STROKE; p.color = color; p.strokeWidth = max(1.5f, r.height() * 0.07f)
        val rad = r.height() * 0.18f
        val inner = RectF(r); inner.inset(p.strokeWidth / 2, p.strokeWidth / 2)
        c.drawRoundRect(inner, rad, rad, p)
        tp.reset(); tp.isAntiAlias = true; tp.color = color; tp.typeface = Typeface.DEFAULT_BOLD
        tp.textSize = r.height() * 0.5f
        val tw = tp.measureText(text)
        if (tw > r.width() * 0.88f) tp.textSize *= r.width() * 0.88f / tw
        val fm = tp.fontMetrics
        c.drawText(text, r.centerX() - tp.measureText(text) / 2, r.centerY() - (fm.ascent + fm.descent) / 2, tp)
    }

    fun squiggle(r: RectF): Path {
        val path = Path(); val amp = max(0.8f, r.height() * 0.07f); val step = amp * 2.5f
        val y = r.bottom - amp
        path.moveTo(r.left, y)
        var x = r.left; var up = true
        while (x < r.right) {
            val nx = min(r.right, x + step)
            path.lineTo(nx, if (up) y - amp else y + amp); x = nx; up = !up
        }
        return path
    }

    fun hitTest(a: Annot, pt: PointF, rad: Float): Boolean = when (a) {
        is Annot.Ink -> a.strokes.any { s ->
            s.indices.any { i ->
                if (i == 0) hypot(s[0].x - pt.x, s[0].y - pt.y) < rad + a.width
                else distToSeg(pt, s[i - 1], s[i]) < rad + a.width / 2
            }
        }
        is Annot.Shape -> when (a.type) {
            ShapeType.LINE, ShapeType.ARROW -> distToSeg(pt, a.start, a.end) < rad + a.width
            else -> a.bounds().contains(pt.x, pt.y)
        }
        is Annot.Measure -> if (a.closed) a.bounds().contains(pt.x, pt.y)
            else (1 until a.points.size).any { distToSeg(pt, a.points[it - 1], a.points[it]) < rad + a.width }
        is Annot.Markup -> a.rects.any { RectF(it).apply { inset(-rad / 2, -rad / 2) }.contains(pt.x, pt.y) }
        else -> RectF(a.bounds()).apply { inset(-rad / 2, -rad / 2) }.contains(pt.x, pt.y)
    }

    fun distToSeg(p: PointF, a: PointF, b: PointF): Float {
        val dx = b.x - a.x; val dy = b.y - a.y
        val l2 = dx * dx + dy * dy
        if (l2 < 1e-6f) return hypot(p.x - a.x, p.y - a.y)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0f, 1f)
        return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }
}
