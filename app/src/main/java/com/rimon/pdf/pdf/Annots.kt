package com.rimon.pdf.pdf

import android.graphics.PointF
import android.graphics.RectF

/**
 * In-app annotation model. All coordinates are in PDF points, in the page's
 * *displayed* orientation, origin top-left (same space PdfRenderer shows).
 */
enum class Tool {
    NONE, TEXT_SELECT, HIGHLIGHT, UNDERLINE, STRIKEOUT, SQUIGGLY,
    PEN, HIGHLIGHTER, ERASER, TEXT, NOTE, RECT, ELLIPSE, LINE, ARROW,
    SIGNATURE, IMAGE, STAMP, SELECT,
    EDIT_TEXT, REDACT, MEASURE_DIST, MEASURE_AREA
}

enum class MarkupType { HIGHLIGHT, UNDERLINE, STRIKEOUT, SQUIGGLY }
enum class ShapeType { RECT, ELLIPSE, LINE, ARROW }

private var idCounter = 1L
fun nextAnnotId(): Long = idCounter++

sealed class Annot {
    abstract val id: Long
    abstract val page: Int
    abstract val color: Int
    abstract fun bounds(): RectF
    abstract fun translated(dx: Float, dy: Float): Annot

    data class Ink(
        override val id: Long, override val page: Int, override val color: Int,
        val strokes: List<List<PointF>>, val width: Float, val opacity: Float,
        /** Optional per-point pen pressure (0..1), same shape as [strokes]. */
        val pressures: List<List<Float>>? = null
    ) : Annot() {
        override fun bounds(): RectF {
            val r = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
            strokes.forEach { s -> s.forEach { p -> r.union(p.x, p.y) } }
            r.inset(-width, -width); return r
        }
        override fun translated(dx: Float, dy: Float) =
            copy(strokes = strokes.map { s -> s.map { PointF(it.x + dx, it.y + dy) } })
    }

    data class Markup(
        override val id: Long, override val page: Int, override val color: Int,
        val type: MarkupType, val rects: List<RectF>, val text: String
    ) : Annot() {
        override fun bounds(): RectF {
            val r = RectF(rects.first()); rects.forEach { r.union(it) }; return r
        }
        override fun translated(dx: Float, dy: Float) = this
    }

    data class Shape(
        override val id: Long, override val page: Int, override val color: Int,
        val type: ShapeType, val start: PointF, val end: PointF, val width: Float,
        val fillColor: Int?, val opacity: Float
    ) : Annot() {
        override fun bounds(): RectF {
            val r = RectF(minOf(start.x, end.x), minOf(start.y, end.y), maxOf(start.x, end.x), maxOf(start.y, end.y))
            r.inset(-width * 2 - 6f, -width * 2 - 6f); return r
        }
        override fun translated(dx: Float, dy: Float) =
            copy(start = PointF(start.x + dx, start.y + dy), end = PointF(end.x + dx, end.y + dy))
    }

    data class FreeText(
        override val id: Long, override val page: Int, override val color: Int,
        val rect: RectF, val text: String, val fontSize: Float, val bold: Boolean
    ) : Annot() {
        override fun bounds() = RectF(rect)
        override fun translated(dx: Float, dy: Float) =
            copy(rect = RectF(rect.left + dx, rect.top + dy, rect.right + dx, rect.bottom + dy))
    }

    data class Note(
        override val id: Long, override val page: Int, override val color: Int,
        val at: PointF, val text: String
    ) : Annot() {
        override fun bounds() = RectF(at.x, at.y, at.x + 22f, at.y + 22f)
        override fun translated(dx: Float, dy: Float) = copy(at = PointF(at.x + dx, at.y + dy))
    }

