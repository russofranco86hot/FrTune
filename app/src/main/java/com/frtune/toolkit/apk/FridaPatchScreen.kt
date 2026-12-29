package com.frtune.toolkit.apk

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.net.AppPicker
import com.frtune.toolkit.ui.*
import java.io.File

/**
 * Parcheador de APK con frida-gadget (estilo objection patchapk), en el dispositivo y sin root:
 * inyecta la carga del gadget en la clase de entrada, añade el .so y vuelve a firmar el APK.
 * El resultado se instala aparte (hay que desinstalar el original). Solo apps propias o autorizadas.
 */
@Composable
fun FridaPatchScreen() {
    val c = LocalContext(); val job = rememberJob()
    var apk by remember { mutableStateOf<ApkInfo?>(null) }
    var pickApp by remember { mutableStateOf(false) }
    val abis = remember { Build.SUPPORTED_ABIS.toList() }
    var abi by remember { mutableStateOf(abis.firstOrNull() ?: "arm64-v8a") }
    var version by remember { mutableStateOf("16.5.6") }
    var gadget by remember { mutableStateOf<File?>(null) }
    var out by remember { mutableStateOf<File?>(null) }
    val log = remember { mutableStateListOf<String>() }

    fun srcApk(a: ApkInfo): File {
        val dst = File(c.cacheDir, "patch-src.apk")
        if (a.path != dst.absolutePath) File(a.path).inputStream().use { i -> dst.outputStream().use { i.copyTo(it) } }
        return dst
    }

    val openApk = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        log.clear(); out = null
        job.run("Leyendo APK…") {
            apk = io {
                val dst = File(c.cacheDir, "patch-src.apk")
                c.contentResolver.openInputStream(uri)?.use { i -> dst.outputStream().use { i.copyTo(it) } }
                ApkInspect.info(c, dst.absolutePath)
            }
        }
    }
    val openSo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        job.run("Preparando gadget…") {
            gadget = io {
                val name = c.contentResolver.query(uri, null, null, null, null)?.use { cu -> cu.moveToFirst(); runCatching { cu.getString(cu.getColumnIndexOrThrow("_display_name")) }.getOrNull() } ?: ""
                val dst = File(c.cacheDir, "gadget/libgadget.so").apply { parentFile?.mkdirs() }
                c.contentResolver.openInputStream(uri)?.use { i ->
                    val src = if (name.endsWith(".xz")) org.tukaani.xz.XZInputStream(i) else i
                    dst.outputStream().use { src.copyTo(it) }
                }
                dst
            }
            gadget?.let { log += "Gadget listo: ${it.length() / 1024} KB" }
        }
    }

    if (pickApp) AppPicker(emptySet(), { pickApp = false }, single = true) { sel ->
        pickApp = false; val pkg = sel.firstOrNull() ?: return@AppPicker
        log.clear(); out = null
        job.run("Leyendo APK…") { apk = io { runCatching { c.packageManager.getApplicationInfo(pkg, 0).sourceDir }.getOrNull()?.let { ApkInspect.info(c, it) } } }
    }

    Screen("Parchear con Frida", actions = {
        apk?.let { IconButton({ apk = null; out = null; log.clear() }) { Icon(Icons.Default.Close, "Cerrar") } }
    }) {
        val a = apk
        if (a == null) {
            Scrolling {
                Panel("Elige el APK a parchear") {
                    Item("Aplicación instalada", "Parchea el APK de una app del dispositivo") { pickApp = true }
                    Item("Archivo .apk", "Abre un APK del almacenamiento") { openApk.launch("application/vnd.android.package-archive") }
                    Text("Se inyecta System.loadLibrary(\"gadget\") en la clase de entrada, se añade el .so del gadget y se vuelve a firmar. Solo para tus apps o pruebas autorizadas.", color = Ash)
                }
            }
            return@Screen
        }
        Scrolling {
            Panel(a.label) { KeyValue("Paquete", a.pkg); KeyValue("Versión", "${a.versionName} (${a.versionCode})") }
            Panel("Arquitectura (ABI)") {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    abis.forEach { FilterChip(abi == it, { abi = it }, { Text(it) }) }
                }
                Text("Debe coincidir con la del dispositivo donde se instalará. Gadget: ${ApkPatch.abiArch(abi)}", color = Ash)
            }
            Panel("Gadget de Frida") {
                Field(version, { version = it }, "Versión de Frida (p. ej. 16.5.6)")
                Item("Descargar gadget", "Desde las releases oficiales de Frida (GitHub)") {
                    out = null
                    job.run("Descargando gadget…") {
                        gadget = io { ApkPatch.downloadGadget(version.trim(), abi, File(c.cacheDir, "gadget/libgadget.so")) }
                        gadget?.let { log += "Gadget ${version} ${ApkPatch.abiArch(abi)}: ${it.length() / 1024} KB" }
                    }
                }
                Item("Elegir .so / .so.xz", "Usa un gadget que ya tengas descargado") { openSo.launch("*/*") }
                gadget?.let { KeyValue("Gadget", "${it.length() / 1024} KB") }
            }
            Button(
                onClick = {
                    val g = gadget ?: return@Button
                    out = null; log.clear()
                    job.run("Parcheando y firmando…") {
                        val res = io {
                            val src = srcApk(a)
                            val xml = runCatching { ApkJadx.manifest(src.absolutePath) }.getOrDefault("")
                            val present = runCatching { ApkInspect.classes(src.absolutePath).toHashSet() }.getOrElse { hashSetOf() }
                            val targets = ApkPatch.targetsFromManifest(xml)
                            val chosen = targets.firstOrNull { it in present } ?: targets.firstOrNull()
                            if (chosen == null) ApkPatch.Result(false, null, null, listOf("No se halló clase de entrada en el manifiesto"))
                            else {
                                val dir = File(c.cacheDir, "share").apply { mkdirs() }
                                ApkPatch.patch(src, ApkPatch.typeOf(chosen), abi, g,
                                    File(dir, "${a.pkg}-frida.apk"), ApkPatch.minSdk(xml), File(c.cacheDir, "patchwork"))
                            }
                        }
                        log += res.log
                        res.target?.let { log += "Clase de entrada: ${ApkInspect.typeToJava(it)}" }
                        if (res.ok) out = res.apk else log += "Falló el parcheo"
                    }
                },
                enabled = gadget != null,
                modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp)
            ) { Text("Parchear y firmar") }

            out?.let { o ->
                Panel("Listo") {
                    KeyValue("APK", "${o.length() / 1024} KB")
                    Item("Instalar", "Reinstala la app ya parcheada (desinstala la original antes si hace falta)") {
                        c.open(Intent(Intent.ACTION_VIEW).setDataAndType(c.fileUri(o), "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    }
                    Item("Compartir APK", "Envía el APK parcheado a otra app") { c.share(o, "application/vnd.android.package-archive") }
                }
            }
            if (log.isNotEmpty()) SelectionContainer { Panel("Detalle") { log.forEach { Mono(it) } } }
        }
    }
}
