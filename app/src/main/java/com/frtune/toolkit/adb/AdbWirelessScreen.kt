package com.frtune.toolkit.adb

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.ui.*
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Consola del shell ADB inalámbrico. Requiere haber emparejado antes (pantalla «Emparejar ADB»).
 * Usa el PUERTO DE DEPURACIÓN (distinto del de vinculación). Herramientas: comando único (con
 * autocompletado), terminal interactivo (shell v2/PTY), logcat en vivo, captura de pantalla e
 * instalación de APK por red. Sin Shizuku ni root.
 */
@Composable
fun AdbWirelessScreen() {
    val c = LocalContext(); val job = rememberJob()
    var host by remember { mutableStateOf(AdbPrefs.host(c)) }
    var port by remember { mutableStateOf(AdbPrefs.connPort(c)) }
    var conn by remember { mutableStateOf<AdbConnection?>(null) }
    var mode by remember { mutableStateOf("console") }
    val binaries = remember { mutableStateListOf<String>() }
    val log = remember { mutableStateListOf<String>() }

    DisposableEffect(Unit) { onDispose { conn?.close() } }

    Screen("Shell ADB inalámbrico", actions = {
        if (conn != null) IconButton({ conn?.close(); conn = null; mode = "console"; log += "— desconectado —" }) {
            Icon(Icons.Default.LinkOff, "Desconectar")
        }
    }) {
        val cn = conn
        if (cn == null) {
            ConnectForm(host, { host = it }, port, { port = it }, log) { h, p ->
                log.clear(); log += "Conectando a $h:$p…"
                AdbPrefs.saveHost(c, h); AdbPrefs.saveConnPort(c, p.toString())
                job.run("Conectando…") {
                    val conn2 = AdbConnection(h, p)
                    val ok = io { runCatching { conn2.connect(); conn2 }.getOrElse { log += "✗ ${it.message}"; null } }
                    if (ok != null) {
                        conn = ok; log += "✓ Conectado: ${ok.banner.take(120)}"
                        val bins = io { runCatching { AdbCommands.parseBinaries(ok.shell("ls /system/bin /system/xbin /vendor/bin 2>/dev/null")) }.getOrDefault(emptyList()) }
                        binaries.clear(); binaries.addAll(bins)
                    }
                }
            }
            return@Screen
        }
        val tools = listOf("console" to "Consola", "terminal" to "Terminal", "logcat" to "Logcat", "shot" to "Captura", "install" to "Instalar APK")
        Chips(tools, tools.firstOrNull { it.first == mode }, { it.second }, Modifier.padding(12.dp, 8.dp)) { mode = it.first }
        when (mode) {
            "terminal" -> Terminal(cn)
            "logcat" -> LogcatView(cn)
            "shot" -> ScreenshotView(cn, c, job)
            "install" -> InstallView(cn, c, job)
            else -> OneShotConsole(cn, job, c, binaries)
        }
    }
}

@Composable
private fun ColumnScope.ConnectForm(
    host: String, onHost: (String) -> Unit, port: String, onPort: (String) -> Unit,
    log: List<String>, onConnect: (String, Int) -> Unit,
) {
    Scrolling {
        DiscoverPanel(AdbDiscovery.CONNECT) { h, p -> onHost(h); onPort(p.toString()) }
        Panel("Conectar") {
            Text("Empareja primero en «Emparejar ADB». Luego usa la IP y el PUERTO DE DEPURACIÓN que muestra la pantalla principal de Depuración inalámbrica (no el de vinculación).", color = Ash)
            Field(host, onHost, "IP (p. ej. 192.168.1.50)")
            Field(port, { onPort(it.filter(Char::isDigit)) }, "Puerto de depuración (p. ej. 41234)")
        }
        Button(
            onClick = { port.toIntOrNull()?.let { onConnect(host.trim(), it) } },
            enabled = host.isNotBlank() && port.isNotBlank(),
            modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp)
        ) { Text("Conectar") }
        if (log.isNotEmpty()) Panel("Estado") { log.forEach { Mono(it) } }
    }
}

