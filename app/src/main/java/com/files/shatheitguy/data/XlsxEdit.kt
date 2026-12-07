package com.files.shatheitguy.data

import org.w3c.dom.Document
import org.w3c.dom.Element

/** Rows (or columns) inserted at [at] when [n] > 0, or -[n] of them deleted from [at]. */
data class XShiftOp(val rows: Boolean, val at: Int, val n: Int)

/** Moving references when rows or columns are inserted or deleted. */
object XShift {
    /** [kind]: 0 a single cell, 1 the start of a range, 2 its end. Null when the cell was deleted. */
    fun coord(v: Int, at: Int, n: Int, kind: Int): Int? {
        if (v < 0) return v
        if (n > 0) return if (v >= at) v + n else v
        val k = -n
        return when {
            v < at -> v
            v >= at + k -> v - k
            kind == 1 -> at
            kind == 2 -> at - 1
            else -> null
        }
    }

    fun range(r: XRange, op: XShiftOp): XRange? = if (op.rows) {
        val a = coord(r.r1, op.at, op.n, 1); val b = coord(r.r2, op.at, op.n, 2)
        if (a == null || b == null || b < a) null else r.copy(r1 = a, r2 = b)
    } else {
        val a = coord(r.c1, op.at, op.n, 1); val b = coord(r.c2, op.at, op.n, 2)
        if (a == null || b == null || b < a) null else r.copy(c1 = a, c2 = b)
    }

    /** A space-separated list of areas ("A1:B4 D2"), moved; areas that were deleted drop out. */
    fun refList(s: String, ops: List<XShiftOp>): String {
        val items = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (items.isEmpty()) return s
        val out = items.mapNotNull { item ->
            var r = XRange.parse(item) ?: return@mapNotNull item
            for (op in ops) r = range(r, op) ?: return@mapNotNull null
            r.ref()
        }
        return if (out.isEmpty()) "A1" else out.joinToString(" ")
    }

    /** A formula with references to the changed sheet moved ([mine] says which sheet names refer to it). */
    fun formula(f: String, mine: (String?) -> Boolean, op: XShiftOp): String {
        val toks = runCatching { XFormula.tokenize(f) }.getOrNull() ?: return f
        val sb = StringBuilder()
        var last = 0
        var i = 0
        fun fmt(t: XFormula.Tok.Ref, row: Int, col: Int): String {
            val raw = f.substring(t.start, t.end)
            val bang = raw.lastIndexOf('!')
            val o = StringBuilder()
            if (bang >= 0) o.append(raw, 0, bang + 1)
            if (col >= 0) { if (t.absC) o.append('$'); o.append(XRef.colName(col)) }
            if (row >= 0) { if (t.absR) o.append('$'); o.append(row + 1) }
            return o.toString()
        }
        fun moved(t: XFormula.Tok.Ref, kind: Int): Pair<Int, Int>? {
            var r = t.row; var c = t.col
            if (op.rows) r = coord(r, op.at, op.n, kind) ?: return null else c = coord(c, op.at, op.n, kind) ?: return null
            return r to c
        }
        while (i < toks.size) {
            val t = toks[i]
            if (t !is XFormula.Tok.Ref || f.getOrNull(t.end) == '(') { i++; continue }
            val e = if ((toks.getOrNull(i + 1) as? XFormula.Tok.Op)?.op == ":") toks.getOrNull(i + 2) as? XFormula.Tok.Ref else null
            if (!mine(t.sheet)) { i += if (e != null) 3 else 1; continue }
            if (e != null) {
                val a = moved(t, 1); val b = moved(e, 2)
                sb.append(f, last, t.start)
                val bad = a == null || b == null || (op.rows && t.row >= 0 && b.first < a.first) || (!op.rows && t.col >= 0 && b.second < a.second)
                if (bad) sb.append("#REF!")
                else { sb.append(fmt(t, a!!.first, a.second)); sb.append(f, t.end, e.start); sb.append(fmt(e, b!!.first, b.second)) }
                last = e.end
                i += 3
            } else {
                val a = moved(t, 0)
                sb.append(f, last, t.start)
                sb.append(if (a == null) "#REF!" else fmt(t, a.first, a.second))
                last = t.end
                i++
            }
        }
        sb.append(f, last, f.length)
        return sb.toString()
    }
}

