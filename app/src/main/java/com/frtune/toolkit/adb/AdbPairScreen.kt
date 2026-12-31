package com.frtune.toolkit.adb

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.priv.Priv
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
    val adbStatus by Priv.adbStatus.collectAsState()
    val adbOn by Priv.adbConnected.collectAsState()

    fun openDevAdjacent() {
        val i = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        )
        runCatching { c.startActivity(i) }.onFailure { c.toast("Abre Ajustes → Opciones de desarrollador manualmente") }
    }

    Screen("Emparejar ADB (sin Shizuku)") {
        Scrolling {
            Panel("⚠ Evita que el código caduque (pantalla dividida)") {
                Text("El cuadro de vinculación se CIERRA al salir de Ajustes, por eso no te da tiempo. Solución: usa PANTALLA DIVIDIDA para ver el código y FrTune a la vez.", color = Ash)
                Button({ openDevAdjacent() }, modifier = Modifier.fillMaxWidth()) { Text("Abrir Opciones de desarrollador al lado") }
                Text("Pasos:", color = Ash)
                Text("1) Abre Recientes, mantén pulsado el icono de FrTune → «Pantalla dividida».", color = Ash)
                Text("2) En la otra mitad: Ajustes → Opciones de desarrollador → Depuración inalámbrica → «Vincular dispositivo con código de vinculación».", color = Ash)
                Text("3) La IP y el puerto se autocompletan aquí abajo (detección automática). Solo escribe el código de 6 cifras y pulsa Emparejar.", color = Ash)
            }
            Panel("Escribe el puerto y el código del cuadro de vinculación") {
                Text("En el cuadro «Vincular dispositivo con un código de vinculación» verás «Dirección IP y puerto» (p. ej. 192.168.1.33:42501) y un código de 6 cifras. Escribe AQUÍ solo el PUERTO (la parte tras los dos puntos) y el código. FrTune empareja por 127.0.0.1 (loopback), sin mDNS ni permiso — como Shizuku.", color = Ash)
                Field(port, { port = it.filter(Char::isDigit) }, "Puerto de vinculación (p. ej. 42501)")
                Field(code, { code = it.filter(Char::isDigit).take(6) }, "Código de 6 cifras")
            }
            Button(
                onClick = {
                    val p = port.toIntOrNull()
                    if (p == null || code.length != 6) { c.toast("Completa puerto y código"); return@Button }
                    log.clear(); log += "Emparejando por loopback con 127.0.0.1:$p…"
                    AdbPrefs.savePairPort(c, port)
                    job.run("Emparejando…") {
                        var r = io { AdbPairing.pair("127.0.0.1", p, code) }
                        if (!r.ok) r = io { AdbPairing.pair("::1", p, code) }
                        if (r.ok) { log += "✓ Emparejado. Dispositivo: ${r.deviceGuid ?: "(sin GUID)"}"
                            // Conectar YA, sin pausa ni cambio de pantalla: el puerto de conexión solo acepta
                            // en una ventana corta tras emparejar en algunos equipos (patrón de LocalDeX).
                            log += "Conectando al puerto de depuración al instante…"
                            Priv.autoConnectAdb(c) }
                        else log += "✗ Falló: ${r.error}"
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp)
            ) { Text("Emparejar") }

            if (log.isNotEmpty()) Panel("Resultado") {
                log.forEach { Mono(it) }
                if (adbStatus.isNotEmpty()) Mono(adbStatus)
                if (adbOn) Text("✅ FrTune ya tiene ADB. Vuelve a «Acceso» para conceder permisos.", color = Good)
            }
            Panel("Notas") {
                Text("• Requiere que el dispositivo y FrTune estén en la misma red Wi‑Fi.", color = Ash)
                Text("• Usa TLS 1.3; en Android muy antiguo (API < 29) puede no estar disponible.", color = Ash)
                Text("• El emparejamiento registra la clave de FrTune en el dispositivo (como haría un PC).", color = Ash)
            }
        }
    }
}
