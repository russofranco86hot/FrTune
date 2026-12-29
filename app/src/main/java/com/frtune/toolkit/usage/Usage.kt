package com.frtune.toolkit.usage

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.BatteryManager
import android.os.health.SystemHealthManager
import android.os.health.UidHealthStats
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.tools.Shell
import com.frtune.toolkit.ui.*
import com.frtune.toolkit.priv.PrivLevel
import com.frtune.toolkit.priv.Priv
import java.util.Calendar

enum class Period(val label: String, val days: Int) { TODAY("Hoy", 0), WEEK("7 días", 7), MONTH("30 días", 30) }

class DataUse(val uid: Int) { var wifi = 0L; var mobile = 0L; val total get() = wifi + mobile }

class BatteryUse(val uid: Int, val score: Double, val lines: List<String>)

object UsageRepo {
    fun start(p: Period): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0); add(Calendar.DAY_OF_YEAR, -p.days)
    }.timeInMillis

    @Suppress("DEPRECATION")
    fun data(c: Context, p: Period): List<DataUse> {
        val nsm = c.getSystemService(NetworkStatsManager::class.java)
        val m = HashMap<Int, DataUse>()
        for (type in listOf(ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_MOBILE)) {
            val s = runCatching { nsm.querySummary(type, null, start(p), System.currentTimeMillis()) }.getOrNull() ?: continue
            val b = NetworkStats.Bucket()
            while (s.hasNextBucket()) {
                s.getNextBucket(b)
                val u = m.getOrPut(b.uid) { DataUse(b.uid) }
                if (type == ConnectivityManager.TYPE_WIFI) u.wifi += b.rxBytes + b.txBytes else u.mobile += b.rxBytes + b.txBytes
            }
            s.close()
        }
        return m.values.filter { it.total > 0 }.sortedByDescending { it.total }
    }

    /** Tiempo en primer plano y en servicio visible por paquete. */
    fun activity(c: Context, from: Long): Map<String, Pair<Long, Long>> {
        val ev = c.getSystemService(UsageStatsManager::class.java).queryEvents(from, System.currentTimeMillis())
        val fg = HashMap<String, Long>(); val fgs = HashMap<String, Long>()
        val open = HashMap<String, Long>(); val openS = HashMap<String, Long>()
        val e = UsageEvents.Event()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            val k = "${e.packageName}/${e.className}"
            when (e.eventType) {
                1 -> open[k] = e.timeStamp                       // ACTIVITY_RESUMED
                2, 23 -> open.remove(k)?.let { fg.merge(e.packageName, e.timeStamp - it, Long::plus) } // PAUSED / STOPPED
                19 -> openS.putIfAbsent(k, e.timeStamp)          // FOREGROUND_SERVICE_START
                20 -> openS.remove(k)?.let { fgs.merge(e.packageName, e.timeStamp - it, Long::plus) }
            }
        }
        val now = System.currentTimeMillis()
        open.forEach { (k, t) -> fg.merge(k.substringBefore('/'), now - t, Long::plus) }
        openS.forEach { (k, t) -> fgs.merge(k.substringBefore('/'), now - t, Long::plus) }
        return (fg.keys + fgs.keys).associateWith { (fg[it] ?: 0L) to (fgs[it] ?: 0L) }
    }

    fun hasBatteryStats(c: Context) = c.checkSelfPermission(android.Manifest.permission.BATTERY_STATS) == PackageManager.PERMISSION_GRANTED

    /** Medición del sistema desde la última carga completa. Requiere BATTERY_STATS. */
    fun measured(c: Context): List<BatteryUse> {
        val shm = c.getSystemService(SystemHealthManager::class.java)
        val uids = c.packageManager.getInstalledApplications(0).map { it.uid }.distinct()
        val out = ArrayList<BatteryUse>()
        uids.chunked(50).forEach { part ->
            val snaps = runCatching { shm.takeUidSnapshots(part.toIntArray()) }.getOrNull() ?: return@forEach
            part.forEachIndexed { i, uid ->
                val h = snaps[i] ?: return@forEachIndexed
                fun m(k: Int) = if (h.hasMeasurement(k)) h.getMeasurement(k) else 0L
                fun t(k: Int) = if (h.hasTimer(k)) h.getTimerTime(k) else 0L
                val cpu = m(UidHealthStats.MEASUREMENT_USER_CPU_TIME_MS) + m(UidHealthStats.MEASUREMENT_SYSTEM_CPU_TIME_MS)
                val wake = if (h.hasTimers(UidHealthStats.TIMERS_WAKELOCKS_PARTIAL)) h.getTimers(UidHealthStats.TIMERS_WAKELOCKS_PARTIAL).values.sumOf { it.time } else 0L
                val fg = t(UidHealthStats.TIMER_FOREGROUND_ACTIVITY)
                val gps = t(UidHealthStats.TIMER_GPS_SENSOR)
                val radio = m(UidHealthStats.MEASUREMENT_MOBILE_RX_BYTES) + m(UidHealthStats.MEASUREMENT_MOBILE_TX_BYTES)
                val wifi = m(UidHealthStats.MEASUREMENT_WIFI_RX_BYTES) + m(UidHealthStats.MEASUREMENT_WIFI_TX_BYTES)
                val s = energy(cpu, wake, fg, gps, radio, wifi)
                if (s > 0) out += BatteryUse(uid, s, listOfNotNull(
                    if (cpu > 0) "CPU ${duration(cpu)}" else null, if (fg > 0) "pantalla ${duration(fg)}" else null, if (wake > 0) "wakelock ${duration(wake)}" else null,
                    if (gps > 0) "GPS ${duration(gps)}" else null, if (radio > 0) "móvil ${bytes(radio)}" else null, if (wifi > 0) "Wi‑Fi ${bytes(wifi)}" else null))
            }
        }
        return out.sortedByDescending { it.score }
    }

    /** Aproximación sin permisos especiales: uso de pantalla, servicios y red. */
    fun estimated(c: Context, p: Period): List<BatteryUse> {
        val net = data(c, p).associateBy { it.uid }
        val act = HashMap<Int, Pair<Long, Long>>()
        activity(c, start(p)).forEach { (pkg, v) ->
            val uid = runCatching { c.packageManager.getApplicationInfo(pkg, 0).uid }.getOrNull() ?: return@forEach
            act.merge(uid, v) { a, b -> a.first + b.first to a.second + b.second }
        }
        return (net.keys + act.keys).filter { it >= 1000 }.map { uid ->
            val (fg, fgs) = act[uid] ?: (0L to 0L); val n = net[uid]
            BatteryUse(uid, energy(fg / 10, fgs / 4, fg, 0, n?.mobile ?: 0, n?.wifi ?: 0), listOfNotNull(
                if (fg > 0) "pantalla ${duration(fg)}" else null, if (fgs > 0) "servicio ${duration(fgs)}" else null,
                n?.mobile?.takeIf { it > 0 }?.let { "móvil ${bytes(it)}" }, n?.wifi?.takeIf { it > 0 }?.let { "Wi‑Fi ${bytes(it)}" }))
        }.filter { it.score > 0 }.sortedByDescending { it.score }
    }

    /** Peso energético relativo con consumos típicos en mA; sólo sirve para comparar apps entre sí. */
    fun energy(cpuMs: Long, wakeMs: Long, screenMs: Long, gpsMs: Long, mobile: Long, wifi: Long): Double =
        (cpuMs * 120.0 + wakeMs * 6.0 + screenMs * 180.0 + gpsMs * 50.0) / 3_600_000 + mobile / 1048576.0 * .08 + wifi / 1048576.0 * .015
}

