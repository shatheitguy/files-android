package com.files.shatheitguy.data

import androidx.compose.ui.text.input.TextFieldValue
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Builds tiny Office files in memory, edits them through the editors' models, saves, and checks the
 * result: well-formed XML (javax.xml, namespace aware), schema order of the elements Office is strict
 * about, counts, relationships and content types, and that untouched parts are byte-for-byte the same.
 */
class OfficeEditTest {
    private val temps = ArrayList<File>()
    private val pkgs = ArrayList<Pkg>()

    @After fun cleanup() { pkgs.forEach { it.close() }; temps.forEach { it.delete() } }

    private fun zip(parts: Map<String, String>, binary: Map<String, ByteArray> = emptyMap()): File {
        val f = File.createTempFile("office", ".zip").also { temps.add(it) }
        ZipOutputStream(f.outputStream()).use { z ->
            for ((k, v) in parts) { z.putNextEntry(ZipEntry(k)); z.write(v.toByteArray(Charsets.UTF_8)); z.closeEntry() }
            for ((k, v) in binary) { z.putNextEntry(ZipEntry(k)); z.write(v); z.closeEntry() }
        }
        return f
    }

    private fun open(f: File) = Pkg(f).also { pkgs.add(it) }

    private fun save(src: File, edits: Map<String, ((java.io.OutputStream) -> Unit)?>): File {
        val out = File.createTempFile("saved", ".zip").also { temps.add(it) }
        OfficeFiles.rezip(src, out, edits)
        return out
    }

    private fun read(f: File): Map<String, ByteArray> = ZipFile(f).use { z ->
        z.entries().toList().associate { it.name to z.getInputStream(it).readBytes() }
    }

    /** Parses with a namespace-aware parser: fails on anything not well-formed or with an unbound prefix. */
    private fun parse(b: ByteArray): Document =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(b.inputStream())

    private fun Element.children(): List<Element> {
        val out = ArrayList<Element>()
        var n = firstChild
        while (n != null) { if (n is Element) out.add(n); n = n.nextSibling }
        return out
    }

    private fun Element.all(local: String): List<Element> {
        val nl = getElementsByTagNameNS("*", local)
        return (0 until nl.length).map { nl.item(it) as Element }
    }

    /** Children named in [order] must appear in that order. */
    private fun assertOrder(e: Element, order: List<String>) {
        var last = -1
        for (k in e.children()) {
            val i = order.indexOf(k.localName)
            if (i < 0) continue
            assertTrue("<${k.localName}> out of order in <${e.localName}>: ${e.children().map { it.localName }}", i >= last)
            last = i
        }
    }

    private fun assertAllXmlWellFormed(parts: Map<String, ByteArray>) {
        for ((k, v) in parts) if (k.endsWith(".xml") || k.endsWith(".rels")) parse(v)
    }

    private fun assertRelsResolve(parts: Map<String, ByteArray>) {
        for ((k, v) in parts) {
            if (!k.endsWith(".rels")) continue
            val src = OPkg.sourceOfRels(k)
            for (r in parse(v).documentElement.all("Relationship")) {
                if (r.getAttribute("TargetMode") == "External") continue
                val t = Ox.resolve(src, r.getAttribute("Target"))
                assertTrue("$k → $t is missing", parts.containsKey(t))
            }
        }
    }

    private fun assertContentTypes(parts: Map<String, ByteArray>) {
        val ct = parse(parts.getValue("[Content_Types].xml")).documentElement
        val defaults = ct.all("Default").map { it.getAttribute("Extension").lowercase() }.toSet()
        val overrides = ct.all("Override").map { it.getAttribute("PartName").trimStart('/').lowercase() }.toSet()
        for (k in parts.keys) {
            if (k == "[Content_Types].xml") continue
            val ext = k.substringAfterLast('.').lowercase()
            assertTrue("no content type for $k", k.lowercase() in overrides || ext in defaults)
        }
        for (o in overrides) assertTrue("override for missing part $o", parts.keys.any { it.lowercase() == o })
    }

