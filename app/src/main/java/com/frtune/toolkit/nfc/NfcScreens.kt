package com.frtune.toolkit.nfc

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.frtune.toolkit.App
import com.frtune.toolkit.net.AppPicker
import com.frtune.toolkit.ui.*
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private class Pending(val title: String, val action: (Tag) -> String?)
private class Draft(val kind: RecordKind, val values: List<String>)

@Composable
fun NfcScreen() {
    val c = LocalContext(); val act = c as Activity
    val adapter = remember { NfcAdapter.getDefaultAdapter(c) }
    val enabled by onResumeValue { adapter?.isEnabled == true }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<Pending?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<TagReport?>(null) }
    var memory by remember { mutableStateOf(false) }

    val handler by rememberUpdatedState { tag: Tag ->
        val p = pending
        val wantMemory = memory
        if (p == null) {
            val r = runCatching { TagOps.read(tag, wantMemory) }
            scope.launch { r.onSuccess { report = it; tab = 0 }.onFailure { c.toast("No se pudo leer: mantén la etiqueta quieta") } }
        } else {
            val r = runCatching { p.action(tag) }
            scope.launch { r.onSuccess { if (it != null) { pending = null; status = it } }.onFailure { c.toast(errText(it).ifBlank { "Se perdió el contacto con la etiqueta" }) } }
        }
        Unit
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(enabled) {
        if (enabled) adapter?.enableReaderMode(act, { handler(it) }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V or NfcAdapter.FLAG_READER_NFC_BARCODE, null)
        onPauseOrDispose { runCatching { adapter?.disableReaderMode(act) } }
    }

    val ask: (String, (Tag) -> String?) -> Unit = { t, a -> if (adapter == null) c.toast("Este teléfono no tiene NFC") else if (!enabled) c.open(Intent(Settings.ACTION_NFC_SETTINGS)) else pending = Pending(t, a) }

    pending?.let { p ->
        AlertDialog({ pending = null }, title = { Text(p.title) }, text = { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) { CircularProgressIndicator(); Text("Acerca la etiqueta a la parte trasera del teléfono y no la muevas.") } },
            confirmButton = { TextButton({ pending = null }) { Text("Cancelar") } }, properties = DialogProperties(dismissOnClickOutside = false))
    }
    status?.let { AlertDialog({ status = null }, title = { Text("Listo") }, text = { SelectionContainer { Text(it) } }, confirmButton = { Button({ status = null }) { Text("Aceptar") } }) }

    Screen("Etiquetas NFC") {
        Tabs(listOf("Leer", "Escribir", "Tareas", "Herramientas"), tab) { tab = it }
        if (adapter == null) Text("Este teléfono no tiene NFC. Puedes preparar contenido, pero no leer ni escribir.", Modifier.padding(16.dp), color = Amber)
        else if (!enabled) Item("El NFC está apagado", "Pulsa para activarlo", Icons.Default.Nfc) { c.open(Intent(Settings.ACTION_NFC_SETTINGS)) }
        when (tab) {
            0 -> ReadTab(report, memory, { memory = it }) { ask("Escribir copia") { t -> TagOps.write(t, it) } }
            1 -> WriteTab(ask)
            2 -> TaskTab(ask)
            else -> ToolsTab(ask)
        }
    }
}

