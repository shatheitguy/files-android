package com.photos.files.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.w3c.dom.Document
import org.w3c.dom.Element

/** Position in slide units (EMU). */
data class PFrame(val x: Float, val y: Float, val w: Float, val h: Float, val rot: Float = 0f, val flipH: Boolean = false, val flipV: Boolean = false)

sealed class PFill {
    data class Solid(val color: Int) : PFill()
    data class Image(val part: String) : PFill()
    data object None : PFill()
}

class PRun(val text: String, val sizePt: Float, val bold: Boolean, val italic: Boolean, val underline: Boolean, val strike: Boolean, val color: Int)

class PPara(val runs: List<PRun>, val align: Int, val bullet: String?, val level: Int, val indentEmu: Float, val emptySizePt: Float, val emptyColor: Int) {
    val text: String get() = runs.joinToString("") { it.text }
}

class PText(val paras: List<PPara>, val anchor: Int, val insets: FloatArray, val fontScale: Float, val vertical: Boolean)

sealed class PShape(val frame: PFrame)

class PGeom(
    frame: PFrame,
    val geom: String,
    val fill: PFill?,
    val line: Int?,
    val lineW: Float,
    val text: PText?,
    val txBody: Element?,
    val label: String,
    val adj: Float?,
) : PShape(frame) {
    val editable get() = txBody != null
    /** Paragraphs joined by new lines, line breaks inside a paragraph as U+2028. */
    val originalText: String = text?.paras?.joinToString("\n") { it.text } ?: ""
    var edit by mutableStateOf<String?>(null)
}

class PPic(frame: PFrame, val part: String, val crop: FloatArray) : PShape(frame)
class PLine(frame: PFrame, val color: Int, val w: Float) : PShape(frame)
class PCell(val text: PText?, val fill: Int?, val span: Int)
class PTable(frame: PFrame, val rows: List<Pair<Float, List<PCell>>>, val cols: List<Float>) : PShape(frame)
class PBox(frame: PFrame, val label: String) : PShape(frame)

class PSlide(val index: Int, val part: String, val dom: Document, val bg: PFill, val layers: List<PShape>, val shapes: List<PShape>, val hidden: Boolean) {
    val editables: List<PGeom> get() = shapes.filterIsInstance<PGeom>().filter { it.editable }
}

class PDeck(val pkg: Pkg, val cx: Float, val cy: Float, val slides: List<PSlide>) {
    val dirty get() = slides.any { s -> s.editables.any { it.edit != null && it.edit != it.originalText } }

    /** Writes edited text into the slides' XML; returns the changed parts. */
    fun saveParts(): Map<String, ByteArray> {
        val out = HashMap<String, ByteArray>()
        for (s in slides) {
            val changed = s.editables.filter { it.edit != null && it.edit != it.originalText }
            if (changed.isEmpty()) continue
            for (g in changed) PText2Xml.apply(g.txBody!!, g.edit!!)
            out[s.part] = Ox.serialize(s.dom)
        }
        return out
    }

    companion object {
        fun load(pkg: Pkg): PDeck = PptxReader(pkg).read()
    }
}

/** Puts edited text back into a shape's text body, keeping each paragraph's and run's formatting where it can. */
object PText2Xml {
    private fun segs(p: Element) = p.kids().filter { it.ln == "r" || it.ln == "br" || it.ln == "fld" }
    private fun segText(e: Element) = if (e.ln == "br") " " else e.kid("t")?.textContent ?: ""
    fun paraText(p: Element) = segs(p).joinToString("") { segText(it) }

