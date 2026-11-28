package com.photos.files.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node

/** Run (character) formatting, already resolved through styles. */
data class RProps(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val sizePt: Float = 11f,
    val color: Int? = null,
    val highlight: Int? = null,
    val sup: Boolean = false,
    val sub: Boolean = false,
    val caps: Boolean = false,
    val hidden: Boolean = false,
)

/**
 * The look of a stretch of text. [rPr] is the run's own formatting element from the file (kept and
 * re-written on save); [b]/[i]/[u] are changes made here, null when untouched.
 */
data class RunStyle(val rPr: Element?, val base: RProps, val b: Boolean? = null, val i: Boolean? = null, val u: Boolean? = null) {
    val bold get() = b ?: base.bold
    val italic get() = i ?: base.italic
    val underline get() = u ?: base.underline
}

/** Something inside a paragraph that isn't plain text (picture, field code, page break…), kept as is. */
class DObj(val el: Element, val runRPr: Element?, val wrap: Boolean, val image: DImage?, val hidden: Boolean) {
    val char: Char get() = if (image != null) ObjChar else HiddenChar

    companion object {
        const val ObjChar = '￼'
        const val HiddenChar = '​'
        const val LineBreak = ' '
    }
}

class DImage(val part: String, val wPt: Float, val hPt: Float)

enum class DAlign { Start, Center, End, Justify }

sealed class DBlock {
    /** Stable key for lists. */
    val id: Long = nextId.incrementAndGet()

    private companion object { val nextId = java.util.concurrent.atomic.AtomicLong() }
}

class DPara(var el: Element, val isNew: Boolean = false) : DBlock() {
    /** Text with selection; one entry in [attrs] per character (a RunStyle, or a DObj for its placeholder char). */
    var value by mutableStateOf(TextFieldValue(""))
    var attrs by mutableStateOf<List<Any>>(emptyList())
    var dirty = false
    var align by mutableStateOf(DAlign.Start)
    var base = RProps()
    var heading = 0
    var listLabel by mutableStateOf<String?>(null)
    var numId: String? = null
    var ilvl = 0
    var indentTw = 0
    var spaceBeforeTw = 0
    var spaceAfterTw = 0
    var shade: Int? = null
    var pageBreakBefore = false
    /** Style used for text typed into an empty paragraph. */
    var defaultStyle = RunStyle(null, RProps())
    /** Bold/italic/underline picked with nothing selected: applies to what's typed next. */
    var typing: RunStyle? = null

    val text: String get() = value.text
    val images: List<DImage> get() = attrs.mapNotNull { (it as? DObj)?.image }

    fun set(text: String, a: List<Any>, sel: TextRange = TextRange(text.length)) {
        value = TextFieldValue(text, sel)
        attrs = a
    }

    /** Style to use for text inserted at [pos]. */
    fun styleAt(pos: Int): RunStyle {
        typing?.let { return it }
        for (k in (pos - 1) downTo 0) (attrs.getOrNull(k) as? RunStyle)?.let { return it }
        for (k in pos until attrs.size) (attrs[k] as? RunStyle)?.let { return it }
        return defaultStyle
    }

    /** Applies a text edit from the keyboard, keeping each character's formatting. */
    fun edit(nv: TextFieldValue) {
        val old = value.text
        val new = nv.text
        if (old == new) { value = nv; return }
        var p = 0
        val lim = minOf(old.length, new.length)
        while (p < lim && old[p] == new[p]) p++
        var s = 0
        while (s < lim - p && old[old.length - 1 - s] == new[new.length - 1 - s]) s++
        val ins = new.substring(p, new.length - s)
        val st = styleAt(p)
        val a = ArrayList<Any>(new.length)
        a.addAll(attrs.subList(0, p))
        repeat(ins.length) { a.add(st) }
        a.addAll(attrs.subList(old.length - s, old.length))
        attrs = a
        value = nv
        dirty = true
        if (ins.isNotEmpty()) typing = null
    }
}

class DCell(val container: DContainer, val span: Int, val fill: Int?)
class DRow(val cells: List<DCell>)
class DTable(val el: Element, val rows: List<DRow>, val grid: List<Int>) : DBlock()
class DGroup(val outer: Element, val container: DContainer) : DBlock()

/** A list of blocks that live inside one element: the body, a table cell, or a content control. */
class DContainer(val el: Element) {
    val blocks = mutableStateListOf<DBlock>()
    val removed = ArrayList<Element>()
}

