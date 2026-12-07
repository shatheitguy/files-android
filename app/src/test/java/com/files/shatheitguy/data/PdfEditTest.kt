package com.files.shatheitguy.data

import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceEntry
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * PdfBox work of the PDF editor, run on the JVM. PdfBox-Android reads its fonts and glyph lists from Android
 * assets, which aren't available here, so text drawing (Edit Text, Add Text, FreeText), text extraction and
 * redaction (which uses PdfRenderer) are not covered by these tests.
 */
class PdfEditTest {
    private val files = ArrayList<File>()

    private fun tmp(): File = File.createTempFile("pdfedit", ".pdf").also { files += it }

    @After
    fun cleanUp() { files.forEach { it.delete() } }

    private fun blank(vararg sizes: Pair<Float, Float>, rotate: Int = 0): File {
        val f = tmp()
        PDDocument().use { d ->
            for ((w, h) in sizes) d.addPage(PDPage(PDRectangle(w, h)).also { it.rotation = rotate })
            d.save(f)
        }
        return f
    }

    private fun write(src: File, plan: PdfPlan): File = tmp().also { PdfWriter.writeFile(src, it, plan) }

    private fun near(a: Float, b: Float, tol: Float = 0.6f) = assertTrue("$a vs $b", abs(a - b) <= tol)

    private fun near(a: Box, b: Box, tol: Float = 0.6f) {
        near(a.l, b.l, tol); near(a.t, b.t, tol); near(a.r, b.r, tol); near(a.b, b.b, tol)
    }

    private fun id() = PdfIds.next()

    private val red = 0xFFFF0000.toInt()
    private val blue = 0xFF0000FF.toInt()

    @Test
    fun commentsAreSavedAsRealAnnotationsAndReadBack() {
        val src = blank(612f to 792f)
        val hl = Box(72f, 100f, 300f, 114f)
        val items = listOf(
            PdfItem.Markup(id(), 0, MarkupKind.Highlight, listOf(hl, Box(72f, 116f, 200f, 130f)), 0xFFFFE600.toInt(), note = "check"),
            PdfItem.Markup(id(), 0, MarkupKind.Underline, listOf(Box(72f, 200f, 150f, 212f)), red),
            PdfItem.Markup(id(), 0, MarkupKind.Strike, listOf(Box(72f, 220f, 150f, 232f)), red),
            PdfItem.Ink(id(), 0, listOf(listOf(Pt(100f, 300f), Pt(150f, 320f), Pt(200f, 310f))), blue, 4f, 0.5f),
            PdfItem.Shape(id(), 0, ShapeKind.Rect, Pt(300f, 300f), Pt(400f, 360f), red, (red and 0xFFFFFF) or (0x40 shl 24), 2f),
            PdfItem.Shape(id(), 0, ShapeKind.Ellipse, Pt(300f, 400f), Pt(400f, 460f), red, 0, 1f),
            PdfItem.Shape(id(), 0, ShapeKind.Line, Pt(100f, 500f), Pt(200f, 520f), blue, 0, 2f),
            PdfItem.Shape(id(), 0, ShapeKind.Arrow, Pt(100f, 550f), Pt(200f, 600f), blue, 0, 2f),
            PdfItem.Note(id(), 0, Pt(500f, 80f), "Sticky note"),
        )
        val out = write(src, PdfPlan(items, emptyList()))

        PDDocument.load(out).use { d ->
            val subs = d.getPage(0).annotations.map { it.subtype }
            assertEquals(listOf("Highlight", "Underline", "StrikeOut", "Ink", "Square", "Circle", "Line", "Line", "Text", "Popup"), subs)
            d.getPage(0).annotations.forEach { a ->
                if (a !is PDAnnotationPopup) assertTrue("${a.subtype} has an appearance", a.appearance?.normalAppearance != null)
            }
        }

        PdfSession.load(out).use { s ->
            val a = s.annotations
            assertEquals(9, a.size)
            val h = a[0] as PdfItem.Markup
            assertEquals(MarkupKind.Highlight, h.kind)
            assertEquals(2, h.boxes.size)
            near(h.boxes[0], hl)
            assertEquals("check", h.note)
            assertEquals(MarkupKind.Underline, (a[1] as PdfItem.Markup).kind)
            assertEquals(MarkupKind.Strike, (a[2] as PdfItem.Markup).kind)
            val ink = a[3] as PdfItem.Ink
            assertEquals(blue, ink.color)
            near(ink.width, 4f, 0.01f)
            near(ink.opacity, 0.5f, 0.01f)
            assertEquals(3, ink.strokes[0].size)
            near(ink.strokes[0][1].x, 150f); near(ink.strokes[0][1].y, 320f)
            val rect = a[4] as PdfItem.Shape
            assertEquals(ShapeKind.Rect, rect.kind)
            near(rect.frame(), Box(300f, 300f, 400f, 360f))
            assertTrue(rect.fill != 0)
            assertEquals(ShapeKind.Ellipse, (a[5] as PdfItem.Shape).kind)
            assertEquals(ShapeKind.Line, (a[6] as PdfItem.Shape).kind)
            val arrow = a[7] as PdfItem.Shape
            assertEquals(ShapeKind.Arrow, arrow.kind)
            near(arrow.a.x, 100f); near(arrow.a.y, 550f); near(arrow.b.x, 200f); near(arrow.b.y, 600f)
            val note = a[8] as PdfItem.Note
            assertEquals("Sticky note", note.text)
            near(note.at.x, 500f); near(note.at.y, 80f)
        }
    }

