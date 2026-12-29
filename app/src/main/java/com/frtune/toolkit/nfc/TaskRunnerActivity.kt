package com.frtune.toolkit.nfc

import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.frtune.toolkit.ui.*
import kotlinx.coroutines.launch

/** Punto de entrada al tocar una etiqueta con tareas. Lo que no se escribió en este teléfono pide confirmación. */
class TaskRunnerActivity : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        @Suppress("DEPRECATION")
        val msg = intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES)?.firstOrNull() as? NdefMessage
        val payload = msg?.records?.firstOrNull { it.toMimeType() == Tasks.MIME }?.payload
        val tasks = runCatching { Tasks.decode(payload!!) }.getOrNull()
        if (payload == null || tasks == null) { toast("La etiqueta no contiene tareas válidas"); finish(); return }
        if (Tasks.isTrusted(payload)) { if (state == null) run(tasks) else finish(); return }
        setContent {
            FrTuneTheme {
                var always by remember { mutableStateOf(false) }
                AlertDialog({ finish() }, title = { Text("¿Ejecutar estas tareas?") },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Esta etiqueta no se escribió desde este teléfono.", color = Ash)
                            tasks.forEach { Text("• " + it.describe()) }
                            SwitchRow("Confiar en esta etiqueta", always) { always = it }
                        }
                    },
                    confirmButton = { Button({ if (always) Tasks.trust(payload); run(tasks) }) { Text("Ejecutar") } },
                    dismissButton = { TextButton({ finish() }) { Text("Cancelar") } })
            }
        }
    }

    private var started = false
    private fun run(tasks: List<Task>) {
        if (started) return
        started = true
        lifecycleScope.launch {
            val e = Tasks.run(this@TaskRunnerActivity, tasks)
            toast(if (e.isEmpty()) "Tareas completadas" else e.joinToString("\n"))
            finish()
        }
    }
}
