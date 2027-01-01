package com.example.engine

import android.graphics.Color
import com.example.model.ColorInterpolation
import com.example.model.EasingType
import com.example.model.BezierCurve
import com.example.model.KeyframeEngine
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Shared color parsing, formatting, and RGB/HSV interpolation utilities used across
 * MCP validation, JSON codec, keyframe evaluation, and native rendering.
 */
object ColorUtil {

    /**
     * Parses #RRGGBB, #AARRGGBB, 0xAARRGGBB, or signed/unsigned 32-bit ARGB integers.
     * Returns null on malformed input so callers can return a strict validation error.
     */
    fun parseColorArgb(raw: Any?): Long? {
        return when (raw) {
            is Number -> raw.toLong() and 0xFFFFFFFFL
            is String -> {
                val s = raw.trim()
                if (s.isEmpty()) return null
                when {
                    s.startsWith("#") -> {
                        val hex = s.substring(1)
                        when (hex.length) {
                            6 -> hex.toLongOrNull(16)?.let { 0xFF000000L or it }
                            8 -> hex.toLongOrNull(16)?.let { it and 0xFFFFFFFFL }
                            3 -> {
                                val r = hex[0].toString().repeat(2)
                                val g = hex[1].toString().repeat(2)
                                val b = hex[2].toString().repeat(2)
                                ("FF$r$g$b").toLongOrNull(16)
                            }
                            else -> null
                        }
                    }
                    s.startsWith("0x", ignoreCase = true) -> {
                        val hex = s.substring(2)
                        when (hex.length) {
                            6 -> hex.toLongOrNull(16)?.let { 0xFF000000L or it }
                            8 -> hex.toLongOrNull(16)?.let { it and 0xFFFFFFFFL }
                            else -> null
                        }
                    }
                    else -> s.toLongOrNull()?.let { it and 0xFFFFFFFFL }
                }
            }
            else -> null
        }
    }

    fun formatHex(argb: Long): String {
        val v = argb and 0xFFFFFFFFL
        val a = ((v ushr 24) and 0xFF).toInt()
        return if (a == 0xFF) {
            "#%06X".format(v and 0xFFFFFFL)
        } else {
            "#%08X".format(v)
        }
    }

    fun lerpColor(fromArgb: Long, toArgb: Long, tRaw: Float, space: ColorInterpolation = ColorInterpolation.RGB): Long {
        val t = tRaw.coerceIn(0f, 1f)
        val c1 = fromArgb.toInt()
        val c2 = toArgb.toInt()
        val a1 = Color.alpha(c1)
        val a2 = Color.alpha(c2)
        val a = (a1 + (a2 - a1) * t).roundToInt().coerceIn(0, 255)
        return if (space == ColorInterpolation.HSV) {
            val h1 = FloatArray(3)
            val h2 = FloatArray(3)
            Color.colorToHSV(c1, h1)
            Color.colorToHSV(c2, h2)
            var dh = h2[0] - h1[0]
            if (dh > 180f) dh -= 360f
            if (dh < -180f) dh += 360f
            val h = ((h1[0] + dh * t) % 360f + 360f) % 360f
            val s = (h1[1] + (h2[1] - h1[1]) * t).coerceIn(0f, 1f)
            val v = (h1[2] + (h2[2] - h1[2]) * t).coerceIn(0f, 1f)
            (Color.HSVToColor(a, floatArrayOf(h, s, v)).toLong()) and 0xFFFFFFFFL
        } else {
            val r = (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t).roundToInt().coerceIn(0, 255)
            val g = (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t).roundToInt().coerceIn(0, 255)
            val b = (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t).roundToInt().coerceIn(0, 255)
            (Color.argb(a, r, g, b).toLong()) and 0xFFFFFFFFL
        }
    }

    fun redF(argb: Long): Float = Color.red(argb.toInt()) / 255f
    fun greenF(argb: Long): Float = Color.green(argb.toInt()) / 255f
    fun blueF(argb: Long): Float = Color.blue(argb.toInt()) / 255f
    fun alphaF(argb: Long): Float = Color.alpha(argb.toInt()) / 255f

