package com.frtune.toolkit.adb

import android.os.Handler
import android.os.Looper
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import android.content.Context
import com.frtune.toolkit.ui.*

/**
 * Consola del shell ADB inalámbrico. Requiere haber emparejado antes (pantalla «Emparejar ADB»).
 * Aquí se usa el PUERTO DE DEPURACIÓN (el de la pantalla principal de Depuración inalámbrica,
 * distinto del de vinculación). Dos modos: comando único (con autocompletado) y terminal
 * interactivo (shell v2, PTY). Sin Shizuku ni root.
 */
@Composable
fun AdbWirelessScreen() {
    val c = LocalContext(); val job = rememberJob()
    var host by remember { mutableStateOf(AdbPrefs.host(c)) }
    var port by remember { mutableStateOf(AdbPrefs.connPort(c)) }
    var conn by remember { mutableStateOf<AdbConnection?>(null) }
    var interactive by remember { mutableStateOf(false) }
    val binaries = remember { mutableStateListOf<String>() }
    val log = remember { mutableStateListOf<String>() }

    DisposableEffect(Unit) { onDispose { conn?.close() } }

    Screen("Shell ADB inalámbrico", actions = {
        if (conn != null) IconButton({ conn?.close(); conn = null; interactive = false; log += "— desconectado —" }) {
            Icon(Icons.Default.LinkOff, "Desconectar")
        }
    }) {
        val cn = conn
        when {
            cn == null -> ConnectForm(host, { host = it }, port, { port = it }, log) { h, p ->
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
            interactive -> Terminal(cn) { interactive = false }
            else -> {
                Column(Modifier.weight(1f)) {
                    Button({ interactive = true }, Modifier.fillMaxWidth().padding(16.dp, 8.dp)) { Text("Abrir terminal interactivo (shell v2)") }
                    OneShotConsole(cn, job, c, binaries)
                }
            }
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
    val suggestions = remember(cmd, binaries.size, history.size) {
        AdbCommands.complete(cmd, binaries, history).filter { it != cmd }
    }
    if (suggestions.isNotEmpty()) {
        Chips(suggestions, null, { it }, Modifier.padding(horizontal = 12.dp)) { cmd = it }
    }
    Row(Modifier.padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Field(cmd, { cmd = it }, "Comando (p. ej. getprop ro.product.model)", Modifier.weight(1f))
        IconButton({ run(cmd) }, enabled = cmd.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Ejecutar") }
    }
}

@Composable
private fun ColumnScope.Terminal(cn: AdbConnection, onExit: () -> Unit) {
    val main = remember { Handler(Looper.getMainLooper()) }
    var buffer by remember { mutableStateOf("") }
    var line by remember { mutableStateOf("") }
    var session by remember { mutableStateOf<AdbConnection.ShellV2?>(null) }
    val scroll = rememberScrollState()

    DisposableEffect(cn) {
        val s = cn.openShellV2(
            command = null,
            onData = { data, _ -> main.post { buffer = (buffer + String(data, Charsets.UTF_8)).takeLast(40_000) } },
            onExit = { code -> main.post { buffer += "\n— sesión terminada (código $code) —\n" } },
        )
        s.resize(25, 80)
        session = s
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
        Spacer(Modifier.width(8.dp))
        OutlinedButton({ session?.close(); onExit() }) { Text("Cerrar") }
    }
    Row(Modifier.padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Field(line, { line = it }, "Entrada (se envía con Enter)", Modifier.weight(1f))
        IconButton({ session?.stdin((line + "\n").toByteArray()); line = "" }) { Icon(Icons.AutoMirrored.Filled.Send, "Enviar") }
    }
}