    @Test
    fun editingAndDeletingLoadedAnnotationsKeepsTheRest() {
        val src = blank(612f to 792f)
        val first = write(src, PdfPlan(listOf(
            PdfItem.Markup(id(), 0, MarkupKind.Highlight, listOf(Box(72f, 100f, 300f, 114f)), 0xFFFFE600.toInt()),
            PdfItem.Ink(id(), 0, listOf(listOf(Pt(100f, 300f), Pt(150f, 320f))), blue, 2f),
            PdfItem.Note(id(), 0, Pt(500f, 80f), "Keep me"),
            PdfItem.Note(id(), 0, Pt(500f, 200f), "Delete me"),
        ), emptyList()))

        val base = PdfSession.load(first).use { it.annotations }
        assertEquals(4, base.size)
        // Recolour the highlight, move the ink, delete the second note.
        val now = listOf(
            (base[0] as PdfItem.Markup).recolor(red),
            base[1].moved(10f, 20f),
            base[2],
        )
        val second = write(first, PdfPlan(now, base))

        PDDocument.load(second).use { d ->
            assertEquals(listOf("Highlight", "Ink", "Text", "Popup"), d.getPage(0).annotations.map { it.subtype })
        }
        PdfSession.load(second).use { s ->
            val a = s.annotations
            assertEquals(3, a.size)
            assertEquals(red, (a[0] as PdfItem.Markup).color)
            near((a[1] as PdfItem.Ink).strokes[0][0].x, 110f)
            near((a[1] as PdfItem.Ink).strokes[0][0].y, 320f)
            assertEquals("Keep me", (a[2] as PdfItem.Note).text)
        }
    }

