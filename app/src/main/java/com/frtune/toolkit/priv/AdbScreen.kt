package com.frtune.toolkit.priv

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.frtune.toolkit.App
import com.frtune.toolkit.tools.Shell
import com.frtune.toolkit.ui.*

/**
 * Consola ADB en el propio dispositivo: pega una orden tal cual la darías en un PC
 * («adb shell pm grant …», «adb install …») y se ejecuta aquí con el mayor privilegio
 * disponible (ADB vía Shizuku, root, o shell normal), sin ordenador.
 */
@Composable
fun AdbConsoleScreen() {
    val c = LocalContext(); val job = rememberJob(); val nav = LocalNav.current
    val level by Priv.level.collectAsStateWithLifecycle()
    var cmd by remember { mutableStateOf("") }
    val log = remember { mutableStateListOf<String>() }
    val st = rememberLazyListState()
    LaunchedEffect(log.size) { if (log.isNotEmpty()) st.scrollToItem(log.lastIndex) }

    fun send(raw: String) {
        val (shellCmd, note) = adbToShell(raw)
        if (shellCmd.isBlank()) return
        cmd = ""
        log += "$ $raw"
        note?.let { log += "· $it" }
        job.run("Ejecutando…") {
            val r = io { Priv.exec(shellCmd, 60) }
            r.out.trimEnd().takeIf { it.isNotEmpty() }?.lines()?.takeLast(2000)?.let { log += it }
            if (!r.ok) log += "[código ${r.code}]"
        }
    }

    Screen("Consola ADB", actions = {
        IconButton({ c.copy(log.joinToString("\n")) }) { Icon(Icons.Default.ContentCopy, "Copiar") }
        IconButton({ log.clear() }) { Icon(Icons.Default.Delete, "Limpiar") }
    }) {
        val src = when (level) { PrivLevel.ROOT -> "root"; PrivLevel.ADB -> if (Priv.adbConnected.value) "ADB inalámbrico" else "ADB (Shizuku)"; else -> "shell normal (sin privilegios)" }
        Panel("Origen de privilegios") {
            KeyValue("Ejecutando como", src)
            if (level == PrivLevel.NONE) Item("Activar ADB/root", "Ve a «Acceso» para conceder privilegios sin PC") { nav?.navigate("priv") }
            Text("Pega aquí cualquier orden de un tutorial de PC: se le quita «adb [-s …] shell» y se ejecuta en el dispositivo. «push»/«pull» necesitan un PC.", color = Ash)
        }
        Panel("Atajos frecuentes") {
            val pkg = App.PKG
            Item("Permisos de FrTune (todos)", "pm grant $pkg …") { send("adb shell " + Priv.SELF_PERMS.joinToString(" ; ") { "pm grant $pkg $it" }) }
            Item("Apps de usuario instaladas", "pm list packages -3") { cmd = "adb shell pm list packages -3" }
            Item("Ajustes: animaciones al mínimo", "settings put global window_animation_scale 0.5") { cmd = "adb shell settings put global window_animation_scale 0.5" }
            Item("Densidad de pantalla", "wm density") { cmd = "adb shell wm density" }
            Item("Estado de la batería", "dumpsys battery") { cmd = "adb shell dumpsys battery" }
            Item("Propiedades del sistema", "getprop") { cmd = "adb shell getprop" }
        }
        SelectionContainer(Modifier.weight(1f)) { LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), st) { items(log.size) { Mono(log[it]) } } }
        Row(Modifier.padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(cmd, { cmd = it }, "adb shell …", Modifier.weight(1f))
            IconButton({ send(cmd) }, enabled = cmd.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Ejecutar") }
        }
    }
}

/**
 * Traduce una orden estilo «adb …» de PC a la orden de shell equivalente en el dispositivo.
 * Devuelve la orden y una nota opcional. Si no empieza por «adb», se ejecuta tal cual.
 */
fun adbToShell(input: String): Pair<String, String?> {
    var s = input.trim()
    if (s.isEmpty()) return "" to null
    val adb = Regex("^adb\\b\\s*").find(s) ?: return s to null
    s = s.substring(adb.range.last + 1).trim()
    // Quita banderas de conexión: -s SERIAL, -H HOST, -P PORT, -t ID, -d, -e, -a, y --long [val]
    val flag = Regex("^(-[sHPt]\\s+\\S+|-[deaw]\\b|--[\\w-]+(\\s+\\S+)?)\\s*")
    while (true) { val f = flag.find(s) ?: break; s = s.substring(f.range.last + 1).trim() }
    val first = s.substringBefore(' ').substringBefore('\n')
    val rest = s.removePrefix(first).trim()
    return when (first) {
        "shell" -> rest to null
        "install" -> ("pm install $rest".trim()) to "Instala desde una ruta del dispositivo (no desde el PC)"
        "uninstall" -> "pm uninstall $rest".trim() to null
        "push", "pull" -> s to "«push/pull» requieren un PC; aquí solo se ejecutan órdenes en el dispositivo"
        "" -> "" to null
        else -> s to null   // reboot, logcat, disable-verity, etc. existen como órdenes de shell
    }
}
