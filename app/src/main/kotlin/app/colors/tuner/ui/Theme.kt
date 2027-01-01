package app.colors.tuner.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density

/** True while the 10-foot, remote-controlled layout is in use. */
val LocalTv = staticCompositionLocalOf { false }

// Used below Android 12 and on TVs, where there is no wallpaper to take colours from.
private val Dark = darkColorScheme(
    primary = Color(0xFFC9BEFF), onPrimary = Color(0xFF31236F), primaryContainer = Color(0xFF483C87), onPrimaryContainer = Color(0xFFE6DEFF),
    secondary = Color(0xFFC9C3DC), onSecondary = Color(0xFF312E41), secondaryContainer = Color(0xFF484459), onSecondaryContainer = Color(0xFFE6DFF9),
    tertiary = Color(0xFFFFB59F), onTertiary = Color(0xFF561F0F), tertiaryContainer = Color(0xFF723523), onTertiaryContainer = Color(0xFFFFDBD1),
    background = Color(0xFF131318), onBackground = Color(0xFFE5E1E9), surface = Color(0xFF131318), onSurface = Color(0xFFE5E1E9),
    surfaceVariant = Color(0xFF48454E), onSurfaceVariant = Color(0xFFC9C5D0), outline = Color(0xFF938F99), outlineVariant = Color(0xFF48454E),
    surfaceContainerLowest = Color(0xFF0E0E13), surfaceContainerLow = Color(0xFF1C1B20), surfaceContainer = Color(0xFF201F25),
    surfaceContainerHigh = Color(0xFF2A292F), surfaceContainerHighest = Color(0xFF35343A),
)
private val Light = lightColorScheme(
    primary = Color(0xFF6053A0), onPrimary = Color.White, primaryContainer = Color(0xFFE6DEFF), onPrimaryContainer = Color(0xFF483C87),
    secondary = Color(0xFF605C71), onSecondary = Color.White, secondaryContainer = Color(0xFFE6DFF9), onSecondaryContainer = Color(0xFF484459),
    tertiary = Color(0xFF8F4C38), onTertiary = Color.White, tertiaryContainer = Color(0xFFFFDBD1), onTertiaryContainer = Color(0xFF723523),
    background = Color(0xFFFBF8FF), onBackground = Color(0xFF1C1B20), surface = Color(0xFFFBF8FF), onSurface = Color(0xFF1C1B20),
    surfaceVariant = Color(0xFFE5E0EC), onSurfaceVariant = Color(0xFF48454E), outline = Color(0xFF79757F), outlineVariant = Color(0xFFC9C5D0),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF6F2FA), surfaceContainer = Color(0xFFF1ECF4),
    surfaceContainerHigh = Color(0xFFEBE7EF), surfaceContainerHighest = Color(0xFFE5E1E9),
)

@Composable
fun ColorsTheme(tv: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    LocalConfiguration.current // recompose on wallpaper and dark mode changes
    val dark = tv || isSystemInDarkTheme()
    val scheme: ColorScheme = when {
        !tv && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }
    val system = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    // TVs and projectors report all kinds of dpi. In TV mode the layout is always 960dp wide, so
    // it looks the same from 720p to 4K.
    val density = if (tv && window.width > 0) Density(window.width / 960f, system.fontScale.coerceAtMost(1.15f)) else system
    CompositionLocalProvider(LocalTv provides tv, LocalDensity provides density) {
        MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), content = content)
    }
}
