package com.frtune.toolkit.web

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.frtune.toolkit.ui.*
import org.json.JSONObject

/**
 * Herramientas de desarrollo web: un navegador con consola (y evaluación de JS), registro de red,
 * código fuente del DOM e inspección de elementos, al estilo de las DevTools de Chrome.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun DevToolsScreen() {
    val c = LocalContext(); val job = rememberJob()
    val main = remember { Handler(Looper.getMainLooper()) }
    var tab by remember { mutableIntStateOf(0) }
    var address by remember { mutableStateOf("https://") }
    var current by remember { mutableStateOf("") }
    var progress by remember { mutableIntStateOf(0) }
    var inspecting by remember { mutableStateOf(false) }
    val console = remember { mutableStateListOf<String>() }
    val net = remember { mutableStateListOf<String>() }
    var source by remember { mutableStateOf("") }
    var element by remember { mutableStateOf("") }

    fun log(list: MutableList<String>, s: String, cap: Int = 600) = main.post { list.add(s); while (list.size > cap) list.removeAt(0) }

    val bridge = remember {
        object {
            @JavascriptInterface fun net(json: String) {
                val o = runCatching { JSONObject(json) }.getOrNull() ?: return
                val st = o.optInt("st"); val sz = o.optInt("s")
                log(net, "${o.optString("t", "req").padEnd(8).take(8)} ${if (st > 0) st else "—"}  ${if (sz > 0) human(sz) else "—"}  ${o.optInt("d")}ms  ${o.optString("u")}")
            }
            @JavascriptInterface fun element(info: String) = main.post { element = info; inspecting = false }
        }
    }

    val web = remember {
        WebView(c).apply {
            setBackgroundColor(android.graphics.Color.WHITE)
            setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.userAgentString = settings.userAgentString?.replace("; wv", "")
            @Suppress("DEPRECATION")
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            WebView.setWebContentsDebuggingEnabled(true)
            addJavascriptInterface(bridge, "FrTuneDev")
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) { progress = newProgress }
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    val lvl = when (m.messageLevel()) { ConsoleMessage.MessageLevel.ERROR -> "✖"; ConsoleMessage.MessageLevel.WARNING -> "⚠"; else -> "·" }
                    log(console, "$lvl ${m.message()}  (${m.sourceId().substringAfterLast('/')}:${m.lineNumber()})")
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    current = url ?: ""; address = url ?: address; net.clear(); url?.let { log(net, "doc      —     —  0ms  $it") }
                }
                override fun onPageFinished(view: WebView?, url: String?) { current = url ?: ""; view?.evaluateJavascript(OBSERVE, null) }
            }
        }
    }
    DisposableEffect(Unit) { onDispose { web.destroy() } }
    // Carga una página de inicio para que la vista no quede en negro al abrir.
    LaunchedEffect(Unit) { if (current.isEmpty()) web.loadDataWithBaseURL("https://frtune.local/", START, "text/html", "utf-8", null) }

    fun open() {
        var u = address.trim()
        if (u.isBlank()) return
        if (!u.contains("://")) u = if (u.contains('.') && !u.contains(' ')) "https://$u" else "https://www.google.com/search?q=" + java.net.URLEncoder.encode(u, "UTF-8")
        source = ""; element = ""; web.loadUrl(u)
    }
    fun eval(expr: String) { log(console, "» $expr"); web.evaluateJavascript(expr) { r -> log(console, unquote(r)) } }
    fun viewSource() = web.evaluateJavascript("document.documentElement.outerHTML") { r -> source = unquote(r) }
    fun inspect() { inspecting = true; element = "Toca un elemento en la página…"; web.evaluateJavascript(INSPECT, null) }

    Screen("DevTools web", actions = {
        IconButton({ if (web.canGoBack()) web.goBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás") }
        IconButton({ web.reload() }) { Icon(Icons.Default.Refresh, "Recargar") }
    }) {
        Row(Modifier.padding(12.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(address, { address = it }, "URL o búsqueda", Modifier.weight(1f))
            TextButton({ open() }) { Text("Ir") }
        }
        if (progress in 1..99) LinearProgressIndicator(progress / 100f, Modifier.fillMaxWidth())
        Tabs(listOf("Navegador", "Consola", "Red", "Fuente"), tab) { tab = it; if (it == 3 && source.isEmpty()) viewSource() }
        when (tab) {
            0 -> Box(Modifier.weight(1f).fillMaxWidth()) { AndroidView({ web }, Modifier.fillMaxSize()) }
            1 -> Column(Modifier.weight(1f)) {
                SelectionContainer(Modifier.weight(1f)) { LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) { items(console.size) { Mono(console[it]) } } }
                var js by remember { mutableStateOf("") }
                Row(Modifier.padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Field(js, { js = it }, "Evaluar JavaScript", Modifier.weight(1f))
                    TextButton({ if (js.isNotBlank()) { eval(js); js = "" } }) { Text("Eval") }
                }
            }
            2 -> if (net.isEmpty()) Empty("Sin peticiones", "Carga una página para ver sus recursos de red.")
            else SelectionContainer(Modifier.weight(1f)) { LazyColumn(Modifier.fillMaxSize().padding(16.dp)) { items(net.size) { Mono(net[it]) } } }
            3 -> Scrolling {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ viewSource() }) { Text("Ver fuente (DOM)") }
                    OutlinedButton({ inspect() }, enabled = !inspecting) { Text(if (inspecting) "Tocando…" else "Inspeccionar") }
                }
                if (element.isNotEmpty()) Panel("Elemento") { Mono(element) }
                if (source.isNotEmpty()) Panel("HTML (${source.length} car.)") { Mono(source.take(200_000)) }
            }
        }
    }
}

private fun human(b: Int) = if (b < 1024) "${b}B" else if (b < 1048576) "${b / 1024}K" else "%.1fM".format(b / 1048576f)

/** Convierte el literal JSON que devuelve evaluateJavascript en texto plano. */
private fun unquote(r: String?): String {
    if (r == null || r == "null") return ""
    return if (r.length >= 2 && r.startsWith("\"") && r.endsWith("\""))
        r.substring(1, r.length - 1).replace("\\n", "\n").replace("\\t", "\t").replace("\\\"", "\"").replace("\\\\", "\\").replace("\\u003C", "<").replace("\\u003E", ">").replace("\\u0026", "&")
    else r
}

