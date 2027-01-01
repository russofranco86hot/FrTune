package com.frtune.toolkit

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.frtune.toolkit.gps.GpsScreen
import com.frtune.toolkit.gps.Mock
import com.frtune.toolkit.net.CaptureScreen
import com.frtune.toolkit.net.CaptureStore
import com.frtune.toolkit.net.ConnScreen
import com.frtune.toolkit.nfc.NfcScreen
import com.frtune.toolkit.pdf.*
import com.frtune.toolkit.qr.QrScreen
import com.frtune.toolkit.tools.*
import com.frtune.toolkit.priv.AccesoScreen
import com.frtune.toolkit.priv.AdbConsoleScreen
import com.frtune.toolkit.web.DevToolsScreen
import com.frtune.toolkit.term.LocalTerminalScreen
import com.frtune.toolkit.proot.ProotScreen
import com.frtune.toolkit.apk.ApkScreen
import com.frtune.toolkit.pentest.PentestScreen
import com.frtune.toolkit.apk.FridaPatchScreen
import com.frtune.toolkit.adb.AdbPairScreen
import com.frtune.toolkit.adb.AdbWirelessScreen
import com.frtune.toolkit.ui.*
import com.frtune.toolkit.usage.UsageScreen

class MainActivity : ComponentActivity() {
    private var target by mutableStateOf<String?>(null)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val bar = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(bar, bar)
        if (state == null) handle(intent)
        setContent { FrTuneTheme { Surface(color = Ink) { Root(target) { target = null } } } }
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); handle(i) }

    private fun handle(i: Intent) {
        @Suppress("DEPRECATION")
        val pdf = when (i.action) { Intent.ACTION_VIEW -> i.data; Intent.ACTION_SEND -> i.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri; else -> null }
        // Otra app no debe poder hacernos abrir nuestros archivos internos con file://
        if (pdf?.scheme == "content") { PdfSession.incoming = pdf; target = "pdf" } else i.getStringExtra("route")?.takeIf { it in ROUTES }?.let { target = it }
    }

    // Algunos sistemas no traen selector de archivos ni de fotos: se avisa en lugar de cerrar la app.
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) = try { super.startActivityForResult(intent, requestCode, options) } catch (e: android.content.ActivityNotFoundException) { toast("Este teléfono no tiene un selector para esta acción") }

    private companion object { val ROUTES = setOf("capture", "gps", "usage/0", "usage/1", "nfc", "pdf", "qr", "monitor", "device", "process", "net", "terminal", "log", "tweaks", "apps", "files", "priv", "adb", "web", "apkx", "pentest", "frida", "pair", "adbwifi", "localsh", "proot", "hotspot", "info") }
}

@Composable
fun Root(target: String? = null, onHandled: () -> Unit = {}) {
    val nav = rememberNavController()
    CompositionLocalProvider(LocalNav provides nav) {
        NavHost(nav, "home", enterTransition = { fadeIn() }, exitTransition = { fadeOut() }) {
            composable("home") { Home() }
            composable("capture") { CaptureScreen() }
            composable("conn/{id}", listOf(navArgument("id") { type = NavType.LongType })) { ConnScreen(it.arguments!!.getLong("id")) }
            composable("usage/{tab}", listOf(navArgument("tab") { type = NavType.IntType })) { UsageScreen(it.arguments!!.getInt("tab")) }
            composable("nfc") { NfcScreen() }
            composable("gps") { GpsScreen() }
            composable("pdf") { PdfHome() }
            composable("pdf/edit") { PdfEditor() }
            composable("pdf/pages") { PdfPagesScreen() }
            composable("qr") { QrScreen() }
            composable("web") { DevToolsScreen() }
            composable("apkx") { ApkScreen() }
            composable("pentest") { PentestScreen() }
            composable("frida") { FridaPatchScreen() }
            composable("pair") { AdbPairScreen() }
            composable("adbwifi") { AdbWirelessScreen() }
            composable("localsh") { LocalTerminalScreen() }
            composable("proot") { ProotScreen() }
            composable("hotspot") { HotspotScreen() }
            composable("monitor") { MonitorScreen() }
            composable("device") { DeviceScreen() }
            composable("process") { ProcessScreen() }
            composable("net") { NetScreen() }
            composable("terminal") { TerminalScreen() }
            composable("log") { LogScreen() }
            composable("tweaks") { TweaksScreen() }
            composable("priv") { AccesoScreen() }
            composable("adb") { AdbConsoleScreen() }
            composable("apps") { AppsScreen() }
            composable("app/{pkg}") { AppDetail(it.arguments!!.getString("pkg")!!) }
            composable("files") { FilesScreen() }
            composable("info") { InfoScreen() }
        }
        LaunchedEffect(target) { if (target != null) { nav.navigate(target) { launchSingleTop = true }; onHandled() } }
    }
}