private class StyleDef(val id: String, val type: String, val basedOn: String?, val rPr: Element?, val pPr: Element?, val name: String)

private class NumLevel(val fmt: String, val text: String, val start: Int)

class DocxDoc(val pkg: Pkg, val part: String, val dom: Document, val body: DContainer, val pageWTw: Int, val marginTw: Int) {
    private lateinit var styles: Map<String, StyleDef>
    private var defaultRPr: Element? = null
    private var defaultPStyle: String? = null
    private var numbering: Map<String, Map<Int, NumLevel>> = emptyMap()
    private lateinit var rels: Map<String, Ox.Rel>

    val pfx: String = body.el.pfx

    /** Every paragraph in reading order (body, tables, content controls). */
    fun allParas(): List<DPara> {
        val out = ArrayList<DPara>()
        fun walk(c: DContainer) {
            for (b in c.blocks) when (b) {
                is DPara -> out.add(b)
                is DTable -> b.rows.forEach { r -> r.cells.forEach { walk(it.container) } }
                is DGroup -> walk(b.container)
            }
        }
        walk(body)
        return out
    }

    // ---------- Reading ----------

    private fun loadStyles() {
        val map = HashMap<String, StyleDef>()
        val sd = runCatching { pkg.dom(rels.values.firstOrNull { it.type.endsWith("/styles") }?.target ?: Ox.resolve(part, "styles.xml")) }.getOrNull()
        val root = sd?.documentElement
        if (root != null) {
            root.path("docDefaults", "rPrDefault", "rPr")?.let { defaultRPr = it }
            for (s in root.kids("style")) {
                val id = s.a("styleId") ?: continue
                val type = s.a("type") ?: "paragraph"
                map[id] = StyleDef(id, type, s.kid("basedOn")?.a("val"), s.kid("rPr"), s.kid("pPr"), s.kid("name")?.a("val") ?: id)
                if (type == "paragraph" && (s.a("default") == "1" || s.a("default") == "true")) defaultPStyle = id
            }
        }
        styles = map
    }

    private fun loadNumbering() {
        val t = rels.values.firstOrNull { it.type.endsWith("/numbering") }?.target ?: return
        val root = runCatching { pkg.dom(t) }.getOrNull()?.documentElement ?: return
        val abs = HashMap<String, Map<Int, NumLevel>>()
        for (an in root.kids("abstractNum")) {
            val lv = HashMap<Int, NumLevel>()
            for (l in an.kids("lvl")) {
                val i = l.a("ilvl")?.toIntOrNull() ?: continue
                lv[i] = NumLevel(l.kid("numFmt")?.a("val") ?: "decimal", l.kid("lvlText")?.a("val") ?: "%${i + 1}.", l.kid("start")?.a("val")?.toIntOrNull() ?: 1)
            }
            an.a("abstractNumId")?.let { abs[it] = lv }
        }
        val nums = HashMap<String, Map<Int, NumLevel>>()
        for (n in root.kids("num")) {
            val id = n.a("numId") ?: continue
            nums[id] = abs[n.kid("abstractNumId")?.a("val")] ?: continue
        }
        numbering = nums
    }

    private fun chain(id: String?): List<StyleDef> {
        val out = ArrayList<StyleDef>()
        var cur = id
        while (cur != null && out.size < 20) {
            val s = styles[cur] ?: break
            out.add(0, s)
            cur = s.basedOn
        }
        return out
    }

    private fun on(e: Element?): Boolean? {
        e ?: return null
        val v = e.a("val") ?: return true
        return !(v == "0" || v == "false" || v == "off" || v == "none")
    }

    fun applyRPr(p: RProps, r: Element?): RProps {
        r ?: return p
        var x = p
        for (k in r.kids()) when (k.ln) {
            "b" -> x = x.copy(bold = on(k) ?: x.bold)
            "i" -> x = x.copy(italic = on(k) ?: x.italic)
            "u" -> x = x.copy(underline = (k.a("val") ?: "single") != "none")
            "strike", "dstrike" -> x = x.copy(strike = on(k) ?: x.strike)
            "sz" -> k.a("val")?.toFloatOrNull()?.let { x = x.copy(sizePt = it / 2f) }
            "color" -> x = x.copy(color = k.a("val")?.takeIf { it != "auto" }?.let { Ox.parseColor(it) })
            "highlight" -> x = x.copy(highlight = highlightColor(k.a("val")))
            "shd" -> k.a("fill")?.takeIf { it != "auto" }?.let { Ox.parseColor(it) }?.let { x = x.copy(highlight = it) }
            "vertAlign" -> { val v = k.a("val"); x = x.copy(sup = v == "superscript", sub = v == "subscript") }
            "caps" -> x = x.copy(caps = on(k) ?: x.caps)
            "vanish" -> x = x.copy(hidden = on(k) ?: x.hidden)
        }
        return x
    }

