package com.files.shatheitguy.data

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sqrt

/** A cell's value. */
sealed class XVal {
    data class Num(val d: Double) : XVal()
    data class Str(val s: String) : XVal()
    data class Bool(val b: Boolean) : XVal()
    data class Err(val e: String) : XVal()
    data object Empty : XVal()
}

object XRef {
    fun colName(c: Int): String {
        var n = c + 1
        val sb = StringBuilder()
        while (n > 0) { val m = (n - 1) % 26; sb.append('A' + m); n = (n - 1) / 26 }
        return sb.reverse().toString()
    }

    fun colIndex(s: String): Int {
        var n = 0
        for (ch in s.uppercase()) { if (ch !in 'A'..'Z') return -1; n = n * 26 + (ch - 'A' + 1) }
        return n - 1
    }

    fun name(r: Int, c: Int) = colName(c) + (r + 1)

    /** "B12" → (11, 1). */
    fun parse(ref: String): Pair<Int, Int>? {
        val m = Regex("^\\$?([A-Za-z]{1,3})\\$?(\\d{1,7})$").find(ref.trim()) ?: return null
        val c = colIndex(m.groupValues[1]); val r = m.groupValues[2].toInt() - 1
        if (c < 0 || r < 0) return null
        return r to c
    }
}

/** Thrown for things the in-app calculator doesn't do; the cell then keeps its saved value. */
class Unsupported : Exception()

/**
 * A small spreadsheet formula engine: numbers, text, TRUE/FALSE, cell references and ranges
 * (also on other sheets), + - * / ^ & %, comparisons, and common functions.
 */
object XFormula {
    sealed class Tok(val start: Int, val end: Int) {
        class Num(val v: Double, s: Int, e: Int) : Tok(s, e)
        class Str(val v: String, s: Int, e: Int) : Tok(s, e)
        class Bool(val v: Boolean, s: Int, e: Int) : Tok(s, e)
        class Err(val v: String, s: Int, e: Int) : Tok(s, e)
        /** A cell (row/col ≥ 0), or a whole column (row = -1) or whole row (col = -1), for ranges. */
        class Ref(val sheet: String?, val row: Int, val col: Int, val absR: Boolean, val absC: Boolean, s: Int, e: Int) : Tok(s, e)
        class Func(val name: String, s: Int, e: Int) : Tok(s, e)
        class Name(val name: String, s: Int, e: Int) : Tok(s, e)
        class Op(val op: String, s: Int, e: Int) : Tok(s, e)
    }

    private val cellRe = Regex("^(\\$?)([A-Za-z]{1,3})(\\$?)(\\d{1,7})$")
    private val colRe = Regex("^(\\$?)([A-Za-z]{1,3})$")
    private val rowRe = Regex("^(\\$?)(\\d{1,7})$")

