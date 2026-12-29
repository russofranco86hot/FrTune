package com.frtune.toolkit.pdf

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.ui.*
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.io.File

@Composable
fun PdfHome() {
    val c = LocalContext(); val nav = LocalNav.current; val job = rememberJob()
    var ask by remember { mutableStateOf<Uri?>(null) }
    var dlg by remember { mutableStateOf("") }
    var images by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val show = { nav?.navigate("pdf/edit") { launchSingleTop = true }; Unit }
    fun open(u: Uri, p: String = "") = job.run("Abriendo…") { try { PdfSession.open(c, u, p); show() } catch (e: NeedsPassword) { if (p.isNotEmpty()) c.toast("Contraseña incorrecta"); ask = u } }

    LaunchedEffect(PdfSession.incoming) { PdfSession.incoming?.let { PdfSession.incoming = null; open(it) } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { u -> open(u) } }
    val pickMany = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l ->
        if (l.size == 1) c.toast("Elige al menos dos archivos") else if (l.size > 1) job.run("Uniendo ${l.size} archivos…") {
            PdfSession.create("unido") { dst -> val t = l.mapIndexed { i, u -> File(dst.path + ".m$i").also { PdfSession.copy(c, u, it) } }; try { PdfOps.merge(t, dst) } catch (e: NeedsPassword) { throw IllegalArgumentException("Uno de los archivos tiene contraseña. Ábrelo y guárdalo sin ella primero.") } finally { t.forEach { it.delete() } } }
            show()
        }
    }
    val pickImgs = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { if (it.isNotEmpty()) { images = it; dlg = "img" } }
    val scan = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) GmsDocumentScanningResult.fromActivityResultIntent(r.data)?.pdf?.uri?.let { u -> job.run("Preparando…") { PdfSession.create("escaneo") { PdfSession.copy(c, u, it) }; show() } }
    }

    ask?.let { u -> PromptDialog("Documento protegido", "Contraseña", confirm = "Abrir", type = KeyboardType.Password, onDismiss = { ask = null }) { open(u, it) } }
    when (dlg) {
        "text" -> { var t by remember { mutableStateOf("") }; var k by remember { mutableStateOf(FontKind.SANS) }; var s by remember { mutableFloatStateOf(12f) }
            FormDialog("Crear desde texto", "Crear", { dlg = "" }, t.isNotBlank(), { dlg = ""; job.run("Creando…") { PdfSession.create("texto") { PdfOps.textToPdf(t, it, Style(s, kind = k)) }; show() } }) { Field(t, { t = it }, "Texto", lines = 6); Chips(FontKind.entries, k, { it.label }) { k = it }; SliderRow("Tamaño", s, 8f..28f, "%.0f pt".format(s)) { s = it } } }
        "img" -> { var a4 by remember { mutableStateOf(true) }; var m by remember { mutableFloatStateOf(0f) }
            FormDialog("${images.size} imágenes a PDF", "Crear", { dlg = "" }, onConfirm = { dlg = ""; job.run("Creando…") { PdfSession.create("imagenes") { f -> PdfOps.imagesToPdf(images.map { u -> { PdfOps.decode({ c.contentResolver.openInputStream(u)!! }) } }, f, a4, m) }; show() } }) { Chips(listOf(true, false), a4, { if (it) "Hojas A4" else "Tamaño de la imagen" }) { a4 = it }; SliderRow("Margen", m, 0f..60f, "%.0f pt".format(m)) { m = it } } }
    }

    Screen("PDF") {
        Scrolling {
            Button({ pick.launch(arrayOf("application/pdf")) }, Modifier.fillMaxWidth().height(56.dp)) { Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text("Abrir y editar un PDF") }
            if (PdfSession.index >= 0) Item("Continuar con ${PdfSession.name}", if (PdfSession.dirty) "Hay cambios sin guardar" else null, Icons.Default.History) { show() }
            Text("Crear", style = MaterialTheme.typography.titleMedium)
            Panel {
                Item("Escanear documento", "Con la cámara, recorte y corrección automáticos", Icons.Default.DocumentScanner) {
                    GmsDocumentScanning.getClient(GmsDocumentScannerOptions.Builder().setGalleryImportAllowed(true).setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF).setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL).build())
                        .getStartScanIntent(c as Activity).addOnSuccessListener { scan.launch(IntentSenderRequest.Builder(it).build()) }.addOnFailureListener { c.toast("El escáner necesita los servicios de Google Play. Puedes usar «Imágenes a PDF».") }
                }
                Item("Imágenes a PDF", "Fotos o capturas, una por página", Icons.Default.Image) { pickImgs.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                Item("Texto a PDF", "Escribe o pega un texto", Icons.Default.TextFields) { dlg = "text" }
                Item("Unir varios PDF", "En el orden en que los elijas", Icons.AutoMirrored.Filled.MergeType) { pickMany.launch(arrayOf("application/pdf")) }
            }
            Text("Todo se procesa en el teléfono, sin límites ni marcas de agua.", color = Ash)
        }
    }
}

