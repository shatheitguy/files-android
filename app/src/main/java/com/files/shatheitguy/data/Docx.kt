package com.files.shatheitguy.data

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
    val font: String? = null,
)

/**
 * Character formatting changed in the editor; null means "as in the file". [color] is "RRGGBB" or "auto",
 * [hl] a Word highlight name or "none", [vert] "superscript", "subscript" or "baseline".
 */
data class ROv(
    val b: Boolean? = null,
    val i: Boolean? = null,
    val u: Boolean? = null,
    val strike: Boolean? = null,
    val vert: String? = null,
    val sz: Float? = null,
    val color: String? = null,
    val hl: String? = null,
    val font: String? = null,
) {
    val isEmpty get() = this == Empty

    /** These changes on top of [o] (fields set in [o] win). */
    fun plus(o: ROv) = ROv(o.b ?: b, o.i ?: i, o.u ?: u, o.strike ?: strike, o.vert ?: vert, o.sz ?: sz, o.color ?: color, o.hl ?: hl, o.font ?: font)

    fun applyTo(p: RProps): RProps = p.copy(
        bold = b ?: p.bold,
        italic = i ?: p.italic,
        underline = u ?: p.underline,
        strike = strike ?: p.strike,
        sup = vert?.let { it == "superscript" } ?: p.sup,
        sub = vert?.let { it == "subscript" } ?: p.sub,
        sizePt = sz ?: p.sizePt,
        color = when (color) { null -> p.color; "auto" -> null; else -> Ox.parseColor(color) ?: p.color },
        highlight = when (hl) { null -> p.highlight; "none" -> null; else -> Wd.highlight(hl) ?: p.highlight },
        font = font ?: p.font,
    )

    companion object { val Empty = ROv() }
}

/**
 * The look of a stretch of text. [rPr] is the run's own formatting element from the file (kept and
 * re-written on save); [ov] holds changes made here.
 */
data class RunStyle(val rPr: Element?, val base: RProps, val ov: ROv = ROv.Empty) {
    val eff: RProps by lazy(LazyThreadSafetyMode.NONE) { ov.applyTo(base) }
    val bold get() = eff.bold
    val italic get() = eff.italic
    val underline get() = eff.underline
}

/** Word's fixed highlight colours. */
object Wd {
    val highlights = listOf(
        "yellow" to 0xFFFFFF00, "green" to 0xFF00FF00, "cyan" to 0xFF00FFFF, "magenta" to 0xFFFF00FF,
        "blue" to 0xFF0000FF, "red" to 0xFFFF0000, "darkBlue" to 0xFF000080, "darkCyan" to 0xFF008080,
        "darkGreen" to 0xFF008000, "darkMagenta" to 0xFF800080, "darkRed" to 0xFF800000, "darkYellow" to 0xFF808000,
        "darkGray" to 0xFF808080, "lightGray" to 0xFFC0C0C0, "black" to 0xFF000000,
    ).map { it.first to it.second.toInt() }

    fun highlight(v: String?): Int? = highlights.firstOrNull { it.first == v }?.second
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
    /** Line spacing in 240ths of a line (240 = single), when set as a multiple. */
    var lineAuto = 0
    var shade: Int? = null
    var pageBreakBefore = false
    /** Style used for text typed into an empty paragraph. */
    var defaultStyle by mutableStateOf(RunStyle(null, RProps()))
    /** Formatting picked with nothing selected: applies to what's typed next. */
    var typing: RunStyle? = null

    val text: String get() = value.text
    val images: List<DImage> get() = attrs.mapNotNull { (it as? DObj)?.image }
    val pageBreak: Boolean get() = attrs.any { it is DObj && it.el.ln == "br" && it.el.a("type") == "page" }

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

    /** Characters [s, e) replaced by [txt], styled like the first replaced character. */
    fun replaceRange(s: Int, e: Int, txt: String) {
        val st = (attrs.getOrNull(s) as? RunStyle) ?: styleAt(s)
        val a = ArrayList<Any>(attrs.size - (e - s) + txt.length)
        a.addAll(attrs.subList(0, s))
        repeat(txt.length) { a.add(st) }
        a.addAll(attrs.subList(e, attrs.size))
        val t = text.substring(0, s) + txt + text.substring(e)
        set(t, a, TextRange(s, s + txt.length))
        dirty = true
    }

    /** A picture or other object put in at [pos]. */
    fun insertObj(pos: Int, o: DObj) {
        val at = pos.coerceIn(0, text.length)
        val a = ArrayList(attrs)
        a.add(at, o)
        set(text.substring(0, at) + o.char + text.substring(at), a, TextRange(at + 1))
        dirty = true
    }