    fun tokenize(f: String): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        val n = f.length
        while (i < n) {
            val ch = f[i]
            when {
                ch.isWhitespace() -> i++
                ch == '"' -> {
                    val s = i; i++
                    val sb = StringBuilder()
                    while (i < n) {
                        if (f[i] == '"') { if (i + 1 < n && f[i + 1] == '"') { sb.append('"'); i += 2; continue } else { i++; break } }
                        sb.append(f[i]); i++
                    }
                    out.add(Tok.Str(sb.toString(), s, i))
                }
                ch == '#' -> {
                    val s = i; i++
                    while (i < n && (f[i].isLetterOrDigit() || f[i] == '/' )) i++
                    if (i < n && (f[i] == '!' || f[i] == '?')) i++
                    out.add(Tok.Err(f.substring(s, i).uppercase(), s, i))
                }
                ch.isDigit() || (ch == '.' && i + 1 < n && f[i + 1].isDigit()) -> {
                    val s = i
                    while (i < n && (f[i].isDigit() || f[i] == '.')) i++
                    // A row range like 1:3
                    if (i < n && f[i] == ':' && f.substring(s, i).all { it.isDigit() } && i + 1 < n && (f[i + 1].isDigit() || f[i + 1] == '$')) {
                        out.add(Tok.Ref(null, f.substring(s, i).toInt() - 1, -1, false, false, s, i)); continue
                    }
                    if (i < n && (f[i] == 'e' || f[i] == 'E') && i + 1 < n && (f[i + 1].isDigit() || f[i + 1] == '+' || f[i + 1] == '-')) {
                        i += 2; while (i < n && f[i].isDigit()) i++
                    }
                    out.add(Tok.Num(f.substring(s, i).toDoubleOrNull() ?: throw Unsupported(), s, i))
                }
                ch == '\'' || ch.isLetter() || ch == '$' || ch == '_' || ch == '\\' -> {
                    val s = i
                    var sheet: String? = null
                    if (ch == '\'') {
                        i++
                        val sb = StringBuilder()
                        while (i < n) {
                            if (f[i] == '\'') { if (i + 1 < n && f[i + 1] == '\'') { sb.append('\''); i += 2; continue } else { i++; break } }
                            sb.append(f[i]); i++
                        }
                        if (i < n && f[i] == '!') { i++; sheet = sb.toString() } else throw Unsupported()
                    }
                    var ws = i
                    while (i < n && (f[i].isLetterOrDigit() || f[i] == '$' || f[i] == '_' || f[i] == '.' || f[i] == '\\')) i++
                    var word = f.substring(ws, i)
                    if (sheet == null && i < n && f[i] == '!') {
                        sheet = word; i++; ws = i
                        while (i < n && (f[i].isLetterOrDigit() || f[i] == '$' || f[i] == '_')) i++
                        word = f.substring(ws, i)
                    }
                    val cm = cellRe.find(word)
                    val colM = colRe.find(word)
                    val rowM = rowRe.find(word)
                    when {
                        cm != null -> out.add(Tok.Ref(sheet, cm.groupValues[4].toInt() - 1, XRef.colIndex(cm.groupValues[2]), cm.groupValues[3] == "$", cm.groupValues[1] == "$", s, i))
                        sheet == null && i < n && f[i] == '(' -> { out.add(Tok.Func(word.uppercase(), s, i)) }
                        sheet == null && word.equals("TRUE", true) -> out.add(Tok.Bool(true, s, i))
                        sheet == null && word.equals("FALSE", true) -> out.add(Tok.Bool(false, s, i))
                        colM != null && ((i < n && f[i] == ':') || (out.lastOrNull() as? Tok.Op)?.op == ":") ->
                            out.add(Tok.Ref(sheet, -1, XRef.colIndex(colM.groupValues[2]), false, colM.groupValues[1] == "$", s, i))
                        rowM != null && (out.lastOrNull() as? Tok.Op)?.op == ":" ->
                            out.add(Tok.Ref(sheet, rowM.groupValues[2].toInt() - 1, -1, rowM.groupValues[1] == "$", false, s, i))
                        else -> out.add(Tok.Name(word, s, i))
                    }
                }
                else -> {
                    val two = if (i + 1 < n) f.substring(i, i + 2) else ""
                    if (two == "<>" || two == "<=" || two == ">=") { out.add(Tok.Op(two, i, i + 2)); i += 2 }
                    else if (ch in "+-*/^&=<>%(),:;{}") { out.add(Tok.Op(if (ch == ';') "," else ch.toString(), i, i + 1)); i++ }
                    else throw Unsupported()
                }
            }
        }
        return out
    }

    /**
     * The same formula moved by [dr] rows and [dc] columns (relative references shift, $ ones stay),
     * with function names and references upper-cased. Used for shared formulas and when saving.
     */
    fun shift(f: String, dr: Int, dc: Int): String {
        val toks = runCatching { tokenize(f) }.getOrNull() ?: return f
        val sb = StringBuilder()
        var last = 0
        for (t in toks) {
            sb.append(f, last, t.start)
            when (t) {
                is Tok.Ref -> {
                    val raw = f.substring(t.start, t.end)
                    val bang = raw.lastIndexOf('!')
                    if (bang >= 0) sb.append(raw, 0, bang + 1)
                    val c = if (t.col >= 0) { if (t.absC) t.col else t.col + dc } else -1
                    val r = if (t.row >= 0) { if (t.absR) t.row else t.row + dr } else -1
                    if ((t.col >= 0 && c < 0) || (t.row >= 0 && r < 0)) sb.append("#REF!")
                    else {
                        if (c >= 0) { if (t.absC) sb.append('$'); sb.append(XRef.colName(c)) }
                        if (r >= 0) { if (t.absR) sb.append('$'); sb.append(r + 1) }
                    }
                }
                is Tok.Func -> sb.append(t.name)
                is Tok.Bool -> sb.append(if (t.v) "TRUE" else "FALSE")
                else -> sb.append(f, t.start, t.end)
            }
            last = t.end
        }
        sb.append(f, last, f.length)
        return sb.toString()
    }

    // ---- Parsing to a tree ----

    sealed class Node {
        class Lit(val v: XVal) : Node()
        class Cell(val sheet: String?, val r: Int, val c: Int) : Node()
        class Range(val sheet: String?, val r1: Int, val c1: Int, val r2: Int, val c2: Int) : Node()
        class Bin(val op: String, val a: Node, val b: Node) : Node()
        class Neg(val a: Node) : Node()
        class Pct(val a: Node) : Node()
        class Call(val name: String, val args: List<Node>) : Node()
    }

    fun parse(f: String): Node {
        val t = tokenize(f)
        var i = 0
        fun peekOp(): String? = (t.getOrNull(i) as? Tok.Op)?.op
        fun expect(op: String) { if (peekOp() != op) throw Unsupported(); i++ }

        lateinit var expr: () -> Node
        fun primary(): Node {
            val tk = t.getOrNull(i) ?: throw Unsupported()
            i++
            return when (tk) {
                is Tok.Num -> Node.Lit(XVal.Num(tk.v))
                is Tok.Str -> Node.Lit(XVal.Str(tk.v))
                is Tok.Bool -> Node.Lit(XVal.Bool(tk.v))
                is Tok.Err -> Node.Lit(XVal.Err(tk.v))
                is Tok.Ref -> {
                    if (peekOp() == ":") {
                        i++
                        val b = t.getOrNull(i) as? Tok.Ref ?: throw Unsupported()
                        i++
                        val r1 = if (tk.row < 0) 0 else tk.row
                        val r2 = if (b.row < 0) Int.MAX_VALUE else b.row
                        val c1 = if (tk.col < 0) 0 else tk.col
                        val c2 = if (b.col < 0) Int.MAX_VALUE else b.col
                        Node.Range(tk.sheet, minOf(r1, r2), minOf(c1, c2), maxOf(r1, r2), maxOf(c1, c2))
                    } else {
                        if (tk.row < 0 || tk.col < 0) throw Unsupported()
                        Node.Cell(tk.sheet, tk.row, tk.col)
                    }
                }
                is Tok.Func -> {
                    expect("(")
                    val args = ArrayList<Node>()
                    if (peekOp() != ")") {
                        while (true) {
                            if (peekOp() == "," ) { args.add(Node.Lit(XVal.Empty)); i++; continue }
                            args.add(expr())
                            if (peekOp() == ",") { i++; continue }
                            break
                        }
                    }
                    expect(")")
                    Node.Call(tk.name, args)
                }
                is Tok.Op -> if (tk.op == "(") { val e = expr(); expect(")"); e } else throw Unsupported()
                is Tok.Name -> throw Unsupported()
            }
        }
        fun postfix(): Node { var n = primary(); while (peekOp() == "%") { i++; n = Node.Pct(n) }; return n }
        // Excel: negation binds tighter than ^ (so -2^2 = 4).
        fun unary(): Node = when (peekOp()) {
            "-" -> { i++; Node.Neg(unary()) }
            "+" -> { i++; unary() }
            else -> postfix()
        }
        fun power(): Node { var n = unary(); while (peekOp() == "^") { i++; n = Node.Bin("^", n, unary()) }; return n }
        fun mul(): Node { var n = power(); while (peekOp() == "*" || peekOp() == "/") { val o = peekOp()!!; i++; n = Node.Bin(o, n, power()) }; return n }
        fun add(): Node { var n = mul(); while (peekOp() == "+" || peekOp() == "-") { val o = peekOp()!!; i++; n = Node.Bin(o, n, mul()) }; return n }
        fun cat(): Node { var n = add(); while (peekOp() == "&") { i++; n = Node.Bin("&", n, add()) }; return n }
        fun cmp(): Node {
            var n = cat()
            while (peekOp() in setOf("=", "<>", "<", ">", "<=", ">=")) { val o = peekOp()!!; i++; n = Node.Bin(o, n, cat()) }
            return n
        }
        expr = ::cmp
        val r = expr()
        if (i != t.size) throw Unsupported()
        return r
    }

    // ---- Evaluating ----

    interface Ctx {
        fun cell(sheet: String?, r: Int, c: Int): XVal
        fun range(sheet: String?, r1: Int, c1: Int, r2: Int, c2: Int): List<XVal>
    }

    private fun num(v: XVal): Double = when (v) {
        is XVal.Num -> v.d
        is XVal.Bool -> if (v.b) 1.0 else 0.0
        is XVal.Empty -> 0.0
        is XVal.Str -> v.s.trim().toDoubleOrNull() ?: throw ErrV("#VALUE!")
        is XVal.Err -> throw ErrV(v.e)
    }

    private fun str(v: XVal): String = when (v) {
        is XVal.Num -> XFormat.general(v.d)
        is XVal.Str -> v.s
        is XVal.Bool -> if (v.b) "TRUE" else "FALSE"
        is XVal.Empty -> ""
        is XVal.Err -> throw ErrV(v.e)
    }

    private fun bool(v: XVal): Boolean = when (v) {
        is XVal.Bool -> v.b
        is XVal.Num -> v.d != 0.0
        is XVal.Empty -> false
        is XVal.Str -> when (v.s.uppercase()) { "TRUE" -> true; "FALSE" -> false; else -> throw ErrV("#VALUE!") }
        is XVal.Err -> throw ErrV(v.e)
    }

    private class ErrV(val e: String) : Exception()

    fun eval(n: Node, ctx: Ctx): XVal = try { ev(n, ctx) } catch (e: ErrV) { XVal.Err(e.e) }

    private fun ev(n: Node, ctx: Ctx): XVal = when (n) {
        is Node.Lit -> n.v
        is Node.Cell -> ctx.cell(n.sheet, n.r, n.c)
        is Node.Range -> if (n.r1 == n.r2 && n.c1 == n.c2) ctx.cell(n.sheet, n.r1, n.c1) else throw ErrV("#VALUE!")
        is Node.Neg -> XVal.Num(-num(ev(n.a, ctx)))
        is Node.Pct -> XVal.Num(num(ev(n.a, ctx)) / 100)
        is Node.Bin -> bin(n, ctx)
        is Node.Call -> call(n, ctx)
    }

    private fun cmpVals(a: XVal, b: XVal): Int {
        fun rank(v: XVal) = when (v) { is XVal.Num, XVal.Empty -> 0; is XVal.Str -> 1; is XVal.Bool -> 2; is XVal.Err -> 3 }
        if (a is XVal.Err) throw ErrV(a.e)
        if (b is XVal.Err) throw ErrV(b.e)
        val a2 = if (a is XVal.Empty) (if (b is XVal.Str) XVal.Str("") else if (b is XVal.Bool) XVal.Bool(false) else XVal.Num(0.0)) else a
        val b2 = if (b is XVal.Empty) (if (a2 is XVal.Str) XVal.Str("") else if (a2 is XVal.Bool) XVal.Bool(false) else XVal.Num(0.0)) else b
        val ra = rank(a2); val rb = rank(b2)
        if (ra != rb) return ra.compareTo(rb)
        return when (a2) {
            is XVal.Num -> a2.d.compareTo((b2 as XVal.Num).d)
            is XVal.Str -> a2.s.compareTo((b2 as XVal.Str).s, ignoreCase = true)
            is XVal.Bool -> a2.b.compareTo((b2 as XVal.Bool).b)
            else -> 0
        }
    }

    private fun bin(n: Node.Bin, ctx: Ctx): XVal {
        val a = ev(n.a, ctx); val b = ev(n.b, ctx)
        return when (n.op) {
            "+" -> XVal.Num(num(a) + num(b))
            "-" -> XVal.Num(num(a) - num(b))
            "*" -> XVal.Num(num(a) * num(b))
            "/" -> { val d = num(b); if (d == 0.0) { num(a); throw ErrV("#DIV/0!") }; XVal.Num(num(a) / d) }
            "^" -> XVal.Num(num(a).pow(num(b)))
            "&" -> XVal.Str(str(a) + str(b))
            "=" -> XVal.Bool(cmpVals(a, b) == 0)
            "<>" -> XVal.Bool(cmpVals(a, b) != 0)
            "<" -> XVal.Bool(cmpVals(a, b) < 0)
            ">" -> XVal.Bool(cmpVals(a, b) > 0)
            "<=" -> XVal.Bool(cmpVals(a, b) <= 0)
            ">=" -> XVal.Bool(cmpVals(a, b) >= 0)
            else -> throw Unsupported()
        }
    }

    /** All values an argument stands for: a range gives its cells, anything else itself. */
    private fun flat(a: Node, ctx: Ctx): Pair<List<XVal>, Boolean> =
        if (a is Node.Range) ctx.range(a.sheet, a.r1, a.c1, a.r2, a.c2) to true else listOf(ev(a, ctx)) to false

    /** Numbers for SUM-like functions: from ranges only real numbers count; typed-in values are converted. */
    private fun nums(args: List<Node>, ctx: Ctx): List<Double> {
        val out = ArrayList<Double>()
        for (a in args) {
            val (vs, ref) = flat(a, ctx)
            for (v in vs) {
                if (v is XVal.Err) throw ErrV(v.e)
                if (ref || a is Node.Cell) { if (v is XVal.Num) out.add(v.d) }
                else out.add(num(v))
            }
        }
        return out
    }

    private fun round(x: Double, digits: Int, mode: Int): Double {
        val f = 10.0.pow(digits)
        val v = x * f
        val r = when (mode) {
            0 -> Math.round(abs(v) + 1e-9 * abs(v)).toDouble() * kotlin.math.sign(v)
            1 -> kotlin.math.ceil(abs(v) - 1e-9).times(kotlin.math.sign(v))
            else -> floor(abs(v) + 1e-9).times(kotlin.math.sign(v))
        }
        return r / f
    }

    private fun call(n: Node.Call, ctx: Ctx): XVal {
        val a = n.args
        fun arg(k: Int) = ev(a.getOrElse(k) { throw ErrV("#N/A") }, ctx)
        return when (n.name) {
            "SUM" -> XVal.Num(nums(a, ctx).sum())
            "AVERAGE" -> nums(a, ctx).let { if (it.isEmpty()) throw ErrV("#DIV/0!") else XVal.Num(it.average()) }
            "MIN" -> XVal.Num(nums(a, ctx).minOrNull() ?: 0.0)
            "MAX" -> XVal.Num(nums(a, ctx).maxOrNull() ?: 0.0)
            "PRODUCT" -> XVal.Num(nums(a, ctx).fold(1.0) { x, y -> x * y })
            "COUNT" -> XVal.Num(a.sumOf { x -> flat(x, ctx).first.count { it is XVal.Num } }.toDouble())
            "COUNTA" -> XVal.Num(a.sumOf { x -> flat(x, ctx).first.count { it !is XVal.Empty } }.toDouble())
            "COUNTBLANK" -> XVal.Num(a.sumOf { x -> flat(x, ctx).first.count { it is XVal.Empty || (it is XVal.Str && it.s.isEmpty()) } }.toDouble())
            "ABS" -> XVal.Num(abs(num(arg(0))))
            "SQRT" -> num(arg(0)).let { if (it < 0) throw ErrV("#NUM!") else XVal.Num(sqrt(it)) }
            "INT" -> XVal.Num(floor(num(arg(0))))
            "MOD" -> { val d = num(arg(1)); if (d == 0.0) throw ErrV("#DIV/0!"); val x = num(arg(0)); XVal.Num(x - d * floor(x / d)) }
            "POWER" -> XVal.Num(num(arg(0)).pow(num(arg(1))))
            "ROUND" -> XVal.Num(round(num(arg(0)), if (a.size > 1) num(arg(1)).toInt() else 0, 0))
            "ROUNDUP" -> XVal.Num(round(num(arg(0)), if (a.size > 1) num(arg(1)).toInt() else 0, 1))
            "ROUNDDOWN" -> XVal.Num(round(num(arg(0)), if (a.size > 1) num(arg(1)).toInt() else 0, 2))
            "IF" -> if (bool(arg(0))) (if (a.size > 1) arg(1) else XVal.Bool(true)) else (if (a.size > 2) arg(2) else XVal.Bool(false))
            "AND" -> XVal.Bool(a.all { x -> flat(x, ctx).first.filter { it !is XVal.Empty }.all { bool(it) } })
            "OR" -> XVal.Bool(a.any { x -> flat(x, ctx).first.filter { it !is XVal.Empty }.any { bool(it) } })
            "NOT" -> XVal.Bool(!bool(arg(0)))
            "CONCATENATE", "CONCAT" -> XVal.Str(a.joinToString("") { x -> flat(x, ctx).first.joinToString("") { str(it) } })
            "LEN" -> XVal.Num(str(arg(0)).length.toDouble())
            "UPPER" -> XVal.Str(str(arg(0)).uppercase())
            "LOWER" -> XVal.Str(str(arg(0)).lowercase())
            "TRIM" -> XVal.Str(str(arg(0)).trim().replace(Regex(" +"), " "))
            "IFERROR" -> { val v = eval(a.getOrElse(0) { throw ErrV("#N/A") }, ctx); if (v is XVal.Err) arg(1) else v }
            else -> throw Unsupported()
        }
    }
}

