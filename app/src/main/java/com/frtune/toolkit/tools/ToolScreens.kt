package com.frtune.toolkit.tools

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.nfc.Tasks
import com.frtune.toolkit.ui.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.frtune.toolkit.priv.PrivLevel
import com.frtune.toolkit.priv.Priv
import kotlinx.coroutines.delay
import java.io.File
import java.net.InetAddress

@Composable
fun MonitorScreen() {
    val c = LocalContext()
    val hist = remember { mutableStateListOf<Float>() }; val ram = remember { mutableStateListOf<Float>() }
    var freqs by remember { mutableStateOf<List<Triple<Long, Long, Long>?>>(emptyList()) }; var temps by remember { mutableStateOf<List<Pair<String, Float>>>(emptyList()) }; var mem by remember { mutableStateOf(0L to 1L) }
    LaunchedEffect(Unit) { while (true) {
        val f = io { List(SystemInfo.cores) { SystemInfo.freq(it) } }; freqs = f; temps = io { SystemInfo.temps().take(12) }; mem = SystemInfo.memory(c)
        val v = f.filterNotNull(); if (v.isNotEmpty()) hist += v.map { it.first.toFloat() / it.third.coerceAtLeast(1) * 100 }.average().toFloat(); ram += mem.first * 100f / mem.second
        if (hist.size > 90) hist.removeAt(0); if (ram.size > 90) ram.removeAt(0); delay(1000)
    } }
    val gov = remember { SystemInfo.governor(0) }; val st = remember { SystemInfo.storage() }
    Screen("Monitor del sistema") { Scrolling {
        Panel("Procesador") {
            if (hist.isEmpty()) Text("El fabricante no permite leer las frecuencias.", color = Ash)
            else { Text("%.0f %% de la frecuencia máxima".format(hist.last()), style = MaterialTheme.typography.titleLarge); Graph(hist, Fire, 0f, 100f) }
            freqs.forEachIndexed { i, f -> if (f != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { Text("CPU $i", Modifier.width(52.dp), color = Ash); LinearProgressIndicator({ (f.first.toFloat() / f.third.coerceAtLeast(1)).coerceIn(0f, 1f) }, Modifier.weight(1f), drawStopIndicator = {}); Text("${f.first / 1000} MHz", Modifier.width(80.dp)) } }
            gov?.let { KeyValue("Gobernador", it) }
        }
        Panel("Memoria RAM") { Text("${bytes(mem.first)} de ${bytes(mem.second)}", style = MaterialTheme.typography.titleLarge); Graph(ram, Hot, 0f, 100f) }
        Panel("Almacenamiento") { Text("${bytes(st.first)} de ${bytes(st.second)}", style = MaterialTheme.typography.titleLarge); LinearProgressIndicator({ st.first.toFloat() / st.second }, Modifier.fillMaxWidth(), drawStopIndicator = {}) }
        if (temps.isNotEmpty()) Panel("Temperaturas") { temps.forEach { KeyValue(it.first, "%.1f °C".format(it.second)) } }
    } }
}

@Composable
fun DeviceScreen() {
    val c = LocalContext(); val info = remember { SystemInfo.device(c) }
    Screen("Información del dispositivo", actions = { IconButton({ c.copy(info.entries.joinToString("\n\n") { (k, v) -> "$k\n" + v.joinToString("\n") { "${it.first}: ${it.second}" } }) }) { Icon(Icons.Default.ContentCopy, "Copiar todo") } }) {
        Scrolling { info.forEach { (k, v) -> Panel(k) { v.forEach { KeyValue(it.first, it.second) } } } }
    }
}

@Composable
fun ProcessScreen() {
    val c = LocalContext(); val job = rememberJob(); val lvl by Priv.level.collectAsStateWithLifecycle(); val rooted = lvl != PrivLevel.NONE
    var kill by remember { mutableStateOf<SystemInfo.Proc?>(null) }
    val l by produceState<List<SystemInfo.Proc>?>(null, rooted) { while (true) { value = io { SystemInfo.processes(rooted) }; delay(3000) } }
    kill?.let { p -> Confirm("Terminar proceso", "${p.name} (PID ${p.pid})", "Terminar", { kill = null }) { job.run("Terminando…") { val r = io { val cmd = "kill -9 ${p.pid}"; if (rooted) Priv.exec(cmd) else Shell.run(cmd) }; if (!r.ok) c.toast(r.out) } } }
    Screen("Procesos") {
        if (!rooted) Text("Sin ADB ni root, Android sólo muestra los procesos de FrTune. Actívalo en «Acceso».", Modifier.padding(16.dp), color = Ash)
        if (l == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f)) { items(l.orEmpty(), { it.pid }) { p -> Item(p.name.substringBefore(' '), "PID ${p.pid} · ${p.user} · ${p.mem}", trailing = { Text("%.1f %%".format(p.cpu), color = if (p.cpu > 20) Hot else Bone) }) { kill = p } } }
    }
}