private const val START = """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;height:100%;background:#fff;color:#222;font:16px system-ui,sans-serif}
.wrap{min-height:100%;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:12px;padding:24px;text-align:center}
h1{margin:0;font-size:20px;color:#b23b00}p{margin:0;max-width:34ch;color:#555}</style></head>
<body><div class="wrap"><h1>DevTools web</h1>
<p>Escribe una URL o una búsqueda arriba y pulsa «Ir».</p>
<p>Luego usa las pestañas Consola, Red y Fuente para inspeccionar la página.</p></div></body></html>"""

private const val OBSERVE = """(function(){try{if(window.__frtNet)return;window.__frtNet=1;
new PerformanceObserver(function(l){l.getEntries().forEach(function(e){if(e.entryType==='resource'){
FrTuneDev.net(JSON.stringify({u:e.name,t:e.initiatorType,d:Math.round(e.duration),s:e.transferSize||0,st:e.responseStatus||0}))}})}).observe({type:'resource',buffered:true})}catch(x){}})();"""

private const val INSPECT = """(function(){function d(el){if(!el)return'';var s=el.tagName.toLowerCase();if(el.id)s+='#'+el.id;if(el.className&&typeof el.className==='string')s+='.'+el.className.trim().split(/\s+/).join('.');var h=el.outerHTML||'';if(h.length>4000)h=h.slice(0,4000)+'…';return s+'\n\n'+h}
function h(ev){ev.preventDefault();ev.stopPropagation();var el=ev.target;document.removeEventListener('click',h,true);if(window.__frtOld)window.__frtOld.style.outline=window.__frtOldO;FrTuneDev.element(d(el));}
document.addEventListener('click',h,true);})();"""