    /** Signature or inserted picture. imagePath = PNG/JPEG file on disk. */
    data class Image(
        override val id: Long, override val page: Int, override val color: Int,
        val rect: RectF, val imagePath: String, val isSignature: Boolean
    ) : Annot() {
        override fun bounds() = RectF(rect)
        override fun translated(dx: Float, dy: Float) =
            copy(rect = RectF(rect.left + dx, rect.top + dy, rect.right + dx, rect.bottom + dy))
    }

    data class Stamp(
        override val id: Long, override val page: Int, override val color: Int,
        val rect: RectF, val text: String
    ) : Annot() {
        override fun bounds() = RectF(rect)
        override fun translated(dx: Float, dy: Float) =
            copy(rect = RectF(rect.left + dx, rect.top + dy, rect.right + dx, rect.bottom + dy))
    }

    /** "Edit text": white cover over original text + replacement text. */
    data class Replace(
        override val id: Long, override val page: Int, override val color: Int,
        val cover: RectF, val text: String, val fontSize: Float, val bold: Boolean
    ) : Annot() {
        override fun bounds() = RectF(cover)
        override fun translated(dx: Float, dy: Float) =
            copy(cover = RectF(cover.left + dx, cover.top + dy, cover.right + dx, cover.bottom + dy))
    }

    /** Area marked for permanent redaction (applied with "Apply redactions"). */
    data class Redact(
        override val id: Long, override val page: Int, override val color: Int,
        val rect: RectF
    ) : Annot() {
        override fun bounds() = RectF(rect)
        override fun translated(dx: Float, dy: Float) =
            copy(rect = RectF(rect.left + dx, rect.top + dy, rect.right + dx, rect.bottom + dy))
    }

    /** Distance (2 points, open) or area (polygon, closed) measurement with a label. */
    data class Measure(
        override val id: Long, override val page: Int, override val color: Int,
        val points: List<PointF>, val closed: Boolean, val label: String, val width: Float
    ) : Annot() {
        override fun bounds(): RectF {
            val r = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
            points.forEach { r.union(it.x, it.y) }
            r.inset(-14f, -14f); return r
        }
        override fun translated(dx: Float, dy: Float) = copy(points = points.map { PointF(it.x + dx, it.y + dy) })
        fun lengthPts(): Float {
            var l = 0f
            for (i in 1 until points.size) l += kotlin.math.hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
            if (closed && points.size > 2) l += kotlin.math.hypot(points[0].x - points.last().x, points[0].y - points.last().y)
            return l
        }
        fun areaPts(): Float {
            var a = 0f
            for (i in points.indices) { val p = points[i]; val q = points[(i + 1) % points.size]; a += p.x * q.y - q.x * p.y }
            return kotlin.math.abs(a) / 2f
        }
        fun labelPoint(): PointF = if (closed) PointF(points.map { it.x }.average().toFloat(), points.map { it.y }.average().toFloat())
            else PointF((points.first().x + points.last().x) / 2, (points.first().y + points.last().y) / 2)
    }
}

/** Resize a box-type annotation to a new rect. */
fun Annot.withRect(r: RectF): Annot = when (this) {
    is Annot.FreeText -> copy(rect = r)
    is Annot.Image -> copy(rect = r)
    is Annot.Stamp -> copy(rect = r)
    is Annot.Shape -> copy(start = PointF(r.left, r.top), end = PointF(r.right, r.bottom))
    is Annot.Replace -> copy(cover = r)
    is Annot.Redact -> copy(rect = r)
    else -> this
}

fun Annot.isResizable() = this is Annot.FreeText || this is Annot.Image || this is Annot.Stamp ||
        this is Annot.Replace || this is Annot.Redact ||
        (this is Annot.Shape && (type == ShapeType.RECT || type == ShapeType.ELLIPSE))

/** Annotation that already exists inside the PDF file (read with PdfBox). */
data class ExistingAnnot(
    val page: Int,
    val indexOnPage: Int,
    val subtype: String,
    val rect: RectF,          // display points
    val contents: String,
    val fieldName: String?
)

/** A single glyph with position (display points) for search/selection. */
data class Glyph(val ch: String, val rect: RectF, val line: Int)

