package com.frtune.toolkit.nfc

import com.frtune.toolkit.priv.Priv
import com.frtune.toolkit.priv.PrivLevel

import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.AlarmClock
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.KeyEvent
import com.frtune.toolkit.App
import com.frtune.toolkit.gps.MockService
import com.frtune.toolkit.tools.Shell
import com.frtune.toolkit.ui.Apps
import com.frtune.toolkit.ui.copy
import com.frtune.toolkit.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.Calendar
import java.util.Locale

private fun f(l: String, k: FieldKind = FieldKind.TEXT, req: Boolean = true, def: String = "") = FieldSpec(l, k, req, default = def)
private fun ch(l: String, vararg c: Pair<String, String>) = FieldSpec(l, FieldKind.CHOICE, choices = c.toList(), default = c[0].first)
private val ONOFF = ch("Estado", "1" to "Activar", "0" to "Desactivar", "t" to "Alternar")

enum class TaskKind(val id: String, val group: String, val label: String, vararg val fields: FieldSpec) {
    WIFI("wifi", "Conectividad", "Wi‑Fi", ONOFF),
    BT("bt", "Conectividad", "Bluetooth", ONOFF),
    DATA("data", "Conectividad", "Datos móviles (root)", ONOFF),
    PLANE("plane", "Conectividad", "Modo avión (root)", ONOFF),
    HOTSPOT("hot", "Conectividad", "Ajustes de zona Wi‑Fi"),
    RINGER("ring", "Sonido", "Perfil de sonido", ch("Perfil", "2" to "Sonido", "1" to "Vibración", "0" to "Silencio")),
    DND("dnd", "Sonido", "No molestar", ONOFF),
    VOLUME("vol", "Sonido", "Volumen", ch("Canal", "3" to "Multimedia", "2" to "Tono", "4" to "Alarma", "5" to "Notificaciones", "0" to "Llamada"), f("Nivel (0‑100)", FieldKind.NUMBER, def = "50")),
    MEDIA("media", "Sonido", "Control multimedia", ch("Acción", "85" to "Reproducir / pausar", "87" to "Siguiente", "88" to "Anterior", "86" to "Detener")),
    SPEAK("say", "Sonido", "Leer en voz alta", f("Texto", FieldKind.MULTILINE)),
    BRIGHT("bri", "Pantalla", "Brillo", f("Nivel (0‑100)", FieldKind.NUMBER, def = "50")),
    AUTOBRI("abri", "Pantalla", "Brillo automático", ONOFF),
    ROTATE("rot", "Pantalla", "Rotación automática", ONOFF),
    TIMEOUT("tout", "Pantalla", "Tiempo de espera", f("Segundos", FieldKind.NUMBER, def = "60")),
    APP("app", "Aplicaciones", "Abrir aplicación", f("Aplicación", FieldKind.APP)),
    KILL("kill", "Aplicaciones", "Cerrar aplicación", f("Aplicación", FieldKind.APP)),
    URL("url", "Aplicaciones", "Abrir enlace", f("Dirección", FieldKind.URL, def = "https://")),
    MAP("map", "Aplicaciones", "Navegar a un destino", f("Destino")),
    CALL("tel", "Teléfono", "Marcar número", f("Número", FieldKind.PHONE)),
    SMS("sms", "Teléfono", "Preparar SMS", f("Número", FieldKind.PHONE), f("Mensaje", FieldKind.MULTILINE)),
    MAIL("mail", "Teléfono", "Preparar correo", f("Para", FieldKind.EMAIL), f("Asunto", req = false), f("Mensaje", FieldKind.MULTILINE, false)),
    ALARM("alarm", "Reloj", "Crear alarma", f("Hora (0‑23)", FieldKind.NUMBER), f("Minuto", FieldKind.NUMBER, def = "0"), f("Etiqueta", req = false)),
    TIMER("timer", "Reloj", "Temporizador", f("Segundos", FieldKind.NUMBER, def = "300")),
    TORCH("torch", "Varios", "Linterna", ch("Estado", "1" to "Encender", "0" to "Apagar")),
    VIBRATE("vib", "Varios", "Vibrar", f("Milisegundos", FieldKind.NUMBER, def = "400")),
    TOAST("msg", "Varios", "Mostrar mensaje", f("Mensaje", FieldKind.MULTILINE)),
    CLIP("clip", "Varios", "Copiar al portapapeles", f("Texto", FieldKind.MULTILINE)),
    WAIT("wait", "Varios", "Esperar", f("Segundos", FieldKind.NUMBER, def = "2")),
    SETTINGS("set", "Varios", "Abrir ajustes", ch("Sección", Settings.ACTION_SETTINGS to "General", Settings.ACTION_WIFI_SETTINGS to "Wi‑Fi", Settings.ACTION_BLUETOOTH_SETTINGS to "Bluetooth", Settings.ACTION_NFC_SETTINGS to "NFC", Settings.ACTION_BATTERY_SAVER_SETTINGS to "Ahorro de batería", Settings.ACTION_LOCATION_SOURCE_SETTINGS to "Ubicación", Settings.ACTION_DISPLAY_SETTINGS to "Pantalla")),
    GPS("gps", "Varios", "Simular ubicación", f("Latitud"), f("Longitud")),
    GPSOFF("gpsx", "Varios", "Detener ubicación simulada"),
    HTTP("http", "Red", "Petición HTTP", ch("Método", "GET" to "GET", "POST" to "POST"), f("Dirección", FieldKind.URL, def = "https://"), f("Cuerpo", FieldKind.MULTILINE, false)),
    WOL("wol", "Red", "Encender PC (Wake on LAN)", f("MAC")),
    SHELL("sh", "Root", "Comando de shell", ch("Usuario", "u" to "Normal", "r" to "Root"), f("Comando", FieldKind.MULTILINE)),
    REBOOT("boot", "Root", "Reiniciar", ch("Modo", "" to "Sistema", "recovery" to "Recovery", "bootloader" to "Bootloader")),
    IF_WIFI("?wifi", "Condiciones", "Si está conectado a Wi‑Fi"),
    IF_POWER("?pow", "Condiciones", "Si está cargando"),
    IF_BATT("?bat", "Condiciones", "Si la batería es menor que", f("Porcentaje", FieldKind.NUMBER, def = "20")),
    IF_TIME("?time", "Condiciones", "Si la hora está entre", f("Desde (HH:MM)", def = "22:00"), f("Hasta (HH:MM)", def = "07:00")),
    IF_DAY("?day", "Condiciones", "Si es", ch("Día", "w" to "Entre semana", "e" to "Fin de semana")),
    ELSE("?else", "Condiciones", "Si no"),
    END("?end", "Condiciones", "Fin de la condición"),
}

