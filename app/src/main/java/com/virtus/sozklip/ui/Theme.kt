package com.virtus.sozklip.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

val Accent = Color(0xFFB14CFF)
val Accent2 = Color(0xFFFF3D8B)
val Bg = Color(0xFF0B0712)
val Card = Color(0xFF17111F)
val BrandGradient = Brush.linearGradient(listOf(Accent, Accent2))
val BgGradient = Brush.verticalGradient(listOf(Color(0xFF1C0F2E), Bg, Bg))

@Composable
fun SozTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Accent, secondary = Accent2, background = Bg, surface = Card,
        surfaceVariant = Color(0xFF241B30), onPrimary = Color.White,
        onBackground = Color(0xFFF2ECF8), onSurface = Color(0xFFF2ECF8), onSurfaceVariant = Color(0xFFBFB3CC),
    ),
    content = content,
)
