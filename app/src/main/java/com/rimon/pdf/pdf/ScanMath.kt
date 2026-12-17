package com.rimon.pdf.pdf

import kotlin.math.*

/**
 * Pure image math for scan correction (no Android types, unit-testable on the JVM).
 * All inputs are 8-bit luminance arrays (row-major, value 0..255 stored in a ByteArray).
 */
object ScanMath {

    fun u(b: Byte) = b.toInt() and 0xFF

    /** Otsu threshold of a luminance array. */
    fun otsu(g: ByteArray): Int {
        val hist = IntArray(256); for (v in g) hist[u(v)]++
        val total = g.size.toDouble()
        var sum = 0.0; for (i in 0..255) sum += i * hist[i].toDouble()
        var sumB = 0.0; var wB = 0.0; var best = 0.0; var th = 128
        for (i in 0..255) {
            wB += hist[i]; if (wB == 0.0) continue
            val wF = total - wB; if (wF == 0.0) break
            sumB += i * hist[i].toDouble()
            val mB = sumB / wB; val mF = (sum - sumB) / wF
            val between = wB * wF * (mB - mF) * (mB - mF)
            if (between > best) { best = between; th = i }
        }
        return th
    }

    /** Value at percentile p (0..1) of a luminance array (sampled). */
    fun percentile(g: ByteArray, p: Float): Int {
        val hist = IntArray(256); var n = 0
        val step = max(1, g.size / 200_000)
        var i = 0; while (i < g.size) { hist[u(g[i])]++; n++; i += step }
        val target = n * p; var acc = 0
        for (v in 0..255) { acc += hist[v]; if (acc >= target) return v }
        return 255
    }

    /**
     * Skew angle (degrees) of text lines, by projection profiles.
     * Positive = lines go down to the right (y grows with x, image y axis pointing down);
     * the image is straightened by rotating it by -angle. Returns 0 when there is no clear text structure.
     */
    fun detectSkew(g: ByteArray, w: Int, h: Int, maxDeg: Float = 10f): Float {
        if (w < 40 || h < 40) return 0f
        val th = min(otsu(g), 200)
        // bottom edges of dark strokes (dark pixel with a bright pixel 2 rows below): text baselines and
        // paper edges, but not the inside of a dark desk/background. Skips a 4% border.
        val mx = w / 25; val my = h / 25
        fun edge(x: Int, y: Int) = u(g[y * w + x]) < th && u(g[(y + 2) * w + x]) >= th
        var count = 0
        for (y in my until h - my - 2) for (x in mx until w - mx) if (edge(x, y)) count++
        val inner = (w - 2 * mx) * (h - 2 * my)
        if (count < inner * 0.0005 || count > inner * 0.25) return 0f
        val stride = max(1, count / 80_000)
        val xs = IntArray(count / stride + 1); val ys = IntArray(count / stride + 1)
        var n = 0; var k = 0
        for (y in my until h - my - 2) for (x in mx until w - mx) if (edge(x, y)) {
            if (k++ % stride == 0 && n < xs.size) { xs[n] = x; ys[n] = y; n++ }
        }
        val bins = w + h + 2
        val hist = IntArray(bins)
        fun score(deg: Double): Double {
            val r = Math.toRadians(deg); val s = sin(r); val c = cos(r)
            java.util.Arrays.fill(hist, 0)
            for (i in 0 until n) {
                val b = (ys[i] * c - xs[i] * s + w).toInt()
                if (b in 0 until bins) hist[b]++
            }
            var sc = 0.0; for (v in hist) sc += v.toDouble() * v
            return sc
        }
        var bestA = 0.0; var bestS = -1.0
        var a = -maxDeg.toDouble()
        while (a <= maxDeg + 1e-6) { val s = score(a); if (s > bestS) { bestS = s; bestA = a }; a += 0.5 }
        var lo = bestA - 0.5
        while (lo <= bestA + 0.5 + 1e-6) { val s = score(lo); if (s > bestS) { bestS = s; bestA = lo }; lo += 0.05 }
        // require a clear peak compared with the unrotated profile
        val s0 = score(0.0)
        if (bestS < s0 * 1.03 || abs(bestA) < 0.15) return 0f
        if (abs(bestA) > maxDeg - 0.2) return 0f   // hit the search edge: not trustworthy
        return bestA.toFloat()
    }

