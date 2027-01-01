package eu.w0x7ce.nodedeck.android.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * True OLED pure-black low-power color palette for NodeDeck.
 * Large pure `#000000` regions keep OLED pixels completely off for 3–5W long-endurance operation.
 */
object NodeDeckColors {
    val PureBlack = Color(0xFF000000)
    val CardSurface = Color(0xFF101318)
    val CardSurfaceElevated = Color(0xFF161B22)
    val CardBorder = Color(0xFF212832)

    val CyberTeal = Color(0xFF00E5FF)
    val CyberTealDim = Color(0xFF003842)
    val CyberTealMuted = Color(0xFF007A8C)

    val RoboticsEmerald = Color(0xFF00E676)
    val EmeraldDim = Color(0xFF00381C)

    val AmberWarning = Color(0xFFFFB300)
    val AmberDim = Color(0xFF3E2A00)

    val EstopCrimson = Color(0xFFFF1744)
    val EstopCrimsonDark = Color(0xFF7F0019)
    val EstopBannerBg = Color(0xFF2A050D)

    val TextPrimary = Color(0xFFE6EDF3)
    val TextSecondary = Color(0xFF8B949E)
    val TextDim = Color(0xFF5A6573)
    val OledDimText = Color(0xFF4A5460)
    val OledDimAccent = Color(0xFF006D7A)
}

/**
 * Monospace typography helpers with tabular numerals (`tnum`) for jitter-free live telemetry readouts.
 */
object NodeDeckMono {
    val Hero = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontFeatureSettings = "tnum",
    )

    val Large = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontFeatureSettings = "tnum",
    )

    val Medium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontFeatureSettings = "tnum",
    )

    val Small = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum",
    )

    val Label = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.8.sp,
    )
}

private val NodeDeckDarkColorScheme = darkColorScheme(
    primary = NodeDeckColors.CyberTeal,
    onPrimary = NodeDeckColors.PureBlack,
    primaryContainer = NodeDeckColors.CyberTealDim,
    onPrimaryContainer = NodeDeckColors.CyberTeal,
    secondary = NodeDeckColors.RoboticsEmerald,
    onSecondary = NodeDeckColors.PureBlack,
    secondaryContainer = NodeDeckColors.EmeraldDim,
    onSecondaryContainer = NodeDeckColors.RoboticsEmerald,
    tertiary = NodeDeckColors.AmberWarning,
    onTertiary = NodeDeckColors.PureBlack,
    tertiaryContainer = NodeDeckColors.AmberDim,
    onTertiaryContainer = NodeDeckColors.AmberWarning,
    error = NodeDeckColors.EstopCrimson,
    onError = Color.White,
    errorContainer = NodeDeckColors.EstopBannerBg,
    onErrorContainer = NodeDeckColors.EstopCrimson,
    background = NodeDeckColors.PureBlack,
    onBackground = NodeDeckColors.TextPrimary,
    surface = NodeDeckColors.CardSurface,
    onSurface = NodeDeckColors.TextPrimary,
    surfaceVariant = NodeDeckColors.CardSurfaceElevated,
    onSurfaceVariant = NodeDeckColors.TextSecondary,
    outline = NodeDeckColors.CardBorder,
    outlineVariant = Color(0xFF1A2028),
)

private val NodeDeckTypography = Typography(
    titleLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        color = NodeDeckColors.TextPrimary,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        color = NodeDeckColors.TextPrimary,
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = NodeDeckColors.TextPrimary,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = NodeDeckColors.TextPrimary,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = NodeDeckColors.TextSecondary,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.4.sp,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 12.sp,
        letterSpacing = 0.4.sp,
    ),
)

@Composable
fun NodeDeckTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = NodeDeckDarkColorScheme,
        typography = NodeDeckTypography,
        content = content,
    )
}