    /**
     * Parses a JSON array of gradient stops: [{position: 0..1, color: "#RRGGBB"|"#AARRGGBB"|int}]
     * Also accepts `colorArgb` for lossless round-trip compatibility with GrainCut state JSON.
     */
    fun parseGradientStops(arr: JSONArray): Result<List<com.example.model.GradientStop>> {
        if (arr.length() == 0) {
            return Result.failure(IllegalArgumentException("stops array must not be empty"))
        }
        val out = mutableListOf<com.example.model.GradientStop>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i)
                ?: return Result.failure(IllegalArgumentException("stops[$i] must be an object with position and color"))
            val allowed = setOf("position", "color", "colorArgb")
            val unknown = obj.keys().asSequence().filter { it !in allowed }.toList()
            if (unknown.isNotEmpty()) {
                return Result.failure(IllegalArgumentException("stops[$i] has unknown field(s): ${unknown.joinToString()}"))
            }
            if (!obj.has("position")) {
                return Result.failure(IllegalArgumentException("stops[$i] is missing required field 'position'"))
            }
            val pos = obj.optDouble("position", Double.NaN)
            if (pos.isNaN() || pos < 0.0 || pos > 1.0) {
                return Result.failure(IllegalArgumentException("stops[$i].position must be a number between 0 and 1"))
            }
            val rawColor: Any? = when {
                obj.has("color") -> obj.get("color")
                obj.has("colorArgb") -> obj.get("colorArgb")
                else -> return Result.failure(IllegalArgumentException("stops[$i] is missing 'color' (or 'colorArgb')"))
            }
            val parsedColor = parseColorArgb(rawColor)
                ?: return Result.failure(IllegalArgumentException("stops[$i].color '$rawColor' is not a valid #RRGGBB, #AARRGGBB, or ARGB integer"))
            out.add(com.example.model.GradientStop(pos.toFloat(), parsedColor))
        }
        return Result.success(out.sortedBy { it.position })
    }

    fun evaluateColorTrack(
        keys: List<com.example.model.ColorKeyframe>,
        timeMs: Long,
        fallbackArgb: Long
    ): Long {
        if (keys.isEmpty()) return fallbackArgb
        val sorted = keys.sortedBy { it.timeMs }
        if (sorted.size == 1) return sorted.first().colorArgb
        if (timeMs <= sorted.first().timeMs) return sorted.first().colorArgb
        if (timeMs >= sorted.last().timeMs) return sorted.last().colorArgb
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (timeMs in a.timeMs..b.timeMs) {
                val span = (b.timeMs - a.timeMs).coerceAtLeast(1L).toFloat()
                val raw = (timeMs - a.timeMs).toFloat() / span
                val eased = KeyframeEngine.applyEasing(raw, a.easing, a.curve)
                return lerpColor(a.colorArgb, b.colorArgb, eased, a.interpolation)
            }
        }
        return fallbackArgb
    }

    fun isNeutralColor(argb: Long): Boolean {
        val c = argb.toInt()
        val r = Color.red(c)
        val g = Color.green(c)
        val b = Color.blue(c)
        return abs(r - g) < 4 && abs(g - b) < 4 && abs(r - b) < 4
    }

    fun hsvRotate(argb: Long, hueShiftDeg: Float): Long {
        val c = argb.toInt()
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        hsv[0] = ((hsv[0] + hueShiftDeg) % 360f + 360f) % 360f
        return Color.HSVToColor(Color.alpha(c), hsv).toLong() and 0xFFFFFFFFL
    }

    fun luminance(r: Int, g: Int, b: Int): Float =
        (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f

    fun encodeStopsJson(stops: List<com.example.model.GradientStop>): JSONArray = JSONArray().apply {
        stops.forEach { s ->
            put(JSONObject().apply {
                put("position", s.position.toDouble())
                put("color", formatHex(s.colorArgb))
                put("colorArgb", s.colorArgb)
            })
        }
    }
}
