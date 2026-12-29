package com.frtune.toolkit.term

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.ui.*

/**
 * Terminal local embebida en FrTune: un shell del sistema dentro del sandbox de la app, sin
 * Termux, sin root y sin PC. Primer paso hacia un entorno Linux propio (el siguiente es Kali
 * rootless por proot).
 */
@Composable
fun LocalTerminalScreen() {
    val c = LocalContext()
    val main = remember { Handler(Looper.getMainLooper()) }
    var buffer by remember { mutableStateOf("") }
    var line by remember { mutableStateOf("") }
    var shell by remember { mutableStateOf<LocalShell?>(null) }
    var alive by remember { mutableStateOf(true) }
    val scroll = rememberScrollState()

    DisposableEffect(Unit) {
        val home = c.filesDir.resolve("home").apply { mkdirs() }
        val s = runCatching {
            LocalShell(home,
                onData = { d -> main.post { buffer = (buffer + String(d, Charsets.UTF_8)).takeLast(60_000) } },
                onExit = { code -> main.post { buffer += "\n— shell terminado (código $code) —\n"; alive = false } })
        }.getOrElse { main.post { buffer = "No se pudo iniciar el shell: ${it.message}" }; null }
        shell = s
        onDispose { s?.close() }
    }
    LaunchedEffect(buffer) { scroll.scrollTo(scroll.maxValue) }

    fun send() {
        val cmd = line; line = ""
        buffer += "$ $cmd\n"
        shell?.send(cmd)
    }

    Screen("Terminal local") {
        Text("Shell del sistema dentro de FrTune (UID de la app, sin root). Sin PTY: sin prompt ni colores. Siguiente paso: Kali rootless por proot.",
            color = Ash, modifier = Modifier.padding(12.dp, 6.dp), style = MaterialTheme.typography.bodySmall)
        SelectionContainer(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                Text(buffer.ifEmpty { "Escribe un comando (p. ej. id, ls -la, getprop)…" },
                    fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(Modifier.padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(line, { line = it }, "Comando", Modifier.weight(1f))
            IconButton({ send() }, enabled = alive) { Icon(Icons.AutoMirrored.Filled.Send, "Ejecutar") }
        }
    }
}
