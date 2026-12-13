package com.calmbreakout.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Palette : l'encre de nuit sert de fond, les trois couleurs de phase portent le sens. */
object Pal {
    val Bg = Color(0xFF0B1020)
    val Card = Color(0xFF131A2D)
    val CardHi = Color(0xFF1B2440)
    val Line = Color(0xFF28324F)
    val Calm = Color(0xFF5B8CFF)     // calme
    val Waking = Color(0xFFFFB547)   // réveil
    val Mint = Color(0xFF37E5B0)     // cassure / gain
    val Red = Color(0xFFFF5C7A)      // perte
    val Text = Color(0xFFE8ECF7)
    val Muted = Color(0xFF8C97B5)
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Pal.Mint,
            onPrimary = Color(0xFF00281D),
            primaryContainer = Color(0xFF0F3A31),
            onPrimaryContainer = Pal.Mint,
            secondary = Pal.Calm,
            tertiary = Pal.Waking,
            background = Pal.Bg,
            onBackground = Pal.Text,
            surface = Pal.Card,
            onSurface = Pal.Text,
            surfaceVariant = Pal.CardHi,
            onSurfaceVariant = Pal.Muted,
            surfaceContainer = Pal.Card,
            surfaceContainerHigh = Pal.CardHi,
            outline = Pal.Line,
            outlineVariant = Pal.Line,
            error = Pal.Red,
        ),
        shapes = Shapes(
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp),
        ),
        content = content
    )
}
