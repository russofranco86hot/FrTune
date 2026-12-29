package com.frtune.toolkit.qr

import android.graphics.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import kotlin.math.max

enum class Dot(val label: String) { SQUARE("Cuadrado"), ROUND("Redondeado"), CIRCLE("Punto"), DIAMOND("Rombo"), LIQUID("Fluido"), STAR("Estrella"), VBAR("Barras"), HEART("Corazón") }
enum class Eye(val label: String) { SQUARE("Cuadrado"), ROUND("Redondeado"), CIRCLE("Círculo"), LEAF("Hoja") }
enum class Fill(val label: String) { SOLID("Liso"), LINEAR("Diagonal"), VERTICAL("Vertical"), RADIAL("Radial") }

data class QrStyle(
    val dot: Dot = Dot.SQUARE, val eye: Eye = Eye.SQUARE, val fill: Fill = Fill.SOLID, val fg: Int = Color.BLACK, val fg2: Int = Color.BLACK, val eyeColor: Int? = null, val bg: Int = Color.WHITE,
    val image: Bitmap? = null, val veil: Float = .35f, val logo: Bitmap? = null, val label: String = "", val name: String = "Clásico",
)

private fun c(l: Long) = l.toInt()
val TEMPLATES = listOf(
    QrStyle(),
    QrStyle(Dot.LIQUID, Eye.ROUND, Fill.LINEAR, c(0xFFD81B60), c(0xFFE65100), name = "Fuego"),
    QrStyle(Dot.CIRCLE, Eye.CIRCLE, Fill.LINEAR, c(0xFF0D47A1), c(0xFF00838F), name = "Océano"),
    QrStyle(Dot.ROUND, Eye.LEAF, Fill.VERTICAL, c(0xFF1B5E20), c(0xFF558B2F), bg = c(0xFFF4FAEE), name = "Bosque"),
    QrStyle(Dot.DIAMOND, Eye.SQUARE, Fill.RADIAL, c(0xFF7B1FA2), c(0xFF311B92), name = "Amatista"),
    QrStyle(Dot.VBAR, Eye.ROUND, Fill.SOLID, c(0xFF1F2937), eyeColor = c(0xFFDC2626), name = "Barras"),
    QrStyle(Dot.HEART, Eye.ROUND, Fill.LINEAR, c(0xFFC2185B), c(0xFF880E4F), bg = c(0xFFFFF1F5), name = "Corazones"),
    QrStyle(Dot.STAR, Eye.CIRCLE, Fill.SOLID, c(0xFF1A237E), eyeColor = c(0xFFB45309), bg = c(0xFFFFFBEB), name = "Estrellas"),
    QrStyle(Dot.LIQUID, Eye.CIRCLE, Fill.LINEAR, c(0xFF833AB4), c(0xFFC13584), eyeColor = c(0xFF5B2A86), name = "Social"),
    QrStyle(Dot.ROUND, Eye.ROUND, Fill.SOLID, c(0xFF3E2723), bg = c(0xFFF6EAD7), name = "Café"),
)

object QrRenderer {
    private const val QUIET = 4