@Composable
fun NetScreen() {
    val c = LocalContext(); val job = rememberJob()
    var h by remember { mutableStateOf("") }; var ports by remember { mutableStateOf("") }; var out by remember { mutableStateOf("") }; var title by remember { mutableStateOf("") }
    val found = remember { mutableStateListOf<Pair<String, String>>() }
    val info by onResumeValue { NetTools.info(c) }
    fun go(t: String, b: suspend () -> Unit) { title = t; out = ""; found.clear(); job.run("$t…", b) }
    Screen("Herramientas de red") { Scrolling {
        Panel("Conexión actual") { info.forEach { KeyValue(it.first, it.second) } }
        Panel("Diagnóstico") {
            Field(h, { h = it }, "Host, IP o MAC"); Field(ports, { ports = it }, "Puertos (vacío: los más comunes)", hint = "80, 443, 8000-8100")
            @OptIn(ExperimentalLayoutApi::class) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val ok = h.isNotBlank()
                OutlinedButton({ go("Ping") { val x = NetTools.host(h); out = io { Shell.run("ping -c 5 -W 2 $x", 20).out } } }, enabled = ok) { Text("Ping") }
                OutlinedButton({ go("Ruta") { val x = NetTools.host(h); out = io { trace(x) } } }, enabled = ok) { Text("Traceroute") }
                OutlinedButton({ go("DNS") { val x = NetTools.host(h); out = io { InetAddress.getAllByName(x).joinToString("\n") { "${it.hostAddress}  ${it.canonicalHostName}" } } } }, enabled = ok) { Text("DNS") }
                OutlinedButton({ go("Puertos") { NetTools.ports(h, NetTools.parsePorts(ports)) { p -> found += "$p" to NetTools.name(p).ifEmpty { "abierto" } }; found.sortBy { it.first.toInt() }; if (found.isEmpty()) out = "Ningún puerto abierto" } }, enabled = ok) { Text("Puertos") }
                OutlinedButton({ go("Whois") { out = io { NetTools.whois(h) } } }, enabled = ok) { Text("Whois") }
                OutlinedButton({ go("Wake on LAN") { io { Tasks.wol(h) }; out = "Paquete enviado" } }, enabled = ok) { Text("Encender PC") }
                OutlinedButton({ go("Equipos en la red") { NetTools.lan(c) { d -> found += d.ip to (d.name ?: "") }; found.sortBy { it.first.substringAfterLast('.').toInt() }; if (found.isEmpty()) out = "No respondió ningún equipo" } }) { Text("Buscar equipos") }
            }
        }
        if (out.isNotBlank() || found.isNotEmpty()) Panel(title) { found.forEach { KeyValue(it.first, it.second) }; if (out.isNotBlank()) SelectionContainer { Mono(out) } }
    } }
}

private fun trace(h: String): String = buildString {
    for (t in 1..20) {
        val o = Shell.run("ping -c 1 -W 2 -t $t $h", 6).out
        val hop = Regex("""[Ff]rom ([^\s:]+(?: \([^)]+\))?)""").find(o)?.groupValues?.get(1)
        append("$t  ${hop ?: "*"}\n")
        if (o.contains("time=")) return@buildString
        if (t == 1 && hop == null && o.contains("unknown host", true)) { append(o); return@buildString }
    }
}

