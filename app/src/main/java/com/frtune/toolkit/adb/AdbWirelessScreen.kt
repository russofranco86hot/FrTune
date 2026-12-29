package com.frtune.toolkit.adb

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.ui.*

/**
 * Consola del shell ADB inalámbrico. Requiere haber emparejado antes (pantalla «Emparejar ADB»).
 * Aquí se usa el PUERTO DE DEPURACIÓN (el de la pantalla principal de Depuración inalámbrica,
 * distinto del de vinculación). Sin Shizuku ni root.
 */
@Composable
fun AdbWirelessScreen() {
    val c = LocalContext(); val job = rememberJob()
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var conn by remember { mutableStateOf<AdbConnection?>(null) }
    var cmd by remember { mutableStateOf("") }
    val log = remember { mutableStateListOf<String>() }
    val st = rememberLazyListState()
    LaunchedEffect(log.size) { if (log.isNotEmpty()) st.scrollToItem(log.lastIndex) }
    DisposableEffect(Unit) { onDispose { conn?.close() } }

    fun send(x: String) {
        val cn = conn ?: return
        if (x.isBlank()) return
        cmd = ""; log += "$ $x"
        job.run("Ejecutando…") {
            val r = io { runCatching { cn.shell(x) }.getOrElse { "error: ${it.message}" } }
            r.trimEnd().takeIf { it.isNotEmpty() }?.lines()?.let { log += it }
        }
    }

    Screen("Shell ADB inalámbrico", actions = {
        if (conn != null) IconButton({ conn?.close(); conn = null; log += "— desconectado —" }) { Icon(Icons.Default.LinkOff, "Desconectar") }
    }) {
        if (conn == null) {
            Scrolling {
                Panel("Conectar") {
                    Text("Empareja primero en «Emparejar ADB». Luego usa la IP y el PUERTO DE DEPURACIÓN que muestra la pantalla principal de Depuración inalámbrica (no el de vinculación).", color = Ash)
                    Field(host, { host = it }, "IP (p. ej. 192.168.1.50)")
                    Field(port, { port = it.filter(Char::isDigit) }, "Puerto de depuración (p. ej. 41234)")
                }
                Button(
                    onClick = {
                        val p = port.toIntOrNull() ?: return@Button
                        log.clear(); log += "Conectando a $host:$p…"
                        job.run("Conectando…") {
                            val cn = AdbConnection(host.trim(), p)
                            val ok = io { runCatching { cn.connect(); cn }.getOrElse { log += "✗ ${it.message}"; null } }
                            if (ok != null) { conn = ok; log += "✓ Conectado: ${ok.banner.take(120)}" }
                        }
                    },
                    enabled = host.isNotBlank() && port.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp)
                ) { Text("Conectar") }
                if (log.isNotEmpty()) Panel("Estado") { log.forEach { Mono(it) } }
            }
            return@Screen
        }
        SelectionContainer(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), st) { items(log.size) { Mono(log[it]) } }
        }
        Row(Modifier.padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(cmd, { cmd = it }, "Comando (p. ej. getprop ro.product.model)", Modifier.weight(1f))
            IconButton({ send(cmd) }, enabled = cmd.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Ejecutar") }
        }
    }
}