    fun render(text: String, s: QrStyle, size: Int): Bitmap {
        require(text.isNotEmpty()) { "No hay contenido" }
        val level = if (s.logo != null || s.image != null) ErrorCorrectionLevel.H else ErrorCorrectionLevel.M
        val hints = mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")
        val m = (runCatching { Encoder.encode(text, level, hints) }.getOrNull() ?: runCatching { Encoder.encode(text, ErrorCorrectionLevel.L, hints) }.getOrNull() ?: throw IllegalArgumentException("El contenido es demasiado largo para un QR")).matrix
        val n = m.width; val u = size.toFloat() / (n + 2 * QUIET); val o = QUIET * u
        val foot = if (s.label.isBlank()) 0 else (size * .13f).toInt()
        val bmp = Bitmap.createBitmap(size, size + foot, Bitmap.Config.ARGB_8888); val cv = Canvas(bmp)
        cv.drawColor(s.bg or 0xFF000000.toInt())
        s.image?.let { b ->
            val k = max(size.toFloat() / b.width, size.toFloat() / b.height); val w = b.width * k; val h = b.height * k
            cv.save(); cv.clipRect(0, 0, size, size)
            cv.drawBitmap(b, null, RectF((size - w) / 2, (size - h) / 2, (size + w) / 2, (size + h) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
            cv.restore()
            cv.drawColor(Color.argb((s.veil * 255).toInt(), Color.red(s.bg), Color.green(s.bg), Color.blue(s.bg)))
        }
        val fg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = s.fg
            shader = when (s.fill) {
                Fill.SOLID -> null
                Fill.LINEAR -> LinearGradient(o, o, size - o, size - o, s.fg, s.fg2, Shader.TileMode.CLAMP)
                Fill.VERTICAL -> LinearGradient(0f, o, 0f, size - o, s.fg, s.fg2, Shader.TileMode.CLAMP)
                Fill.RADIAL -> RadialGradient(size / 2f, size / 2f, size * .6f, s.fg2, s.fg, Shader.TileMode.CLAMP)
            }
        }
        val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = s.bg; alpha = 215 }
        // El logotipo ocupa como máximo el 23 % del lado, dentro de lo que corrige el nivel H
        val hole = if (s.logo != null) (n * .23f).toInt().let { if (it % 2 == n % 2) it else it + 1 } else 0
        val h0 = (n - hole) / 2
        fun eye(x: Int, y: Int) = (x < 7 && y < 7) || (x >= n - 7 && y < 7) || (x < 7 && y >= n - 7)
        fun on(x: Int, y: Int) = x in 0 until n && y in 0 until n && m.get(x, y).toInt() == 1 && !eye(x, y) && !(x in h0 until h0 + hole && y in h0 until h0 + hole)

        if (s.image != null) {
            // Cada módulo claro lleva su propio punto claro para mantener el contraste sobre la foto
            for (y in 0 until n) for (x in 0 until n) if (m.get(x, y).toInt() == 0 && !eye(x, y)) cv.drawCircle(o + (x + .5f) * u, o + (y + .5f) * u, u * .36f, light)
            light.alpha = 255
            for ((x, y) in listOf(0 to 0, n - 7 to 0, 0 to n - 7)) cv.drawRect(o + (x - 1) * u, o + (y - 1) * u, o + (x + 8) * u, o + (y + 8) * u, light)
        }
        val path = Path()
        for (y in 0 until n) for (x in 0 until n) if (on(x, y)) {
            val l = o + x * u; val t = o + y * u; val r = RectF(l, t, l + u, t + u); val cx = r.centerX(); val cy = r.centerY()
            when (s.dot) {
                Dot.SQUARE -> cv.drawRect(r.left, r.top, r.right + .5f, r.bottom + .5f, fg)
                Dot.ROUND -> { r.inset(u * .04f, u * .04f); cv.drawRoundRect(r, u * .32f, u * .32f, fg) }
                Dot.CIRCLE -> cv.drawCircle(cx, cy, u * .47f, fg)
                Dot.DIAMOND -> { path.rewind(); val q = u * .62f; path.moveTo(cx, cy - q); path.lineTo(cx + q, cy); path.lineTo(cx, cy + q); path.lineTo(cx - q, cy); path.close(); cv.drawPath(path, fg) }
                Dot.LIQUID -> {
                    val a = on(x, y - 1); val b = on(x, y + 1); val i = on(x - 1, y); val d = on(x + 1, y); val q = u * .5f
                    fun rad(p: Boolean, w: Boolean) = if (p || w) 0f else q
                    val c1 = rad(a, i); val c2 = rad(a, d); val c3 = rad(b, d); val c4 = rad(b, i)
                    if (d) r.right += .6f; if (b) r.bottom += .6f
                    path.rewind(); path.addRoundRect(r, floatArrayOf(c1, c1, c2, c2, c3, c3, c4, c4), Path.Direction.CW); cv.drawPath(path, fg)
                }
                Dot.STAR -> { path.rewind(); for (k in 0 until 10) { val a = Math.PI * k / 5 - Math.PI / 2; val q = u * if (k % 2 == 0) .66f else .36f; val px = cx + (q * Math.cos(a)).toFloat(); val py = cy + (q * Math.sin(a)).toFloat(); if (k == 0) path.moveTo(px, py) else path.lineTo(px, py) }; path.close(); cv.drawPath(path, fg) }
                Dot.VBAR -> { val a = on(x, y - 1); val b = on(x, y + 1); val q = u * .38f; path.rewind(); path.addRoundRect(RectF(l + u * .12f, t + if (a) 0f else u * .06f, l + u * .88f, t + u + if (b) .6f else -u * .06f), floatArrayOf(if (a) 0f else q, if (a) 0f else q, if (a) 0f else q, if (a) 0f else q, if (b) 0f else q, if (b) 0f else q, if (b) 0f else q, if (b) 0f else q), Path.Direction.CW); cv.drawPath(path, fg) }
                Dot.HEART -> { path.rewind(); val q = u * .58f; path.moveTo(cx, cy + q * .95f); path.cubicTo(cx - q * 1.7f, cy - q * .1f, cx - q * .8f, cy - q * 1.3f, cx, cy - q * .45f); path.cubicTo(cx + q * .8f, cy - q * 1.3f, cx + q * 1.7f, cy - q * .1f, cx, cy + q * .95f); cv.drawPath(path, fg) }
            }
        }
        val ep = if (s.eyeColor != null) Paint(Paint.ANTI_ALIAS_FLAG).apply { color = s.eyeColor } else fg
        listOf(0 to 0, n - 7 to 0, 0 to n - 7).forEachIndexed { i, (x, y) -> eyeAt(cv, o + x * u, o + y * u, u, s.eye, i, ep) }
        s.logo?.let { b ->
            val side = hole * u - u * .5f; val r = RectF((size - side) / 2, (size - side) / 2, (size + side) / 2, (size + side) / 2)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = s.bg }; val pad = RectF(r).apply { inset(-u * .25f, -u * .25f) }
            cv.drawRoundRect(pad, u, u, p)
            val k = minOf(r.width() / b.width, r.height() / b.height); val w = b.width * k; val h = b.height * k
            cv.save(); cv.clipPath(Path().apply { addRoundRect(r, u, u, Path.Direction.CW) })
            cv.drawBitmap(b, null, RectF((size - w) / 2, (size - h) / 2, (size + w) / 2, (size + h) / 2), Paint(Paint.FILTER_BITMAP_FLAG)); cv.restore()
        }
        if (foot > 0) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = s.fg; textAlign = Paint.Align.CENTER; textSize = foot * .55f; typeface = Typeface.DEFAULT_BOLD }
            while (p.measureText(s.label) > size - 2 * o && p.textSize > 8) p.textSize *= .93f
            if (s.image != null) cv.drawRect(0f, size.toFloat(), size.toFloat(), (size + foot).toFloat(), Paint().apply { color = s.bg })
            cv.drawText(s.label, size / 2f, size + foot * .45f, p)
        }
        return bmp
    }

    private fun eyeAt(cv: Canvas, x: Float, y: Float, u: Float, e: Eye, i: Int, p: Paint) {
        val out = RectF(x, y, x + 7 * u, y + 7 * u); val mid = RectF(x + u, y + u, x + 6 * u, y + 6 * u); val dot = RectF(x + 2 * u, y + 2 * u, x + 5 * u, y + 5 * u)
        fun shape(r: RectF, k: Float): Path = Path().apply {
            when (e) {
                Eye.SQUARE -> addRect(r, Path.Direction.CW); Eye.ROUND -> addRoundRect(r, k, k, Path.Direction.CW); Eye.CIRCLE -> addOval(r, Path.Direction.CW)
                // La esquina recta apunta hacia fuera del código
                Eye.LEAF -> { val a = FloatArray(8) { k * 1.4f }; val corner = listOf(0, 1, 3)[i]; a[corner * 2] = 0f; a[corner * 2 + 1] = 0f; addRoundRect(r, a, Path.Direction.CW) }
            }
        }
        val ring = Path().apply { op(shape(out, 2 * u), shape(mid, 1.3f * u), Path.Op.DIFFERENCE) }
        cv.drawPath(ring, p); cv.drawPath(shape(dot, .9f * u), p)
    }

    fun decode(b: Bitmap): String? {
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return runCatching { MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(b.width, b.height, px))), mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.CHARACTER_SET to "UTF-8")).text }.getOrNull()
    }

    /** Se comprueba a tamaño reducido, más parecido a lo que ve una cámara. */
    fun readable(b: Bitmap, text: String): Boolean = listOf(420, 700).any { w -> decode(Bitmap.createScaledBitmap(b, w, b.height * w / b.width, true)) == text }
}
