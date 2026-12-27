package com.dian.app

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

// Le Corbusier architectural mineral palette on warm Swiss archival paper / deep pine charcoal.
private val LightColors =
    lightColorScheme(
        primary = Color(0xFF1F6A50),
        onPrimary = Color(0xFFF5F3EC),
        primaryContainer = Color(0xFFD5E8DF),
        onPrimaryContainer = Color(0xFF0E291F),
        secondary = Color(0xFF5F7F96),
        onSecondary = Color(0xFFF5F3EC),
        secondaryContainer = Color(0xFFDDE7EE),
        onSecondaryContainer = Color(0xFF1A2D3B),
        tertiary = Color(0xFFC87D55),
        onTertiary = Color(0xFFF5F3EC),
        tertiaryContainer = Color(0xFFF2DFD2),
        onTertiaryContainer = Color(0xFF3E1F0F),
        error = Color(0xFFB85A52),
        onError = Color(0xFFF5F3EC),
        errorContainer = Color(0xFFF7DFDC),
        onErrorContainer = Color(0xFF421815),
        surface = Color(0xFFF5F3EC),
        onSurface = Color(0xFF1B211E),
        surfaceContainerLowest = Color(0xFFFCFBF8),
        surfaceContainerLow = Color(0xFFF1EFE8),
        surfaceContainer = Color(0xFFEBE8E0),
        surfaceContainerHigh = Color(0xFFE4E1D8),
        surfaceContainerHighest = Color(0xFFDDDAD0),
        onSurfaceVariant = Color(0xFF4F5954),
        outline = Color(0xFF7B857F),
        outlineVariant = Color(0xFFCBC9C0),
    )

private val DarkColors =
    darkColorScheme(
        primary = Color(0xFF8BB8A8),
        onPrimary = Color(0xFF0E261E),
        primaryContainer = Color(0xFF1B4536),
        onPrimaryContainer = Color(0xFFD5E8DF),
        secondary = Color(0xFF8EB4CC),
        onSecondary = Color(0xFF142733),
        secondaryContainer = Color(0xFF243B4A),
        onSecondaryContainer = Color(0xFFDDE7EE),
        tertiary = Color(0xFFD4B46A),
        onTertiary = Color(0xFF2B220B),
        tertiaryContainer = Color(0xFF453717),
        onTertiaryContainer = Color(0xFFF4E6C3),
        error = Color(0xFFDF7B72),
        onError = Color(0xFF4A1713),
        errorContainer = Color(0xFF692722),
        onErrorContainer = Color(0xFFF7DFDC),
        surface = Color(0xFF0E1512),
        onSurface = Color(0xFFE5E6E1),
        surfaceContainerLowest = Color(0xFF0A100D),
        surfaceContainerLow = Color(0xFF141D19),
        surfaceContainer = Color(0xFF18221E),
        surfaceContainerHigh = Color(0xFF202B26),
        surfaceContainerHighest = Color(0xFF293530),
        onSurfaceVariant = Color(0xFFA8B3AD),
        outline = Color(0xFF717D77),
        outlineVariant = Color(0xFF313D38),
    )

private val SWISS_SHAPES =
    Shapes(
        extraSmall = RoundedCornerShape(6.dp),
        small = RoundedCornerShape(10.dp),
        medium = RoundedCornerShape(14.dp),
        large = RoundedCornerShape(18.dp),
        extraLarge = RoundedCornerShape(22.dp),
    )

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PhosmeshTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val controller = rememberThemePaletteController(context)
    val useWallpaper =
        controller.mode == ThemePaletteMode.WALLPAPER &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val colors =
        if (useWallpaper) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else if (dark) {
            DarkColors
        } else {
            LightColors
        }
    CompositionLocalProvider(LocalThemePaletteController provides controller) {
        MaterialExpressiveTheme(
            colorScheme = colors,
            motionScheme = MotionScheme.expressive(),
            shapes = SWISS_SHAPES,
            content = content,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ExpressiveButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = ButtonDefaults.MediumContainerHeight),
        enabled = enabled,
        shapes = ButtonDefaults.shapes(),
        contentPadding = PaddingValues(horizontal = AppSpace.large, vertical = AppSpace.medium),
        content = content,
    )
}
