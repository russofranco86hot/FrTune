package com.frtune.toolkit.pdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix as AMatrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.LayerUtility
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.pdmodel.interactive.form.*
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Geometría de una página tal como se muestra: puntos, origen abajo a la izquierda y rotación aplicada. */
class PageGeom(page: PDPage) {
    private val box: PDRectangle = page.cropBox
    private val rot = ((page.rotation % 360) + 360) % 360
    val width = if (rot % 180 == 0) box.width else box.height
    val height = if (rot % 180 == 0) box.height else box.width
    /** De coordenadas mostradas a espacio de usuario. */
    val toUser: Matrix = when (rot) {
        90 -> Matrix(0f, 1f, -1f, 0f, box.width + box.lowerLeftX, box.lowerLeftY)
        180 -> Matrix(-1f, 0f, 0f, -1f, box.width + box.lowerLeftX, box.height + box.lowerLeftY)
        270 -> Matrix(0f, -1f, 1f, 0f, box.lowerLeftX, box.height + box.lowerLeftY)
        else -> Matrix(1f, 0f, 0f, 1f, box.lowerLeftX, box.lowerLeftY)
    }

    private fun shown(x: Float, y: Float): Pair<Float, Float> {
        val u = x - box.lowerLeftX; val v = y - box.lowerLeftY
        return when (rot) { 90 -> v to box.width - u; 180 -> box.width - u to box.height - v; 270 -> box.height - v to u; else -> u to v }
    }

    /** Rectángulo de usuario a coordenadas mostradas (top > bottom, eje Y hacia arriba). */
    fun toShown(r: RectF): RectF {
        val a = shown(r.left, r.top); val b = shown(r.right, r.bottom)
        return RectF(min(a.first, b.first), min(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second))
    }
}

enum class FontKind(val label: String) { SANS("Sans"), SERIF("Serif"), MONO("Mono") }
class Style(val size: Float, val color: Int = Color.BLACK, val kind: FontKind = FontKind.SANS, val bold: Boolean = false, val italic: Boolean = false)
enum class Shape { INK, HIGHLIGHT, UNDERLINE, STRIKE, RECT, ELLIPSE, LINE, ARROW, WHITEOUT }
class FormField(val name: String, val kind: String, val value: String, val options: List<String>)
class NeedsPassword : Exception("El documento está protegido con contraseña")

object PdfOps {
    fun load(f: File, pwd: String = ""): PDDocument = try {
        PDDocument.load(f, pwd, MemoryUsageSetting.setupMixed(64L * 1024 * 1024))
    } catch (e: InvalidPasswordException) { throw NeedsPassword() }

    inline fun edit(src: File, dst: File, pwd: String = "", block: (PDDocument) -> Unit) {
        load(src, pwd).use { d -> if (d.isEncrypted) d.isAllSecurityToBeRemoved = true; block(d); d.save(dst) }
    }

    private fun cs(d: PDDocument, p: PDPage, prepend: Boolean = false) =
        PDPageContentStream(d, p, if (prepend) PDPageContentStream.AppendMode.PREPEND else PDPageContentStream.AppendMode.APPEND, true, true)

    private fun rgb(c: PDPageContentStream, color: Int) { c.setNonStrokingColor(Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f); c.setStrokingColor(Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f) }

    // ---- Fuentes ----
    private fun base14(s: Style): PDFont = when (s.kind) {
        FontKind.SANS -> if (s.bold && s.italic) PDType1Font.HELVETICA_BOLD_OBLIQUE else if (s.bold) PDType1Font.HELVETICA_BOLD else if (s.italic) PDType1Font.HELVETICA_OBLIQUE else PDType1Font.HELVETICA
        FontKind.SERIF -> if (s.bold && s.italic) PDType1Font.TIMES_BOLD_ITALIC else if (s.bold) PDType1Font.TIMES_BOLD else if (s.italic) PDType1Font.TIMES_ITALIC else PDType1Font.TIMES_ROMAN
        FontKind.MONO -> if (s.bold && s.italic) PDType1Font.COURIER_BOLD_OBLIQUE else if (s.bold) PDType1Font.COURIER_BOLD else if (s.italic) PDType1Font.COURIER_OBLIQUE else PDType1Font.COURIER
    }

