package com.frtune.toolkit.adb

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.ui.*

/**
 * Empareja FrTune con un dispositivo por «Depuración inalámbrica» (Android 11+), sin Shizuku.
 * En el dispositivo objetivo: Opciones de desarrollador → Depuración inalámbrica → «Vincular
 * dispositivo con código de vinculación». Ahí salen IP:puerto y un código de 6 cifras.
 */
@Composable
fun AdbPairScreen() {
    val c = LocalContext(); val job = rememberJob()
    var host by remember { mutableStateOf(AdbPrefs.host(c)) }
    var port by remember { mutableStateOf(AdbPrefs.pairPort(c)) }
    var code by remember { mutableStateOf("") }
    val log = remember { mutableStateListOf<String>() }

    Screen("Emparejar ADB (sin Shizuku)") {
        Scrolling {
            DiscoverPanel(AdbDiscovery.PAIRING) { h, p -> host = h; port = p.toString() }
            Panel("Dispositivo objetivo") {
                Text("En el otro dispositivo: Opciones de desarrollador → Depuración inalámbrica → «Vincular dispositivo con código de vinculación». Copia aquí la IP, el puerto y el código.", color = Ash)
                Field(host, { host = it }, "IP (p. ej. 192.168.1.50)")
                Field(port, { port = it.filter(Char::isDigit) }, "Puerto de vinculación (p. ej. 37123)")
                Field(code, { code = it.filter(Char::isDigit).take(6) }, "Código de 6 cifras")
            }
            Button(
                onClick = {
                    val p = port.toIntOrNull()
                    if (host.isBlank() || p == null || code.length != 6) { c.toast("Completa IP, puerto y código"); return@Button }
                    log.clear(); log += "Emparejando con $host:$p…"
                    AdbPrefs.saveHost(c, host.trim()); AdbPrefs.savePairPort(c, port)
                    job.run("Emparejando…") {
                        val r = io { AdbPairing.pair(host.trim(), p, code) }
                        if (r.ok) { log += "✓ Emparejado. Dispositivo: ${r.deviceGuid ?: "(sin GUID)"}"
                            log += "FrTune ya está autorizado en ese dispositivo. Para conectarte, usa el puerto de depuración (el de la pantalla principal de Depuración inalámbrica, distinto del de vinculación)." }
                        else log += "✗ Falló: ${r.error}"
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp)
            ) { Text("Emparejar") }

            if (log.isNotEmpty()) Panel("Resultado") { log.forEach { Mono(it) } }
            Panel("Notas") {
                Text("• Requiere que el dispositivo y FrTune estén en la misma red Wi‑Fi.", color = Ash)
                Text("• Usa TLS 1.3; en Android muy antiguo (API < 29) puede no estar disponible.", color = Ash)
                Text("• El emparejamiento registra la clave de FrTune en el dispositivo (como haría un PC).", color = Ash)
            }
        }
    }
}
