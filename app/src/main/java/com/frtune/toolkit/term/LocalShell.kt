package com.frtune.toolkit.term

import java.io.File

/**
 * Shell local embebido: ejecuta el `/system/bin/sh` del propio dispositivo dentro del sandbox de
 * FrTune (UID de la app, sin root ni Shizuku), con entrada/salida en vivo. No depende de Termux.
 * Sin PTY: no hay prompt ni colores, pero sirve para la mayoría de comandos (toybox del sistema).
 */
class LocalShell(home: File, private val onData: (ByteArray) -> Unit, private val onExit: (Int) -> Unit) {
    private val proc = ProcessBuilder("/system/bin/sh").apply {
        redirectErrorStream(true)
        directory(home)
        environment()["HOME"] = home.absolutePath
        environment()["TMPDIR"] = home.absolutePath
        environment()["PATH"] = "/system/bin:/system/xbin:/vendor/bin"
        environment()["TERM"] = "dumb"
    }.start()

    @Volatile private var done = false
    private val reader = Thread {
        val buf = ByteArray(8192)
        try {
            while (true) {
                val n = proc.inputStream.read(buf)
                if (n < 0) break
                if (n > 0) onData(buf.copyOf(n))
            }
        } catch (_: Throwable) {
        } finally { finish(runCatching { proc.waitFor() }.getOrDefault(-1)) }
    }.apply { isDaemon = true; start() }

    fun send(line: String) {
        if (done) return
        runCatching { proc.outputStream.write((line + "\n").toByteArray()); proc.outputStream.flush() }
    }

    /** Señal de interrupción aproximada (sin PTY no hay Ctrl-C real): envía una nueva línea. */
    fun interrupt() = send("")

    fun close() {
        done = true
        runCatching { proc.outputStream.close() }
        runCatching { proc.destroy() }
    }

    private fun finish(code: Int) { if (!done) { done = true; onExit(code) } }
}
