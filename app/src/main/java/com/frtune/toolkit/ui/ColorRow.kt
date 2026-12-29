package com.frtune.toolkit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val SWATCHES = listOf(0xFF000000, 0xFFFFFFFF, 0xFFD32222, 0xFFFF6A1A, 0xFFFFC53D, 0xFF2E9E57, 0xFF1565C0, 0xFF6A35C9, 0xFFE0287D, 0xFF6B7280).map { it.toInt() }

@Composable
fun ColorRow(color: Int, onPick: (Int) -> Unit) {
    var custom by remember { mutableStateOf(false) }
    if (custom) {
        val h = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) } }
        var a by remember { mutableFloatStateOf(h[0]) }; var s by remember { mutableFloatStateOf(h[1]) }; var v by remember { mutableFloatStateOf(h[2]) }
        val now = android.graphics.Color.HSVToColor(floatArrayOf(a, s, v))
        FormDialog("Color", "Usar", { custom = false }, onConfirm = { custom = false; onPick(now) }) {
            Box(Modifier.fillMaxWidth().height(48.dp).clip(MaterialTheme.shapes.medium).background(Color(now)))
            SliderRow("Tono", a, 0f..360f, "%.0f°".format(a)) { a = it }; SliderRow("Saturación", s, 0f..1f, "%.0f %%".format(s * 100)) { s = it }; SliderRow("Brillo", v, 0f..1f, "%.0f %%".format(v * 100)) { v = it }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (if (color in SWATCHES) SWATCHES else listOf(color) + SWATCHES).forEach { c ->
            Box(Modifier.size(40.dp).clip(CircleShape).background(Color(c)).border(if (c == color) 3.dp else 1.dp, if (c == color) Fire else Color(0xFF6B555E), CircleShape).clickable { onPick(c) }
                .semantics { contentDescription = "Color #%06X".format(c and 0xFFFFFF) })
        }
        IconButton({ custom = true }) { Icon(Icons.Default.Palette, "Otro color") }
    }
}
