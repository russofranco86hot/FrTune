package com.frtune.toolkit.apk

import com.android.apksig.ApkSigner
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.DexFile
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableDexFile
import org.jf.dexlib2.immutable.ImmutableExceptionHandler
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.ImmutableTryBlock
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction31c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction3rc
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.tukaani.xz.XZInputStream
import java.io.File
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Parchea un APK para cargar frida-gadget (estilo `objection patchapk`): inyecta en el
 * `<clinit>` de la clase de entrada un `System.loadLibrary("gadget")`, añade el `.so` del gadget
 * y vuelve a firmar el APK. Todo en el dispositivo, sin root; el APK resultante hay que
 * reinstalarlo (desinstalando el original). Solo para tus apps o pruebas autorizadas.
 */
object ApkPatch {
    const val LIB = "gadget"
    private const val PASS = "frtune"
    private val rnd = SecureRandom()

    /** Carpeta donde se guarda la clave de firma (la fija la app; en tests, un temporal). */
    @Volatile var homeDir: File? = null

    data class Result(val ok: Boolean, val apk: File?, val target: String?, val log: List<String>)

    // --- Selección del objetivo a partir del manifiesto descodificado (función pura) ---

    private fun resolve(name: String, pkg: String?): String = when {
        name.startsWith(".") -> (pkg ?: "") + name
        !name.contains(".") && pkg != null -> "$pkg.$name"
        else -> name
    }

    /** Clases candidatas donde inyectar, mejor primero: Application declarada y actividad LAUNCHER. */
    fun targetsFromManifest(xml: String): List<String> {
        val pkg = Regex("package=\"([^\"]+)\"").find(xml)?.groupValues?.get(1)
        val out = LinkedHashSet<String>()
        Regex("<application[^>]*android:name=\"([^\"]+)\"").find(xml)?.groupValues?.get(1)
            ?.takeIf { it.isNotBlank() }?.let { out += resolve(it, pkg) }
        val blocks = Regex("<activity(?:-alias)?\\b[\\s\\S]*?</activity(?:-alias)?>").findAll(xml)
        for (b in blocks) {
            val t = b.value
            if (t.contains("android.intent.action.MAIN") && t.contains("android.intent.category.LAUNCHER")) {
                val n = Regex("android:(?:targetActivity|name)=\"([^\"]+)\"").find(t)?.groupValues?.get(1)
                if (!n.isNullOrBlank()) out += resolve(n, pkg)
            }
        }
        return out.toList()
    }

    fun minSdk(xml: String): Int =
        Regex("android:minSdkVersion=\"(\\d+)\"").find(xml)?.groupValues?.get(1)?.toIntOrNull() ?: 24

    fun typeOf(fqcn: String): String = "L" + fqcn.replace('.', '/') + ";"

    // --- Inyección en bytecode (función pura sobre dexlib2) ---

