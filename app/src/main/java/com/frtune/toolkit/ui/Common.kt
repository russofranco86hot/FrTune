package com.frtune.toolkit.ui

import android.app.AppOpsManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import androidx.navigation.NavController
import com.frtune.toolkit.App
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val LocalNav = staticCompositionLocalOf<NavController?> { null }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Screen(
    title: String, actions: @Composable RowScope.() -> Unit = {}, fab: @Composable () -> Unit = {}, bottom: @Composable () -> Unit = {},
    onBack: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit,
) {
    val nav = LocalNav.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton({ if (onBack != null) onBack() else nav?.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver") } },
                actions = actions,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Ink, scrolledContainerColor = Ink),
            )
        },
        floatingActionButton = fab, bottomBar = bottom, containerColor = Ink,
    ) { p -> Column(Modifier.padding(p).consumeWindowInsets(p).imePadding().fillMaxSize(), content = content) }
}

/** Contenido desplazable con el margen estándar. */
@Composable
fun ColumnScope.Scrolling(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
)

@Composable
fun Panel(title: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), color = Ember, shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }

@Composable
fun Item(
    title: String, subtitle: String? = null, icon: ImageVector? = null, tint: Color = Fire, modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null,
) = ListItem(
    headlineContent = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
    supportingContent = subtitle?.let { { Text(it, maxLines = 4, overflow = TextOverflow.Ellipsis) } },
    leadingContent = leading ?: icon?.let { { Icon(it, null, tint = tint) } },
    trailingContent = trailing,
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    modifier = modifier.let { if (onClick != null) it.clickable(onClick = onClick) else it },
)

@Composable
fun KeyValue(k: String, v: String) {
    val c = LocalContext()
    Row(Modifier.fillMaxWidth().clickable { c.copy(v) }.padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(k, Modifier.weight(.4f), color = Ash, style = MaterialTheme.typography.bodyMedium)
        Text(v, Modifier.weight(.6f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier.fillMaxWidth(),
    type: KeyboardType = KeyboardType.Text, lines: Int = 1, hint: String? = null,
) = OutlinedTextField(
    value, onChange, modifier, label = { Text(label) }, singleLine = lines == 1, minLines = lines,
    placeholder = hint?.let { { Text(it) } }, keyboardOptions = KeyboardOptions(keyboardType = type),
)

@Composable
fun <T> Chips(options: List<T>, selected: T?, label: (T) -> String, modifier: Modifier = Modifier, onSelect: (T) -> Unit) =
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o -> FilterChip(o == selected, { onSelect(o) }, { Text(label(o)) }) }
    }

@Composable
fun Tabs(titles: List<String>, selected: Int, onSelect: (Int) -> Unit) =
    ScrollableTabRow(selected, containerColor = Ink, edgePadding = 8.dp, divider = { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }) {
        titles.forEachIndexed { i, t -> Tab(i == selected, { onSelect(i) }, text = { Text(t) }, unselectedContentColor = Ash) }
    }

@Composable
fun SwitchRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            if (subtitle != null) Text(subtitle, color = Ash, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked, onChange)
    }

@Composable
fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, text: String, onChange: (Float) -> Unit) = Column {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(label); Text(text, color = Amber) }
    Slider(value, onChange, valueRange = range)
}

@Composable
fun Empty(title: String, text: String, action: (@Composable () -> Unit)? = null) =
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(text, color = Ash, style = MaterialTheme.typography.bodyMedium)
        action?.invoke()
    }

@Composable
fun Mono(text: String, modifier: Modifier = Modifier) = Text(text, modifier, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)

@Composable
fun Confirm(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(text) },
    confirmButton = { Button({ onDismiss(); onConfirm() }) { Text(confirm) } }, dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
)

@Composable
fun FormDialog(title: String, confirm: String, onDismiss: () -> Unit, enabled: Boolean = true, onConfirm: () -> Unit, content: @Composable ColumnScope.() -> Unit) = AlertDialog(
    onDismissRequest = onDismiss, title = { Text(title) },
    text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp), content = content) },
    confirmButton = { Button({ onConfirm() }, enabled = enabled) { Text(confirm) } }, dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
)

@Composable
fun PromptDialog(title: String, label: String, initial: String = "", confirm: String = "Aceptar", type: KeyboardType = KeyboardType.Text, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    FormDialog(title, confirm, onDismiss, onConfirm = { onDismiss(); onOk(v) }) { Field(v, { v = it }, label, type = type) }
}

@Composable
fun BusyDialog(text: String) = Dialog({}) {
    Surface(shape = MaterialTheme.shapes.large, color = EmberHigh) {
        Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) { CircularProgressIndicator(); Text(text) }
    }
}

@Composable fun LocalContext(): Context = androidx.compose.ui.platform.LocalContext.current

/** Ejecuta trabajo en segundo plano mostrando progreso y errores comprensibles. */
class Job(private val scope: CoroutineScope, private val ctx: Context) {
    var busy by mutableStateOf<String?>(null)
    fun run(text: String, block: suspend () -> Unit) {
        if (busy != null) return
        busy = text
        scope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (e: Throwable) { ctx.toast(errText(e)) } finally { busy = null }
        }
    }
}

@Composable
fun rememberJob(): Job {
    val s = rememberCoroutineScope(); val c = LocalContext()
    val j = remember { Job(s, c) }
    j.busy?.let { BusyDialog(it) }
    return j
}

suspend fun <T> io(block: suspend CoroutineScope.() -> T): T = withContext(Dispatchers.IO, block)

fun errText(e: Throwable): String = when (e) {
    is OutOfMemoryError -> "No hay memoria suficiente para esta operación"
    is SecurityException -> "Falta un permiso: ${e.message ?: ""}"
    else -> e.message?.takeIf { it.isNotBlank() } ?: "Error: ${e.javaClass.simpleName}"
}

fun Context.toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
fun Context.copy(s: String) { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("FrTune", s)); toast("Copiado") }
fun Context.open(i: Intent) = try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: ActivityNotFoundException) { toast("No hay ninguna app que pueda abrirlo") } catch (e: SecurityException) { toast("El sistema no permite abrirlo") }

fun shareDir() = File(App.ctx.cacheDir, "share").apply { mkdirs() }
fun Context.fileUri(f: File): Uri = FileProvider.getUriForFile(this, "$packageName.files", f)
fun Context.share(f: File, mime: String) = open(Intent.createChooser(
    Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, fileUri(f)).apply { clipData = ClipData.newRawUri("", fileUri(f)) }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Compartir"))

fun bytes(n: Long): String = Formatter.formatShortFileSize(App.ctx, n)
fun clock(t: Long): String = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(t))
fun dateTime(t: Long): String = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(t))
fun duration(ms: Long): String { val s = ms / 1000; return when { s >= 3600 -> "${s / 3600} h ${s % 3600 / 60} min"; s >= 60 -> "${s / 60} min ${s % 60} s"; else -> "$s s" } }

fun hasUsageAccess(c: Context): Boolean {
    val ops = c.getSystemService(AppOpsManager::class.java)
    @Suppress("DEPRECATION")
    return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName) == AppOpsManager.MODE_ALLOWED
}

/** Recalcula un valor cada vez que la pantalla vuelve a primer plano (p. ej. tras conceder un permiso). */
@Composable
fun <T> onResumeValue(read: () -> T): State<T> {
    val s = remember { mutableStateOf(read()) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { s.value = read(); onPauseOrDispose { } }
    return s
}
