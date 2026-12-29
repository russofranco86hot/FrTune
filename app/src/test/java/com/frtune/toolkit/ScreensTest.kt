package com.frtune.toolkit

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.frtune.toolkit.ui.FrTuneTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** Cada pantalla debe componerse sin permisos, sin root y sin NFC. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest(private val route: String) {
    @get:Rule val rule = createComposeRule()

    @Test fun opens() {
        rule.mainClock.autoAdvance = false
        rule.setContent { FrTuneTheme { Root(route) } }
        rule.mainClock.advanceTimeBy(1500)
        rule.onRoot().assertExists()
    }

    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun routes() = listOf("home", "capture", "conn/1", "usage/0", "usage/1", "usage/2", "nfc", "gps", "pdf", "qr", "monitor", "device", "process", "net", "terminal", "log", "tweaks", "priv", "adb", "web", "apkx", "pentest", "frida", "pair", "adbwifi", "localsh", "proot", "apps", "app/com.frtune.toolkit", "files")
    }
}
