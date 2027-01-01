package com.frtune.toolkit.tools

import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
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
    val sharing by ShareInternet.running.collectAsStateWithLifecycle()
    val shareInfo by ShareInternet.info.collectAsStateWithLifecycle()
    val shareClients by ShareInternet.clients.collectAsStateWithLifecycle()
    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) job.run("Compartiendo…") { io { ShareInternet.start(c) } }
        else c.toast("Sin permiso de ubicación no se puede crear la zona local")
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
                if (!sharing) Button(
                    onClick = {
                        val granted = c.checkSelfPermission("android.permission.ACCESS_FINE_LOCATION") == PackageManager.PERMISSION_GRANTED
                        if (granted || priv) job.run("Compartiendo…") { io { ShareInternet.start(c) } }
                        else locLauncher.launch("android.permission.ACCESS_FINE_LOCATION")
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Empezar a compartir (sin root)") }
                else {
                    Text("Conexiones activas por el proxy: $shareClients", color = Good, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton({ ShareInternet.stop(c) }, modifier = Modifier.fillMaxWidth()) { Text("Dejar de compartir") }
                }
                if (shareInfo.isNotEmpty()) Mono(shareInfo)
                Text("Cómo configurar el proxy en el otro equipo: Ajustes → Wi‑Fi → esa red → Proxy: Manual → Host 192.168.49.1, Puerto 8282 (o SOCKS5 8181). En iPhone es Ajustes → Wi‑Fi → (i) → Configurar proxy → Manual.", color = Ash, style = MaterialTheme.typography.bodySmall)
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