private class Entry(val title: String, val text: String, val icon: ImageVector, val route: String)
private val MAIN = listOf(
    Entry("Monitor de red", "Conexiones, HTTP, volcado y cortafuegos", Icons.Default.Lan, "capture"),
    Entry("Batería y datos", "Qué apps gastan más, por móvil y Wi‑Fi", Icons.Default.BatteryChargingFull, "usage/0"),
    Entry("Etiquetas NFC", "Leer, escribir y automatizar tareas", Icons.Default.Nfc, "nfc"),
    Entry("Ubicación simulada", "Punto fijo, rutas y mando flotante", Icons.Default.LocationOn, "gps"),
    Entry("PDF", "Editar, firmar, OCR y organizar páginas", Icons.Default.PictureAsPdf, "pdf"),
    Entry("Códigos QR", "Crear con estilo y leer", Icons.Default.QrCode2, "qr"),
    Entry("DevTools web", "Navegar, inspeccionar, consola y red", Icons.Default.Public, "web"),
    Entry("Inspector de APK", "Permisos, firma, contenido y clases (smali)", Icons.Default.Science, "apkx"),
    Entry("Pentest · Kali & Frida", "Kali rootless, Frida/Objection y unpinning", Icons.Default.Security, "pentest"),
    Entry("Parchear con Frida", "Inyecta frida-gadget en un APK y lo refirma", Icons.Default.Build, "frida"),
    Entry("Compartir internet", "Zona Wi‑Fi con modo invisible (TTL) para no delatar el tethering", Icons.Default.WifiTethering, "hotspot"),
)
private val SYSTEM = listOf(
    Entry("Monitor", "", Icons.Default.Speed, "monitor"), Entry("Aplicaciones", "", Icons.Default.Apps, "apps"), Entry("Archivos", "", Icons.Default.Folder, "files"),
    Entry("Red", "", Icons.Default.NetworkCheck, "net"), Entry("Procesos", "", Icons.Default.Memory, "process"), Entry("Terminal", "", Icons.Default.Terminal, "terminal"),
    Entry("Registro", "", Icons.AutoMirrored.Filled.Article, "log"), Entry("Dispositivo", "", Icons.Default.PhoneAndroid, "device"), Entry("Ajustes root", "", Icons.Default.Tune, "tweaks"), Entry("Acceso", "", Icons.Default.Lock, "priv"), Entry("Emparejar ADB (sin Shizuku)", "Vincula por depuración inalámbrica (Android 11+)", Icons.Default.Wifi, "pair"),
    Entry("Shell ADB inalámbrico", "Conecta y ejecuta comandos tras emparejar", Icons.Default.Terminal, "adbwifi"),
    Entry("Terminal local", "Shell del sistema dentro de FrTune, sin Termux ni root", Icons.Default.Code, "localsh"),
    Entry("Linux (proot)", "Kali/Debian rootless dentro de FrTune, sin Termux ni root", Icons.Default.DeveloperBoard, "proot"),
    Entry("Consola ADB", "", Icons.Default.Terminal, "adb"),
)

@Composable
private fun Home() {
    val c = LocalContext(); val nav = LocalNav.current
    val running by CaptureStore.running.collectAsStateWithLifecycle(); val gps by Mock.current.collectAsStateWithLifecycle()
    // Sin este permiso no se verían los avisos de captura y ubicación activas
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT >= 33 && !App.prefs.getBoolean("asked.notif", false)) { App.prefs.edit().putBoolean("asked.notif", true).apply(); ask.launch(Manifest.permission.POST_NOTIFICATIONS) } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).safeDrawingPadding().padding(bottom = 24.dp)) {
        Row(Modifier.padding(20.dp, 20.dp, 20.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
                Text("FrTune", style = MaterialTheme.typography.headlineMedium.merge(TextStyle(brush = FlameBrush)))
                Text("v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall, color = Ash, modifier = Modifier.padding(start = 6.dp, bottom = 6.dp))
            }
            IconButton({ nav?.navigate("info") }) { Icon(Icons.Default.Info, "Guía de herramientas", tint = Amber) }
            Image(painterResource(R.drawable.ic_launcher_fg), null, Modifier.size(84.dp))
        }
        if (running) Item("Captura de red activa", "Pulsa para ver las conexiones", Icons.Default.FiberManualRecord, Good) { nav?.navigate("capture") }
        if (gps != null) Item("Ubicación simulada activa", "Pulsa para cambiarla o detenerla", Icons.Default.FiberManualRecord, Good) { nav?.navigate("gps") }
        MAIN.forEach { e -> Item(e.title, e.text, e.icon, trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Ash) }) { nav?.navigate(e.route) } }
        Text("Sistema", Modifier.padding(20.dp, 20.dp, 20.dp, 8.dp), style = MaterialTheme.typography.titleMedium)
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SYSTEM.chunked(3).forEach { r -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                r.forEach { e -> Column(Modifier.weight(1f).background(Ember, MaterialTheme.shapes.medium).clickable { nav?.navigate(e.route) }.padding(8.dp, 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) { Icon(e.icon, null, tint = Amber); Text(e.title, style = MaterialTheme.typography.labelLarge, maxLines = 1) } }
            } }
        }
    }
}