    private fun encodable(f: PDFont, t: String) = runCatching { t.split('\n').forEach { f.encode(it) } }.isSuccess

    fun font(d: PDDocument, s: Style, text: String): PDFont {
        base14(s).let { if (encodable(it, text)) return it }
        // Alfabetos que no caben en WinAnsi: fuentes del sistema incrustadas
        for (n in listOf("Roboto-Regular.ttf", "NotoSans-Regular.ttf", "DroidSans.ttf", "NotoNaskhArabic-Regular.ttf", "NotoSansHebrew-Regular.ttf", "NotoSansThai-Regular.ttf", "NotoSansDevanagari-Regular.ttf")) {
            val f = File("/system/fonts/$n")
            if (f.exists()) runCatching { PDType0Font.load(d, f) }.getOrNull()?.let { if (encodable(it, text)) return it }
        }
        throw IllegalArgumentException("Hay caracteres que ninguna fuente disponible puede escribir (por ejemplo, emojis)")
    }

    private fun clean(t: String) = t.replace("\r", "").replace("\t", "    ")

    // ---- Edición de contenido (coordenadas mostradas) ----
    fun addText(d: PDDocument, page: Int, x: Float, y: Float, text: String, s: Style) {
        val p = d.getPage(page); val t = clean(text); val f = font(d, s, t)
        cs(d, p).use { c ->
            c.transform(PageGeom(p).toUser); rgb(c, s.color)
            c.beginText(); c.setFont(f, s.size); c.setLeading(s.size * 1.25f); c.newLineAtOffset(x, y)
            t.split('\n').forEachIndexed { i, l -> if (i > 0) c.newLine(); c.showText(l) }
            c.endText()
        }
    }

    /** Sustituye una línea existente. Devuelve true si se conservó la fuente original. */
    fun replaceLine(d: PDDocument, page: Int, line: TextLine, text: String, size: Float, color: Int): Boolean {
        val p = d.getPage(page); val t = clean(text); val r = line.first
        // Las líneas proceden de otra carga del documento: se localiza la fuente en ésta
        val now = ContentEditor.lines(p).firstOrNull { l -> l.runs.map { it.index } == line.runs.map { it.index } } ?: throw IllegalStateException("La página cambió: vuelve a elegir el texto")
        val orig = now.first.font
        val name = orig?.name.orEmpty().lowercase()
        val reuse = t.isNotEmpty() && orig != null && '\n' !in t && ContentEditor.canReuse(p, orig, t)
        val style = Style(size, color, if ("cour" in name || "mono" in name) FontKind.MONO else if (listOf("times", "serif", "roman", "georgia", "garamond", "cambria").any { it in name } && "sans" !in name) FontKind.SERIF else FontKind.SANS, "bold" in name || "black" in name, "italic" in name || "oblique" in name)
        val f = if (t.isEmpty()) null else if (reuse) orig!! else font(d, style, t)
        ContentEditor.remove(d, p, line.runs.map { it.index }.toSet())
        cs(d, p).use { c ->
            // Texto de OCR: lo visible es la imagen, así que hay que cubrirla
            if (line.runs.any { it.invisible }) { rgb(c, Color.WHITE); c.addRect(line.box.left, line.box.top, line.box.width(), line.box.height()); c.fill() }
            if (f != null) {
                rgb(c, color); c.beginText(); c.setFont(f, size); c.setLeading(size * 1.25f)
                c.setTextMatrix(Matrix(r.cos, r.sin, -r.sin, r.cos, r.originX, r.originY))
                t.split('\n').forEachIndexed { i, l -> if (i > 0) c.newLine(); c.showText(l) }
                c.endText()
            }
        }
        return reuse
    }

    fun addImage(d: PDDocument, page: Int, r: RectF, bmp: Bitmap) {
        val p = d.getPage(page)
        val img = if (bmp.hasAlpha()) LosslessFactory.createFromImage(d, bmp) else JPEGFactory.createFromImage(d, bmp, .9f)
        cs(d, p).use { c -> c.transform(PageGeom(p).toUser); c.drawImage(img, r.left, r.top, r.width(), r.height()) }
    }

