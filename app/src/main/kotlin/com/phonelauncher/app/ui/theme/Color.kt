package com.phonelauncher.app.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/** Fallback for Android 8-11, which has no wallpaper colors: a grass-green scheme tuned by hand. */
internal val FallbackLight = lightColorScheme(
    primary = Color(0xFF3B6A24),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFBBF29A),
    onPrimaryContainer = Color(0xFF0B2000),
    secondary = Color(0xFF55624C),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD8E7CB),
    onSecondaryContainer = Color(0xFF131F0D),
    tertiary = Color(0xFF7A5900),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDEA3),
    onTertiaryContainer = Color(0xFF261900),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF8FAF0),
    onBackground = Color(0xFF191D16),
    surface = Color(0xFFF8FAF0),
    onSurface = Color(0xFF191D16),
    surfaceVariant = Color(0xFFDFE4D6),
    onSurfaceVariant = Color(0xFF43483E),
    outline = Color(0xFF73796D),
    outlineVariant = Color(0xFFC3C8BB),
    inverseSurface = Color(0xFF2E322A),
    inverseOnSurface = Color(0xFFEFF2E7),
    inversePrimary = Color(0xFFA0D581),
    surfaceDim = Color(0xFFD8DBD1),
    surfaceBright = Color(0xFFF8FAF0),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F5EA),
    surfaceContainer = Color(0xFFECEFE4),
    surfaceContainerHigh = Color(0xFFE7E9DF),
    surfaceContainerHighest = Color(0xFFE1E4D9),
)

internal val FallbackDark = darkColorScheme(
    primary = Color(0xFFA0D581),
    onPrimary = Color(0xFF173800),
    primaryContainer = Color(0xFF24510D),
    onPrimaryContainer = Color(0xFFBBF29A),
    secondary = Color(0xFFBCCBB0),
    onSecondary = Color(0xFF273421),
    secondaryContainer = Color(0xFF3D4A36),
    onSecondaryContainer = Color(0xFFD8E7CB),
    tertiary = Color(0xFFF5BF48),
    onTertiary = Color(0xFF412D00),
    tertiaryContainer = Color(0xFF5D4200),
    onTertiaryContainer = Color(0xFFFFDEA3),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF11140F),
    onBackground = Color(0xFFE1E4D9),
    surface = Color(0xFF11140F),
    onSurface = Color(0xFFE1E4D9),
    surfaceVariant = Color(0xFF43483E),
    onSurfaceVariant = Color(0xFFC3C8BB),
    outline = Color(0xFF8D9286),
    outlineVariant = Color(0xFF43483E),
    inverseSurface = Color(0xFFE1E4D9),
    inverseOnSurface = Color(0xFF2E322A),
    inversePrimary = Color(0xFF3B6A24),
    surfaceDim = Color(0xFF11140F),
    surfaceBright = Color(0xFF373A33),
    surfaceContainerLowest = Color(0xFF0C0F0A),
    surfaceContainerLow = Color(0xFF191D16),
    surfaceContainer = Color(0xFF1D211A),
    surfaceContainerHigh = Color(0xFF282B24),
    surfaceContainerHighest = Color(0xFF32362E),
)

/**
 * Crimson: the two nylium colors on a warm dark neutral. Error is orange so it never reads as the crimson primary.
 * The page (surfaceContainer) sits below the segments (surfaceBright) by the same step as Pixel's dark Settings.
 */
internal val CrimsonDark = darkColorScheme(
    primary = Color(0xFFBD3031),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF5A1517),
    onPrimaryContainer = Color(0xFFFFD9D6),
    inversePrimary = Color(0xFFA5262A),
    secondary = Color(0xFF6FD9BE),
    onSecondary = Color(0xFF00382F),
    secondaryContainer = Color(0xFF123F3A),
    onSecondaryContainer = Color(0xFF9FF2DB),
    tertiary = Color(0xFF14B485),
    onTertiary = Color(0xFF00261D),
    tertiaryContainer = Color(0xFF14B485),
    onTertiaryContainer = Color(0xFF00261D),
    error = Color(0xFFFFB68A),
    onError = Color(0xFF552100),
    errorContainer = Color(0xFF5C2A00),
    onErrorContainer = Color(0xFFFFDCC2),
    background = Color(0xFF160F10),
    onBackground = Color(0xFFF3E3E2),
    surface = Color(0xFF160F10),
    onSurface = Color(0xFFF3E3E2),
    surfaceVariant = Color(0xFF3B2D2E),
    onSurfaceVariant = Color(0xFFCDB7B5),
    surfaceTint = Color(0xFFBD3031),
    inverseSurface = Color(0xFFF3E3E2),
    inverseOnSurface = Color(0xFF3A2C2D),
    outline = Color(0xFF8D7775),
    outlineVariant = Color(0xFF52403F),
    scrim = Color(0xFF000000),
    surfaceDim = Color(0xFF120B0C),
    surfaceBright = Color(0xFF2E2223),
    surfaceContainerLowest = Color(0xFF110A0B),
    surfaceContainerLow = Color(0xFF221819),
    surfaceContainer = Color(0xFF1A1213),
    surfaceContainerHigh = Color(0xFF3A2C2D),
    surfaceContainerHighest = Color(0xFF453637),
    primaryFixed = Color(0xFFFFDAD6),
    primaryFixedDim = Color(0xFFFFB3AD),
    onPrimaryFixed = Color(0xFF410004),
    onPrimaryFixedVariant = Color(0xFF8F1C22),
    secondaryFixed = Color(0xFF9FF2DB),
    secondaryFixedDim = Color(0xFF83D5BF),
    onSecondaryFixed = Color(0xFF00201A),
    onSecondaryFixedVariant = Color(0xFF00513F),
    tertiaryFixed = Color(0xFF7BF8CC),
    tertiaryFixedDim = Color(0xFF5ADBB1),
    onTertiaryFixed = Color(0xFF002117),
    onTertiaryFixedVariant = Color(0xFF00513B),
)

/** Section labels and accent text: lighter than the primary so it reads on the dark page. */
internal val CrimsonAccentText = Color(0xFFFF6B67)

/** Crimson's warning: amber, apart from the orange error role and the red of "won't work" and destructive actions. */
internal val CrimsonWarningContainer = Color(0xFF3D2E00)
internal val CrimsonOnWarningContainer = Color(0xFFFFE08A)
internal val CrimsonWarningAccent = Color(0xFFFFD54F)
internal val CrimsonOnWarningAccent = Color(0xFF2A1F00)

/** Crimson's red for "won't work" and destructive actions; the error role is orange there. */
internal val CrimsonRed = Color(0xFFFF5449)
internal val CrimsonOnRed = Color(0xFF410002)
internal val CrimsonRedContainer = Color(0xFF8C0009)
internal val CrimsonOnRedContainer = Color(0xFFFFDAD6)
internal val CrimsonRedText = Color(0xFFFF8A80)
