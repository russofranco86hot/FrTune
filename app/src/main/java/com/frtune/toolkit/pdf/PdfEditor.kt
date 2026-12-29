package com.frtune.toolkit.pdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.App
import com.frtune.toolkit.ui.*
import java.io.File
import kotlin.math.max
import kotlin.math.min

private enum class Mode(val label: String, val icon: ImageVector) {
    VIEW("Ver", Icons.Default.PanTool), EDIT("Editar texto", Icons.Default.EditNote), TEXT("Texto", Icons.Default.TextFields), SIGN("Firmar", Icons.Default.Draw), IMAGE("Imagen", Icons.Default.Image),
    INK("Dibujar", Icons.Default.Brush), MARK("Resaltar", Icons.Default.Highlight), SHAPE("Formas", Icons.Default.Category), WHITE("Tapar", Icons.Default.FormatPaint), REDACT("Censurar", Icons.Default.HideSource),
}

@Composable
fun PdfEditor() {
    val c = LocalContext(); val nav = LocalNav.current; val job = rememberJob()
    val file = remember(PdfSession.index, PdfSession.size, PdfSession.name) { PdfSession.file }
    if (file == null) { LaunchedEffect(Unit) { nav?.popBackStack() }; return }
    val view = remember(file) { runCatching { PdfPages(file) }.getOrNull() }
    DisposableEffect(view) { onDispose { view?.close() } }
    if (view == null) { Screen("PDF") { Empty("No se puede mostrar", "El archivo está dañado o usa un formato no compatible.") }; return }

    var page by remember { mutableIntStateOf(0) }
    if (page >= view.count) page = view.count - 1
    var mode by remember { mutableStateOf(Mode.VIEW) }
    var tools by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf(false) }
    var color by remember { mutableIntStateOf(0xFFD32222.toInt()) }
    var width by remember { mutableFloatStateOf(2f) }
    var shape by remember { mutableStateOf(Shape.RECT) }
    var mark by remember { mutableStateOf(Shape.HIGHLIGHT) }
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var placing by remember { mutableStateOf<Bitmap?>(null) }
    var rect by remember { mutableStateOf(RectF()) }
    var textAt by remember { mutableStateOf<Offset?>(null) }
    var line by remember { mutableStateOf<TextLine?>(null) }
    var signPad by remember { mutableStateOf(false) }
    LaunchedEffect(page, mode) { strokes.clear(); placing = null }

    val bmp by produceState<ImageBitmap?>(null, view, page) { value = io { view.render(page, 1600)?.asImageBitmap() } }
    val geom by produceState<PageGeom?>(null, file, page) { value = io { runCatching { PdfOps.load(file).use { PageGeom(it.getPage(page)) } }.getOrNull() } }
    val lines by produceState<List<Pair<TextLine, RectF>>>(emptyList(), file, page, mode) {
        value = if (mode == Mode.EDIT) io { runCatching { PdfOps.load(file).use { d -> val p = d.getPage(page); val g = PageGeom(p); ContentEditor.lines(p).map { it to g.toShown(it.box) } } }.getOrDefault(emptyList()) } else emptyList()
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { u ->
        if (u != null) job.run("Guardando…") { io { c.contentResolver.openOutputStream(u, "wt")!!.use { o -> PdfSession.file!!.inputStream().use { it.copyTo(o) } } }; PdfSession.dirty = false; c.toast("Guardado") }
    }
    val pickImg = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) job.run("Cargando…") { placing = io { PdfOps.decode({ c.contentResolver.openInputStream(u)!! }, 1600) } }
    }
    LaunchedEffect(placing, geom) { val b = placing; val g = geom; if (b != null && g != null) { val w = g.width * .4f; val h = min(w * b.height / b.width, g.height * .6f); val ww = h * b.width / b.height; rect = RectF((g.width - ww) / 2, (g.height - h) / 2, (g.width + ww) / 2, (g.height + h) / 2) } }

    fun edit(t: String, b: (com.tom_roush.pdfbox.pdmodel.PDDocument) -> Unit) = job.run(t) { PdfSession.edit(b) }
    val back = { if (mode != Mode.VIEW) mode = Mode.VIEW else if (PdfSession.dirty) leave = true else nav?.popBackStack() }
    BackHandler { back() }

    if (tools) PdfTools(job, page, view.count) { tools = false }
    if (leave) AlertDialog({ leave = false }, title = { Text("Hay cambios sin guardar") }, text = { Text("Puedes guardarlos ahora o continuar más tarde desde el menú PDF.") },
        confirmButton = { Button({ leave = false; save.launch(PdfSession.name) }) { Text("Guardar") } }, dismissButton = { TextButton({ leave = false; nav?.popBackStack() }) { Text("Salir") } })
    if (signPad) SignatureDialog({ signPad = false; if (placing == null) mode = Mode.VIEW }) { placing = it; signPad = false }
    textAt?.let { at -> TextDialog("Añadir texto", "", 14f, 0xFF000000.toInt(), true, { textAt = null }) { t, s -> textAt = null; if (t.isNotBlank()) edit("Añadiendo…") { PdfOps.addText(it, page, at.x, at.y - s.size * .8f, t, s) } } }
    line?.let { l -> TextDialog("Editar texto", l.text, l.first.size, l.first.color or 0xFF000000.toInt(), false, { line = null }) { t, s -> line = null; job.run("Editando…") { var same = true; PdfSession.edit { d -> same = PdfOps.replaceLine(d, page, l, t, s.size, s.color) }; if (!same && t.isNotEmpty()) c.toast("La fuente original no incluye todas las letras: se usó una parecida") } } }

    Screen(PdfSession.name, onBack = { back() }, actions = {
        IconButton({ PdfSession.undo() }, enabled = PdfSession.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Deshacer") }
        IconButton({ PdfSession.redo() }, enabled = PdfSession.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Rehacer") }
        IconButton({ save.launch(PdfSession.name) }) { Icon(Icons.Default.Save, "Guardar") }
        IconButton({ job.run("Preparando…") { val f = File(shareDir(), PdfSession.name.replace('/', '_')); io { file.copyTo(f, true) }; c.share(f, "application/pdf") } }) { Icon(Icons.Default.Share, "Compartir") }
    }) {
        val g = geom
        PageCanvas(bmp, g, mode == Mode.VIEW, Modifier.weight(1f), page) { box ->
            val k = if (g == null || box.width == 0) 1f else box.width / g.width
            fun pt(o: Offset) = Offset(o.x / k, (box.height - o.y) / k)
            fun px(x: Float, y: Float) = Offset(x * k, box.height - y * k)
            val paint = when (mode) { Mode.MARK -> if (mark == Shape.HIGHLIGHT) Color(color).copy(alpha = .45f) else Color(color); Mode.WHITE -> Color.White; Mode.REDACT -> Color.Black; else -> Color(color) }
            val dragShape = mode == Mode.INK || mode == Mode.MARK || mode == Mode.SHAPE || mode == Mode.WHITE || mode == Mode.REDACT
            Canvas(Modifier.fillMaxSize()
                .pointerInput(mode, lines, k) {
                    if (mode == Mode.EDIT) detectTapGestures { o -> val p = pt(o); line = lines.filter { (_, r) -> p.x in r.left - 4..r.right + 4 && p.y in r.top - 4..r.bottom + 4 }.minByOrNull { it.second.width() * it.second.height() }?.first }
                    if (mode == Mode.TEXT) detectTapGestures { textAt = pt(it) }
                }
                .pointerInput(mode, k) {
                    if (dragShape) detectDragGestures({ strokes += listOf(pt(it)) }) { ch, _ ->
                        ch.consume(); val p = pt(ch.position); val i = strokes.lastIndex
                        if (i >= 0) strokes[i] = if (mode == Mode.INK) strokes[i] + p else listOf(strokes[i].first(), p)
                    }
                }) {
                lines.forEach { (_, r) -> val a = px(r.left, r.bottom); drawRect(Fire.copy(alpha = .16f), a, Size(r.width() * k, r.height() * k)); drawRect(Fire, a, Size(r.width() * k, r.height() * k), style = Stroke(1.dp.toPx())) }
                strokes.forEach { s ->
                    val a = px(s.first().x, s.first().y); val b = px(s.last().x, s.last().y); val tl = Offset(min(a.x, b.x), min(a.y, b.y)); val sz = Size(kotlin.math.abs(a.x - b.x), kotlin.math.abs(a.y - b.y)); val st = Stroke(width * k, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    when (if (mode == Mode.MARK) mark else if (mode == Mode.SHAPE) shape else null) {
                        Shape.UNDERLINE -> drawLine(paint, Offset(tl.x, tl.y + sz.height), Offset(tl.x + sz.width, tl.y + sz.height), width * k)
                        Shape.STRIKE -> drawLine(paint, Offset(tl.x, tl.y + sz.height / 2), Offset(tl.x + sz.width, tl.y + sz.height / 2), width * k)
                        Shape.RECT -> drawRect(paint, tl, sz, style = st)
                        Shape.ELLIPSE -> drawOval(paint, tl, sz, style = st)
                        Shape.LINE, Shape.ARROW -> { drawLine(paint, a, b, width * k, StrokeCap.Round); if (mode == Mode.SHAPE && shape == Shape.ARROW) drawCircle(paint, width * k * 1.6f, b) }
                        else -> if (mode == Mode.INK) drawPath(Path().apply { s.forEachIndexed { i, p -> val q = px(p.x, p.y); if (i == 0) moveTo(q.x, q.y) else lineTo(q.x, q.y) } }, paint, style = st) else drawRect(paint, tl, sz)
                    }
                }
            }
            placing?.let { b -> Placer(b, rect, k, box.height.toFloat()) { rect = it } }
        }
        val pending = strokes.isNotEmpty() || placing != null
        if (pending) Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ if (placing != null) placing = null else strokes.removeAt(strokes.lastIndex) }, Modifier.weight(1f)) { Text(if (placing != null) "Quitar" else "Quitar último") }
            Button({
                val b = placing; val s = strokes.map { l -> l.map { it.x to it.y } }; val m = mode; val sh = when (m) { Mode.INK -> Shape.INK; Mode.MARK -> mark; Mode.SHAPE -> shape; else -> Shape.WHITEOUT }; val col = color; val w = width; val r = RectF(rect)
                if (b != null) edit("Insertando…") { PdfOps.addImage(it, page, r, b) }
                else if (m == Mode.REDACT) edit("Censurando…") { d -> val a = s.map { l -> RectF(min(l.first().first, l.last().first), min(l.first().second, l.last().second), max(l.first().first, l.last().first), max(l.first().second, l.last().second)) }; PdfOps.redact(d, page, view.renderDpi(page, 200), a) }
                else edit("Aplicando…") { PdfOps.draw(it, page, sh, s, col, w) }
                placing = null; strokes.clear()
            }, Modifier.weight(1f)) { Text("Aplicar") }
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            when (mode) {
                Mode.VIEW -> Unit
                Mode.EDIT -> Text(if (lines.isEmpty()) "No hay texto editable en esta página. Si es un escaneo, usa Herramientas › OCR." else "Toca una línea para cambiarla.", color = Ash)
                Mode.TEXT -> Text("Toca donde quieras escribir.", color = Ash)
                Mode.REDACT -> Text("Arrastra sobre lo que quieras ocultar. La página pasa a ser una imagen y el texto oculto se elimina.", color = Ash)
                Mode.WHITE -> Text("Arrastra para tapar con blanco. El texto sigue debajo: para datos sensibles usa Censurar.", color = Ash)
                Mode.SIGN, Mode.IMAGE -> Text("Arrastra para mover y usa la esquina para cambiar el tamaño.", color = Ash)
                else -> {
                    if (mode == Mode.MARK) Chips(listOf(Shape.HIGHLIGHT, Shape.UNDERLINE, Shape.STRIKE), mark, { mapOf(Shape.HIGHLIGHT to "Resaltar", Shape.UNDERLINE to "Subrayar", Shape.STRIKE to "Tachar")[it]!! }) { mark = it }
                    if (mode == Mode.SHAPE) Chips(listOf(Shape.RECT, Shape.ELLIPSE, Shape.LINE, Shape.ARROW), shape, { mapOf(Shape.RECT to "Rectángulo", Shape.ELLIPSE to "Elipse", Shape.LINE to "Línea", Shape.ARROW to "Flecha")[it]!! }) { shape = it }
                    ColorRow(color) { color = it }
                    if (mode != Mode.MARK || mark != Shape.HIGHLIGHT) Slider(width, { width = it }, valueRange = .5f..16f)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ page-- }, enabled = page > 0) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Página anterior") }
            Text("${page + 1} de ${view.count}")
            IconButton({ page++ }, enabled = page < view.count - 1) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Página siguiente") }
            Spacer(Modifier.weight(1f))
            TextButton({ nav?.navigate("pdf/pages") }) { Text("Páginas") }
            TextButton({ tools = true }) { Text("Herramientas") }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp)) {
            Mode.entries.forEach { m ->
                val on = m == mode
                Column(Modifier.clickable { mode = m; if (m == Mode.SIGN) signPad = true; if (m == Mode.IMAGE) pickImg.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }.padding(12.dp, 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(m.icon, null, tint = if (on) Fire else Ash); Text(m.label, color = if (on) Fire else Ash, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/** Página con zoom. Con dos dedos siempre se amplía; con uno sólo se desplaza en modo lectura. */
@Composable
private fun PageCanvas(bmp: ImageBitmap?, g: PageGeom?, pan: Boolean, modifier: Modifier, page: Int, overlay: @Composable BoxScope.(IntSize) -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }; var off by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(page) { scale = 1f; off = Offset.Zero }
    BoxWithConstraints(modifier.fillMaxWidth().background(Color(0xFF1C141B)).clipToBounds().pointerInput(pan) {
        awaitEachGesture {
            awaitFirstDown(false, PointerEventPass.Initial)
            do {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                val n = e.changes.count { it.pressed }
                if (n > 1 || pan) {
                    val z = e.calculateZoom(); val p = e.calculatePan(); val ce = e.calculateCentroid(false)
                    if (ce != Offset.Unspecified) {
                        val s = (scale * z).coerceIn(1f, 6f); val mid = Offset(size.width / 2f, size.height / 2f)
                        off = if (s == 1f) Offset.Zero else (off + p - (ce - mid - off) * (s / scale - 1f)).let { val mx = size.width * (s - 1) / 2; val my = size.height * (s - 1) / 2; Offset(it.x.coerceIn(-mx, mx), it.y.coerceIn(-my, my)) }
                        scale = s
                    }
                    if (n > 1) e.changes.forEach { it.consume() }
                }
            } while (e.changes.any { it.pressed })
        }
    }, contentAlignment = Alignment.Center) {
        if (bmp == null || g == null) { CircularProgressIndicator(); return@BoxWithConstraints }
        val ratio = g.width / g.height
        val m = if (maxWidth / maxHeight > ratio) Modifier.fillMaxHeight().aspectRatio(ratio, true) else Modifier.fillMaxWidth().aspectRatio(ratio)
        Box(m.graphicsLayer { scaleX = scale; scaleY = scale; translationX = off.x; translationY = off.y }.onSizeChanged { box = it }) {
            Image(bmp, "Página ${page + 1}", Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.FillBounds)
            overlay(box)
        }
    }
}

@Composable
private fun Placer(b: Bitmap, r: RectF, k: Float, boxH: Float, onChange: (RectF) -> Unit) {
    val d = androidx.compose.ui.platform.LocalDensity.current
    val now by rememberUpdatedState(r); val cb by rememberUpdatedState(onChange); val kk by rememberUpdatedState(k)
    with(d) {
        Box(Modifier.offset((r.left * k).toDp(), (boxH - r.bottom * k).toDp()).size((r.width() * k).toDp(), (r.height() * k).toDp()).border(1.dp, Fire).pointerInput(Unit) {
            detectDragGestures { ch, o -> ch.consume(); cb(RectF(now).apply { offset(o.x / kk, -o.y / kk) }) }
        }) {
            Image(b.asImageBitmap(), "Elemento por colocar", Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.FillBounds)
            Box(Modifier.align(Alignment.BottomEnd).size(28.dp).background(Fire, androidx.compose.foundation.shape.CircleShape).pointerInput(Unit) {
                detectDragGestures { ch, o -> ch.consume(); val w = (now.width() + o.x / kk).coerceAtLeast(12f); val h = w * now.height() / now.width(); cb(RectF(now.left, now.bottom - h, now.left + w, now.bottom)) }
            })
        }
    }
}

@Composable
private fun TextDialog(title: String, initial: String, size: Float, color: Int, full: Boolean, onDismiss: () -> Unit, onOk: (String, Style) -> Unit) {
    var t by remember { mutableStateOf(initial) }; var s by remember { mutableFloatStateOf(size.coerceIn(4f, 96f)) }; var col by remember { mutableIntStateOf(color) }
    var k by remember { mutableStateOf(FontKind.SANS) }; var b by remember { mutableStateOf(false) }; var i by remember { mutableStateOf(false) }
    FormDialog(title, "Aplicar", onDismiss, onConfirm = { onOk(t, Style(s, col, k, b, i)) }) {
        Field(t, { t = it }, if (full) "Texto" else "Texto (vacío para borrar la línea)", lines = 2)
        SliderRow("Tamaño", s, 4f..96f, "%.1f pt".format(s)) { s = it }
        if (full) { Chips(FontKind.entries, k, { it.label }) { k = it }; Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { FilterChip(b, { b = !b }, { Text("Negrita") }); FilterChip(i, { i = !i }, { Text("Cursiva") }) } }
        ColorRow(col) { col = it }
    }
}

@Composable
private fun SignatureDialog(onDismiss: () -> Unit, onPick: (Bitmap) -> Unit) {
    val dir = remember { File(App.ctx.filesDir, "signatures").apply { mkdirs() } }
    var saved by remember { mutableStateOf(dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }) }
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var col by remember { mutableIntStateOf(0xFF1565C0.toInt()) }
    AlertDialog(onDismiss, title = { Text("Tu firma") }, dismissButton = { TextButton({ strokes.clear() }) { Text("Limpiar") } },
        confirmButton = { Button({ val b = signatureBitmap(strokes, col); File(dir, "${System.currentTimeMillis()}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; onPick(b) }, enabled = strokes.any { it.size > 1 }) { Text("Usar") } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Canvas(Modifier.fillMaxWidth().height(170.dp).background(Color.White, MaterialTheme.shapes.medium).clipToBounds().pointerInput(Unit) { detectDragGestures({ strokes += listOf(it) }) { ch, _ -> ch.consume(); strokes[strokes.lastIndex] = strokes.last() + ch.position } }) {
                    strokes.forEach { s -> drawPath(Path().apply { s.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) } }, Color(col), style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)) }
                }
                Chips(listOf(0xFF1565C0.toInt(), 0xFF000000.toInt()), col, { if (it == 0xFF000000.toInt()) "Negro" else "Azul" }) { col = it }
                if (saved.isNotEmpty()) { Text("Guardadas", color = Ash); Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    saved.forEach { f -> val b = remember(f) { BitmapFactory.decodeFile(f.path) }; if (b != null) Column(horizontalAlignment = Alignment.CenterHorizontally) { Image(b.asImageBitmap(), "Firma guardada", Modifier.size(110.dp, 60.dp).background(Color.White, MaterialTheme.shapes.small).clickable { onPick(b) }); TextButton({ f.delete(); saved = saved - f }) { Text("Eliminar") } } } } }
            }
        })
}

