package com.files.shatheitguy.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.util.IdentityHashMap
import kotlin.math.roundToLong

/** The look of one character in a text box being edited: its run's a:rPr (a detached copy) and how it looks. */
class PCh(val rPr: Element?, val eff: PEff, val fld: Element? = null) {
    /** The same look as plain text (typing next to a field doesn't extend the field). */
    fun plain(): PCh = if (fld == null) this else PCh(rPr, eff)
}

/** One paragraph's own properties while editing: a:pPr and a:endParaRPr (detached copies). */
class PParS(val pPr: Element?, val end: Element?, val def: PEff, val src: PPara?)

/**
 * The text of one shape being edited. Paragraphs are joined by '\n'; a line break inside a paragraph is
 * U+2028. Every character has a [PCh]; characters sharing one [PCh] are written as one run.
 * Nothing in the slide changes until [writeTo] runs.
 */
class PTextEdit(val body: Element, src: PText) {
    val pf: String = body.kid("p")?.pfx ?: body.kid("bodyPr")?.pfx ?: "a:"
    private val doc: Document = body.ownerDocument
    val anchor = src.anchor
    val insets = src.insets
    val fontScale = src.fontScale
    val vertical = src.vertical

    var value by mutableStateOf(TextFieldValue(""))
    var attrs: List<PCh> = emptyList()
        private set
    var paras: List<PParS> = emptyList()
        private set
    /** Bumped on every change, for drawing. */
    var rev by mutableStateOf(0)
        private set
    var changed = false

    init {
        val sb = StringBuilder()
        val at = ArrayList<PCh>()
        val ps = ArrayList<PParS>()
        src.paras.forEachIndexed { i, p ->
            if (i > 0) { sb.append('\n'); at.add(Nl) }
            ps.add(PParS(p.pPr, p.endRPr, p.def, p))
            for (r in p.runs) {
                if (r.kind == 1) { sb.append(LineBreak); at.add(PCh(r.rPr, r.eff)); continue }
                val t = (r.el?.kid("t")?.textContent ?: r.text).replace('\n', ' ').replace(LineBreak, ' ')
                val ch = PCh(r.rPr, r.eff, if (r.kind == 2) r.el else null)
                for (c in t) { sb.append(c); at.add(ch) }
            }
        }
        if (ps.isEmpty()) ps.add(PParS(null, null, PEff(), null))
        value = TextFieldValue(sb.toString())
        attrs = at
        paras = ps
    }

    val text: String get() = value.text

    /** Index of the paragraph holding character position [pos]. */
    fun paraAt(pos: Int): Int { var n = 0; val t = text; for (i in 0 until pos.coerceAtMost(t.length)) if (t[i] == '\n') n++; return n }

    /** Start and end (exclusive) of paragraph [pi]. */
    fun paraSpan(pi: Int): IntRange {
        val t = text
        var s = 0
        repeat(pi) { val k = t.indexOf('\n', s); if (k < 0) return t.length until t.length; s = k + 1 }
        val e = t.indexOf('\n', s).let { if (it < 0) t.length else it }
        return s until e
    }

    /** The look used for text typed at [pos]. */
    fun styleAt(pos: Int): PCh {
        val t = text
        if (pos - 1 in t.indices && t[pos - 1] != '\n') return attrs[pos - 1].plain()
        if (pos in t.indices && t[pos] != '\n') return attrs[pos].plain()
        val p = paras.getOrNull(paraAt(pos)) ?: return PCh(null, PEff())
        return PCh(p.end?.let { renamed(it, "rPr") }, p.def)
    }

    fun edit(nv: TextFieldValue) {
        val old = text
        val new = nv.text
        if (old == new) { value = nv; rev++; return }
        var a = 0
        val lim = minOf(old.length, new.length)
        while (a < lim && old[a] == new[a]) a++
        var s = 0
        while (s < lim - a && old[old.length - 1 - s] == new[new.length - 1 - s]) s++
        val oldMid = old.substring(a, old.length - s)
        val newMid = new.substring(a, new.length - s)
        val pi = paraAt(a)
        val style = styleAt(a)
        val ins = newMid.map { if (it == '\n') Nl else style }
        attrs = attrs.subList(0, a) + ins + attrs.subList(old.length - s, old.length)
        val removed = oldMid.count { it == '\n' }
        val added = newMid.count { it == '\n' }
        if (removed > 0 || added > 0) {
            val cur = paras[pi]
            val np = ArrayList(paras.subList(0, pi + 1))
            repeat(added) { np.add(PParS(cur.pPr, cur.end, cur.def, cur.src)) }
            np.addAll(paras.subList((pi + 1 + removed).coerceAtMost(paras.size), paras.size))
            paras = np
        }
        value = nv
        changed = true
        rev++
    }

