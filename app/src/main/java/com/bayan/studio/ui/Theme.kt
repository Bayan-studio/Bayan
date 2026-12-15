package com.bayan.studio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bayan.studio.R

val Ink: Color @Composable get() = MaterialTheme.colorScheme.onSurface
val Green: Color @Composable get() = MaterialTheme.colorScheme.primary
val Cream: Color @Composable get() = MaterialTheme.colorScheme.background
val Muted: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
val Gold: Color @Composable get() = MaterialTheme.colorScheme.secondary
val Line: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant
val ReferenceGreen: Color @Composable get() = Green
val ReferenceTitleColor: Color @Composable get() = Ink
val ReferenceHeaderBackground: Color @Composable get() = if (MaterialTheme.colorScheme.background.luminance() < .5f) MaterialTheme.colorScheme.primaryContainer else Green
val ReferenceHeaderContent: Color @Composable get() = if (MaterialTheme.colorScheme.background.luminance() < .5f) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onPrimary
val BayanNavigationSelection = Color(0xFFBDE2B5)
val QuranFont = FontFamily(Font(R.font.quran))
val ArabicFont = FontFamily(Font(R.font.arabic))

val BayanLightColors = lightColorScheme(
    primary = Color(0xFF245C4B), onPrimary = Color.White,
    primaryContainer = Color(0xFFE4EEE6), onPrimaryContainer = Color(0xFF172D26),
    secondary = Color(0xFF805B2F), onSecondary = Color.White,
    background = Color(0xFFF8F7F2), onBackground = Color(0xFF172D26),
    secondaryContainer = Color(0xFFE4EEE6), onSecondaryContainer = Color(0xFF172D26),
    surface = Color.White, onSurface = Color(0xFF172D26), surfaceVariant = Color(0xFFEBF0E9),
    surfaceTint = Color(0xFF245C4B), surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF4F6F0), surfaceContainer = Color(0xFFEFF3ED),
    surfaceContainerHigh = Color(0xFFEBF0E9), surfaceContainerHighest = Color(0xFFE3EBE2),
    onSurfaceVariant = Color(0xFF4C6056), outlineVariant = Color(0xFFD9E3D9), outline = Color(0xFF64776C),
)
val BayanDarkColors = darkColorScheme(
    primary = BayanNavigationSelection, onPrimary = Color(0xFF142B1A),
    primaryContainer = Color(0xFF294738), onPrimaryContainer = Color(0xFFD0EBD1),
    secondary = Color(0xFFE5C184), onSecondary = Color(0xFF3B2D13),
    secondaryContainer = Color(0xFF294738), onSecondaryContainer = Color(0xFFD0EBD1),
    background = Color(0xFF101714), onBackground = Color(0xFFEEF4EB),
    surface = Color(0xFF19231E), onSurface = Color(0xFFEEF4EB), surfaceVariant = Color(0xFF2B3B32),
    surfaceTint = BayanNavigationSelection, surfaceContainerLowest = Color(0xFF101714),
    surfaceContainerLow = Color(0xFF151E19), surfaceContainer = Color(0xFF19231E),
    surfaceContainerHigh = Color(0xFF223027), surfaceContainerHighest = Color(0xFF2B3B32),
    onSurfaceVariant = Color(0xFFB6C7BA), outline = Color(0xFF8A9A8C), outlineVariant = Color(0xFF415349),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005), errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
fun BayanTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val body = TextStyle(fontFamily = ArabicFont, fontSize = 14.sp, lineHeight = 24.sp)
    MaterialTheme(
        colorScheme = if (darkTheme) BayanDarkColors else BayanLightColors,
        typography = Typography(
            headlineLarge = body.copy(fontSize = 32.sp, lineHeight = 46.sp, fontWeight = FontWeight.Bold),
            headlineMedium = body.copy(fontSize = 26.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold),
            titleLarge = body.copy(fontSize = 20.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold),
            titleMedium = body.copy(fontSize = 16.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
            titleSmall = body.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
            bodyLarge = body.copy(fontSize = 16.sp, lineHeight = 28.sp), bodyMedium = body,
            bodySmall = body.copy(fontSize = 12.sp, lineHeight = 20.sp),
            labelLarge = body.copy(fontWeight = FontWeight.SemiBold),
            labelMedium = body.copy(fontSize = 12.sp, lineHeight = 20.sp),
            labelSmall = body.copy(fontSize = 10.sp, lineHeight = 18.sp)
        ),
        shapes = Shapes(small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(20.dp), large = RoundedCornerShape(28.dp))
    ) { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl,
        LocalContentColor provides MaterialTheme.colorScheme.onBackground, content = content) }
}

fun arabic(value: Int): String = value.toString().map { if (it.isDigit()) "٠١٢٣٤٥٦٧٨٩"[it.digitToInt()] else it }.joinToString("")

@Composable
fun SectionTitle(title: String, subtitle: String? = null, trailing: @Composable (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        trailing?.invoke()
    }
}

@Composable
fun IconTile(icon: ImageVector, tint: Color = Green) {
    Box(Modifier.size(48.dp).background(tint.copy(alpha = .09f), RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(23.dp))
    }
}