@Composable
private fun ColumnScope.ReadTab(r: TagReport?, memory: Boolean, onMemory: (Boolean) -> Unit, onCopy: (NdefMessage) -> Unit) = Scrolling {
    val c = LocalContext()
    Spacer(Modifier.height(4.dp))
    Panel { SwitchRow("Leer también la memoria", memory, "NTAG, Ultralight, MIFARE Classic con claves estándar e ISO 15693", onMemory) }
    if (r == null) { Empty("Acerca una etiqueta", "Se detectan NFC‑A, NFC‑B, FeliCa, ISO 15693 e ISO 14443‑4. Las tarjetas RFID de 125 kHz no se pueden leer con ningún teléfono."); return@Scrolling }
    Panel(r.type) { KeyValue("Número de serie", r.uid); r.details.forEach { (k, v) -> KeyValue(k, v) }; KeyValue("Tecnologías", r.techs.joinToString()) }
    r.message?.records?.forEach { rec ->
        val d = remember(rec) { RecordReader.decode(rec) }
        Panel(d.title) {
            SelectionContainer { Text(d.text) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedButton({ c.copy(d.text) }) { Text("Copiar") }; d.uri?.let { u -> OutlinedButton({ c.open(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }) { Text("Abrir") } } }
        }
    }
    r.message?.let { m -> Button({ onCopy(m) }) { Text("Copiar a otra etiqueta") } }
    r.memory?.let { Panel("Memoria") { SelectionContainer { Mono(it) }; OutlinedButton({ c.copy(it) }) { Text("Copiar volcado") } } }
}

/** Formulario genérico a partir de la descripción de campos; lo comparten registros y tareas. */
@Composable
fun SpecDialog(title: String, specs: List<FieldSpec>, initial: List<String>? = null, onDismiss: () -> Unit, onOk: (List<String>) -> Unit) {
    val c = LocalContext()
    val v = remember { mutableStateListOf(*(initial ?: specs.map { it.default }).toTypedArray()) }
    var pick by remember { mutableIntStateOf(-1) }
    if (pick >= 0) AppPicker(emptySet(), { pick = -1 }, single = true) { s -> v[specs.indexOfFirst { it.kind == FieldKind.APP }] = s.first() }
    FormDialog(title, "Añadir", onDismiss, specs.indices.all { !specs[it].required || v[it].isNotBlank() || specs[it].kind == FieldKind.CHOICE },
        { try { onOk(v.toList()) } catch (e: Exception) { c.toast(errText(e)) } }) {
        specs.forEachIndexed { i, s ->
            when (s.kind) {
                FieldKind.CHOICE -> { Text(s.label, color = Ash, style = MaterialTheme.typography.labelMedium); Chips(s.choices, s.choices.firstOrNull { it.first == v[i] }, { it.second }) { v[i] = it.first } }
                FieldKind.APP -> OutlinedButton({ pick = i }) { Text(if (v[i].isBlank()) "Elegir aplicación" else Apps.label(v[i])) }
                else -> Field(v[i], { v[i] = it }, s.label + if (s.required) "" else " (opcional)", lines = if (s.kind == FieldKind.MULTILINE) 3 else 1,
                    type = when (s.kind) { FieldKind.NUMBER -> KeyboardType.Number; FieldKind.PHONE -> KeyboardType.Phone; FieldKind.EMAIL -> KeyboardType.Email; FieldKind.URL -> KeyboardType.Uri; else -> KeyboardType.Text })
            }
        }
    }
}

/** Perfiles guardados: nombre → lista de [tipo, argumentos…]. */
private class Profiles(val key: String) {
    var all by mutableStateOf(load())
    private fun load(): Map<String, List<List<String>>> { val o = JSONObject(App.prefs.getString(key, "{}")!!); return o.keys().asSequence().associateWith { k -> val a = o.getJSONArray(k); List(a.length()) { i -> val r = a.getJSONArray(i); List(r.length()) { r.getString(it) } } } }
    fun put(name: String, v: List<List<String>>?) {
        all = if (v == null) all - name else all + (name to v)
        App.prefs.edit().putString(key, JSONObject().also { o -> all.forEach { (k, l) -> o.put(k, JSONArray(l.map { JSONArray(it) })) } }.toString()).apply()
    }
}

@Composable
private fun ProfileBar(p: Profiles, current: List<List<String>>, onLoad: (List<List<String>>) -> Unit) {
    var save by remember { mutableStateOf(false) }; var open by remember { mutableStateOf(false) }
    if (save) PromptDialog("Guardar perfil", "Nombre", confirm = "Guardar", onDismiss = { save = false }) { if (it.isNotBlank()) p.put(it.trim(), current) }
    if (open) AlertDialog({ open = false }, title = { Text("Perfiles") }, confirmButton = { TextButton({ open = false }) { Text("Cerrar") } }, text = {
        Column { if (p.all.isEmpty()) Text("Aún no has guardado ninguno."); p.all.forEach { (n, l) -> Item(n, "${l.size} elementos", trailing = { IconButton({ p.put(n, null) }) { Icon(Icons.Default.Delete, "Eliminar") } }) { open = false; onLoad(l) } } }
    })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { TextButton({ open = true }) { Text("Perfiles (${p.all.size})") }; TextButton({ save = true }, enabled = current.isNotEmpty()) { Text("Guardar") } }
}

@Composable
private fun ColumnScope.WriteTab(ask: (String, (Tag) -> String?) -> Unit) {
    val c = LocalContext()
    val drafts = remember { mutableStateListOf<Draft>() }
    val profiles = remember { Profiles("nfc.records") }
    var choose by remember { mutableStateOf(false) }; var edit by remember { mutableStateOf<RecordKind?>(null) }; var lock by remember { mutableStateOf(false) }
    if (choose) KindList("Añadir registro", RecordKind.entries.map { "" to it }, { it.label }, { choose = false }) { edit = it }
    edit?.let { k -> SpecDialog(k.label, k.fields, onDismiss = { edit = null }) { v -> k.build(v); drafts += Draft(k, v); edit = null } }
    val msg = remember(drafts.toList()) { runCatching { message(drafts.map { it.kind.build(it.values) }) }.getOrNull() }
    Scrolling {
        ProfileBar(profiles, drafts.map { listOf(it.kind.name) + it.values }) { l -> drafts.clear(); l.forEach { r -> runCatching { drafts += Draft(RecordKind.valueOf(r[0]), r.drop(1)) } } }
        if (drafts.isEmpty()) Empty("Nada que escribir todavía", "Añade uno o varios registros. El teléfono que lea la etiqueta actuará según el primero.")
        else Panel { drafts.forEachIndexed { i, d -> Item(d.kind.label, d.values.filter { it.isNotBlank() }.joinToString(" · "), trailing = { Reorder(drafts, i) }) } }
        OutlinedButton({ choose = true }) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("Añadir registro") }
        if (msg != null) {
            Text("Ocupa ${msg.byteArrayLength} bytes. NTAG213 admite 144, NTAG215 504 y NTAG216 888 (algo menos según el formato).", color = Ash)
            SwitchRow("Bloquear después de escribir", lock, "Permanente: nadie podrá volver a modificarla") { lock = it }
            Button({ val l = lock; ask("Escribir etiqueta") { TagOps.write(it, msg, l) } }) { Text("Escribir etiqueta") }
        }
    }
}