    /**
     * Find a bright document on a darker background. Returns 8 normalized coords
     * (TL, TR, BR, BL as x,y in 0..1) or null when no clear document is found.
     */
    fun detectQuad(g: ByteArray, w: Int, h: Int): FloatArray? {
        if (w < 20 || h < 20) return null
        val th = otsu(g)
        val lab = IntArray(w * h)
        var bestLabel = 0; var bestSize = 0; var cur = 0
        val queue = IntArray(w * h)
        for (start in 0 until w * h) {
            if (lab[start] != 0 || u(g[start]) <= th) continue
            cur++; var qh = 0; var qt = 0; queue[qt++] = start; lab[start] = cur; var size = 0
            while (qh < qt) {
                val p = queue[qh++]; size++
                val x = p % w; val y = p / w
                if (x > 0) { val q = p - 1; if (lab[q] == 0 && u(g[q]) > th) { lab[q] = cur; queue[qt++] = q } }
                if (x < w - 1) { val q = p + 1; if (lab[q] == 0 && u(g[q]) > th) { lab[q] = cur; queue[qt++] = q } }
                if (y > 0) { val q = p - w; if (lab[q] == 0 && u(g[q]) > th) { lab[q] = cur; queue[qt++] = q } }
                if (y < h - 1) { val q = p + w; if (lab[q] == 0 && u(g[q]) > th) { lab[q] = cur; queue[qt++] = q } }
            }
            if (size > bestSize) { bestSize = size; bestLabel = cur }
        }
        val area = w.toDouble() * h
        if (bestSize < area * 0.20 || bestSize > area * 0.985) return null
        // background must be clearly darker than the paper
        var inS = 0.0; var inN = 0; var outS = 0.0; var outN = 0
        for (p in 0 until w * h) if (lab[p] == bestLabel) { inS += u(g[p]); inN++ } else { outS += u(g[p]); outN++ }
        if (outN == 0 || inS / inN - outS / outN < 35) return null
        var tl = -1; var tr = -1; var br = -1; var bl = -1
        var vTl = Int.MAX_VALUE; var vBr = Int.MIN_VALUE; var vTr = Int.MIN_VALUE; var vBl = Int.MAX_VALUE
        for (p in 0 until w * h) if (lab[p] == bestLabel) {
            val x = p % w; val y = p / w
            if (x + y < vTl) { vTl = x + y; tl = p }
            if (x + y > vBr) { vBr = x + y; br = p }
            if (x - y > vTr) { vTr = x - y; tr = p }
            if (x - y < vBl) { vBl = x - y; bl = p }
        }
        val pts = intArrayOf(tl, tr, br, bl)
        val q = FloatArray(8)
        for (i in 0..3) { q[i * 2] = (pts[i] % w + 0.5f) / w; q[i * 2 + 1] = (pts[i] / w + 0.5f) / h }
        if (!convex(q)) return null
        val qa = polyArea(q) * area
        if (qa < bestSize * 0.75 || qa > bestSize * 1.3) return null   // not a quadrilateral-like blob
        if (qa > area * 0.97) return null                               // nothing to crop
        return q
    }

    fun polyArea(q: FloatArray): Double {
        var s = 0.0
        for (i in 0..3) { val j = (i + 1) % 4; s += q[i * 2].toDouble() * q[j * 2 + 1] - q[j * 2].toDouble() * q[i * 2 + 1] }
        return abs(s) / 2
    }

    fun convex(q: FloatArray): Boolean {
        var sign = 0
        for (i in 0..3) {
            val a = i; val b = (i + 1) % 4; val c = (i + 2) % 4
            val cross = (q[b * 2] - q[a * 2]) * (q[c * 2 + 1] - q[b * 2 + 1]) - (q[b * 2 + 1] - q[a * 2 + 1]) * (q[c * 2] - q[b * 2])
            val s = if (cross > 0) 1 else if (cross < 0) -1 else 0
            if (s == 0) return false
            if (sign == 0) sign = s else if (s != sign) return false
        }
        return true
    }