@Composable
fun TerminalScreen() {
    val c = LocalContext(); var cmd by remember { mutableStateOf("") }; var root by remember { mutableStateOf(false) }; var cwd by remember { mutableStateOf("/") }
    val log = remember { mutableStateListOf<String>() }; val job = rememberJob(); val st = rememberLazyListState()
    LaunchedEffect(log.size) { if (log.isNotEmpty()) st.scrollToItem(log.lastIndex) }
    Screen("Terminal", actions = { IconButton({ c.copy(log.joinToString("\n")) }) { Icon(Icons.Default.ContentCopy, "Copiar salida") }; IconButton({ log.clear() }) { Icon(Icons.Default.Delete, "Limpiar") } }) {
        SelectionContainer(Modifier.weight(1f)) { LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), st) { items(log.size) { Mono(log[it]) } } }
        SwitchRowPadded("Ejecutar como root", root) { root = it }
        Row(Modifier.padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(cmd, { cmd = it }, cwd, Modifier.weight(1f))
            IconButton({
                val x = cmd; cmd = ""; log += "${if (root) "#" else "$"} $x"
                job.run("Ejecutando…") {
                    // El directorio de trabajo se conserva entre comandos
                    val full = "cd ${Shell.quote(cwd)} 2>/dev/null\n$x\n__r=\$?\necho; echo __CWD__\$(pwd)\nexit \$__r"
                    val r = io { if (root) Shell.root(full) else Shell.run(full) }; val i = r.out.lastIndexOf("__CWD__")
                    if (i >= 0) cwd = r.out.substring(i + 7).trim().ifEmpty { cwd }
                    (if (i >= 0) r.out.substring(0, i) else r.out).trimEnd().takeIf { it.isNotEmpty() }?.lines()?.takeLast(2000)?.let { log += it }; if (r.code != 0) log += "[código ${r.code}]"
                }
            }, enabled = cmd.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Ejecutar") }
        }
    }
}

@Composable private fun SwitchRowPadded(t: String, v: Boolean, f: (Boolean) -> Unit) = Box(Modifier.padding(horizontal = 16.dp)) { SwitchRow(t, v, onChange = f) }

@Composable
fun LogScreen() {
    val c = LocalContext(); val job = rememberJob(); var q by remember { mutableStateOf("") }; var lv by remember { mutableStateOf("V") }; var tick by remember { mutableIntStateOf(0) }
    val full by onResumeValue { c.checkSelfPermission(android.Manifest.permission.READ_LOGS) == android.content.pm.PackageManager.PERMISSION_GRANTED }
    val lvl by Priv.level.collectAsStateWithLifecycle(); val rooted = lvl != PrivLevel.NONE
    val l by produceState(emptyList<String>(), lv, tick, rooted, full) { val cmd = "logcat -d -v time -t 3000 *:$lv"; value = io { (if (rooted && !full) Priv.exec(cmd) else Shell.run(cmd)).out.lines().asReversed() } }
    val shown = remember(l, q) { if (q.isBlank()) l else l.filter { it.contains(q, true) } }; val cmd = "adb shell pm grant ${c.packageName} android.permission.READ_LOGS"
    Screen("Registro del sistema", actions = { IconButton({ tick++ }) { Icon(Icons.Default.Refresh, "Actualizar") }; IconButton({ job.run("Exportando…") { val f = File(shareDir(), "logcat.txt"); io { f.writeText(shown.asReversed().joinToString("\n")) }; c.share(f, "text/plain") } }) { Icon(Icons.Default.Share, "Compartir") } }) {
        if (!full) { if (rooted) Item("Ver el registro de todas las apps", "Pulsa para que FrTune se conceda READ_LOGS sin PC", Icons.Default.Info) { job.run("Concediendo…") { val r = io { Priv.grantSelf("android.permission.READ_LOGS") }; c.toast(if (r.ok) "Concedido, vuelve a entrar" else r.out.take(120)); tick++ } } else Item("Sólo se ve el registro de FrTune", "Actívalo en «Acceso», o desde un PC (pulsa para copiar):\n$cmd", Icons.Default.Info) { c.copy(cmd) } }
        Field(q, { q = it }, "Filtrar", Modifier.fillMaxWidth().padding(16.dp, 4.dp))
        Chips(listOf("V", "I", "W", "E"), lv, { mapOf("V" to "Todo", "I" to "Información", "W" to "Avisos", "E" to "Errores")[it]!! }, Modifier.padding(16.dp, 4.dp)) { lv = it }
        SelectionContainer(Modifier.weight(1f)) { LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) { items(shown.size) { i -> val s = shown[i]; Text(s, color = when { s.contains(" E/") || s.contains(" F/") -> Bad; s.contains(" W/") -> Amber; else -> Bone }, style = MaterialTheme.typography.bodySmall, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) } } }
    }
}