private fun signatureBitmap(s: List<List<Offset>>, col: Int): Bitmap {
    val all = s.flatten(); val pad = 12f; val x0 = all.minOf { it.x } - pad; val y0 = all.minOf { it.y } - pad
    val w = all.maxOf { it.x } + pad - x0; val h = all.maxOf { it.y } + pad - y0; val k = min(4f, 1600f / max(w, h))
    val b = Bitmap.createBitmap((w * k).toInt().coerceAtLeast(1), (h * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = col; style = android.graphics.Paint.Style.STROKE; strokeWidth = 7f * k; strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND }
    val cv = android.graphics.Canvas(b)
    s.forEach { l -> cv.drawPath(android.graphics.Path().apply { l.forEachIndexed { i, o -> val x = (o.x - x0) * k; val y = (o.y - y0) * k; if (i == 0) moveTo(x, y) else lineTo(x, y) } }, p) }
    return b
}

@Composable
fun PdfPagesScreen() {
    val c = LocalContext(); val job = rememberJob()
    val file = remember(PdfSession.index, PdfSession.size) { PdfSession.file } ?: return
    val view = remember(file) { runCatching { PdfPages(file) }.getOrNull() } ?: return
    DisposableEffect(view) { onDispose { view.close() } }
    var sel by remember { mutableStateOf(emptySet<Int>()) }
    var dlg by remember { mutableStateOf("") }
    fun edit(t: String, keep: Boolean = false, b: (com.tom_roush.pdfbox.pdmodel.PDDocument) -> Unit) = job.run(t) { PdfSession.edit(b); if (!keep) sel = emptySet() }
    val at = (sel.maxOrNull() ?: (view.count - 1)) + 1
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) { val pos = at; job.run("Insertando…") { val t = File(c.cacheDir, "ins.pdf"); try { io { PdfSession.copy(c, u, t) }; PdfSession.edit { PdfOps.insertPdf(it, t, pos) }; sel = emptySet() } catch (e: NeedsPassword) { c.toast("Ese archivo tiene contraseña. Ábrelo y guárdalo sin ella primero.") } finally { t.delete() } } }
    }
    if (dlg == "move") PromptDialog("Mover páginas", "Nueva posición (1‑${view.count})", confirm = "Mover", type = androidx.compose.ui.text.input.KeyboardType.Number, onDismiss = { dlg = "" }) { s -> s.toIntOrNull()?.let { n -> val x = sel; edit("Moviendo…") { PdfOps.move(it, x, n - 1) } } }
    if (dlg == "add") AlertDialog({ dlg = "" }, title = { Text("Añadir después de la página ${at}") }, confirmButton = { TextButton({ dlg = "" }) { Text("Cancelar") } }, text = { Column {
        Item("Página en blanco", icon = Icons.Default.NoteAdd) { dlg = ""; val p = at; edit("Añadiendo…") { PdfOps.insertBlank(it, p) } }
        Item("Páginas de otro PDF", icon = Icons.Default.PictureAsPdf) { dlg = ""; pick.launch(arrayOf("application/pdf")) } } })

    Screen(if (sel.isEmpty()) "Páginas" else "${sel.size} seleccionadas", actions = {
        IconButton({ PdfSession.undo(); sel = emptySet() }, enabled = PdfSession.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Deshacer") }
        TextButton({ sel = if (sel.size == view.count) emptySet() else (0 until view.count).toSet() }) { Text(if (sel.size == view.count) "Ninguna" else "Todas") }
    }) {
        LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.weight(1f), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(view.count) { i ->
                val b by produceState<ImageBitmap?>(null, view, i) { value = io { view.render(i, 260)?.asImageBitmap() } }
                val on = i in sel
                Column(Modifier.clickable { sel = if (on) sel - i else sel + i }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().aspectRatio(.75f).background(EmberHigh, MaterialTheme.shapes.small).border(if (on) 3.dp else 0.dp, if (on) Fire else Color.Transparent, MaterialTheme.shapes.small).padding(6.dp), Alignment.Center) { b?.let { Image(it, "Página ${i + 1}") } }
                    Text("${i + 1}", color = if (on) Fire else Ash)
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp)) {
            val s = sel; val any = s.isNotEmpty()
            listOf<Triple<String, ImageVector, () -> Unit>>(
                Triple("Eliminar", Icons.Default.Delete) { edit("Eliminando…") { PdfOps.delete(it, s) } },
                Triple("Girar", Icons.AutoMirrored.Filled.RotateRight) { edit("Girando…", true) { PdfOps.rotate(it, s, 90) } },
                Triple("Mover", Icons.Default.SwapVert) { dlg = "move" },
                Triple("Duplicar", Icons.Default.ContentCopy) { edit("Duplicando…") { d -> s.sortedDescending().forEach { PdfOps.duplicate(d, it) } } },
                Triple("Extraer", Icons.AutoMirrored.Filled.ExitToApp) { job.run("Extrayendo…") { val f = File(shareDir(), "paginas.pdf"); io { PdfOps.extract(file, f, s.sorted()) }; c.share(f, "application/pdf") } },
            ).forEach { (l, ic, a) -> Column(Modifier.clickable(any, onClick = a).padding(14.dp, 8.dp), horizontalAlignment = Alignment.CenterHorizontally) { Icon(ic, null, tint = if (any) Bone else Ash.copy(alpha = .4f)); Text(l, color = if (any) Bone else Ash.copy(alpha = .4f), style = MaterialTheme.typography.labelMedium) } }
            Column(Modifier.clickable { dlg = "add" }.padding(14.dp, 8.dp), horizontalAlignment = Alignment.CenterHorizontally) { Icon(Icons.Default.Add, null, tint = Fire); Text("Añadir", color = Fire, style = MaterialTheme.typography.labelMedium) }
        }
    }
}