/** Adds cell formats to xl/styles.xml, reusing an identical existing one when there is one. */
class XStyler(private val book: XBook) {
    private val pkg = book.pkg
    private val part: String = book.stylesPart ?: createStyles()
    private val doc: Document = pkg.dom(part) ?: error("No styles")
    private val root: Element = doc.documentElement
    private val pfx = root.pfx
    private val canon = HashMap<String, MutableList<String>>()
    private val cache = HashMap<String, Int>()

    private val sectionOrder = listOf("numFmts", "fonts", "fills", "borders", "cellStyleXfs", "cellXfs", "cellStyles", "dxfs", "tableStyles", "colors", "extLst")
    private val fontOrder = listOf("b", "i", "strike", "condense", "extend", "outline", "shadow", "u", "vertAlign", "sz", "color", "name", "family", "charset", "scheme")
    private val borderOrder = listOf("start", "left", "end", "right", "top", "bottom", "diagonal", "vertical", "horizontal")
    private val xfOrder = listOf("alignment", "protection", "extLst")

    private fun createStyles(): String {
        val dir = book.part.substringBeforeLast('/', "xl")
        val name = if (!pkg.has("$dir/styles.xml")) "$dir/styles.xml" else OPkg.uniquePart(pkg, dir, "styles", "xml")
        val ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        val xml = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\r\n<styleSheet xmlns=\"$ns\">" +
            "<fonts count=\"1\"><font><sz val=\"11\"/><name val=\"Calibri\"/><family val=\"2\"/></font></fonts>" +
            "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>" +
            "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>" +
            "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>" +
            "<cellXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/></cellXfs>" +
            "<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>"
        pkg.put(name, xml.toByteArray(Charsets.UTF_8))
        OPkg.ensureOverride(pkg, name, "application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml")
        OPkg.addRel(pkg, book.part, OPkg.RelBase + "styles", name)
        book.stylesPart = name
        return name
    }

    private fun section(name: String): Element {
        root.kid(name)?.let { return it }
        val e = doc.createElement(pfx + name)
        e.setAttribute("count", "0")
        OPkg.insertOrdered(root, e, sectionOrder)
        return e
    }

    private fun canonOf(e: Element): String {
        val sb = StringBuilder()
        fun w(n: Element) {
            sb.append('<').append(n.ln)
            val at = n.attributes
            val list = (0 until at.length).map { at.item(it) }.filter { !it.nodeName.startsWith("xmlns") }.map { Ox.local(it.nodeName) to it.nodeValue }.sortedBy { it.first }
            for ((k, v) in list) sb.append(' ').append(k).append('=').append(v)
            sb.append('>')
            for (k in n.kids()) w(k)
            sb.append("</>")
        }
        w(e)
        return sb.toString()
    }

    /** Index of an entry equal to [e] in the section, adding it when there's none. */
    private fun findOrAdd(sec: String, child: String, e: Element): Int {
        val s = section(sec)
        val list = canon.getOrPut(sec) { s.kids(child).map { canonOf(it) }.toMutableList() }
        val key = canonOf(e)
        val i = list.indexOf(key)
        if (i >= 0) return i
        s.appendChild(e)
        list.add(key)
        s.setAttribute("count", list.size.toString())
        return list.size - 1
    }

    private fun item(sec: String, child: String, idx: Int): Element? = root.kid(sec)?.kids(child)?.getOrNull(idx)

    private fun newEl(name: String, vararg at: Pair<String, String>) = doc.createElement(pfx + name).also { e -> at.forEach { e.setAttribute(it.first, it.second) } }

    private val builtInFmt = mapOf(
        "General" to 0, "0" to 1, "0.00" to 2, "#,##0" to 3, "#,##0.00" to 4, "0%" to 9, "0.00%" to 10, "0.00E+00" to 11,
        "m/d/yyyy" to 14, "d-mmm-yy" to 15, "h:mm AM/PM" to 18, "h:mm:ss AM/PM" to 19, "h:mm" to 20, "h:mm:ss" to 21, "@" to 49,
    )