@Composable
fun TweaksScreen() {
    val c = LocalContext(); val job = rememberJob(); val lvl by Priv.level.collectAsStateWithLifecycle(); val rooted = lvl != PrivLevel.NONE
    var gov by remember { mutableStateOf("") }; var govs by remember { mutableStateOf(emptyList<String>()) }; var swap by remember { mutableStateOf("") }; var anim by remember { mutableStateOf("") }; var tick by remember { mutableIntStateOf(0) }; var ask by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(rooted, tick) { if (rooted) io {
        val r = Priv.exec("cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor; cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_available_governors; cat /proc/sys/vm/swappiness; settings get global window_animation_scale").out.lines()
        gov = r.getOrElse(0) { "" }; govs = r.getOrElse(1) { "" }.split(' ').filter { Regex("[a-z0-9_]+").matches(it) }; swap = r.getOrElse(2) { "" }; anim = r.getOrElse(3) { "" }
    } }
    fun run(cmd: String) = job.run("Aplicando…") { val r = io { Priv.exec(cmd) }; c.toast(if (r.ok) "Aplicado" else r.out.take(200)); tick++ }
    ask?.let { (t, cmd) -> Confirm(t, "El teléfono se reiniciará ahora.", "Reiniciar", { ask = null }) { run(cmd) } }
    Screen("Ajustes root") {
        when {
            !rooted -> Empty("Hace falta ADB o root", "Estas opciones cambian parámetros del sistema. Actívalo en «Acceso»; el resto de la app funciona sin ello. Algunos ajustes del núcleo solo responden con root.")
            else -> Scrolling {
                Panel("Gobernador de CPU") { Chips(govs, gov, { it }) { g -> run("for f in /sys/devices/system/cpu/cpu*/cpufreq/scaling_governor; do echo $g > \$f; done") }; Text("Vuelve a su valor al reiniciar.", color = Ash) }
                Panel("Memoria") { KeyValue("Swappiness", swap); Chips(listOf("10", "60", "100"), swap, { it }) { run("echo $it > /proc/sys/vm/swappiness") }; OutlinedButton({ run("sync; echo 3 > /proc/sys/vm/drop_caches") }) { Text("Vaciar caché de disco") } }
                Panel("Animaciones del sistema") { Chips(listOf("0", "0.5", "1", "1.5"), anim.removeSuffix(".0"), { if (it == "0") "Sin animación" else "${it}×" }) { v -> run("for k in window_animation_scale transition_animation_scale animator_duration_scale; do settings put global \$k $v; done") } }
                Panel("Mantenimiento") { OutlinedButton({ run("pm trim-caches 999G") }) { Text("Borrar caché de todas las apps") }; OutlinedButton({ run("fstrim -v /data; true") }) { Text("Optimizar almacenamiento (TRIM)") } }
                Panel("Reiniciar") { @OptIn(ExperimentalLayoutApi::class) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("Sistema" to "", "Recovery" to "recovery", "Bootloader" to "bootloader").forEach { (l, m) -> OutlinedButton({ ask = "Reiniciar en $l" to "svc power reboot $m" }) { Text(l) } } } }
            }
        }
    }
}
