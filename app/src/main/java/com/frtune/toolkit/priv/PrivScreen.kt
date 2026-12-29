package com.frtune.toolkit.priv

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.frtune.toolkit.ui.*

@Composable
fun AccesoScreen() {
    val c = LocalContext(); val job = rememberJob()
    val level by Priv.level.collectAsStateWithLifecycle()
    val shizuku by Priv.shizukuInstalled.collectAsStateWithLifecycle()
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
                if (!shizuku) Text("¿No tienes Shizuku? Instálalo desde su web oficial, o espera al ADB local integrado de FrTune.", color = Ash, style = MaterialTheme.typography.bodySmall)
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