    /** Applies [f] to the characters in [r] (or to the empty paragraph's default style). */
    fun mapStyles(r: IntRange, f: (RunStyle) -> RunStyle) {
        val cache = HashMap<RunStyle, RunStyle>()
        var any = false
        val na = attrs.mapIndexed { i, a -> if (i in r && a is RunStyle) { any = true; cache.getOrPut(a) { f(a) } } else a }
        if (any) attrs = na
        defaultStyle = if (!any || r.isEmpty()) f(defaultStyle) else defaultStyle
        dirty = true
    }
}

class DCell(val container: DContainer, val span: Int, val fill: Int?)
class DRow(val cells: List<DCell>)
class DTable(val el: Element, val rows: List<DRow>, val grid: List<Int>, val borders: Boolean) : DBlock()
class DGroup(val outer: Element, val container: DContainer) : DBlock()

/** A list of blocks that live inside one element: the body, a table cell, or a content control. */
class DContainer(val el: Element) {
    val blocks = mutableStateListOf<DBlock>()
    val removed = ArrayList<Element>()
}

private class StyleDef(val id: String, val type: String, val basedOn: String?, val rPr: Element?, val pPr: Element?, val name: String)

private class NumLevel(val fmt: String, val text: String, val start: Int)

class DocxDoc(val pkg: Pkg, val part: String, val dom: Document, val body: DContainer, val pageWTw: Int, val marginTw: Int, val marginRTw: Int) {
    private lateinit var styles: Map<String, StyleDef>
    private var defaultRPr: Element? = null
    private var defaultPStyle: String? = null
    private var numbering: Map<String, Map<Int, NumLevel>> = emptyMap()
    private var numStarts: Map<String, Int> = emptyMap()
    private lateinit var rels: Map<String, Ox.Rel>
    private var majorFont: String? = null
    private var minorFont: String? = null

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

    /** The top-level block (in the body) that holds [p]. */
    fun topBlockOf(p: DPara): DBlock? {
        fun has(b: DBlock): Boolean = when (b) {
            is DPara -> b === p
            is DTable -> b.rows.any { r -> r.cells.any { c -> c.container.blocks.any { has(it) } } }
            is DGroup -> b.container.blocks.any { has(it) }
        }
        return body.blocks.firstOrNull { has(it) }
    }

    // ---------- Reading ----------

    private fun stylesPart(): String? = rels.values.firstOrNull { it.type.endsWith("/styles") }?.target