    private fun numFmtId(code: String): Int {
        builtInFmt[code]?.let { return it }
        val s = section("numFmts")
        s.kids("numFmt").firstOrNull { it.a("formatCode") == code }?.a("numFmtId")?.toIntOrNull()?.let { return it }
        val id = maxOf(163, s.kids("numFmt").mapNotNull { it.a("numFmtId")?.toIntOrNull() }.maxOrNull() ?: 0) + 1
        s.appendChild(newEl("numFmt", "numFmtId" to id.toString(), "formatCode" to code))
        s.setAttribute("count", s.kids("numFmt").size.toString())
        return id
    }

    /**
     * The style [s] with some parts changed; returns the index of the resulting cell format.
     * [key] identifies the change so repeated calls for the same source style are cheap.
     */
    fun derive(
        s: Int, key: String,
        font: ((Element) -> Unit)? = null, fill: ((Element) -> Unit)? = null, border: ((Element) -> Unit)? = null,
        align: ((Element) -> Unit)? = null, numFmt: String? = null,
    ): Int {
        cache["$s|$key"]?.let { return it }
        val base = item("cellXfs", "xf", s) ?: item("cellXfs", "xf", 0)
        val xf = (base?.cloneNode(true) as Element?) ?: newEl("xf", "numFmtId" to "0", "fontId" to "0", "fillId" to "0", "borderId" to "0", "xfId" to "0")
        if (font != null) {
            val f = (item("fonts", "font", xf.getAttribute("fontId").toIntOrNull() ?: 0)?.cloneNode(true) as Element?) ?: newEl("font")
            font(f)
            xf.setAttribute("fontId", findOrAdd("fonts", "font", f).toString()); xf.setAttribute("applyFont", "1")
        }
        if (fill != null) {
            val f = newEl("fill")
            fill(f)
            xf.setAttribute("fillId", findOrAdd("fills", "fill", f).toString()); xf.setAttribute("applyFill", "1")
        }
        if (border != null) {
            val b = (item("borders", "border", xf.getAttribute("borderId").toIntOrNull() ?: 0)?.cloneNode(true) as Element?) ?: newEl("border")
            for (side in listOf("left", "right", "top", "bottom", "diagonal")) if (b.kid(side) == null && !(side == "left" && b.kid("start") != null) && !(side == "right" && b.kid("end") != null)) OPkg.insertOrdered(b, newEl(side), borderOrder)
            border(b)
            xf.setAttribute("borderId", findOrAdd("borders", "border", b).toString()); xf.setAttribute("applyBorder", "1")
        }
        if (numFmt != null) { xf.setAttribute("numFmtId", numFmtId(numFmt).toString()); xf.setAttribute("applyNumberFormat", "1") }
        if (align != null) {
            val a = xf.kid("alignment") ?: newEl("alignment").also { OPkg.insertOrdered(xf, it, xfOrder) }
            align(a)
            if (a.attributes.length == 0) xf.removeChild(a)
            xf.setAttribute("applyAlignment", "1")
        }
        val idx = findOrAdd("cellXfs", "xf", xf)
        cache["$s|$key"] = idx
        return idx
    }

    // ---- Building blocks for [derive] ----

    fun flag(local: String, on: Boolean): (Element) -> Unit = { f -> if (on) OPkg.setChild(f, local, fontOrder, pfx = pfx) else OPkg.removeChild(f, local) }
    fun size(pt: Float): (Element) -> Unit = { f -> OPkg.setChild(f, "sz", fontOrder, listOf("val" to OfficeNum.fmt(pt)), pfx) }
    fun fontName(n: String): (Element) -> Unit = { f -> OPkg.setChild(f, "name", fontOrder, listOf("val" to n), pfx); OPkg.removeChild(f, "scheme") }
    fun fontColor(c: Int?): (Element) -> Unit = { f ->
        if (c == null) OPkg.removeChild(f, "color") else OPkg.setChild(f, "color", fontOrder, listOf("rgb" to "FF" + hex(c)), pfx)
    }
    fun fillColor(c: Int?): (Element) -> Unit = { f ->
        if (c == null) f.appendChild(newEl("patternFill", "patternType" to "none"))
        else {
            val pf = newEl("patternFill", "patternType" to "solid")
            pf.appendChild(newEl("fgColor", "rgb" to "FF" + hex(c)))
            pf.appendChild(newEl("bgColor", "indexed" to "64"))
            f.appendChild(pf)
        }
    }