/** Number formats: General, fixed decimals, thousands, percent, scientific, currency text, dates and times. */
object XFormat {
    private val builtIn = mapOf(
        1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00", 9 to "0%", 10 to "0.00%", 11 to "0.00E+00",
        12 to "# ?/?", 13 to "# ??/??", 14 to "m/d/yyyy", 15 to "d-mmm-yy", 16 to "d-mmm", 17 to "mmm-yy",
        18 to "h:mm AM/PM", 19 to "h:mm:ss AM/PM", 20 to "h:mm", 21 to "h:mm:ss", 22 to "m/d/yyyy h:mm",
        37 to "#,##0 ;(#,##0)", 38 to "#,##0 ;[Red](#,##0)", 39 to "#,##0.00;(#,##0.00)", 40 to "#,##0.00;[Red](#,##0.00)",
        45 to "mm:ss", 46 to "[h]:mm:ss", 47 to "mmss.0", 48 to "##0.0E+0", 49 to "@",
    )

    fun code(id: Int, custom: Map<Int, String>): String = custom[id] ?: builtIn[id] ?: "General"

    fun general(d: Double): String {
        if (d.isNaN()) return "#NUM!"
        if (d.isInfinite()) return "#DIV/0!"
        if (d == 0.0) return "0"
        val a = abs(d)
        if (a >= 1e11 || a < 1e-9) {
            return String.format(java.util.Locale.US, "%.5E", d).replace(Regex("\\.?0+E"), "E").replace("E+0", "E+").replace("E-0", "E-")
                .let { it.replace(Regex("E([+-])(\\d)$"), "E$10$2") }
        }
        val bd = java.math.BigDecimal(d).round(java.math.MathContext(10))
        val s = bd.stripTrailingZeros().toPlainString()
        return if (s == "-0") "0" else s
    }