    private fun highlightColor(v: String?): Int? = when (v) {
        "yellow" -> 0xFFFFFF00; "green" -> 0xFF00FF00; "cyan" -> 0xFF00FFFF; "magenta" -> 0xFFFF00FF
        "blue" -> 0xFF0000FF; "red" -> 0xFFFF0000; "darkBlue" -> 0xFF000080; "darkCyan" -> 0xFF008080
        "darkGreen" -> 0xFF008000; "darkMagenta" -> 0xFF800080; "darkRed" -> 0xFF800000; "darkYellow" -> 0xFF808000
        "darkGray" -> 0xFF808080; "lightGray" -> 0xFFC0C0C0; "black" -> 0xFF000000
        else -> null
    }?.toInt()

    private fun paraBase(pStyle: String?): RProps {
        var p = applyRPr(RProps(sizePt = 10f), defaultRPr)
        for (s in chain(pStyle ?: defaultPStyle)) p = applyRPr(p, s.rPr)
        return p
    }

    private fun runBase(pBase: RProps, rPr: Element?): RProps {
        var p = pBase
        rPr?.kid("rStyle")?.a("val")?.let { cs -> for (s in chain(cs)) p = applyRPr(p, s.rPr) }
        return applyRPr(p, rPr)
    }

    /** Paragraph property looked up on the paragraph, then up its style chain. */
    private fun pProp(pPr: Element?, pStyle: String?, local: String): Element? {
        pPr?.kid(local)?.let { return it }
        for (s in chain(pStyle ?: defaultPStyle).asReversed()) s.pPr?.kid(local)?.let { return it }
        return null
    }

    fun readPara(p: DPara) {
        val el = p.el
        val pPr = el.kid("pPr")
        val pStyle = pPr?.kid("pStyle")?.a("val")
        val base = paraBase(pStyle)
        p.base = base
        p.align = when (pProp(pPr, pStyle, "jc")?.a("val")) {
            "center" -> DAlign.Center
            "right", "end" -> DAlign.End
            "both", "distribute" -> DAlign.Justify
            else -> DAlign.Start
        }
        val styleName = chain(pStyle ?: defaultPStyle).lastOrNull()?.name?.lowercase() ?: ""
        val outline = pProp(pPr, pStyle, "outlineLvl")?.a("val")?.toIntOrNull()
        p.heading = when {
            styleName == "title" -> 1
            styleName.startsWith("heading ") -> styleName.removePrefix("heading ").trim().toIntOrNull() ?: 0
            outline != null && outline < 9 -> outline + 1
            else -> 0
        }
        val numPr = pProp(pPr, pStyle, "numPr")
        p.numId = numPr?.kid("numId")?.a("val")?.takeIf { it != "0" }
        p.ilvl = numPr?.kid("ilvl")?.a("val")?.toIntOrNull() ?: 0
        val ind = pProp(pPr, pStyle, "ind")
        p.indentTw = (ind?.a("left") ?: ind?.a("start"))?.toIntOrNull() ?: 0
        val sp = pProp(pPr, pStyle, "spacing")
        p.spaceBeforeTw = sp?.a("before")?.toIntOrNull() ?: 0
        p.spaceAfterTw = sp?.a("after")?.toIntOrNull() ?: 0
        p.shade = pPr?.kid("shd")?.a("fill")?.takeIf { it != "auto" }?.let { Ox.parseColor(it) }
        p.pageBreakBefore = on(pProp(pPr, pStyle, "pageBreakBefore")) == true
        p.defaultStyle = RunStyle(pPr?.kid("rPr"), runBase(base, pPr?.kid("rPr")))

        val sb = StringBuilder()
        val at = ArrayList<Any>()
        fun obj(o: DObj) { sb.append(o.char); at.add(o) }
        fun run(r: Element) {
            val rPr = r.kid("rPr")
            val props = runBase(base, rPr)
            val st = RunStyle(rPr, props)
            for (k in r.kids()) {
                when (k.ln) {
                    "rPr", "lastRenderedPageBreak", "softHyphen", "proofErr" -> {}
                    "t" -> {
                        val t = k.textContent ?: ""
                        if (props.hidden) { if (t.isNotEmpty()) obj(DObj(k, rPr, true, null, true)) }
                        else { sb.append(t); repeat(t.length) { at.add(st) } }
                    }
                    "tab", "ptab" -> { sb.append('\t'); at.add(st) }
                    "br", "cr" -> if (k.a("type") == "page" || k.a("type") == "column") obj(DObj(k, rPr, true, null, true))
                        else { sb.append(DObj.LineBreak); at.add(st) }
                    "noBreakHyphen" -> { sb.append('-'); at.add(st) }
                    else -> obj(DObj(k, rPr, true, imageOf(k), true))
                }
            }
        }
        fun walk(parent: Element) {
            for (k in parent.kids()) when (k.ln) {
                "pPr", "bookmarkStart", "bookmarkEnd", "proofErr", "permStart", "permEnd", "del", "moveFrom",
                "commentRangeStart", "commentRangeEnd" -> {}
                "r" -> run(k)
                "hyperlink", "smartTag", "ins", "moveTo", "customXml", "fldSimple", "dir", "bdo" -> walk(k)
                "sdt" -> k.kid("sdtContent")?.let { walk(it) }
                else -> obj(DObj(k, null, false, imageOf(k), true))
            }
        }
        walk(el)
        p.set(sb.toString(), at, TextRange(0))
    }

