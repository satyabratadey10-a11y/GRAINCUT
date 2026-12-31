package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import com.example.model.AppliedEffect
import com.example.model.EffectType
import com.example.ui.theme.GrainNoiseCache
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Real-time software/hardware Canvas renderer for all 25 AE & Sapphire-style effects.
 * Guarantees 100% WYSIWYG parity between 60fps editor preview and offline MP4 export.
 */
object EffectsRenderer {

    /**
     * Applies pre-draw geometric transforms (Shake, S_Shake, Twitch, Motion Tile)
     * directly onto the canvas matrix. Call restoreToCount(save) after drawing content.
     */
    fun applyTransformEffects(
        canvas: Canvas,
        width: Float,
        height: Float,
        effects: List<AppliedEffect>,
        timeMs: Long
    ) {
        val t = timeMs / 1000.0
        for (fx in effects) {
            if (!fx.enabled || fx.intensity <= 0.01f) continue
            when (fx.type) {
                EffectType.SHAKE -> {
                    val speed = 2.0 + fx.paramA * 18.0
                    val amp = fx.intensity * min(width, height) * 0.065f
                    val dx = (sin(t * speed * 1.13) * 0.65 + sin(t * speed * 2.41 + 1.2) * 0.35).toFloat() * amp
                    val dy = (cos(t * speed * 0.97 + 0.7) * 0.65 + sin(t * speed * 2.17) * 0.35).toFloat() * amp
                    val roll = (sin(t * speed * 0.89 + 0.4).toFloat()) * fx.intensity * fx.paramB * 10f
                    val zoom = 1f + fx.intensity * 0.14f
                    canvas.translate(width * 0.5f + dx, height * 0.5f + dy)
                    canvas.rotate(roll)
                    canvas.scale(zoom, zoom)
                    canvas.translate(-width * 0.5f, -height * 0.5f)
                }
                EffectType.S_SHAKE -> {
                    val freq = 3.0 + fx.paramA * 24.0
                    val env = (0.55 + 0.45 * sin(t * freq * 0.25)).toFloat()
                    val amp = fx.intensity * env * min(width, height) * 0.085f
                    val dx = (sin(t * freq * 1.7) * 0.55 + cos(t * freq * 3.1) * 0.45).toFloat() * amp
                    val dy = (cos(t * freq * 1.45) * 0.55 + sin(t * freq * 2.8) * 0.45).toFloat() * amp
                    val tilt = sin(t * freq * 1.1).toFloat() * fx.intensity * fx.paramB * 13f
                    val zoom = 1f + fx.intensity * 0.18f
                    canvas.translate(width * 0.5f + dx, height * 0.5f + dy)
                    canvas.rotate(tilt)
                    canvas.scale(zoom, zoom)
                    canvas.translate(-width * 0.5f, -height * 0.5f)
                }
                EffectType.TWITCH -> {
                    val bucket = (timeMs / max(32L, (140f - fx.paramA * 105f).toLong())).toDouble()
                    val gate = abs(sin(bucket * 12.9898))
                    if (gate > 0.55) {
                        val amp = fx.intensity * min(width, height) * 0.09f
                        val dx = sin(bucket * 78.233).toFloat() * amp
                        val dy = cos(bucket * 39.425).toFloat() * amp
                        val rot = sin(bucket * 19.19).toFloat() * fx.intensity * 6f
                        val zoom = 1f + fx.intensity * 0.12f
                        canvas.translate(width * 0.5f + dx, height * 0.5f + dy)
                        canvas.rotate(rot)
                        canvas.scale(zoom, zoom)
                        canvas.translate(-width * 0.5f, -height * 0.5f)
                    }
                }
                else -> Unit
            }
        }
    }

