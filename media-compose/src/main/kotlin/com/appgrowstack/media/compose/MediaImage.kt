package com.appgrowstack.media.compose

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import com.appgrowstack.media.MediaAppearance
import com.appgrowstack.media.MediaBundled
import com.appgrowstack.media.MediaKind
import com.appgrowstack.media.MediaLang
import com.appgrowstack.media.MediaLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

public val androidSupportsAvif: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

@Composable
public fun MediaImage(
    name: String,
    modifier: Modifier = Modifier,
    fallback: Int? = null,
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Fit,
    library: MediaLibrary? = MediaLibrary.current,
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density.toDouble()
    val appearance = if (isSystemInDarkTheme()) MediaAppearance.DARK else MediaAppearance.LIGHT
    val fallbackId = fallback ?: remember(name) { bundledDrawable(context, name) }
    val description = contentDescription ?: remember(library, name) { library?.let { altText(it, name) } }
    BoxWithConstraints(modifier) {
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth / density else null
        var loaded by remember(name, library) {
            mutableStateOf(width?.let { library?.cachedFile(name, MediaKind.IMAGE, appearance, it, density)?.let(::decode) })
        }
        LaunchedEffect(name, library, width) {
            if (loaded != null || library == null) return@LaunchedEffect
            val file = library.file(name, MediaKind.IMAGE, appearance, width, density).file ?: return@LaunchedEffect
            val bitmap = withContext(Dispatchers.IO) { decode(file) }
            if (loaded == null) loaded = bitmap
        }
        val bitmap = loaded
        when {
            bitmap != null -> Image(bitmap, description, contentScale = contentScale)
            fallbackId != 0 -> Image(painterResource(fallbackId), description, contentScale = contentScale)
        }
    }
}

private fun decode(file: File): ImageBitmap? = BitmapFactory.decodeFile(file.path)?.asImageBitmap()

@SuppressLint("DiscouragedApi")
private fun bundledDrawable(context: android.content.Context, name: String): Int =
    context.resources.getIdentifier(MediaBundled.name(name), "drawable", context.packageName)

private fun altText(library: MediaLibrary, name: String): String? {
    val alt = library.entry(name)?.alt?.takeIf { it.isNotEmpty() } ?: return null
    val lang = library.device().lang
    if (lang != null) {
        alt[lang]?.let { return it }
        alt.keys.sorted().firstOrNull { MediaLang.matches(listOf(it), lang) }?.let { return alt[it] }
    }
    return alt["en"] ?: alt.values.firstOrNull()
}
