package com.files.shatheitguy.data

import org.xmlpull.v1.XmlPullParser
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.TreeMap

class XCell(var v: XVal, var f: String?, var s: Int) {
    var dirty = false
    /** Array formulas: the area the array covers (t="array" ref=""). */
    var arrayRef: String? = null
    /** Shared-formula group this cell belongs to (kept as a group unless its formula is typed over). */
    var sharedSi: String? = null
    /** Set on the first cell of a shared-formula group: the area the group covers. */
    var sharedRef: String? = null
    /** Array / data-table formulas: shown as saved, never recalculated here. */
    var fixed = false

    fun copy(): XCell = XCell(v, f, s).also {
        it.dirty = dirty; it.arrayRef = arrayRef; it.sharedSi = sharedSi; it.sharedRef = sharedRef; it.fixed = fixed
    }
}

/** One side of a cell border: line weight in pixels and colour. */
class XSide(val w: Float, val color: Int, val dashed: Boolean = false)

/** A rectangle of cells, zero-based and inclusive. */
data class XRange(val r1: Int, val c1: Int, val r2: Int, val c2: Int) {
    val rows get() = r2 - r1 + 1
    val cols get() = c2 - c1 + 1
    val single get() = r1 == r2 && c1 == c2
    fun contains(r: Int, c: Int) = r in r1..r2 && c in c1..c2
    fun intersects(o: XRange) = r1 <= o.r2 && o.r1 <= r2 && c1 <= o.c2 && o.c1 <= c2
    fun ref(): String = if (single) XRef.name(r1, c1) else XRef.name(r1, c1) + ":" + XRef.name(r2, c2)

    companion object {
        fun of(r1: Int, c1: Int, r2: Int, c2: Int) = XRange(minOf(r1, r2), minOf(c1, c2), maxOf(r1, r2), maxOf(c1, c2))
        fun parse(ref: String): XRange? {
            val parts = ref.trim().split(':')
            val a = XRef.parse(parts[0]) ?: return null
            val b = if (parts.size > 1) XRef.parse(parts[1]) ?: return null else a
            return of(a.first, a.second, b.first, b.second)
        }
    }
}

/** A raw <col> definition: 1-based min/max and its other attributes, kept as written. */
class XColDef(val min: Int, val max: Int, val attrs: List<Pair<String, String>>)

class XStyle(
    val numFmt: String = "General",
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val color: Int? = null,
    val fill: Int? = null,
    val hAlign: String? = null,
    val sizePt: Float = 11f,
    val wrap: Boolean = false,
    val vAlign: String? = null,
    val font: String? = null,
    /** Left, top, right, bottom. */
    val border: Array<XSide?>? = null,
)

class XSheet(val name: String, val part: String, val hidden: Boolean) {
    val cells = HashMap<Long, XCell>()
    var maxRow = -1
    var maxCol = -1
    /** Column widths and row heights in Excel pixels (at 100%). */
    val colW = HashMap<Int, Float>()
    val rowH = HashMap<Int, Float>()
    var defColW = 64f
    var defRowH = 20f
    var touched = false
    var truncated = false
    /** Merged areas. */
    val merges = ArrayList<XRange>()
    /** Each row's own attributes (height, style…) other than r and spans. */
    val rowAttrs = HashMap<Int, List<Pair<String, String>>>()
    val colDefs = ArrayList<XColDef>()
    /** Rows or columns were inserted, deleted or sorted: the whole sheetData is written from memory. */
    var rewrite = false
    var mergesChanged = false
    var colsChanged = false
    /** Row/column inserts and deletes so far, applied to range attributes elsewhere in the sheet on save. */
    val shifts = ArrayList<XShiftOp>()

    fun mergeAt(r: Int, c: Int): XRange? = if (merges.isEmpty()) null else merges.firstOrNull { it.contains(r, c) }

    fun get(r: Int, c: Int): XCell? = cells[key(r, c)]

    fun put(r: Int, c: Int, cell: XCell) {
        cells[key(r, c)] = cell
        if (r > maxRow) maxRow = r
        if (c > maxCol) maxCol = c
    }

    companion object {
        fun key(r: Int, c: Int): Long = (r.toLong() shl 14) or c.toLong()
        fun row(k: Long): Int = (k shr 14).toInt()
        fun col(k: Long): Int = (k and 0x3FFF).toInt()
    }
}

class XBook(val pkg: Pkg, val part: String, val sheets: List<XSheet>, var styles: List<XStyle>, val date1904: Boolean) {
    var theme: Map<String, Int> = Ox.defaultTheme
    var stylesPart: String? = null

    /** Reads the cell styles again after they changed. */
    fun reloadStyles() {
        val sp = stylesPart ?: return
        runCatching { readStyles(pkg, sp, theme) }.getOrNull()?.let { styles = it }
    }

    private val parsed = HashMap<String, XFormula.Node?>()

    fun style(s: Int): XStyle = styles.getOrNull(s) ?: styles.firstOrNull() ?: XStyle()

    fun display(cell: XCell?): String {
        cell ?: return ""
        return XFormat.format(cell.v, style(cell.s).numFmt, date1904)
    }

