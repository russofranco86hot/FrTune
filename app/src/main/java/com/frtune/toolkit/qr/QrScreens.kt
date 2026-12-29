package com.frtune.toolkit.qr

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.frtune.toolkit.App
import com.frtune.toolkit.nfc.FieldKind
import com.frtune.toolkit.pdf.PdfOps
import com.frtune.toolkit.ui.*
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.delay
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors

object QrHistory {
    fun load(): List<String> { val a = JSONArray(App.prefs.getString("qr.hist", "[]")); return List(a.length()) { a.getString(it) } }
    fun add(s: String) = App.prefs.edit().putString("qr.hist", JSONArray((listOf(s) + load().filter { it != s }).take(100)).toString()).apply()
    fun clear() = App.prefs.edit().remove("qr.hist").apply()
}

@Composable
fun QrScreen(startTab: Int = 0) {
    var tab by remember { mutableIntStateOf(startTab) }
    Screen("Códigos QR") {
        Tabs(listOf("Crear", "Leer", "Historial"), tab) { tab = it }
        when (tab) { 0 -> Create(); 1 -> Scan(); else -> History() }
    }
}

@Composable
private fun ColumnScope.Create() {
    val c = LocalContext(); val job = rememberJob()
    var kind by remember { mutableStateOf(QrKind.URL) }
    val v = remember(kind) { mutableStateListOf(*kind.fields.map { it.default }.toTypedArray()) }
    var style by remember { mutableStateOf(TEMPLATES[1]) }
    var part by remember { mutableIntStateOf(0) }
    val ready = kind.fields.indices.all { !kind.fields[it].required || v[it].isNotBlank() }
    val built = remember(kind, v.toList()) { if (ready) runCatching { kind.build(v.toList()) } else null }
    val text = built?.getOrNull() ?: "https://github.com"
    val preview by produceState<Triple<Bitmap?, Boolean, String?>>(Triple(null, true, null), text, style) {
        delay(120)
        value = io { runCatching { QrRenderer.render(text, style, 900).let { Triple(it, QrRenderer.readable(it, text), null) } }.getOrElse { Triple(null, false, errText(it)) } }
    }
    val pickBg = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> if (u != null) job.run("Cargando…") { val b = io { PdfOps.decode({ c.contentResolver.openInputStream(u)!! }, 1400) }; style = style.copy(image = b) } }
    val pickLogo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> if (u != null) job.run("Cargando…") { val b = io { PdfOps.decode({ c.contentResolver.openInputStream(u)!! }, 600) }; style = style.copy(logo = b) } }
    val only = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)

    Scrolling {
        Box(Modifier.fillMaxWidth().padding(top = 8.dp), Alignment.Center) {
            preview.first?.let { Image(it.asImageBitmap(), "Vista previa del código QR", Modifier.widthIn(max = 260.dp).clip(MaterialTheme.shapes.medium)) } ?: Text(preview.third ?: "", color = Bad)
        }
        when {
            !ready -> Text("Ejemplo. Completa los datos para crear el tuyo.", color = Ash)
            built?.isFailure == true -> Text(errText(built.exceptionOrNull()!!), color = Bad)
            preview.first != null && !preview.second -> Text("Este diseño podría no leerse bien. Aumenta el contraste, sube el velo de la imagen o quita el logotipo.", color = Amber)
            else -> Text("Comprobado: se lee correctamente.", color = Good)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val ok = ready && built?.isSuccess == true && preview.first != null
            Button({ job.run("Guardando…") { io { saveImage(c, QrRenderer.render(text, style, 2048)) }; QrHistory.add(text); c.toast("Guardado en Imágenes/FrTune") } }, Modifier.weight(1f), enabled = ok) { Text("Guardar") }
            OutlinedButton({ job.run("Preparando…") { val f = File(shareDir(), "qr.png"); io { f.outputStream().use { QrRenderer.render(text, style, 2048).compress(Bitmap.CompressFormat.PNG, 100, it) } }; QrHistory.add(text); c.share(f, "image/png") } }, Modifier.weight(1f), enabled = ok) { Text("Compartir") }
        }
        Chips(listOf(0, 1, 2, 3), part, { listOf("Contenido", "Plantillas", "Estilo", "Imágenes")[it] }) { part = it }
        when (part) {
            0 -> Panel {
                Chips(QrKind.entries, kind, { it.label }) { kind = it }
                kind.fields.forEachIndexed { i, s ->
                    if (s.kind == FieldKind.CHOICE) { Text(s.label, color = Ash, style = MaterialTheme.typography.labelMedium); Chips(s.choices, s.choices.firstOrNull { it.first == v[i] }, { it.second }) { v[i] = it.first } }
                    else Field(v[i], { v[i] = it }, s.label + if (s.required) "" else " (opcional)", lines = if (s.kind == FieldKind.MULTILINE) 3 else 1,
                        type = when (s.kind) { FieldKind.PHONE -> KeyboardType.Phone; FieldKind.EMAIL -> KeyboardType.Email; FieldKind.URL -> KeyboardType.Uri; else -> KeyboardType.Text })
                }
            }
            1 -> Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TEMPLATES.forEach { t ->
                    val b by produceState<Bitmap?>(null, t) { value = io { QrRenderer.render("https://frtune", t, 260) } }
                    Column(Modifier.clickable { style = t.copy(image = style.image, logo = style.logo, label = style.label, veil = style.veil) }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(108.dp).clip(MaterialTheme.shapes.medium).border(if (style.name == t.name) 3.dp else 0.dp, if (style.name == t.name) Fire else Color.Transparent, MaterialTheme.shapes.medium)) { b?.let { Image(it.asImageBitmap(), t.name, Modifier.fillMaxSize()) } }
                        Text(t.name, color = if (style.name == t.name) Fire else Ash, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            2 -> Panel {
                Label("Módulos"); Chips(Dot.entries, style.dot, { it.label }) { style = style.copy(dot = it) }
                Label("Esquinas"); Chips(Eye.entries, style.eye, { it.label }) { style = style.copy(eye = it) }
                Label("Relleno"); Chips(Fill.entries, style.fill, { it.label }) { style = style.copy(fill = it) }
                Label("Color"); ColorRow(style.fg) { style = style.copy(fg = it) }
                if (style.fill != Fill.SOLID) { Label("Segundo color"); ColorRow(style.fg2) { style = style.copy(fg2 = it) } }
                SwitchRow("Esquinas de otro color", style.eyeColor != null) { style = style.copy(eyeColor = if (it) style.fg else null) }
                style.eyeColor?.let { e -> ColorRow(e) { style = style.copy(eyeColor = it) } }
                Label("Fondo"); ColorRow(style.bg) { style = style.copy(bg = it) }
                Field(style.label, { style = style.copy(label = it.take(40)) }, "Texto inferior (opcional)")
            }
            else -> Panel {
                Item("Imagen de fondo", if (style.image == null) "Elige una foto" else "Pulsa para cambiarla", Icons.Default.Wallpaper, trailing = if (style.image == null) null else ({ IconButton({ style = style.copy(image = null) }) { Icon(Icons.Default.Close, "Quitar imagen") } })) { pickBg.launch(only) }
                if (style.image != null) SliderRow("Velo sobre la imagen", style.veil, 0f..0.9f, "%.0f %%".format(style.veil * 100)) { style = style.copy(veil = it) }
                Item("Logotipo central", if (style.logo == null) "Se dibuja sobre el código" else "Pulsa para cambiarlo", Icons.Default.AddPhotoAlternate, trailing = if (style.logo == null) null else ({ IconButton({ style = style.copy(logo = null) }) { Icon(Icons.Default.Close, "Quitar logotipo") } })) { pickLogo.launch(only) }
            }
        }
    }
}

@Composable private fun Label(s: String) = Text(s, color = Ash, style = MaterialTheme.typography.labelMedium)

fun saveImage(c: android.content.Context, b: Bitmap) {
    val name = "frtune_qr_${System.currentTimeMillis()}.png"
    if (Build.VERSION.SDK_INT >= 29) {
        val v = ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, "image/png"); put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/FrTune") }
        val u = c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: throw IllegalStateException("No se pudo crear la imagen")
        c.contentResolver.openOutputStream(u)!!.use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    } else {
        @Suppress("DEPRECATION") val d = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "FrTune")
        if (c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) throw SecurityException("permite el almacenamiento desde Archivos, o usa Compartir")
        d.mkdirs(); File(d, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        android.media.MediaScannerConnection.scanFile(c, arrayOf(File(d, name).path), null, null)
    }
}