/** Menú de operaciones sobre todo el documento. */
@Composable
fun PdfTools(job: Job, page: Int, pages: Int, onClose: () -> Unit) {
    val c = LocalContext()
    var dlg by remember { mutableStateOf("") }
    fun edit(t: String, done: String? = null, b: (com.tom_roush.pdfbox.pdmodel.PDDocument) -> Unit) { onClose(); job.run(t) { PdfSession.edit(b); done?.let { c.toast(it) } } }
    fun out(ext: String) = File(shareDir(), PdfSession.name.removeSuffix(".pdf").replace('/', '_') + ext)
    val src = PdfSession.file ?: return
    val p12 = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) { signUri = u; dlg = "p12" } }

    when (dlg) {
        "" -> AlertDialog(onClose, title = { Text("Herramientas") }, confirmButton = { TextButton(onClose) { Text("Cerrar") } }, text = {
            val items = listOf(
                Triple("OCR: reconocer texto", "Convierte páginas escaneadas en texto que se puede buscar y editar", Icons.Default.DocumentScanner) to { dlg = "ocr" },
                Triple("Extraer texto", "Guarda el contenido como .txt", Icons.Default.TextSnippetIcon) to { onClose(); job.run("Extrayendo…") { val f = out(".txt"); io { PdfOps.load(src).use { f.writeText(PdfOps.text(it)) } }; if (f.readText().isBlank()) c.toast("No hay texto. Usa OCR primero.") else c.share(f, "text/plain") } },
                Triple("Rellenar formulario", "Campos interactivos del documento", Icons.Default.Checklist) to { dlg = "form" },
                Triple("Firma digital", "Con certificado, verificable en otros lectores", Icons.Default.VerifiedUser) to { dlg = "sign" },
                Triple("Comprimir", "Reduce el peso de las imágenes", Icons.Default.Compress) to { dlg = "zip" },
                Triple("Marca de agua", "Texto en diagonal en todas las páginas", Icons.Default.BrandingWatermark) to { dlg = "wm" },
                Triple("Numerar páginas", "Encabezado o pie", Icons.Default.FormatListNumbered) to { dlg = "num" },
                Triple("Proteger con contraseña", "Cifrado AES de 256 bits", Icons.Default.Lock) to { dlg = "lock" },
                Triple("Dividir", "Por rangos, en varios archivos", Icons.AutoMirrored.Filled.CallSplit) to { dlg = "split" },
                Triple("Exportar como imágenes", "Un PNG por página en un ZIP", Icons.Default.PhotoLibrary) to { onClose(); job.run("Exportando…") { val f = out("_imagenes.zip"); io { images(src, f) }; c.share(f, "application/zip") } },
                Triple("Recortar márgenes", "En todas las páginas", Icons.Default.Crop) to { dlg = "crop" },
                Triple("Propiedades", "Título, autor y palabras clave", Icons.Default.Info) to { dlg = "meta" },
            )
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 520.dp)) { items(items.size) { i -> val (t, a) = items[i]; Item(t.first, t.second, t.third, onClick = a) } }
        })
        "ocr" -> {
            var all by remember { mutableStateOf(pages > 1) }
            FormDialog("Reconocer texto", "Reconocer", onClose, onConfirm = {
                onClose(); job.run("Reconociendo texto…") {
                    var n = 0
                    PdfSession.edit { d -> PdfPages(src).use { v -> for (i in if (all) 0 until pages else page..page) { val b = v.renderDpi(i, 220); n += PdfOps.ocrLayer(d, i, b).length; b.recycle() } } }
                    c.toast(if (n == 0) "No se encontró texto" else "Reconocidos $n caracteres. Ya puedes buscarlos, copiarlos o editarlos.")
                }
            }) { Chips(listOf(false, true), all, { if (it) "Todo el documento" else "Esta página" }) { all = it }; Text("Reconoce alfabetos latinos, sin conexión. En páginas que ya tienen texto lo duplicaría.", color = Ash) }
        }
        "form" -> FormFill(src, onClose) { v, flat -> edit("Rellenando…") { PdfOps.fill(it, v, flat) } }
        "zip" -> { var q by remember { mutableIntStateOf(1) }
            FormDialog("Comprimir", "Comprimir", onClose, onConfirm = { onClose(); job.run("Comprimiendo…") {
                val before = src.length(); val (jq, side) = listOf(.85f to 2400, .65f to 1600, .45f to 1000)[q]; PdfSession.edit { PdfOps.compress(it, jq, side) }
                val after = PdfSession.file!!.length(); if (after >= before) { PdfSession.undo(); c.toast("El documento ya estaba optimizado") } else c.toast("${bytes(before)} → ${bytes(after)}") } }) { Chips(listOf(0, 1, 2), q, { listOf("Alta calidad", "Equilibrado", "Mínimo peso")[it] }) { q = it } } }
        "wm" -> { var t by remember { mutableStateOf("BORRADOR") }; var s by remember { mutableFloatStateOf(60f) }; var o by remember { mutableFloatStateOf(.2f) }; var col by remember { mutableIntStateOf(0xFFCC2222.toInt()) }
            FormDialog("Marca de agua", "Aplicar", onClose, t.isNotBlank(), { edit("Aplicando…") { PdfOps.watermark(it, t, s, o, col) } }) { Field(t, { t = it }, "Texto"); SliderRow("Tamaño", s, 20f..140f, "%.0f pt".format(s)) { s = it }; SliderRow("Opacidad", o, .05f..1f, "%.0f %%".format(o * 100)) { o = it }; ColorRow(col) { col = it } } }
        "num" -> { var p by remember { mutableStateOf("{n} / {t}") }; var top by remember { mutableStateOf(false) }; var al by remember { mutableIntStateOf(1) }
            FormDialog("Numerar páginas", "Aplicar", onClose, p.isNotBlank(), { edit("Numerando…") { PdfOps.numbers(it, p, top, al, 11f) } }) { Field(p, { p = it }, "Formato"); Text("{n} es la página y {t} el total", color = Ash); Chips(listOf(false, true), top, { if (it) "Arriba" else "Abajo" }) { top = it }; Chips(listOf(0, 1, 2), al, { listOf("Izquierda", "Centro", "Derecha")[it] }) { al = it } } }
        "lock" -> { var a by remember { mutableStateOf("") }; var o by remember { mutableStateOf("") }; var pr by remember { mutableStateOf(true) }; var cp by remember { mutableStateOf(true) }; var md by remember { mutableStateOf(false) }
            FormDialog("Proteger", "Compartir copia", onClose, a.isNotEmpty(), { onClose(); job.run("Cifrando…") { val f = out("_protegido.pdf"); io { PdfOps.protect(src, f, a, o, pr, cp, md) }; c.share(f, "application/pdf") } }) {
                Field(a, { a = it }, "Contraseña para abrir", type = KeyboardType.Password); Field(o, { o = it }, "Contraseña de propietario (opcional)", type = KeyboardType.Password)
                SwitchRow("Permitir imprimir", pr) { pr = it }; SwitchRow("Permitir copiar texto", cp) { cp = it }; SwitchRow("Permitir modificar", md) { md = it }; Text("Los permisos sólo limitan a quien no tenga la contraseña de propietario.", color = Ash) } }
        "split" -> { var r by remember { mutableStateOf(if (pages > 1) "1-${pages / 2}, ${pages / 2 + 1}-$pages" else "1") }; var each by remember { mutableStateOf(false) }
            FormDialog("Dividir", "Dividir", onClose, onConfirm = { onClose(); job.run("Dividiendo…") { val f = out("_partes.zip"); io { PdfOps.split(src, f, if (each) List(pages) { listOf(it) } else PdfOps.parseRanges(r, pages)) }; c.share(f, "application/zip") } }) { SwitchRow("Una página por archivo", each) { each = it }; if (!each) Field(r, { r = it }, "Rangos") } }
        "crop" -> { var p by remember { mutableFloatStateOf(5f) }; FormDialog("Recortar márgenes", "Recortar", onClose, onConfirm = { edit("Recortando…") { PdfOps.crop(it, (0 until pages).toSet(), p) } }) { SliderRow("Recorte por lado", p, 1f..30f, "%.0f %%".format(p)) { p = it } } }
        "meta" -> Metadata(src, onClose) { v -> edit("Guardando…") { it.documentInformation.apply { title = v[0]; author = v[1]; subject = v[2]; keywords = v[3] } } }
        "sign" -> { var reason by remember { mutableStateOf("") }; var name by remember { mutableStateOf("") }; val own by produceState<Signer.Identity?>(null) { value = io { Signer.saved() } }
            FormDialog("Firma digital", if (own == null) "Crear identidad y firmar" else "Firmar", onClose, own != null || name.isNotBlank(), { onClose(); job.run("Firmando…") {
                val id = own ?: io { Signer.create(name.trim()).also { Signer.save(it) } }; PdfSession.transform { s, d -> Signer.sign(s, d, id, reason) }; c.toast("Firmado como ${id.name}. Cualquier edición posterior invalida la firma.") } }) {
                if (own == null) Field(name, { name = it }, "Tu nombre") else Text("Identidad guardada: ${own!!.name}")
                Field(reason, { reason = it }, "Motivo (opcional)")
                Text("Garantiza que el documento no se modificó. Una identidad creada aquí es autofirmada: para validez legal usa el certificado de una autoridad.", color = Ash)
                OutlinedButton({ p12.launch(arrayOf("application/x-pkcs12", "application/octet-stream", "*/*")) }) { Text("Usar mi certificado .p12") } } }
        "p12" -> PromptDialog("Certificado", "Contraseña del certificado", confirm = "Firmar", type = KeyboardType.Password, onDismiss = onClose) { pw ->
            val u = signUri; if (u != null) job.run("Firmando…") { val id = io { Signer.fromP12(c.contentResolver.openInputStream(u)!!, pw) }; PdfSession.transform { s, d -> Signer.sign(s, d, id, "") }; c.toast("Firmado como ${id.name}. Cualquier edición posterior invalida la firma.") } }
    }
}