class Task(val kind: TaskKind, val args: List<String>) {
    fun describe(): String {
        val a = kind.fields.mapIndexedNotNull { i, s -> args.getOrNull(i)?.takeIf { it.isNotEmpty() }?.let { v -> if (s.kind == FieldKind.CHOICE) s.choices.firstOrNull { it.first == v }?.second ?: v else if (s.kind == FieldKind.APP) Apps.label(v) else v } }
        return kind.label + if (a.isEmpty()) "" else ": " + a.joinToString(", ")
    }
}

object Tasks {
    const val MIME = "application/vnd.frtune.tasks"

    fun encode(l: List<Task>): ByteArray = JSONArray(l.map { t -> JSONArray(listOf(t.kind.id) + t.args) }).toString().toByteArray()
    fun decode(b: ByteArray): List<Task> {
        val a = JSONArray(String(b))
        return List(a.length()) { i ->
            val t = a.getJSONArray(i)
            val k = TaskKind.entries.firstOrNull { it.id == t.getString(0) } ?: throw IllegalArgumentException("Tarea desconocida: ${t.getString(0)}")
            Task(k, List(t.length() - 1) { t.getString(it + 1) })
        }
    }

    private fun hash(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    fun trust(b: ByteArray) { App.prefs.edit().putStringSet("nfc.trusted", trusted() + hash(b)).apply() }
    fun isTrusted(b: ByteArray) = hash(b) in trusted()
    fun forgetAll() = App.prefs.edit().remove("nfc.trusted").apply()
    private fun trusted() = App.prefs.getStringSet("nfc.trusted", emptySet())!!.toSet()

    /** Ejecuta la lista y devuelve los errores. Las condiciones no se anidan. */
    suspend fun run(c: Context, l: List<Task>): List<String> {
        val errors = ArrayList<String>()
        var active = true
        for (t in l) {
            when (t.kind) {
                TaskKind.ELSE -> { active = !active; continue }
                TaskKind.END -> { active = true; continue }
                else -> if (t.kind.id[0] == '?') { active = check(c, t); continue }
            }
            if (!active) continue
            try { exec(c, t) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; errors += "${t.kind.label}: ${e.message}" }
        }
        return errors
    }

    fun check(c: Context, t: Task, now: Calendar = Calendar.getInstance()): Boolean {
        val bm = c.getSystemService(BatteryManager::class.java)
        return when (t.kind) {
            TaskKind.IF_WIFI -> { val cm = c.getSystemService(ConnectivityManager::class.java); cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
            TaskKind.IF_POWER -> bm.isCharging
            TaskKind.IF_BATT -> bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) < t.args[0].toInt()
            TaskKind.IF_TIME -> {
                fun m(s: String) = s.split(':').let { it[0].toInt() * 60 + it[1].toInt() }
                val a = m(t.args[0]); val b = m(t.args[1]); val n = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
                if (a <= b) n in a until b else n >= a || n < b
            }
            TaskKind.IF_DAY -> (now.get(Calendar.DAY_OF_WEEK) in listOf(Calendar.SATURDAY, Calendar.SUNDAY)) == (t.args[0] == "e")
            else -> true
        }
    }

    private suspend fun root(cmd: String) { val r = withContext(Dispatchers.IO) { Priv.exec(cmd) }; if (!r.ok) throw IllegalStateException("necesita ADB o root") }
    private fun canWrite(c: Context) { if (!Settings.System.canWrite(c)) { c.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${c.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); throw IllegalStateException("autoriza «Modificar ajustes» y repite") } }
    private fun flag(v: String, cur: () -> Boolean) = if (v == "t") !cur() else v == "1"
    private fun Context.go(i: Intent) = startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    @Suppress("DEPRECATION")
    private suspend fun exec(c: Context, t: Task) {
        val a = t.args
        val am = c.getSystemService(AudioManager::class.java)
        val cr = c.contentResolver
        when (t.kind) {
            TaskKind.WIFI -> {
                val wm = c.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
                val on = flag(a[0]) { wm.isWifiEnabled }
                if (on != wm.isWifiEnabled) {
                    if (Build.VERSION.SDK_INT < 29) wm.isWifiEnabled = on
                    else if (withContext(Dispatchers.IO) { !Priv.privileged() || !Priv.exec("svc wifi ${if (on) "enable" else "disable"}").ok }) c.go(Intent(Settings.Panel.ACTION_WIFI))
                }
            }
            TaskKind.BT -> {
                val ad = c.getSystemService(BluetoothManager::class.java).adapter ?: throw IllegalStateException("no disponible")
                val on = flag(a[0]) { ad.isEnabled }
                if (on != ad.isEnabled) {
                    if (Build.VERSION.SDK_INT < 31) { if (on) ad.enable() else ad.disable() }
                    else if (withContext(Dispatchers.IO) { !Priv.privileged() || !Priv.exec("svc bluetooth ${if (on) "enable" else "disable"}").ok }) c.go(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                }
            }
            TaskKind.DATA -> root("svc data ${if (flag(a[0]) { Settings.Global.getInt(cr, "mobile_data", 1) == 1 }) "enable" else "disable"}")
            TaskKind.PLANE -> { val on = flag(a[0]) { Settings.Global.getInt(cr, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 }; root("settings put global airplane_mode_on ${if (on) 1 else 0} && am broadcast -a android.intent.action.AIRPLANE_MODE --ez state $on") }
            TaskKind.HOTSPOT -> c.go(Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"))
            TaskKind.RINGER, TaskKind.DND -> {
                val nm = c.getSystemService(NotificationManager::class.java)
                if (!nm.isNotificationPolicyAccessGranted) { c.go(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)); throw IllegalStateException("autoriza el acceso a No molestar y repite") }
                if (t.kind == TaskKind.RINGER) am.ringerMode = a[0].toInt()
                else nm.setInterruptionFilter(if (flag(a[0]) { nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL }) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
            }
            TaskKind.VOLUME -> { val s = a[0].toInt(); am.setStreamVolume(s, (am.getStreamMaxVolume(s) * a[1].toInt().coerceIn(0, 100) + 50) / 100, 0) }
            TaskKind.MEDIA -> { am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, a[0].toInt())); am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, a[0].toInt())) }
            TaskKind.SPEAK -> speak(c.applicationContext, a[0])
            TaskKind.BRIGHT -> { canWrite(c); Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, 0); Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, a[0].toInt().coerceIn(0, 100) * 255 / 100) }
            TaskKind.AUTOBRI -> { canWrite(c); Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, if (flag(a[0]) { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == 1 }) 1 else 0) }
            TaskKind.ROTATE -> { canWrite(c); Settings.System.putInt(cr, Settings.System.ACCELEROMETER_ROTATION, if (flag(a[0]) { Settings.System.getInt(cr, Settings.System.ACCELEROMETER_ROTATION, 0) == 1 }) 1 else 0) }
            TaskKind.TIMEOUT -> { canWrite(c); Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, a[0].toInt().coerceIn(5, 86400) * 1000) }
            TaskKind.APP -> c.go(c.packageManager.getLaunchIntentForPackage(a[0]) ?: throw IllegalStateException("no está instalada"))
            TaskKind.KILL -> if (withContext(Dispatchers.IO) { Priv.privileged() }) root("am force-stop ${Shell.quote(a[0])}") else c.getSystemService(android.app.ActivityManager::class.java).killBackgroundProcesses(a[0])
            TaskKind.URL -> c.go(Intent(Intent.ACTION_VIEW, Uri.parse(a[0])))
            TaskKind.MAP -> c.go(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(a[0]))))
            TaskKind.CALL -> c.go(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", a[0], null)))
            TaskKind.SMS -> c.go(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", a[0], null)).putExtra("sms_body", a[1]))
            TaskKind.MAIL -> c.go(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(a[0])}?subject=${Uri.encode(a[1])}&body=${Uri.encode(a[2])}")))
            TaskKind.ALARM -> c.go(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, a[0].toInt()).putExtra(AlarmClock.EXTRA_MINUTES, a[1].toInt()).putExtra(AlarmClock.EXTRA_MESSAGE, a[2]).putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            TaskKind.TIMER -> c.go(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, a[0].toInt()).putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            TaskKind.TORCH -> { val cm = c.getSystemService(CameraManager::class.java); cm.setTorchMode(cm.cameraIdList.first { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }, a[0] == "1") }
            TaskKind.VIBRATE -> c.getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(a[0].toLong().coerceIn(1, 10_000), VibrationEffect.DEFAULT_AMPLITUDE))
            TaskKind.TOAST -> c.toast(a[0])
            TaskKind.CLIP -> c.copy(a[0])
            TaskKind.WAIT -> delay(a[0].toLong().coerceIn(0, 300) * 1000)
            TaskKind.SETTINGS -> { require(TaskKind.SETTINGS.fields[0].choices.any { it.first == a[0] }); c.go(Intent(a[0])) }
            TaskKind.GPS -> MockService.start(c, a[0].replace(',', '.').toDouble(), a[1].replace(',', '.').toDouble())
            TaskKind.GPSOFF -> MockService.stop(c)
            TaskKind.HTTP -> withContext(Dispatchers.IO) {
                val u = URL(a[1]); require(u.protocol == "http" || u.protocol == "https") { "dirección no válida" }
                val h = u.openConnection() as HttpURLConnection
                try {
                    h.connectTimeout = 10_000; h.readTimeout = 10_000; h.requestMethod = a[0]
                    if (a[0] == "POST") { h.doOutput = true; h.setRequestProperty("Content-Type", if (a[2].trimStart().startsWith("{")) "application/json" else "text/plain; charset=utf-8"); h.outputStream.use { it.write(a[2].toByteArray()) } }
                    if (h.responseCode >= 400) throw IllegalStateException("respuesta ${h.responseCode}")
                } finally { h.disconnect() }
            }
            TaskKind.WOL -> withContext(Dispatchers.IO) { wol(a[0]) }
            TaskKind.SHELL -> { val r = withContext(Dispatchers.IO) { if (a[0] == "r") Shell.root(a[1]) else Shell.run(a[1]) }; if (!r.ok) throw IllegalStateException(r.out.take(200)) }
            TaskKind.REBOOT -> { require(a[0] in listOf("", "recovery", "bootloader")); root("svc power reboot ${a[0]} || reboot ${a[0]}") }
            else -> Unit
        }
    }

    private var tts: TextToSpeech? = null
    private fun speak(c: Context, s: String) {
        tts?.shutdown()
        tts = TextToSpeech(c) { if (it == TextToSpeech.SUCCESS) { tts?.language = Locale.getDefault(); tts?.speak(s, TextToSpeech.QUEUE_ADD, null, "t") } }
    }

    fun wol(mac: String) {
        val m = unhex(mac.replace("-", "")); require(m.size == 6) { "MAC no válida" }
        val p = ByteArray(6) { -1 } + (1..16).flatMap { m.toList() }.toByteArray()
        DatagramSocket().use { it.broadcast = true; it.send(DatagramPacket(p, p.size, InetAddress.getByName("255.255.255.255"), 9)) }
    }
}
