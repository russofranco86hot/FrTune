package com.frtune.toolkit.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Ink = Color(0xFF0B070D)
val Ember = Color(0xFF181019)
val EmberHigh = Color(0xFF251822)
val Fire = Color(0xFFFF6A1A)
val Hot = Color(0xFFFF3D77)
val Amber = Color(0xFFFFC53D)
val Ash = Color(0xFFB3A2A6)
val Bone = Color(0xFFF7EEEA)
val Good = Color(0xFF63D68B)
val Bad = Color(0xFFFF6B6B)
val FlameBrush = Brush.horizontalGradient(listOf(Amber, Fire, Hot))

private val scheme = darkColorScheme(
    primary = Fire, onPrimary = Color(0xFF1D0900), primaryContainer = Color(0xFF4A1C06), onPrimaryContainer = Color(0xFFFFD9C6),
    secondary = Amber, onSecondary = Color(0xFF241900), secondaryContainer = Color(0xFF3B2418), onSecondaryContainer = Color(0xFFFFE0C9),
    tertiary = Hot, onTertiary = Color(0xFF2B0010),
    background = Ink, onBackground = Bone, surface = Ink, onSurface = Bone,
    surfaceVariant = EmberHigh, onSurfaceVariant = Ash,
    surfaceContainerLowest = Ink, surfaceContainerLow = Ember, surfaceContainer = Ember, surfaceContainerHigh = EmberHigh, surfaceContainerHighest = Color(0xFF30202B),
    outline = Color(0xFF6B555E), outlineVariant = Color(0xFF3A2832), error = Bad, onError = Color(0xFF2B0000),
)

private val type = Typography().run {
    copy(
        headlineMedium = TextStyle(fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic, fontSize = 34.sp, lineHeight = 38.sp),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 20.sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun FrTuneTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = scheme, typography = type,
    shapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp)),
    content = content,
)