    /** What the edit bar shows: the formula, or the value as typed. */
    fun input(cell: XCell?): String {
        cell ?: return ""
        if (cell.f != null) return "=" + cell.f
        return when (val v = cell.v) {
            is XVal.Num -> java.math.BigDecimal(v.d).round(java.math.MathContext(15)).stripTrailingZeros().toPlainString()
            is XVal.Str -> v.s
            is XVal.Bool -> if (v.b) "TRUE" else "FALSE"
            is XVal.Err -> v.e
            XVal.Empty -> ""
        }
    }

    private fun sheetByName(n: String?): XSheet? = sheets.firstOrNull { it.name.equals(n, ignoreCase = true) }

    private fun node(f: String): XFormula.Node? = parsed.getOrPut(f) { runCatching { XFormula.parse(f) }.getOrNull() }

    // ---- Recalculation ----

    private var memo = HashMap<XCell, XVal>()
    private val visiting = HashSet<XCell>()

    private fun value(sheet: XSheet, cell: XCell?): XVal {
        cell ?: return XVal.Empty
        val f = cell.f
        if (f == null || cell.fixed) return cell.v
        memo[cell]?.let { return it }
        if (!visiting.add(cell)) return cell.v
        val n = node(f)
        val r = if (n == null) cell.v else try { XFormula.eval(n, ctx(sheet)) } catch (_: Unsupported) { cell.v } catch (_: StackOverflowError) { cell.v }
        visiting.remove(cell)
        memo[cell] = r
        return r
    }

    private fun ctx(sheet: XSheet) = object : XFormula.Ctx {
        override fun cell(sheetName: String?, r: Int, c: Int): XVal {
            val sh = if (sheetName == null) sheet else sheetByName(sheetName) ?: return XVal.Err("#REF!")
            return value(sh, sh.get(r, c))
        }

        override fun range(sheetName: String?, r1: Int, c1: Int, r2: Int, c2: Int): List<XVal> {
            val sh = if (sheetName == null) sheet else sheetByName(sheetName) ?: return listOf(XVal.Err("#REF!"))
            val rr2 = minOf(r2, sh.maxRow); val cc2 = minOf(c2, sh.maxCol)
            if (rr2 < r1 || cc2 < c1) return emptyList()
            val area = (rr2 - r1 + 1).toLong() * (cc2 - c1 + 1)
            val out = ArrayList<XVal>()
            if (area > sh.cells.size) {
                for ((k, cell) in sh.cells) {
                    val r = XSheet.row(k); val c = XSheet.col(k)
                    if (r in r1..rr2 && c in c1..cc2) out.add(value(sh, cell))
                }
            } else {
                for (r in r1..rr2) for (c in c1..cc2) out.add(value(sh, sh.get(r, c)))
            }
            return out
        }
    }

    /** Recalculates every formula this calculator understands; changed results get saved too. */
    fun recalc() {
        memo = HashMap()
        visiting.clear()
        for (sh in sheets) for (cell in sh.cells.values) {
            if (cell.f == null || cell.fixed) continue
            val nv = value(sh, cell)
            if (nv != cell.v) { cell.v = nv; cell.dirty = true; sh.touched = true }
        }
        memo = HashMap()
    }

    /** Puts what was typed into a cell. Returns a message if it couldn't be used. */
    fun setInput(sh: XSheet, r: Int, c: Int, text0: String): String? {
        val text = text0.trimEnd('\n')
        var cell = sh.get(r, c)
        if (text.startsWith("=") && text.length > 1) {
            val f = XFormula.shift(text.substring(1).trim(), 0, 0)
            val ok = runCatching { XFormula.tokenize(f) }.isSuccess
            if (!ok) return "That formula isn't valid."
            if (cell == null) { cell = XCell(XVal.Empty, null, 0); sh.put(r, c, cell) }
            ungroup(sh, cell)
            cell.f = f
            cell.fixed = false
            cell.v = XVal.Empty
        } else {
            if (cell == null) {
                if (text.isEmpty()) return null
                cell = XCell(XVal.Empty, null, 0); sh.put(r, c, cell)
            }
            ungroup(sh, cell)
            cell.f = null
            cell.fixed = false
            cell.v = parseValue(text)
        }
        cell.dirty = true
        sh.touched = true
        recalc()
        return null
    }

    /** Typing over one cell of a shared formula: the rest of its group gets its own formulas. */
    private fun ungroup(sh: XSheet, cell: XCell) {
        val si = cell.sharedSi ?: return
        if (cell.sharedRef != null) {
            for (other in sh.cells.values) if (other.sharedSi == si) { other.sharedSi = null; other.sharedRef = null; other.dirty = true }
        }
        cell.sharedSi = null
        cell.sharedRef = null
    }

    private fun parseValue(t: String): XVal {
        if (t.isEmpty()) return XVal.Empty
        if (t.startsWith("'")) return XVal.Str(t.substring(1))
        val s = t.trim()
        if (s.equals("TRUE", true)) return XVal.Bool(true)
        if (s.equals("FALSE", true)) return XVal.Bool(false)
        val plain = if (Regex("^[-+]?\\d{1,3}(,\\d{3})+(\\.\\d+)?%?$").matches(s)) s.replace(",", "") else s
        if (plain.endsWith("%")) plain.dropLast(1).trim().toDoubleOrNull()?.let { return XVal.Num(it / 100) }
        if (Regex("^[-+]?(\\d+\\.?\\d*|\\.\\d+)([eE][-+]?\\d+)?$").matches(plain)) plain.toDoubleOrNull()?.let { return XVal.Num(it) }
        return XVal.Str(t)
    }