    fun injectLoader(cls: ClassDef): ClassDef {
        val sys = ImmutableMethodReference("Ljava/lang/System;", "loadLibrary", listOf("Ljava/lang/String;"), "V")
        val str = ImmutableStringReference(LIB)
        val directs = cls.directMethods.toMutableList()
        val clinit = directs.firstOrNull { it.name == "<clinit>" }
        if (clinit?.implementation == null) {
            directs.removeIf { it.name == "<clinit>" }
            val instrs = listOf(
                ImmutableInstruction21c(Opcode.CONST_STRING, 0, str),
                ImmutableInstruction3rc(Opcode.INVOKE_STATIC_RANGE, 0, 1, sys),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            )
            directs.add(ImmutableMethod(cls.type, "<clinit>", emptyList(), "V",
                AccessFlags.STATIC.value or AccessFlags.CONSTRUCTOR.value, emptySet(), emptySet(),
                ImmutableMethodImplementation(1, instrs, emptyList(), emptyList())))
        } else {
            val impl = clinit.implementation!!
            val r = impl.registerCount
            val const: Instruction = if (r < 256) ImmutableInstruction21c(Opcode.CONST_STRING, r, str)
                else ImmutableInstruction31c(Opcode.CONST_STRING_JUMBO, r, str)
            val shift = (if (r < 256) 2 else 3) + 3 // const-string(21c=2/31c=3) + invoke-static/range(3)
            val instrs = ArrayList<Instruction>(impl.instructions.toList().size + 2)
            instrs.add(const)
            instrs.add(ImmutableInstruction3rc(Opcode.INVOKE_STATIC_RANGE, r, 1, sys))
            instrs.addAll(impl.instructions)
            val tries = impl.tryBlocks.map { tb ->
                ImmutableTryBlock(tb.startCodeAddress + shift, tb.codeUnitCount,
                    tb.exceptionHandlers.map { ImmutableExceptionHandler(it.exceptionType, it.handlerCodeAddress + shift) })
            }
            val nm = ImmutableMethod(clinit.definingClass, clinit.name, clinit.parameters, clinit.returnType,
                clinit.accessFlags, clinit.annotations, clinit.hiddenApiRestrictions,
                ImmutableMethodImplementation(r + 1, instrs, tries, emptyList()))
            directs[directs.indexOf(clinit)] = nm
        }
        return ImmutableClassDef(cls.type, cls.accessFlags, cls.superclass, cls.interfaces, cls.sourceFile,
            cls.annotations, cls.fields, directs + cls.virtualMethods)
    }

    private fun injectIntoDex(dex: DexFile, targetType: String): DexFile? {
        var hit = false
        val classes = dex.classes.map { if (it.type == targetType) { hit = true; injectLoader(it) } else it }
        return if (hit) ImmutableDexFile(Opcodes.forApi(34), classes) else null
    }

    // --- Orquestación: inyectar, reconstruir el ZIP y firmar ---

    fun patch(apk: File, targetType: String, abi: String, gadgetSo: File, out: File, minSdk: Int, work: File): Result {
        val log = mutableListOf<String>()
        val container = DexFileFactory.loadDexContainer(apk, Opcodes.forApi(34))
        var dexEntry: String? = null; var newDex: DexFile? = null
        for (name in container.dexEntryNames) {
            val d = container.getEntry(name)?.dexFile ?: continue
            val nd = injectIntoDex(d, targetType)
            if (nd != null) { dexEntry = name; newDex = nd; log += "Inyectado en $name"; break }
        }
        if (newDex == null) return Result(false, null, targetType, log + "No se encontró $targetType en el APK")
        work.mkdirs()
        val tmpDex = File(work, "patched.dex"); DexFileFactory.writeDexFile(tmpDex.path, newDex)
        val unsigned = File(work, "unsigned.apk")
        buildZip(apk, dexEntry!!, tmpDex, abi, gadgetSo, unsigned)
        sign(unsigned, out, minSdk)
        unsigned.delete(); tmpDex.delete()
        log += "Firmado: ${out.name} (${out.length() / 1024} KB)"
        return Result(true, out, targetType, log)
    }

