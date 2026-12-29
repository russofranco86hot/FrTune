package com.frtune.toolkit.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun Graph(values: List<Float>, color: Color, min: Float? = null, max: Float? = null, height: Dp = 96.dp) = Canvas(Modifier.fillMaxWidth().height(height)) {
    val lo = min ?: minOf(0f, values.minOrNull() ?: 0f)
    val hi = (max ?: maxOf(0f, values.maxOrNull() ?: 1f)).coerceAtLeast(lo + 1e-3f)
    fun y(v: Float) = size.height - (v - lo) / (hi - lo) * size.height
    drawLine(Color.White.copy(alpha = .12f), Offset(0f, y(maxOf(0f, lo))), Offset(size.width, y(maxOf(0f, lo))))
    if (values.size < 2) return@Canvas
    val p = Path()
    values.forEachIndexed { i, v -> val x = i * size.width / (values.size - 1); if (i == 0) p.moveTo(x, y(v)) else p.lineTo(x, y(v)) }
    drawPath(p, color, style = Stroke(2.dp.toPx()))
}