    /** Changes the a:rPr of every character in [r] (and the paragraph-end formatting of paragraphs it covers). */
    fun applyChars(r: IntRange, f: (Element) -> Unit) {
        val t = text
        val memo = IdentityHashMap<PCh, PCh>()
        attrs = attrs.mapIndexed { i, ch ->
            if (i in r && t[i] != '\n') memo.getOrPut(ch) { PCh(mutated(ch.rPr, "rPr", f), ch.eff, ch.fld) } else ch
        }
        paras = paras.mapIndexed { pi, p ->
            val span = paraSpan(pi)
            val covered = if (span.isEmpty()) span.first in r || (r.first <= span.first && span.first <= r.last + 1) else span.first >= r.first && span.last <= r.last
            if (covered) PParS(p.pPr, mutated(p.end, "endParaRPr", f), p.def, p.src) else p
        }
        changed = true
        rev++
    }

    /** Changes the a:pPr of every paragraph that [r] touches. */
    fun applyParas(r: IntRange, f: (Element) -> Unit) {
        val a = paraAt(r.first)
        val b = paraAt(maxOf(r.first, r.last))
        paras = paras.mapIndexed { pi, p -> if (pi in a..b) PParS(mutated(p.pPr, "pPr", f), p.end, p.def, p.src) else p }
        changed = true
        rev++
    }

    private fun mutated(src: Element?, name: String, f: (Element) -> Unit): Element {
        val e = src?.let { renamed(it, name) } ?: doc.createElement(pf + name).also { if (name != "pPr") it.setAttribute("lang", "en-US") }
        f(e)
        return e
    }

    /** A detached copy of [e] under another name (endParaRPr ↔ rPr share one type). */
    private fun renamed(e: Element, name: String): Element {
        if (e.ln == name) return e.cloneNode(true) as Element
        val n = doc.createElement(e.pfx + name)
        val at = e.attributes
        for (i in 0 until at.length) n.setAttribute(at.item(i).nodeName, at.item(i).nodeValue)
        var c = e.firstChild
        while (c != null) { n.appendChild(c.cloneNode(true)); c = c.nextSibling }
        return n
    }

    /** Writes the text back into the shape's text body. */
    fun writeTo() {
        body.kids("p").forEach { body.removeChild(it) }
        val t = text
        val pieces = t.split('\n')
        var start = 0
        for ((pi, piece) in pieces.withIndex()) {
            val p = paras.getOrNull(pi) ?: paras.last()
            val end = start + piece.length
            val pe = doc.createElement(pf + "p")
            p.pPr?.let { pe.appendChild(renamed(it, "pPr")) }
            var i = start
            while (i < end) {
                val ch = attrs[i]
                if (t[i] == LineBreak) {
                    val br = doc.createElement(pf + "br")
                    ch.rPr?.let { br.appendChild(renamed(it, "rPr")) }
                    pe.appendChild(br)
                    i++
                    continue
                }
                var j = i
                while (j < end && attrs[j] === ch && t[j] != LineBreak) j++
                val seg = t.substring(i, j)
                val fld = ch.fld
                if (fld != null) {
                    val f = fld.cloneNode(true) as Element
                    f.kids("rPr").forEach { f.removeChild(it) }
                    ch.rPr?.let { f.insertBefore(renamed(it, "rPr"), f.firstChild) }
                    val te = f.kid("t") ?: doc.createElement(pf + "t").also { f.appendChild(it) }
                    te.textContent = seg
                    pe.appendChild(f)
                } else {
                    val r = doc.createElement(pf + "r")
                    ch.rPr?.let { r.appendChild(renamed(it, "rPr")) }
                    val te = doc.createElement(pf + "t")
                    te.textContent = seg
                    r.appendChild(te)
                    pe.appendChild(r)
                }
                i = j
            }
            p.end?.let { pe.appendChild(renamed(it, "endParaRPr")) }
            body.appendChild(pe)
            start = end + 1
        }
        changed = false
    }

