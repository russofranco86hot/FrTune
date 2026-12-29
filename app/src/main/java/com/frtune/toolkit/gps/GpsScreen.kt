package com.frtune.toolkit.gps

import android.content.Intent
import android.location.Geocoder
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.frtune.toolkit.App
import com.frtune.toolkit.ui.*
import org.json.JSONArray
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.util.Locale

private class Place(val name: String, val g: Geo)
private object Places {
    fun load(key: String): List<Place> { val a = JSONArray(App.prefs.getString(key, "[]")); return List(a.length()) { a.getJSONArray(it).let { r -> Place(r.getString(0), Geo(r.getDouble(1), r.getDouble(2))) } } }
    fun save(key: String, l: List<Place>) = App.prefs.edit().putString(key, JSONArray(l.map { JSONArray(listOf(it.name, it.g.lat, it.g.lon)) }).toString()).apply()
}

private fun Geo.text() = String.format(Locale.US, "%.6f, %.6f", lat, lon)
fun parseGeo(s: String): Geo? {
    val m = Regex("""^\s*(-?\d{1,2}(?:\.\d+)?)\s*[,; ]\s*(-?\d{1,3}(?:\.\d+)?)\s*$""").find(s) ?: return null
    val g = Geo(m.groupValues[1].toDouble(), m.groupValues[2].toDouble())
    return g.takeIf { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }
}