    @Test
    fun rotatedPagesMapBothWays() {
        for (rot in listOf(0, 90, 180, 270)) {
            val src = blank(500f to 800f, rotate = rot)
            PDDocument.load(src).use { d ->
                val g = Geo(d.getPage(0))
                if (rot % 180 == 0) { near(g.dw, 500f); near(g.dh, 800f) } else { near(g.dw, 800f); near(g.dh, 500f) }
                for (p in listOf(Pt(0f, 0f), Pt(37f, 91f), Pt(g.dw, g.dh))) {
                    val u = g.user(p.x, p.y)
                    val back = g.shown(u.x, u.y)
                    near(back.x, p.x, 0.01f); near(back.y, p.y, 0.01f)
                }
                // The shown top-left corner is where the viewer's top-left is: matrix() maps shown y-up (0, dh) there.
                val m = g.matrix()
                for (p in listOf(Pt(0f, 0f), Pt(37f, 91f))) {
                    // matrix() works in shown y-up space: (x, dh - y) must land on user(x, y).
                    val x = p.x; val y = g.dh - p.y
                    val u = g.user(p.x, p.y)
                    near(m.scaleX * x + m.shearX * y + m.translateX, u.x, 0.01f)
                    near(m.shearY * x + m.scaleY * y + m.translateY, u.y, 0.01f)
                }
            }
            val box = Box(50f, 60f, 200f, 80f)
            val out = write(src, PdfPlan(listOf(PdfItem.Markup(id(), 0, MarkupKind.Highlight, listOf(box), red)), emptyList()))
            PdfSession.load(out).use { s -> near((s.annotations.single() as PdfItem.Markup).boxes.single(), box) }
        }
    }

    @Test
    fun organizePagesReordersRotatesInsertsAndMerges() {
        val src = blank(100f to 200f, 300f to 400f, 500f to 600f)
        val other = blank(700f to 800f)
        val refs = listOf(
            PageRef(1, 0, 2),
            PageRef(2, 0, 0, rotate = 90),
            PageRef(3, -1, 0, 0, 612f, 792f),
            PageRef(4, 1, 0),
        ) // page 2 (index 1) is deleted
        val out = write(src, PdfPlan(emptyList(), emptyList(), pages = refs, merged = listOf(other)))
        PDDocument.load(out).use { d ->
            assertEquals(4, d.numberOfPages)
            val sizes = (0 until 4).map { d.getPage(it).mediaBox.let { b -> b.width to b.height } }
            assertEquals(listOf(500f to 600f, 100f to 200f, 612f to 792f, 700f to 800f), sizes)
            assertEquals(90, d.getPage(1).rotation)
            assertEquals(0, d.getPage(0).rotation)
        }
    }

    @Test
    fun annotationsAndPageChangesInOneSave() {
        val src = blank(100f to 200f, 300f to 400f)
        val plan = PdfPlan(
            listOf(PdfItem.Note(id(), 1, Pt(10f, 10f), "on the second page")),
            emptyList(),
            pages = listOf(PageRef(1, 0, 1), PageRef(2, 0, 0)),
        )
        val out = write(src, plan)
        PdfSession.load(out).use { s ->
            assertEquals(2, s.pageCount)
            val n = s.annotations.single() as PdfItem.Note
            assertEquals(0, n.page) // the second page moved to the front, with its note
        }
    }

    @Test
    fun extractWritesOnlyTheChosenPages() {
        val src = blank(100f to 200f, 300f to 400f, 500f to 600f)
        val target = tmp()
        PdfWriter.extractFile(src, listOf(PageRef(1, 0, 2), PageRef(2, 0, 1, rotate = 180)), emptyList(), target)
        PDDocument.load(target).use { d ->
            assertEquals(2, d.numberOfPages)
            near(d.getPage(0).mediaBox.width, 500f)
            assertEquals(180, d.getPage(1).rotation)
        }
    }

    private fun widget(d: PDDocument, page: PDPage, r: PDRectangle, on: String?): PDAnnotationWidget {
        val w = PDAnnotationWidget()
        w.rectangle = r
        w.setPage(page)
        if (on != null) {
            val states = COSDictionary()
            states.setItem(COSName.getPDFName(on), PDAppearanceStream(d).cosObject)
            states.setItem(COSName.Off, PDAppearanceStream(d).cosObject)
            w.appearance = PDAppearanceDictionary().apply { setNormalAppearance(PDAppearanceEntry(states)) }
        }
        page.annotations = page.annotations + w
        return w
    }