    // ---- Saving ----

    private fun numText(d: Double): String {
        if (d == Math.rint(d) && kotlin.math.abs(d) < 1e15) return d.toLong().toString()
        return d.toString()
    }

    private fun writeCell(w: Appendable, p: String, r: Int, c: Int, cell: XCell) {
        val f = cell.f
        if (f == null && cell.v == XVal.Empty && cell.s == 0) return
        w.append("<").append(p).append("c r=\"").append(XRef.name(r, c)).append('"')
        if (cell.s != 0) w.append(" s=\"").append(cell.s.toString()).append('"')
        val v = cell.v
        val t = when {
            f != null -> when (v) { is XVal.Str -> "str"; is XVal.Bool -> "b"; is XVal.Err -> "e"; else -> null }
            else -> when (v) { is XVal.Str -> "inlineStr"; is XVal.Bool -> "b"; is XVal.Err -> "e"; else -> null }
        }
        if (t != null) w.append(" t=\"").append(t).append('"')
        w.append(">")
        if (f != null) {
            val si = cell.sharedSi
            val ar = cell.arrayRef
            when {
                ar != null -> {
                    w.append("<").append(p).append("f t=\"array\" ref=\"").append(ar).append("\">")
                    Ox.escText(f, w); w.append("</").append(p).append("f>")
                }
                si != null && cell.sharedRef != null -> {
                    w.append("<").append(p).append("f t=\"shared\" ref=\"").append(cell.sharedRef!!).append("\" si=\"").append(si).append("\">")
                    Ox.escText(f, w); w.append("</").append(p).append("f>")
                }
                si != null -> w.append("<").append(p).append("f t=\"shared\" si=\"").append(si).append("\"/>")
                else -> { w.append("<").append(p).append("f>"); Ox.escText(f, w); w.append("</").append(p).append("f>") }
            }
        }
        when (v) {
            is XVal.Num -> { w.append("<").append(p).append("v>").append(numText(v.d)).append("</").append(p).append("v>") }
            is XVal.Bool -> { w.append("<").append(p).append("v>").append(if (v.b) "1" else "0").append("</").append(p).append("v>") }
            is XVal.Err -> { w.append("<").append(p).append("v>"); Ox.escText(v.e, w); w.append("</").append(p).append("v>") }
            is XVal.Str -> if (f != null) {
                w.append("<").append(p).append("v>"); Ox.escText(v.s, w); w.append("</").append(p).append("v>")
            } else {
                w.append("<").append(p).append("is><").append(p).append("t xml:space=\"preserve\">"); Ox.escText(v.s, w)
                w.append("</").append(p).append("t></").append(p).append("is>")
            }
            XVal.Empty -> {}
        }
        w.append("</").append(p).append("c>")
    }

    private val afterMerges = setOf(
        "phoneticPr", "conditionalFormatting", "dataValidations", "hyperlinks", "printOptions", "pageMargins", "pageSetup",
        "headerFooter", "rowBreaks", "colBreaks", "customProperties", "cellWatches", "ignoredErrors", "smartTags", "drawing",
        "legacyDrawing", "legacyDrawingHF", "drawingHF", "picture", "oleObjects", "controls", "webPublishItems", "tableParts", "extLst",
    )
    private val afterCols = setOf("sheetData")
    private val rangeAttrs = setOf("ref", "sqref", "activeCell", "topLeftCell")