@Composable
private fun ColumnScope.OneShotConsole(cn: AdbConnection, job: Job, ctx: Context, binaries: List<String>) {
    var cmd by remember { mutableStateOf("") }
    val out = remember { mutableStateListOf<String>() }
    val history = remember { mutableStateListOf<String>().apply { addAll(AdbPrefs.history(ctx)) } }
    val st = rememberLazyListState()
    LaunchedEffect(out.size) { if (out.isNotEmpty()) st.scrollToItem(out.lastIndex) }

    fun run(x: String) {
        if (x.isBlank()) return
        cmd = ""; out += "$ $x"
        AdbPrefs.pushHistory(ctx, x); history.remove(x); history.add(x)
        job.run("Ejecutando…") {
            val r = io { runCatching { cn.shell(x) }.getOrElse { "error: ${it.message}" } }
            r.trimEnd().takeIf { it.isNotEmpty() }?.lines()?.let { out += it }
        }
    }

    SelectionContainer(Modifier.weight(1f)) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), st) { items(out.size) { Mono(out[it]) } }
    }
    val suggestions = remember(cmd, binaries.size, history.size) { AdbCommands.complete(cmd, binaries, history).filter { it != cmd } }
    if (suggestions.isNotEmpty()) Chips(suggestions, null, { it }, Modifier.padding(horizontal = 12.dp)) { cmd = it }
    Row(Modifier.padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Field(cmd, { cmd = it }, "Comando (p. ej. getprop ro.product.model)", Modifier.weight(1f))
        IconButton({ run(cmd) }, enabled = cmd.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Ejecutar") }
    }
}

@Composable
private fun ColumnScope.Terminal(cn: AdbConnection) {
    val main = remember { Handler(Looper.getMainLooper()) }
    var buffer by remember { mutableStateOf("") }
    var line by remember { mutableStateOf("") }
    var session by remember { mutableStateOf<AdbConnection.ShellV2?>(null) }
    val scroll = rememberScrollState()

    DisposableEffect(cn) {
        val s = cn.openShellV2(null,
            onData = { data, _ -> main.post { buffer = (buffer + String(data, Charsets.UTF_8)).takeLast(40_000) } },
            onExit = { code -> main.post { buffer += "\n— sesión terminada (código $code) —\n" } })
        s.resize(25, 80); session = s
        onDispose { s.close() }
    }
    LaunchedEffect(buffer) { scroll.scrollTo(scroll.maxValue) }

    SelectionContainer(Modifier.weight(1f).padding(horizontal = 12.dp)) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            Text(buffer, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton({ session?.stdin(byteArrayOf(3)) }) { Text("⌃C") }
    }
    Row(Modifier.padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Field(line, { line = it }, "Entrada (Enter envía)", Modifier.weight(1f))
        IconButton({ session?.stdin((line + "\n").toByteArray()); line = "" }) { Icon(Icons.AutoMirrored.Filled.Send, "Enviar") }
    }
}

