package com.example.ui.theme

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.random.Random

/**
 * Generates a tileable analog 35mm monochrome grain bitmap once and caches it.
 * Gives every UI surface a tactile darkroom paper / brushed slate feel rather than flat solid fills.
 */
object GrainNoiseCache {
    private var cachedBitmap: Bitmap? = null

    fun getOrCreate(): Bitmap {
        cachedBitmap?.let { return it }
        val size = 192
        val pixels = IntArray(size * size)
        val rng = Random(4207)
        for (i in pixels.indices) {
            // Subtle centered luminance distribution with occasional crisp paper flecks
            val base = (rng.nextInt(256) + rng.nextInt(256)) / 2
            val alpha = when {
                base > 210 -> 26
                base < 45 -> 22
                else -> 13
            }
            // Warm silver-paper tint (slightly warmer than neutral #808080)
            val r = (base + 4).coerceIn(0, 255)
            val g = (base + 2).coerceIn(0, 255)
            val b = (base - 4).coerceIn(0, 255)
            pixels[i] = (alpha shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).also {
            cachedBitmap = it
        }
    }
}

/**
 * Full-bleed non-interactive textured monochrome backdrop combining a soft diagonal
 * matte-charcoal studio gradient, subtle analog paper grain, and gentle edge vignette.
 */
@Composable
fun TexturedMonochromeBackdrop(
    modifier: Modifier = Modifier,
    grainAlpha: Float = 0.42f,
    content: @Composable () -> Unit
) {
    val grainBrush = remember {
        val image = GrainNoiseCache.getOrCreate().asImageBitmap()
        ShaderBrush(ImageShader(image, TileMode.Repeated, TileMode.Repeated))
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF171719),
                        ObsidianCharcoal,
                        Color(0xFF141416),
                        Color(0xFF101012)
                    )
                )
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(brush = grainBrush, alpha = grainAlpha)
            // Soft diagonal darkroom sheen
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.032f),
                        Color.Transparent,
                        Color.Black.copy(alpha = 0.14f)
                    )
                )
            )
        }
        content()
    }
}