    private fun imageOf(e: Element): DImage? {
        val blip = e.find("blip")
        val id = blip?.ap("embed") ?: blip?.ap("link") ?: e.find("imagedata")?.ap("id") ?: return null
        val target = rels[id]?.takeIf { !it.external }?.target ?: return null
        val ext = e.find("extent")
        var w = (ext?.a("cx")?.toFloatOrNull() ?: 0f) / 12700f
        var h = (ext?.a("cy")?.toFloatOrNull() ?: 0f) / 12700f
        if (w <= 0f || h <= 0f) {
            // VML picture: size from its style="width:100pt;height:50pt".
            val style = e.find("shape")?.a("style") ?: ""
            fun dim(k: String) = Regex("$k:([0-9.]+)(pt|in|px)?").find(style)?.let {
                val v = it.groupValues[1].toFloatOrNull() ?: 0f
                when (it.groupValues[2]) { "in" -> v * 72; "px" -> v * 0.75f; else -> v }
            } ?: 0f
            w = dim("width"); h = dim("height")
        }
        if (w <= 0f || h <= 0f) { w = 200f; h = 150f }
        return DImage(target, w, h)
    }

    private fun readContainer(c: DContainer) {
        for (k in c.el.kids()) when (k.ln) {
            "p" -> c.blocks.add(DPara(k).also { readPara(it) })
            "tbl" -> c.blocks.add(readTable(k))
            "sdt" -> k.kid("sdtContent")?.let { sc ->
                val g = DContainer(sc); readContainer(g); c.blocks.add(DGroup(k, g))
            }
            "customXml" -> { val g = DContainer(k); readContainer(g); c.blocks.add(DGroup(k, g)) }
        }
    }

    private fun readTable(t: Element): DTable {
        val grid = t.kid("tblGrid")?.kids("gridCol")?.map { it.a("w")?.toIntOrNull() ?: 0 } ?: emptyList()
        val rows = ArrayList<DRow>()
        for (tr in t.kids()) {
            val trs = when (tr.ln) {
                "tr" -> listOf(tr)
                "sdt", "customXml" -> (tr.kid("sdtContent") ?: tr).kids("tr")
                else -> emptyList()
            }
            for (row in trs) {
                val cells = ArrayList<DCell>()
                for (tc in row.kids()) {
                    val tcs = when (tc.ln) { "tc" -> listOf(tc); "sdt" -> tc.kid("sdtContent")?.kids("tc") ?: emptyList(); else -> emptyList() }
                    for (cell in tcs) {
                        val tcPr = cell.kid("tcPr")
                        val span = tcPr?.kid("gridSpan")?.a("val")?.toIntOrNull() ?: 1
                        val fill = tcPr?.kid("shd")?.a("fill")?.takeIf { it != "auto" }?.let { Ox.parseColor(it) }
                        val cont = DContainer(cell).also { readContainer(it) }
                        cells.add(DCell(cont, span, fill))
                    }
                }
                rows.add(DRow(cells))
            }
        }
        return DTable(t, rows, grid)
    }