    /** Sets the given sides (left, right, top, bottom) to a thin line, or clears them. */
    fun sides(names: Collection<String>, on: Boolean): (Element) -> Unit = { b ->
        for (n in names) {
            val alt = when (n) { "left" -> "start"; "right" -> "end"; else -> n }
            b.kids(alt).forEach { b.removeChild(it) }
            val e = b.kid(n) ?: newEl(n).also { OPkg.insertOrdered(b, it, borderOrder) }
            while (e.firstChild != null) e.removeChild(e.firstChild)
            if (on) { e.setAttribute("style", "thin"); e.appendChild(newEl("color", "indexed" to "64")) } else e.removeAttribute("style")
        }
    }

    fun alignAttr(name: String, value: String?): (Element) -> Unit = { a -> if (value == null) a.removeAttribute(name) else a.setAttribute(name, value) }

    private fun hex(c: Int) = String.format("%06X", c and 0xFFFFFF)

    /** Writes the styles into the package and makes the workbook read them again. */
    fun commit() {
        OPkg.putDom(pkg, part, doc)
        book.reloadStyles()
    }
}

object OfficeNum {
    fun fmt(v: Float): String = if (v % 1f == 0f) v.toInt().toString() else v.toString()
}

/** Undo for spreadsheets: copies of the cells a change can touch (or of whole sheets). */
class XSheetSnap(
    val sheet: XSheet,
    val area: XRange?,
    val cells: Map<Long, XCell>,
    val merges: List<XRange>,
    val rowAttrs: Map<Int, List<Pair<String, String>>>?,
    val colDefs: List<XColDef>?,
    val rowH: Map<Int, Float>?,
    val colW: Map<Int, Float>?,
    val flags: BooleanArray,
    val shifts: List<XShiftOp>,
    val maxRow: Int,
    val maxCol: Int,
)

class XSnap(val parts: List<XSheetSnap>, val selR: Int, val selC: Int, val selR2: Int, val selC2: Int, val sheetIdx: Int) {
    val size: Long get() = parts.sumOf { it.cells.size.toLong() * 120 + 512 }
}

fun XSheet.snapshot(area: XRange?): XSheetSnap {
    val copies = HashMap<Long, XCell>()
    if (area == null) for ((k, c) in cells) copies[k] = c.copy()
    else if (area.rows.toLong() * area.cols > cells.size) {
        for ((k, c) in cells) if (area.contains(XSheet.row(k), XSheet.col(k))) copies[k] = c.copy()
    } else for (r in area.r1..area.r2) for (c in area.c1..area.c2) get(r, c)?.let { copies[XSheet.key(r, c)] = it.copy() }
    val full = area == null
    return XSheetSnap(
        this, area, copies, ArrayList(merges),
        if (full) HashMap(rowAttrs) else null, if (full) ArrayList(colDefs) else null,
        if (full) HashMap(rowH) else null, if (full) HashMap(colW) else null,
        booleanArrayOf(rewrite, mergesChanged, colsChanged, touched), ArrayList(shifts), maxRow, maxCol,
    )
}

