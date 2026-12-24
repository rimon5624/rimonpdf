package com.rimon.pdf.pdf

import com.tom_roush.pdfbox.contentstream.PDContentStream
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Really removes page content from a document.
 *
 * Detaching a page from the page tree is not enough: bookmarks, form fields, tags and resource dictionaries shared
 * with other pages can still point at the old objects, and everything that is reachable is written to the saved file.
 * So the old page dictionary itself is emptied, and the other paths to its content are cut.
 */
object PdfPurge {
    private val STRUCT = COSName.getPDFName("StructTreeRoot")
    private val MARK_INFO = COSName.getPDFName("MarkInfo")
    private val ACRO = COSName.getPDFName("AcroForm")
    private val FIELDS = COSName.getPDFName("Fields")
    private val KIDS = COSName.getPDFName("Kids")
    private val XFA = COSName.getPDFName("XFA")
    private val CO = COSName.getPDFName("CO")
    private val ANNOTS = COSName.getPDFName("Annots")
    private val P = COSName.getPDFName("P")
    private val XOBJ = COSName.getPDFName("XObject")
    private val RES = COSName.getPDFName("Resources")
    private val AP = COSName.getPDFName("AP")
    private val SUBTYPE = COSName.getPDFName("Subtype")

    private fun <T> idSet(): MutableSet<T> = Collections.newSetFromMap(IdentityHashMap())
    private fun deref(b: COSBase?): COSBase? = if (b is COSObject) b.`object` else b

    /** Empties [page] in place (it stays in the page tree, so bookmarks still lead to it) and gives it a new size. */
    fun blank(doc: PDDocument, page: PDPage, w: Float, h: Float): PDPage {
        val d = page.cosObject
        val gone = contentOf(page)
        cutForms(doc, page)
        val parent = d.getItem(COSName.PARENT)
        d.clear()
        d.setItem(COSName.TYPE, COSName.PAGE)
        if (parent != null) d.setItem(COSName.PARENT, parent)
        val np = PDPage(d)
        np.mediaBox = PDRectangle(w, h); np.cropBox = PDRectangle(w, h); np.rotation = 0
        np.resources = PDResources()
        finish(doc, gone)
        return np
    }

    /** Removes the pages from the document together with their content. */
    fun remove(doc: PDDocument, pages: Collection<Int>) {
        val list = pages.toSortedSet().filter { it in 0 until doc.numberOfPages }.map { doc.getPage(it) }
        if (list.isEmpty()) return
        val gone = idSet<COSBase>()
        list.forEach { gone.addAll(contentOf(it)); cutForms(doc, it) }
        list.forEach { doc.removePage(it) }
        list.forEach { it.cosObject.clear() }
        finish(doc, gone)
    }

    /** Removes form fields whose widgets were deleted (otherwise the typed value stays in the file). */
    fun removeWidgets(doc: PDDocument, widgets: Collection<COSDictionary>) {
        val set = idSet<COSDictionary>().apply { addAll(widgets) }
        prune(doc) { f -> f in set }
    }

    private fun cutForms(doc: PDDocument, page: PDPage) {
        val pd = page.cosObject
        val set = idSet<COSDictionary>()
        (deref(pd.getItem(ANNOTS)) as? COSArray)?.forEach { (deref(it) as? COSDictionary)?.let { a -> set.add(a) } }
        prune(doc) { f -> f in set || deref(f.getItem(P)) === pd }
        set.forEach { it.clear() }
    }

    private fun prune(doc: PDDocument, dead: (COSDictionary) -> Boolean) {
        val form = deref(doc.documentCatalog.cosObject.getItem(ACRO)) as? COSDictionary ?: return
        var changed = false
        val seen = idSet<COSArray>()
        fun walk(arr: COSArray) {
            if (!seen.add(arr)) return
            for (i in arr.size() - 1 downTo 0) {
                val f = deref(arr.get(i)) as? COSDictionary ?: continue
                if (dead(f)) { arr.remove(i); f.clear(); changed = true; continue }
                val kids = deref(f.getItem(KIDS)) as? COSArray ?: continue
                val had = kids.size()
                walk(kids)
                if (had > 0 && kids.size() == 0) { arr.remove(i); f.clear(); changed = true }
            }
        }
        (deref(form.getItem(FIELDS)) as? COSArray)?.let { walk(it) }
        if (changed) { form.removeItem(XFA); form.removeItem(CO) }
    }

