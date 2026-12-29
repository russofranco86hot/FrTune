package com.frtune.toolkit

import com.frtune.toolkit.priv.adbToShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** La consola ADB acepta órdenes pegadas de un tutorial de PC y las convierte a shell del dispositivo. */
class AdbParseTest {
    private fun cmd(s: String) = adbToShell(s).first
    private fun note(s: String) = adbToShell(s).second

    @Test fun stripsShellPrefix() {
        assertEquals("pm grant com.frtune.toolkit android.permission.READ_LOGS",
            cmd("adb shell pm grant com.frtune.toolkit android.permission.READ_LOGS"))
    }

    @Test fun stripsSerialFlag() {
        assertEquals("getprop ro.product.model", cmd("adb -s 192.168.1.5:5555 shell getprop ro.product.model"))
        assertEquals("id", cmd("adb -d shell id"))
    }

    @Test fun mapsInstallAndUninstall() {
        assertEquals("pm install -r /sdcard/app.apk", cmd("adb install -r /sdcard/app.apk"))
        assertNotNull(note("adb install -r /sdcard/app.apk"))
        assertEquals("pm uninstall com.foo", cmd("adb uninstall com.foo"))
    }

    @Test fun pushPullWarns() { assertNotNull(note("adb push a b")) }

    @Test fun plainCommandUnchanged() {
        assertEquals("pm list packages -3", cmd("pm list packages -3"))
        assertNull(note("pm list packages -3"))
    }

    @Test fun bareAdbSubcommandRunsAsShell() {
        assertEquals("logcat -d", cmd("adb logcat -d"))
        assertEquals("reboot", cmd("adb reboot"))
    }
}