    /** Streams the sheet's XML through, swapping in changed cells and adding new ones. */
    private fun writeSheet(sh: XSheet, out: OutputStream) {
        val pending = TreeMap<Int, TreeMap<Int, XCell>>()
        if (sh.rewrite) {
            for ((k, cell) in sh.cells) pending.getOrPut(XSheet.row(k)) { TreeMap() }[XSheet.col(k)] = cell
            for (r in sh.rowAttrs.keys) pending.getOrPut(r) { TreeMap() }
        } else {
            for ((k, cell) in sh.cells) if (cell.dirty) pending.getOrPut(XSheet.row(k)) { TreeMap() }[XSheet.col(k)] = cell
        }
        val w = BufferedWriter(OutputStreamWriter(out, Charsets.UTF_8))
        val src = pkg.stream(sh.part) ?: error("missing sheet")
        src.use { input ->
            val x = Ox.pull(input)
            var p = ""
            var inData = false
            var dataDone = false
            var rowCells: TreeMap<Int, XCell>? = null
            var curRow = -1
            var lastRow = -1
            var lastCol = -1
            var depth = 0
            var dataDepth = -1
            var mergesWritten = !sh.mergesChanged
            var colsWritten = !sh.colsChanged

            fun writeStart(empty: Boolean, skipAttr: String? = null, override: Pair<String, String>? = null) {
                w.write("<"); w.write(x.name)
                for (i in 0 until x.attributeCount) {
                    val n = x.getAttributeName(i)
                    if (n == skipAttr) continue
                    var v = if (override != null && n == override.first) override.second else x.getAttributeValue(i)
                    if (!inData && override == null && sh.shifts.isNotEmpty() && depth >= 1 && Ox.local(n) in rangeAttrs) v = XShift.refList(v, sh.shifts)
                    w.write(" "); w.write(n); w.write("=\"")
                    Ox.escAttr(v, w)
                    w.write("\"")
                }
                w.write(if (empty) "/>" else ">")
            }
            fun writeRow(r: Int, cells: Map<Int, XCell>) {
                val sb = StringBuilder()
                for ((c, cell) in cells) writeCell(sb, p, r, c, cell)
                val attrs = if (sh.rewrite) sh.rowAttrs[r] else null
                if (sb.isEmpty() && attrs == null) return
                w.write("<${p}row r=\"${r + 1}\"")
                attrs?.forEach { (k, v) -> w.write(" "); w.write(k); w.write("=\""); Ox.escAttr(v, w); w.write("\"") }
                if (sb.isEmpty()) { w.write("/>"); return }
                w.write(">"); w.write(sb.toString()); w.write("</${p}row>")
            }
            fun flushRowsBefore(r: Int) {
                while (pending.isNotEmpty() && pending.firstKey() < r) { val e = pending.pollFirstEntry()!!; writeRow(e.key, e.value) }
            }
            fun flushCellsBefore(c: Int) {
                val rc = rowCells ?: return
                while (rc.isNotEmpty() && rc.firstKey() < c) { val e = rc.pollFirstEntry()!!; writeCell(w, p, curRow, e.key, e.value) }
            }
            fun skipSubtree() {
                if (x.isEmptyElementTag) { x.next(); return }
                var d = 1
                while (d > 0) {
                    when (x.next()) {
                        XmlPullParser.START_TAG -> d++
                        XmlPullParser.END_TAG -> d--
                        XmlPullParser.END_DOCUMENT -> return
                    }
                }
            }
            fun writeMerges() {
                mergesWritten = true
                if (sh.merges.isEmpty()) return
                w.write("<${p}mergeCells count=\"${sh.merges.size}\">")
                for (m in sh.merges) w.write("<${p}mergeCell ref=\"${m.ref()}\"/>")
                w.write("</${p}mergeCells>")
            }
            fun writeCols() {
                colsWritten = true
                if (sh.colDefs.isEmpty()) return
                w.write("<${p}cols>")
                for (d in sh.colDefs.sortedBy { it.min }) {
                    w.write("<${p}col min=\"${d.min}\" max=\"${d.max}\"")
                    for ((k, v) in d.attrs) { w.write(" "); w.write(k); w.write("=\""); Ox.escAttr(v, w); w.write("\"") }
                    w.write("/>")
                }
                w.write("</${p}cols>")
            }

            w.write(Ox.Decl)
            var ev = x.next()
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val local = Ox.local(x.name)
                        val empty = x.isEmptyElementTag
                        if (depth == 0) p = Ox.prefix(x.name)
                        if (depth == 1 && !inData) {
                            if (!colsWritten && local in afterCols) writeCols()
                            if (!mergesWritten && dataDone && local in afterMerges) writeMerges()
                        }
                        when {
                            depth == 1 && local == "cols" && sh.colsChanged -> { writeCols(); skipSubtree() }
                            depth == 1 && local == "mergeCells" && sh.mergesChanged -> { writeMerges(); skipSubtree() }
                            local == "sheetData" && !inData && !dataDone -> {
                                if (empty) {
                                    w.write("<${x.name}>")
                                    flushRowsBefore(Int.MAX_VALUE)
                                    w.write("</${x.name}>")
                                    dataDone = true
                                    x.next()
                                } else {
                                    writeStart(false); inData = true; dataDepth = depth; depth++
                                }
                            }
                            inData && local == "row" && depth == dataDepth + 1 && sh.rewrite -> skipSubtree()
                            inData && local == "row" && depth == dataDepth + 1 -> {
                                val r = (x.getAttributeValue(null, "r")?.toIntOrNull()?.minus(1)) ?: (lastRow + 1)
                                lastRow = r; lastCol = -1; curRow = r
                                flushRowsBefore(r)
                                rowCells = pending.remove(r)
                                if (empty) {
                                    writeStart(false, skipAttr = if (rowCells != null) "spans" else null)
                                    flushCellsBefore(Int.MAX_VALUE)
                                    w.write("</${x.name}>")
                                    rowCells = null
                                    x.next()
                                } else {
                                    writeStart(false, skipAttr = if (rowCells != null) "spans" else null); depth++
                                }
                            }
                            inData && local == "c" && depth == dataDepth + 2 -> {
                                val ref = x.getAttributeValue(null, "r")
                                val c = ref?.let { XRef.parse(it)?.second } ?: (lastCol + 1)
                                lastCol = c
                                flushCellsBefore(c)
                                val mine = rowCells?.remove(c)
                                if (mine != null) {
                                    writeCell(w, p, curRow, c, mine)
                                    skipSubtree()
                                } else if (empty) { writeStart(true); x.next() } else { writeStart(false); depth++ }
                            }
                            local == "dimension" && !inData -> {
                                val dim = "A1:" + XRef.name(maxOf(sh.maxRow, 0), maxOf(sh.maxCol, 0))
                                writeStart(empty, override = "ref" to dim)
                                if (empty) x.next() else depth++
                            }
                            else -> { writeStart(empty); if (empty) x.next() else depth++ }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        depth--
                        val local = Ox.local(x.name)
                        if (inData && local == "row" && depth == dataDepth + 1) { flushCellsBefore(Int.MAX_VALUE); rowCells = null }
                        if (inData && local == "sheetData" && depth == dataDepth) { flushRowsBefore(Int.MAX_VALUE); inData = false; dataDone = true }
                        if (depth == 0) {
                            if (!colsWritten) colsWritten = true
                            if (!mergesWritten && dataDone) writeMerges()
                        }
                        w.write("</"); w.write(x.name); w.write(">")
                    }
                    XmlPullParser.TEXT -> Ox.escText(x.text ?: "", w)
                }
                ev = x.next()
            }
        }
        w.flush()
    }

    fun saveParts(): Map<String, ((OutputStream) -> Unit)?> {
        val out = HashMap<String, ((OutputStream) -> Unit)?>()
        out.putAll(pkg.edits())
        val rendered = HashMap<String, ByteArray>()
        for (sh in sheets) if (sh.touched) {
            val bos = java.io.ByteArrayOutputStream()
            writeSheet(sh, bos)
            val b = bos.toByteArray()
            rendered[sh.part] = b
            out[sh.part] = OfficeFiles.bytesWriter(b)
        }
        OPkg.verify(pkg, rendered)
        // Excel recalculates everything on open, and the old calculation order is dropped.
        val calc = pkg.bytes("[Content_Types].xml")?.toString(Charsets.UTF_8)
        if (calc != null) {
            val fixed = calc.replace(Regex("<Override[^>]*PartName=\"/xl/calcChain\\.xml\"[^>]*/>"), "")
            if (fixed != calc) out[pkg.realName("[Content_Types].xml")] = FilesBytes(fixed)
        }
        val relsName = Ox.relsPartOf(part)
        pkg.bytes(relsName)?.toString(Charsets.UTF_8)?.let { rels ->
            val fixed = rels.replace(Regex("<Relationship[^>]*Target=\"[^\"]*calcChain\\.xml\"[^>]*/>"), "")
            if (fixed != rels) out[pkg.realName(relsName)] = FilesBytes(fixed)
        }
        if (pkg.has("xl/calcChain.xml")) out[pkg.realName("xl/calcChain.xml")] = null
        pkg.bytes(part)?.toString(Charsets.UTF_8)?.let { wb ->
            val m = Regex("<((?:\\w+:)?)calcPr\\b([^>]*?)(/?)>").find(wb)
            val fixed = if (m != null) {
                if (m.groupValues[2].contains("fullCalcOnLoad")) wb
                else wb.replaceRange(m.range, "<${m.groupValues[1]}calcPr${m.groupValues[2]} fullCalcOnLoad=\"1\"${m.groupValues[3]}>")
            } else {
                val root = Regex("<((?:\\w+:)?)workbook\\b").find(wb)
                val pf = root?.groupValues?.get(1) ?: ""
                val after = listOf("oleSize", "customWorkbookViews", "pivotCaches", "smartTagPr", "smartTagTypes", "webPublishing",
                    "fileRecoveryPr", "webPublishObjects", "extLst")
                val idx = after.map { wb.indexOf("<$pf$it") }.filter { it >= 0 }.minOrNull() ?: wb.lastIndexOf("</${pf}workbook>")
                if (idx >= 0) wb.substring(0, idx) + "<${pf}calcPr fullCalcOnLoad=\"1\"/>" + wb.substring(idx) else wb
            }
            if (fixed != wb) out[pkg.realName(part)] = FilesBytes(fixed)
        }
        return out
    }

    @Suppress("FunctionName")
    private fun FilesBytes(s: String): (OutputStream) -> Unit = OfficeFiles.bytesWriter(s.toByteArray(Charsets.UTF_8))

    fun markSaved() {
        for (sh in sheets) { sh.touched = false; for (c in sh.cells.values) c.dirty = false }
    }

    /** Recalculation results go stale after cells move; the next [recalc] starts over. */
    internal fun forget() { parsed.clear() }

    companion object {
        /** Cells kept in memory across all sheets; past this, the rest is still kept on save but not shown. */
        const val MaxCells = 600_000

        private val indexed = intArrayOf(
            0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
            0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
            0x800000, 0x008000, 0x000080, 0x808000, 0x800080, 0x008080, 0xC0C0C0, 0x808080,
            0x9999FF, 0x993366, 0xFFFFCC, 0xCCFFFF, 0x660066, 0xFF8080, 0x0066CC, 0xCCCCFF,
            0x000080, 0xFF00FF, 0xFFFF00, 0x00FFFF, 0x800080, 0x800000, 0x008080, 0x0000FF,
            0x00CCFF, 0xCCFFFF, 0xCCFFCC, 0xFFFF99, 0x99CCFF, 0xFF99CC, 0xCC99FF, 0xFFCC99,
            0x3366FF, 0x33CCCC, 0x99CC00, 0xFFCC00, 0xFF9900, 0xFF6600, 0x666699, 0x969696,
            0x003366, 0x339966, 0x003300, 0x333300, 0x993300, 0x993366, 0x333399, 0x333333,
        )

        private val themeOrder = listOf("lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")

        fun load(pkg: Pkg): XBook {
            val part = Ox.mainPart(pkg, "xl/workbook.xml")
            val rels = Ox.rels(pkg, part)
            val sheetsInfo = ArrayList<Triple<String, String, Boolean>>()
            var date1904 = false
            pkg.stream(part)?.use { s ->
                val x = Ox.pull(s)
                while (x.next() != XmlPullParser.END_DOCUMENT) {
                    if (x.eventType != XmlPullParser.START_TAG) continue
                    when (Ox.local(x.name)) {
                        "workbookPr" -> date1904 = Ox.attr(x, "date1904").let { it == "1" || it == "true" }
                        "sheet" -> {
                            var rid: String? = null
                            for (i in 0 until x.attributeCount) if (x.getAttributeName(i).endsWith(":id")) rid = x.getAttributeValue(i)
                            val target = rels[rid]?.target ?: continue
                            if (!pkg.has(target)) continue
                            sheetsInfo.add(Triple(x.getAttributeValue(null, "name") ?: "Sheet", target, x.getAttributeValue(null, "state").let { it == "hidden" || it == "veryHidden" }))
                        }
                    }
                }
            } ?: error("No workbook")
            val theme = Ox.themeColors(pkg, rels.values.firstOrNull { it.type.endsWith("/theme") }?.target)
            val strings = rels.values.firstOrNull { it.type.endsWith("/sharedStrings") }?.target?.let { readStrings(pkg, it) } ?: emptyList()
            val stylesPart = rels.values.firstOrNull { it.type.endsWith("/styles") }?.target
            val styles = stylesPart?.let { runCatching { readStyles(pkg, it, theme) }.getOrNull() } ?: listOf(XStyle())
            var budget = MaxCells
            val sheets = sheetsInfo.map { (name, target, hidden) ->
                XSheet(name, target, hidden).also { sh -> budget -= readSheet(pkg, sh, strings, budget) }
            }
            if (sheets.isEmpty()) error("No sheets")
            return XBook(pkg, part, sheets, styles, date1904).also { it.theme = theme; it.stylesPart = stylesPart?.takeIf { p -> pkg.has(p) } }
        }

        private fun readStrings(pkg: Pkg, part: String): List<String> {
            val out = ArrayList<String>()
            pkg.stream(part)?.use { s ->
                val x = Ox.pull(s)
                val sb = StringBuilder()
                var inT = false
                var skip = 0
                while (x.next() != XmlPullParser.END_DOCUMENT) {
                    when (x.eventType) {
                        XmlPullParser.START_TAG -> when (Ox.local(x.name)) {
                            "si" -> sb.setLength(0)
                            "rPh", "phoneticPr" -> skip++
                            "t" -> inT = skip == 0
                        }
                        XmlPullParser.TEXT -> if (inT) sb.append(x.text)
                        XmlPullParser.END_TAG -> when (Ox.local(x.name)) {
                            "si" -> out.add(sb.toString())
                            "rPh", "phoneticPr" -> skip--
                            "t" -> inT = false
                        }
                    }
                }
            }
            return out
        }

        private fun colorOf(x: XmlPullParser, theme: Map<String, Int>): Int? {
            val tint = Ox.attr(x, "tint")?.toFloatOrNull() ?: 0f
            val base = Ox.attr(x, "rgb")?.let { Ox.parseColor(it) }
                ?: Ox.attr(x, "theme")?.toIntOrNull()?.let { themeOrder.getOrNull(it)?.let { n -> theme[n] } }
                ?: Ox.attr(x, "indexed")?.toIntOrNull()?.let { i -> indexed.getOrNull(i)?.let { (0xFF000000.toInt() or it) } }
                ?: return null
            return Ox.tint(base, tint)
        }

        private val sideNames = mapOf("left" to 0, "start" to 0, "top" to 1, "right" to 2, "end" to 2, "bottom" to 3)

        private fun sideWidth(style: String): Float = when (style) {
            "medium", "mediumDashed", "mediumDashDot", "mediumDashDotDot", "slantDashDot" -> 2f
            "thick", "double" -> 3f
            "hair" -> 0.6f
            else -> 1f
        }

        private fun readStyles(pkg: Pkg, part: String, theme: Map<String, Int>): List<XStyle> {
            val fmts = HashMap<Int, String>()
            class Font(var b: Boolean = false, var i: Boolean = false, var u: Boolean = false, var s: Boolean = false, var color: Int? = null, var sz: Float = 11f, var name: String? = null)
            val fonts = ArrayList<Font>()
            val fills = ArrayList<Int?>()
            val borders = ArrayList<Array<XSide?>?>()
            val out = ArrayList<XStyle>()
            pkg.stream(part)?.use { st ->
                val x = Ox.pull(st)
                var section = ""
                var font: Font? = null
                var fill: Int? = null
                var inFill = false
                var solid = false
                var xf: IntArray? = null
                var align: String? = null
                var valign: String? = null
                var wrap = false
                var border: Array<XSide?>? = null
                var side = -1
                var sideStyle: String? = null
                fun on() = Ox.attr(x, "val").let { it == null || (it != "0" && it != "false" && it != "none") }
                while (x.next() != XmlPullParser.END_DOCUMENT) {
                    when (x.eventType) {
                        XmlPullParser.START_TAG -> {
                            val n = Ox.local(x.name)
                            when {
                                n == "numFmt" -> {
                                    val id = Ox.attr(x, "numFmtId")?.toIntOrNull()
                                    if (id != null) fmts[id] = Ox.attr(x, "formatCode") ?: "General"
                                }
                                n == "fonts" || n == "fills" || n == "borders" || n == "cellXfs" || n == "cellStyleXfs" || n == "dxfs" -> section = n
                                section == "fonts" && n == "font" -> font = Font()
                                section == "fonts" && font != null -> when (n) {
                                    "b" -> font.b = on(); "i" -> font.i = on(); "u" -> font.u = on(); "strike" -> font.s = on()
                                    "sz" -> font.sz = Ox.attr(x, "val")?.toFloatOrNull() ?: 11f
                                    "color" -> font.color = colorOf(x, theme)
                                    "name" -> font.name = Ox.attr(x, "val")
                                }
                                section == "borders" && n == "border" -> border = null
                                section == "borders" && n in sideNames -> {
                                    side = sideNames.getValue(n)
                                    sideStyle = Ox.attr(x, "style")?.takeIf { it != "none" }
                                    if (sideStyle != null) {
                                        val arr = border ?: arrayOfNulls<XSide>(4).also { border = it }
                                        arr[side] = XSide(sideWidth(sideStyle!!), 0xFF000000.toInt(), sideStyle!!.contains("ash") || sideStyle!!.contains("ot"))
                                    }
                                }
                                section == "borders" && n == "color" && side >= 0 && sideStyle != null -> {
                                    val col = colorOf(x, theme)
                                    val old = border?.get(side)
                                    if (col != null && old != null) border!![side] = XSide(old.w, col, old.dashed)
                                }
                                section == "fills" && n == "fill" -> { inFill = true; fill = null; solid = false }
                                section == "fills" && n == "patternFill" -> solid = Ox.attr(x, "patternType").let { it != null && it != "none" }
                                section == "fills" && n == "fgColor" && solid -> fill = colorOf(x, theme)
                                section == "fills" && n == "stop" && fill == null -> {}
                                section == "fills" && n == "color" && inFill && fill == null -> fill = colorOf(x, theme)
                                section == "cellXfs" && n == "xf" -> {
                                    xf = intArrayOf(Ox.attr(x, "numFmtId")?.toIntOrNull() ?: 0, Ox.attr(x, "fontId")?.toIntOrNull() ?: 0, Ox.attr(x, "fillId")?.toIntOrNull() ?: 0, Ox.attr(x, "borderId")?.toIntOrNull() ?: 0)
                                    align = null; valign = null; wrap = false
                                }
                                section == "cellXfs" && n == "alignment" -> {
                                    align = Ox.attr(x, "horizontal"); valign = Ox.attr(x, "vertical")
                                    wrap = Ox.attr(x, "wrapText").let { it == "1" || it == "true" }
                                }
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            val n = Ox.local(x.name)
                            when {
                                n == section -> section = ""
                                section == "fonts" && n == "font" -> { font?.let { fonts.add(it) }; font = null }
                                section == "fills" && n == "fill" -> { fills.add(fill); inFill = false }
                                section == "borders" && n == "border" -> { borders.add(border); border = null }
                                section == "borders" && n in sideNames -> { side = -1; sideStyle = null }
                                section == "cellXfs" && n == "xf" -> {
                                    val a = xf!!
                                    val f = fonts.getOrNull(a[1]) ?: Font()
                                    out.add(XStyle(XFormat.code(a[0], fmts), f.b, f.i, f.u, f.s, f.color, fills.getOrNull(a[2]), align, f.sz, wrap, valign, f.name, borders.getOrNull(a[3])))
                                    xf = null
                                }
                            }
                        }
                    }
                }
            }
            return out.ifEmpty { listOf(XStyle()) }
        }

        private fun attrsOf(x: XmlPullParser, skip: Set<String>): List<Pair<String, String>> {
            val out = ArrayList<Pair<String, String>>()
            for (i in 0 until x.attributeCount) {
                val n = x.getAttributeName(i)
                if (n !in skip) out.add(n to x.getAttributeValue(i))
            }
            return out
        }

        /** Reads one sheet; returns how many cells it kept. */
        private fun readSheet(pkg: Pkg, sh: XSheet, strings: List<String>, budget: Int): Int {
            var count = 0
            val masters = HashMap<String, Triple<Int, Int, String>>()
            val orphans = ArrayList<Triple<XCell, Int, Int>>()
            pkg.stream(sh.part)?.use { s ->
                val x = Ox.pull(s)
                var row = -1
                var col = -1
                var cell: XCell? = null
                var cr = 0; var cc = 0
                var t: String? = null
                var text: StringBuilder? = null
                var target = ""
                var fT: String? = null; var fSi: String? = null; var fRef: String? = null
                var inIs = false
                var rph = 0
                var vText: String? = null
                var fText: String? = null
                var isText: StringBuilder? = null
                while (x.next() != XmlPullParser.END_DOCUMENT) {
                    when (x.eventType) {
                        XmlPullParser.START_TAG -> when (Ox.local(x.name)) {
                            "sheetFormatPr" -> {
                                Ox.attr(x, "defaultRowHeight")?.toFloatOrNull()?.let { sh.defRowH = it * 4f / 3f }
                                val dcw = Ox.attr(x, "defaultColWidth")?.toFloatOrNull()
                                val base = Ox.attr(x, "baseColWidth")?.toFloatOrNull()
                                sh.defColW = when { dcw != null -> dcw * 7f + 5f; base != null -> (base + 0.43f) * 7f + 5f; else -> 64f }
                            }
                            "col" -> {
                                val mn = Ox.attr(x, "min")?.toIntOrNull() ?: continue
                                val mx = minOf(Ox.attr(x, "max")?.toIntOrNull() ?: mn, 16384)
                                sh.colDefs.add(XColDef(mn, mx, attrsOf(x, setOf("min", "max"))))
                                val hid = Ox.attr(x, "hidden").let { it == "1" || it == "true" }
                                val w = Ox.attr(x, "width")?.toFloatOrNull()
                                if (hid || w != null) for (k in mn..mx) { if (k - 1 > 2000 && w == null) break; sh.colW[k - 1] = if (hid) 0f else w!! * 7f + 5f }
                            }
                            "row" -> {
                                row = Ox.attr(x, "r")?.toIntOrNull()?.minus(1) ?: (row + 1)
                                col = -1
                                val hid = Ox.attr(x, "hidden").let { it == "1" || it == "true" }
                                val ht = Ox.attr(x, "ht")?.toFloatOrNull()
                                if (hid) sh.rowH[row] = 0f else if (ht != null) sh.rowH[row] = ht * 4f / 3f
                                attrsOf(x, setOf("r", "spans")).takeIf { it.isNotEmpty() }?.let { sh.rowAttrs[row] = it }
                            }
                            "c" -> {
                                val ref = Ox.attr(x, "r")
                                val rc = ref?.let { XRef.parse(it) }
                                cr = rc?.first ?: row.coerceAtLeast(0); cc = rc?.second ?: (col + 1)
                                col = cc
                                t = Ox.attr(x, "t")
                                cell = XCell(XVal.Empty, null, Ox.attr(x, "s")?.toIntOrNull() ?: 0)
                                vText = null; fText = null; isText = null; fT = null; fSi = null; fRef = null
                            }
                            "mergeCell" -> Ox.attr(x, "ref")?.let { XRange.parse(it) }?.takeIf { !it.single }?.let { sh.merges.add(it) }
                            "v" -> { target = "v"; text = StringBuilder() }
                            "f" -> { target = "f"; text = StringBuilder(); fT = Ox.attr(x, "t"); fSi = Ox.attr(x, "si"); fRef = Ox.attr(x, "ref") }
                            "is" -> { inIs = true; isText = StringBuilder() }
                            "rPh" -> rph++
                            "t" -> if (inIs && rph == 0) { target = "t"; text = StringBuilder() }
                        }
                        XmlPullParser.TEXT -> if (text != null) text!!.append(x.text)
                        XmlPullParser.END_TAG -> when (Ox.local(x.name)) {
                            "v" -> { vText = text?.toString(); text = null }
                            "f" -> { fText = text?.toString(); text = null }
                            "t" -> if (target == "t") { isText?.append(text ?: ""); text = null; target = "" }
                            "rPh" -> rph--
                            "is" -> inIs = false
                            "c" -> {
                                val ce = cell ?: continue
                                val vt = vText
                                ce.v = when (t) {
                                    "s" -> vt?.trim()?.toIntOrNull()?.let { strings.getOrNull(it) }?.let { XVal.Str(it) } ?: XVal.Empty
                                    "str" -> XVal.Str(vt ?: "")
                                    "inlineStr" -> XVal.Str(isText?.toString() ?: vt ?: "")
                                    "b" -> if (vt == null) XVal.Empty else XVal.Bool(vt.trim() == "1" || vt.trim().equals("true", true))
                                    "e" -> XVal.Err(vt ?: "#N/A")
                                    "d" -> XVal.Str(vt ?: "")
                                    else -> vt?.trim()?.toDoubleOrNull()?.let { XVal.Num(it) } ?: XVal.Empty
                                }
                                val ft = fText
                                when (fT) {
                                    "shared" -> {
                                        ce.sharedSi = fSi
                                        if (!ft.isNullOrBlank()) {
                                            ce.f = ft; ce.sharedRef = fRef
                                            fSi?.let { masters[it] = Triple(cr, cc, ft) }
                                        } else {
                                            val m = fSi?.let { masters[it] }
                                            if (m != null) ce.f = XFormula.shift(m.third, cr - m.first, cc - m.second)
                                            else orphans.add(Triple(ce, cr, cc))
                                        }
                                    }
                                    "array", "dataTable" -> {
                                        ce.f = ft?.takeIf { it.isNotBlank() }; ce.fixed = true
                                        if (fT == "array") ce.arrayRef = fRef
                                    }
                                    else -> ce.f = ft?.takeIf { it.isNotBlank() }
                                }
                                if (count < budget) {
                                    if (ce.v != XVal.Empty || ce.f != null || ce.s != 0 || ce.sharedSi != null) { sh.put(cr, cc, ce); count++ }
                                } else sh.truncated = true
                                cell = null
                            }
                        }
                    }
                }
            }
            for ((ce, r, c) in orphans) {
                val m = ce.sharedSi?.let { masters[it] }
                if (m != null) ce.f = XFormula.shift(m.third, r - m.first, c - m.second) else ce.fixed = true
            }
            return count
        }
    }
}