    fun apply(body: Element, text: String) {
        val doc = body.ownerDocument
        val pf = body.kid("p")?.pfx ?: "a:"
        val olds = body.kids("p")
        val news = text.split('\n')
        val ot = olds.map { paraText(it) }
        val lim = minOf(olds.size, news.size)
        var pre = 0
        while (pre < lim && ot[pre] == news[pre]) pre++
        var suf = 0
        while (suf < lim - pre && ot[olds.size - 1 - suf] == news[news.size - 1 - suf]) suf++
        val oldMid = olds.subList(pre, olds.size - suf)
        val newMid = news.subList(pre, news.size - suf)
        val anchor = olds.getOrNull(olds.size - suf).takeIf { suf > 0 }
        val template = oldMid.lastOrNull() ?: olds.getOrNull(pre - 1) ?: olds.firstOrNull()
        for (k in 0 until maxOf(oldMid.size, newMid.size)) {
            when {
                k < oldMid.size && k < newMid.size -> setPara(oldMid[k], newMid[k], pf)
                k < newMid.size -> {
                    val np = if (template != null) (template.cloneNode(true) as Element).also { t -> segs(t).forEach { t.removeChild(it) } }
                    else doc.createElement(pf + "p")
                    if (anchor != null) body.insertBefore(np, anchor) else body.appendChild(np)
                    setPara(np, newMid[k], pf)
                }
                else -> if (body.kids("p").size > 1) body.removeChild(oldMid[k])
                    else segs(oldMid[k]).forEach { oldMid[k].removeChild(it) }
            }
        }
    }

    private fun rPrFrom(p: Element, pf: String): Element? {
        val doc = p.ownerDocument
        p.kids("r").firstOrNull()?.kid("rPr")?.let { return it.cloneNode(true) as Element }
        val end = p.kid("endParaRPr") ?: return null
        val r = doc.createElement(pf + "rPr")
        val at = end.attributes
        for (i in 0 until at.length) r.setAttribute(at.item(i).nodeName, at.item(i).nodeValue)
        for (k in end.kids()) r.appendChild(k.cloneNode(true))
        return r
    }

    private fun setPara(p: Element, text: String, pf: String) {
        val segs = segs(p)
        val old = segs.joinToString("") { segText(it) }
        if (old == text) return
        val doc = p.ownerDocument
        val runs = segs.filter { it.ln != "br" }
        if (segs.none { it.ln == "br" } && !text.contains(' ') && runs.isNotEmpty()) {
            var a = 0
            val lim = minOf(old.length, text.length)
            while (a < lim && old[a] == text[a]) a++
            var s = 0
            while (s < lim - a && old[old.length - 1 - s] == text[text.length - 1 - s]) s++
            val ins = text.substring(a, text.length - s)
            val delEnd = old.length - s
            // Typed text joins the run of the character before it.
            var target: Element? = null
            var pos = 0
            for (e in runs) {
                val len = segText(e).length
                if (target == null && (if (a > 0) a - 1 < pos + len else true)) target = e
                pos += len
            }
            target = target ?: runs.last()
            pos = 0
            for (e in runs) {
                val t = segText(e)
                val start = pos
                pos += t.length
                val left = t.substring(0, (a - start).coerceIn(0, t.length))
                val right = t.substring((delEnd - start).coerceIn(0, t.length))
                val nt = left + (if (e === target) ins else "") + right
                if (nt == t) continue
                if (nt.isEmpty() && e !== target && e.ln == "r") { p.removeChild(e); continue }
                val tEl = e.kid("t") ?: doc.createElement(pf + "t").also { e.appendChild(it) }
                tEl.textContent = nt
            }
            return
        }
        // Rebuild: one run per line, styled like the first run.
        val rPr = rPrFrom(p, pf)
        segs.forEach { p.removeChild(it) }
        val end = p.kid("endParaRPr")
        val pieces = text.split(' ')
        pieces.forEachIndexed { i, piece ->
            if (i > 0) {
                val br = doc.createElement(pf + "br")
                rPr?.let { br.appendChild(it.cloneNode(true)) }
                if (end != null) p.insertBefore(br, end) else p.appendChild(br)
            }
            if (piece.isNotEmpty()) {
                val r = doc.createElement(pf + "r")
                rPr?.let { r.appendChild(it.cloneNode(true)) }
                val t = doc.createElement(pf + "t")
                t.textContent = piece
                r.appendChild(t)
                if (end != null) p.insertBefore(r, end) else p.appendChild(r)
            }
        }
    }
}

