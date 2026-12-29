package com.frtune.toolkit

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import com.frtune.toolkit.pdf.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var a: File
    private fun f(n: String) = File(tmp.root, n)

    private fun make(out: File, pages: Int, rot: Int = 0) = PDDocument().use { d ->
        for (i in 1..pages) {
            val p = PDPage(PDRectangle(400f, 600f)); p.rotation = rot; d.addPage(p)
            PDPageContentStream(d, p).use { c ->
                c.beginText(); c.setFont(PDType1Font.HELVETICA, 14f); c.newLineAtOffset(50f, 500f); c.showText("Pagina $i"); c.newLineAtOffset(0f, -30f); c.showText("Importe secreto 1234"); c.newLineAtOffset(0f, -30f); c.showText("Texto final"); c.endText()
            }
        }
        d.save(out)
    }

    @Before fun setUp() { org.robolectric.shadows.ShadowLog.stream = System.out; a = f("a.pdf"); make(a, 4) }
    private fun text(x: File) = PdfOps.load(x).use { PdfOps.text(it) }
    private fun order(x: File) = Regex("Pagina (\\d+)").findAll(text(x)).map { it.groupValues[1].toInt() }.toList()

    @Test fun editTextRemovesOriginal() {
        val o = f("o.pdf")
        PdfOps.edit(a, o) { d ->
            val l = ContentEditor.lines(d.getPage(0)); assertEquals(listOf("Pagina 1", "Importe secreto 1234", "Texto final"), l.map { it.text })
            assertEquals(14f, l[1].first.size, .1f)
            PdfOps.replaceLine(d, 0, l[1], "Importe 99 €, año", 14f, Color.BLACK)
        }
        val t = PdfOps.load(o).use { d -> ContentEditor.lines(d.getPage(0)).map { it.text } }
        assertTrue(t.toString(), "Importe 99 €, año" in t); assertFalse(t.any { "secreto" in it }); assertTrue("Texto final" in t)
        PdfOps.load(o).use { d -> val x = ContentEditor.lines(d.getPage(0)); val fin = x.first { it.text == "Texto final" }; assertEquals(440f, fin.first.originY, .5f); assertEquals(50f, fin.first.originX, .5f); assertEquals(470f, x.first { "99" in it.text }.first.originY, .5f) }
    }

    /** Al quitar un tramo, los siguientes de la misma línea no deben moverse, aunque haya espaciado y TJ. */
    @Test fun removingRunKeepsFollowingInPlace() {
        val s = f("s.pdf")
        PDDocument().use { d -> val p = PDPage(); d.addPage(p)
            PDPageContentStream(d, p).use { c -> c.beginText(); c.setFont(PDType1Font.TIMES_ROMAN, 12f); c.setCharacterSpacing(1.5f); c.setHorizontalScaling(80f); c.newLineAtOffset(40f, 700f); c.showText("AAA "); c.showTextWithPositioning(arrayOf("BB", -300f, "BB ")); c.showText("CCC"); c.endText() }; d.save(s) }
        PdfOps.load(s).use { d -> val p = d.getPage(0); val r = ContentEditor.lines(p).flatMap { it.runs }; assertEquals(3, r.size); val x = r[2].originX
            ContentEditor.remove(d, p, setOf(1)); val n = ContentEditor.lines(p).flatMap { it.runs }; assertEquals(2, n.size); assertEquals("CCC", n[1].text.toString()); assertEquals(x, n[1].originX, .05f) }
    }

    @Test fun deleteEntireLine() { val o = f("o.pdf"); PdfOps.edit(a, o) { d -> PdfOps.replaceLine(d, 0, ContentEditor.lines(d.getPage(0))[1], "", 14f, 0) }; assertEquals(3, Regex("secreto").findAll(text(o)).count()) }

    @Test fun pageOperations() {
        val o = f("o.pdf")
        PdfOps.edit(a, o) { PdfOps.move(it, setOf(3), 0) }; assertEquals(listOf(4, 1, 2, 3), order(o))
        PdfOps.edit(a, o) { PdfOps.delete(it, setOf(0, 2)) }; assertEquals(listOf(2, 4), order(o))
        PdfOps.edit(a, o) { PdfOps.duplicate(it, 1) }; assertEquals(listOf(1, 2, 2, 3, 4), order(o))
        PdfOps.edit(a, o) { PdfOps.insertBlank(it, 2) }; PdfOps.load(o).use { assertEquals(5, it.numberOfPages); assertNull(it.getPage(2).contents?.readBytes()?.takeIf { b -> b.isNotEmpty() }) }
        val b = f("b.pdf"); make(b, 2); PdfOps.edit(a, o) { PdfOps.insertPdf(it, b, 1) }; assertEquals(listOf(1, 1, 2, 2, 3, 4), order(o))
        PdfOps.merge(listOf(a, b), o); assertEquals(listOf(1, 2, 3, 4, 1, 2), order(o))
        PdfOps.extract(a, o, listOf(2, 0)); assertEquals(listOf(3, 1), order(o))
        PdfOps.split(a, f("z.zip"), PdfOps.parseRanges("1-3, 4", 4)); ZipFile(f("z.zip")).use { assertEquals(2, it.size()) }
        assertThrows(IllegalArgumentException::class.java) { PdfOps.edit(a, o) { PdfOps.delete(it, setOf(0, 1, 2, 3)) } }
    }

    @Test fun ranges() { assertEquals(listOf(listOf(0, 1), listOf(4), listOf(6, 7)), PdfOps.parseRanges("1-2,5, 7-", 8)); assertThrows(IllegalArgumentException::class.java) { PdfOps.parseRanges("3-9", 8) }; assertThrows(IllegalArgumentException::class.java) { PdfOps.parseRanges("x", 8) } }

    /** En páginas giradas, lo añadido debe quedar donde el usuario lo ve. */
    @Test fun addTextOnRotatedPages() {
        for (r in listOf(0, 90, 180, 270)) { val s = f("r$r.pdf"); val o = f("ro$r.pdf"); make(s, 1, r)
            PdfOps.edit(s, o) { PdfOps.addText(it, 0, 30f, 40f, "NUEVO", Style(10f)) }
            PdfOps.load(o).use { d -> val p = d.getPage(0); val g = PageGeom(p); assertEquals(if (r % 180 == 0) 400f else 600f, g.width, .1f); val b = g.toShown(ContentEditor.lines(p).first { it.text == "NUEVO" }.box); assertEquals("rot $r", 30f, b.left, 1f); assertEquals(40f - 2.2f, b.top, 1f); assertTrue(b.width() > b.height()) } }
    }

    @Test fun protectAndOpen() {
        val o = f("p.pdf"); PdfOps.protect(a, o, "clave", "", true, false, false)
        assertThrows(NeedsPassword::class.java) { PdfOps.load(o) }
        val u = f("u.pdf"); PdfOps.edit(o, u, "clave") { }; assertEquals(listOf(1, 2, 3, 4), order(u))
    }

    @Test fun redactRemovesText() {
        val o = f("x.pdf"); val b = Bitmap.createBitmap(800, 1200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        PdfOps.edit(a, o) { PdfOps.redact(it, 0, b, listOf(RectF(40f, 460f, 250f, 485f))) }; assertEquals(3, Regex("secreto").findAll(text(o)).count())
        PdfOps.load(o).use { assertEquals(0, ContentEditor.lines(it.getPage(0)).size) }; assertEquals(Color.BLACK, b.getPixel(200, 1200 - 940))
    }

    @Test fun digitalSignatureVerifies() {
        val o = f("s.pdf"); val id = Signer.create("Ana Pérez"); Signer.sign(a, o, id, "Conforme"); val raw = o.readBytes()
        PdfOps.load(o).use { d -> val s = d.signatureDictionaries.single(); assertEquals("Conforme", s.reason)
            val c = CMSSignedData(CMSProcessableByteArray(s.getSignedContent(raw)), s.getContents(raw)); assertTrue(c.signerInfos.signers.single().verify(JcaSimpleSignerInfoVerifierBuilder().build(id.chain[0]))) }
        Signer.save(id); assertEquals("Ana Pérez", Signer.saved()!!.name)
    }

    @Test fun documentTools() {
        val o = f("w.pdf")
        PdfOps.edit(a, o) { PdfOps.watermark(it, "COPIA", 60f, .2f, Color.RED); PdfOps.numbers(it, "{n} de {t}", false, 1, 10f) }; val t = text(o); assertTrue("3 de 4" in t)
        PdfOps.textToPdf("Ñandú áéí ¿qué?\n" + "palabra ".repeat(3000), o, Style(12f)); PdfOps.load(o).use { assertTrue(it.numberOfPages > 3); assertTrue("Ñandú áéí ¿qué?" in PdfOps.text(it)) }
        val img = f("i.pdf"); PdfOps.imagesToPdf(List(2) { { noise(1800, 1200) } }, img, true, 20f); PdfOps.load(img).use { assertEquals(2, it.numberOfPages); assertTrue(it.getPage(0).mediaBox.width > it.getPage(0).mediaBox.height) }
        val z = f("c.pdf"); var n = 0; PdfOps.edit(img, z) { n = PdfOps.compress(it, .4f, 600) }; assertEquals(2, n); assertTrue("${z.length()} < ${img.length()}", z.length() < img.length() / 3)
    }

    private fun noise(w: Int, h: Int): Bitmap { val r = java.util.Random(1); val p = IntArray(w * h) { 0xFF000000.toInt() or r.nextInt(0xFFFFFF) }; return Bitmap.createBitmap(p, w, h, Bitmap.Config.ARGB_8888) }
}
