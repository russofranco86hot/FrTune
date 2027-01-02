package com.frtune.toolkit.tools

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.frtune.toolkit.priv.Priv
import com.frtune.toolkit.priv.PrivLevel
import com.frtune.toolkit.ui.*

/**
 * Compartir internet del teléfono (zona Wi‑Fi / tethering) y, con privilegio, «modo invisible» que
 * normaliza el TTL/HL para que el tráfico de los dispositivos conectados sea indistinguible del
 * propio teléfono (evita la detección de tethering por TTL). Comparte datos móviles o —en equipos
 * Samsung— la propia Wi‑Fi a la que estás conectado (útil en redes gestionadas: hoteles, cruceros).
 */
@Composable
fun HotspotScreen() {
    val c = LocalContext(); val job = rememberJob()
    val lvl by Priv.level.collectAsStateWithLifecycle()
    val priv = lvl != PrivLevel.NONE
    var ttl by remember { mutableStateOf("64") }
    var out by remember { mutableStateOf("") }
    var netName by remember { mutableStateOf("FrTune") }
    var netPass by remember { mutableStateOf("frtune12345") }
    val sharing by ShareInternet.running.collectAsStateWithLifecycle()
    val shareInfo by ShareInternet.info.collectAsStateWithLifecycle()
    val shareClients by ShareInternet.clients.collectAsStateWithLifecycle()
    val devices by ShareStats.devices.collectAsStateWithLifecycle()
    var limitMb by remember { mutableStateOf("") }
    // Wi‑Fi Direct (Android 13+) exige NEARBY_WIFI_DEVICES; antes, ACCESS_FINE_LOCATION.
    val wifiPerms = if (Build.VERSION.SDK_INT >= 33)
        arrayOf("android.permission.NEARBY_WIFI_DEVICES", "android.permission.ACCESS_FINE_LOCATION")
    else arrayOf("android.permission.ACCESS_FINE_LOCATION")
    fun wifiPermsOk() = wifiPerms.all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val key = if (Build.VERSION.SDK_INT >= 33) "android.permission.NEARBY_WIFI_DEVICES" else "android.permission.ACCESS_FINE_LOCATION"
        if (res[key] == true) job.run("Compartiendo…") { io { ShareInternet.start(c, netName, netPass) } }
        else c.toast("Sin el permiso de «dispositivos Wi‑Fi cercanos» no se puede crear la red")
    }

    val vpnOn by FrTuneVpn.running.collectAsStateWithLifecycle()
    var vpnHost by remember { mutableStateOf("192.168.49.1") }
    var vpnPort by remember { mutableStateOf("8181") }
    fun startVpn() {
        FrTuneVpn.proxyHost = vpnHost.trim().ifBlank { "192.168.49.1" }
        FrTuneVpn.proxyPort = vpnPort.toIntOrNull() ?: 8181
        ContextCompat.startForegroundService(c, Intent(c, FrTuneVpn::class.java))
    }
    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) startVpn() else c.toast("Permiso de VPN denegado")
    }
    fun connectClient() {
        val prep = runCatching { VpnService.prepare(c) }.getOrNull()
        if (prep != null) vpnLauncher.launch(prep) else startVpn()
    }
    fun shareClientApk() = job.run("Preparando app cliente…") {
        val uri = io {
            val dir = File(c.cacheDir, "share").apply { mkdirs() }
            val out = File(dir, "FrTune-Conectar.apk")
            c.assets.open("frtune-link.apk").use { i -> out.outputStream().use { o -> i.copyTo(o) } }
            FileProvider.getUriForFile(c, "${c.packageName}.files", out)
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/vnd.android.package-archive"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "FrTune Conectar (app para recibir internet)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        c.open(Intent.createChooser(send, "Enviar app cliente al otro dispositivo"))
    }

    fun openTether() {
        // Intent directo a los ajustes de «Zona Wi‑Fi y módem»; si no, ajustes inalámbricos.
        val direct = Intent(Intent.ACTION_MAIN).setClassName("com.android.settings", "com.android.settings.TetherSettings")
        runCatching { c.open(direct) }.onFailure { c.open(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
    }

    fun run(label: String, cmd: String) {
        out = "Ejecutando…"
        job.run(label) { val r = io { Priv.exec(cmd, 25) }; out = (if (r.code == 0) "" else "rc=${r.code}\n") + r.out.ifBlank { "(sin salida)" } }
    }

    Screen("Compartir internet (Hotspot)") {
        Scrolling {
            Panel("1 · Crear la red y compartir") {
                Text("Abre la zona Wi‑Fi del sistema. Comparte los DATOS MÓVILES, o —si estás en una red Wi‑Fi gestionada (hotel, crucero)— activa «Wi‑Fi sharing / Compartir Wi‑Fi» dentro de la zona Wi‑Fi para compartir ESA misma conexión con tus otros dispositivos.", color = Ash)
                Button({ openTether() }, modifier = Modifier.fillMaxWidth()) { Text("Abrir Zona Wi‑Fi y módem") }
                Text("Todos los dispositivos que se unan a tu zona Wi‑Fi quedan en la MISMA red que este teléfono.", color = Ash, style = MaterialTheme.typography.bodySmall)
            }

            Panel("2 · Modo invisible (que no se note que compartes)") {
                Text("FrTune usa el MAYOR privilegio que tengas y te dice, paso a paso, qué aplicó:", color = Ash)
                Text("• Ajustes (quitar offload y la comprobación del operador): bastan Shizuku/ADB.\n• TTL/HL (lo que de verdad oculta el tethering): necesita ROOT real; el shell de Shizuku no puede con iptables.", color = Ash, style = MaterialTheme.typography.bodySmall)
                val ok = lvl == PrivLevel.ROOT
                Text("Privilegio actual: ${lvl.label}${if (ok) " ✓ (todo disponible)" else if (priv) " (ajustes sí; TTL necesita root)" else " (sin privilegio: solo abrir ajustes)"}",
                    color = if (ok) Good else Amber, style = MaterialTheme.typography.bodySmall)
                Field(ttl, { ttl = it.filter(Char::isDigit).take(3) }, "TTL/HL a fijar (64 móvil, 65 suele ir)")
                Button(
                    enabled = priv && ttl.toIntOrNull() != null,
                    onClick = { run("Activando (automático)…", autoInvisible(ttl.toIntOrNull() ?: 64)) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Activar automático (usa el mayor privilegio)") }
                OutlinedButton(
                    enabled = priv,
                    onClick = { run("Desactivando…", INVISIBLE_OFF) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Desactivar modo invisible") }
            }

            Panel("3 · Compartir SIN root (automático, como NetShare)") {
                Text("Crea un grupo Wi‑Fi DIRECT (como NetShare) y un proxy HTTP + SOCKS5 dentro de FrTune. Los dispositivos que se unan salen a internet A TRAVÉS del teléfono, que reenvía su tráfico como propio (mismo TTL/IP) → invisible, sin root. Wi‑Fi Direct CONVIVE con tu Wi‑Fi, así que sirve para compartir la Wi‑Fi de un hotel/crucero o tus datos móviles. En cada dispositivo hay que poner el proxy en los ajustes de esa Wi‑Fi.", color = Ash)
                if (!sharing) {
                    Field(netName, { netName = it.take(20) }, "Nombre de red (se verá como DIRECT-GO-…)")
                    Field(netPass, { netPass = it.take(63) }, "Clave (8 a 63 caracteres)")
                    if (netPass.length !in 8..63) Text("La clave debe tener entre 8 y 63 caracteres.", color = Amber, style = MaterialTheme.typography.bodySmall)
                    Button(
                        enabled = netPass.length in 8..63,
                        onClick = {
                            if (wifiPermsOk() || priv) job.run("Compartiendo…") { io { ShareInternet.start(c, netName, netPass) } }
                            else locLauncher.launch(wifiPerms)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Empezar a compartir (sin root)") }
                }
                else {
                    Text("Dispositivos conectados: ${devices.size}  ·  conexiones activas: $shareClients", color = Good, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Field(limitMb, { limitMb = it.filter(Char::isDigit).take(6) }, "Límite por dispositivo (MB, 0 = sin límite)", modifier = Modifier.weight(2f))
                        Button({ ShareStats.limitBytes = (limitMb.toLongOrNull() ?: 0L) * 1_048_576L; c.toast(if (ShareStats.limitBytes > 0) "Límite: $limitMb MB por dispositivo" else "Sin límite") }, modifier = Modifier.weight(1f)) { Text("Fijar") }
                    }
                    devices.forEach { d ->
                        val mb = { x: Long -> "%.1f".format(x / 1_048_576.0) }
                        Text(
                            "📱 ${d.ip}${if (d.overLimit) "  ⛔ límite" else ""}\n" +
                                "   ↓ ${mb(d.down)} MB · ↑ ${mb(d.up)} MB · total ${mb(d.up + d.down)} MB · ${d.conns} conex.\n" +
                                (if (d.services.isNotEmpty()) "   Apps/servicios: ${d.services.take(6).joinToString(", ")}" else "   (sin tráfico aún)"),
                            color = Ash, style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ ShareStats.reset() }, modifier = Modifier.weight(1f)) { Text("Reiniciar contadores") }
                        OutlinedButton({ ShareInternet.stop(c) }, modifier = Modifier.weight(1f)) { Text("Dejar de compartir") }
                    }
                }
                if (shareInfo.isNotEmpty()) Mono(shareInfo)
                Text("PASO A PASO (modo proxy, sirve para CUALQUIER dispositivo):", color = Good, style = MaterialTheme.typography.bodySmall)
                Text(
                    "1) Pulsa «Empezar a compartir». Deja el Wi‑Fi encendido (aunque uses datos móviles: Wi‑Fi Direct lo necesita y puede convivir con tu Wi‑Fi).\n" +
                        "2) FrTune te muestra arriba la Red (DIRECT‑GO‑FrTune), la Clave y el Proxy.\n" +
                        "3) En el OTRO dispositivo, entra a Wi‑Fi y conéctate a esa red «DIRECT‑GO‑FrTune» con esa clave.\n" +
                        "4) Android: mantén pulsada esa red → Modificar/Configurar → Opciones avanzadas → Proxy: Manual → Nombre de host 192.168.49.1, Puerto 8282 → Guardar.\n" +
                        "   iPhone/iPad: Ajustes → Wi‑Fi → toca la (i) de esa red → Configurar proxy → Manual → Servidor 192.168.49.1, Puerto 8282 → Guardar.\n" +
                        "5) Abre el navegador del otro dispositivo: ya navega a través de tu teléfono.\n" +
                        "6) Para cortar: «Dejar de compartir».",
                    color = Ash, style = MaterialTheme.typography.bodySmall,
                )
                Text("IMPORTANTE: el proxy de Wi‑Fi de Android es solo HTTP y lo respetan el navegador y algunas apps, pero NO WhatsApp, Telegram, juegos, etc. (abren conexiones propias que ignoran el proxy). Para que funcione TODO —WhatsApp incluido— usa la SECCIÓN 4 (túnel transparente, requiere FrTune también en el otro equipo).", color = Amber, style = MaterialTheme.typography.bodySmall)
                Text("El Wi‑Fi Direct de FrTune NO da internet por sí mismo; internet llega porque el proxy reenvía el tráfico por tu conexión.", color = Ash, style = MaterialTheme.typography.bodySmall)
            }

            Panel("4 · Recibir en otro equipo (transparente, TODAS las apps)") {
                Text("No hace falta instalar FrTune entero en el otro equipo: FrTune genera una app CLIENTE mínima («FrTune Conectar», ~1,3 MB) solo para conectarse a este hotspot con tun2socks. Captura TODO el tráfico (TCP y UDP) y lo manda al SOCKS5 del anfitrión → funcionan TODAS las apps (WhatsApp, llamadas), sin proxy y sin root.", color = Ash)
                Button({ shareClientApk() }, modifier = Modifier.fillMaxWidth()) { Text("Generar y enviar app cliente al otro equipo") }
                Text("En el otro equipo: abre el archivo recibido e instálalo (permite «instalar apps de orígenes desconocidos» si lo pide). Luego ábrelo, deja 192.168.49.1:8181 y pulsa Conectar.", color = Ash, style = MaterialTheme.typography.bodySmall)
                Text("¿Prefieres usar ESTE teléfono como receptor (ya tiene FrTune)? Usa los controles de abajo:", color = Ash, style = MaterialTheme.typography.bodySmall)
                Text(
                    "1) En el teléfono ANFITRIÓN: sección 3 → «Empezar a compartir».\n" +
                        "2) En ESTE dispositivo (el que recibe): conéctate por Wi‑Fi a «DIRECT‑GO‑FrTune» (con su clave).\n" +
                        "3) Deja el host en 192.168.49.1 y el puerto 8181 (el SOCKS5 del anfitrión) y pulsa «Conectar (túnel transparente)». Acepta el aviso de VPN de Android.\n" +
                        "4) Listo: TODO el tráfico del dispositivo sale por el anfitrión, sin tocar ajustes.",
                    color = Ash, style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(vpnHost, { vpnHost = it }, "Host anfitrión", modifier = Modifier.weight(2f))
                    Field(vpnPort, { vpnPort = it.filter(Char::isDigit).take(5) }, "Puerto SOCKS", modifier = Modifier.weight(1f))
                }
                if (!vpnOn) Button({ connectClient() }, modifier = Modifier.fillMaxWidth()) { Text("Conectar (túnel transparente)") }
                else OutlinedButton({ FrTuneVpn.stop(c) }, modifier = Modifier.fillMaxWidth()) { Text("Desconectar túnel") }
                Text("Cubre TCP y UDP (DNS incluido) vía el SOCKS5 del anfitrión. No verificado en dispositivo desde esta sesión.", color = Ash, style = MaterialTheme.typography.bodySmall)
            }

            if (out.isNotEmpty()) Panel("Resultado") { Mono(out) }

            Panel("Cómo funciona y límites (honesto)") {
                Text("• Shizuku/ADB (UID shell): puede con los AJUSTES (quitar offload y la comprobación del operador) y, según el equipo, encender la zona Wi‑Fi. NO puede con iptables.", color = Ash, style = MaterialTheme.typography.bodySmall)
                Text("• TTL/HL (lo que de verdad oculta el tethering): necesita ROOT real (CAP_NET_ADMIN). Además, algunos kernels no traen xt_TTL/xt_HL: si iptables da error, tu kernel no lo soporta.", color = Ash, style = MaterialTheme.typography.bodySmall)
                Text("• Sin root, la forma de ser invisible DE VERDAD es un PROXY en FrTune: los dispositivos salen a través del teléfono y el tráfico se reenvía como propio (mismo TTL/IP) → indetectable. No es transparente (hay que apuntar el proxy en cada dispositivo) y es para TCP/HTTP. ¿Lo quieres? Lo añado como paso siguiente.", color = Ash, style = MaterialTheme.typography.bodySmall)
                Text("• Compartir tu propia conexión entre TUS dispositivos es tu derecho; respeta las condiciones de la red a la que te conectas.", color = Ash, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/**
 * Aplica TODO lo posible con el privilegio disponible y reporta cada paso:
 *  - Ajustes (offload/comprobación del operador): bastan Shizuku/ADB (UID shell).
 *  - TTL/HL con iptables: solo ROOT de verdad (CAP_NET_ADMIN); si no, marca el paso como fallido.
 */
private fun autoInvisible(ttl: Int): String = """
    S=$ttl
    echo "UID: ${'$'}(id -u 2>/dev/null) (0=root, 2000=shell/Shizuku)"
    echo "— Ajustes (Shizuku/ADB bastan) —"
    (settings put global tether_offload_disabled 1 2>&1 && echo "offload off: OK") || echo "offload off: FALLO"
    (settings put global tether_dun_required 0 2>&1 && echo "comprobacion operador off: OK") || echo "comprobacion operador off: FALLO"
    echo "— TTL/HL (necesita ROOT real) —"
    for IPT in iptables ip6tables; do
      ${'$'}IPT -t mangle -N FRTUNE_HS 2>/dev/null
      ${'$'}IPT -t mangle -F FRTUNE_HS 2>/dev/null
      ${'$'}IPT -t mangle -D POSTROUTING -j FRTUNE_HS 2>/dev/null
      ${'$'}IPT -t mangle -A POSTROUTING -j FRTUNE_HS 2>/dev/null
    done
    R4=${'$'}(iptables -t mangle -A FRTUNE_HS -j TTL --set-ttl ${'$'}S 2>&1) && echo "TTL IPv4 a ${'$'}S: OK" || echo "TTL IPv4: FALLO (${'$'}R4)"
    R6=${'$'}(ip6tables -t mangle -A FRTUNE_HS -j HL --hl-set ${'$'}S 2>&1) && echo "HL IPv6 a ${'$'}S: OK" || echo "HL IPv6: FALLO (${'$'}R6)"
    echo "— Estado —"
    iptables -t mangle -S FRTUNE_HS 2>&1 | head -4
    echo "Si el TTL dio FALLO por permiso, necesitas ROOT; con Shizuku solo van los ajustes."
""".trimIndent()

private val INVISIBLE_OFF = """
    settings put global tether_offload_disabled 0 2>/dev/null
    settings put global tether_dun_required 1 2>/dev/null
    for IPT in iptables ip6tables; do
      ${'$'}IPT -t mangle -D POSTROUTING -j FRTUNE_HS 2>/dev/null
      ${'$'}IPT -t mangle -F FRTUNE_HS 2>/dev/null
      ${'$'}IPT -t mangle -X FRTUNE_HS 2>/dev/null
    done
    echo "Modo invisible desactivado (ajustes y reglas revertidos)."
""".trimIndent()