    /** What the slide shows while editing. */
    fun preview(): PText {
        @Suppress("UNUSED_EXPRESSION") rev
        val t = text
        val pieces = t.split('\n')
        var start = 0
        val out = ArrayList<PPara>()
        var autoNum = 0
        for ((pi, piece) in pieces.withIndex()) {
            val p = paras.getOrNull(pi) ?: paras.last()
            val runs = ArrayList<PRun>()
            var i = start
            val end = start + piece.length
            while (i < end) {
                val ch = attrs[i]
                var j = i + 1
                if (t[i] != LineBreak) while (j < end && attrs[j] === ch && t[j] != LineBreak) j++
                val e = ch.eff
                val piece2 = t.substring(i, j)
                runs.add(PRun(if (e.caps) piece2.uppercase() else piece2, e.sizePt, e.bold, e.italic, e.underline, e.strike, e.color, e.font, e.highlight, ch.rPr, if (t[i] == LineBreak) 1 else 0, caps = e.caps))
                i = j
            }
            val src = p.src
            val pPr = p.pPr
            val own = pPr?.kids()?.firstOrNull { it.ln == "buNone" || it.ln == "buChar" || it.ln == "buAutoNum" }
            var bullet = when (own?.ln) {
                "buNone" -> null
                "buChar" -> own.a("char") ?: "•"
                "buAutoNum" -> "#"
                else -> src?.bullet
            }
            if (bullet == "#" || (own == null && bullet != null && bullet.firstOrNull()?.isDigit() == true)) { autoNum++; bullet = "$autoNum." } else autoNum = 0
            if (runs.none { it.text.isNotBlank() }) bullet = null
            val align = when (pPr?.a("algn")) { "ctr" -> 1; "r" -> 2; "just", "dist" -> 3; "l" -> 0; else -> src?.align ?: 0 }
            out.add(PPara(runs, align, bullet, src?.level ?: 0, src?.indentEmu ?: 0f, p.def.sizePt, p.def.color, pPr, p.end, p.def, src?.lineSpacing ?: 0f))
            start = end + 1
        }
        return PText(out, anchor, insets, fontScale, vertical)
    }

    companion object {
        const val LineBreak = ' '
        val Nl = PCh(null, PEff())
    }
}

/** DOM edits for slides: schema order of the elements PowerPoint is strict about, and small builders. */
object PXml {
    val rPrOrder = listOf(
        "ln", "noFill", "solidFill", "gradFill", "blipFill", "pattFill", "grpFill", "effectLst", "effectDag", "highlight",
        "uLnTx", "uLn", "uFillTx", "uFill", "latin", "ea", "cs", "sym", "hlinkClick", "hlinkMouseOver", "rtl", "extLst",
    )
    val pPrOrder = listOf(
        "lnSpc", "spcBef", "spcAft", "buClrTx", "buClr", "buSzTx", "buSzPct", "buSzPts", "buFontTx", "buFont",
        "buNone", "buAutoNum", "buChar", "buBlip", "tabLst", "defRPr", "extLst",
    )
    val spPrOrder = listOf(
        "xfrm", "custGeom", "prstGeom", "noFill", "solidFill", "gradFill", "blipFill", "pattFill", "grpFill", "ln",
        "effectLst", "effectDag", "scene3d", "sp3d", "extLst",
    )
    val lnOrder = listOf("noFill", "solidFill", "gradFill", "pattFill", "prstDash", "custDash", "round", "bevel", "miter", "headEnd", "tailEnd", "extLst")
    private val fills = setOf("noFill", "solidFill", "gradFill", "blipFill", "pattFill", "grpFill")

    fun hex(c: Int) = String.format("%06X", c and 0xFFFFFF)

    fun el(d: Document, name: String, vararg at: Pair<String, String>): Element =
        d.createElement(name).also { e -> at.forEach { e.setAttribute(it.first, it.second) } }

    /** The DrawingML prefix ("a:") in [e]'s document. */
    fun aPfx(e: Element): String = if (e.ln in aNames) e.pfx else OPkg.nsPrefix(e.ownerDocument.documentElement, OPkg.ANs) ?: "a:"
    private val aNames = setOf("rPr", "endParaRPr", "defRPr", "pPr", "ln", "bodyPr")

    private fun solid(parent: Element, color: Int): Element {
        val pf = aPfx(parent)
        val sf = parent.ownerDocument.createElement(pf + "solidFill")
        sf.appendChild(el(parent.ownerDocument, pf + "srgbClr", "val" to hex(color)))
        return sf
    }

    /** Replaces the fill of [parent] (an rPr, spPr or ln): a colour, or null for none. */
    fun setFill(parent: Element, color: Int?, order: List<String>, allowNone: Boolean = true) {
        parent.kids().filter { it.ln in fills }.forEach { parent.removeChild(it) }
        val f = if (color != null) solid(parent, color) else if (allowNone) parent.ownerDocument.createElement(aPfx(parent) + "noFill") else return
        OPkg.insertOrdered(parent, f, order)
    }