private var signUri: Uri? = null
private val Icons.Filled.TextSnippetIcon get() = Icons.AutoMirrored.Filled.TextSnippet

private fun images(src: File, zip: File) = PdfPages(src).use { v ->
    java.util.zip.ZipOutputStream(zip.outputStream().buffered()).use { z ->
        for (i in 0 until v.count) { val b = v.renderDpi(i, 200); z.putNextEntry(java.util.zip.ZipEntry("pagina_%03d.png".format(i + 1))); b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, z); z.closeEntry(); b.recycle() }
    }
}

@Composable
private fun FormFill(src: File, onClose: () -> Unit, onOk: (Map<String, String>, Boolean) -> Unit) {
    val f by produceState<List<FormField>?>(null) { value = io { runCatching { PdfOps.load(src).use { PdfOps.fields(it) } }.getOrDefault(emptyList()) } }
    val v = remember { mutableStateMapOf<String, String>() }; var flat by remember { mutableStateOf(false) }
    val l = f
    FormDialog("Rellenar formulario", "Aplicar", onClose, !l.isNullOrEmpty(), { onOk(v.toMap(), flat) }) {
        if (l == null) CircularProgressIndicator() else if (l.isEmpty()) Text("Este PDF no tiene campos interactivos. Usa la herramienta Texto para escribir encima.")
        l?.forEach { x ->
            val cur = v[x.name] ?: x.value; val n = x.name.substringAfterLast('.')
            when (x.kind) { "check" -> SwitchRow(n, cur == "1") { v[x.name] = if (it) "1" else "0" }; "choice" -> { Text(n, color = Ash); Chips(x.options, cur, { it }) { v[x.name] = it } }; else -> Field(cur, { v[x.name] = it }, n) }
        }
        if (!l.isNullOrEmpty()) SwitchRow("Fijar los datos", flat, "Ya no se podrán modificar") { flat = it }
    }
}

@Composable
private fun Metadata(src: File, onClose: () -> Unit, onOk: (List<String>) -> Unit) {
    val v = remember { mutableStateListOf("", "", "", "") }
    LaunchedEffect(Unit) { runCatching { io { PdfOps.load(src).use { d -> d.documentInformation.let { listOf(it.title, it.author, it.subject, it.keywords) } } } }.onSuccess { it.forEachIndexed { i, s -> v[i] = s ?: "" } } }
    FormDialog("Propiedades", "Guardar", onClose, onConfirm = { onOk(v.toList()) }) { listOf("Título", "Autor", "Asunto", "Palabras clave").forEachIndexed { i, l -> Field(v[i], { v[i] = it }, l) } }
}
