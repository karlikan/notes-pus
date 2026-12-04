package com.radionanny.zametki.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.radionanny.zametki.data.ThemeMode

private val Amber = Color(0xFF8A5100)
private val LightScheme = lightColorScheme(primary = Amber, secondary = Color(0xFF6F5B40), tertiary = Color(0xFF51643F))
private val DarkScheme = darkColorScheme(primary = Color(0xFFFFB86C), secondary = Color(0xFFDEC1A0), tertiary = Color(0xFFB7CCA0))

val OkGreen = Color(0xFF2E7D32)
val WarnOrange = Color(0xFFEF6C00)

@Composable
fun ZametkiTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> DarkScheme
        else -> LightScheme
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