class PageText(val glyphs: List<Glyph>) {
    /** Text joined in visual order with spaces/newlines; map[i] = glyph index or -1. */
    val text: String
    val map: IntArray

    init {
        val sb = StringBuilder()
        val m = ArrayList<Int>()
        var prev: Glyph? = null
        glyphs.forEachIndexed { i, g ->
            val p = prev
            if (p != null) {
                if (g.line != p.line) { sb.append('\n'); m.add(-1) }
                else {
                    val gap = g.rect.left - p.rect.right
                    val h = g.rect.height()
                    if (gap > h * 0.18f && g.ch != " " && p.ch != " ") { sb.append(' '); m.add(-1) }
                }
            }
            sb.append(g.ch); repeat(g.ch.length) { m.add(i) }
            if (!isMark(g.ch)) prev = g          // vowel points sit under the letter and say nothing about word gaps
        }
        text = sb.toString(); map = m.toIntArray()
    }

    fun glyphRange(from: Int, to: Int): List<Glyph> {
        val a = minOf(from, to).coerceAtLeast(0); val b = maxOf(from, to).coerceAtMost(glyphs.size - 1)
        if (a > b) return emptyList()
        return glyphs.subList(a, b + 1)
    }

    /** Merged rects per line, for highlighting a range. */
    fun lineRects(gs: List<Glyph>): List<RectF> {
        val out = ArrayList<RectF>()
        var cur: RectF? = null; var curLine = -1
        for (g in gs) {
            if (g.ch.isBlank() && cur == null) continue
            if (g.line != curLine || cur == null) {
                cur?.let { out.add(it) }
                cur = RectF(g.rect); curLine = g.line
            } else cur.union(g.rect)
        }
        cur?.let { out.add(it) }
        return out
    }

    fun nearestGlyph(x: Float, y: Float): Int {
        var best = -1; var bestD = Float.MAX_VALUE
        glyphs.forEachIndexed { i, g ->
            val dx = if (x < g.rect.left) g.rect.left - x else if (x > g.rect.right) x - g.rect.right else 0f
            val dy = if (y < g.rect.top) g.rect.top - y else if (y > g.rect.bottom) y - g.rect.bottom else 0f
            val d = dx * dx + dy * dy * 4f
            if (d < bestD) { bestD = d; best = i }
        }
        return if (bestD < 900f) best else -1
    }

    fun wordAt(x: Float, y: Float): IntRange? {
        val i = nearestGlyph(x, y); if (i < 0) return null
        if (glyphs[i].ch.isBlank()) return null
        var a = i; var b = i
        val line = glyphs[i].line
        fun sep(k: Int) = glyphs[k].ch.isBlank() || glyphs[k].line != line
        while (a > 0 && !sep(a - 1) && glyphs[a].rect.left - glyphs[a - 1].rect.right < glyphs[a].rect.height() * 0.18f) a--
        while (b < glyphs.size - 1 && !sep(b + 1) && glyphs[b + 1].rect.left - glyphs[b].rect.right < glyphs[b].rect.height() * 0.18f) b++
        return a..b
    }

    /** Text of glyph range converted from visual to logical order (Hebrew aware). */
    fun logicalText(gs: List<Glyph>): String {
        val lines = LinkedHashMap<Int, MutableList<Glyph>>()
        gs.forEach { lines.getOrPut(it.line) { ArrayList() }.add(it) }
        return lines.values.joinToString("\n") { line ->
            val sb = StringBuilder(); var prev: Glyph? = null
            line.forEach { g ->
                val p = prev
                if (p != null && g.rect.left - p.rect.right > g.rect.height() * 0.18f && g.ch != " " && p.ch != " ") sb.append(' ')
                sb.append(g.ch); prev = g
            }
            visualToLogical(sb.toString())
        }
    }
}

private fun isMark(s: String) = s.isNotEmpty() && s.all { isNiqqud(it) }