    private fun buildZip(src: File, dexEntry: String, dex: File, abi: String, gadgetSo: File, out: File) {
        val soPath = "lib/$abi/libgadget.so"
        ZipFile(src).use { zf ->
            ZipOutputStream(out.outputStream().buffered()).use { zos ->
                val en = zf.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement(); val n = e.name
                    val sig = n.startsWith("META-INF/") && (n.endsWith(".SF") || n.endsWith(".RSA") ||
                        n.endsWith(".DSA") || n.endsWith(".EC") || n == "META-INF/MANIFEST.MF")
                    if (sig || n == dexEntry || n == soPath || e.isDirectory) continue
                    val ne = ZipEntry(n)
                    if (e.method == ZipEntry.STORED) { ne.method = ZipEntry.STORED; ne.size = e.size; ne.compressedSize = e.size; ne.crc = e.crc }
                    else ne.method = ZipEntry.DEFLATED
                    zos.putNextEntry(ne); zf.getInputStream(e).use { it.copyTo(zos) }; zos.closeEntry()
                }
                zos.putNextEntry(ZipEntry(dexEntry).apply { method = ZipEntry.DEFLATED })
                dex.inputStream().use { it.copyTo(zos) }; zos.closeEntry()
                val so = gadgetSo.readBytes(); val crc = CRC32().apply { update(so) }
                zos.putNextEntry(ZipEntry(soPath).apply { method = ZipEntry.STORED; size = so.size.toLong(); compressedSize = so.size.toLong(); this.crc = crc.value })
                zos.write(so); zos.closeEntry()
            }
        }
    }

    private fun sign(unsigned: File, signed: File, minSdk: Int) {
        val (key, cert) = signingKey()
        val cfg = ApkSigner.SignerConfig.Builder("FrTune", key, listOf(cert)).build()
        if (signed.exists()) signed.delete()
        ApkSigner.Builder(listOf(cfg))
            .setInputApk(unsigned).setOutputApk(signed)
            .setV1SigningEnabled(true).setV2SigningEnabled(true).setV3SigningEnabled(true)
            .setMinSdkVersion(minSdk.coerceIn(21, 34))
            .setAlignmentPreserved(false)
            .build().sign()
    }

    @Synchronized private fun signingKey(): Pair<PrivateKey, X509Certificate> {
        val dir = homeDir ?: File(System.getProperty("java.io.tmpdir")); dir.mkdirs()
        val p12 = File(dir, "frtune-apk-sign.p12")
        if (p12.exists()) runCatching {
            val ks = KeyStore.getInstance("PKCS12"); p12.inputStream().use { ks.load(it, PASS.toCharArray()) }
            return (ks.getKey("sign", PASS.toCharArray()) as PrivateKey) to (ks.getCertificate("sign") as X509Certificate)
        }
        val kp: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, rnd) }.generateKeyPair()
        val name = X500Name("CN=FrTune APK Signer,O=FrTune")
        val now = System.currentTimeMillis()
        val b = JcaX509v3CertificateBuilder(name, BigInteger.valueOf(now), Date(now - 86_400_000L),
            Date(now + 10950L * 86_400_000L), name, kp.public)
        val cert = JcaX509CertificateConverter().getCertificate(b.build(JcaContentSignerBuilder("SHA256WithRSA").build(kp.private)))
        val ks = KeyStore.getInstance("PKCS12"); ks.load(null, null)
        ks.setKeyEntry("sign", kp.private, PASS.toCharArray(), arrayOf(cert))
        p12.outputStream().use { ks.store(it, PASS.toCharArray()) }
        return kp.private to cert
    }

    // --- frida-gadget: URL oficial de GitHub y descarga con descompresión XZ ---

    fun abiArch(abi: String): String = when (abi) {
        "arm64-v8a" -> "arm64"; "armeabi-v7a" -> "arm"; "x86_64" -> "x86_64"; "x86" -> "x86"; else -> "arm64"
    }

    fun gadgetUrl(version: String, abi: String): String =
        "https://github.com/frida/frida/releases/download/$version/frida-gadget-$version-android-${abiArch(abi)}.so.xz"

    /** Descarga el gadget de las releases oficiales de Frida (github) y lo descomprime. */
    fun downloadGadget(version: String, abi: String, dest: File): File {
        dest.parentFile?.mkdirs()
        var url = gadgetUrl(version, abi)
        var conn = URL(url).openConnection() as HttpURLConnection
        var redirects = 0
        while (redirects++ < 5) {
            conn.instanceFollowRedirects = false; conn.connectTimeout = 30000; conn.readTimeout = 60000
            val code = conn.responseCode
            if (code in 300..399) { url = conn.getHeaderField("Location"); conn.disconnect(); conn = URL(url).openConnection() as HttpURLConnection; continue }
            if (code != 200) { conn.disconnect(); throw java.io.IOException("Descarga falló: HTTP $code para ${abiArch(abi)}") }
            break
        }
        conn.inputStream.use { raw -> XZInputStream(raw).use { xz -> dest.outputStream().use { xz.copyTo(it) } } }
        conn.disconnect()
        return dest
    }
}
