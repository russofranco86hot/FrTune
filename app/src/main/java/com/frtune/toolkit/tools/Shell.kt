package com.frtune.toolkit.tools

import java.io.File
import java.util.concurrent.TimeUnit

class ShellResult(val code: Int, val out: String) { val ok get() = code == 0 }

/** Ejecución de comandos como usuario de la app o como root (su). */
object Shell {
    private const val LIMIT = 2_000_000
    @Volatile private var rooted: Boolean? = null

    fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private fun exec(bin: String, cmd: String, timeout: Long): ShellResult {
        val p = try { ProcessBuilder(bin).redirectErrorStream(true).start() } catch (e: Exception) { return ShellResult(127, "No disponible: ${e.message}") }
        val sb = StringBuilder()
        val t = Thread { runCatching { p.inputStream.bufferedReader().use { r -> val b = CharArray(8192); while (true) { val n = r.read(b); if (n < 0) break; if (sb.length < LIMIT) sb.append(b, 0, n) } } } }.apply { start() }
        runCatching { p.outputStream.bufferedWriter().use { it.write(cmd); it.write("\nexit \$?\n") } }
        if (!p.waitFor(timeout, TimeUnit.SECONDS)) { p.destroyForcibly(); return ShellResult(124, "$sb\nTiempo agotado") }
        t.join(1000)
        return ShellResult(p.exitValue(), sb.toString().trimEnd())
    }

    fun run(cmd: String, timeout: Long = 30) = exec("sh", cmd, timeout)
    fun root(cmd: String, timeout: Long = 60) = exec("su", cmd, timeout)

    /** ¿Existe su? No solicita permiso. */
    fun suPresent() = (System.getenv("PATH").orEmpty().split(':') + listOf("/system/xbin", "/system/bin", "/sbin", "/su/bin", "/debug_ramdisk")).any { File(it, "su").exists() }
    fun hasRoot(): Boolean = rooted ?: (suPresent() && root("id", 30).out.contains("uid=0")).also { if (it) rooted = true }
}