private class Xf(val ax: Float = 1f, val bx: Float = 0f, val ay: Float = 1f, val by: Float = 0f) {
    fun frame(x: Float, y: Float, w: Float, h: Float, rot: Float, fh: Boolean, fv: Boolean) =
        PFrame(ax * x + bx, ay * y + by, ax * w, ay * h, rot, fh, fv)
    /** Child coordinates of a group inside this transform. */
    fun group(off: Pair<Float, Float>, ext: Pair<Float, Float>, chOff: Pair<Float, Float>, chExt: Pair<Float, Float>): Xf {
        val sx = if (chExt.first != 0f) ext.first / chExt.first else 1f
        val sy = if (chExt.second != 0f) ext.second / chExt.second else 1f
        // child → group: X = off + (x - chOff) * s ; then → this.
        val gx = off.first - chOff.first * sx
        val gy = off.second - chOff.second * sy
        return Xf(ax * sx, ax * gx + bx, ay * sy, ay * gy + by)
    }
}

private class Part(val path: String, val root: Element, val rels: Map<String, Ox.Rel>)

private class PptxReader(val pkg: Pkg) {
    private var theme: Map<String, Int> = Ox.defaultTheme
    private var clrMap: Map<String, String> = mapOf("bg1" to "lt1", "tx1" to "dk1", "bg2" to "lt2", "tx2" to "dk2")
    private var defaultTextStyle: Element? = null
    private val parts = HashMap<String, Part?>()

    private fun part(path: String): Part? = parts.getOrPut(path) {
        runCatching { pkg.dom(path)?.documentElement?.let { Part(path, it, Ox.rels(pkg, path)) } }.getOrNull()
    }

    private fun relTarget(p: Part, type: String) = p.rels.values.firstOrNull { it.type.endsWith("/$type") }?.target

    fun read(): PDeck {
        val main = Ox.mainPart(pkg, "ppt/presentation.xml")
        val pres = part(main) ?: error("No presentation")
        val sz = pres.root.kid("sldSz")
        val cx = sz?.a("cx")?.toFloatOrNull() ?: 12192000f
        val cy = sz?.a("cy")?.toFloatOrNull() ?: 6858000f
        defaultTextStyle = pres.root.kid("defaultTextStyle")
        val ids = pres.root.kid("sldIdLst")?.kids("sldId") ?: emptyList()
        val slides = ArrayList<PSlide>()
        for (id in ids) {
            val target = pres.rels[id.ap("id") ?: continue]?.target ?: continue
            val s = runCatching { readSlide(slides.size, target) }.getOrNull() ?: continue
            slides.add(s)
        }
        if (slides.isEmpty() && ids.isNotEmpty()) error("No slides could be read")
        return PDeck(pkg, cx, cy, slides)
    }

    private lateinit var layout: Part
    private var master: Part? = null

