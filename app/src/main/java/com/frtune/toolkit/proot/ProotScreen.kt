package com.frtune.toolkit.proot

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.ui.*
import java.net.HttpURLConnection
import java.net.URL

private const val DISTRO = "rootfs"

/**
 * Linux rootless dentro de FrTune por proot (sin Termux, sin root, sin PC). Se instala un rootfs
 * (Kali/Debian/Alpine) importando un `.tar.xz` o descargándolo, y se abre una shell de Linux.
 * Para herramientas de Kali: dentro, `apt update && apt install nmap …`.
 */
@Composable
fun ProotScreen() {
    val c = LocalContext(); val job = rememberJob()
    val main = remember { Handler(Looper.getMainLooper()) }
    var installed by remember { mutableStateOf(ProotEngine.isInstalled(c, DISTRO)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }

    fun install(open: () -> java.io.InputStream, xz: Boolean) {
        busy = true; status = "Instalando…"
        job.run("Instalando rootfs…") {
            val dir = ProotEngine.rootfsDir(c, DISTRO)
            val r = io {
                runCatching { open().use { RootfsManager.install(dir, it, xz) { n -> main.post { status = "Extraídas $n entradas…" } } } }
            }
            busy = false
            r.onSuccess { status = "✓ Instalado ($it entradas)"; installed = ProotEngine.isInstalled(c, DISTRO) }
             .onFailure { status = "✗ ${it.message}" }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? ->
        if (u != null) install({ c.contentResolver.openInputStream(u)!! }, u.toString().endsWith(".xz") || u.toString().contains("xz"))
    }

    if (!installed) {
        Screen("Linux (proot)") {
            Scrolling {
                Panel("Instalar un rootfs de Linux") {
                    Text("FrTune trae proot compilado desde fuente (sin Termux ni root). Falta un rootfs (el sistema de archivos de la distro). Impórtalo o descárgalo; luego tendrás una shell de Linux y, con apt, herramientas de Kali.", color = Ash)
                    Text("Arquitectura de este dispositivo: ${ProotEngine.distroArch()}", color = Ash)
                }
                Panel("Diagnóstico · ¿funciona proot aquí?") {
                    Text("Comprueba que proot arranca en tu dispositivo SIN descargar nada (usa el propio Android como raíz). Hazlo antes de bajar un rootfs grande.", color = Ash)
                    Button({
                        busy = true; status = "Probando proot…"
                        job.run("Diagnóstico proot…") { val r = io { ProotEngine.diagnose(c) }; busy = false; status = r }
                    }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Probar que proot funciona") }
                }
                Panel("Opción A · Importar .tar.xz") {
                    Text("Descarga un rootfs (p. ej. de proot-distro: kali/debian/alpine para ${ProotEngine.distroArch()}) y selecciónalo aquí.", color = Ash)
                    Button({ picker.launch(arrayOf("*/*")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Importar rootfs (.tar.xz)") }
                }
                Panel("Opción B · Descargar por URL") {
                    Field(url, { url = it }, "URL del rootfs (.tar.xz)")
                    Button(
                        onClick = {
                            val u = url.trim().ifBlank { return@Button }
                            install({ (URL(u).openConnection() as HttpURLConnection).apply { instanceFollowRedirects = true; connectTimeout = 30000; readTimeout = 60000; setRequestProperty("User-Agent", "FrTune") }.inputStream }, u.endsWith(".xz"))
                        },
                        enabled = !busy && url.isNotBlank(), modifier = Modifier.fillMaxWidth()
                    ) { Text("Descargar e instalar") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (status.isNotEmpty()) Panel("Estado") { Mono(status) }
            }
        }
        return
    }

    // Instalado → terminal Linux
    LinuxTerminal(c, main, onRemoved = { installed = false; status = "" })
}

@Composable
private fun LinuxTerminal(c: android.content.Context, main: Handler, onRemoved: () -> Unit) {
    var buffer by remember { mutableStateOf("") }
    var line by remember { mutableStateOf("") }
    var session by remember { mutableStateOf<ProotEngine.Session?>(null) }
    var alive by remember { mutableStateOf(true) }
    val scroll = rememberScrollState()

    DisposableEffect(Unit) {
        val rootfs = ProotEngine.rootfsDir(c, DISTRO)
        val s = runCatching {
            ProotEngine.Session(c, rootfs, "/bin/sh",
                onData = { d -> main.post { buffer = (buffer + String(d, Charsets.UTF_8)).takeLast(60_000) } },
                onExit = { code -> main.post { buffer += "\n— shell terminada (código $code) —\n"; alive = false } })
        }.getOrElse { main.post { buffer = "No se pudo iniciar proot: ${it.message}" }; null }
        session = s
        onDispose { s?.close() }
    }
    LaunchedEffect(buffer) { scroll.scrollTo(scroll.maxValue) }

    Screen("Linux (proot)", actions = {
        IconButton({
            session?.close(); ProotEngine.rootfsDir(c, DISTRO).deleteRecursively(); onRemoved()
        }) { Icon(Icons.Default.Delete, "Borrar rootfs") }
    }) {
        Text("Shell de Linux por proot (sin root). Prueba: cat /etc/os-release · apt update · apt install nmap",
            color = Ash, modifier = Modifier.padding(12.dp, 6.dp), style = MaterialTheme.typography.bodySmall)
        SelectionContainer(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                Text(buffer.ifEmpty { "Iniciando Linux…" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(Modifier.padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(line, { line = it }, "Comando Linux", Modifier.weight(1f))
            IconButton({ session?.send(line); buffer += "$ $line\n"; line = "" }, enabled = alive) { Icon(Icons.AutoMirrored.Filled.Send, "Ejecutar") }
        }
    }
}