@Composable
private fun <T> Reorder(l: MutableList<T>, i: Int) = Row {
    IconButton({ if (i > 0) l.add(i - 1, l.removeAt(i)) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Subir") }
    IconButton({ l.removeAt(i) }) { Icon(Icons.Default.Close, "Quitar") }
}

@Composable
private fun <T> KindList(title: String, items: List<Pair<String, T>>, label: (T) -> String, onDismiss: () -> Unit, onPick: (T) -> Unit) = AlertDialog(onDismiss, title = { Text(title) }, confirmButton = { TextButton(onDismiss) { Text("Cancelar") } }, text = {
    var last: String? = null
    androidx.compose.foundation.lazy.LazyColumn(Modifier.height(440.dp)) {
        items.groupBy { it.first }.forEach { (g, l) ->
            if (g.isNotEmpty()) item { Text(g, Modifier.padding(16.dp, 12.dp, 16.dp, 0.dp), color = Amber, style = MaterialTheme.typography.labelLarge) }
            items(l.size) { i -> Item(label(l[i].second)) { onDismiss(); onPick(l[i].second) } }
        }
    }
})

@Composable
private fun ColumnScope.TaskTab(ask: (String, (Tag) -> String?) -> Unit) {
    val c = LocalContext(); val job = rememberJob()
    val tasks = remember { mutableStateListOf<Task>() }
    val profiles = remember { Profiles("nfc.tasks") }
    var choose by remember { mutableStateOf(false) }; var edit by remember { mutableStateOf<TaskKind?>(null) }
    if (choose) KindList("Añadir tarea", TaskKind.entries.map { it.group to it }, { it.label }, { choose = false }) { if (it.fields.isEmpty()) tasks += Task(it, emptyList()) else edit = it }
    edit?.let { k -> SpecDialog(k.label, k.fields.toList(), onDismiss = { edit = null }) { v -> tasks += Task(k, v); edit = null } }
    Scrolling {
        ProfileBar(profiles, tasks.map { listOf(it.kind.id) + it.args }) { l -> tasks.clear(); l.forEach { r -> TaskKind.entries.firstOrNull { it.id == r[0] }?.let { tasks += Task(it, r.drop(1)) } } }
        if (tasks.isEmpty()) Empty("Automatiza con una etiqueta", "Añade las tareas en orden. Se ejecutarán al tocar la etiqueta, aunque FrTune esté cerrada.")
        else Panel { tasks.forEachIndexed { i, t -> Item("${i + 1}. ${t.describe()}", trailing = { Reorder(tasks, i) }) } }
        OutlinedButton({ choose = true }) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("Añadir tarea") }
        if (tasks.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    val b = Tasks.encode(tasks.toList())
                    // El registro AAR garantiza que Android abra FrTune
                    val m = message(listOf(NdefRecord.createMime(Tasks.MIME, b), NdefRecord.createApplicationRecord(c.packageName)))
                    ask("Escribir tareas") { t -> TagOps.write(t, m).also { Tasks.trust(b) } }
                }) { Text("Escribir etiqueta") }
                OutlinedButton({ job.run("Ejecutando…") { val e = Tasks.run(c, tasks.toList()); c.toast(if (e.isEmpty()) "Tareas completadas" else e.joinToString("\n")) } }) { Text("Probar") }
            }
            Text("${Tasks.encode(tasks.toList()).size + 60} bytes aproximados", color = Ash)
        }
    }
}