@OptIn(ExperimentalGetImage::class)
@Composable
private fun ColumnScope.Scan() {
    val c = LocalContext(); val job = rememberJob(); val owner = LocalLifecycleOwner.current; val view = androidx.compose.ui.platform.LocalView.current
    var granted by remember { mutableStateOf(c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var result by remember { mutableStateOf<String?>(null) }
    var torch by remember { mutableStateOf(false) }
    var cam by remember { mutableStateOf<Camera?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; if (!it) c.toast("Sin la cámara puedes leer códigos desde una imagen") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) job.run("Leyendo…") { val r = io { val s = BarcodeScanning.getClient(); try { Tasks.await(s.process(InputImage.fromFilePath(c, u))).firstNotNullOfOrNull { it.rawValue } } finally { s.close() } }; if (r == null) c.toast("No hay ningún código en esa imagen") else { result = r; QrHistory.add(r) } }
    }
    val r = result
    if (r != null) { Scrolling { Spacer(Modifier.height(4.dp)); ResultView(r); Button({ result = null }) { Text("Leer otro") } }; return }
    Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black), Alignment.Center) {
        if (!granted) Empty("Necesito la cámara", "Sólo se usa para leer códigos mientras esta pantalla está abierta.") { Button({ ask.launch(Manifest.permission.CAMERA) }) { Text("Permitir cámara") } }
        else {
            val pv = remember { PreviewView(c) }
            DisposableEffect(owner) {
                val exec = Executors.newSingleThreadExecutor(); val scanner = BarcodeScanning.getClient(); val main = ContextCompat.getMainExecutor(c)
                val f = ProcessCameraProvider.getInstance(c); var disposed = false
                f.addListener({
                    if (disposed) return@addListener
                    val p = Preview.Builder().build().also { it.surfaceProvider = pv.surfaceProvider }
                    val a = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    a.setAnalyzer(exec) { x ->
                        val m = x.image
                        if (m == null) x.close() else scanner.process(InputImage.fromMediaImage(m, x.imageInfo.rotationDegrees))
                            .addOnSuccessListener(main) { l -> val s = l.firstNotNullOfOrNull { it.rawValue }; if (s != null && result == null && !disposed) { view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); QrHistory.add(s); result = s } }.addOnCompleteListener { x.close() }
                    }
                    runCatching { f.get().unbindAll(); cam = f.get().bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, p, a) }.onFailure { c.toast("No se puede abrir la cámara") }
                }, main)
                onDispose { disposed = true; runCatching { f.get().unbindAll() }; scanner.close(); exec.shutdown() }
            }
            AndroidView({ pv }, Modifier.fillMaxSize())
            Box(Modifier.size(230.dp).border(3.dp, FlameBrush, MaterialTheme.shapes.large))
        }
    }
    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, Modifier.weight(1f)) { Text("Desde una imagen") }
        if (cam?.cameraInfo?.hasFlashUnit() == true) OutlinedButton({ torch = !torch; cam?.cameraControl?.enableTorch(torch) }, Modifier.weight(1f)) { Text(if (torch) "Apagar luz" else "Encender luz") }
    }
}