    // ----- character formatting (a:rPr / a:endParaRPr) -----
    fun bold(on: Boolean): (Element) -> Unit = { it.setAttribute("b", if (on) "1" else "0") }
    fun italic(on: Boolean): (Element) -> Unit = { it.setAttribute("i", if (on) "1" else "0") }
    fun underline(on: Boolean): (Element) -> Unit = { it.setAttribute("u", if (on) "sng" else "none") }
    fun strike(on: Boolean): (Element) -> Unit = { it.setAttribute("strike", if (on) "sngStrike" else "noStrike") }
    fun size(pt: Float): (Element) -> Unit = { it.setAttribute("sz", (pt * 100).roundToLong().coerceIn(100, 400000).toString()) }
    fun color(c: Int?): (Element) -> Unit = { e -> if (c == null) e.kids().filter { it.ln in fills }.forEach { e.removeChild(it) } else setFill(e, c, rPrOrder) }
    fun font(name: String): (Element) -> Unit = { e ->
        OPkg.setChild(e, "latin", rPrOrder, listOf("typeface" to name))
        OPkg.setChild(e, "cs", rPrOrder, listOf("typeface" to name))
        e.kid("ea")?.let { e.removeChild(it) }
    }
    val clear: (Element) -> Unit = { e ->
        for (a in listOf("b", "i", "u", "strike", "sz", "baseline", "cap", "spc", "kern")) e.removeAttribute(a)
        e.kids().filter { it.ln != "hlinkClick" && it.ln != "hlinkMouseOver" && it.ln != "rtl" && it.ln != "extLst" }.forEach { e.removeChild(it) }
    }

    // ----- paragraph formatting (a:pPr) -----
    fun align(v: String): (Element) -> Unit = { it.setAttribute("algn", v) }

    /** "bullet", "number" or null (no bullet). */
    fun list(kind: String?): (Element) -> Unit = { p ->
        p.kids().filter { it.ln.startsWith("bu") }.forEach { p.removeChild(it) }
        val d = p.ownerDocument
        val pf = p.pfx
        val lvl = p.getAttribute("lvl").toIntOrNull() ?: 0
        when (kind) {
            null -> {
                OPkg.insertOrdered(p, d.createElement(pf + "buNone"), pPrOrder)
                p.setAttribute("marL", "${lvl * 457200}"); p.setAttribute("indent", "0")
            }
            "number" -> {
                OPkg.insertOrdered(p, el(d, pf + "buFont", "typeface" to "+mj-lt"), pPrOrder)
                OPkg.insertOrdered(p, el(d, pf + "buAutoNum", "type" to "arabicPeriod"), pPrOrder)
                p.setAttribute("marL", "${342900 + lvl * 457200}"); p.setAttribute("indent", "-342900")
            }
            else -> {
                OPkg.insertOrdered(p, el(d, pf + "buFont", "typeface" to "Arial", "panose" to "020B0604020202020204", "pitchFamily" to "34", "charset" to "0"), pPrOrder)
                OPkg.insertOrdered(p, el(d, pf + "buChar", "char" to "•"), pPrOrder)
                p.setAttribute("marL", "${285750 + lvl * 457200}"); p.setAttribute("indent", "-285750")
            }
        }
    }

    fun level(more: Boolean): (Element) -> Unit = { p ->
        val lvl = ((p.getAttribute("lvl").toIntOrNull() ?: 0) + if (more) 1 else -1).coerceIn(0, 8)
        if (lvl == 0) p.removeAttribute("lvl") else p.setAttribute("lvl", "$lvl")
        val hasBullet = p.kids().any { it.ln == "buChar" || it.ln == "buAutoNum" }
        val ind = p.getAttribute("indent").toLongOrNull() ?: 0L
        if (p.hasAttribute("marL") || hasBullet) p.setAttribute("marL", "${lvl * 457200 + (if (hasBullet) -ind else 0L)}")
    }

    fun lineSpacing(mult: Float): (Element) -> Unit = { p ->
        val ls = OPkg.setChild(p, "lnSpc", pPrOrder)
        ls.appendChild(el(p.ownerDocument, p.pfx + "spcPct", "val" to "${(mult * 100000).roundToLong()}"))
    }

    fun spaceBefore(pt: Float): (Element) -> Unit = { p ->
        val s = OPkg.setChild(p, "spcBef", pPrOrder)
        s.appendChild(el(p.ownerDocument, p.pfx + "spcPts", "val" to "${(pt * 100).roundToLong()}"))
    }

    fun spaceAfter(pt: Float): (Element) -> Unit = { p ->
        val s = OPkg.setChild(p, "spcAft", pPrOrder)
        s.appendChild(el(p.ownerDocument, p.pfx + "spcPts", "val" to "${(pt * 100).roundToLong()}"))
    }

    // ----- shapes -----

    /** The element holding a:off / a:ext for a shape directly on the slide, made when missing. */
    fun xfrmOf(shape: Element, create: Boolean): Element? {
        if (shape.ln == "graphicFrame") return shape.kid("xfrm")
        val a = OPkg.ensureNs(shape.ownerDocument.documentElement, "a", OPkg.ANs)
        var spPr = shape.kid("spPr") ?: shape.kid("grpSpPr")
        if (spPr == null) {
            if (!create) return null
            spPr = shape.ownerDocument.createElement(shape.pfx + "spPr")
            val nv = shape.kids().firstOrNull { it.ln.startsWith("nv") }
            shape.insertBefore(spPr, nv?.nextSibling)
        }
        spPr!!.kid("xfrm")?.let { return it }
        if (!create) return null
        val x = shape.ownerDocument.createElement(a + "xfrm")
        OPkg.insertOrdered(spPr, x, spPrOrder)
        return x
    }