    /**
     * Combined tone curve: optional auto levels (lo/hi), then brightness (-1..1) and contrast (-1..1).
     */
    fun toneLut(lo: Int, hi: Int, brightness: Float, contrast: Float): IntArray {
        val lut = IntArray(256)
        val span = max(1, hi - lo).toFloat()
        val c = 1f + contrast.coerceIn(-0.9f, 1.5f)
        for (v in 0..255) {
            var x = (v - lo) * 255f / span
            x = (x - 128f) * c + 128f + brightness * 90f
            lut[v] = x.roundToInt().coerceIn(0, 255)
        }
        return lut
    }

    /** Auto-levels range from a luminance array; returns (0,255) when the image is already full-range or flat. */
    fun autoLevels(g: ByteArray): Pair<Int, Int> {
        val lo = min(percentile(g, 0.01f), 70)
        val hi = max(percentile(g, 0.985f), 170)
        return if (hi - lo < 60) 0 to 255 else lo to hi
    }

    /**
     * Background (paper) estimate on a small grid: grey dilation (max) to drop the ink, then box blur.
     * In: one channel of a small image (values 0..255 in IntArray). Out: same size.
     */
    fun background(ch: IntArray, w: Int, h: Int, r: Int = 2): IntArray {
        val m = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var v = 0
            for (yy in max(0, y - r)..min(h - 1, y + r)) for (xx in max(0, x - r)..min(w - 1, x + r)) v = max(v, ch[yy * w + xx])
            m[y * w + x] = v
        }
        val o = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0; var n = 0
            for (yy in max(0, y - 1)..min(h - 1, y + 1)) for (xx in max(0, x - 1)..min(w - 1, x + 1)) { s += m[yy * w + xx]; n++ }
            o[y * w + x] = max(1, s / n)
        }
        return o
    }

    /** Box mean of a small luminance grid with radius r (for adaptive thresholding). */
    fun boxMean(g: IntArray, w: Int, h: Int, r: Int): IntArray {
        val integ = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var row = 0L
            for (x in 0 until w) { row += g[y * w + x]; integ[(y + 1) * (w + 1) + x + 1] = integ[y * (w + 1) + x + 1] + row }
        }
        val o = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val x0 = max(0, x - r); val y0 = max(0, y - r); val x1 = min(w - 1, x + r); val y1 = min(h - 1, y + r)
            val cnt = (x1 - x0 + 1) * (y1 - y0 + 1)
            val sum = integ[(y1 + 1) * (w + 1) + x1 + 1] - integ[y0 * (w + 1) + x1 + 1] - integ[(y1 + 1) * (w + 1) + x0] + integ[y0 * (w + 1) + x0]
            o[y * w + x] = (sum / cnt).toInt()
        }
        return o
    }

    /** Bilinear sample of a small grid (gw x gh) at full-image position (x, y) of an image (W x H). */
    fun sample(grid: IntArray, gw: Int, gh: Int, x: Int, y: Int, W: Int, H: Int): Int {
        val fx = ((x + 0.5f) * gw / W - 0.5f).coerceIn(0f, (gw - 1).toFloat())
        val fy = ((y + 0.5f) * gh / H - 0.5f).coerceIn(0f, (gh - 1).toFloat())
        val x0 = fx.toInt(); val y0 = fy.toInt(); val x1 = min(gw - 1, x0 + 1); val y1 = min(gh - 1, y0 + 1)
        val ax = fx - x0; val ay = fy - y0
        val a = grid[y0 * gw + x0] * (1 - ax) + grid[y0 * gw + x1] * ax
        val b = grid[y1 * gw + x0] * (1 - ax) + grid[y1 * gw + x1] * ax
        return (a * (1 - ay) + b * ay).roundToInt()
    }
}