    private fun section(code: String, v: Double): Pair<String, Boolean> {
        val parts = ArrayList<String>()
        var q = false; var br = false; val sb = StringBuilder()
        for (ch in code) {
            if (ch == '"') q = !q
            if (!q && ch == '[') br = true
            if (!q && ch == ']') br = false
            if (ch == ';' && !q && !br) { parts.add(sb.toString()); sb.setLength(0) } else sb.append(ch)
        }
        parts.add(sb.toString())
        return when {
            v < 0 && parts.size >= 2 -> parts[1] to true
            v == 0.0 && parts.size >= 3 -> parts[2] to false
            else -> parts[0] to false
        }
    }

    private fun isDate(code: String): Boolean {
        var q = false; var br = false
        for (ch in code) {
            if (ch == '"') q = !q
            else if (!q && ch == '[') br = true
            else if (!q && ch == ']') br = false
            else if (!q && !br && ch.lowercaseChar() in "ymdhs") return true
        }
        return false
    }

    fun format(v: XVal, code: String, date1904: Boolean): String = when (v) {
        is XVal.Num -> runCatching { number(v.d, code, date1904) }.getOrElse { general(v.d) }
        is XVal.Str -> v.s
        is XVal.Bool -> if (v.b) "TRUE" else "FALSE"
        is XVal.Err -> v.e
        XVal.Empty -> ""
    }

