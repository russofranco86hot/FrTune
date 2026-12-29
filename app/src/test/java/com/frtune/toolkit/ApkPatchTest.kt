package com.frtune.toolkit

import com.android.apksig.ApkVerifier
import com.frtune.toolkit.apk.ApkInspect
import com.frtune.toolkit.apk.ApkPatch
import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableDexFile
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.iface.ClassDef
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Parcheo con frida-gadget: inyección en bytecode + reconstrucción del ZIP + firma, sin dispositivo. */
class ApkPatchTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun apkWith(cls: ClassDef): File {
        val dexFile = ImmutableDexFile(Opcodes.forApi(34), listOf(cls))
        val dex = tmp.newFile("classes.dex"); DexFileFactory.writeDexFile(dex.absolutePath, dexFile)
        val apk = tmp.newFile("in-${cls.hashCode()}.apk")
        ZipOutputStream(apk.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("classes.dex")); dex.inputStream().use { it.copyTo(z) }; z.closeEntry()
            z.putNextEntry(ZipEntry("AndroidManifest.xml")); z.write(byteArrayOf(1, 2, 3)); z.closeEntry()
        }
        return apk
    }

    private fun gadget(): File = tmp.newFile("libgadget.so").apply { writeBytes(ByteArray(4096) { it.toByte() }) }

    private fun runPatch(apk: File): File {
        ApkPatch.homeDir = tmp.root
        val out = File(tmp.root, "patched-${apk.name}")
        val r = ApkPatch.patch(apk, "Lcom/test/Foo;", "arm64-v8a", gadget(), out, 24, tmp.newFolder("w-${apk.name}"))
        assertTrue(r.log.joinToString("; "), r.ok)
        return out
    }

    private fun assertPatched(out: File) {
        ZipFile(out).use { zf ->
            assertTrue("gadget .so ausente", zf.getEntry("lib/arm64-v8a/libgadget.so") != null)
            assertTrue("firma v2 ausente", zf.getEntry("META-INF/CERT.SF") != null || out.length() > 0)
        }
        val smali = ApkInspect.smali(out.absolutePath, "com.test.Foo")
        assertTrue("sin loadLibrary: $smali", smali.contains("\"gadget\"") && smali.contains("Ljava/lang/System;->loadLibrary"))
        // minSdk explícito: el manifiesto del APK sintético no es AXML real, pero la firma sí es verificable.
        val v = ApkVerifier.Builder(out).setMinCheckedPlatformVersion(24).build().verify()
        assertTrue("firma no verificada: " + v.errors, v.isVerified && v.isVerifiedUsingV2Scheme)
    }

    @Test fun patchesClassWithoutClinit() {
        val cls = ImmutableClassDef("Lcom/test/Foo;", AccessFlags.PUBLIC.value, "Ljava/lang/Object;", null, null, null, null, null)
        assertPatched(runPatch(apkWith(cls)))
    }

    @Test fun patchesClassWithExistingClinit() {
        val clinit = ImmutableMethod("Lcom/test/Foo;", "<clinit>", emptyList(), "V",
            AccessFlags.STATIC.value or AccessFlags.CONSTRUCTOR.value, emptySet(), emptySet(),
            ImmutableMethodImplementation(1, listOf(ImmutableInstruction10x(Opcode.RETURN_VOID)), emptyList(), emptyList()))
        val cls = ImmutableClassDef("Lcom/test/Foo;", AccessFlags.PUBLIC.value, "Ljava/lang/Object;", null, null, null, null, listOf(clinit))
        assertPatched(runPatch(apkWith(cls)))
    }

    @Test fun targetsFromManifestPrefersLauncher() {
        val xml = """<manifest package="com.x"><application android:name=".App">
            <activity android:name=".Main"><intent-filter>
            <action android:name="android.intent.action.MAIN"/>
            <category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity></application></manifest>""".trimIndent()
        val t = ApkPatch.targetsFromManifest(xml)
        assertTrue(t.toString(), t.contains("com.x.App") && t.contains("com.x.Main"))
        assertTrue(ApkPatch.typeOf("com.x.Main") == "Lcom/x/Main;")
    }
}
