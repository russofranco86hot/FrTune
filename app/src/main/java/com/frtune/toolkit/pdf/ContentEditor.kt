package com.frtune.toolkit.pdf

import android.graphics.RectF
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.util.Vector
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.hypot

/** Texto dibujado por un operador Tj/TJ. Coordenadas en el espacio de usuario de la página. */
class TextRun(val index: Int, val font: PDFont?) {
    val text = StringBuilder()
    var box: RectF? = null
    var originX = 0f; var originY = 0f
    var endX = 0f; var endY = 0f
    var size = 0f
    var cos = 1f; var sin = 0f
    var color = 0
    var invisible = false
}

class TextLine(val runs: List<TextRun>, val text: String, val box: RectF) {
    val first get() = runs.first()
}

/**
 * Recorre la página identificando cada operador de texto de primer nivel y, en modo escritura,
 * vuelve a emitir el contenido omitiendo los indicados. El hueco se compensa para no mover el resto.
 */
private class Walker(private val remove: Set<Int>, private val out: ContentStreamWriter?) : PDFTextStripper() {
    val runs = ArrayList<TextRun>()
    val seen = HashMap<PDFont, MutableSet<String>>()
    private var level = 0
    private var current: TextRun? = null

    init { startPage = 0 /* se invoca processPage directamente, sin numerar páginas */ }

    override fun processOperator(op: Operator, operands: MutableList<COSBase>) {
        if (level > 0) { super.processOperator(op, operands); return }
        val show = op.name in SHOW
        val args = operands.toList()
        val before = if (show) textMatrix?.clone() else null
        if (show) current = TextRun(runs.size, graphicsState.textState.font)
        level++
        try { super.processOperator(op, operands) } finally { level-- }
        val run = current
        current = null
        if (show && run != null) {
            runs += run
            if (out != null && run.index in remove && before != null) { emitGap(op.name, args, before); return }
        }
        if (out != null) { args.forEach { out.writeToken(it) }; out.writeToken(op) }
    }

    private fun emitGap(name: String, args: List<COSBase>, before: Matrix) {
        val w = out!!
        if (name == "\"") { w.writeToken(args[0]); w.writeToken(Operator.getOperator("Tw")); w.writeToken(args[1]); w.writeToken(Operator.getOperator("Tc")) }
        // Con ' y " el avance de línea ocurre antes de dibujar: la referencia es el inicio de la línea nueva
        if (name == "'" || name == "\"") { w.writeToken(Operator.getOperator("T*")); return }
        val after = textMatrix ?: return
        val a = before.scaleXRaw; val b = before.shearYRaw
        val tx = if (abs(a) >= abs(b)) (after.translateX - before.translateX) / a else (after.translateY - before.translateY) / b
        val ts = graphicsState.textState
        val den = ts.fontSize * ts.horizontalScaling / 100f
        if (den == 0f || !tx.isFinite()) return
        w.writeToken(COSArray().apply { add(COSFloat(-tx * 1000f / den)) }); w.writeToken(Operator.getOperator("TJ"))
    }

    private val Matrix.scaleXRaw get() = getValue(0, 0)
    private val Matrix.shearYRaw get() = getValue(0, 1)

    override fun showGlyph(m: Matrix, font: PDFont, code: Int, unicode: String?, displacement: Vector) {
        super.showGlyph(m, font, code, unicode, displacement)
        val r = current ?: return
        val u = unicode ?: font.toUnicode(code) ?: ""
        if (u.isNotEmpty()) seen.getOrPut(font) { HashSet() } += u
        val w = displacement.x
        val pts = arrayOf(m.transformPoint(0f, -.22f), m.transformPoint(w, -.22f), m.transformPoint(0f, .78f), m.transformPoint(w, .78f))
        val b = RectF(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
        val o = m.transformPoint(0f, 0f); val e = m.transformPoint(w, 0f)
        if (r.box == null) {
            r.originX = o.x; r.originY = o.y; r.box = b
            r.size = hypot(m.getValue(1, 0), m.getValue(1, 1))
            val h = hypot(m.getValue(0, 0), m.getValue(0, 1)).coerceAtLeast(1e-6f)
            r.cos = m.getValue(0, 0) / h; r.sin = m.getValue(0, 1) / h
            r.color = runCatching { graphicsState.nonStrokingColor.toRGB() }.getOrDefault(0)
            r.invisible = graphicsState.textState.renderingMode == RenderingMode.NEITHER
        } else r.box!!.union(b)
        r.endX = e.x; r.endY = e.y
        r.text.append(u)
    }

    override fun writePage() { /* sólo interesa el recorrido */ }

    private companion object { val SHOW = setOf("Tj", "TJ", "'", "\"") }
}

object ContentEditor {
    private fun walk(page: PDPage, remove: Set<Int>, out: ContentStreamWriter?) = Walker(remove, out).also { it.processPage(page) }

    /** Agrupa en líneas los tramos contiguos con la misma línea base. */
    fun lines(page: PDPage): List<TextLine> {
        val runs = walk(page, emptySet(), null).runs.filter { it.box != null && it.text.isNotBlank() }
        val out = ArrayList<MutableList<TextRun>>()
        for (r in runs) {
            val target = out.lastOrNull()?.takeIf { l ->
                val p = l.last()
                val dx = r.originX - p.endX; val dy = r.originY - p.endY
                val along = dx * p.cos + dy * p.sin; val across = -dx * p.sin + dy * p.cos
                abs(across) < p.size * .25f && along > -p.size * .5f && along < p.size * 1.5f && abs(p.cos - r.cos) < .02f && abs(p.sin - r.sin) < .02f
            }
            if (target != null) target += r else out += mutableListOf(r)
        }
        return out.map { l ->
            val sb = StringBuilder(l[0].text)
            for (i in 1 until l.size) {
                val gap = hypot(l[i].originX - l[i - 1].endX, l[i].originY - l[i - 1].endY)
                if (gap > l[i].size * .15f && !sb.endsWith(" ") && !l[i].text.startsWith(" ")) sb.append(' ')
                sb.append(l[i].text)
            }
            TextLine(l, sb.toString().trimEnd(), RectF(l[0].box!!).apply { l.forEach { union(it.box!!) } })
        }
    }

    /** Elimina del contenido los operadores de texto indicados. */
    fun remove(doc: PDDocument, page: PDPage, runs: Set<Int>) {
        val s = PDStream(doc)
        val os: OutputStream = s.createOutputStream(COSName.FLATE_DECODE)
        os.use { walk(page, runs, ContentStreamWriter(it)) }
        page.setContents(s)
    }

    /** ¿Puede escribirse el texto con la fuente original? Los subconjuntos incrustados sólo traen los glifos ya usados. */
    fun canReuse(page: PDPage, font: PDFont, text: String): Boolean {
        val seen = walk(page, emptySet(), null).seen.entries.firstOrNull { it.key.cosObject === font.cosObject }?.value ?: return false
        return text.all { ch ->
            val s = ch.toString()
            s in seen && runCatching { val b = font.encode(s); font.toUnicode(font.readCode(b.inputStream())) == s }.getOrDefault(false)
        }
    }
}