    fun setFrame(shape: Element, f: PFrame) {
        val x = xfrmOf(shape, true) ?: return
        val pf = x.pfx.ifEmpty { OPkg.nsPrefix(shape.ownerDocument.documentElement, OPkg.ANs) ?: "a:" }
        val d = shape.ownerDocument
        val off = x.kid("off") ?: d.createElement(pf + "off").also { x.insertBefore(it, x.firstChild) }
        val ext = x.kid("ext") ?: d.createElement(pf + "ext").also { x.insertBefore(it, off.nextSibling) }
        off.setAttribute("x", "${f.x.roundToLong()}"); off.setAttribute("y", "${f.y.roundToLong()}")
        ext.setAttribute("cx", "${f.w.roundToLong().coerceAtLeast(0)}"); ext.setAttribute("cy", "${f.h.roundToLong().coerceAtLeast(0)}")
    }

    fun spPrOf(shape: Element): Element? = shape.kid("spPr")

    fun setShapeFill(shape: Element, color: Int?) { spPrOf(shape)?.let { setFill(it, color, spPrOrder) } }

    fun setOutline(shape: Element, color: Int?, widthEmu: Int = 12700) {
        val spPr = spPrOf(shape) ?: return
        val ln = spPr.kid("ln") ?: spPr.ownerDocument.createElement(aPfx(spPr) + "ln").also {
            OPkg.insertOrdered(spPr, it, spPrOrder)
        }
        if (color != null && !ln.hasAttribute("w")) ln.setAttribute("w", "$widthEmu")
        setFill(ln, color, lnOrder)
    }

    private fun nextId(d: Document): Int = (d.documentElement.findAll("cNvPr").mapNotNull { it.getAttribute("id").toIntOrNull() }.maxOrNull() ?: 1) + 1

    private fun spTree(d: Document): Element? = d.documentElement.path("cSld", "spTree")

    private fun addToTree(d: Document, e: Element) {
        val tree = spTree(d) ?: return
        val ext = tree.kid("extLst")
        if (ext != null) tree.insertBefore(e, ext) else tree.appendChild(e)
    }

    /**
     * A new shape on the slide: "text" (text box), "rect", "roundRect", "ellipse", "rightArrow" or "line".
     * Returns its element.
     */
    fun addShape(d: Document, kind: String, f: PFrame): Element {
        val root = d.documentElement
        val p = root.pfx
        val a = OPkg.ensureNs(root, "a", OPkg.ANs)
        val id = nextId(d)
        fun xfrm(): Element {
            val x = el(d, a + "xfrm")
            x.appendChild(el(d, a + "off", "x" to "${f.x.roundToLong()}", "y" to "${f.y.roundToLong()}"))
            x.appendChild(el(d, a + "ext", "cx" to "${f.w.roundToLong()}", "cy" to "${f.h.roundToLong()}"))
            return x
        }
        fun geom(prst: String) = el(d, a + "prstGeom", "prst" to prst).also { it.appendChild(el(d, a + "avLst")) }
        fun color(parent: Element, c: Int) { val sf = el(d, a + "solidFill"); sf.appendChild(el(d, a + "srgbClr", "val" to hex(c))); parent.appendChild(sf) }
        if (kind == "line") {
            val cx = el(d, p + "cxnSp")
            val nv = el(d, p + "nvCxnSpPr")
            nv.appendChild(el(d, p + "cNvPr", "id" to "$id", "name" to "Straight Connector ${id - 1}"))
            nv.appendChild(el(d, p + "cNvCxnSpPr"))
            nv.appendChild(el(d, p + "nvPr"))
            cx.appendChild(nv)
            val spPr = el(d, p + "spPr")
            spPr.appendChild(xfrm()); spPr.appendChild(geom("line"))
            val ln = el(d, a + "ln", "w" to "19050"); color(ln, 0x4472C4); spPr.appendChild(ln)
            cx.appendChild(spPr)
            addToTree(d, cx)
            return cx
        }
        val sp = el(d, p + "sp")
        val nv = el(d, p + "nvSpPr")
        val name = when (kind) { "text" -> "TextBox"; "rect" -> "Rectangle"; "roundRect" -> "Rectangle: Rounded Corners"; "ellipse" -> "Oval"; else -> "Arrow: Right" }
        nv.appendChild(el(d, p + "cNvPr", "id" to "$id", "name" to "$name ${id - 1}"))
        nv.appendChild(if (kind == "text") el(d, p + "cNvSpPr", "txBox" to "1") else el(d, p + "cNvSpPr"))
        nv.appendChild(el(d, p + "nvPr"))
        sp.appendChild(nv)
        val spPr = el(d, p + "spPr")
        spPr.appendChild(xfrm())
        spPr.appendChild(geom(if (kind == "text") "rect" else kind))
        if (kind == "text") spPr.appendChild(el(d, a + "noFill"))
        else {
            color(spPr, 0x4472C4)
            val ln = el(d, a + "ln", "w" to "12700"); color(ln, 0x2F528F); spPr.appendChild(ln)
        }
        sp.appendChild(spPr)
        val tx = el(d, p + "txBody")
        if (kind == "text") {
            val bp = el(d, a + "bodyPr", "wrap" to "square", "rtlCol" to "0"); bp.appendChild(el(d, a + "spAutoFit")); tx.appendChild(bp)
        } else tx.appendChild(el(d, a + "bodyPr", "rtlCol" to "0", "anchor" to "ctr"))
        tx.appendChild(el(d, a + "lstStyle"))
        val para = el(d, a + "p")
        if (kind != "text") {
            para.appendChild(el(d, a + "pPr", "algn" to "ctr"))
            val end = el(d, a + "endParaRPr", "lang" to "en-US")
            color(end, 0xFFFFFF)
            para.appendChild(end)
        } else para.appendChild(el(d, a + "endParaRPr", "lang" to "en-US", "dirty" to "0"))
        tx.appendChild(para)
        sp.appendChild(tx)
        addToTree(d, sp)
        return sp
    }

