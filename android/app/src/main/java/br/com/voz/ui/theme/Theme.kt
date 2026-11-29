package br.com.voz.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.voz.data.VozApi

/**
 * Identidade do app. Mesma cor do painel e da pagina de download, para o Voz
 * parecer uma coisa so. A cor nao segue o papel de parede (cor dinamica do
 * Android 12): a marca fica igual em todo aparelho.
 */
object VozColors {
    val Brand = Color(0xFF2563EB)
    val BrandLight = Color(0xFF7AA2FF)
    val Live = Color(0xFF12A150)
    val LiveDark = Color(0xFF4CC38A)
    val Danger = Color(0xFFD92D20)

    // Tela de chamada: sempre escura, em qualquer tema, como no telefone.
    val CallTop = Color(0xFF0B1220)
    val CallBottom = Color(0xFF14213D)
    val CallMuted = Color(0xFF9AA7BD)
    val CallControl = Color(0x22FFFFFF)
    val CallControlOn = Color(0xFFEAF0FF)
    val callBackground = Brush.verticalGradient(listOf(CallTop, CallBottom))
}

private val Light = lightColorScheme(
    primary = VozColors.Brand,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE6FF),
    onPrimaryContainer = Color(0xFF0B2A6B),
    secondary = Color(0xFF4B5B78),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE3E9F4),
    onSecondaryContainer = Color(0xFF1B2436),
    tertiary = VozColors.Live,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD7F4E3),
    onTertiaryContainer = Color(0xFF053B1D),
    background = Color(0xFFF6F7FB),
    onBackground = Color(0xFF111418),
    surface = Color(0xFFF6F7FB),
    onSurface = Color(0xFF111418),
    surfaceVariant = Color(0xFFE9ECF2),
    onSurfaceVariant = Color(0xFF5B6475),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF0F2F7),
    surfaceContainerHigh = Color(0xFFEAEDF3),
    surfaceContainerHighest = Color(0xFFE3E7EE),
    outline = Color(0xFFCBD2DD),
    outlineVariant = Color(0xFFE3E7EE),
    error = VozColors.Danger,
    onError = Color.White,
    errorContainer = Color(0xFFFDE7E6),
    onErrorContainer = Color(0xFF5F1410),
)

private val Dark = darkColorScheme(
    primary = VozColors.BrandLight,
    onPrimary = Color(0xFF0A1A40),
    primaryContainer = Color(0xFF1D2F5C),
    onPrimaryContainer = Color(0xFFDCE6FF),
    secondary = Color(0xFFB4C1D8),
    onSecondary = Color(0xFF1B2436),
    secondaryContainer = Color(0xFF2A3445),
    onSecondaryContainer = Color(0xFFDCE3F0),
    tertiary = VozColors.LiveDark,
    onTertiary = Color(0xFF02210F),
    tertiaryContainer = Color(0xFF123D25),
    onTertiaryContainer = Color(0xFFBFF0D2),
    background = Color(0xFF0E1116),
    onBackground = Color(0xFFE9ECF1),
    surface = Color(0xFF0E1116),
    onSurface = Color(0xFFE9ECF1),
    surfaceVariant = Color(0xFF232A35),
    onSurfaceVariant = Color(0xFF9AA4B4),
    surfaceContainerLowest = Color(0xFF0A0D11),
    surfaceContainerLow = Color(0xFF151A21),
    surfaceContainer = Color(0xFF191F27),
    surfaceContainerHigh = Color(0xFF20262F),
    surfaceContainerHighest = Color(0xFF2A313B),
    outline = Color(0xFF3A4350),
    outlineVariant = Color(0xFF262D37),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF3B0A0A),
    errorContainer = Color(0xFF4A1616),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val VozShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val VozTypography = Typography().let { base ->
    base.copy(
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

/**
 * API usada pelos componentes que baixam foto. Vem por CompositionLocal para
 * as telas nao precisarem repassar a API de mao em mao, e para os testes de
 * tela rodarem sem servidor (sem API, a foto vira as iniciais).
 */
val LocalVozApi = staticCompositionLocalOf<VozApi?> { null }

@Composable
fun VozTheme(
    api: VozApi? = null,
    dark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (dark) Dark else Light,
        shapes = VozShapes,
        typography = VozTypography,
    ) {
        CompositionLocalProvider(LocalVozApi provides api, content = content)
    }
}
