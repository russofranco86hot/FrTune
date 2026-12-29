package com.frtune.toolkit.adb

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.ui.*

/** Preferencias persistentes de las pantallas ADB: último extremo e historial de comandos. */
object AdbPrefs {
    private fun p(c: Context) = c.getSharedPreferences("frtune_adb", Context.MODE_PRIVATE)
    fun host(c: Context): String = p(c).getString("host", "") ?: ""
    fun pairPort(c: Context): String = p(c).getString("pair_port", "") ?: ""
    fun connPort(c: Context): String = p(c).getString("conn_port", "") ?: ""
    fun saveHost(c: Context, host: String) = p(c).edit().putString("host", host).apply()
    fun savePairPort(c: Context, port: String) = p(c).edit().putString("pair_port", port).apply()
    fun saveConnPort(c: Context, port: String) = p(c).edit().putString("conn_port", port).apply()

    fun history(c: Context): List<String> =
        (p(c).getString("history", "") ?: "").split('\n').filter { it.isNotBlank() }
    fun pushHistory(c: Context, cmd: String) {
        if (cmd.isBlank()) return
        val h = (history(c).filter { it != cmd } + cmd).takeLast(40)
        p(c).edit().putString("history", h.joinToString("\n")).apply()
    }
}

/**
 * Panel de autodescubrimiento mDNS. Busca extremos ADB en la red y, al tocar uno, rellena
 * IP y puerto mediante [onPick]. Best-effort: si la red no propaga mDNS, queda la entrada manual.
 */
@Composable
fun DiscoverPanel(serviceType: String, onPick: (host: String, port: Int) -> Unit) {
    val ctx = LocalContext()
    var scanning by remember { mutableStateOf(false) }
    val found = remember { mutableStateListOf<AdbDiscovery.Found>() }
    val disc = remember { AdbDiscovery(ctx, serviceType) { list -> found.clear(); found.addAll(list) } }
    DisposableEffect(Unit) { onDispose { disc.stop() } }

    Panel("Buscar en la red (mDNS)") {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button({ if (scanning) { disc.stop(); scanning = false } else { disc.start(); scanning = true } }) {
                Text(if (scanning) "Detener" else "Buscar")
            }
            if (scanning) CircularProgressIndicator(Modifier.size(24.dp))
        }
        if (found.isEmpty()) {
            Text(
                if (scanning) "Buscando dispositivos con depuración inalámbrica…"
                else "Activa «Depuración inalámbrica» en el móvil y pulsa Buscar. Si tu red no propaga mDNS, escribe IP y puerto a mano.",
                color = Ash,
            )
        } else {
            found.forEach { f -> Item("${f.host}:${f.port}", f.name, onClick = { onPick(f.host, f.port) }) }
        }
    }
}