    fun draw(d: PDDocument, page: Int, shape: Shape, pts: List<List<Pair<Float, Float>>>, color: Int, width: Float) {
        val p = d.getPage(page)
        cs(d, p).use { c ->
            c.transform(PageGeom(p).toUser); rgb(c, if (shape == Shape.WHITEOUT) Color.WHITE else color)
            c.setLineWidth(width); c.setLineCapStyle(1); c.setLineJoinStyle(1)
            if (shape == Shape.HIGHLIGHT) c.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = .45f; setBlendMode(BlendMode.MULTIPLY) })
            for (s in pts) {
                if (s.isEmpty()) continue
                val (ax, ay) = s.first(); val (bx, by) = s.last()
                val x = min(ax, bx); val y = min(ay, by); val w = Math.abs(ax - bx); val h = Math.abs(ay - by)
                when (shape) {
                    Shape.INK -> { c.moveTo(ax, ay); if (s.size == 1) c.lineTo(ax + .01f, ay) else s.drop(1).forEach { c.lineTo(it.first, it.second) }; c.stroke() }
                    Shape.HIGHLIGHT, Shape.WHITEOUT -> { c.addRect(x, y, w, h); c.fill() }
                    Shape.UNDERLINE -> { c.moveTo(x, y); c.lineTo(x + w, y); c.stroke() }
                    Shape.STRIKE -> { c.moveTo(x, y + h / 2); c.lineTo(x + w, y + h / 2); c.stroke() }
                    Shape.RECT -> { c.addRect(x, y, w, h); c.stroke() }
                    Shape.LINE, Shape.ARROW -> {
                        c.moveTo(ax, ay); c.lineTo(bx, by)
                        if (shape == Shape.ARROW) { val a = Math.atan2((by - ay).toDouble(), (bx - ax).toDouble()); val l = 6 + width * 3; for (o in listOf(2.6, -2.6)) { c.moveTo(bx, by); c.lineTo(bx + (l * cos(a + o)).toFloat(), by + (l * sin(a + o)).toFloat()) } }
                        c.stroke()
                    }
                    Shape.ELLIPSE -> {
                        val k = .5523f; val rx = w / 2; val ry = h / 2; val cx = x + rx; val cy = y + ry
                        c.moveTo(cx + rx, cy); c.curveTo(cx + rx, cy + k * ry, cx + k * rx, cy + ry, cx, cy + ry); c.curveTo(cx - k * rx, cy + ry, cx - rx, cy + k * ry, cx - rx, cy)
                        c.curveTo(cx - rx, cy - k * ry, cx - k * rx, cy - ry, cx, cy - ry); c.curveTo(cx + k * rx, cy - ry, cx + rx, cy - k * ry, cx + rx, cy); c.closePath(); c.stroke()
                    }
                }
            }
        }
    }

    /** Censura irreversible: la página se convierte en imagen, sin texto debajo. */
    fun redact(d: PDDocument, page: Int, render: Bitmap, areas: List<RectF>) {
        val p = d.getPage(page); val g = PageGeom(p); val k = render.width / g.width
        val cv = Canvas(render); val pt = Paint().apply { color = Color.BLACK }
        areas.forEach { cv.drawRect(it.left * k, render.height - it.bottom * k, it.right * k, render.height - it.top * k, pt) }
        val box = PDRectangle(g.width, g.height)
        p.resources = PDResources(); p.rotation = 0; p.mediaBox = box; p.cropBox = box; p.annotations = emptyList()
        listOf("Thumb", "StructParents", "Metadata", "PieceInfo", "BleedBox", "TrimBox", "ArtBox").forEach { p.cosObject.removeItem(COSName.getPDFName(it)) }
        // El árbol de estructura puede contener copias del texto
        listOf("StructTreeRoot", "MarkInfo").forEach { d.documentCatalog.cosObject.removeItem(COSName.getPDFName(it)) }
        val img = JPEGFactory.createFromImage(d, opaque(render), .88f)
        PDPageContentStream(d, p, PDPageContentStream.AppendMode.OVERWRITE, true).use { it.drawImage(img, 0f, 0f, g.width, g.height) }
    }

    // ---- Páginas ----
    fun delete(d: PDDocument, pages: Set<Int>) { require(pages.size < d.numberOfPages) { "Debe quedar al menos una página" }; pages.sortedDescending().forEach { d.removePage(it) } }
    fun rotate(d: PDDocument, pages: Set<Int>, deg: Int) = pages.forEach { val p = d.getPage(it); p.rotation = ((p.rotation + deg) % 360 + 360) % 360 }

    fun reorder(d: PDDocument, order: List<Int>) {
        val pages = d.pages.toList()
        require(order.sorted() == pages.indices.toList())
        // Los atributos heredados se fijan antes de sacar la página de su árbol
        pages.forEach { pin(it) }
        repeat(pages.size) { d.removePage(0) }
        order.forEach { d.addPage(pages[it]) }
    }

    private fun pin(p: PDPage) { val r = p.resources; val m = p.mediaBox; val c = p.cropBox; val o = p.rotation; p.resources = r; p.mediaBox = m; p.cropBox = c; p.rotation = o }

    fun move(d: PDDocument, pages: Set<Int>, to: Int) {
        val rest = (0 until d.numberOfPages).filter { it !in pages }
        val at = to.coerceIn(0, rest.size)
        reorder(d, rest.take(at) + pages.sorted() + rest.drop(at))
    }

    fun insertBlank(d: PDDocument, at: Int) {
        val ref = d.getPage(at.coerceIn(0, d.numberOfPages - 1)); val g = PageGeom(ref)
        insert(d, at, PDPage(PDRectangle(g.width, g.height)))
    }

    private fun insert(d: PDDocument, at: Int, p: PDPage) { if (at >= d.numberOfPages) d.addPage(p) else d.pages.insertBefore(p, d.getPage(at)) }

    fun duplicate(d: PDDocument, page: Int) {
        val s = d.getPage(page); val n = PDPage(); n.mediaBox = s.mediaBox; n.cropBox = s.cropBox; n.rotation = s.rotation; n.resources = s.resources
        // Copia del contenido: editar una página no debe alterar la otra
        val st = com.tom_roush.pdfbox.pdmodel.common.PDStream(d, s.contents ?: ByteArray(0).inputStream(), COSName.FLATE_DECODE)
        n.setContents(st); insert(d, page + 1, n)
    }

    fun insertPdf(d: PDDocument, other: File, at: Int, pwd: String = "") {
        val n = d.numberOfPages; var added = 0
        load(other, pwd).use { o -> if (o.isEncrypted) o.isAllSecurityToBeRemoved = true; added = o.numberOfPages; PDFMergerUtility().appendDocument(d, o) }
        val all = (0 until n + added).toList()
        if (at < n) reorder(d, all.take(at) + all.drop(n) + all.subList(at, n))
    }

    fun extract(src: File, dst: File, pages: List<Int>) = load(src).use { s ->
        PDDocument().use { o -> pages.forEach { val p = o.importPage(s.getPage(it)); p.resources = s.getPage(it).resources }; o.save(dst) }
    }

    fun merge(files: List<File>, dst: File) {
        PDDocument().use { d ->
            val m = PDFMergerUtility(); val open = ArrayList<PDDocument>()
            try { files.forEach { val o = load(it); if (o.isEncrypted) o.isAllSecurityToBeRemoved = true; open += o; m.appendDocument(d, o) }; d.save(dst) } finally { open.forEach { runCatching { it.close() } } }
        }
    }

    /** "1-3, 5, 8-" → índices desde cero. */
    fun parseRanges(s: String, total: Int): List<List<Int>> = s.split(',', ';').filter { it.isNotBlank() }.map { part ->
        val m = Regex("""^\s*(\d+)\s*(-\s*(\d*))?\s*$""").find(part) ?: throw IllegalArgumentException("Rango no válido: $part")
        val a = m.groupValues[1].toInt(); val b = if (m.groupValues[2].isEmpty()) a else m.groupValues[3].toIntOrNull() ?: total
        require(a in 1..total && b in a..total) { "Rango fuera del documento: ${part.trim()}" }
        (a - 1 until b).toList()
    }.also { require(it.isNotEmpty()) { "Escribe al menos un rango" } }

    fun split(src: File, zip: File, parts: List<List<Int>>) = ZipOutputStream(zip.outputStream().buffered()).use { z ->
        val tmp = File(zip.path + ".tmp")
        try { parts.forEachIndexed { i, p -> extract(src, tmp, p); z.putNextEntry(ZipEntry("parte_%02d_p%d-%d.pdf".format(i + 1, p.first() + 1, p.last() + 1))); tmp.inputStream().use { it.copyTo(z) }; z.closeEntry() } } finally { tmp.delete() }
    }

    fun crop(d: PDDocument, pages: Set<Int>, pct: Float) = pages.forEach { val p = d.getPage(it); val b = p.cropBox; val dx = b.width * pct / 100; val dy = b.height * pct / 100; p.cropBox = PDRectangle(b.lowerLeftX + dx, b.lowerLeftY + dy, b.width - 2 * dx, b.height - 2 * dy) }

    /** Sin canal alfa: JPEGFactory añadiría una máscara inútil que duplica el peso. La transparencia pasa a blanco. */
    private fun opaque(b: Bitmap): Bitmap {
        if (!b.hasAlpha()) return b
        val o = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        Canvas(o).apply { drawColor(Color.WHITE); drawBitmap(b, 0f, 0f, null) }
        return o.apply { setHasAlpha(false) }
    }

    // ---- Documento completo ----
    fun watermark(d: PDDocument, text: String, size: Float, opacity: Float, color: Int) {
        val s = Style(size, color, bold = true); val f = font(d, s, text)
        for (p in d.pages) {
            val g = PageGeom(p); val w = f.getStringWidth(text) / 1000 * size; val a = Math.atan2(g.height.toDouble(), g.width.toDouble())
            cs(d, p).use { c ->
                c.transform(g.toUser); c.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = opacity }); rgb(c, color)
                c.beginText(); c.setFont(f, size)
                val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
                c.setTextMatrix(Matrix(ca, sa, -sa, ca, g.width / 2 - w / 2 * ca + size / 3 * sa, g.height / 2 - w / 2 * sa - size / 3 * ca)); c.showText(text); c.endText()
            }
        }
    }

    /** Admite {n} (página) y {t} (total). */
    fun numbers(d: PDDocument, pattern: String, top: Boolean, align: Int, size: Float) {
        val t = d.numberOfPages
        d.pages.forEachIndexed { i, p ->
            val s = pattern.replace("{n}", "${i + 1}").replace("{t}", "$t"); val f = font(d, Style(size), s); val g = PageGeom(p); val w = f.getStringWidth(s) / 1000 * size
            cs(d, p).use { c -> c.transform(g.toUser); rgb(c, Color.BLACK); c.beginText(); c.setFont(f, size); c.newLineAtOffset(when (align) { 0 -> 36f; 1 -> (g.width - w) / 2; else -> g.width - 36 - w }, if (top) g.height - 30 else 24f); c.showText(s); c.endText() }
        }
    }

    fun protect(src: File, dst: File, open: String, owner: String, print: Boolean, copy: Boolean, modify: Boolean) = load(src).use { d ->
        val ap = AccessPermission().apply { setCanPrint(print); setCanExtractContent(copy); setCanModify(modify); setCanModifyAnnotations(modify); setCanAssembleDocument(modify) }
        d.protect(StandardProtectionPolicy(owner.ifEmpty { open }, open, ap).apply { encryptionKeyLength = 256 }); d.save(dst)
    }

    /** Recomprime las imágenes grandes como JPEG. Devuelve cuántas se redujeron. */
    fun compress(d: PDDocument, quality: Float, maxSide: Int): Int {
        val done = HashMap<Any, PDImageXObject?>(); var n = 0
        fun walk(r: PDResources?, depth: Int) {
            if (r == null || depth > 4) return
            for (k in r.xObjectNames.toList()) {
                val x = runCatching { r.getXObject(k) }.getOrNull() ?: continue
                if (x is PDFormXObject) { walk(x.resources, depth + 1); continue }
                if (x !is PDImageXObject || x.bitsPerComponent == 1 || x.isStencil || x.cosObject.containsKey(COSName.SMASK) || x.cosObject.containsKey(COSName.MASK)) continue
                val key = x.cosObject
                if (key !in done) done[key] = runCatching {
                    val b = opaque(x.image); val f = min(1f, maxSide.toFloat() / maxOf(b.width, b.height))
                    val s = if (f < 1) Bitmap.createScaledBitmap(b, (b.width * f).roundToInt().coerceAtLeast(1), (b.height * f).roundToInt().coerceAtLeast(1), true).apply { setHasAlpha(false) } else b
                    val j = JPEGFactory.createFromImage(d, s, quality); if (s !== b) s.recycle(); b.recycle()
                    j.takeIf { it.cosObject.length < x.cosObject.length }?.also { n++ }
                }.onFailure { android.util.Log.w("FrTune", "Imagen no recomprimida", it) }.getOrNull()
                done[key]?.let { r.put(k, it) }
            }
        }
        d.pages.forEach { walk(it.resources, 0) }
        return n
    }

    fun text(d: PDDocument): String = PDFTextStripper().apply { sortByPosition = true }.getText(d)

    fun imagesToPdf(imgs: List<() -> Bitmap>, dst: File, a4: Boolean, margin: Float) = PDDocument().use { d ->
        imgs.forEach { load ->
            val b = load()
            val size = if (a4) (if (b.width > b.height) PDRectangle(PDRectangle.A4.height, PDRectangle.A4.width) else PDRectangle.A4) else PDRectangle(b.width * .36f + 2 * margin, b.height * .36f + 2 * margin)
            val p = PDPage(size); d.addPage(p)
            val k = min((size.width - 2 * margin) / b.width, (size.height - 2 * margin) / b.height); val w = b.width * k; val h = b.height * k
            val x = JPEGFactory.createFromImage(d, opaque(b), .88f)
            PDPageContentStream(d, p).use { it.drawImage(x, (size.width - w) / 2, (size.height - h) / 2, w, h) }
            b.recycle()
        }
        d.save(dst)
    }

    fun textToPdf(text: String, dst: File, s: Style) = PDDocument().use { d ->
        val t = clean(text); val f = font(d, s, t); val m = 56f; val box = PDRectangle.A4; val maxW = box.width - 2 * m; val lead = s.size * 1.35f
        fun w(x: String) = f.getStringWidth(x) / 1000 * s.size
        val lines = ArrayList<String>()
        for (par in t.split('\n')) {
            var cur = ""
            for (word0 in par.split(' ')) {
                var word = word0
                if (cur.isNotEmpty() && w("$cur $word") <= maxW) { cur += " $word"; continue }
                if (cur.isNotEmpty()) lines += cur
                while (w(word) > maxW) { var n = word.length; while (n > 1 && w(word.take(n)) > maxW) n--; lines += word.take(n); word = word.drop(n) }
                cur = word
            }
            lines += cur
        }
        lines.chunked(((box.height - 2 * m) / lead).toInt()).forEach { pl ->
            val p = PDPage(box); d.addPage(p)
            PDPageContentStream(d, p).use { c -> rgb(c, s.color); c.beginText(); c.setFont(f, s.size); c.setLeading(lead); c.newLineAtOffset(m, box.height - m - s.size); pl.forEach { c.showText(it); c.newLine() }; c.endText() }
        }
        d.save(dst)
    }

    // ---- Formularios ----
    fun fields(d: PDDocument): List<FormField> = d.documentCatalog.acroForm?.fieldTree?.mapNotNull { f ->
        when (f) {
            is PDTextField -> FormField(f.fullyQualifiedName, "text", f.value ?: "", emptyList())
            is PDCheckBox -> FormField(f.fullyQualifiedName, "check", if (f.isChecked) "1" else "0", emptyList())
            is PDRadioButton -> FormField(f.fullyQualifiedName, "choice", f.value ?: "", f.onValues.toList())
            is PDChoice -> FormField(f.fullyQualifiedName, "choice", f.value?.firstOrNull() ?: "", f.optionsExportValues.ifEmpty { f.options })
            else -> null
        }
    } ?: emptyList()

    fun fill(d: PDDocument, v: Map<String, String>, flatten: Boolean) {
        val form = d.documentCatalog.acroForm ?: return
        for ((n, x) in v) when (val f = form.getField(n)) {
            is PDCheckBox -> if (x == "1") f.check() else f.unCheck()
            is PDRadioButton -> if (x.isNotEmpty()) f.setValue(x)
            is PDChoice -> if (x.isNotEmpty()) f.setValue(x)
            is PDTextField -> f.setValue(x)
            else -> Unit
        }
        if (flatten) form.flatten()
    }

    // ---- OCR ----
    fun recognize(b: Bitmap): com.google.mlkit.vision.text.Text {
        val r = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try { Tasks.await(r.process(InputImage.fromBitmap(b, 0))) } finally { r.close() }
    }

    /** Añade texto invisible sobre la imagen para poder buscar, copiar y editar. */
    fun ocrLayer(d: PDDocument, page: Int, bmp: Bitmap): String {
        val t = recognize(bmp); val p = d.getPage(page); val g = PageGeom(p); val k = g.width / bmp.width
        cs(d, p).use { c ->
            c.transform(g.toUser); c.beginText(); c.setRenderingMode(RenderingMode.NEITHER)
            for (l in t.textBlocks.flatMap { it.lines }) {
                val b = l.boundingBox ?: continue
                val s = l.text.filter { ch -> encodable(PDType1Font.HELVETICA, ch.toString()) }
                val size = b.height() * k * .8f
                val w = PDType1Font.HELVETICA.getStringWidth(s) / 1000 * size
                if (s.isBlank() || w <= 0) continue
                c.setFont(PDType1Font.HELVETICA, size); c.setHorizontalScaling(b.width() * k / w * 100)
                c.setTextMatrix(Matrix(1f, 0f, 0f, 1f, b.left * k, g.height - b.bottom * k + size * .22f)); c.showText(s)
            }
            c.endText()
        }
        return t.text
    }

    fun decode(open: () -> InputStream, max: Int = 2600): Bitmap {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, o) }
        require(o.outWidth > 0) { "La imagen no se puede leer" }
        var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= max) s *= 2
        val b = open().use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) } ?: throw IllegalArgumentException("La imagen no se puede leer")
        val r = runCatching { open().use { android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) } }.getOrDefault(1)
        val deg = when (r) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> return b }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, AMatrix().apply { postRotate(deg) }, true)
    }
}

/** Visor nativo; PdfRenderer sólo permite una página abierta a la vez. */
class PdfPages(f: File) : AutoCloseable {
    private val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    private val r = try { PdfRenderer(fd) } catch (e: Exception) { fd.close(); throw e }
    private var closed = false
    val count = r.pageCount

    @Synchronized fun render(i: Int, width: Int): Bitmap? {
        if (closed || i !in 0 until count) return null
        return r.openPage(i).use { p ->
            var w = width; var h = (width.toFloat() * p.height / p.width).roundToInt().coerceAtLeast(1)
            if (h > 4096) { w = (w * 4096f / h).roundToInt().coerceAtLeast(1); h = 4096 }
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE); p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
        }
    }

    /** Render a una resolución concreta en ppp. */
    @Synchronized fun renderDpi(i: Int, dpi: Int): Bitmap = render(i, r.openPage(i).use { (it.width * dpi / 72f).roundToInt() }.coerceIn(200, 4096)) ?: throw IllegalStateException("Página no disponible")
    @Synchronized override fun close() { if (!closed) { closed = true; r.close(); fd.close() } }
}
