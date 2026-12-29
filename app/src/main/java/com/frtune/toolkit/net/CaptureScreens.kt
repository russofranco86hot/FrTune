package com.frtune.toolkit.net

import android.app.Activity
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.frtune.toolkit.ui.*
import kotlinx.coroutines.delay
import java.io.File

private enum class Filter(val label: String) { ALL("Todas"), OPEN("Activas"), HTTP("HTTP"), TLS("TLS"), DNS("DNS"), UDP("UDP"), BLOCKED("Bloqueadas") }

@Composable
private fun <T> live(initial: T, vararg keys: Any?, read: () -> T): State<T> = produceState(initial, *keys) { while (true) { value = io { read() }; delay(1000) } }

@Composable
fun CaptureScreen() {
    val c = LocalContext(); val nav = LocalNav.current; val job = rememberJob()
    val running by CaptureStore.running.collectAsStateWithLifecycle()
    var tab by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { Rules.load() }
    val vpn = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (it.resultCode == Activity.RESULT_OK) CaptureService.start(c) else c.toast("Sin el permiso de VPN no se puede ver el tráfico") }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.tcpdump.pcap")) { u ->
        val f = CaptureStore.pcapFile
        if (u != null && f != null) job.run("Guardando…") { io { c.contentResolver.openOutputStream(u)!!.use { o -> f.inputStream().use { it.copyTo(o) } } }; c.toast("Volcado guardado") }
    }
    var menu by remember { mutableStateOf(false) }
    Screen("Monitor de red", actions = {
        Box {
            IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Más") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Guardar volcado PCAP") }, { menu = false; when { CaptureStore.pcapFile == null -> c.toast("Activa «Volcado PCAP» en Opciones antes de capturar"); running -> c.toast("Detén la captura para cerrar el archivo"); else -> save.launch("frtune.pcap") } })
                DropdownMenuItem({ Text("Compartir conexiones (CSV)") }, { menu = false; job.run("Exportando…") { val f = File(shareDir(), "conexiones.csv"); io { f.writeText(CaptureStore.csv()) }; c.share(f, "text/csv") } })
                DropdownMenuItem({ Text("Vaciar lista") }, { menu = false; CaptureStore.clear() })
            }
        }
    }, fab = {
        ExtendedFloatingActionButton(
            onClick = { if (running) CaptureService.stop(c) else { val i = VpnService.prepare(c); if (i != null) vpn.launch(i) else CaptureService.start(c) } },
            icon = { Icon(if (running) Icons.Default.Stop else Icons.Default.PlayArrow, if (running) "Detener" else "Capturar") }, text = { Text(if (running) "Detener" else "Capturar") },
            containerColor = if (running) EmberHigh else Fire, contentColor = if (running) Bone else Ink,
        )
    }) {
        Tabs(listOf("Conexiones", "Apps", "Cortafuegos", "Opciones"), tab) { tab = it }
        when (tab) {
            0 -> Connections(running) { nav?.navigate("conn/$it") }
            1 -> AppTrafficList()
            2 -> Firewall()
            else -> CaptureOptions(running)
        }
    }
}

