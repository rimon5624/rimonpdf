package com.rimon.pdf.pdf

import android.graphics.PointF
import android.graphics.RectF
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** JSON form of unsaved work (annotations, scan pages) so it survives the app being closed by the system. */
object Json {
    private fun f(v: Float) = v.toDouble()
    private fun r(x: RectF) = JSONArray().put(f(x.left)).put(f(x.top)).put(f(x.right)).put(f(x.bottom))
    private fun rect(a: JSONArray) = RectF(fl(a, 0), fl(a, 1), fl(a, 2), fl(a, 3))
    private fun fl(a: JSONArray, i: Int) = a.getDouble(i).toFloat()
    private fun pts(l: List<PointF>) = JSONArray().apply { l.forEach { put(f(it.x)); put(f(it.y)) } }
    private fun points(a: JSONArray) = (0 until a.length() / 2).map { PointF(fl(a, it * 2), fl(a, it * 2 + 1)) }
    private fun JSONObject.fl(k: String) = getDouble(k).toFloat()

    fun annots(list: List<Annot>) = JSONArray().apply { list.forEach { put(annot(it)) } }

    private fun annot(a: Annot): JSONObject {
        val o = JSONObject().put("p", a.page).put("c", a.color)
        when (a) {
            is Annot.Ink -> {
                o.put("t", "ink").put("w", f(a.width)).put("o", f(a.opacity)).put("s", JSONArray().apply { a.strokes.forEach { put(pts(it)) } })
                a.pressures?.let { pr -> o.put("pr", JSONArray().apply { pr.forEach { l -> put(JSONArray().apply { l.forEach { put(f(it)) } }) } }) }
            }
            is Annot.Markup -> o.put("t", "markup").put("k", a.type.name).put("x", a.text).put("r", JSONArray().apply { a.rects.forEach { put(r(it)) } })
            is Annot.Shape -> { o.put("t", "shape").put("k", a.type.name).put("s", pts(listOf(a.start, a.end))).put("w", f(a.width)).put("o", f(a.opacity)); a.fillColor?.let { o.put("f", it) } }
            is Annot.FreeText -> o.put("t", "text").put("r", r(a.rect)).put("x", a.text).put("z", f(a.fontSize)).put("b", a.bold)
            is Annot.Note -> o.put("t", "note").put("s", pts(listOf(a.at))).put("x", a.text)
            is Annot.Image -> o.put("t", "image").put("r", r(a.rect)).put("i", a.imagePath).put("g", a.isSignature)
            is Annot.Stamp -> o.put("t", "stamp").put("r", r(a.rect)).put("x", a.text)
            is Annot.Replace -> o.put("t", "replace").put("r", r(a.cover)).put("x", a.text).put("z", f(a.fontSize)).put("b", a.bold)
            is Annot.Redact -> o.put("t", "redact").put("r", r(a.rect))
            is Annot.Measure -> o.put("t", "measure").put("s", pts(a.points)).put("k", a.closed).put("x", a.label).put("w", f(a.width))
        }
        return o
    }

    /** Annotations get new ids (the id counter restarts with the process). An unreadable item is skipped, not fatal. */
    fun annots(a: JSONArray): List<Annot> = (0 until a.length()).mapNotNull { i -> try { annot(a.getJSONObject(i)) } catch (e: Exception) { null } }

    private fun annot(o: JSONObject): Annot? {
        val id = nextAnnotId(); val p = o.getInt("p"); val c = o.getInt("c")
        fun rc() = rect(o.getJSONArray("r"))
        fun s() = points(o.getJSONArray("s"))
        return when (o.getString("t")) {
            "ink" -> {
                val st = o.getJSONArray("s")
                val pr = o.optJSONArray("pr")?.let { x -> (0 until x.length()).map { i -> val l = x.getJSONArray(i); (0 until l.length()).map { fl(l, it) } } }
                Annot.Ink(id, p, c, (0 until st.length()).map { points(st.getJSONArray(it)) }, o.fl("w"), o.fl("o"), pr)
            }
            "markup" -> { val x = o.getJSONArray("r"); Annot.Markup(id, p, c, MarkupType.valueOf(o.getString("k")), (0 until x.length()).map { rect(x.getJSONArray(it)) }, o.getString("x")) }
            "shape" -> { val q = s(); Annot.Shape(id, p, c, ShapeType.valueOf(o.getString("k")), q[0], q[1], o.fl("w"), if (o.has("f")) o.getInt("f") else null, o.fl("o")) }
            "text" -> Annot.FreeText(id, p, c, rc(), o.getString("x"), o.fl("z"), o.getBoolean("b"))
            "note" -> Annot.Note(id, p, c, s()[0], o.getString("x"))
            "image" -> Annot.Image(id, p, c, rc(), o.getString("i"), o.getBoolean("g"))
            "stamp" -> Annot.Stamp(id, p, c, rc(), o.getString("x"))
            "replace" -> Annot.Replace(id, p, c, rc(), o.getString("x"), o.fl("z"), o.getBoolean("b"))
            "redact" -> Annot.Redact(id, p, c, rc())
            "measure" -> Annot.Measure(id, p, c, s(), o.getBoolean("k"), o.getString("x"), o.fl("w"))
            else -> null
        }
    }

    fun pages(list: List<ScanPage>) = JSONArray().apply {
        list.forEach { p ->
            val e = p.edit
            put(JSONObject().put("u", p.src.toString()).put("ac", e.autoCrop).put("r9", e.rot90).put("an", f(e.angle)).put("ds", e.autoDeskew)
                .put("fl", e.flatten).put("lv", e.autoLevels).put("br", f(e.brightness)).put("co", f(e.contrast)).put("sh", f(e.sharpen)).put("fi", e.filter.name)
                .apply { e.quad?.let { q -> put("q", JSONArray().apply { q.forEach { put(f(it)) } }) } })
        }
    }

    fun pages(a: JSONArray): List<ScanPage> = (0 until a.length()).map { i ->
        val o = a.getJSONObject(i)
        ScanPage(Uri.parse(o.getString("u")), PageEdit(
            quad = o.optJSONArray("q")?.let { q -> (0 until q.length()).map { fl(q, it) } }, autoCrop = o.getBoolean("ac"), rot90 = o.getInt("r9"), angle = o.fl("an"),
            autoDeskew = o.getBoolean("ds"), flatten = o.getBoolean("fl"), autoLevels = o.getBoolean("lv"), brightness = o.fl("br"), contrast = o.fl("co"),
            sharpen = o.fl("sh"), filter = PageFilter.valueOf(o.getString("fi"))))
    }
}
