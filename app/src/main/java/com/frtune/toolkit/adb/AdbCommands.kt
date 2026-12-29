package com.frtune.toolkit.adb

/** Autocompletado para las consolas ADB: lista curada + binarios del dispositivo + historial. */
object AdbCommands {
    /** Comandos y plantillas frecuentes (los que acaban en espacio esperan un argumento). */
    val BUILTINS = listOf(
        "getprop", "getprop ro.product.model", "getprop ro.build.version.release",
        "setprop ", "pm list packages", "pm list packages -3", "pm path ", "pm clear ",
        "cmd package list packages", "dumpsys battery", "dumpsys meminfo ", "dumpsys activity activities",
        "settings list global", "settings list system", "settings list secure",
        "settings get ", "settings put ", "am start -n ", "am force-stop ", "am broadcast -a ",
        "monkey -p ", "logcat -d", "logcat -d -t 200", "top -n 1 -b", "ps -A", "df -h", "free -h",
        "ls ", "ls -la ", "cat ", "id", "whoami", "uptime", "wm size", "wm density",
        "input keyevent ", "input text ", "screencap -p /sdcard/frtune.png",
        "service list", "ip addr", "getenforce", "uname -a",
    )

    /** Comandos de un toque que se ofrecen como chips. */
    val QUICK = listOf(
        "getprop ro.product.model", "pm list packages -3", "dumpsys battery",
        "wm size", "top -n 1 -b", "logcat -d -t 200",
    )

    /**
     * Sugerencias para [input], priorizando el historial, luego la lista curada y los binarios
     * del dispositivo. Si aún no hay espacio se completa el comando; con espacio, plantillas que
     * encajen por prefijo.
     */
    fun complete(
        input: String,
        binaries: List<String> = emptyList(),
        history: List<String> = emptyList(),
        limit: Int = 8,
    ): List<String> {
        val t = input.trimStart()
        if (t.isEmpty()) return (history.asReversed() + QUICK).distinct().take(limit)
        val out = LinkedHashSet<String>()
        history.asReversed().filter { it.startsWith(t) && it != t }.forEach { out += it }
        val pool = if (t.contains(' ')) BUILTINS else BUILTINS + binaries
        pool.filter { it.startsWith(t) && it != t }.sorted().forEach { out += it }
        return out.take(limit)
    }

    /** Extrae nombres de binario de la salida de `ls` sobre los directorios de PATH. */
    fun parseBinaries(lsOutput: String): List<String> =
        lsOutput.split('\n', ' ', '\t', '\r')
            .map { it.substringAfterLast('/').trim() }
            .filter { it.isNotEmpty() && !it.endsWith(":") && it.all { ch -> ch.isLetterOrDigit() || ch == '_' || ch == '-' || ch == '.' } }
            .distinct()
}