    /** XObjects (pictures, forms) used by a page, including nested ones. */
    private fun contentOf(page: PDPage): MutableSet<COSBase> {
        val out = idSet<COSBase>()
        fun res(r: COSDictionary?) {
            val xo = deref(r?.getItem(XOBJ)) as? COSDictionary ?: return
            for (k in xo.keySet().toList()) {
                val s = deref(xo.getItem(k)) as? COSStream ?: continue
                if (out.add(s)) res(deref(s.getItem(RES)) as? COSDictionary)
            }
        }
        try { res(page.resources?.cosObject) } catch (e: Exception) { }
        return out
    }

    private fun finish(doc: PDDocument, gone: Set<COSBase>) {
        // tags may hold the text itself (ActualText / Alt)
        doc.documentCatalog.cosObject.apply { removeItem(STRUCT); removeItem(MARK_INFO) }
        dropShared(doc, gone)
    }

    /** Many files share one resource dictionary between all pages: drop entries that only the removed page used. */
    private fun dropShared(doc: PDDocument, gone: Set<COSBase>) {
        if (gone.isEmpty()) return
        val used = IdentityHashMap<COSDictionary, MutableSet<String>?>()   // XObject dictionary → names in use (null = unknown, keep all)
        val visited = idSet<COSBase>()
        fun scan(cs: PDContentStream, resDict: COSDictionary?) {
            val xo = deref(resDict?.getItem(XOBJ)) as? COSDictionary ?: return
            if (!used.containsKey(xo)) used[xo] = HashSet()
            val names = HashSet<String>()
            val ok = try {
                val p = PDFStreamParser(cs)
                var prev: Any? = null
                var t = p.parseNextToken()
                while (t != null) {
                    if (t is Operator && t.name == "Do") (prev as? COSName)?.let { names.add(it.name) }
                    prev = t; t = p.parseNextToken()
                }
                true
            } catch (e: Exception) { false }
            if (!ok) used[xo] = null else used[xo]?.addAll(names)
            for (n in names) {
                val s = deref(xo.getItem(COSName.getPDFName(n))) as? COSStream ?: continue
                if (s.getCOSName(SUBTYPE)?.name != "Form" || !visited.add(s)) continue
                scan(PDFormXObject(s), deref(s.getItem(RES)) as? COSDictionary ?: resDict)
            }
        }
        for (pg in doc.pages) {
            val r = try { pg.resources?.cosObject } catch (e: Exception) { null }
            val xo = deref(r?.getItem(XOBJ)) as? COSDictionary ?: continue
            if (xo.keySet().none { deref(xo.getItem(it)) in gone } && !used.containsKey(xo)) continue
            scan(pg, r)
            (deref(pg.cosObject.getItem(ANNOTS)) as? COSArray)?.forEach { a ->
                val n = deref((deref((deref(a) as? COSDictionary)?.getItem(AP)) as? COSDictionary)?.getItem(COSName.N))
                val streams = when (n) { is COSStream -> listOf(n); is COSDictionary -> n.keySet().mapNotNull { deref(n.getItem(it)) as? COSStream }; else -> emptyList() }
                streams.forEach { s -> if (visited.add(s)) scan(PDFormXObject(s), deref(s.getItem(RES)) as? COSDictionary ?: r) }
            }
        }
        for ((xo, names) in used) {
            if (names == null) continue
            for (k in xo.keySet().toList()) if (k.name !in names && deref(xo.getItem(k)) in gone) xo.removeItem(k)
        }
    }
}