    private fun readSlide(index: Int, path: String): PSlide {
        val doc = pkg.dom(path) ?: error("missing slide")
        val slide = Part(path, doc.documentElement, Ox.rels(pkg, path))
        val lay = relTarget(slide, "slideLayout")?.let { part(it) }
        val mas = lay?.let { relTarget(it, "slideMaster") }?.let { part(it) }
        master = mas
        layout = lay ?: slide
        mas?.root?.kid("clrMap")?.let { m ->
            val map = HashMap<String, String>()
            val at = m.attributes
            for (i in 0 until at.length) map[at.item(i).nodeName] = at.item(i).nodeValue
            clrMap = map
        }
        lay?.root?.path("clrMapOvr", "overrideClrMapping")?.let { m ->
            val map = HashMap(clrMap)
            val at = m.attributes
            for (i in 0 until at.length) map[at.item(i).nodeName] = at.item(i).nodeValue
            clrMap = map
        }
        theme = mas?.let { relTarget(it, "theme") }?.let { Ox.themeColors(pkg, it) } ?: Ox.defaultTheme

        val bg = bgOf(slide) ?: lay?.let { bgOf(it) } ?: mas?.let { bgOf(it) } ?: PFill.Solid(0xFFFFFFFF.toInt())
        val layers = ArrayList<PShape>()
        val showMaster = slide.root.a("showMasterSp") != "0" && lay?.root?.a("showMasterSp") != "0"
        if (mas != null && showMaster) tree(mas, mas.root.path("cSld", "spTree"), Xf(), layers, skipPh = true, editable = false)
        if (lay != null && slide.root.a("showMasterSp") != "0") tree(lay, lay.root.path("cSld", "spTree"), Xf(), layers, skipPh = true, editable = false)
        val shapes = ArrayList<PShape>()
        tree(slide, slide.root.path("cSld", "spTree"), Xf(), shapes, skipPh = false, editable = true)
        return PSlide(index, path, doc, bg, layers, shapes, slide.root.a("show") == "0")
    }

    // ---------- Colours and fills ----------

    fun color(holder: Element?, ph: Int? = null): Int? {
        holder ?: return null
        val c = holder.kids().firstOrNull { it.ln in setOf("srgbClr", "schemeClr", "sysClr", "prstClr", "scrgbClr", "hslClr") } ?: return null
        var base: Int = when (c.ln) {
            "srgbClr" -> Ox.parseColor(c.a("val")) ?: return null
            "sysClr" -> Ox.parseColor(c.a("lastClr")) ?: if (c.a("val") == "window") 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
            "schemeClr" -> {
                val v = c.a("val") ?: return null
                if (v == "phClr") ph ?: 0xFF000000.toInt() else theme[clrMap[v] ?: v] ?: theme[v] ?: return null
            }
            "prstClr" -> when (c.a("val")) {
                "white" -> 0xFFFFFFFF; "black" -> 0xFF000000; "red" -> 0xFFFF0000; "green" -> 0xFF008000; "blue" -> 0xFF0000FF
                "yellow" -> 0xFFFFFF00; "gray", "grey" -> 0xFF808080; "orange" -> 0xFFFFA500; else -> 0xFF000000
            }.toInt()
            "scrgbClr" -> {
                fun ch(k: String) = ((c.a(k)?.toFloatOrNull() ?: 0f) / 100000f * 255).toInt().coerceIn(0, 255)
                (0xFF shl 24) or (ch("r") shl 16) or (ch("g") shl 8) or ch("b")
            }
            else -> {
                Ox.fromHsl((c.a("hue")?.toFloatOrNull() ?: 0f) / 21600000f, (c.a("sat")?.toFloatOrNull() ?: 0f) / 100000f, (c.a("lum")?.toFloatOrNull() ?: 0f) / 100000f)
            }
        }
        var mod = 1f; var off = 0f
        var alpha = 255
        for (m in c.kids()) {
            val v = (m.a("val")?.toFloatOrNull() ?: continue) / 100000f
            when (m.ln) {
                "lumMod" -> mod = v
                "lumOff" -> off = v
                "tint" -> base = mix(base, 0xFFFFFFFF.toInt(), v)
                "shade" -> base = mix(base, 0xFF000000.toInt(), v)
                "alpha" -> alpha = (v * 255).toInt().coerceIn(0, 255)
            }
        }
        if (mod != 1f || off != 0f) base = Ox.lum(base, mod, off)
        return (base and 0xFFFFFF) or (alpha shl 24)
    }