@Composable
private fun ColumnScope.Connections(running: Boolean, onOpen: (Long) -> Unit) {
    var q by remember { mutableStateOf("") }
    var f by remember { mutableStateOf(Filter.ALL) }
    val loaded by live<List<Conn>?>(null, q, f) {
        CaptureStore.list().asReversed().filter { x ->
            when (f) {
                Filter.ALL -> true
                Filter.OPEN -> x.state == ConnState.OPEN || x.state == ConnState.CONNECTING
                Filter.HTTP -> x.l7 == "HTTP"; Filter.TLS -> x.l7 in setOf("TLS", "HTTPS", "DoT"); Filter.DNS -> x.l7 == "DNS"
                Filter.UDP -> x.proto == PROTO_UDP; Filter.BLOCKED -> x.state == ConnState.BLOCKED
            } && (q.isBlank() || listOf(x.host, x.dst, x.info, Apps.uid(x.uid).label, x.app, x.dstPort.toString()).any { it?.contains(q, true) == true })
        }
    }
    val list = loaded.orEmpty()
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Field(q, { q = it }, "Buscar app, dominio, IP o puerto")
        Chips(Filter.entries, f, { it.label }) { f = it }
    }
    if (loaded?.isEmpty() == true) Empty(if (running) "Esperando tráfico" else "Captura detenida", if (running) "Las conexiones aparecerán aquí en cuanto una app use la red." else "Pulsa Capturar para ver qué conexiones abre cada app. El análisis ocurre dentro del teléfono y no necesita root.")
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 96.dp)) {
        items(list, { it.id }) { x ->
            val app = Apps.uid(x.uid)
            Row(Modifier.fillMaxWidth().clickable { onOpen(x.id) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppIcon(app.pkg, 36.dp)
                Column(Modifier.weight(1f)) {
                    Text(x.host ?: x.dst, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${app.label} · ${x.l7} · ${x.dstPort}", color = Ash, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(bytes(x.sent + x.received), style = MaterialTheme.typography.bodyMedium)
                    Text(x.state.label, color = stateColor(x.state), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun stateColor(s: ConnState) = when (s) { ConnState.OPEN -> Good; ConnState.CONNECTING -> Amber; ConnState.CLOSED -> Ash; else -> Bad }

@Composable
private fun ColumnScope.AppTrafficList() {
    val loaded by live<List<AppTraffic>?>(null) { CaptureStore.byApp() }
    val list = loaded.orEmpty()
    val v by Rules.version.collectAsStateWithLifecycle()
    if (loaded?.isEmpty() == true) Empty("Sin datos todavía", "Inicia una captura para ver el consumo por aplicación en tiempo real.")
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 96.dp)) {
        items(list, { it.uid }) { t ->
            val a = Apps.uid(t.uid)
            val blocked = remember(v, a.pkg) { a.pkg in Rules.apps }
            Item(a.label, "↑ ${bytes(t.sent)}  ↓ ${bytes(t.received)}\n${t.conns} conexiones" + if (t.blocked > 0) ", ${t.blocked} bloqueadas" else "",
                leading = { AppIcon(a.pkg) },
                trailing = { IconButton({ Rules.setApp(a.pkg, !blocked) }) { Icon(if (blocked) Icons.Default.Block else Icons.Default.Public, if (blocked) "Permitir" else "Bloquear", tint = if (blocked) Bad else Good) } })
        }
    }
}

@Composable
private fun ColumnScope.Firewall() {
    val v by Rules.version.collectAsStateWithLifecycle()
    var q by remember { mutableStateOf("") }
    var add by remember { mutableStateOf(false) }
    val apps by produceState(emptyList<AppRef>()) { value = io { Apps.installed().distinctBy { it.pkg } } }
    val hosts = remember(v) { Rules.hosts.sorted() }
    val blocked = remember(v) { Rules.apps }
    val shown = remember(apps, q, v) { apps.filter { q.isBlank() || it.label.contains(q, true) || it.pkg.contains(q, true) }.sortedByDescending { it.pkg in blocked } }
    if (add) PromptDialog("Bloquear dominio", "Dominio", confirm = "Bloquear", onDismiss = { add = false }) { Rules.setHost(it.substringAfter("://").substringBefore('/'), true) }
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 96.dp)) {
        item { Text("Las reglas actúan mientras la captura está en marcha.", Modifier.padding(16.dp), color = Ash) }
        item { Item("Dominios bloqueados", "Incluye los subdominios", Icons.Default.Language, trailing = { IconButton({ add = true }) { Icon(Icons.Default.Add, "Añadir dominio") } }) }
        items(hosts, { "h:$it" }) { h -> Item(h, trailing = { IconButton({ Rules.setHost(h, false) }) { Icon(Icons.Default.Close, "Quitar") } }) }
        item { Field(q, { q = it }, "Buscar aplicación", Modifier.fillMaxWidth().padding(16.dp)) }
        items(shown, { it.pkg }) { a -> Item(a.label, a.pkg, leading = { AppIcon(a.pkg) }, trailing = { Switch(a.pkg !in blocked, { Rules.setApp(a.pkg, !it) }) }) }
    }
}

@Composable
private fun ColumnScope.CaptureOptions(running: Boolean) {
    val c = LocalContext()
    var payload by remember { mutableStateOf(Rules.payload) }
    var pcap by remember { mutableStateOf(Rules.pcap) }
    var quic by remember { mutableStateOf(Rules.blockQuic) }
    var targets by remember { mutableStateOf(Rules.targets) }
    var pick by remember { mutableStateOf(false) }
    var decrypt by remember { mutableStateOf(Rules.decrypt) }
    var decApps by remember { mutableStateOf(Rules.decryptApps) }
    var pickDec by remember { mutableStateOf(false) }
    if (pick) AppPicker(targets, { pick = false }) { targets = it; Rules.targets = it }
    if (pickDec) AppPicker(decApps, { pickDec = false }) { decApps = it; Rules.decryptApps = it }
    Scrolling {
        Spacer(Modifier.height(4.dp))
        if (running) Text("Los cambios se aplican en la próxima captura.", color = Amber)
        Panel("Qué se captura") {
            Item(if (targets.isEmpty()) "Todas las aplicaciones" else "${targets.size} aplicaciones elegidas", targets.take(4).joinToString { Apps.label(it) }.ifEmpty { "Pulsa para limitar la captura a ciertas apps" }, Icons.Default.FilterAlt) { pick = true }
        }
        Panel("Cómo se guarda") {
            SwitchRow("Guardar contenido", payload, "Hasta 512 KB por conexión, para ver peticiones, respuestas y datos sin procesar") { payload = it; Rules.payload = it }
            SwitchRow("Volcado PCAP", pcap, "Graba todos los paquetes en un archivo para Wireshark") { pcap = it; Rules.pcap = it }
            SwitchRow("Bloquear QUIC", quic, "Obliga a navegadores y apps a usar TLS sobre TCP, donde se ve el dominio") { quic = it; Rules.blockQuic = it }
        }
        Panel("Descifrar HTTPS") {
            SwitchRow("Descifrar HTTPS", decrypt, "Intercepta el TLS con una CA propia para ver el contenido en claro") { decrypt = it; Rules.decrypt = it }
            if (decrypt) {
                Item("Instalar la CA de FrTune", "Imprescindible: sin ella las apps rechazan la interceptación", Icons.Default.Https) {
                    runCatching { c.startActivity(MitmCerts.installIntent()) }.onFailure { c.toast("No se pudo abrir el instalador: ${it.message}") }
                }
                Item(if (decApps.isEmpty()) "Descifrar todas las apps capturadas" else "${decApps.size} apps a descifrar", decApps.take(4).joinToString { Apps.label(it) }.ifEmpty { "Elige qué apps descifrar y deja fuera las que usan pinning" }, Icons.Default.FilterAlt) { pickDec = true }
                Text("Solo funciona en apps que confíen en certificados de usuario y sin pinning. Para desanclar apps con pinning llegará el bloque de Kali + Frida/Objection. Úsalo solo en tus dispositivos y apps o en pruebas autorizadas.", color = Ash)
            }
        }
        Panel("Alcance") { Text("El tráfico HTTP se ve completo. En HTTPS sin descifrar y en QUIC el contenido viaja cifrado: se muestran app, dominio, tamaño, tiempos y los bytes cifrados. ICMP (ping) no pasa por la captura.", color = Ash) }
    }
}

@Composable
fun AppPicker(selected: Set<String>, onDismiss: () -> Unit, single: Boolean = false, onDone: (Set<String>) -> Unit) {
    var sel by remember { mutableStateOf(selected) }
    var q by remember { mutableStateOf("") }
    val apps by produceState(emptyList<AppRef>()) { value = io { Apps.installed().sortedByDescending { it.pkg in selected } } }
    AlertDialog(onDismiss, title = { Text("Elegir aplicaciones") }, confirmButton = { if (!single) Button({ onDismiss(); onDone(sel) }) { Text("Aceptar") } },
        dismissButton = { TextButton({ if (single) onDismiss() else sel = emptySet() }) { Text(if (single) "Cancelar" else "Ninguna") } },
        text = {
            Column {
                Field(q, { q = it }, "Buscar")
                LazyColumn(Modifier.height(380.dp)) {
                    items(apps.filter { q.isBlank() || it.label.contains(q, true) || it.pkg.contains(q, true) }, { it.pkg }) { a ->
                        Item(a.label, a.pkg, leading = { AppIcon(a.pkg, 32.dp) }, trailing = if (single) null else ({ Checkbox(a.pkg in sel, null) })) {
                            if (single) { onDismiss(); onDone(setOf(a.pkg)) } else sel = if (a.pkg in sel) sel - a.pkg else sel + a.pkg
                        }
                    }
                }
            }
        })
}

@Composable
fun ConnScreen(id: Long) {
    val c = LocalContext(); val job = rememberJob()
    val conn = remember { CaptureStore.find(id) }
    var tab by remember { mutableIntStateOf(0) }
    if (conn == null) { Screen("Conexión") { Empty("Ya no está disponible", "La conexión se eliminó de la lista.") }; return }
    val tick by live(0L) { System.nanoTime() }
    val v by Rules.version.collectAsStateWithLifecycle()
    val app = Apps.uid(conn.uid)
    Screen(conn.host ?: conn.dst, actions = {
        IconButton({ job.run("Exportando…") {
            val f = File(shareDir(), "conexion_${conn.id}.bin")
            io { f.outputStream().use { o -> conn.payload().forEach { ch -> o.write(ch.data) } } }
            c.share(f, "application/octet-stream")
        } }) { Icon(Icons.Default.Share, "Compartir datos sin procesar") }
    }) {
        Tabs(listOf("Resumen", "HTTP", "Datos"), tab) { tab = it }
        when (tab) {
            0 -> Scrolling {
                key(tick) {
                    Panel {
                        Item(app.label, app.pkg, leading = { AppIcon(app.pkg) })
                        KeyValue("Estado", conn.state.label); KeyValue("Protocolo", "${if (conn.proto == PROTO_TCP) "TCP" else "UDP"} · ${conn.l7}")
                        conn.host?.let { KeyValue("Dominio", it) }; conn.info?.let { KeyValue("Detalle", it) }
                        KeyValue("Origen", "${conn.src}:${conn.srcPort}"); KeyValue("Destino", "${conn.dst}:${conn.dstPort}"); KeyValue("UID", conn.uid.toString())
                    }
                    Panel("Tráfico") {
                        KeyValue("Enviado", "${bytes(conn.sent)} · ${conn.sentPkts} segmentos"); KeyValue("Recibido", "${bytes(conn.received)} · ${conn.recvPkts} segmentos")
                        KeyValue("Inicio", clock(conn.start)); KeyValue("Duración", duration(conn.last - conn.start))
                    }
                }
                Panel("Cortafuegos") {
                    val ab = remember(v) { app.pkg in Rules.apps }
                    SwitchRow("Bloquear ${app.label}", ab) { Rules.setApp(app.pkg, it) }
                    conn.host?.let { h -> val hb = remember(v) { Rules.hostBlocked(h) }; SwitchRow("Bloquear $h", hb) { Rules.setHost(h, it) } }
                }
            }
            1 -> HttpView(conn)
            else -> RawView(conn)
        }
    }
}

private fun isText(b: ByteArray): Boolean = b.isNotEmpty() && b.take(512).count { val x = it.toInt(); x in 0..8 || x in 14..31 } < 4

@Composable
private fun ColumnScope.HttpView(conn: Conn) {
    val msgs by produceState<List<Pair<HttpMessage?, HttpMessage?>>?>(null, conn.stored) {
        value = io {
            val rq = Http.parse(conn.stream(true), true)
            val rs = Http.parse(conn.stream(false), false, rq.map { it.method }).filter { it.status >= 200 || it.status == 101 }
            List(maxOf(rq.size, rs.size)) { rq.getOrNull(it) to rs.getOrNull(it) }
        }
    }
    val m = msgs ?: return
    if (m.isEmpty()) {
        Empty("Sin mensajes HTTP legibles", when { conn.l7 in setOf("HTTPS", "TLS", "DoT", "QUIC") -> "Esta conexión va cifrada. Puedes ver sus bytes en la pestaña Datos."; conn.stored == 0 -> "No se guardó contenido para esta conexión."; else -> "La conexión no usa HTTP/1.x." })
        return
    }
    Scrolling { Spacer(Modifier.height(4.dp)); m.forEach { (a, b) -> a?.let { HttpPanel("Petición", it) }; b?.let { HttpPanel("Respuesta", it) } } }
}

@Composable
private fun HttpPanel(title: String, m: HttpMessage) {
    val body by produceState("", m) { value = io { val d = m.decodedBody; if (d.isEmpty()) "" else if (isText(d)) String(d, 0, minOf(d.size, 60_000)) else hex(d, 4096) } }
    Panel(title) {
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Mono(m.startLine, Modifier)
                Mono(m.headers.joinToString("\n") { "${it.first}: ${it.second}" })
                if (body.isNotEmpty()) { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant); Mono(body) }
            }
        }
        if (m.body.isNotEmpty()) Text("Cuerpo: ${bytes(m.body.size.toLong())}" + if (m.truncated) " (incompleto)" else "", color = Ash, style = MaterialTheme.typography.bodySmall)
    }
}

