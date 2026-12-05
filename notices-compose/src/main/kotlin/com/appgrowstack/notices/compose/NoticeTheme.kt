package com.appgrowstack.notices.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.appgrowstack.notices.NoticeKind

@Immutable
public data class NoticeTheme(
    val accent: Color = Color.Unspecified,
    val badge: Color = Color(0xFFE53935),
    val badgeText: Color = Color.White,
    val background: Color = Color.Unspecified,
    val surface: Color = Color.Unspecified,
    val primaryText: Color = Color.Unspecified,
    val secondaryText: Color = Color.Unspecified,
    val unreadDot: Color = Color.Unspecified,
    val cornerRadius: Dp = 12.dp,
    val titleStyle: TextStyle? = null,
    val bodyStyle: TextStyle? = null,
    val captionStyle: TextStyle? = null,
    val kindColors: Map<NoticeKind, Color> = emptyMap(),
) {
    public fun color(kind: NoticeKind, resolvedAccent: Color): Color = kindColors[kind] ?: when (kind) {
        NoticeKind.ANNOUNCEMENT -> Color(0xFF1E88E5)
        NoticeKind.FEATURE -> resolvedAccent
        NoticeKind.MAINTENANCE -> Color(0xFFFB8C00)
        NoticeKind.SUPPORT_REPLY -> Color(0xFF43A047)
    }
}

internal data class ResolvedNoticeTheme(
    val accent: Color,
    val badge: Color,
    val badgeText: Color,
    val background: Color,
    val surface: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val unreadDot: Color,
    val cornerRadius: Dp,
    val title: TextStyle,
    val body: TextStyle,
    val caption: TextStyle,
    val source: NoticeTheme,
) {
    fun color(kind: NoticeKind): Color = source.color(kind, accent)
}

public val LocalNoticeTheme: androidx.compose.runtime.ProvidableCompositionLocal<NoticeTheme> = staticCompositionLocalOf { NoticeTheme() }

@Composable
public fun ProvideNoticeTheme(theme: NoticeTheme, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalNoticeTheme provides theme, content = content)
}

internal val noticeTheme: ResolvedNoticeTheme
    @Composable
    @ReadOnlyComposable
    get() {
        val t = LocalNoticeTheme.current
        val m = MaterialTheme.colorScheme
        val type = MaterialTheme.typography
        fun Color.or(fallback: Color) = if (this == Color.Unspecified) fallback else this
        val accent = t.accent.or(m.primary)
        return ResolvedNoticeTheme(
            accent = accent,
            badge = t.badge,
            badgeText = t.badgeText,
            background = t.background.or(m.background),
            surface = t.surface.or(m.surfaceVariant),
            primaryText = t.primaryText.or(m.onBackground),
            secondaryText = t.secondaryText.or(m.onSurfaceVariant),
            unreadDot = t.unreadDot.or(accent),
            cornerRadius = t.cornerRadius,
            title = t.titleStyle ?: type.titleLarge,
            body = t.bodyStyle ?: type.bodyLarge,
            caption = t.captionStyle ?: type.labelMedium,
            source = t,
        )
    }