    /** Keeps [keep] of [c], the rest moves toward [to]. */
    private fun mix(c: Int, to: Int, keep: Float): Int {
        fun ch(x: Int, s: Int) = (x shr s) and 0xFF
        fun m(s: Int) = (ch(c, s) * keep + ch(to, s) * (1 - keep)).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (m(16) shl 16) or (m(8) shl 8) or m(0)
    }

    private fun fillOf(p: Part, spPr: Element?, ph: Int? = null): PFill? {
        spPr ?: return null
        for (k in spPr.kids()) when (k.ln) {
            "noFill" -> return PFill.None
            "solidFill" -> return color(k, ph)?.let { PFill.Solid(it) }
            "gradFill" -> return k.kid("gsLst")?.kids("gs")?.firstOrNull()?.let { color(it, ph) }?.let { PFill.Solid(it) }
            "pattFill" -> return color(k.kid("fgClr"), ph)?.let { PFill.Solid(it) }
            "blipFill" -> return k.kid("blip")?.ap("embed")?.let { p.rels[it]?.target }?.let { PFill.Image(it) }
        }
        return null
    }

    private fun bgOf(p: Part): PFill? {
        val bg = p.root.path("cSld", "bg") ?: return null
        bg.kid("bgPr")?.let { return fillOf(p, it) }
        bg.kid("bgRef")?.let { r -> return color(r)?.let { PFill.Solid(it) } }
        return null
    }

    // ---------- Shapes ----------

    private fun xfrmOf(spPr: Element?): Element? = spPr?.kid("xfrm")

    private fun pt(e: Element?, a: String, b: String): Pair<Float, Float>? =
        e?.let { (it.a(a)?.toFloatOrNull() ?: return null) to (it.a(b)?.toFloatOrNull() ?: return null) }

    private fun phOf(sp: Element): Element? = sp.kids().firstOrNull { it.ln.startsWith("nv") }?.kid("nvPr")?.kid("ph")

    /** The matching placeholder on the layout, then on the master. */
    private fun inherited(ph: Element): Pair<Element?, Element?> {
        val type = ph.a("type") ?: "obj"
        val idx = ph.a("idx")
        fun find(p: Part?, types: Set<String>, useIdx: Boolean): Element? {
            val tree = p?.root?.path("cSld", "spTree") ?: return null
            val all = tree.findAll("sp")
            return all.firstOrNull { s -> val q = phOf(s) ?: return@firstOrNull false; useIdx && idx != null && q.a("idx") == idx }
                ?: all.firstOrNull { s -> val q = phOf(s) ?: return@firstOrNull false; (q.a("type") ?: "obj") in types }
        }
        val lay = find(layout, setOf(type), true)
        val mt = when (type) { "ctrTitle", "title" -> setOf("title"); "subTitle", "obj", "body" -> setOf("body"); else -> setOf(type) }
        val mas = find(master, mt, false)
        return lay to mas
    }

    private fun textKind(ph: Element?): String = when (ph?.a("type")) {
        null -> if (ph == null) "other" else "body"
        "title", "ctrTitle" -> "title"
        "dt", "ftr", "sldNum", "hdr" -> "other"
        else -> "body"
    }

