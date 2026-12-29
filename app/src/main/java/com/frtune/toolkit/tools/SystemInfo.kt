package com.frtune.toolkit.tools

import com.frtune.toolkit.priv.Priv
import com.frtune.toolkit.priv.PrivLevel

import android.app.ActivityManager
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import com.frtune.toolkit.ui.bytes
import com.frtune.toolkit.ui.duration
import java.io.File

object SystemInfo {
    private const val CPU = "/sys/devices/system/cpu"
    val cores = Runtime.getRuntime().availableProcessors()
    private fun num(p: String) = runCatching { File(p).readText().trim().toLong() }.getOrNull()
    /** kHz actuales, mínimos y máximos del núcleo; null si el sistema no deja leerlos. */
    fun freq(i: Int): Triple<Long, Long, Long>? {
        val cur = num("$CPU/cpu$i/cpufreq/scaling_cur_freq") ?: return null
        return Triple(cur, num("$CPU/cpu$i/cpufreq/cpuinfo_min_freq") ?: 0, num("$CPU/cpu$i/cpufreq/cpuinfo_max_freq") ?: 1)
    }
    fun governor(i: Int) = runCatching { File("$CPU/cpu$i/cpufreq/scaling_governor").readText().trim() }.getOrNull()

    fun memory(c: Context): Pair<Long, Long> { val m = ActivityManager.MemoryInfo(); c.getSystemService(ActivityManager::class.java).getMemoryInfo(m); return (m.totalMem - m.availMem) to m.totalMem.coerceAtLeast(1) }
    fun storage(p: File = Environment.getDataDirectory()): Pair<Long, Long> { val s = StatFs(p.path); return (s.totalBytes - s.availableBytes) to s.totalBytes.coerceAtLeast(1) }

    fun temps(): List<Pair<String, Float>> = File("/sys/class/thermal").listFiles().orEmpty().filter { it.name.startsWith("thermal_zone") }.mapNotNull { z ->
        val t = num("${z.path}/temp") ?: return@mapNotNull null; val v = if (t > 1000) t / 1000f else t.toFloat()
        runCatching { File(z, "type").readText().trim() to v }.getOrNull()?.takeIf { v in 1f..130f }
    }.sortedByDescending { it.second }

    fun device(c: Context): Map<String, List<Pair<String, String>>> {
        val dm = c.resources.displayMetrics; val sm = c.getSystemService(SensorManager::class.java); val st = storage(); val mem = memory(c)
        return linkedMapOf(
            "Dispositivo" to listOf("Marca" to Build.MANUFACTURER, "Modelo" to Build.MODEL, "Nombre interno" to Build.DEVICE, "Placa" to Build.BOARD, "Hardware" to Build.HARDWARE) + if (Build.VERSION.SDK_INT >= 31) listOf("SoC" to "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}") else emptyList(),
            "Android" to listOf("Versión" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})", "Parche de seguridad" to Build.VERSION.SECURITY_PATCH, "Compilación" to Build.DISPLAY, "Kernel" to (System.getProperty("os.version") ?: "–"), "Huella" to Build.FINGERPRINT, "Bootloader" to Build.BOOTLOADER, "Encendido desde hace" to duration(SystemClock.elapsedRealtime()), "Root (su)" to if (Shell.suPresent()) "Detectado" else "No detectado"),
            "Procesador y memoria" to listOf("Núcleos" to "$cores", "Arquitecturas" to Build.SUPPORTED_ABIS.joinToString(), "RAM" to "${bytes(mem.first)} de ${bytes(mem.second)}", "Almacenamiento" to "${bytes(st.first)} de ${bytes(st.second)}"),
            "Pantalla" to listOf("Resolución" to "${dm.widthPixels} × ${dm.heightPixels}", "Densidad" to "${dm.densityDpi} ppp"),
            "Sensores" to sm.getSensorList(Sensor.TYPE_ALL).map { it.name to "${it.vendor} · %.2f mA".format(it.power) },
        )
    }

    class Proc(val pid: Int, val user: String, val cpu: Float, val mem: String, val name: String)
    /** Con root se ven todos los procesos; sin él Android sólo muestra los propios. */
    fun processes(root: Boolean): List<Proc> {
        val cmd = "top -b -n 1 -m 80 -o PID,USER,%CPU,RES,ARGS"
        val out = (if (root) Priv.exec(cmd) else Shell.run(cmd)).out.lines()
        val i = out.indexOfFirst { it.contains("PID") && it.contains("USER") }
        return out.drop(i + 1).mapNotNull { l -> val p = l.trim().split(Regex("\\s+"), 5); if (p.size < 5) null else Proc(p[0].toIntOrNull() ?: return@mapNotNull null, p[1], p[2].toFloatOrNull() ?: 0f, p[3], p[4]) }.filter { !it.name.startsWith("top -b") }
    }
}
