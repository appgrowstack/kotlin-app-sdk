package com.appgrowstack.config.compose

import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.appgrowstack.config.RemoteConfigValues
import com.appgrowstack.config.ConfigColor

public val LocalRemoteConfigValues: ProvidableCompositionLocal<RemoteConfigValues?> = staticCompositionLocalOf { null }

@Composable
public fun paramText(key: String, default: String): String {
    val config = LocalRemoteConfigValues.current ?: return default
    val text = remember(config, key, default) { config.text(key, default) }
    SideEffect { config.expose(key) }
    return text
}

@Composable
public fun paramText(key: String, @StringRes default: Int): String = paramText(key, stringResource(default))

@Composable
public fun paramColor(key: String, default: Color): Color {
    val config = LocalRemoteConfigValues.current ?: return default
    val color = remember(config, key, default) { config.color(key, default.toConfigColor()) }
    SideEffect { config.expose(key) }
    return color.toColor(isSystemInDarkTheme())
}

@Composable
public fun ParamText(
    param: String,
    default: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    style: TextStyle = LocalTextStyle.current,
) {
    Text(paramText(param, default), modifier, color = color, textAlign = textAlign, maxLines = maxLines, overflow = overflow, style = style)
}

@Composable
public fun ParamText(
    param: String,
    @StringRes default: Int,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    style: TextStyle = LocalTextStyle.current,
) {
    ParamText(param, stringResource(default), modifier, color, textAlign, maxLines, overflow, style)
}

internal fun Color.toConfigColor(): ConfigColor = ConfigColor(toArgb().toLong() and 0xFFFF_FFFFL)

internal fun ConfigColor.toColor(dark: Boolean): Color = Color(argb(dark).toInt())