@Composable
private fun ColumnScope.ToolsTab(ask: (String, (Tag) -> String?) -> Unit) {
    var dlg by remember { mutableStateOf("") }
    val c = LocalContext()
    when (dlg) {
        "lock" -> Confirm("Bloquear etiqueta", "Quedará en sólo lectura para siempre. No se puede deshacer.", "Bloquear", { dlg = "" }) { ask("Bloquear etiqueta") { TagOps.lock(it) } }
        "wipe" -> Confirm("Poner memoria a cero", "Se borrará toda la memoria de usuario de la etiqueta.", "Borrar todo", { dlg = "" }) { ask("Poner memoria a cero") { TagOps.wipe(it) } }
        "pass" -> PromptDialog("Proteger con contraseña", "Contraseña", confirm = "Continuar", onDismiss = { dlg = "" }) { p -> ask("Proteger etiqueta") { TagOps.setPassword(it, p) } }
        "unpass" -> PromptDialog("Quitar contraseña", "Contraseña", confirm = "Continuar", onDismiss = { dlg = "" }) { p -> ask("Quitar contraseña") { TagOps.removePassword(it, p) } }
        "raw" -> {
            var tech by remember { mutableStateOf("NfcA") }; var cmd by remember { mutableStateOf("") }
            FormDialog("Comandos avanzados", "Enviar", { dlg = "" }, onConfirm = {
                try { val l = cmd.lines().filter { it.isNotBlank() }.map { unhex(it) }; require(l.isNotEmpty()) { "Escribe al menos un comando" }; val t = tech; dlg = ""; ask("Enviar comandos") { TagOps.raw(it, t, l) } } catch (e: Exception) { c.toast(errText(e)) }
            }) { Chips(listOf("NfcA", "NfcB", "NfcF", "NfcV", "IsoDep"), tech, { it }) { tech = it }; Field(cmd, { cmd = it }, "Hexadecimal, uno por línea", lines = 4, hint = "60") ; Text("Un comando equivocado puede inutilizar la etiqueta.", color = Amber) }
        }
    }
    Scrolling {
        Item("Copiar etiqueta", "Lee una y escribe su contenido en otra", Icons.Default.ContentCopy) {
            ask("Copiar: acerca la original") { t -> val m = TagOps.readNdef(t); copied = m; null.also { copyStep = true } }
        }
        Item("Borrar contenido", "Deja la etiqueta vacía y reutilizable", Icons.Default.CleaningServices) { ask("Borrar etiqueta") { TagOps.erase(it) } }
        Item("Formatear como NDEF", "Prepara etiquetas nuevas", Icons.Default.Refresh) { ask("Formatear etiqueta") { TagOps.erase(it) } }
        Item("Poner memoria a cero", "NTAG21x y Ultralight EV1", Icons.Default.DeleteSweep) { dlg = "wipe" }
        Item("Proteger con contraseña", "Impide escribir sin la clave. NTAG21x", Icons.Default.Lock) { dlg = "pass" }
        Item("Quitar contraseña", "Necesitas la clave original", Icons.Default.LockOpen) { dlg = "unpass" }
        Item("Bloquear para siempre", "Convierte la etiqueta en sólo lectura", Icons.Default.Shield) { dlg = "lock" }
        Item("Comandos avanzados", "Envía bytes directamente al chip", Icons.Default.Terminal) { dlg = "raw" }
        Item("Olvidar etiquetas de confianza", "Volverán a pedir confirmación antes de ejecutar tareas", Icons.Default.Security) { Tasks.forgetAll(); c.toast("Hecho") }
    }
    if (copyStep) { val m = copied; copyStep = false; if (m != null) ask("Copiar: acerca la etiqueta de destino") { TagOps.write(it, m) } }
}

private var copied: NdefMessage? = null
private var copyStep by mutableStateOf(false)
