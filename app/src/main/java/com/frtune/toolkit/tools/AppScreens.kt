package com.frtune.toolkit.tools

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.ui.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.frtune.toolkit.priv.PrivLevel
import com.frtune.toolkit.priv.Priv
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Composable
fun AppsScreen() {
    val nav = LocalNav.current; val c = LocalContext(); var q by remember { mutableStateOf("") }; var f by remember { mutableIntStateOf(0) }
    val resumed by onResumeValue { System.nanoTime() }
    val l by produceState<List<Pair<AppRef, Boolean>>?>(null, resumed) { value = io { Apps.installed().map { it to runCatching { c.packageManager.getApplicationInfo(it.pkg, 0).enabled }.getOrDefault(true) } } }
    val shown = remember(l, q, f) { l.orEmpty().filter { (a, on) -> (q.isBlank() || a.label.contains(q, true) || a.pkg.contains(q, true)) && when (f) { 0 -> !a.system; 1 -> a.system; 2 -> !on; else -> true } } }
    Screen("Aplicaciones") {
        Field(q, { q = it }, "Buscar", Modifier.fillMaxWidth().padding(16.dp, 4.dp)); Chips(listOf(0, 1, 2, 3), f, { listOf("Usuario", "Sistema", "Desactivadas", "Todas")[it] }, Modifier.padding(16.dp, 4.dp)) { f = it }
        if (l == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else Text("${shown.size} aplicaciones", Modifier.padding(16.dp, 4.dp), color = Ash)
        LazyColumn(Modifier.weight(1f)) { items(shown, { it.first.pkg }) { (a, on) -> Item(a.label, a.pkg + if (on) "" else " · desactivada", leading = { AppIcon(a.pkg) }) { nav?.navigate("app/${a.pkg}") } } }
    }
}

/** Copia el APK, o un .apks con todas las partes si la app está dividida. */
private fun export(pi: PackageInfo): File {
    val ai = pi.applicationInfo!!; val parts = listOf(ai.sourceDir) + ai.splitSourceDirs.orEmpty(); val base = File(shareDir(), "${pi.packageName}_${pi.versionName?.replace(Regex("[^A-Za-z0-9._-]"), "_")}")
    if (parts.size == 1) return File(base.path + ".apk").also { File(parts[0]).copyTo(it, true) }
    return File(base.path + ".apks").also { f -> ZipOutputStream(f.outputStream().buffered()).use { z -> z.setLevel(0); parts.forEach { p -> z.putNextEntry(ZipEntry(File(p).name)); File(p).inputStream().use { it.copyTo(z) }; z.closeEntry() } } }
}

@Composable
fun AppDetail(pkg: String) {
    val c = LocalContext(); val job = rememberJob(); val pm = c.packageManager
    var tick by remember { mutableIntStateOf(0) }; var ask by remember { mutableStateOf<Triple<String, String, String>?>(null) }
    val resumed by onResumeValue { System.nanoTime() }
    @Suppress("DEPRECATION") val pi = remember(tick, resumed) { runCatching { pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS or PackageManager.GET_SERVICES or PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS) }.getOrNull() ?: runCatching { pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS) }.getOrNull() }
    val lvl by Priv.level.collectAsStateWithLifecycle(); val rooted = lvl != PrivLevel.NONE
    if (pi == null) { Screen("Aplicación") { Empty("No está instalada", "Puede que se haya desinstalado.") }; return }
    val ai = pi.applicationInfo!!; val label = pm.getApplicationLabel(ai).toString(); val u = Uri.parse("package:$pkg")
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { d -> if (d != null) job.run("Guardando…") { io { val f = export(pi); c.contentResolver.openOutputStream(d)!!.use { o -> f.inputStream().use { it.copyTo(o) } }; f.delete() }; c.toast("APK guardado") } }
    fun root(cmd: String) = job.run("Aplicando…") { val r = io { Priv.exec(cmd) }; c.toast(if (r.ok) "Hecho" else r.out.take(200)); tick++ }
    ask?.let { (t, d, cmd) -> Confirm(t, d, "Continuar", { ask = null }) { root(cmd) } }
    val q = Shell.quote(pkg)
    Screen(label) { Scrolling {
        Panel { Item(label, pkg, leading = { AppIcon(pkg, 48.dp) })
            @OptIn(ExperimentalLayoutApi::class) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pm.getLaunchIntentForPackage(pkg)?.let { i -> Button({ c.open(i) }) { Text("Abrir") } }
                OutlinedButton({ c.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, u)) }) { Text("Ajustes") }
                OutlinedButton({ c.open(Intent(Intent.ACTION_DELETE, u)) }) { Text("Desinstalar") }
                OutlinedButton({ save.launch("$pkg." + if (ai.splitSourceDirs.isNullOrEmpty()) "apk" else "apks") }) { Text("Guardar APK") }
                OutlinedButton({ job.run("Preparando…") { c.share(io { export(pi) }, "application/octet-stream") } }) { Text("Compartir APK") }
            } }
        if (rooted) Panel("Acciones ADB / root") { @OptIn(ExperimentalLayoutApi::class) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ root("am force-stop $q") }) { Text("Forzar cierre") }
            OutlinedButton({ if (ai.enabled) ask = Triple("Desactivar $label", "Dejará de funcionar hasta que la actives de nuevo. Desactivar apps del sistema puede causar fallos.", "pm disable-user --user 0 $q") else root("pm enable $q") }) { Text(if (ai.enabled) "Desactivar" else "Activar") }
            OutlinedButton({ root("rm -rf /data/data/$q/cache/* /data/data/$q/code_cache/*") }) { Text("Borrar caché") }
            OutlinedButton({ ask = Triple("Borrar datos de $label", "Se perderán su configuración, cuentas y archivos internos.", "pm clear $q") }) { Text("Borrar datos") }
            OutlinedButton({ root("cmd appops set $q RUN_ANY_IN_BACKGROUND ignore") }) { Text("Restringir segundo plano") }
        } }
        Panel("Detalles") {
            KeyValue("Versión", "${pi.versionName} (${if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else 0})"); KeyValue("SDK", "mínimo ${ai.minSdkVersion} · objetivo ${ai.targetSdkVersion}"); KeyValue("UID", "${ai.uid}")
            KeyValue("Instalada", dateTime(pi.firstInstallTime)); KeyValue("Actualizada", dateTime(pi.lastUpdateTime)); KeyValue("Tamaño del APK", bytes((listOf(ai.sourceDir) + ai.splitSourceDirs.orEmpty()).sumOf { File(it).length() }))
            KeyValue("Origen", runCatching { if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(pkg).installingPackageName else @Suppress("DEPRECATION") pm.getInstallerPackageName(pkg) }.getOrNull()?.let { Apps.label(it) } ?: "Instalación manual"); KeyValue("Ruta", ai.sourceDir)
            KeyValue("Componentes", "${pi.activities?.size ?: 0} actividades · ${pi.services?.size ?: 0} servicios · ${pi.receivers?.size ?: 0} receptores")
        }
        val boot = remember(tick, resumed) { pm.queryBroadcastReceivers(Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(pkg), PackageManager.MATCH_DISABLED_COMPONENTS).map { it.activityInfo.name } }
        if (boot.isNotEmpty()) Panel("Arranque con el sistema") { boot.forEach { n ->
            val on = pm.getComponentEnabledSetting(android.content.ComponentName(pkg, n)).let { it == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT || it == PackageManager.COMPONENT_ENABLED_STATE_ENABLED }
            SwitchRow(n.substringAfterLast('.'), on, if (rooted) null else "Cambiarlo requiere ADB o root") { if (rooted) root("pm ${if (it) "enable" else "disable"} ${Shell.quote("$pkg/$n")}") else c.toast("Cambiarlo requiere ADB o root") } } }
        val perms = pi.requestedPermissions.orEmpty().mapIndexed { i, p -> p to ((pi.requestedPermissionsFlags?.get(i) ?: 0) and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0) }.sortedByDescending { it.second }
        Panel("Permisos (${perms.count { it.second }} de ${perms.size} concedidos)") { perms.forEach { (p, g) -> Text(p.substringAfterLast('.'), color = if (g) Bone else Ash, style = MaterialTheme.typography.bodyMedium) } }
    } }
}