fun XSheetSnap.restore() {
    val sh = sheet
    if (area == null) {
        sh.cells.clear()
        sh.cells.putAll(cells)
        sh.rowAttrs.clear(); rowAttrs?.let { sh.rowAttrs.putAll(it) }
        sh.colDefs.clear(); colDefs?.let { sh.colDefs.addAll(it) }
        sh.rowH.clear(); rowH?.let { sh.rowH.putAll(it) }
        sh.colW.clear(); colW?.let { sh.colW.putAll(it) }
        sh.maxRow = maxRow; sh.maxCol = maxCol
    } else {
        val drop = ArrayList<Long>()
        if (area.rows.toLong() * area.cols > sh.cells.size) {
            for (k in sh.cells.keys) if (area.contains(XSheet.row(k), XSheet.col(k))) drop.add(k)
        } else for (r in area.r1..area.r2) for (c in area.c1..area.c2) XSheet.key(r, c).let { if (sh.cells.containsKey(it)) drop.add(it) }
        drop.forEach { sh.cells.remove(it) }
        for ((k, c) in cells) sh.put(XSheet.row(k), XSheet.col(k), c)
    }
    sh.merges.clear(); sh.merges.addAll(merges)
    sh.rewrite = flags[0]; sh.mergesChanged = flags[1]; sh.colsChanged = flags[2]
    sh.touched = true
    sh.shifts.clear(); sh.shifts.addAll(shifts)
}

// ---------- Editing operations ----------

/** Cells of [r] that exist or matter; whole rows/columns are cut down to the used area. */
fun XSheet.usedPart(r: XRange): XRange =
    if (r.rows.toLong() * r.cols <= 250_000) r
    else XRange(r.r1, r.c1, minOf(r.r2, maxOf(maxRow, r.r1)), minOf(r.c2, maxOf(maxCol, r.c1)))

/** Gives every cell of [r] a new style computed from its old one. */
fun XBook.restyle(sh: XSheet, r: XRange, newStyle: (row: Int, col: Int, s: Int) -> Int) {
    val a = sh.usedPart(r)
    for (row in a.r1..a.r2) for (col in a.c1..a.c2) {
        var cell = sh.get(row, col)
        val old = cell?.s ?: 0
        val ns = newStyle(row, col, old)
        if (ns == old) continue
        if (cell == null) { cell = XCell(XVal.Empty, null, 0); sh.put(row, col, cell) }
        cell.s = ns
        cell.dirty = true
    }
    sh.touched = true
}

/** Empties the cells of [r], keeping their formatting. */
fun XBook.clearRange(sh: XSheet, r: XRange) {
    val a = sh.usedPart(r)
    for ((k, cell) in sh.cells) {
        if (!a.contains(XSheet.row(k), XSheet.col(k))) continue
        if (cell.f == null && cell.v == XVal.Empty) continue
        ungroupCell(sh, cell)
        cell.f = null; cell.v = XVal.Empty; cell.arrayRef = null; cell.fixed = false; cell.dirty = true
    }
    sh.touched = true
    recalc()
}

/** Takes [cell] (and the rest of its shared-formula group) out of the group. */
fun XBook.ungroupCell(sh: XSheet, cell: XCell) {
    val si = cell.sharedSi ?: return
    for (o in sh.cells.values) if (o.sharedSi == si) { o.sharedSi = null; o.sharedRef = null; o.dirty = true }
    sh.touched = true
}

/** Merge & Center, or unmerge when the selection touches merged cells. Returns a message when it can't. */
fun XBook.toggleMerge(sh: XSheet, r: XRange, styler: XStyler): String? {
    val hits = sh.merges.filter { it.intersects(r) }
    if (hits.isNotEmpty()) {
        sh.merges.removeAll(hits.toSet())
        sh.mergesChanged = true; sh.touched = true
        return null
    }
    if (r.single) return "Select two or more cells to merge."
    if (r.rows.toLong() * r.cols > 100_000) return "That area is too large to merge."
    for ((k, cell) in sh.cells) {
        val row = XSheet.row(k); val col = XSheet.col(k)
        if (r.contains(row, col) && cell.arrayRef != null) return "Cells with array formulas can't be merged."
    }
    // Only the top-left value is kept, as in Excel.
    for ((k, cell) in sh.cells) {
        val row = XSheet.row(k); val col = XSheet.col(k)
        if (!r.contains(row, col) || (row == r.r1 && col == r.c1)) continue
        if (cell.f != null || cell.v != XVal.Empty) { ungroupCell(sh, cell); cell.f = null; cell.v = XVal.Empty; cell.dirty = true }
    }
    sh.merges.add(r)
    sh.mergesChanged = true
    restyle(sh, XRange(r.r1, r.c1, r.r1, r.c1)) { _, _, s -> styler.derive(s, "hcenter", align = styler.alignAttr("horizontal", "center")) }
    styler.commit()
    recalc()
    return null
}