    private fun loadStyles() {
        val map = HashMap<String, StyleDef>()
        val sd = runCatching { pkg.dom(stylesPart() ?: Ox.resolve(part, "styles.xml")) }.getOrNull()
        val root = sd?.documentElement
        defaultRPr = null
        defaultPStyle = null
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

    private fun numberingPart(): String? = rels.values.firstOrNull { it.type.endsWith("/numbering") }?.target

    private fun loadNumbering() {
        val t = numberingPart() ?: return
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
        val starts = HashMap<String, Int>()
        for (n in root.kids("num")) {
            val id = n.a("numId") ?: continue
            nums[id] = abs[n.kid("abstractNumId")?.a("val")] ?: continue
            n.kids("lvlOverride").firstOrNull { it.a("ilvl") == "0" }?.kid("startOverride")?.a("val")?.toIntOrNull()?.let { starts[id] = it }
        }
        numbering = nums
        numStarts = starts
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

    private fun themeFont(v: String?): String? = when {
        v == null -> null
        v.startsWith("major") -> majorFont
        v.startsWith("minor") -> minorFont
        else -> null
    }

    fun applyRPr(p: RProps, r: Element?): RProps {
        r ?: return p
        var x = p
        for (k in r.kids()) when (k.ln) {
            "rFonts" -> (k.a("ascii") ?: k.a("hAnsi") ?: themeFont(k.a("asciiTheme") ?: k.a("hAnsiTheme")))?.let { x = x.copy(font = it) }
            "b" -> x = x.copy(bold = on(k) ?: x.bold)
            "i" -> x = x.copy(italic = on(k) ?: x.italic)
            "u" -> x = x.copy(underline = (k.a("val") ?: "single") != "none")
            "strike", "dstrike" -> x = x.copy(strike = on(k) ?: x.strike)
            "sz" -> k.a("val")?.toFloatOrNull()?.let { x = x.copy(sizePt = it / 2f) }
            "color" -> x = x.copy(color = k.a("val")?.takeIf { it != "auto" }?.let { Ox.parseColor(it) })
            "highlight" -> x = x.copy(highlight = Wd.highlight(k.a("val")))
            "shd" -> k.a("fill")?.takeIf { it != "auto" }?.let { Ox.parseColor(it) }?.let { x = x.copy(highlight = it) }
            "vertAlign" -> { val v = k.a("val"); x = x.copy(sup = v == "superscript", sub = v == "subscript") }
            "caps" -> x = x.copy(caps = on(k) ?: x.caps)
            "vanish" -> x = x.copy(hidden = on(k) ?: x.hidden)
        }
        return x
    }

    private fun paraBase(pStyle: String?): RProps {
        var p = applyRPr(RProps(sizePt = 10f, font = minorFont), defaultRPr)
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
        p.lineAuto = if ((sp?.a("lineRule") ?: "auto") == "auto") sp?.a("line")?.toIntOrNull() ?: 0 else 0
        p.shade = pPr?.kid("shd")?.a("fill")?.takeIf { it != "auto" }?.let { Ox.parseColor(it) }
        p.pageBreakBefore = on(pProp(pPr, pStyle, "pageBreakBefore")) == true
        p.defaultStyle = RunStyle(pPr?.kid("rPr"), runBase(base, pPr?.kid("rPr")))
        p.typing = null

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
        val b = t.kid("tblPr")?.kid("tblBorders")
        val borders = b == null || b.kids().any { (it.a("val") ?: "none") !in setOf("none", "nil") }
        return DTable(t, rows, grid, borders)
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
            val start = if (l == 0) numStarts[id] ?: def.start else def.start
            cnt[l] = if (cnt[l] < 0) start else cnt[l] + 1
            for (k in l + 1 until 9) cnt[k] = -1
            p.listLabel = when (def.fmt) {
                "bullet" -> when (l % 3) { 0 -> "•"; 1 -> "◦"; else -> "▪" }
                "none" -> ""
                else -> {
                    var s = def.text
                    for (k in 0..l) {
                        val f = lv[k]?.fmt ?: "decimal"
                        val v = if (cnt[k] < 0) (lv[k]?.start ?: 1) else cnt[k]
                        s = s.replace("%${k + 1}", fmtNum(v, f))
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

    // ---------- Editing: blocks ----------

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
        if (p.el.parentNode != null) c.removed.add(p.el)
    }

    // ---------- Editing: character formatting ----------

    private val rPrOrder = listOf(
        "rStyle", "rFonts", "b", "bCs", "i", "iCs", "caps", "smallCaps", "strike", "dstrike", "outline", "shadow", "emboss",
        "imprint", "noProof", "snapToGrid", "vanish", "webHidden", "color", "spacing", "w", "kern", "position", "sz", "szCs",
        "highlight", "u", "effect", "bdr", "shd", "fitText", "vertAlign", "rtl", "cs", "em", "lang", "eastAsianLayout",
        "specVanish", "oMath",
    )

    private fun setR(rPr: Element, local: String, vararg attrs: Pair<String, String>) =
        OPkg.setChild(rPr, local, rPrOrder, attrs.map { pfx + it.first to it.second }, pfx)

    private fun buildRPr(st: RunStyle): Element? {
        val src = st.rPr
        val o = st.ov
        if (o.isEmpty) return src?.cloneNode(true) as Element?
        val rPr = (src?.cloneNode(true) as Element?) ?: dom.createElement(pfx + "rPr")
        fun flag(local: String, v: Boolean) { if (v) setR(rPr, local) else setR(rPr, local, "val" to "0") }
        o.font?.let { setR(rPr, "rFonts", "ascii" to it, "hAnsi" to it, "eastAsia" to it, "cs" to it) }
        o.b?.let { flag("b", it); flag("bCs", it) }
        o.i?.let { flag("i", it); flag("iCs", it) }
        o.strike?.let { OPkg.removeChild(rPr, "dstrike"); flag("strike", it) }
        o.color?.let { setR(rPr, "color", "val" to it) }
        o.sz?.let { val hp = Math.round(it * 2).coerceIn(2, 3276).toString(); setR(rPr, "sz", "val" to hp); setR(rPr, "szCs", "val" to hp) }
        o.hl?.let {
            OPkg.removeChild(rPr, "shd")
            if (it == "none") OPkg.removeChild(rPr, "highlight") else setR(rPr, "highlight", "val" to it)
        }
        o.u?.let { setR(rPr, "u", "val" to if (it) "single" else "none") }
        o.vert?.let { if (it == "baseline") OPkg.removeChild(rPr, "vertAlign") else setR(rPr, "vertAlign", "val" to it) }
        return rPr
    }

    // ---------- Editing: paragraph formatting ----------

    private val pPrOrder = listOf(
        "pStyle", "keepNext", "keepLines", "pageBreakBefore", "framePr", "widowControl", "numPr", "suppressLineNumbers", "pBdr",
        "shd", "tabs", "suppressAutoHyphens", "kinsoku", "wordWrap", "overflowPunct", "topLinePunct", "autoSpaceDE", "autoSpaceDN",
        "bidi", "adjustRightInd", "snapToGrid", "spacing", "ind", "contextualSpacing", "mirrorIndents", "suppressOverlap", "jc",
        "textDirection", "textAlignment", "textboxTightWrap", "outlineLvl", "divId", "cnfStyle", "rPr", "sectPr", "pPrChange",
    )

    private fun pPrOf(p: DPara): Element {
        p.el.kid("pPr")?.let { return it }
        val e = dom.createElement(pfx + "pPr")
        p.el.insertBefore(e, p.el.firstChild)
        return e
    }

    /** Changes paragraph properties: the runs are written out first, then the paragraph is read again. */
    fun editPara(p: DPara, block: (Element) -> Unit) {
        val sel = p.value.selection
        writePara(p)
        block(pPrOf(p))
        readPara(p)
        val n = p.text.length
        p.value = p.value.copy(selection = TextRange(sel.start.coerceIn(0, n), sel.end.coerceIn(0, n)))
        p.dirty = true
    }

    fun setAlign(p: DPara, a: DAlign) = editPara(p) { pPr ->
        val v = when (a) { DAlign.Start -> "left"; DAlign.Center -> "center"; DAlign.End -> "right"; DAlign.Justify -> "both" }
        OPkg.setChild(pPr, "jc", pPrOrder, listOf(pfx + "val" to v), pfx)
    }

    private fun spacingOf(pPr: Element): Element = pPr.kid("spacing") ?: OPkg.setChild(pPr, "spacing", pPrOrder, pfx = pfx)

    /** Line spacing as a multiple of single (240 = 1.0). */
    fun setLineSpacing(p: DPara, line: Int) = editPara(p) { pPr ->
        val sp = spacingOf(pPr)
        sp.setAttribute(pfx + "line", line.toString())
        sp.setAttribute(pfx + "lineRule", "auto")
    }

    fun setSpaceBefore(p: DPara, tw: Int) = editPara(p) { pPr ->
        val sp = spacingOf(pPr)
        sp.removeAttribute(pfx + "beforeAutospacing")
        sp.setAttribute(pfx + "before", tw.toString())
    }

    fun setSpaceAfter(p: DPara, tw: Int) = editPara(p) { pPr ->
        val sp = spacingOf(pPr)
        sp.removeAttribute(pfx + "afterAutospacing")
        sp.setAttribute(pfx + "after", tw.toString())
    }

    private val numPrOrder = listOf("ilvl", "numId", "numberingChange", "ins")

    fun indent(p: DPara, more: Boolean) {
        val id = p.numId
        if (id != null) {
            val lvl = (p.ilvl + if (more) 1 else -1).coerceIn(0, 8)
            editPara(p) { pPr ->
                val numPr = pPr.kid("numPr") ?: OPkg.setChild(pPr, "numPr", pPrOrder, pfx = pfx)
                OPkg.setChild(numPr, "ilvl", numPrOrder, listOf(pfx + "val" to lvl.toString()), pfx)
                if (numPr.kid("numId") == null) OPkg.setChild(numPr, "numId", numPrOrder, listOf(pfx + "val" to id), pfx)
            }
            relabel()
            return
        }
        editPara(p) { pPr ->
            val ind = pPr.kid("ind") ?: OPkg.setChild(pPr, "ind", pPrOrder, pfx = pfx)
            val key = if (ind.hasAttribute(pfx + "start") && !ind.hasAttribute(pfx + "left")) "start" else "left"
            val cur = ind.getAttribute(pfx + key).toIntOrNull() ?: p.indentTw
            val nv = ((cur / 720) + if (more) 1 else -1).coerceAtLeast(0) * 720
            ind.setAttribute(pfx + key, nv.toString())
        }
    }

    /** "bullet", "decimal" or null for the paragraph's list. */
    fun listKind(p: DPara): String? {
        val lv = p.numId?.let { numbering[it] } ?: return null
        return if ((lv[p.ilvl]?.fmt ?: lv[0]?.fmt) == "bullet") "bullet" else "decimal"
    }

    /** Makes the paragraph a bulleted or numbered list item, or (null) a plain paragraph. */
    fun setList(p: DPara, kind: String?) {
        if (kind == null) {
            editPara(p) { pPr ->
                OPkg.removeChild(pPr, "numPr")
                val pStyle = pPr.kid("pStyle")?.a("val")
                if (pProp(null, pStyle, "numPr") != null) {
                    val numPr = OPkg.setChild(pPr, "numPr", pPrOrder, pfx = pfx)
                    OPkg.setChild(numPr, "numId", numPrOrder, listOf(pfx + "val" to "0"), pfx)
                }
            }
            relabel()
            return
        }
        // Continue the list of the paragraph above when it's the same kind.
        val c = containerOf(p)
        val prev = c?.blocks?.getOrNull(c.blocks.indexOf(p) - 1) as? DPara
        val numId = prev?.takeIf { listKind(it) == kind }?.numId ?: newNum(kind) ?: return
        val lvl = if (p.numId != null) p.ilvl else 0
        editPara(p) { pPr ->
            val numPr = OPkg.setChild(pPr, "numPr", pPrOrder, pfx = pfx)
            OPkg.setChild(numPr, "ilvl", numPrOrder, listOf(pfx + "val" to lvl.toString()), pfx)
            OPkg.setChild(numPr, "numId", numPrOrder, listOf(pfx + "val" to numId), pfx)
        }
        relabel()
    }

    private val wNs: String get() = dom.documentElement.getAttribute("xmlns:" + pfx.removeSuffix(":")).ifEmpty { "http://schemas.openxmlformats.org/wordprocessingml/2006/main" }

    private fun refreshRels() { rels = Ox.rels(pkg, part) }

    /** Adds a part the document links to (numbering, styles) with its relationship and content type. */
    private fun newLinkedPart(base: String, relType: String, mime: String, xml: String): String {
        val dir = part.substringBeforeLast('/', "")
        val name = if (!pkg.has("$dir/$base.xml")) "$dir/$base.xml".trimStart('/') else OPkg.uniquePart(pkg, dir, base, "xml")
        pkg.put(name, xml.toByteArray(Charsets.UTF_8))
        OPkg.ensureOverride(pkg, name, mime)
        OPkg.addRel(pkg, part, OPkg.RelBase + relType, name)
        refreshRels()
        return name
    }

    private var absIds = HashMap<String, String>()

    /** A new list instance (numbering restarts) of [kind]; returns its numId. */
    private fun newNum(kind: String): String? = runCatching {
        val np = numberingPart() ?: newLinkedPart(
            "numbering", "numbering", "application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml",
            "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\r\n<w:numbering xmlns:w=\"$wNs\"></w:numbering>",
        )
        val d = pkg.dom(np) ?: return null
        val root = d.documentElement
        val w = root.pfx
        fun el(name: String, vararg at: Pair<String, String>): Element = d.createElement(w + name).also { e -> at.forEach { e.setAttribute(w + it.first, it.second) } }
        var absId = absIds[kind]?.takeIf { id -> root.kids("abstractNum").any { it.a("abstractNumId") == id } }
        if (absId == null) {
            absId = ((root.kids("abstractNum").mapNotNull { it.a("abstractNumId")?.toIntOrNull() }.maxOrNull() ?: -1) + 1).toString()
            val an = el("abstractNum", "abstractNumId" to absId)
            an.appendChild(el("multiLevelType", "val" to "hybridMultilevel"))
            for (i in 0..8) {
                val lvl = el("lvl", "ilvl" to "$i")
                lvl.appendChild(el("start", "val" to "1"))
                if (kind == "bullet") {
                    lvl.appendChild(el("numFmt", "val" to "bullet"))
                    lvl.appendChild(el("lvlText", "val" to when (i % 3) { 0 -> "•"; 1 -> "◦"; else -> "▪" }))
                } else {
                    lvl.appendChild(el("numFmt", "val" to when (i % 3) { 0 -> "decimal"; 1 -> "lowerLetter"; else -> "lowerRoman" }))
                    lvl.appendChild(el("lvlText", "val" to "%${i + 1}."))
                }
                lvl.appendChild(el("lvlJc", "val" to "left"))
                val ppr = el("pPr")
                ppr.appendChild(el("ind", "left" to "${720 * (i + 1)}", "hanging" to "360"))
                lvl.appendChild(ppr)
                an.appendChild(lvl)
            }
            // Every abstractNum comes before the first num.
            val firstNum = root.kids().firstOrNull { it.ln == "num" || it.ln == "numIdMacAtCleanup" }
            if (firstNum != null) root.insertBefore(an, firstNum) else root.appendChild(an)
            absIds[kind] = absId
        }
        val numId = ((root.kids("num").mapNotNull { it.a("numId")?.toIntOrNull() }.maxOrNull() ?: 0) + 1).toString()
        val num = el("num", "numId" to numId)
        num.appendChild(el("abstractNumId", "val" to absId))
        if (kind != "bullet") {
            val ov = el("lvlOverride", "ilvl" to "0")
            ov.appendChild(el("startOverride", "val" to "1"))
            num.appendChild(ov)
        }
        val cleanup = root.kid("numIdMacAtCleanup")
        if (cleanup != null) root.insertBefore(num, cleanup) else root.appendChild(num)
        OPkg.putDom(pkg, np, d)
        loadNumbering()
        numId
    }.getOrNull()

    /** The paragraph's style as one of the names the toolbar offers, or its own name. */
    fun styleName(p: DPara): String {
        val id = p.el.kid("pPr")?.kid("pStyle")?.a("val") ?: defaultPStyle
        return styles[id ?: ""]?.name ?: "Normal"
    }

    /** Applies a paragraph style by name ("Normal", "Title", "heading 1"…), adding a definition if the file has none. */
    fun setStyle(p: DPara, name: String) {
        val id = styleIdFor(name)
        editPara(p) { pPr ->
            if (id == null || (name.equals("normal", true) && id == defaultPStyle)) OPkg.removeChild(pPr, "pStyle")
            else OPkg.setChild(pPr, "pStyle", pPrOrder, listOf(pfx + "val" to id), pfx)
        }
        relabel()
    }

    private fun styleIdFor(name: String): String? {
        styles.values.firstOrNull { it.type == "paragraph" && it.name.equals(name, true) }?.let { return it.id }
        if (name.equals("normal", true)) return defaultPStyle
        return runCatching { addStyle(name) }.getOrNull()
    }

    private fun addStyle(name: String): String? {
        val sp = stylesPart() ?: newLinkedPart(
            "styles", "styles", "application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml",
            "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\r\n<w:styles xmlns:w=\"$wNs\"><w:docDefaults><w:rPrDefault><w:rPr>" +
                "<w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/></w:rPr></w:rPrDefault><w:pPrDefault/></w:docDefaults>" +
                "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style></w:styles>",
        )
        val d = pkg.dom(sp) ?: return null
        val root = d.documentElement
        val w = root.pfx
        val ids = root.kids("style").mapNotNull { it.a("styleId") }.toSet()
        val key = name.lowercase()
        var id = name.replace(" ", "").replaceFirstChar { it.uppercase() }
        var k = 1
        while (id in ids) { id = name.replace(" ", "").replaceFirstChar { it.uppercase() } + "X$k"; k++ }
        fun el(n: String, vararg at: Pair<String, String>): Element = d.createElement(w + n).also { e -> at.forEach { e.setAttribute(w + it.first, it.second) } }
        val s = el("style", "type" to "paragraph", "styleId" to id)
        s.appendChild(el("name", "val" to if (key == "title") "Title" else key))
        val normal = root.kids("style").firstOrNull { it.a("type") == "paragraph" && (it.a("default") == "1" || it.a("default") == "true") }?.a("styleId")
        if (normal != null) { s.appendChild(el("basedOn", "val" to normal)); s.appendChild(el("next", "val" to normal)) }
        val level = key.removePrefix("heading ").trim().toIntOrNull()
        s.appendChild(el("uiPriority", "val" to if (key == "title") "10" else "9"))
        s.appendChild(el("qFormat"))
        val pPr = el("pPr")
        val rPr = el("rPr")
        if (key == "title") {
            pPr.appendChild(el("spacing", "after" to "80", "line" to "240", "lineRule" to "auto"))
            pPr.appendChild(el("contextualSpacing"))
            rPr.appendChild(el("kern", "val" to "28"))
            rPr.appendChild(el("sz", "val" to "56")); rPr.appendChild(el("szCs", "val" to "56"))
        } else {
            val lv = (level ?: 1).coerceIn(1, 9)
            pPr.appendChild(el("keepNext")); pPr.appendChild(el("keepLines"))
            pPr.appendChild(el("spacing", "before" to if (lv == 1) "240" else "40", "after" to "0"))
            pPr.appendChild(el("outlineLvl", "val" to "${lv - 1}"))
            rPr.appendChild(el("b")); rPr.appendChild(el("bCs"))
            rPr.appendChild(el("color", "val" to if (lv == 1) "2F5496" else "1F3763"))
            val sz = when (lv) { 1 -> "32"; 2 -> "26"; else -> "24" }
            rPr.appendChild(el("sz", "val" to sz)); rPr.appendChild(el("szCs", "val" to sz))
        }
        s.appendChild(pPr)
        s.appendChild(rPr)
        root.appendChild(s)
        OPkg.putDom(pkg, sp, d)
        loadStyles()
        return id
    }

    // ---------- Editing: inserting ----------

    private fun nextDocPrId(): Int = (dom.documentElement.findAll("docPr").mapNotNull { it.a("id")?.toIntOrNull() }.maxOrNull() ?: 0) + 1

    /** Puts a picture into [p] at [pos]: media part, relationship, content type and an inline drawing. */
    fun insertImage(p: DPara, pos: Int, img: PickedImage) {
        val media = OPkg.uniquePart(pkg, part.substringBeforeLast('/', "word") + "/media", "image", img.ext)
        pkg.put(media, img.bytes)
        OPkg.ensureDefault(pkg, img.ext, img.mime)
        val rid = OPkg.addRel(pkg, part, OPkg.RelImage, media)
        refreshRels()
        val root = dom.documentElement
        val wp = OPkg.ensureNs(root, "wp", "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing")
        val r = OPkg.ensureNs(root, "r", OPkg.RNs)
        // Fit the page width; small pictures keep their size at 96 dpi.
        val maxW = ((pageWTw - marginTw - marginRTw).coerceAtLeast(2000)) * 635L
        var cx = img.wPx * 9525L
        var cy = img.hPx * 9525L
        if (cx > maxW) { cy = cy * maxW / cx; cx = maxW }
        cx = cx.coerceAtLeast(9525); cy = cy.coerceAtLeast(9525)
        val id = nextDocPrId()
        fun el(n: String, vararg at: Pair<String, String>): Element = dom.createElement(n).also { e -> at.forEach { e.setAttribute(it.first, it.second) } }
        val drawing = el(pfx + "drawing")
        val inline = el(wp + "inline", "distT" to "0", "distB" to "0", "distL" to "0", "distR" to "0")
        inline.appendChild(el(wp + "extent", "cx" to "$cx", "cy" to "$cy"))
        inline.appendChild(el(wp + "effectExtent", "l" to "0", "t" to "0", "r" to "0", "b" to "0"))
        inline.appendChild(el(wp + "docPr", "id" to "$id", "name" to "Picture $id"))
        val gfp = el(wp + "cNvGraphicFramePr")
        gfp.appendChild(el("a:graphicFrameLocks", "xmlns:a" to OPkg.ANs, "noChangeAspect" to "1"))
        inline.appendChild(gfp)
        val graphic = el("a:graphic", "xmlns:a" to OPkg.ANs)
        val gd = el("a:graphicData", "uri" to "http://schemas.openxmlformats.org/drawingml/2006/picture")
        val pic = el("pic:pic", "xmlns:pic" to "http://schemas.openxmlformats.org/drawingml/2006/picture")
        val nv = el("pic:nvPicPr")
        nv.appendChild(el("pic:cNvPr", "id" to "0", "name" to media.substringAfterLast('/')))
        nv.appendChild(el("pic:cNvPicPr"))
        pic.appendChild(nv)
        val bf = el("pic:blipFill")
        bf.appendChild(el("a:blip", r + "embed" to rid))
        val stretch = el("a:stretch"); stretch.appendChild(el("a:fillRect")); bf.appendChild(stretch)
        pic.appendChild(bf)
        val spPr = el("pic:spPr")
        val xfrm = el("a:xfrm")
        xfrm.appendChild(el("a:off", "x" to "0", "y" to "0"))
        xfrm.appendChild(el("a:ext", "cx" to "$cx", "cy" to "$cy"))
        spPr.appendChild(xfrm)
        val geom = el("a:prstGeom", "prst" to "rect"); geom.appendChild(el("a:avLst")); spPr.appendChild(geom)
        pic.appendChild(spPr)
        gd.appendChild(pic)
        graphic.appendChild(gd)
        inline.appendChild(graphic)
        drawing.appendChild(inline)
        p.insertObj(pos, DObj(drawing, null, true, DImage(media, cx / 12700f, cy / 12700f), true))
    }

    /** Writes every change into the XML so blocks can be added next to existing elements. */
    fun flush() = writeContainer(body)

    private fun insertAfter(p: DPara, el: Element): DContainer? {
        flush()
        val c = containerOf(p) ?: return null
        val parent = p.el.parentNode ?: return null
        parent.insertBefore(el, p.el.nextSibling)
        return c
    }

    /** A table of [rows] × [cols] with simple borders, after [p]. Returns the first cell's paragraph. */
    fun insertTable(p: DPara, rows: Int, cols: Int): DPara? {
        fun el(n: String, vararg at: Pair<String, String>): Element = dom.createElement(pfx + n).also { e -> at.forEach { e.setAttribute(pfx + it.first, it.second) } }
        val width = (pageWTw - marginTw - marginRTw).coerceAtLeast(2000)
        val cw = width / cols
        val tbl = el("tbl")
        val tblPr = el("tblPr")
        tblPr.appendChild(el("tblW", "w" to "0", "type" to "auto"))
        val b = el("tblBorders")
        for (side in listOf("top", "left", "bottom", "right", "insideH", "insideV")) b.appendChild(el(side, "val" to "single", "sz" to "4", "space" to "0", "color" to "auto"))
        tblPr.appendChild(b)
        tblPr.appendChild(el("tblLook", "val" to "04A0", "firstRow" to "1", "lastRow" to "0", "firstColumn" to "1", "lastColumn" to "0", "noHBand" to "0", "noVBand" to "1"))
        tbl.appendChild(tblPr)
        val grid = el("tblGrid")
        repeat(cols) { grid.appendChild(el("gridCol", "w" to "$cw")) }
        tbl.appendChild(grid)
        repeat(rows) {
            val tr = el("tr")
            repeat(cols) {
                val tc = el("tc")
                val tcPr = el("tcPr"); tcPr.appendChild(el("tcW", "w" to "$cw", "type" to "dxa")); tc.appendChild(tcPr)
                tc.appendChild(el("p"))
                tr.appendChild(tc)
            }
            tbl.appendChild(tr)
        }
        val c = insertAfter(p, tbl) ?: return null
        val t = readTable(tbl)
        val i = c.blocks.indexOf(p)
        c.blocks.add(i + 1, t)
        // A paragraph always follows a table.
        if (c.blocks.getOrNull(i + 2) !is DPara) {
            val after = el("p")
            tbl.parentNode.insertBefore(after, tbl.nextSibling)
            c.blocks.add(i + 2, DPara(after).also { readPara(it) })
        }
        relabel()
        return t.rows.firstOrNull()?.cells?.firstOrNull()?.container?.blocks?.firstOrNull() as? DPara
    }

    /** A page break in its own paragraph after [p]; returns the paragraph after the break. */
    fun insertPageBreak(p: DPara): DPara? {
        val np = dom.createElement(pfx + "p")
        val r = dom.createElement(pfx + "r")
        val br = dom.createElement(pfx + "br"); br.setAttribute(pfx + "type", "page")
        r.appendChild(br); np.appendChild(r)
        val c = insertAfter(p, np) ?: return null
        val i = c.blocks.indexOf(p)
        val bp = DPara(np).also { readPara(it) }
        c.blocks.add(i + 1, bp)
        if (c.blocks.getOrNull(i + 2) !is DPara) {
            val after = dom.createElement(pfx + "p")
            p.el.kid("pPr")?.let { after.appendChild(it.cloneNode(true)) }
            np.parentNode.insertBefore(after, np.nextSibling)
            c.blocks.add(i + 2, DPara(after).also { readPara(it) })
        }
        relabel()
        return c.blocks.getOrNull(i + 2) as? DPara
    }

    // ---------- Writing ----------

    fun writePara(p: DPara) {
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
                rp.kids("moveFrom").forEach { rp.removeChild(it) }
                rp.kids("moveTo").forEach { rp.removeChild(it) }
                r.appendChild(rp)
            }
            val sb = StringBuilder()
            fun flushText() {
                if (sb.isEmpty()) return
                val t = dom.createElement(pfx + "t")
                t.setAttribute("xml:space", "preserve")
                t.appendChild(dom.createTextNode(sb.toString()))
                r.appendChild(t)
                sb.setLength(0)
            }
            for (k in i until j) when (val ch = text[k]) {
                '\t' -> { flushText(); r.appendChild(dom.createElement(pfx + "tab")) }
                DObj.LineBreak, '\n' -> { flushText(); r.appendChild(dom.createElement(pfx + "br")) }
                else -> sb.append(ch)
            }
            flushText()
            el.appendChild(r)
            i = j
        }
        // The paragraph mark carries the formatting chosen for an empty paragraph.
        if (text.isEmpty() && !p.defaultStyle.ov.isEmpty) {
            val pPr = pPrOf(p)
            buildRPr(p.defaultStyle)?.let { rp ->
                listOf("rPrChange", "ins", "del", "moveFrom", "moveTo").forEach { n -> rp.kids(n).forEach { rp.removeChild(it) } }
                pPr.kids("rPr").forEach { pPr.removeChild(it) }
                OPkg.insertOrdered(pPr, rp, pPrOrder)
            }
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
        /** Reads the document; [bytes] replaces the main part (used to step back through undo). */
        fun load(pkg: Pkg, bytes: ByteArray? = null): DocxDoc {
            val part = Ox.mainPart(pkg, "word/document.xml")
            val dom = (if (bytes != null) Ox.dom(bytes) else pkg.dom(part)) ?: error("No document")
            val root = dom.documentElement
            val bodyEl = root.kid("body") ?: error("No body")
            val sect = bodyEl.kid("sectPr")
            val pgW = sect?.kid("pgSz")?.a("w")?.toIntOrNull() ?: 11906
            val mar = sect?.kid("pgMar")?.a("left")?.toIntOrNull() ?: 1440
            val marR = sect?.kid("pgMar")?.a("right")?.toIntOrNull() ?: mar
            val d = DocxDoc(pkg, part, dom, DContainer(bodyEl), pgW, mar, marR)
            d.rels = Ox.rels(pkg, part)
            runCatching {
                val (ma, mi) = Ox.themeFonts(pkg, d.rels.values.firstOrNull { it.type.endsWith("/theme") }?.target)
                d.majorFont = ma; d.minorFont = mi
            }
            d.loadStyles()
            runCatching { d.loadNumbering() }
            d.readContainer(d.body)
            d.relabel()
            return d
        }
    }
}
