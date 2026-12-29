package com.frtune.toolkit.pdf

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.frtune.toolkit.App
import com.frtune.toolkit.ui.io
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File

/** Documento en edición. Cada cambio crea una versión nueva, lo que permite deshacer; el original no se toca. */
object PdfSession {
    private val dir get() = File(App.ctx.filesDir, "pdf").apply { mkdirs() }
    private val versions = ArrayList<File>()
    private var seq = 0
    var name by mutableStateOf("documento.pdf")
    var index by mutableIntStateOf(-1); private set
    var size by mutableIntStateOf(0); private set
    var dirty by mutableStateOf(false)
    /** Lo consulta la pantalla de inicio para abrir un PDF recibido desde otra app. */
    var incoming by mutableStateOf<Uri?>(null)
    val file: File? get() = versions.getOrNull(index)
    val canUndo get() = index > 0
    val canRedo get() = index < size - 1
    private const val MAX = 25

    private fun fresh() = File(dir, "v${System.currentTimeMillis()}_${seq++}.pdf")

    fun displayName(c: Context, u: Uri) = runCatching { c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: u.lastPathSegment?.substringAfterLast('/') ?: "documento.pdf"

    fun copy(c: Context, u: Uri, dst: File) { (c.contentResolver.openInputStream(u) ?: throw IllegalArgumentException("No se puede leer el archivo")).use { i -> dst.outputStream().use { i.copyTo(it) } } }

    /** Copia de trabajo sin cifrar. Lanza [NeedsPassword] si hace falta contraseña. */
    suspend fun open(c: Context, u: Uri, pwd: String = "") {
        val n = io { displayName(c, u) }
        create(n, false) { dst ->
            val raw = File(dst.path + ".in")
            try {
                copy(c, u, raw)
                PdfOps.load(raw, pwd).use { d -> require(d.numberOfPages > 0) { "El documento no tiene páginas" }; if (d.isEncrypted) { d.isAllSecurityToBeRemoved = true; d.save(dst) } else raw.copyTo(dst, true) }
            } finally { raw.delete() }
        }
    }

    suspend fun create(title: String, changed: Boolean = true, make: (File) -> Unit) {
        val f = fresh()
        try { io { make(f) } } catch (e: Throwable) { f.delete(); throw e }
        dir.listFiles()?.forEach { if (it != f) it.delete() }
        versions.clear(); versions += f; index = 0; size = 1; dirty = changed
        name = if (title.endsWith(".pdf", true)) title else "$title.pdf"
    }

    suspend fun edit(block: (PDDocument) -> Unit) = transform { s, d -> PdfOps.edit(s, d, block = block) }

    suspend fun transform(block: (File, File) -> Unit) {
        val src = file ?: return; val dst = fresh()
        try { io { block(src, dst) } } catch (e: Throwable) { dst.delete(); throw e }
        while (versions.size > index + 1) versions.removeAt(versions.size - 1).delete()
        versions += dst
        if (versions.size > MAX) versions.removeAt(0).delete()
        size = versions.size; index = versions.size - 1; dirty = true
    }

    fun undo() { if (canUndo) { index--; dirty = true } }
    fun redo() { if (canRedo) { index++; dirty = true } }
}