    /** List numbers and bullets, counted through the whole document. */
    fun relabel() {
        val counters = HashMap<String, IntArray>()
        for (p in allParas()) {
            val id = p.numId
            val lv = id?.let { numbering[it] }
            if (id == null || lv == null) { p.listLabel = null; continue }
            val cnt = counters.getOrPut(id) { IntArray(9) { -1 } }
            val l = p.ilvl.coerceIn(0, 8)
            val def = lv[l] ?: NumLevel("bullet", "•", 1)
            cnt[l] = if (cnt[l] < 0) def.start else cnt[l] + 1
            for (k in l + 1 until 9) cnt[k] = -1
            p.listLabel = when (def.fmt) {
                "bullet" -> when (l % 3) { 0 -> "•"; 1 -> "◦"; else -> "▪" }
                "none" -> ""
                else -> {
                    var s = def.text
                    for (k in 0..l) {
                        val f = lv[k]?.fmt ?: "decimal"
                        val v = if (cnt[k] < 0) (lv[k]?.start ?: 1) else cnt[k]
                        s = s.replace("%${k + 1}", fmtNum(v, if (k == l) f else f))
                    }
                    s
                }
            }
        }
    }

    private fun fmtNum(n: Int, fmt: String): String = when (fmt) {
        "lowerLetter" -> letters(n).lowercase()
        "upperLetter" -> letters(n)
        "lowerRoman" -> roman(n).lowercase()
        "upperRoman" -> roman(n)
        "decimalZero" -> if (n < 10) "0$n" else "$n"
        else -> "$n"
    }

    private fun letters(n: Int): String { if (n <= 0) return "$n"; val c = ('A' + (n - 1) % 26).toString(); return c.repeat((n - 1) / 26 + 1) }

    private fun roman(n0: Int): String {
        if (n0 <= 0 || n0 >= 4000) return "$n0"
        var n = n0
        val v = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val s = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        val sb = StringBuilder()
        for (i in v.indices) while (n >= v[i]) { sb.append(s[i]); n -= v[i] }
        return sb.toString()
    }

    // ---------- Editing ----------

    /** A new empty paragraph shaped like [like] (same paragraph formatting), not yet in the file. */
    fun newParaLike(like: DPara): DPara {
        val el = dom.createElement(pfx + "p")
        like.el.kid("pPr")?.let { el.appendChild(it.cloneNode(true)) }
        val p = DPara(el, isNew = true)
        readPara(p)
        p.defaultStyle = like.styleAt(like.text.length).copy()
        p.dirty = true
        return p
    }

    fun containerOf(p: DPara): DContainer? {
        fun walk(c: DContainer): DContainer? {
            for (b in c.blocks) when (b) {
                is DPara -> if (b === p) return c
                is DTable -> for (r in b.rows) for (cell in r.cells) walk(cell.container)?.let { return it }
                is DGroup -> walk(b.container)?.let { return it }
            }
            return null
        }
        return walk(body)
    }

    fun remove(p: DPara) {
        val c = containerOf(p) ?: return
        // A table cell must keep one paragraph.
        if (c !== body && c.blocks.count { it is DPara } <= 1) { p.set("", emptyList()); p.dirty = true; return }
        c.blocks.remove(p)
        if (!p.isNew) c.removed.add(p.el)
    }

    // ---------- Writing ----------

    private val rPrOrder = listOf(
        "rStyle", "rFonts", "b", "bCs", "i", "iCs", "caps", "smallCaps", "strike", "dstrike", "outline", "shadow", "emboss",
        "imprint", "noProof", "snapToGrid", "vanish", "webHidden", "color", "spacing", "w", "kern", "position", "sz", "szCs",
        "highlight", "u", "effect", "bdr", "shd", "fitText", "vertAlign", "rtl", "cs", "em", "lang", "eastAsianLayout",
        "specVanish", "oMath",
    )

    private fun setRPrChild(rPr: Element, local: String, value: String?) {
        rPr.kids(local).forEach { rPr.removeChild(it) }
        val e = dom.createElement(pfx + local)
        if (value != null) e.setAttribute(pfx + "val", value)
        val idx = rPrOrder.indexOf(local)
        val before = rPr.kids().firstOrNull { val j = rPrOrder.indexOf(it.ln); j < 0 || j > idx }
        if (before != null) rPr.insertBefore(e, before) else rPr.appendChild(e)
    }