    /** A form with a text field, a checkbox, a two-button radio group and a combo box. */
    private fun form(): File {
        val f = tmp()
        PDDocument().use { d ->
            val page = PDPage(PDRectangle.LETTER)
            d.addPage(page)
            val form = PDAcroForm(d)
            d.documentCatalog.acroForm = form
            val text = PDTextField(form).apply { partialName = "name" }
            text.widgets = listOf(widget(d, page, PDRectangle(50f, 700f, 200f, 20f), null))
            val check = PDCheckBox(form).apply { partialName = "agree" }
            check.widgets = listOf(widget(d, page, PDRectangle(50f, 650f, 12f, 12f), "Yes"))
            val radio = PDRadioButton(form).apply { partialName = "size" }
            radio.widgets = listOf(
                widget(d, page, PDRectangle(50f, 600f, 12f, 12f), "Small"),
                widget(d, page, PDRectangle(80f, 600f, 12f, 12f), "Large"),
            )
            val combo = PDComboBox(form).apply { partialName = "colour"; setOptions(listOf("Red", "Green", "Blue")) }
            combo.widgets = listOf(widget(d, page, PDRectangle(50f, 550f, 100f, 20f), null))
            form.fields = listOf(text, check, radio, combo)
            d.save(f)
        }
        return f
    }

    @Test
    fun formFieldsAreReadAndFilled() {
        val src = form()
        val fields = PdfSession.load(src).use { it.fields }
        assertEquals(listOf("name", "agree", "size", "colour"), fields.map { it.name })
        assertEquals(listOf(FieldKind.Text, FieldKind.Check, FieldKind.Radio, FieldKind.Choice), fields.map { it.kind })
        assertEquals(listOf("Small", "Large"), fields[2].options)
        assertEquals(listOf("Red", "Green", "Blue"), fields[3].options)
        assertEquals("Yes", fields[1].widgets.single().on)

        val out = write(src, PdfPlan(emptyList(), emptyList(), fields = mapOf(
            "name" to "Jane Appleseed", "agree" to "Yes", "size" to "Large", "colour" to "Green",
        )))
        PdfSession.load(out).use { s ->
            val v = s.fields.associate { it.name to it.value }
            assertEquals("Jane Appleseed", v["name"])
            assertEquals("Yes", v["agree"])
            assertEquals("Large", v["size"])
            assertEquals("Green", v["colour"])
        }
        // Unchecking works too.
        val off = write(out, PdfPlan(emptyList(), emptyList(), fields = mapOf("agree" to "Off")))
        PdfSession.load(off).use { s -> assertEquals("Off", s.fields.first { it.name == "agree" }.value) }
    }

    @Test
    fun pageTextSelection() {
        // Two lines: "ab cd" and "ef".
        fun g(l: Float, line: Int, t: String) = Glyph(Box(l, line * 20f, l + 8f, line * 20f + 12f), t, line)
        val t = PageText(
            listOf(g(0f, 0, "a"), g(8f, 0, "b"), g(16f, 0, " "), g(24f, 0, "c"), g(32f, 0, "d"), g(0f, 1, "e"), g(8f, 1, "f")),
            emptyList(),
        )
        assertEquals("ab cd\nef", t.textOf(0, 6))
        assertEquals("cd\ne", t.textOf(3, 5))
        val boxes = t.boxes(1, 6)
        assertEquals(2, boxes.size)
        near(boxes[0], Box(8f, 0f, 40f, 12f))
        near(boxes[1], Box(0f, 20f, 16f, 32f))
        assertEquals(3, t.nearest(26f, 6f))
        assertEquals(-1, t.nearest(500f, 500f))
    }

    @Test
    fun fontGuessing() {
        assertEquals(Triple(PdfFont.Times, true, false), guessFont("ABCDEF+TimesNewRomanPS-BoldMT"))
        assertEquals(Triple(PdfFont.Helvetica, false, true), guessFont("Arial-ItalicMT"))
        assertEquals(Triple(PdfFont.Courier, false, false), guessFont("CourierNewPSMT"))
        assertEquals(PdfFont.Helvetica, guessFont("DejaVuSans").first)
    }
}
