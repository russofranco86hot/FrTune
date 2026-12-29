package com.frtune.toolkit.priv

import java.util.concurrent.TimeUnit

/**
 * Corre dentro del proceso que lanza Shizuku, con privilegios de ADB (uid 2000) o de root.
 * Desde aquí un `pm grant`, un `tcpdump` o cualquier orden se ejecuta como si viniera de un PC
 * conectado por ADB, pero sin PC.
 */
class UserService : IUserService.Stub() {

    override fun destroy() { System.exit(0) }
    override fun exit() { destroy() }

    override fun exec(cmd: String, timeoutSec: Int): String {
        return try {
            val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
            val sb = StringBuilder()
            val t = Thread {
                runCatching {
                    p.inputStream.bufferedReader().use { r ->
                        val b = CharArray(8192)
                        while (true) { val n = r.read(b); if (n < 0) break; if (sb.length < 4_000_000) sb.append(b, 0, n) }
                    }
                }
            }.apply { start() }
            val code = if (p.waitFor(timeoutSec.toLong().coerceAtLeast(1), TimeUnit.SECONDS)) { t.join(1000); p.exitValue() }
            else { p.destroyForcibly(); 124 }
            "$code\n${sb.toString().trimEnd()}"
        } catch (e: Exception) {
            "127\nNo disponible: ${e.message}"
        }
    }
}
