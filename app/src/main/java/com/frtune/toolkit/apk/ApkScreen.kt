package com.frtune.toolkit.apk

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.net.AppPicker
import com.frtune.toolkit.ui.*
import java.io.File

/** Inspector de APK: identidad, contenido y clases (desensambladas a smali) en el dispositivo. */
@Composable
fun ApkScreen() {
    val c = LocalContext(); val job = rememberJob()
    var apk by remember { mutableStateOf<ApkInfo?>(null) }
    var pickApp by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    var classes by remember { mutableStateOf<List<String>?>(null) }
    var q by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<String?>(null) }
    var codeMode by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selected, codeMode, apk) {
        val a = apk; val name = selected
        if (a != null && name != null) { code = null; code = io { if (codeMode == 0) ApkInspect.smali(a.path, name) else ApkJadx.java(a.path, name) } }
    }
    DisposableEffect(Unit) { onDispose { ApkJadx.close() } }

    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        tab = 0; classes = null; q = ""
        job.run("Leyendo APK…") {
            apk = io {
                val dst = File(c.cacheDir, "inspect.apk")
                c.contentResolver.openInputStream(uri)?.use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
                ApkInspect.info(c, dst.absolutePath)
            }
        }
    }

    if (pickApp) AppPicker(emptySet(), { pickApp = false }, single = true) { sel ->
        pickApp = false
        val pkg = sel.firstOrNull() ?: return@AppPicker
        job.run("Leyendo APK…") { apk = io { runCatching { c.packageManager.getApplicationInfo(pkg, 0).sourceDir }.getOrNull()?.let { ApkInspect.info(c, it) } } }
    }

    selected?.let { BackHandler { selected = null; code = null } }

    Screen("Inspector de APK", actions = {
        apk?.let { IconButton({ apk = null; classes = null; selected = null; code = null; ApkJadx.close() }) { Icon(Icons.Default.Close, "Cerrar APK") } }
    }) {
        val a = apk
        when {
            a == null -> Scrolling {
                Panel("Elige un APK") {
                    Item("Aplicación instalada", "Inspecciona el APK de una app del dispositivo") { pickApp = true }
                    Item("Archivo .apk", "Abre un APK del almacenamiento") { openFile.launch("application/vnd.android.package-archive") }
                    Text("Verás su identidad, permisos, componentes, firma, el manifiesto descodificado, el contenido del paquete y el código de sus clases (smali o Java descompilado).", color = Ash)
                }
            }
            selected != null -> ClassViewer(selected!!, codeMode, code, { codeMode = it }, { selected = null; code = null }) { code?.let { c.copy(it) } }
            else -> {
                Text(a.label, Modifier.padding(16.dp, 8.dp, 16.dp, 0.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(a.pkg, Modifier.padding(16.dp, 0.dp), color = Ash, style = MaterialTheme.typography.bodySmall)
                Tabs(listOf("Resumen", "Manifiesto", "Contenido", "Clases"), tab) { tab = it; if (it == 3 && classes == null) job.run("Leyendo clases…") { classes = io { runCatching { ApkInspect.classes(a.path) }.getOrElse { emptyList() } } } }
                when (tab) {
                    0 -> Overview(a)
                    1 -> Manifest(a)
                    2 -> Contents(a)
                    3 -> ClassList(classes, q, { q = it }) { name -> codeMode = 0; selected = name }
                }
            }
        }
    }
}

@Composable private fun ColumnScope.ClassViewer(name: String, mode: Int, code: String?, onMode: (Int) -> Unit, onBack: () -> Unit, onCopy: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(8.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver") }
        Text(name.substringAfterLast('.'), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
        IconButton(onCopy) { Icon(Icons.Default.ContentCopy, "Copiar") }
    }
    Tabs(listOf("Smali", "Java"), mode, onMode)
    if (code == null) Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() }
    else SelectionContainer(Modifier.weight(1f)) { LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) { val lines = code.lines(); items(lines.size) { Mono(lines[it]) } } }
}

@Composable private fun ColumnScope.Manifest(a: ApkInfo) {
    val text by produceState<String?>(null, a.path) { value = io { ApkJadx.manifest(a.path) } }
    val t = text
    if (t == null) { Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() }; return }
    SelectionContainer(Modifier.weight(1f)) { LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) { val lines = t.lines(); items(lines.size) { Mono(lines[it]) } } }
}

@Composable private fun ColumnScope.Overview(a: ApkInfo) = Scrolling {
    Panel("Identidad") {
        KeyValue("Paquete", a.pkg); KeyValue("Versión", "${a.versionName} (${a.versionCode})")
        KeyValue("SDK mínimo", a.minSdk.toString()); KeyValue("SDK objetivo", a.targetSdk.toString())
        KeyValue("Tamaño", human(a.size))
    }
    a.signer?.let { Panel("Firma") { Mono(it) } }
    Section("Permisos (${a.permissions.size})", a.permissions)
    Section("Actividades (${a.activities.size})", a.activities)
    Section("Servicios (${a.services.size})", a.services)
    Section("Receptores (${a.receivers.size})", a.receivers)
    Section("Proveedores (${a.providers.size})", a.providers)
}

@Composable private fun Section(title: String, items: List<String>) {
    if (items.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Panel(title) {
        (if (open) items else items.take(6)).forEach { Mono(it) }
        if (items.size > 6) TextButton({ open = !open }) { Text(if (open) "Ver menos" else "Ver ${items.size - 6} más") }
    }
}

@Composable private fun ColumnScope.Contents(a: ApkInfo) {
    val entries by produceState<List<Pair<String, Long>>?>(null, a.path) { value = io { runCatching { ApkInspect.entries(a.path) }.getOrElse { emptyList() } } }
    val list = entries
    if (list == null) { Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() }; return }
    LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp)) {
        items(list.size) { val (n, s) = list[it]; KeyValue(human(s), n) }
    }
}

@Composable private fun ColumnScope.ClassList(classes: List<String>?, q: String, onQ: (String) -> Unit, onOpen: (String) -> Unit) {
    if (classes == null) { Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() }; return }
    Field(q, onQ, "Buscar clase", Modifier.fillMaxWidth().padding(16.dp, 4.dp))
    val shown = remember(q, classes) { if (q.isBlank()) classes else classes.filter { it.contains(q, true) } }
    if (shown.isEmpty()) { Empty("Sin clases", "Este APK no tiene clases DEX o no coincide la búsqueda."); return }
    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
        items(shown.size) { val n = shown[it]; Item(n.substringAfterLast('.'), n.substringBeforeLast('.', "")) { onOpen(n) } }
    }
}

private fun human(b: Long) = if (b < 1024) "$b B" else if (b < 1048576) "${b / 1024} KB" else "%.1f MB".format(b / 1048576f)
