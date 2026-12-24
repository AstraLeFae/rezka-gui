package io.github.astralefae.rezka.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val Colors = darkColorScheme(
    primary = Color(0xFFFF7A59),
    onPrimary = Color(0xFF2B0B02),
    primaryContainer = Color(0xFF4A2015),
    onPrimaryContainer = Color(0xFFFFDBD0),
    secondary = Color(0xFFF2C46D),
    onSecondary = Color(0xFF2C1D00),
    secondaryContainer = Color(0xFF3A2620),
    onSecondaryContainer = Color(0xFFFFDBD0),
    background = Color(0xFF0F1014),
    onBackground = Color(0xFFECECF1),
    surface = Color(0xFF0F1014),
    onSurface = Color(0xFFECECF1),
    onSurfaceVariant = Color(0xFFA6A8B4),
    surfaceVariant = Color(0xFF23252E),
    surfaceContainerLowest = Color(0xFF0B0C0F),
    surfaceContainerLow = Color(0xFF15171C),
    surfaceContainer = Color(0xFF181A20),
    surfaceContainerHigh = Color(0xFF1F2129),
    surfaceContainerHighest = Color(0xFF282B34),
    outline = Color(0xFF5B5E6B),
    outlineVariant = Color(0xFF30333D),
)

@Composable
fun RezkaTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = Colors,
    shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(20.dp)),
    content = content,
)