    private fun number(d: Double, code0: String, date1904: Boolean): String {
        if (code0.equals("General", true) || code0.isBlank() || code0 == "@") return general(d)
        val (sec, negSection) = section(code0, d)
        val code = sec.replace(Regex("\\[(Red|Black|Blue|Green|White|Yellow|Cyan|Magenta|Color\\s*\\d+)]", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\[\\$([^\\]-]*)(-[^\\]]*)?]"), "\"$1\"")
        if (code.equals("General", true)) return (if (negSection) general(abs(d)) else general(d))
        if (isDate(code)) return date(d, code, date1904)
        val v = if (negSection) abs(d) else d
        // Split literal text from the number pattern.
        val pre = StringBuilder(); val post = StringBuilder(); val pat = StringBuilder()
        var i = 0; var seenNum = false
        while (i < code.length) {
            val ch = code[i]
            when {
                ch == '"' -> { val e = code.indexOf('"', i + 1).let { if (it < 0) code.length else it }; (if (seenNum) post else pre).append(code, i + 1, e); i = e + 1; continue }
                ch == '\\' && i + 1 < code.length -> { (if (seenNum) post else pre).append(code[i + 1]); i += 2; continue }
                ch == '_' || ch == '*' -> { if (ch == '_' ) (if (seenNum) post else pre).append(' '); i += 2; continue }
                ch in "0#?.,E+-%" && !(ch in "+-" && !pat.endsWith("E")) && !(ch == ',' && !seenNum) -> { pat.append(ch); if (ch in "0#?") seenNum = true }
                ch in "0#?" -> { pat.append(ch); seenNum = true }
                else -> (if (seenNum) post else pre).append(ch)
            }
            i++
        }
        val p = pat.toString()
        if (!seenNum) return pre.toString() + post.toString()
        var x = v
        val pct = p.count { it == '%' } + post.count { it == '%' } + pre.count { it == '%' }
        repeat(pct) { x *= 100 }
        val body = p.replace("%", "")
        val out: String = if (body.contains('E')) {
            val mant = body.substringBefore('E')
            val dec = mant.substringAfter('.', "").count { it == '0' || it == '#' }
            String.format(java.util.Locale.US, "%.${dec}E", x).replace("E", "E").let { s ->
                val m = Regex("E([+-])(\\d+)").find(s)
                if (m != null) s.substring(0, m.range.first) + "E" + m.groupValues[1] + m.groupValues[2].trimStart('0').padStart(2, '0') else s
            }
        } else {
            val intPart = body.substringBefore('.')
            val fracPart = body.substringAfter('.', "")
            // Trailing commas scale by 1000.
            var scale = 0
            var ip = intPart
            while (ip.endsWith(",")) { scale++; ip = ip.dropLast(1) }
            repeat(scale) { x /= 1000 }
            val grouping = ip.contains(',')
            val minDec = fracPart.count { it == '0' }
            val maxDec = fracPart.count { it == '0' || it == '#' || it == '?' }
            val minInt = ip.count { it == '0' }
            val bd = java.math.BigDecimal(abs(x)).setScale(maxDec, java.math.RoundingMode.HALF_UP)
            var s = bd.toPlainString()
            var ints = s.substringBefore('.')
            var frac = s.substringAfter('.', "")
            while (frac.length > minDec && frac.endsWith("0")) frac = frac.dropLast(1)
            if (ints == "0" && minInt == 0) ints = ""
            ints = ints.padStart(minInt, '0')
            if (grouping) ints = ints.reversed().chunked(3).joinToString(",").reversed()
            s = if (frac.isNotEmpty()) "$ints.$frac" else ints
            if (s.isEmpty()) s = "0"
            val neg = x < 0 && bd.signum() != 0
            if (neg && !negSection) "-$s" else s
        }
        return pre.toString() + out + (if (pct > 0) "%" else "") + post.toString()
    }

    private fun date(d: Double, code: String, date1904: Boolean): String {
        var days = floor(d).toLong()
        var secs = Math.round((d - floor(d)) * 86400.0)
        if (secs >= 86400) { days++; secs -= 86400 }
        val epoch = if (date1904) java.time.LocalDate.of(1904, 1, 1) else java.time.LocalDate.of(1899, 12, 30)
        val date = if (!date1904 && days < 61) epoch.plusDays(days + 1) else epoch.plusDays(days)
        val hh = (secs / 3600).toInt(); val mi = ((secs % 3600) / 60).toInt(); val ss = (secs % 60).toInt()
        val ampm = code.contains("AM/PM", true) || code.contains("A/P", true)
        val sb = StringBuilder()
        var i = 0
        val lc = code
        var lastWasHour = false
        while (i < lc.length) {
            val ch = lc[i]
            val low = ch.lowercaseChar()
            var run = 1
            while (i + run < lc.length && lc[i + run].lowercaseChar() == low && low in "ymdhs") run++
            when {
                ch == '"' -> { val e = lc.indexOf('"', i + 1).let { if (it < 0) lc.length else it }; sb.append(lc, i + 1, e); i = e + 1; continue }
                ch == '\\' && i + 1 < lc.length -> { sb.append(lc[i + 1]); i += 2; continue }
                ch == '[' -> {
                    val e = lc.indexOf(']', i).let { if (it < 0) lc.length - 1 else it }
                    val inner = lc.substring(i + 1, e).lowercase()
                    when {
                        inner.startsWith("h") -> { sb.append((days * 24 + hh).toString().padStart(inner.length, '0')); lastWasHour = true }
                        inner.startsWith("m") -> sb.append(((days * 24 + hh) * 60 + mi).toString().padStart(inner.length, '0'))
                        inner.startsWith("s") -> sb.append((((days * 24 + hh) * 60 + mi) * 60 + ss).toString())
                    }
                    i = e + 1; continue
                }
                lc.regionMatches(i, "AM/PM", 0, 5, true) -> { sb.append(if (hh < 12) "AM" else "PM"); i += 5; continue }
                lc.regionMatches(i, "A/P", 0, 3, true) -> { sb.append(if (hh < 12) "A" else "P"); i += 3; continue }
                low == 'y' -> sb.append(if (run <= 2) (date.year % 100).toString().padStart(2, '0') else date.year.toString())
                low == 'd' -> sb.append(when (run) {
                    1 -> date.dayOfMonth.toString(); 2 -> date.dayOfMonth.toString().padStart(2, '0')
                    3 -> date.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault())
                    else -> date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault())
                })
                low == 'h' -> { val h = if (ampm) (if (hh % 12 == 0) 12 else hh % 12) else hh; sb.append(if (run >= 2) h.toString().padStart(2, '0') else h.toString()); lastWasHour = true }
                low == 'm' -> {
                    // "m" after an hour or before seconds means minutes.
                    val rest = lc.substring(i + run).trimStart(':', ' ')
                    val minutes = run <= 2 && (lastWasHour || rest.startsWith("s", true))
                    if (minutes) sb.append(if (run == 2) mi.toString().padStart(2, '0') else mi.toString())
                    else sb.append(when (run) {
                        1 -> date.monthValue.toString(); 2 -> date.monthValue.toString().padStart(2, '0')
                        3 -> date.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault())
                        5 -> date.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault()).take(1)
                        else -> date.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault())
                    })
                    lastWasHour = false
                }
                low == 's' -> { sb.append(if (run >= 2) ss.toString().padStart(2, '0') else ss.toString()); lastWasHour = false }
                ch == '.' && i + 1 < lc.length && lc[i + 1] == '0' -> { var k = i + 1; while (k < lc.length && lc[k] == '0') k++; i = k; continue }
                else -> { sb.append(ch) }
            }
            i += run
        }
        return sb.toString()
    }
}