@Composable
fun UsageScreen(startTab: Int) {
    val c = LocalContext()
    var tab by remember { mutableIntStateOf(startTab) }
    var period by remember { mutableStateOf(Period.TODAY) }
    val access by onResumeValue { hasUsageAccess(c) }
    val measured by onResumeValue { UsageRepo.hasBatteryStats(c) }
    Screen("Batería y datos") {
        Tabs(listOf("Batería por app", "Datos por app", "Batería ahora"), tab) { tab = it }
        if (tab == 2) { BatteryNow(); return@Screen }
        if (!access && !(tab == 0 && measured)) {
            Empty("Hace falta el acceso a datos de uso", "Android sólo muestra el consumo de otras apps si lo autorizas. Activa FrTune en la lista que se abrirá.") {
                Button({ c.open(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }) { Text("Abrir ajustes") }
            }
            return@Screen
        }
        if (tab == 1 || !measured) Chips(Period.entries, period, { it.label }, Modifier.padding(16.dp, 8.dp)) { period = it }
        if (tab == 0) BatteryList(measured, period) else DataList(period)
    }
}

@Composable
private fun ColumnScope.DataList(period: Period) {
    val c = LocalContext()
    var sort by remember { mutableIntStateOf(0) }
    val list by produceState<List<DataUse>?>(null, period) { value = null; value = io { UsageRepo.data(c, period).onEach { Apps.uid(it.uid) } } }
    val l = list ?: return LinearProgressIndicator(Modifier.fillMaxWidth())
    val shown = remember(l, sort) { when (sort) { 1 -> l.filter { it.mobile > 0 }.sortedByDescending { it.mobile }; 2 -> l.filter { it.wifi > 0 }.sortedByDescending { it.wifi }; else -> l } }
    val max = shown.maxOfOrNull { if (sort == 1) it.mobile else if (sort == 2) it.wifi else it.total }?.coerceAtLeast(1) ?: 1
    Row(Modifier.padding(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        Column { Text(bytes(l.sumOf { it.mobile }), style = MaterialTheme.typography.titleLarge); Text("Datos móviles", color = Hot) }
        Column { Text(bytes(l.sumOf { it.wifi }), style = MaterialTheme.typography.titleLarge); Text("Wi‑Fi", color = Amber) }
    }
    Chips(listOf(0, 1, 2), sort, { listOf("Total", "Sólo móvil", "Sólo Wi‑Fi")[it] }, Modifier.padding(horizontal = 16.dp)) { sort = it }
    LazyColumn(Modifier.weight(1f)) {
        items(shown, { it.uid }) { u ->
            val a = Apps.uid(u.uid); val v = if (sort == 1) u.mobile else if (sort == 2) u.wifi else u.total
            UsageRow(if (u.uid == -4) "Apps desinstaladas" else if (u.uid == -5) "Punto de acceso compartido" else a.label, a.pkg, "Móvil ${bytes(u.mobile)} · Wi‑Fi ${bytes(u.wifi)}", bytes(v), v.toFloat() / max)
        }
    }
}

@Composable
private fun UsageRow(label: String, pkg: String, sub: String, value: String, frac: Float) = Item(label, leading = { AppIcon(pkg) }, trailing = { Text(value, style = MaterialTheme.typography.titleMedium) }, onClick = openApp(pkg)).also {
    Column(Modifier.padding(start = 72.dp, end = 16.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LinearProgressIndicator({ frac.coerceIn(0f, 1f) }, Modifier.fillMaxWidth(), drawStopIndicator = {})
        Text(sub, color = Ash, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun openApp(pkg: String): (() -> Unit)? { val nav = LocalNav.current; return if ('.' in pkg) ({ nav?.navigate("app/$pkg") }) else null }

@Composable
private fun ColumnScope.BatteryList(measured: Boolean, period: Period) {
    val c = LocalContext(); val job = rememberJob()
    var m by remember(measured) { mutableStateOf(measured) }
    val list by produceState<List<BatteryUse>?>(null, period, m) { value = null; value = io { (if (m) UsageRepo.measured(c) else UsageRepo.estimated(c, period)).onEach { Apps.uid(it.uid) } } }
    val cmd = "adb shell pm grant ${c.packageName} android.permission.BATTERY_STATS"
    val l = list
    val total = l?.sumOf { it.score }?.coerceAtLeast(1e-9) ?: 1.0
    LazyColumn(Modifier.weight(1f)) {
        item {
            Panel(modifier = Modifier.padding(16.dp, 4.dp)) {
                if (m) Text("Actividad medida por Android desde la última carga completa. El porcentaje compara las apps entre sí.", color = Ash)
                else {
                    Text("Estimación según pantalla, servicios y red. Para usar CPU, wakelocks y GPS medidos por Android, concede el permiso una sola vez. Con ADB (Shizuku) o root se hace aquí mismo, sin PC:", color = Ash)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({ job.run("Concediendo…") {
                            io { Priv.grantSelf("android.permission.BATTERY_STATS") }
                            m = UsageRepo.hasBatteryStats(c); c.toast(if (m) "Concedido" else "Actívalo primero en «Acceso»")
                        } }) { Text("Conceder aquí") }
                        OutlinedButton({ c.copy(cmd) }) { Text("Copiar para PC") }
                    }
                    Mono(cmd)
                }
            }
        }
        if (l == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        else if (l.isEmpty()) item { Empty("Sin actividad registrada", "Todavía no hay datos para este periodo.") }
        else items(l, { it.uid }) { u -> val a = Apps.uid(u.uid); UsageRow(a.label, a.pkg, u.lines.joinToString(" · "), "%.1f %%".format(u.score / total * 100), (u.score / l[0].score).toFloat()) }
    }
}

@Composable
private fun ColumnScope.BatteryNow() {
    val c = LocalContext()
    val bm = remember { c.getSystemService(BatteryManager::class.java) }
    val history = remember { mutableStateListOf<Float>() }
    val i by produceState<Intent?>(null) {
        while (true) {
            value = c.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            // Hay fabricantes que informan en mA y no en µA
            val raw = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            if (raw != Int.MIN_VALUE) { history += if (kotlin.math.abs(raw) > 20_000) raw / 1000f else raw.toFloat(); if (history.size > 90) history.removeAt(0) }
            kotlinx.coroutines.delay(1000)
        }
    }
    val b = i ?: return
    val pct = b.getIntExtra("level", 0) * 100 / b.getIntExtra("scale", 100).coerceAtLeast(1)
    val volt = b.getIntExtra("voltage", 0)
    Scrolling {
        Spacer(Modifier.height(4.dp))
        Panel {
            Text("$pct %", style = MaterialTheme.typography.headlineMedium)
            LinearProgressIndicator({ pct / 100f }, Modifier.fillMaxWidth(), drawStopIndicator = {})
            KeyValue("Estado", when (b.getIntExtra("status", 1)) { 2 -> "Cargando"; 3 -> "Descargando"; 4 -> "Conectada, sin cargar"; 5 -> "Completa"; else -> "Desconocido" })
            KeyValue("Fuente", when (b.getIntExtra("plugged", 0)) { 1 -> "Cargador"; 2 -> "USB"; 4 -> "Inalámbrica"; else -> "Batería" })
            KeyValue("Temperatura", "%.1f °C".format(b.getIntExtra("temperature", 0) / 10f)); KeyValue("Voltaje", "%.3f V".format(volt / 1000f))
            KeyValue("Salud", when (b.getIntExtra("health", 1)) { 2 -> "Buena"; 3 -> "Sobrecalentada"; 4 -> "Agotada"; 5 -> "Sobretensión"; 7 -> "Fría"; else -> "Desconocida" })
            b.getStringExtra("technology")?.let { KeyValue("Tecnología", it) }
            if (android.os.Build.VERSION.SDK_INT >= 34) b.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1).takeIf { it > 0 }?.let { KeyValue("Ciclos", "$it") }
            val charge = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            if (charge > 0 && pct > 0) KeyValue("Capacidad estimada", "${charge / 1000 * 100 / pct} mAh")
        }
        if (history.isNotEmpty()) Panel("Corriente") {
            Text("%.0f mA · %.2f W".format(history.last(), kotlin.math.abs(history.last()) * volt / 1_000_000f), style = MaterialTheme.typography.titleLarge)
            Graph(history, Amber); Text("Últimos 90 segundos. El signo depende del fabricante.", color = Ash, style = MaterialTheme.typography.bodySmall)
        }
    }
}
