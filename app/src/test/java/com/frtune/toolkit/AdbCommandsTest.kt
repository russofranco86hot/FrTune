package com.frtune.toolkit

import com.frtune.toolkit.adb.AdbCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbCommandsTest {
    @Test fun completesCommandTokenFromBuiltins() {
        val s = AdbCommands.complete("getp")
        assertTrue(s.any { it == "getprop" })
        assertTrue(s.none { !it.startsWith("getp") })
    }

    @Test fun completesCommandTokenFromDeviceBinaries() {
        val s = AdbCommands.complete("tcpd", binaries = listOf("tcpdump", "sh", "toybox"))
        assertTrue(s.contains("tcpdump"))
    }

    @Test fun historyTakesPriorityAndMostRecentFirst() {
        val s = AdbCommands.complete("pm l", history = listOf("pm list permissions", "pm list packages -d"))
        // el más reciente del historial va primero
        assertEquals("pm list packages -d", s.first())
    }

    @Test fun emptyInputOffersHistoryThenQuick() {
        val s = AdbCommands.complete("", history = listOf("whoami"))
        assertEquals("whoami", s.first())
        assertTrue(s.any { it in AdbCommands.QUICK })
    }

    @Test fun withSpaceSuggestsArgumentTemplatesNotBinaries() {
        val s = AdbCommands.complete("settings ", binaries = listOf("settingsx"))
        assertTrue(s.all { it.startsWith("settings ") })
        assertTrue(s.none { it == "settingsx" })
    }

    @Test fun parsesBinariesFromLsOutput() {
        val b = AdbCommands.parseBinaries("/system/bin:\nsh\nls\n/system/xbin/su\ntoybox  cat")
        assertTrue(b.containsAll(listOf("sh", "ls", "su", "toybox", "cat")))
        assertTrue(b.none { it.endsWith(":") })
    }
}
