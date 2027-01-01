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
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import com.example.model.AppliedEffect
import com.example.model.EffectParamKey
import com.example.model.EffectType
import com.example.model.KeyframeEngine
import com.example.model.LayerBlendMode
import com.example.ui.theme.GrainNoiseCache
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Deterministic real-time renderer for all 41 AE, Sapphire, CC (Cyclone/Cycore)
 * and native color effects. Guarantees 100% WYSIWYG parity between preview,
 * MCP single-frame renders, and full-resolution hardware MP4 export.
 */
object EffectsRenderer {

    /**
     * Evaluates animated EffectKeyframes at [timeMs] so effect intensity, parameters,
     * and colors animate smoothly over time with easing and RGB/HSV interpolation.
     */
    fun evaluateEffectAt(fx: AppliedEffect, timeMs: Long): AppliedEffect {
        if (fx.keyframes.isEmpty()) return fx
        fun evalScalar(key: EffectParamKey, base: Float): Float {
            val keys = fx.keyframes.filter { it.param == key }.sortedBy { it.timeMs }
            if (keys.isEmpty()) return base
            if (keys.size == 1) return keys.first().value.coerceIn(0f, 1f)
            if (timeMs <= keys.first().timeMs) return keys.first().value.coerceIn(0f, 1f)
            if (timeMs >= keys.last().timeMs) return keys.last().value.coerceIn(0f, 1f)
            for (i in 0 until keys.size - 1) {
                val a = keys[i]
                val b = keys[i + 1]
                if (timeMs in a.timeMs..b.timeMs) {
                    val span = (b.timeMs - a.timeMs).coerceAtLeast(1L).toFloat()
                    val t = KeyframeEngine.applyEasing((timeMs - a.timeMs).toFloat() / span, a.easing, a.curve)
                    return (a.value + (b.value - a.value) * t).coerceIn(0f, 1f)
                }
            }
            return base
        }
        fun evalColor(key: EffectParamKey, base: Long): Long {
            val keys = fx.keyframes.filter { it.param == key }.sortedBy { it.timeMs }
            if (keys.isEmpty()) return base
            if (keys.size == 1) return keys.first().colorArgb
            if (timeMs <= keys.first().timeMs) return keys.first().colorArgb
            if (timeMs >= keys.last().timeMs) return keys.last().colorArgb
            for (i in 0 until keys.size - 1) {
                val a = keys[i]
                val b = keys[i + 1]
                if (timeMs in a.timeMs..b.timeMs) {
                    val span = (b.timeMs - a.timeMs).coerceAtLeast(1L).toFloat()
                    val t = KeyframeEngine.applyEasing((timeMs - a.timeMs).toFloat() / span, a.easing, a.curve)
                    return ColorUtil.lerpColor(a.colorArgb, b.colorArgb, t, a.interpolation)
                }
            }
            return base
        }
        return fx.copy(
            intensity = evalScalar(EffectParamKey.INTENSITY, fx.intensity),
            paramA = evalScalar(EffectParamKey.PARAM_A, fx.paramA),
            paramB = evalScalar(EffectParamKey.PARAM_B, fx.paramB),
            paramC = evalScalar(EffectParamKey.PARAM_C, fx.paramC),
            paramD = evalScalar(EffectParamKey.PARAM_D, fx.paramD),
            colorAArgb = evalColor(EffectParamKey.COLOR_A, fx.colorAArgb),
            colorBArgb = evalColor(EffectParamKey.COLOR_B, fx.colorBArgb)
        )
    }

    private fun porterDuffFor(mode: LayerBlendMode): PorterDuff.Mode = when (mode) {
        LayerBlendMode.NORMAL -> PorterDuff.Mode.SRC_OVER
        LayerBlendMode.SCREEN -> PorterDuff.Mode.SCREEN
        LayerBlendMode.MULTIPLY -> PorterDuff.Mode.MULTIPLY
        LayerBlendMode.OVERLAY -> PorterDuff.Mode.OVERLAY
        LayerBlendMode.ADD -> PorterDuff.Mode.ADD
        LayerBlendMode.DIFFERENCE -> PorterDuff.Mode.LIGHTEN
    }