/** Hebrew vowel points and cantillation marks (not maqaf, paseq or sof pasuq). */
fun isNiqqud(c: Char) = c in '\u0591'..'\u05BD' || c == '\u05BF' || c == '\u05C1' || c == '\u05C2' || c == '\u05C4' || c == '\u05C5' || c == '\u05C7'

/** Text prepared for searching; map[i] = index in the original text. */
class Folded(val text: String, val map: IntArray)

/** Lower case, without niqqud, with one form for quotes and hyphens; letters with a built-in point are taken apart. */
fun foldText(s: String): Folded {
    val sb = StringBuilder(s.length); val m = IntArray(s.length * 3 + 1)
    for (i in s.indices) {
        val c = s[i]
        val parts = if (c in '\uFB1D'..'\uFB4F') java.text.Normalizer.normalize(c.toString(), java.text.Normalizer.Form.NFKD) else null
        for (p in parts ?: c.toString()) {
            if (isNiqqud(p) || p == '\u200E' || p == '\u200F' || p == '\u00AD') continue
            val q = when (p) {
                '\u05F4', '\u201C', '\u201D', '\u201E' -> '"'
                '\u05F3', '\u2018', '\u2019' -> '\''
                '\u05BE', '\u2010', '\u2011' -> '-'
                else -> p.lowercaseChar()
            }
            if (sb.length < m.size) { m[sb.length] = i; sb.append(q) }
        }
    }
    return Folded(sb.toString(), m.copyOf(sb.length))
}

fun isRtlChar(c: Char) = c in '֐'..'ࣿ' || c in 'יִ'..'﷿' || c in 'ﹰ'..'﻿'

/** Convert a visually ordered (left-to-right) line to logical order. */
fun visualToLogical(s: String): String {
    if (s.none { isRtlChar(it) }) return s
    val rev = s.reversed()
    // restore order of LTR runs (latin letters / digits) that got reversed
    val out = StringBuilder(); var i = 0
    while (i < rev.length) {
        val c = rev[i]
        if (c.isLetterOrDigit() && !isRtlChar(c)) {
            var j = i
            while (j < rev.length && (rev[j].isLetterOrDigit() && !isRtlChar(rev[j]) || rev[j] in ".,:/-_@%" && j + 1 < rev.length && rev[j + 1].isLetterOrDigit() && !isRtlChar(rev[j + 1]))) j++
            out.append(rev.substring(i, j).reversed()); i = j
        } else {
            out.append(mirror(c)); i++
        }
    }
    return out.toString()
}

private fun mirror(c: Char) = when (c) {
    '(' -> ')'; ')' -> '('; '[' -> ']'; ']' -> '['; '{' -> '}'; '}' -> '{'; '<' -> '>'; '>' -> '<'
    else -> c
}


/** Measurement scale: real units per PDF point. Default: paper centimetres. */
data class MeasureScale(val unitsPerPt: Float, val unit: String) {
    fun length(pts: Float) = pts * unitsPerPt
    fun area(pts2: Float) = pts2 * unitsPerPt * unitsPerPt
    fun fmtLen(pts: Float) = fmt(length(pts)) + " " + unit
    fun fmtArea(pts2: Float) = fmt(area(pts2)) + " " + unit + "\u00B2"
    private fun fmt(v: Float) = when {
        v >= 100 -> String.format(java.util.Locale.US, "%.1f", v)
        v >= 1 -> String.format(java.util.Locale.US, "%.2f", v)
        else -> String.format(java.util.Locale.US, "%.3f", v)
    }
    companion object { val DEFAULT = MeasureScale(2.54f / 72f, "cm") }
}

fun measureLabel(m: Annot.Measure, sc: MeasureScale): String =
    if (m.closed) sc.fmtArea(m.areaPts()) + "  (" + sc.fmtLen(m.lengthPts()) + ")" else sc.fmtLen(m.lengthPts())