@Composable
fun GpsScreen() {
    val c = LocalContext(); val job = rememberJob()
    val current by Mock.current.collectAsStateWithLifecycle()
    var sel by remember { mutableStateOf(Places.load("gps.hist").firstOrNull()?.g ?: Geo(40.4168, -3.7038)) }
    val route = remember { mutableStateListOf<Geo>().apply { addAll(Mock.route) } }
    var routeMode by remember { mutableStateOf(false) }
    var q by remember { mutableStateOf("") }
    var favs by remember { mutableStateOf(Places.load("gps.fav")) }
    var hist by remember { mutableStateOf(Places.load("gps.hist")) }
    var sheet by remember { mutableStateOf("") }
    val dev by onResumeValue { runCatching { Settings.Global.getInt(c.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1 }.getOrDefault(true) }
    // Se re-comprueba cada vez que la pantalla vuelve al frente (p. ej. al regresar de ajustes).
    val authorized by onResumeValue { Mock.authorized(c) }
    val openDev = { c.open(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); c.toast("Baja hasta «Seleccionar aplicación de ubicación de prueba» y elige FrTune") }

    val map = remember {
        MapView(c).apply {
            setTileSource(TileSourceFactory.MAPNIK); setMultiTouchControls(true); minZoomLevel = 3.0
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(14.0); controller.setCenter(GeoPoint(sel.lat, sel.lon))
        }
    }
    DisposableEffect(Unit) { map.onResume(); onDispose { map.onPause(); map.onDetach() } }
    fun goTo(g: Geo) { sel = g; map.controller.animateTo(GeoPoint(g.lat, g.lon)) }

    // Botón «mi ubicación real»: centra el mapa donde está de verdad el teléfono.
    val lm = remember { c.getSystemService(android.location.LocationManager::class.java) }
    fun locateNow() {
        val providers = buildList {
            add(android.location.LocationManager.GPS_PROVIDER); add(android.location.LocationManager.NETWORK_PROVIDER)
            if (android.os.Build.VERSION.SDK_INT >= 31) add(android.location.LocationManager.FUSED_PROVIDER)
        }
        val loc = try { providers.firstNotNullOfOrNull { lm?.getLastKnownLocation(it) } } catch (e: SecurityException) { null }
        if (loc != null) goTo(Geo(loc.latitude, loc.longitude)) else c.toast("Activa el GPS y espera a tener señal")
    }
    val askLoc = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) locateNow() else c.toast("Hace falta el permiso de ubicación") }
    val locate = {
        if (c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) locateNow()
        else askLoc.launch(android.Manifest.permission.ACCESS_FINE_LOCATION)
    }

    val start = {
        try {
            if (routeMode && route.size > 1) { Mock.route = route.toList(); MockService.start(c, route[0].lat, route[0].lon, true) }
            else {
                if (Mock.joystick && !Settings.canDrawOverlays(c)) c.open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${c.packageName}")))
                MockService.start(c, sel.lat, sel.lon)
                hist = (listOf(Place(sel.text(), sel)) + hist.filter { it.name != sel.text() }).take(30); Places.save("gps.hist", hist)
            }
        } catch (e: Exception) { c.toast(errText(e)) }
    }

    if (sheet == "opts") Options { sheet = "" ; if (current != null) start() }
    if (sheet == "fav") PromptDialog("Guardar lugar", "Nombre", confirm = "Guardar", onDismiss = { sheet = "" }) { n -> favs = favs + Place(n.ifBlank { sel.text() }, sel); Places.save("gps.fav", favs) }
    if (sheet == "places") AlertDialog({ sheet = "" }, title = { Text("Lugares") }, confirmButton = { TextButton({ sheet = "" }) { Text("Cerrar") } }, text = {
        androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 420.dp)) {
            item { Text("Favoritos", color = Amber) }
            if (favs.isEmpty()) item { Text("Guarda un punto con el icono de estrella.", color = Ash) }
            items(favs.size) { i -> Item(favs[i].name, favs[i].g.text(), trailing = { IconButton({ favs = favs - favs[i]; Places.save("gps.fav", favs) }) { Icon(Icons.Default.Delete, "Eliminar") } }) { goTo(favs[i].g); sheet = "" } }
            item { Text("Recientes", color = Amber) }
            items(hist.size) { i -> Item(hist[i].name) { goTo(hist[i].g); sheet = "" } }
        }
    })

    Screen("Ubicación simulada", actions = {
        IconButton({ sheet = "fav" }) { Icon(Icons.Default.StarBorder, "Guardar lugar") }
        IconButton({ sheet = "places" }) { Icon(Icons.Default.Bookmarks, "Lugares") }
        IconButton({ sheet = "opts" }) { Icon(Icons.Default.Tune, "Opciones") }
    }) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(q, { q = it }, "Lugar o coordenadas", Modifier.weight(1f))
            IconButton({
                val g = parseGeo(q)
                if (g != null) goTo(g) else job.run("Buscando…") {
                    @Suppress("DEPRECATION") val r = io { Geocoder(c).getFromLocationName(q, 1) }?.firstOrNull()
                    if (r == null) c.toast("No se encontró ese lugar") else goTo(Geo(r.latitude, r.longitude))
                }
            }, enabled = q.isNotBlank()) { Icon(Icons.Default.Search, "Buscar") }
        }
        Chips(listOf(false, true), routeMode, { if (it) "Ruta" else "Punto fijo" }, Modifier.padding(16.dp, 4.dp)) { routeMode = it }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        AndroidView({ map }, Modifier.matchParentSize().clipToBounds()) { m ->
            m.overlays.clear()
            m.overlays += MapEventsOverlay(object : MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: GeoPoint): Boolean { val g = Geo(p.latitude, p.longitude); if (routeMode) route += g else sel = g; return true }
                override fun longPressHelper(p: GeoPoint) = false
            })
            fun pin(g: Geo, t: String) = Marker(m).apply { position = GeoPoint(g.lat, g.lon); title = t; setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM); m.overlays += this }
            if (routeMode) {
                if (route.isNotEmpty()) m.overlays += Polyline(m).apply { setPoints(route.map { GeoPoint(it.lat, it.lon) }); outlinePaint.color = Hot.toArgb(); outlinePaint.strokeWidth = 9f }
                route.firstOrNull()?.let { pin(it, "Inicio") }; if (route.size > 1) pin(route.last(), "Fin")
            } else pin(sel, sel.text())
            current?.let { pin(it, "Posición simulada") }
            m.invalidate()
        }
            SmallFloatingActionButton({ locate() }, Modifier.align(Alignment.BottomEnd).padding(12.dp)) { Icon(Icons.Default.MyLocation, "Mi ubicación real") }
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!dev) Item("Activa las opciones de desarrollador", "Ajustes › Información del teléfono › toca 7 veces «Número de compilación»", Icons.Default.Info) { c.open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) }
            else if (!authorized) Item("Autoriza FrTune como ubicación de prueba", "Opciones de desarrollador › «Seleccionar aplicación de ubicación de prueba» › FrTune", Icons.Default.Info) { openDev() }
            if (routeMode) Row(verticalAlignment = Alignment.CenterVertically) {
                val km = route.zipWithNext { a, b -> GeoMath.distance(a, b) }.sum() / 1000
                Text(if (route.isEmpty()) "Toca el mapa para trazar la ruta" else "%d puntos · %.2f km · %.0f min a %.0f km/h".format(route.size, km, km / Mock.speed * 60, Mock.speed), Modifier.weight(1f), color = Ash)
                IconButton({ route.removeLastOrNull() }, enabled = route.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.Undo, "Deshacer punto") }
                IconButton({ route.clear() }, enabled = route.isNotEmpty()) { Icon(Icons.Default.Delete, "Borrar ruta") }
            } else Text(sel.text(), color = Ash)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ if (!authorized) openDev() else start() }, Modifier.weight(1f), enabled = !routeMode || route.size > 1) { Text(if (current == null) "Iniciar" else "Aplicar") }
                if (current != null) OutlinedButton({ MockService.stop(c) }, Modifier.weight(1f)) { Text("Detener") }
                else if (!authorized) OutlinedButton({ openDev() }, Modifier.weight(1f)) { Text("Autorizar app") }
            }
            Text("© OpenStreetMap", color = Ash, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun Options(onDone: () -> Unit) {
    var alt by remember { mutableFloatStateOf(Mock.altitude) }; var acc by remember { mutableFloatStateOf(Mock.accuracy) }; var sp by remember { mutableFloatStateOf(Mock.speed) }
    var jit by remember { mutableFloatStateOf(Mock.jitter) }; var loop by remember { mutableStateOf(Mock.loop) }; var joy by remember { mutableStateOf(Mock.joystick) }
    FormDialog("Opciones", "Guardar", onDone, onConfirm = { Mock.altitude = alt; Mock.accuracy = acc; Mock.speed = sp; Mock.jitter = jit; Mock.loop = loop; Mock.joystick = joy; onDone() }) {
        SliderRow("Velocidad", sp, 1f..200f, "%.0f km/h".format(sp)) { sp = it }
        SliderRow("Altitud", alt, 0f..4000f, "%.0f m".format(alt)) { alt = it }
        SliderRow("Precisión", acc, 1f..100f, "%.0f m".format(acc)) { acc = it }
        SliderRow("Variación aleatoria", jit, 0f..50f, "%.0f m".format(jit)) { jit = it }
        SwitchRow("Repetir la ruta", loop) { loop = it }
        SwitchRow("Mando flotante", joy, "Mueve la posición sin salir de otra app") { joy = it }
    }
}
