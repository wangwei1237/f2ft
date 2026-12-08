package com.fy.facetranslate.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

object Palette {
    val Background = Color(0xFFF6F7FB)
    val Card = Color(0xFFFFFFFF)
    val CardMuted = Color(0xFFEEF2F7)
    val Ink = Color(0xFF111827)
    val Muted = Color(0xFF64748B)
    /** Live subtitle text that is still being recognized. */
    val Interim = Color(0xFF94A3B8)
    val Primary = Color(0xFF0F766E)
    val PrimarySoft = Color(0xFFE6F4F1)
    val AccentCall = Color(0xFF7C5CFC)
    val AccentCallSoft = Color(0xFFF1EDFF)
    val OwnPanel = Color(0xFFEBF7F4)
    val GuestPanel = Color(0xFFEEF4FC)
    val TurnBorder = Color(0xFF0F766E)
    val Line = Color(0xFFE2E8F0)
    val Warn = Color(0xFFB45309)
    val WarnSoft = Color(0xFFFEF3C7)
    val Error = Color(0xFFDC2626)
    val ErrorSoft = Color(0xFFFEE2E2)
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Palette.Primary,
            onPrimary = Color.White,
            secondary = Palette.AccentCall,
            onSecondary = Color.White,
            background = Palette.Background,
            surface = Palette.Card,
            surfaceVariant = Palette.CardMuted,
            outline = Palette.Line,
            onBackground = Palette.Ink,
            onSurface = Palette.Ink,
            onSurfaceVariant = Palette.Muted,
        ),
        content = content,
    )
}

/** Elevated rounded card container used across redesigned screens. */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Palette.Card,
        border = BorderStroke(1.dp, Palette.Line),
        shadowElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            content = content,
        )
    }
}

/** Touch targets are at least 48 dp and always carry a text label. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 52.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Palette.Primary,
            contentColor = Color.White,
            disabledContainerColor = Palette.Line,
            disabledContentColor = Palette.Muted,
        ),
    ) { Text(text, fontWeight = FontWeight.SemiBold) }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (enabled) Palette.Primary.copy(alpha = 0.35f) else Palette.Line),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = Palette.Primary,
            disabledContentColor = Palette.Muted,
        ),
    ) { Text(text, fontWeight = FontWeight.Medium) }
}
