package com.frtune.toolkit

import com.frtune.toolkit.apk.ApkInspect
import com.frtune.toolkit.apk.ApkJadx
import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableDexFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** El inspector carga los .dex del APK y los desensambla a smali (dexlib2 + baksmali), sin dispositivo. */
class ApkInspectTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun fakeApk(): String {
        val cls = ImmutableClassDef("Lcom/test/Foo;", AccessFlags.PUBLIC.value, "Ljava/lang/Object;", null, null, null, null, null)
        val dexFile = ImmutableDexFile(Opcodes.forApi(34), listOf(cls))
        val dex = tmp.newFile("classes.dex")
        DexFileFactory.writeDexFile(dex.absolutePath, dexFile)
        val apk = tmp.newFile("fake.apk")
        ZipOutputStream(apk.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("classes.dex")); dex.inputStream().use { it.copyTo(z) }; z.closeEntry()
            z.putNextEntry(ZipEntry("AndroidManifest.xml")); z.write(byteArrayOf(1, 2, 3)); z.closeEntry()
        }
        return apk.absolutePath
    }

    @Test fun listsClasses() {
        assertTrue(ApkInspect.classes(fakeApk()).contains("com.test.Foo"))
    }

    @Test fun disassemblesToSmali() {
        val s = ApkInspect.smali(fakeApk(), "com.test.Foo")
        assertTrue("smali: $s", s.contains(".class") && s.contains("Lcom/test/Foo;"))
    }

    @Test fun listsEntries() {
        val e = ApkInspect.entries(fakeApk()).map { it.first }
        assertTrue(e.contains("classes.dex") && e.contains("AndroidManifest.xml"))
    }

    @Test fun typeConversion() {
        assertEquals("com.foo.Bar", ApkInspect.typeToJava("Lcom/foo/Bar;"))
    }

    @Test fun decompilesToJava() {
        val apk = fakeApk()
        try {
            val s = ApkJadx.java(apk, "com.test.Foo")
            assertTrue("java: $s", s.contains("class Foo"))
        } finally { ApkJadx.close() }
    }
}