    fun addPicture(d: Document, rid: String, name: String, f: PFrame): Element {
        val root = d.documentElement
        val p = root.pfx
        val a = OPkg.ensureNs(root, "a", OPkg.ANs)
        val r = OPkg.ensureNs(root, "r", OPkg.RNs)
        val id = nextId(d)
        val pic = el(d, p + "pic")
        val nv = el(d, p + "nvPicPr")
        nv.appendChild(el(d, p + "cNvPr", "id" to "$id", "name" to "Picture ${id - 1}", "descr" to name))
        val c = el(d, p + "cNvPicPr"); c.appendChild(el(d, a + "picLocks", "noChangeAspect" to "1")); nv.appendChild(c)
        nv.appendChild(el(d, p + "nvPr"))
        pic.appendChild(nv)
        val bf = el(d, p + "blipFill")
        bf.appendChild(el(d, a + "blip", r + "embed" to rid))
        val st = el(d, a + "stretch"); st.appendChild(el(d, a + "fillRect")); bf.appendChild(st)
        pic.appendChild(bf)
        val spPr = el(d, p + "spPr")
        val x = el(d, a + "xfrm")
        x.appendChild(el(d, a + "off", "x" to "${f.x.roundToLong()}", "y" to "${f.y.roundToLong()}"))
        x.appendChild(el(d, a + "ext", "cx" to "${f.w.roundToLong()}", "cy" to "${f.h.roundToLong()}"))
        spPr.appendChild(x)
        val g = el(d, a + "prstGeom", "prst" to "rect"); g.appendChild(el(d, a + "avLst")); spPr.appendChild(g)
        pic.appendChild(spPr)
        addToTree(d, pic)
        return pic
    }

    /** Sets the slide's own background colour (null: follow the layout). */
    fun setBackground(d: Document, color: Int?) {
        val root = d.documentElement
        val cSld = root.kid("cSld") ?: return
        cSld.kids("bg").forEach { cSld.removeChild(it) }
        if (color == null) return
        val p = root.pfx
        val a = OPkg.ensureNs(root, "a", OPkg.ANs)
        val bg = el(d, p + "bg")
        val bgPr = el(d, p + "bgPr")
        val sf = el(d, a + "solidFill"); sf.appendChild(el(d, a + "srgbClr", "val" to hex(color)))
        bgPr.appendChild(sf)
        bgPr.appendChild(el(d, a + "effectLst"))
        bg.appendChild(bgPr)
        cSld.insertBefore(bg, cSld.firstChild)
    }

    /** XML for a new slide on [layout], with empty copies of the layout's title and body placeholders. */
    fun newSlideXml(layout: Document?): String {
        val sb = StringBuilder()
        sb.append(Ox.Decl)
        sb.append("<p:sld xmlns:a=\"${OPkg.ANs}\" xmlns:r=\"${OPkg.RNs}\" xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\">")
        sb.append("<p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>")
        sb.append("<p:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr>")
        var id = 2
        val tree = layout?.documentElement?.path("cSld", "spTree")
        if (tree != null) for (sp in tree.kids("sp")) {
            val ph = sp.kids().firstOrNull { it.ln.startsWith("nv") }?.kid("nvPr")?.kid("ph") ?: continue
            val type = ph.getAttribute("type").ifEmpty { "obj" }
            if (type !in setOf("title", "ctrTitle", "subTitle", "body", "obj")) continue
            val name = sp.kids().firstOrNull { it.ln.startsWith("nv") }?.kid("cNvPr")?.getAttribute("name")?.ifEmpty { null } ?: "Placeholder ${id - 1}"
            sb.append("<p:sp><p:nvSpPr><p:cNvPr id=\"$id\" name=\"")
            Ox.escAttr(name, sb)
            sb.append("\"/><p:cNvSpPr><a:spLocks noGrp=\"1\"/></p:cNvSpPr><p:nvPr><p:ph")
            if (ph.hasAttribute("type")) sb.append(" type=\"").append(type).append('"')
            if (ph.hasAttribute("idx")) sb.append(" idx=\"").append(ph.getAttribute("idx")).append('"')
            if (ph.hasAttribute("sz")) sb.append(" sz=\"").append(ph.getAttribute("sz")).append('"')
            sb.append("/></p:nvPr></p:nvSpPr><p:spPr/><p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:endParaRPr lang=\"en-US\" dirty=\"0\"/></a:p></p:txBody></p:sp>")
            id++
        }
        sb.append("</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>")
        return sb.toString()
    }
}