    private fun tree(p: Part, root: Element?, xf: Xf, out: MutableList<PShape>, skipPh: Boolean, editable: Boolean) {
        root ?: return
        for (k0 in root.kids()) {
            val k = if (k0.ln == "AlternateContent") (k0.kid("Fallback") ?: k0.kid("Choice"))?.kids()?.firstOrNull() ?: continue else k0
            runCatching {
                when (k.ln) {
                    "sp" -> {
                        val ph = phOf(k)
                        if (skipPh && ph != null) return@runCatching
                        shape(p, k, ph, xf, editable)?.let { out.add(it) }
                    }
                    "pic" -> pic(p, k, xf)?.let { out.add(it) }
                    "cxnSp" -> {
                        val spPr = k.kid("spPr")
                        val f = frameOf(xfrmOf(spPr), xf) ?: return@runCatching
                        val ln = spPr?.kid("ln")
                        val col = if (ln?.kid("noFill") != null) null else color(ln?.kid("solidFill")) ?: k.kid("style")?.kid("lnRef")?.let { color(it) }
                        if (col != null) out.add(PLine(f, col, ln?.a("w")?.toFloatOrNull() ?: 12700f))
                    }
                    "grpSp" -> {
                        val gx = k.kid("grpSpPr")?.kid("xfrm")
                        val off = pt(gx?.kid("off"), "x", "y"); val ext = pt(gx?.kid("ext"), "cx", "cy")
                        val chOff = pt(gx?.kid("chOff"), "x", "y"); val chExt = pt(gx?.kid("chExt"), "cx", "cy")
                        val inner = if (off != null && ext != null && chOff != null && chExt != null) xf.group(off, ext, chOff, chExt) else xf
                        tree(p, k, inner, out, skipPh, editable)
                    }
                    "graphicFrame" -> {
                        val f = frameOf(k.kid("xfrm"), xf) ?: return@runCatching
                        val tbl = k.find("tbl")
                        if (tbl != null) out.add(table(tbl, f))
                        else {
                            val uri = k.find("graphicData")?.a("uri") ?: ""
                            out.add(PBox(f, when { uri.contains("chart") -> "Chart"; uri.contains("diagram") -> "SmartArt"; else -> "Object" }))
                        }
                    }
                }
            }
        }
    }

    private fun frameOf(x: Element?, xf: Xf): PFrame? {
        x ?: return null
        val off = pt(x.kid("off"), "x", "y") ?: return null
        val ext = pt(x.kid("ext"), "cx", "cy") ?: return null
        return xf.frame(off.first, off.second, ext.first, ext.second, (x.a("rot")?.toFloatOrNull() ?: 0f) / 60000f, x.a("flipH") == "1", x.a("flipV") == "1")
    }

    private fun pic(p: Part, k: Element, xf: Xf): PShape? {
        val spPr = k.kid("spPr")
        var x = xfrmOf(spPr)
        if (x == null) phOf(k)?.let { ph -> inherited(ph).let { (l, m) -> x = xfrmOf(l?.kid("spPr")) ?: xfrmOf(m?.kid("spPr")) } }
        val f = frameOf(x, xf) ?: return null
        val blipFill = k.kid("blipFill")
        val target = blipFill?.kid("blip")?.ap("embed")?.let { p.rels[it] }?.takeIf { !it.external }?.target ?: return null
        val src = blipFill.kid("srcRect")
        fun c(n: String) = (src?.a(n)?.toFloatOrNull() ?: 0f) / 100000f
        return PPic(f, target, floatArrayOf(c("l"), c("t"), c("r"), c("b")))
    }

