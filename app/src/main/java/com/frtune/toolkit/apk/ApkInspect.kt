package com.frtune.toolkit.apk

import android.content.Context
import android.content.pm.PackageManager
import java.io.File
import java.io.StringWriter
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.jf.baksmali.Adaptors.ClassDefinition
import org.jf.baksmali.BaksmaliOptions
import org.jf.baksmali.formatter.BaksmaliWriter
import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcodes

/** Datos de un APK: identidad, SDKs, permisos, componentes y firma. */
class ApkInfo(
    val path: String, val pkg: String, val label: String, val versionName: String, val versionCode: Long,
    val minSdk: Int, val targetSdk: Int, val size: Long,
    val permissions: List<String>, val activities: List<String>, val services: List<String>,
    val receivers: List<String>, val providers: List<String>, val signer: String?,
)

object ApkInspect {
    @Suppress("DEPRECATION")
    fun info(c: Context, path: String): ApkInfo? {
        val pm = c.packageManager
        var flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or
            PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS
        flags = flags or if (android.os.Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val pi = pm.getPackageArchiveInfo(path, flags) ?: return null
        val ai = pi.applicationInfo?.apply { sourceDir = path; publicSourceDir = path }
        val label = ai?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() } ?: pi.packageName ?: "APK"
        fun names(arr: Array<out android.content.pm.ComponentInfo>?) = arr?.map { it.name }?.sorted().orEmpty()
        val certs: Array<out android.content.pm.Signature>? = if (android.os.Build.VERSION.SDK_INT >= 28)
            pi.signingInfo?.apkContentsSigners else pi.signatures
        return ApkInfo(
            path = path, pkg = pi.packageName ?: "", label = label,
            versionName = pi.versionName ?: "—",
            versionCode = if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong(),
            minSdk = ai?.minSdkVersion ?: 0, targetSdk = ai?.targetSdkVersion ?: 0, size = File(path).length(),
            permissions = pi.requestedPermissions?.toList()?.sorted().orEmpty(),
            activities = names(pi.activities), services = names(pi.services),
            receivers = names(pi.receivers), providers = names(pi.providers),
            signer = certs?.firstOrNull()?.let { certSummary(it.toByteArray()) },
        )
    }

    private fun certSummary(der: ByteArray): String? = runCatching {
        val cf = java.security.cert.CertificateFactory.getInstance("X.509")
        val x = cf.generateCertificate(der.inputStream()) as java.security.cert.X509Certificate
        val sha = MessageDigest.getInstance("SHA-256").digest(der).joinToString(":") { "%02X".format(it) }
        "${x.subjectDN}\nSHA-256: $sha"
    }.getOrNull()

    /** Entradas del ZIP del APK con su tamaño (sin comprimir). */
    fun entries(path: String): List<Pair<String, Long>> = ZipFile(path).use { z ->
        z.entries().asSequence().map { it.name to it.size }.sortedByDescending { it.second }.toList()
    }

    /** Nombres de clases (en notación Java) presentes en los .dex del APK. */
    fun classes(path: String): List<String> {
        val container = DexFileFactory.loadDexContainer(File(path), Opcodes.forApi(34))
        val out = sortedSetOf<String>()
        for (name in container.dexEntryNames) {
            val dex = container.getEntry(name)?.dexFile ?: continue
            for (cls in dex.classes) out.add(typeToJava(cls.type))
        }
        return out.toList()
    }

    /** Desensamblado smali de una clase (por su nombre Java), buscándola en los .dex. */
    fun smali(path: String, javaName: String): String {
        val wanted = javaToType(javaName)
        val container = DexFileFactory.loadDexContainer(File(path), Opcodes.forApi(34))
        for (name in container.dexEntryNames) {
            val dex = container.getEntry(name)?.dexFile ?: continue
            val cls = dex.classes.firstOrNull { it.type == wanted } ?: continue
            val sw = StringWriter()
            BaksmaliWriter(sw).use { ClassDefinition(BaksmaliOptions(), cls).writeTo(it) }
            return sw.toString()
        }
        return "No se encontró la clase."
    }

    fun typeToJava(t: String): String =
        if (t.startsWith("L") && t.endsWith(";")) t.substring(1, t.length - 1).replace('/', '.') else t

    private fun javaToType(j: String): String = "L" + j.replace('.', '/') + ";"
}