/**
 * A presentation open for viewing and editing. The slides' XML lives in [PSlide.dom]; every change is
 * written into the package overlay at once ([refresh]), so undo is a copy of the overlay and saving
 * writes exactly the parts that changed.
 */
class PDeck internal constructor(val pkg: Pkg, val cx: Float, val cy: Float, slides0: List<PSlide>, private val reader: PptxReader) {
    val slides = mutableStateListOf<PSlide>().also { it.addAll(slides0) }
    val presPart: String get() = reader.presPart

    /** Writes slide [i]'s XML into the package and reads it again; returns the new slide. */
    fun refresh(i: Int): PSlide {
        val s = slides[i]
        pkg.put(s.part, Ox.serialize(s.dom))
        val ns = reader.readSlide(i, s.part, s.dom)
        slides[i] = ns
        return ns
    }

    /** The shape on the new slide that stands for [el] (or whose text body is [body]). */
    fun find(i: Int, el: Element?, body: Element? = null): PShape? =
        slides.getOrNull(i)?.shapes?.firstOrNull { (el != null && it.el === el) || (body != null && it is PGeom && it.txBody === body) }

    fun setFrame(i: Int, el: Element, f: PFrame) { PXml.setFrame(el, f); refresh(i) }
    fun delete(i: Int, el: Element) { el.parentNode?.removeChild(el); refresh(i) }

    fun addShape(i: Int, kind: String): Element {
        val w = cx * (if (kind == "text") 0.5f else 0.25f)
        val h = if (kind == "text") cy * 0.1f else if (kind == "line") 0f else cy * 0.25f
        val e = PXml.addShape(slides[i].dom, kind, PFrame((cx - w) / 2, (cy - h) / 2, w, h))
        refresh(i)
        return e
    }

    fun addPicture(i: Int, img: PickedImage): Element {
        val s = slides[i]
        val media = OPkg.uniquePart(pkg, "ppt/media", "image", img.ext)
        pkg.put(media, img.bytes)
        OPkg.ensureDefault(pkg, img.ext, img.mime)
        val rid = OPkg.addRel(pkg, s.part, OPkg.RelImage, media)
        // Fit within 80% of the slide, keeping the picture's shape.
        val ar = img.wPx.toFloat() / img.hPx.coerceAtLeast(1)
        var w = cx * 0.8f
        var h = w / ar
        if (h > cy * 0.8f) { h = cy * 0.8f; w = h * ar }
        val e = PXml.addPicture(s.dom, rid, media.substringAfterLast('/'), PFrame((cx - w) / 2, (cy - h) / 2, w, h))
        refresh(i)
        return e
    }

    fun setFill(i: Int, el: Element, color: Int?) { PXml.setShapeFill(el, color); refresh(i) }
    fun setOutline(i: Int, el: Element, color: Int?) { PXml.setOutline(el, color); refresh(i) }
    fun setBackground(i: Int, color: Int?) { PXml.setBackground(slides[i].dom, color); refresh(i) }

    // ---------- Slides (the deck must be loaded again afterwards: [PDeck.load]) ----------

    private fun presDom(): Document = pkg.dom(presPart) ?: error("No presentation")

    private fun sldIds(d: Document): Element {
        val root = d.documentElement
        root.kid("sldIdLst")?.let { return it }
        val lst = d.createElement(root.pfx + "sldIdLst")
        val order = listOf("sldMasterIdLst", "notesMasterIdLst", "handoutMasterIdLst", "sldIdLst", "sldSz", "notesSz")
        OPkg.insertOrdered(root, lst, order)
        return lst
    }

    /** The sldId element of slide [i] (slides are listed in the same order). */
    private fun sldIdOf(d: Document, i: Int): Element? {
        val part = slides.getOrNull(i)?.part ?: return null
        val rels = Ox.rels(pkg, presPart)
        return sldIds(d).kids("sldId").firstOrNull { rels[it.ap("id")]?.target.equals(part, ignoreCase = true) }
    }