@Composable
private fun ColumnScope.LogcatView(cn: AdbConnection) {
    val main = remember { Handler(Looper.getMainLooper()) }
    var filter by remember { mutableStateOf("") }
    var applied by remember { mutableStateOf("") }
    var buffer by remember { mutableStateOf("") }
    val scroll = rememberScrollState()

    DisposableEffect(applied) {
        buffer = ""
        val svc = "shell:logcat -v time" + if (applied.isNotBlank()) " $applied" else ""
        val s = cn.openRaw(svc,
            onData = { data -> main.post { buffer = (buffer + String(data, Charsets.UTF_8)).takeLast(60_000) } },
            onClose = {})
        onDispose { s.close() }
    }
    LaunchedEffect(buffer) { scroll.scrollTo(scroll.maxValue) }

    Row(Modifier.padding(12.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Field(filter, { filter = it }, "Filtro logcat (p. ej. *:E o MiTag:D *:S)", Modifier.weight(1f))
        TextButton({ applied = filter.trim() }) { Text("Aplicar") }
    }
    SelectionContainer(Modifier.weight(1f).padding(horizontal = 12.dp)) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            Text(buffer.ifEmpty { "Escuchando logcat en vivo…" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
    Row(Modifier.padding(16.dp, 4.dp)) {
        OutlinedButton({ buffer = "" }) { Text("Limpiar vista") }
    }
}

@Composable
private fun ColumnScope.ScreenshotView(cn: AdbConnection, ctx: Context, job: Job) {
    var png by remember { mutableStateOf<ByteArray?>(null) }
    var msg by remember { mutableStateOf("") }
    Scrolling {
        Button({
            msg = ""
            job.run("Capturando…") {
                val bytes = io { runCatching { cn.execCollect("exec:screencap -p") }.getOrElse { msg = "error: ${it.message}"; ByteArray(0) } }
                png = bytes.takeIf { it.isNotEmpty() && BitmapFactory.decodeByteArray(it, 0, it.size) != null }
                    .also { if (it == null && msg.isEmpty()) msg = "No se pudo decodificar la imagen (${bytes.size} bytes)" }
            }
        }, Modifier.fillMaxWidth()) { Text("Capturar pantalla") }

        png?.let { bytes ->
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { bmp ->
                Image(bmp.asImageBitmap(), "Captura", Modifier.fillMaxWidth())
                Button({
                    val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: ctx.filesDir
                    val f = File(dir, "frtune-${System.currentTimeMillis()}.png")
                    runCatching { f.writeBytes(bytes) }
                        .onSuccess { msg = "Guardada en ${f.absolutePath}"; ctx.toast("Guardada") }
                        .onFailure { msg = "error al guardar: ${it.message}" }
                }, Modifier.fillMaxWidth()) { Text("Guardar PNG") }
            }
        }
        if (msg.isNotEmpty()) Mono(msg)
    }
}

@Composable
private fun ColumnScope.InstallView(cn: AdbConnection, ctx: Context, job: Job) {
    var uri by remember { mutableStateOf<Uri?>(null) }
    var name by remember { mutableStateOf("") }
    var size by remember { mutableStateOf(-1L) }
    var reinstall by remember { mutableStateOf(true) }
    var progress by remember { mutableStateOf(0L) }
    var result by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) {
            uri = u; result = ""; progress = 0
            val (n, s) = queryApk(ctx, u); name = n; size = s
        }
    }
    Scrolling {
        Panel("Instalar APK por red") {
            Text("Elige un APK del dispositivo (donde corre FrTune) y se instala en el móvil conectado por ADB, en streaming (cmd package install).", color = Ash)
            Button({ picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream", "*/*")) }, Modifier.fillMaxWidth()) {
                Text(if (name.isEmpty()) "Elegir APK" else name)
            }
            if (uri != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(reinstall, { reinstall = it }); Text("Reinstalar (-r)")
                }
                Button(
                    onClick = {
                        val u = uri ?: return@Button
                        running = true; result = ""; progress = 0
                        job.run("Instalando…") {
                            val r = io {
                                runCatching {
                                    val bytes = if (size >= 0) null else ctx.contentResolver.openInputStream(u)!!.use { it.readBytes() }
                                    val realSize = if (size >= 0) size else bytes!!.size.toLong()
                                    val svc = "exec:cmd package install" + (if (reinstall) " -r" else "") + " -S $realSize"
                                    val input = bytes?.let { ByteArrayInputStream(it) } ?: ctx.contentResolver.openInputStream(u)!!
                                    input.use { cn.execStream(svc, it, realSize) { p -> progress = p } }
                                }.getOrElse { "error: ${it.message}" }
                            }
                            result = r.trim().ifEmpty { "(sin salida)" }
                            running = false
                        }
                    },
                    enabled = !running, modifier = Modifier.fillMaxWidth()
                ) { Text("Instalar") }
                if (size >= 0) Text("Tamaño: ${size / 1024} KiB", color = Ash)
                if (running && size > 0) LinearProgressIndicator({ (progress.toFloat() / size).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
            }
            if (result.isNotEmpty()) Mono(result)
        }
    }
}

private fun queryApk(ctx: Context, uri: Uri): Pair<String, Long> {
    var name = "app.apk"; var size = -1L
    runCatching {
        ctx.contentResolver.query(uri, null, null, null, null)?.use { cur ->
            if (cur.moveToFirst()) {
                cur.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = cur.getString(it) ?: name }
                cur.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cur.isNull(it) }?.let { size = cur.getLong(it) }
            }
        }
    }
    return name to size
}