    private fun shape(p: Part, sp: Element, ph: Element?, xf: Xf, editable: Boolean): PShape? {
        val spPr = sp.kid("spPr")
        val (lay, mas) = if (ph != null) inherited(ph) else (null to null)
        val x = xfrmOf(spPr) ?: xfrmOf(lay?.kid("spPr")) ?: xfrmOf(mas?.kid("spPr"))
        val f = frameOf(x, xf) ?: return null
        val style = sp.kid("style")
        val fill = fillOf(p, spPr) ?: style?.kid("fillRef")?.takeIf { (it.a("idx")?.toIntOrNull() ?: 0) > 0 }?.let { r -> color(r)?.let { PFill.Solid(it) } }
        val ln = spPr?.kid("ln")
        val line = when {
            ln?.kid("noFill") != null -> null
            ln?.kid("solidFill") != null -> color(ln.kid("solidFill"))
            else -> style?.kid("lnRef")?.takeIf { (it.a("idx")?.toIntOrNull() ?: 0) > 0 }?.let { color(it) }
        }
        val lineW = ln?.a("w")?.toFloatOrNull() ?: 9525f
        val prst = spPr?.kid("prstGeom")
        val geom = prst?.a("prst") ?: if (spPr?.kid("custGeom") != null) "rect" else "rect"
        val adj = prst?.kid("avLst")?.kids("gd")?.firstOrNull()?.a("fmla")?.removePrefix("val ")?.trim()?.toFloatOrNull()?.div(100000f)
        val body = sp.kid("txBody")
        val fontRefColor = style?.kid("fontRef")?.let { color(it) }
        val text = body?.let { readText(it, ph, lay, mas, fontRefColor) }
        val hasText = text?.paras?.any { it.text.isNotBlank() } == true
        if (!hasText && (fill == null || fill == PFill.None) && line == null && !(editable && body != null && ph != null)) return null
        val label = when (ph?.a("type")) {
            "title", "ctrTitle" -> "Title"; "subTitle" -> "Subtitle"; null -> if (ph != null) "Text" else (sp.kids().firstOrNull { it.ln.startsWith("nv") }?.kid("cNvPr")?.a("name") ?: "Text")
            "body" -> "Text"; else -> ph.a("type")!!.replaceFirstChar { it.uppercase() }
        }
        return PGeom(f, geom, fill, line, lineW, text, if (editable) body else null, label, adj)
    }

    private fun table(tbl: Element, f: PFrame): PTable {
        val cols = tbl.kid("tblGrid")?.kids("gridCol")?.map { it.a("w")?.toFloatOrNull() ?: 0f } ?: emptyList()
        val rows = tbl.kids("tr").map { tr ->
            (tr.a("h")?.toFloatOrNull() ?: 0f) to tr.kids("tc").filter { it.a("hMerge") != "1" }.map { tc ->
                val fill = tc.kid("tcPr")?.kid("solidFill")?.let { color(it) }
                PCell(tc.kid("txBody")?.let { readText(it, null, null, null, null) }, fill, tc.a("gridSpan")?.toIntOrNull() ?: 1)
            }
        }
        return PTable(f, rows, cols)
    }

    // ---------- Text ----------