    private fun insertSlide(d: Document, after: Int, part: String) {
        val rid = OPkg.addRel(pkg, presPart, OPkg.RelBase + "slide", part)
        OPkg.ensureOverride(pkg, part, SlideType)
        val lst = sldIds(d)
        val ids = lst.kids("sldId")
        val id = maxOf(255, ids.mapNotNull { it.getAttribute("id").toLongOrNull() }.maxOrNull() ?: 255) + 1
        val r = OPkg.ensureNs(d.documentElement, "r", OPkg.RNs)
        val e = d.createElement(lst.pfx + "sldId")
        e.setAttribute("id", "$id")
        e.setAttribute(r + "id", rid)
        val prev = sldIdOf(d, after)
        if (prev != null) lst.insertBefore(e, prev.nextSibling) else lst.appendChild(e)
        OPkg.putDom(pkg, presPart, d)
    }

    /** A new slide after [after] using the same layout; returns its index. */
    fun addSlide(after: Int): Int {
        val d = presDom()
        val layout = slides.getOrNull(after)?.part?.let { Ox.rels(pkg, it).values.firstOrNull { r -> r.type.endsWith("/slideLayout") }?.target }
            ?: pkg.partNames().filter { it.startsWith("ppt/slideLayouts/") && it.endsWith(".xml") }.sorted().firstOrNull()
        val part = OPkg.uniquePart(pkg, "ppt/slides", "slide", "xml")
        pkg.put(part, PXml.newSlideXml(layout?.let { pkg.dom(it) }).toByteArray(Charsets.UTF_8))
        if (layout != null) OPkg.addRel(pkg, part, OPkg.RelBase + "slideLayout", layout)
        insertSlide(d, after, part)
        return after + 1
    }

    /** A copy of slide [i] after it (speaker notes and comments stay with the original). */
    fun duplicateSlide(i: Int): Int {
        val s = slides[i]
        val d = presDom()
        val part = OPkg.uniquePart(pkg, "ppt/slides", "slide", "xml")
        pkg.put(part, Ox.serialize(s.dom))
        val relsDom = OPkg.dom(pkg, Ox.relsPartOf(s.part))
        if (relsDom != null) {
            val root = relsDom.documentElement
            root.kids("Relationship").filter { r -> val t = r.getAttribute("Type"); t.endsWith("/notesSlide") || t.endsWith("/comments") }
                .forEach { root.removeChild(it) }
            OPkg.putDom(pkg, Ox.relsPartOf(part), relsDom)
        }
        insertSlide(d, i, part)
        return i + 1
    }

    fun deleteSlide(i: Int): Boolean {
        if (slides.size <= 1) return false
        val s = slides[i]
        val d = presDom()
        val idEl = sldIdOf(d, i) ?: return false
        val rid = idEl.ap("id")
        idEl.parentNode.removeChild(idEl)
        OPkg.putDom(pkg, presPart, d)
        if (rid != null) OPkg.removeRel(pkg, presPart, rid)
        // Its speaker notes go too (they point back at the slide).
        Ox.rels(pkg, s.part).values.filter { it.type.endsWith("/notesSlide") && !it.external }.forEach { n ->
            if (pkg.has(n.target)) {
                pkg.delete(n.target)
                if (pkg.has(Ox.relsPartOf(n.target))) pkg.delete(Ox.relsPartOf(n.target))
                OPkg.removeOverride(pkg, n.target)
            }
        }
        pkg.delete(s.part)
        if (pkg.has(Ox.relsPartOf(s.part))) pkg.delete(Ox.relsPartOf(s.part))
        OPkg.removeOverride(pkg, s.part)
        return true
    }

    /** Moves slide [i] by [by] places; returns its new index. */
    fun moveSlide(i: Int, by: Int): Int {
        val j = (i + by).coerceIn(0, slides.lastIndex)
        if (j == i) return i
        val d = presDom()
        val a = sldIdOf(d, i) ?: return i
        val b = sldIdOf(d, j) ?: return i
        val lst = a.parentNode
        lst.removeChild(a)
        if (by > 0) lst.insertBefore(a, b.nextSibling) else lst.insertBefore(a, b)
        OPkg.putDom(pkg, presPart, d)
        return j
    }

    /** Every changed part, checked first. */
    fun saveParts(): Map<String, ((java.io.OutputStream) -> Unit)?> {
        OPkg.verify(pkg)
        return pkg.edits()
    }

    companion object {
        const val SlideType = "application/vnd.openxmlformats-officedocument.presentationml.slide+xml"
        fun load(pkg: Pkg): PDeck = PptxReader(pkg).read()
    }
}

/** Keeps [TextRange] values inside the text. */
fun TextRange.clampTo(n: Int) = TextRange(start.coerceIn(0, n), end.coerceIn(0, n))