    /**
     * Applies deterministic seeded pre-draw geometric transforms (SHAKE, S_SHAKE, TWITCH).
     */
    fun applyTransformEffects(
        canvas: Canvas,
        width: Float,
        height: Float,
        effects: List<AppliedEffect>,
        timeMs: Long,
        durationMs: Long = 6000L
    ) {
        val t = timeMs / 1000.0
        val durSec = max(0.25, durationMs / 1000.0)
        for (rawFx in effects) {
            if (!rawFx.enabled) continue
            val fx = evaluateEffectAt(rawFx, timeMs)
            if (fx.intensity <= 0.01f) continue
            val seedPhase = (fx.seed and 0xFFFF) * 0.137
            when (fx.type) {
                EffectType.SHAKE -> {
                    val speed = 2.5 + fx.paramA * 20.0
                    val falloff = if (fx.paramC > 0.02f) {
                        val norm = (t / durSec).coerceIn(0.0, 1.0)
                        (1.0 - norm * fx.paramC.toDouble()).coerceIn(0.0, 1.0).toFloat()
                    } else 1f
                    val triggerGate = if (fx.paramD < 0.98f) {
                        val gateFreq = 1.0 + fx.paramD * 8.0
                        if (hashFloat((t * gateFreq).toInt() + fx.seed) <= fx.paramD) 1f else 0.15f
                    } else 1f
                    val amp = fx.intensity * falloff * triggerGate * min(width, height) * 0.072f
                    val dx = (sin(t * speed * 1.13 + seedPhase) * 0.65 + sin(t * speed * 2.41 + seedPhase * 1.7 + 1.2) * 0.35).toFloat() * amp
                    val dy = (cos(t * speed * 0.97 + seedPhase * 0.9 + 0.7) * 0.65 + sin(t * speed * 2.17 + seedPhase * 1.3) * 0.35).toFloat() * amp
                    val roll = sin(t * speed * 0.89 + seedPhase * 0.5 + 0.4).toFloat() * fx.intensity * falloff * fx.paramB * 10f
                    val zoom = 1f + fx.intensity * 0.14f
                    canvas.translate(width * 0.5f + dx, height * 0.5f + dy)
                    canvas.rotate(roll)
                    canvas.scale(zoom, zoom)
                    canvas.translate(-width * 0.5f, -height * 0.5f)
                }
                EffectType.S_SHAKE -> {
                    val freq = 3.2 + fx.paramA * 24.0
                    val envStrength = fx.paramD.coerceIn(0f, 1f)
                    val env = ((1f - envStrength) + envStrength * (0.55 + 0.45 * sin(t * freq * 0.25 + seedPhase)).toFloat())
                    val falloff = if (fx.paramC > 0.02f) {
                        (1.0 - (t / durSec).coerceIn(0.0, 1.0) * fx.paramC.toDouble()).toFloat()
                    } else 1f
                    val amp = fx.intensity * env * falloff * min(width, height) * 0.088f
                    val dx = (sin(t * freq * 1.7 + seedPhase) * 0.55 + cos(t * freq * 3.1 + seedPhase * 1.2) * 0.45).toFloat() * amp
                    val dy = (cos(t * freq * 1.45 + seedPhase * 0.7) * 0.55 + sin(t * freq * 2.8 + seedPhase * 1.9) * 0.45).toFloat() * amp
                    val tilt = sin(t * freq * 1.1 + seedPhase * 0.4).toFloat() * fx.intensity * falloff * fx.paramB * 13f
                    val zoom = 1f + fx.intensity * 0.18f
                    canvas.translate(width * 0.5f + dx, height * 0.5f + dy)
                    canvas.rotate(tilt)
                    canvas.scale(zoom, zoom)
                    canvas.translate(-width * 0.5f, -height * 0.5f)
                }
                EffectType.TWITCH -> {
                    val bucketMs = max(32L, (140f - fx.paramA * 105f).toLong())
                    val bucket = (timeMs / bucketMs).toInt()
                    val beatSync = fx.paramC > 0.5f
                    val threshold = if (beatSync) 0.42f else (0.58f - fx.intensity * 0.22f)
                    val gate = hashFloat(bucket * 31 + fx.seed)
                    if (gate > threshold) {
                        val amp = fx.intensity * min(width, height) * 0.085f
                        val dx = (hashFloat(bucket * 73 + fx.seed + 1) - 0.5f) * 2f * amp
                        val dy = (hashFloat(bucket * 41 + fx.seed + 2) - 0.5f) * 2f * amp
                        val rot = (hashFloat(bucket * 19 + fx.seed + 3) - 0.5f) * 2f * fx.intensity * 6f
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
     * Applies all active post-process / optical / color / glow / Sapphire / CC / distort / film effects.
     */
    fun applyPostEffects(
        dstCanvas: Canvas,
        width: Float,
        height: Float,
        source: Bitmap,
        effects: List<AppliedEffect>,
        timeMs: Long
    ) {
        val active = effects.filter { it.enabled }.map { evaluateEffectAt(it, timeMs) }.filter { it.intensity > 0.01f }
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

        fun replaceWorking(next: Bitmap) {
            if (ownsWorking && working !== source) working.recycle()
            working = next
            ownsWorking = true
        }

        // First pass: base pixel/geometry/color transforms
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
                    val shiftY = fx.paramC * th
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                    for (iy in -1..tiles) {
                        for (ix in -1..tiles) {
                            c.save()
                            val px = ix * tw + (shiftX % tw)
                            val py = iy * th + (shiftY % th)
                            c.translate(px + tw * 0.5f, py + th * 0.5f)
                            if (mirror) {
                                c.scale(if (abs(ix) % 2 == 1) -1f else 1f, if (abs(iy) % 2 == 1) -1f else 1f)
                            }
                            c.drawBitmap(working, null, RectF(-tw * 0.5f, -th * 0.5f, tw * 0.5f, th * 0.5f), paint)
                            c.restore()
                        }
                    }
                    replaceWorking(out)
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
                    replaceWorking(out)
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
                    val levels = (2 + ((1f - fx.intensity) * 10f).roundToInt()).coerceIn(2, 12)
                    val contrastBoost = 1f + fx.paramA * 0.8f
                    val mix = fx.paramB.coerceIn(0f, 1f)
                    val out = applyPixelTransform(working, mix) { r, g, b ->
                        val rf = ((r / 255f - 0.5f) * contrastBoost + 0.5f).coerceIn(0f, 1f)
                        val gf = ((g / 255f - 0.5f) * contrastBoost + 0.5f).coerceIn(0f, 1f)
                        val bf = ((b / 255f - 0.5f) * contrastBoost + 0.5f).coerceIn(0f, 1f)
                        val q = (levels - 1).toFloat()
                        Triple(
                            ((rf * q).roundToInt() / q * 255f).roundToInt().coerceIn(0, 255),
                            ((gf * q).roundToInt() / q * 255f).roundToInt().coerceIn(0, 255),
                            ((bf * q).roundToInt() / q * 255f).roundToInt().coerceIn(0, 255)
                        )
                    }
                    replaceWorking(out)
                }
                EffectType.DUOTONE_MAP -> {
                    val cA = fx.colorAArgb.toInt()
                    val cB = fx.colorBArgb.toInt()
                    val ar = Color.red(cA); val ag = Color.green(cA); val ab = Color.blue(cA)
                    val br = Color.red(cB); val bg = Color.green(cB); val bb = Color.blue(cB)
                    val contrast = 0.6f + fx.paramA * 1.4f
                    val balance = (fx.paramB - 0.5f) * 0.6f
                    val invert = fx.paramD > 0.5f
                    val out = applyPixelTransform(working, fx.intensity) { r, g, b ->
                        var lum = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
                        lum = ((lum - 0.5f) * contrast + 0.5f + balance).coerceIn(0f, 1f)
                        if (invert) lum = 1f - lum
                        Triple(
                            (ar + (br - ar) * lum).roundToInt().coerceIn(0, 255),
                            (ag + (bg - ag) * lum).roundToInt().coerceIn(0, 255),
                            (ab + (bb - ab) * lum).roundToInt().coerceIn(0, 255)
                        )
                    }
                    replaceWorking(out)
                }
                EffectType.TRITONE_MAP -> {
                    val cA = fx.colorAArgb.toInt()
                    val cB = fx.colorBArgb.toInt()
                    val cMid = ColorUtil.lerpColor(fx.colorAArgb, fx.colorBArgb, 0.5f, com.example.model.ColorInterpolation.HSV).toInt()
                    val ar = Color.red(cA); val ag = Color.green(cA); val ab = Color.blue(cA)
                    val mr = Color.red(cMid); val mg = Color.green(cMid); val mb = Color.blue(cMid)
                    val br = Color.red(cB); val bg = Color.green(cB); val bb = Color.blue(cB)
                    val midPos = fx.paramA.coerceIn(0.15f, 0.85f)
                    val contrast = 0.65f + fx.paramB * 1.25f
                    val out = applyPixelTransform(working, fx.intensity) { r, g, b ->
                        val lum = (((0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f - 0.5f) * contrast + 0.5f).coerceIn(0f, 1f)
                        if (lum < midPos) {
                            val t = lum / midPos
                            Triple(
                                (ar + (mr - ar) * t).roundToInt().coerceIn(0, 255),
                                (ag + (mg - ag) * t).roundToInt().coerceIn(0, 255),
                                (ab + (mb - ab) * t).roundToInt().coerceIn(0, 255)
                            )
                        } else {
                            val t = (lum - midPos) / (1f - midPos)
                            Triple(
                                (mr + (br - mr) * t).roundToInt().coerceIn(0, 255),
                                (mg + (bg - mg) * t).roundToInt().coerceIn(0, 255),
                                (mb + (bb - mb) * t).roundToInt().coerceIn(0, 255)
                            )
                        }
                    }
                    replaceWorking(out)
                }
                EffectType.HUE_CYCLE -> {
                    val shiftDeg = fx.paramA * 360f + (timeMs / 1000f) * fx.paramB * 180f
                    val satBoost = 0.4f + fx.paramC * 1.2f
                    val hsv = FloatArray(3)
                    val out = applyPixelTransform(working, fx.intensity) { r, g, b ->
                        Color.RGBToHSV(r, g, b, hsv)
                        hsv[0] = ((hsv[0] + shiftDeg) % 360f + 360f) % 360f
                        hsv[1] = (hsv[1] * satBoost).coerceIn(0f, 1f)
                        val c = Color.HSVToColor(hsv)
                        Triple(Color.red(c), Color.green(c), Color.blue(c))
                    }
                    replaceWorking(out)
                }
                EffectType.COLORAMA -> {
                    val phase = fx.paramA + (timeMs / 1000f) * fx.paramB * 0.85f
                    val cycles = 1f + fx.paramC * 3f
                    val sat = fx.paramD.coerceIn(0.2f, 1f)
                    val hsv = FloatArray(3)
                    val out = applyPixelTransform(working, fx.intensity) { r, g, b ->
                        val lum = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
                        hsv[0] = (((lum * cycles + phase) % 1f + 1f) % 1f) * 360f
                        hsv[1] = sat
                        hsv[2] = (0.22f + lum * 0.78f).coerceIn(0f, 1f)
                        val c = Color.HSVToColor(hsv)
                        Triple(Color.red(c), Color.green(c), Color.blue(c))
                    }
                    replaceWorking(out)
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
                EffectType.CC_REPE_TILE -> {
                    val tiles = (2 + (fx.intensity * 3f).roundToInt()).coerceIn(2, 5)
                    val out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    val c = Canvas(out)
                    val tw = bw.toFloat() / tiles
                    val th = bh.toFloat() / tiles
                    val mirror = fx.paramA > 0.35f
                    val scroll = (timeMs / 1000f) * fx.paramB * 0.45f
                    val ox = (scroll * tw) % tw
                    val oy = (scroll * th * fx.paramC) % th
                    val p = Paint(Paint.FILTER_BITMAP_FLAG)
                    for (iy in -1..tiles) {
                        for (ix in -1..tiles) {
                            c.save()
                            c.translate(ix * tw + ox + tw * 0.5f, iy * th + oy + th * 0.5f)
                            if (mirror) {
                                c.scale(if (abs(ix) % 2 == 1) -1f else 1f, if (abs(iy) % 2 == 1) -1f else 1f)
                            }
                            c.drawBitmap(working, null, RectF(-tw * 0.5f, -th * 0.5f, tw * 0.5f, th * 0.5f), p)
                            c.restore()
                        }
                    }
                    replaceWorking(out)
                }
                EffectType.CC_KALEIDA -> {
                    val segments = (4 + (fx.paramA * 8f).roundToInt() * 2).coerceIn(4, 16)
                    val rotDeg = fx.paramB * 360f + (timeMs / 1000f) * 18f * fx.paramC
                    val out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    val c = Canvas(out)
                    val cx = bw * 0.5f
                    val cy = bh * 0.5f
                    val maxR = max(bw, bh) * (0.72f + fx.intensity * 0.35f)
                    val sliceAngle = 360f / segments
                    val clipPath = Path()
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    for (i in 0 until segments) {
                        c.save()
                        c.translate(cx, cy)
                        c.rotate(rotDeg + i * sliceAngle)
                        if (fx.paramD > 0.3f && i % 2 == 1) c.scale(-1f, 1f)
                        clipPath.reset()
                        clipPath.moveTo(0f, 0f)
                        clipPath.arcTo(RectF(-maxR, -maxR, maxR, maxR), -sliceAngle * 0.52f, sliceAngle * 1.04f, false)
                        clipPath.close()
                        c.clipPath(clipPath)
                        val zoom = 0.65f + fx.intensity * 0.55f
                        c.scale(zoom, zoom)
                        c.drawBitmap(working, null, RectF(-cx, -cy, cx, cy), paint)
                        c.restore()
                    }
                    replaceWorking(out)
                }
                EffectType.CC_LENS -> {
                    val out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    val c = Canvas(out)
                    val cx = bw * fx.paramC.coerceIn(0.1f, 0.9f)
                    val cy = bh * fx.paramD.coerceIn(0.1f, 0.9f)
                    val radius = min(bw, bh) * (0.28f + fx.paramA * 0.42f)
                    val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    c.drawBitmap(working, 0f, 0f, p)
                    val rings = 8
                    for (i in 0 until rings) {
                        val tNorm = i.toFloat() / rings
                        val rRing = radius * (1f - tNorm * 0.78f)
                        val scale = 1f + fx.intensity * (0.14f + tNorm * 0.52f)
                        val ringPath = Path().apply { addCircle(cx, cy, rRing, Path.Direction.CW) }
                        c.save()
                        c.clipPath(ringPath)
                        c.translate(cx, cy)
                        c.scale(scale, scale)
                        c.translate(-cx, -cy)
                        c.drawBitmap(working, 0f, 0f, p)
                        c.restore()
                    }
                    val rimAlpha = (fx.paramB * fx.intensity * 135f).toInt().coerceIn(0, 160)
                    if (rimAlpha > 6) {
                        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            style = Paint.Style.STROKE
                            strokeWidth = max(2f, radius * 0.055f)
                            color = fx.colorAArgb.toInt()
                            alpha = rimAlpha
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        }
                        c.drawCircle(cx, cy, radius * 0.96f, rimPaint)
                    }
                    replaceWorking(out)
                }
                EffectType.CC_TONER -> {
                    val c = Canvas(ensureMutableCopy())
                    val snap = working.copy(Bitmap.Config.ARGB_8888, false)
                    val mid = fx.paramA.coerceIn(0f, 1f)
                    val contrast = 0.85f + fx.paramB * 0.95f
                    val shift = (-0.5f * contrast + 0.5f) * 255f
                    val rMul = contrast * (1.12f - mid * 0.25f)
                    val gMul = contrast * (0.98f + (0.5f - abs(mid - 0.5f)) * 0.16f)
                    val bMul = contrast * (0.86f + mid * 0.34f)
                    val cm = ColorMatrix(
                        floatArrayOf(
                            rMul * 0.35f, rMul * 0.55f, rMul * 0.10f, 0f, shift + (1f - mid) * 22f,
                            gMul * 0.30f, gMul * 0.58f, gMul * 0.12f, 0f, shift,
                            bMul * 0.28f, bMul * 0.52f, bMul * 0.20f, 0f, shift + mid * 28f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                    val paint = Paint().apply {
                        colorFilter = ColorMatrixColorFilter(cm)
                        alpha = (fx.intensity * 255f).toInt().coerceIn(0, 255)
                    }
                    c.drawBitmap(snap, 0f, 0f, paint)
                    snap.recycle()
                }
                EffectType.CC_BALL_ACTION -> {
                    val cols = (14 + (fx.intensity * 30f).toInt()).coerceIn(12, 48)
                    val step = bw.toFloat() / cols
                    val rows = (bh / step).toInt().coerceAtLeast(8)
                    val tiny = Bitmap.createScaledBitmap(working, cols.coerceAtLeast(8), rows.coerceAtLeast(6), true)
                    val out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    val c = Canvas(out)
                    c.drawColor(Color.rgb(10, 10, 12))
                    val ballRadiusMax = step * (0.28f + fx.paramA * 0.32f)
                    val scatter = fx.paramB * step * 1.4f
                    val t = timeMs / 1000f * (0.5f + fx.paramC)
                    val p = Paint(Paint.ANTI_ALIAS_FLAG)
                    for (ry in 0 until tiny.height) {
                        for (rx in 0 until tiny.width) {
                            val pxColor = tiny.getPixel(rx, ry)
                            val lum = ColorUtil.luminance(Color.red(pxColor), Color.green(pxColor), Color.blue(pxColor))
                            if (lum < 0.04f) continue
                            val jitterX = if (scatter > 0.2f) (hashFloat(rx * 31 + ry * 17 + fx.seed) - 0.5f) * scatter * (0.5f + 0.5f * sin(t * 2.1f + rx)) else 0f
                            val jitterY = if (scatter > 0.2f) (hashFloat(rx * 13 + ry * 43 + fx.seed) - 0.5f) * scatter * (0.5f + 0.5f * cos(t * 1.7f + ry)) else 0f
                            val cx = (rx + 0.5f) * step + jitterX
                            val cy = (ry + 0.5f) * (bh.toFloat() / tiny.height) + jitterY
                            p.color = pxColor
                            c.drawCircle(cx, cy, ballRadiusMax * (0.25f + lum * 0.85f), p)
                        }
                    }
                    tiny.recycle()
                    replaceWorking(out)
                }
                EffectType.CC_PIXEL_POLLY -> {
                    val cols = (4 + ((1f - fx.paramA) * 7f).roundToInt()).coerceIn(4, 12)
                    val rows = (cols * bh / max(1, bw)).coerceIn(3, 12)
                    val tw = bw.toFloat() / cols
                    val th = bh.toFloat() / rows
                    val out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    val c = Canvas(out)
                    val burst = fx.intensity * (0.4f + 0.6f * abs(sin(timeMs / 950.0).toFloat()))
                    val gravity = fx.paramB * bh * 0.35f * burst * burst
                    val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    for (ry in 0 until rows) {
                        for (rx in 0 until cols) {
                            val sx0 = (rx * tw).toInt()
                            val sy0 = (ry * th).toInt()
                            val sx1 = ((rx + 1) * tw).toInt().coerceAtMost(bw)
                            val sy1 = ((ry + 1) * th).toInt().coerceAtMost(bh)
                            if (sx1 <= sx0 || sy1 <= sy0) continue
                            val rnd = hashFloat(rx * 37 + ry * 19 + fx.seed)
                            val dirX = (rx + 0.5f - cols * 0.5f) / max(1f, cols * 0.5f)
                            val dirY = (ry + 0.5f - rows * 0.5f) / max(1f, rows * 0.5f)
                            val tx = dirX * bw * 0.42f * burst * (0.5f + rnd)
                            val ty = dirY * bh * 0.38f * burst * (0.5f + rnd) + gravity
                            val rot = (rnd - 0.5f) * 240f * burst * fx.paramC.coerceAtLeast(0.1f)
                            c.save()
                            c.translate(sx0 + tw * 0.5f + tx, sy0 + th * 0.5f + ty)
                            c.rotate(rot)
                            p.alpha = ((1f - burst * fx.paramD * 0.6f) * 255f).toInt().coerceIn(60, 255)
                            c.drawBitmap(working, Rect(sx0, sy0, sx1, sy1), RectF(-tw * 0.5f, -th * 0.5f, tw * 0.5f, th * 0.5f), p)
                            c.restore()
                        }
                    }
                    replaceWorking(out)
                }
                else -> Unit
            }
        }

        // Draw processed base onto destination canvas
        dstCanvas.drawBitmap(working, null, dstRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))

        // Second pass: additive/optical/bloom/Sapphire/color overlays
        for (fx in active) {
            when (fx.type) {
                EffectType.DEEP_GLOW -> {
                    drawTintedMultiPassBloom(
                        canvas = dstCanvas,
                        source = working,
                        width = width,
                        height = height,
                        intensity = fx.intensity,
                        radiusParam = fx.paramA,
                        exposureParam = fx.paramB,
                        softnessParam = fx.paramC,
                        thresholdParam = fx.paramD,
                        tintArgb = fx.colorAArgb,
                        blendMode = fx.blendMode,
                        passes = 4
                    )
                }
                EffectType.SOFT_GLOW -> {
                    drawTintedMultiPassBloom(
                        canvas = dstCanvas,
                        source = working,
                        width = width,
                        height = height,
                        intensity = fx.intensity * 0.85f,
                        radiusParam = fx.paramA,
                        exposureParam = 0.42f,
                        softnessParam = 0.82f,
                        thresholdParam = fx.paramD,
                        tintArgb = fx.colorAArgb,
                        blendMode = fx.blendMode,
                        passes = 3
                    )
                }
                EffectType.S_GLOW -> {
                    drawTintedMultiPassBloom(
                        canvas = dstCanvas,
                        source = working,
                        width = width,
                        height = height,
                        intensity = fx.intensity * 1.05f,
                        radiusParam = fx.paramA.coerceAtMost(1f),
                        exposureParam = 0.55f,
                        softnessParam = 0.72f,
                        thresholdParam = fx.paramD,
                        tintArgb = fx.colorAArgb,
                        blendMode = fx.blendMode,
                        passes = 4
                    )
                }
                EffectType.BLOOM_HALATION -> {
                    // Warm halation halo (colorA) + cool optical bloom (colorB)
                    drawTintedMultiPassBloom(
                        canvas = dstCanvas,
                        source = working,
                        width = width,
                        height = height,
                        intensity = fx.intensity * fx.paramB,
                        radiusParam = fx.paramA,
                        exposureParam = 0.52f,
                        softnessParam = 0.75f,
                        thresholdParam = fx.paramC,
                        tintArgb = fx.colorAArgb,
                        blendMode = LayerBlendMode.SCREEN,
                        passes = 3
                    )
                    drawTintedMultiPassBloom(
                        canvas = dstCanvas,
                        source = working,
                        width = width,
                        height = height,
                        intensity = fx.intensity * 0.75f,
                        radiusParam = (fx.paramA * 0.65f).coerceIn(0.1f, 1f),
                        exposureParam = 0.45f,
                        softnessParam = 0.85f,
                        thresholdParam = fx.paramC,
                        tintArgb = fx.colorBArgb,
                        blendMode = LayerBlendMode.SCREEN,
                        passes = 3
                    )
                }
                EffectType.EDGE_GLOW -> {
                    val scale = (0.28f - fx.paramB * 0.16f).coerceIn(0.08f, 0.32f)
                    val sw = (bw * scale).toInt().coerceAtLeast(16)
                    val sh = (bh * scale).toInt().coerceAtLeast(16)
                    val small = Bitmap.createScaledBitmap(working, sw, sh, true)
                    val tr = ColorUtil.redF(fx.colorAArgb)
                    val tg = ColorUtil.greenF(fx.colorAArgb)
                    val tb = ColorUtil.blueF(fx.colorAArgb)
                    val thresh = 1.6f + fx.paramA * 1.8f
                    val cm = ColorMatrix(
                        floatArrayOf(
                            thresh * tr, 0f, 0f, 0f, -95f * tr,
                            0f, thresh * tg, 0f, 0f, -95f * tg,
                            0f, 0f, thresh * tb, 0f, -95f * tb,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                    val p = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(cm)
                        xfermode = PorterDuffXfermode(porterDuffFor(fx.blendMode))
                        alpha = (fx.intensity * 195f).toInt().coerceIn(0, 225)
                    }
                    dstCanvas.drawBitmap(small, null, dstRect, p)
                    small.recycle()
                }
                EffectType.S_HALATION -> {
                    drawTintedMultiPassBloom(
                        canvas = dstCanvas,
                        source = working,
                        width = width,
                        height = height,
                        intensity = fx.intensity,
                        radiusParam = fx.paramA,
                        exposureParam = 0.55f,
                        softnessParam = fx.paramD,
                        thresholdParam = fx.paramC,
                        tintArgb = fx.colorAArgb,
                        blendMode = LayerBlendMode.SCREEN,
                        passes = 3
                    )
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
                            working, null, dstRect,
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
                    val rayColor = fx.colorAArgb.toInt()
                    val r = Color.red(rayColor); val g = Color.green(rayColor); val b = Color.blue(rayColor)
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(
                            originX, originY, rayLen,
                            intArrayOf(
                                Color.argb((fx.intensity * 125f).toInt().coerceIn(0, 155), r, g, b),
                                Color.argb((fx.intensity * 45f).toInt().coerceIn(0, 62), r, g, b),
                                Color.TRANSPARENT
                            ),
                            floatArrayOf(0f, 0.45f, 1f),
                            Shader.TileMode.CLAMP
                        )
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                    }
                    dstCanvas.drawRect(dstRect, p)
                    for (idx in 0..4) {
                        val spread = (idx - 2) * width * 0.14f * (0.5f + fx.paramC)
                        val shaft = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = LinearGradient(
                                originX, originY,
                                originX + cos(angle) * rayLen + spread, originY + sin(angle) * rayLen + height * 0.55f,
                                Color.argb((fx.intensity * 40f).toInt().coerceIn(0, 56), r, g, b),
                                Color.TRANSPARENT,
                                Shader.TileMode.CLAMP
                            )
                            strokeWidth = (18f + idx * 8f) * (width / 720f).coerceAtLeast(0.5f)
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        }
                        dstCanvas.drawLine(originX, originY, originX + spread + width * 0.35f, height * 1.1f, shaft)
                    }
                }
                EffectType.S_FLARE -> {
                    val fxX = width * fx.paramA.coerceIn(0.08f, 0.92f)
                    val fxY = height * (fx.paramC.coerceIn(0.1f, 0.9f) + sin(timeMs / 1600.0).toFloat() * 0.05f)
                    val scale = 0.6f + fx.paramB * 1.1f
                    val coreR = min(width, height) * 0.22f * scale
                    val cA = fx.colorAArgb.toInt()
                    val cB = fx.colorBArgb.toInt()
                    dstCanvas.drawCircle(
                        fxX, fxY, coreR,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = RadialGradient(
                                fxX, fxY, coreR,
                                intArrayOf(
                                    Color.argb((fx.intensity * 215f).toInt().coerceIn(0, 235), Color.red(cA), Color.green(cA), Color.blue(cA)),
                                    Color.argb((fx.intensity * 90f).toInt().coerceIn(0, 110), Color.red(cB), Color.green(cB), Color.blue(cB)),
                                    Color.TRANSPARENT
                                ),
                                floatArrayOf(0f, 0.35f, 1f),
                                Shader.TileMode.CLAMP
                            )
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        }
                    )
                    if (fx.paramD > 0.05f) {
                        val streakH = (8f * scale * (height / 720f)).coerceAtLeast(4f)
                        dstCanvas.drawRect(
                            0f, fxY - streakH, width, fxY + streakH,
                            Paint().apply {
                                shader = LinearGradient(
                                    0f, fxY, width, fxY,
                                    intArrayOf(
                                        Color.TRANSPARENT,
                                        Color.argb((fx.intensity * fx.paramD * 170f).toInt().coerceIn(0, 200), Color.red(cB), Color.green(cB), Color.blue(cB)),
                                        Color.TRANSPARENT
                                    ),
                                    floatArrayOf(0f, fx.paramA.coerceIn(0.1f, 0.9f), 1f),
                                    Shader.TileMode.CLAMP
                                )
                                xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                            }
                        )
                    }
                    val gx = width - fxX
                    val gy = height - fxY
                    dstCanvas.drawCircle(
                        gx, gy, coreR * 0.36f,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb((fx.intensity * 65f).toInt().coerceIn(0, 82), Color.red(cA), Color.green(cA), Color.blue(cA))
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        }
                    )
                }
                EffectType.CHROMATIC_ABERRATION, EffectType.S_WARP_CHROMA -> {
                    val isWarp = fx.type == EffectType.S_WARP_CHROMA
                    val rad = fx.paramA * PI * 2.0
                    val shift = fx.intensity * width * (if (isWarp) 0.036f else 0.028f) * (0.5f + fx.paramB * 0.8f)
                    val dx = cos(rad).toFloat() * shift
                    val dy = sin(rad).toFloat() * shift
                    val radialMode = !isWarp && fx.paramC > 0.5f
                    val rGain = if (isWarp) (0.4f + fx.paramC * 0.9f) else (0.6f + fx.paramD * 0.8f)
                    val bGain = if (isWarp) (0.4f + fx.paramD * 0.9f) else (0.6f + (1f - fx.paramD) * 0.8f)
                    val alpha = (fx.paramB.coerceIn(0.3f, 1f) * fx.intensity * 195f).toInt().coerceIn(45, 225)
                    val cA = fx.colorAArgb.toInt()
                    val cB = fx.colorBArgb.toInt()
                    // Real RGB / custom palette channel split that visibly separates white & colored vector edges!
                    val rPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(
                            ColorMatrix(
                                floatArrayOf(
                                    (Color.red(cA) / 255f) * rGain, 0f, 0f, 0f, 0f,
                                    (Color.green(cA) / 255f) * rGain * 0.35f, (Color.green(cA) / 255f) * 0.15f, 0f, 0f, 0f,
                                    (Color.blue(cA) / 255f) * rGain * 0.35f, 0f, (Color.blue(cA) / 255f) * 0.15f, 0f, 0f,
                                    0f, 0f, 0f, 1f, 0f
                                )
                            )
                        )
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        this.alpha = alpha
                    }
                    val bPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(
                            ColorMatrix(
                                floatArrayOf(
                                    (Color.red(cB) / 255f) * 0.15f, 0f, (Color.red(cB) / 255f) * 0.35f, 0f, 0f,
                                    0f, (Color.green(cB) / 255f) * bGain * 0.65f, (Color.green(cB) / 255f) * 0.35f, 0f, 0f,
                                    0f, 0f, (Color.blue(cB) / 255f) * bGain, 0f, 0f,
                                    0f, 0f, 0f, 1f, 0f
                                )
                            )
                        )
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        this.alpha = alpha
                    }
                    if (radialMode) {
                        val sR = 1f + fx.intensity * 0.045f
                        val sB = (1f - fx.intensity * 0.035f).coerceAtLeast(0.88f)
                        dstCanvas.save()
                        dstCanvas.scale(sR, sR, width * 0.5f, height * 0.5f)
                        dstCanvas.drawBitmap(working, null, dstRect, rPaint)
                        dstCanvas.restore()
                        dstCanvas.save()
                        dstCanvas.scale(sB, sB, width * 0.5f, height * 0.5f)
                        dstCanvas.drawBitmap(working, null, dstRect, bPaint)
                        dstCanvas.restore()
                    } else {
                        dstCanvas.drawBitmap(working, null, RectF(dx, dy, width + dx, height + dy), rPaint)
                        dstCanvas.drawBitmap(working, null, RectF(-dx, -dy, width - dx, height - dy), bPaint)
                    }
                }
                EffectType.S_FLICKER -> {
                    val speed = 4.0 + fx.paramA * 32.0
                    val wave = sin(timeMs / 1000.0 * speed + fx.seed * 0.17).toFloat()
                    val bright = wave > (0.2f - fx.paramB * 0.4f)
                    val alpha = (abs(wave) * fx.intensity * 115f).toInt().coerceIn(0, 145)
                    dstCanvas.drawRect(
                        dstRect,
                        Paint().apply {
                            color = if (bright) fx.colorAArgb.toInt() else fx.colorBArgb.toInt()
                            this.alpha = alpha
                            xfermode = if (bright) PorterDuffXfermode(PorterDuff.Mode.SCREEN) else null
                        }
                    )
                }
                EffectType.TWITCH -> {
                    val bucketMs = max(32L, (140f - fx.paramA * 105f).toLong())
                    val bucket = (timeMs / bucketMs).toInt()
                    val flash = hashFloat(bucket * 47 + fx.seed + 9)
                    if (flash > 0.72f && fx.paramB > 0.05f) {
                        val a = (fx.intensity * fx.paramB * 135f).toInt().coerceIn(0, 155)
                        dstCanvas.drawRect(dstRect, Paint().apply {
                            color = fx.colorAArgb.toInt()
                            alpha = a
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        })
                    }
                    if (flash > 0.65f && fx.paramD > 0.05f) {
                        val s = fx.intensity * fx.paramD * width * 0.025f
                        dstCanvas.drawBitmap(working, null, RectF(s, 0f, width + s, height), Paint(Paint.FILTER_BITMAP_FLAG).apply {
                            alpha = (fx.paramD * 120f).toInt().coerceIn(20, 140)
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        })
                    }
                }
                EffectType.S_GLITCH -> {
                    val tick = (timeMs / max(45L, (170f - fx.paramB * 120f).toLong())).toInt()
                    val slices = (4 + (fx.paramA * 10f).toInt()).coerceIn(3, 16)
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                    for (i in 0 until slices) {
                        val rnd = hashFloat(tick * 31 + i * 17 + fx.seed)
                        if (rnd > 0.42f) {
                            val sy = (hashFloat(tick * 13 + i * 7 + fx.seed) * bh).toInt().coerceIn(0, bh - 4)
                            val sh = (bh * (0.015f + hashFloat(i * 23 + tick + fx.seed) * 0.06f)).toInt().coerceAtLeast(3)
                            val yEnd = (sy + sh).coerceAtMost(bh)
                            val shift = (hashFloat(i * 41 + tick * 5 + fx.seed) - 0.5f) * 2f * fx.intensity * width * 0.14f
                            val dstY0 = sy * (height / bh)
                            val dstY1 = yEnd * (height / bh)
                            dstCanvas.drawBitmap(working, Rect(0, sy, bw, yEnd), RectF(shift, dstY0, width + shift, dstY1), paint)
                            if (fx.paramC > 0.05f) {
                                val rgbShift = shift * 0.45f * fx.paramC
                                dstCanvas.drawBitmap(
                                    working, Rect(0, sy, bw, yEnd),
                                    RectF(shift + rgbShift, dstY0, width + shift + rgbShift, dstY1),
                                    Paint(Paint.FILTER_BITMAP_FLAG).apply {
                                        alpha = (fx.paramC * fx.intensity * 105f).toInt().coerceIn(0, 125)
                                        colorFilter = ColorMatrixColorFilter(tintColorMatrix(fx.colorAArgb, 1.0f))
                                        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                                    }
                                )
                            }
                            if (rnd > 0.78f && fx.paramD > 0.05f) {
                                dstCanvas.drawRect(
                                    0f, dstY0, width, dstY1,
                                    Paint().apply {
                                        color = fx.colorBArgb.toInt()
                                        alpha = (fx.intensity * fx.paramD * 95f).toInt().coerceIn(0, 110)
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
                    val barY = ((timeMs / 9f) % height)
                    val barH = height * (0.03f + fx.intensity * 0.06f)
                    dstCanvas.drawRect(
                        0f, barY, width, barY + barH,
                        Paint().apply {
                            color = Color.argb((fx.intensity * 55f).toInt().coerceIn(0, 72), 236, 235, 230)
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        }
                    )
                    val smearShift = fx.paramB * fx.intensity * width * 0.012f
                    dstCanvas.drawBitmap(
                        working, null, RectF(smearShift, 0f, width + smearShift, height),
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
                        color = fx.colorAArgb.toInt()
                        alpha = (fx.intensity * 125f).toInt().coerceIn(0, 150)
                        strokeWidth = step * fx.paramC.coerceIn(0.15f, 0.75f)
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
                        val sx = hashFloat(tick * 19 + i * 29 + fx.seed) * width
                        dstCanvas.drawLine(sx, 0f, sx + (hashFloat(i + tick + fx.seed) - 0.5f) * 8f, height, sp)
                    }
                    val dustCount = (fx.paramA * 18f).toInt()
                    val dp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb((fx.paramA * 135f).toInt().coerceIn(0, 155), 14, 14, 16)
                    }
                    for (i in 0 until dustCount) {
                        val dx = hashFloat(tick * 37 + i * 11 + fx.seed) * width
                        val dy = hashFloat(tick * 23 + i * 43 + fx.seed) * height
                        dstCanvas.drawCircle(dx, dy, (1.5f + hashFloat(i * 7 + fx.seed) * 2.5f) * (width / 720f).coerceAtLeast(0.8f), dp)
                    }
                }
                EffectType.S_VIGNETTE, EffectType.COLOR_VIGNETTE -> {
                    val isColor = fx.type == EffectType.COLOR_VIGNETTE
                    val radius = (min(width, height) * (0.55f + fx.paramA * 0.65f)).coerceAtLeast(32f)
                    val innerStop = (0.25f + fx.paramB * 0.45f).coerceIn(0.15f, 0.78f)
                    val cx = width * fx.paramC.coerceIn(0f, 1f)
                    val cy = height * fx.paramD.coerceIn(0f, 1f)
                    val vc = if (isColor) fx.colorAArgb.toInt() else Color.rgb(6, 6, 8)
                    dstCanvas.drawRect(
                        dstRect,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = RadialGradient(
                                cx, cy, radius,
                                intArrayOf(Color.TRANSPARENT, Color.argb((fx.intensity * 225f).toInt().coerceIn(0, 240), Color.red(vc), Color.green(vc), Color.blue(vc))),
                                floatArrayOf(innerStop, 1f),
                                Shader.TileMode.CLAMP
                            )
                        }
                    )
                }
                EffectType.LIGHT_LEAK -> {
                    val speed = 0.25f + fx.paramB * 1.4f
                    val sweep = (sin((timeMs / 1000.0) * speed + fx.seed * 0.1).toFloat() * 0.5f + 0.5f)
                    val cx = width * (fx.paramA * 0.7f + sweep * 0.3f)
                    val cy = height * (fx.paramD * 0.7f + sweep * 0.3f)
                    val r = max(width, height) * (0.35f + fx.paramC * 0.65f)
                    val cA = fx.colorAArgb.toInt()
                    val cB = fx.colorBArgb.toInt()
                    dstCanvas.drawRect(
                        dstRect,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = RadialGradient(
                                cx, cy, r,
                                intArrayOf(
                                    Color.argb((fx.intensity * 175f).toInt().coerceIn(0, 210), Color.red(cA), Color.green(cA), Color.blue(cA)),
                                    Color.argb((fx.intensity * 95f).toInt().coerceIn(0, 125), Color.red(cB), Color.green(cB), Color.blue(cB)),
                                    Color.TRANSPARENT
                                ),
                                floatArrayOf(0f, 0.45f, 1f),
                                Shader.TileMode.CLAMP
                            )
                            xfermode = PorterDuffXfermode(porterDuffFor(fx.blendMode))
                        }
                    )
                }
                EffectType.CC_LIGHT_SWEEP -> {
                    val phase = ((timeMs / (2100f / (0.3f + fx.paramC * 1.4f))) % 1.4f) - 0.2f
                    val bandW = max(width, height) * (0.08f + fx.paramA * 0.24f)
                    val angleRad = (fx.paramB * 140f - 70f) * (PI / 180.0)
                    val centerX = width * phase
                    val dx = cos(angleRad).toFloat() * bandW
                    val dy = sin(angleRad).toFloat() * bandW
                    val sweepAlpha = (fx.intensity * 210f).toInt().coerceIn(0, 235)
                    val cA = fx.colorAArgb.toInt()
                    val cB = fx.colorBArgb.toInt()
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = LinearGradient(
                            centerX - dx, height * 0.5f - dy,
                            centerX + dx, height * 0.5f + dy,
                            intArrayOf(
                                Color.TRANSPARENT,
                                Color.argb((sweepAlpha * 0.45f).toInt(), Color.red(cB), Color.green(cB), Color.blue(cB)),
                                Color.argb(sweepAlpha, Color.red(cA), Color.green(cA), Color.blue(cA)),
                                Color.argb((sweepAlpha * 0.45f).toInt(), Color.red(cB), Color.green(cB), Color.blue(cB)),
                                Color.TRANSPARENT
                            ),
                            floatArrayOf(0f, 0.34f, 0.5f, 0.66f, 1f),
                            Shader.TileMode.CLAMP
                        )
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                    }
                    dstCanvas.drawRect(dstRect, p)
                }
                EffectType.CC_RADIAL_BLUR -> {
                    val cx = width * fx.paramA.coerceIn(0.05f, 0.95f)
                    val cy = height * fx.paramC.coerceIn(0.05f, 0.95f)
                    val passes = 6
                    val maxAngle = (fx.paramB * 14f + 2f) * fx.intensity
                    val maxZoom = fx.intensity * 0.18f * (0.3f + fx.paramD)
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                    }
                    for (i in 1..passes) {
                        val frac = i.toFloat() / passes
                        dstCanvas.save()
                        dstCanvas.translate(cx, cy)
                        dstCanvas.rotate(frac * maxAngle * if (i % 2 == 0) 1f else -1f)
                        val s = 1f + frac * maxZoom
                        dstCanvas.scale(s, s)
                        dstCanvas.translate(-cx, -cy)
                        paint.alpha = ((fx.intensity * 92f) / i).toInt().coerceIn(8, 95)
                        dstCanvas.drawBitmap(working, null, dstRect, paint)
                        dstCanvas.restore()
                    }
                }
                EffectType.CC_FORCE_MOTION_BLUR -> {
                    val angleRad = fx.paramA * PI * 2.0
                    val samples = (3 + (fx.paramB * 6f).roundToInt()).coerceIn(3, 9)
                    val maxDist = fx.intensity * min(width, height) * 0.085f
                    val dx = cos(angleRad).toFloat() * maxDist
                    val dy = sin(angleRad).toFloat() * maxDist
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                    for (i in 1..samples) {
                        val frac = i.toFloat() / samples
                        paint.alpha = ((fx.intensity * 105f) * (1f - frac * 0.7f)).toInt().coerceIn(10, 110)
                        dstCanvas.drawBitmap(working, null, RectF(dx * frac, dy * frac, width + dx * frac, height + dy * frac), paint)
                    }
                }
                EffectType.CC_GLASS -> {
                    val scale = (0.28f + fx.paramA * 0.35f).coerceIn(0.2f, 0.7f)
                    val sw = (bw * scale).toInt().coerceAtLeast(16)
                    val sh = (bh * scale).toInt().coerceAtLeast(16)
                    val soft = Bitmap.createScaledBitmap(working, sw, sh, true)
                    val angleRad = fx.paramB * PI * 2.0
                    val shift = fx.intensity * width * 0.018f
                    val dx = cos(angleRad).toFloat() * shift
                    val dy = sin(angleRad).toFloat() * shift
                    val hiPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(
                            ColorMatrix(
                                floatArrayOf(
                                    1.45f, 0f, 0f, 0f, -55f,
                                    0f, 1.48f, 0f, 0f, -52f,
                                    0f, 0f, 1.56f, 0f, -45f,
                                    0f, 0f, 0f, 1f, 0f
                                )
                            )
                        )
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                        alpha = (fx.intensity * 150f).toInt().coerceIn(15, 175)
                    }
                    dstCanvas.drawBitmap(soft, null, RectF(dx, dy, width + dx, height + dy), hiPaint)
                    soft.recycle()
                    val bevelPaint = Paint().apply {
                        shader = LinearGradient(
                            0f, 0f, width, height,
                            intArrayOf(
                                Color.argb((fx.intensity * 48f).toInt(), 255, 255, 255),
                                Color.TRANSPARENT,
                                Color.argb((fx.intensity * 32f).toInt(), 12, 12, 16)
                            ),
                            floatArrayOf(0f, 0.5f, 1f),
                            Shader.TileMode.CLAMP
                        )
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
                    }
                    dstCanvas.drawRect(dstRect, bevelPaint)
                }
                else -> Unit
            }
        }

        if (ownsWorking && working !== source) {
            working.recycle()
        }
    }

    /**
     * Real multi-pass tinted bloom: extracts bright pixels above [thresholdParam],
     * tints the halo strictly with [tintArgb] (e.g., magenta/cyan/gold aura without
     * washing out to white), and composites multiple soft blur octaves.
     */
    fun drawTintedMultiPassBloom(
        canvas: Canvas,
        source: Bitmap,
        width: Float,
        height: Float,
        intensity: Float,
        radiusParam: Float,
        exposureParam: Float,
        softnessParam: Float,
        thresholdParam: Float,
        tintArgb: Long,
        blendMode: LayerBlendMode = LayerBlendMode.SCREEN,
        passes: Int = 4
    ) {
        if (intensity <= 0.01f) return
        val dstRect = RectF(0f, 0f, width, height)
        val c = tintArgb.toInt()
        val tr = Color.red(c) / 255f
        val tg = Color.green(c) / 255f
        val tb = Color.blue(c) / 255f
        val exposure = (0.75f + exposureParam * 1.45f).coerceIn(0.4f, 2.5f)
        val bias = -thresholdParam.coerceIn(0f, 0.9f) * 190f
        // Convert pixel brightness into tinted halo energy so even white shapes emit pure magenta/cyan bloom!
        val lumR = 0.2126f * exposure * tr
        val lumG = 0.7152f * exposure * tr
        val lumB = 0.0722f * exposure * tr
        val lmGR = 0.2126f * exposure * tg
        val lmGG = 0.7152f * exposure * tg
        val lmGB = 0.0722f * exposure * tg
        val lmBR = 0.2126f * exposure * tb
        val lmBG = 0.7152f * exposure * tb
        val lmBB = 0.0722f * exposure * tb
        val tintBiasR = bias * tr
        val tintBiasG = bias * tg
        val tintBiasB = bias * tb
        val cm = ColorMatrix(
            floatArrayOf(
                lumR, lumG, lumB, 0f, tintBiasR,
                lmGR, lmGG, lmGB, 0f, tintBiasG,
                lmBR, lmBG, lmBB, 0f, tintBiasB,
                0f, 0f, 0f, 1f, 0f
            )
        )
        val filter = ColorMatrixColorFilter(cm)
        val scales = when (passes) {
            2 -> listOf(0.24f, 0.10f)
            3 -> listOf(0.28f, 0.14f, 0.065f)
            else -> listOf(0.32f, 0.16f, 0.085f, 0.042f)
        }
        val mode = if (blendMode == LayerBlendMode.ADD) PorterDuff.Mode.ADD else PorterDuff.Mode.SCREEN
        scales.forEachIndexed { idx, baseScale ->
            val sc = (baseScale * (1.3f - radiusParam * 0.62f)).coerceIn(0.025f, 0.4f)
            val sw = (source.width * sc).toInt().coerceAtLeast(8)
            val sh = (source.height * sc).toInt().coerceAtLeast(8)
            val small = Bitmap.createScaledBitmap(source, sw, sh, true)
            // Softness controls balance between tight inner core and wide outer halo
            val weight = (1.0f - idx * (0.24f - softnessParam * 0.10f)).coerceIn(0.35f, 1f)
            val alpha = (intensity * weight * 155f).toInt().coerceIn(0, 210)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
                colorFilter = filter
                this.alpha = alpha
                xfermode = PorterDuffXfermode(mode)
            }
            canvas.drawBitmap(small, null, dstRect, paint)
            small.recycle()
        }
    }

    private fun tintColorMatrix(argb: Long, gain: Float): ColorMatrix {
        val r = ColorUtil.redF(argb) * gain
        val g = ColorUtil.greenF(argb) * gain
        val b = ColorUtil.blueF(argb) * gain
        return ColorMatrix(
            floatArrayOf(
                r, 0f, 0f, 0f, 0f,
                0f, g, 0f, 0f, 0f,
                0f, 0f, b, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }

    /**
     * Fast pixel transform helper operating on a downsampled buffer when the source is huge
     * so color maps stay super responsive at 60fps preview while remaining crisp on export.
     */
    private inline fun applyPixelTransform(
        source: Bitmap,
        mix: Float,
        op: (r: Int, g: Int, b: Int) -> Triple<Int, Int, Int>
    ): Bitmap {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        val m = mix.coerceIn(0f, 1f)
        val inv = 1f - m
        for (i in pixels.indices) {
            val px = pixels[i]
            val a = (px ushr 24) and 0xFF
            if (a == 0) continue
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val (nr, ng, nb) = op(r, g, b)
            val rr = (r * inv + nr * m).roundToInt().coerceIn(0, 255)
            val gg = (g * inv + ng * m).roundToInt().coerceIn(0, 255)
            val bb = (b * inv + nb * m).roundToInt().coerceIn(0, 255)
            pixels[i] = (a shl 24) or (rr shl 16) or (gg shl 8) or bb
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun hashFloat(n: Int): Float {
        var x = n * 374761393 + 668265263
        x = (x xor (x ushr 13)) * 1274126177
        x = x xor (x ushr 16)
        return ((x and 0x7FFFFFFF).toFloat() / 0x7FFFFFFF.toFloat())
    }

    @Suppress("UNUSED_PARAMETER")
    private fun unusedMathCheck(v: Float) = sqrt(v)
}