fun hex(b: ByteArray, max: Int = Int.MAX_VALUE): String = buildString {
    val n = minOf(b.size, max)
    for (i in 0 until n step 8) {
        append("%04x  ".format(i))
        for (j in i until i + 8) append(if (j < n) "%02x ".format(b[j]) else "   ")
        append(' ')
        for (j in i until minOf(i + 8, n)) { val c = b[j].toInt() and 0xFF; append(if (c in 32..126) c.toChar() else '.') }
        append('\n')
    }
    if (n < b.size) append("… ${b.size - n} bytes más\n")
}

@Composable
private fun ColumnScope.RawView(conn: Conn) {
    var asHex by remember { mutableStateOf(true) }
    val loaded by live<List<Chunk>?>(null) { conn.payload() }
    val data = loaded.orEmpty()
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { Chips(listOf(true, false), asHex, { if (it) "Hexadecimal" else "Texto" }) { asHex = it } }
    if (loaded?.isEmpty() == true) Empty("Sin datos guardados", "Activa «Guardar contenido» en Opciones y repite la captura.")
    SelectionContainer(Modifier.weight(1f)) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(data.size) { i ->
                val ch = data[i]
                Column {
                    Text("${if (ch.sent) "↑ Enviado" else "↓ Recibido"} · ${clock(ch.time)} · ${bytes(ch.data.size.toLong())}", color = if (ch.sent) Amber else Hot, style = MaterialTheme.typography.labelMedium)
                    Mono(if (asHex) hex(ch.data, 2048) else String(ch.data, 0, minOf(ch.data.size, 8192), Charsets.UTF_8).map { if (it.isISOControl() && it != '\n' && it != '\t') '·' else it }.joinToString(""))
                }
            }
            if (conn.truncated) item { Text("Se alcanzó el límite de contenido guardado para esta conexión.", color = Ash) }
        }
    }
}