    private fun readText(body: Element, ph: Element?, lay: Element?, mas: Element?, fontRefColor: Int?): PText {
        val kind = textKind(ph)
        val masterStyle = master?.root?.kid("txStyles")?.kid(when (kind) { "title" -> "titleStyle"; "body" -> "bodyStyle"; else -> "otherStyle" })
        val sources = listOfNotNull(
            body.kid("lstStyle"),
            lay?.kid("txBody")?.kid("lstStyle"),
            mas?.kid("txBody")?.kid("lstStyle"),
            if (ph != null) masterStyle else defaultTextStyle,
        )
        val bodyPr = body.kid("bodyPr")
        val layBodyPr = lay?.kid("txBody")?.kid("bodyPr")
        val masBodyPr = mas?.kid("txBody")?.kid("bodyPr")
        fun bp(a: String) = bodyPr?.a(a) ?: layBodyPr?.a(a) ?: masBodyPr?.a(a)
        val anchor = when (bp("anchor")) { "ctr" -> 1; "b" -> 2; else -> 0 }
        val insets = floatArrayOf(
            bp("lIns")?.toFloatOrNull() ?: 91440f, bp("tIns")?.toFloatOrNull() ?: 45720f,
            bp("rIns")?.toFloatOrNull() ?: 91440f, bp("bIns")?.toFloatOrNull() ?: 45720f,
        )
        val scale = (bodyPr?.kid("normAutofit")?.a("fontScale")?.toFloatOrNull() ?: 100000f) / 100000f
        val vertical = bp("vert")?.let { it.startsWith("vert") || it == "eaVert" } == true
        val counters = IntArray(10)
        val paras = body.kids("p").map { p ->
            val pPr = p.kid("pPr")
            val lvl = pPr?.a("lvl")?.toIntOrNull() ?: 0
            val chain = listOfNotNull(pPr) + sources.mapNotNull { it.kid("lvl${lvl + 1}pPr") }
            fun pa(a: String) = chain.firstNotNullOfOrNull { it.a(a) }
            fun defR(a: String) = chain.firstNotNullOfOrNull { it.kid("defRPr")?.a(a) }
            val defColor = chain.firstNotNullOfOrNull { it.kid("defRPr")?.kid("solidFill")?.let { f -> color(f) } }
                ?: fontRefColor ?: theme[clrMap["tx1"] ?: "dk1"] ?: 0xFF000000.toInt()
            val align = when (pa("algn")) { "ctr" -> 1; "r" -> 2; "just", "dist" -> 3; else -> 0 }
            fun runOf(rPr: Element?, text: String): PRun {
                val sz = (rPr?.a("sz") ?: defR("sz"))?.toFloatOrNull()?.div(100f) ?: 18f
                fun flag(a: String) = (rPr?.a(a) ?: defR(a)).let { it == "1" || it == "true" }
                val u = (rPr?.a("u") ?: defR("u")).let { it != null && it != "none" }
                val strike = (rPr?.a("strike") ?: defR("strike")).let { it != null && it != "noStrike" }
                val col = rPr?.kid("solidFill")?.let { color(it) } ?: defColor
                val caps = (rPr?.a("cap") ?: defR("cap")) == "all"
                return PRun(if (caps) text.uppercase() else text, sz * scale, flag("b"), flag("i"), u, strike, col)
            }
            val runs = ArrayList<PRun>()
            for (k in p.kids()) when (k.ln) {
                "r", "fld" -> runs.add(runOf(k.kid("rPr"), k.kid("t")?.textContent ?: ""))
                "br" -> runs.add(runOf(k.kid("rPr"), " "))
            }
            val endSz = (p.kid("endParaRPr")?.a("sz") ?: defR("sz"))?.toFloatOrNull()?.div(100f) ?: 18f
            // Bullets: the first rule found wins.
            var bullet: String? = null
            for (e in chain) {
                if (e.kid("buNone") != null) break
                e.kid("buChar")?.let { bullet = it.a("char") ?: "•" }
                e.kid("buAutoNum")?.let { an ->
                    counters[lvl]++
                    for (j in lvl + 1 until 10) counters[j] = 0
                    val n = counters[lvl] - 1 + (an.a("startAt")?.toIntOrNull() ?: 1)
                    val t = an.a("type") ?: "arabicPeriod"
                    val s = when {
                        t.startsWith("alphaLc") -> ('a' + (n - 1) % 26).toString()
                        t.startsWith("alphaUc") -> ('A' + (n - 1) % 26).toString()
                        t.startsWith("romanLc") -> roman(n).lowercase()
                        t.startsWith("romanUc") -> roman(n)
                        else -> n.toString()
                    }
                    bullet = when { t.endsWith("ParenBoth") -> "($s)"; t.endsWith("ParenR") -> "$s)"; t.endsWith("Plain") -> s; else -> "$s." }
                }
                if (bullet != null) break
            }
            if (runs.none { it.text.isNotBlank() }) bullet = null
            bullet = bullet?.let { b -> if (b.length == 1 && b[0].code in 0xF000..0xF0FF) "•" else b }
            val marL = pa("marL")?.toFloatOrNull() ?: 0f
            PPara(runs, align, bullet, lvl, marL, endSz * scale, defColor)
        }
        return PText(paras, anchor, insets, scale, vertical)
    }

    private fun roman(n0: Int): String {
        if (n0 <= 0 || n0 >= 4000) return "$n0"
        var n = n0
        val v = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val s = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        val sb = StringBuilder()
        for (i in v.indices) while (n >= v[i]) { sb.append(s[i]); n -= v[i] }
        return sb.toString()
    }
}
