package com.frtune.toolkit.proot

import android.content.Context
import android.os.Build
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Motor de Linux rootless por proot (chroot en espacio de usuario, sin root ni Shizuku).
 * Los binarios proot y su loader se compilan desde fuente y viajan en nativeLibraryDir
 * (ejecutables bajo W^X); proot mapea los binarios del rootfs con el loader, así que el rootfs
 * puede vivir en el almacenamiento de la app aunque esté montado noexec.
 */
object ProotEngine {
    fun prootBin(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir, "libproot.so")
    fun loaderBin(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir, "libproot_loader.so")

    /** Carpeta base donde se instalan los rootfs (almacenamiento privado de la app). */
    fun base(ctx: Context): File =
        (ctx.getExternalFilesDir(null) ?: ctx.filesDir).resolve("linux").apply { mkdirs() }

    fun rootfsDir(ctx: Context, distroId: String): File = base(ctx).resolve(distroId)

    fun isInstalled(ctx: Context, distroId: String): Boolean =
        rootfsDir(ctx, distroId).let { File(it, "bin/sh").exists() || File(it, "usr/bin/env").exists() }

    /** Comando proot para una shell de login dentro del rootfs. */
    fun loginCommand(ctx: Context, rootfs: File, shell: String = "/bin/sh"): List<String> = listOf(
        prootBin(ctx).absolutePath,
        "--kill-on-exit",
        "--link2symlink",
        "-r", rootfs.absolutePath,
        "-0",
        "-w", "/root",
        "-b", "/dev",
        "-b", "/proc",
        "-b", "/sys",
        "-b", "/dev/urandom:/dev/random",
        "/usr/bin/env", "-i",
        "HOME=/root",
        "TERM=xterm-256color",
        "LANG=C.UTF-8",
        "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        shell, "-l",
    )

    fun env(ctx: Context): Map<String, String> = mapOf(
        "PROOT_LOADER" to loaderBin(ctx).absolutePath,
        "PROOT_TMP_DIR" to ctx.cacheDir.absolutePath,
        "PROOT_NO_SECCOMP" to "1",
    )

    /** Ejecuta un comando corto y recoge su salida combinada (con watchdog). */
    private fun exec(ctx: Context, cmd: List<String>, timeoutMs: Long): String {
        val sb = StringBuilder()
        val p = runCatching {
            ProcessBuilder(cmd).redirectErrorStream(true).also { it.environment().putAll(env(ctx)) }.start()
        }.getOrElse { return "ERROR al lanzar: ${it.message}" }
        val t = Thread { runCatching { p.inputStream.bufferedReader().forEachLine { sb.appendLine(it) } } }.apply { isDaemon = true; start() }
        if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) { p.destroyForcibly(); sb.appendLine("[timeout]") }
        t.join(500)
        return sb.toString().trim()
    }

    /**
     * Prueba que proot arranca en ESTE dispositivo SIN descargar un rootfs: usa el sistema de
     * archivos del propio Android como raíz. Si aparece "PROOT_OK", el ptrace y el loader funcionan.
     */
    fun diagnose(ctx: Context): String {
        val proot = prootBin(ctx); val loader = loaderBin(ctx)
        val sb = StringBuilder()
        sb.appendLine("ABI: ${Build.SUPPORTED_ABIS.firstOrNull()}")
        sb.appendLine("proot: ${if (proot.exists()) "${proot.length()} bytes" else "NO ENCONTRADO"}")
        sb.appendLine("loader: ${if (loader.exists()) "${loader.length()} bytes" else "NO ENCONTRADO"}")
        if (!proot.exists() || !loader.exists()) return sb.append("\nBinarios ausentes: reinstala el APK.").toString()
        sb.appendLine("\n--- proot --version ---")
        sb.appendLine(exec(ctx, listOf(proot.absolutePath, "--version"), 8000).ifBlank { "(sin salida)" })
        sb.appendLine("\n--- prueba ptrace (proot sh echo) ---")
        val test = exec(ctx, listOf(proot.absolutePath, "-0", "/system/bin/sh", "-c", "echo PROOT_OK; uname -m"), 12000)
        sb.appendLine(test.ifBlank { "(sin salida)" })
        sb.appendLine("\n${if (test.contains("PROOT_OK")) "✅ proot FUNCIONA en este dispositivo" else "❌ proot no completó la prueba (¿kernel sin ptrace?)"}")
        return sb.toString().trim()
    }

    /** Arquitectura de proot-distro para la ABI del dispositivo (para sugerir URL de rootfs). */
    fun distroArch(): String = when (Build.SUPPORTED_ABIS.firstOrNull()) {
        "arm64-v8a" -> "aarch64"
        "armeabi-v7a" -> "arm"
        "x86_64" -> "x86_64"
        "x86" -> "i686"
        else -> "aarch64"
    }

    /**
     * Sesión interactiva de Linux: lanza proot y expone entrada/salida en vivo.
     * Sin PTY (como la terminal local): sin prompt ni colores, pero sirve para la mayoría de usos.
     */
    class Session(ctx: Context, rootfs: File, shell: String, private val onData: (ByteArray) -> Unit, private val onExit: (Int) -> Unit) {
        private val proc = ProcessBuilder(loginCommand(ctx, rootfs, shell)).apply {
            redirectErrorStream(true)
            directory(rootfs)
            environment().putAll(env(ctx))
        }.start()

        @Volatile private var done = false
        private val reader = Thread {
            val buf = ByteArray(8192)
            try { while (true) { val n = proc.inputStream.read(buf); if (n < 0) break; if (n > 0) onData(buf.copyOf(n)) } }
            catch (_: Throwable) {} finally { finish(runCatching { proc.waitFor() }.getOrDefault(-1)) }
        }.apply { isDaemon = true; start() }

        fun send(line: String) { if (!done) runCatching { proc.outputStream.write((line + "\n").toByteArray()); proc.outputStream.flush() } }
        fun close() { done = true; runCatching { proc.outputStream.close() }; runCatching { proc.destroy() } }
        private fun finish(code: Int) { if (!done) { done = true; onExit(code) } }
    }
}
