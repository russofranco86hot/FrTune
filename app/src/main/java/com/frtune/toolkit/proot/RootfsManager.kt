package com.frtune.toolkit.proot

import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Descarga e instalación (extracción) de un rootfs de Linux para proot. */
object RootfsManager {

    /** Descarga una URL a un fichero, informando del progreso (bytes, total o -1). */
    fun download(url: String, dest: File, onProgress: (Long, Long) -> Unit) {
        val con = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000; readTimeout = 60_000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "FrTune")
        }
        con.inputStream.use { input ->
            val total = con.contentLengthLong
            dest.outputStream().use { out ->
                val buf = ByteArray(1 shl 16); var done = 0L
                while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); done += n; onProgress(done, total) }
            }
        }
    }

    /**
     * Extrae un rootfs `.tar.xz` (o `.tar`) en [destDir] como usuario sin privilegios:
     * directorios, ficheros (con permisos), symlinks y hardlinks; omite nodos de dispositivo
     * (proot ya falsea /dev). Devuelve el nº de entradas extraídas.
     */
    fun extractTarXz(input: InputStream, destDir: File, xz: Boolean, onProgress: (Long) -> Unit): Int {
        destDir.mkdirs()
        val canon = destDir.canonicalFile
        val stream: InputStream = if (xz) XZCompressorInputStream(BufferedInputStream(input)) else BufferedInputStream(input)
        var count = 0L
        TarArchiveInputStream(stream).use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                val name = e.name.removePrefix("./").trimStart('/')
                if (name.isEmpty()) continue
                val out = File(destDir, name)
                if (!out.canonicalPath.startsWith(canon.path + File.separator) && out.canonicalPath != canon.path) continue // anti path-traversal
                when {
                    e.isDirectory -> out.mkdirs()
                    e.isSymbolicLink -> { out.parentFile?.mkdirs(); out.delete(); runCatching { Os.symlink(e.linkName, out.absolutePath) } }
                    e.isLink -> { // hardlink: copia desde el destino ya extraído
                        out.parentFile?.mkdirs(); out.delete()
                        val src = File(destDir, e.linkName.removePrefix("./"))
                        runCatching { if (src.exists()) src.copyTo(out, overwrite = true) }
                    }
                    e.isCharacterDevice || e.isBlockDevice || e.isFIFO -> {} // se omiten (sin root)
                    else -> {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { tar.copyTo(it) }
                        runCatching { Os.chmod(out.absolutePath, (e.mode and 0x1FF).takeIf { it != 0 } ?: 0b111_101_101) }
                    }
                }
                if (++count % 500 == 0L) onProgress(count)
            }
        }
        onProgress(count)
        return count.toInt()
    }

    /** Instala desde un stream (importado o descargado) al directorio del distro. */
    fun install(distroDir: File, input: InputStream, xz: Boolean, onProgress: (Long) -> Unit): Int {
        if (distroDir.exists()) distroDir.deleteRecursively()
        distroDir.mkdirs()
        return extractTarXz(input, distroDir, xz, onProgress)
    }
}