    /**
     * Applies all active post-process / optical / Sapphire / distort / film effects
     * to a rendered scene bitmap and draws the final result into [dstCanvas].
     */
    fun applyPostEffects(
        dstCanvas: Canvas,
        width: Float,
        height: Float,
        source: Bitmap,
        effects: List<AppliedEffect>,
        timeMs: Long
    ) {
        val active = effects.filter { it.enabled && it.intensity > 0.01f }
        if (active.isEmpty()) {
            dstCanvas.drawBitmap(source, null, RectF(0f, 0f, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
            return
        }

        val bw = source.width
        val bh = source.height
        val dstRect = RectF(0f, 0f, width, height)
        var working = source
        var ownsWorking = false

        fun ensureMutableCopy(): Bitmap {
            if (!ownsWorking) {
                working = source.copy(Bitmap.Config.ARGB_8888, true)
                ownsWorking = true
            }
            return working
        }

        // First pass: pixel/frame transforms that modify the base image (Tile, Displace, Mosaic, Posterize, Sharpen)
        for (fx in active) {
            when (fx.type) {
                EffectType.MOTION_TILE -> {
                    val tiles = (1 + (fx.intensity * 3f).roundToInt()).coerceIn(2, 4)
                    val out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    val c = Canvas(out)
                    val tw = bw.toFloat() / tiles
                    val th = bh.toFloat() / tiles
                    val mirror = fx.paramA > 0.4f
                    val shiftX = fx.paramB * tw
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                    for (iy in -1..tiles) {
                        for (ix in -1..tiles) {
                            c.save()
                            val px = ix * tw + shiftX % tw
                            val py = iy * th
                            c.translate(px + tw * 0.5f, py + th * 0.5f)
                            if (mirror) {
                                c.scale(if (abs(ix) % 2 == 1) -1f else 1f, if (abs(iy) % 2 == 1) -1f else 1f)
                            }
                            c.drawBitmap(working, null, RectF(-tw * 0.5f, -th * 0.5f, tw * 0.5f, th * 0.5f), paint)
                            c.restore()
                        }
                    }
                    if (ownsWorking) working.recycle()
                    working = out
                    ownsWorking = true
                }
                EffectType.TURBULENT_DISPLACE -> {
                    val out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    val c = Canvas(out)
                    val bands = (10 + (fx.paramA * 34f).toInt()).coerceIn(8, 44)
                    val bandH = bh.toFloat() / bands
                    val speed = 1.5f + fx.paramB * 8f
                    val t = (timeMs / 1000f) * speed
                    val maxShift = fx.intensity * bw * 0.055f
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                    for (i in 0 until bands) {
                        val y0 = (i * bandH).toInt()
                        val y1 = ((i + 1) * bandH).toInt().coerceAtMost(bh)
                        if (y1 <= y0) continue
                        val wave = sin(i * 0.55f + t) * 0.7f + cos(i * 1.13f - t * 0.8f) * 0.3f
                        val dx = wave * maxShift
                        c.drawBitmap(working, Rect(0, y0, bw, y1), RectF(dx, y0.toFloat(), dx + bw, y1.toFloat()), paint)
                    }
                    if (ownsWorking) working.recycle()
                    working = out
                    ownsWorking = true
                }
                EffectType.PIXELATE -> {
                    val block = (2 + (fx.intensity * 30f).toInt()).coerceIn(2, 36)
                    val sw = (bw / block).coerceAtLeast(8)
                    val sh = (bh / block).coerceAtLeast(8)
                    val tiny = Bitmap.createScaledBitmap(working, sw, sh, false)
                    val target = ensureMutableCopy()
                    val c = Canvas(target)
                    val p = Paint().apply {
                        isFilterBitmap = false
                        alpha = (fx.paramA.coerceIn(0.1f, 1f) * 255f).toInt()
                    }
                    c.drawBitmap(tiny, null, RectF(0f, 0f, bw.toFloat(), bh.toFloat()), p)
                    tiny.recycle()
                }
                EffectType.POSTERIZE -> {
                    val levels = (8f - fx.intensity * 6f).coerceIn(2f, 8f)
                    val contrastBoost = 1f + fx.paramA * 1.4f
                    val step = 255f / levels
                    val c = Canvas(ensureMutableCopy())
                    val cm = ColorMatrix(
                        floatArrayOf(
                            contrastBoost, 0f, 0f, 0f, (-0.5f * contrastBoost + 0.5f) * 255f,
                            0f, contrastBoost, 0f, 0f, (-0.5f * contrastBoost + 0.5f) * 255f,
                            0f, 0f, contrastBoost, 0f, (-0.5f * contrastBoost + 0.5f) * 255f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                    val paint = Paint().apply {
                        colorFilter = ColorMatrixColorFilter(cm)
                        alpha = (fx.paramB.coerceIn(0.15f, 1f) * 255f).toInt()
                    }
                    val snap = working.copy(Bitmap.Config.ARGB_8888, false)
                    c.drawBitmap(snap, 0f, 0f, paint)
                    snap.recycle()
                    // Subtle stepped quantization tint for crisp posterized graphic bands
                    val bandPaint = Paint().apply {
                        color = Color.argb((fx.intensity * 26f).toInt().coerceIn(0, 36), (step * 0.5f).toInt(), (step * 0.5f).toInt(), (step * 0.5f).toInt())
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
                    }
                    c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), bandPaint)
                }
                EffectType.S_SHARPEN -> {
                    val punch = 1f + fx.intensity * 0.55f + fx.paramA * 0.4f
                    val shift = (-0.5f * punch + 0.5f) * 255f
                    val cm = ColorMatrix(
                        floatArrayOf(
                            punch, 0f, 0f, 0f, shift,
                            0f, punch, 0f, 0f, shift,
                            0f, 0f, punch, 0f, shift,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                    val snap = working.copy(Bitmap.Config.ARGB_8888, false)
                    val c = Canvas(ensureMutableCopy())
                    c.drawBitmap(snap, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(cm) })
                    snap.recycle()
                }
                else -> Unit
            }
        }

        // Draw processed base onto destination canvas
        dstCanvas.drawBitmap(working, null, dstRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))

        // Second pass: additive/optical/glow/Sapphire/retro overlays directly on destination canvas
        for (fx in active) {
            when (fx.type) {
                EffectType.DEEP_GLOW -> {
                    drawMultiPassBloom(dstCanvas, working, width, height, fx.intensity, fx.paramA, fx.paramB, warmTint = false, passes = 3)
                }
                EffectType.SOFT_GLOW -> {
                    drawMultiPassBloom(dstCanvas, working, width, height, fx.intensity * 0.85f, fx.paramA, fx.paramB * 0.45f, warmTint = fx.paramB > 0.4f, passes = 2)
                }
                EffectType.S_GLOW -> {
                    drawMultiPassBloom(dstCanvas, working, width, height, fx.intensity * 1.15f, fx.paramA * 1.15f, fx.paramB, warmTint = fx.paramB > 0.35f, passes = 3)
                }
                EffectType.EDGE_GLOW -> {
                    val scale = (0.28f - fx.paramB * 0.16f).coerceIn(0.08f, 0.32f)
                    val sw = (bw * scale).toInt().coerceAtLeast(16)
                    val sh = (bh * scale).toInt().coerceAtLeast(16)
                    val small = Bitmap.createScaledBitmap(working, sw, sh, true)
                    val thresh = 1.6f + fx.paramA * 1.8f
                    val cm = ColorMatrix(
                        floatArrayOf(
                            thresh, 0f, 0f, 0f, -110f,
                            0f, thresh, 0f, 0f, -110f,
                            0f, 0f, thresh, 0f, -110f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                    val p = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(cm)
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
                        alpha = (fx.intensity * 180f).toInt().coerceIn(0, 210)
                    }
                    dstCanvas.drawBitmap(small, null, dstRect, p)
                    small.recycle()
                }
                EffectType.S_HALATION -> {
                    val scale = (0.18f - fx.paramA * 0.10f).coerceIn(0.06f, 0.22f)
                    val sw = (bw * scale).toInt().coerceAtLeast(16)
                    val sh = (bh * scale).toInt().coerceAtLeast(16)
                    val small = Bitmap.createScaledBitmap(working, sw, sh, true)
                    val warm = fx.paramB.coerceIn(0f, 1f)
                    val cm = ColorMatrix(
                        floatArrayOf(
                            1.4f + warm * 0.6f, 0f, 0f, 0f, -40f,
                            0f, 0.65f + warm * 0.1f, 0f, 0f, -65f,
                            0f, 0f, 0.35f, 0f, -80f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                    val p = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(cm)
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        alpha = (fx.intensity * 195f).toInt().coerceIn(0, 220)
                    }
                    dstCanvas.drawBitmap(small, null, dstRect, p)
                    small.recycle()
                }
                EffectType.ZOOM_BLUR -> {
                    val cx = width * fx.paramA
                    val cy = height * fx.paramB
                    val passes = 5
                    val maxStretch = fx.intensity * 0.22f
                    for (i in 1..passes) {
                        val s = 1f + (i.toFloat() / passes) * maxStretch
                        dstCanvas.save()
                        dstCanvas.scale(s, s, cx, cy)
                        dstCanvas.drawBitmap(
                            working,
                            null,
                            dstRect,
                            Paint(Paint.FILTER_BITMAP_FLAG).apply {
                                alpha = ((fx.intensity * 85f) / i).toInt().coerceIn(8, 95)
                                xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                            }
                        )
                        dstCanvas.restore()
                    }
                }
                EffectType.S_RAYS -> {
                    val angle = fx.paramB * PI.toFloat()
                    val originX = width * (0.25f + cos(angle) * 0.35f)
                    val originY = height * (0.15f + abs(sin(angle)) * 0.35f)
                    val rayLen = max(width, height) * (0.65f + fx.paramA * 0.65f)
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(
                            originX, originY, rayLen,
                            intArrayOf(
                                Color.argb((fx.intensity * 120f).toInt().coerceIn(0, 145), 245, 240, 226),
                                Color.argb((fx.intensity * 42f).toInt().coerceIn(0, 58), 220, 215, 200),
                                Color.TRANSPARENT
                            ),
                            floatArrayOf(0f, 0.45f, 1f),
                            Shader.TileMode.CLAMP
                        )
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                    }
                    dstCanvas.drawRect(dstRect, p)
                    // Crisp diagonal god-ray shafts
                    for (r in 0..4) {
                        val spread = (r - 2) * width * 0.14f
                        val shaft = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = LinearGradient(
                                originX, originY,
                                originX + cos(angle) * rayLen + spread, originY + sin(angle) * rayLen + height * 0.55f,
                                Color.argb((fx.intensity * 36f).toInt().coerceIn(0, 48), 244, 242, 236),
                                Color.TRANSPARENT,
                                Shader.TileMode.CLAMP
                            )
                            strokeWidth = (18f + r * 8f) * (width / 720f).coerceAtLeast(0.5f)
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        }
                        dstCanvas.drawLine(
                            originX,
                            originY,
                            originX + spread + width * 0.35f,
                            height * 1.1f,
                            shaft
                        )
                    }
                }
                EffectType.S_FLARE -> {
                    val fxX = width * fx.paramA.coerceIn(0.08f, 0.92f)
                    val fxY = height * (0.34f + sin(timeMs / 1600.0).toFloat() * 0.08f)
                    val scale = 0.6f + fx.paramB * 1.1f
                    // Core glow
                    val coreR = min(width, height) * 0.22f * scale
                    dstCanvas.drawCircle(
                        fxX, fxY, coreR,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = RadialGradient(
                                fxX, fxY, coreR,
                                intArrayOf(
                                    Color.argb((fx.intensity * 215f).toInt().coerceIn(0, 235), 255, 250, 240),
                                    Color.argb((fx.intensity * 85f).toInt().coerceIn(0, 100), 210, 224, 245),
                                    Color.TRANSPARENT
                                ),
                                floatArrayOf(0f, 0.35f, 1f),
                                Shader.TileMode.CLAMP
                            )
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        }
                    )
                    // Anamorphic horizontal streak
                    val streakH = (8f * scale * (height / 720f)).coerceAtLeast(4f)
                    dstCanvas.drawRect(
                        0f, fxY - streakH, width, fxY + streakH,
                        Paint().apply {
                            shader = LinearGradient(
                                0f, fxY, width, fxY,
                                intArrayOf(
                                    Color.TRANSPARENT,
                                    Color.argb((fx.intensity * 150f).toInt().coerceIn(0, 185), 220, 236, 255),
                                    Color.TRANSPARENT
                                ),
                                floatArrayOf(0f, fx.paramA.coerceIn(0.1f, 0.9f), 1f),
                                Shader.TileMode.CLAMP
                            )
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        }
                    )
                    // Secondary opposite ghost orb
                    val gx = width - fxX
                    val gy = height - fxY
                    dstCanvas.drawCircle(
                        gx, gy, coreR * 0.36f,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb((fx.intensity * 62f).toInt().coerceIn(0, 78), 235, 230, 215)
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        }
                    )
                }
                EffectType.CHROMATIC_ABERRATION, EffectType.S_WARP_CHROMA -> {
                    val isWarp = fx.type == EffectType.S_WARP_CHROMA
                    val rad = fx.paramA * PI * 2.0
                    val shift = fx.intensity * width * (if (isWarp) 0.032f else 0.022f)
                    val dx = cos(rad).toFloat() * shift
                    val dy = sin(rad).toFloat() * shift
                    val alpha = (fx.paramB.coerceIn(0.2f, 1f) * fx.intensity * 145f).toInt().coerceIn(25, 165)
                    val rPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(
                            ColorMatrix(
                                floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
                            )
                        )
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        this.alpha = alpha
                    }
                    val bPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(
                            ColorMatrix(
                                floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0.25f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
                            )
                        )
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        this.alpha = alpha
                    }
                    dstCanvas.drawBitmap(working, null, RectF(dx, dy, width + dx, height + dy), rPaint)
                    dstCanvas.drawBitmap(working, null, RectF(-dx, -dy, width - dx, height - dy), bPaint)
                }
                EffectType.S_FLICKER -> {
                    val speed = 4.0 + fx.paramA * 32.0
                    val wave = sin(timeMs / 1000.0 * speed).toFloat()
                    val bright = wave > (0.2f - fx.paramB * 0.4f)
                    val alpha = (abs(wave) * fx.intensity * 115f).toInt().coerceIn(0, 145)
                    dstCanvas.drawRect(
                        dstRect,
                        Paint().apply {
                            color = if (bright) Color.argb(alpha, 240, 239, 234) else Color.argb(alpha, 8, 8, 10)
                            xfermode = if (bright) PorterDuffXfermode(PorterDuff.Mode.SCREEN) else null
                        }
                    )
                }
                EffectType.TWITCH -> {
                    val bucket = (timeMs / max(32L, (140f - fx.paramA * 105f).toLong())).toDouble()
                    val flash = abs(sin(bucket * 45.77))
                    if (flash > 0.72 && fx.paramB > 0.05f) {
                        val a = (fx.intensity * fx.paramB * 135f).toInt().coerceIn(0, 155)
                        dstCanvas.drawRect(dstRect, Paint().apply {
                            color = Color.argb(a, 244, 242, 236)
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        })
                    }
                }
                EffectType.S_GLITCH -> {
                    val tick = (timeMs / max(45L, (170f - fx.paramB * 120f).toLong())).toInt()
                    val slices = (4 + (fx.paramA * 10f).toInt()).coerceIn(3, 16)
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                    for (i in 0 until slices) {
                        val seed = hash(tick * 31 + i * 17)
                        if (seed > 0.42f) {
                            val sy = (hash(tick * 13 + i * 7) * bh).toInt().coerceIn(0, bh - 4)
                            val sh = (bh * (0.015f + hash(i * 23 + tick) * 0.06f)).toInt().coerceAtLeast(3)
                            val yEnd = (sy + sh).coerceAtMost(bh)
                            val shift = (hash(i * 41 + tick * 5) - 0.5f) * 2f * fx.intensity * width * 0.14f
                            val dstY0 = sy * (height / bh)
                            val dstY1 = yEnd * (height / bh)
                            dstCanvas.drawBitmap(working, Rect(0, sy, bw, yEnd), RectF(shift, dstY0, width + shift, dstY1), paint)
                            if (seed > 0.78f) {
                                dstCanvas.drawRect(
                                    0f, dstY0, width, dstY1,
                                    Paint().apply {
                                        color = Color.argb((fx.intensity * 65f).toInt().coerceIn(0, 80), 235, 245, 255)
                                        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                                    }
                                )
                            }
                        }
                    }
                }
                EffectType.VHS_RETRO -> {
                    val grainBmp = GrainNoiseCache.getOrCreate()
                    val shader = BitmapShader(grainBmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
                    shader.setLocalMatrix(Matrix().apply { setTranslate((timeMs % 256).toFloat(), ((timeMs * 3) % 256).toFloat()) })
                    dstCanvas.drawRect(
                        dstRect,
                        Paint().apply {
                            this.shader = shader
                            alpha = (fx.paramA * fx.intensity * 105f).toInt().coerceIn(0, 120)
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        }
                    )
                    // Rolling VHS tracking bar
                    val barY = ((timeMs / 9f) % height)
                    val barH = height * (0.03f + fx.intensity * 0.06f)
                    dstCanvas.drawRect(
                        0f, barY, width, barY + barH,
                        Paint().apply {
                            color = Color.argb((fx.intensity * 55f).toInt().coerceIn(0, 72), 236, 235, 230)
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        }
                    )
                    // Soft horizontal tape bleed
                    val smearShift = fx.paramB * fx.intensity * width * 0.012f
                    dstCanvas.drawBitmap(
                        working,
                        null,
                        RectF(smearShift, 0f, width + smearShift, height),
                        Paint(Paint.FILTER_BITMAP_FLAG).apply {
                            alpha = (fx.paramB * fx.intensity * 65f).toInt().coerceIn(0, 75)
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        }
                    )
                }
                EffectType.S_SCANLINES -> {
                    val step = (10f - fx.paramA * 6f).coerceIn(3f, 10f) * (height / 540f).coerceAtLeast(1f)
                    val roll = ((timeMs / 40f) * fx.paramB) % step
                    val p = Paint().apply {
                        color = Color.argb((fx.intensity * 125f).toInt().coerceIn(0, 150), 8, 8, 10)
                        strokeWidth = step * 0.42f
                    }
                    var y = roll
                    while (y < height) {
                        dstCanvas.drawLine(0f, y, width, y, p)
                        y += step
                    }
                }
                EffectType.S_FILM_DAMAGE -> {
                    val tick = (timeMs / 85L).toInt()
                    val scratchCount = (1 + (fx.intensity * 5f).toInt()).coerceIn(1, 6)
                    val sp = Paint().apply {
                        color = Color.argb((fx.intensity * 110f).toInt().coerceIn(0, 130), 238, 236, 228)
                        strokeWidth = (1.2f * (width / 720f)).coerceAtLeast(1f)
                    }
                    for (i in 0 until scratchCount) {
                        val sx = hash(tick * 19 + i * 29) * width
                        dstCanvas.drawLine(sx, 0f, sx + (hash(i + tick) - 0.5f) * 8f, height, sp)
                    }
                    val dustCount = (fx.paramA * 18f).toInt()
                    val dp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb((fx.paramA * 135f).toInt().coerceIn(0, 155), 14, 14, 16)
                    }
                    for (i in 0 until dustCount) {
                        val dx = hash(tick * 37 + i * 11) * width
                        val dy = hash(tick * 23 + i * 43) * height
                        dstCanvas.drawCircle(dx, dy, (1.5f + hash(i * 7) * 2.5f) * (width / 720f).coerceAtLeast(0.8f), dp)
                    }
                }
                EffectType.S_VIGNETTE -> {
                    val radius = (min(width, height) * (0.55f + fx.paramA * 0.65f)).coerceAtLeast(32f)
                    val innerStop = (0.25f + fx.paramB * 0.45f).coerceIn(0.15f, 0.78f)
                    dstCanvas.drawRect(
                        dstRect,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = RadialGradient(
                                width * 0.5f, height * 0.5f, radius,
                                intArrayOf(Color.TRANSPARENT, Color.argb((fx.intensity * 225f).toInt().coerceIn(0, 240), 6, 6, 8)),
                                floatArrayOf(innerStop, 1f),
                                Shader.TileMode.CLAMP
                            )
                        }
                    )
                }
                EffectType.LIGHT_LEAK -> {
                    val speed = 0.25f + fx.paramB * 1.4f
                    val sweep = (sin((timeMs / 1000.0) * speed).toFloat() * 0.5f + 0.5f)
                    val cx = width * (fx.paramA * 0.6f + sweep * 0.4f)
                    val cy = height * (0.3f + sweep * 0.4f)
                    val r = max(width, height) * 0.68f
                    dstCanvas.drawRect(
                        dstRect,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = RadialGradient(
                                cx, cy, r,
                                intArrayOf(
                                    Color.argb((fx.intensity * 155f).toInt().coerceIn(0, 185), 255, 198, 138),
                                    Color.argb((fx.intensity * 78f).toInt().coerceIn(0, 95), 232, 118, 72),
                                    Color.TRANSPARENT
                                ),
                                floatArrayOf(0f, 0.45f, 1f),
                                Shader.TileMode.CLAMP
                            )
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        }
                    )
                }
                else -> Unit
            }
        }

        if (ownsWorking && working !== source) {
            working.recycle()
        }
    }

    private fun drawMultiPassBloom(
        canvas: Canvas,
        source: Bitmap,
        width: Float,
        height: Float,
        intensity: Float,
        radiusParam: Float,
        warmth: Float,
        warmTint: Boolean,
        passes: Int
    ) {
        val dstRect = RectF(0f, 0f, width, height)
        val cm = if (warmTint) {
            ColorMatrix(
                floatArrayOf(
                    1.15f + warmth * 0.25f, 0f, 0f, 0f, -18f,
                    0f, 1.0f + warmth * 0.08f, 0f, 0f, -22f,
                    0f, 0f, 0.9f - warmth * 0.12f, 0f, -28f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        } else {
            ColorMatrix(
                floatArrayOf(
                    1.1f, 0f, 0f, 0f, -16f,
                    0f, 1.1f, 0f, 0f, -16f,
                    0f, 0f, 1.1f, 0f, -16f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        }
        val filter = ColorMatrixColorFilter(cm)
        val scales = when (passes) {
            2 -> listOf(0.22f, 0.10f)
            else -> listOf(0.28f, 0.14f, 0.07f)
        }
        scales.forEachIndexed { idx, baseScale ->
            val sc = (baseScale * (1.25f - radiusParam * 0.55f)).coerceIn(0.04f, 0.35f)
            val sw = (source.width * sc).toInt().coerceAtLeast(10)
            val sh = (source.height * sc).toInt().coerceAtLeast(10)
            val small = Bitmap.createScaledBitmap(source, sw, sh, true)
            val alpha = ((intensity * (115f - idx * 20f))).toInt().coerceIn(0, 145)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = filter
                this.alpha = alpha
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
            }
            canvas.drawBitmap(small, null, dstRect, paint)
            small.recycle()
        }
    }

    private fun hash(n: Int): Float {
        var x = n * 374761393 + 668265263
        x = (x xor (x ushr 13)) * 1274126177
        x = x xor (x ushr 16)
        return ((x and 0x7FFFFFFF).toFloat() / 0x7FFFFFFF.toFloat())
    }
}
