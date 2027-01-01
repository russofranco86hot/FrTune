package com.frtune.toolkit.tools

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
                Text("Normaliza el TTL/HL de TODO el tráfico reenviado para que el operador o la red gestionada vea los paquetes de tus dispositivos como si salieran de este mismo teléfono (no detecta el tethering por TTL). Requiere ROOT: usa iptables/ip6tables y desactiva el offload por hardware.", color = Ash)
                Text("Privilegio actual: ${lvl.label}${if (lvl == PrivLevel.ROOT) " ✓" else " (se necesita ROOT para el modo invisible)"}", color = if (lvl == PrivLevel.ROOT) Good else Amber, style = MaterialTheme.typography.bodySmall)
                Field(ttl, { ttl = it.filter(Char::isDigit).take(3) }, "TTL/HL a fijar (64 móvil, 65 suele ir)")
                Button(
                    enabled = priv && ttl.toIntOrNull() != null,
                    onClick = {
                        val s = ttl.toIntOrNull() ?: 64
                        run("Activando modo invisible…", invisibleOn(s))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Activar modo invisible") }
                OutlinedButton(
                    enabled = priv,
                    onClick = { run("Desactivando…", INVISIBLE_OFF) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Desactivar modo invisible") }
                OutlinedButton(
                    enabled = priv,
                    onClick = { run("Quitando control del operador…", CARRIER_CHECK_OFF) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Quitar la comprobación de tethering del operador") }
            }

            if (out.isNotEmpty()) Panel("Resultado") { Mono(out) }

            Panel("Cómo funciona y límites") {
                Text("• Sin root: FrTune solo puede ABRIR los ajustes del sistema; tú enciendes la zona Wi‑Fi. Android no deja a una app normal crear el hotspot ni tocar el TTL.", color = Ash, style = MaterialTheme.typography.bodySmall)
                Text("• Con root: el modo invisible fija el TTL/HL y desactiva el offload (si no, las reglas no se aplican). Algunos kernels no traen los módulos xt_TTL/xt_HL: si ves un error de iptables, tu kernel no lo soporta.", color = Ash, style = MaterialTheme.typography.bodySmall)
                Text("• Compartir tu propia conexión entre TUS dispositivos es tu derecho; respeta las condiciones de la red a la que te conectas.", color = Ash, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Fija TTL (IPv4) y Hop Limit (IPv6) de todo lo reenviado y desactiva el offload para que aplique. */
private fun invisibleOn(ttl: Int): String = """
    S=$ttl
    settings put global tether_offload_disabled 1 2>/dev/null
    for IPT in iptables ip6tables; do
      ${'$'}IPT -t mangle -N FRTUNE_HS 2>/dev/null
      ${'$'}IPT -t mangle -F FRTUNE_HS 2>/dev/null
      ${'$'}IPT -t mangle -D POSTROUTING -j FRTUNE_HS 2>/dev/null
      ${'$'}IPT -t mangle -A POSTROUTING -j FRTUNE_HS 2>/dev/null
    done
    iptables -t mangle -A FRTUNE_HS -j TTL --set-ttl ${'$'}S 2>&1
    ip6tables -t mangle -A FRTUNE_HS -j HL --hl-set ${'$'}S 2>&1
    echo "TTL/HL fijados a ${'$'}S; offload desactivado."
    iptables -t mangle -S FRTUNE_HS 2>&1 | head -4
""".trimIndent()

private val INVISIBLE_OFF = """
    settings put global tether_offload_disabled 0 2>/dev/null
    for IPT in iptables ip6tables; do
      ${'$'}IPT -t mangle -D POSTROUTING -j FRTUNE_HS 2>/dev/null
      ${'$'}IPT -t mangle -F FRTUNE_HS 2>/dev/null
      ${'$'}IPT -t mangle -X FRTUNE_HS 2>/dev/null
    done
    echo "Modo invisible desactivado."
""".trimIndent()

private val CARRIER_CHECK_OFF = """
    settings put global tether_dun_required 0 2>/dev/null
    settings put global tether_provisioning_app "" 2>/dev/null
    echo "Listo. Apaga y enciende la zona Wi‑Fi para que surta efecto."
""".trimIndent()