/** Inserts or deletes rows/columns, moving cells, merged areas, sizes and every formula reference. */
fun XBook.shift(sh: XSheet, op: XShiftOp) {
    for (c in sh.cells.values) if (c.sharedSi != null) { c.sharedSi = null; c.sharedRef = null }
    for (s2 in sheets) {
        val mine: (String?) -> Boolean =
            if (s2 === sh) { n -> n == null || n.equals(sh.name, true) } else { n -> n != null && n.equals(sh.name, true) }
        for (cell in s2.cells.values.toList()) {
            val f = cell.f ?: continue
            val nf = XShift.formula(f, mine, op)
            if (nf != f) {
                ungroupCell(s2, cell)
                cell.f = nf; cell.dirty = true; s2.touched = true
            }
        }
    }
    val old = HashMap(sh.cells)
    sh.cells.clear()
    sh.maxRow = -1; sh.maxCol = -1
    for ((k, cell) in old) {
        val r = XSheet.row(k); val c = XSheet.col(k)
        val nr = if (op.rows) XShift.coord(r, op.at, op.n, 0) else r
        val nc = if (!op.rows) XShift.coord(c, op.at, op.n, 0) else c
        if (nr == null || nc == null || nr > 1_048_575 || nc > 16383) continue
        cell.arrayRef = cell.arrayRef?.let { XShift.refList(it, listOf(op)) }
        cell.dirty = true
        sh.put(nr, nc, cell)
    }
    fun <V> moveMap(m: HashMap<Int, V>) {
        val o = HashMap(m); m.clear()
        for ((k, v) in o) XShift.coord(k, op.at, op.n, 0)?.let { m[it] = v }
    }
    if (op.rows) { moveMap(sh.rowAttrs); moveMap(sh.rowH) } else {
        moveMap(sh.colW)
        val defs = sh.colDefs.mapNotNull { d ->
            val a = XShift.coord(d.min - 1, op.at, op.n, 1); val b = XShift.coord(d.max - 1, op.at, op.n, 2)
            if (a == null || b == null || b < a) null else XColDef(a + 1, minOf(b + 1, 16384), d.attrs)
        }.filter { it.min <= 16384 }
        sh.colDefs.clear(); sh.colDefs.addAll(defs)
        sh.colsChanged = true
    }
    val ms = sh.merges.mapNotNull { XShift.range(it, op) }.filter { !it.single }
    sh.merges.clear(); sh.merges.addAll(ms)
    sh.mergesChanged = true
    sh.rewrite = true
    sh.shifts.add(op)
    sh.touched = true
    forget()
    recalc()
}

/** The block of filled cells around (r, c), like Excel's current region. */
fun XSheet.currentRegion(r: Int, c: Int): XRange {
    var a = XRange(r, c, r, c)
    fun filled(row: Int, col: Int) = row >= 0 && col >= 0 && get(row, col)?.let { it.v != XVal.Empty || it.f != null } == true
    var grew = true
    var guard = 0
    while (grew && guard++ < 2000) {
        grew = false
        if (a.r1 > 0 && (a.c1 - 1..a.c2 + 1).any { filled(a.r1 - 1, it) }) { a = a.copy(r1 = a.r1 - 1); grew = true }
        if (a.r2 < maxRow && (a.c1 - 1..a.c2 + 1).any { filled(a.r2 + 1, it) }) { a = a.copy(r2 = a.r2 + 1); grew = true }
        if (a.c1 > 0 && (a.r1..a.r2).any { filled(it, a.c1 - 1) }) { a = a.copy(c1 = a.c1 - 1); grew = true }
        if (a.c2 < maxCol && (a.r1..a.r2).any { filled(it, a.c2 + 1) }) { a = a.copy(c2 = a.c2 + 1); grew = true }
    }
    return a
}