    private val rPrOrderW = listOf(
        "rStyle", "rFonts", "b", "bCs", "i", "iCs", "caps", "smallCaps", "strike", "dstrike", "outline", "shadow", "emboss",
        "imprint", "noProof", "snapToGrid", "vanish", "webHidden", "color", "spacing", "w", "kern", "position", "sz", "szCs",
        "highlight", "u", "effect", "bdr", "shd", "fitText", "vertAlign", "rtl", "cs", "em", "lang", "eastAsianLayout", "specVanish", "oMath",
    )
    private val pPrOrderW = listOf(
        "pStyle", "keepNext", "keepLines", "pageBreakBefore", "framePr", "widowControl", "numPr", "suppressLineNumbers", "pBdr",
        "shd", "tabs", "suppressAutoHyphens", "kinsoku", "wordWrap", "overflowPunct", "topLinePunct", "autoSpaceDE", "autoSpaceDN",
        "bidi", "adjustRightInd", "snapToGrid", "spacing", "ind", "contextualSpacing", "mirrorIndents", "suppressOverlap", "jc",
        "textDirection", "textAlignment", "textboxTightWrap", "outlineLvl", "divId", "cnfStyle", "rPr", "sectPr", "pPrChange",
    )

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)

    // ------------------------------------------------------------------ Word

    private val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val docxParts = mapOf(
        "[Content_Types].xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
            "<Override PartName=\"/docProps/app.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.extended-properties+xml\"/></Types>",
        "_rels/.rels" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>",
        "word/_rels/document.xml.rels" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"></Relationships>",
        "word/document.xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:document xmlns:w=\"$W\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><w:body>" +
            "<w:p><w:pPr><w:jc w:val=\"left\"/></w:pPr><w:r><w:rPr><w:lang w:val=\"en-US\"/></w:rPr><w:t>Hello world</w:t></w:r></w:p>" +
            "<w:p><w:r><w:t>Second</w:t></w:r></w:p>" +
            "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:left=\"1440\" w:right=\"1440\" w:top=\"1440\" w:bottom=\"1440\"/></w:sectPr></w:body></w:document>",
        "docProps/app.xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/extended-properties\"><Application>Test</Application></Properties>",
    )

    @Test fun wordFormattingListsStylesAndInserts() {
        val src = zip(docxParts)
        val pkg = open(src)
        val doc = DocxDoc.load(pkg)
        val p = doc.allParas()[0]
        assertEquals("Hello world", p.text)
        p.mapStyles(0 until 5) {
            it.copy(ov = it.ov.plus(ROv(b = true, i = true, u = true, strike = true, vert = "superscript", sz = 14f, color = "FF0000", hl = "yellow", font = "Arial")))
        }
        doc.setAlign(p, DAlign.Center)
        doc.setLineSpacing(p, 360)
        doc.setSpaceBefore(p, 120)
        doc.setSpaceAfter(p, 240)
        doc.setStyle(p, "heading 1")
        doc.setList(p, "decimal")
        doc.indent(p, true)
        val p2 = doc.allParas()[1]
        doc.setList(p2, "bullet")
        doc.insertImage(p2, 0, PickedImage(png, "png", "image/png", 100, 50))
        doc.insertTable(p2, 2, 3)
        doc.insertPageBreak(p)

        val main = doc.save()
        OPkg.verify(pkg, mapOf(doc.part to main))
        val out = read(save(src, pkg.edits() + (doc.part to OfficeFiles.bytesWriter(main))))

        assertAllXmlWellFormed(out)
        assertRelsResolve(out)
        assertContentTypes(out)
        assertArrayEquals(docxParts.getValue("docProps/app.xml").toByteArray(), out.getValue("docProps/app.xml"))

        val body = parse(out.getValue("word/document.xml")).documentElement
        for (rPr in body.all("rPr")) assertOrder(rPr, rPrOrderW)
        for (pPr in body.all("pPr")) assertOrder(pPr, pPrOrderW)
        val firstRun = body.all("r").first { r -> r.all("t").any { it.textContent == "Hello" } }
        val rPr = firstRun.all("rPr").single()
        val names = rPr.children().map { it.localName }
        for (n in listOf("rFonts", "b", "i", "strike", "color", "sz", "highlight", "u", "vertAlign", "lang")) assertTrue("missing $n in $names", n in names)
        val firstP = firstRun.parentNode as Element
        val pNames = firstP.all("pPr").first().children().map { it.localName }
        for (n in listOf("pStyle", "numPr", "spacing", "jc")) assertTrue("missing $n in $pNames", n in pNames)
        assertEquals(1, body.all("tbl").size)
        assertEquals(1, body.all("drawing").size)
        assertTrue(body.all("br").any { it.getAttributeNS(W, "type") == "page" })

        val numbering = parse(out.getValue("word/numbering.xml")).documentElement
        val kinds = numbering.children().map { it.localName }
        assertTrue("abstractNum must precede num: $kinds", kinds.lastIndexOf("abstractNum") < kinds.indexOf("num"))
        assertTrue(out.keys.any { it.startsWith("word/media/") && it.endsWith(".png") })
        val styles = parse(out.getValue("word/styles.xml")).documentElement
        assertTrue(styles.all("style").any { s -> s.all("name").any { it.getAttributeNS(W, "val") == "heading 1" } })
    }

    // ------------------------------------------------------------------ Excel

    private val S = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private val xlsxParts = mapOf(
        "[Content_Types].xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>" +
            "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>" +
            "<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/></Types>",
        "_rels/.rels" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>",
        "xl/workbook.xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><workbook xmlns=\"$S\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">" +
            "<sheets><sheet name=\"Sheet1\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>",
        "xl/_rels/workbook.xml.rels" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/>" +
            "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/></Relationships>",
        "xl/worksheets/sheet1.xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><worksheet xmlns=\"$S\"><dimension ref=\"A1:B3\"/><sheetData>" +
            "<row r=\"1\"><c r=\"A1\"><v>3</v></c><c r=\"B1\"><f>A1*2</f><v>6</v></c></row>" +
            "<row r=\"2\"><c r=\"A2\"><v>1</v></c></row><row r=\"3\"><c r=\"A3\"><v>2</v></c></row></sheetData>" +
            "<pageMargins left=\"0.7\" right=\"0.7\" top=\"0.75\" bottom=\"0.75\" header=\"0.3\" footer=\"0.3\"/></worksheet>",
        "xl/styles.xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><styleSheet xmlns=\"$S\">" +
            "<fonts count=\"1\"><font><sz val=\"11\"/><name val=\"Calibri\"/><family val=\"2\"/></font></fonts>" +
            "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>" +
            "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>" +
            "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>" +
            "<cellXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/></cellXfs>" +
            "<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>",
    )

    @Test fun excelStylesMergeShiftSortAndSum() {
        val src = zip(xlsxParts)
        val pkg = open(src)
        val book = XBook.load(pkg)
        val sh = book.sheets[0]
        val st = XStyler(book)
        val all = XRange(0, 0, 2, 0)
        book.restyle(sh, all) { _, _, s ->
            st.derive(s, "fmt", font = { f -> st.flag("b", true)(f); st.flag("i", true)(f); st.flag("u", true)(f); st.size(14f)(f); st.fontName("Arial")(f); st.fontColor(0xFF0000)(f) },
                fill = st.fillColor(0xFFFF00), border = st.sides(listOf("left", "right", "top", "bottom"), true),
                align = { a -> st.alignAttr("horizontal", "center")(a); st.alignAttr("vertical", "center")(a); st.alignAttr("wrapText", "1")(a) },
                numFmt = "#,##0.000")
        }
        st.commit()
        assertEquals(null, book.toggleMerge(sh, XRange(0, 2, 0, 3), st))
        book.shift(sh, XShiftOp(rows = true, at = 0, n = 1))
        assertEquals("A2*2", sh.get(1, 1)?.f)
        assertEquals(null, book.sortRange(sh, XRange(1, 0, 3, 0), 0, asc = true))
        assertEquals(1.0, (sh.get(1, 0)?.v as XVal.Num).d, 0.0)
        assertNotNull(book.autoSum(sh, XRange(1, 0, 3, 0)))

        val out = read(save(src, book.saveParts()))
        assertAllXmlWellFormed(out)
        assertRelsResolve(out)
        assertContentTypes(out)

        val styles = parse(out.getValue("xl/styles.xml")).documentElement
        assertOrder(styles, listOf("numFmts", "fonts", "fills", "borders", "cellStyleXfs", "cellXfs", "cellStyles", "dxfs", "tableStyles", "colors", "extLst"))
        for (sec in listOf("numFmts", "fonts", "fills", "borders", "cellXfs")) {
            val e = styles.children().first { it.localName == sec }
            assertEquals("count of $sec", e.children().size.toString(), e.getAttribute("count"))
        }
        val fontOrder = listOf("b", "i", "strike", "condense", "extend", "outline", "shadow", "u", "vertAlign", "sz", "color", "name", "family", "charset", "scheme")
        for (f in styles.all("font")) assertOrder(f, fontOrder)
        assertTrue(styles.all("numFmt").any { it.getAttribute("formatCode") == "#,##0.000" })

        val sheet = parse(out.getValue("xl/worksheets/sheet1.xml")).documentElement
        assertOrder(sheet, listOf("sheetPr", "dimension", "sheetViews", "sheetFormatPr", "cols", "sheetData", "sheetCalcPr", "sheetProtection",
            "protectedRanges", "scenarios", "autoFilter", "sortState", "dataConsolidate", "customSheetViews", "mergeCells", "phoneticPr",
            "conditionalFormatting", "dataValidations", "hyperlinks", "printOptions", "pageMargins", "pageSetup", "headerFooter"))
        val merges = sheet.all("mergeCell")
        assertEquals(1, merges.size)
        assertEquals("C2:D2", merges[0].getAttribute("ref"))
        assertEquals("1", sheet.all("mergeCells")[0].getAttribute("count"))
        val formulas = sheet.all("f").map { it.textContent }
        assertTrue(formulas.toString(), formulas.any { it.startsWith("SUM(A2:A4)") })
        // Styled cells point at a real cellXfs entry.
        val nXf = styles.children().first { it.localName == "cellXfs" }.children().size
        for (c in sheet.all("c")) c.getAttribute("s").toIntOrNull()?.let { assertTrue(it < nXf) }
    }

    // ------------------------------------------------------------------ PowerPoint

    private val P = "http://schemas.openxmlformats.org/presentationml/2006/main"
    private val A = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private val R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private fun rels(vararg r: Triple<String, String, String>) =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            r.joinToString("") { "<Relationship Id=\"${it.first}\" Type=\"$rel/${it.second}\" Target=\"${it.third}\"/>" } + "</Relationships>"
    private val tree = "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>"
    private val pptxParts = mapOf(
        "[Content_Types].xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/ppt/presentation.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml\"/>" +
            "<Override PartName=\"/ppt/slides/slide1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.slide+xml\"/>" +
            "<Override PartName=\"/ppt/slides/slide2.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.slide+xml\"/>" +
            "<Override PartName=\"/ppt/notesSlides/notesSlide1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.notesSlide+xml\"/>" +
            "<Override PartName=\"/ppt/slideLayouts/slideLayout1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml\"/>" +
            "<Override PartName=\"/ppt/slideMasters/slideMaster1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml\"/></Types>",
        "_rels/.rels" to rels(Triple("rId1", "officeDocument", "ppt/presentation.xml")),
        "ppt/presentation.xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><p:presentation xmlns:a=\"$A\" xmlns:r=\"$R\" xmlns:p=\"$P\">" +
            "<p:sldMasterIdLst><p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/></p:sldMasterIdLst>" +
            "<p:sldIdLst><p:sldId id=\"256\" r:id=\"rId2\"/><p:sldId id=\"257\" r:id=\"rId3\"/></p:sldIdLst>" +
            "<p:sldSz cx=\"12192000\" cy=\"6858000\"/><p:notesSz cx=\"6858000\" cy=\"9144000\"/></p:presentation>",
        "ppt/_rels/presentation.xml.rels" to rels(Triple("rId1", "slideMaster", "slideMasters/slideMaster1.xml"), Triple("rId2", "slide", "slides/slide1.xml"), Triple("rId3", "slide", "slides/slide2.xml")),
        "ppt/slideMasters/slideMaster1.xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><p:sldMaster xmlns:a=\"$A\" xmlns:r=\"$R\" xmlns:p=\"$P\"><p:cSld><p:spTree>$tree</p:spTree></p:cSld>" +
            "<p:clrMap bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\" accent1=\"accent1\" accent2=\"accent2\" accent3=\"accent3\" accent4=\"accent4\" accent5=\"accent5\" accent6=\"accent6\" hlink=\"hlink\" folHlink=\"folHlink\"/>" +
            "<p:sldLayoutIdLst><p:sldLayoutId id=\"2147483649\" r:id=\"rId1\"/></p:sldLayoutIdLst></p:sldMaster>",
        "ppt/slideMasters/_rels/slideMaster1.xml.rels" to rels(Triple("rId1", "slideLayout", "../slideLayouts/slideLayout1.xml")),
        "ppt/slideLayouts/slideLayout1.xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><p:sldLayout xmlns:a=\"$A\" xmlns:r=\"$R\" xmlns:p=\"$P\"><p:cSld><p:spTree>$tree" +
            "<p:sp><p:nvSpPr><p:cNvPr id=\"2\" name=\"Title 1\"/><p:cNvSpPr/><p:nvPr><p:ph type=\"title\"/></p:nvPr></p:nvSpPr><p:spPr><a:xfrm><a:off x=\"838200\" y=\"365125\"/><a:ext cx=\"10515600\" cy=\"1325563\"/></a:xfrm></p:spPr><p:txBody><a:bodyPr/><a:lstStyle/><a:p/></p:txBody></p:sp>" +
            "</p:spTree></p:cSld></p:sldLayout>",
        "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to rels(Triple("rId1", "slideMaster", "../slideMasters/slideMaster1.xml")),
        "ppt/slides/slide1.xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><p:sld xmlns:a=\"$A\" xmlns:r=\"$R\" xmlns:p=\"$P\"><p:cSld><p:spTree>$tree" +
            "<p:sp><p:nvSpPr><p:cNvPr id=\"2\" name=\"Title 1\"/><p:cNvSpPr/><p:nvPr><p:ph type=\"title\"/></p:nvPr></p:nvSpPr><p:spPr/>" +
            "<p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr lang=\"en-US\" dirty=\"0\"><a:latin typeface=\"Calibri\"/></a:rPr><a:t>Hello slide</a:t></a:r><a:br><a:rPr lang=\"en-US\"/></a:br>" +
            "<a:fld id=\"{B6F15528-21DE-4FAA-801E-634DDDAF4B2B}\" type=\"slidenum\"><a:rPr lang=\"en-US\"/><a:t>1</a:t></a:fld><a:endParaRPr lang=\"en-US\"/></a:p></p:txBody></p:sp>" +
            "</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>",
        "ppt/slides/_rels/slide1.xml.rels" to rels(Triple("rId1", "slideLayout", "../slideLayouts/slideLayout1.xml"), Triple("rId2", "notesSlide", "../notesSlides/notesSlide1.xml")),
        "ppt/notesSlides/notesSlide1.xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><p:notes xmlns:a=\"$A\" xmlns:r=\"$R\" xmlns:p=\"$P\"><p:cSld><p:spTree>$tree</p:spTree></p:cSld></p:notes>",
        "ppt/notesSlides/_rels/notesSlide1.xml.rels" to rels(Triple("rId1", "slide", "../slides/slide1.xml")),
        "ppt/slides/slide2.xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><p:sld xmlns:a=\"$A\" xmlns:r=\"$R\" xmlns:p=\"$P\"><p:cSld><p:spTree>$tree</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>",
        "ppt/slides/_rels/slide2.xml.rels" to rels(Triple("rId1", "slideLayout", "../slideLayouts/slideLayout1.xml")),
    )

    private val rPrOrderA = PXml.rPrOrder
    private val pPrOrderA = PXml.pPrOrder

    private fun checkSlideXml(b: ByteArray) {
        val root = parse(b).documentElement
        for (e in root.all("rPr") + root.all("endParaRPr")) assertOrder(e, rPrOrderA)
        for (e in root.all("pPr")) assertOrder(e, pPrOrderA)
        for (e in root.all("spPr")) assertOrder(e, PXml.spPrOrder)
        for (e in root.all("ln")) assertOrder(e, PXml.lnOrder)
        for (p in root.all("p").filter { it.namespaceURI == A }) {
            val kids = p.children().map { it.localName }
            if ("pPr" in kids) assertEquals("pPr first: $kids", 0, kids.indexOf("pPr"))
            if ("endParaRPr" in kids) assertEquals("endParaRPr last: $kids", kids.size - 1, kids.indexOf("endParaRPr"))
        }
        val cSld = root.children().first { it.localName == "cSld" }
        val bgIdx = cSld.children().indexOfFirst { it.localName == "bg" }
        if (bgIdx >= 0) {
            assertEquals(0, bgIdx)
            val bgPr = cSld.children()[0].children().first()
            assertEquals(listOf("solidFill", "effectLst"), bgPr.children().map { it.localName })
        }
        val ids = root.all("cNvPr").map { it.getAttribute("id") }
        assertEquals("unique shape ids: $ids", ids.size, ids.toSet().size)
    }

    @Test fun powerPointTextShapesAndSlides() {
        val src = zip(pptxParts)
        val pkg = open(src)
        var deck = PDeck.load(pkg)
        assertEquals(2, deck.slides.size)
        val g = deck.slides[0].editables.single()
        val te = PTextEdit(g.txBody!!, g.text!!)
        assertEquals("Hello slide 1", te.text)

        te.applyChars(0 until 5, PXml.bold(true))
        te.applyChars(0 until 5, PXml.color(0xC00000))
        te.applyChars(0 until 5, PXml.font("Georgia"))
        te.applyChars(0 until te.text.length, PXml.size(28f))
        te.applyChars(0 until 5, PXml.underline(true))
        te.applyParas(0 until 1, PXml.align("ctr"))
        te.applyParas(0 until 1, PXml.list("bullet"))
        te.applyParas(0 until 1, PXml.lineSpacing(1.5f))
        te.applyParas(0 until 1, PXml.spaceBefore(6f))
        te.applyParas(0 until 1, PXml.spaceAfter(12f))
        te.edit(TextFieldValue(te.text + "\nSecond para"))
        assertEquals(2, te.paras.size)
        te.writeTo()
        deck.refresh(0)
        val g2 = deck.slides[0].editables.single()
        assertEquals(2, g2.text!!.paras.size)
        assertTrue(g2.text!!.paras[0].runs.first().bold)
        assertEquals(0xFFC00000.toInt(), g2.text!!.paras[0].runs.first().color)
        assertEquals("Georgia", g2.text!!.paras[0].runs.first().font)
        assertEquals(2, g2.text!!.paras[0].runs.count { it.kind == 0 }) // "Hello" and " slide"; the field comes after the break
        assertEquals(1, g2.text!!.paras[0].runs.count { it.kind == 2 })

        val rect = deck.addShape(0, "rect")
        deck.addShape(0, "text")
        val line = deck.addShape(0, "line")
        deck.setFill(0, rect, 0x00B050)
        deck.setOutline(0, rect, null)
        deck.setOutline(0, line, 0xFF0000)
        deck.setFrame(0, rect, PFrame(100f, 200f, 3000000f, 1000000f))
        // The title placeholder has no xfrm of its own: moving it makes one.
        deck.setFrame(0, g2.el!!, PFrame(0f, 0f, 5000000f, 1000000f))
        deck.addPicture(0, PickedImage(png, "png", "image/png", 200, 100))
        deck.setBackground(0, 0xFFF2CC)
        val toDelete = deck.addShape(0, "ellipse")
        deck.delete(0, toDelete)
        assertEquals(1, deck.find(0, rect)?.let { 1 } ?: 0)
        assertEquals(PFrame(100f, 200f, 3000000f, 1000000f).x, deck.find(0, rect)!!.frame.x, 0.5f)

        // Slides: add after 1, duplicate the first, move, delete the original second slide.
        deck.addSlide(1); deck = PDeck.load(pkg)
        assertEquals(3, deck.slides.size)
        deck.duplicateSlide(0); deck = PDeck.load(pkg)
        assertEquals(4, deck.slides.size)
        val moved = deck.moveSlide(3, -1); deck = PDeck.load(pkg)
        assertEquals(2, moved)
        val secondPart = deck.slides.first { it.part == "ppt/slides/slide2.xml" }
        assertTrue(deck.deleteSlide(deck.slides.indexOf(secondPart))); deck = PDeck.load(pkg)
        assertEquals(3, deck.slides.size)
        // Deleting the first slide takes its speaker notes with it.
        assertTrue(deck.deleteSlide(0)); deck = PDeck.load(pkg)
        assertEquals(2, deck.slides.size)

        val out = read(save(src, deck.saveParts()))
        assertAllXmlWellFormed(out)
        assertRelsResolve(out)
        assertContentTypes(out)
        assertFalse(out.containsKey("ppt/slides/slide1.xml"))
        assertFalse(out.containsKey("ppt/notesSlides/notesSlide1.xml"))
        assertArrayEquals(pptxParts.getValue("ppt/slideMasters/slideMaster1.xml").toByteArray(), out.getValue("ppt/slideMasters/slideMaster1.xml"))
        assertArrayEquals(pptxParts.getValue("ppt/slideLayouts/slideLayout1.xml").toByteArray(), out.getValue("ppt/slideLayouts/slideLayout1.xml"))

        val pres = parse(out.getValue("ppt/presentation.xml")).documentElement
        assertOrder(pres, listOf("sldMasterIdLst", "notesMasterIdLst", "handoutMasterIdLst", "sldIdLst", "sldSz", "notesSz"))
        val sldIds = pres.all("sldId")
        assertEquals(2, sldIds.size)
        assertEquals(sldIds.size, sldIds.map { it.getAttribute("id") }.toSet().size)
        val presRels = parse(out.getValue("ppt/_rels/presentation.xml.rels")).documentElement.all("Relationship").associate { it.getAttribute("Id") to it.getAttribute("Target") }
        val order = sldIds.map { presRels.getValue(it.getAttributeNS(R, "id")) }
        for (t in order) { assertTrue(out.containsKey("ppt/$t")); checkSlideXml(out.getValue("ppt/$t")) }
        // The duplicate of slide 1 kept the edits: formatted text, shapes, picture and background.
        val dup = order.map { parse(out.getValue("ppt/$it")).documentElement }.first { it.all("pic").isNotEmpty() }
        assertEquals(1, dup.all("bg").size)
        assertEquals(3, dup.all("sp").size)
        assertEquals(1, dup.all("cxnSp").size)
        assertTrue(dup.all("buChar").isNotEmpty())
        assertTrue(dup.all("lnSpc").isNotEmpty())
        val bold = dup.all("rPr").first { it.getAttribute("b") == "1" }
        assertEquals(listOf("solidFill", "latin", "cs"), bold.children().map { it.localName })
        assertEquals("2800", bold.getAttribute("sz"))
        assertEquals(1, dup.all("fld").size)
        assertEquals(1, dup.all("br").size)
        // Its relationships don't include the original's notes.
        val dupPart = order.first { parse(out.getValue("ppt/$it")).documentElement.all("pic").isNotEmpty() }
        val dupRels = String(out.getValue("ppt/slides/_rels/" + dupPart.substringAfterLast('/') + ".rels"))
        assertFalse(dupRels.contains("notesSlide"))
        assertTrue(out.keys.any { it.startsWith("ppt/media/") })
    }

    @Test fun powerPointTypingSplitsAndMergesParagraphs() {
        val src = zip(pptxParts)
        val pkg = open(src)
        val deck = PDeck.load(pkg)
        val g = deck.slides[0].editables.single()
        val te = PTextEdit(g.txBody!!, g.text!!)
        te.edit(TextFieldValue("Hello\n slide 1"))
        assertEquals(2, te.paras.size)
        te.edit(TextFieldValue("Hello slide 1"))
        assertEquals(1, te.paras.size)
        te.edit(TextFieldValue(""))
        te.edit(TextFieldValue("New"))
        te.writeTo()
        deck.refresh(0)
        val b = ByteArrayOutputStream().also { it.write(pkg.bytes("ppt/slides/slide1.xml")!!) }.toByteArray()
        checkSlideXml(b)
        assertEquals("New", deck.slides[0].editables.single().text!!.paras.single().text)
    }
}