    private fun buildRPr(st: RunStyle): Element? {
        val src = st.rPr
        if (st.b == null && st.i == null && st.u == null) return src?.cloneNode(true) as Element?
        val rPr = (src?.cloneNode(true) as Element?) ?: dom.createElement(pfx + "rPr")
        // Keep the "rPr" name even when the source was a paragraph mark's rPr.
        st.b?.let { setRPrChild(rPr, "b", if (it) null else "0"); setRPrChild(rPr, "bCs", if (it) null else "0") }
        st.i?.let { setRPrChild(rPr, "i", if (it) null else "0"); setRPrChild(rPr, "iCs", if (it) null else "0") }
        st.u?.let { setRPrChild(rPr, "u", if (it) "single" else "none") }
        return rPr
    }

    private fun writePara(p: DPara) {
        val el = p.el
        val keep = el.kid("pPr")
        el.removeKids()
        if (keep != null) el.appendChild(keep)
        val text = p.text
        val at = p.attrs
        var i = 0
        while (i < text.length) {
            val a = at.getOrNull(i)
            if (a is DObj) {
                val node = a.el.cloneNode(true)
                if (a.wrap) {
                    val r = dom.createElement(pfx + "r")
                    a.runRPr?.let { r.appendChild(it.cloneNode(true)) }
                    r.appendChild(node)
                    el.appendChild(r)
                } else el.appendChild(node)
                i++
                continue
            }
            val st = (a as? RunStyle) ?: p.defaultStyle
            var j = i
            while (j < text.length && at.getOrNull(j) == st) j++
            if (j == i) j = i + 1
            val r = dom.createElement(pfx + "r")
            buildRPr(st)?.let { rp ->
                // A paragraph-mark rPr can hold change tracking that runs can't: drop it.
                rp.kids("rPrChange").forEach { rp.removeChild(it) }
                rp.kids("ins").forEach { rp.removeChild(it) }
                rp.kids("del").forEach { rp.removeChild(it) }
                r.appendChild(rp)
            }
            val sb = StringBuilder()
            fun flush() {
                if (sb.isEmpty()) return
                val t = dom.createElement(pfx + "t")
                t.setAttribute("xml:space", "preserve")
                t.appendChild(dom.createTextNode(sb.toString()))
                r.appendChild(t)
                sb.setLength(0)
            }
            for (k in i until j) when (val ch = text[k]) {
                '\t' -> { flush(); r.appendChild(dom.createElement(pfx + "tab")) }
                DObj.LineBreak, '\n' -> { flush(); r.appendChild(dom.createElement(pfx + "br")) }
                else -> sb.append(ch)
            }
            flush()
            el.appendChild(r)
            i = j
        }
    }

    private fun writeContainer(c: DContainer) {
        for (e in c.removed) e.parentNode?.removeChild(e)
        c.removed.clear()
        // Insert new paragraphs, back to front, before the next block already in the file.
        var next: Node? = if (c === body) c.el.kid("sectPr") else null
        for (b in c.blocks.asReversed()) {
            val node: Element = when (b) { is DPara -> b.el; is DTable -> b.el; is DGroup -> b.outer }
            if (b is DPara && b.el.parentNode == null) {
                if (next != null && next.parentNode === c.el) c.el.insertBefore(node, next) else c.el.appendChild(node)
            }
            next = node
        }
        for (b in c.blocks) when (b) {
            is DPara -> if (b.dirty) { writePara(b); b.dirty = false }
            is DTable -> b.rows.forEach { r -> r.cells.forEach { writeContainer(it.container) } }
            is DGroup -> writeContainer(b.container)
        }
    }

    fun save(): ByteArray {
        writeContainer(body)
        return Ox.serialize(dom)
    }

    companion object {
        fun load(pkg: Pkg): DocxDoc {
            val part = Ox.mainPart(pkg, "word/document.xml")
            val dom = pkg.dom(part) ?: error("No document")
            val root = dom.documentElement
            val bodyEl = root.kid("body") ?: error("No body")
            val sect = bodyEl.kid("sectPr")
            val pgW = sect?.kid("pgSz")?.a("w")?.toIntOrNull() ?: 11906
            val mar = sect?.kid("pgMar")?.a("left")?.toIntOrNull() ?: 1440
            val d = DocxDoc(pkg, part, dom, DContainer(bodyEl), pgW, mar)
            d.rels = Ox.rels(pkg, part)
            d.loadStyles()
            runCatching { d.loadNumbering() }
            d.readContainer(d.body)
            d.relabel()
            return d
        }
    }
}
