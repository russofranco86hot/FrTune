package com.frtune.toolkit.tools

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.pdf.PdfSession
import com.frtune.toolkit.ui.*
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object FileOps {
    fun free(dir: File, name: String): File { var f = File(dir, name); var i = 1; val b = name.substringBeforeLast('.', name); val e = name.substringAfterLast('.', "").let { if (it.isEmpty() || it == name) "" else ".$it" }; while (f.exists()) f = File(dir, "$b (${i++})$e"); return f }

    fun paste(src: List<File>, dir: File, move: Boolean) = src.forEach { s ->
        require(!(s.isDirectory && (dir.canonicalPath + "/").startsWith(s.canonicalPath + "/"))) { "No se puede copiar una carpeta dentro de sí misma" }
        if (move && s.parentFile == dir) return@forEach
        val d = free(dir, s.name)
        if (move && s.renameTo(d)) return@forEach
        // Sólo se borra el origen cuando la copia terminó sin errores
        if (!s.copyRecursively(d, false)) throw IllegalStateException("No se pudo copiar ${s.name}")
        if (move && !s.deleteRecursively()) throw IllegalStateException("Se copió ${s.name}, pero no se pudo borrar el original")
    }

    fun zip(src: List<File>, out: File) = ZipOutputStream(out.outputStream().buffered()).use { z ->
        src.forEach { s -> s.walkTopDown().forEach { f -> val n = f.relativeTo(s.parentFile!!).path; if (f.isDirectory) { z.putNextEntry(ZipEntry("$n/")); z.closeEntry() } else if (f != out) { z.putNextEntry(ZipEntry(n)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() } } }
    }

    fun unzip(f: File, dir: File) {
        val root = dir.canonicalPath + "/"
        ZipInputStream(f.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break; val o = File(dir, e.name)
                // Impide que una entrada con ../ escriba fuera de la carpeta de destino
                if (!(o.canonicalPath + if (e.isDirectory) "/" else "").startsWith(root)) throw SecurityException("El ZIP contiene rutas no permitidas")
                if (e.isDirectory) o.mkdirs() else { o.parentFile?.mkdirs(); o.outputStream().use { z.copyTo(it) } }
            }
        }
    }

    fun size(f: File): Long = if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FilesScreen() {
    val c = LocalContext(); val nav = LocalNav.current; val job = rememberJob(); val home = remember { Environment.getExternalStorageDirectory() }
    fun allowed() = if (Build.VERSION.SDK_INT >= 30) runCatching { Environment.isExternalStorageManager() }.getOrDefault(false) else c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    var ok by remember { mutableStateOf(allowed()) }; val again by onResumeValue { allowed() }; LaunchedEffect(again) { ok = again }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ok = allowed() }
    if (!ok) { Screen("Archivos") { Empty("Acceso a archivos", "Para explorar y organizar el almacenamiento, FrTune necesita permiso para gestionar archivos.") { Button({ if (Build.VERSION.SDK_INT >= 30) c.open(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${c.packageName}"))) else ask.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)) }) { Text("Permitir") } } }; return }

    var dir by remember { mutableStateOf(home) }; var sel by remember { mutableStateOf(emptySet<File>()) }; var clip by remember { mutableStateOf<Pair<List<File>, Boolean>?>(null) }
    var tick by remember { mutableIntStateOf(0) }; var sort by remember { mutableIntStateOf(0) }; var dlg by remember { mutableStateOf("") }; var sizes by remember { mutableStateOf<Map<File, Long>>(emptyMap()) }
    val list by produceState<List<File>?>(null, dir, tick, sort, sizes) { value = io { dir.listFiles()?.sortedWith(compareBy<File> { sort != 1 && !it.isDirectory }.then(when (sort) { 1 -> compareByDescending { sizes[it] ?: it.length() }; 2 -> compareByDescending { it.lastModified() }; else -> compareBy { it.name.lowercase() } })) ?: emptyList() } }
    fun enter(f: File) { dir = f; sel = emptySet(); sizes = emptyMap(); if (sort == 1) sort = 0 }
    val back = { if (sel.isNotEmpty()) sel = emptySet() else if (dir != home && dir.parentFile != null) enter(dir.parentFile!!) else nav?.popBackStack(); Unit }
    BackHandler { back() }
    fun act(t: String, b: () -> Unit) = job.run(t) { try { io { b() } } finally { sel = emptySet(); tick++ } }
    fun open(f: File) {
        val ext = f.extension.lowercase(); val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        if (ext == "pdf") { PdfSession.incoming = Uri.fromFile(f); nav?.navigate("pdf") }
        else job.run("Abriendo…") { val t = File(shareDir(), f.name); io { f.copyTo(t, true) }; c.open(Intent(Intent.ACTION_VIEW).setDataAndType(c.fileUri(t), mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
    }
    when (dlg) {
        "new" -> PromptDialog("Nueva carpeta", "Nombre", confirm = "Crear", onDismiss = { dlg = "" }) { n -> if (n.isNotBlank() && '/' !in n) { if (!File(dir, n).mkdir()) c.toast("No se pudo crear"); tick++ } }
        "ren" -> { val f = sel.first(); PromptDialog("Cambiar nombre", "Nombre", f.name, "Cambiar", onDismiss = { dlg = "" }) { n -> val t = File(dir, n); if (n.isBlank() || '/' in n || t.exists() || !f.renameTo(t)) c.toast("No se pudo cambiar el nombre"); sel = emptySet(); tick++ } }
        "del" -> { val s = sel; Confirm("Eliminar ${s.size} elementos", s.take(5).joinToString("\n") { it.name } + "\n\nNo se puede deshacer.", "Eliminar", { dlg = "" }) { act("Eliminando…") { s.forEach { if (!it.deleteRecursively()) throw IllegalStateException("No se pudo eliminar ${it.name}") } } } }
    }
    Screen(if (sel.isEmpty()) if (dir == home) "Archivos" else dir.name else "${sel.size} seleccionados", onBack = back, actions = {
        if (sel.isEmpty()) { IconButton({ dlg = "new" }) { Icon(Icons.Default.CreateNewFolder, "Nueva carpeta") }
            IconButton({ job.run("Calculando tamaños…") { val m = io { dir.listFiles().orEmpty().associateWith { FileOps.size(it) } }; sizes = m; sort = 1 } }) { Icon(Icons.Default.DataUsage, "Analizar espacio") }
            IconButton({ sort = if (sort == 2) 0 else 2 }) { Icon(Icons.AutoMirrored.Filled.Sort, "Ordenar por ${if (sort == 2) "nombre" else "fecha"}") } }
        else { val s = sel.toList()
            IconButton({ clip = s to false; sel = emptySet() }) { Icon(Icons.Default.ContentCopy, "Copiar") }; IconButton({ clip = s to true; sel = emptySet() }) { Icon(Icons.Default.ContentCut, "Mover") }
            IconButton({ act("Comprimiendo…") { FileOps.zip(s, FileOps.free(dir, (if (s.size == 1) s[0].nameWithoutExtension else "archivos") + ".zip")) } }) { Icon(Icons.Default.FolderZip, "Comprimir") }
            if (s.size == 1) IconButton({ dlg = "ren" }) { Icon(Icons.Default.Edit, "Cambiar nombre") }; IconButton({ dlg = "del" }) { Icon(Icons.Default.Delete, "Eliminar") } }
    }) {
        Text(dir.path, Modifier.padding(16.dp, 4.dp), color = Ash, style = MaterialTheme.typography.bodySmall)
        clip?.let { (f, mv) -> Row(Modifier.padding(16.dp, 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button({ val d = dir; clip = null; act(if (mv) "Moviendo…" else "Copiando…") { FileOps.paste(f, d, mv) } }) { Text("${if (mv) "Mover" else "Copiar"} aquí (${f.size})") }; TextButton({ clip = null }) { Text("Cancelar") } } }
        if (list?.isEmpty() == true) Empty("Carpeta vacía", if (dir.canRead()) "No hay archivos aquí." else "Android no permite ver esta carpeta.")
        LazyColumn(Modifier.weight(1f)) { items(list.orEmpty(), { it.path }) { f ->
            val on = f in sel; val toggle = { sel = if (on) sel - f else sel + f }
            Item(f.name, (sizes[f]?.let { bytes(it) } ?: if (f.isDirectory) "Carpeta" else bytes(f.length())) + " · " + dateTime(f.lastModified()), if (on) Icons.Default.CheckCircle else if (f.isDirectory) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, if (f.isDirectory || on) Fire else Ash,
                Modifier.combinedClickable(onLongClick = toggle) { if (sel.isNotEmpty()) toggle() else if (f.isDirectory) enter(f) else open(f) },
                trailing = if (f.extension.equals("zip", true) && sel.isEmpty()) ({ TextButton({ act("Descomprimiendo…") { val d = FileOps.free(dir, f.nameWithoutExtension); d.mkdirs(); FileOps.unzip(f, d) } }) { Text("Extraer") } }) else null)
        } }
    }
}
