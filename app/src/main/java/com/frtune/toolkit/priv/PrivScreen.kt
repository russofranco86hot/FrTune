package com.frtune.toolkit.priv

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.frtune.toolkit.adb.AdbDiscovery
import com.frtune.toolkit.adb.AdbPrefs
import com.frtune.toolkit.adb.DiscoverPanel
import com.frtune.toolkit.ui.*

@Composable
fun AccesoScreen() {
    val c = LocalContext(); val job = rememberJob(); val nav = LocalNav.current
    val level by Priv.level.collectAsStateWithLifecycle()
    val shizuku by Priv.shizukuInstalled.collectAsStateWithLifecycle()
    val adbOn by Priv.adbConnected.collectAsStateWithLifecycle()
    val adbStatus by Priv.adbStatus.collectAsStateWithLifecycle()
    val adbLog by Priv.adbLog.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { onDispose { Priv.stopAutoAdb() } }
    // Android 16+ (Local Network Protection): pide acceso a la red local antes de conectar a adbd.
    // Con targetSdk 36 el sistema muestra el diálogo aquí mismo, SIN Shizuku.
    val lanLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) Priv.autoConnectAdb(c)
        else Priv.adbStatus.value = "Permiso de red local denegado. Si Android ya no pregunta, pulsa «Abrir permisos de FrTune», activa «Red local», y vuelve a pulsar Buscar."
    }
    val lanGranted by onResumeValue { c.checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") == PackageManager.PERMISSION_GRANTED }
    var host by remember { mutableStateOf(AdbPrefs.host(c)) }
    var cport by remember { mutableStateOf(AdbPrefs.connPort(c)) }
    var adbMsg by remember { mutableStateOf("") }
    val granted by onResumeValue { Priv.SELF_PERMS.map { it to (c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED) } }
    val priv = level != PrivLevel.NONE

    Screen("Acceso y privilegios") {
        Scrolling {
            Panel {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(if (priv) Icons.Default.CheckCircle else Icons.Default.Lock, null, tint = if (priv) Good else Amber)
                    Text(level.label, style = MaterialTheme.typography.titleLarge)
                }
                Text(
                    when (level) {
                        PrivLevel.ROOT -> "Acceso total. FrTune puede descifrar cualquier app, capturar todo el dispositivo y cambiar ajustes del sistema."
                        PrivLevel.ADB -> "Permisos de nivel ADB sin PC. FrTune puede concederse permisos, capturar el dispositivo entero, gestionar apps y leer el registro."
                        PrivLevel.NONE -> "FrTune funciona con los permisos normales de Android. Activa ADB (Shizuku o ADB inalámbrico) o root para quitar fronteras."
                    }, color = Ash,
                )
            }

            if (!priv) Panel("Activar sin PC") {
                Text("1 · Ajustes › Opciones de desarrollador › activa «Depuración inalámbrica».", color = Ash)
                Text("2 · Activa Shizuku con esa depuración inalámbrica (en el móvil, sin ordenador).", color = Ash)
                Text("3 · Vuelve aquí y pulsa «Conectar con Shizuku».", color = Ash)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ Priv.detectShizukuApp(); Priv.requestShizuku(); c.toast("Si Shizuku está activo, concede el permiso") }) { Text("Conectar con Shizuku") }
                    OutlinedButton({ c.open(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }) { Text("Opciones de desarrollador") }
                }
                if (!shizuku) Text("¿No tienes Shizuku? Usa el «ADB inalámbrico de FrTune» de aquí abajo: no necesita Shizuku ni PC.", color = Ash, style = MaterialTheme.typography.bodySmall)
            }

            if (level != PrivLevel.ROOT) Panel(if (adbOn) "✅ ADB inalámbrico activo (este teléfono)" else "ADB inalámbrico de FrTune (este teléfono, sin PC)") {
                Text("Da privilegios de ADB a TODA la app conectándose a la «Depuración inalámbrica» de este mismo teléfono. Primero empareja una vez; luego conéctate al puerto de depuración (el de la pantalla principal de Depuración inalámbrica).", color = Ash)
                if (!adbOn) {
                    Item("1 · Emparejar (una vez)", "Abre la pantalla de emparejar ADB") { nav?.navigate("pair") }
                    Text("2 · Deja abierta la «Depuración inalámbrica» en Ajustes (pantalla dividida) y pulsa aquí: FrTune detecta el puerto y se conecta al instante, antes de que caduque.", color = Ash, style = MaterialTheme.typography.bodySmall)
                    Button(
                        onClick = { adbMsg = ""; Priv.autoConnectAdb(c) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Buscar y conectar automáticamente") }
                    Text(
                        "Igual que Shizuku: NO necesita Shizuku, PC ni el permiso de «red local». Conecta por loopback (127.0.0.1), que está exento de la Protección de Red Local. Deja abierta la «Depuración inalámbrica» en Ajustes y empareja una vez.",
                        color = Ash, style = MaterialTheme.typography.bodySmall,
                    )
                    if (adbStatus.isNotEmpty()) Mono(adbStatus)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton({ Priv.stopAutoAdb() }, modifier = Modifier.weight(1f)) { Text("Detener") }
                        OutlinedButton({ Priv.localNetDiag(c) }, modifier = Modifier.weight(1f)) { Text("Diagnóstico red local") }
                    }
                    if (adbLog.isNotEmpty()) {
                        Text("Registro (todo lo que pasó, para copiar y compartir):", color = Ash, style = MaterialTheme.typography.bodySmall)
                        Mono(adbLog)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        val cb = c.getSystemService(android.content.ClipboardManager::class.java)
                                        cb.setPrimaryClip(android.content.ClipData.newPlainText("FrTune ADB log", adbLog))
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) { Text("Copiar log") }
                            OutlinedButton({ Priv.clearAdbLog() }, modifier = Modifier.weight(1f)) { Text("Limpiar log") }
                        }
                    }
                    Text("— o a mano (por loopback, como Shizuku) —", color = Ash, style = MaterialTheme.typography.bodySmall)
                    Text("Escribe el PUERTO que ves en Ajustes → Depuración inalámbrica → «Dirección IP y puerto» (la parte tras los dos puntos). FrTune conecta por 127.0.0.1 (loopback), sin mDNS ni permiso.", color = Ash, style = MaterialTheme.typography.bodySmall)
                    Field(cport, { cport = it.filter(Char::isDigit) }, "Puerto de depuración (p. ej. 46139)")
                    Button(
                        enabled = cport.toIntOrNull() != null,
                        onClick = {
                            val p = cport.toIntOrNull() ?: return@Button
                            adbMsg = "Conectando por loopback a 127.0.0.1:$p…"; AdbPrefs.saveConnPort(c, cport)
                            job.run("Conectando ADB…") {
                                var r = io { Priv.connectAdb("127.0.0.1", p) }
                                if (r.isFailure) r = io { Priv.connectAdb("::1", p) }
                                adbMsg = if (r.isSuccess) "✓ Conectado. FrTune ya tiene ADB." else "✗ ${r.exceptionOrNull()?.message ?: "falló"}"
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Conectar y activar ADB (loopback)") }
                    OutlinedButton(
                        onClick = {
                            adbMsg = "Diagnosticando…"
                            job.run("Diagnóstico…") { val d = io { Priv.adbDiag(c, cport.toIntOrNull() ?: 0) }; adbMsg = d }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Diagnóstico de conexión") }
                    OutlinedButton(
                        onClick = {
                            adbMsg = "Diagnóstico avanzado…"
                            job.run("Diagnóstico ADB…") { val d = io { Priv.adbSocketDiag(c) }; adbMsg = d; Priv.pushLog(d) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Diagnóstico avanzado (con Shizuku/ADB)") }
                    OutlinedButton(
                        onClick = {
                            adbMsg = "Capturando 30 s… ABRE SHIZUKU Y PULSA «REINICIAR» AHORA."
                            job.run("Capturando logcat…") { val d = io { Priv.captureShizukuConnect(c) }; adbMsg = d; Priv.pushLog(d) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Capturar conexión de Shizuku (logcat 30 s)") }
                } else {
                    OutlinedButton({ Priv.disconnectAdb(); adbMsg = "" }) { Text("Desconectar") }
                }
                if (adbMsg.isNotEmpty()) Mono(adbMsg)
            }

            Panel("Permisos de FrTune") {
                Text("Estos permisos los concedía antes «adb shell pm grant …» desde un PC. Con ADB o root se conceden aquí con un toque.", color = Ash)
                granted.forEach { (perm, ok) ->
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(if (ok) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, null, tint = if (ok) Good else Ash, modifier = Modifier.padding(vertical = 2.dp))
                        Text(perm.substringAfterLast('.'), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Button(
                    enabled = priv,
                    onClick = {
                        job.run("Concediendo permisos…") {
                            val r = io { Priv.grantSelf(*Priv.SELF_PERMS) }
                            c.toast(if (r.ok) "Permisos concedidos" else "No se pudo: ${r.out.take(120)}")
                        }
                    },
                ) { Text(if (priv) "Conceder todos los permisos" else "Necesita ADB o root") }
            }
        }
    }
}
