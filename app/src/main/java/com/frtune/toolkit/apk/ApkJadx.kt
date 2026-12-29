package com.frtune.toolkit.apk

import jadx.api.CommentsLevel
import jadx.api.JadxArgs
import jadx.api.JadxDecompiler
import jadx.api.ResourceType
import java.io.File

/**
 * Descompilación a Java y descodificación de recursos con Jadx, en el dispositivo. Mantiene un
 * descompilador en caché por APK, porque cargarlo analiza todos los .dex y es costoso.
 */
object ApkJadx {
    private var dec: JadxDecompiler? = null
    private var path: String? = null

    @Synchronized private fun decompiler(p: String): JadxDecompiler {
        dec?.let { if (path == p) return it }
        close()
        val args = JadxArgs().apply {
            setInputFile(File(p))
            isShowInconsistentCode = true
            threadsCount = 1
            commentsLevel = CommentsLevel.INFO
            isSkipResources = false
        }
        val d = JadxDecompiler(args); d.load(); dec = d; path = p
        return d
    }

    @Synchronized fun close() { runCatching { dec?.close() }; dec = null; path = null }

    /** Código Java descompilado de una clase (por su nombre completo). */
    fun java(p: String, fullName: String): String = runCatching {
        val d = decompiler(p)
        val dotted = fullName.replace('$', '.')
        val c = d.classesWithInners.firstOrNull { it.fullName == fullName || it.fullName == dotted }
            ?: d.classes.firstOrNull { it.fullName == fullName || it.fullName == dotted }
            ?: return "No se encontró la clase en el descompilador."
        c.code ?: "Sin código."
    }.getOrElse { "No se pudo descompilar: ${it.message}" }

    /** AndroidManifest.xml descodificado a texto. */
    fun manifest(p: String): String = runCatching {
        val d = decompiler(p)
        val r = d.resources.firstOrNull { it.type == ResourceType.MANIFEST }
            ?: d.resources.firstOrNull { it.originalName.endsWith("AndroidManifest.xml") }
            ?: return "No se encontró el AndroidManifest."
        r.loadContent().text.codeStr
    }.getOrElse { "No se pudo descodificar el manifiesto: ${it.message}" }
}