@Composable
private fun ResultView(s: String) {
    val c = LocalContext(); val wifi = remember(s) { parseWifi(s) }
    val scheme = s.substringBefore(':', "").lowercase()
    Panel(when { wifi != null -> "Red Wi‑Fi"; scheme == "http" || scheme == "https" -> "Enlace"; s.startsWith("BEGIN:VCARD", true) -> "Contacto"; scheme == "tel" -> "Teléfono"; scheme == "geo" -> "Ubicación"; scheme == "mailto" -> "Correo"; scheme == "smsto" -> "SMS"; else -> "Texto" }) {
        if (wifi != null) { KeyValue("Red", wifi.ssid); KeyValue("Seguridad", wifi.type); if (wifi.pass.isNotEmpty()) KeyValue("Contraseña", wifi.pass) }
        else SelectionContainer { Text(s) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ c.copy(wifi?.pass?.ifEmpty { null } ?: s) }) { Text(if (wifi != null) "Copiar clave" else "Copiar") }
            when {
                wifi != null -> Button({ c.open(Intent(Settings.ACTION_WIFI_SETTINGS)) }) { Text("Abrir Wi‑Fi") }
                scheme in setOf("http", "https", "geo", "mailto", "market") -> Button({ c.open(Intent(Intent.ACTION_VIEW, Uri.parse(s))) }) { Text("Abrir") }
                scheme == "tel" -> Button({ c.open(Intent(Intent.ACTION_DIAL, Uri.parse(s))) }) { Text("Marcar") }
                scheme == "smsto" -> Button({ val p = s.split(':', limit = 3); c.open(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", p[1], null)).putExtra("sms_body", p.getOrElse(2) { "" })) }) { Text("Escribir") }
                s.startsWith("BEGIN:VCARD", true) -> Button({
                    fun g(k: String) = Regex("""(?im)^$k[^:\r\n]*:(.+?)\s*$""").find(s)?.groupValues?.get(1)?.replace("\\,", ",")?.replace("\\;", ";")
                    c.open(Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.RawContacts.CONTENT_TYPE).putExtra(ContactsContract.Intents.Insert.NAME, g("FN")).putExtra(ContactsContract.Intents.Insert.PHONE, g("TEL")).putExtra(ContactsContract.Intents.Insert.EMAIL, g("EMAIL")).putExtra(ContactsContract.Intents.Insert.COMPANY, g("ORG")))
                }) { Text("Guardar contacto") }
            }
        }
    }
}

@Composable
private fun ColumnScope.History() {
    var l by remember { mutableStateOf(QrHistory.load()) }; var sel by remember { mutableStateOf<String?>(null) }
    Scrolling {
        Spacer(Modifier.height(4.dp))
        sel?.let { ResultView(it) }
        if (l.isEmpty()) Empty("Historial vacío", "Aquí verás los códigos que crees o leas.")
        l.forEach { s -> Item(s.lineSequence().first().take(120)) { sel = s } }
        if (l.isNotEmpty()) TextButton({ QrHistory.clear(); l = emptyList(); sel = null }) { Text("Vaciar historial") }
    }
}