/** Sorts the rows of [range] by column [keyCol]. Returns a message when it can't. */
fun XBook.sortRange(sh: XSheet, range: XRange, keyCol: Int, asc: Boolean): String? {
    val r = if (range.single) sh.currentRegion(range.r1, range.c1) else sh.usedPart(range)
    if (r.rows < 2) return "There's nothing to sort here."
    if (r.rows > 200_000) return "That range is too large to sort here."
    if (sh.merges.any { it.intersects(r) }) return "Ranges with merged cells can't be sorted."
    val key = keyCol.coerceIn(r.c1, r.c2)
    val rows = (r.r1..r.r2).map { row -> row to (r.c1..r.c2).map { c -> sh.get(row, c) } }
    if (rows.any { (_, cs) -> cs.any { it?.arrayRef != null } }) return "Ranges with array formulas can't be sorted."
    for ((_, cs) in rows) for (cell in cs) cell?.let { ungroupCell(sh, it) }
    fun rank(v: XVal?) = when (v) { is XVal.Num -> 0; is XVal.Str -> 1; is XVal.Bool -> 2; is XVal.Err -> 3; else -> 4 }
    val cmp = Comparator<Pair<Int, List<XCell?>>> { a, b ->
        val va = a.second[key - r.c1]?.v; val vb = b.second[key - r.c1]?.v
        val ra = rank(va); val rb = rank(vb)
        if (ra == 4 || rb == 4) return@Comparator ra.compareTo(rb) // blanks always last
        val c = when {
            ra != rb -> ra.compareTo(rb)
            va is XVal.Num && vb is XVal.Num -> va.d.compareTo(vb.d)
            va is XVal.Str && vb is XVal.Str -> va.s.compareTo(vb.s, ignoreCase = true)
            va is XVal.Bool && vb is XVal.Bool -> va.b.compareTo(vb.b)
            else -> 0
        }
        if (asc) c else -c
    }
    val sorted = rows.sortedWith(cmp)
    sorted.forEachIndexed { i, (oldRow, cells) ->
        val newRow = r.r1 + i
        cells.forEachIndexed { j, cell ->
            val col = r.c1 + j
            if (cell == null) {
                if (sh.get(newRow, col) != null) sh.put(newRow, col, XCell(XVal.Empty, null, 0).also { it.dirty = true })
            } else {
                if (newRow != oldRow) cell.f = cell.f?.let { XFormula.shift(it, newRow - oldRow, 0) }
                cell.dirty = true
                sh.put(newRow, col, cell)
            }
        }
    }
    // Cells that only moved out of a spot (to a slot that had nothing) leave an empty placeholder so the old XML cell goes.
    sh.touched = true
    forget()
    recalc()
    return null
}

/** AutoSum: a SUM under the selected column(s), or for the numbers above / left of a single cell. Returns the cell. */
fun XBook.autoSum(sh: XSheet, r: XRange): Pair<Int, Int>? {
    fun num(row: Int, col: Int) = sh.get(row, col)?.let { it.v is XVal.Num } == true
    if (!r.single) {
        if (r.rows > 1) {
            val tr = r.r2 + 1
            for (c in r.c1..r.c2) setInput(sh, tr, c, "=SUM(${XRef.name(r.r1, c)}:${XRef.name(r.r2, c)})")
            return tr to r.c1
        }
        val tc = r.c2 + 1
        setInput(sh, r.r1, tc, "=SUM(${XRef.name(r.r1, r.c1)}:${XRef.name(r.r1, r.c2)})")
        return r.r1 to tc
    }
    val row = r.r1; val col = r.c1
    var top = row - 1
    while (top >= 0 && num(top, col)) top--
    if (top < row - 1) { setInput(sh, row, col, "=SUM(${XRef.name(top + 1, col)}:${XRef.name(row - 1, col)})"); return row to col }
    var left = col - 1
    while (left >= 0 && num(row, left)) left--
    if (left < col - 1) { setInput(sh, row, col, "=SUM(${XRef.name(row, left + 1)}:${XRef.name(row, col - 1)})"); return row to col }
    return null
}
